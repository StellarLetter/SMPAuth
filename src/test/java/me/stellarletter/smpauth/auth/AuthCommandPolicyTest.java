package me.stellarletter.smpauth.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuthCommandPolicyTest {

    @Test
    void allowsOnlyTheUnauthenticatedAuthCommands() {
        assertTrue(AuthCommandPolicy.isAllowedWhilePending("invite CODE"));
        assertTrue(AuthCommandPolicy.isAllowedWhilePending("/invite CODE"));
        assertTrue(AuthCommandPolicy.isAllowedWhilePending("  INVITE"));
        assertTrue(AuthCommandPolicy.isAllowedWhilePending("login password"));
        assertTrue(AuthCommandPolicy.isAllowedWhilePending("set password"));
    }

    @Test
    void blocksAuthEvenForOperators() {
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("auth"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("/auth"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("auth root 2 2"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("auth Someone"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("/AUTH"));
    }

    @Test
    void blocksOtherCommandsAndInvalidInput() {
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("gamemode creative"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("tp 0 64 0"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending(""));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("   "));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending(null));
    }
}
