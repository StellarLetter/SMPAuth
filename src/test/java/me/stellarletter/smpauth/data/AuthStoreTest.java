package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    @Test
    void rootRedeemChildQuotaAndDepth() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 2);
        assertEquals(2, root.remaining);

        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", AuthCrypto.formatCode(root.code));
        assertEquals(root.code, store.player(alice).inviteCode);
        assertEquals(alice.toString(), root.owner);

        InviteCode child1 = store.createChild(alice, 1, 2);
        assertEquals(root.code, child1.parent);
        assertEquals(1, root.remaining);
        assertEquals(2, child1.remaining);
        assertEquals(alice.toString(), child1.creator);

        // 深度不得超过父码 maxDepth - 1
        assertThrows(AuthException.class, () -> store.createChild(alice, 2, 1));
        // 数量不得超过父码 maxCount
        assertThrows(AuthException.class, () -> store.createChild(alice, 1, 3));

        InviteCode child2 = store.createChild(alice, 0, 0);
        assertEquals(0, child2.maxDepth);
        assertEquals(0, child2.maxCount);
        assertEquals(0, root.remaining);
        assertThrows(AuthException.class, () -> store.createChild(alice, 0, 0));

        UUID bob = UUID.randomUUID();
        store.redeem(bob, "Bob", child2.code);
        assertThrows(AuthException.class, () -> store.createChild(bob, 0, 0));

        // 撤销未使用的子码会归还名额，之后可以再创建
        assertTrue(store.revoke(alice, child1.code));
        assertEquals(1, root.remaining);
        assertTrue(child1.revoked);
        InviteCode child3 = store.createChild(alice, 1, 1);
        assertEquals(0, root.remaining);
        assertNotEquals(child1.code, child3.code);
    }

    @Test
    void revokeRestoresQuotaAndBlocksRedeem() {
        AuthStore store = store();
        InviteCode root = store.createRoot(2, 1);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        InviteCode child = store.createChild(alice, 1, 1);
        assertEquals(0, root.remaining);

        store.revoke(alice, child.code);
        assertTrue(child.revoked);
        assertEquals(1, root.remaining);
        UUID bob = UUID.randomUUID();
        AuthException error = assertThrows(AuthException.class, () -> store.redeem(bob, "Bob", child.code));
        assertTrue(error.getMessage().contains("撤销"));

        InviteCode again = store.createChild(alice, 1, 1);
        assertEquals(0, root.remaining);
        assertNotEquals(child.code, again.code);
    }

    @Test
    void inviteBoundPermanentlyAndResumeOnlyWithoutCredential() {
        AuthStore store = store();
        InviteCode root = store.createRoot(1, 0);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);

        // 同一玩家、尚无凭据：允许再次提交同一码（恢复上次未完成的认证）
        assertSame(root, store.redeem(alice, "Alice", root.code));

        // 其他 UUID 不能使用已绑定码
        UUID bob = UUID.randomUUID();
        assertThrows(AuthException.class, () -> store.redeem(bob, "Bob", root.code));

        // 一旦拥有凭据，不能再兑换
        store.player(alice).clientKey = AuthCrypto.newClientKey();
        assertThrows(AuthException.class, () -> store.redeem(alice, "Alice", root.code));

        // maxDepth=0 / maxCount=0 均不允许继续邀请
        assertThrows(AuthException.class, () -> store.createChild(alice, 0, 0));
    }

    @Test
    void adminApprovedPlayerHasNoInviteQuota() {
        AuthStore store = store();
        UUID carol = UUID.randomUUID();
        store.playerOrCreate(carol, "Carol");
        assertThrows(AuthException.class, () -> store.createChild(carol, 0, 0));
    }

    @Test
    void passwordAndPersistence() {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        InviteCode root = store.createRoot(3, 4);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        store.setPassword(alice, "abc12345");
        assertTrue(store.verifyPassword(alice, "abc12345"));
        assertFalse(store.verifyPassword(alice, "abc12346"));
        store.player(alice).clientKey = AuthCrypto.newClientKey();
        store.save();

        AuthStore reloaded = new AuthStore(file);
        PlayerRecord record = reloaded.player(alice);
        assertNotNull(record);
        assertEquals("Alice", record.name);
        assertEquals(root.code, record.inviteCode);
        assertNotNull(record.clientKey);
        assertTrue(reloaded.verifyPassword(alice, "abc12345"));
        InviteCode loadedRoot = reloaded.invite(root.code);
        assertNotNull(loadedRoot);
        assertEquals(4, loadedRoot.remaining);
        assertEquals(alice.toString(), loadedRoot.owner);
    }

    @Test
    void corruptFileIsBackedUp() throws Exception {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        store.createRoot(1, 1);
        java.nio.file.Files.writeString(file, "{ this is not json");
        AuthStore recovered = new AuthStore(file);
        assertEquals(0, recovered.playerCount());
        assertEquals(0, recovered.inviteCount());
        try (var stream = java.nio.file.Files.list(file.getParent())) {
            assertTrue(stream.anyMatch(p -> p.getFileName().toString().contains(".corrupt-")));
        }
    }

    @Test
    void limitsAreEnforced() {
        AuthStore store = store();
        assertEquals(AuthStore.MAX_DEPTH, store.createRoot(AuthStore.MAX_DEPTH, AuthStore.MAX_COUNT).maxDepth);
        assertThrows(AuthException.class, () -> store.createRoot(AuthStore.MAX_DEPTH + 1, 0));
        assertThrows(AuthException.class, () -> store.createRoot(0, AuthStore.MAX_COUNT + 1));
        assertThrows(AuthException.class, () -> store.createRoot(-1, 0));
    }
}
