package me.stellarletter.smpauth.auth;

import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.data.AuthException;
import me.stellarletter.smpauth.data.AuthStore;
import me.stellarletter.smpauth.data.InviteCode;
import me.stellarletter.smpauth.data.PlayerRecord;
import me.stellarletter.smpauth.mixin.ServerCommonPacketListenerImplAccessor;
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
        /** 已请求传送到登录世界，等待跨组切换完成 */
        MOVING,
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
                } else {
                    PlayerRecord record = store.player(uuid);
                    if (record != null && record.homeWorld != null) {
                        record.clearHome();
                        store.save();
                    }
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
                if (session.stage == Stage.QUEUED) {
                    rememberHome(player);
                    if (loginWorld.teleportToLogin(player)) {
                        session.stage = Stage.MOVING;
                        session.stageTick = nowTick;
                    }
                } else if (session.stage == Stage.MOVING) {
                    if (nowTick - session.stageTick > 20 && loginWorld.teleportToLogin(player)) {
                        session.stageTick = nowTick;
                    }
                } else if (loginWorld.teleportToLogin(player)) {
                    // 不该出现在登录世界之外；拉回去
                    session.stage = Stage.MOVING;
                    session.stageTick = nowTick;
                    if (session.nonce != null) {
                        session.nonce = null;
                    }
                }
                continue;
            }

            loginWorld.enforce(player);

            switch (session.stage) {
                case QUEUED, MOVING -> enterLogin(player, session, nowTick);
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
     * 认证成功后的跨组传送：回到进入登录世界前记录的位置。
     * 目标世界不可用（被删/未加载/组已变）时退回主世界出生点并清掉失效记录。
     */
    private boolean returnHome(ServerPlayer player) {
        PlayerRecord record = store.player(player.getUUID());
        if (record != null && record.hasHome()) {
            Identifier dimension = Identifier.tryParse(record.homeWorld);
            ServerLevel level = dimension == null
                    ? null
                    : server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
            boolean groupMatches = level != null
                    && (record.homeGroup == null || record.homeGroup.equals(McWorld.groupOf(level).toString()));
            if (level != null && groupMatches && !LoginWorldService.GROUP_ID.equals(McWorld.groupOf(level))) {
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
            say(player, "原位置所在世界不可用，已改为返回主世界出生点。");
            record.clearHome();
            store.save();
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

    /**
     * /hub：把已认证玩家送到配置的大厅世界（{@code hub-world}）的出生点。
     * 不需要任何权限；未认证玩家仍受认证隔离限制，不能使用。
     */
    public int teleportToHub(ServerPlayer player) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        Identifier id = settings.hubWorld();
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null || LoginWorldService.GROUP_ID.equals(McWorld.groupOf(level))) {
            say(player, "大厅世界（" + id + "）不可用，请联系管理员。");
            return 0;
        }
        boolean teleported;
        try {
            teleported = player.teleport(McWorld.spawnTransition(level, player)) != null;
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("把 {} 传送到大厅世界 {} 失败：{}", player.getGameProfile().name(), id, e.toString());
            teleported = false;
        }
        if (!teleported) {
            say(player, "传送回大厅失败，请稍后再试。");
            return 0;
        }
        say(player, "已传送回大厅世界（" + id + "）。");
        return 1;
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
            say(player, "请稍候，正在把你送入登录世界。");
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

    public int createInvite(ServerPlayer player, int maxDepth, int maxCount) {
        if (!isAuthenticated(player)) {
            say(player, "请先完成认证。");
            return 0;
        }
        try {
            InviteCode created = store.createChild(player.getUUID(), maxDepth, maxCount);
            say(player, "已创建邀请码 " + AuthCrypto.formatCode(created.code) + "（最大深度 " + created.maxDepth
                    + "，最大数量 " + created.maxCount + "）。");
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
    public String adminCreateInviteAs(String query, int maxDepth, int maxCount) {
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
            InviteCode created = store.createChild(ownerUuid, maxDepth, maxCount);
            SMPAuth.LOGGER.info("控制台/RCON 代 {}（{}）创建邀请码 {}（最大深度 {}，最大数量 {}）",
                    ownerName, ownerUuid, AuthCrypto.formatCode(created.code), created.maxDepth, created.maxCount);
            return "已代 " + ownerName + " 创建邀请码 " + AuthCrypto.formatCode(created.code)
                    + "（最大深度 " + created.maxDepth + "，最大数量 " + created.maxCount + "）。";
        } catch (AuthException e) {
            throw new AuthException("无法代 " + ownerName + " 创建邀请码：" + e.getMessage());
        }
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
            say(player, "  " + AuthStore.describe(invite));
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
        say(player, "命令：/invite <邀请码> 兑换；/invite create [<深度> <数量>] 创建子码（不带参数时为 0 0）；/invite list；/invite revoke <邀请码>。");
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
            lines.add("管理员放行：" + (record.approvedBy == null ? "无" : record.approvedBy));
            lines.add("时间：首次出现 " + formatTime(record.firstSeen)
                    + " / 首次认证 " + formatTime(record.firstAuthAt)
                    + " / 最近认证 " + formatTime(record.lastAuthAt));
        }
        return lines;
    }

    /** 管理员查看某张邀请码的详细状态；query 为邀请码（可带连字符）。 */
    public List<String> adminDescribeInvite(String rawCode) {
        List<String> lines = new ArrayList<>();
        String normalized = AuthCrypto.normalizeCode(rawCode);
        if (normalized == null) {
            lines.add("邀请码格式不正确（应为 12 位字母数字，可带连字符）");
            return lines;
        }
        InviteCode invite = store.invite(normalized);
        if (invite == null) {
            lines.add("邀请码不存在：" + AuthCrypto.formatCode(normalized));
            return lines;
        }
        lines.add("邀请码 " + AuthCrypto.formatCode(invite.code));
        lines.add("类型：" + (invite.root ? "根邀请码" : "子邀请码"));
        lines.add("深度上限 " + invite.maxDepth + " / 数量上限 " + invite.maxCount + " / 剩余名额 " + invite.remaining);
        String status = invite.revoked ? "已撤销" : invite.owner == null ? "未使用" : "已被绑定";
        lines.add("状态：" + status + (invite.owner == null ? "" : "（" + invite.ownerName + "，" + invite.owner + "）"));
        lines.add("创建者：" + (invite.creator == null ? "管理员/系统" : displayName(invite.creator))
                + " / 父码：" + (invite.parent == null ? "无" : AuthCrypto.formatCode(invite.parent)));
        lines.add("创建时间 " + formatTime(invite.createdAt) + " / 兑换时间 " + formatTime(invite.redeemedAt));
        if (invite.owner != null) {
            lines.add("持有者在线状态：" + onlineState(UUID.fromString(invite.owner)));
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
            case MOVING -> "正在进入登录世界";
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
            say(player, "请稍候，正在把你送入登录世界。");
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
            say(player, "请稍候，正在把你送入登录世界。");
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
