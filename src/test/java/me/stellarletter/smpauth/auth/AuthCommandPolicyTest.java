package me.stellarletter.smpauth.auth;

import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.rcon.RconConsoleSource;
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
        // /hub 虽然不需要权限，但未认证玩家仍被隔离在登录世界，不能用它离开
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("hub"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("/hub"));
        // /invite-as 是控制台代玩家建码命令，不属于未认证白名单（不能与 invite 前缀混淆）
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("invite-as Alice 1 1"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("/invite-as Alice 1 1"));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending(""));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending("   "));
        assertFalse(AuthCommandPolicy.isAllowedWhilePending(null));
    }

    @Test
    void onlyServerConsoleAndRconCountAsConsoleSources() {
        assertTrue(AuthCommandPolicy.isConsoleSource(new RconConsoleSource(null)));
        assertFalse(AuthCommandPolicy.isConsoleSource(CommandSource.NULL));
        assertFalse(AuthCommandPolicy.isConsoleSource(new CommandSource() {
            @Override
            public void sendSystemMessage(Component component) {
            }

            @Override
            public boolean acceptsSuccess() {
                return false;
            }

            @Override
            public boolean acceptsFailure() {
                return false;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        }));
        assertFalse(AuthCommandPolicy.isConsoleSource(null));
    }
}
