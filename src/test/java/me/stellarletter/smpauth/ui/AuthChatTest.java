package me.stellarletter.smpauth.ui;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthChatTest {

    private record Segment(String text, Style style) {
    }

    private static List<Segment> segments(Component component) {
        List<Segment> out = new ArrayList<>();
        component.visit((style, text) -> {
            out.add(new Segment(text, style));
            return Optional.<Object>empty();
        }, (Object) null, Style.EMPTY);
        return out;
    }

    private static List<Segment> clickableSegments(Component component) {
        return segments(component).stream()
                .filter(segment -> segment.style().getClickEvent() != null)
                .toList();
    }

    @Test
    void inviteCodeBecomesClickableClipboardSegment() {
        Component message = AuthChat.prefixed("已创建邀请码 ABCD-EFGH-JKLM（最大深度 2，最大数量 3）。");
        assertEquals("[认证] 已创建邀请码 ABCD-EFGH-JKLM（最大深度 2，最大数量 3）。", message.getString());

        List<Segment> codes = clickableSegments(message);
        assertEquals(1, codes.size());
        Segment code = codes.get(0);
        assertEquals("ABCD-EFGH-JKLM", code.text());
        assertTrue(code.style().isUnderlined());

        ClickEvent click = code.style().getClickEvent();
        ClickEvent.CopyToClipboard copy = assertInstanceOf(ClickEvent.CopyToClipboard.class, click);
        assertEquals("ABCD-EFGH-JKLM", copy.value());

        HoverEvent.ShowText hover = assertInstanceOf(HoverEvent.ShowText.class, code.style().getHoverEvent());
        assertEquals("点击复制邀请码", hover.value().getString());
    }

    @Test
    void everyInviteCodeInAMessageIsClickable() {
        Component message = AuthChat.format("邀请码 ABCD-EFGH-JKLM，父码：NPQR-STUV-WXYZ。");
        assertEquals("邀请码 ABCD-EFGH-JKLM，父码：NPQR-STUV-WXYZ。", message.getString());

        List<Segment> codes = clickableSegments(message);
        assertEquals(2, codes.size());
        assertEquals("ABCD-EFGH-JKLM", codes.get(0).text());
        assertEquals("NPQR-STUV-WXYZ", codes.get(1).text());
        assertEquals("ABCD-EFGH-JKLM", assertInstanceOf(ClickEvent.CopyToClipboard.class,
                codes.get(0).style().getClickEvent()).value());
        assertEquals("NPQR-STUV-WXYZ", assertInstanceOf(ClickEvent.CopyToClipboard.class,
                codes.get(1).style().getClickEvent()).value());
    }

    @Test
    void nonInviteTextIsLeftUntouched() {
        List<String> texts = List.of(
                "UUID 123e4567-e89b-12d3-a456-426614174000",
                "小写 abcd-efgh-jklm 不是展示格式",
                "ABCD-EFGH-JKLM-NPQR",
                "ABCD-EFGH-JKL0",
                "没有邀请码",
                "");
        for (String text : texts) {
            Component formatted = AuthChat.format(text);
            assertEquals(text, formatted.getString());
            assertTrue(clickableSegments(formatted).isEmpty(), "不应把非邀请码变成可点击：" + text);
        }
    }
}
