package me.stellarletter.smpauth.data;

/**
 * 一张邀请码。
 *
 * <ul>
 *   <li>{@code maxDepth}：兑换者还能向下传几层。兑换者创建的子码深度必须 ≤ maxDepth − 1；
 *       0 表示兑换者不能再邀请。</li>
 *   <li>{@code maxCount}：兑换者最多能直接创建多少张子码。创建子码时设置的数量不得超过这个值；
 *       0 表示兑换者不能再邀请。</li>
 *   <li>{@code remaining}：兑换者当前还可以创建的子码数量。</li>
 * </ul>
 */
public final class InviteCode {

    /** 规范化的 12 位邀请码（无连字符）。 */
    public String code;
    /** 父码（创建者兑换的码）；根邀请码为 null。 */
    public String parent;
    /** 创建者 UUID（管理员创建的根码为 null）。 */
    public String creator;
    /** 兑换者 UUID；未被兑换时为 null。 */
    public String owner;
    public String ownerName;

    public int maxDepth;
    public int maxCount;
    public int remaining;

    public boolean root;
    public boolean revoked;

    public long createdAt;
    public Long redeemedAt;

    public boolean unused() {
        return owner == null && !revoked;
    }
}
