package me.stellarletter.smpauth.paper.login;

import org.junit.jupiter.api.Test;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用独立的“客户端侧”推导校验服务端 26.4 会话密钥交换实现。 */
class SessionKeyExchangeTest {

    private static final int PROTOCOL = 778;
    private static final String CLIENT_NAME = "TestPlayer";
    private static final byte[] FIXED_SALT = ByteBuffer.allocate(24)
            .putLong(3195254534265565831L)
            .putLong(8302438179253405948L)
            .putLong(6794457759077931664L)
            .array();

    @Test
    void serverAgreementMatchesIndependentClientDerivation() throws Exception {
        SecureRandom random = new SecureRandom();
        SessionKeyExchange.ServerHandshake handshake = SessionKeyExchange.generate(random);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("XDH");
        generator.initialize(NamedParameterSpec.X25519, random);
        KeyPair clientPair = generator.generateKeyPair();

        byte[] clientPublic = clientPair.getPublic().getEncoded();
        byte[] serverPublic = handshake.keyPair().getPublic().getEncoded();

        KeyAgreement clientKa = KeyAgreement.getInstance("XDH");
        clientKa.init(clientPair.getPrivate());
        clientKa.doPhase(handshake.keyPair().getPublic(), true);
        byte[] shared = clientKa.generateSecret();

        byte[] hkdfSalt = ByteBuffer.allocate(8 + FIXED_SALT.length)
                .putLong(handshake.salt()).put(FIXED_SALT).array();
        byte[] prk = hmac(hkdfSalt, shared);
        String authParams = "a=server;b=" + CLIENT_NAME;
        byte[] authKey = expand(prk, "authenticate;" + authParams, 32);
        byte[] integrityKey = expand(prk, "verify;" + authParams, 32);
        String connectionParams = authParams + ";protocol=" + PROTOCOL;
        byte[] clientToServer = expand(prk, "b_to_a;" + connectionParams, 16);
        byte[] serverToClient = expand(prk, "a_to_b;" + connectionParams, 16);

        ByteBuffer authInput = ByteBuffer.allocate(serverPublic.length + 1 + clientPublic.length);
        authInput.put(serverPublic).put((byte) 43).put(clientPublic);
        String expectedDigest = base32Hex(Arrays.copyOf(hmac(authKey, authInput.array()), 25));

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(integrityKey, "HmacSHA256"));
        mac.update(ByteBuffer.allocate(4).putInt(PROTOCOL).array());
        mac.update((byte) 43);
        mac.update(ByteBuffer.allocate(8).putLong(handshake.salt()).array());
        mac.update((byte) 43);
        mac.update((byte) 1);
        mac.update((byte) 43);
        mac.update("server".getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 43);
        mac.update(serverPublic);
        mac.update((byte) 43);
        mac.update(CLIENT_NAME.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 43);
        mac.update(clientPublic);
        byte[] signature = mac.doFinal();

        SessionKeyExchange.Agreement agreement = SessionKeyExchange.agree(handshake, clientPublic, CLIENT_NAME);
        assertEquals(expectedDigest, agreement.authDigest());
        assertTrue(agreement.verifySignature(signature, PROTOCOL));
        assertFalse(agreement.verifySignature(signature, PROTOCOL - 1));

        SessionKeyExchange.DerivedKeys serverKeys = agreement.deriveKeys(PROTOCOL);
        assertArrayEquals(clientToServer, serverKeys.clientToServerKey());
        assertArrayEquals(serverToClient, serverKeys.serverToClientKey());

        Random ivRandom = new Random(Arrays.hashCode(signature));
        byte[] serverToClientIv = new byte[16];
        byte[] clientToServerIv = new byte[16];
        ivRandom.nextBytes(serverToClientIv);
        ivRandom.nextBytes(clientToServerIv);
        assertArrayEquals(serverToClientIv, serverKeys.serverToClientIv());
        assertArrayEquals(clientToServerIv, serverKeys.clientToServerIv());
        assertEquals(40, expectedDigest.length());
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] expand(byte[] prk, String info, int length) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 1);
        return Arrays.copyOf(mac.doFinal(), length);
    }

    private static String base32Hex(byte[] data) {
        char[] alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUV".toCharArray();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i + 5 <= data.length; i += 5) {
            long group = 0;
            for (int j = 0; j < 5; j++) {
                group = (group << 8) | (data[i + j] & 0xFFL);
            }
            for (int shift = 35; shift >= 0; shift -= 5) {
                out.append(alphabet[(int) ((group >>> shift) & 31)]);
            }
        }
        return out.toString();
    }
}
