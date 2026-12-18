package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** 客户端 → 服务端：用本地缓存的密钥算出的 HMAC 证明（Base64）。 */
public record AuthProofPayload(String mac) implements CustomPacketPayload {

    public static final Type<AuthProofPayload> TYPE = new Type<>(SMPAuth.id("proof"));

    public static final StreamCodec<ByteBuf, AuthProofPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, AuthProofPayload::mac,
            AuthProofPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
