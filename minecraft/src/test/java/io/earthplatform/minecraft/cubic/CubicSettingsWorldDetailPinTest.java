package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies independent opt-in world detail pins ({@code earth.relief}, {@code earth.shore},
 * {@code earth.forest}): absent pins preserve Build 98 behavior,
 * new worlds opt in via {@code -Dearthplatform.earth.<pin>=v1}, existing worlds are unaffected,
 * and unknown values fail fast.
 */
class CubicSettingsWorldDetailPinTest {
    private static final String[] SYS_KEYS = {
            "earthplatform.earth.relief",
            "earthplatform.earth.shore",
            "earthplatform.earth.forest"
    };
    private static Registry<Biome> biomes;

    @BeforeAll
    static void bootBiomes() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.BIOME).listElements().forEach(holder ->
                registry.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        try (var in = CubicSettingsWorldDetailPinTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            Biome biome = Biome.DIRECT_CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, lookup), json).getOrThrow();
            registry.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")),
                    biome, RegistrationInfo.BUILT_IN);
        }
        biomes = registry;
    }

    @Test
    void pinParsingAcceptsSupportedVersionsAndRejectsUnknowns() {
        assertFalse(CubicSettings.isReliefV1(null));
        assertFalse(CubicSettings.isReliefV1(""));
        assertTrue(CubicSettings.isReliefV1(EarthGenerator.RELIEF_V1));
        assertFalse(CubicSettings.isReliefV1("v2"));
        assertEquals("v2", CubicSettings.reliefVersion("v2"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.reliefVersion("v99"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isReliefV1("true"));

        assertFalse(CubicSettings.isShoreV1(null));
        assertFalse(CubicSettings.isShoreV1(""));
        assertTrue(CubicSettings.isShoreV1(EarthGenerator.SHORE_V1));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isShoreV1("v0"));

        assertFalse(CubicSettings.isForestV1(null));
        assertFalse(CubicSettings.isForestV1(""));
        assertTrue(CubicSettings.isForestV1(EarthGenerator.FOREST_V1));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isForestV1("v2"));
    }

    @Test
    void pinWritersOmitAbsentAndRejectUnknowns() {
        Properties props = new Properties();
        CubicSettings.pinRelief(props, "");
        CubicSettings.pinShore(props, null);
        CubicSettings.pinForest(props, "");
        assertTrue(props.isEmpty(), "default/absent pins must not write lines");

        CubicSettings.pinRelief(props, EarthGenerator.RELIEF_V1);
        CubicSettings.pinShore(props, EarthGenerator.SHORE_V1);
        CubicSettings.pinForest(props, EarthGenerator.FOREST_V1);
        assertEquals("v1", props.getProperty("earth.relief"));
        assertEquals("v1", props.getProperty("earth.shore"));
        assertEquals("v1", props.getProperty("earth.forest"));

        CubicSettings.pinRelief(props, EarthGenerator.RELIEF_V2);
        assertEquals("v2", props.getProperty("earth.relief"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinRelief(new Properties(), "v99"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinShore(new Properties(), "true"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinForest(new Properties(), "v0"));
    }

    @Test
    void newWorldOptInRoundTripsIndependentlyAndExistingWorldsStayAt98(@TempDir Path tempDir) throws Exception {
        String prevOffline = System.getProperty("earthplatform.earth.offline");
        String[] prevPins = saveAndClearPinProperties();
        System.setProperty("earthplatform.earth.offline", "true");
        CubicSettings.cacheFolderOverride = tempDir.resolve("cache");
        CubicSettings.resetForTests();
        try {
            // 1. Default new world writes no v1 detail pins and opens with all three disabled.
            Path defaultWorld = tempDir.resolve("default-98");
            CubicSettings.pinEarth(defaultWorld, EarthSettings.defaults(), "Default");
            Properties defaultProps = loadProps(defaultWorld);
            assertNull(defaultProps.getProperty("earth.relief"));
            assertNull(defaultProps.getProperty("earth.shore"));
            assertNull(defaultProps.getProperty("earth.forest"));

            EarthGenerator openedDefault = assertInstanceOf(EarthGenerator.class, CubicSettings.open(defaultWorld, 1234L, biomes));
            assertFalse(openedDefault.reliefV1());
            assertFalse(openedDefault.reliefV2());
            assertFalse(openedDefault.shoreV1());
            assertFalse(openedDefault.forestV1());

            // 2. Each opt-in system property activates only its own pin on a new world.
            System.setProperty("earthplatform.earth.relief", "v1");
            Path reliefWorld = tempDir.resolve("relief-only");
            CubicSettings.pinEarth(reliefWorld, EarthSettings.defaults(), "Relief");
            System.clearProperty("earthplatform.earth.relief");
            Properties reliefProps = loadProps(reliefWorld);
            assertEquals("v1", reliefProps.getProperty("earth.relief"));
            assertNull(reliefProps.getProperty("earth.shore"));
            assertNull(reliefProps.getProperty("earth.forest"));
            EarthGenerator openedRelief = assertInstanceOf(EarthGenerator.class, CubicSettings.open(reliefWorld, 1234L, biomes));
            assertTrue(openedRelief.reliefV1());
            assertFalse(openedRelief.shoreV1());
            assertFalse(openedRelief.forestV1());

            // V2 is independently pinned, survives reopening without the JVM flag, and has its own far cache stamp.
            System.setProperty("earthplatform.earth.relief", "v2");
            Path reliefV2World = tempDir.resolve("relief-v2-only");
            CubicSettings.pinEarth(reliefV2World, EarthSettings.defaults(), "Relief v2");
            System.clearProperty("earthplatform.earth.relief");
            assertEquals("v2", loadProps(reliefV2World).getProperty("earth.relief"));
            EarthGenerator openedV2 = assertInstanceOf(EarthGenerator.class, CubicSettings.open(reliefV2World, 1234L, biomes));
            assertTrue(openedV2.reliefV2());
            assertFalse(openedV2.reliefV1());
            assertFalse(openedV2.shoreV1());
            assertFalse(openedV2.forestV1());
            openedV2.customTrees(true);
            assertEquals("relief=v2", openedV2.farFingerprint());
            openedV2.enableReliefV1();
            assertFalse(openedV2.reliefV2());
            assertEquals("relief=v1", openedV2.farFingerprint());
            openedV2.enableReliefV2();
            assertFalse(openedV2.reliefV1());
            assertEquals("relief=v2", openedV2.farFingerprint());

            System.setProperty("earthplatform.earth.shore", "v1");
            System.setProperty("earthplatform.earth.forest", "v1");
            Path multiWorld = tempDir.resolve("shore-forest");
            EarthGenerator openedMulti = assertInstanceOf(EarthGenerator.class, CubicSettings.open(multiWorld, 1234L, biomes));
            assertFalse(openedMulti.reliefV1());
            assertTrue(openedMulti.shoreV1());
            assertTrue(openedMulti.forestV1());

            // 3. Opt-in JVM properties do not alter an already-pinned Build 98 world.
            System.setProperty("earthplatform.earth.relief", "v2");
            EarthGenerator reopenedDefault = assertInstanceOf(EarthGenerator.class, CubicSettings.open(defaultWorld, 1234L, biomes));
            assertFalse(reopenedDefault.reliefV1());
            assertFalse(reopenedDefault.reliefV2());
            assertFalse(reopenedDefault.shoreV1());
            assertFalse(reopenedDefault.forestV1());
            assertNull(loadProps(defaultWorld).getProperty("earth.relief"));
            EarthGenerator reopenedV1 = assertInstanceOf(EarthGenerator.class, CubicSettings.open(reliefWorld, 1234L, biomes));
            assertTrue(reopenedV1.reliefV1());
            assertFalse(reopenedV1.reliefV2());

            // 4. Unknown opt-in JVM property fails fast when pinning a new world.
            clearPinProperties();
            System.setProperty("earthplatform.earth.forest", "v99");
            assertThrows(IllegalStateException.class,
                    () -> CubicSettings.pinEarth(tempDir.resolve("bad-sysprop"), EarthSettings.defaults(), "Bad"));
            clearPinProperties();

            // 5. Unknown values in saved generator.properties fail fast on open for each pin.
            for (String key : new String[]{"earth.relief", "earth.shore", "earth.forest"}) {
                Path badWorld = tempDir.resolve("bad-" + key);
                writeEarthProperties(badWorld, Map.of(key, "v99"));
                assertThrows(IllegalStateException.class, () -> CubicSettings.open(badWorld, 1234L, biomes),
                        "unknown value for " + key + " must fail fast");
            }
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = null;
            restorePinProperties(prevPins);
            if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", prevOffline);
        }
    }

    private static String[] saveAndClearPinProperties() {
        String[] prev = new String[SYS_KEYS.length];
        for (int i = 0; i < SYS_KEYS.length; i++) {
            prev[i] = System.getProperty(SYS_KEYS[i]);
            System.clearProperty(SYS_KEYS[i]);
        }
        return prev;
    }

    private static void clearPinProperties() {
        for (String key : SYS_KEYS) System.clearProperty(key);
    }

    private static void restorePinProperties(String[] prev) {
        for (int i = 0; i < SYS_KEYS.length; i++) {
            if (prev[i] == null) System.clearProperty(SYS_KEYS[i]);
            else System.setProperty(SYS_KEYS[i], prev[i]);
        }
    }

    private static Properties loadProps(Path world) throws Exception {
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(world.resolve("generator.properties"), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }

    private static void writeEarthProperties(Path folder, Map<String, String> extra) throws Exception {
        Files.createDirectories(folder);
        Properties p = new Properties();
        EarthSettings d = EarthSettings.defaults();
        p.setProperty("generator", EarthGenerator.ID);
        p.setProperty("earth.latitude", Double.toString(d.latitude()));
        p.setProperty("earth.longitude", Double.toString(d.longitude()));
        p.setProperty("earth.metresPerBlock", Double.toString(d.metresPerBlock()));
        p.setProperty("earth.projection", d.projection());
        p.setProperty("earth.elevation", CubicSettings.legacyBaseline());
        p.setProperty("earth.cover", WorldCoverSource.DATASET_ID);
        p.setProperty("earth.climate", ClimateSource.DATASET_ID);
        p.setProperty("earth.rivers", RiverMap.V2_ID);
        p.setProperty("earth.hydrology", EarthGenerator.HYDROLOGY_V3);
        extra.forEach(p::setProperty);
        try (Writer writer = Files.newBufferedWriter(folder.resolve("generator.properties"), StandardCharsets.UTF_8)) {
            p.store(writer, "test world");
        }
    }
}
