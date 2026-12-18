package me.stellarletter.smpauth;

import me.stellarletter.smpauth.net.AuthNetworking;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * SMPAuth —— 邀请码 + 客户端密钥 + 密码的服务器安全认证（Fabric 26.4）。
 *
 * <p>服务端主逻辑（{@link SMPAuthServer}）只在专用服务端且安装了 mc-worlds 时启用；
 * 客户端只加载 {@code SMPAuthClient}（密钥缓存与挑战应答）。</p>
 */
public final class SMPAuth implements ModInitializer {

    public static final String MOD_ID = "smpauth";
    public static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        AuthNetworking.registerPayloads();

        if (FabricLoader.getInstance().getEnvironmentType() != EnvType.SERVER) {
            // 客户端/整合服：只注册载荷。服务端逻辑不需要，也避免依赖 Worlds。
            return;
        }
        if (!FabricLoader.getInstance().isModLoaded("mc-worlds")) {
            LOGGER.error("未找到 mc-worlds（Worlds）模组。SMPAuth 的登录世界依赖它，认证功能不可用；"
                    + "为避免服务器无保护地开放，将拒绝所有玩家进入。请安装 Worlds 后重启。");
            // 这个分支不引用任何 Worlds 类，保证缺依赖时仍能加载。
            ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                    handler.player.connection.disconnect(
                            Component.literal("[认证] SMPAuth 需要服务端安装 mc-worlds (Worlds) 模组，当前无法认证，已拒绝进入。")));
            return;
        }
        SMPAuthServer.init();
    }
}
