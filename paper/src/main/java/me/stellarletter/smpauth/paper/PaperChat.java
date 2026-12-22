package me.stellarletter.smpauth.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 认证聊天提示的富文本拼装（Adventure）。
 *
 * <p>提示里的邀请码（展示格式 {@code XXXX-XXXX-XXXX}）被渲染成可点击片段：点击直接复制到剪贴板
 * （{@link ClickEvent#copyToClipboard(String)}）。点击事件随服务端消息下发，玩家无需安装客户端。
 * 控制台/RCON 输出仍然是纯文本（由命令层直接 sendMessage(String)）。</p>
 */
public final class PaperChat {

    /** 展示格式的邀请码：3 组 4 位，字符表不含 I/O/0/1；前后不能紧挨字母数字或连字符，避免误匹配 UUID 等长串。 */
    private static final Pattern FORMATTED_CODE = Pattern.compile(
            "(?<![A-Za-z0-9-])[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}"
                    + "(?:-[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{4}){2}(?![A-Za-z0-9-])");

    private PaperChat() {
    }

    /** 带 {@code [认证] } 前缀的提示，消息里的邀请码渲染为可点击复制。 */
    public static Component prefixed(String message) {
        return Component.text("[认证] ").append(format(message));
    }

    /** 把提示文本里的邀请码转成可点击复制到剪贴板的组件，其余文字原样保留。 */
    public static Component format(String message) {
        if (message == null || message.isEmpty()) {
            return Component.empty();
        }
        Component out = Component.empty();
        Matcher matcher = FORMATTED_CODE.matcher(message);
        int last = 0;
        while (matcher.find()) {
            if (matcher.start() > last) {
                out = out.append(Component.text(message.substring(last, matcher.start())));
            }
            out = out.append(copyableCode(matcher.group()));
            last = matcher.end();
        }
        if (last < message.length()) {
            out = out.append(Component.text(message.substring(last)));
        }
        return out;
    }

    /** 单个邀请码片段：青色下划线，悬停提示，点击把带连字符的展示格式复制到剪贴板。 */
    public static Component copyableCode(String displayedCode) {
        return Component.text(displayedCode, NamedTextColor.AQUA, TextDecoration.UNDERLINED)
                .clickEvent(ClickEvent.copyToClipboard(displayedCode))
                .hoverEvent(HoverEvent.showText(Component.text("点击复制邀请码", NamedTextColor.GRAY)));
    }
}
