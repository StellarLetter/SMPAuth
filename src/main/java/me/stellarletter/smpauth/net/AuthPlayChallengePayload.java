package me.stellarletter.smpauth.net;

import me.stellarletter.smpauth.SMPAuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * PLAY 阶段（进服后）的密钥挑战，供 Paper 服务端使用：Paper 没有 Fabric 的登录期查询，
 * 玩家 JOIN 后服务端在 PLAY 阶段用 {@code smpauth:login_challenge} 通道发送 nonce 与服务端侧
 * 玩家 UUID；客户端用同一套 HMAC 证明应答。
 *
 * <p>字节格式与 Fabric 登录期查询载荷、旧版 PLAY {@link AuthChallengePayload} 相同
 * （两个 {@code STRING_UTF8} 字段，按顺序 nonce、playerUuid），但通道名不同，避免与登录期查询混淆。
 * Paper 插件按同样的 VarInt/UTF-8 格式编码（见 paper 侧 PaperProtocol）。</p>
 *
 * <p>应答复用 {@link AuthProofPayload}（{@code smpauth:proof}，mac 字符串；空串 = 无缓存密钥），
 * 由 Paper 服务端在 PLAY 阶段接收。Fabric 服务端不使用本载荷。</p>
 */
public record AuthPlayChallengePayload(String nonce, String playerUuid) implements CustomPacketPayload {

    public static final Type<AuthPlayChallengePayload> TYPE = new Type<>(SMPAuth.id("login_challenge"));

    public static final StreamCodec<ByteBuf, AuthPlayChallengePayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, AuthPlayChallengePayload::nonce,
            ByteBufCodecs.STRING_UTF8, AuthPlayChallengePayload::playerUuid,
            AuthPlayChallengePayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
