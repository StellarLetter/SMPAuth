package me.stellarletter.smpauth.auth;

import me.stellarletter.smpauth.SMPAuth;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * SMPAuth 设置文件：{@code config/smpauth/settings.properties}。
 *
 * <p>{@code premium-check=false} 时完全不做正版判定：首次认证时 {@code premium} 固定写
 * {@code false}，不会调用 {@link VerifiedAccountCheck}。用于纯离线服务器（含关闭了正版验证的
 * ZstdNet 服务器）。该开关只影响档案里的正版标记，不影响邀请码/密钥/密码认证本身。</p>
 *
 * <p>{@code hub-world} 是 {@code /hub} 传送的目标世界（维度 id，默认 {@code minecraft:overworld}），
 * 玩家会被送到该世界的出生点。</p>
 */
public final class AuthSettings {

    public static final String FILE_NAME = "settings.properties";
    public static final String KEY_PREMIUM_CHECK = "premium-check";
    public static final String KEY_HUB_WORLD = "hub-world";
    public static final Identifier DEFAULT_HUB_WORLD = Identifier.withDefaultNamespace("overworld");

    private final boolean premiumCheck;
    private final Identifier hubWorld;

    private AuthSettings(boolean premiumCheck, Identifier hubWorld) {
        this.premiumCheck = premiumCheck;
        this.hubWorld = hubWorld;
    }

    public boolean premiumCheck() {
        return premiumCheck;
    }

    public Identifier hubWorld() {
        return hubWorld;
    }

    public static AuthSettings load(Path file) {
        boolean premiumCheck = true;
        Identifier hubWorld = DEFAULT_HUB_WORLD;
        if (Files.isRegularFile(file)) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException e) {
                SMPAuth.LOGGER.warn("读取 SMPAuth 设置 {} 失败，使用默认值：{}", file, e.toString());
            }
            String value = properties.getProperty(KEY_PREMIUM_CHECK);
            if (value != null) {
                String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
                if ("false".equals(normalized)) {
                    premiumCheck = false;
                } else if ("true".equals(normalized)) {
                    premiumCheck = true;
                } else {
                    SMPAuth.LOGGER.warn("SMPAuth 设置 {} 的 {} 值无效（{}），使用默认值 true",
                            file, KEY_PREMIUM_CHECK, value);
                }
            }
            String hub = properties.getProperty(KEY_HUB_WORLD);
            if (hub != null) {
                Identifier parsed = Identifier.tryParse(hub.trim());
                if (parsed != null) {
                    hubWorld = parsed;
                } else {
                    SMPAuth.LOGGER.warn("SMPAuth 设置 {} 的 {} 值无效（{}），使用默认值 {}",
                            file, KEY_HUB_WORLD, hub, DEFAULT_HUB_WORLD);
                }
            }
        } else {
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(file,
                        "# SMPAuth settings\n"
                                + "# premium-check=false: never detect premium accounts; the first-auth premium flag is recorded as false.\n"
                                + "# 只影响档案里的正版标记，不影响邀请码 / 客户端密钥 / 密码认证。\n"
                                + "premium-check=true\n"
                                + "# /hub 传送的目标世界（维度 id），玩家会被送到该世界的出生点。\n"
                                + KEY_HUB_WORLD + "=" + DEFAULT_HUB_WORLD + "\n",
                        StandardCharsets.UTF_8);
            } catch (IOException e) {
                SMPAuth.LOGGER.warn("创建默认 SMPAuth 设置 {} 失败：{}", file, e.toString());
            }
        }
        return new AuthSettings(premiumCheck, hubWorld);
    }
}
