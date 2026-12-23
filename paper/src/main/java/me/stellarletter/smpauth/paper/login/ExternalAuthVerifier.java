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
import java.util.UUID;

/**
 * 向 MUA Union 与 Mojang 的会话服务查询登录阶段客户端刚完成的 joinServer。
 *
 * <p>只做 HTTP 查询与“返回的名字是否等于登录名”的校验。返回的外部账号 UUID 仅用于
 * 外部身份绑定（{@code ExternalBinding}）；玩家身份仍由 Paper 离线模式按名字生成离线 UUID。</p>
 */
public final class ExternalAuthVerifier {

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");
    private static final String HAS_JOINED_PATH = "/sessionserver/session/minecraft/hasJoined";
    private static final String MOJANG_HAS_JOINED_PATH = "/session/minecraft/hasJoined";

    private final String muaBase;
    private final String whitelistSites;
    private final String mojangBase;
    private final Duration timeout;
    private final HttpClient client;

    public ExternalAuthVerifier(PaperSettings settings) {
        this.muaBase = settings.muaUnionBase();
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
            UUID muaId = hasJoined(muaBase + HAS_JOINED_PATH, encodedName, encodedServerId, username);
            if (muaId != null) {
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
                return new ExternalAuthResult(ExternalAuthProvider.MUA, whitelisted, username, muaId);
            }
        } catch (Exception e) {
            // Union 不可达或异常：继续尝试 Mojang，最后按外部认证失败回退 SMPAuth。
            LOGGER.warn("登录阶段外部认证 {}：MUA 查询失败：{}", username, e.toString());
        }

        try {
            UUID mojangId = hasJoined(mojangBase + MOJANG_HAS_JOINED_PATH, encodedName, encodedServerId, username);
            if (mojangId != null) {
                return new ExternalAuthResult(ExternalAuthProvider.MOJANG, false, username, mojangId);
            }
        } catch (Exception e) {
            // 视为外部认证失败。
            LOGGER.warn("登录阶段外部认证 {}：Mojang 查询失败：{}", username, e.toString());
        }
        return ExternalAuthResult.failed(username);
    }

    /** {@code hasJoined} 确认后返回外部账号 UUID；未确认/无效返回 null。 */
    private UUID hasJoined(String baseUrl, String encodedName, String encodedServerId, String username)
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
            return null;
        }
        JsonElement root = JsonParser.parseString(body);
        if (!root.isJsonObject()) {
            return null;
        }
        JsonObject object = root.getAsJsonObject();
        JsonElement name = object.get("name");
        JsonElement id = object.get("id");
        if (name == null || !name.isJsonPrimitive() || id == null || !id.isJsonPrimitive()) {
            return null;
        }
        if (!name.getAsString().equalsIgnoreCase(username)) {
            return null;
        }
        return parseUuid(id.getAsString());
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
