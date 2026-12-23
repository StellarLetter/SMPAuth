package me.stellarletter.smpauth.paper.login;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.XECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Random;

/**
 * Minecraft 26.4 登录阶段的 X25519 会话密钥交换（服务端实现）。
 *
 * <p>仅用于验证通过外置登录（MUA / Mojang）进入的客户端：客户端用原版 26.4 的
 * {@code joinServer} 证明账号，服务端用同一 digest 查询 hasJoined。加密是否启用由
 * {@link ExternalAuthPacketListener} 决定；本类只负责协议里的密钥协商与摘要。</p>
 */
final class SessionKeyExchange {

    static final String SERVER_NAME = "server";
    private static final byte SEPARATOR = 43;
    private static final byte[] FIXED_SALT = ByteBuffer.allocate(24)
            .putLong(3195254534265565831L)
            .putLong(8302438179253405948L)
            .putLong(6794457759077931664L)
            .array();
    private static final char[] BASE32_HEX = "0123456789ABCDEFGHIJKLMNOPQRSTUV".toCharArray();

    private SessionKeyExchange() {
    }

    record ServerHandshake(KeyPair keyPair, long salt, String serverId) {
    }

    record DerivedKeys(byte[] serverToClientKey, byte[] serverToClientIv,
                       byte[] clientToServerKey, byte[] clientToServerIv, String authDigest) {
    }

    static ServerHandshake generate(SecureRandom random) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("XDH");
            generator.initialize(NamedParameterSpec.X25519, random);
            return new ServerHandshake(generator.generateKeyPair(), random.nextLong(), SERVER_NAME);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 不可用", e);
        }
    }

    static Agreement agree(ServerHandshake handshake, byte[] clientKeyBytes, String clientName)
            throws GeneralSecurityException {
        if (clientKeyBytes == null || clientKeyBytes.length == 0) {
            throw new GeneralSecurityException("missing client public key");
        }
        PublicKey clientKey;
        try {
            clientKey = KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(clientKeyBytes));
        } catch (GeneralSecurityException e) {
            throw new GeneralSecurityException("invalid client X25519 key", e);
        }
        if (!(clientKey instanceof XECPublicKey xec)
                || !(xec.getParams() instanceof NamedParameterSpec params)
                || !NamedParameterSpec.X25519.getName().equals(params.getName())) {
            throw new GeneralSecurityException("wrong client key parameters");
        }

        KeyAgreement agreement = KeyAgreement.getInstance("XDH");
        agreement.init(handshake.keyPair().getPrivate());
        agreement.doPhase(clientKey, true);
        byte[] sharedSecret = agreement.generateSecret();

        byte[] hkdfSalt = ByteBuffer.allocate(Long.BYTES + FIXED_SALT.length)
                .putLong(handshake.salt()).put(FIXED_SALT).array();
        byte[] prk = hmac(hkdfSalt, sharedSecret);
        String authParams = "a=" + SERVER_NAME + ";b=" + clientName;
        byte[] authKey = expand(prk, "authenticate;" + authParams, 32);
        byte[] integrityKey = expand(prk, "verify;" + authParams, 32);
        byte[] serverPublic = handshake.keyPair().getPublic().getEncoded();
        byte[] clientPublic = clientKey.getEncoded();
        byte[] authInput = ByteBuffer.allocate(serverPublic.length + 1 + clientPublic.length)
                .put(serverPublic).put(SEPARATOR).put(clientPublic).array();
        String authDigest = base32Hex(Arrays.copyOf(hmac(authKey, authInput), 25));
        return new Agreement(handshake.salt(), clientName, serverPublic, clientPublic,
                prk, integrityKey, authDigest);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] expand(byte[] prk, String info, int length) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 1);
        byte[] block = mac.doFinal();
        return Arrays.copyOf(block, length);
    }

    private static String base32Hex(byte[] data) {
        StringBuilder out = new StringBuilder(data.length * 8 / 5);
        for (int i = 0; i + 5 <= data.length; i += 5) {
            long group = 0L;
            for (int j = 0; j < 5; j++) {
                group = (group << 8) | (data[i + j] & 0xFFL);
            }
            for (int shift = 35; shift >= 0; shift -= 5) {
                out.append(BASE32_HEX[(int) ((group >>> shift) & 0x1FL)]);
            }
        }
        return out.toString();
    }

    static final class Agreement {
        private final long salt;
        private final String clientName;
        private final byte[] serverPublic;
        private final byte[] clientPublic;
        private final byte[] prk;
        private final byte[] integrityKey;
        private final String authDigest;

        private Agreement(long salt, String clientName, byte[] serverPublic, byte[] clientPublic,
                          byte[] prk, byte[] integrityKey, String authDigest) {
            this.salt = salt;
            this.clientName = clientName;
            this.serverPublic = serverPublic;
            this.clientPublic = clientPublic;
            this.prk = prk;
            this.integrityKey = integrityKey;
            this.authDigest = authDigest;
        }

        String authDigest() {
            return authDigest;
        }

        byte[] integrityDigest(int protocolVersion) throws GeneralSecurityException {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(integrityKey, "HmacSHA256"));
            mac.update(ByteBuffer.allocate(Integer.BYTES).putInt(protocolVersion).array());
            mac.update(SEPARATOR);
            mac.update(ByteBuffer.allocate(Long.BYTES).putLong(salt).array());
            mac.update(SEPARATOR);
            mac.update((byte) 1);
            mac.update(SEPARATOR);
            mac.update(SERVER_NAME.getBytes(StandardCharsets.UTF_8));
            mac.update(SEPARATOR);
            mac.update(serverPublic);
            mac.update(SEPARATOR);
            mac.update(clientName.getBytes(StandardCharsets.UTF_8));
            mac.update(SEPARATOR);
            mac.update(clientPublic);
            return mac.doFinal();
        }

        boolean verifySignature(byte[] signature, int protocolVersion) throws GeneralSecurityException {
            return signature != null && MessageDigest.isEqual(integrityDigest(protocolVersion), signature);
        }

        DerivedKeys deriveKeys(int protocolVersion) throws GeneralSecurityException {
            String connectionParams = "a=" + SERVER_NAME + ";b=" + clientName + ";protocol=" + protocolVersion;
            byte[] serverToClient = expand(prk, "a_to_b;" + connectionParams, 16);
            byte[] clientToServer = expand(prk, "b_to_a;" + connectionParams, 16);
            byte[] signature = integrityDigest(protocolVersion);
            Random random = new Random(Arrays.hashCode(signature));
            byte[] serverToClientIv = new byte[16];
            byte[] clientToServerIv = new byte[16];
            random.nextBytes(serverToClientIv);
            random.nextBytes(clientToServerIv);
            return new DerivedKeys(serverToClient, serverToClientIv, clientToServer, clientToServerIv, authDigest);
        }
    }
}
