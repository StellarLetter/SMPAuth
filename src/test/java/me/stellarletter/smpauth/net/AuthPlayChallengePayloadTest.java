package me.stellarletter.smpauth.net;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 进服后（PLAY）挑战载荷必须与 Paper 侧 PaperProtocol.encodeChallenge 的字节格式一致：
 * 两个 STRING_UTF8（VarInt 字节长度 + UTF-8）字段，按 nonce、playerUuid 顺序。
 */
class AuthPlayChallengePayloadTest {

    private static final String UUID_TEXT = "00000000-0000-4000-8000-000000000001";

    private static byte[] bytes(ByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }

    @Test
    void codecMatchesPaperProtocolBytes() {
        AuthPlayChallengePayload payload = new AuthPlayChallengePayload("abc", UUID_TEXT);
        ByteBuf encoded = Unpooled.buffer();
        AuthPlayChallengePayload.STREAM_CODEC.encode(encoded, payload);

        ByteBuf expected = Unpooled.buffer();
        expected.writeByte(3).writeBytes("abc".getBytes(StandardCharsets.UTF_8));
        expected.writeByte(36).writeBytes(UUID_TEXT.getBytes(StandardCharsets.UTF_8));
        byte[] expectedBytes = bytes(expected);
        assertArrayEquals(expectedBytes, bytes(encoded));

        AuthPlayChallengePayload decoded = AuthPlayChallengePayload.STREAM_CODEC.decode(Unpooled.wrappedBuffer(expectedBytes));
        assertEquals(payload, decoded);
    }

    @Test
    void keyKeyAckAndProofCodecsMatchPaperProtocolBytes() {
        // Paper Protocol 期望：issueId=300 -> AC 02；key "a2V5" -> 04 + 4 字节；uuid -> 24 + 36 字节
        ByteBuf key = Unpooled.buffer();
        AuthKeyPayload.STREAM_CODEC.encode(key, new AuthKeyPayload(300L, "a2V5", UUID_TEXT));
        ByteBuf expectedKey = Unpooled.buffer();
        expectedKey.writeByte(0xAC).writeByte(0x02);
        expectedKey.writeByte(4).writeBytes("a2V5".getBytes(StandardCharsets.UTF_8));
        expectedKey.writeByte(36).writeBytes(UUID_TEXT.getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(bytes(expectedKey), bytes(key));

        ByteBuf ack = Unpooled.buffer();
        AuthKeyAckPayload.STREAM_CODEC.encode(ack, new AuthKeyAckPayload(300L));
        assertArrayEquals(new byte[]{(byte) 0xAC, 0x02}, bytes(ack));

        ByteBuf proof = Unpooled.buffer();
        AuthProofPayload.STREAM_CODEC.encode(proof, new AuthProofPayload(""));
        assertArrayEquals(new byte[]{0}, bytes(proof));
        ByteBuf proof2 = Unpooled.buffer();
        AuthProofPayload.STREAM_CODEC.encode(proof2, new AuthProofPayload("bWFj"));
        ByteBuf expectedProof = Unpooled.buffer();
        expectedProof.writeByte(4).writeBytes("bWFj".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(bytes(expectedProof), bytes(proof2));
    }

    @Test
    void usesPlayChannelDistinctFromLegacyChallenge() {
        assertEquals("smpauth:login_challenge", new AuthPlayChallengePayload("", UUID_TEXT).type().id().toString());
        assertEquals("smpauth:challenge", new AuthChallengePayload("", UUID_TEXT).type().id().toString());
        assertEquals("smpauth:proof", new AuthProofPayload("").type().id().toString());
        assertEquals("smpauth:key_ack", new AuthKeyAckPayload(1L).type().id().toString());
    }
}
