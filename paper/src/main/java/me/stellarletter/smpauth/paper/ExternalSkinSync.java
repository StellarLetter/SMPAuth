package me.stellarletter.smpauth.paper;

import me.stellarletter.smpauth.paper.login.ExternalAuthProvider;
import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.property.SkinIdentifier;
import net.skinsrestorer.api.property.SkinProperty;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.UUID;

/**
 * SkinsRestorer（可选依赖）集成：把外部认证 {@code hasJoined} 返回的已签名 {@code textures} 属性
 * 保存为该玩家在 SkinsRestorer 中的皮肤并立即应用。
 *
 * <p>只在 SkinsRestorer 已启用时由 {@link AuthManager} 调用。本类直接引用 SkinsRestorer API
 * （compileOnly，运行时由已安装的 SkinsRestorer 插件提供），未安装时不会被加载。</p>
 */
final class ExternalSkinSync {

    private ExternalSkinSync() {
    }

    static void apply(Plugin plugin, UUID playerId, ExternalAuthProvider provider, String value, String signature) {
        SkinsRestorer api;
        try {
            api = SkinsRestorerProvider.get();
        } catch (Throwable t) {
            SMPAuthPlugin.LOGGER.warn("SkinsRestorer API 不可用，跳过外部认证皮肤同步：{}", t.toString());
            return;
        }

        SkinProperty property = SkinProperty.of(value, signature);
        String skinName = "smpauth-" + provider.name().toLowerCase(Locale.ROOT) + "-" + playerId;
        SkinIdentifier identifier = SkinIdentifier.ofCustom(skinName);
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    api.getSkinStorage().setCustomSkinData(skinName, property);
                    api.getPlayerStorage().setSkinIdOfPlayer(playerId, identifier);
                } catch (Throwable t) {
                    SMPAuthPlugin.LOGGER.warn("{} 的外部认证皮肤保存失败：{}", playerId, t.toString());
                }
                try {
                    Bukkit.getScheduler().runTask(plugin, () -> applyOnline(api, playerId, provider, property));
                } catch (Throwable t) {
                    SMPAuthPlugin.LOGGER.warn("{} 的外部认证皮肤应用调度失败：{}", playerId, t.toString());
                }
            });
        } catch (Throwable t) {
            SMPAuthPlugin.LOGGER.warn("{} 的外部认证皮肤保存调度失败：{}", playerId, t.toString());
        }
    }

    private static void applyOnline(SkinsRestorer api, UUID playerId, ExternalAuthProvider provider,
                                    SkinProperty property) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            api.getSkinApplier(Player.class).applySkin(player, property);
            SMPAuthPlugin.LOGGER.info("{} 的外部认证皮肤已应用（{}）", player.getName(), provider.label());
        } catch (Throwable t) {
            SMPAuthPlugin.LOGGER.warn("应用 {} 的外部认证皮肤失败：{}", player.getName(), t.toString());
        }
    }
}
