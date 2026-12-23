package me.stellarletter.smpauth.paper.login;

import java.util.UUID;

/**
 * PCL 旧版离线登录（Legacy）使用“玩家名长度 + 稳定散列”生成 UUID，并把第 13/17 位固定为
 * 3/9，不是标准 OfflinePlayer UUID。这里只校验前 12 位零前缀、固定的 3/9 和长度字段，
 * 既识别默认离线 UUID，也兼容只改末 5 位的离线皮肤变体，无需在服务端重实现 PCL 的散列。
 */
public final class PclLegacyOfflineUuid {

    private PclLegacyOfflineUuid() {
    }

    public static boolean matches(String username, UUID claimed) {
        String hex = claimed.toString().replace("-", "");
        if (!hex.startsWith("0000000000003") || hex.charAt(16) != '9') {
            return false;
        }
        try {
            return Integer.parseInt(hex.substring(13, 16), 16) == username.length();
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
