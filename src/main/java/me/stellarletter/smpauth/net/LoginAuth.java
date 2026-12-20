package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.AuthRuntime;
import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.auth.AuthManager;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import net.fabricmc.fabric.api.networking.v1.LoginPacketSender;
import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking;
import net.fabricmc.fabric.api.networking.v1.context.PacketContext;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 登录阶段的客户端密钥挑战（Fabric 登录查询通道，客户端不需要装 Fabric API）。
 *
 * <p>已绑定本地密钥的玩家在进入世界前就完成挑战-应答，服务端把通过结果记在连接对象上；
 * JOIN 时若该连接已通过就直接认证，不再经过登录世界中转。未装 mod、无缓存、验签失败、
 * 超时都不拒绝登录，只是退回“进世界后就地拦截，输入密码/邀请码或等待管理员放行”。</p>
 *
 * <p>验签失败计入该玩家档案的失败次数与 60 秒锁定（与游戏内 /login 共用同一套锁定）；
 * 锁定期间即使证明正确也不会无缝登录。</p>
 *
 * <p>协议：</p>
 * <ul>
 *   <li>S2C {@code smpauth:login_challenge}：nonce（Base64 32 字节）+ 服务端侧玩家 UUID 字符串；
 *       3 秒内没有应答按未通过继续。</li>
 *   <li>C2S {@code smpauth:login_proof}：mac（Base64；HMAC-SHA256(key, nonce||'|'||uuid)）。</li>
 *   <li>C2S {@code smpauth:login_unavailable}：无数据；客户端没有该服缓存密钥时发送。</li>
 * </ul>
 */
public final class LoginAuth {

    public static final Identifier REQUEST = SMPAuth.id("login_challenge");
    public static final Identifier PROOF = SMPAuth.id("login_proof");
    public static final Identifier UNAVAILABLE = SMPAuth.id("login_unavailable");

    private static final long TIMEOUT_MS = 3000L;

    private static final class Attempt {
        final Connection connection;
        final UUID uuid;
        final byte[] nonce;
        final CompletableFuture<Boolean> result = new CompletableFuture<>();

        Attempt(Connection connection, UUID uuid, byte[] nonce) {
            this.connection = connection;
            this.uuid = uuid;
            this.nonce = nonce;
        }
    }

    private static final Map<Connection, Attempt> PENDING = new ConcurrentHashMap<>();
    private static final Map<Connection, UUID> VERIFIED = new ConcurrentHashMap<>();

    private LoginAuth() {
    }

    public static void init() {
        ServerLoginConnectionEvents.QUERY_START.register(LoginAuth::onQueryStart);
        ServerLoginConnectionEvents.DISCONNECT.register((handler, server) -> {
            Connection connection = connectionOf(handler);
            if (connection != null) {
                Attempt attempt = PENDING.remove(connection);
                if (attempt != null) {
                    attempt.result.complete(Boolean.FALSE);
                }
                VERIFIED.remove(connection);
            }
        });
        ServerLoginNetworking.registerGlobalReceiver(PROOF, LoginAuth::onProof);
            }

    private static void onQueryStart(ServerLoginPacketListenerImpl handler, MinecraftServer server,
                                     LoginPacketSender sender, ServerLoginNetworking.LoginSynchronizer synchronizer) {
        if (AuthRuntime.get(server) == null) {
            return;
        }
        PacketContext context = PacketContext.get();
        com.mojang.authlib.GameProfile profile = context == null ? null : context.get(PacketContext.GAME_PROFILE);
        if (profile == null || profile.id() == null) {
            return;
        }
        Connection connection = connectionOf(handler);
        if (connection == null) {
            return;
        }
        UUID uuid = profile.id();
        byte[] nonce = AuthCrypto.randomBytes(AuthCrypto.NONCE_BYTES);
        Attempt attempt = new Attempt(connection, uuid, nonce);
        PENDING.put(connection, attempt);
        attempt.result.completeOnTimeout(Boolean.FALSE, TIMEOUT_MS, TimeUnit.MILLISECONDS);
        synchronizer.waitFor(attempt.result);

        FriendlyByteBuf payload = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        payload.writeUtf(Base64.getEncoder().encodeToString(nonce));
        payload.writeUtf(uuid.toString());
        sender.sendPacket(REQUEST, payload);
    }

    private static void onProof(MinecraftServer server, ServerLoginPacketListenerImpl handler, boolean understood,
                                FriendlyByteBuf buf, ServerLoginNetworking.LoginSynchronizer synchronizer,
                                PacketSender sender) {
        Connection connection = connectionOf(handler);
        Attempt attempt = connection == null ? null : PENDING.remove(connection);
        if (attempt == null) {
            return;
        }
        if (!understood) {
            attempt.result.complete(Boolean.FALSE);
            return;
        }
        String mac;
        try {
            mac = buf.readUtf();
        } catch (RuntimeException e) {
            attempt.result.complete(Boolean.FALSE);
            return;
        }
        if (mac.isEmpty()) {
            attempt.result.complete(Boolean.FALSE);
            return;
        }
        server.execute(() -> {
            AuthManager manager = AuthRuntime.get(server);
            boolean ok = false;
            if (manager != null) {
                try {
                    ok = manager.verifyLoginProof(attempt.uuid, attempt.nonce, mac);
                } catch (RuntimeException e) {
                    SMPAuth.LOGGER.warn("处理登录期认证证明失败：{}", e.toString());
                }
            }
            if (ok) {
                VERIFIED.put(attempt.connection, attempt.uuid);
            }
            attempt.result.complete(ok);
        });
    }

    /** JOIN 时调用：这条连接在登录阶段是否已为 uuid 完成密钥挑战；读后即清除（一次性）。 */
    public static boolean takeVerified(Connection connection, UUID uuid) {
        if (connection == null) {
            return false;
        }
        UUID verified = VERIFIED.remove(connection);
        return verified != null && verified.equals(uuid);
    }

    public static int pendingCount() {
        return PENDING.size();
    }

    private static Connection connectionOf(ServerLoginPacketListenerImpl handler) {
        try {
            return handler.getPacketContext().orElse(PacketContext.CONNECTION, null);
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("读取登录连接上下文失败，按未认证处理：{}", e.toString());
            return null;
        }
    }
}