package me.stellarletter.smpauth.paper;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperCommandPolicyTest {

    @Test
    void allowsOnlyInviteLoginSetWhilePending() {
        assertTrue(PaperCommandPolicy.isAllowedWhilePending("/invite ABC"));
        assertTrue(PaperCommandPolicy.isAllowedWhilePending("  /invite"));
        assertTrue(PaperCommandPolicy.isAllowedWhilePending("//login secret"));
        assertTrue(PaperCommandPolicy.isAllowedWhilePending("set abc12345"));
        assertTrue(PaperCommandPolicy.isAllowedWhilePending("/LOGIN secret"));
    }

    @Test
    void rejectsEverythingElseWhilePending() {
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/auth"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/auth root 1 1"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/hub"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/minecraft:invite ABC"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/invitex"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending("/"));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending(""));
        assertFalse(PaperCommandPolicy.isAllowedWhilePending(null));
    }
}
