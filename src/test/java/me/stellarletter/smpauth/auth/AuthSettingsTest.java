package me.stellarletter.smpauth.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AuthSettingsTest {

    @TempDir
    Path dir;

    @Test
    void missingFileDefaultsToEnabledAndCreatesDefault() throws Exception {
        Path file = dir.resolve("smpauth").resolve("settings.properties");
        AuthSettings settings = AuthSettings.load(file);
        assertTrue(settings.premiumCheck());
        assertTrue(Files.exists(file));
        assertTrue(Files.readString(file).contains("premium-check=true"));
    }

    @Test
    void canDisablePremiumCheck() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "premium-check=false\n");
        assertFalse(AuthSettings.load(file).premiumCheck());
    }

    @Test
    void trueValueRemainsEnabled() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "premium-check = TRUE\n");
        assertTrue(AuthSettings.load(file).premiumCheck());
    }

    @Test
    void missingOrInvalidValueFallsBackToEnabled() throws Exception {
        Path file = dir.resolve("settings.properties");
        Files.writeString(file, "something-else=1\n");
        assertTrue(AuthSettings.load(file).premiumCheck());
        Files.writeString(file, "premium-check=maybe\n");
        assertTrue(AuthSettings.load(file).premiumCheck());
    }
}
