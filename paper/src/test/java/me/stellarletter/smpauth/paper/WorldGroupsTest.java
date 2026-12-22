package me.stellarletter.smpauth.paper;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldGroupsTest {

    private static WorldGroups groups() {
        return new WorldGroups(PaperSettings.parseWorldGroups(
                "default=world,world_nether,world_the_end;manhunt:game=game_world,game_nether"));
    }

    @Test
    void resolvesWorldToConfiguredGroup() {
        WorldGroups groups = groups();
        assertEquals("minecraft:default", groups.groupOfWorld("world"));
        assertEquals("minecraft:default", groups.groupOfWorld("WORLD_NETHER"));
        assertEquals("manhunt:game", groups.groupOfWorld("game_world"));
        assertEquals("minecraft:unlisted", groups.groupOfWorld("unlisted"));
        assertNull(groups.groupOfWorld(null));
    }

    @Test
    void unrestrictedPlayersAreAllowedEverywhere() {
        WorldGroups groups = groups();
        assertTrue(groups.isAllowed("anything", null));
        assertTrue(groups.isAllowed("anything", List.of()));
    }

    @Test
    void checksAllowedGroupsByGroupId() {
        WorldGroups groups = groups();
        assertTrue(groups.isAllowed("world", List.of("minecraft:default")));
        assertFalse(groups.isAllowed("game_world", List.of("minecraft:default")));
        assertTrue(groups.isAllowed("game_world", List.of("manhunt:game", "minecraft:default")));
        assertFalse(groups.isAllowed("unlisted", List.of("minecraft:default")));
        // 允许组里不存在的组（配置里没有）永远匹配不到
        assertFalse(groups.isAllowed("world", List.of("minecraft:missing")));
    }

    @Test
    void firstWorldFollowsAllowedOrderThenConfigOrder() {
        WorldGroups groups = groups();
        assertEquals("game_world",
                groups.firstWorld(List.of("manhunt:game", "minecraft:default"), world -> true));
        assertEquals("world",
                groups.firstWorld(List.of("minecraft:default", "manhunt:game"), world -> true));
        assertEquals("game_nether",
                groups.firstWorld(List.of("manhunt:game"), world -> !world.equals("game_world")));
        assertNull(groups.firstWorld(List.of("minecraft:unlisted"), world -> true));
        assertNull(groups.firstWorld(List.of("manhunt:game"), world -> false));
    }

    @Test
    void unrestrictedFirstWorldFallsBackToDefaultGroup() {
        WorldGroups groups = groups();
        assertEquals("world", groups.firstWorld(null, world -> true));
        assertEquals("world_nether", groups.firstWorld(List.of(), world -> !world.equals("world")));

        WorldGroups noDefault = new WorldGroups(Map.of("other:group", List.of("other_world")));
        assertEquals("other_world", noDefault.firstWorld(null, world -> true));
    }
}
