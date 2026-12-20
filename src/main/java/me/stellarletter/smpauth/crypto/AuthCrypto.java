package me.stellarletter.smpauth.crypto;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * 认证用到的全部密码学与编码工具：随机会话密钥、邀请码生成/归一化、
 * 挑战-响应 HMAC、密码的 PBKDF2 哈希与常量时间比较。
 *
 * <p>这个类不依赖 Minecraft，方便单元测试。</p>
 */
public final class AuthCrypto {

    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 32;
    public static final int CODE_LENGTH = 12;
    public static final int PASSWORD_MIN_LENGTH = 6;
    public static final int PASSWORD_MAX_LENGTH = 64;

    /** 去掉 I/O/0/1 等易混淆字符的 32 字符表（每字符 5 bit，12 字符 = 60 bit）。 */
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int PBKDF2_ITERATIONS = 210_000;
    private static final int PASSWORD_SALT_BYTES = 16;
    private static final int PASSWORD_HASH_BYTES = 32;
    private static final String PASSWORD_SCHEME = "pbkdf2-sha256";

    private static final SecureRandom RANDOM = new SecureRandom();

    private AuthCrypto() {
    }

    public static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /** 新的客户端密钥（URL 安全的 Base64）。 */
    public static String newClientKey() {
        return Base64.getEncoder().encodeToString(randomBytes(KEY_BYTES));
    }

    public static String newNonce() {
        return Base64.getEncoder().encodeToString(randomBytes(NONCE_BYTES));
    }

    /** 生成 12 位邀请码（不含分隔符）。 */
    public static String newInviteCode() {
        StringBuilder out = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            out.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return out.toString();
    }

    /** 展示用格式：XXXX-XXXX-XXXX（序号码为 XXXX-XXXX-XXXX#N）。 */
    public static String formatCode(String canonical) {
        if (canonical != null) {
            int hash = canonical.indexOf('#');
            if (hash > 0) {
                return formatCode(canonical.substring(0, hash)) + canonical.substring(hash);
            }
        }
        if (canonical == null || canonical.length() != CODE_LENGTH) {
            return canonical;
        }
        return canonical.substring(0, 4) + "-" + canonical.substring(4, 8) + "-" + canonical.substring(8, 12);
    }

    /**
     * 把玩家输入归一化成 12 位大写码，去掉空格和连字符；非法输入返回 null。
     * 不合法字符不会被静默删除（除空格/连字符外），避免出现“看起来能用”的码。
     */
    public static String normalizeCode(String input) {
        if (input == null) {
            return null;
        }
        String raw = input.trim().toUpperCase(Locale.ROOT);
        int hash = raw.indexOf('#');
        if (hash >= 0) {
            String body = raw.substring(0, hash);
            String number = raw.substring(hash + 1);
            if (number.isEmpty() || number.length() > 9 || !number.matches("[1-9][0-9]*")) {
                return null;
            }
            String prefixOnly = body.replace("-", "").replace(" ", "");
            if (prefixOnly.length() != CODE_LENGTH - 4) {
                return null;
            }
            for (int i = 0; i < prefixOnly.length(); i++) {
                if (CODE_ALPHABET.indexOf(prefixOnly.charAt(i)) < 0) {
                    return null;
                }
            }
            return prefixOnly + "#" + number;
        }
        String cleaned = raw.trim().toUpperCase(Locale.ROOT).replace("-", "").replace(" ", "");
        if (cleaned.length() != CODE_LENGTH) {
            return null;
        }
        for (int i = 0; i < cleaned.length(); i++) {
            if (CODE_ALPHABET.indexOf(cleaned.charAt(i)) < 0) {
                return null;
            }
        }
        return cleaned;
    }

    /**
     * 挑战-响应证明：HMAC-SHA256(key, nonce || 0x7c || uuid的UTF-8)，Base64 输出。
     * 客户端与服务端必须使用完全相同的拼装方式。
     */
    public static String proof(String keyBase64, byte[] nonce, UUID uuid) {
        try {
            byte[] key = Base64.getDecoder().decode(keyBase64);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(nonce);
            mac.update((byte) '|');
            mac.update(uuid.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(mac.doFinal());
        } catch (Exception e) {
            throw new IllegalStateException("无法计算认证证明", e);
        }
    }

    public static boolean verifyProof(String keyBase64, byte[] nonce, UUID uuid, String providedBase64) {
        try {
            byte[] provided = Base64.getDecoder().decode(providedBase64);
            byte[] expected = Base64.getDecoder().decode(proof(keyBase64, nonce, uuid));
            return MessageDigest.isEqual(expected, provided);
        } catch (Exception e) {
            return false;
        }
    }

    /** PBKDF2-HMAC-SHA256，返回 "pbkdf2-sha256$迭代次数$盐$哈希"（盐/哈希为 Base64）。 */
    public static String hashPassword(String password) {
        byte[] salt = randomBytes(PASSWORD_SALT_BYTES);
        byte[] hash = pbkdf2(password, salt, PBKDF2_ITERATIONS, PASSWORD_HASH_BYTES);
        Base64.Encoder b64 = Base64.getEncoder();
        return PASSWORD_SCHEME + "$" + PBKDF2_ITERATIONS + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(hash);
    }

    public static boolean verifyPassword(String password, String stored) {
        if (password == null || stored == null) {
            return false;
        }
        try {
            String[] parts = stored.split("\\$");
            if (parts.length != 4 || !PASSWORD_SCHEME.equals(parts[0])) {
                return false;
            }
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < 10_000 || iterations > 10_000_000) {
                return false;
            }
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = pbkdf2(password, salt, iterations, expected.length);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 校验密码是否符合规则。返回 null 表示通过，否则返回面向玩家的错误说明。
     *
     * <p>密码会经由服务端对话框（文本输入经 NBT 字符串转义）或聊天命令传入，
     * 因此限制为可见 ASCII 且不含引号/单引号/反斜杠/空白，避免转义与参数切分问题。</p>
     */
    public static String validatePassword(String password) {
        if (password == null) {
            return "密码不能为空";
        }
        if (password.length() < PASSWORD_MIN_LENGTH || password.length() > PASSWORD_MAX_LENGTH) {
            return "密码长度必须为 " + PASSWORD_MIN_LENGTH + "~" + PASSWORD_MAX_LENGTH + " 位";
        }
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return "密码只能包含可见 ASCII 字符，不能有空格或控制字符";
            }
            if (c == '"' || c == '\'' || c == '\\') {
                return "密码不能包含双引号、单引号或反斜杠";
            }
        }
        return null;
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations, int bytes) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, bytes * 8);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return factory.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 不可用", e);
        } finally {
            spec.clearPassword();
        }
    }
}
