package me.stellarletter.smpauth.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VerifiedAccountCheckTest {

    private static UUID offlineId(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void onlineModeIsAlwaysVerified() {
        UUID offline = offlineId("Notch");
        assertTrue(VerifiedAccountCheck.isVerified(true, offline, "Notch"));
    }

    @Test
    void offlineUuidInOfflineModeIsNotVerified() {
        UUID offline = offlineId("ExamplePlayer");
        assertFalse(VerifiedAccountCheck.isVerified(false, offline, "ExamplePlayer"));
    }

    @Test
    void nonOfflineUuidInOfflineModeIsVerified() {
        // ZstdNet 内置验证 / 代理转发：后端被强制离线，但正版档案带真实 Mojang UUID（v4），不等于离线 UUID（v3）
        UUID premium = UUID.fromString("00000000-0000-4000-8000-000000000001");
        assertTrue(VerifiedAccountCheck.isVerified(false, premium, "ExamplePlayer"));
        assertNotEquals(offlineId("ExamplePlayer"), premium);
    }

    @Test
    void sameUuidDifferentNameIsNotOfflineIdentity() {
        // 换名后，离线 UUID 会随名字变化；真实正版 UUID 不会等于任何“离线 UUID”
        UUID premium = UUID.fromString("00000000-0000-4000-8000-000000000001");
        assertTrue(VerifiedAccountCheck.isVerified(false, premium, "SomeOtherName"));
    }

    @Test
    void nullInputsAreNotVerified() {
        assertFalse(VerifiedAccountCheck.isVerified(false, null, "x"));
        assertFalse(VerifiedAccountCheck.isVerified(false, UUID.randomUUID(), null));
    }
}
