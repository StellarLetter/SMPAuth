package me.stellarletter.smpauth.paper;

import io.papermc.paper.dialog.Dialog;
import net.kyori.adventure.text.Component;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import org.bukkit.entity.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;

/**
 * 用 Paper 26.4 的服务端对话框 API（{@link Dialog}/{@code Audience#showDialog}）收集邀请码/密码。
 * 对话框由服务端下发、原版客户端即可渲染，因此没有安装客户端 mod 的玩家也能完成认证。
 *
 * <p>按钮通过 {@code commandTemplate}（原版 {@code dynamic/run_command} 模板）把输入框内容填进命令：
 * 例如 {@code invite $(code)}。允许 ESC 关闭并改用聊天命令（{@code /invite}、{@code /login}、{@code /set}）。</p>
 */
public final class PaperDialogs {

    private static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");
    private static final int BODY_WIDTH = 280;
    private static final int INPUT_WIDTH = 240;
    private static final int BUTTON_WIDTH = 150;

    private PaperDialogs() {
    }

    private static boolean zh(Player player) {
        try {
            Locale locale = player.locale();
            return locale != null && locale.getLanguage().toLowerCase(Locale.ROOT).startsWith("zh");
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static void openInvite(Player player, String notice) {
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

    public static void openPassword(Player player, String notice) {
        boolean zh = zh(player);
        String title = zh ? "服务器认证 · 密码" : "Server authentication · Password";
        String body = zh ? "请输入你设置的密码。" : "Enter your password.";
        if (notice != null && !notice.isBlank()) {
            body = notice + "\n\n" + body;
        }
        open(player, title, body, "password", zh ? "密码" : "Password", 64,
                "login $(password)", zh ? "登录" : "Log in");
    }

    public static void openSetPassword(Player player, String notice) {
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
    public static void clear(Player player) {
        try {
            player.closeDialog();
        } catch (RuntimeException ignored) {
            // 连接正在断开时可能失败，忽略
        }
    }

    private static void open(Player player, String title, String body, String inputKey, String inputLabel,
                             int maxLength, String commandTemplate, String confirmLabel) {
        try {
            boolean zh = zh(player);
            Dialog dialog = Dialog.create(factory -> factory.empty()
                    .base(DialogBase.builder(Component.text(title))
                            .canCloseWithEscape(true)
                            .pause(false)
                            .afterAction(DialogBase.DialogAfterAction.CLOSE)
                            .body(List.of(DialogBody.plainMessage(Component.text(body), BODY_WIDTH)))
                            .inputs(List.of(DialogInput.text(inputKey, Component.text(inputLabel))
                                    .width(INPUT_WIDTH)
                                    .maxLength(maxLength)
                                    .build()))
                            .build())
                    .type(DialogType.multiAction(
                            List.of(ActionButton.builder(Component.text(confirmLabel))
                                    .width(BUTTON_WIDTH)
                                    .action(DialogAction.commandTemplate(commandTemplate))
                                    .build()),
                            ActionButton.builder(Component.text(zh ? "改用命令" : "Use commands"))
                                    .width(BUTTON_WIDTH)
                                    .build(),
                            1)));
            player.showDialog(dialog);
        } catch (RuntimeException e) {
            LOGGER.error("打开认证对话框失败", e);
            player.sendMessage(Component.text("[认证] 无法打开认证界面，请改用聊天命令。"));
        }
    }
}
