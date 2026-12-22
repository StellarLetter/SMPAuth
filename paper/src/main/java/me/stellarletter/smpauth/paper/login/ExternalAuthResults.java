package me.stellarletter.smpauth.paper.login;

import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录阶段（PacketEvents）产生、进服时（AuthManager）消费的外部认证结果。
 *
 * <p>以离线 UUID 为键，同时绑定登录连接的 Netty channel；调用方拿不到 channel 时退化为
 * 比较远端端口。同名玩家另开一条连接时 channel/端口不同，无法消费别人登录阶段产生的认证结果。
 * 结果带时间戳并很快过期。</p>
 */
public final class ExternalAuthResults {

    private static final long TTL_MS = 2L * 60_000L;
    private static final Map<UUID, Entry> RESULTS = new ConcurrentHashMap<>();

    private ExternalAuthResults() {
    }

    private record Entry(ExternalAuthResult result, Object channel, InetSocketAddress address, long atMs) {
    }

    public static void put(UUID offlineUuid, Object channel, InetSocketAddress address, ExternalAuthResult result) {
        if (offlineUuid == null || result == null) {
            return;
        }
        long now = System.currentTimeMillis();
        RESULTS.entrySet().removeIf(e -> now - e.getValue().atMs > TTL_MS);
        RESULTS.put(offlineUuid, new Entry(result, channel, address, now));
    }

    public static ExternalAuthResult consume(UUID offlineUuid, Object channel, InetSocketAddress address) {
        if (offlineUuid == null) {
            return null;
        }
        Entry entry = RESULTS.get(offlineUuid);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() - entry.atMs > TTL_MS) {
            RESULTS.remove(offlineUuid, entry);
            return null;
        }
        if (!sameConnection(entry, channel, address)) {
            return null;
        }
        if (RESULTS.remove(offlineUuid, entry)) {
            return entry.result;
        }
        return null;
    }

    public static void remove(UUID offlineUuid) {
        if (offlineUuid != null) {
            RESULTS.remove(offlineUuid);
        }
    }

    public static void clear() {
        RESULTS.clear();
    }

    private static boolean sameConnection(Entry entry, Object channel, InetSocketAddress address) {
        if (entry.channel != null && channel != null) {
            return entry.channel == channel;
        }
        InetSocketAddress a = entry.address;
        InetSocketAddress b = address;
        if (a == null || b == null || a.getPort() != b.getPort()) {
            return false;
        }
        if (a.getAddress() != null && b.getAddress() != null
                && Arrays.equals(a.getAddress().getAddress(), b.getAddress().getAddress())) {
            return true;
        }
        // ZstdNet 会还原真实 IP 但保留端口；拿不到 channel 时按端口兜底。
        return a.getPort() == b.getPort();
    }
}
