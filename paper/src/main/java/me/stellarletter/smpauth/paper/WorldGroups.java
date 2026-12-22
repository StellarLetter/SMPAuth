package me.stellarletter.smpauth.paper;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 世界组解析（纯逻辑，不依赖 Bukkit）：组名到世界名列表的映射来自 {@code settings.properties}
 * 的 {@code world-groups}，替代 Fabric 侧 mc-worlds 的世界组。邀请码里保存的 {@code allowedGroups}
 * 仍是原来的组 ID 字符串（不带命名空间时按 {@code minecraft:} 处理；空 = 全部）。
 */
public final class WorldGroups {

    private final Map<String, List<String>> groups;

    public WorldGroups(Map<String, List<String>> groups) {
        this.groups = groups;
    }

    public Map<String, List<String>> groups() {
        return groups;
    }

    /** 世界所在的组：按配置顺序找到第一个包含该世界的组；未配置的世界视为 {@code minecraft:<世界名>}。 */
    public String groupOfWorld(String worldName) {
        if (worldName == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
            for (String world : entry.getValue()) {
                if (world.equalsIgnoreCase(worldName)) {
                    return entry.getKey();
                }
            }
        }
        return PaperSettings.normalizeGroupId(worldName);
    }

    /** 当前世界是否在玩家的允许组列表里；允许组为 null/空表示全部（不受限）。 */
    public boolean isAllowed(String worldName, List<String> allowedGroups) {
        if (allowedGroups == null || allowedGroups.isEmpty()) {
            return true;
        }
        String group = groupOfWorld(worldName);
        return group != null && allowedGroups.contains(group);
    }

    /**
     * 玩家允许范围内第一个可用的世界：按 {@code allowedGroups} 的顺序（邀请码创建时的顺序），
     * 每个组内按 {@code world-groups} 配置的顺序，取第一个 {@code available} 的世界。
     *
     * <p>允许组为空（不受限）时取 {@code minecraft:default} 组（不存在则取第一个配置的组）。</p>
     */
    public String firstWorld(List<String> allowedGroups, Predicate<String> available) {
        if (allowedGroups == null || allowedGroups.isEmpty()) {
            List<String> worlds = groups.get(PaperSettings.DEFAULT_GROUP_ID);
            if (worlds == null && !groups.isEmpty()) {
                worlds = groups.values().iterator().next();
            }
            if (worlds != null) {
                for (String world : worlds) {
                    if (available.test(world)) {
                        return world;
                    }
                }
            }
            return null;
        }
        for (String allowed : allowedGroups) {
            String group = PaperSettings.normalizeGroupId(allowed);
            if (group == null) {
                continue;
            }
            List<String> worlds = groups.get(group);
            if (worlds == null) {
                continue;
            }
            for (String world : worlds) {
                if (available.test(world)) {
                    return world;
                }
            }
        }
        return null;
    }

    /** 供日志/提示使用：世界名转成组 ID（未配置的世界为 {@code minecraft:<世界名>}）。 */
    public String describeWorld(String worldName) {
        String group = groupOfWorld(worldName);
        return group == null ? String.valueOf(worldName).toLowerCase(Locale.ROOT) : group;
    }
}
