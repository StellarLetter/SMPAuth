package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * 服务端 → 客户端：下发新的客户端密钥，客户端应保存并回执。
 * playerUuid 是服务端侧玩家 UUID，客户端用它作为缓存键的一部分。
 */
public record AuthKeyPayload(long issueId, String key, String playerUuid) implements CustomPacketPayload {

    public static final Type<AuthKeyPayload> TYPE = new Type<>(SMPAuth.id("key"));

    public static final StreamCodec<ByteBuf, AuthKeyPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG, AuthKeyPayload::issueId,
            ByteBufCodecs.STRING_UTF8, AuthKeyPayload::key,
            ByteBufCodecs.STRING_UTF8, AuthKeyPayload::playerUuid,
            AuthKeyPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
