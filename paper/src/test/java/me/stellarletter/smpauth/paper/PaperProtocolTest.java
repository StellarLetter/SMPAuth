package me.stellarletter.smpauth.paper;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 校验 Paper 插件消息的字节格式与 Fabric StreamCodec（VAR_LONG + STRING_UTF8）一致。
 */
class PaperProtocolTest {

    private static final String UUID_TEXT = "00000000-0000-4000-8000-000000000001";

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int pos = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, pos, part.length);
            pos += part.length;
        }
        return out;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void challengeUsesTwoLengthPrefixedUtfStrings() {
        byte[] encoded = PaperProtocol.encodeChallenge("abc", UUID_TEXT);
        byte[] expected = concat(new byte[]{3}, ascii("abc"), new byte[]{36}, ascii(UUID_TEXT));
        assertArrayEquals(expected, encoded);
        assertEquals(new PaperProtocol.Challenge("abc", UUID_TEXT), PaperProtocol.decodeChallenge(encoded));
    }

    @Test
    void emptyProofIsSingleZeroByte() {
        assertArrayEquals(new byte[]{0}, PaperProtocol.encodeProof(""));
        assertEquals("", PaperProtocol.decodeProof(new byte[]{0}));
        assertArrayEquals(new byte[]{0}, PaperProtocol.encodeProof(null));
        assertEquals("bWFj", PaperProtocol.decodeProof(PaperProtocol.encodeProof("bWFj")));
    }

    @Test
    void keyUsesVarLongIssueIdAndTwoUtfStrings() {
        // issueId 300 -> VarLong 0xAC 0x02；key "a2V5"（4 字节）-> 04 + bytes；uuid -> 0x24 + 36 bytes
        byte[] encoded = PaperProtocol.encodeKey(300L, "a2V5", UUID_TEXT);
        byte[] expected = concat(new byte[]{(byte) 0xAC, 0x02, 4}, ascii("a2V5"),
                new byte[]{36}, ascii(UUID_TEXT));
        assertArrayEquals(expected, encoded);
        assertEquals(new PaperProtocol.Key(300L, "a2V5", UUID_TEXT), PaperProtocol.decodeKey(encoded));
    }

    @Test
    void keyRoundTripsExtremeIssueIdsAndMultiByteUtf8() {
        for (long issueId : new long[]{0L, 1L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 1L << 40}) {
            byte[] encoded = PaperProtocol.encodeKey(issueId, "密钥", UUID_TEXT);
            assertEquals(new PaperProtocol.Key(issueId, "密钥", UUID_TEXT), PaperProtocol.decodeKey(encoded));
            assertArrayEquals(PaperProtocol.encodeKeyAck(issueId), PaperProtocol.encodeKeyAck(issueId));
            assertEquals(issueId, PaperProtocol.decodeKeyAck(PaperProtocol.encodeKeyAck(issueId)));
        }
    }

    @Test
    void keyAckIsVarLongOnly() {
        assertArrayEquals(new byte[]{1}, PaperProtocol.encodeKeyAck(1L));
        assertArrayEquals(new byte[]{(byte) 0xAC, 0x02}, PaperProtocol.encodeKeyAck(300L));
        assertArrayEquals(new byte[]{0}, PaperProtocol.encodeKeyAck(0L));
        assertEquals(-1L, PaperProtocol.decodeKeyAck(PaperProtocol.encodeKeyAck(-1L)));
    }

    @Test
    void unavailableRoundTripsVarInt() {
        byte[] encoded = PaperProtocol.encodeUnavailable(1);
        assertArrayEquals(new byte[]{1}, encoded);
        assertEquals(1, PaperProtocol.decodeUnavailable(encoded));
    }

    @Test
    void malformedPayloadsAreRejected() {
        assertThrows(PaperProtocol.ProtocolException.class, () -> PaperProtocol.decodeProof(new byte[]{5, 'a'}));
        assertThrows(PaperProtocol.ProtocolException.class, () -> PaperProtocol.decodeProof(new byte[]{1, 'a', 'b'}));
        assertThrows(PaperProtocol.ProtocolException.class, () -> PaperProtocol.decodeKeyAck(new byte[]{(byte) 0x80}));
        assertThrows(PaperProtocol.ProtocolException.class, () -> PaperProtocol.decodeKey(null));
        assertThrows(PaperProtocol.ProtocolException.class, () -> PaperProtocol.decodeChallenge(new byte[]{0}));
    }
}
