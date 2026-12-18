package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * 服务端 → 客户端：请用缓存的密钥对 nonce 做 HMAC 证明。
 *
 * <p>playerUuid 是“服务端侧”的玩家 UUID。离线模式服务器上的 UUID 由名字派生，
 * 可能与客户端启动器提供的本地 UUID 不同；证明与密钥缓存都以服务端下发的这个 UUID 为准。</p>
 */
public record AuthChallengePayload(String nonce, String playerUuid) implements CustomPacketPayload {

    public static final Type<AuthChallengePayload> TYPE = new Type<>(SMPAuth.id("challenge"));

    public static final StreamCodec<ByteBuf, AuthChallengePayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, AuthChallengePayload::nonce,
            ByteBufCodecs.STRING_UTF8, AuthChallengePayload::playerUuid,
            AuthChallengePayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
