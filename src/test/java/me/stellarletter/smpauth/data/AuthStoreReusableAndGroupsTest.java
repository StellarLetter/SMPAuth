package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreReusableAndGroupsTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    // ---- 可复用邀请码 ----

    @Test
    void reusableCodeIssuesNumberedChildrenOnEachRedeem() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 5);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);

        InviteCode multi = store.createReusableChild(alice, 1, 2, 0, null);
        assertTrue(multi.reusable);
        assertNull(multi.maxUses);
        assertEquals(0, multi.uses);
        assertEquals(4, root.remaining); // 创建可复用码沿链扣 1 个名额

        UUID bob = UUID.randomUUID();
        InviteCode first = store.redeem(bob, "Bob", multi.code);
        assertEquals(multi.code + "#1", first.code);
        assertEquals(multi.code, first.base);
        assertEquals(bob.toString(), first.owner);
        assertEquals(first.code, store.player(bob).inviteCode);

        UUID carol = UUID.randomUUID();
        InviteCode second = store.redeem(carol, "Carol", AuthCrypto.formatCode(multi.code));
        assertEquals(multi.code + "#2", second.code);
        assertEquals(carol.toString(), second.owner);
        assertEquals(2, multi.uses);

        // 两个序号各自拥有完整额度（1/2），且都在可复用父码的额度内
        InviteCode bobChild = store.createChild(bob, 0, 1);
        assertEquals(first.code, bobChild.parent);
        assertEquals(1, first.remaining);
        // bob 创建子码沿链扣名额：bob 的序号 → 可复用码 → Alice → 根码
        assertEquals(3, root.remaining);
        assertEquals(1, multi.remaining);

        // 已用过的序号不能被其他人再次兑换（会分配新序号并继续消耗可复用码额度）
        assertThrows(AuthException.class, () -> store.redeem(UUID.randomUUID(), "X", first.code + "#1"));
    }

    @Test
    void reusableCodeRespectsMaxUses() {
        AuthStore store = store();
        InviteCode multi = store.createReusableRoot(1, 0, 2, null);
        assertEquals(2, multi.maxUses);

        store.redeem(UUID.randomUUID(), "A", multi.code);
        store.redeem(UUID.randomUUID(), "B", multi.code);
        assertEquals(2, multi.uses);
        AuthException error = assertThrows(AuthException.class,
                () -> store.redeem(UUID.randomUUID(), "C", multi.code));
        assertTrue(error.getMessage().contains("次数"), error.getMessage());

        // 按序号码提交同样受上限约束
        assertThrows(AuthException.class, () -> store.redeem(UUID.randomUUID(), "C", multi.code + "#3"));
    }

    @Test
    void reusableCodeRejectsAlreadyBoundPlayer() {
        AuthStore store = store();
        InviteCode multi = store.createReusableRoot(1, 0, 0, null);
        UUID alice = UUID.randomUUID();
        InviteCode first = store.redeem(alice, "Alice", multi.code);
        assertEquals(multi.code + "#1", first.code);
        // 同一玩家已有绑定后不能再兑换新的序号
        assertThrows(AuthException.class, () -> store.redeem(alice, "Alice", multi.code));
        // 已有凭据后再用可复用码同样被拒绝
        store.player(alice).clientKey = AuthCrypto.newClientKey();
        assertThrows(AuthException.class, () -> store.redeem(alice, "Alice", multi.code));
    }

    @Test
    void revokingReusableCodeBlocksAllFurtherNumbers() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 3);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode multi = store.createReusableChild(alice, 1, 0, 0, null);
        assertEquals(2, root.remaining);

        UUID bob = UUID.randomUUID();
        InviteCode used = store.redeem(bob, "Bob", multi.code);
        assertTrue(store.revoke(alice, multi.code));
        assertTrue(multi.revoked);
        // 已被使用的序号子码保留（持有人已认证）
        assertEquals(used.code, store.invite(used.code).code);
        assertFalse(store.invite(used.code).revoked);
        // 撤销后不能再兑换
        AuthException error = assertThrows(AuthException.class,
                () -> store.redeem(UUID.randomUUID(), "C", multi.code));
        assertTrue(error.getMessage().contains("撤销"), error.getMessage());
    }

    @Test
    void numberedCodeCannotBeRevokedAloneAndCannotHaveReusableChildren() {
        AuthStore store = store();
        InviteCode multi = store.createReusableRoot(2, 2, 0, null);
        UUID alice = UUID.randomUUID();
        InviteCode numbered = store.redeem(alice, "Alice", multi.code);
        assertThrows(AuthException.class, () -> store.revoke(alice, numbered.code));
        // 序号子码的持有者仍可正常邀请
        InviteCode child = store.createChild(alice, 1, 2);
        assertEquals(numbered.code, child.parent);
    }

    @Test
    void reusableCodeInheritsParentGroupsAndClampsToParent() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 2, List.of("manhunt:game"));
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);

        // 试图放大到父码范围之外被拒绝
        assertThrows(AuthException.class, () -> store.createReusableChild(alice, 1, 1, 0, List.of("minecraft:overworld")));
        // 未指定时继承父码范围
        InviteCode multi = store.createReusableChild(alice, 1, 1, 0, null);
        assertEquals(List.of("manhunt:game"), multi.allowedGroups);
    }

    // ---- 世界组权限范围 ----

    @Test
    void groupsDefaultToAllAndChildScopeIsSubset() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 3);
        assertNull(root.allowedGroups);
        assertEquals("全部", AuthStore.groupsLabel(root.allowedGroups));
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        assertEquals("全部", AuthStore.groupsLabel(store.playerAllowedGroups(alice)));

        InviteCode scoped = store.createChild(alice, 1, 1, List.of("manhunt:game"));
        assertEquals(List.of("manhunt:game"), scoped.allowedGroups);
        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", scoped.code);
        assertEquals(List.of("manhunt:game"), store.playerAllowedGroups(bob));

        // 子码可以继续收窄，但不能放大
        InviteCode narrower = store.createChild(bob, 0, 0, List.of("manhunt:game"));
        assertEquals(List.of("manhunt:game"), narrower.allowedGroups);
        assertThrows(AuthException.class, () -> store.createChild(bob, 0, 0, List.of("minecraft:overworld")));
    }

    @Test
    void groupsAreNormalizedAndValidated() {
        AuthStore store = store();
        InviteCode root = store.createRoot(0, 0, List.of(" Manhunt:Game ", "smpauth:login", "all"));
        assertEquals(List.of("manhunt:game", "smpauth:login"), root.allowedGroups);
        // 不带命名空间时补 minecraft:
        InviteCode root2 = store.createRoot(0, 0, List.of("overworld"));
        assertEquals(List.of("minecraft:overworld"), root2.allowedGroups);
        assertThrows(AuthException.class, () -> store.createRoot(0, 0, List.of("bad id!")));
    }

    @Test
    void adminCanChangeGroupsForCodeAndPlayerAndGrantUnrestricted() {
        AuthStore store = store();
        InviteCode root = store.createRoot(1, 0, List.of("manhunt:game"));
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        assertEquals(List.of("manhunt:game"), store.playerAllowedGroups(alice));

        // 管理员放开整张码
        store.setAllowedGroups(root.code, List.of());
        assertNull(store.playerAllowedGroups(alice));

        // 重新限制，再给玩家单独授予全部
        store.setAllowedGroups(root.code, List.of("manhunt:game"));
        assertEquals(List.of("manhunt:game"), store.playerAllowedGroups(alice));
        assertTrue(store.setUnrestricted(alice, true));
        assertNull(store.playerAllowedGroups(alice));
        assertTrue(store.isUnrestricted(alice));
        // 收回后回到码的范围
        assertTrue(store.setUnrestricted(alice, false));
        assertEquals(List.of("manhunt:game"), store.playerAllowedGroups(alice));

        // 限回受限范围时自动收回“全部”授予
        store.setUnrestricted(alice, true);
        store.setAllowedGroups(root.code, List.of("smpauth:login"));
        assertFalse(store.isUnrestricted(alice));
        assertEquals(List.of("smpauth:login"), store.playerAllowedGroups(alice));
    }

    @Test
    void reusableGroupScopeIsInheritedByNumberedChildren() {
        AuthStore store = store();
        InviteCode multi = store.createReusableRoot(1, 0, 0, List.of("manhunt:game"));
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", multi.code);
        assertEquals(List.of("manhunt:game"), store.playerAllowedGroups(alice));
        // 改可复用码的范围会影响已有序号持有者
        store.setAllowedGroups(multi.code, List.of("smpauth:login"));
        assertEquals(List.of("smpauth:login"), store.playerAllowedGroups(alice));
    }

    @Test
    void groupsAndReusablePersistAcrossReload() {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        InviteCode multi = store.createReusableRoot(2, 1, 3, List.of("manhunt:game"));
        UUID alice = UUID.randomUUID();
        InviteCode numbered = store.redeem(alice, "Alice", multi.code);
        store.setUnrestricted(alice, true);

        AuthStore reloaded = new AuthStore(file);
        InviteCode loadedMulti = reloaded.invite(multi.code);
        assertEquals(3, loadedMulti.maxUses);
        assertEquals(1, loadedMulti.uses);
        assertEquals(List.of("manhunt:game"), loadedMulti.allowedGroups);
        assertEquals(numbered.code, reloaded.player(alice).inviteCode);
        assertTrue(reloaded.isUnrestricted(alice));
        assertEquals(AuthStore.CURRENT_DATA_VERSION, reloaded.rawData().version);
    }

    @Test
    void version2DataMigratesToVersion3WithDefaultScope() {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        InviteCode root = store.createRoot(2, 2);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode child = store.createChild(alice, 1, 1);
        AuthStore.Data raw = store.rawData();
        raw.version = 2;
        store.save();

        AuthStore reloaded = new AuthStore(file);
        assertEquals(AuthStore.CURRENT_DATA_VERSION, reloaded.rawData().version);
        assertNull(reloaded.invite(root.code).allowedGroups);
        assertNull(reloaded.invite(child.code).allowedGroups);
        assertEquals(1, reloaded.invite(root.code).remaining);
        assertFalse(reloaded.invite(child.code).reusable);
    }
}
