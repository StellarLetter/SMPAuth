package me.stellarletter.smpauth.auth;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按玩家档案（UUID）记录认证失败次数与锁定截止时间。
 *
 * <p>游戏内的 /login、/invite 以及登录阶段的密钥挑战共用同一份计数：
 * 连续 5 次失败锁定 60 秒；一旦成功就清零。锁定期间任何认证尝试都被拒绝（提示剩余秒数）。</p>
 */
public final class LoginAttemptTracker {

    public static final int MAX_FAILURES = 5;
    public static final long LOCK_MS = 60_000L;

    private static final class State {
        int failures;
        long lockedUntilMs;
    }

    private final Map<UUID, State> states = new ConcurrentHashMap<>();

    /** 是否处于锁定期；返回剩余秒数（0 表示未锁定）。 */
    public long lockedSeconds(UUID uuid) {
        State state = uuid == null ? null : states.get(uuid);
        if (state == null) {
            return 0L;
        }
        long remaining = state.lockedUntilMs - System.currentTimeMillis();
        return remaining > 0 ? (remaining + 999) / 1000 : 0L;
    }

    public boolean isLocked(UUID uuid) {
        return lockedSeconds(uuid) > 0;
    }

    /** 记一次失败；达到上限即开始锁定并清零计数（锁定期内不再累加，也不延长锁定）。 */
    public void recordFailure(UUID uuid) {
        if (uuid == null) {
            return;
        }
        State state = states.computeIfAbsent(uuid, key -> new State());
        if (state.lockedUntilMs > System.currentTimeMillis()) {
            return;
        }
        if (++state.failures >= MAX_FAILURES) {
            state.failures = 0;
            state.lockedUntilMs = System.currentTimeMillis() + LOCK_MS;
        }
    }

    public void reset(UUID uuid) {
        if (uuid != null) {
            states.remove(uuid);
        }
    }

    public void clear() {
        states.clear();
    }
}
