package me.stellarletter.smpauth.data;

import java.util.List;

/**
 * 一张邀请码（或一个有次数上限的可复用邀请码）。
 *
 * <ul>
 *   <li>{@code maxDepth}：兑换者还能向下传几层。兑换者创建的子码深度必须 ≤ maxDepth − 1；
 *       0 表示兑换者不能再邀请。</li>
 *   <li>{@code maxCount}：这张码名下的整棵子树最多能容纳多少张子孙码（所有层级合计）。
 *       创建任意子孙码时，这张码（如果在其祖先链上）都会消耗 1 个名额；创建子码时设置的子码数量上限
 *       不得超过这张码的 maxCount；0 表示兑换者不能再邀请。</li>
 *   <li>{@code remaining}：当前还剩多少个子树名额 = maxCount − 现存（未撤销）的全部子孙码数。</li>
 *   <li>{@code allowedGroups}：这张码的权限范围——兑换者认证后只能待在这些世界组里；
 *       null 或空表示全部世界组。</li>
 *   <li>{@code reusable}/{@code maxUses}/{@code uses}：可复用邀请码（用 {@code 前缀#序号} 兑换）。
 *       每次兑换生成一张 {@code 前缀#序号} 的子码；{@code maxUses} 为 null 表示不限次数。
 *       可复用父码自身的 {@code owner}/{@code ownerName}/{@code redeemedAt} 始终为空。</li>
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

    /** 允许的世界组 ID；null 或空 = 全部。 */
    public List<String> allowedGroups;

    /** 可复用邀请码：每次兑换生成一张带序号的子码 {@code code#序号}。 */
    public boolean reusable;
    /** 可复用码最多可兑换次数；null = 不限。 */
    public Integer maxUses;
    /** 可复用码已兑换次数（含已产生的全部序号子码）。 */
    public int uses;
    /** 可复用码的序号子码（{@code code#序号}）所属的父码；普通码为 null。 */
    public String base;

    public boolean unused() {
        return owner == null && !revoked && !reusable;
    }

    /** 允许的世界组；空列表表示全部。 */
    public List<String> allowedGroups() {
        return allowedGroups == null ? List.of() : allowedGroups;
    }

    /** 是否还能再兑换一次（仅对可复用码有意义）。 */
    public boolean canUseAgain() {
        return reusable && !revoked && (maxUses == null || uses < maxUses);
    }
}
