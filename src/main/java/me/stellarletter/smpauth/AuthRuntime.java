package me.stellarletter.smpauth;

import me.stellarletter.smpauth.auth.AuthManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 每个服务端实例一个 AuthManager 的注册表（只在专用服务端加载）。 */
public final class AuthRuntime {

    private static final Map<MinecraftServer, AuthManager> MANAGERS = new ConcurrentHashMap<>();

    private AuthRuntime() {
    }

    public static AuthManager get(MinecraftServer server) {
        return server == null ? null : MANAGERS.get(server);
    }

    public static AuthManager start(MinecraftServer server) {
        AuthManager manager = new AuthManager(server);
        MANAGERS.put(server, manager);
        manager.start();
        return manager;
    }

    public static void stop(MinecraftServer server) {
        AuthManager manager = MANAGERS.remove(server);
        if (manager != null) {
            manager.stop();
        }
    }

    public static boolean isPending(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        MinecraftServer server = player.level().getServer();
        AuthManager manager = get(server);
        return manager != null && manager.isPending(player);
    }
}
