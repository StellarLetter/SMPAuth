package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 管理员从邀请人的码上发码（/auth grant、/auth 放行自动发码）与 /invite 默认夹取建码。 */
class AuthStoreGrantChildTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    @Test
    void grantsCodeFromSourceAndBindsItToTarget() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 1);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", AuthCrypto.formatCode(root.code));
        assertEquals(1, root.remaining);
        UUID bob = UUID.randomUUID();
        store.playerOrCreate(bob, "Bob");

        InviteCode granted = store.grantChild(alice, bob, 1, 1, null);

        assertEquals(alice.toString(), granted.creator);
        assertEquals(root.code, granted.parent);
        assertEquals(1, granted.maxDepth);
        assertEquals(1, granted.maxCount);
        assertEquals(bob.toString(), granted.owner);
        assertEquals("Bob", granted.ownerName);
        assertNotNull(granted.redeemedAt);
        assertEquals(granted.code, store.player(bob).inviteCode);
        // 邀请人的码（根码）被扣掉 1 个名额
        assertEquals(0, root.remaining);
        // 邀请人自己没名额了，不能再创建
        AuthException error = assertThrows(AuthException.class, () -> store.createChild(alice, 0, 0));
        assertTrue(error.getMessage().contains("名额"), error.getMessage());
    }

    @Test
    void targetWithExistingCodeIsRejected() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 3);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", store.createChild(alice, 1, 1).code);

        AuthException error = assertThrows(AuthException.class, () -> store.grantChild(alice, bob, 1, 1, null));
        assertTrue(error.getMessage().contains("已绑定邀请码"), error.getMessage());
    }

    @Test
    void sourceWithoutCodeIsRejected() {
        AuthStore store = store();
        UUID alice = UUID.randomUUID();
        store.playerOrCreate(alice, "Alice");
        UUID bob = UUID.randomUUID();
        store.playerOrCreate(bob, "Bob");

        AuthException error = assertThrows(AuthException.class, () -> store.grantChild(alice, bob, 1, 1, null));
        assertTrue(error.getMessage().contains("邀请人没有可用于邀请的邀请码"), error.getMessage());
    }

    @Test
    void grantRespectsSourceLimits() {
        AuthStore store = store();
        InviteCode root = store.createRoot(1, 2);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        UUID bob = UUID.randomUUID();
        store.playerOrCreate(bob, "Bob");

        // 根码深度 1，子码最大深度只能是 0
        AuthException error = assertThrows(AuthException.class, () -> store.grantChild(alice, bob, 1, 1, null));
        assertTrue(error.getMessage().contains("最大深度必须在 0~0"), error.getMessage());
        // 校验失败时不消耗名额
        assertEquals(2, root.remaining);

        assertEquals(0, store.grantChild(alice, bob, 0, 2, null).maxDepth);
        // 授予成功沿祖先链扣 1 个名额：2 - 1 = 1
        assertEquals(1, root.remaining);
    }

    @Test
    void defaultChildIsOneByOneWhenParentAllowsIt() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 5);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);

        InviteCode child = store.createChildDefault(alice, null);
        assertEquals(1, child.maxDepth);
        assertEquals(1, child.maxCount);
        assertEquals(root.code, child.parent);
    }

    @Test
    void defaultChildClampsToParentLimit() {
        AuthStore store = store();
        InviteCode root = store.createRoot(1, 4);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);

        // 深度 1 的持有者只能发深度 0 的子码
        InviteCode child = store.createChildDefault(alice, null);
        assertEquals(0, child.maxDepth);
        assertEquals(1, child.maxCount);
    }

    @Test
    void defaultChildNeedsBoundCode() {
        AuthStore store = store();
        UUID alice = UUID.randomUUID();
        store.playerOrCreate(alice, "Alice");

        AuthException error = assertThrows(AuthException.class, () -> store.createChildDefault(alice, null));
        assertTrue(error.getMessage().contains("没有可用于邀请的邀请码"), error.getMessage());
    }
}
