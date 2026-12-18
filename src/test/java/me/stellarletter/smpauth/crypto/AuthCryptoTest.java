package me.stellarletter.smpauth.crypto;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthCryptoTest {

    @Test
    void inviteCodeFormatAndNormalization() {
        for (int i = 0; i < 200; i++) {
            String code = AuthCrypto.newInviteCode();
            assertEquals(12, code.length());
            String formatted = AuthCrypto.formatCode(code);
            assertEquals(14, formatted.length());
            assertEquals(code, AuthCrypto.normalizeCode(formatted));
            assertEquals(code, AuthCrypto.normalizeCode(" " + formatted.toLowerCase() + " "));
        }
        assertNull(AuthCrypto.normalizeCode("short"));
        assertNull(AuthCrypto.normalizeCode("ABCD-EFGH-IJKL")); // I/L 不在字符表内
        assertNull(AuthCrypto.normalizeCode("ABCD-EFGH-IJK0")); // 0 不在字符表内
    }

    @Test
    void passwordHashRoundTrip() {
        String hash = AuthCrypto.hashPassword("correct horse"); // 空格本身合法？校验器会拒绝，但哈希函数本身可用
        assertTrue(hash.startsWith("pbkdf2-sha256$"));
        assertTrue(AuthCrypto.verifyPassword("correct horse", hash));
        assertFalse(AuthCrypto.verifyPassword("wrong horse", hash));
        String hash2 = AuthCrypto.hashPassword("correct horse");
        assertNotEquals(hash, hash2); // 每次盐不同
        assertTrue(AuthCrypto.verifyPassword("correct horse", hash2));
        assertFalse(AuthCrypto.verifyPassword("x", "garbage"));
    }

    @Test
    void passwordValidation() {
        assertNull(AuthCrypto.validatePassword("abc12345"));
        assertNull(AuthCrypto.validatePassword("P@ssw0rd!~"));
        assertNotNull(AuthCrypto.validatePassword("short"));
        assertNotNull(AuthCrypto.validatePassword("has space 123"));
        assertNotNull(AuthCrypto.validatePassword("quote\"12345"));
        assertNotNull(AuthCrypto.validatePassword("single'12345"));
        assertNotNull(AuthCrypto.validatePassword("back\\slash123"));
        assertNotNull(AuthCrypto.validatePassword("中文密码123456"));
        assertNotNull(AuthCrypto.validatePassword("a".repeat(65)));
    }

    @Test
    void proofRoundTripAndBinding() {
        String key = AuthCrypto.newClientKey();
        byte[] nonce = AuthCrypto.randomBytes(AuthCrypto.NONCE_BYTES);
        UUID uuid = UUID.randomUUID();
        String mac = AuthCrypto.proof(key, nonce, uuid);
        assertTrue(AuthCrypto.verifyProof(key, nonce, uuid, mac));
        assertFalse(AuthCrypto.verifyProof(key, nonce, UUID.randomUUID(), mac));
        assertFalse(AuthCrypto.verifyProof(AuthCrypto.newClientKey(), nonce, uuid, mac));
        byte[] otherNonce = AuthCrypto.randomBytes(AuthCrypto.NONCE_BYTES);
        assertFalse(AuthCrypto.verifyProof(key, otherNonce, uuid, mac));
        assertFalse(AuthCrypto.verifyProof(key, nonce, uuid, "not-base64!"));
        // 协议文档里的算法：HMAC-SHA256(key, nonce || '|' || uuid)
        byte[] decodedKey = Base64.getDecoder().decode(key);
        assertEquals(32, decodedKey.length);
    }
}
