package me.stellarletter.smpauth.client;

import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.net.AuthChallengePayload;
import me.stellarletter.smpauth.net.AuthKeyAckPayload;
import me.stellarletter.smpauth.net.AuthPlayChallengePayload;
import me.stellarletter.smpauth.net.AuthKeyPayload;
import me.stellarletter.smpauth.net.AuthProofPayload;
import me.stellarletter.smpauth.net.AuthUnavailablePayload;
import me.stellarletter.smpauth.net.LoginAuth;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.FriendlyByteBuf;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import io.netty.channel.ChannelFutureListener;

import java.util.Base64;
import java.util.UUID;

/**
 * 客户端只做两件事：
 * <ol>
 *   <li>收到挑战时，用本服务器 + 服务端侧玩家 UUID 缓存的密钥算 HMAC 并回传；没有缓存则告知服务端“不可用”，
 *       由服务端弹出密码/邀请码输入框（原版 Dialog）。</li>
 *   <li>收到新密钥时写入本地缓存，并回执；服务端收到回执才算密钥生效。</li>
 * </ol>
 * 输入邀请码/密码的界面完全由服务端下发的原版对话框提供，因此没有安装本 mod 的玩家也能认证。
 *
 * <p><b>注意：</b>证明里的 UUID 必须使用服务端在载荷里下发的 playerUuid，
 * 不能使用客户端登录档案里的本地 UUID —— 离线模式服务器上的 UUID 由名字派生，
 * 两者通常不一致。</p>
 */
public final class SMPAuthClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        // 登录阶段（QUERY_START）的密钥挑战应答；必须与服务端发送请求使用同一个 channel。
        ClientLoginNetworking.registerGlobalReceiver(LoginAuth.REQUEST, SMPAuthClient::handleLoginChallenge);
        ClientPlayNetworking.registerGlobalReceiver(AuthChallengePayload.TYPE, (payload, context) ->
                context.client().execute(() -> handleChallenge(payload)));
        // Paper 服务端：进服（PLAY）后的 challenge，通道 smpauth:login_challenge；应答走 smpauth:proof。
        ClientPlayNetworking.registerGlobalReceiver(AuthPlayChallengePayload.TYPE, (payload, context) ->
                context.client().execute(() -> handlePlayChallenge(payload)));
        ClientPlayNetworking.registerGlobalReceiver(AuthKeyPayload.TYPE, (payload, context) ->
                context.client().execute(() -> handleKey(payload)));
    }

    /**
     * Paper 进服后的 challenge：用服务器地址 + 服务端侧 UUID 的缓存密钥算 HMAC 并回 {@code smpauth:proof}；
     * 没有该服缓存/载荷非法时回空串（Paper 按无缓存处理，随后弹密码/邀请码对话框）。
     */
    private static void handlePlayChallenge(AuthPlayChallengePayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
            return;
        }
        UUID playerUuid;
        byte[] nonce;
        try {
            playerUuid = UUID.fromString(payload.playerUuid());
            nonce = Base64.getDecoder().decode(payload.nonce());
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("进服后认证挑战格式无效：{}", e.toString());
            ClientPlayNetworking.send(new AuthProofPayload(""));
            return;
        }
        String key = ClientKeyStore.get(server.ip, playerUuid);
        if (key == null) {
            ClientPlayNetworking.send(new AuthProofPayload(""));
            return;
        }
        try {
            ClientPlayNetworking.send(new AuthProofPayload(AuthCrypto.proof(key, nonce, playerUuid)));
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("处理进服后认证挑战失败：{}", e.toString());
            ClientPlayNetworking.send(new AuthProofPayload(""));
        }
    }

    private static void handleChallenge(AuthChallengePayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
            return;
        }
        UUID playerUuid;
        byte[] nonce;
        try {
            playerUuid = UUID.fromString(payload.playerUuid());
            nonce = Base64.getDecoder().decode(payload.nonce());
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("认证挑战格式无效：{}", e.toString());
            ClientPlayNetworking.send(AuthUnavailablePayload.current());
            return;
        }
        String key = ClientKeyStore.get(server.ip, playerUuid);
        if (key == null) {
            ClientPlayNetworking.send(AuthUnavailablePayload.current());
            return;
        }
        try {
            ClientPlayNetworking.send(new AuthProofPayload(AuthCrypto.proof(key, nonce, playerUuid)));
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("处理认证挑战失败：{}", e.toString());
            ClientPlayNetworking.send(AuthUnavailablePayload.current());
        }
    }

    private static void handleKey(AuthKeyPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
            // 拿不到服务器地址就不回执，服务端超时后会改为要求设置密码
            return;
        }
        UUID playerUuid;
        try {
            playerUuid = UUID.fromString(payload.playerUuid());
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("密钥载荷中的玩家 UUID 无效：{}", e.toString());
            return;
        }
        if (ClientKeyStore.put(server.ip, playerUuid, payload.key())) {
            ClientPlayNetworking.send(new AuthKeyAckPayload(payload.issueId()));
        }
    }

    /** 登录阶段（QUERY_START）的客户端密钥挑战：优先回证明；没有该服缓存密钥时回“不可用”。 */
    private static CompletableFuture<FriendlyByteBuf> handleLoginChallenge(Minecraft minecraft,
                                                                           ClientHandshakePacketListenerImpl listener,
                                                                           FriendlyByteBuf buf,
                                                                           Consumer<ChannelFutureListener> listener2) {
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
            // 登录阶段还没有 ClientPacketListener，getCurrentServer() 为 null；握手监听器里保存了这次连接的 ServerData。
            try {
                server = ((me.stellarletter.smpauth.mixin.ClientHandshakePacketListenerImplAccessor) listener)
                        .smpauth$getServerData();
            } catch (RuntimeException e) {
                server = null;
            }
        }
        String nonce;
        String uuidString;
        try {
            nonce = buf.readUtf();
            uuidString = buf.readUtf();
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(emptyLoginResponse());
        }
        if (server == null) {
            return CompletableFuture.completedFuture(emptyLoginResponse());
        }
        UUID playerUuid;
        byte[] nonceBytes;
        try {
            playerUuid = UUID.fromString(uuidString);
            nonceBytes = Base64.getDecoder().decode(nonce);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(emptyLoginResponse());
        }
        String key = ClientKeyStore.get(server.ip, playerUuid);
        if (key == null) {
            return CompletableFuture.completedFuture(emptyLoginResponse());
        }
        try {
            FriendlyByteBuf out = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            out.writeUtf(AuthCrypto.proof(key, nonceBytes, playerUuid));
            return CompletableFuture.completedFuture(out);
        } catch (RuntimeException e) {
            SMPAuth.LOGGER.warn("计算登录期认证证明失败：{}", e.toString());
            return CompletableFuture.completedFuture(emptyLoginResponse());
        }
    }

    private static FriendlyByteBuf emptyLoginResponse() {
        FriendlyByteBuf out = new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        out.writeUtf("");
        return out;
    }
}
