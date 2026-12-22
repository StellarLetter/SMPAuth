package me.stellarletter.smpauth.net;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

/** 注册双向自定义载荷。客户端只需处理 challenge / key 两种 S2C 载荷。 */
public final class AuthNetworking {

    private AuthNetworking() {
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.clientboundPlay().register(AuthChallengePayload.TYPE, AuthChallengePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(AuthPlayChallengePayload.TYPE, AuthPlayChallengePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(AuthKeyPayload.TYPE, AuthKeyPayload.STREAM_CODEC);

        PayloadTypeRegistry.serverboundPlay().register(AuthProofPayload.TYPE, AuthProofPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(AuthUnavailablePayload.TYPE, AuthUnavailablePayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(AuthKeyAckPayload.TYPE, AuthKeyAckPayload.STREAM_CODEC);
    }
}
