package me.stellarletter.smpauth.paper;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;

/**
 * Paper 平台层事件监听：未认证玩家就地冻结（移动/传送拦截）、伤害/交互/物品/聊天/非白名单命令拦截、
 * 重复 ID 拒绝、进服 challenge、进服/退服会话管理、越界世界组检查。
 *
 * <p>Bukkit 事件都在主线程触发（AsyncChatEvent 是异步的，但只读取并发集合判断是否未认证）；
 * 状态修改全部由 {@link AuthManager} 在主线程完成。</p>
 */
public final class AuthListener implements Listener {

    private final AuthManager auth;
    private final Plugin plugin;

    public AuthListener(Plugin plugin, AuthManager auth) {
        this.plugin = plugin;
        this.auth = auth;
    }

    // ---- 登录 / 进服 / 退服 ----

    /** 重复 ID 拦截：Paper 26.4 在踢掉同 ID 旧玩家之前触发 PlayerLoginEvent，拒绝新连接即可保住旧玩家。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLogin(PlayerLoginEvent event) {
        auth.onPlayerLogin(event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        auth.onJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        auth.onQuit(event.getPlayer());
    }

    // ---- 冻结：移动与传送 ----

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent) {
            return;
        }
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN && auth.consumePluginTeleport(player)) {
            return;
        }
        if (auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    // ---- 伤害 ----

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    // ---- 方块/实体/物品交互 ----

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDropItem(PlayerDropItemEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    @SuppressWarnings("deprecation")
    @EventHandler(ignoreCancelled = true)
    public void onPickup(PlayerPickupItemEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && auth.isPending(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    // ---- 聊天与命令 ----

    /** 异步事件：只读取并发集合，不调用主线程 API。 */
    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        if (auth.isPending(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (auth.isPending(player) && !PaperCommandPolicy.isAllowedWhilePending(event.getMessage())) {
            event.setCancelled(true);
            player.sendMessage(PaperChat.prefixed("请先完成认证。"));
        }
    }

    // ---- 世界组范围 ----

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (auth.isAuthenticated(player) && !auth.isAllowedArea(player)) {
            // 不在世界切换事件里直接传送，下一 tick 再检查并送回（定时任务也会兜底）。
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && auth.isAuthenticated(player) && !auth.isAllowedArea(player)) {
                    auth.expelFromForbiddenArea(player, player.getUniqueId());
                }
            });
        }
    }
}
