package me.stellarletter.smpauth.paper.login;

import java.util.UUID;

/**
 * 一次登录阶段外部认证的结果（只在本连接内有效，由 {@link ExternalAuthResults} 暂存到进服）。
 *
 * @param provider     认证来源；{@link ExternalAuthProvider#FAILED} 表示尝试过外部认证但服务端没有确认
 * @param whitelisted  是否来自白名单 Union 皮肤站（只有 MUA 且白名单查询成功时为 true）
 * @param username     登录时提交的用户名
 * @param externalUuid 外部账号 UUID（Union UUID 或 Mojang UUID）；失败时为 null。只用于绑定，不作为玩家身份
 */
public record ExternalAuthResult(ExternalAuthProvider provider, boolean whitelisted, String username, UUID externalUuid) {

    public boolean verified() {
        return provider == ExternalAuthProvider.MUA || provider == ExternalAuthProvider.MOJANG;
    }

    public boolean failed() {
        return provider == ExternalAuthProvider.FAILED;
    }

    public static ExternalAuthResult failed(String username) {
        return new ExternalAuthResult(ExternalAuthProvider.FAILED, false, username, null);
    }
}
