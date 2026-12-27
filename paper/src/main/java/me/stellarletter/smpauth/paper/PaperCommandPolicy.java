package me.stellarletter.smpauth.paper;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;

import java.util.Locale;
import java.util.Set;

/**
 * 未认证玩家的命令名白名单与控制台来源判定。
 *
 * <p>只允许认证流程本身需要的命令：{@code invite}、{@code login}、{@code set}。{@code /auth}
 * 不在白名单里：未认证玩家即使是 OP 也不能使用。按根命令名判断（去掉前导斜杠后取第一个词）。</p>
 *
 * <p>控制台来源只有 {@link ConsoleCommandSender}（专用服务端控制台）与
 * {@link RemoteConsoleCommandSender}（RCON）；玩家、命令方块和其他命令发送者都返回 false。</p>
 */
public final class PaperCommandPolicy {

    private static final Set<String> PENDING_ALLOWED = Set.of("invite", "login", "set");

    private PaperCommandPolicy() {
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

    /**
     * Paper 的反馈转发发送者（{@code Bukkit.createCommandSender}）名字；它按控制台权限执行并把反馈
     * 交给调用方，插件侧不能直接引用这个服务端内部类，因此按类名判断。
     */
    private static final String PAPER_FEEDBACK_SENDER = "io.papermc.paper.commands.FeedbackForwardingSender";

    /**
     * 原始命令来源是否为服务器控制台或 RCON（命令方块不算）。Paper 的反馈转发发送者同属控制台等价来源，
     * 供其他插件以控制台身份执行命令并回收输出。
     */
    public static boolean isConsoleSender(CommandSender sender) {
        return sender instanceof ConsoleCommandSender
                || sender instanceof RemoteConsoleCommandSender
                || (sender != null && sender.getClass().getName().equals(PAPER_FEEDBACK_SENDER));
    }
}
