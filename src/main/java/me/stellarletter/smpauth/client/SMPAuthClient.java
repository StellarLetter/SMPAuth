package me.stellarletter.smpauth.client;

import me.stellarletter.smpauth.SMPAuth;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.net.AuthKeyAckPayload;
import me.stellarletter.smpauth.net.AuthKeyPayload;
import me.stellarletter.smpauth.net.AuthNetworking;
import me.stellarletter.smpauth.net.AuthPlayChallengePayload;
import me.stellarletter.smpauth.net.AuthProofPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import java.util.Base64;
import java.util.UUID;

/**
 * SMPAuth 客户端：只做两件事——
 * <ol>
 *   <li>收到 Paper 服务端进服后的 {@code smpauth:login_challenge} 时，用本服务器 + 服务端侧玩家 UUID
 *       缓存的密钥算 HMAC 并回传；没有缓存则回空串，由服务端弹出密码对话框。</li>
 *   <li>收到新密钥时写入本地缓存并回执；服务端收到回执才算密钥生效。</li>
 * </ol>
 *
 * <p>输入邀请码/密码的界面完全由服务端下发的原版对话框提供，因此没有安装本模组的玩家也能认证。
 * 认证判定（邀请码、外部认证、冻结等）全部在 Paper 服务端完成。</p>
 */
public final class SMPAuthClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        AuthNetworking.registerPayloads();
        ClientPlayNetworking.registerGlobalReceiver(AuthPlayChallengePayload.TYPE, (payload, context) ->
                context.client().execute(() -> handlePlayChallenge(payload)));
        ClientPlayNetworking.registerGlobalReceiver(AuthKeyPayload.TYPE, (payload, context) ->
                context.client().execute(() -> handleKey(payload)));
    }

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

    private static void handleKey(AuthKeyPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = minecraft.getCurrentServer();
        if (server == null) {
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
}
