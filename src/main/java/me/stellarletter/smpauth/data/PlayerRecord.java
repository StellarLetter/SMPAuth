package me.stellarletter.smpauth.data;

/**
 * 一名玩家的认证档案。以 UUID 为主键，字段全部可被 Gson 序列化。
 *
 * <p>不变量：账号能长期进入，必须拥有 clientKey（客户端密钥）、password（密码）之一，
 * 或在 AuthStore 中绑定了外部认证身份（MUA / Mojang）。刚通过邀请码/管理员放行、但尚未拿到
 * 任何凭据的临时档案允许存在。</p>
 */
public final class PlayerRecord {

    public String uuid;
    public String name;

    /** 首次认证时服务器是否处于正版验证模式（online-mode）；只在首次成功认证时写入。 */
    public Boolean premium;

    /** 客户端密钥（Base64，32 字节）；没有客户端时为 null。 */
    public String clientKey;

    /** PBKDF2 密码哈希，格式见 AuthCrypto；未设置密码时为 null。 */
    public String password;

    /** 绑定到该玩家的邀请码（规范化 12 位）；管理员放行或未使用邀请码时为 null。 */
    public String inviteCode;

    /** 最近一次由管理员放行时执行命令的管理员名（仅审计）。 */
    public String approvedBy;

    public Long firstSeen;
    public Long firstAuthAt;
    public Long lastAuthAt;

    // ---- 登录世界暂存前记录的原位置（认证成功并回到原世界后清空） ----
    public String homeGroup;
    public String homeWorld;
    public Double homeX;
    public Double homeY;
    public Double homeZ;
    public Float homeYaw;
    public Float homePitch;

    public boolean hasCredential() {
        return clientKey != null || password != null;
    }

    public boolean hasHome() {
        return homeWorld != null && homeX != null && homeY != null && homeZ != null;
    }

    public void clearHome() {
        homeGroup = null;
        homeWorld = null;
        homeX = null;
        homeY = null;
        homeZ = null;
        homeYaw = null;
        homePitch = null;
    }
}
