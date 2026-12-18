package me.stellarletter.smpauth.auth;

import me.stellarletter.smpauth.SMPAuth;
import dev.wroud.mc.worlds.McWorld;
import dev.wroud.mc.worlds.WorldsGameRules;
import dev.wroud.mc.worlds.manager.group.WorldGroup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * 登录专用世界与它的世界组。
 *
 * <p>登录世界 {@code smpauth:login} 被放在独立世界组 {@code smpauth:login} 中。
 * Worlds 的玩家数据按组隔离：玩家进入登录组时拿到一份全新的空档案（空物品栏、冒险模式），
 * 原组的物品栏/位置原样保存在原组里，认证完成后跨组传送回原位置即恢复。</p>
 *
 * <p>世界只在服务器启动时创建一次（默认加载），之后复用。</p>
 */
public final class LoginWorldService {

    public static final Identifier GROUP_ID = Identifier.fromNamespaceAndPath(SMPAuth.MOD_ID, "login");
    public static final Identifier WORLD_ID = GROUP_ID;
    private static final ResourceKey<Level> WORLD_KEY = ResourceKey.create(Registries.DIMENSION, WORLD_ID);

    private final MinecraftServer server;
    private boolean creating;
    private int lastWarnTick = -1000;

    public LoginWorldService(MinecraftServer server) {
        this.server = server;
    }

    /** 幂等地建立世界组、登录世界，并设置冒险模式规则。 */
    public void ensureSetup() {
        try {
            McWorld worlds = McWorld.of(server);
            WorldGroup group = worlds.group(GROUP_ID);
            if (worlds.worlds().contains(WORLD_ID)) {
                if (group == null) {
                    group = worlds.createGroup(GROUP_ID);
                }
                if (!group.contains(WORLD_ID)) {
                    group.join(WORLD_ID, group.members().isEmpty());
                }
                applyRules(group);
                // 常驻加载：避免登录世界在无人时被懒卸载、玩家刚好在卸载窗口进入导致被弹回原世界。
                worlds.setLoadOnStartup(WORLD_ID, true);
                return;
            }
            if (creating) {
                return;
            }
            creating = true;
            worlds.createWorld(WORLD_ID, worlds.levelStem(WorldPresets.FLAT, null), null)
                    .whenComplete((level, error) -> {
                        creating = false;
                        if (error != null) {
                            SMPAuth.LOGGER.error("创建登录世界 {} 失败", WORLD_ID, error);
                            return;
                        }
                        onWorldCreated();
                    });
        } catch (Throwable t) {
            creating = false;
            SMPAuth.LOGGER.error("初始化登录世界 {} 失败", WORLD_ID, t);
        }
    }

    private void onWorldCreated() {
        try {
            McWorld worlds = McWorld.of(server);
            WorldGroup group = worlds.group(GROUP_ID);
            if (group == null) {
                group = worlds.createGroup(GROUP_ID);
            }
            if (!group.contains(WORLD_ID)) {
                group.join(WORLD_ID, group.members().isEmpty());
            }
            applyRules(group);
            worlds.setLoadOnStartup(WORLD_ID, true);
            SMPAuth.LOGGER.info("登录世界 {} 已就绪（组 {}）", WORLD_ID, GROUP_ID);
        } catch (Throwable t) {
            SMPAuth.LOGGER.error("登录世界创建后的登记失败", t);
        }
    }

    private void applyRules(WorldGroup group) {
        group.rules().set(WorldsGameRules.DEFAULT_GAME_MODE, WorldsGameRules.DefaultGameMode.adventure, server);
        group.rules().set(WorldsGameRules.FORCE_GAME_MODE, true, server);
    }

    public boolean isLoginWorld(ServerPlayer player) {
        return GROUP_ID.equals(McWorld.groupOf(player));
    }

    public boolean isLoginWorld(Level level) {
        return level != null && GROUP_ID.equals(McWorld.groupOf(level));
    }

    public boolean isReady() {
        return server.getLevel(WORLD_KEY) != null;
    }

    /**
     * 把尚未认证的玩家传送到登录世界。返回 true 表示传送已排队（跨组切换在 tick 末尾完成）。
     * 登录世界尚未就绪时返回 false，由调用方下一 tick 重试。
     */
    public boolean teleportToLogin(ServerPlayer player) {
        if (isLoginWorld(player)) {
            return true;
        }
        ServerLevel level = server.getLevel(WORLD_KEY);
        if (level == null) {
            ensureSetup();
            return false;
        }
        // 注：不要再额外用 McWorld.whenReady(level).isDone() 把关——在懒加载/重载路径上
        // 曾观察到该检查一直为 false，把玩家永久卡在原世界。Worlds 自身的传送队列会处理未就绪的世界。
        if (player.isRemoved() || player.isDeadOrDying()) {
            return false;
        }
        try {
            player.teleport(McWorld.spawnTransition(level, player));
            return true;
        } catch (Throwable t) {
            int tick = server.getTickCount();
            if (tick - lastWarnTick > 200) {
                lastWarnTick = tick;
                SMPAuth.LOGGER.warn("把玩家 {} 传入登录世界失败：{}", player.getGameProfile().name(), t.toString());
            }
            return false;
        }
    }

    /** 进入登录世界后强制冒险模式（世界组规则已设置，这里是兜底）。 */
    public void enforce(ServerPlayer player) {
        if (player.gameMode.getGameModeForPlayer() != GameType.ADVENTURE) {
            player.setGameMode(GameType.ADVENTURE);
        }
    }
}
