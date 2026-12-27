package me.stellarletter.smpauth.paper;

import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.data.AuthException;
import me.stellarletter.smpauth.data.AuthStore;
import me.stellarletter.smpauth.data.InviteCode;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Paper 侧命令分发（plugin.yml 注册，参数与 README 一致）：
 * {@code /invite}、{@code /invite-as}、{@code /invite-multiple-as}、{@code /login}、{@code /set}、
 * {@code /hub}、{@code /auth}、{@code /smpauth}。
 *
 * <ul>
 *   <li>{@code /invite-as}、{@code /invite-multiple-as}：仅服务器控制台/RCON。</li>
 *   <li>{@code /auth}：已认证的 OP 玩家、服务器控制台/RCON；命令方块会被拒绝。</li>
 *   <li>{@code /auth root} 与无码玩家的 {@code /auth quota}：仅服务器控制台/RCON。</li>
 *   <li>{@code /smpauth reload}：已认证的 OP 玩家、服务器控制台/RCON；只重载 {@code settings.properties}。</li>
 * </ul>
 */
public final class PaperCommands implements CommandExecutor, TabCompleter {

    private final SMPAuthPlugin plugin;
    private final AuthManager manager;

    public PaperCommands(SMPAuthPlugin plugin, AuthManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "invite" -> invite(sender, args);
            case "invite-as" -> inviteAs(sender, args);
            case "invite-multiple-as" -> inviteMultipleAs(sender, args);
            case "login" -> login(sender, args);
            case "set" -> setPassword(sender, args);
            case "hub" -> hub(sender);
            case "auth" -> auth(sender, args);
            case "smpauth" -> smpauth(sender, args);
            default -> {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 发送工具
    // ------------------------------------------------------------------

    private static void send(CommandSender sender, String message) {
        if (sender instanceof Player player) {
            player.sendMessage(PaperChat.prefixed(message));
        } else {
            sender.sendMessage("[认证] " + message);
        }
    }

    private static Player player(CommandSender sender) {
        return sender instanceof Player p ? p : null;
    }

    private static Integer parseInt(CommandSender sender, String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            send(sender, "参数必须是整数：" + raw);
            return null;
        }
    }

    private static String groups(CommandSender sender, String[] args, int from) {
        if (args.length <= from) {
            return null;
        }
        return String.join(" ", Arrays.copyOfRange(args, from, args.length));
    }

    // ------------------------------------------------------------------
    // /invite
    // ------------------------------------------------------------------

    private void invite(CommandSender sender, String[] args) {
        Player player = player(sender);
        if (player == null) {
            send(sender, "只能在游戏内使用。");
            return;
        }
        if (args.length == 0) {
            manager.createDefaultInvite(player);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                if (args.length == 1) {
                    manager.createInvite(player, 0, 0, null);
                    return;
                }
                if (args.length == 2) {
                    send(sender, "用法：/invite create [<深度> <数量> [<世界组,...>]]");
                    return;
                }
                Integer depth = parseInt(sender, args[1]);
                Integer count = parseInt(sender, args[2]);
                if (depth == null || count == null) {
                    return;
                }
                manager.createInvite(player, depth, count, groups(sender, args, 3));
            }
            case "multiple" -> {
                if (args.length == 1) {
                    manager.createReusableInvite(player, 0, 0, 0, null);
                    return;
                }
                if (args.length < 4) {
                    send(sender, "用法：/invite multiple [<深度> <数量> <次数> [<世界组,...>]]");
                    return;
                }
                Integer depth = parseInt(sender, args[1]);
                Integer count = parseInt(sender, args[2]);
                Integer uses = parseInt(sender, args[3]);
                if (depth == null || count == null || uses == null) {
                    return;
                }
                manager.createReusableInvite(player, depth, count, uses, groups(sender, args, 4));
            }
            case "info" -> manager.inviteStatus(player);
            case "list" -> manager.listInvites(player);
            case "revoke" -> {
                if (args.length != 2) {
                    send(sender, "用法：/invite revoke <邀请码>");
                    return;
                }
                manager.revokeInvite(player, args[1]);
            }
            default -> {
                if (args.length != 1) {
                    send(sender, "用法：/invite（创建 [1,1] 子码）| /invite <邀请码> | /invite create ... | /invite multiple ... | /invite info | /invite list | /invite revoke <邀请码>");
                    return;
                }
                manager.redeemInvite(player, args[0]);
            }
        }
    }

    // ------------------------------------------------------------------
    // /invite-as、/invite-multiple-as（仅控制台/RCON）
    // ------------------------------------------------------------------

    private void inviteAs(CommandSender sender, String[] args) {
        if (!PaperCommandPolicy.isConsoleSender(sender)) {
            send(sender, "/invite-as 只能由服务器控制台或 RCON 执行。");
            return;
        }
        if (args.length < 1) {
            send(sender, "用法：/invite-as <玩家名|UUID> [<深度> <数量> [<世界组,...>]]");
            return;
        }
        if (args.length == 2) {
            send(sender, "用法：/invite-as <玩家名|UUID> [<深度> <数量> [<世界组,...>]]");
            return;
        }
        int depth = 0;
        int count = 0;
        if (args.length >= 3) {
            Integer d = parseInt(sender, args[1]);
            Integer c = parseInt(sender, args[2]);
            if (d == null || c == null) {
                return;
            }
            depth = d;
            count = c;
        }
        try {
            send(sender, manager.adminCreateInviteAs(args[0], depth, count, groups(sender, args, 3)));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void inviteMultipleAs(CommandSender sender, String[] args) {
        if (!PaperCommandPolicy.isConsoleSender(sender)) {
            send(sender, "/invite-multiple-as 只能由服务器控制台或 RCON 执行。");
            return;
        }
        if (args.length < 1) {
            send(sender, "用法：/invite-multiple-as <玩家名|UUID> [<深度> <数量> <次数> [<世界组,...>]]");
            return;
        }
        if (args.length >= 2 && args.length < 4) {
            send(sender, "用法：/invite-multiple-as <玩家名|UUID> [<深度> <数量> <次数> [<世界组,...>]]");
            return;
        }
        int depth = 0;
        int count = 0;
        int uses = 0;
        if (args.length >= 4) {
            Integer d = parseInt(sender, args[1]);
            Integer c = parseInt(sender, args[2]);
            Integer u = parseInt(sender, args[3]);
            if (d == null || c == null || u == null) {
                return;
            }
            depth = d;
            count = c;
            uses = u;
        }
        try {
            send(sender, manager.adminCreateReusableAs(args[0], depth, count, uses, groups(sender, args, 4)));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // /login /set /hub
    // ------------------------------------------------------------------

    private void login(CommandSender sender, String[] args) {
        Player player = player(sender);
        if (player == null) {
            send(sender, "只能在游戏内使用。");
            return;
        }
        if (args.length < 1) {
            send(sender, "用法：/login <密码>");
            return;
        }
        manager.login(player, String.join(" ", args));
    }

    private void setPassword(CommandSender sender, String[] args) {
        Player player = player(sender);
        if (player == null) {
            send(sender, "只能在游戏内使用。");
            return;
        }
        if (args.length < 1) {
            send(sender, "用法：/set <密码>");
            return;
        }
        manager.setPassword(player, String.join(" ", args));
    }

    private void hub(CommandSender sender) {
        Player player = player(sender);
        if (player == null) {
            send(sender, "只能在游戏内使用。");
            return;
        }
        manager.teleportToHub(player);
    }

    // ------------------------------------------------------------------
    // /auth
    // ------------------------------------------------------------------

    /**
     * /auth 只允许「已认证的 OP 玩家」或「服务器控制台/RCON」执行。
     * 未认证玩家即使有 OP 权限也不能使用 /auth；命令方块被拒绝。
     */
    private boolean requirePrivileged(CommandSender sender) {
        if (PaperCommandPolicy.isConsoleSender(sender)) {
            return true;
        }
        Player player = player(sender);
        if (player == null) {
            send(sender, "该命令只能由已认证的 OP 玩家、服务器控制台或 RCON 执行。");
            return false;
        }
        if (!player.isOp()) {
            send(sender, "你没有权限使用该命令。");
            return false;
        }
        if (!manager.isAuthenticated(player)) {
            send(sender, "请先完成认证。");
            return false;
        }
        return true;
    }

    private void auth(CommandSender sender, String[] args) {
        if (args.length == 0) {
            Player player = player(sender);
            if (player == null) {
                send(sender, "控制台请使用 /auth <玩家>。");
                return;
            }
            if (!requirePrivileged(sender)) {
                return;
            }
            send(sender, manager.approve(player, sender, null));
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "root" -> authRoot(sender, args);
            case "multiple" -> authMultiple(sender, args);
            case "grant" -> authGrant(sender, args);
            case "holdup" -> authHoldup(sender, args);
            case "area" -> authArea(sender, args);
            case "info" -> authInfo(sender, args);
            case "code" -> authCode(sender, args);
            case "quota" -> authQuota(sender, args);
            default -> authApprove(sender, args);
        }
    }

    private void authRoot(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (!PaperCommandPolicy.isConsoleSender(sender)) {
            send(sender, "根邀请码只能由服务器控制台或 RCON 创建。");
            return;
        }
        if (args.length < 3) {
            send(sender, "用法：/auth root <最大深度> <最大数量> [<世界组,...>]");
            return;
        }
        Integer depth = parseInt(sender, args[1]);
        Integer count = parseInt(sender, args[2]);
        if (depth == null || count == null) {
            return;
        }
        try {
            InviteCode root = manager.createRoot(depth, count, groups(sender, args, 3));
            send(sender, "已创建根邀请码 " + AuthCrypto.formatCode(root.code)
                    + "（最大深度 " + root.maxDepth + "，最大数量 " + root.maxCount
                    + "，世界组 " + AuthStore.groupsLabel(root.allowedGroups) + "）。"
                    + "任一项为 0 表示兑换者不能再邀请。");
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authMultiple(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (!PaperCommandPolicy.isConsoleSender(sender)) {
            send(sender, "可复用根邀请码只能由服务器控制台或 RCON 创建。");
            return;
        }
        if (args.length < 4) {
            send(sender, "用法：/auth multiple <最大深度> <最大数量> <次数> [<世界组,...>]");
            return;
        }
        Integer depth = parseInt(sender, args[1]);
        Integer count = parseInt(sender, args[2]);
        Integer uses = parseInt(sender, args[3]);
        if (depth == null || count == null || uses == null) {
            return;
        }
        try {
            InviteCode root = manager.createReusableRoot(depth, count, uses, groups(sender, args, 4));
            send(sender, "已创建可复用根邀请码 " + AuthStore.format(root.code)
                    + "（最大深度 " + root.maxDepth + "，最大数量 " + root.maxCount + "，可兑换 "
                    + (root.maxUses == null ? "不限次数" : root.maxUses + " 次")
                    + "，世界组 " + AuthStore.groupsLabel(root.allowedGroups) + "）。");
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authHoldup(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length < 3) {
            send(sender, "用法：/auth holdup <邀请码> <世界组,...|all>");
            return;
        }
        try {
            send(sender, manager.adminSetAllowedGroups(args[1], groups(sender, args, 2)));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authArea(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length < 3) {
            send(sender, "用法：/auth area <玩家名|UUID> <世界组,...|all>");
            return;
        }
        try {
            send(sender, manager.adminSetPlayerGroups(args[1], groups(sender, args, 2)));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authInfo(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length != 2) {
            send(sender, "用法：/auth info <玩家名|UUID>");
            return;
        }
        for (String line : manager.adminDescribePlayer(args[1])) {
            send(sender, line);
        }
    }

    private void authCode(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length != 2) {
            send(sender, "用法：/auth code <邀请码>");
            return;
        }
        for (String line : manager.adminDescribeInvite(args[1])) {
            send(sender, line);
        }
    }

    private void authQuota(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length != 4) {
            send(sender, "用法：/auth quota <玩家名|UUID> <最大深度> <最大数量>");
            return;
        }
        Integer depth = parseInt(sender, args[2]);
        Integer count = parseInt(sender, args[3]);
        if (depth == null || count == null) {
            return;
        }
        try {
            send(sender, manager.adminRaiseQuota(args[1], depth, count));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authApprove(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length < 1 || args.length > 2) {
            send(sender, "用法：/auth <玩家> [<邀请人>]");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            try {
                target = Bukkit.getPlayer(UUID.fromString(args[0]));
            } catch (IllegalArgumentException ignored) {
                target = null;
            }
        }
        if (target == null) {
            send(sender, "找不到该在线玩家。");
            return;
        }
        try {
            send(sender, manager.approve(target, sender, args.length > 1 ? args[1] : null));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    private void authGrant(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length < 4 || args.length > 5) {
            send(sender, "用法：/auth grant <玩家名|UUID> <最大深度> <最大数量> [<邀请人>]");
            return;
        }
        Integer depth = parseInt(sender, args[2]);
        Integer count = parseInt(sender, args[3]);
        if (depth == null || count == null) {
            return;
        }
        try {
            send(sender, manager.adminGrantInvite(args[1], depth, count, args.length > 4 ? args[4] : null, sender));
        } catch (AuthException e) {
            send(sender, e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // /smpauth
    // ------------------------------------------------------------------

    private void smpauth(CommandSender sender, String[] args) {
        if (!requirePrivileged(sender)) {
            return;
        }
        if (args.length != 1 || !"reload".equalsIgnoreCase(args[0])) {
            send(sender, "用法：/smpauth reload（只重载 settings.properties，不改 data.json 与在线会话）");
            return;
        }
        send(sender, plugin.reloadSettings());
    }

    // ------------------------------------------------------------------
    // Tab 补全（只补子命令名，参数留给玩家/控制台）
    // ------------------------------------------------------------------

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (args.length == 1) {
            switch (name) {
                case "invite" -> out.addAll(List.of("create", "multiple", "info", "list", "revoke"));
                case "auth" -> out.addAll(List.of("root", "multiple", "grant", "holdup", "area", "info", "code", "quota"));
                case "smpauth" -> out.add("reload");
                default -> {
                }
            }
        } else if (args.length == 2) {
            if ("invite".equals(name) && !"revoke".equalsIgnoreCase(args[0])) {
                out.addAll(List.of("0", "1", "2", "3"));
            } else if ("auth".equals(name) && List.of("root", "multiple", "quota").contains(args[0].toLowerCase(Locale.ROOT))) {
                out.addAll(List.of("0", "1", "2", "3"));
            }
            if ("invite-as".equals(name) || "invite-multiple-as".equals(name)) {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    out.add(player.getName());
                }
            }
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(prefix));
        return out;
    }
}
