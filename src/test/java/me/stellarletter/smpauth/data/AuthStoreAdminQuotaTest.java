package me.stellarletter.smpauth.data;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreAdminQuotaTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    @Test
    void raisesExistingBoundInviteLimitsAndRemaining() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 2);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", AuthCrypto.formatCode(root.code));
        InviteCode child = store.createChild(alice, 1, 1);
        assertEquals(1, root.remaining);

        InviteCode raised = store.adjustQuota(alice, 5, 4);
        assertEquals(5, raised.maxDepth);
        assertEquals(4, raised.maxCount);
        // 已用 1 个子码名额（2-1=1），数量上限 +2 后剩余 = 1 + 2 = 3
        assertEquals(3, raised.remaining);
        // 已经创建的 child 自己的上限不会被追溯修改
        assertEquals(1, child.maxDepth);
        assertEquals(1, child.maxCount);
        assertSame(root, raised);
    }

    @Test
    void cannotLowerOrKeepSameLimits() {
        AuthStore store = store();
        InviteCode root = store.createRoot(3, 2);
        UUID alice = UUID.randomUUID();
        store.redeem(alice, "Alice", root.code);
        assertThrows(AuthException.class, () -> store.adjustQuota(alice, 2, 2));
        assertThrows(AuthException.class, () -> store.adjustQuota(alice, 3, 1));
        assertThrows(AuthException.class, () -> store.adjustQuota(alice, 3, 2));
        // 只提升一个维度是允许的
        assertEquals(4, store.adjustQuota(alice, 4, 2).maxDepth);
        assertEquals(4, root.maxDepth);
        assertEquals(2, root.maxCount);
        assertEquals(2, root.remaining);
    }

    @Test
    void grantsPersonalInviteToPlayerWithoutCode() {
        AuthStore store = store();
        UUID bob = UUID.randomUUID();
        PlayerRecord record = store.playerOrCreate(bob, "Bob");
        assertNull(record.inviteCode);

        InviteCode granted = store.adjustQuota(bob, 2, 3);
        assertEquals(bob.toString(), granted.owner);
        assertEquals("Bob", granted.ownerName);
        assertNotNull(granted.redeemedAt);
        assertTrue(granted.root);
        assertEquals(granted.code, record.inviteCode);
        assertEquals(2, granted.maxDepth);
        assertEquals(3, granted.maxCount);
        assertEquals(3, granted.remaining);

        InviteCode child = store.createChild(bob, 1, 2);
        assertEquals(granted.code, child.parent);
        assertEquals(2, granted.remaining);
        assertEquals(bob.toString(), child.creator);
    }

    @Test
    void rejectsUnknownPlayerAndOutOfRangeValues() {
        AuthStore store = store();
        assertThrows(AuthException.class, () -> store.adjustQuota(UUID.randomUUID(), 1, 1));
        UUID bob = UUID.randomUUID();
        store.playerOrCreate(bob, "Bob");
        assertThrows(AuthException.class, () -> store.adjustQuota(bob, AuthStore.MAX_DEPTH + 1, 1));
        assertThrows(AuthException.class, () -> store.adjustQuota(bob, 1, AuthStore.MAX_COUNT + 1));
    }

    @Test
    void adjustedQuotaPersistsAcrossReload() {
        Path file = dir.resolve("smpauth").resolve("data.json");
        AuthStore store = new AuthStore(file);
        UUID bob = UUID.randomUUID();
        store.playerOrCreate(bob, "Bob");
        InviteCode granted = store.adjustQuota(bob, 2, 3);
        InviteCode child = store.createChild(bob, 1, 1);

        AuthStore reloaded = new AuthStore(file);
        PlayerRecord record = reloaded.player(bob);
        InviteCode reloadedGrant = reloaded.invite(granted.code);
        assertEquals(granted.code, record.inviteCode);
        assertEquals(2, reloadedGrant.maxDepth);
        assertEquals(3, reloadedGrant.maxCount);
        assertEquals(2, reloadedGrant.remaining);
        assertEquals(child.code, reloaded.invite(child.code).code);
    }
}
