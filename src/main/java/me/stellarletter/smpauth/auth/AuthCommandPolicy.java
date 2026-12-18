package me.stellarletter.smpauth.auth;

import java.util.Locale;
import java.util.Set;

/**
 * 未认证玩家可执行的命令名白名单。
 *
 * <p>只允许认证流程本身需要的命令：{@code invite}、{@code login}、{@code set}。
 * {@code /auth}（管理员放行/根邀请码）**不在白名单里**：未认证玩家即使是 OP 也不能使用，
 * 只有已认证的 OP 或服务器控制台/RCON 才能执行。</p>
 */
public final class AuthCommandPolicy {

    private static final Set<String> PENDING_ALLOWED = Set.of("invite", "login", "set");

    private AuthCommandPolicy() {
    }

    public static boolean isAllowedWhilePending(String rawCommand) {
        if (rawCommand == null) {
            return false;
        }
        String command = rawCommand.trim();
        while (command.startsWith("/")) {
            command = command.substring(1);
        }
        if (command.isEmpty()) {
            return false;
        }
        int end = 0;
        while (end < command.length() && !Character.isWhitespace(command.charAt(end))) {
            end++;
        }
        return PENDING_ALLOWED.contains(command.substring(0, end).toLowerCase(Locale.ROOT));
    }
}
