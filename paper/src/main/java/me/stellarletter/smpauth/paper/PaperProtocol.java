package me.stellarletter.smpauth.paper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Paper 插件消息（PLAY 阶段）的线上字节格式，必须与 Fabric 客户端
 * {@code ClientPlayNetworking} 使用的 {@code StreamCodec} / {@code ByteBufCodecs} 完全一致：
 *
 * <ul>
 *   <li>{@code STRING_UTF8} = VarInt 字节长度 + UTF-8 字节；</li>
 *   <li>{@code VAR_INT}/{@code VAR_LONG} = LEB128 变长有符号整数（与 Minecraft 的 VarInt/VarLong 相同）。</li>
 * </ul>
 *
 * <p>字节编码与 Minecraft 的 ByteBuf 实现等价，这里用纯 Java 实现以便 Paper 侧不依赖 netty，
 * 也方便单元测试。</p>
 *
 * <p>通道与字段（PLAY 阶段，大小写敏感的通道名）：</p>
 * <ul>
 *   <li>S2C {@code smpauth:login_challenge}：nonce（UTF）、playerUuid（UTF）—— 与 Fabric 侧
 *       {@code AuthChallengePayload} 相同的字段顺序，但使用独立的通道名以区别于登录期查询。</li>
 *   <li>C2S {@code smpauth:proof}：mac（UTF；空串 = 客户端没有该服缓存密钥）。</li>
 *   <li>C2S {@code smpauth:unavailable}：protocolVersion（VAR_INT；客户端装了这个组件但没有缓存）。</li>
 *   <li>S2C {@code smpauth:key}：issueId（VAR_LONG）、key（UTF，Base64 32 字节）、playerUuid（UTF）。</li>
 *   <li>C2S {@code smpauth:key_ack}：issueId（VAR_LONG）。</li>
 * </ul>
 */
public final class PaperProtocol {

    public static final String CHANNEL_CHALLENGE = "smpauth:login_challenge";
    public static final String CHANNEL_PROOF = "smpauth:proof";
    public static final String CHANNEL_UNAVAILABLE = "smpauth:unavailable";
    public static final String CHANNEL_KEY = "smpauth:key";
    public static final String CHANNEL_KEY_ACK = "smpauth:key_ack";

    public static final int UNAVAILABLE_PROTOCOL_VERSION = 1;

    private PaperProtocol() {
    }

    public record Challenge(String nonce, String playerUuid) {
    }

    public record Key(long issueId, String key, String playerUuid) {
    }

    // ------------------------------------------------------------------
    // 编码
    // ------------------------------------------------------------------

    public static byte[] encodeChallenge(String nonce, String playerUuid) {
        Writer out = new Writer();
        out.writeUtf(nonce);
        out.writeUtf(playerUuid);
        return out.toByteArray();
    }

    public static byte[] encodeProof(String mac) {
        Writer out = new Writer();
        out.writeUtf(mac == null ? "" : mac);
        return out.toByteArray();
    }

    public static byte[] encodeUnavailable(int protocolVersion) {
        Writer out = new Writer();
        out.writeVarInt(protocolVersion);
        return out.toByteArray();
    }

    public static byte[] encodeKey(long issueId, String key, String playerUuid) {
        Writer out = new Writer();
        out.writeVarLong(issueId);
        out.writeUtf(key);
        out.writeUtf(playerUuid);
        return out.toByteArray();
    }

    public static byte[] encodeKeyAck(long issueId) {
        Writer out = new Writer();
        out.writeVarLong(issueId);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // 解码
    // ------------------------------------------------------------------

    public static Challenge decodeChallenge(byte[] data) {
        Reader in = new Reader(data);
        Challenge challenge = new Challenge(in.readUtf(), in.readUtf());
        in.requireEnd();
        return challenge;
    }

    public static String decodeProof(byte[] data) {
        Reader in = new Reader(data);
        String mac = in.readUtf();
        in.requireEnd();
        return mac;
    }

    public static int decodeUnavailable(byte[] data) {
        Reader in = new Reader(data);
        int version = in.readVarInt();
        in.requireEnd();
        return version;
    }

    public static Key decodeKey(byte[] data) {
        Reader in = new Reader(data);
        Key key = new Key(in.readVarLong(), in.readUtf(), in.readUtf());
        in.requireEnd();
        return key;
    }

    public static long decodeKeyAck(byte[] data) {
        Reader in = new Reader(data);
        long issueId = in.readVarLong();
        in.requireEnd();
        return issueId;
    }

    /** 载荷格式错误时抛出；调用方按“未收到/不可用”处理。 */
    public static final class ProtocolException extends IllegalArgumentException {
        public ProtocolException(String message) {
            super(message);
        }
    }

    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void writeVarInt(int value) {
            int v = value;
            while ((v & ~0x7F) != 0) {
                out.write((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            out.write(v);
        }

        void writeVarLong(long value) {
            long v = value;
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        void writeUtf(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            writeVarInt(bytes.length);
            out.write(bytes, 0, bytes.length);
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            if (data == null) {
                throw new ProtocolException("空载荷");
            }
            this.data = data;
        }

        int readVarInt() {
            int result = 0;
            int shift = 0;
            while (true) {
                if (pos >= data.length) {
                    throw new ProtocolException("VarInt 不完整");
                }
                int b = data[pos++] & 0xFF;
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
                if (shift > 35) {
                    throw new ProtocolException("VarInt 过长");
                }
            }
        }

        long readVarLong() {
            long result = 0;
            int shift = 0;
            while (true) {
                if (pos >= data.length) {
                    throw new ProtocolException("VarLong 不完整");
                }
                int b = data[pos++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
                if (shift > 70) {
                    throw new ProtocolException("VarLong 过长");
                }
            }
        }

        String readUtf() {
            int length = readVarInt();
            if (length < 0 || length > data.length - pos) {
                throw new ProtocolException("字符串长度非法：" + length);
            }
            String value = new String(data, pos, length, StandardCharsets.UTF_8);
            pos += length;
            return value;
        }

        void requireEnd() {
            if (pos != data.length) {
                throw new ProtocolException("载荷末尾有 " + (data.length - pos) + " 字节多余数据");
            }
        }
    }
}
