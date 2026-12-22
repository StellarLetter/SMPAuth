package me.stellarletter.smpauth.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperChatTest {

    private static List<Component> flatten(Component component) {
        List<Component> out = new ArrayList<>();
        out.add(component);
        for (Component child : component.children()) {
            out.addAll(flatten(child));
        }
        return out;
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void inviteCodesBecomeCopyableSegments() {
        Component message = PaperChat.prefixed("已创建邀请码 ABCD-EFGH-JKLM（最大深度 2，最大数量 3）。");
        assertEquals("[认证] 已创建邀请码 ABCD-EFGH-JKLM（最大深度 2，最大数量 3）。", plain(message));
        List<Component> copyable = flatten(message).stream()
                .filter(c -> c.clickEvent() != null)
                .toList();
        assertEquals(1, copyable.size());
        Component code = copyable.get(0);
        assertEquals("ABCD-EFGH-JKLM", plain(code));
        assertEquals(ClickEvent.copyToClipboard("ABCD-EFGH-JKLM"), code.clickEvent());
        assertNotNull(code.hoverEvent());
    }

    @Test
    void everyCodeInOneMessageIsClickable() {
        Component message = PaperChat.format("两张码：ABCD-EFGH-JKLM 和 ABCD-EFGH-JKNP。");
        List<Component> copyable = flatten(message).stream()
                .filter(c -> c.clickEvent() != null)
                .toList();
        assertEquals(2, copyable.size());
        assertEquals("ABCD-EFGH-JKLM", plain(copyable.get(0)));
        assertEquals("ABCD-EFGH-JKNP", plain(copyable.get(1)));
    }

    @Test
    void doesNotMatchUuidsLowercaseOrLongerTokens() {
        String uuid = "00000000-0000-4000-8000-000000000001";
        assertTrue(flatten(PaperChat.format("uuid " + uuid)).stream().noneMatch(c -> c.clickEvent() != null));
        assertTrue(flatten(PaperChat.format("abcd-efgh-jklm")).stream().noneMatch(c -> c.clickEvent() != null));
        assertTrue(flatten(PaperChat.format("XABCD-EFGH-JKLMX")).stream().noneMatch(c -> c.clickEvent() != null));
    }
}
