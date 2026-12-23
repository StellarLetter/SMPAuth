package me.stellarletter.smpauth.data;

/**
 * 外部认证身份（MUA / Mojang）到本地玩家档案的绑定。
 *
 * <p>以 {@code provider + ":" + externalUuid} 为键；{@code localUuid} 始终是按用户名派生的离线 UUID，
 * 外部 UUID 只用于认证和绑定，从不作为玩家身份。</p>
 */
public final class ExternalBinding {

    /** 外部认证来源（大写，如 {@code MUA}、{@code MOJANG}）。 */
    public String provider;

    /** 外部账号 UUID（Union UUID 或 Mojang UUID，小写）。 */
    public String externalUuid;

    /** 绑定到的本地离线 UUID。 */
    public String localUuid;

    public Long boundAt;
}
