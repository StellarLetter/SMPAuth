package me.stellarletter.smpauth.data;

/**
 * 一张邀请码。
 *
 * <ul>
 *   <li>{@code maxDepth}：兑换者还能向下传几层。兑换者创建的子码深度必须 ≤ maxDepth − 1；
 *       0 表示兑换者不能再邀请。</li>
 *   <li>{@code maxCount}：这张码名下的整棵子树最多能容纳多少张子孙码（所有层级合计）。
 *       创建任意子孙码时，这张码（如果在其祖先链上）都会消耗 1 个名额；创建子码时设置的子码数量上限
 *       不得超过这张码的 maxCount；0 表示兑换者不能再邀请。</li>
 *   <li>{@code remaining}：当前还剩多少个子树名额 = maxCount − 现存（未撤销）的全部子孙码数。</li>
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
