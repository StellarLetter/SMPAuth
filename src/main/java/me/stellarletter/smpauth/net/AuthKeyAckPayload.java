package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** 客户端 → 服务端：密钥已经写入本地缓存。 */
public record AuthKeyAckPayload(long issueId) implements CustomPacketPayload {

    public static final Type<AuthKeyAckPayload> TYPE = new Type<>(SMPAuth.id("key_ack"));

    public static final StreamCodec<ByteBuf, AuthKeyAckPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, AuthKeyAckPayload::issueId,
            AuthKeyAckPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
