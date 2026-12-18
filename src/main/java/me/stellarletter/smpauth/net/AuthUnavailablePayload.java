package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** 客户端 → 服务端：客户端安装了组件，但本服务器没有缓存的密钥。 */
public record AuthUnavailablePayload(int protocolVersion) implements CustomPacketPayload {

    public static final int PROTOCOL_VERSION = 1;

    public static final Type<AuthUnavailablePayload> TYPE = new Type<>(SMPAuth.id("unavailable"));

    public static final StreamCodec<ByteBuf, AuthUnavailablePayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, AuthUnavailablePayload::protocolVersion,
            AuthUnavailablePayload::new
    );

    public static AuthUnavailablePayload current() {
        return new AuthUnavailablePayload(PROTOCOL_VERSION);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
