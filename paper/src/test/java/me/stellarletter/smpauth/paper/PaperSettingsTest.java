package me.stellarletter.smpauth.paper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperSettingsTest {

    @TempDir
    Path dir;

    @Test
    void missingFileCreatesDefaults() throws Exception {
        Path file = dir.resolve("smpauth").resolve("settings.properties");
        PaperSettings settings = PaperSettings.load(file);
        assertTrue(settings.premiumCheck());
        assertEquals("world", settings.hubWorld());
        assertTrue(Files.exists(file));
        String text = Files.readString(file);
        assertTrue(text.contains("premium-check=true"));
        assertTrue(text.contains("hub-world=world"));
        assertTrue(text.contains("world-groups=default=world,world_nether,world_the_end"));
        assertEquals(List.of("world", "world_nether", "world_the_end"),
                settings.worldGroups().get("minecraft:default"));
    }

    @Test
    void readsPremiumCheckAndHubWorld() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "premium-check=false\nhub-world = lobby\n");
        PaperSettings settings = PaperSettings.load(file);
        assertFalse(settings.premiumCheck());
        assertEquals("lobby", settings.hubWorld());
    }

    @Test
    void invalidValuesFallBackToDefaults() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "premium-check=maybe\nhub-world=\n");
        PaperSettings settings = PaperSettings.load(file);
        assertTrue(settings.premiumCheck());
        assertEquals("world", settings.hubWorld());
    }

    @Test
    void parsesMultipleGroupsWithNamespacesAndDefaultNamespace() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "world-groups=default=world, world_nether;manhunt:game=game_world,game_nether;lobby=lobby\n");
        PaperSettings settings = PaperSettings.load(file);
        Map<String, List<String>> groups = settings.worldGroups();
        assertEquals(List.of("world", "world_nether"), groups.get("minecraft:default"));
        assertEquals(List.of("game_world", "game_nether"), groups.get("manhunt:game"));
        assertEquals(List.of("lobby"), groups.get("minecraft:lobby"));
    }

    @Test
    void duplicateGroupsAreMergedInOrder() {
        Map<String, List<String>> groups = PaperSettings.parseWorldGroups("default=world;default=world_nether,world_the_end");
        assertEquals(List.of("world", "world_nether", "world_the_end"), groups.get("minecraft:default"));
    }

    @Test
    void invalidEntriesAreSkipped() {
        Map<String, List<String>> groups = PaperSettings.parseWorldGroups(
                "broken;=x;all=world;default=ok;empty=;bad group=world");
        assertEquals(1, groups.size());
        assertEquals(List.of("ok"), groups.get("minecraft:default"));
    }

    @Test
    void normalizesGroupIds() {
        assertEquals("minecraft:default", PaperSettings.normalizeGroupId("Default"));
        assertEquals("manhunt:game", PaperSettings.normalizeGroupId(" manhunt:game "));
        assertEquals("minecraft:world", PaperSettings.normalizeGroupId("world"));
        assertNull(PaperSettings.normalizeGroupId("all"));
        assertNull(PaperSettings.normalizeGroupId("*"));
        assertNull(PaperSettings.normalizeGroupId("bad group"));
        assertNull(PaperSettings.normalizeGroupId(""));
        assertNull(PaperSettings.normalizeGroupId(null));
    }
}
