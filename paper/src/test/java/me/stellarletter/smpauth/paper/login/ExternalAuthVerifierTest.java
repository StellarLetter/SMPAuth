package me.stellarletter.smpauth.paper.login;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
    void parsesUnionProfileUuid() {
        UUID id = UUID.fromString("efa6214c-2194-3f29-907c-b0702ef043f9");
        assertEquals(id, ExternalAuthVerifier.parseUnionProfileUuid(
                "{\"internal_id\":44971,\"uuid\":\"efa6214c21943f29907cb0702ef043f9\","
                        + "\"name\":\"sky_1024\",\"backend_scopes\":{\"bind\":\"MUA\",\"all\":[\"MUA\"]}}"));
        assertEquals(id, ExternalAuthVerifier.parseUnionProfileUuid(
                "{\"uuid\":\"efa6214c-2194-3f29-907c-b0702ef043f9\"}"));
        assertNull(ExternalAuthVerifier.parseUnionProfileUuid("{}"));
        assertNull(ExternalAuthVerifier.parseUnionProfileUuid("{\"uuid\":123}"));
        assertNull(ExternalAuthVerifier.parseUnionProfileUuid("not json"));
        assertNull(ExternalAuthVerifier.parseUnionProfileUuid(null));
    }

    @Test
    void derivesUnionProfileBaseFromYggdrasilBase() {
        assertEquals("https://skin.mualliance.ltd/api/union",
                ExternalAuthVerifier.unionProfileBase("https://skin.mualliance.ltd/api/union/yggdrasil"));
        assertEquals("https://skin.mualliance.ltd/api/union",
                ExternalAuthVerifier.unionProfileBase("https://skin.mualliance.ltd/api/union/yggdrasil/only/MUA_SJMC"));
        assertEquals("https://skin.mualliance.ltd/api/union",
                ExternalAuthVerifier.unionProfileBase("https://skin.mualliance.ltd/api/union/yggdrasil/excludes/SJMC/"));
        assertEquals("https://example.com/api/union",
                ExternalAuthVerifier.unionProfileBase("https://example.com/api/union"));
        assertEquals("", ExternalAuthVerifier.unionProfileBase(null));
    }

    @Test
    void rejectsInvalidUuid() {
        assertNull(ExternalAuthVerifier.parseUuid(null));
        assertNull(ExternalAuthVerifier.parseUuid(""));
        assertNull(ExternalAuthVerifier.parseUuid("not-a-uuid"));
        assertNull(ExternalAuthVerifier.parseUuid("47442dd136f443dcb4190b8585ed046"));
    }

    @Test
    void parsesSignedTexturesProperty() {
        JsonObject profile = JsonParser.parseString(
                "{\"properties\":[{\"name\":\"textures\",\"value\":\"abc\",\"signature\":\"sig\"}]}").getAsJsonObject();
        ExternalAuthResult.SkinTextures skin = ExternalAuthVerifier.parseTextures(profile);
        assertNotNull(skin);
        assertEquals("abc", skin.value());
        assertEquals("sig", skin.signature());
    }

    @Test
    void rejectsTexturesWithoutSignature() {
        JsonObject unsigned = JsonParser.parseString(
                "{\"properties\":[{\"name\":\"textures\",\"value\":\"abc\"}]}").getAsJsonObject();
        assertNull(ExternalAuthVerifier.parseTextures(unsigned));

        JsonObject emptySignature = JsonParser.parseString(
                "{\"properties\":[{\"name\":\"textures\",\"value\":\"abc\",\"signature\":\"\"}]}").getAsJsonObject();
        assertNull(ExternalAuthVerifier.parseTextures(emptySignature));

        JsonObject otherProperty = JsonParser.parseString(
                "{\"properties\":[{\"name\":\"other\",\"value\":\"abc\",\"signature\":\"sig\"}]}").getAsJsonObject();
        assertNull(ExternalAuthVerifier.parseTextures(otherProperty));

        assertNull(ExternalAuthVerifier.parseTextures(new JsonObject()));
    }
}
