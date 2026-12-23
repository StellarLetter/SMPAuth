package me.stellarletter.smpauth.paper.login;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * 查询同机 ZstdNet 插件：该连接是否来自 ZstdNet 压缩客户端。
 *
 * <p>只读取传输层标记，不涉及任何认证判断。ZstdNet 未安装、版本较旧或查询失败时一律返回
 * false（按非压缩连接处理，认证后启用加密，安全侧默认）。</p>
 */
final class ZstdNetCompat {

    private static volatile Method isCompressed;

    private ZstdNetCompat() {
    }

    static boolean isCompressed(Object channel) {
        if (channel == null) {
            return false;
        }
        Method method = resolve();
        if (method == null) {
            return false;
        }
        try {
            Object result = method.invoke(null, channel);
            return result instanceof Boolean b && b;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Method resolve() {
        Method method = isCompressed;
        if (method != null) {
            return method;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ZstdNet");
        if (plugin == null) {
            plugin = Bukkit.getPluginManager().getPlugin("zstdnet");
        }
        if (plugin == null) {
            return null;
        }
        try {
            Class<?> type = plugin.getClass().getClassLoader()
                    .loadClass("cn.tohsaka.factory.zstdnet.network.CompressedConnections");
            Method found = type.getMethod("isCompressed", Object.class);
            isCompressed = found;
            return found;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
