package me.stellarletter.smpauth.paper.login;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.stellarletter.smpauth.paper.PaperSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 向 MUA Union 与 Mojang 的会话服务查询登录阶段客户端刚完成的 joinServer。
 *
 * <p>只做 HTTP 查询与“返回的名字是否等于登录名”的校验，并保留 {@code hasJoined} 返回的
 * 已签名 {@code textures} 属性，供玩家认证成功后同步给可选的 SkinsRestorer。返回的外部账号
 * UUID 仅用于外部身份绑定（{@code ExternalBinding}）；玩家身份仍由 Paper 离线模式按名字生成离线 UUID。</p>
 */
public final class ExternalAuthVerifier {

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");
    private static final String HAS_JOINED_PATH = "/sessionserver/session/minecraft/hasJoined";
    private static final String MOJANG_HAS_JOINED_PATH = "/session/minecraft/hasJoined";
    private static final String UNION_PROFILE_BY_NAME_PATH = "/profile/mapped/byname/";
    private static final long UNION_PROFILE_CACHE_TTL_MS = 5L * 60_000L;

    private final String muaBase;
    private final String unionProfileBase;
    private final String whitelistSites;
    private final String mojangBase;
    private final Duration timeout;
    private final HttpClient client;
    private final Map<String, UnionProfileEntry> unionProfileCache = new ConcurrentHashMap<>();

    public ExternalAuthVerifier(PaperSettings settings) {
        this.muaBase = settings.muaUnionBase();
        this.unionProfileBase = unionProfileBase(settings.muaUnionBase());
        this.whitelistSites = settings.muaWhitelistSites();
        this.mojangBase = settings.mojangSessionBase();
        this.timeout = Duration.ofMillis(settings.externalAuthTimeoutMs());
        this.client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public ExternalAuthResult verify(String username, String serverId) {
        String encodedName = URLEncoder.encode(username, StandardCharsets.UTF_8);
        String encodedServerId = URLEncoder.encode(serverId, StandardCharsets.UTF_8);

        try {
            HasJoinedResponse mua = hasJoined(muaBase + HAS_JOINED_PATH, encodedName, encodedServerId, username);
            if (mua != null) {
                boolean whitelisted = false;
                if (!whitelistSites.isEmpty()) {
                    try {
                        whitelisted = hasJoined(
                                muaBase + "/only/" + whitelistSites + HAS_JOINED_PATH,
                                encodedName, encodedServerId, username) != null;
                    } catch (Exception ignored) {
                        // 白名单查询失败时按“不在白名单”处理：照常外部认证，但不能免邀请码。
                    }
                }
                return new ExternalAuthResult(ExternalAuthProvider.MUA, whitelisted, username, mua.uuid(), mua.skin());
            }
        } catch (Exception e) {
            // Union 不可达或异常：继续尝试 Mojang，最后按外部认证失败回退 SMPAuth。
            LOGGER.warn("登录阶段外部认证 {}：MUA 查询失败：{}", username, e.toString());
        }

        try {
            HasJoinedResponse mojang = hasJoined(mojangBase + MOJANG_HAS_JOINED_PATH, encodedName, encodedServerId, username);
            if (mojang != null) {
                return new ExternalAuthResult(ExternalAuthProvider.MOJANG, false, username, mojang.uuid(), mojang.skin());
            }
        } catch (Exception e) {
            // 视为外部认证失败。
            LOGGER.warn("登录阶段外部认证 {}：Mojang 查询失败：{}", username, e.toString());
        }
        return ExternalAuthResult.failed(username);
    }

    /**
     * 该名字是否是 MUA Union 档案且档案 UUID 等于登录时声明的 UUID。
     *
     * <p>用于 LoginStart 声明的 UUID 恰好等于离线 UUID 的情况：Blessing Skin 默认按角色名生成
     * UUID，MUA 账号因此常常和离线 UUID 相同。只查 Union 的 profile 映射（不查 hasJoined，
     * 后者需要本次登录刚完成的 joinServer），结果做短 TTL 缓存。</p>
     */
    public boolean isUnionProfile(String username, UUID claimedUuid) {
        if (username == null || claimedUuid == null) {
            return false;
        }
        String key = username.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        UnionProfileEntry cached = unionProfileCache.get(key);
        if (cached != null && cached.expiresAtMs > now) {
            return cached.matched;
        }
        boolean matched = false;
        try {
            String encodedName = URLEncoder.encode(username, StandardCharsets.UTF_8);
            URI uri = URI.create(unionProfileBase + UNION_PROFILE_BY_NAME_PATH + encodedName);
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 200) {
                UUID unionUuid = parseUnionProfileUuid(response.body());
                matched = claimedUuid.equals(unionUuid);
                if (unionUuid == null) {
                    LOGGER.info("登录阶段外部认证 {}：MUA Union 档案查询返回内容无法解析 uuid：{}",
                            username, abbreviate(response.body()));
                } else if (!matched) {
                    LOGGER.info("登录阶段外部认证 {}：MUA Union 档案 UUID {} 与登录声明的 UUID {} 不一致",
                            username, unionUuid, claimedUuid);
                }
            } else if (response.statusCode() == 404) {
                LOGGER.info("登录阶段外部认证 {}：MUA Union 档案查询未命中（404）", username);
            } else {
                LOGGER.info("登录阶段外部认证 {}：MUA Union 档案查询返回 HTTP {}", username, response.statusCode());
            }
        } catch (Exception e) {
            LOGGER.warn("登录阶段外部认证 {}：MUA Union 档案查询失败：{}", username, e.toString());
        }
        unionProfileCache.put(key, new UnionProfileEntry(now + UNION_PROFILE_CACHE_TTL_MS, matched));
        return matched;
    }

    /**
     * Union 的 profile 查询接口在 Union 根（{@code .../api/union}）下，而 Yggdrasil（含
     * {@code /only/..}、{@code /excludes/..} 变体）在 {@code .../api/union/yggdrasil...} 下，
     * 因此要从 {@code mua-union-base} 中去掉 {@code /yggdrasil} 及其后面的路径。
     */
    static String unionProfileBase(String muaUnionBase) {
        if (muaUnionBase == null) {
            return "";
        }
        String base = muaUnionBase.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        int index = base.indexOf("/yggdrasil");
        return index > 0 ? base.substring(0, index) : base;
    }

    /** 解析 Union profile 映射响应里的 uuid 字段；格式不对返回 null。 */
    static UUID parseUnionProfileUuid(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                return null;
            }
            JsonElement uuid = root.getAsJsonObject().get("uuid");
            if (uuid == null || !uuid.isJsonPrimitive()) {
                return null;
            }
            return parseUuid(uuid.getAsString());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final class UnionProfileEntry {
        final long expiresAtMs;
        final boolean matched;

        UnionProfileEntry(long expiresAtMs, boolean matched) {
            this.expiresAtMs = expiresAtMs;
            this.matched = matched;
        }
    }

    /** {@code hasJoined} 确认后返回外部账号 UUID 与已签名皮肤；未确认/无效返回 null。 */
    private HasJoinedResponse hasJoined(String baseUrl, String encodedName, String encodedServerId, String username)
            throws Exception {
        URI uri = URI.create(baseUrl + "?username=" + encodedName + "&serverId=" + encodedServerId);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            if (response.statusCode() != 204) {
                LOGGER.info("登录阶段外部认证查询未命中：{} 返回 HTTP {}", baseUrl, response.statusCode());
            }
            return null;
        }
        String body = response.body();
        if (body == null || body.isBlank()) {
            LOGGER.info("登录阶段外部认证查询返回空响应：{}", baseUrl);
            return null;
        }
        JsonElement root = JsonParser.parseString(body);
        if (!root.isJsonObject()) {
            LOGGER.info("登录阶段外部认证查询返回非 JSON 对象：{}：{}", baseUrl, abbreviate(body));
            return null;
        }
        JsonObject object = root.getAsJsonObject();
        JsonElement name = object.get("name");
        JsonElement id = object.get("id");
        if (name == null || !name.isJsonPrimitive() || id == null || !id.isJsonPrimitive()) {
            LOGGER.info("登录阶段外部认证查询返回内容缺少 name/id：{}：{}", baseUrl, abbreviate(body));
            return null;
        }
        if (!name.getAsString().equalsIgnoreCase(username)) {
            LOGGER.info("登录阶段外部认证 {}：{} 返回名字 {} 与登录名不一致", username, baseUrl, name.getAsString());
            return null;
        }
        UUID uuid = parseUuid(id.getAsString());
        if (uuid == null) {
            LOGGER.info("登录阶段外部认证 {}：{} 返回的 id 不是合法 UUID：{}", username, baseUrl, id.getAsString());
            return null;
        }
        return new HasJoinedResponse(uuid, parseTextures(object));
    }

    /** 从 hasJoined 的 properties 中取已签名的 textures 属性；没有或缺少签名时返回 null。 */
    static ExternalAuthResult.SkinTextures parseTextures(JsonObject profile) {
        JsonElement properties = profile.get("properties");
        if (properties == null || !properties.isJsonArray()) {
            return null;
        }
        for (JsonElement element : properties.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject property = element.getAsJsonObject();
            JsonElement name = property.get("name");
            if (name == null || !name.isJsonPrimitive() || !"textures".equals(name.getAsString())) {
                continue;
            }
            JsonElement value = property.get("value");
            JsonElement signature = property.get("signature");
            if (value == null || !value.isJsonPrimitive() || signature == null || !signature.isJsonPrimitive()) {
                continue;
            }
            String textureValue = value.getAsString();
            String textureSignature = signature.getAsString();
            if (!textureValue.isEmpty() && !textureSignature.isEmpty()) {
                return new ExternalAuthResult.SkinTextures(textureValue, textureSignature);
            }
        }
        return null;
    }

    private record HasJoinedResponse(UUID uuid, ExternalAuthResult.SkinTextures skin) {
    }

    private static String abbreviate(String body) {
        String trimmed = body.replaceAll("\\s+", " ").trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "…";
    }

    /**
     * 解析 hasJoined 返回的 UUID。Mojang 的接口返回不带连字符的 32 位十六进制，
     * Union/白名单皮肤站可能返回带连字符格式，两种都接受；非法返回 null。
     */
    static UUID parseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.length() == 32) {
            value = value.substring(0, 8) + "-" + value.substring(8, 12) + "-" + value.substring(12, 16)
                    + "-" + value.substring(16, 20) + "-" + value.substring(20);
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
