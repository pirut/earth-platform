package io.earthplatform.minecraft.cubic.compat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * #261: the Earth is its own dimension, so a mod whose mobs spawn only "in the Overworld" finds
 * neither the dimension nor, in mods made with MCreator, the biome tag {@code minecraft:overworld}
 * they fall back to. The Earth's biomes are Overworld biomes, and the tag says so.
 */
class OverworldBiomeTagTest {
    @Test void overworldBiomesCarryThePlainOverworldTag() throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream("data/minecraft/tags/worldgen/biome/overworld.json")) {
            assertNotNull(in, "data/minecraft/tags/worldgen/biome/overworld.json");
            JsonObject tag = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertFalse(tag.get("replace").getAsBoolean(), "must add to the tag, never replace another pack's entries");
            assertEquals(1, tag.getAsJsonArray("values").size());
            assertEquals("#minecraft:is_overworld", tag.getAsJsonArray("values").get(0).getAsString());
        }
    }
}
