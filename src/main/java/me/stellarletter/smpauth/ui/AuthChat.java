package me.stellarletter.smpauth.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 认证聊天提示的富文本拼装。
 *
 * <p>通知里的邀请码（展示格式 {@code XXXX-XXXX-XXXX}）会被渲染成可点击的片段：
 * 点击直接复制到剪贴板（{@link ClickEvent.CopyToClipboard}）。点击事件是原版聊天组件自带的能力，
 * 由服务端随消息下发，因此<strong>玩家无需安装本 mod 的客户端部分</strong>。</p>
 *
 * <p>只处理展示用纯文本，不改变任何业务逻辑；控制台/RCON 输出仍然只看到同样的纯文本。</p>
 */
public final class AuthChat {

    /** 展示格式的邀请码：3 组 4 位，字符表不含 I/O/0/1；前后不能紧挨字母数字或连字符，避免误匹配 UUID 等长串。 */
    private static final Pattern FORMATTED_CODE = Pattern.compile(
            "(?<![A-Za-z0-9-])[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}"
                    + "(?:-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}){2}(?![A-Za-z0-9-])");

    private static final ChatFormatting CODE_COLOR = ChatFormatting.AQUA;

    private AuthChat() {
    }

    /** 带 {@code [认证] } 前缀的提示，消息里的邀请码渲染为可点击复制。 */
    public static Component prefixed(String message) {
        return Component.literal("[认证] ").append(format(message));
    }

    /**
     * 把一段提示文本里的邀请码（{@code XXXX-XXXX-XXXX}）转成可点击复制到剪贴板的组件，
     * 其余文字原样保留。
     */
    public static Component format(String message) {
        MutableComponent out = Component.empty();
        if (message == null || message.isEmpty()) {
            return out;
        }
        Matcher matcher = FORMATTED_CODE.matcher(message);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) {
                out.append(Component.literal(message.substring(last, matcher.start())));
            }
            out.append(copyableCode(matcher.group()));
            last = matcher.end();
        }
        if (last < message.length()) {
            out.append(Component.literal(message.substring(last)));
        }
        return out;
    }

    /**
     * 单个邀请码片段：显示为 {@code XXXX-XXXX-XXXX}（青色下划线），悬停提示，
     * 点击把带连字符的展示格式复制到剪贴板（{@code /invite} 与对话框都接受带连字符的码）。
     */
    public static Component copyableCode(String displayedCode) {
        return Component.literal(displayedCode).withStyle(style -> style
                .withColor(CODE_COLOR)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent.CopyToClipboard(displayedCode))
                .withHoverEvent(new HoverEvent.ShowText(
                        Component.literal("点击复制邀请码").withStyle(ChatFormatting.GRAY))));
    }
}
