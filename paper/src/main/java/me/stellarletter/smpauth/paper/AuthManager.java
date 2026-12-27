package me.stellarletter.smpauth.paper;

import me.stellarletter.smpauth.auth.LoginAttemptTracker;
import me.stellarletter.smpauth.auth.VerifiedAccountCheck;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.data.AuthException;
import me.stellarletter.smpauth.data.AuthStore;
import me.stellarletter.smpauth.data.ExternalBinding;
import me.stellarletter.smpauth.data.InviteCode;
import me.stellarletter.smpauth.data.PlayerRecord;
import me.stellarletter.smpauth.paper.login.ExternalAuthProvider;
import me.stellarletter.smpauth.paper.login.ExternalAuthResult;
import me.stellarletter.smpauth.paper.login.ExternalAuthResults;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Paper（Bukkit）侧认证状态机。全部状态修改都在主线程执行；未认证判断读的是并发集合，
 * 因此异步事件（AsyncChatEvent 等）可以安全地查询 {@link #isPending(Player)}。
 *
 * <p>与 Fabric 侧的关键差异：</p>
 * <ul>
 *   <li>没有登录期自定义查询：玩家 JOIN 后原地冻结并立刻在 PLAY 阶段发送 challenge
 *       （通道 {@code smpauth:login_challenge}）。3 秒内没有有效证明先进入密码/管理员回退；
 *       客户端卡顿后仍可补交该 challenge 的有效证明（nonce 在管理员放行或下发新密钥前一直有效）。</li>
 *   <li>认证状态与 {@link Player} 的 UUID 绑定；Paper 同一 UUID 只允许一个在线玩家连接，
 *       重复登录在 PlayerLoginEvent 里被拒绝。</li>
 *   <li>世界组来自 settings.properties 的 world-groups（替代 mc-worlds），世界用 Bukkit 世界名。</li>
 * </ul>
 */
public final class AuthManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");

    private static final long LOGIN_TIMEOUT_MS = 15L * 60_000L;
    private static final long CHALLENGE_TIMEOUT_MS = 3_000L;
    private static final long KEY_ACK_TIMEOUT_MS = 10_000L;
    private static final long MIN_ATTEMPT_INTERVAL_MS = 500L;
    private static final DateTimeFormatter ADMIN_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private enum Stage {
        /** 已发送 PLAY 阶段 challenge，等待客户端证明/不可用回报 */
        CHALLENGE,
        /** 等待输入邀请码 */
        INVITE,
        /** 等待输入密码 */
        PASSWORD,
        /** 邀请码/管理员放行已通过，等待设置密码 */
        SET_PASSWORD,
        /** 已下发客户端密钥，等待客户端保存回执 */
        ISSUING_KEY,
        /** 没有可用凭据，等待管理员放行 */
        WAITING_ADMIN
    }

    private static final class Session {
        final UUID uuid;
        long firstSeenMs;
        Stage stage = Stage.CHALLENGE;
        long stageMs;
        byte[] nonce;
        byte[] pendingKey;
        long issueId;
        /** 本次连接里客户端 mod 是否应答过 challenge（决定邀请码通过后能否下发密钥）。 */
        boolean clientPresent;
        /** 当前这次密钥下发来自管理员放行（用于超时后的降级判断）。 */
        boolean approvedMode;
        /** 密码已验证成功；密钥回执超时就按密码完成认证（用于密码登录后补发密钥）。 */
        boolean passwordVerified;
        String approvedBy;
        long lastAttemptMs;
        boolean frozen;
        Location freezeLocation;
        /** 本次连接是否尝试过外部认证（登录阶段根据 LoginStart 的外部 UUID 判定）。 */
        boolean externalAttempted;
        boolean externalVerified;
        boolean externalWhitelisted;
        ExternalAuthProvider externalProvider;
        UUID externalUuid;
        /** 本次外部认证 hasJoined 返回的已签名皮肤属性（{@code textures}）；没有时为 null。 */
        String externalSkinValue;
        String externalSkinSignature;
        /** 本次外部认证成功后是否允许绑定到当前档案（不会与已绑定到其他档案的外部账号冲突）。 */
        boolean externalBindable;

        Session(UUID uuid) {
            this.uuid = uuid;
        }
    }

    private final Plugin plugin;
    private final AuthStore store;
    /** settings.properties 的当前快照；{@link #reloadSettings()} 时整体替换。 */
    private volatile PaperSettings settings;
    /** 由当前设置快照派生的世界组；与 {@link #settings} 同时替换。 */
    private volatile WorldGroups worldGroups;
    private final LoginAttemptTracker attemptTracker = new LoginAttemptTracker();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Set<UUID> authenticated = ConcurrentHashMap.newKeySet();
    /** 越权传送的节流时间（UUID → 上次传送的时间戳）。 */
    private final Map<UUID, Long> forbiddenExpelledAt = new ConcurrentHashMap<>();
    /** 插件自己发起的传送（冻结回拉/越权送回/大厅）在 PlayerTeleportEvent 里放行。 */
    private final Set<UUID> pluginTeleports = ConcurrentHashMap.newKeySet();

    public AuthManager(Plugin plugin) {
        this.plugin = plugin;
        this.store = new AuthStore(plugin.getDataFolder().toPath().resolve("data.json"));
        this.settings = PaperSettings.load(plugin.getDataFolder().toPath().resolve(PaperSettings.FILE_NAME));
        this.worldGroups = new WorldGroups(settings.worldGroups());
    }

    public void start() {
        LOGGER.info("SMPAuth (Paper) 已启动：玩家档案 {} 个，邀请码 {} 张，正版判定 {}，世界组 {}，外部认证 {}",
                store.playerCount(), store.inviteCount(),
                settings.premiumCheck() ? "开启" : "关闭（premium 固定为 false）",
                worldGroups.groups().keySet(),
                settings.externalAuth() ? "启用" : "关闭");
    }

    PaperSettings settings() {
        return settings;
    }

    /**
     * 重新读取 {@code settings.properties}，替换设置快照并按新的 {@code world-groups} 重建世界组。
     *
     * <p>只影响之后的行为：{@code /hub} 目标世界、世界组范围判定、正版判定与外部认证查询参数；
     * {@code data.json} 与在线会话不变。登录阶段外部认证监听器持有构造时的设置副本，需要由
     * 插件入口在调用本方法后重建。</p>
     *
     * @return 重新加载后的设置快照
     */
    public PaperSettings reloadSettings() {
        PaperSettings reloaded = PaperSettings.load(
                plugin.getDataFolder().toPath().resolve(PaperSettings.FILE_NAME));
        WorldGroups reloadedGroups = new WorldGroups(reloaded.worldGroups());
        this.settings = reloaded;
        this.worldGroups = reloadedGroups;
        LOGGER.info("SMPAuth 设置已重新加载：正版判定 {}，大厅世界 {}，世界组 {}，外部认证 {}",
                reloaded.premiumCheck() ? "开启" : "关闭（premium 固定为 false）",
                reloaded.hubWorld(),
                reloadedGroups.groups().keySet(),
                reloaded.externalAuth() ? "启用" : "关闭");
        return reloaded;
    }

    public void stop() {
        store.save();
        sessions.clear();
        authenticated.clear();
        attemptTracker.clear();
        forbiddenExpelledAt.clear();
        pluginTeleports.clear();
    }

    // ------------------------------------------------------------------
    // 生命周期与定时驱动
    // ------------------------------------------------------------------

    /** 重复 ID 拦截：Paper 26.4 的 PlayerLoginEvent 在“踢掉同 ID 旧玩家”之前触发，因此拒绝新连接即可保住旧玩家。 */
    public void onPlayerLogin(PlayerLoginEvent event) {
        Player incoming = event.getPlayer();
        UUID uuid = incoming.getUniqueId();
        String name = incoming.getName();
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.getUniqueId().equals(uuid) || other.getName().equalsIgnoreCase(name)) {
                LOGGER.warn("拒绝 {} 登录：已有相同 ID 的玩家在线", name);
                event.disallow(PlayerLoginEvent.Result.KICK_OTHER,
                        Component.text("[认证] 已有一名使用相同 ID 的玩家在线，禁止登录。"));
                return;
            }
        }
    }

    public void onJoin(Player player) {
        UUID uuid = player.getUniqueId();
        authenticated.remove(uuid);
        sessions.remove(uuid);
        Session session = new Session(uuid);
        session.firstSeenMs = System.currentTimeMillis();
        session.stageMs = session.firstSeenMs;
        session.frozen = true;
        session.freezeLocation = player.getLocation().clone();
        sessions.put(uuid, session);

        ExternalAuthResult external = ExternalAuthResults.consume(uuid, connectionChannelOf(player), player.getAddress());
        if (external != null) {
            session.externalAttempted = true;
            session.externalVerified = external.verified();
            session.externalWhitelisted = external.whitelisted();
            session.externalProvider = external.provider();
            session.externalUuid = external.externalUuid();
            if (external.skin() != null) {
                session.externalSkinValue = external.skin().value();
                session.externalSkinSignature = external.skin().signature();
            }
        }
        PlayerRecord record = store.player(uuid);
        if (session.externalVerified) {
            ExternalBinding binding = session.externalProvider == null || session.externalUuid == null
                    ? null
                    : store.externalBinding(session.externalProvider.name(), session.externalUuid.toString());
            boolean boundToThis = binding != null && uuid.toString().equalsIgnoreCase(binding.localUuid);
            if (boundToThis) {
                // 该外部账号此前已绑定到这个档案：直接用外部认证完成，不弹密码/不下发密钥。
                completeAuth(player, session, "外部认证成功（" + externalLabel(session) + "）");
                return;
            }
            if (binding != null) {
                // 外部账号已经绑定了其他本地档案，不能用来认证当前名字。
                SMPAuthPlugin.LOGGER.warn("{} 的 {} 账号 {} 已绑定到其他档案 {}，忽略本次外部认证",
                        player.getName(), session.externalProvider.label(), session.externalUuid, binding.localUuid);
                if (record == null || !record.hasCredential()) {
                    session.stage = Stage.WAITING_ADMIN;
                    session.stageMs = System.currentTimeMillis();
                    say(player, "此 " + session.externalProvider.label() + " 账号已绑定到其他玩家档案，不能用于当前账号；"
                            + "如确需处理请联系管理员。");
                    return;
                }
                say(player, "此 " + session.externalProvider.label() + " 账号已绑定到其他玩家档案，不能用于当前账号；"
                        + "请使用原密码/客户端密钥登录，或联系管理员。");
                // 继续走基础认证。
            } else {
                session.externalBindable = true;
                if (record == null) {
                    if (session.externalWhitelisted) {
                        // 只有白名单 Union 皮肤站的新名字可以免邀请码认领；completeAuth 内完成绑定。
                        completeAuth(player, session, "外部认证成功（" + externalLabel(session) + "）");
                        return;
                    }
                    session.stage = Stage.INVITE;
                    session.stageMs = System.currentTimeMillis();
                    PaperDialogs.openInvite(player, "外部认证已通过，请输入邀请码完成进服。");
                    return;
                }
                if (record.hasCredential()) {
                    // 已有档案的名字：新的外部账号必须先证明是原主人（原密码/客户端密钥或管理员放行），成功后绑定。
                    say(player, "该名字的档案已存在，此 " + session.externalProvider.label()
                            + " 账号尚未绑定；请先用原密码/客户端密钥验证以完成绑定，或由管理员 /auth 放行。");
                    // 落到 PLAY 阶段 challenge / 基础认证。
                } else {
                    session.stage = Stage.WAITING_ADMIN;
                    session.stageMs = System.currentTimeMillis();
                    say(player, "该名字的档案已存在，此 " + session.externalProvider.label()
                            + " 账号尚未绑定，且档案没有可用的原密码/客户端密钥；请联系管理员执行 /auth "
                            + player.getName() + " 放行并完成绑定。");
                    return;
                }
            }
        }
        if (session.externalAttempted && (record == null || !record.hasCredential())) {
            // 外部认证失败后的第一次回退：没有可用的 SMPAuth 密码/客户端密钥时不能用邀请码，
            // 只能由管理员 /auth 放行（放行后可设置密码/下发密钥，作为以后回退用的基础凭据）。
            session.stage = Stage.WAITING_ADMIN;
            session.stageMs = System.currentTimeMillis();
            say(player, "外部认证失败，且此账号没有可用的 SMPAuth 密码/客户端密钥；首次回退到 SMPAuth 基础认证"
                    + "只能由管理员执行 /auth " + player.getName() + " 放行。");
            return;
        }
        // 离线登录（未尝试外部认证）或外部失败但已有可用 SMPAuth 凭据：走原基础认证流程。
        // 不能在这里立刻发 challenge：Bukkit 的 sendPluginMessage 只会发给已通过 minecraft:register
        // 声明可接收该通道的客户端，而 Fabric 客户端要在收到 GameJoin 之后才发通道声明。
        // 由 tick() 等到通道出现后再发送。
    }

    private static String externalLabel(Session session) {
        if (session.externalProvider == null) {
            return "外部登录";
        }
        return session.externalProvider.label() + (session.externalWhitelisted ? "，白名单皮肤站" : "");
    }

    private static String providerLabel(String provider) {
        if ("MUA".equalsIgnoreCase(provider)) {
            return "MUA 联合认证";
        }
        if ("MOJANG".equalsIgnoreCase(provider)) {
            return "Mojang 正版";
        }
        return provider;
    }

    public void onQuit(Player player) {
        UUID uuid = player.getUniqueId();
        authenticated.remove(uuid);
        sessions.remove(uuid);
        forbiddenExpelledAt.remove(uuid);
        pluginTeleports.remove(uuid);
    }

    /** 每 5 tick 调用：超时、密钥回执超时、冻结回拉、越权检查。 */
    public void tick() {
        long nowMs = System.currentTimeMillis();
        Set<UUID> online = new java.util.HashSet<>();
        for (Player player : List.copyOf(Bukkit.getOnlinePlayers())) {
            UUID uuid = player.getUniqueId();
            online.add(uuid);

            if (authenticated.contains(uuid)) {
                if (!isAllowedArea(player)) {
                    expelFromForbiddenArea(player, uuid);
                    continue;
                }
                PlayerRecord record = store.player(uuid);
                if (record != null && record.homeWorld != null) {
                    record.clearHome();
                    store.save();
                }
                continue;
            }

            Session session = sessions.get(uuid);
            if (session == null) {
                // 漏了 JOIN（例如插件在玩家进服后才启用）：补一个会话并重新发 challenge。
                onJoin(player);
                session = sessions.get(uuid);
                if (session == null) {
                    continue;
                }
            }
            if (session.firstSeenMs == 0) {
                session.firstSeenMs = nowMs;
            }
            if (nowMs - session.firstSeenMs > LOGIN_TIMEOUT_MS) {
                sessions.remove(uuid, session);
                player.kick(Component.text("[认证] 认证超时，请重新连接服务器。"));
                continue;
            }

            if (session.freezeLocation != null) {
                enforceFreeze(player, session);
            }

            if (session.stage == Stage.CHALLENGE) {
                trySendChallenge(player, session);
                if (nowMs - session.stageMs > CHALLENGE_TIMEOUT_MS) {
                    enterLogin(player, session);
                }
            } else if (session.stage == Stage.ISSUING_KEY && nowMs - session.stageMs > KEY_ACK_TIMEOUT_MS) {
                keyAckTimedOut(player, session);
            }
        }
        if (sessions.size() > online.size() + 16) {
            sessions.keySet().retainAll(online);
        }
    }

    /**
     * 等客户端在 minecraft:register 里声明可接收 challenge 通道后再发；Paper 的
     * {@link Player#sendPluginMessage} 会静默丢弃客户端尚未声明的通道。
     */
    private void trySendChallenge(Player player, Session session) {
        if (session.nonce != null) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(PaperProtocol.CHANNEL_CHALLENGE)) {
            return;
        }
        sendChallenge(player, session);
    }

    private void sendChallenge(Player player, Session session) {
        byte[] nonce = AuthCrypto.randomBytes(AuthCrypto.NONCE_BYTES);
        session.nonce = nonce;
        session.stage = Stage.CHALLENGE;
        session.stageMs = System.currentTimeMillis();
        try {
            player.sendPluginMessage(plugin, PaperProtocol.CHANNEL_CHALLENGE,
                    PaperProtocol.encodeChallenge(Base64.getEncoder().encodeToString(nonce), session.uuid.toString()));
        } catch (RuntimeException e) {
            LOGGER.warn("向 {} 发送认证 challenge 失败：{}", player.getName(), e.toString());
        }
    }

    private void enforceFreeze(Player player, Session session) {
        Location freeze = session.freezeLocation;
        Location current = player.getLocation();
        boolean sameWorld = current.getWorld() != null && current.getWorld().equals(freeze.getWorld());
        if (sameWorld && current.distanceSquared(freeze) < 1.0e-4
                && Math.abs(current.getYaw() - freeze.getYaw()) < 1.0e-3
                && Math.abs(current.getPitch() - freeze.getPitch()) < 1.0e-3) {
            return;
        }
        pluginTeleports.add(player.getUniqueId());
        try {
            player.teleport(freeze, PlayerTeleportEvent.TeleportCause.PLUGIN);
        } catch (RuntimeException e) {
            LOGGER.debug("冻结回拉 {} 失败：{}", player.getName(), e.toString());
        } finally {
            pluginTeleports.remove(player.getUniqueId());
        }
    }

    /** PlayerTeleportEvent 里调用：是否是本插件自己发起的传送（是则消费掉放行标记并返回 true）。 */
    public boolean consumePluginTeleport(Player player) {
        return player != null && pluginTeleports.remove(player.getUniqueId());
    }

    // ------------------------------------------------------------------
    // 网络载荷处理（PLAY 阶段）
    // ------------------------------------------------------------------

    public void onProof(Player player, String mac) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || authenticated.contains(player.getUniqueId())) {
            return;
        }
        session.clientPresent = true;
        if (mac == null || mac.isEmpty()) {
            LOGGER.info("{} 的 SMPAuth 客户端已应答，但没有本服缓存密钥", player.getName());
            if (session.stage == Stage.CHALLENGE) {
                enterLogin(player, session);
            }
            return;
        }
        // 3 秒 challenge 窗口超时后服务端会进入密码/等待管理员回退；客户端卡顿后补交的证明
        // 仍使用同一个 nonce。只要 nonce 还没被管理员放行/下发新密钥清除，就继续验签。
        if (session.nonce == null) {
            return;
        }
        PlayerRecord record = store.player(player.getUniqueId());
        boolean ok = false;
        if (record != null && record.clientKey != null && !attemptTracker.isLocked(player.getUniqueId())) {
            if (AuthCrypto.verifyProof(record.clientKey, session.nonce, player.getUniqueId(), mac)) {
                attemptTracker.reset(player.getUniqueId());
                ok = true;
            } else {
                attemptTracker.recordFailure(player.getUniqueId());
                LOGGER.info("进服后密钥验签未通过：{}", player.getUniqueId());
            }
        }
        if (ok) {
            completeAuth(player, session, "客户端密钥验证成功");
        } else if (session.stage == Stage.CHALLENGE) {
            enterLogin(player, session);
        }
    }

    public void onUnavailable(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || authenticated.contains(player.getUniqueId())) {
            return;
        }
        session.clientPresent = true;
        if (session.stage == Stage.CHALLENGE) {
            enterLogin(player, session);
        }
    }

    public void onKeyAck(Player player, long issueId) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || authenticated.contains(player.getUniqueId()) || session.stage != Stage.ISSUING_KEY
                || session.pendingKey == null || session.issueId != issueId) {
            return;
        }
        byte[] key = session.pendingKey;
        session.pendingKey = null;
        PlayerRecord record = store.playerOrCreate(player.getUniqueId(), player.getName());
        record.clientKey = Base64.getEncoder().encodeToString(key);
        store.save();
        completeAuth(player, session, session.passwordVerified
                ? "密码验证成功，客户端密钥已保存" : "客户端密钥已保存");
    }

    private void keyAckTimedOut(Player player, Session session) {
        session.pendingKey = null;
        session.nonce = null;
        boolean wasAdmin = session.approvedMode;
        session.approvedMode = false;
        PlayerRecord record = store.player(player.getUniqueId());
        if (session.passwordVerified) {
            session.passwordVerified = false;
            completeAuth(player, session, "密码验证成功");
            return;
        }
        if (wasAdmin && record != null && record.password != null) {
            completeAuth(player, session, "管理员已放行");
            return;
        }
        session.stage = Stage.SET_PASSWORD;
        session.stageMs = System.currentTimeMillis();
        PaperDialogs.openSetPassword(player, "客户端没有确认收到密钥。请改为设置密码完成认证。");
        say(player, "客户端没有确认收到密钥，请设置密码。");
    }

    private void enterLogin(Player player, Session session) {
        session.stageMs = System.currentTimeMillis();
        PlayerRecord record = store.player(player.getUniqueId());
        if (record != null && record.clientKey != null) {
            // 进服后的 challenge 没通过（没应答/没缓存/验签失败）：不再重发 challenge，直接走密码 / 管理员放行。
            long locked = attemptTracker.lockedSeconds(player.getUniqueId());
            if (locked > 0) {
                session.stage = Stage.WAITING_ADMIN;
                say(player, "尝试过于频繁，请 " + locked + " 秒后再试。若密钥缓存已丢失，请让管理员执行 /auth "
                        + player.getName() + " 放行。");
                return;
            }
            if (record.password != null) {
                session.stage = Stage.PASSWORD;
                PaperDialogs.openPassword(player, null);
                return;
            }
            session.stage = Stage.WAITING_ADMIN;
            say(player, "此账号绑定了客户端密钥，但本次登录未通过密钥验证。请使用原来的客户端，或让管理员执行 /auth "
                    + player.getName() + " 放行。");
            return;
        }
        if (record != null && record.password != null) {
            session.stage = Stage.PASSWORD;
            PaperDialogs.openPassword(player, null);
            return;
        }
        if (record != null && store.hasExternalBinding(player.getUniqueId())) {
            session.stage = Stage.WAITING_ADMIN;
            say(player, "此账号仅绑定了外部认证（MUA/正版），请使用外置登录/正版账号启动，或让管理员执行 /auth "
                    + player.getName() + " 放行。");
            return;
        }
        session.stage = Stage.INVITE;
        PaperDialogs.openInvite(player, record != null && record.inviteCode != null
                ? "请重新输入之前绑定到本账号的邀请码，以完成上次未完成的认证。"
                : null);
    }

    private void completeAuth(Player player, Session session, String reason) {
        UUID uuid = player.getUniqueId();
        authenticated.add(uuid);
        sessions.remove(uuid, session);
        PaperDialogs.clear(player);

        PlayerRecord record = store.playerOrCreate(uuid, player.getName());
        long now = System.currentTimeMillis();
        if (record.premium == null) {
            // 仅第一次成功认证时记录。premium-check=false 时完全跳过正版判定（纯离线服务器）。
            record.premium = settings.premiumCheck() && VerifiedAccountCheck.isVerified(
                    plugin.getServer().getOnlineMode(), uuid, player.getName());
        }
        if (record.firstAuthAt == null) {
            record.firstAuthAt = now;
        }
        record.lastAuthAt = now;
        record.name = player.getName();
        store.save();
        bindExternalIfPending(player, session);
        applyExternalSkin(player, session);

        LOGGER.info("{} 通过认证（premium={}，{}）", record.name, record.premium, reason);
        say(player, reason + "，认证成功。");
        if (!isAllowedArea(player)) {
            ensureAllowedHome(player);
        }
    }

    /**
     * 本次登录带外部认证且该外部账号尚未绑定到其他档案时，在认证成功后把
     * （provider, 外部 UUID）绑定到当前本地档案。绑定失败不影响已完成的认证。
     */
    private void bindExternalIfPending(Player player, Session session) {
        if (!session.externalVerified || !session.externalBindable
                || session.externalProvider == null || session.externalUuid == null) {
            return;
        }
        String provider = session.externalProvider.name();
        if (store.externalBinding(provider, session.externalUuid.toString()) != null) {
            return;
        }
        try {
            store.bindExternal(player.getUniqueId(), provider, session.externalUuid.toString());
            LOGGER.info("{} 已绑定外部账号 {}:{}", player.getName(), provider, session.externalUuid);
            say(player, "已绑定 " + session.externalProvider.label() + " 账号，之后可直接用外部认证登录。");
        } catch (AuthException e) {
            LOGGER.warn("{} 绑定外部账号 {}:{} 失败：{}", player.getName(), provider,
                    session.externalUuid, e.getMessage());
            say(player, "外部账号绑定失败：" + e.getMessage());
        }
    }

    /**
     * 外部认证成功且会话服务返回了已签名皮肤时，交给可选的 SkinsRestorer 集成保存并应用皮肤。
     * SkinsRestorer 未安装、未启用或调用失败都只记录日志，不影响认证。
     */
    private void applyExternalSkin(Player player, Session session) {
        if (!session.externalVerified || session.externalProvider == null
                || session.externalSkinValue == null || session.externalSkinSignature == null) {
            return;
        }
        Plugin skinsRestorer = plugin.getServer().getPluginManager().getPlugin("SkinsRestorer");
        if (skinsRestorer == null || !skinsRestorer.isEnabled()) {
            return;
        }
        try {
            ExternalSkinSync.apply(plugin, player.getUniqueId(), session.externalProvider,
                    session.externalSkinValue, session.externalSkinSignature);
        } catch (Throwable t) {
            LOGGER.warn("{} 的外部认证皮肤同步失败：{}", player.getName(), t.toString());
        }
    }

    // ------------------------------------------------------------------
    // 世界组范围
    // ------------------------------------------------------------------

    /** 玩家当前所在世界是否在其邀请码的权限范围内。 */
    public boolean isAllowedArea(Player player) {
        if (player == null || player.getWorld() == null) {
            return true;
        }
        List<String> allowed = store.playerAllowedGroups(player.getUniqueId());
        return worldGroups.isAllowed(player.getWorld().getName(), allowed);
    }

    private World firstAllowedWorld(Player player) {
        String name = worldGroups.firstWorld(store.playerAllowedGroups(player.getUniqueId()),
                worldName -> Bukkit.getWorld(worldName) != null);
        return name == null ? null : Bukkit.getWorld(name);
    }

    /** 把玩家送回其权限范围内第一个可用世界的出生点。 */
    private boolean enterAllowedGroup(Player player) {
        World world = firstAllowedWorld(player);
        if (world == null) {
            say(player, "你的邀请码没有任何可用的世界组，请联系管理员。");
            return false;
        }
        pluginTeleports.add(player.getUniqueId());
        try {
            return player.teleport(world.getSpawnLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        } catch (RuntimeException e) {
            LOGGER.warn("把 {} 送入世界 {} 失败：{}", player.getName(), world.getName(), e.toString());
            return false;
        } finally {
            pluginTeleports.remove(player.getUniqueId());
        }
    }

    /** 认证成功后的兜底：原地加入不再有传送；只有当前位置不在权限范围内才送到范围内第一个世界。 */
    private boolean ensureAllowedHome(Player player) {
        PlayerRecord record = store.player(player.getUniqueId());
        if (record != null && record.homeWorld != null) {
            record.clearHome();
            store.save();
        }
        if (isAllowedArea(player)) {
            return true;
        }
        if (enterAllowedGroup(player)) {
            return true;
        }
        say(player, "你的邀请码指定的世界组都不可用，请联系管理员。");
        return false;
    }

    /** 已认证玩家越出权限范围：节流后送回权限内世界（由 tick 与 PlayerChangedWorldEvent 调用）。 */
    public void expelFromForbiddenArea(Player player, UUID uuid) {
        long nowMs = System.currentTimeMillis();
        long last = forbiddenExpelledAt.getOrDefault(uuid, 0L);
        if (nowMs - last < 1000L) {
            return;
        }
        forbiddenExpelledAt.put(uuid, nowMs);
        if (isAllowedArea(player) || ensureAllowedHome(player)) {
            return;
        }
        say(player, "该世界组（" + worldGroups.describeWorld(player.getWorld().getName())
                + "）不在你邀请码的权限范围内，已传送回去。");
    }

    /** /hub：把已认证玩家传送到 settings.properties 的 hub-world（Bukkit 世界名）出生点。 */
    public int teleportToHub(Player player) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        String hub = settings.hubWorld();
        World world = Bukkit.getWorld(hub);
        if (world == null) {
            say(player, "大厅世界（" + hub + "）不可用，请联系管理员。");
            return 0;
        }
        boolean teleported;
        pluginTeleports.add(player.getUniqueId());
        try {
            teleported = player.teleport(world.getSpawnLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        } catch (RuntimeException e) {
            LOGGER.warn("把 {} 传送到大厅世界 {} 失败：{}", player.getName(), hub, e.toString());
            teleported = false;
        } finally {
            pluginTeleports.remove(player.getUniqueId());
        }
        if (!teleported) {
            say(player, "传送回大厅失败，请稍后再试。");
            return 0;
        }
        say(player, "已传送回大厅世界（" + hub + "）。");
        return 1;
    }

    // ------------------------------------------------------------------
    // 玩家命令
    // ------------------------------------------------------------------

    public int redeemInvite(Player player, String rawCode) {
        if (isAuthenticated(player)) {
            say(player, "你已通过认证，无需再使用邀请码。");
            return 0;
        }
        Session session = session(player);
        if (session.stage == Stage.ISSUING_KEY || session.stage == Stage.SET_PASSWORD) {
            say(player, "当前正在完成认证，请稍候。");
            return 0;
        }
        PlayerRecord existing = store.player(player.getUniqueId());
        if (session.externalAttempted && !session.externalVerified
                && (existing == null || !existing.hasCredential())) {
            say(player, "外部认证失败；首次回退到 SMPAuth 基础认证只能由管理员 /auth 放行，不能使用邀请码。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        if (existing != null && (existing.hasCredential() || store.hasExternalBinding(player.getUniqueId()))) {
            say(player, "你的账号已绑定，无需再使用邀请码。");
            return 0;
        }
        try {
            store.redeem(player.getUniqueId(), player.getName(), rawCode);
        } catch (AuthException e) {
            attemptTracker.recordFailure(session.uuid);
            say(player, "邀请码验证失败：" + e.getMessage());
            PaperDialogs.openInvite(player, "邀请码无效：" + e.getMessage());
            return 0;
        }
        attemptTracker.reset(player.getUniqueId());
        say(player, "邀请码验证成功。");
        if (session.externalVerified) {
            completeAuth(player, session, "外部认证成功（" + externalLabel(session) + "），邀请码已绑定");
            return 1;
        }
        if (session.clientPresent) {
            startKeyIssue(player, session, null, false);
            say(player, "正在下发客户端密钥…");
        } else {
            session.stage = Stage.SET_PASSWORD;
            session.stageMs = System.currentTimeMillis();
            PaperDialogs.openSetPassword(player, "邀请码验证成功。未检测到客户端，请设置密码以完成认证。");
        }
        return 1;
    }

    public int createInvite(Player player, int maxDepth, int maxCount, String groupsCsv) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            InviteCode created = store.createChild(player.getUniqueId(), maxDepth, maxCount, parseGroupsCsv(groupsCsv));
            say(player, "已创建邀请码 " + AuthCrypto.formatCode(created.code) + "（最大深度 " + created.maxDepth
                    + "，最大数量 " + created.maxCount + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    /** /invite 的默认行为：尽量按 [1,1] 创建子码，父码上限不够时夹取到上限。 */
    public int createDefaultInvite(Player player) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            InviteCode created = store.createChildDefault(player.getUniqueId(), null);
            say(player, "已创建邀请码 " + AuthCrypto.formatCode(created.code) + "（最大深度 " + created.maxDepth
                    + "，最大数量 " + created.maxCount + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    public String adminCreateInviteAs(String query, int maxDepth, int maxCount, String groupsCsv) {
        UUID ownerUuid;
        String ownerName;
        Player online = findOnlinePlayer(query);
        if (online != null) {
            ownerUuid = online.getUniqueId();
            ownerName = online.getName();
            if (!isAuthenticated(online)) {
                throw new AuthException("玩家 " + ownerName + " 尚未完成认证，不能创建邀请码");
            }
        } else {
            List<PlayerRecord> records = resolveRecords(query);
            if (records.isEmpty()) {
                throw new AuthException("找不到玩家档案或在线玩家：" + query);
            }
            if (records.size() > 1) {
                throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
            }
            PlayerRecord record = records.get(0);
            ownerUuid = UUID.fromString(record.uuid);
            if (!record.hasCredential() && !store.hasExternalBinding(ownerUuid)) {
                throw new AuthException("玩家 " + record.name + " 尚未完成认证，不能创建邀请码");
            }
            ownerName = record.name;
        }
        try {
            InviteCode created = store.createChild(ownerUuid, maxDepth, maxCount, AuthManager.parseGroupsCsv(groupsCsv));
            LOGGER.info("控制台/RCON 代 {}（{}）创建邀请码 {}（最大深度 {}，最大数量 {}，世界组 {}）",
                    ownerName, ownerUuid, AuthCrypto.formatCode(created.code), created.maxDepth, created.maxCount,
                    AuthStore.groupsLabel(created.allowedGroups));
            return "已代 " + ownerName + " 创建邀请码 " + AuthCrypto.formatCode(created.code)
                    + "（最大深度 " + created.maxDepth + "，最大数量 " + created.maxCount
                    + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。";
        } catch (AuthException e) {
            throw new AuthException("无法代 " + ownerName + " 创建邀请码：" + e.getMessage());
        }
    }

    public int createReusableInvite(Player player, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            List<String> groups = parseGroupsCsv(groupsCsv);
            InviteCode created = store.createReusableChild(player.getUniqueId(), maxDepth, maxCount, maxUses, groups);
            say(player, "已创建可复用邀请码 " + AuthCrypto.formatCode(created.code) + "（最大深度 " + created.maxDepth
                    + "，最大数量 " + created.maxCount + "，可兑换 " + (created.maxUses == null ? "不限次数" : created.maxUses + " 次")
                    + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups)
                    + "）。每次兑换会生成 " + AuthCrypto.formatCode(created.code) + "#1、" + AuthCrypto.formatCode(created.code)
                    + "#2… 等序号子码，兑换后可用 /auth code <码> 查看。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    public String adminCreateReusableAs(String query, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        UUID ownerUuid;
        String ownerName;
        Player online = findOnlinePlayer(query);
        if (online != null) {
            ownerUuid = online.getUniqueId();
            ownerName = online.getName();
            if (!isAuthenticated(online)) {
                throw new AuthException("玩家 " + ownerName + " 尚未完成认证，不能创建邀请码");
            }
        } else {
            List<PlayerRecord> records = resolveRecords(query);
            if (records.isEmpty()) {
                throw new AuthException("找不到玩家档案或在线玩家：" + query);
            }
            if (records.size() > 1) {
                throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
            }
            PlayerRecord record = records.get(0);
            ownerUuid = UUID.fromString(record.uuid);
            if (!record.hasCredential() && !store.hasExternalBinding(ownerUuid)) {
                throw new AuthException("玩家 " + record.name + " 尚未完成认证，不能创建邀请码");
            }
            ownerName = record.name;
        }
        try {
            List<String> groups = parseGroupsCsv(groupsCsv);
            InviteCode created = store.createReusableChild(ownerUuid, maxDepth, maxCount, maxUses, groups);
            LOGGER.info("控制台/RCON 代 {}（{}）创建可复用邀请码 {}（深度 {}，数量 {}，次数 {}，世界组 {}）",
                    ownerName, ownerUuid, AuthCrypto.formatCode(created.code), created.maxDepth, created.maxCount,
                    created.maxUses == null ? "不限" : created.maxUses, AuthStore.groupsLabel(created.allowedGroups));
            return "已代 " + ownerName + " 创建可复用邀请码 " + AuthCrypto.formatCode(created.code)
                    + "（最大深度 " + created.maxDepth + "，最大数量 " + created.maxCount + "，可兑换 "
                    + (created.maxUses == null ? "不限次数" : created.maxUses + " 次")
                    + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。";
        } catch (AuthException e) {
            throw new AuthException("无法代 " + ownerName + " 创建可复用邀请码：" + e.getMessage());
        }
    }

    public List<String> adminDescribeInvite(String rawCode) {
        List<String> lines = new ArrayList<>();
        InviteCode invite = store.invite(rawCode);
        if (invite == null) {
            lines.add("邀请码格式不正确或不存在：" + (rawCode == null ? "" : rawCode.trim())
                    + "（应为 12 位字母数字或可复用码的 前缀#序号）");
            return lines;
        }
        lines.add("邀请码 " + AuthStore.format(invite.code));
        lines.add("类型：" + (invite.base != null ? "可复用邀请码的序号子码（父码 "
                + AuthStore.format(invite.base) + "）" : invite.reusable ? "可复用邀请码" : invite.root ? "根邀请码" : "子邀请码"));
        lines.add("深度上限 " + invite.maxDepth + " / 数量上限 " + invite.maxCount + " / 剩余名额 " + invite.remaining);
        lines.add("权限范围（世界组）：" + AuthStore.groupsLabel(invite.allowedGroups));
        String status;
        if (invite.revoked) {
            status = "已撤销";
        } else if (invite.reusable) {
            status = "可兑换 " + (invite.maxUses == null ? "不限次数" : "共 " + invite.maxUses + " 次")
                    + "，已兑换 " + invite.uses + " 次";
        } else if (invite.owner == null) {
            status = "未使用";
        } else {
            status = "已被绑定（" + invite.ownerName + "，" + invite.owner + "）";
        }
        lines.add("状态：" + status);
        lines.add("创建者：" + (invite.creator == null ? "管理员/系统" : displayName(invite.creator))
                + " / 父码：" + (invite.parent == null ? "无" : AuthStore.format(invite.parent)));
        lines.add("创建时间 " + formatTime(invite.createdAt) + " / 兑换时间 " + formatTime(invite.redeemedAt));
        if (invite.reusable) {
            List<InviteCode> children = store.numberedChildren(invite.code);
            lines.add("已生成的序号子码 " + children.size() + " 个：");
            for (InviteCode child : children) {
                lines.add("  " + AuthStore.format(child.code) + "  "
                        + (child.revoked ? "已撤销" : child.owner == null ? "未使用" : "已被 " + child.ownerName + " 绑定"));
            }
        }
        if (invite.owner != null) {
            lines.add("持有者在线状态：" + onlineState(UUID.fromString(invite.owner)));
        }
        return lines;
    }

    public String adminSetAllowedGroups(String rawCode, String groupsCsv) {
        List<String> groups = parseGroupsCsv(groupsCsv);
        InviteCode invite = store.setAllowedGroups(rawCode, groups);
        return "已将邀请码 " + AuthStore.format(invite.code) + " 的权限范围设为："
                + AuthStore.groupsLabel(invite.allowedGroups) + "（对该码及其序号子码的持有者立即生效）。";
    }

    public String adminSetPlayerGroups(String query, String groupsCsv) {
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到玩家档案：" + query);
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
        }
        PlayerRecord record = records.get(0);
        // 先按邀请码保存时的规则归一化（不带命名空间补 minecraft:），否则 "default" 与存档里的
        // "minecraft:default" 比较会不相等。
        List<String> groups = AuthStore.normalizeGroups(parseGroupsCsv(groupsCsv));
        if (groups.isEmpty()) {
            store.setUnrestricted(UUID.fromString(record.uuid), true);
            return "已将 " + record.name + " 的权限范围设为：全部世界组。";
        }
        List<String> codeScope = store.playerAllowedGroups(UUID.fromString(record.uuid));
        if (codeScope != null && !codeScope.isEmpty()) {
            for (String group : groups) {
                if (!codeScope.contains(group)) {
                    throw new AuthException("世界组 " + group + " 不在该玩家邀请码的权限范围内（"
                            + String.join(", ", codeScope) + "）");
                }
            }
        }
        InviteCode invite = record.inviteCode == null ? null : store.plainInvite(record.inviteCode);
        if (invite == null) {
            throw new AuthException("该玩家没有邀请码，无法从邀请码继承范围；权限范围来自邀请码");
        }
        InviteCode base = store.inviteOrBase(invite.code);
        if (base != null) {
            store.setAllowedGroups(base.code, groups);
        }
        store.setUnrestricted(UUID.fromString(record.uuid), false);
        return "已将 " + record.name + " 所在邀请码的权限范围设为：" + String.join(", ", groups)
                + "（同一邀请码的其他序号持有者一并生效）。";
    }

    public InviteCode createReusableRoot(int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        return store.createReusableRoot(maxDepth, maxCount, maxUses, parseGroupsCsv(groupsCsv));
    }

    public static List<String> parseGroupsCsv(String csv) {
        if (csv == null || csv.isBlank() || "all".equalsIgnoreCase(csv.trim()) || "*".equals(csv.trim())) {
            return List.of();
        }
        return Arrays.asList(csv.split(","));
    }

    public int listInvites(Player player) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        List<InviteCode> invites = store.invitesCreatedBy(player.getUniqueId());
        if (invites.isEmpty()) {
            say(player, "你还没有创建过邀请码。");
            return 1;
        }
        say(player, "你创建的邀请码：");
        for (InviteCode invite : invites) {
            String line = AuthStore.describe(invite);
            if (invite.reusable && invite.revoked) {
                line = line.replace("已撤销", "已撤销（不再可兑换）");
            }
            say(player, "  " + line);
            if (invite.reusable) {
                for (InviteCode child : store.numberedChildren(invite.code)) {
                    say(player, "     └ " + AuthStore.describe(child));
                }
            }
        }
        return 1;
    }

    public int revokeInvite(Player player, String rawCode) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            store.revoke(player.getUniqueId(), rawCode);
            say(player, "已撤销邀请码 " + AuthCrypto.formatCode(AuthCrypto.normalizeCode(rawCode)) + "。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    public int inviteStatus(Player player) {
        PlayerRecord record = store.player(player.getUniqueId());
        if (record == null || record.inviteCode == null) {
            say(player, "你尚未绑定邀请码。");
        } else {
            InviteCode invite = store.invite(record.inviteCode);
            if (invite == null) {
                say(player, "绑定的邀请码记录缺失。");
            } else {
                say(player, "你绑定的邀请码：" + AuthStore.describe(invite));
            }
        }
        say(player, "命令：/invite <邀请码> 兑换；/invite 直接创建一张 [1,1] 子码（父码上限不足时夹取到上限）；/invite create [<深度> <数量> [<世界组,...>]] 指定额度创建；/invite multiple [<深度> <数量> <次数> [<世界组,...>]] 创建可复用码（每次兑换生成 前缀#序号）；/invite info 查看本账号绑定码；/invite list；/invite revoke <邀请码>。");
        return 1;
    }

    public List<String> adminDescribePlayer(String query) {
        List<String> lines = new ArrayList<>();
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            Player online = findOnlinePlayer(query);
            if (online != null) {
                lines.add("玩家 " + online.getName() + "（UUID " + online.getUniqueId()
                        + "）：在线，但尚无认证档案（" + onlineState(online.getUniqueId()) + "）。");
            } else {
                lines.add("未找到玩家档案或在线玩家：" + query);
            }
            return lines;
        }
        for (int i = 0; i < records.size(); i++) {
            PlayerRecord record = records.get(i);
            if (records.size() > 1) {
                lines.add("同名档案 " + (i + 1) + "/" + records.size() + "（可用 UUID 精确查询）");
            }
            lines.add("玩家 " + record.name + "（UUID " + record.uuid + "）");
            lines.add("在线状态：" + onlineState(UUID.fromString(record.uuid)));
            List<ExternalBinding> bindings = store.externalBindings(UUID.fromString(record.uuid));
            StringBuilder credentials = new StringBuilder();
            if (record.clientKey != null) {
                credentials.append("客户端密钥=有");
            }
            if (record.password != null) {
                if (credentials.length() > 0) {
                    credentials.append("，");
                }
                credentials.append("密码=有");
            }
            if (credentials.length() == 0) {
                credentials.append(bindings.isEmpty() ? "无凭据（尚未完成认证）" : "无离线凭据（已绑定外部认证）");
            }
            lines.add("凭据：" + credentials);
            if (bindings.isEmpty()) {
                lines.add("外部认证绑定：无");
            } else {
                for (ExternalBinding binding : bindings) {
                    lines.add("外部认证绑定：" + providerLabel(binding.provider) + " 账号 " + binding.externalUuid
                            + "（绑定时间 " + formatTime(binding.boundAt) + "）");
                }
            }
            String premium = record.premium == null
                    ? "未记录（尚未完成首次认证）"
                    : String.valueOf(record.premium) + (settings.premiumCheck() ? "" : "（正版判定已关闭）");
            lines.add("正版标记：" + premium);
            if (record.inviteCode == null) {
                lines.add("绑定邀请码：无（没有邀请额度）");
            } else {
                InviteCode invite = store.invite(record.inviteCode);
                lines.add("绑定邀请码：" + (invite == null
                        ? record.inviteCode + "（记录缺失）"
                        : AuthStore.describe(invite)));
            }
            List<String> scope = store.playerAllowedGroups(UUID.fromString(record.uuid));
            lines.add("权限范围（世界组）：" + AuthStore.groupsLabel(scope)
                    + (store.isUnrestricted(UUID.fromString(record.uuid)) ? "（管理员已授予全部权限）" : ""));
            lines.add("管理员放行：" + (record.approvedBy == null ? "无" : record.approvedBy));
            lines.add("时间：首次出现 " + formatTime(record.firstSeen)
                    + " / 首次认证 " + formatTime(record.firstAuthAt)
                    + " / 最近认证 " + formatTime(record.lastAuthAt));
        }
        return lines;
    }

    public String adminRaiseQuota(String query, int newMaxDepth, int newMaxCount) {
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到玩家档案：" + query + "（可先用 /auth info 查询）");
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
        }
        PlayerRecord record = records.get(0);
        InviteCode invite = store.adjustQuota(UUID.fromString(record.uuid), newMaxDepth, newMaxCount);
        return "已将 " + record.name + " 的邀请码 " + AuthCrypto.formatCode(invite.code)
                + " 上限提升为 深度 " + invite.maxDepth + " / 数量 " + invite.maxCount
                + "（剩余名额 " + invite.remaining + "）。";
    }

    private List<PlayerRecord> resolveRecords(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String trimmed = query.trim();
        try {
            UUID uuid = UUID.fromString(trimmed);
            PlayerRecord record = store.player(uuid);
            return record == null ? List.of() : List.of(record);
        } catch (IllegalArgumentException ignored) {
            return store.playersByName(trimmed);
        }
    }

    /** 邀请码来源玩家（子码的父码持有者）。 */
    private record Inviter(UUID uuid, String name) {
    }

    /**
     * 解析发码用的邀请人：显式指定优先；否则用执行者自己的邀请码；控制台/RCON 没有自己的码，必须指定。
     */
    private Inviter resolveInviter(CommandSender sender, String query) {
        if (query != null && !query.isBlank()) {
            return inviterByQuery(query.trim());
        }
        if (sender instanceof Player admin) {
            PlayerRecord record = store.player(admin.getUniqueId());
            if (record != null && record.inviteCode != null) {
                return new Inviter(admin.getUniqueId(), admin.getName());
            }
            throw new AuthException("你自己没有可用的邀请码，请指定邀请人：/auth <玩家> <邀请人>");
        }
        throw new AuthException("控制台/RCON 请指定邀请人：/auth <玩家> <邀请人>");
    }

    private Inviter inviterByQuery(String query) {
        Player online = findOnlinePlayer(query);
        if (online != null) {
            PlayerRecord record = store.player(online.getUniqueId());
            if (record == null || record.inviteCode == null) {
                throw new AuthException("玩家 " + online.getName() + " 没有可用的邀请码");
            }
            return new Inviter(online.getUniqueId(), online.getName());
        }
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到邀请人：" + query);
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定邀请人");
        }
        PlayerRecord record = records.get(0);
        if (record.inviteCode == null) {
            throw new AuthException("玩家 " + record.name + " 没有可用的邀请码");
        }
        return new Inviter(UUID.fromString(record.uuid), record.name);
    }

    /** 管理员显式授予一名玩家邀请码：从邀请人的码上创建子码并直接绑定给目标玩家。 */
    public String adminGrantInvite(String query, int maxDepth, int maxCount, String inviterQuery, CommandSender sender) {
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到玩家档案：" + query + "（玩家需先进入过服务器）");
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
        }
        PlayerRecord target = records.get(0);
        if (target.inviteCode != null) {
            throw new AuthException(target.name + " 已绑定邀请码 " + AuthCrypto.formatCode(target.inviteCode)
                    + "；提升额度请用 /auth quota");
        }
        Inviter inviter = resolveInviter(sender, inviterQuery);
        InviteCode granted = store.grantChild(inviter.uuid, UUID.fromString(target.uuid), maxDepth, maxCount, null);
        LOGGER.info("{} 从 {} 的邀请码授予 {} 邀请码 {}（深度 {}，数量 {}）",
                sender.getName(), inviter.name, target.name, AuthCrypto.formatCode(granted.code),
                granted.maxDepth, granted.maxCount);
        return "已从 " + inviter.name + " 的邀请码授予 " + target.name + " 邀请码 "
                + AuthCrypto.formatCode(granted.code) + "（深度 " + granted.maxDepth
                + " / 数量 " + granted.maxCount + "，剩余名额 " + granted.remaining + "）。";
    }

    private Player findOnlinePlayer(String query) {
        if (query == null) {
            return null;
        }
        String trimmed = query.trim();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(trimmed)
                    || player.getUniqueId().toString().equalsIgnoreCase(trimmed)) {
                return player;
            }
        }
        return null;
    }

    private String displayName(String uuidString) {
        PlayerRecord record = store.player(UUID.fromString(uuidString));
        return record == null ? uuidString : record.name + "（" + uuidString + "）";
    }

    private String onlineState(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online == null) {
            return "离线";
        }
        if (isAuthenticated(online)) {
            return "在线·已认证";
        }
        Session session = sessions.get(uuid);
        if (session != null) {
            return "在线·未认证（" + stageLabel(session.stage) + "）";
        }
        return "在线·未认证";
    }

    private static String stageLabel(Stage stage) {
        return switch (stage) {
            case CHALLENGE -> "等待客户端认证应答";
            case INVITE -> "等待输入邀请码";
            case PASSWORD -> "等待输入密码";
            case SET_PASSWORD -> "等待设置密码";
            case ISSUING_KEY -> "正在下发客户端密钥";
            case WAITING_ADMIN -> "等待管理员放行";
        };
    }

    private static String formatTime(Long epochMs) {
        return epochMs == null
                ? "无"
                : ADMIN_TIME.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()));
    }

    public int login(Player player, String password) {
        if (isAuthenticated(player)) {
            say(player, "你已通过认证。");
            return 0;
        }
        Session session = session(player);
        if (session.stage == Stage.ISSUING_KEY) {
            say(player, "正在下发客户端密钥，请稍候。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        PlayerRecord record = store.player(player.getUniqueId());
        if (record == null || record.password == null) {
            say(player, "此账号尚未设置密码。新玩家请使用邀请码，或让管理员执行 /auth 放行。");
            return 0;
        }
        if (!AuthCrypto.verifyPassword(password, record.password)) {
            attemptTracker.recordFailure(session.uuid);
            say(player, "密码错误。");
            session.stage = Stage.PASSWORD;
            session.stageMs = System.currentTimeMillis();
            PaperDialogs.openPassword(player, "密码错误，请重试。");
            return 0;
        }
        attemptTracker.reset(player.getUniqueId());
        session.passwordVerified = true;
        if (session.clientPresent && player.getListeningPluginChannels().contains(PaperProtocol.CHANNEL_KEY)) {
            startKeyIssue(player, session, null, false);
            say(player, "密码验证成功，正在下发客户端密钥…");
        } else {
            completeAuth(player, session, "密码验证成功");
        }
        return 1;
    }

    public int setPassword(Player player, String password) {
        if (isAuthenticated(player)) {
            String error = AuthCrypto.validatePassword(password);
            if (error != null) {
                say(player, error);
                return 0;
            }
            store.playerOrCreate(player.getUniqueId(), player.getName());
            store.setPassword(player.getUniqueId(), password);
            say(player, "密码已设置/更新，之后可用 /login <密码> 登录；原来的客户端密钥仍然有效。");
            return 1;
        }
        Session session = session(player);
        if (session.stage != Stage.SET_PASSWORD) {
            say(player, "当前不能设置密码：请先完成邀请码验证或等待管理员放行。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        String error = AuthCrypto.validatePassword(password);
        if (error != null) {
            say(player, error);
            PaperDialogs.openSetPassword(player, "密码不符合要求：" + error);
            return 0;
        }
        if (store.player(player.getUniqueId()) == null) {
            say(player, "玩家档案不存在，请重新使用邀请码或联系管理员。");
            return 0;
        }
        store.setPassword(player.getUniqueId(), password);
        attemptTracker.reset(player.getUniqueId());
        completeAuth(player, session, "密码设置成功");
        return 1;
    }

    // ------------------------------------------------------------------
    // 管理员操作
    // ------------------------------------------------------------------

    /**
     * 放行一名在线但未认证的玩家；返回给管理员看的反馈。
     *
     * <p>若该玩家档案里没有绑定邀请码，会先从邀请人的邀请码上创建一张 [1,1] 子码并直接绑定给他，
     * 让被放行者保有「只能再拉一人」的邀请能力。邀请人默认是执行命令的玩家自己；控制台/RCON
     * 或执行者自己没有可用邀请码时必须通过 {@code inviterQuery} 指定。解析失败不影响放行本身。</p>
     *
     * @param inviterQuery 指定的邀请人（玩家名或 UUID），可为 null
     */
    public String approve(Player target, CommandSender sender, String inviterQuery) {
        String name = target.getName();
        if (isAuthenticated(target)) {
            return name + " 已经通过认证。";
        }
        PlayerRecord record = store.playerOrCreate(target.getUniqueId(), name);
        String note = "";
        if (record.inviteCode == null) {
            try {
                Inviter inviter = resolveInviter(sender, inviterQuery);
                InviteCode granted = store.grantChild(inviter.uuid, target.getUniqueId(), 1, 1, null);
                LOGGER.info("{} 放行 {} 时从 {} 的邀请码创建并绑定 {}（深度 1，数量 1）",
                        sender.getName(), name, inviter.name, AuthCrypto.formatCode(granted.code));
                note = "；已从 " + inviter.name + " 的邀请码创建 " + AuthCrypto.formatCode(granted.code)
                        + "（深度 1 / 数量 1）并绑定给他";
            } catch (AuthException e) {
                note = "；未发放邀请码：" + e.getMessage();
            }
        }
        Session session = session(target);
        session.approvedBy = sender.getName();
        startApproved(target, session);
        return "已放行 " + name + note + "。";
    }

    private void startApproved(Player player, Session session) {
        session.nonce = null;
        PlayerRecord record = store.playerOrCreate(player.getUniqueId(), player.getName());
        if (session.approvedBy != null) {
            record.approvedBy = session.approvedBy;
        }
        store.save();
        if (session.externalVerified) {
            // 本次登录的外部认证（MUA/Mojang）已通过：管理员放行后直接完成认证并绑定该外部账号。
            // 不再下发客户端密钥或要求设置密码（客户端没有应答密钥时也不会卡在设置密码）。
            completeAuth(player, session, "管理员已放行（" + externalLabel(session) + "）");
            return;
        }
        if (session.clientPresent) {
            startKeyIssue(player, session, session.approvedBy, true);
            say(player, "管理员已放行，正在下发客户端密钥…");
        } else if (record.password != null) {
            completeAuth(player, session, "管理员已放行");
        } else {
            session.stage = Stage.SET_PASSWORD;
            session.stageMs = System.currentTimeMillis();
            PaperDialogs.openSetPassword(player, "管理员已放行。服务器未检测到客户端，请先设置密码以完成认证。");
            say(player, "管理员已放行，请设置密码后进入。");
        }
    }

    public InviteCode createRoot(int maxDepth, int maxCount) {
        return store.createRoot(maxDepth, maxCount);
    }

    public InviteCode createRoot(int maxDepth, int maxCount, String groupsCsv) {
        return store.createRoot(maxDepth, maxCount, parseGroupsCsv(groupsCsv));
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    public boolean isPending(Player player) {
        return player != null && !authenticated.contains(player.getUniqueId());
    }

    public boolean isAuthenticated(Player player) {
        return player != null && authenticated.contains(player.getUniqueId());
    }

    private Session session(Player player) {
        UUID uuid = player.getUniqueId();
        Session session = sessions.get(uuid);
        if (session == null) {
            session = new Session(uuid);
            session.firstSeenMs = System.currentTimeMillis();
            session.frozen = true;
            session.freezeLocation = player.getLocation().clone();
            sessions.put(uuid, session);
            enterLogin(player, session);
        }
        return session;
    }

    private void startKeyIssue(Player player, Session session, String approvedBy, boolean fromAdmin) {
        byte[] key = AuthCrypto.randomBytes(AuthCrypto.KEY_BYTES);
        long issueId = ThreadLocalRandom.current().nextLong();
        if (issueId == 0) {
            issueId = 1;
        }
        session.pendingKey = key;
        session.issueId = issueId;
        session.nonce = null;
        session.approvedMode = fromAdmin;
        session.approvedBy = approvedBy;
        session.stage = Stage.ISSUING_KEY;
        session.stageMs = System.currentTimeMillis();
        player.sendPluginMessage(plugin, PaperProtocol.CHANNEL_KEY, PaperProtocol.encodeKey(
                issueId, Base64.getEncoder().encodeToString(key), player.getUniqueId().toString()));
    }

    private boolean checkRate(Player player, Session session) {
        long now = System.currentTimeMillis();
        long locked = attemptTracker.lockedSeconds(player.getUniqueId());
        if (locked > 0) {
            say(player, "尝试过于频繁，请 " + locked + " 秒后再试。");
            return false;
        }
        if (now - session.lastAttemptMs < MIN_ATTEMPT_INTERVAL_MS) {
            say(player, "操作太快了，请稍后再试。");
            return false;
        }
        session.lastAttemptMs = now;
        return true;
    }

    private static void say(Player player, String message) {
        player.sendMessage(PaperChat.prefixed(message));
    }

    /**
     * 取玩家当前连接对应的 Netty channel（经 Paper 内部对象反射）；取不到时返回 null，
     * 由 {@link ExternalAuthResults} 按远端端口兜底。仅用于把登录阶段的外部认证结果绑定到
     * 同一条连接，不参与权限判断。
     */
    private static Object connectionChannelOf(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object packetListener = findFieldValue(handle, "connection");
            Object connection = packetListener == null ? null : findFieldValue(packetListener, "connection");
            return connection == null ? null : findFieldValue(connection, "channel");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object findFieldValue(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 继续找父类字段
            }
        }
        return null;
    }
}
