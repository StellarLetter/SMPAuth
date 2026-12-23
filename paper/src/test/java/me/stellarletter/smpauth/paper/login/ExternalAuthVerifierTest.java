package me.stellarletter.smpauth.paper.login;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExternalAuthVerifierTest {

    @Test
    void parsesDashedUuid() {
        UUID id = UUID.fromString("47442dd1-36f4-43dc-b419-0b8585ed0468");
        assertEquals(id, ExternalAuthVerifier.parseUuid("47442dd1-36f4-43dc-b419-0b8585ed0468"));
    }

    @Test
    void parsesMojangUndashedUuid() {
        UUID id = UUID.fromString("47442dd1-36f4-43dc-b419-0b8585ed0468");
        assertEquals(id, ExternalAuthVerifier.parseUuid("47442dd136f443dcb4190b8585ed0468"));
        assertEquals(id, ExternalAuthVerifier.parseUuid("  47442dd136f443dcb4190b8585ed0468  "));
    }

    @Test
    void rejectsInvalidUuid() {
        assertNull(ExternalAuthVerifier.parseUuid(null));
        assertNull(ExternalAuthVerifier.parseUuid(""));
        assertNull(ExternalAuthVerifier.parseUuid("not-a-uuid"));
        assertNull(ExternalAuthVerifier.parseUuid("47442dd136f443dcb4190b8585ed046"));
    }
}
