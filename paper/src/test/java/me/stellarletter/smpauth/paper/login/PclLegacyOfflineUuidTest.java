package me.stellarletter.smpauth.paper.login;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PclLegacyOfflineUuidTest {

    @Test
    void recognizesPclLegacyOfflineUuid() {
        UUID pclUuid = UUID.fromString("00000000-0000-3008-999a-5685d1457333");
        assertTrue(PclLegacyOfflineUuid.matches("sky_1024", pclUuid));
    }

    @Test
    void recognizesPclOfflineSkinVariant() {
        // PCL 离线皮肤只改 UUID 末 5 位，前缀与用户名长度字段不变。
        UUID skinUuid = UUID.fromString("00000000-0000-3008-999a-5685d1400000");
        assertTrue(PclLegacyOfflineUuid.matches("sky_1024", skinUuid));
        UUID otherLength = UUID.fromString("00000000-0000-3003-9000-000000000000");
        assertTrue(PclLegacyOfflineUuid.matches("abc", otherLength));
    }

    @Test
    void rejectsNormalAndStandardOfflineUuids() {
        assertFalse(PclLegacyOfflineUuid.matches(
                "sky_1024", UUID.fromString("47442dd1-36f4-43dc-b419-0b8585ed0468")));
        assertFalse(PclLegacyOfflineUuid.matches(
                "sky_1024", UUID.fromString("efa6214c-2194-3f29-907c-b0702ef043f9")));
    }

    @Test
    void rejectsWrongPrefixFixedDigitsOrLength() {
        assertFalse(PclLegacyOfflineUuid.matches(
                "sky_1024", UUID.fromString("00000000-0000-4008-999a-5685d1457333")));
        assertFalse(PclLegacyOfflineUuid.matches(
                "sky_1024", UUID.fromString("00000000-0000-3008-899a-5685d1457333")));
        assertFalse(PclLegacyOfflineUuid.matches(
                "sky", UUID.fromString("00000000-0000-3008-999a-5685d1457333")));
    }
}
