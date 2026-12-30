package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The mods Earth Platform cannot share a game with are declared to both loaders, so they stop it with a reason. */
class IncompatibleModsTest {
    private static final Path PROJECT = Path.of(System.getProperty("earthplatform.test.projectDirectory"));

    /** Chunks3 is this same engine; with both, the two copies patch the same lines and crash while loading (mc-mods#164). */
    @Test void chunks3BesideItsOwnEngineIsRefused() throws Exception {
        String toml = Files.readString(PROJECT.resolve("src/main/templates/META-INF/neoforge.mods.toml"));
        assertTrue(java.util.Arrays.stream(toml.split("\\[\\[dependencies")).anyMatch(block -> block.contains("modId=\"chunks3\"")
                && block.contains("type=\"incompatible\"") && block.contains("versionRange=\"*\"")));
        var fabric = JsonParser.parseString(Files.readString(PROJECT.resolve("../fabric/src/main/resources/fabric.mod.json"))).getAsJsonObject();
        assertEquals("*", fabric.getAsJsonObject("breaks").get("chunks3").getAsString());
    }
}
