package me.stellarletter.smpauth.auth;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 判断一次成功登录是否来自“经过验证的正版/受信账号”。
 *
 * <p>不能只看 {@code MinecraftServer.usesAuthentication()}：ZstdNet 的内置正版验证
 * （premium_verification=auto）会在运行时把后端切到离线模式，已验证的正版玩家仍会带着
 * 真实 Mojang UUID 进服，此时 usesAuthentication() 已经是 false。</p>
 *
 * <p>判定规则：</p>
 * <ul>
 *   <li>后端仍是原版在线模式（online-mode=true 且未切离线）→ 原版 Mojang 已校验 → true。</li>
 *   <li>否则，若玩家的 UUID 不等于“按名字计算的离线 UUID”
 *       （{@code UUID.nameUUIDFromBytes("OfflinePlayer:" + name)}，即原版
 *       {@code UUIDUtil.createOfflinePlayerUUID}），说明 UUID 来自某个认证层
 *       （ZstdNet 内置验证、Velocity/BungeeCord 转发、Yggdrasil 等）→ true。</li>
 *   <li>离线身份（含 ZstdNet 的 lenient 回落、自助“改用离线身份进入”）的 UUID 就等于离线 UUID → false。</li>
 * </ul>
 *
 * <p>该判断只在玩家第一次成功认证时使用一次，之后 {@code premium} 字段不再改变。</p>
 */
public final class VerifiedAccountCheck {

    private VerifiedAccountCheck() {
    }

    public static boolean isVerified(boolean serverOnlineMode, UUID playerId, String playerName) {
        if (serverOnlineMode) {
            return true;
        }
        if (playerId == null || playerName == null) {
            return false;
        }
        UUID offlineId = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + playerName).getBytes(StandardCharsets.UTF_8));
        return !offlineId.equals(playerId);
    }
}
