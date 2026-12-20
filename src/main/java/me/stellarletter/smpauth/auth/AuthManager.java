package me.stellarletter.smpauth.auth;

import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.data.AuthException;
import me.stellarletter.smpauth.data.AuthStore;
import me.stellarletter.smpauth.data.InviteCode;
import me.stellarletter.smpauth.data.PlayerRecord;
import me.stellarletter.smpauth.mixin.ServerCommonPacketListenerImplAccessor;
import dev.wroud.mc.worlds.manager.group.WorldGroup;
import dev.wroud.mc.worlds.manager.group.WorldKind;
import dev.wroud.mc.worlds.manager.group.WorldGroups;
import me.stellarletter.smpauth.net.AuthChallengePayload;
import me.stellarletter.smpauth.net.AuthKeyPayload;
import me.stellarletter.smpauth.ui.AuthChat;
import me.stellarletter.smpauth.ui.AuthDialogs;
import dev.wroud.mc.worlds.McWorld;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 认证会话状态机。全部在服务端线程执行。
 *
 * <p>关键不变量：</p>
 * <ul>
 *   <li>玩家的认证状态绑定到 TCP 连接对象（{@link Connection}），而不是只绑定 UUID：
 *       同一 UUID 的新连接不会继承旧连接的认证，跨世界组切换复用同一连接，状态保持。</li>
 *   <li>未认证玩家不在原世界行动：JOIN 后第一 tick 就会被送入登录世界，
 *       期间所有伤害、交互、聊天与非白名单命令都被拦截。</li>
 *   <li>邀请码绑定与凭据（客户端密钥/密码）都先落盘再放行；客户端密钥必须收到回执才算生效。</li>
 * </ul>
 */
public final class AuthManager {

    private static final int CHALLENGE_TIMEOUT_TICKS = 60;   // 3 秒
    private static final int KEY_ACK_TIMEOUT_TICKS = 200;    // 10 秒
    private static final long LOGIN_TIMEOUT_MS = 15L * 60_000L;
    private static final long MIN_ATTEMPT_INTERVAL_MS = 500L;
    private static final int MAX_FAILURES = 5;
    private static final long LOCK_MS = 60_000L;
    private static final DateTimeFormatter ADMIN_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private enum Stage {
        /** 还没被送进登录世界 */
        QUEUED,
        /** 已发送挑战 nonce，等待客户端证明/不可用回报 */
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
        final Connection connection;
        long firstSeenMs;
        Stage stage = Stage.QUEUED;
        int stageTick;
        byte[] nonce;
        byte[] pendingKey;
        long issueId;
        /** 管理员已批准，但玩家尚未进入登录世界 */
        boolean pendingApproval;
        /** 当前这次密钥下发来自管理员放行（用于超时后的降级判断） */
        boolean approvedMode;
        String approvedBy;
        int failures;
        long lastAttemptMs;
        long lockedUntilMs;

        Session(UUID uuid, Connection connection) {
            this.uuid = uuid;
            this.connection = connection;
        }
    }

    private final MinecraftServer server;
    private final AuthStore store;
    private final AuthSettings settings;
    private final LoginWorldService loginWorld;
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** UUID → 已通过认证的 TCP 连接 */
    private final Map<UUID, Connection> authenticated = new HashMap<>();
    /** 越权传送的节流时间（UUID → 上次传送的时间戳）。 */
    private final Map<UUID, Long> forbiddenExpelledAt = new HashMap<>();

    public AuthManager(MinecraftServer server) {
        this.server = server;
        java.nio.file.Path configDir = server.getServerDirectory().resolve("config").resolve(SMPAuth.MOD_ID);
        this.store = new AuthStore(configDir.resolve("data.json"));
        this.settings = AuthSettings.load(configDir.resolve(AuthSettings.FILE_NAME));
        this.loginWorld = new LoginWorldService(server);
    }

    public void start() {
        loginWorld.ensureSetup();
        SMPAuth.LOGGER.info("SMPAuth 已启动：玩家档案 {} 个，邀请码 {} 张，登录世界 {}，正版判定 {}",
                store.playerCount(), store.inviteCount(), LoginWorldService.WORLD_ID,
                settings.premiumCheck() ? "开启" : "关闭（premium 固定为 false）");
    }

    public void stop() {
        store.save();
        sessions.clear();
        authenticated.clear();
    }

    // ------------------------------------------------------------------
    // 生命周期与每 tick 驱动
    // ------------------------------------------------------------------

    public void onJoin(ServerPlayer player) {
        UUID uuid = player.getUUID();
        String name = player.getGameProfile().name();
        Connection conn = connectionOf(player);
        if (conn == null) {
            return;
        }

        // 禁止与在线玩家使用相同 ID（大小写不敏感比较名字，UUID 也检查）
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (other == player) {
                continue;
            }
            if (other.getUUID().equals(uuid) || other.getGameProfile().name().equalsIgnoreCase(name)) {
                SMPAuth.LOGGER.warn("拒绝 {} 登录：已有相同 ID 的玩家在线", name);
                player.connection.disconnect(Component.literal("[认证] 已有一名使用相同 ID 的玩家在线，禁止登录。"));
                return;
            }
        }

        Connection oldAuth = authenticated.get(uuid);
        if (oldAuth != null && oldAuth != conn) {
            authenticated.remove(uuid);
        }
        Session existingSession = sessions.get(uuid);
        if (existingSession == null || existingSession.connection != conn) {
            sessions.put(uuid, new Session(uuid, conn));
        }
    }

    public void onDisconnect(UUID uuid, Connection connection) {
        Connection authed = authenticated.get(uuid);
        if (authed == connection) {
            authenticated.remove(uuid);
        }
        Session s = sessions.get(uuid);
        if (s != null && s.connection == connection) {
            sessions.remove(uuid);
        }
    }

    public void tick() {
        int nowTick = server.getTickCount();
        long nowMs = System.currentTimeMillis();

        for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
            UUID uuid = player.getUUID();
            Connection conn = connectionOf(player);
            boolean authed = conn != null && authenticated.get(uuid) == conn;

            if (authed) {
                if (loginWorld.isLoginWorld(player)) {
                    returnHome(player);
                    continue;
                }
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
            if (session == null || session.connection != conn) {
                session = new Session(uuid, conn);
                session.firstSeenMs = nowMs;
                sessions.put(uuid, session);
            }
            if (session.firstSeenMs == 0) {
                session.firstSeenMs = nowMs;
            }
            if (nowMs - session.firstSeenMs > LOGIN_TIMEOUT_MS) {
                sessions.remove(uuid);
                player.connection.disconnect(Component.literal("[认证] 认证超时，请重新连接服务器。"));
                continue;
            }

            if (!loginWorld.isLoginWorld(player)) {
                // 未认证玩家不能在登录区域之外停留：立刻送入登录区域（含从登录区域被传送/切组出去的情况）。
                rememberHome(player);
                if (loginWorld.teleportToLogin(player)) {
                    if (session.nonce != null) {
                        session.nonce = null;
                    }
                }
                continue;
            }

            loginWorld.enforce(player);

            switch (session.stage) {
                case QUEUED -> enterLogin(player, session, nowTick);
                case CHALLENGE -> {
                    if (nowTick - session.stageTick > CHALLENGE_TIMEOUT_TICKS) {
                        challengeFailed(player, session, false);
                    }
                }
                case ISSUING_KEY -> {
                    if (nowTick - session.stageTick > KEY_ACK_TIMEOUT_TICKS) {
                        keyAckTimedOut(player, session);
                    }
                }
                default -> {
                }
            }
        }
    }

    /** 已认证玩家当前所在世界组不在权限范围内：立刻传送回去（统一走 returnHome 的权限内回退逻辑）。 */
    private void expelFromForbiddenArea(ServerPlayer player, UUID uuid) {
        long nowMs = System.currentTimeMillis();
        long last = forbiddenExpelledAt.getOrDefault(uuid, 0L);
        if (nowMs - last < 1000L) {
            return;
        }
        forbiddenExpelledAt.put(uuid, nowMs);
        if (returnHome(player) && !isAllowedArea(player)) {
            return;
        }
        String group = player.level() == null ? "?" : groupOf(player.level().dimension().identifier()).toString();
        say(player, "该世界组（" + group + "）不在你邀请码的权限范围内，已传送回去。");
    }
    private void enterLogin(ServerPlayer player, Session session, int nowTick) {
        session.stageTick = nowTick;
        if (session.pendingApproval) {
            session.pendingApproval = false;
            startApproved(player, session);
            return;
        }
        PlayerRecord record = store.player(player.getUUID());
        boolean client = ServerPlayNetworking.canSend(player, AuthChallengePayload.TYPE);

        if (record != null && record.clientKey != null && client) {
            byte[] nonce = AuthCrypto.randomBytes(AuthCrypto.NONCE_BYTES);
            session.nonce = nonce;
            session.stage = Stage.CHALLENGE;
            ServerPlayNetworking.send(player, new AuthChallengePayload(
                    Base64.getEncoder().encodeToString(nonce), player.getUUID().toString()));
            say(player, "正在验证客户端密钥…");
            return;
        }
        if (record != null && record.password != null) {
            session.stage = Stage.PASSWORD;
            AuthDialogs.openPassword(player, null);
            return;
        }
        if (record != null && record.clientKey != null) {
            session.stage = Stage.WAITING_ADMIN;
            say(player, "此账号绑定了客户端密钥，但当前未检测到已缓存密钥的客户端。请使用原来的客户端，或让管理员执行 /auth "
                    + player.getGameProfile().name() + " 放行。");
            return;
        }
        session.stage = Stage.INVITE;
        AuthDialogs.openInvite(player, record != null && record.inviteCode != null
                ? "请重新输入之前绑定到本账号的邀请码，以完成上次未完成的认证。"
                : null);
    }

    /**
     * 玩家刚加入服务器、尚未认证时：如果身份已有凭据（之前认证过），先把原位置记下来，
     * 供认证后传回；新玩家还没有凭据时没有可恢复的位置，认证后进入其权限范围内某个世界组的出生点。
     */
    public void onJoinPending(ServerPlayer player) {
        PlayerRecord record = store.player(player.getUUID());
        if (record != null && record.hasCredential() && player.level() != null) {
            PlayerRecord pending = store.playerOrCreate(player.getUUID(), player.getGameProfile().name());
            pending.homeGroup = groupOf(player.level().dimension().identifier()).toString();
            pending.homeWorld = player.level().dimension().identifier().toString();
            pending.homeX = player.getX();
            pending.homeY = player.getY();
            pending.homeZ = player.getZ();
            pending.homeYaw = player.getYRot();
            pending.homePitch = player.getXRot();
            store.save();
        }
    }

    /**
     * 把尚未认证的玩家送入登录区域（独立世界组 smpauth:login：空物品栏、冒险模式）。
     * 认证完成后传回原位置（新玩家则在权限范围内的世界组的出生点出生）。
     */
    public boolean enterLoginArea(ServerPlayer player) {
        if (loginWorld.isLoginWorld(player)) {
            return true;
        }
        if (loginWorld.isReady()) {
            return loginWorld.teleportToLogin(player);
        }
        // 登录世界暂未就绪（极少数启动窗口）：提醒后由 tick 继续尝试，玩家仍被未认证限制拦住。
        Session session = sessions.get(player.getUUID());
        if (session != null && session.stage != Stage.QUEUED) {
            say(player, "正在把你送入登录区域，请稍候…");
            session.stage = Stage.QUEUED;
        }
        return false;
    }

    /** 世界组 ID 的默认组回退：找不到组时返回默认组 minecraft:overworld。 */
    private Identifier groupOf(Identifier world) {
        dev.wroud.mc.worlds.McWorld worlds = McWorld.of(server);
        Identifier group = worlds.groupOf(world);
        return group != null ? group : WorldGroups.DEFAULT;
    }

    /** 玩家当前所在世界组是否在其邀请码的权限范围内。 */
    public boolean isAllowedArea(ServerPlayer player) {
        if (player == null || player.level() == null) {
            return true;
        }
        List<String> allowed = store.playerAllowedGroups(player.getUUID());
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        Identifier group = groupOf(player.level().dimension().identifier());
        return group != null && allowed.contains(group.toString());
    }

    /** 允许的世界组里“默认”的一个：按 Worlds 世界组顺序取第一个存在且可用的组。 */
    public WorldGroup firstAllowedGroup(ServerPlayer player) {
        List<String> allowed = store.playerAllowedGroups(player.getUUID());
        McWorld worlds = McWorld.of(server);
        if (allowed == null || allowed.isEmpty()) {
            WorldGroup group = worlds.group(McWorld.DEFAULT_GROUP);
            return group != null ? group : worlds.group(WorldGroups.DEFAULT);
        }
        for (String id : allowed) {
            Identifier groupId = Identifier.tryParse(id);
            if (groupId == null) {
                continue;
            }
            WorldGroup group = worlds.group(groupId);
            if (group != null && !group.isDeleted() && !group.members().isEmpty()) {
                return group;
            }
        }
        return null;
    }

    /** 把玩家送回其权限范围内某个 WorldGroup 的主世界出生点（新玩家认证后使用）。 */
    private boolean enterAllowedGroup(ServerPlayer player) {
        WorldGroup group = firstAllowedGroup(player);
        if (group == null) {
            say(player, "你的邀请码没有任何可用的世界组，请联系管理员。");
            return false;
        }
        try {
            Identifier main = group.main(WorldKind.OVERWORLD) != null ? group.main(WorldKind.OVERWORLD)
                    : group.members().isEmpty() ? null : group.members().iterator().next();
            if (main != null) {
                ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, main));
                if (level != null && player.teleport(McWorld.spawnTransition(level, player)) != null) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("把 {} 送入世界组 {} 失败：{}", player.getGameProfile().name(), group.id(), e.toString());
        }
        return false;
    }

    private void rememberHome(ServerPlayer player) {
        PlayerRecord record = store.playerOrCreate(player.getUUID(), player.getGameProfile().name());
        if (record.homeWorld != null) {
            return;
        }
        record.homeGroup = McWorld.groupOf(player).toString();
        record.homeWorld = player.level().dimension().identifier().toString();
        record.homeX = player.getX();
        record.homeY = player.getY();
        record.homeZ = player.getZ();
        record.homeYaw = player.getYRot();
        record.homePitch = player.getXRot();
        store.save();
    }

    /**
     * 认证成功后的跨组传送：
     * <ul>
     *   <li>有原位置记录且原组仍在权限范围内 → 传回原位置；</li>
     *   <li>原组不在权限范围内（或没有记录，如新玩家）→ 传送到权限内第一个世界组的出生点；</li>
     *   <li>权限范围内的世界组一个都没有 → 留在登录区域并提示联系管理员。</li>
     * </ul>
     */
    private boolean returnHome(ServerPlayer player) {
        PlayerRecord record = store.player(player.getUUID());
        List<String> allowed = store.playerAllowedGroups(player.getUUID());
        boolean scopeOpen = allowed == null || allowed.isEmpty();
        if (record != null && record.hasHome()) {
            Identifier dimension = Identifier.tryParse(record.homeWorld);
            ServerLevel level = dimension == null
                    ? null
                    : server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
            Identifier activeGroup = level == null ? null : McWorld.groupOf(level);
            boolean groupMatches = level != null
                    && (record.homeGroup == null || record.homeGroup.equals(String.valueOf(activeGroup)))
                    && !LoginWorldService.GROUP_ID.equals(activeGroup);
            boolean allowedHome = scopeOpen || (activeGroup != null && allowed.contains(activeGroup.toString()));
            if (groupMatches && allowedHome) {
                try {
                    TeleportTransition transition = new TeleportTransition(
                            level,
                            new Vec3(record.homeX, record.homeY, record.homeZ),
                            Vec3.ZERO,
                            record.homeYaw == null ? 0.0F : record.homeYaw,
                            record.homePitch == null ? 0.0F : record.homePitch,
                            TeleportTransition.DO_NOTHING);
                    if (player.teleport(transition) != null) {
                        return true;
                    }
                } catch (RuntimeException e) {
                    SMPAuth.LOGGER.warn("把 {} 传回原位置失败：{}", player.getGameProfile().name(), e.toString());
                }
            }
            record.clearHome();
            store.save();
        }
        if (!scopeOpen) {
            if (enterAllowedGroup(player)) {
                return true;
            }
            say(player, "你的邀请码指定的世界组都不可用，请联系管理员。");
            return false;
        }
        ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return false;
        }
        try {
            return player.teleport(McWorld.spawnTransition(overworld, player)) != null;
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("把 {} 传回主世界失败：{}", player.getGameProfile().name(), e.toString());
            return false;
        }
    }
    // ------------------------------------------------------------------
    // 网络载荷处理
    // ------------------------------------------------------------------

    public void onProof(ServerPlayer player, String mac) {
        Session session = sessions.get(player.getUUID());
        if (session == null || session.connection != connectionOf(player) || session.stage != Stage.CHALLENGE
                || session.nonce == null) {
            return;
        }
        PlayerRecord record = store.player(player.getUUID());
        if (record == null || record.clientKey == null) {
            return;
        }
        if (server.getTickCount() - session.stageTick > CHALLENGE_TIMEOUT_TICKS) {
            challengeFailed(player, session, false);
            return;
        }
        if (AuthCrypto.verifyProof(record.clientKey, session.nonce, player.getUUID(), mac)) {
            session.nonce = null;
            completeAuth(player, session, "客户端密钥验证成功");
        } else {
            challengeFailed(player, session, true);
        }
    }

    public void onUnavailable(ServerPlayer player, int protocolVersion) {
        Session session = sessions.get(player.getUUID());
        if (session == null || session.connection != connectionOf(player) || session.stage != Stage.CHALLENGE
                || session.nonce == null) {
            return;
        }
        if (protocolVersion != me.stellarletter.smpauth.net.AuthUnavailablePayload.PROTOCOL_VERSION) {
            return;
        }
        challengeFailed(player, session, false);
    }

    public void onKeyAck(ServerPlayer player, long issueId) {
        Session session = sessions.get(player.getUUID());
        if (session == null || session.connection != connectionOf(player) || session.stage != Stage.ISSUING_KEY
                || session.pendingKey == null || session.issueId != issueId) {
            return;
        }
        byte[] key = session.pendingKey;
        session.pendingKey = null;
        PlayerRecord record = store.playerOrCreate(player.getUUID(), player.getGameProfile().name());
        record.clientKey = Base64.getEncoder().encodeToString(key);
        store.save();
        completeAuth(player, session, "客户端密钥已保存");
    }

    private void challengeFailed(ServerPlayer player, Session session, boolean wrongProof) {
        session.nonce = null;
        PlayerRecord record = store.player(player.getUUID());
        if (record != null && record.password != null) {
            session.stage = Stage.PASSWORD;
            session.stageTick = server.getTickCount();
            AuthDialogs.openPassword(player, wrongProof
                    ? "客户端密钥不正确。请输入密码。"
                    : "未检测到客户端的密钥缓存。请输入密码。");
        } else {
            session.stage = Stage.WAITING_ADMIN;
            say(player, (wrongProof ? "客户端密钥不正确。" : "客户端密钥未响应。")
                    + "若密钥缓存已丢失，请让管理员执行 /auth " + player.getGameProfile().name() + " 放行。");
        }
    }

    private void keyAckTimedOut(ServerPlayer player, Session session) {
        session.pendingKey = null;
        session.nonce = null;
        boolean wasAdmin = session.approvedMode;
        session.approvedMode = false;
        PlayerRecord record = store.player(player.getUUID());
        if (wasAdmin && record != null && record.password != null) {
            completeAuth(player, session, "管理员已放行");
            return;
        }
        session.stage = Stage.SET_PASSWORD;
        session.stageTick = server.getTickCount();
        AuthDialogs.openSetPassword(player, "客户端没有确认收到密钥。请改为设置密码完成认证。");
        say(player, "客户端没有确认收到密钥，请设置密码。");
    }

    private void completeAuth(ServerPlayer player, Session session, String reason) {
        Connection conn = connectionOf(player);
        if (conn == null) {
            return;
        }
        UUID uuid = player.getUUID();
        authenticated.put(uuid, conn);
        sessions.remove(uuid);
        AuthDialogs.clear(player);

        PlayerRecord record = store.playerOrCreate(uuid, player.getGameProfile().name());
        long now = System.currentTimeMillis();
        if (record.premium == null) {
            // 仅第一次成功认证时记录。premium-check=false 时完全跳过正版判定（纯离线服务器）。
            // 开关打开时也不能只看 usesAuthentication()：ZstdNet 内置正版验证会把后端强制切到
            // 离线模式，但正版玩家仍携带真实 Mojang UUID（非离线 UUID）。
            record.premium = settings.premiumCheck() && VerifiedAccountCheck.isVerified(
                    server.usesAuthentication(), uuid, player.getGameProfile().name());
        }
        if (record.firstAuthAt == null) {
            record.firstAuthAt = now;
        }
        record.lastAuthAt = now;
        record.name = player.getGameProfile().name();
        store.save();

        SMPAuth.LOGGER.info("{} 通过认证（premium={}，{}）", record.name, record.premium, reason);
        say(player, reason + "，认证成功。");
        if (loginWorld.isLoginWorld(player)) {
            returnHome(player);
        }
    }

    // ------------------------------------------------------------------
    // 玩家命令
    // ------------------------------------------------------------------

    public int redeemInvite(ServerPlayer player, String rawCode) {
        if (isAuthenticated(player)) {
            say(player, "你已通过认证，无需再使用邀请码。");
            return 0;
        }
        Session session = session(player);
        if (!loginWorld.isLoginWorld(player)) {
            enterLoginArea(player);
            say(player, "请稍候，正在把你送入登录区域。");
            return 0;
        }
        if (session.stage == Stage.ISSUING_KEY || session.stage == Stage.SET_PASSWORD) {
            say(player, "当前正在完成认证，请稍候。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        PlayerRecord existing = store.player(player.getUUID());
        if (existing != null && existing.hasCredential()) {
            say(player, "你的账号已绑定，无需再使用邀请码。");
            return 0;
        }
        try {
            store.redeem(player.getUUID(), player.getGameProfile().name(), rawCode);
        } catch (AuthException e) {
            recordFailure(session);
            say(player, "邀请码验证失败：" + e.getMessage());
            AuthDialogs.openInvite(player, "邀请码无效：" + e.getMessage());
            return 0;
        }
        session.failures = 0;
        session.pendingApproval = false;
        say(player, "邀请码验证成功。");
        if (ServerPlayNetworking.canSend(player, AuthKeyPayload.TYPE)) {
            startKeyIssue(player, session, null, false);
            say(player, "正在下发客户端密钥…");
        } else {
            session.stage = Stage.SET_PASSWORD;
            session.stageTick = server.getTickCount();
            AuthDialogs.openSetPassword(player, "邀请码验证成功。未检测到客户端，请设置密码以完成认证。");
        }
        return 1;
    }

    public int createInvite(ServerPlayer player, int maxDepth, int maxCount, String groupsCsv) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            InviteCode created = store.createChild(player.getUUID(), maxDepth, maxCount, parseGroupsCsv(groupsCsv));
            say(player, "已创建邀请码 " + AuthCrypto.formatCode(created.code) + "（最大深度 " + created.maxDepth
                    + "，最大数量 " + created.maxCount + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    /**
     * 服务器控制台/RCON 执行 /invite-as 的实现：等效于目标玩家自己执行
     * {@code /invite create <maxDepth> <maxCount>}——走同一套额度检查与祖先链扣减，
     * 新码的创建者、父码都记为该玩家。
     *
     * <p>目标在线时要求当前连接已完成认证（与该玩家自己输入命令一致）；目标离线时按档案判断，
     * 只允许已完成过认证（已有凭据）的档案，同名多档案时要求改用 UUID。</p>
     */
    public String adminCreateInviteAs(String query, int maxDepth, int maxCount, String groupsCsv) {
        UUID ownerUuid;
        String ownerName;
        ServerPlayer online = findOnlinePlayer(query);
        if (online != null) {
            ownerUuid = online.getUUID();
            ownerName = online.getGameProfile().name();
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
            if (!record.hasCredential()) {
                throw new AuthException("玩家 " + record.name + " 尚未完成认证，不能创建邀请码");
            }
            ownerUuid = UUID.fromString(record.uuid);
            ownerName = record.name;
        }
        try {
            InviteCode created = store.createChild(ownerUuid, maxDepth, maxCount, AuthManager.parseGroupsCsv(groupsCsv));
            SMPAuth.LOGGER.info("控制台/RCON 代 {}（{}）创建邀请码 {}（最大深度 {}，最大数量 {}，世界组 {}）",
                    ownerName, ownerUuid, AuthCrypto.formatCode(created.code), created.maxDepth, created.maxCount,
                    AuthStore.groupsLabel(created.allowedGroups));
            return "已代 " + ownerName + " 创建邀请码 " + AuthCrypto.formatCode(created.code)
                    + "（最大深度 " + created.maxDepth + "，最大数量 " + created.maxCount
                    + "，世界组 " + AuthStore.groupsLabel(created.allowedGroups) + "）。";
        } catch (AuthException e) {
            throw new AuthException("无法代 " + ownerName + " 创建邀请码：" + e.getMessage());
        }
    }

    /** /invite multiple：创建可复用邀请码（每次兑换生成 前缀#序号 子码，共用这份额度与权限范围）。 */
    public int createReusableInvite(ServerPlayer player, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            List<String> groups = parseGroupsCsv(groupsCsv);
            InviteCode created = store.createReusableChild(player.getUUID(), maxDepth, maxCount, maxUses, groups);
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

    /** 控制台/RCON：/invite-multiple-as <玩家> [<深度> <数量> <次数> [<世界组>]]（代玩家创建可复用码）。 */
    public String adminCreateReusableAs(String query, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        UUID ownerUuid;
        String ownerName;
        ServerPlayer online = findOnlinePlayer(query);
        if (online != null) {
            ownerUuid = online.getUUID();
            ownerName = online.getGameProfile().name();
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
            if (!record.hasCredential()) {
                throw new AuthException("玩家 " + record.name + " 尚未完成认证，不能创建邀请码");
            }
            ownerUuid = UUID.fromString(record.uuid);
            ownerName = record.name;
        }
        try {
            List<String> groups = parseGroupsCsv(groupsCsv);
            InviteCode created = store.createReusableChild(ownerUuid, maxDepth, maxCount, maxUses, groups);
            SMPAuth.LOGGER.info("控制台/RCON 代 {}（{}）创建可复用邀请码 {}（深度 {}，数量 {}，次数 {}，世界组 {}）",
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

    /** 管理员设置邀请码的世界组权限范围（空 = 全部）；返回反馈文本。 */
    public String adminSetAllowedGroups(String rawCode, String groupsCsv) {
        List<String> groups = parseGroupsCsv(groupsCsv);
        InviteCode invite = store.setAllowedGroups(rawCode, groups);
        return "已将邀请码 " + AuthStore.format(invite.code) + " 的权限范围设为："
                + AuthStore.groupsLabel(invite.allowedGroups) + "（对该码及其序号子码的持有者立即生效）。";
    }

    /** 管理员设置玩家的权限范围（可为 全部，或该玩家当前邀请码范围内的子集）；返回反馈文本。 */
    public String adminSetPlayerGroups(String query, String groupsCsv) {
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到玩家档案：" + query);
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
        }
        PlayerRecord record = records.get(0);
        List<String> groups = parseGroupsCsv(groupsCsv);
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

    /** 控制台/RCON：/auth multi-root [<深度> <数量> <次数> [<世界组>]] 创建可复用根码。 */
    public InviteCode createReusableRoot(int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        return store.createReusableRoot(maxDepth, maxCount, maxUses, parseGroupsCsv(groupsCsv));
    }

    public static List<String> parseGroupsCsv(String csv) {
        if (csv == null || csv.isBlank() || "all".equalsIgnoreCase(csv.trim()) || "*".equals(csv.trim())) {
            return List.of();
        }
        return Arrays.asList(csv.split(","));
    }
    public int listInvites(ServerPlayer player) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        List<InviteCode> invites = store.invitesCreatedBy(player.getUUID());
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

    public int revokeInvite(ServerPlayer player, String rawCode) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            store.revoke(player.getUUID(), rawCode);
            say(player, "已撤销邀请码 " + AuthCrypto.formatCode(AuthCrypto.normalizeCode(rawCode)) + "。");
            return 1;
        } catch (AuthException e) {
            say(player, e.getMessage());
            return 0;
        }
    }

    public int inviteStatus(ServerPlayer player) {
        PlayerRecord record = store.player(player.getUUID());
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
        say(player, "命令：/invite <邀请码> 兑换；/invite create [<深度> <数量> [<世界组,...>]] 创建子码；/invite multiple [<深度> <数量> <次数> [<世界组,...>]] 创建可复用码（每次兑换生成 前缀#序号）；/invite list；/invite revoke <邀请码>。");
        return 1;
    }

    /**
     * 管理员查看玩家认证状态。query 可以是玩家名（忽略大小写，可能匹配多个旧档案）或 UUID。
     * 不输出客户端密钥/密码哈希本身，只显示是否已设置。
     */
    public List<String> adminDescribePlayer(String query) {
        List<String> lines = new ArrayList<>();
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            ServerPlayer online = findOnlinePlayer(query);
            if (online != null) {
                lines.add("玩家 " + online.getGameProfile().name() + "（UUID " + online.getUUID()
                        + "）：在线，但尚无认证档案（" + onlineState(online.getUUID()) + "）。");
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
                credentials.append("无凭据（尚未完成认证）");
            }
            lines.add("凭据：" + credentials);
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

    /**
     * 管理员提升玩家绑定邀请码的深度/数量上限；没有邀请码时授予并绑定一张个人根码。
     *
     * <p>个人根码属于“创建根邀请码”，按规则只能由服务器控制台/RCON 执行：
     * 游戏内 OP 只能提升玩家已有邀请码的上限，不能通过本命令给无码玩家授予新的根码。</p>
     */
    public String adminRaiseQuota(String query, int newMaxDepth, int newMaxCount, boolean consoleSource) {
        List<PlayerRecord> records = resolveRecords(query);
        if (records.isEmpty()) {
            throw new AuthException("找不到玩家档案：" + query + "（可先用 /auth info 查询）");
        }
        if (records.size() > 1) {
            throw new AuthException("匹配到多个同名档案，请改用 UUID 精确指定");
        }
        PlayerRecord record = records.get(0);
        boolean hadCode = record.inviteCode != null;
        if (!hadCode && !consoleSource) {
            throw new AuthException("该玩家还没有邀请码；个人根邀请码只能由服务器控制台或 RCON 创建");
        }
        InviteCode invite = store.adjustQuota(UUID.fromString(record.uuid), newMaxDepth, newMaxCount);
        if (!hadCode) {
            return "已为 " + record.name + " 授予个人邀请码 " + AuthCrypto.formatCode(invite.code)
                    + "（深度 " + invite.maxDepth + " / 数量 " + invite.maxCount
                    + "，剩余名额 " + invite.remaining + "）。";
        }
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

    private ServerPlayer findOnlinePlayer(String query) {
        if (query == null) {
            return null;
        }
        String trimmed = query.trim();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getGameProfile().name().equalsIgnoreCase(trimmed)
                    || player.getUUID().toString().equalsIgnoreCase(trimmed)) {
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
        ServerPlayer online = null;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getUUID().equals(uuid)) {
                online = player;
                break;
            }
        }
        if (online == null) {
            return "离线";
        }
        if (isAuthenticated(online)) {
            return "在线·已认证";
        }
        Session session = sessions.get(uuid);
        if (session != null && session.connection == connectionOf(online)) {
            return "在线·未认证（" + stageLabel(session.stage) + "）";
        }
        return "在线·未认证";
    }

    private static String stageLabel(Stage stage) {
        return switch (stage) {
            case QUEUED -> "排队等待进入登录世界";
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

    public int login(ServerPlayer player, String password) {
        if (isAuthenticated(player)) {
            say(player, "你已通过认证。");
            return 0;
        }
        Session session = session(player);
        if (!loginWorld.isLoginWorld(player)) {
            enterLoginArea(player);
            say(player, "请稍候，正在把你送入登录区域。");
            return 0;
        }
        if (session.stage == Stage.ISSUING_KEY) {
            say(player, "正在下发客户端密钥，请稍候。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        PlayerRecord record = store.player(player.getUUID());
        if (record == null || record.password == null) {
            say(player, "此账号尚未设置密码。新玩家请使用邀请码，或让管理员执行 /auth 放行。");
            return 0;
        }
        if (!AuthCrypto.verifyPassword(password, record.password)) {
            recordFailure(session);
            say(player, "密码错误。");
            session.stage = Stage.PASSWORD;
            session.stageTick = server.getTickCount();
            AuthDialogs.openPassword(player, "密码错误，请重试。");
            return 0;
        }
        session.failures = 0;
        completeAuth(player, session, "密码验证成功");
        return 1;
    }

    public int setPassword(ServerPlayer player, String password) {
        if (isAuthenticated(player)) {
            String error = AuthCrypto.validatePassword(password);
            if (error != null) {
                say(player, error);
                return 0;
            }
            store.playerOrCreate(player.getUUID(), player.getGameProfile().name());
            store.setPassword(player.getUUID(), password);
            say(player, "密码已设置/更新，之后可用 /login <密码> 登录；原来的客户端密钥仍然有效。");
            return 1;
        }
        Session session = session(player);
        if (session.stage != Stage.SET_PASSWORD) {
            say(player, "当前不能设置密码：请先完成邀请码验证或等待管理员放行。");
            return 0;
        }
        if (!loginWorld.isLoginWorld(player)) {
            enterLoginArea(player);
            say(player, "请稍候，正在把你送入登录区域。");
            return 0;
        }
        if (!checkRate(player, session)) {
            return 0;
        }
        String error = AuthCrypto.validatePassword(password);
        if (error != null) {
            say(player, error);
            AuthDialogs.openSetPassword(player, "密码不符合要求：" + error);
            return 0;
        }
        if (store.player(player.getUUID()) == null) {
            say(player, "玩家档案不存在，请重新使用邀请码或联系管理员。");
            return 0;
        }
        store.setPassword(player.getUUID(), password);
        session.failures = 0;
        completeAuth(player, session, "密码设置成功");
        return 1;
    }

    // ------------------------------------------------------------------
    // 管理员操作
    // ------------------------------------------------------------------

    /** 放行一名在线但未认证的玩家；返回给管理员看的反馈。 */
    public String approve(ServerPlayer target, String adminName) {
        String name = target.getGameProfile().name();
        if (isAuthenticated(target)) {
            return name + " 已经通过认证。";
        }
        Session session = session(target);
        session.approvedBy = adminName;
        if (!loginWorld.isLoginWorld(target)) {
            session.pendingApproval = true;
            return "已批准 " + name + "，待其进入登录世界后自动放行。";
        }
        startApproved(target, session);
        return "已放行 " + name + "。";
    }

    private void startApproved(ServerPlayer player, Session session) {
        session.nonce = null;
        PlayerRecord record = store.playerOrCreate(player.getUUID(), player.getGameProfile().name());
        if (session.approvedBy != null) {
            record.approvedBy = session.approvedBy;
        }
        store.save();
        if (ServerPlayNetworking.canSend(player, AuthKeyPayload.TYPE)) {
            startKeyIssue(player, session, session.approvedBy, true);
            say(player, "管理员已放行，正在下发客户端密钥…");
        } else if (record.password != null) {
            completeAuth(player, session, "管理员已放行");
        } else {
            session.stage = Stage.SET_PASSWORD;
            session.stageTick = server.getTickCount();
            AuthDialogs.openSetPassword(player, "管理员已放行。服务器未检测到客户端，请先设置密码以完成认证。");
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

    public boolean isPending(ServerPlayer player) {
        Connection conn = connectionOf(player);
        return conn == null || authenticated.get(player.getUUID()) != conn;
    }

    /**
     * 登录阶段（在原版“踢掉旧玩家”之前）调用：该身份是否已被别的在线连接占用。
     *
     * <p>除了在线玩家列表，还检查已认证表与会话表，覆盖“旧玩家正处在 Worlds 世界组切换的
     * 配置阶段、暂时不在玩家列表里”的窗口期。</p>
     */
    public boolean isIdentityInUse(UUID uuid, String name, Connection incoming) {
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            Connection otherConn = connectionOf(other);
            if (otherConn == incoming) {
                continue;
            }
            if (other.getUUID().equals(uuid)
                    || (name != null && other.getGameProfile().name().equalsIgnoreCase(name))) {
                return true;
            }
        }
        Connection authed = authenticated.get(uuid);
        if (authed != null) {
            if (authed == incoming || !authed.isConnected()) {
                if (authed != incoming) {
                    authenticated.remove(uuid);
                }
            } else {
                return true;
            }
        }
        Session session = sessions.get(uuid);
        if (session != null) {
            if (session.connection == incoming || session.connection == null || !session.connection.isConnected()) {
                if (session.connection != incoming) {
                    sessions.remove(uuid);
                }
            } else {
                return true;
            }
        }
        return false;
    }

    public boolean isAuthenticated(ServerPlayer player) {
        Connection conn = connectionOf(player);
        return conn != null && authenticated.get(player.getUUID()) == conn;
    }

    private Session session(ServerPlayer player) {
        Connection conn = connectionOf(player);
        Session session = sessions.get(player.getUUID());
        if (session == null || session.connection != conn) {
            session = new Session(player.getUUID(), conn);
            session.firstSeenMs = System.currentTimeMillis();
            sessions.put(player.getUUID(), session);
        }
        return session;
    }

    private void startKeyIssue(ServerPlayer player, Session session, String approvedBy, boolean fromAdmin) {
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
        session.stageTick = server.getTickCount();
        ServerPlayNetworking.send(player, new AuthKeyPayload(
                issueId, Base64.getEncoder().encodeToString(key), player.getUUID().toString()));
    }

    private boolean checkRate(ServerPlayer player, Session session) {
        long now = System.currentTimeMillis();
        if (now < session.lockedUntilMs) {
            long seconds = (session.lockedUntilMs - now + 999) / 1000;
            say(player, "尝试过于频繁，请 " + seconds + " 秒后再试。");
            return false;
        }
        if (now - session.lastAttemptMs < MIN_ATTEMPT_INTERVAL_MS) {
            say(player, "操作太快了，请稍后再试。");
            return false;
        }
        session.lastAttemptMs = now;
        return true;
    }

    private static void recordFailure(Session session) {
        session.failures++;
        if (session.failures >= MAX_FAILURES) {
            session.failures = 0;
            session.lockedUntilMs = System.currentTimeMillis() + LOCK_MS;
        }
    }

    private static void say(ServerPlayer player, String message) {
        player.sendSystemMessage(AuthChat.prefixed(message));
    }

    /** 通过访问器 mixin 拿到监听器底层的 TCP 连接对象。 */
    public static Connection connectionOf(ServerPlayer player) {
        if (player == null || player.connection == null) {
            return null;
        }
        return ((ServerCommonPacketListenerImplAccessor) (Object) player.connection).smpauth$getConnection();
    }
}
