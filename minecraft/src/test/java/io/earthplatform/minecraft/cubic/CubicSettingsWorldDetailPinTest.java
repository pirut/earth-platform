package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.BuildingHeightSource;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.CityEarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.gen.HighlandsGenerator;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** New worlds pin current detail versions; saved worlds keep every historical pin choice. */
class CubicSettingsWorldDetailPinTest {
    private static final String[] SYS_KEYS = {
            "earthplatform.earth.relief",
            "earthplatform.earth.shore",
            "earthplatform.earth.forest"
    };
    private static final String CITY_STYLE = "earthplatform.earth.cityStyle";
    private static final String ROADLESS = "earthplatform.earth.roadless";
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
    void realFieldsAreOnExactlyWithCitiesAndRoadsInNewWorlds() throws Exception {
        Path off = tempDir.resolve("cities-off"), on = tempDir.resolve("cities-on");
        CubicSettings.pinEarth(off, EarthSettings.defaults(), "");
        CubicSettings.pinEarth(on, EarthSettings.defaults(), "", true);
        assertEquals("fields-ftw2e-2024", loadProps(off).getProperty("earth.farmland"), "the data's version, whatever the cities");
        assertEquals("fields-ftw2e-2024", loadProps(on).getProperty("earth.farmland"));
        EarthGenerator wild = open(off);
        assertFalse(wild.fields());
        assertTrue(wild.greenFarmland());
        assertFalse(wild.farFingerprint().contains("farmland"), "drawn as green farmland is, so its far tiles match");
        assertTrue(open(on).fields());
        assertTrue(open(on).farFingerprint().contains("farmland=fields-ftw2e-2024"));

        // The choice is read from the save each time it is opened: fields go with it, each way.
        Path file = off.resolve("generator.properties");
        String saved = Files.readString(file);
        Files.writeString(file, saved + "earth.cities=openfreemap-v1\nearth.cityStyle=horizon-v3\n");
        assertTrue(open(off).fields());
        Files.writeString(file, saved);
        assertFalse(open(off).fields());
    }

    @Test
    void worldsWithoutTheFieldsPinNeverGetFieldsEvenWithCities() throws Exception {
        // As every released build saved them: green farmland, or from before build 89 no farmland line at all.
        for (boolean cities : new boolean[] {false, true}) {
            for (String line : new String[] {"earth.farmland=green", ""}) {
                Path world = tempDir.resolve("old-" + cities + "-" + line.length());
                CubicSettings.pinEarth(world, EarthSettings.defaults(), "", cities);
                Path file = world.resolve("generator.properties");
                Files.writeString(file, Files.readString(file).replace("earth.farmland=fields-ftw2e-2024", line));
                EarthGenerator old = open(world);
                assertFalse(old.fields(), world.toString());
                assertEquals(!line.isEmpty(), old.greenFarmland());
                assertFalse(old.farFingerprint().contains("farmland"));
            }
        }
        Path world = tempDir.resolve("unknown");
        CubicSettings.pinEarth(world, EarthSettings.defaults(), "");
        Path file = world.resolve("generator.properties");
        Files.writeString(file, Files.readString(file).replace("earth.farmland=fields-ftw2e-2024", "earth.farmland=fields-ftw9"));
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> open(world));
        assertTrue(refused.getMessage().contains("earth.farmland"), refused.getMessage());
    }

    @Test
    void pinParsingAcceptsSupportedVersionsAndRejectsUnknowns() {
        assertFalse(CubicSettings.isReliefV1(null));
        assertFalse(CubicSettings.isReliefV1(""));
        assertTrue(CubicSettings.isReliefV1(EarthGenerator.RELIEF_V1));
        assertFalse(CubicSettings.isReliefV1("v2"));
        assertEquals("v2", CubicSettings.reliefVersion("v2"));
        assertEquals("v3", CubicSettings.reliefVersion("v3"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.reliefVersion("v4"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.reliefVersion("v99"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isReliefV1("true"));

        assertFalse(CubicSettings.isShoreV1(null));
        assertFalse(CubicSettings.isShoreV1(""));
        assertTrue(CubicSettings.isShoreV1(EarthGenerator.SHORE_V1));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isShoreV1("v0"));
        assertFalse(CubicSettings.isShoreV1("v2"));
        assertEquals("v2", CubicSettings.shoreVersion("v2"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.shoreVersion("v3"));

        assertFalse(CubicSettings.isForestV1(null));
        assertFalse(CubicSettings.isForestV1(""));
        assertTrue(CubicSettings.isForestV1(EarthGenerator.FOREST_V1));
        assertFalse(CubicSettings.isForestV1("v2"));
        assertEquals("v2", CubicSettings.forestVersion("v2"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.isForestV1("v3"));
    }

    @Test
    void pinWritersOmitAbsentAndRejectUnknowns() {
        Properties props = new Properties();
        CubicSettings.pinRelief(props, "");
        CubicSettings.pinShore(props, null);
        CubicSettings.pinForest(props, "");
        assertTrue(props.isEmpty(), "absent saved pins must not write lines");

        CubicSettings.pinRelief(props, EarthGenerator.RELIEF_V1);
        CubicSettings.pinShore(props, EarthGenerator.SHORE_V1);
        CubicSettings.pinForest(props, EarthGenerator.FOREST_V1);
        assertEquals("v1", props.getProperty("earth.relief"));
        assertEquals("v1", props.getProperty("earth.shore"));
        assertEquals("v1", props.getProperty("earth.forest"));

        CubicSettings.pinRelief(props, EarthGenerator.RELIEF_V2);
        assertEquals("v2", props.getProperty("earth.relief"));
        CubicSettings.pinRelief(props, EarthGenerator.RELIEF_V3);
        assertEquals("v3", props.getProperty("earth.relief"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinRelief(new Properties(), "v99"));
        CubicSettings.pinShore(props, EarthGenerator.SHORE_V2);
        assertEquals("v2", props.getProperty("earth.shore"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinShore(new Properties(), "true"));
        CubicSettings.pinForest(props, EarthGenerator.FOREST_V2);
        assertEquals("v2", props.getProperty("earth.forest"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinForest(new Properties(), "v0"));
        assertThrows(IllegalStateException.class, () -> CubicSettings.pinForest(new Properties(), "v3"));
    }

    @TempDir Path tempDir;
    private String prevOffline, prevCityStyle;
    private String[] prevPins;
    private Path prevCacheFolder;

    @BeforeEach
    void isolateWorldSettings() {
        prevOffline = System.getProperty("earthplatform.earth.offline");
        prevPins = saveAndClearPinProperties();
        prevCityStyle = System.clearProperty(CITY_STYLE);
        prevCacheFolder = CubicSettings.cacheFolderOverride;
        CubicSettings.resetForTests();
        CubicSettings.cacheFolderOverride = tempDir.resolve("cache");
        System.setProperty("earthplatform.earth.offline", "true");
    }

    @AfterEach
    void restoreWorldSettings() {
        CubicSettings.resetForTests();
        CubicSettings.cacheFolderOverride = prevCacheFolder;
        restorePinProperties(prevPins);
        if (prevCityStyle == null) System.clearProperty(CITY_STYLE);
        else System.setProperty(CITY_STYLE, prevCityStyle);
        if (prevOffline == null) System.clearProperty("earthplatform.earth.offline");
        else System.setProperty("earthplatform.earth.offline", prevOffline);
    }

    @Test
    void roadsAreTakenOutOfTheGroundOnlyInNewWorldsWithoutCities() throws Exception {
        Path world = tempDir.resolve("no-roads");
        CubicSettings.pinEarth(world, EarthSettings.defaults(), "");
        assertEquals("roadless-v1", loadProps(world).getProperty("earth.roads"));
        EarthGenerator earth = open(world);
        assertTrue(earth.roadless());
        assertTrue(earth.farFingerprint().contains("roads=roadless-v1"));

        Path city = tempDir.resolve("with-cities");
        CubicSettings.pinEarth(city, EarthSettings.defaults(), "", true);
        assertNull(loadProps(city).getProperty("earth.roads"));
        assertFalse(open(city).roadless());
        assertFalse(open(city).farFingerprint().contains("roads="));
        // Even with the line written in by hand, a world with cities keeps the ground its streets lie on.
        Path file = city.resolve("generator.properties");
        Files.writeString(file, Files.readString(file) + "\nearth.roads=roadless-v1\n");
        assertFalse(open(city).roadless());

        Path old = tempDir.resolve("from-before");
        writeEarthProperties(old, Map.of());
        byte[] saved = Files.readAllBytes(old.resolve("generator.properties"));
        assertFalse(open(old).roadless());
        assertFalse(open(old).farFingerprint().contains("roads="));
        CubicSettings.pinEarth(old, EarthSettings.defaults(), "");
        assertArrayEquals(saved, Files.readAllBytes(old.resolve("generator.properties")), "a saved world is not pinned anew");
        assertFalse(Files.exists(old.resolve("roads")));

        Path later = tempDir.resolve("from-later");
        writeEarthProperties(later, Map.of("earth.roads", "roadless-v2"));
        assertTrue(assertThrows(IllegalStateException.class, () -> open(later)).getMessage().contains("roadless-v2"));

        System.setProperty(ROADLESS, "false");
        try {
            Path off = tempDir.resolve("switched-off");
            CubicSettings.pinEarth(off, EarthSettings.defaults(), "");
            assertNull(loadProps(off).getProperty("earth.roads"));
        } finally {
            System.clearProperty(ROADLESS);
        }
    }

    @Test
    void citiesAreOptInAndPinnedOnlyOnce() throws Exception {
        Path wild = tempDir.resolve("wild");
        CubicSettings.pinEarth(wild, EarthSettings.defaults(), "");
        CubicSettings.pinEarth(wild, EarthSettings.defaults(), "", true);
        assertNull(loadProps(wild).getProperty("earth.cities"));
        assertNull(loadProps(wild).getProperty("earth.cityStyle"));
        assertEquals(EarthGenerator.class, open(wild).getClass());
        assertFalse(Files.exists(wild.resolve("cities")));

        Path city = tempDir.resolve("city");
        CubicSettings.pinEarth(city, EarthSettings.defaults(), "", true);
        CubicSettings.pinEarth(city, EarthSettings.defaults(), "", false);
        assertEquals("openfreemap-v1", loadProps(city).getProperty("earth.cities"));
        assertEquals("horizon-v3", loadProps(city).getProperty("earth.cityStyle"));
        EarthGenerator generator = open(city);
        assertTrue(generator.credits().contains("OpenStreetMap"));
        assertTrue(generator.farFingerprint().contains("cities=openfreemap-v1"));
        assertNotEquals(open(wild).farFingerprint(), generator.farFingerprint());
        assertTrue(generator.farFingerprint().contains("cityStyle=horizon-v3"));
        assertTrue(generator.credits().contains("Natural Earth"));
        assertTrue(((CityEarthGenerator) generator).horizonCities());
        assertFalse(generator.farFingerprint().contains("|"));
        var tokens = java.util.List.of(generator.farFingerprint().split(","));
        for (String token : new String[]{"cityStyle=horizon-v3", "cityHeights=city-heights-3dep-v1",
                "roadRules=v1", "countries=EPC3", "skyline=v1"})
            assertEquals(1, java.util.Collections.frequency(tokens, token), token);
        Path legacy = tempDir.resolve("legacy-city");
        writeEarthProperties(legacy, Map.of("earth.cities", "openfreemap-v1"));
        EarthGenerator old = open(legacy);
        assertFalse(old.farFingerprint().contains("cityStyle="));
        assertFalse(((CityEarthGenerator) old).detailedCities());
        assertFalse(((CityEarthGenerator) old).horizonCities());
        assertTrue(old.farFingerprint().endsWith(",cities=openfreemap-v1,cityLod=2"));
        assertNotEquals(old.farFingerprint(), generator.farFingerprint());
        CubicSettings.pinEarth(legacy, EarthSettings.defaults(), "", true);
        assertNull(loadProps(legacy).getProperty("earth.cityStyle"));
        Path waterfront = tempDir.resolve("waterfront-city");
        writeEarthProperties(waterfront, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", "waterfront-v2"));
        byte[] savedWaterfront = Files.readAllBytes(waterfront.resolve("generator.properties"));
        CityEarthGenerator previous = assertInstanceOf(CityEarthGenerator.class, open(waterfront));
        assertTrue(previous.detailedCities());
        assertFalse(previous.horizonCities());
        assertEquals(old.farFingerprint() + ",cityStyle=waterfront-v2,cityHeights=city-heights-3dep-v1",
                previous.farFingerprint());
        assertFalse(previous.credits().contains("Natural Earth"));
        CubicSettings.pinEarth(waterfront, EarthSettings.defaults(), "", true);
        assertArrayEquals(savedWaterfront, Files.readAllBytes(waterfront.resolve("generator.properties")));
        Path unknownStyle = tempDir.resolve("unknown-style");
        writeEarthProperties(unknownStyle, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", "unknown"));
        assertThrows(IllegalStateException.class, () -> open(unknownStyle));
        assertFalse(Files.exists(city.resolve("cities")), "opening a save should not request tiles");
        writeEarthProperties(city, Map.of("earth.cities", "not-supported"));
        assertThrows(IllegalStateException.class, () -> open(city));
    }

    @Test
    void experimentalCityStyleNeedsAnExplicitSettingAndShoresStaySaved() throws Exception {
        // Defaults: wilderness, and horizon-v3 with shore v2 when cities are chosen.
        Path today = tempDir.resolve("today-city");
        CubicSettings.pinEarth(today, EarthSettings.defaults(), "", true);
        assertEquals("horizon-v3", loadProps(today).getProperty("earth.cityStyle"));
        assertEquals("v2", loadProps(today).getProperty("earth.shore"));
        // A city from before shore v2 was the default.
        System.setProperty(SYS_KEYS[1], "v1");
        Path plain = tempDir.resolve("plain-city");
        CubicSettings.pinEarth(plain, EarthSettings.defaults(), "", true);
        assertEquals("horizon-v3", loadProps(plain).getProperty("earth.cityStyle"));
        assertEquals("v1", loadProps(plain).getProperty("earth.shore"));

        System.setProperty(CITY_STYLE, "streets-v4");
        clearPinProperties();
        Path wild = tempDir.resolve("still-wild");
        CubicSettings.pinEarth(wild, EarthSettings.defaults(), "");
        assertNull(loadProps(wild).getProperty("earth.cities"), "the style setting doesn't turn cities on");
        assertNull(loadProps(wild).getProperty("earth.cityStyle"));
        assertDetail(open(wild), "v3", "v2", "v1");
        Path streets = tempDir.resolve("streets");
        CubicSettings.pinEarth(streets, EarthSettings.defaults(), "", true);
        byte[] saved = Files.readAllBytes(streets.resolve("generator.properties"));
        assertEquals("streets-v4", loadProps(streets).getProperty("earth.cityStyle"));
        assertPins(loadProps(streets), "v3", "v2", "v1");
        // Neither an older city nor a wilderness save changes under the settings.
        assertFalse(((CityEarthGenerator) open(plain)).streetCities());
        assertFalse(open(plain).shoreV2());
        assertEquals("v1", loadProps(plain).getProperty("earth.shore"));

        System.clearProperty(CITY_STYLE);
        clearPinProperties();
        CityEarthGenerator city = assertInstanceOf(CityEarthGenerator.class, open(streets));
        assertTrue(city.streetCities() && city.horizonCities() && city.detailedCities() && city.shoreV2());
        EarthGenerator switched = open(streets);
        switched.enableShoreV1();
        assertFalse(switched.shoreV2(), "choosing v1 leaves v2, as it does for relief");
        assertTrue(switched.farFingerprint().contains("shore=v1"));
        var tokens = java.util.List.of(city.farFingerprint().split(","));
        for (String token : new String[]{"cityStyle=streets-v4", "shore=v2.7", "cityHeights=city-heights-3dep-v1",
                "roadRules=v1", "countries=EPC3", "homes=v2", "roofs=v1", "fronts=v1", "interiors=v1", "kinds=v1", "looks=v1", "turbines=v1", "skyline=wsf3d-v02-1", "streets=v2", "infill=v1", "far=v1"})
            assertEquals(1, java.util.Collections.frequency(tokens, token), token);
        assertEquals(open(plain).farFingerprint().replace("cityStyle=horizon-v3", "cityStyle=streets-v4")
                .replace("shore=v1", "shore=v2.7").replace("skyline=v1", "homes=v2,roofs=v1,fronts=v1,interiors=v1,kinds=v1,looks=v1,turbines=v1,skyline=wsf3d-v02-1") + ",streets=v2,infill=v1,far=v1", city.farFingerprint());
        assertEquals(open(plain).credits() + ". Distant building heights: " + BuildingHeightSource.ATTRIBUTION + " (heights modified)", city.credits());
        assertArrayEquals(saved, Files.readAllBytes(streets.resolve("generator.properties")));

        for (String invalid : new String[]{"", " ", "v4", "STREETS-V4", "waterfront-v2", "false", "streets-v5"}) {
            System.setProperty(CITY_STYLE, invalid);
            Path world = tempDir.resolve("bad-style-" + invalid.strip());
            assertThrows(IllegalStateException.class, () -> CubicSettings.pinEarth(world, EarthSettings.defaults(), "", true), invalid);
            assertFalse(Files.exists(world.resolve("generator.properties")), "invalid choices must not be saved");
        }
        System.clearProperty(CITY_STYLE);
        for (String[] bad : new String[][]{{"earth.shore", "v3"}, {"earth.shore", "true"}, {"earth.shore", "false"},
                {"earth.cityStyle", "streets-v5"}, {"earth.cityStyle", "true"}}) {
            Path world = tempDir.resolve("bad-saved-" + bad[0] + "-" + bad[1]);
            writeEarthProperties(world, Map.of("earth.cities", "openfreemap-v1", bad[0], bad[1]));
            byte[] kept = Files.readAllBytes(world.resolve("generator.properties"));
            assertThrows(IllegalStateException.class, () -> open(world), bad[0] + "=" + bad[1]);
            assertArrayEquals(kept, Files.readAllBytes(world.resolve("generator.properties")));
        }
    }

    @Test
    void onlyNewCityWorldsKeepStructuresClearAndKeepTheirChoice() throws Exception {
        String flag = "earthplatform.earth.structures", before = System.clearProperty(flag);
        try {
            Path wild = tempDir.resolve("wild-structures"), city = tempDir.resolve("city-structures"), off = tempDir.resolve("any-structures");
            CubicSettings.pinEarth(wild, EarthSettings.defaults(), "", false);
            assertNull(loadProps(wild).getProperty("earth.structures"));
            CubicSettings.pinEarth(city, EarthSettings.defaults(), "", true);
            assertEquals("clear-v1", loadProps(city).getProperty("earth.structures"));
            System.setProperty(flag, "false");
            CubicSettings.pinEarth(off, EarthSettings.defaults(), "", true);
            assertNull(loadProps(off).getProperty("earth.structures"));
            // The save decides, not today's setting. A city world from before this has no pin and stays as it is.
            assertTrue(((CityEarthGenerator) open(city)).keepsStructuresClear());
            System.setProperty(flag, "clear-v1");
            byte[] saved = Files.readAllBytes(off.resolve("generator.properties"));
            assertFalse(((CityEarthGenerator) open(off)).keepsStructuresClear());
            assertArrayEquals(saved, Files.readAllBytes(off.resolve("generator.properties")));
            // No level of the far view draws Minecraft's structures, so what is stored of it is good for both.
            assertEquals(open(city).farFingerprint(), open(off).farFingerprint());
            // A pin without cities means nothing, and neither does one in a world of an older city style.
            Path stray = tempDir.resolve("stray-structures"), old = tempDir.resolve("old-structures");
            writeEarthProperties(stray, Map.of("earth.structures", "clear-v1"));
            assertEquals(EarthGenerator.class, open(stray).getClass());
            writeEarthProperties(old, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", "waterfront-v2", "earth.structures", "clear-v1"));
            assertFalse(((CityEarthGenerator) open(old)).keepsStructuresClear());
            System.setProperty(flag, "clear-v2");
            Path bad = tempDir.resolve("bad-structures");
            assertThrows(IllegalStateException.class, () -> CubicSettings.pinEarth(bad, EarthSettings.defaults(), "", true));
            assertFalse(Files.exists(bad.resolve("generator.properties")));
            writeEarthProperties(bad, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", "horizon-v3", "earth.structures", "clear-v2"));
            assertThrows(IllegalStateException.class, () -> open(bad));
        } finally {
            if (before == null) System.clearProperty(flag);
            else System.setProperty(flag, before);
        }
    }

    @Test
    void onlyNewCityWorldsGetLandmarksAndKeepTheirChoice() throws Exception {
        String flag = "earthplatform.earth.landmarks", before = System.clearProperty(flag);
        try {
            Path wild = tempDir.resolve("wild-landmarks"), city = tempDir.resolve("city-landmarks"), off = tempDir.resolve("no-landmarks");
            CubicSettings.pinEarth(wild, EarthSettings.defaults(), "", false);
            assertNull(loadProps(wild).getProperty("earth.landmarks"));
            CubicSettings.pinEarth(city, EarthSettings.defaults(), "", true);
            assertEquals("v1", loadProps(city).getProperty("earth.landmarks"));
            System.setProperty(flag, "false");
            CubicSettings.pinEarth(off, EarthSettings.defaults(), "", true);
            assertNull(loadProps(off).getProperty("earth.landmarks"));
            // The save decides, not today's setting. A city world from before landmarks has no pin and stays as it is.
            assertTrue(open(city).farFingerprint().contains(",landmarks=v1.3"));
            System.setProperty(flag, "v1");
            byte[] saved = Files.readAllBytes(off.resolve("generator.properties"));
            assertFalse(open(off).farFingerprint().contains("landmarks"));
            assertArrayEquals(saved, Files.readAllBytes(off.resolve("generator.properties")));
            assertEquals(open(city).farFingerprint(), open(off).farFingerprint().replace(",cityStyle=", ",landmarks=v1.3,cityStyle="));
            // A pin without cities means nothing.
            Path stray = tempDir.resolve("stray-landmarks");
            writeEarthProperties(stray, Map.of("earth.landmarks", "v1"));
            assertEquals(EarthGenerator.class, open(stray).getClass());
            System.setProperty(flag, "v2");
            Path bad = tempDir.resolve("bad-landmarks");
            assertThrows(IllegalStateException.class, () -> CubicSettings.pinEarth(bad, EarthSettings.defaults(), "", true));
            assertFalse(Files.exists(bad.resolve("generator.properties")));
            writeEarthProperties(bad, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", "horizon-v3", "earth.landmarks", "v2"));
            assertThrows(IllegalStateException.class, () -> open(bad));
        } finally {
            if (before == null) System.clearProperty(flag);
            else System.setProperty(flag, before);
        }
    }

    @Test
    void onlyStreetsV4OpensTheBuildingHeightsAndAllItsWorldsShareThem() throws Exception {
        Path cache = tempDir.resolve("cache");
        for (String style : new String[]{"", "waterfront-v2", "horizon-v3", "streets-v4", "streets-v4"}) {
            Path world = Files.createTempDirectory(tempDir, "world");
            writeEarthProperties(world, Map.of("earth.cities", "openfreemap-v1", "earth.cityStyle", style));
            open(world);
            try (var folders = Files.exists(cache) ? Files.list(cache) : java.util.stream.Stream.<Path>empty()) {
                assertEquals(style.equals("streets-v4"), folders.anyMatch(f -> f.getFileName().toString().startsWith(BuildingHeightSource.DATASET_ID)), style);
            }
        }
        var shared = CubicSettings.buildingHeights();
        assertSame(shared, CubicSettings.buildingHeights());
        assertFalse(shared.cells(java.util.List.of(new double[]{40.75, -73.98}), 0, 5000).whole(), "offline with nothing saved");
        assertEquals(0, shared.stats().requests(), "the offline switch holds");
        CubicSettings.resetForTests();
        assertNotSame(shared, CubicSettings.buildingHeights(), "a reset lets go of it");
    }

    @Test
    void unreleasedForestNeedsAnExplicitSettingAndStaysSaved() throws Exception {
        Path plain = tempDir.resolve("plain-forest");
        CubicSettings.pinEarth(plain, EarthSettings.defaults(), "");
        assertPins(loadProps(plain), "v3", "v2", "v1");

        System.setProperty(SYS_KEYS[2], "v2");
        for (boolean pinFirst : new boolean[]{true, false}) {
            System.setProperty(SYS_KEYS[2], "v2");
            Path world = tempDir.resolve("forest-v2-" + pinFirst);
            if (pinFirst) CubicSettings.pinEarth(world, EarthSettings.defaults(), "");
            assertDetail(open(world), "v3", "v2", "v2");
            assertPins(loadProps(world), "v3", "v2", "v2");
            assertDetail(open(plain), "v3", "v2", "v1");
            byte[] saved = Files.readAllBytes(world.resolve("generator.properties"));
            clearPinProperties();
            EarthGenerator reopened = open(world);
            assertDetail(reopened, "v3", "v2", "v2");
            assertArrayEquals(saved, Files.readAllBytes(world.resolve("generator.properties")));
            reopened.enableForestV1();
            assertDetail(reopened, "v3", "v2", "v1");
        }
    }

    @Test
    void newWorldsPinTheIslandsOwnPlantsAndOlderSavesStayWithoutThem() throws Exception {
        String flag = "earthplatform.earth.islandPlants", before = System.clearProperty(flag);
        try {
            Path fresh = tempDir.resolve("islands-new");
            CubicSettings.pinEarth(fresh, EarthSettings.defaults(), "");
            assertEquals("v1", loadProps(fresh).getProperty("earth.islandPlants"));
            assertTrue(open(fresh).islandPlants());
            assertTrue(open(fresh).farFingerprint().contains("islandPlants=v1"), "saved far terrain is its world's own");

            System.setProperty(flag, "false");
            Path off = tempDir.resolve("islands-off");
            CubicSettings.pinEarth(off, EarthSettings.defaults(), "");
            assertNull(loadProps(off).getProperty("earth.islandPlants"));
            assertFalse(open(off).islandPlants());
            assertTrue(open(fresh).islandPlants(), "the save decides, not today's setting");

            System.setProperty(flag, "v2");
            Path bad = tempDir.resolve("islands-bad");
            assertThrows(IllegalStateException.class, () -> CubicSettings.pinEarth(bad, EarthSettings.defaults(), ""));
            assertFalse(Files.exists(bad.resolve("generator.properties")));

            System.clearProperty(flag);
            Path old = tempDir.resolve("islands-old");
            writeEarthProperties(old, Map.of("earth.forest", "v1"));
            byte[] saved = Files.readAllBytes(old.resolve("generator.properties"));
            assertFalse(open(old).islandPlants());
            assertFalse(open(old).farFingerprint().contains("islands"));
            assertArrayEquals(saved, Files.readAllBytes(old.resolve("generator.properties")));
            Path unknown = tempDir.resolve("islands-unknown");
            writeEarthProperties(unknown, Map.of("earth.islandPlants", "v2"));
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> open(unknown));
            assertTrue(refused.getMessage().contains("earth.islandPlants"), refused.getMessage());
        } finally {
            if (before == null) System.clearProperty(flag);
            else System.setProperty(flag, before);
        }
    }

    @Test
    void cityStyleParsingKeepsAbsentLegacyAndRejectsOtherSpellings() {
        assertEquals(CityEarthGenerator.Style.V1, CityEarthGenerator.Style.parse(null));
        assertEquals(CityEarthGenerator.Style.V1, CityEarthGenerator.Style.parse(""));
        assertEquals(CityEarthGenerator.Style.WATERFRONT_V2, CityEarthGenerator.Style.parse("waterfront-v2"));
        assertEquals(CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.parse("horizon-v3"));
        assertEquals(CityEarthGenerator.Style.STREETS_V4, CityEarthGenerator.Style.parse("streets-v4"));
        for (String invalid : new String[]{"v1", "false", "HORIZON-V3", " ", "horizon-v4", "streets-v5", "v4"})
            assertThrows(IllegalArgumentException.class, () -> CityEarthGenerator.Style.parse(invalid));
    }

    @Test
    void bothCreationPathsPinCurrentDefaultsAndReopenWithoutArguments() throws Exception {
        for (boolean pinFirst : new boolean[]{true, false}) {
            Path world = tempDir.resolve("default-" + pinFirst);
            if (pinFirst) CubicSettings.pinEarth(world, EarthSettings.defaults(), "Default");
            assertDetail(open(world), "v3", "v2", "v1");
            assertPins(loadProps(world), "v3", "v2", "v1");
            assertDetail(open(world), "v3", "v2", "v1");
            byte[] saved = Files.readAllBytes(world.resolve("generator.properties"));

            // Neither a later opt-out nor the home picker changes an already saved world.
            setPinProperties("false", "false", "false");
            CubicSettings.pinEarth(world, EarthSettings.at(40, -105), "Changed");
            assertDetail(open(world), "v3", "v2", "v1");
            assertArrayEquals(saved, Files.readAllBytes(world.resolve("generator.properties")));
            clearPinProperties();
        }
    }

    @Test
    void everyOptOutCombinationIsIndependentAndPersists() throws Exception {
        Path baseline = tempDir.resolve("baseline");
        CubicSettings.pinEarth(baseline, EarthSettings.defaults(), "");
        Properties baselineOtherPins = withoutDetailPins(loadProps(baseline));
        for (int mask = 0; mask < 8; mask++) {
            clearPinProperties();
            String[] expected = {"v3", "v2", "v1"};
            for (int i = 0; i < SYS_KEYS.length; i++) {
                if ((mask & (1 << i)) != 0) {
                    System.setProperty(SYS_KEYS[i], "false");
                    expected[i] = "";
                }
            }
            Path world = tempDir.resolve("opt-outs-" + mask);
            if ((mask & 1) == 0) CubicSettings.pinEarth(world, EarthSettings.defaults(), "");
            assertDetail(open(world), expected[0], expected[1], expected[2]);
            Properties saved = loadProps(world);
            assertPins(saved, expected[0], expected[1], expected[2]);
            assertEquals(baselineOtherPins, withoutDetailPins(saved), "other new-world choices must not change");
            clearPinProperties();
            assertDetail(open(world), expected[0], expected[1], expected[2]);
            assertEquals(saved, loadProps(world), "reopening must not add defaults to omitted pins");
        }
    }

    @Test
    void explicitVersionsAndEmptyJvmValuesKeepTheirMeaning() throws Exception {
        setPinProperties("v1", "v1", "v1");
        Path v1 = tempDir.resolve("explicit-v1");
        CubicSettings.pinEarth(v1, EarthSettings.defaults(), "V1");
        setPinProperties("v2", "false", "false");
        Path v2 = tempDir.resolve("explicit-v2");
        CubicSettings.pinEarth(v2, EarthSettings.defaults(), "V2");
        setPinProperties("", "", "");
        Path empty = tempDir.resolve("explicit-empty");
        assertDetail(open(empty), "", "", "");
        assertPins(loadProps(empty), "", "", "");
        clearPinProperties();
        assertDetail(open(v1), "v1", "v1", "v1");
        assertPins(loadProps(v1), "v1", "v1", "v1");
        EarthGenerator openedV2 = open(v2);
        assertDetail(openedV2, "v2", "", "");
        assertPins(loadProps(v2), "v2", "", "");
        assertDetail(open(empty), "", "", "");

        // Switching the generator version still clears its other relief bit and changes the cache stamp.
        openedV2.enableReliefV1();
        assertDetail(openedV2, "v1", "", "");
        openedV2.enableReliefV3();
        assertDetail(openedV2, "v3", "", "");
        openedV2.enableReliefV2();
        assertDetail(openedV2, "v2", "", "");
    }

    @Test
    void historicalSavedWorldsKeepMissingEmptyAndMixedPins() throws Exception {
        int index = 0;
        for (String relief : new String[]{"", "v1", "v2", "v3"}) {
            for (String shore : new String[]{"", "v1"}) {
                for (String forest : new String[]{"", "v1", "v2"}) {
                    Path world = tempDir.resolve("historical-" + index++);
                    // Write a historical generator file directly: current creation defaults must not build this fixture.
                    Map<String, String> detail = new HashMap<>();
                    if (!relief.isEmpty()) detail.put("earth.relief", relief);
                    if (!shore.isEmpty()) detail.put("earth.shore", shore);
                    if (!forest.isEmpty()) detail.put("earth.forest", forest);
                    writeEarthProperties(world, detail);
                    byte[] saved = Files.readAllBytes(world.resolve("generator.properties"));
                    clearPinProperties();
                    assertDetail(open(world), relief, shore, forest);
                    setPinProperties("v99", "v99", "v99");
                    CubicSettings.pinEarth(world, EarthSettings.at(40, -105), "Ignored");
                    assertDetail(open(world), relief, shore, forest);
                    setPinProperties("false", "false", "false");
                    assertDetail(open(world), relief, shore, forest);
                    assertArrayEquals(saved, Files.readAllBytes(world.resolve("generator.properties")));
                }
            }
        }
        Path empty = tempDir.resolve("historical-empty");
        writeEarthProperties(empty, Map.of("earth.relief", "", "earth.shore", "", "earth.forest", ""));
        byte[] saved = Files.readAllBytes(empty.resolve("generator.properties"));
        clearPinProperties();
        assertDetail(open(empty), "", "", "");
        setPinProperties("v2", "v1", "v1");
        assertDetail(open(empty), "", "", "");
        assertArrayEquals(saved, Files.readAllBytes(empty.resolve("generator.properties")));
    }

    @Test
    void savedCubesWithoutAGeneratorFileStillSelectHighlands() throws Exception {
        Path world = tempDir.resolve("pre-generator-file");
        Files.createDirectories(world.resolve("cubes"));
        Files.write(world.resolve("cubes/existing-cube"), new byte[]{1});
        assertInstanceOf(HighlandsGenerator.class, CubicSettings.open(world, 1234L, biomes));
        assertEquals(HighlandsGenerator.ID, loadProps(world).getProperty("generator"));
        assertPins(loadProps(world), "", "", "");
        assertInstanceOf(HighlandsGenerator.class, CubicSettings.open(world, 1234L, biomes));
    }

    @Test
    void unknownJvmValuesFailBeforeEitherCreationPathSavesAWorld() throws Exception {
        for (String key : SYS_KEYS) {
            for (String invalid : new String[]{"v99", "true", " ", "FALSE", "v0", "v3", "v4"}) {
                if (key.endsWith(".relief") && invalid.equals("v3")) continue;
                clearPinProperties();
                System.setProperty(key, invalid);
                for (boolean pinFirst : new boolean[]{true, false}) {
                    Path world = tempDir.resolve("bad-jvm-" + key + "-" + invalid + "-" + pinFirst);
                    assertThrows(IllegalStateException.class, () -> {
                        if (pinFirst) CubicSettings.pinEarth(world, EarthSettings.defaults(), "Bad");
                        else CubicSettings.open(world, 1234L, biomes);
                    }, key + "=" + invalid);
                    assertFalse(Files.exists(world.resolve("generator.properties")), "invalid choices must not be saved");
                }
            }
        }
    }

    @Test
    void unknownSavedPinsRemainStrictIncludingFalse() throws Exception {
        setPinProperties("false", "false", "false");
        for (String key : new String[]{"earth.relief", "earth.shore", "earth.forest"}) {
            for (String invalid : new String[]{"v99", "true", "false", " ", "v0", "v3", "v4"}) {
                if (key.equals("earth.relief") && invalid.equals("v3")) continue;
                Path world = tempDir.resolve("bad-saved-" + key + "-" + invalid);
                writeEarthProperties(world, Map.of(key, invalid));
                byte[] saved = Files.readAllBytes(world.resolve("generator.properties"));
                IllegalStateException failure = assertThrows(IllegalStateException.class, () -> open(world));
                assertTrue(failure.getMessage().contains(key), failure.getMessage());
                assertTrue(failure.getMessage().contains(world.resolve("generator.properties").toString()), failure.getMessage());
                assertArrayEquals(saved, Files.readAllBytes(world.resolve("generator.properties")));
            }
        }
    }

    @Test
    void newWorldsPinTheSeaFloorAndSavedOnesKeepWhatTheyHave() throws Exception {
        String key = "earthplatform.earth.seaFloor", before = System.getProperty(key);
        try {
            System.clearProperty(key);
            Path world = tempDir.resolve("floor-new");
            assertTrue(open(world).seaFloor());
            assertEquals("v1", loadProps(world).getProperty("earth.seaFloor"));
            System.setProperty(key, "false");
            assertTrue(open(world).seaFloor(), "a saved world does not look at the switch");
            Path off = tempDir.resolve("floor-off");
            assertFalse(open(off).seaFloor());
            assertNull(loadProps(off).getProperty("earth.seaFloor"));
            System.clearProperty(key);
            assertFalse(open(off).seaFloor(), "a world made without the pin stays as it was");
            Path bad = tempDir.resolve("floor-bad");
            writeEarthProperties(bad, Map.of("earth.seaFloor", "v9"));
            assertTrue(assertThrows(IllegalStateException.class, () -> open(bad)).getMessage().contains("earth.seaFloor"));
        } finally {
            if (before == null) System.clearProperty(key); else System.setProperty(key, before);
        }
    }

    private static EarthGenerator open(Path world) {
        return assertInstanceOf(EarthGenerator.class, CubicSettings.open(world, 1234L, biomes));
    }

    private static void assertDetail(EarthGenerator earth, String relief, String shore, String forest) {
        assertEquals("v1".equals(relief), earth.reliefV1());
        assertEquals("v2".equals(relief) || "v3".equals(relief), earth.reliefV2(), "v3 keeps v2's rules");
        assertEquals("v3".equals(relief), earth.reliefV3());
        assertEquals(!shore.isEmpty(), earth.shoreV1(), "v2 keeps v1's rules");
        assertEquals("v2".equals(shore), earth.shoreV2());
        assertEquals(!forest.isEmpty(), earth.forestV1(), "v2 keeps v1's rules");
        assertEquals("v2".equals(forest), earth.forestV2());
        String stamp = "";
        if (!relief.isEmpty()) stamp = "relief=" + relief;
        if (!shore.isEmpty()) stamp += (stamp.isEmpty() ? "" : ",") + "shore=" + (shore.equals("v2") ? "v2.7" : shore);
        if (!forest.isEmpty()) stamp += (stamp.isEmpty() ? "" : ",") + "forest=" + forest;
        if (earth.islandPlants()) stamp += (stamp.isEmpty() ? "" : ",") + "islandPlants=v1";
        if (earth.levelLakes()) stamp += (stamp.isEmpty() ? "" : ",") + "hydrology=v4";
        if (earth.seaFloor()) stamp += (stamp.isEmpty() ? "" : ",") + "seaFloor=v1.4";
        if (earth.roadless()) stamp += (stamp.isEmpty() ? "" : ",") + "roads=roadless-v1";
        earth.customTrees(true);
        assertEquals(stamp, earth.farFingerprint());
        earth.customTrees(false);
        assertEquals("vanillaTrees" + (stamp.isEmpty() ? "" : "," + stamp), earth.farFingerprint());
    }

    private static void assertPins(Properties properties, String relief, String shore, String forest) {
        assertEquals(relief.isEmpty() ? null : relief, properties.getProperty("earth.relief"));
        assertEquals(shore.isEmpty() ? null : shore, properties.getProperty("earth.shore"));
        assertEquals(forest.isEmpty() ? null : forest, properties.getProperty("earth.forest"));
    }

    private static Properties withoutDetailPins(Properties properties) {
        Properties other = new Properties();
        other.putAll(properties);
        other.remove("earth.relief");
        other.remove("earth.shore");
        other.remove("earth.forest");
        return other;
    }

    private static void setPinProperties(String relief, String shore, String forest) {
        System.setProperty(SYS_KEYS[0], relief);
        System.setProperty(SYS_KEYS[1], shore);
        System.setProperty(SYS_KEYS[2], forest);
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
