package me.stellarletter.smpauth.paper;

import com.github.retrooper.packetevents.PacketEvents;
import me.stellarletter.smpauth.paper.login.ExternalAuthPacketListener;
import me.stellarletter.smpauth.paper.login.ExternalAuthResults;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.Messenger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * SMPAuth —— Paper 插件入口（邀请码 + 客户端密钥 + 密码认证）。
 *
 * <p>注册 PLAY 阶段插件消息、事件监听、命令和每 5 tick 的维护任务。数据与设置位于
 * {@code plugins/SMPAuth/}（{@code data.json}、{@code settings.properties}）。</p>
 */
public final class SMPAuthPlugin extends JavaPlugin {

    public static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");

    private AuthManager manager;
    private ExternalAuthPacketListener externalAuthListener;

    @Override
    public void onEnable() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            LOGGER.warn("无法创建数据目录 {}", getDataFolder());
        }
        this.manager = new AuthManager(this);
        this.manager.start();

        ExternalAuthResults.clear();
        applyExternalAuth();

        Messenger messenger = getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(this, PaperProtocol.CHANNEL_CHALLENGE);
        messenger.registerOutgoingPluginChannel(this, PaperProtocol.CHANNEL_KEY);
        messenger.registerIncomingPluginChannel(this, PaperProtocol.CHANNEL_PROOF, this::onPluginMessage);
        messenger.registerIncomingPluginChannel(this, PaperProtocol.CHANNEL_UNAVAILABLE, this::onPluginMessage);
        messenger.registerIncomingPluginChannel(this, PaperProtocol.CHANNEL_KEY_ACK, this::onPluginMessage);

        getServer().getPluginManager().registerEvents(new AuthListener(this, manager), this);

        PaperCommands commands = new PaperCommands(this, manager);
        for (String name : List.of("invite", "invite-as", "invite-multiple-as", "login", "set", "hub", "auth",
                "smpauth")) {
            PluginCommand command = getCommand(name);
            if (command == null) {
                LOGGER.warn("plugin.yml 中缺少命令 {}，无法注册", name);
                continue;
            }
            command.setExecutor(commands);
            command.setTabCompleter(commands);
        }

        getServer().getScheduler().runTaskTimer(this, manager::tick, 5L, 5L);
        LOGGER.info("SMPAuth 插件已启用");
    }

    /**
     * 按当前设置快照注册或注销登录阶段外部认证监听器。
     *
     * <p>{@link ExternalAuthPacketListener} 及其 {@code ExternalAuthVerifier} 在构造时固化
     * MUA/Mojang 地址、白名单站点、超时与 HttpClient，因此设置变化后必须整体重建，不能只换设置对象。</p>
     */
    private void applyExternalAuth() {
        if (externalAuthListener != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(externalAuthListener);
            } catch (Throwable ignored) {
                // PacketEvents 可能已先停用。
            }
            externalAuthListener.shutdown();
            externalAuthListener = null;
        }
        if (manager == null) {
            return;
        }
        if (manager.settings().externalAuth()
                && getServer().getPluginManager().isPluginEnabled("packetevents")) {
            try {
                externalAuthListener = new ExternalAuthPacketListener(manager.settings());
                PacketEvents.getAPI().getEventManager().registerListener(externalAuthListener);
                LOGGER.info("登录阶段外部认证已启用（PacketEvents）：MUA Union + Mojang");
            } catch (Throwable t) {
                externalAuthListener = null;
                LOGGER.warn("PacketEvents 登录监听注册失败，外部认证停用（仍使用 SMPAuth 基础认证）：{}", t.toString());
            }
        } else if (manager.settings().externalAuth()) {
            LOGGER.warn("未检测到 PacketEvents 插件，登录阶段外部认证（MUA/Mojang）已停用；"
                    + "玩家仍可使用邀请码/密码认证。");
        }
    }

    /**
     * {@code /smpauth reload}：只重载 {@code settings.properties}。
     *
     * <p>设置快照、世界组与登录阶段外部认证监听器都按新值重建；{@code data.json}、已认证玩家与
     * 在线会话不变。</p>
     *
     * @return 面向命令发送者的结果说明
     */
    public String reloadSettings() {
        if (manager == null) {
            return "插件尚未启用，无法重载设置。";
        }
        PaperSettings reloaded = manager.reloadSettings();
        applyExternalAuth();
        return "设置已重新加载：正版判定 "
                + (reloaded.premiumCheck() ? "开启" : "关闭（premium 固定为 false）")
                + "，大厅世界 " + reloaded.hubWorld()
                + "，世界组 " + reloaded.worldGroups().keySet()
                + "，外部认证 " + (externalAuthListener != null ? "启用" : "关闭") + "。";
    }

    @Override
    public void onDisable() {
        if (externalAuthListener != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(externalAuthListener);
            } catch (Throwable ignored) {
                // PacketEvents 可能已先停用。
            }
            externalAuthListener.shutdown();
            externalAuthListener = null;
        }
        ExternalAuthResults.clear();
        if (manager != null) {
            manager.stop();
            manager = null;
        }
    }

    private void onPluginMessage(String channel, Player player, byte[] message) {
        if (!isEnabled() || manager == null) {
            return;
        }
        if (!getServer().isPrimaryThread()) {
            getServer().getScheduler().runTask(this, () -> handlePluginMessage(channel, player, message));
            return;
        }
        handlePluginMessage(channel, player, message);
    }

    private void handlePluginMessage(String channel, Player player, byte[] message) {
        try {
            switch (channel) {
                case PaperProtocol.CHANNEL_PROOF -> manager.onProof(player, PaperProtocol.decodeProof(message));
                case PaperProtocol.CHANNEL_UNAVAILABLE -> {
                    PaperProtocol.decodeUnavailable(message);
                    manager.onUnavailable(player);
                }
                case PaperProtocol.CHANNEL_KEY_ACK -> manager.onKeyAck(player, PaperProtocol.decodeKeyAck(message));
                default -> {
                    // 未注册的通道不会走到这里
                }
            }
        } catch (RuntimeException e) {
            LOGGER.warn("处理来自 {} 的插件消息 {} 失败：{}", player.getName(), channel, e.toString());
        }
    }
}
