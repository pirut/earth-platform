package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.TerrariumTileSource;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Verifies package-visible detail pin fields, public activation methods, and {@link EarthGenerator#farFingerprint()}
 * cache isolation on {@link EarthGenerator}.
 */
class EarthGeneratorDetailPinTest {
    private static Registry<Biome> biomes;
    private static TerrariumTileSource tiles;

    @BeforeAll
    static void setup() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> r = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var registries = VanillaRegistries.createLookup();
        registries.lookupOrThrow(Registries.BIOME).listElements().forEach(h -> r.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        try (var in = EarthGeneratorDetailPinTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            Biome glacial = Biome.DIRECT_CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, registries), json).getOrThrow();
            r.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")),
                    glacial, RegistrationInfo.BUILT_IN);
        }
        biomes = r.freeze();
        tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/tiles/"), null, false, 16, 1, Duration.ofSeconds(1));
    }

    @AfterAll
    static void tearDown() {
        if (tiles != null) tiles.close();
    }

    private static EarthGenerator fresh() {
        EarthGenerator earth = new EarthGenerator(1234L, biomes, EarthSettings.defaults(), tiles, null, null, null);
        earth.customTrees(true);
        return earth;
    }

    @Test
    void packageVisibleFieldsDefaultFalseAndActivateIndependently() {
        EarthGenerator earth = fresh();
        assertFalse(earth.reliefV1);
        assertFalse(earth.shoreV1);
        assertFalse(earth.forestV1);
        assertFalse(earth.overhangsV1);
        assertEquals("", earth.farFingerprint(), "absent pins preserve Build 98 farFingerprint");

        earth.enableReliefV1();
        assertTrue(earth.reliefV1);
        assertTrue(earth.reliefV1());
        assertFalse(earth.shoreV1);
        assertFalse(earth.forestV1);
        assertFalse(earth.overhangsV1);
        assertEquals("relief=v1", earth.farFingerprint());

        earth.enableShoreV1();
        assertTrue(earth.shoreV1);
        assertTrue(earth.shoreV1());
        assertEquals("relief=v1,shore=v1", earth.farFingerprint());

        earth.enableForestV1();
        assertTrue(earth.forestV1);
        assertTrue(earth.forestV1());
        assertEquals("relief=v1,shore=v1,forest=v1", earth.farFingerprint());

        earth.enableOverhangsV1();
        assertTrue(earth.overhangsV1);
        assertTrue(earth.overhangsV1());
        assertEquals("relief=v1,shore=v1,forest=v1,overhangs=v1", earth.farFingerprint());

        earth.customTrees(false);
        assertEquals("vanillaTrees,relief=v1,shore=v1,forest=v1,overhangs=v1", earth.farFingerprint());
    }
}
