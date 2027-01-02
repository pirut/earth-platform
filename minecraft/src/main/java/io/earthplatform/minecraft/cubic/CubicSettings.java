package io.earthplatform.minecraft.cubic;

import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.BuildingHeightSource;
import io.earthplatform.geography.globe.DiskCache;
import io.earthplatform.geography.globe.CanopySource;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.CopernicusFill;
import io.earthplatform.geography.globe.CopernicusSource;
import io.earthplatform.geography.globe.ImagerySource;
import io.earthplatform.geography.globe.ElevationLayer;
import io.earthplatform.geography.globe.GsiElevation;
import io.earthplatform.geography.globe.HrdemElevation;
import io.earthplatform.geography.globe.GaLidarElevation;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.IgnElevation;
import io.earthplatform.geography.globe.IslandsDemElevation;
import io.earthplatform.geography.globe.MapterhornElevation;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RemaElevation;
import io.earthplatform.geography.globe.RoadMap;
import io.earthplatform.geography.globe.RoadlessGround;
import io.earthplatform.geography.globe.RemaSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.UsgsElevation;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.EstonianRivers;
import io.earthplatform.geography.globe.Dgm5Elevation;
import io.earthplatform.geography.globe.SwissAlti3dElevation;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.minecraft.cubic.earth.CityEarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthMaps;
import io.earthplatform.minecraft.cubic.earth.ForestTypes;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.HighlandsGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.TerrainSlabs;
import io.earthplatform.minecraft.platform.Loader;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;

/**
 * Which generator a cubic world was made with, pinned in its folder the first time it loads so
 * saved cubes never meet a different generator. New worlds get the Earth; cubic worlds that
 * already saved cubes before this file existed keep the Highlands test world.
 */
public final class CubicSettings {
    private static final String FILE = "generator.properties";
    /** Elevation sources by a world's {@code earth.elevation} pin, so worlds made with different sources never share tiles. */
    private static final Map<String, TerrariumTileSource> tiles = new HashMap<>();
    private static CopernicusSource copernicus;
    private static RemaElevation rema;
    private static HrdemElevation hrdem, detailedHrdem;
    private static SwissAlti3dElevation swiss;
    private static IgnElevation ign;
    private static GaLidarElevation ga;
    private static IslandsDemElevation islands;
    private static MapterhornElevation mapterhorn;
    private static GsiElevation gsi;
    /** 3DEP by each way of reading it a world may pin. */
    private static final UsgsElevation[] usgs = new UsgsElevation[UsgsElevation.Reading.values().length];
    private static WorldCoverSource cover;
    private static CanopySource canopy;
    private static FieldShapes fields;
    /** The {@code earth.plants} pin of worlds whose cacti, bamboo and cherries grow by ecoregion realm and climate. */
    public static final String PLANT_REALMS = "realms-v1";
    private static final String DGM5_SUFFIX = "+" + Dgm5Elevation.ID;
    private static final Map<String, BareEarth> ground = new HashMap<>();
    private static ClimateSource climate;
    /** The second asks again for files the server refused, to tell shadows from lakes by in worlds with hydrology v4. Rivers are traced from the first in every world. */
    private static SurfaceWaterSource surfaceWater, surfaceWaterAskingAgain;
    private static final Map<String, Drainage> drainages = new HashMap<>();
    private static RiverMap rivers, riversV2;
    private static final Map<String, RiverMap> riversAndStreamsByKey = new HashMap<>();
    private static ImagerySource imagery;
    private static BuildingHeightMap buildingHeights;
    /** Test-only override for {@link #cacheFolder()} so headless unit tests can exercise {@link #open}. */
    static volatile Path cacheFolderOverride;

    private CubicSettings() {}

    public static CubeGenerator open(Path folder, long seed, Registry<Biome> biomes) {
        Path file = folder.resolve(FILE);
        Properties properties = new Properties();
        try {
            if (Files.isRegularFile(file)) {
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { properties.load(reader); }
            } else {
                if (hasSavedCubes(folder.resolve("cubes"))) properties.setProperty("generator", HighlandsGenerator.ID);
                else earth(properties, EarthSettings.defaults(), "");
                store(folder, properties);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read or pin the cubic world's generator in " + file, failure);
        }
        String id = properties.getProperty("generator", "");
        return switch (id) {
            case HighlandsGenerator.ID -> new HighlandsGenerator(seed, biomes);
            case EarthGenerator.ID -> {
                String projectionId = properties.getProperty("earth.projection", MercatorGrid.PROJECTION_ID);
                if (!GlobeProjection.supported(projectionId))
                    throw new IllegalStateException("Unsupported Earth projection '" + projectionId + "' in " + file);
                EarthSettings settings = new EarthSettings(number(properties, "earth.latitude"), number(properties, "earth.longitude"),
                        number(properties, "earth.metresPerBlock"), projectionId);
                // Worlds made before land cover keep generating as they did.
                String coverId = properties.getProperty("earth.cover", "");
                if (!coverId.isEmpty() && !WorldCoverSource.DATASET_ID.equals(coverId))
                    throw new IllegalStateException("Unsupported land cover '" + coverId + "' in " + file);
                // Climate came with land cover (worlds made in between read the same dataset).
                String climateId = properties.getProperty("earth.climate", "");
                if (!climateId.isEmpty() && !ClimateSource.DATASET_ID.equals(climateId))
                    throw new IllegalStateException("Unsupported climate '" + climateId + "' in " + file);
                // Worlds made before imagery keep their ground as it was.
                String imageryId = properties.getProperty("earth.imagery", "");
                if (!imageryId.isEmpty() && !ImagerySource.DATASET_ID.equals(imageryId))
                    throw new IllegalStateException("Unsupported imagery '" + imageryId + "' in " + file);
                // Worlds made before narrow rivers keep their land as it was; older river worlds keep v1 window-local joins.
                String riversId = properties.getProperty("earth.rivers", "");
                boolean globalRiverJoin = globalRiverJoin(riversId, file);
                // Worlds made before hydrology v2 keep legacy cliff-shadow, drowned-reservoir, shore and river-bank rules.
                String hydrologyId = properties.getProperty("earth.hydrology", "");
                boolean hydrologyV2 = hydrologyV2(hydrologyId, file);
                // Worlds made before streams from the elevation keep only the rivers seen from space.
                String streamsId = properties.getProperty("earth.streams", "");
                if (!streamsId.isEmpty() && !Drainage.ID.equals(streamsId))
                    throw new IllegalStateException("Unsupported streams '" + streamsId + "' in " + file);
                // Worlds made before bare-earth ground keep their towns' roofs as ground.
                String groundId = properties.getProperty("earth.ground", "");
                if (!groundId.isEmpty() && !BareEarth.ID.equals(groundId))
                    throw new IllegalStateException("Unsupported ground '" + groundId + "' in " + file);
                // Worlds made before elevation layers read the composite alone.
                String elevationId = properties.getProperty("earth.elevation", TerrariumTileSource.DATASET_ID);
                // Worlds made before vanilla's caves keep the caves they had, so new cubes meet saved ones.
                String cavesId = properties.getProperty("earth.caves", "");
                if (!cavesId.isEmpty() && !SurfaceGenerator.VANILLA_CAVES.equals(cavesId))
                    throw new IllegalStateException("Unsupported caves '" + cavesId + "' in " + file);
                String cities = properties.getProperty("earth.cities", "");
                if (!cities.isEmpty() && !CitySource.ID.equals(cities))
                    throw new IllegalStateException("Unsupported city data '" + cities + "' in " + file);
                // Worlds made before, and those with cities, keep the ground their roads were built on.
                String roadsId = properties.getProperty("earth.roads", "");
                if (!roadsId.isEmpty() && !RoadlessGround.ID.equals(roadsId))
                    throw new IllegalStateException("Unsupported roads '" + roadsId + "' in " + file);
                String cityStyle = properties.getProperty("earth.cityStyle", "");
                CityEarthGenerator.Style style;
                try { style = CityEarthGenerator.Style.parse(cityStyle); }
                catch (IllegalArgumentException failure) {
                    throw new IllegalStateException("Unsupported city style '" + cityStyle + "' in " + file, failure);
                }
                // City worlds made before landmarks keep what the map alone gives them.
                String landmarks = landmarksVersion(properties.getProperty("earth.landmarks", ""), file);
                // City worlds made before this keep the villages and temples they have among real buildings.
                String structures = structuresVersion(properties.getProperty("earth.structures", ""), file);
                TerrariumTileSource elevation = tiles(elevationId);
                // Older worlds read land cover through the source itself, which waits for a failing server as ever.
                WorldCoverSource land = coverId.isEmpty() ? null : EarthGenerator.HYDROLOGY_V4.equals(hydrologyId) ? cover().patient() : cover();
                ClimateSource weather = land == null ? null : climate();
                ImagerySource colour = land == null || imageryId.isEmpty() ? null : imagery();
                RiverMap channels = land == null || riversId.isEmpty() ? null
                        : streamsId.isEmpty() ? rivers(globalRiverJoin) : riversAndStreams(globalRiverJoin, elevationId);
                BareEarth ground = land == null || groundId.isEmpty() ? null : bareEarth(elevationId);
                EarthGenerator earth = cities.isEmpty()
                        ? new EarthGenerator(seed, biomes, settings, elevation, land, weather, colour, channels, ground,
                                roadsId.isEmpty() ? null : new RoadMap(folder, !Boolean.getBoolean("earthplatform.earth.offline")))
                        : new CityEarthGenerator(seed, biomes, settings, elevation, land, weather, colour, channels, ground,
                                folder, !Boolean.getBoolean("earthplatform.earth.offline"), style,
                                style.atLeast(CityEarthGenerator.Style.STREETS_V4) ? buildingHeights() : null, !landmarks.isEmpty());
                if (!structures.isEmpty() && earth instanceof CityEarthGenerator city) city.enableClearStructures();
                if (cavesId.isEmpty()) earth.legacyCaves();
                String faces = properties.getProperty("earth.alpineFaces", "");
                if (!faces.isEmpty()) {
                    if (!EarthGenerator.ALPINE_FACES.equals(faces)) throw new IllegalStateException("Unsupported alpine faces '" + faces + "' in " + file);
                    earth.enableAlpineFaces();
                }
                if (EarthGenerator.HYDROLOGY_V4.equals(hydrologyId)) earth.enableHydrologyV4(channels == null ? null : surfaceWater(true));
                else if (EarthGenerator.HYDROLOGY_V3.equals(hydrologyId)) earth.enableHydrologyV3();
                else if (hydrologyV2) earth.enableHydrologyV2();
                String surveysId = properties.getProperty("earth.riverSurveys", "");
                if (!surveysId.isEmpty() && !EstonianRivers.ID.equals(surveysId))
                    throw new IllegalStateException("Unsupported river surveys '" + surveysId + "' in " + file);
                if (!surveysId.isEmpty()) earth.enableSurveyedRivers();
                String slabsId = properties.getProperty("earth.terrainSlabs", "");
                if (!slabsId.isEmpty()) {
                    if (!TerrainSlabs.ID.equals(slabsId)) throw new IllegalStateException("Unsupported terrain slabs '" + slabsId + "' in " + file);
                    earth.enableTerrainSlabs();
                }
                // Worlds made before build 70 keep the boxes of latitude and longitude that placed their giant trees, red
                // deserts, lava fields, cacti, bamboo and cherries, so new ground matches what they have saved.
                String canopyId = properties.getProperty("earth.canopy", "");
                if (!canopyId.isEmpty() && !CanopySource.DATASET_ID.equals(canopyId))
                    throw new IllegalStateException("Unsupported canopy heights '" + canopyId + "' in " + file);
                String mapsId = properties.getProperty("earth.maps", "");
                if (!mapsId.isEmpty() && !EarthMaps.ID.equals(mapsId))
                    throw new IllegalStateException("Unsupported rock and soil maps '" + mapsId + "' in " + file);
                String plantsId = properties.getProperty("earth.plants", "");
                if (!plantsId.isEmpty() && !PLANT_REALMS.equals(plantsId))
                    throw new IllegalStateException("Unsupported plant ranges '" + plantsId + "' in " + file);
                earth.data(coverId.isEmpty() || canopyId.isEmpty() ? null : canopy(), !mapsId.isEmpty(), !plantsId.isEmpty());
                // Worlds made before the forest type map keep forests chosen by climate alone.
                String forestsId = properties.getProperty("earth.forests", "");
                if (!forestsId.isEmpty() && !ForestTypes.ID.equals(forestsId))
                    throw new IllegalStateException("Unsupported forest types '" + forestsId + "' in " + file);
                if (!forestsId.isEmpty()) earth.enableForestTypes();
                // Worlds keep coarse dirt unless they were made with it off.
                if (!coarseDirt(properties)) earth.disableCoarseDirt();
                // Worlds made before build 89 keep their farmland's brown fallow patches (#342).
                // Worlds made with real fields (#343) keep their farmland green and draw each field on it.
                String farmland = farmlandVersion(properties.getProperty("earth.farmland", ""), file);
                if (!farmland.isEmpty()) earth.enableGreenFarmland();
                // Fields come with Cities & Roads: the pin says which data they are drawn from, the cities whether they are.
                if (FARMLAND_FIELDS.equals(farmland) && !cities.isEmpty() && land != null)
                    earth.enableFields(fields(), !Boolean.getBoolean("earthplatform.earth.offline"));
                // Worlds made before build 91 keep rainforest wherever Köppen has it (#369).
                if (TROPICS_SEASONAL.equals(properties.getProperty("earth.tropics"))) earth.enableSeasonalTropics();
                // Worlds made before the green tree line keep snow under their last trees.
                if (TREE_LINE_GREEN.equals(properties.getProperty("earth.treeLine"))) earth.enableGreenTreeLine();
                // Worlds made before keep pumpkins in all of their grass.
                if (PUMPKINS_FIELDS.equals(properties.getProperty("earth.pumpkins"))) earth.enableFieldPumpkins();
                // Worlds keep vanilla's cave lava depth unless they were made with another (#345).
                earth.caveLavaDepth(caveLavaDepth(properties));
                // Saved detail pins are authoritative; absent pins preserve Build 98 behavior.
                String relief = reliefVersion(properties.getProperty("earth.relief", ""), file);
                if (EarthGenerator.RELIEF_V1.equals(relief)) earth.enableReliefV1();
                else if (EarthGenerator.RELIEF_V2.equals(relief)) earth.enableReliefV2();
                else if (EarthGenerator.RELIEF_V3.equals(relief)) earth.enableReliefV3();
                String shore = shoreVersion(properties.getProperty("earth.shore", ""), file);
                if (EarthGenerator.SHORE_V1.equals(shore)) earth.enableShoreV1();
                else if (EarthGenerator.SHORE_V2.equals(shore)) earth.enableShoreV2();
                // Worlds made without the pin keep the sea floor each far level reads for itself.
                if (!seaFloorVersion(properties.getProperty("earth.seaFloor", ""), file).isEmpty()) earth.enableSeaFloor();
                // Worlds made before the islands' own plants keep the mainland's there.
                String islandPlants = properties.getProperty("earth.islandPlants", "");
                if (!islandPlants.isEmpty() && !EarthGenerator.ISLAND_PLANTS_V1.equals(islandPlants))
                    throw new IllegalStateException("Unsupported earth.islandPlants '" + islandPlants + "' in " + file);
                if (!islandPlants.isEmpty()) earth.enableIslandPlants();
                String forest = forestVersion(properties.getProperty("earth.forest", ""), file);
                if (EarthGenerator.FOREST_V1.equals(forest)) earth.enableForestV1();
                else if (EarthGenerator.FOREST_V2.equals(forest)) earth.enableForestV2();
                yield earth;
            }
            default -> throw new IllegalStateException("Unknown cubic generator '" + id + "' in " + file);
        };
    }

    /**
     * Pins a new Earth world's home before its cubic level first loads, naming the place for
     * players; does nothing when the world already has a generator.
     */
    public static void pinEarth(Path folder, EarthSettings earth, String name) {
        pinEarth(folder, earth, name, false);
    }

    public static void pinEarth(Path folder, EarthSettings earth, String name, boolean cities) {
        if (Files.isRegularFile(folder.resolve(FILE))) return;
        Properties properties = new Properties();
        earth(properties, earth, name);
        if (cities) {
            properties.remove("earth.roads");
            properties.setProperty("earth.cities", CitySource.ID);
            properties.setProperty("earth.cityStyle", cityStyleSetting().pin());
            String landmarks = landmarksSetting();
            if (!landmarks.isEmpty()) properties.setProperty("earth.landmarks", landmarks);
            String structures = structuresSetting();
            if (!structures.isEmpty()) properties.setProperty("earth.structures", structures);
        }
        try { store(folder, properties); }
        catch (IOException failure) { throw new UncheckedIOException("Could not pin the Earth's home in " + folder, failure); }
    }

    /** The name a world's home was given when it was made, or empty. */
    public static String homeName(Path folder) {
        Path file = folder.resolve(FILE);
        if (!Files.isRegularFile(file)) return "";
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { properties.load(reader); }
        catch (IOException failure) { return ""; }
        return properties.getProperty("earth.homeName", "");
    }

    private static void earth(Properties properties, EarthSettings earth, String name) {
        properties.setProperty("generator", EarthGenerator.ID);
        properties.setProperty("earth.latitude", Double.toString(earth.latitude()));
        properties.setProperty("earth.longitude", Double.toString(earth.longitude()));
        properties.setProperty("earth.metresPerBlock", Double.toString(earth.metresPerBlock()));
        properties.setProperty("earth.projection", earth.projection());
        properties.setProperty("earth.elevation", elevation());
        properties.setProperty("earth.alpineFaces", EarthGenerator.ALPINE_FACES);
        properties.setProperty("earth.cover", WorldCoverSource.DATASET_ID);
        properties.setProperty("earth.climate", ClimateSource.DATASET_ID);
        properties.setProperty("earth.rivers", riversPin());
        properties.setProperty("earth.hydrology", hydrologyPin());
        properties.setProperty("earth.streams", Drainage.ID);
        properties.setProperty("earth.riverSurveys", EstonianRivers.ID);
        properties.setProperty("earth.ground", BareEarth.ID);
        properties.setProperty("earth.caves", SurfaceGenerator.VANILLA_CAVES);
        if (TerrainSlabs.enabledForNewWorld()) properties.setProperty("earth.terrainSlabs", TerrainSlabs.ID);
        if (!"false".equals(System.getProperty("earthplatform.earth.canopy"))) properties.setProperty("earth.canopy", CanopySource.DATASET_ID);
        if (!"false".equals(System.getProperty("earthplatform.earth.maps"))) properties.setProperty("earth.maps", EarthMaps.ID);
        if (!"false".equals(System.getProperty("earthplatform.earth.realms"))) properties.setProperty("earth.plants", PLANT_REALMS);
        if (!"false".equals(System.getProperty("earthplatform.earth.forests"))) properties.setProperty("earth.forests", ForestTypes.ID);
        // Not in worlds with cities, whose roads need it: see pinEarth.
        if (!"false".equals(System.getProperty("earthplatform.earth.roadless"))) properties.setProperty("earth.roads", RoadlessGround.ID);
        // Pinned only when off, so a world made without the setting, or with it on, has no such line and keeps coarse dirt.
        pinCoarseDirt(properties, coarseDirtOn());
        pinCaveLavaDepth(properties, caveLavaDepthSetting());
        properties.setProperty("earth.farmland", FARMLAND_FIELDS);
        properties.setProperty("earth.tropics", TROPICS_SEASONAL);
        properties.setProperty("earth.treeLine", TREE_LINE_GREEN);
        properties.setProperty("earth.pumpkins", PUMPKINS_FIELDS);
        // New worlds pin current detail versions; existing worlds keep their saved choices.
        pinRelief(properties, reliefSetting());
        pinShore(properties, shoreSetting());
        pinForest(properties, forestSetting());
        String seaFloor = seaFloorSetting();
        if (!seaFloor.isEmpty()) properties.setProperty("earth.seaFloor", seaFloor);
        String islandPlants = islandPlantsSetting();
        if (!islandPlants.isEmpty()) properties.setProperty("earth.islandPlants", islandPlants);
        if (imageryEnabled()) properties.setProperty("earth.imagery", ImagerySource.DATASET_ID);
        if (!name.isEmpty()) properties.setProperty("earth.homeName", name);
    }

    /** The farmland pin of worlds made from build 89 until real fields: all green, with no fallow patches of coarse dirt (#342). */
    static final String FARMLAND_GREEN = "green";
    /**
     * Green farmland with the real fields drawn on it (#343), and the data they are drawn from. New worlds pin it; its
     * fields are drawn only with Cities & Roads on.
     */
    static final String FARMLAND_FIELDS = EarthGenerator.FARMLAND_FIELDS;

    static String farmlandVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (FARMLAND_GREEN.equals(value) || FARMLAND_FIELDS.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.farmland '" + value + "'");
    }

    /** The tropics pin of worlds made since build 91: rainforest climates on little rain or in dry ecoregions are seasonal (#369). */
    static final String TROPICS_SEASONAL = "seasonal";

    /** The tree line pin of new worlds: the last trees under it stand on the ground of the forest below, not in a band of snow. */
    static final String TREE_LINE_GREEN = "green";

    /** The pumpkin pin of new worlds: they grow wild only where the land cover map has farmland, and not in all grass on Earth. */
    static final String PUMPKINS_FIELDS = "fields";

    /** Whether new worlds get coarse dirt: they do unless {@code -Dearthplatform.earth.coarseDirt=false} (or its setting) says not. */
    private static boolean coarseDirtOn() { return !"false".equals(System.getProperty("earthplatform.earth.coarseDirt")); }

    /** Writes the coarse dirt pin: only when it is off, so a world made with it on has no such line and keeps coarse dirt. */
    static void pinCoarseDirt(Properties properties, boolean on) { if (!on) properties.setProperty("earth.coarseDirt", "false"); }

    /** Whether a world's pinned settings keep coarse dirt: they do unless {@code earth.coarseDirt} is {@code false}. */
    static boolean coarseDirt(Properties properties) { return !"false".equals(properties.getProperty("earth.coarseDirt")); }

    /**
     * Blocks under sea level at which new worlds' caves start to fill with lava: vanilla's depth unless
     * {@code -Dearthplatform.earth.caveLavaDepth} (or the {@code caveLavaDepth} setting) says another.
     */
    static int caveLavaDepthSetting() {
        String value = System.getProperty("earthplatform.earth.caveLavaDepth");
        if (value == null || value.isBlank()) return SurfaceGenerator.DEFAULT_LAVA_DEPTH;
        try { return SurfaceGenerator.lavaDepth(Integer.parseInt(value.trim())); }
        catch (NumberFormatException invalid) { return SurfaceGenerator.DEFAULT_LAVA_DEPTH; }
    }

    /** Writes the cave lava pin: only when it is not vanilla's depth, so a world made with the default has no such line. */
    static void pinCaveLavaDepth(Properties properties, int depth) {
        if (depth != SurfaceGenerator.DEFAULT_LAVA_DEPTH) properties.setProperty("earth.caveLavaDepth", Integer.toString(SurfaceGenerator.lavaDepth(depth)));
    }

    /** A world's pinned cave lava depth: vanilla's unless {@code earth.caveLavaDepth} names another; a bad value keeps vanilla's. */
    static int caveLavaDepth(Properties properties) {
        String value = properties.getProperty("earth.caveLavaDepth");
        if (value == null) return SurfaceGenerator.DEFAULT_LAVA_DEPTH;
        try { return SurfaceGenerator.lavaDepth(Integer.parseInt(value.trim())); }
        catch (NumberFormatException invalid) { return SurfaceGenerator.DEFAULT_LAVA_DEPTH; }
    }

    /** New worlds use relief v3 unless explicitly set to v1, v2 or off. Saved pins never use this default. */
    static String reliefSetting() { return reliefVersion(newWorldDetailSetting("earthplatform.earth.relief", EarthGenerator.RELIEF_V3)); }
    /** New worlds use shore v2 unless explicitly set to v1 or off. Saved pins never use this default. */
    static String shoreSetting() { return shoreVersion(newWorldDetailSetting("earthplatform.earth.shore", EarthGenerator.SHORE_V2)); }
    /** New worlds have the one sea floor unless it is turned off. */
    static String seaFloorSetting() { return seaFloorVersion(newWorldDetailSetting("earthplatform.earth.seaFloor", EarthGenerator.SEA_FLOOR_V1), "-Dearthplatform.earth.seaFloor"); }
    private static String seaFloorVersion(String value, Object in) {
        if (value.isEmpty() || EarthGenerator.SEA_FLOOR_V1.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.seaFloor '" + value + "' in " + in);
    }
    /** New city worlds use horizon-v3 unless explicitly set to the experimental streets-v4. Older styles are for saves that have them. */
    static CityEarthGenerator.Style cityStyleSetting() {
        String value = System.getProperty("earthplatform.earth.cityStyle");
        if (value == null || CityEarthGenerator.Style.HORIZON_V3.pin().equals(value)) return CityEarthGenerator.Style.HORIZON_V3;
        if (CityEarthGenerator.Style.STREETS_V4.pin().equals(value)) return CityEarthGenerator.Style.STREETS_V4;
        throw new IllegalStateException("Unsupported earth.cityStyle '" + value + "' in -Dearthplatform.earth.cityStyle");
    }
    /** New city worlds have landmarks unless they are turned off. A world without cities has none, and no pin. */
    static String landmarksSetting() { return landmarksVersion(newWorldDetailSetting("earthplatform.earth.landmarks", CityEarthGenerator.LANDMARKS_V1)); }
    /** New city worlds keep Minecraft's villages and temples clear of real places unless that is turned off. */
    static String structuresSetting() { return structuresVersion(newWorldDetailSetting("earthplatform.earth.structures", CityEarthGenerator.STRUCTURES_CLEAR)); }
    /** New worlds use forest v1 unless explicitly set to the unreleased v2, or off. */
    static String forestSetting() { return forestVersion(newWorldDetailSetting("earthplatform.earth.forest", EarthGenerator.FOREST_V1)); }

    /** New worlds give small oceanic islands their own plants unless that is turned off. */
    static String islandPlantsSetting() {
        String value = newWorldDetailSetting("earthplatform.earth.islandPlants", EarthGenerator.ISLAND_PLANTS_V1);
        if (value.isEmpty() || EarthGenerator.ISLAND_PLANTS_V1.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.islandPlants '" + value + "' in -Dearthplatform.earth.islandPlants");
    }

    /** Only absent JVM properties choose defaults; explicit empty values retain their historical off behavior. */
    private static String newWorldDetailSetting(String systemProperty, String defaultVersion) {
        String value = System.getProperty(systemProperty);
        if (value == null) return defaultVersion;
        return "false".equals(value) ? "" : value;
    }

    static void pinRelief(Properties properties, String value) {
        String version = reliefVersion(value);
        if (!version.isEmpty()) properties.setProperty("earth.relief", version);
    }
    static void pinShore(Properties properties, String value) {
        String version = shoreVersion(value);
        if (!version.isEmpty()) properties.setProperty("earth.shore", version);
    }
    static void pinForest(Properties properties, String value) {
        String version = forestVersion(value);
        if (!version.isEmpty()) properties.setProperty("earth.forest", version);
    }

    static String reliefVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (EarthGenerator.RELIEF_V1.equals(value) || EarthGenerator.RELIEF_V2.equals(value) || EarthGenerator.RELIEF_V3.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.relief '" + value + "'");
    }

    static String shoreVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (EarthGenerator.SHORE_V1.equals(value) || EarthGenerator.SHORE_V2.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.shore '" + value + "'");
    }

    static String forestVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (EarthGenerator.FOREST_V1.equals(value) || EarthGenerator.FOREST_V2.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.forest '" + value + "'");
    }

    static String landmarksVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (CityEarthGenerator.LANDMARKS_V1.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.landmarks '" + value + "'");
    }

    static String structuresVersion(String value) {
        if (value == null || value.isEmpty()) return "";
        if (CityEarthGenerator.STRUCTURES_CLEAR.equals(value)) return value;
        throw new IllegalStateException("Unsupported earth.structures '" + value + "'");
    }

    static boolean isReliefV1(String value) { return EarthGenerator.RELIEF_V1.equals(reliefVersion(value)); }
    static boolean isShoreV1(String value) { return EarthGenerator.SHORE_V1.equals(shoreVersion(value)); }
    static boolean isForestV1(String value) { return EarthGenerator.FOREST_V1.equals(forestVersion(value)); }

    private static String farmlandVersion(String value, Path file) {
        try { return farmlandVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.farmland '" + value + "' in " + file, failure); }
    }
    private static String reliefVersion(String value, Path file) {
        try { return reliefVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.relief '" + value + "' in " + file, failure); }
    }
    private static String shoreVersion(String value, Path file) {
        try { return shoreVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.shore '" + value + "' in " + file, failure); }
    }
    private static String forestVersion(String value, Path file) {
        try { return forestVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.forest '" + value + "' in " + file, failure); }
    }

    private static String landmarksVersion(String value, Path file) {
        try { return landmarksVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.landmarks '" + value + "' in " + file, failure); }
    }

    private static String structuresVersion(String value, Path file) {
        try { return structuresVersion(value); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported earth.structures '" + value + "' in " + file, failure); }
    }

    private static void store(Path folder, Properties properties) throws IOException {
        Files.createDirectories(folder);
        Path temp = folder.resolve(FILE + ".tmp");
        try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            properties.store(writer, "Cubic world generator, fixed when the world was made");
        }
        DiskCache.moveReplacing(temp, folder.resolve(FILE));
    }

    private static double number(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) throw new IllegalStateException("Missing " + key + " in the cubic world's " + FILE);
        return Double.parseDouble(value.trim());
    }

    private static boolean hasSavedCubes(Path cubes) throws IOException {
        if (!Files.isDirectory(cubes)) return false;
        try (Stream<Path> files = Files.list(cubes)) { return files.findAny().isPresent(); }
    }

    /** Land cover overview the Copernicus fill finds snow and ice at: pixels about 75 m across, near its check's 120 m. */
    private static final int ICE_OVERVIEW = 3;

    /**
     * The elevation pin for new worlds: the Terrarium composite, then the layers laid over it, joined
     * by '+'. The Copernicus fill, the national lidar surveys Mapterhorn merges, Canada from HRDEM, the United States from 3DEP, Antarctica from REMA,
     * France from IGN, Japan from GSI, Switzerland from swisstopo, Australia from Geoscience Australia and Iceland from ÍslandsDEM are on unless the game runs with
     * {@code -Dearthplatform.earth.copernicus=false}, {@code -Dearthplatform.earth.mapterhorn=false}, {@code -Dearthplatform.earth.hrdem=false},
     * {@code -Dearthplatform.earth.3dep=false}, {@code -Dearthplatform.earth.rema=false},
     * {@code -Dearthplatform.earth.ign=false}, {@code -Dearthplatform.earth.gsi=false},
     * {@code -Dearthplatform.earth.swiss=false}, {@code -Dearthplatform.earth.ga=false} or {@code -Dearthplatform.earth.islands=false}. Each national
     * source covers only its own country, so their order matters only at a border: 3DEP follows HRDEM,
     * and the United States keeps 3DEP. Mapterhorn comes straight after the fill, so that along a border the
     * neighbour's own source stays on top.
     */
    public static String elevation() {
        String pin = baselineElevation();
        if (!"false".equals(System.getProperty("earthplatform.earth.mapterhorn"))) {
            String below = TerrariumTileSource.V2_ID;
            if (pin.startsWith(below + "+" + CopernicusFill.LAKE_ID)) below += "+" + CopernicusFill.LAKE_ID;
            pin = below + "+" + MapterhornElevation.DATASET_ID + pin.substring(below.length());
        }
        return pin + "+" + Dgm5Elevation.ID;
    }

    /**
     * Frozen pre-DGM5 baseline elevation pin used by {@link #bareEarth(String)} for legacy worlds
     * saved before DGM5, so existing worlds never silently shift ground heights when new worlds upgrade.
     */
    static String legacyBaseline() {
        String pin = TerrariumTileSource.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.copernicus"))) pin += "+" + CopernicusFill.ICE_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.hrdem"))) pin += "+" + HrdemElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.3dep"))) pin += "+" + UsgsElevation.GRADED_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.rema"))) pin += "+" + RemaElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.ign"))) pin += "+" + IgnElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.gsi"))) pin += "+" + GsiElevation.DATASET_ID;
        return pin;
    }

    /** The sources before {@link #elevation()} took up Mapterhorn, which {@link #riversAndStreams(boolean)} reads: a source of new worlds alone does not go here. */
    private static String baselineElevation() {
        String pin = TerrariumTileSource.V2_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.copernicus"))) pin += "+" + CopernicusFill.LAKE_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.hrdem"))) pin += "+" + HrdemElevation.DETAILED_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.3dep"))) pin += "+" + UsgsElevation.DETAILED_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.rema"))) pin += "+" + RemaElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.ign"))) pin += "+" + IgnElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.gsi"))) pin += "+" + GsiElevation.DATASET_ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.swiss"))) pin += "+" + SwissAlti3dElevation.ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.ga"))) pin += "+" + GaLidarElevation.ID;
        if (!"false".equals(System.getProperty("earthplatform.earth.islands"))) pin += "+" + IslandsDemElevation.ID;
        return pin;
    }

    /** Strips the thin Helgoland DGM5 suffix so base elevation tiles are shared across tiles(), bareEarth(), and drainage(). */
    static String baseElevationPin(String pin) {
        return pin.endsWith(DGM5_SUFFIX) ? pin.substring(0, pin.length() - DGM5_SUFFIX.length()) : pin;
    }

    /** Short filesystem-safe directory for versioned binary processed disk caches. */
    private static Path processedCache(String kind, String identity) {
        byte[] utf8 = identity.getBytes(StandardCharsets.UTF_8);
        long h = 0xCBF29CE484222325L ^ utf8.length;
        for (byte b : utf8) {
            h ^= (b & 0xFFL);
            h *= 0x100000001B3L;
        }
        h ^= h >>> 30; h *= 0xBF58476D1CE4E5B9L; h ^= h >>> 27; h *= 0x94D049BB133111EBL; h ^= h >>> 31;
        return cacheFolder().resolve("processed").resolve(kind).resolve(String.format(Locale.ROOT, "%016x", h));
    }

    /** Elevation as new worlds read it. */
    public static synchronized TerrariumTileSource tiles() { return tiles(elevation()); }

    /**
     * Elevation tiles for an {@code earth.elevation} pin, shared by every Earth world in this game made
     * with the same sources, cached on disk under the game folder.
     * {@code -Dearthplatform.earth.offline=true} reads only that cache.
     */
    public static synchronized TerrariumTileSource tiles(String pin) {
        TerrariumTileSource known = tiles.get(pin);
        if (known != null) return known;
        // Apply DGM5 only as a thin Helgoland-bbox overlay wrapper over the shared base source so
        // tiles(), bareEarth(), and drainage() share ONE base TerrariumTileSource & CopernicusFill.
        if (pin.endsWith(DGM5_SUFFIX)) {
            String basePin = pin.substring(0, pin.length() - DGM5_SUFFIX.length());
            TerrariumTileSource base = tiles(basePin);
            known = TerrariumTileSource.overlay(base, new Dgm5Elevation())
                    .withProcessedCache(processedCache("elevation", pin), pin);
            tiles.put(pin, known);
            return known;
        }
        String[] ids = pin.split("\\+");
        boolean v2;
        if (TerrariumTileSource.DATASET_ID.equals(ids[0])) v2 = false;
        else if (TerrariumTileSource.V2_ID.equals(ids[0])) v2 = true;
        else throw new IllegalStateException("Unsupported elevation '" + pin + "'");
        List<ElevationLayer> layers = new ArrayList<>();
        // The Copernicus fill checks the tiles as they were before any layer, so it reads them back
        // from the source made here.
        TerrariumTileSource[] made = new TerrariumTileSource[1];
        for (int i = 1; i < ids.length; i++) {
            if (CopernicusFill.DATASET_ID.equals(ids[i])) layers.add(new CopernicusFill(copernicus(), (zoom, x, y) -> made[0].cleaned(zoom, x, y), 512));
            else if (CopernicusFill.ICE_ID.equals(ids[i])) {
                WorldCoverSource cover = cover();
                layers.add(new CopernicusFill(copernicus(), (zoom, x, y) -> made[0].cleaned(zoom, x, y),
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.SNOW_AND_ICE, 512));
            }
            else if (CopernicusFill.GEOID_ID.equals(ids[i])) {
                WorldCoverSource cover = cover();
                layers.add(new CopernicusFill(copernicus(), (zoom, x, y) -> made[0].cleaned(zoom, x, y),
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.SNOW_AND_ICE,
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.TREE_COVER, true, 512));
            }
            else if (CopernicusFill.LAKE_ID.equals(ids[i])) {
                WorldCoverSource cover = cover();
                layers.add(new CopernicusFill(copernicus(), CopernicusFill.Tiles.of(() -> made[0]),
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.SNOW_AND_ICE,
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.TREE_COVER,
                        (latitude, longitude) -> cover.code(latitude, longitude, ICE_OVERVIEW) == WorldCoverSource.WATER, 512));
            }
            else if (UsgsElevation.Reading.of(ids[i]) != null) layers.add(usgs(UsgsElevation.Reading.of(ids[i])));
            else if (RemaElevation.DATASET_ID.equals(ids[i])) layers.add(rema());
            else if (HrdemElevation.DATASET_ID.equals(ids[i])) layers.add(hrdem());
            else if (HrdemElevation.DETAILED_ID.equals(ids[i])) layers.add(hrdem(true));
            else if (IgnElevation.DATASET_ID.equals(ids[i])) layers.add(ign());
            else if (GsiElevation.DATASET_ID.equals(ids[i])) layers.add(gsi());
            else if (SwissAlti3dElevation.ID.equals(ids[i])) layers.add(swiss());
            else if (GaLidarElevation.ID.equals(ids[i])) layers.add(ga((zoom, x, y) -> made[0].mended(zoom, x, y)));
            else if (IslandsDemElevation.ID.equals(ids[i])) layers.add(islands((zoom, x, y) -> made[0].mended(zoom, x, y)));
            else if (MapterhornElevation.DATASET_ID.equals(ids[i])) layers.add(mapterhorn());
            else if (Dgm5Elevation.ID.equals(ids[i])) layers.add(new Dgm5Elevation());
            else throw new IllegalStateException("Unsupported elevation layer '" + ids[i] + "' in '" + pin + "'");
        }
        // Always share the raw Terrarium PNG cache so terrarium-v2 worlds never re-download the planet.
        Path cache = cacheFolder().resolve(TerrariumTileSource.DATASET_ID.toLowerCase(Locale.ROOT));
        try {
            // Far terrain over a new area reads several hundred tiles at several zooms; with fewer kept than
            // that, a first visit cleaned the same tiles five or six times over. Each is 256 KiB: up to a
            // sixteenth of the heap, from 256 to 1,024 of them. Fetching them is mostly a wait on the round
            // trip, so many go at once.
            known = new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                    tilesKept(), transfers(16, 48), Duration.ofSeconds(20), layers, v2)
                    .withProcessedCache(processedCache("elevation", pin), pin);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not open the elevation tile cache at " + cache, failure);
        }
        made[0] = known;
        tiles.put(pin, known);
        return known;
    }

    /**
     * Copernicus GLO-30, for the fill of places where the elevation tiles are wrong over a wide area:
     * fjords filled in as land, and heights off the sea's datum north of SRTM. Cached on disk beside
     * the elevation tiles; its blocks are up to 4 MiB decoded.
     */
    public static synchronized CopernicusSource copernicus() {
        if (copernicus == null) {
            Path cache = cacheFolder().resolve(CopernicusSource.DATASET_ID);
            try {
                copernicus = new CopernicusSource(CopernicusSource.AWS_COPERNICUS, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        copernicusKept(), transfers(8, 16), Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the Copernicus elevation cache at " + cache, failure);
            }
        }
        return copernicus;
    }

    /** The United States from 3DEP, cached on disk beside the elevation tiles; both ways of reading it share the cache. */
    public static synchronized UsgsElevation usgs(UsgsElevation.Reading reading) {
        int at = reading.ordinal();
        if (usgs[at] == null) {
            Path cache = cacheFolder().resolve(UsgsElevation.DATASET_ID);
            try {
                usgs[at] = new UsgsElevation(UsgsElevation.AWS_3DEP, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        blocksKept(), transfers(6, 24), Duration.ofSeconds(30), reading);
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the 3DEP elevation cache at " + cache, failure);
            }
        }
        return usgs[at];
    }

    /**
     * Transfers at once from Amazon S3's open data buckets (elevation tiles, 3DEP, Copernicus, land cover, HRDEM,
     * REMA), which serve thousands of requests a second. A piece is mostly a wait on the round trip, some 0.1 to
     * 0.25 s on a home line, so the few at a time of before set how long a travel took: on a first visit to Mount
     * Rainier the 100 pieces of 3DEP, six at a time, were close to four of the travel's four and a half seconds
     * on their own. A host that asks for less is still obeyed (see HostBackoff).
     * {@code -Dearthplatform.earth.transfers=few} keeps the few of before, for comparing. The climate and surface
     * water hosts, which are not Amazon's, keep theirs.
     */
    static int transfers(int few, int many) { return "few".equals(System.getProperty("earthplatform.earth.transfers")) ? few : many; }

    /**
     * Decoded 3DEP and REMA blocks kept in memory. A zoom-15 tile needs one to four, but far terrain,
     * the water surveys and the cone search read the same coarse blocks again and again across the
     * far range, and with only 48 kept a block was decoded two or three times over. Blocks are up
     * to 1 MiB: a thirty-second of the heap, from 48 to 256 of them.
     */
    private static long maxHeapMb() { return Runtime.getRuntime().maxMemory() >>> 20; }
    static int tilesKept() { return (int) Math.clamp(Runtime.getRuntime().maxMemory() / 16 / (256 << 10), 256, 1024); }
    static int blocksKept() { return (int) Math.clamp(Runtime.getRuntime().maxMemory() / 32 / (1 << 20), 48, 256); }
    static int coverKept() { return (int) Math.clamp(maxHeapMb() / 32L, 48L, 256L); }
    static int copernicusKept() { return (int) Math.clamp(maxHeapMb() / 128L, 12L, 64L); }
    static int heightSheetsKept() { return (int) Math.clamp(maxHeapMb() / 64L, 48L, 128L); }
    static int drainageKept() { return (int) Math.clamp(maxHeapMb() / 64L, 24L, 128L); }

    /** Antarctica from REMA, cached on disk beside the elevation tiles. */
    public static synchronized RemaElevation rema() {
        if (rema == null) {
            Path cache = cacheFolder().resolve(RemaSource.DATASET_ID);
            try {
                rema = new RemaElevation(new RemaSource(RemaSource.AWS_REMA, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        blocksKept(), transfers(6, 24), Duration.ofSeconds(30)));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the REMA elevation cache at " + cache, failure);
            }
        }
        return rema;
    }

    /** Canada from HRDEM lidar, cached on disk beside the elevation tiles. */
    public static HrdemElevation hrdem() { return hrdem(false); }

    private static synchronized HrdemElevation hrdem(boolean detailed) {
        HrdemElevation known = detailed ? detailedHrdem : hrdem;
        if (known != null) return known;
        Path cache = cacheFolder().resolve(HrdemElevation.DATASET_ID);
        try {
            known = new HrdemElevation(HrdemElevation.AWS_HRDEM, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                    blocksKept(), transfers(6, 24), Duration.ofSeconds(30), detailed);
            if (detailed) detailedHrdem = known;
            else hrdem = known;
            return known;
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not open the HRDEM elevation cache at " + cache, failure);
        }
    }

    private static synchronized SwissAlti3dElevation swiss() {
        if (swiss == null) {
            Path cache = cacheFolder().resolve(SwissAlti3dElevation.ID);
            try {
                swiss = new SwissAlti3dElevation(SwissAlti3dElevation.BASE, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        blocksKept(), transfers(4, 12), Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the swissALTI3D elevation cache at " + cache, failure);
            }
        }
        return swiss;
    }

    /**
     * France from IGN, cached on disk beside the elevation tiles. Its server works each tile out on
     * request, a second or so apiece, so several go at once.
     */
    public static synchronized IgnElevation ign() {
        if (ign == null) {
            Path cache = cacheFolder().resolve(IgnElevation.DATASET_ID);
            try {
                ign = new IgnElevation(IgnElevation.IGN_WMS, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        64, 12, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the IGN elevation cache at " + cache, failure);
            }
        }
        return ign;
    }

    /**
     * Australia from Geoscience Australia, cached on disk beside the elevation tiles. It finds the sea in the tiles as
     * they are before any layer, read through the first world's source, as those are the same for every world that has
     * this layer. Its server takes seconds a block, so a few go at once.
     */
    private static synchronized GaLidarElevation ga(GlobalElevation.Tiles composite) {
        if (ga == null) {
            Path cache = cacheFolder().resolve(GaLidarElevation.ID);
            try {
                ga = new GaLidarElevation(GaLidarElevation.GA_WCS, composite, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        64, 6, Duration.ofSeconds(60));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the Geoscience Australia elevation cache at " + cache, failure);
            }
        }
        return ga;
    }

    /** Iceland from ÍslandsDEM, cached on disk beside the elevation tiles. It finds the sea as {@link #ga} does. */
    private static synchronized IslandsDemElevation islands(GlobalElevation.Tiles composite) {
        if (islands == null) {
            Path cache = cacheFolder().resolve(IslandsDemElevation.ID);
            try {
                islands = new IslandsDemElevation(IslandsDemElevation.SHEETS, IslandsDemElevation.COUNTRY, composite, cache,
                        !Boolean.getBoolean("earthplatform.earth.offline"), blocksKept(), 6, Duration.ofSeconds(60));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the ÍslandsDEM elevation cache at " + cache, failure);
            }
        }
        return islands;
    }

    /** Japan from GSI, cached on disk beside the elevation tiles. Its server is far from most players, so many tiles go at once. */
    public static synchronized GsiElevation gsi() {
        if (gsi == null) {
            Path cache = cacheFolder().resolve(GsiElevation.DATASET_ID);
            try {
                gsi = new GsiElevation(GsiElevation.GSI_TILES, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        64, 16, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the GSI elevation cache at " + cache, failure);
            }
        }
        return gsi;
    }

    /** The national lidar surveys Mapterhorn merges, cached on disk beside the elevation tiles. Land cover tells it a harbour's water. */
    public static synchronized MapterhornElevation mapterhorn() {
        if (mapterhorn == null) {
            Path cache = cacheFolder().resolve(MapterhornElevation.DATASET_ID);
            try {
                mapterhorn = new MapterhornElevation(MapterhornElevation.TILES, cover()::certainCode, cache,
                        !Boolean.getBoolean("earthplatform.earth.offline"), blocksKept(), 16, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the Mapterhorn elevation cache at " + cache, failure);
            }
        }
        return mapterhorn;
    }

    private static Path cacheFolder() {
        Path override = cacheFolderOverride;
        return override != null ? override : Loader.INSTANCE.gameDir().resolve("earthplatform").resolve("cache");
    }

    /** Resets cached data sources after headless unit tests that redirect {@link #cacheFolderOverride}. */
    static synchronized void resetForTests() {
        for (TerrariumTileSource source : tiles.values()) source.close();
        tiles.clear();
        ground.clear();
        if (cover != null) { cover.close(); cover = null; }
        if (climate != null) { climate.close(); climate = null; }
        if (surfaceWater != null) { surfaceWater.close(); surfaceWater = null; }
        if (surfaceWaterAskingAgain != null) { surfaceWaterAskingAgain.close(); surfaceWaterAskingAgain = null; }
        if (canopy != null) { canopy.close(); canopy = null; }
        if (fields != null) { fields.close(); fields = null; }
        if (imagery != null) { imagery.close(); imagery = null; }
        if (buildingHeights != null) { buildingHeights.close(); buildingHeights = null; }
        if (copernicus != null) { copernicus.close(); copernicus = null; }
        if (rema != null) { rema.close(); rema = null; }
        if (hrdem != null) { hrdem.close(); hrdem = null; }
        if (detailedHrdem != null) { detailedHrdem.close(); detailedHrdem = null; }
        if (swiss != null) { swiss.close(); swiss = null; }
        if (ign != null) { ign.close(); ign = null; }
        if (ga != null) { ga.close(); ga = null; }
        if (islands != null) { islands.close(); islands = null; }
        if (mapterhorn != null) { mapterhorn.close(); mapterhorn = null; }
        if (gsi != null) { gsi.close(); gsi = null; }
        for (int i = 0; i < usgs.length; i++) {
            if (usgs[i] != null) { usgs[i].close(); usgs[i] = null; }
        }
        drainages.clear();
        rivers = null;
        riversV2 = null;
        riversAndStreamsByKey.clear();
    }

    /** Old worlds retain the frozen legacy ground source. DGM5 replaces the corrected surface where it has data. */
    private static synchronized BareEarth bareEarth(String pin) {
        String groundPin = bareEarthPin(pin);
        return ground.computeIfAbsent(groundPin, id -> {
            boolean surveyed = id.endsWith(DGM5_SUFFIX);
            String correction = surveyed ? id.substring(0, id.length() - DGM5_SUFFIX.length()) : id;
            String sourceKey = correction + "|" + WorldCoverSource.DATASET_ID;
            return new BareEarth(tiles(correction), cover(), bareEarthCache(cacheFolder(), correction),
                    surveyed ? new Dgm5Elevation() : null, sourceKey);
        });
    }

    /**
     * Resolves which elevation pin {@link #bareEarth(String)} computes bare-earth fields from. Pre-DGM5 legacy
     * pins stay frozen on {@link #legacyBaseline()}; any pin containing {@value Dgm5Elevation#ID},
     * {@value TerrariumTileSource#V2_ID}, {@value CopernicusFill#GEOID_ID} or {@value CopernicusFill#LAKE_ID} passes through directly.
     */
    static String bareEarthPin(String pin) {
        for (String token : pin.split("\\+")) {
            if (Dgm5Elevation.ID.equals(token)
                    || TerrariumTileSource.V2_ID.equals(token)
                    || CopernicusFill.GEOID_ID.equals(token)
                    || CopernicusFill.LAKE_ID.equals(token)) {
                return pin;
            }
        }
        return legacyBaseline();
    }

    /**
     * Resolves the {@link BareEarth} disk cache directory for an elevation pin. Legacy v1 pins keep the
     * existing {@value BareEarth#ID} folder; non-legacy pins (using {@value TerrariumTileSource#V2_ID} or
     * {@value CopernicusFill#GEOID_ID}) use a namespaced subfolder so v1 and v2 caches never cross-contaminate, and
     * {@value CopernicusFill#LAKE_ID} its own beside them.
     */
    static Path bareEarthCache(Path cacheRoot, String elevationPin) {
        Path base = cacheRoot.resolve(BareEarth.ID);
        boolean hasV2 = false, hasGeoid = false;
        for (String token : elevationPin.split("\\+")) {
            if (SwissAlti3dElevation.ID.equals(token) || HrdemElevation.DETAILED_ID.equals(token)
                    || UsgsElevation.DETAILED_ID.equals(token) || CopernicusFill.LAKE_ID.equals(token)
                    || GaLidarElevation.ID.equals(token) || IslandsDemElevation.ID.equals(token)
                    || MapterhornElevation.DATASET_ID.equals(token)) base = base.resolve(token);
            if (TerrariumTileSource.V2_ID.equals(token)) hasV2 = true;
            else if (CopernicusFill.GEOID_ID.equals(token)) hasGeoid = true;
        }
        if (!hasV2 && !hasGeoid) return base;
        if (hasV2 && hasGeoid) return base.resolve("v2");
        return base.resolve(hasV2 ? TerrariumTileSource.V2_ID : CopernicusFill.GEOID_ID);
    }

    /** Canopy heights shared by every Earth world in this game, cached on disk beside the elevation tiles. */
    public static synchronized CanopySource canopy() {
        if (canopy == null) {
            Path cache = cacheFolder().resolve(CanopySource.DATASET_ID);
            try {
                // Each block is 256 KiB and covers 10 km of trees at the detail they are read at.
                canopy = new CanopySource(CanopySource.AWS_CANOPY, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        24, 16, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the canopy height cache at " + cache, failure);
            }
        }
        return canopy;
    }

    /** Field boundaries shared by every Earth world in this game, cached on disk beside the elevation tiles. */
    public static synchronized FieldShapes fields() {
        if (fields == null) fields = new FieldShapes(cacheFolder(), !Boolean.getBoolean("earthplatform.earth.offline"));
        return fields;
    }

    /** Land cover shared by every Earth world in this game, cached on disk beside the elevation tiles. */
    public static synchronized WorldCoverSource cover() {
        if (cover == null) {
            Path cache = cacheFolder().resolve(WorldCoverSource.DATASET_ID);
            try {
                cover = new WorldCoverSource(WorldCoverSource.AWS_WORLDCOVER, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        coverKept(), transfers(8, 24), Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the land cover cache at " + cache, failure);
            }
        }
        return cover;
    }

    /**
     * Building heights for the far skyline of streets-v4 worlds, shared by every one in this game and cached on disk
     * beside the elevation tiles. No other world opens it.
     */
    public static synchronized BuildingHeightMap buildingHeights() {
        if (buildingHeights == null) {
            Path cache = cacheFolder();
            try {
                buildingHeights = new BuildingHeightMap(BuildingHeightSource.wsf3d(cache, !Boolean.getBoolean("earthplatform.earth.offline")), heightSheetsKept());
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the building height cache in " + cache, failure);
            }
        }
        return buildingHeights;
    }

    /** The {@code earth.hydrology} pin for new Earth worlds. */
    static String hydrologyPin() {
        return EarthGenerator.HYDROLOGY_V4;
    }

    /** Whether an {@code earth.hydrology} pin enables v2 terrain-affecting hydrology rules. */
    static boolean isHydrologyV2(String hydrologyId) {
        if (hydrologyId.isEmpty() || "v1".equals(hydrologyId)) return false;
        if (EarthGenerator.HYDROLOGY_V2.equals(hydrologyId) || EarthGenerator.HYDROLOGY_V3.equals(hydrologyId)
                || EarthGenerator.HYDROLOGY_V4.equals(hydrologyId)) return true;
        throw new IllegalStateException("Unsupported hydrology '" + hydrologyId + "'");
    }

    private static boolean hydrologyV2(String hydrologyId, Path file) {
        try { return isHydrologyV2(hydrologyId); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported hydrology '" + hydrologyId + "' in " + file, failure); }
    }

    /** The {@code earth.rivers} pin for new Earth worlds: global-coordinate, order-invariant gap joining. */
    static String riversPin() {
        return RiverMap.V2_ID;
    }

    /** Whether an {@code earth.rivers} pin enables {@link RiverMap#V2_ID} global-coordinate joining. */
    static boolean isGlobalRiverJoin(String riversId) {
        if (riversId.isEmpty() || SurfaceWaterSource.DATASET_ID.equals(riversId)) return false;
        if (RiverMap.V2_ID.equals(riversId)) return true;
        throw new IllegalStateException("Unsupported rivers '" + riversId + "'");
    }

    private static boolean globalRiverJoin(String riversId, Path file) {
        try { return isGlobalRiverJoin(riversId); }
        catch (IllegalStateException failure) { throw new IllegalStateException("Unsupported rivers '" + riversId + "' in " + file, failure); }
    }

    /** Narrow rivers seen from space, for worlds made before streams from the elevation (legacy v1). */
    public static synchronized RiverMap rivers() {
        return rivers(false);
    }

    static synchronized RiverMap rivers(boolean globalJoin) {
        // Each traced square keeps 64 KiB.
        if (globalJoin) {
            if (riversV2 == null) {
                String key = RiverMap.V2_ID + "|no-streams";
                riversV2 = new RiverMap(surfaceWater(false), null, 256, true, processedCache("rivers", key), key);
            }
            return riversV2;
        }
        if (rivers == null) {
            String key = SurfaceWaterSource.DATASET_ID + "|no-streams";
            rivers = new RiverMap(surfaceWater(false), null, 256, false, processedCache("rivers", key), key);
        }
        return rivers;
    }

    /**
     * Narrow rivers seen from space and the streams too narrow for that, which the elevation's
     * valleys carry where the climate is wet enough (legacy v1), shared by every Earth world in this game.
     */
    public static synchronized RiverMap riversAndStreams() {
        return riversAndStreams(false);
    }

    static synchronized RiverMap riversAndStreams(boolean globalJoin) {
        return riversAndStreams(globalJoin, baselineElevation());
    }

    static synchronized RiverMap riversAndStreams(boolean globalJoin, String elevationPin) {
        String basePin = baseElevationPin(elevationPin);
        String key = (globalJoin ? RiverMap.V2_ID : SurfaceWaterSource.DATASET_ID) + "|" + Drainage.ID + "|" + basePin;
        return riversAndStreamsByKey.computeIfAbsent(key, k -> new RiverMap(
                surfaceWater(false), drainage(basePin), 256, globalJoin, processedCache("rivers", k), k));
    }

    private static synchronized Drainage drainage(String elevationPin) {
        String basePin = baseElevationPin(elevationPin);
        return drainages.computeIfAbsent(basePin, id -> {
            // Share ONE base TerrariumTileSource and ONE ClimateSource across tiles(), bareEarth(), and drainage().
            String cacheKey = id + "|" + ClimateSource.DATASET_ID;
            return new Drainage(tiles(id), climate()::precipitation, drainageKept(), processedCache("drainage", cacheKey), cacheKey);
        });
    }

    /** Surface water occurrence, cached on disk beside the elevation tiles. */
    private static synchronized SurfaceWaterSource surfaceWater(boolean asksAgain) {
        SurfaceWaterSource source = asksAgain ? surfaceWaterAskingAgain : surfaceWater;
        if (source == null) {
            Path cache = cacheFolder().resolve(SurfaceWaterSource.DATASET_ID);
            try {
                // Blocks are 64 KiB decoded and cover 7 km.
                source = new SurfaceWaterSource(SurfaceWaterSource.JRC_GSW, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        96, 16, Duration.ofSeconds(30), asksAgain);
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the surface water cache at " + cache, failure);
            }
            if (asksAgain) surfaceWaterAskingAgain = source; else surfaceWater = source;
        }
        return source;
    }

    /** Climate shared by every Earth world in this game, cached on disk beside the elevation tiles. */
    public static synchronized ClimateSource climate() {
        if (climate == null) {
            Path cache = cacheFolder().resolve(ClimateSource.DATASET_ID);
            try {
                // Rows are about 86 KiB; a 48 km square needs about 210 of them. Its elevation comes in
                // about 50 small reads, so more of them run at once.
                climate = new ClimateSource(ClimateSource.CHELSA, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        320, 24, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the climate cache at " + cache, failure);
            }
        }
        return climate;
    }

    /**
     * Whether new Earth worlds are made with satellite imagery: the "satellite imagery" setting
     * (off by default, as EOX's tile service is not cleared for public use), which {@code EarthConfig}
     * passes on as {@code earthplatform.earth.imagery}, or that property given on the command line.
     * A world keeps what it was made with, so its ground never changes partway.
     */
    public static boolean imageryEnabled() {
        return Boolean.getBoolean("earthplatform.earth.imagery");
    }

    /** Satellite imagery shared by every Earth world in this game, cached on disk beside the elevation tiles. */
    public static synchronized ImagerySource imagery() {
        if (imagery == null) {
            Path cache = cacheFolder().resolve(ImagerySource.DATASET_ID);
            try {
                // Tiles are 256 KiB decoded; a 3 km square at full detail needs about 25 of them.
                imagery = new ImagerySource(ImagerySource.EOX_S2_CLOUDLESS_2016, cache, !Boolean.getBoolean("earthplatform.earth.offline"),
                        192, 6, Duration.ofSeconds(30));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the imagery cache at " + cache, failure);
            }
        }
        return imagery;
    }
}
