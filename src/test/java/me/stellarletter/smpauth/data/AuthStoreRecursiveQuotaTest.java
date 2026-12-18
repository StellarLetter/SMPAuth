package me.stellarletter.smpauth.data;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreRecursiveQuotaTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    @Test
    void creatingDescendantsConsumesEveryAncestor() {
        AuthStore store = store();
        InviteCode root = store.createRoot(4, 3);
        assertEquals(3, root.remaining);

        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode a = store.createChild(alice, 3, 3);
        assertEquals(2, root.remaining);

        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", a.code);
        InviteCode b = store.createChild(bob, 2, 3);
        assertEquals(1, root.remaining);
        assertEquals(2, a.remaining);

        UUID carol = UUID.randomUUID();
        store.redeem(carol, "Carol", b.code);
        InviteCode c = store.createChild(carol, 1, 3);
        assertEquals(0, root.remaining);
        assertEquals(1, a.remaining);
        assertEquals(2, b.remaining);
        assertEquals(3, c.remaining);

        // 根码名额用完：即使 c 自己还有 3 个名额，其持有者也不能再创建
        UUID dave = UUID.randomUUID();
        store.redeem(dave, "Dave", c.code);
        AuthException error = assertThrows(AuthException.class, () -> store.createChild(dave, 0, 0));
        assertTrue(error.getMessage().contains("上级"), error.getMessage());
        // 创建失败不能留下半扣的名额
        assertEquals(0, root.remaining);
        assertEquals(1, a.remaining);
        assertEquals(2, b.remaining);
        assertEquals(3, c.remaining);
    }

    @Test
    void revokingRefundsEveryAncestor() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 3);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode a = store.createChild(alice, 2, 3);
        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", a.code);
        InviteCode b = store.createChild(bob, 1, 3);
        UUID carol = UUID.randomUUID();
        store.redeem(carol, "Carol", b.code);
        InviteCode c = store.createChild(carol, 0, 3);

        assertEquals(0, root.remaining);
        assertEquals(1, a.remaining);
        assertEquals(2, b.remaining);

        // 撤销 c：父码直到根码各归还 1 个名额
        assertTrue(store.revoke(carol, c.code));
        assertEquals(1, root.remaining);
        assertEquals(2, a.remaining);
        assertEquals(3, b.remaining);

        InviteCode again = store.createChild(carol, 0, 3);
        assertEquals(0, root.remaining);
        assertEquals(1, a.remaining);
        assertEquals(2, b.remaining);
        assertEquals(3, again.remaining);
    }

    @Test
    void childMaxCountIsStillLimitedByDirectParent() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 5);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode a = store.createChild(alice, 2, 2);

        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", a.code);
        // 祖父码上限 5，但直接父码 a 的上限只有 2
        assertThrows(AuthException.class, () -> store.createChild(bob, 1, 3));
        InviteCode b = store.createChild(bob, 1, 2);
        assertEquals(3, root.remaining);
        assertEquals(1, a.remaining);
        assertEquals(2, b.remaining);
    }

    @Test
    void raisingCodeQuotaDoesNotRefundAncestors() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 2);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode a = store.createChild(alice, 2, 2);
        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", a.code);
        InviteCode b = store.createChild(bob, 1, 2);
        assertEquals(0, root.remaining);
        assertEquals(1, a.remaining);

        // 提升 a 的上限：只补 a 自己的 remaining，根码仍为 0
        InviteCode raised = store.adjustQuota(bob, 2, 4);
        assertEquals(3, raised.remaining);
        assertEquals(0, root.remaining);
        // 根码没有名额，b 的持有者依然不能再创建
        AuthException error = assertThrows(AuthException.class, () -> store.createChild(bob, 0, 1));
        assertTrue(error.getMessage().contains("上级"), error.getMessage());
        assertEquals(0, root.remaining);
        assertEquals(3, raised.remaining);
        assertEquals(2, b.remaining);
    }

    @Test
    void version1DataIsMigratedToSubtreeAccounting() {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        InviteCode root = store.createRoot(4, 5);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode a = store.createChild(alice, 3, 5);
        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", a.code);
        InviteCode b = store.createChild(bob, 2, 5);
        assertEquals(3, root.remaining);
        assertEquals(4, a.remaining);

        // 模拟版本 1 的落盘数据：只按直接子码扣名额（root 只有 1 张直接子码，a 有 1 张）
        AuthStore.Data raw = store.rawData();
        raw.version = 1;
        raw.invites.get(root.code).remaining = 4;
        raw.invites.get(a.code).remaining = 4;
        store.save();

        AuthStore reloaded = new AuthStore(file);
        assertEquals(AuthStore.CURRENT_DATA_VERSION, reloaded.rawData().version);
        // 整棵子树：root 有 a、b 两张子孙码；a 有 b 一张
        assertEquals(3, reloaded.invite(root.code).remaining);
        assertEquals(4, reloaded.invite(a.code).remaining);
        assertEquals(5, reloaded.invite(b.code).remaining);

        // 再次加载不应重复扣减
        AuthStore again = new AuthStore(file);
        assertEquals(3, again.invite(root.code).remaining);
        assertEquals(4, again.invite(a.code).remaining);
        assertEquals(5, again.invite(b.code).remaining);
    }
}
