package me.stellarletter.smpauth;

import me.stellarletter.smpauth.auth.AuthCommandPolicy;
import me.stellarletter.smpauth.auth.AuthManager;
import me.stellarletter.smpauth.crypto.AuthCrypto;
import me.stellarletter.smpauth.data.AuthException;
import me.stellarletter.smpauth.data.AuthStore;
import me.stellarletter.smpauth.data.InviteCode;
import me.stellarletter.smpauth.mixin.CommandSourceStackAccessor;
import me.stellarletter.smpauth.ui.AuthChat;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.Permissions;

import java.util.function.Predicate;

/**
 * 命令：
 * <ul>
 *   <li>{@code /invite <code>} —— 未认证玩家兑换邀请码</li>
 *   <li>{@code /invite create [<maxDepth> <maxCount>]} / {@code /invite list} / {@code /invite revoke <code>} —— 已认证玩家管理自己创建的邀请码；
 *       {@code /invite create} 不带参数时按 {@code 0 0} 创建</li>
 *   <li>{@code /login <password>} —— 未认证玩家用密码登录</li>
 *   <li>{@code /set <password>} —— 已认证玩家设置/修改密码；待设置密码的玩家用它完成认证</li>
 *   <li>{@code /hub} —— 传送回配置的大厅世界出生点（无需权限）</li>
 *   <li>{@code /invite-as <player> [<maxDepth> <maxCount>]} —— 仅服务器控制台/RCON；
 *       等效于该玩家自己执行 {@code /invite create <maxDepth> <maxCount>}（不带参数时为 {@code 0 0}）</li>
 *   <li>{@code /auth [player]} —— 管理员放行（不带参数为放行自己）</li>
 *   <li>{@code /auth root <maxDepth> <maxCount>} —— 仅服务器控制台/RCON 可创建根邀请码</li>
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

    private AuthCommands() {
    }

    /**
     * 未认证玩家的命令门禁：只放行 invite / login / set；/auth 不在白名单，
     * 未认证玩家（包括 OP）也不能用。
     */
    public static boolean isAllowedWhilePending(String rawCommand) {
        return AuthCommandPolicy.isAllowedWhilePending(rawCommand);
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("invite")
                .then(Commands.literal("create")
                        .executes(context -> createInvite(context, 0, 0, null))
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(context -> createInvite(context,
                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                IntegerArgument.getInteger(context, "maxCount"), null))
                                        .then(Commands.argument("groups", StringArgument.greedyString())
                                                .executes(context -> createInvite(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        StringArgument.getString(context, "groups")))))))
                // 可复用邀请码：同一张码可兑换多次，每次兑换生成 前缀#序号 子码。
                .then(Commands.literal("multiple")
                        .executes(context -> createReusable(context, 0, 0, 0, null))
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(context -> createReusable(context,
                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                IntegerArgument.getInteger(context, "maxCount"), 0, null))
                                        .then(Commands.argument("maxUses", IntegerArgument.integer(0, AuthStore.MAX_USES))
                                                .executes(context -> createReusable(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        IntegerArgument.getInteger(context, "maxUses"), null))
                                                .then(Commands.argument("groups", StringArgument.greedyString())
                                                        .executes(context -> createReusable(context,
                                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                                IntegerArgument.getInteger(context, "maxCount"),
                                                                IntegerArgument.getInteger(context, "maxUses"),
                                                                StringArgument.getString(context, "groups"))))))))
                .then(Commands.literal("list").executes(AuthCommands::listInvites))
                .then(Commands.literal("revoke")
                        .then(Commands.argument("code", StringArgument.word())
                                .executes(AuthCommands::revokeInvite)))
                .then(Commands.argument("code", StringArgument.word())
                        .executes(AuthCommands::redeemInvite))
                .executes(AuthCommands::inviteStatus));

        // 控制台/RCON 代玩家执行 /invite create：按目标玩家自己的邀请额度建码（创建者记为该玩家）。
        dispatcher.register(Commands.literal("invite-as")
                .requires(MANAGE)
                .then(Commands.argument("player", StringArgument.word())
                        .executes(context -> inviteAs(context, 0, 0, null))
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(context -> inviteAs(context,
                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                IntegerArgument.getInteger(context, "maxCount"), null))
                                        .then(Commands.argument("groups", StringArgument.greedyString())
                                                .executes(context -> inviteAs(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        StringArgument.getString(context, "groups"))))))));

        // 控制台/RCON 代玩家创建可复用邀请码：/invite-multiple-as <玩家> [<深度> <数量> <次数> [<世界组>]]
        dispatcher.register(Commands.literal("invite-multiple-as")
                .requires(MANAGE)
                .then(Commands.argument("player", StringArgument.word())
                        .executes(context -> inviteMultipleAs(context, 0, 0, 0, null))
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .then(Commands.argument("maxUses", IntegerArgument.integer(0, AuthStore.MAX_USES))
                                                .executes(context -> inviteMultipleAs(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        IntegerArgument.getInteger(context, "maxUses"), null))
                                                .then(Commands.argument("groups", StringArgument.greedyString())
                                                        .executes(context -> inviteMultipleAs(context,
                                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                                IntegerArgument.getInteger(context, "maxCount"),
                                                                IntegerArgument.getInteger(context, "maxUses"),
                                                                StringArgument.getString(context, "groups")))))))));

        dispatcher.register(Commands.literal("login")
                .then(Commands.argument("password", StringArgument.greedyString())
                        .executes(AuthCommands::login)));

        dispatcher.register(Commands.literal("set")
                .then(Commands.argument("password", StringArgument.greedyString())
                        .executes(AuthCommands::setPassword)));

        // 所有人都能用（不需要 OP/权限）：传送回配置的大厅世界出生点。
        dispatcher.register(Commands.literal("hub").executes(AuthCommands::hub));

        dispatcher.register(Commands.literal("auth")
                .requires(MANAGE)
                .executes(AuthCommands::approveSelf)
                .then(Commands.literal("root")
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .executes(context -> createRoot(context,
                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                IntegerArgument.getInteger(context, "maxCount"), null))
                                        .then(Commands.argument("groups", StringArgument.greedyString())
                                                .executes(context -> createRoot(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        StringArgument.getString(context, "groups")))))))
                .then(Commands.literal("multiple")
                        .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                        .then(Commands.argument("maxUses", IntegerArgument.integer(0, AuthStore.MAX_USES))
                                                .executes(context -> createReusableRoot(context,
                                                        IntegerArgument.getInteger(context, "maxDepth"),
                                                        IntegerArgument.getInteger(context, "maxCount"),
                                                        IntegerArgument.getInteger(context, "maxUses"), null))
                                                .then(Commands.argument("groups", StringArgument.greedyString())
                                                        .executes(context -> createReusableRoot(context,
                                                                IntegerArgument.getInteger(context, "maxDepth"),
                                                                IntegerArgument.getInteger(context, "maxCount"),
                                                                IntegerArgument.getInteger(context, "maxUses"),
                                                                StringArgument.getString(context, "groups"))))))))
                .then(Commands.literal("holdup")
                        .then(Commands.argument("code", StringArgument.word())
                                .then(Commands.argument("groups", StringArgument.greedyString())
                                        .executes(AuthCommands::adminHoldup))))
                .then(Commands.literal("area")
                        .then(Commands.argument("target", StringArgument.word())
                                .then(Commands.argument("groups", StringArgument.greedyString())
                                        .executes(AuthCommands::adminArea))))
                .then(Commands.literal("info")
                        .then(Commands.argument("target", StringArgument.word())
                                .executes(AuthCommands::adminInfo)))
                .then(Commands.literal("code")
                        .then(Commands.argument("code", StringArgument.word())
                                .executes(AuthCommands::adminCode)))
                .then(Commands.literal("quota")
                        .then(Commands.argument("target", StringArgument.word())
                                .then(Commands.argument("maxDepth", IntegerArgument.integer(0, AuthStore.MAX_DEPTH))
                                        .then(Commands.argument("maxCount", IntegerArgument.integer(0, AuthStore.MAX_COUNT))
                                                .executes(AuthCommands::adminQuota)))))
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(AuthCommands::approveOther)));
    }
    private static AuthManager manager(CommandContext<CommandSourceStack> context) {
        return AuthRuntime.get(context.getSource().getServer());
    }

    private static void failure(CommandSourceStack source, String message) {
        source.sendFailure(AuthChat.prefixed(message));
    }

    private static void success(CommandSourceStack source, String message) {
        source.sendSuccess(() -> AuthChat.prefixed(message), false);
    }

    /**
     * /auth 只允许「已认证的 OP 玩家」或「控制台/命令方块」执行。
     * 未认证玩家即使有 OP 权限也不能使用 /auth（防止在登录世界自己放行自己）。
     */
    private static boolean requirePrivilegedSource(CommandContext<CommandSourceStack> context, AuthManager manager) {
        ServerPlayer sourcePlayer = context.getSource().getPlayer();
        if (sourcePlayer == null) {
            return true; // 服务器控制台 / RCON / 命令方块
        }
        if (!manager.isAuthenticated(sourcePlayer)) {
            failure(context.getSource(), "请先完成认证。");
            return false;
        }
        return true;
    }

    /** 命令是否由服务器控制台或 RCON 直接发出（命令方块、函数、玩家均不算）。 */
    public static boolean isConsoleSource(CommandSourceStack source) {
        CommandSource raw = ((CommandSourceStackAccessor) (Object) source).smpauth$getSource();
        return AuthCommandPolicy.isConsoleSource(raw);
    }

    /** 根邀请码只能由服务器控制台或 RCON 创建（游戏内 OP、命令方块一律拒绝）。 */
    private static boolean requireConsoleSource(CommandContext<CommandSourceStack> context) {
        return requireConsoleSource(context, "根邀请码只能由服务器控制台或 RCON 创建。");
    }

    private static boolean requireConsoleSource(CommandContext<CommandSourceStack> context, String message) {
        if (isConsoleSource(context.getSource())) {
            return true;
        }
        failure(context.getSource(), message);
        return false;
    }

    /** /invite-as：仅控制台/RCON，等效于目标玩家自己执行 /invite create。 */
    private static int inviteAs(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, String groupsCsv) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requireConsoleSource(context, "/invite-as 只能由服务器控制台或 RCON 执行。")) {
            return 0;
        }
        try {
            success(context.getSource(), manager.adminCreateInviteAs(
                    StringArgument.getString(context, "player"), maxDepth, maxCount, groupsCsv));
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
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

    private static int createInvite(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, String groupsCsv) {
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
        return manager.createInvite(player, maxDepth, maxCount, groupsCsv);
    }

    private static int createReusable(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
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
        return manager.createReusableInvite(player, maxDepth, maxCount, maxUses, groupsCsv);
    }

    private static int inviteMultipleAs(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requireConsoleSource(context, "/invite-multiple-as 只能由服务器控制台或 RCON 执行。")) {
            return 0;
        }
        try {
            success(context.getSource(), manager.adminCreateReusableAs(
                    StringArgument.getString(context, "player"), maxDepth, maxCount, maxUses, groupsCsv));
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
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

    private static int hub(CommandContext<CommandSourceStack> context) {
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
        return manager.teleportToHub(player);
    }

    private static int adminInfo(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requirePrivilegedSource(context, manager)) {
            return 0;
        }
        for (String line : manager.adminDescribePlayer(StringArgument.getString(context, "target"))) {
            context.getSource().sendSuccess(() -> AuthChat.prefixed(line), false);
        }
        return 1;
    }

    private static int adminCode(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requirePrivilegedSource(context, manager)) {
            return 0;
        }
        for (String line : manager.adminDescribeInvite(StringArgument.getString(context, "code"))) {
            context.getSource().sendSuccess(() -> AuthChat.prefixed(line), false);
        }
        return 1;
    }

    private static int adminQuota(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requirePrivilegedSource(context, manager)) {
            return 0;
        }
        try {
            String feedback = manager.adminRaiseQuota(
                    StringArgument.getString(context, "target"),
                    IntegerArgument.getInteger(context, "maxDepth"),
                    IntegerArgument.getInteger(context, "maxCount"),
                    isConsoleSource(context.getSource()));
            success(context.getSource(), feedback);
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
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
        if (!requirePrivilegedSource(context, manager)) {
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

    private static int createRoot(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, String groupsCsv) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requireConsoleSource(context)) {
            return 0;
        }
        try {
            InviteCode root = manager.createRoot(maxDepth, maxCount, groupsCsv);
            success(context.getSource(), "已创建根邀请码 " + AuthCrypto.formatCode(root.code)
                    + "（最大深度 " + root.maxDepth + "，最大数量 " + root.maxCount
                    + "，世界组 " + AuthStore.groupsLabel(root.allowedGroups) + "）。"
                    + "任一项为 0 表示兑换者不能再邀请。");
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }

    private static int createReusableRoot(CommandContext<CommandSourceStack> context, int maxDepth, int maxCount, int maxUses, String groupsCsv) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requireConsoleSource(context, "可复用根邀请码只能由服务器控制台或 RCON 创建。")) {
            return 0;
        }
        try {
            InviteCode root = manager.createReusableRoot(maxDepth, maxCount, maxUses, groupsCsv);
            success(context.getSource(), "已创建可复用根邀请码 " + AuthStore.format(root.code)
                    + "（最大深度 " + root.maxDepth + "，最大数量 " + root.maxCount + "，可兑换 "
                    + (root.maxUses == null ? "不限次数" : root.maxUses + " 次")
                    + "，世界组 " + AuthStore.groupsLabel(root.allowedGroups) + "）。");
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }

    private static int adminHoldup(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requirePrivilegedSource(context, manager)) {
            return 0;
        }
        try {
            success(context.getSource(), manager.adminSetAllowedGroups(
                    StringArgument.getString(context, "code"), StringArgument.getString(context, "groups")));
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }

    private static int adminArea(CommandContext<CommandSourceStack> context) {
        AuthManager manager = manager(context);
        if (manager == null) {
            failure(context.getSource(), "认证模块未加载。");
            return 0;
        }
        if (!requirePrivilegedSource(context, manager)) {
            return 0;
        }
        try {
            success(context.getSource(), manager.adminSetPlayerGroups(
                    StringArgument.getString(context, "target"), StringArgument.getString(context, "groups")));
            return 1;
        } catch (AuthException e) {
            failure(context.getSource(), e.getMessage());
            return 0;
        }
    }}
