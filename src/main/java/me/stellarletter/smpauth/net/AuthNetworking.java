package me.stellarletter.smpauth.net;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

/** 注册客户端需要的自定义载荷类型（与 Paper 服务端的 PLAY 阶段协议对应）。 */
public final class AuthNetworking {

    private AuthNetworking() {
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.clientboundPlay().register(AuthPlayChallengePayload.TYPE, AuthPlayChallengePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(AuthKeyPayload.TYPE, AuthKeyPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(AuthProofPayload.TYPE, AuthProofPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(AuthKeyAckPayload.TYPE, AuthKeyAckPayload.STREAM_CODEC);
    }
}
