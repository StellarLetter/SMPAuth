package me.stellarletter.smpauth.ui;

import com.mojang.serialization.DataResult;
import net.minecraft.core.Holder;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.action.Action;
import net.minecraft.server.dialog.action.CommandTemplate;
import net.minecraft.server.dialog.action.ParsedTemplate;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.TextInput;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Optional;

/**
 * 用原版 26.x 的服务端对话框（Dialog）收集邀请码/密码。对话框由服务端下发、
 * 原版客户端即可渲染，因此没有安装本 mod 的玩家也能完成认证。
 *
 * <p>按钮通过 {@code dynamic/run_command} 模板把输入框内容填进命令：
 * 例如 {@code invite $(code)}。模板变量语法是 {@code $(name)}。</p>
 */
public final class AuthDialogs {

    private static final int BODY_WIDTH = 280;
    private static final int INPUT_WIDTH = 240;
    private static final int BUTTON_WIDTH = 150;

    private AuthDialogs() {
    }

    private static boolean zh(ServerPlayer player) {
        String language = player.clientInformation().language();
        return language != null && language.toLowerCase().startsWith("zh");
    }

    public static void openInvite(ServerPlayer player, String notice) {
        boolean zh = zh(player);
        String title = zh ? "服务器认证 · 邀请码" : "Server authentication · Invite code";
        String body = zh
                ? "请输入邀请码。验证成功后，该邀请码会与你的账号永久绑定。"
                : "Enter an invite code. Once verified, the code is permanently bound to your account.";
        if (notice != null && !notice.isBlank()) {
            body = notice + "\n\n" + body;
        }
        open(player, title, body, "code", zh ? "邀请码" : "Invite code", 24,
                "invite $(code)", zh ? "验证" : "Verify");
    }

    public static void openPassword(ServerPlayer player, String notice) {
        boolean zh = zh(player);
        String title = zh ? "服务器认证 · 密码" : "Server authentication · Password";
        String body = zh
                ? "请输入你设置的密码。"
                : "Enter your password.";
        if (notice != null && !notice.isBlank()) {
            body = notice + "\n\n" + body;
        }
        open(player, title, body, "password", zh ? "密码" : "Password", 64,
                "login $(password)", zh ? "登录" : "Log in");
    }

    public static void openSetPassword(ServerPlayer player, String notice) {
        boolean zh = zh(player);
        String title = zh ? "服务器认证 · 设置密码" : "Server authentication · Set a password";
        String body = zh
                ? "未检测到已缓存密钥的客户端，请先设置密码（6~64 位可见 ASCII 字符，不能含空格、引号或反斜杠）。"
                : "No cached client key was found. Please set a password first (6-64 printable ASCII characters, no spaces, quotes or backslashes).";
        if (notice != null && !notice.isBlank()) {
            body = notice + "\n\n" + body;
        }
        open(player, title, body, "password", zh ? "新密码" : "New password", 64,
                "set $(password)", zh ? "设置密码" : "Set password");
    }

    /** 关闭玩家当前打开的服务端对话框（没有打开时无副作用）。 */
    public static void clear(ServerPlayer player) {
        try {
            if (player.connection != null) {
                player.connection.send(ClientboundClearDialogPacket.INSTANCE);
            }
        } catch (RuntimeException ignored) {
            // 连接正在断开时可能失败，忽略
        }
    }

    private static void open(ServerPlayer player, String title, String body, String inputKey, String inputLabel,
                             int maxLength, String commandTemplate, String confirmLabel) {
        try {
            boolean zh = zh(player);
            CommonDialogData common = new CommonDialogData(
                    Component.literal(title),
                    Optional.empty(),
                    true,  // 允许 ESC 关闭后改用聊天命令（/invite、/login、/set）；尤其方便管理员在登录世界用 /auth 引导
                    false, // 不暂停单人游戏
                    DialogAction.CLOSE,
                    List.of(new PlainMessage(Component.literal(body), BODY_WIDTH)),
                    List.of(new Input(inputKey, new TextInput(
                            INPUT_WIDTH, Component.literal(inputLabel), true, "", maxLength, Optional.empty())))
            );
            ActionButton confirm = new ActionButton(
                    new CommonButtonData(Component.literal(confirmLabel), BUTTON_WIDTH),
                    Optional.of(command(commandTemplate)));
            ActionButton exit = new ActionButton(
                    new CommonButtonData(Component.literal(zh ? "改用命令" : "Use commands"), BUTTON_WIDTH),
                    Optional.empty());
            Dialog dialog = new MultiActionDialog(common, List.of(confirm), Optional.of(exit), 1);
            player.openDialog(Holder.direct(dialog));
        } catch (RuntimeException e) {
            me.stellarletter.smpauth.SMPAuth.LOGGER.error("打开认证对话框失败", e);
            player.sendSystemMessage(Component.literal("[认证] 无法打开认证界面，请改用聊天命令。"));
        }
    }

    private static Action command(String template) {
        DataResult<ParsedTemplate> parsed = ParsedTemplate.CODEC.parse(NbtOps.INSTANCE, StringTag.valueOf(template));
        ParsedTemplate value = parsed.result().orElseThrow(() ->
                new IllegalStateException("非法的对话框命令模板: " + template));
        return new CommandTemplate(value);
    }
}
