package com.cosmos.smpauth;

import com.cosmos.smpauth.auth.AuthManager;
import com.cosmos.smpauth.crypto.AuthCrypto;
import com.cosmos.smpauth.data.AuthException;
import com.cosmos.smpauth.data.AuthStore;
import com.cosmos.smpauth.data.InviteCode;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 命令：
 * <ul>
 *   <li>{@code /invite <code>} —— 未认证玩家兑换邀请码</li>
 *   <li>{@code /invite create <maxDepth> <maxCount>} / {@code /invite list} / {@code /invite revoke <code>} —— 已认证玩家管理自己创建的邀请码</li>
 *   <li>{@code /login <password>} —— 未认证玩家用密码登录</li>
 *   <li>{@code /set <password>} —— 已认证玩家设置/修改密码；待设置密码的玩家用它完成认证</li>
 *   <li>{@code /auth [player]} —— 管理员放行（不带参数为放行自己）</li>
 *   <li>{@code /auth root <maxDepth> <maxCount>} —— 管理员创建根邀请码</li>
 * </ul>
 *
 * <p>注意：MC 26.4 的命令参数类型必须使用 {@code net.minecraft.commands.arguments} 下的
 * {@link IntegerArgument} / {@link StringArgument}（Brigadier 的 IntegerArgumentType/StringArgumentType
 * 不再是可序列化的参数类型，注册时会被原版校验拒绝）。</p>
 */
public final class AuthCommands {

    private static final PermissionCheck MANAGE_CHECK =
            new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER);

    @SuppressWarnings("unchecked")
    private static final Predicate<CommandSourceStack> MANAGE =
            new PermissionProviderCheck<CommandSourceStack>(MANAGE_CHECK);

    /** 未认证玩家仍可执行（或至少交给命令处理器做权限判断）的命令名。 */
    private static final Set<String> PENDING_ALLOWED = Set.of("invite", "login", "set", "auth");

    private AuthCommands() {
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

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("invite")
                .then(Commands.literal("create")
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(AuthCommands::createInvite))))
                .then(Commands.literal("list").executes(AuthCommands::listInvites))
                .then(Commands.literal("revoke")
                        .then(Commands.argument("code", StringArgument.word())
                                .executes(AuthCommands::revokeInvite)))
                .then(Commands.argument("code", StringArgument.word())
                        .executes(AuthCommands::redeemInvite))
                .executes(AuthCommands::inviteStatus));

        dispatcher.register(Commands.literal("login")
                .then(Commands.argument("password", StringArgument.greedyString())
                        .executes(AuthCommands::login)));

        dispatcher.register(Commands.literal("set")
                .then(Commands.argument("password", StringArgument.greedyString())
                        .executes(AuthCommands::setPassword)));

        dispatcher.register(Commands.literal("auth")
                .requires(MANAGE)
                .executes(AuthCommands::approveSelf)
                .then(Commands.literal("root")
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(AuthCommands::createRoot))))
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(AuthCommands::approveOther)));
    }

    private static AuthManager manager(CommandContext<CommandSourceStack> context) {
        return AuthRuntime.get(context.getSource().getServer());
    }

    private static void failure(CommandSourceStack source, String message) {
        source.sendFailure(Component.literal("[认证] " + message));
    }

    private static void success(CommandSourceStack source, String message) {
        source.sendSuccess(() -> Component.literal("[认证] " + message), false);
    }

    private static int redeemInvite(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.redeemInvite(player, StringArgument.getString(context, "code"));
    }

    private static int createInvite(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.createInvite(player,
                IntegerArgument.getInteger(context, "maxDepth"),
                IntegerArgument.getInteger(context, "maxCount"));
    }

    private static int listInvites(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.listInvites(player);
    }

    private static int revokeInvite(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.revokeInvite(player, StringArgument.getString(context, "code"));
    }

    private static int inviteStatus(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.inviteStatus(player);
    }

    private static int login(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.login(player, StringArgument.getString(context, "password"));
    }

    private static int setPassword(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "只能在游戏内使用。");
            return 0;
        }
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        return manager.setPassword(player, StringArgument.getString(context, "password"));
    }

    private static int approveSelf(CommandContext<CommandSourceStack> context) {
        ServerPlayer player = context.getSource().getPlayer();
        if (player == null) {
            failure(context.getSource(), "控制台请使用 /auth <玩家>。");
            return 0;
        }
        return approve(context, player);
    }

    private static int approveOther(CommandContext<CommandSourceStack> context) {
        ServerPlayer target;
        try {
            target = EntityArgument.getPlayer(context, "player");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            failure(context.getSource(), "找不到该在线玩家。");
            return 0;
        }
        return approve(context, target);
    }

    private static int approve(CommandContext<CommandSourceStack> context, ServerPlayer target) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        try {
            String feedback = manager.approve(target, context.getSource().getTextName());
            success(context.getSource(), feedback);
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }

    private static int createRoot(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        try {
            InviteCode root = manager.createRoot(
                    IntegerArgument.getInteger(context, "maxDepth"),
                    IntegerArgument.getInteger(context, "maxCount"));
            success(context.getSource(), "已创建根邀请码 " + AuthCrypto.formatCode(root.code)
                    + "（最大深度 " + root.maxDepth + "，最大数量 " + root.maxCount + "）。"
                    + "任一项为 0 表示兑换者不能再邀请。");
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }
}
