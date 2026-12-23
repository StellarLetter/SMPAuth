package me.stellarletter.smpauth.data;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AuthStoreExternalBindingTest {

    @TempDir
    Path dir;

    private AuthStore store() {
        return new AuthStore(dir.resolve("smpauth").resolve("data.json"));
    }

    @Test
    void bindingsPersistAndAreNormalized() {
        AuthStore store = store();
        UUID local = UUID.randomUUID();
        store.playerOrCreate(local, "Alice");
        UUID external = UUID.randomUUID();

        ExternalBinding binding = store.bindExternal(local, "mua", external.toString().toUpperCase());
        assertEquals("MUA", binding.provider);
        assertEquals(external.toString(), binding.externalUuid);
        assertEquals(local.toString(), binding.localUuid);
        assertNotNull(binding.boundAt);
        assertTrue(store.hasExternalBinding(local));
        assertEquals(1, store.externalBindings(local).size());
        assertSame(binding, store.bindExternal(local, "mua", external.toString()));

        AuthStore reloaded = store();
        ExternalBinding loaded = reloaded.externalBinding("MUA", external.toString());
        assertNotNull(loaded);
        assertEquals(local.toString(), loaded.localUuid);
        assertEquals(4, reloaded.rawData().version);
    }

    @Test
    void externalAccountCannotBindToTwoLocalProfiles() {
        AuthStore store = store();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID external = UUID.randomUUID();
        store.playerOrCreate(alice, "Alice");
        store.playerOrCreate(bob, "Bob");

        store.bindExternal(alice, "MUA", external.toString());
        AuthException error = assertThrows(AuthException.class,
                () -> store.bindExternal(bob, "MUA", external.toString()));
        assertTrue(error.getMessage().contains("其他玩家档案"));

        // 同一本地档案可以绑定多个外部账号（例如 MUA + Mojang，或多个 MUA 角色）。
        store.bindExternal(alice, "MUA", UUID.randomUUID().toString());
        store.bindExternal(alice, "MOJANG", external.toString());
        assertEquals(3, store.externalBindings(alice).size());
        assertFalse(store.hasExternalBinding(bob));
    }

    @Test
    void externallyBoundAccountCannotRedeemInviteWithoutOfflineCredential() {
        AuthStore store = store();
        InviteCode root = store.createRoot(1, 10);
        UUID local = UUID.randomUUID();
        store.playerOrCreate(local, "Alice");
        store.bindExternal(local, "MUA", UUID.randomUUID().toString());

        assertThrows(AuthException.class, () -> store.redeem(local, "Alice", root.code));
        assertNull(store.player(local).inviteCode);

        // 未建档的新玩家仍可正常兑换邀请码，之后由外部认证流程绑定。
        UUID newcomer = UUID.randomUUID();
        store.redeem(newcomer, "Bob", root.code);
        assertEquals(root.code, store.player(newcomer).inviteCode);
        assertFalse(store.hasExternalBinding(newcomer));
    }

    @Test
    void bindingRequiresExistingLocalProfileAndValidExternalUuid() {
        AuthStore store = store();
        UUID missing = UUID.randomUUID();
        assertThrows(AuthException.class,
                () -> store.bindExternal(missing, "MUA", UUID.randomUUID().toString()));

        UUID local = UUID.randomUUID();
        store.playerOrCreate(local, "Alice");
        assertThrows(AuthException.class, () -> store.bindExternal(local, "MUA", "not-a-uuid"));
        assertFalse(store.hasExternalBinding(local));
    }

    @Test
    void upgradesVersion3DataWithEmptyBindings() throws Exception {
        Path file = dir.resolve("smpauth").resolve("data.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"version\":3,\"players\":{},\"invites\":{},\"unrestrictedPlayers\":[]}\n");

        AuthStore store = new AuthStore(file);
        assertEquals(4, store.rawData().version);
        assertTrue(store.rawData().externalBindings.isEmpty());
    }
}
