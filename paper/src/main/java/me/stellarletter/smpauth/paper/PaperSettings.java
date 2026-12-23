package me.stellarletter.smpauth.paper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Paper 侧设置文件：{@code plugins/SMPAuth/settings.properties}。
 *
 * <p>与 Fabric 侧的 settings.properties 同名同语义的项：</p>
 * <ul>
 *   <li>{@code premium-check}：是否进行正版判定（默认 true；纯离线服务器设为 false，首次认证的
 *       {@code premium} 固定写 false）。</li>
 *   <li>{@code hub-world}：{@code /hub} 的目标世界，这里是 <strong>Bukkit 世界名</strong>（默认
 *       {@code world}），与 Fabric 侧的维度 id 写法不同（Paper 以世界名管理世界）。</li>
 * </ul>
 *
 * <p>Paper 新增 {@code world-groups}：世界组到世界列表的映射，替代 Fabric 侧 mc-worlds 的世界组。
 * 格式为分号分隔的多个 {@code 组=世界1,世界2,...}，组名不带命名空间时按 {@code minecraft:} 处理，
 * 因此与邀请码里保存的 {@code allowedGroups} 字符串（如 {@code minecraft:default}、
 * {@code manhunt:game}）一致；世界名使用 Bukkit 世界名（如 {@code world}、{@code world_nether}）。
 * 未出现在任何组里的世界按独立组 {@code minecraft:<世界名>} 处理。</p>
 */
public final class PaperSettings {

    public static final String FILE_NAME = "settings.properties";
    public static final String KEY_PREMIUM_CHECK = "premium-check";
    public static final String KEY_HUB_WORLD = "hub-world";
    public static final String KEY_WORLD_GROUPS = "world-groups";
    public static final String KEY_EXTERNAL_AUTH = "external-auth";
    public static final String KEY_MUA_UNION_BASE = "mua-union-base";
    public static final String KEY_MUA_WHITELIST_SITES = "mua-whitelist-sites";
    public static final String KEY_MUA_FORCE_OFFLINE_NAMES = "mua-force-offline-names";
    public static final String KEY_MOJANG_SESSION_BASE = "mojang-session-base";
    public static final String KEY_EXTERNAL_AUTH_TIMEOUT_MS = "external-auth-timeout-ms";
    public static final String DEFAULT_HUB_WORLD = "world";
    public static final String DEFAULT_WORLD_GROUPS = "default=world,world_nether,world_the_end";
    public static final String DEFAULT_GROUP_ID = "minecraft:default";
    public static final String DEFAULT_MUA_UNION_BASE = "https://skin.mualliance.ltd/api/union/yggdrasil";
    public static final String DEFAULT_MOJANG_SESSION_BASE = "https://sessionserver.mojang.com";
    public static final int DEFAULT_EXTERNAL_AUTH_TIMEOUT_MS = 5000;
    private static final Pattern SKIN_SITE_CODES = Pattern.compile("[A-Za-z0-9_]*");
    private static final Pattern FORCE_OFFLINE_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");
    private static final Pattern GROUP_ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9/._-]+");

    private final boolean premiumCheck;
    private final String hubWorld;
    private final Map<String, List<String>> worldGroups;
    private final boolean externalAuth;
    private final String muaUnionBase;
    private final String muaWhitelistSites;
    private final Set<String> muaForceOfflineNames;
    private final String mojangSessionBase;
    private final int externalAuthTimeoutMs;

    private PaperSettings(boolean premiumCheck, String hubWorld, Map<String, List<String>> worldGroups,
                          boolean externalAuth, String muaUnionBase, String muaWhitelistSites,
                          Set<String> muaForceOfflineNames, String mojangSessionBase, int externalAuthTimeoutMs) {
        this.premiumCheck = premiumCheck;
        this.hubWorld = hubWorld;
        this.worldGroups = worldGroups;
        this.externalAuth = externalAuth;
        this.muaUnionBase = muaUnionBase;
        this.muaWhitelistSites = muaWhitelistSites;
        this.muaForceOfflineNames = muaForceOfflineNames;
        this.mojangSessionBase = mojangSessionBase;
        this.externalAuthTimeoutMs = externalAuthTimeoutMs;
    }

    public boolean premiumCheck() {
        return premiumCheck;
    }

    public String hubWorld() {
        return hubWorld;
    }

    /** 世界组（组名已归一化为 {@code 命名空间:路径}）→ 世界名列表（按配置顺序）。 */
    public Map<String, List<String>> worldGroups() {
        return worldGroups;
    }

    public boolean externalAuth() {
        return externalAuth;
    }

    public String muaUnionBase() {
        return muaUnionBase;
    }

    public String muaWhitelistSites() {
        return muaWhitelistSites;
    }

    /** 强制按离线登录处理的玩家名（小写）；这些名字即使存在于 MUA Union 也不触发外部认证握手。 */
    public boolean isMuaForceOffline(String name) {
        return name != null && muaForceOfflineNames.contains(name.toLowerCase(Locale.ROOT));
    }

    public String mojangSessionBase() {
        return mojangSessionBase;
    }

    public int externalAuthTimeoutMs() {
        return externalAuthTimeoutMs;
    }

    public static PaperSettings load(Path file) {
        boolean premiumCheck = true;
        String hubWorld = DEFAULT_HUB_WORLD;
        Map<String, List<String>> worldGroups = new LinkedHashMap<>();
        String rawGroups = DEFAULT_WORLD_GROUPS;
        boolean externalAuth = true;
        String muaUnionBase = DEFAULT_MUA_UNION_BASE;
        String muaWhitelistSites = "";
        Set<String> muaForceOfflineNames = new LinkedHashSet<>();
        String mojangSessionBase = DEFAULT_MOJANG_SESSION_BASE;
        int externalAuthTimeoutMs = DEFAULT_EXTERNAL_AUTH_TIMEOUT_MS;
        if (Files.isRegularFile(file)) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException e) {
                LOGGER.warn("读取 SMPAuth 设置 {} 失败，使用默认值：{}", file, e.toString());
            }
            String value = properties.getProperty(KEY_PREMIUM_CHECK);
            if (value != null) {
                String normalized = value.trim().toLowerCase(Locale.ROOT);
                if ("false".equals(normalized)) {
                    premiumCheck = false;
                } else if ("true".equals(normalized)) {
                    premiumCheck = true;
                } else {
                    LOGGER.warn("SMPAuth 设置 {} 的 {} 值无效（{}），使用默认值 true",
                            file, KEY_PREMIUM_CHECK, value);
                }
            }
            String hub = properties.getProperty(KEY_HUB_WORLD);
            if (hub != null) {
                String trimmed = hub.trim();
                if (!trimmed.isEmpty()) {
                    hubWorld = trimmed;
                } else {
                    LOGGER.warn("SMPAuth 设置 {} 的 {} 值为空，使用默认值 {}", file, KEY_HUB_WORLD, DEFAULT_HUB_WORLD);
                }
            }
            String groups = properties.getProperty(KEY_WORLD_GROUPS);
            if (groups != null) {
                rawGroups = groups;
            }
            String external = properties.getProperty(KEY_EXTERNAL_AUTH);
            if (external != null) {
                String normalized = external.trim().toLowerCase(Locale.ROOT);
                if ("false".equals(normalized)) {
                    externalAuth = false;
                } else if ("true".equals(normalized)) {
                    externalAuth = true;
                } else {
                    LOGGER.warn("SMPAuth 设置 {} 的 {} 值无效（{}），使用默认值 true",
                            file, KEY_EXTERNAL_AUTH, external);
                }
            }
            muaUnionBase = normalizeHttpBase(file, KEY_MUA_UNION_BASE,
                    properties.getProperty(KEY_MUA_UNION_BASE), DEFAULT_MUA_UNION_BASE);
            mojangSessionBase = normalizeHttpBase(file, KEY_MOJANG_SESSION_BASE,
                    properties.getProperty(KEY_MOJANG_SESSION_BASE), DEFAULT_MOJANG_SESSION_BASE);
            String whitelist = properties.getProperty(KEY_MUA_WHITELIST_SITES);
            if (whitelist != null) {
                String trimmed = whitelist.trim();
                if (SKIN_SITE_CODES.matcher(trimmed).matches()) {
                    muaWhitelistSites = trimmed;
                } else {
                    LOGGER.warn("SMPAuth 设置 {} 的 {} 含非法字符（{}），已忽略该白名单",
                            file, KEY_MUA_WHITELIST_SITES, whitelist);
                }
            }
            String forceOffline = properties.getProperty(KEY_MUA_FORCE_OFFLINE_NAMES);
            if (forceOffline != null) {
                for (String entry : forceOffline.split(",")) {
                    String name = entry.trim();
                    if (name.isEmpty()) {
                        continue;
                    }
                    if (FORCE_OFFLINE_NAME.matcher(name).matches()) {
                        muaForceOfflineNames.add(name.toLowerCase(Locale.ROOT));
                    } else {
                        LOGGER.warn("SMPAuth 设置 {} 的 {} 含非法玩家名（{}），已忽略",
                                file, KEY_MUA_FORCE_OFFLINE_NAMES, name);
                    }
                }
            }
            String timeout = properties.getProperty(KEY_EXTERNAL_AUTH_TIMEOUT_MS);
            if (timeout != null) {
                try {
                    int parsed = Integer.parseInt(timeout.trim());
                    if (parsed >= 1000 && parsed <= 30000) {
                        externalAuthTimeoutMs = parsed;
                    } else {
                        LOGGER.warn("SMPAuth 设置 {} 的 {} 超出 1000~30000（{}），使用默认值 {}",
                                file, KEY_EXTERNAL_AUTH_TIMEOUT_MS, timeout, DEFAULT_EXTERNAL_AUTH_TIMEOUT_MS);
                    }
                } catch (NumberFormatException e) {
                    LOGGER.warn("SMPAuth 设置 {} 的 {} 不是整数（{}），使用默认值 {}",
                            file, KEY_EXTERNAL_AUTH_TIMEOUT_MS, timeout, DEFAULT_EXTERNAL_AUTH_TIMEOUT_MS);
                }
            }
        } else {
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(file,
                        "# SMPAuth settings (Paper)\n"
                                + "# premium-check=false: never detect premium accounts; the first-auth premium flag is recorded as false.\n"
                                + "# 只影响档案里的正版标记，不影响邀请码 / 客户端密钥 / 密码认证。\n"
                                + "premium-check=true\n"
                                + "# /hub 传送的目标世界（Bukkit 世界名），玩家会被送到该世界的出生点。\n"
                                + KEY_HUB_WORLD + "=" + DEFAULT_HUB_WORLD + "\n"
                                + "# 世界组 → 世界（Bukkit 世界名）：分号分隔多个组，组内逗号分隔世界名。\n"
                                + "# 组名不带命名空间时按 minecraft: 处理（与邀请码的 allowedGroups 对应）；未列出的世界\n"
                                + "# 视为独立的 minecraft:<世界名> 组。邀请码不写世界组 (= all) 时不受限制。\n"
                                + KEY_WORLD_GROUPS + "=" + DEFAULT_WORLD_GROUPS + "\n"
                                + "# 外部登录认证（需要服务器安装 PacketEvents）：MUA 联合认证 + Mojang 正版。\n"
                                + "# 外部认证失败后回退到 SMPAuth 基础认证；没有 SMPAuth 凭据时首次回退只能由管理员 /auth 放行。\n"
                                + KEY_EXTERNAL_AUTH + "=true\n"
                                + "# MUA Union Yggdrasil API 根。\n"
                                + KEY_MUA_UNION_BASE + "=" + DEFAULT_MUA_UNION_BASE + "\n"
                                + "# 白名单皮肤站代码（多个用 _ 连接，如 MUA_SJMC）；只有这些皮肤站的 MUA 新玩家免邀请码。\n"
                                + KEY_MUA_WHITELIST_SITES + "=\n"
                                + "# 强制离线名单（逗号分隔的玩家名）：这些名字即使存在于 MUA Union 也按离线登录处理，\n"
                                + "# 不触发登录阶段外部认证握手（用于名字恰好是 Union 档案、但玩家实际用离线启动的情况）。\n"
                                + KEY_MUA_FORCE_OFFLINE_NAMES + "=\n"
                                + "# Mojang 会话服基址（正版外部认证）。\n"
                                + KEY_MOJANG_SESSION_BASE + "=" + DEFAULT_MOJANG_SESSION_BASE + "\n"
                                + "# 外部认证 HTTP 超时（毫秒，1000~30000）。\n"
                                + KEY_EXTERNAL_AUTH_TIMEOUT_MS + "=" + DEFAULT_EXTERNAL_AUTH_TIMEOUT_MS + "\n",
                        StandardCharsets.UTF_8);
            } catch (IOException e) {
                LOGGER.warn("创建默认 SMPAuth 设置 {} 失败：{}", file, e.toString());
            }
        }
        worldGroups.putAll(parseWorldGroups(rawGroups));
        return new PaperSettings(premiumCheck, hubWorld, Collections.unmodifiableMap(worldGroups),
                externalAuth, muaUnionBase, muaWhitelistSites, Collections.unmodifiableSet(muaForceOfflineNames),
                mojangSessionBase, externalAuthTimeoutMs);
    }

    private static String normalizeHttpBase(Path file, String key, String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            LOGGER.warn("SMPAuth 设置 {} 的 {} 为空，使用默认值 {}", file, key, fallback);
            return fallback;
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && uri.getHost() != null) {
                return value;
            }
        } catch (IllegalArgumentException ignored) {
            // fall through to warning
        }
        LOGGER.warn("SMPAuth 设置 {} 的 {} 不是合法的 http(s) 地址（{}），使用默认值 {}",
                file, key, raw, fallback);
        return fallback;
    }

    /**
     * 解析 {@code world-groups}：{@code 组=世界1,世界2;组2=世界3}。
     * 非法条目跳过并记录警告；同名组按出现顺序合并世界列表（去重）。
     */
    public static Map<String, List<String>> parseWorldGroups(String raw) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return groups;
        }
        for (String entry : raw.split(";")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                LOGGER.warn("world-groups 条目格式不正确（应为 组=世界1,世界2）：{}", trimmed);
                continue;
            }
            String rawGroup = trimmed.substring(0, eq).trim();
            String group = normalizeGroupId(rawGroup);
            if (group == null) {
                LOGGER.warn("world-groups 的组名不合法：{}", rawGroup);
                continue;
            }
            List<String> worlds = new ArrayList<>();
            for (String world : trimmed.substring(eq + 1).split(",")) {
                String name = world.trim();
                if (!name.isEmpty()) {
                    worlds.add(name);
                }
            }
            if (worlds.isEmpty()) {
                LOGGER.warn("world-groups 的组 {} 没有配置任何世界，已忽略", group);
                continue;
            }
            Set<String> merged = new LinkedHashSet<>(groups.getOrDefault(group, List.of()));
            merged.addAll(worlds);
            groups.put(group, List.copyOf(merged));
        }
        return groups;
    }

    /**
     * 世界组 ID 归一化：去空白、转小写；不带命名空间时补 {@code minecraft:}；{@code all}/{@code *}
     * 与非法 ID 返回 null（{@code all} 在邀请码里是“全部”的保留字，不能用作组名）。
     */
    public static String normalizeGroupId(String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || "all".equals(id) || "*".equals(id)) {
            return null;
        }
        if (id.indexOf(':') < 0) {
            id = "minecraft:" + id;
        }
        return GROUP_ID.matcher(id).matches() ? id : null;
    }
}
