package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.TerrainNotYetException;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Real fields drawn as fields (#343): one crop a field, near and far, and nothing changed outside them. */
class FieldRulesTest {
    private static final MercatorGrid GRID = new MercatorGrid(1);
    private static Holder<Biome> plains;
    private static net.minecraft.core.Registry<Biome> biomes;

    @BeforeAll static void boot() throws java.io.IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var lookup = VanillaRegistries.createLookup();
        lookup.lookupOrThrow(Registries.BIOME).listElements()
                .forEach(holder -> registry.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        try (var in = FieldRulesTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            Biome lake = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup), json).getOrThrow();
            registry.register(net.minecraft.resources.ResourceKey.create(Registries.BIOME,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")), lake, RegistrationInfo.BUILT_IN);
        }
        biomes = registry;
        plains = registry.getHolderOrThrow(Biomes.PLAINS);
    }

    /** Every point in the one field of this name, so many metres from its edge. */
    private static FieldRules everywhere(String name, long id, double edge) {
        return new FieldRules((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id, name, edge), true, GRID);
    }

    private static final String NORMANDY = "30UYV_0_0-35518";

    /** A number whose field grows this crop in Normandy's mix, with no hedge. */
    private static long id(FieldRules.Crop crop) {
        var random = new java.util.Random(7);
        for (int i = 0; i < 100_000; i++) {
            long made = random.nextLong();
            if (FieldRules.Region.BOCAGE.crop(made) == crop && FieldRules.Region.BOCAGE.bound(made) == FieldRules.Bound.NONE) return made;
        }
        throw new AssertionError("No field number grows " + crop);
    }

    private static Surface plot(FieldRules rules, int voxel) { return crops(rules, 100, 200, 11, 700, 0, voxel); }

    private static Surface crops(FieldRules rules, int x, int z, double temperature, double rain, int slope, int voxel) {
        return rules.reading(() -> rules.cropland(x, z, temperature, rain, slope, false, voxel, false, plains, () -> slope));
    }

    private static FieldRules.Plot decided(FieldRules rules, int x, int z) {
        return rules.decided(x, z, () -> rules.cropland(x, z, 11, 700, 0, false, 1, false, plains, () -> 0)).plot();
    }

    @Test void aFieldsNameSaysRoughlyWhereItIs() {
        double[] caen = FieldRules.square(NORMANDY);
        assertEquals(49.0, caen[0], 0.6);
        assertEquals(0.4, caen[1], 0.8);
        assertEquals(FieldRules.Region.BOCAGE, FieldRules.region(NORMANDY));
        // Ames, Iowa, and Ludhiana, Punjab.
        assertEquals(FieldRules.Region.CORN_BELT, FieldRules.region("15TVG_0_0-1"));
        assertEquals(FieldRules.Region.SOUTH_ASIA, FieldRules.region("43RDQ_0_0-1"));
        // Salina, in central Kansas, grows wheat rather than maize.
        assertEquals(FieldRules.Region.NORTH_AMERICA, FieldRules.Region.at(38.8, -97.6));
        // South of the equator northings count from 10,000 km: Buenos Aires province.
        double[] pampas = FieldRules.square("21HUB_0_0-1");
        assertEquals(-34.5, pampas[0], 1.5);
        assertEquals(-58.5, pampas[1], 1.5);
        assertNull(FieldRules.square("not a tile"));
        assertEquals(FieldRules.Region.ELSEWHERE, FieldRules.region("field 7"));
    }

    @Test void eachCropHasItsGroundUpCloseAndItsColourFarOff() {
        var looks = java.util.Map.of(
                FieldRules.Crop.RIPE, List.of(Blocks.FARMLAND, Blocks.OAK_PLANKS),
                FieldRules.Crop.STUBBLE, List.of(Blocks.DIRT_PATH, Blocks.DIRT_PATH),
                FieldRules.Crop.PLOUGHED, List.of(Blocks.ROOTED_DIRT, Blocks.ROOTED_DIRT),
                FieldRules.Crop.MAIZE, List.of(Blocks.GRASS_BLOCK, Blocks.GREEN_CONCRETE),
                FieldRules.Crop.BEET, List.of(Blocks.FARMLAND, Blocks.LIME_TERRACOTTA),
                FieldRules.Crop.POTATOES, List.of(Blocks.FARMLAND, Blocks.LIME_TERRACOTTA),
                FieldRules.Crop.RAPESEED, List.of(Blocks.GRASS_BLOCK, Blocks.BAMBOO_BLOCK),
                FieldRules.Crop.FLAX, List.of(Blocks.GRASS_BLOCK, Blocks.FLOWERING_AZALEA_LEAVES),
                FieldRules.Crop.GRASS, List.of(Blocks.GRASS_BLOCK, Blocks.GRASS_BLOCK),
                FieldRules.Crop.FALLOW, List.of(Blocks.GRASS_BLOCK, Blocks.GRASS_BLOCK));
        assertEquals(FieldRules.Crop.values().length, looks.size());
        for (FieldRules.Crop crop : FieldRules.Crop.values()) {
            FieldRules rules = everywhere(NORMANDY, id(crop), 40);
            // The ground of most of the field: its lines and patches are the lesser part.
            var tops = new java.util.HashMap<Block, Integer>();
            for (int x = 100; x < 140; x++) for (int z = 200; z < 240; z++) tops.merge(crops(rules, x, z, 11, 700, 0, 1).top().getBlock(), 1, Integer::sum);
            Block ground = java.util.Collections.max(tops.entrySet(), java.util.Map.Entry.comparingByValue()).getKey();
            assertEquals(looks.get(crop).get(0), ground, crop.name());
            // A column between the lines.
            int at = 200;
            while (crops(rules, 100, at, 11, 700, 0, 1).top().getBlock() != ground) at++;
            assertEquals(0, crops(rules, 100, at, 11, 700, 0, 1).trees(), "no crop under trees");
            for (int level = 0; level <= FieldRules.LAST_FIELD_LEVEL; level++) {
                Surface far = rules.far(crops(rules, 100, at, 11, 700, 0, 1 << level), decided(rules, 100, at), level);
                assertEquals(looks.get(crop).get(1), far.top().getBlock(), crop + " at level " + level);
            }
        }
    }

    /** The mix of a region's looks over ten thousand field numbers, as shares in a hundred. */
    private static java.util.Map<FieldRules.Crop, Double> mix(FieldRules.Region region) {
        var mix = new java.util.EnumMap<FieldRules.Crop, Double>(FieldRules.Crop.class);
        var random = new java.util.Random(1);
        for (int i = 0; i < 100_000; i++) mix.merge(region.crop(random.nextLong()), 0.001, Double::sum);
        return mix;
    }

    @Test void eachRegionsFieldsAreMixedAsItsFarmsAre() {
        var normandy = mix(FieldRules.Region.BOCAGE);
        // Cereals in their three states first, then maize, rape, grass and flax; beet is a small share.
        double cereals = normandy.get(FieldRules.Crop.RIPE) + normandy.get(FieldRules.Crop.STUBBLE) + normandy.get(FieldRules.Crop.PLOUGHED);
        assertEquals(46, cereals, 1);
        assertEquals(21, normandy.get(FieldRules.Crop.MAIZE), 1);
        assertEquals(10, normandy.get(FieldRules.Crop.RAPESEED), 1);
        assertEquals(9, normandy.get(FieldRules.Crop.GRASS), 1);
        assertEquals(6, normandy.get(FieldRules.Crop.FLAX), 1);
        assertEquals(2, normandy.get(FieldRules.Crop.BEET), 1);
        var iowa = mix(FieldRules.Region.CORN_BELT);
        assertEquals(52, iowa.get(FieldRules.Crop.MAIZE), 1);
        assertEquals(41, iowa.get(FieldRules.Crop.POTATOES), 1, "soya looks as potatoes do");
        for (FieldRules.Region region : FieldRules.Region.values()) {
            assertEquals(100, mix(region).values().stream().mapToDouble(Double::doubleValue).sum(), 0.01);
        }
    }

    /** Maize and sunflowers stand two blocks high: whole, whether or not the two halves share a cube. */
    /** A maize or rape field's column at a height, planted into the cube holding the ground's height and the one above. */
    private static LevelChunkSection[] stand(FieldRules rules, FieldRules.Plot plot, int height, int leafAt, boolean upperFirst,
                                             boolean lowerRefuses, boolean upperRefuses) {
        LevelChunkSection[] cubes = {section(), section()};
        if (height >= 0) for (int i = 0; i < 256; i++) cubes[0].setBlockState(i & 15, height, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        if (leafAt >= 0) for (int i = 0; i < 256; i++) cubes[leafAt >> 4].setBlockState(i & 15, leafAt & 15, i >> 4, Blocks.OAK_LEAVES.defaultBlockState(), false);
        for (int cy : upperFirst ? new int[] {1, 0} : new int[] {0, 1}) {
            // A cube that sees a structure or rock layer over the column's ground asks for nothing there.
            boolean refuses = cy == 0 ? lowerRefuses : upperRefuses;
            rules.plant(cubes[cy], 0, cy, 0, (x, z) -> height, (i, y) -> refuses ? FieldRules.Plot.NONE : plot);
        }
        return cubes;
    }

    private static BlockState at(LevelChunkSection[] cubes, int y) { return cubes[y >> 4].getBlockState(0, y & 15, 0); }

    @Test void aTallCropIsNeverHalvedAcrossCubes() {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.MAIZE, FieldRules.Crop.RAPESEED}) {
            FieldRules rules = everywhere(NORMANDY, id(crop), 40);
            FieldRules.Plot tall = decided(rules, 100, 200);
            Block low = crop == FieldRules.Crop.MAIZE ? Blocks.FERN : Blocks.DANDELION;
            for (int height : new int[] {-1, 4, 13, 14, 15}) {
                for (int leafAt : new int[] {-1, height + 1, height + 2}) {
                    for (int way = 0; way < 8; way++) {
                        boolean lowerRefuses = (way & 2) != 0, upperRefuses = (way & 4) != 0;
                        LevelChunkSection[] cubes = stand(rules, tall, height, leafAt, (way & 1) != 0, lowerRefuses, upperRefuses);
                        BlockState foot = at(cubes, height + 1), head = at(cubes, height + 2);
                        String what = crop + " over " + height + ", leaves at " + leafAt + ", way " + way;
                        assertEquals(foot.is(tall.plant().getBlock()), head.is(tall.plant().getBlock()), "half a plant: " + what);
                        // Only the cube holding the foot plants; what the other one knows changes nothing.
                        boolean refused = height + 1 >= 16 ? upperRefuses : lowerRefuses;
                        boolean open = !refused && leafAt != height + 1 && (height == 14 || leafAt != height + 2);
                        if (height == 14) assertEquals(open ? low : leafAt == height + 1 ? Blocks.OAK_LEAVES : Blocks.AIR, foot.getBlock(), what);
                        else assertEquals(open, foot.equals(tall.plant()) && head.equals(tall.above()), what);
                    }
                }
            }
        }
    }

    @Test void aFlatTallCropFieldWhoseHalvesWouldSplitIsNotBare() throws Exception {
        for (int metres = 30; metres < 46; metres++) {
            double elevation = metres;
            try (var world = new EarthShorelineTest.SyntheticWorld(biomes, 49.1, -0.25, (dx, dz) -> elevation, (dx, dz) -> 40)) {
                int ground = world.generator.surfaceY(world.homeX, world.homeZ);
                if (Math.floorMod(ground, 16) != 14) continue;
                world.generator.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.MAIZE), NORMANDY, 40), true);
                int cx = world.homeX >> 4, cz = world.homeZ >> 4;
                LevelChunkSection low = world.generator.generate(cx, ground >> 4, cz), high = world.generator.generate(cx, (ground >> 4) + 1, cz);
                int ferns = 0;
                for (int i = 0; i < 256; i++) {
                    if (low.getBlockState(i & 15, 15, i >> 4).is(Blocks.FERN)) ferns++;
                    assertFalse(high.getBlockState(i & 15, 0, i >> 4).is(Blocks.LARGE_FERN), "a floating half");
                }
                assertTrue(ferns > 200, "ferns: " + ferns);
                return;
            }
        }
        throw new AssertionError("no elevation put the ground at local height 14");
    }

    @Test void veryFarGroundIsPatchesOfCropColoursReadFromNoData() {
        AtomicInteger asked = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            asked.incrementAndGet();
            throw new AssertionError("read");
        }, true, GRID);
        var seen = new java.util.HashMap<Block, Integer>();
        int same = 0;
        for (int row = 0; row < 120; row++) for (int column = 0; column < 120; column++) {
            BlockState top = crops(rules, column * 32, row * 32, 11, 700, 0, 32).top();
            seen.merge(top.getBlock(), 1, Integer::sum);
            if (crops(rules, column * 32 + 32, row * 32, 11, 700, 0, 32).top() == top) same++;
            // The same at every level that draws patches, so the grain and colour do not jump.
            assertEquals(top, crops(rules, column * 32, row * 32, 11, 700, 0, 512).top());
        }
        // Fields of many colours, and ploughed ones few: never a brown country from afar.
        assertTrue(seen.size() >= 6, seen.toString());
        for (int count : seen.values()) assertTrue(count < 14400 / 2, seen.toString());
        assertTrue(seen.getOrDefault(Blocks.ROOTED_DIRT, 0) < 14400 / 10, seen.toString());
        // Noise from voxel to voxel would leave about a fifth of neighbours alike.
        assertTrue(same > 14400 * 7 / 10, "patches several voxels wide: " + same);
        assertEquals(0, asked.get());
    }

    @Test void aFailureRememberedStillSaysWhichHostItIs() {
        var trouble = new io.earthplatform.geography.globe.HostBackoff.Trouble("Field shapes", java.net.URI.create("https://fields.test/a"),
                io.earthplatform.geography.globe.HostBackoff.Why.REFUSED, 403, 1);
        AtomicInteger asked = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            asked.incrementAndGet();
            throw new MissingTerrainException("refused", trouble);
        }, true, GRID);
        for (int i = 0; i < 3; i++)
            assertEquals(trouble, org.junit.jupiter.api.Assertions.assertThrows(MissingTerrainException.class, () -> plot(rules, 1)).trouble());
        assertEquals(1, asked.get());
    }

    @Test void outsideFieldsInRiceCountryInTheColdAndOnSlopesTheGroundIsAsItWas() {
        FieldRules none = new FieldRules((south, west, north, east) -> (lat, lon) -> FieldShapes.Hit.NONE, true, GRID);
        assertNull(plot(none, 1));
        FieldRules all = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        assertNotNull(plot(all, 1));
        assertNotNull(decided(all, 100, 200).plant());
        assertNull(crops(all, 100, 200, 25, 2000, 0, 1), "rice country");
        assertNull(crops(all, 100, 200, -5, 500, 0, 1), "snow");
        assertNull(crops(all, 100, 200, 11, 700, FieldRules.STEEPEST + 1, 1), "slope");
        // What grows nothing has nothing planted either.
        assertEquals(FieldRules.Plot.NONE, all.decided(100, 200, () -> all.cropland(100, 200, 25, 2000, 0, false, 1, false, plains, () -> 0) == null
                ? new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 0, 0, false) : null).plot());
    }

    @Test void aFieldHasOneCropFromAnyThreadInAnyOrderAcrossItsSquares() throws Exception {
        FieldRules rules = new FieldRules((south, west, north, east) -> (lat, lon) -> {
            assertTrue(lat >= south && lat <= north && lon >= west && lon <= east, "asked outside its square");
            return new FieldShapes.Hit(id(FieldRules.Crop.POTATOES), NORMANDY, 40);
        }, true, GRID);
        // At two blocks to a voxel, where no lines are drawn: up close a field's tracks differ from the rest of it.
        Surface first = plot(rules, 2);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var answers = java.util.stream.IntStream.range(0, 400)
                    .mapToObj(i -> pool.submit(() -> crops(rules, (i * 7919 % 400 - 200) * 613, (i % 20 - 10) * 9001, 11, 700, 0, 2)))
                    .toList();
            for (var answer : answers) assertEquals(first, answer.get());
        }
    }

    /** A flat world of one land cover whose ground lies at this height in its cube. */
    private static EarthShorelineTest.SyntheticWorld flat(int local, int code) throws java.io.IOException {
        for (int metres = 30; metres < 62; metres++) {
            double elevation = metres;
            var world = new EarthShorelineTest.SyntheticWorld(biomes, 49.1, -0.25, (dx, dz) -> elevation, (dx, dz) -> code);
            if (Math.floorMod(world.generator.surfaceY(world.homeX, world.homeZ), 16) == local) return world;
            world.close();
        }
        throw new AssertionError("no elevation put the ground at local height " + local);
    }

    private static int count(LevelChunkSection cube, Block block) {
        int found = 0;
        for (int i = 0; i < 4096; i++) if (cube.getBlockState(i & 15, i >> 8, i >> 4 & 15).is(block)) found++;
        return found;
    }

    private static LevelChunkSection grassAt(int y) {
        LevelChunkSection cube = section();
        for (int i = 0; i < 256; i++) cube.setBlockState(i & 15, y, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        return cube;
    }

    @Test void anEditedGrassCubeNeverFailsForFieldsThatCannotBeHad() throws Exception {
        // Cropland and grassland: both read fields in hedge country.
        for (int code : new int[] {40, 30}) {
            try (var world = flat(15, code)) {
                var asked = new AtomicInteger();
                world.generator.enableFields((south, west, north, east) -> {
                    asked.incrementAndGet();
                    throw new MissingTerrainException("field host is down");
                }, true);
                int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = world.generator.surfaceY(world.homeX, world.homeZ) >> 4;
                var lacked = new AtomicInteger();
                LevelChunkSection top = grassAt(15);
                world.generator.savedForFar(top, cx, cy, cz, lacked::incrementAndGet);
                assertTrue(lacked.get() > 0, "cover " + code + " says it lacks its fields");
                assertEquals(256, count(top, Blocks.GRASS_BLOCK), "and leaves the grass");
            }
        }
    }

    @Test void plainGrassBelowTheTopOfItsCubeAsksForNothing() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            world.generator.enableFields((south, west, north, east) -> { throw new AssertionError("a field was asked for"); }, true);
            int cx = world.homeX >> 4, cz = world.homeZ >> 4;
            for (int y = 0; y < 15; y++) world.generator.savedForFar(grassAt(y), cx, 2, cz, () -> { throw new AssertionError("lacking"); });
            assertEquals(0, world.terrariumRequests.get(), "no ground was read");
        }
    }

    @Test void anEditedCubeGoesOnWithoutItsElevation() throws Exception {
        try (var world = cropland(49.1, -0.25); var offline = new io.earthplatform.geography.globe.TerrariumTileSource(
                world.terrariumBase, null, false, 128, 8, java.time.Duration.ofSeconds(10), List.of())) {
            var generator = new EarthGenerator(1234L, biomes, EarthSettings.at(49.1, -0.25), offline, world.cover, null, null);
            generator.enableFields(wheat(), true);
            var lacked = new AtomicInteger();
            generator.savedForFar(grassAt(15), world.homeX >> 4, 2, world.homeZ >> 4, lacked::incrementAndGet);
            assertTrue(lacked.get() > 0);
        }
    }

    @Test void generatedFieldsLeaveNoPlantInTheirSavedCubes() throws Exception {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.RIPE, FieldRules.Crop.MAIZE, FieldRules.Crop.RAPESEED, FieldRules.Crop.FLAX}) {
            for (int local : new int[] {13, 14, 15}) {
                try (var world = flat(local, 40)) {
                    world.generator.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(crop), NORMANDY, 40), true);
                    int cx = world.homeX >> 4, cz = world.homeZ >> 4, ground = world.generator.surfaceY(world.homeX, world.homeZ);
                    for (int cy = ground >> 4; cy <= (ground >> 4) + 1; cy++) {
                        LevelChunkSection cube = world.generator.generate(cx, cy, cz);
                        world.generator.savedForFar(cube, cx, cy, cz, () -> { throw new AssertionError("the fields are there"); });
                        for (int i = 0; i < 4096; i++) {
                            BlockState state = cube.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                            assertFalse(state.getBlock() instanceof CropBlock || FieldRules.fieldPlant(state) || state.is(Blocks.FARMLAND),
                                    crop + " at " + local + ": " + state);
                        }
                    }
                }
            }
        }
    }

    @Test void aPlayersSunflowerOverRapeInTheCubeBelowStays() throws Exception {
        try (var world = flat(15, 40)) {
            world.generator.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RAPESEED), NORMANDY, 40), true);
            int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = (world.generator.surfaceY(world.homeX, world.homeZ) >> 4) + 1;
            BlockState lower = Blocks.SUNFLOWER.defaultBlockState();
            BlockState upper = lower.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
            LevelChunkSection cube = grassAt(0);
            for (int i = 0; i < 256; i++) {
                cube.setBlockState(i & 15, 1, i >> 4, lower, false);
                cube.setBlockState(i & 15, 2, i >> 4, upper, false);
            }
            world.generator.savedForFar(cube, cx, cy, cz, () -> {});
            assertEquals(512, count(cube, Blocks.SUNFLOWER), "neither half is taken for the field's");
        }
    }

    @Test void whatOneSurfaceStoodOnGrassSaysNothingOfTheNext() throws Exception {
        try (var world = cropland(49.1, -0.25); var scrub = flat(0, 20)) {
            scrub.generator.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.MAIZE), NORMANDY, 40), true);
            FieldRules rules = scrub.generator.rules();
            int x = scrub.homeX, z = scrub.homeZ;
            // As a neighbouring cropland column's ground may have left it, at the same coordinates.
            crops(rules, x, z, 11, 700, 0, 1);
            assertTrue(rules.standsOnGrass(x, z));
            scrub.generator.surface(x, z, scrub.generator.surfaceY(x, z), -1000, 0, 1, null);
            assertFalse(rules.standsOnGrass(x, z));
            // And a decision made within another's scope leaves it as it found it.
            decided(rules, x, z);
            assertFalse(rules.standsOnGrass(x, z));
        }
    }

    @Test void aCropPlantedAfreshOnAFieldGoesFromItsFarView() {
        FieldRules.Plot wheat = decided(everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40), 100, 200);
        LevelChunkSection carrots = saved(wheat, 4, Blocks.FARMLAND, 5, Blocks.CARROTS);
        assertTrue(carrots.getBlockState(0, 4, 0).is(Blocks.OAK_PLANKS));
        assertTrue(carrots.getBlockState(0, 5, 0).isAir());
        assertTrue(saved(wheat, 4, Blocks.FARMLAND, 5, Blocks.DANDELION).getBlockState(0, 5, 0).is(Blocks.DANDELION));
    }

    /** How often a saved cube of grass at its top asks a host that answers 503 for elevation, over these many columns. */
    private static int asks(int columns) throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            world.generator.enableFields(wheat(), true);
            world.terrariumGate = key -> false;
            LevelChunkSection cube = section();
            for (int i = 0; i < columns; i++) cube.setBlockState(i & 15, 15, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
            var lacked = new AtomicInteger();
            world.generator.savedForFar(cube, world.homeX >> 4, 2, world.homeZ >> 4, lacked::incrementAndGet);
            assertEquals(1, lacked.get());
            return world.terrariumRequests.get();
        }
    }

    @Test void aSavedCubeWaitsForMissingElevationOnceNotOnceAColumn() throws Exception {
        int one = asks(1);
        assertTrue(one > 0);
        // The retries of one attempt vary by a request or so; one attempt a column would be hundreds of times as many.
        int all = asks(256);
        assertTrue(all < 2 * one, "one column asks " + one + " times, 256 ask " + all);
    }

    @Test void aSavedCubeAsksOnceForACityPlanThatFails() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            var plans = new AtomicInteger();
            var city = new EarthGenerator(1234L, biomes, EarthSettings.at(49.1, -0.25), world.tiles, world.cover, null, null) {
                @Override protected boolean fieldsOpen(int x, int z) {
                    plans.incrementAndGet();
                    throw new MissingTerrainException("Awaiting city plan");
                }
            };
            city.enableFields(wheat(), true);
            int ground = city.surfaceY(world.homeX, world.homeZ);
            LevelChunkSection cube = section();
            for (int i = 0; i < 256; i++) cube.setBlockState(i & 15, ground & 15, i >> 4, Blocks.FARMLAND.defaultBlockState(), false);
            var lacked = new AtomicInteger();
            city.savedForFar(cube, world.homeX >> 4, ground >> 4, world.homeZ >> 4, lacked::incrementAndGet);
            assertEquals(1, plans.get());
            assertEquals(1, lacked.get());
        }
    }

    @Test void aCropOnAFieldsFarmlandGoesWhateverTheFieldGrows() {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.MAIZE, FieldRules.Crop.RAPESEED}) {
            FieldRules.Plot tall = decided(everywhere(NORMANDY, id(crop), 40), 100, 200);
            assertTrue(saved(tall, 4, Blocks.FARMLAND, 5, Blocks.CARROTS).getBlockState(0, 5, 0).isAir(), crop.name());
        }
        FieldRules.Plot wheat = decided(everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40), 100, 200);
        assertTrue(saved(wheat, -1, Blocks.AIR, 0, Blocks.CARROTS).getBlockState(0, 0, 0).isAir(), "farmland in the cube below");
    }

    @Test void plantsStandFullGrownOnTheirOwnGroundOnly() {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.RIPE, FieldRules.Crop.BEET, FieldRules.Crop.POTATOES}) {
            LevelChunkSection section = section();
            for (int i = 0; i < 256; i++) section.setBlockState(i & 15, 4, i >> 4,
                    (i < 128 ? Blocks.FARMLAND : Blocks.GRAVEL).defaultBlockState(), false);
            FieldRules.Plot planted = decided(everywhere(NORMANDY, id(crop), 40), 100, 200);
            everywhere(NORMANDY, id(crop), 40).plant(section, 0, 0, 0, (x, z) -> 4, (i, y) -> (i & 15) != 3 ? planted : FieldRules.Plot.NONE);
            for (int i = 0; i < 256; i++) {
                BlockState above = section.getBlockState(i & 15, 5, i >> 4);
                if (i < 128 && (i & 15) != 3) {
                    CropBlock block = (CropBlock) above.getBlock();
                    assertTrue(block.isMaxAge(above), crop.name());
                    assertFalse(above.isRandomlyTicking(), "a grown crop never ticks");
                } else assertTrue(above.isAir(), crop + " on gravel or in a closed column");
            }
        }
    }

    @Test void aHedgeRunsAlongTheEdgeAndReachesIntoTheCubeAbove() {
        // High bits of nought are inside every region's share of hedged fields.
        long hedged = 0;
        while (FieldRules.Region.BOCAGE.crop(hedged) != FieldRules.Crop.RIPE) hedged++;
        assertEquals(FieldRules.Bound.HEDGE, FieldRules.Region.BOCAGE.bound(hedged));
        FieldRules rules = everywhere(NORMANDY, hedged, 0.3);
        assertEquals(Blocks.GRASS_BLOCK, plot(rules, 1).top().getBlock());
        assertTrue(plot(rules, 2).top().is(Blocks.OAK_LEAVES), "far off the hedge is its leaves");
        LevelChunkSection low = section(), high = section();
        for (int i = 0; i < 256; i++) low.setBlockState(i & 15, 14, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        FieldRules.Plots plots = (i, y) -> decided(rules, i & 15, i >> 4);
        rules.plant(low, 0, 0, 0, (x, z) -> 14, plots);
        rules.plant(high, 0, 1, 0, (x, z) -> 14, plots);
        for (int i = 0; i < 256; i++) {
            assertTrue(low.getBlockState(i & 15, 15, i >> 4).is(Blocks.OAK_LEAVES));
            // The lower half cannot be seen from the cube above, so no upper half floats there.
            assertTrue(high.getBlockState(i & 15, 0, i >> 4).isAir());
        }
        LevelChunkSection whole = section();
        for (int i = 0; i < 256; i++) whole.setBlockState(i & 15, 4, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
        rules.plant(whole, 0, 0, 0, (x, z) -> 4, plots);
        int upper = 0;
        for (int i = 0; i < 256; i++) if (whole.getBlockState(i & 15, 6, i >> 4).is(Blocks.OAK_LEAVES)) upper++;
        assertTrue(upper > 20 && upper < 200, "a hedge two high in places: " + upper);
    }

    @Test void noFarmlandIsLeftUnderALowCrown() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        FieldRules.Plot wheat = decided(rules, 100, 200);
        LevelChunkSection section = section();
        for (int i = 0; i < 256; i++) section.setBlockState(i & 15, 4, i >> 4, Blocks.FARMLAND.defaultBlockState(), false);
        section.setBlockState(3, 5, 3, Blocks.OAK_LEAVES.defaultBlockState(), false);
        rules.plant(section, 0, 0, 0, (x, z) -> 4, (i, y) -> wheat);
        assertTrue(section.getBlockState(3, 4, 3).is(Blocks.GRASS_BLOCK));
        assertTrue(section.getBlockState(3, 5, 3).is(Blocks.OAK_LEAVES));
        assertTrue(section.getBlockState(4, 4, 3).is(Blocks.FARMLAND));
        assertTrue(section.getBlockState(4, 5, 3).is(Blocks.WHEAT));
    }

    @Test void pastureInHedgeCountryGetsItsHedgeAndKeepsItsGrass() {
        Surface meadow = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 2, 0, 0, 340, 360, false);
        // Inside the field nothing changes; at its edge the grass is mown and a hedge stands.
        assertEquals(meadow, pasture(everywhere(NORMANDY, 0, 40), meadow, 100, 200));
        // Deep inside a field nothing would change, so the hillside is not asked for.
        FieldRules deep = everywhere(NORMANDY, 0, 40);
        var home = new io.earthplatform.geography.GeoPoint(49.1, -0.25);
        assertEquals(meadow, deep.reading(() -> deep.pasture(meadow, (int) GRID.blockX(home), (int) GRID.blockZ(home), 11, 700, 1, false,
                () -> { throw new AssertionError("asked"); })));
        FieldRules edge = everywhere(NORMANDY, 0, 0.3);
        Surface strip = pasture(edge, meadow, 100, 200);
        assertEquals(meadow.top(), strip.top());
        assertEquals(0, strip.trees() + strip.grass() + strip.flowers());
        var normandy = new io.earthplatform.geography.GeoPoint(49.1, -0.25);
        FieldRules.Plot plot = edge.decided((int) GRID.blockX(normandy), (int) GRID.blockZ(normandy),
                () -> edge.pasture(meadow, (int) GRID.blockX(normandy), (int) GRID.blockZ(normandy), 11, 700, 1, false, () -> 0)).plot();
        assertTrue(plot.plant().is(Blocks.OAK_LEAVES));
        // Outside hedge country nothing is read for grassland.
        var iowa = new io.earthplatform.geography.GeoPoint(42.1, -93.8);
        FieldRules elsewhere = new FieldRules((south, west, north, east) -> { throw new AssertionError("read"); }, true, GRID);
        assertEquals(meadow, pasture(elsewhere, meadow, (int) GRID.blockX(iowa), (int) GRID.blockZ(iowa)));
    }

    /** A column higher than its neighbours, or level ground. */
    private static java.util.function.IntBinaryOperator ground(int x, int z, boolean lower) {
        return (a, b) -> lower && a == x && b == z ? 1 : 0;
    }

    /** A field's column as near ground draws it, above a lower neighbour with nothing on it or on level ground. */
    private static FieldRules.Decided stepped(FieldRules rules, int x, int z, boolean lower) {
        return rules.decided(x, z, () -> rules.edged(rules.cropland(x, z, 11, 700, 0, false, 1, false, plains, () -> 0), x, z, ground(x, z, lower)));
    }

    private static Surface top(FieldRules rules, int x, int z, boolean lower, int voxel) {
        return rules.reading(() -> {
            Surface made = rules.cropland(x, z, 11, 700, 0, false, voxel, false, plains, () -> 0);
            return voxel == 1 ? rules.edged(made, x, z, ground(x, z, lower)) : made;
        });
    }

    /**
     * A field in every other column of a checkerboard, so that no column of it has anything tall beside it: each one
     * that stands above a neighbour must change.
     */
    private static FieldRules checkered(long id) {
        return new FieldRules((south, west, north, east) -> (latitude, longitude) -> {
            GeoPoint point = new GeoPoint(latitude, longitude);
            long across = (long) Math.floor(GRID.blockX(point)) + (long) Math.floor(GRID.blockZ(point));
            return (across & 1) == 0 ? new FieldShapes.Hit(id, NORMANDY, 40) : FieldShapes.Hit.NONE;
        }, true, GRID);
    }

    /** What a field's column becomes where it must change. */
    private static Block matching(FieldRules.Crop crop, Block level) {
        if (level == Blocks.DIRT_PATH) return Blocks.OAK_PLANKS;
        if (level == Blocks.FARMLAND) return crop == FieldRules.Crop.RIPE ? Blocks.STRIPPED_OAK_WOOD : Blocks.MOSS_BLOCK;
        return level == Blocks.GRASS_BLOCK ? Blocks.MOSS_BLOCK : level;
    }

    @Test void aStepInAFieldShowsNoDirtSide() {
        for (FieldRules.Crop crop : FieldRules.Crop.values()) {
            FieldRules rules = checkered(id(crop));
            for (int x = 100; x < 140; x++) for (int z = 200; z < 240; z++) {
                if ((x + z & 1) != 0) continue;
                Block level = top(rules, x, z, false, 1).top().getBlock();
                // Asked for its plot or only made, as for a tree's ground: the same block.
                Block made = top(rules, x, z, true, 1).top().getBlock();
                assertEquals(matching(crop, level), made, crop + " at " + x + " " + z);
                assertEquals(made, stepped(rules, x, z, true).plot().soil() == null ? made : stepped(rules, x, z, true).plot().soil(), crop + " decided at " + x + " " + z);
            }
        }
        // Wheat stands on farmland only, so its step is a row of straw; a root crop keeps a tuft of green.
        FieldRules wheat = checkered(id(FieldRules.Crop.RIPE));
        assertNull(stepped(wheat, 100, 200, true).plot().plant());
        FieldRules.Plot beet = stepped(checkered(id(FieldRules.Crop.BEET)), 102, 200, true).plot();
        assertTrue(beet.plant() == null || beet.plant().is(Blocks.SHORT_GRASS));
        // Level ground keeps what it had, and so does ground in no field.
        assertEquals(plot(wheat, 1).top(), top(wheat, 100, 200, false, 1).top());
        Surface meadow = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 2, 0, 0, 340, 360, false);
        assertEquals(meadow, wheat.reading(() -> wheat.edged(meadow, 100, 200, (a, b) -> { throw new AssertionError("asked"); })));
    }

    @Test void aSteepMeadowIsLeftAsItIs() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.GRASS), 40);
        var normandy = new GeoPoint(49.1, -0.25);
        int x = (int) GRID.blockX(normandy), z = (int) GRID.blockZ(normandy);
        Surface meadow = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 2, 0, 0, 340, 360, false);
        assertEquals(meadow, rules.reading(() -> rules.edged(rules.pasture(meadow, x, z, 11, 700, 1, false, () -> 100), x, z, ground(x, z, true))));
        // The same step on a gentle meadow is dressed.
        assertEquals(Blocks.MOSS_BLOCK, rules.reading(() -> rules.edged(rules.pasture(meadow, x, z, 11, 700, 1, false, () -> 0), x, z,
                ground(x, z, true))).top().getBlock());
    }

    @Test void theRingInAStubbleFieldIsWhole() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.STUBBLE), 3.5 * GRID.groundMetresPerBlock(120.5, 220.5));
        for (int x = 100; x < 140; x++) for (int z = 200; z < 240; z++) {
            assertEquals(Blocks.STRIPPED_OAK_WOOD, top(rules, x, z, false, 1).top().getBlock(), "ring at " + x + " " + z);
        }
    }

    @Test void ploughedGroundHasNoCoarseDirt() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.PLOUGHED), 40);
        for (int x = 0; x < 128; x++) for (int z = 0; z < 128; z++) {
            assertNotEquals(Blocks.COARSE_DIRT, top(rules, x, z, false, 1).top().getBlock());
            assertNotEquals(Blocks.COARSE_DIRT, top(rules, x, z, false, 2).top().getBlock());
        }
    }

    @Test void aSavedStepShowsItsFieldsBlockFromFarOff() {
        for (FieldRules.Crop crop : new FieldRules.Crop[] {FieldRules.Crop.RIPE, FieldRules.Crop.BEET, FieldRules.Crop.STUBBLE,
                FieldRules.Crop.MAIZE, FieldRules.Crop.RAPESEED, FieldRules.Crop.FLAX}) {
            FieldRules rules = checkered(id(crop));
            int at = 200;
            while (stepped(rules, 100, at, false).plot().soil() == null || top(rules, 100, at, false, 1).top().is(Blocks.STRIPPED_OAK_WOOD)) at += 2;
            FieldRules.Plot plot = stepped(rules, 100, at, true).plot();
            LevelChunkSection cube = section();
            cube.setBlockState(3, 4, 3, plot.soil().defaultBlockState(), false);
            if (plot.plant() != null) cube.setBlockState(3, 5, 3, plot.plant(), false);
            if (plot.above() != null) cube.setBlockState(3, 6, 3, plot.above(), false);
            assertTrue(FieldRules.mayShow(cube, 3 * 16 + 3), crop + " " + plot);
            assertTrue(FieldRules.saved(cube, 3 * 16 + 3, 4, () -> plot, () -> { throw new AssertionError("had its plot"); }), crop + " " + plot);
            assertEquals(plot.farTop(), cube.getBlockState(3, 4, 3), crop.name());
            assertTrue(cube.getBlockState(3, 5, 3).isAir(), crop.name());
            assertTrue(cube.getBlockState(3, 6, 3).isAir(), crop.name());
        }
    }

    @Test void aStepKeepsItsGroundWhereATallCropStandsBelow() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        int kept = 0, dressed = 0;
        for (int x = 100; x < 140; x++) for (int z = 200; z < 240; z++) {
            int atX = x, atZ = z;
            Block level = top(rules, x, z, false, 1).top().getBlock();
            if (level != Blocks.FARMLAND) continue;
            boolean trackBeside = false;
            for (int[] side : new int[][] {{-1, 0}, {1, 0}, {0, -1}, {0, 1}}) {
                trackBeside |= top(rules, x + side[0], z + side[1], false, 1).top().is(Blocks.DIRT_PATH);
            }
            FieldRules.Decided made = rules.decided(x, z, () -> rules.edged(
                    rules.cropland(atX, atZ, 11, 700, 0, false, 1, false, plains, () -> 0), atX, atZ, ground(atX, atZ, true)));
            if (trackBeside) {
                dressed++;
                assertEquals(Blocks.STRIPPED_OAK_WOOD, made.plot().soil(), "beside a track at " + x + " " + z);
            } else {
                kept++;
                assertEquals(Blocks.FARMLAND, made.plot().soil(), "wheat below at " + x + " " + z);
                assertTrue(made.plot().plant().is(Blocks.WHEAT));
            }
        }
        assertTrue(kept > 1000 && dressed > 0, kept + " kept, " + dressed + " dressed");
    }

    @Test void aDressedStepShowsItsFieldsOwnBlockFromFarOff() {
        for (FieldRules.Crop crop : FieldRules.Crop.values()) {
            FieldRules rules = everywhere(NORMANDY, id(crop), 40);
            for (int x = 100; x < 120; x++) for (int z = 200; z < 220; z++) {
                FieldRules.Plot level = stepped(rules, x, z, false).plot(), step = stepped(rules, x, z, true).plot();
                if (level.farTop() != null) assertEquals(level.farTop(), step.farTop(), crop + " at " + x + " " + z);
            }
        }
    }

    @Test void linesRunAlongTheFieldsLongSide() {
        for (boolean eastWest : new boolean[] {true, false}) {
            for (long id : new long[] {id(FieldRules.Crop.RIPE), id(FieldRules.Crop.PLOUGHED), id(FieldRules.Crop.GRASS)}) {
                FieldRules rules = new FieldRules((south, west, north, east) -> (latitude, longitude) ->
                        new FieldShapes.Hit(id, NORMANDY, 40, eastWest), true, GRID);
                boolean varies = false;
                // Ploughed ground also has broad patches in the furrows' colour, so the furrows are told by their period.
                boolean ploughed = FieldRules.Region.BOCAGE.crop(id) == FieldRules.Crop.PLOUGHED;
                for (int across = 0; across < 40; across++) {
                    Block first = null;
                    for (int along = 0; along < 40; along++) {
                        int x = 100 + (eastWest ? along : across), z = 200 + (eastWest ? across : along);
                        Block made = top(rules, x, z, false, 1).top().getBlock();
                        if (first == null) first = made;
                        else if (!ploughed) assertEquals(first, made, "along " + (eastWest ? "x" : "z") + " at " + x + " " + z);
                    }
                    varies |= first != top(rules, 100, 200, false, 1).top().getBlock();
                }
                assertTrue(ploughed || varies, "lines across the field");
            }
        }
    }

    @Test void aFieldHasTracksAndToneNearAndKeepsItsColourFarOff() {
        for (FieldRules.Crop crop : FieldRules.Crop.values()) {
            if (crop == FieldRules.Crop.MAIZE) continue;
            FieldRules rules = everywhere(NORMANDY, id(crop), 40);
            var near = new java.util.HashMap<Block, Integer>();
            var wide = new java.util.HashMap<Block, Integer>();
            for (int x = 0; x < 160; x++) for (int z = 0; z < 160; z++) {
                near.merge(top(rules, x, z, false, 1).top().getBlock(), 1, Integer::sum);
                wide.merge(top(rules, x, z, false, 2).top().getBlock(), 1, Integer::sum);
            }
            assertTrue(near.size() > 1, crop + " is one flat colour: " + near);
            // Lines are a small part of a field, so that it stays calm.
            int most = near.values().stream().mapToInt(Integer::intValue).max().orElseThrow();
            assertTrue(most > 160 * 160 / 2, crop + " " + near);
            // A wider voxel would draw a one-block line as dashes: it has the patches alone.
            assertTrue(wide.size() <= 2, crop + " " + wide);
        }
    }

    private static Surface pasture(FieldRules rules, Surface made, int x, int z) {
        // The column must lie in hedge country itself, so the grid's own Normandy is used where none is given.
        var normandy = new io.earthplatform.geography.GeoPoint(49.1, -0.25);
        int atX = x == 100 ? (int) GRID.blockX(normandy) : x, atZ = z == 200 ? (int) GRID.blockZ(normandy) : z;
        return rules.reading(() -> rules.pasture(made, atX, atZ, 11, 700, 1, false, () -> 0));
    }

    @Test void aFailedSquareIsLeftAloneLongerEachTime() {
        AtomicInteger asked = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules.Areas down = switched(up, asked);
        FieldRules online = new FieldRules(down, true, GRID);
        long[] now = {1_000_000};
        online.clock = () -> now[0];
        // A hiccup: the ground is waited for, not made without its field.
        assertThrows(FieldRules.Missing.class, () -> plot(online, 1));
        assertThrows(FieldRules.Missing.class, () -> plot(online, 1));
        assertEquals(1, asked.get(), "not asked again at once");
        now[0] += FieldRules.FIRST_PAUSE;
        assertThrows(FieldRules.Missing.class, () -> plot(online, 1));
        now[0] += FieldRules.FIRST_PAUSE;
        assertThrows(FieldRules.Missing.class, () -> plot(online, 1));
        assertEquals(2, asked.get(), "the second pause is twice the first");
        up.set(true);
        now[0] += FieldRules.LONGEST_PAUSE;
        assertEquals(Blocks.FARMLAND, plot(online, 1).top().getBlock());
        asked.set(0);
        up.set(false);
        FieldRules offline = new FieldRules(down, false, GRID);
        assertNull(plot(offline, 1), "offline, fields never downloaded stay green");
        assertNull(plot(offline, 1));
        assertEquals(1, asked.get());
    }

    private static FieldRules.Areas switched(java.util.concurrent.atomic.AtomicBoolean up, AtomicInteger asked) {
        return (south, west, north, east) -> {
            asked.incrementAndGet();
            if (!up.get()) throw new MissingTerrainException("field host is down");
            return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
        };
    }

    @Test void oneTestStandsForAllMadeWithoutFieldsUntilTheHostAnswersOrItsTimeIsUp() throws Exception {
        List<java.util.function.BooleanSupplier> noted = new java.util.ArrayList<>();
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules rules = new FieldRules(switched(up, new AtomicInteger()), true, GRID, new FieldRules.Noted() {
            @Override public long mark() { return noted.size(); }
            @Override public void lacks(java.util.function.BooleanSupplier good) { noted.add(good); }
        });
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        untilAway(now, () -> plot(rules, 1));
        crops(rules, 100_000, 200, 11, 700, 0, 1);
        var first = noted.get(noted.size() - 1);
        assertSame(noted.get(0), first, "one test, not one for each square");
        now[0] += 3_600_000;
        assertFalse(first.getAsBoolean(), "its time is up");
        now[0] -= 3_600_000;
        assertFalse(first.getAsBoolean(), "and it goes on saying no");
        crops(rules, 100_000, 200, 11, 700, 0, 1);
        var second = noted.get(noted.size() - 1);
        assertTrue(second != first && second.getAsBoolean(), "a new one");
        up.set(true);
        crops(rules, 200_000, 200, 11, 700, 0, 1);
        assertFalse(second.getAsBoolean(), "the host was heard from");
        for (var held : second.getClass().getDeclaredFields()) {
            held.setAccessible(true);
            Object value = held.get(second);
            assertFalse(value instanceof FieldRules || value instanceof EarthGenerator, "a test holds " + value);
        }
    }

    /** Asks every so often, as ground tried again does, until the host counts as away and the ground is made green. */
    private static int untilAway(long[] now, Runnable ground) {
        long began = now[0];
        for (int tries = 0; tries < 20; tries++) {
            try {
                ground.run();
                return (int) (now[0] - began);
            } catch (MissingTerrainException waiting) {
                now[0] += FieldRules.SHORT_PAUSE;
            }
        }
        throw new AssertionError("never made without its fields");
    }

    @Test void theGroundGoesGreenOnlyOnceNothingHasComeFromTheHostForAMinute() {
        AtomicInteger asked = new AtomicInteger();
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules rules = new FieldRules(switched(up, asked), true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        assertEquals(FieldRules.SILENCE, untilAway(now, () -> assertNull(plot(rules, 1))));
        // Counted once for the host: the next square is green at once.
        assertNull(crops(rules, 100_000, 200, 11, 700, 0, 1));
        // The first square that loads ends it, and a failure after that is waited for again.
        up.set(true);
        assertEquals(Blocks.FARMLAND, crops(rules, 200_000, 200, 11, 700, 0, 1).top().getBlock());
        assertEquals(Blocks.FARMLAND, plot(rules, 1).top().getBlock(), "the squares left alone are asked for again at once");
        up.set(false);
        assertThrows(FieldRules.Missing.class, () -> crops(rules, 300_000, 200, 11, 700, 0, 1));
    }

    @Test void aSquareFromTheDiskCacheDoesNotEndAnOutage() {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        var cached = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicInteger replies = new AtomicInteger(), asked = new AtomicInteger();
        FieldRules.Areas host = switched(up, asked);
        FieldRules rules = new FieldRules(new FieldRules.Areas() {
            @Override public FieldRules.Lookup area(double south, double west, double north, double east) {
                if (cached.get()) return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
                FieldRules.Lookup made = host.area(south, west, north, east);
                replies.incrementAndGet();
                return made;
            }

            @Override public long replies() { return replies.get(); }
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        untilAway(now, () -> assertNull(plot(rules, 1)));
        cached.set(true);
        assertEquals(Blocks.FARMLAND, crops(rules, 100_000, 200, 11, 700, 0, 1).top().getBlock(), "what the cache holds");
        cached.set(false);
        assertNull(crops(rules, 200_000, 200, 11, 700, 0, 1), "still away: green at once");
        int before = asked.get();
        assertNull(plot(rules, 1));
        assertEquals(before, asked.get(), "the squares that failed are still left alone");
        up.set(true);
        assertEquals(Blocks.FARMLAND, crops(rules, 300_000, 200, 11, 700, 0, 1).top().getBlock());
        up.set(false);
        assertThrows(FieldRules.Missing.class, () -> crops(rules, 400_000, 200, 11, 700, 0, 1));
    }

    @Test void failuresFarApartDoNotAddUpToAnOutage() {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules rules = new FieldRules(switched(up, new AtomicInteger()), true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
        now[0] += 10 * FieldRules.SILENCE;
        assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
    }

    /** How long the cubes of a place wait between tries, a second's slack included: the ladder of retries. */
    private static final long[] LADDER = {6_000, 11_000, 21_000, 41_000, 61_000};

    /** Asks on the ladder's times until the ground is made, and says how long that took. */
    private static long untilMade(long[] now, long[] every, Runnable ground) {
        long began = now[0];
        for (int tries = 0; now[0] - began <= 3_600_000; tries++) {
            try {
                ground.run();
                return now[0] - began;
            } catch (MissingTerrainException waiting) {
                now[0] += every[Math.min(tries, every.length - 1)];
            }
        }
        throw new AssertionError("still waiting after an hour");
    }

    @Test void aSquareThatAlwaysFailsIsGivenUpWhileTheHostAnswersEveryFiftySeconds() {
        var bad = new java.util.concurrent.atomic.AtomicReference<Double>();
        var broken = new java.util.concurrent.atomic.AtomicBoolean(true);
        AtomicInteger asks = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            bad.compareAndSet(null, west);
            if (west == bad.get()) {
                asks.incrementAndGet();
                if (broken.get()) throw new MissingTerrainException("HTTP 404");
            }
            return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        long[] other = {now[0] + 50_000, 100_000};
        Runnable ground = () -> {
            // Another square loads every 50 s.
            while (now[0] >= other[0]) {
                crops(rules, (int) other[1], 200, 11, 700, 0, 1);
                other[0] += 50_000;
                other[1] += 100_000;
            }
            assertNull(plot(rules, 1));
        };
        assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
        long waited = untilMade(now, LADDER, ground);
        assertTrue(waited >= FieldRules.SILENCE && waited <= 300_000, waited + " ms");
        int before = asks.get();
        for (int i = 0; i < 200; i++) {
            now[0] += 6_000;
            ground.run();
        }
        assertTrue(asks.get() - before <= 7, "asked less and less often: " + (asks.get() - before) + " in 20 minutes");
        broken.set(false);
        now[0] += FieldRules.LONGEST_PAUSE;
        assertEquals(Blocks.FARMLAND, plot(rules, 1).top().getBlock(), "a load of it clears it");
    }

    /** A cube over a square, asking on the ladder's times until it is made. */
    private static final class Cube {
        final int square;
        final long came;
        long due;
        int tries;
        Cube(int square, long now) { this.square = square; this.came = this.due = now; }
    }

    /**
     * Cubes come, one every six seconds from the first second given, over so many squares that always fail, while a new
     * healthy square loads every so often; each cube asks again on the times given. The longest any cube waited.
     */
    private static long longestWait(int broken, int coming, int firstAt, long[] every, long healthyEvery) {
        var bad = java.util.concurrent.ConcurrentHashMap.<Double>newKeySet();
        var breaking = new java.util.concurrent.atomic.AtomicBoolean(true);
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            if (breaking.get()) bad.add(west);
            if (bad.contains(west)) throw new MissingTerrainException("HTTP 404");
            return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        // The broken squares are those asked for first.
        for (int i = 0; i < broken; i++) {
            int square = i;
            assertThrows(FieldRules.Missing.class, () -> crops(rules, 100 + square * 100_000, 200, 11, 700, 0, 1));
        }
        breaking.set(false);
        var cubes = new java.util.ArrayList<Cube>();
        long began = now[0], longest = 0;
        int made = 0, healthy = 100;
        for (int second = 1; second <= 3_000; second++) {
            now[0] = began + second * 1_000L;
            if (second % (healthyEvery / 1_000) == 0) crops(rules, ++healthy * 100_000, 200, 11, 700, 0, 1);
            if (second >= firstAt && (second - firstAt) % 6 == 0 && made < coming) cubes.add(new Cube(made++ % broken, now[0]));
            for (var waiting = cubes.iterator(); waiting.hasNext(); ) {
                Cube cube = waiting.next();
                if (cube.due > now[0]) continue;
                try {
                    crops(rules, 100 + cube.square * 100_000, 200, 11, 700, 0, 1);
                    longest = Math.max(longest, now[0] - cube.came);
                    waiting.remove();
                } catch (MissingTerrainException missing) {
                    cube.due = now[0] + every[Math.min(cube.tries++, every.length - 1)];
                }
            }
        }
        for (Cube cube : cubes) longest = Math.max(longest, now[0] - cube.came);
        return longest;
    }

    @Test void aBrokenSquareIsNotForgottenWithTheOutageItLooksLike() {
        // One cube, at the top of the ladder with two seconds' slack: the square is asked for only when it is tried again,
        // twice between two healthy loads.
        long longest = longestWait(1, 1, 64, new long[] {62_000}, 124_000);
        assertTrue(longest <= 240_000, longest + " ms");
    }

    @Test void brokenSquaresKeepTheirCountsBetweenHealthyLoads() {
        long longest = longestWait(5, 300, 6, LADDER, 70_000);
        assertTrue(longest <= 240_000, longest + " ms");
    }

    @Test void aSquareKeepsItsFailuresThroughAnOutage() {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        var bad = new java.util.concurrent.atomic.AtomicReference<Double>();
        FieldRules.Areas host = switched(up, new AtomicInteger());
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            bad.compareAndSet(null, west);
            if (west == bad.get()) throw new MissingTerrainException("HTTP 404");
            return host.area(south, west, north, east);
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
        now[0] += 61_000;
        assertNull(plot(rules, 1), "two failures a minute apart and nothing else: the host is away");
        up.set(true);
        crops(rules, 100_000, 200, 11, 700, 0, 1);
        // Its third failure: given up, where forgetting the two would have it waited for again.
        assertNull(plot(rules, 1));
    }

    @Test void squaresGivenUpInAnOutageAreWaitedForAfterItHoweverSlowlyTheyLoad() {
        for (long outage : new long[] {90_000, 300_000}) {
            var up = new java.util.concurrent.atomic.AtomicBoolean();
            var slow = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch>();
            FieldRules.Areas host = switched(up, new AtomicInteger());
            FieldRules rules = new FieldRules((south, west, north, east) -> {
                var held = slow.get();
                if (held != null) {
                    try { held.await(); }
                    catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                }
                return host.area(south, west, north, east);
            }, true, GRID);
            long[] now = {1_000_000};
            rules.clock = () -> now[0];
            for (long began = now[0]; now[0] - began <= outage; now[0] += 10_000) {
                for (int square = 0; square < 3; square++) {
                    try { crops(rules, 100 + square * 100_000, 200, 11, 700, 0, 1); }
                    catch (MissingTerrainException waiting) {}
                }
            }
            up.set(true);
            crops(rules, 900_000, 200, 11, 700, 0, 1);
            var held = new java.util.concurrent.CountDownLatch(1);
            slow.set(held);
            rules.patience = 100;
            for (int square = 0; square < 3; square++) {
                int x = 100 + square * 100_000;
                assertThrows(FieldRules.Missing.class, () -> crops(rules, x, 200, 11, 700, 0, 1), outage + " ms of outage");
            }
            held.countDown();
            rules.patience = 60_000;
            for (int square = 0; square < 3; square++) {
                assertEquals(Blocks.FARMLAND, crops(rules, 100 + square * 100_000, 200, 11, 700, 0, 1).top().getBlock());
            }
        }
    }

    @Test void healthySquaresAfterALongOutageLoadAtOnce() {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules rules = new FieldRules(switched(up, new AtomicInteger()), true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        // Asked on and off for twenty minutes: every square is given up and left alone for long.
        for (int i = 0; i < 100; i++) {
            now[0] += 12_000;
            for (int square = 0; square < 5; square++) {
                try { crops(rules, 100 + square * 100_000, 200, 11, 700, 0, 1); }
                catch (MissingTerrainException waiting) {}
            }
        }
        up.set(true);
        crops(rules, 900_000, 200, 11, 700, 0, 1);
        for (int square = 0; square < 5; square++) {
            assertEquals(Blocks.FARMLAND, crops(rules, 100 + square * 100_000, 200, 11, 700, 0, 1).top().getBlock());
        }
    }

    @Test void silenceIsCountedThroughTheLongestWaitsOfTheLadder() {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        FieldRules rules = new FieldRules(switched(up, new AtomicInteger()), true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        // Every ask at the top of the ladder.
        assertTrue(untilMade(now, new long[] {61_000}, () -> assertNull(plot(rules, 1))) <= 300_000);
        assertNull(crops(rules, 100_000, 200, 11, 700, 0, 1), "the host is away, not one square");
    }

    @Test void aSquareThatLoadsAfterAFailedReplyHasTheOthersAskedForAgain() {
        // 0: nothing comes; 1: a reply comes and the load fails; 2: it loads.
        AtomicInteger state = new AtomicInteger(), replies = new AtomicInteger();
        FieldRules rules = new FieldRules(new FieldRules.Areas() {
            @Override public FieldRules.Lookup area(double south, double west, double north, double east) {
                if (state.get() > 0) replies.incrementAndGet();
                if (state.get() < 2) throw new MissingTerrainException("field host is down");
                return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
            }

            @Override public long replies() { return replies.get(); }
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        untilAway(now, () -> assertNull(plot(rules, 1)));
        state.set(1);
        assertThrows(FieldRules.Missing.class, () -> crops(rules, 100_000, 200, 11, 700, 0, 1));
        state.set(2);
        assertEquals(Blocks.FARMLAND, crops(rules, 200_000, 200, 11, 700, 0, 1).top().getBlock());
        assertEquals(Blocks.FARMLAND, plot(rules, 1).top().getBlock(), "not left waiting out its pause");
    }

    @Test void aFileThatStaysUnreadableIsGreenForThatSquare() {
        AtomicInteger asked = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            asked.incrementAndGet();
            throw new FieldShapes.Unreadable("Field shapes file cannot be read");
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        for (int tried = 0; tried < 2; tried++) {
            assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
            now[0] += FieldRules.SHORT_PAUSE;
        }
        assertNull(plot(rules, 1));
        now[0] += 10 * FieldRules.LONGEST_PAUSE;
        assertNull(plot(rules, 1));
        assertEquals(3, asked.get(), "kept");
    }

    @Test void aSilentHostHoldsNoWorkerAndTheLoadGoesOn() throws Exception {
        var answer = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger asked = new AtomicInteger();
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            asked.incrementAndGet();
            try { answer.await(); }
            catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            return (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
        }, true, GRID);
        rules.patience = 200;
        long began = System.nanoTime();
        // A far column asks for hundreds of columns of one square: together they wait once.
        for (int i = 0; i < 50; i++) assertThrows(FieldRules.Missing.class, () -> plot(rules, 1));
        long waited = (System.nanoTime() - began) / 1_000_000;
        assertTrue(waited >= 200 && waited < 5_000, waited + " ms");
        answer.countDown();
        rules.patience = 60_000;
        assertEquals(Blocks.FARMLAND, plot(rules, 1).top().getBlock());
        assertEquals(1, asked.get(), "the one load, left running");
    }

    @Test void theServerThreadIsNotToldToAskAgainWhileAnAwayHostIsTried() throws Exception {
        var up = new java.util.concurrent.atomic.AtomicBoolean();
        var hold = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch>();
        FieldRules.Areas areas = switched(up, new AtomicInteger());
        FieldRules rules = new FieldRules((south, west, north, east) -> {
            var held = hold.get();
            if (held != null) {
                try { held.await(); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            }
            return areas.area(south, west, north, east);
        }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        untilAway(now, () -> plot(rules, 1));
        assertNull(onServer(() -> plot(rules, 1)), "refused lately: green");
        // The pause over, or the square on its way: not to be taken for no field.
        now[0] += FieldRules.LONGEST_PAUSE;
        var held = new java.util.concurrent.CountDownLatch(1);
        hold.set(held);
        for (String when : new String[] {"due again", "being asked"}) {
            Throwable told = onServer(() -> plot(rules, 1));
            assertTrue(told instanceof MissingTerrainException, when + ": " + told);
            // No edit waits a second for a host that is away.
            assertFalse(asksAgain(told), when);
        }
        // The square is asked for all the same, and there once the host is back.
        up.set(true);
        held.countDown();
        for (int k = 0; k < 2000 && onServer(() -> plot(rules, 1)) != null; k++) Thread.sleep(5);
        assertNotNull(java.util.concurrent.CompletableFuture.supplyAsync(() -> plot(rules, 1)).join());
    }

    @Test void theServerThreadIsNotToldToAskAgainForASquareJustRefused() throws Exception {
        FieldRules rules = new FieldRules((south, west, north, east) -> { throw new MissingTerrainException("refused"); }, true, GRID);
        long[] now = {1_000_000};
        rules.clock = () -> now[0];
        assertThrows(MissingTerrainException.class, () -> plot(rules, 1));
        Throwable refused = onServer(() -> plot(rules, 1));
        assertTrue(refused instanceof MissingTerrainException && !asksAgain(refused), "a pause first: " + refused);
        now[0] += FieldRules.LONGEST_PAUSE;
        assertTrue(asksAgain(onServer(() -> plot(rules, 1))), "asked for again");
    }

    /** Whether a failure, or one of its causes, asks to be asked again in a moment. */
    private static boolean asksAgain(Throwable failure) {
        for (; failure != null; failure = failure.getCause()) if (failure instanceof TerrainNotYetException) return true;
        return false;
    }

    /** What making this threw on a thread named as the server's, or null. */
    private static Throwable onServer(Runnable make) throws InterruptedException {
        Throwable[] thrown = new Throwable[1];
        Thread server = new Thread(() -> {
            try { make.run(); }
            catch (Throwable failure) { thrown[0] = failure; }
        }, "Server thread");
        server.start();
        server.join();
        return thrown[0];
    }

    @Test void theServerThreadDoesNotWaitForAColumnWhoseMakerWaitsForFields() throws Exception {
        try (var world = cropland(52.7, 5.6)) {
            var asked = new java.util.concurrent.CountDownLatch(1);
            var answer = new java.util.concurrent.CountDownLatch(1);
            world.generator.enableFields((south, west, north, east) -> {
                asked.countDown();
                try { answer.await(); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                return wheat().area(south, west, north, east);
            }, true);
            world.generator.rules().patience = 60_000;
            int cx = world.homeX >> 4, cz = world.homeZ >> 4;
            var maker = new Thread(() -> world.generator.highestSurface(cx, cz));
            maker.start();
            assertTrue(asked.await(30, java.util.concurrent.TimeUnit.SECONDS));
            Throwable[] thrown = new Throwable[1];
            var server = new Thread(() -> {
                try { world.generator.highestSurface(cx, cz); }
                catch (Throwable failure) { thrown[0] = failure; }
            }, "Server thread");
            server.start();
            server.join(10_000);
            boolean waited = server.isAlive();
            answer.countDown();
            server.join();
            maker.join();
            assertFalse(waited, "the server thread waited for the maker");
            assertTrue(thrown[0] instanceof MissingTerrainException, String.valueOf(thrown[0]));
            assertTrue(asksAgain(thrown[0]), "a load that must have the ground now tries again");
            assertTrue(world.generator.askAgain(new TerrainNotYetException("loading")));
            assertFalse(world.generator.askAgain(new MissingTerrainException("offline")));
        }
    }

    @Test void aCubeTheServerThreadCannotHaveYetAsksToBeAskedForAgain() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = world.generator.surfaceY(world.homeX, world.homeZ) >> 4;
            var answer = new java.util.concurrent.CountDownLatch(1);
            world.generator.enableFields((south, west, north, east) -> {
                try { answer.await(); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                return wheat().area(south, west, north, east);
            }, true);
            Throwable first = onServer(() -> world.generator.generate(cx, cy, cz));
            answer.countDown();
            assertTrue(asksAgain(first), String.valueOf(first));
            Throwable last = first;
            for (long end = System.nanoTime() + 60_000_000_000L; last != null && System.nanoTime() < end; Thread.sleep(5)) {
                last = onServer(() -> world.generator.generate(cx, cy, cz));
                assertTrue(last == null || asksAgain(last), String.valueOf(last));
            }
            assertNull(last, "made once the fields are there");
        }
    }

    @Test void theServerThreadNeverTakesUnknownForNoField() throws Exception {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        Throwable[] thrown = new Throwable[1];
        Thread server = new Thread(() -> {
            try { plot(rules, 1); }
            catch (Throwable failure) { thrown[0] = failure; }
        }, "Server thread");
        server.start();
        server.join();
        assertTrue(thrown[0] instanceof MissingTerrainException, String.valueOf(thrown[0]));
        assertEquals(Blocks.FARMLAND, plot(rules, 1).top().getBlock());
    }

    @Test void aSavedFarmShowsItsCropsColourFromFarOff() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            world.generator.enableFields(wheat(), true);
            int ground = world.generator.surfaceY(world.homeX, world.homeZ), cy = ground >> 4, y = ground & 15;
            LevelChunkSection saved = section();
            for (int i = 0; i < 256; i++) {
                saved.setBlockState(i & 15, y, i >> 4, Blocks.FARMLAND.defaultBlockState(), false);
                if (y < 15) saved.setBlockState(i & 15, y + 1, i >> 4, Blocks.WHEAT.defaultBlockState(), false);
            }
            world.generator.savedForFar(saved, world.homeX >> 4, cy, world.homeZ >> 4, () -> { throw new AssertionError("the fields are there"); });
            LevelChunkSection made = world.generator.generate(world.homeX >> 4, cy, world.homeZ >> 4);
            for (int i = 0; i < 256; i++) {
                // Where the field has a wheel track, farmland is a player's own and stays.
                if (made.getBlockState(i & 15, y, i >> 4).is(Blocks.DIRT_PATH)) continue;
                assertTrue(saved.getBlockState(i & 15, y, i >> 4).is(Blocks.OAK_PLANKS));
                if (y < 15) assertTrue(saved.getBlockState(i & 15, y + 1, i >> 4).isAir());
            }
        }
        LevelChunkSection green = section();
        green.setBlockState(0, 4, 0, Blocks.FARMLAND.defaultBlockState(), false);
        generator().savedForFar(green, 0, 0, 0, () -> {});
        assertTrue(green.getBlockState(0, 4, 0).is(Blocks.FARMLAND), "worlds without fields are as they were");
    }

    /** One column of a saved cube with these blocks over ground at this height, as it shows from far off. */
    private static LevelChunkSection saved(FieldRules.Plot plot, int ground, Block soil, int plantAt, Block... plants) {
        LevelChunkSection cube = section();
        if (ground >= 0) cube.setBlockState(0, ground, 0, soil.defaultBlockState(), false);
        for (int i = 0; i < plants.length; i++) {
            BlockState state = plants[i].defaultBlockState();
            // The second of two of one tall plant is its upper half.
            if (i > 0 && plants[i] == plants[i - 1] && plants[i] instanceof net.minecraft.world.level.block.DoublePlantBlock) {
                state = state.setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
            }
            cube.setBlockState(0, plantAt + i, 0, state, false);
        }
        FieldRules.saved(cube, 0, ground, () -> plot == null ? null : FieldRules.fitted(plot, ground), () -> Blocks.BAMBOO_BLOCK.defaultBlockState());
        return cube;
    }

    @Test void onlyAFieldsOwnPlantWhereItWasMadeIsTakenFromASavedCube() {
        FieldRules.Plot maize = decided(everywhere(NORMANDY, id(FieldRules.Crop.MAIZE), 40), 100, 200);
        // Maize as made, over grass in the middle of a cube, and bare grass beside it.
        LevelChunkSection made = saved(maize, 4, Blocks.GRASS_BLOCK, 5, Blocks.LARGE_FERN, Blocks.LARGE_FERN);
        assertTrue(made.getBlockState(0, 4, 0).is(Blocks.GREEN_CONCRETE));
        assertTrue(made.getBlockState(0, 5, 0).isAir() && made.getBlockState(0, 6, 0).isAir());
        assertTrue(saved(maize, 4, Blocks.GRASS_BLOCK, 5).getBlockState(0, 4, 0).is(Blocks.GRASS_BLOCK), "bare grass is left");
        // The low plant at local height 14, and grass at 15 whose plant is in the cube above.
        LevelChunkSection low = saved(maize, 14, Blocks.GRASS_BLOCK, 15, Blocks.FERN);
        assertTrue(low.getBlockState(0, 14, 0).is(Blocks.GREEN_CONCRETE));
        assertTrue(low.getBlockState(0, 15, 0).isAir());
        assertTrue(saved(maize, 15, Blocks.GRASS_BLOCK, 0).getBlockState(0, 15, 0).is(Blocks.GREEN_CONCRETE));
        // That cube above: both halves over ground in the cube below.
        LevelChunkSection above = saved(maize, -1, Blocks.AIR, 0, Blocks.LARGE_FERN, Blocks.LARGE_FERN);
        assertTrue(above.getBlockState(0, 0, 0).isAir() && above.getBlockState(0, 1, 0).isAir());
        // A garden cornflower in the maize field, and on mapped pasture.
        LevelChunkSection garden = saved(maize, 4, Blocks.GRASS_BLOCK, 5, Blocks.CORNFLOWER);
        assertTrue(garden.getBlockState(0, 4, 0).is(Blocks.GRASS_BLOCK) && garden.getBlockState(0, 5, 0).is(Blocks.CORNFLOWER));
        LevelChunkSection pasture = saved(FieldRules.Plot.NONE, 4, Blocks.GRASS_BLOCK, 5, Blocks.CORNFLOWER);
        assertTrue(pasture.getBlockState(0, 4, 0).is(Blocks.GRASS_BLOCK) && pasture.getBlockState(0, 5, 0).is(Blocks.CORNFLOWER));
        // A sunflower of the field's own kind at another height, on a roof say.
        FieldRules.Plot rape = decided(everywhere(NORMANDY, id(FieldRules.Crop.RAPESEED), 40), 100, 200);
        LevelChunkSection roof = saved(rape, 4, Blocks.GRASS_BLOCK, 9, Blocks.SUNFLOWER);
        assertTrue(roof.getBlockState(0, 4, 0).is(Blocks.GRASS_BLOCK) && roof.getBlockState(0, 9, 0).is(Blocks.SUNFLOWER));
        // Where the field cannot be had: farmland in the patches' colour, flowers as they are.
        assertTrue(saved(null, 4, Blocks.FARMLAND, 5, Blocks.WHEAT).getBlockState(0, 4, 0).is(Blocks.BAMBOO_BLOCK));
        assertTrue(saved(null, 4, Blocks.GRASS_BLOCK, 5, Blocks.CORNFLOWER).getBlockState(0, 5, 0).is(Blocks.CORNFLOWER));
    }

    @Test void imageryIsToldWhereACropStandsOnGrass() {
        FieldRules maize = everywhere(NORMANDY, id(FieldRules.Crop.MAIZE), 40);
        plot(maize, 1);
        assertTrue(maize.standsOnGrass(100, 200));
        assertFalse(maize.standsOnGrass(101, 200));
        FieldRules wheat = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        plot(wheat, 1);
        assertFalse(wheat.standsOnGrass(100, 200), "on farmland, which imagery leaves alone");
    }

    @Test void noPathIsLeftUnderALowCrownAndFallowFieldsFlower() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.STUBBLE), 40);
        // A column between two swaths of straw.
        int between = 200;
        while (decided(rules, 100, between).soil() != Blocks.DIRT_PATH) between++;
        FieldRules.Plot stubble = decided(rules, 100, between);
        LevelChunkSection section = section();
        for (int i = 0; i < 256; i++) section.setBlockState(i & 15, 4, i >> 4, Blocks.DIRT_PATH.defaultBlockState(), false);
        section.setBlockState(3, 5, 3, Blocks.OAK_LEAVES.defaultBlockState(), false);
        rules.plant(section, 0, 0, 0, (x, z) -> 4, (i, y) -> stubble);
        assertTrue(section.getBlockState(3, 4, 3).is(Blocks.GRASS_BLOCK));
        assertTrue(section.getBlockState(4, 4, 3).is(Blocks.DIRT_PATH));
        // Two blocks to a voxel draws no mown stripes, so this is the grass between them.
        Surface fallow = plot(everywhere(NORMANDY, id(FieldRules.Crop.FALLOW), 40), 2);
        assertTrue(fallow.flowers() > fallow.grass(), "flowers are what is left of the roll past the grass");
    }

    // Whole columns, on flat cropland in Normandy or Flevoland ------------------------------------

    private static EarthShorelineTest.SyntheticWorld cropland(double latitude, double longitude) throws java.io.IOException {
        return new EarthShorelineTest.SyntheticWorld(biomes, latitude, longitude, (dx, dz) -> 40.0, (dx, dz) -> 40);
    }

    private static int count(io.earthplatform.minecraft.cubic.gen.FarColumn column, Block block) {
        int found = 0;
        for (LevelChunkSection section : column.sections) {
            if (section == null) continue;
            for (int i = 0; i < 4096; i++) if (section.getBlockState(i & 15, i >> 8, i >> 4 & 15).is(block)) found++;
        }
        return found;
    }

    private static FieldRules.Areas wheat() {
        return (south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40);
    }

    @Test void theNearestFarLevelShowsTheCropsColourAndNoBareSoil() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            world.generator.enableFields(wheat(), true);
            var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
            world.generator.farColumn(0, world.homeX >> 4, world.homeZ >> 4, column);
            assertEquals(0, count(column, Blocks.FARMLAND), "bare soil");
            assertTrue(count(column, Blocks.OAK_PLANKS) > 200, "wheat's colour: " + count(column, Blocks.OAK_PLANKS));
            assertFalse(column.provisional);
        }
    }

    @Test void farColumnsAreMadeWithoutTheFieldsAndMarkedToBeMadeAgain() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            java.util.concurrent.atomic.AtomicBoolean up = new java.util.concurrent.atomic.AtomicBoolean();
            world.generator.enableFields((south, west, north, east) -> {
                if (!up.get()) throw new MissingTerrainException("field host is down");
                return wheat().area(south, west, north, east);
            }, true);
            // As a world with fields is: its farmland is kept green.
            world.generator.enableGreenFarmland();
            long[] now = {1_000_000};
            world.generator.rules().clock = () -> now[0];
            for (int level = 0; level <= FieldRules.LAST_FIELD_LEVEL; level++) {
                var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                int x = world.homeX >> 4 + level, z = world.homeZ >> 4 + level;
                world.generator.farColumn(level, x, z, column);
                assertTrue(column.provisional, "level " + level);
                assertEquals(0, count(column, Blocks.FARMLAND), "level " + level);
                assertFalse(world.generator.farDataReady(level, x, z), "level " + level);
            }
            // Near cubes wait while this may be a hiccup, and are made as green farmland once the host is away.
            try (var green = cropland(49.1, -0.25); var fielded = cropland(49.1, -0.25)) {
                green.generator.enableGreenFarmland();
                fielded.generator.enableFields(wheat(), true);
                int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = world.generator.surfaceY(cx << 4, cz << 4) >> 4;
                assertTrue(count(fielded.generator.generate(cx, cy, cz), Blocks.FARMLAND) > 200, "the cube with the fields");
                LevelChunkSection[] near = new LevelChunkSection[1];
                untilAway(now, () -> near[0] = world.generator.generate(cx, cy, cz));
                same(green.generator.generate(cx, cy, cz), near[0], "green farmland");
            }
        }
    }

    @Test void aHiccupLeavesNoTraceNearFirstOrFarFirst() throws Exception {
        withDirtTag(() -> {
            for (boolean nearFirst : new boolean[] {true, false}) {
                try (var expected = cropland(52.7, 5.6); var world = cropland(52.7, 5.6)) {
                    var up = new java.util.concurrent.atomic.AtomicBoolean();
                    long[] now = {1_000_000};
                    expected.generator.enableFields(rows(new java.util.concurrent.atomic.AtomicBoolean(true)), true);
                    world.generator.enableFields(rows(up), true);
                    world.generator.rules().clock = () -> now[0];
                    int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = world.generator.surfaceY(cx << 4, cz << 4) >> 4;
                    if (nearFirst) assertThrows(MissingTerrainException.class, () -> world.generator.generate(cx, cy, cz));
                    for (int level = 0; level <= 1; level++) assertTrue(far(world, level).provisional, "level " + level);
                    assertThrows(MissingTerrainException.class, () -> world.generator.generate(cx, cy, cz));
                    up.set(true);
                    now[0] += FieldRules.SHORT_PAUSE;
                    assertSameAsNeverFailed(expected, world, nearFirst);
                }
            }
        });
    }

    @Test void afterALongOutageNewGroundAndFarColumnsHaveTheirFields() throws Exception {
        withDirtTag(() -> {
            // Once another square loads, at once; and with nothing else asked, once the green ground has grown old.
            for (boolean elsewhere : new boolean[] {true, false}) {
                try (var expected = cropland(52.7, 5.6); var world = cropland(52.7, 5.6)) {
                    var up = new java.util.concurrent.atomic.AtomicBoolean();
                    long[] now = {1_000_000};
                    expected.generator.enableFields(rows(new java.util.concurrent.atomic.AtomicBoolean(true)), true);
                    world.generator.enableFields(rows(up), true);
                    world.generator.rules().clock = () -> now[0];
                    int cx = world.homeX >> 4, cz = world.homeZ >> 4, cy = world.generator.surfaceY(cx << 4, cz << 4) >> 4;
                    untilAway(now, () -> world.generator.generate(cx, cy, cz));
                    // Everything that reads this place, made and kept while the host is away.
                    for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                        for (int y = cy; y <= cy + 1; y++) {
                            LevelChunkSection green = world.generator.generate(cx + dx, y, cz + dz);
                            assertEquals(0, count(green, Blocks.FARMLAND) + count(green, Blocks.OAK_LEAVES), "green");
                        }
                    }
                    for (int level = 0; level <= 1; level++) assertTrue(far(world, level).provisional, "level " + level);
                    up.set(true);
                    if (elsewhere) {
                        now[0] += 1;
                        world.generator.generate(cx + 600, cy, cz);
                    } else now[0] += FieldRules.LONGEST_PAUSE;
                    assertSameAsNeverFailed(expected, world, true);
                }
            }
        });
    }

    private static void assertSameAsNeverFailed(EarthShorelineTest.SyntheticWorld expected, EarthShorelineTest.SyntheticWorld world,
            boolean nearFirst) {
        int cx = world.homeX >> 4, cz = world.homeZ >> 4;
        if (nearFirst) assertTrue(assertSameCubes(expected, world, cx, cz) > 200, "a tree region");
        for (int level = 0; level <= 1; level++) {
            var column = far(world, level);
            assertFalse(column.provisional, "level " + level);
            assertTrue(assertSameColumn(far(expected, level), column, "level " + level) > 0);
        }
        assertTrue(assertSameCubes(expected, world, cx, cz) > 200, "a tree region");
    }

    @Test void aTreeRowIsTheSameWhetherItsNeighboursWereMadeFirst() throws Exception {
        // Trees beside every column: a field whose strip is everywhere, in a number that gets a row of trees.
        final long rowed = 0;
        assertEquals(FieldRules.Bound.TREES, FieldRules.Region.LOW_COUNTRIES.bound(rowed));
        // Trees root on what the game tags as dirt, which no data pack has tagged here.
        var blocks = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
        var before = io.earthplatform.minecraft.cubic.TestTags.held(blocks);
        var tags = new java.util.HashMap<>(before);
        tags.put(net.minecraft.tags.BlockTags.DIRT, java.util.List.of(blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        blocks.bindTags(tags);
        try (var cold = cropland(52.7, 5.6); var warm = cropland(52.7, 5.6)) {
            FieldRules.Areas strips = (south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(rowed, "31UFU_0_0-1", 0.2);
            cold.generator.enableFields(strips, true);
            warm.generator.enableFields(strips, true);
            int cx = cold.homeX >> 4, cz = cold.homeZ >> 4;
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) warm.generator.lowestGround(cx + dx, cz + dz);
            int ground = cold.generator.surfaceY(cold.homeX, cold.homeZ);
            int leaves = 0;
            for (int cy = ground >> 4; cy <= (ground >> 4) + 1; cy++) {
                LevelChunkSection first = cold.generator.generate(cx, cy, cz), second = warm.generator.generate(cx, cy, cz);
                for (int i = 0; i < 4096; i++) {
                    BlockState state = first.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                    assertEquals(state, second.getBlockState(i & 15, i >> 8, i >> 4 & 15));
                    if (state.is(Blocks.OAK_LEAVES)) leaves++;
                }
            }
            assertTrue(leaves > 200, "a tree region: " + leaves);
        } finally {
            io.earthplatform.minecraft.cubic.TestTags.restore(blocks, before);
        }
    }

    // Far first, near first, the host down and back, two threads ----------------------------------

    private interface Body { void run() throws Exception; }

    /** Trees root on what the game tags as dirt, which no data pack has tagged here. */
    private static void withDirtTag(Body body) throws Exception {
        var blocks = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
        var before = io.earthplatform.minecraft.cubic.TestTags.held(blocks);
        var tags = new java.util.HashMap<>(before);
        tags.put(net.minecraft.tags.BlockTags.DIRT, java.util.List.of(blocks.wrapAsHolder(Blocks.GRASS_BLOCK), blocks.wrapAsHolder(Blocks.DIRT)));
        blocks.bindTags(tags);
        try { body.run(); }
        finally { io.earthplatform.minecraft.cubic.TestTags.restore(blocks, before); }
    }

    /** A number whose Low Countries field has a row of trees: its strip is everywhere, so trees stand beside every column. */
    private static final FieldShapes.Hit ROWED = new FieldShapes.Hit(0, "31UFU_0_0-1", 0.2);

    private static FieldRules.Areas rows(java.util.concurrent.atomic.AtomicBoolean up) {
        return (south, west, north, east) -> {
            if (!up.get()) throw new MissingTerrainException("field host is down");
            return (lat, lon) -> ROWED;
        };
    }

    private static io.earthplatform.minecraft.cubic.gen.FarColumn far(EarthShorelineTest.SyntheticWorld world, int level) {
        var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
        world.generator.farColumn(level, world.homeX >> 4 + level, world.homeZ >> 4 + level, column);
        return column;
    }

    private static int assertSameColumn(io.earthplatform.minecraft.cubic.gen.FarColumn expected,
            io.earthplatform.minecraft.cubic.gen.FarColumn got, String what) {
        assertEquals(expected.bottom, got.bottom, what);
        assertArrayEquals(expected.drops, got.drops, what);
        assertEquals(expected.sections.size(), got.sections.size(), what);
        int leaves = 0;
        for (int i = 0; i < expected.sections.size(); i++) {
            LevelChunkSection a = expected.sections.get(i), b = got.sections.get(i);
            assertEquals(a == null || a.hasOnlyAir(), b == null || b.hasOnlyAir(), what);
            if (a == null || a.hasOnlyAir()) continue;
            leaves += same(a, b, what);
        }
        return leaves;
    }

    /** Fails where two sections differ; returns how many leaves they hold. */
    private static int same(LevelChunkSection a, LevelChunkSection b, String what) {
        int leaves = 0;
        for (int i = 0; i < 4096; i++) {
            BlockState state = a.getBlockState(i & 15, i >> 8, i >> 4 & 15);
            assertEquals(state, b.getBlockState(i & 15, i >> 8, i >> 4 & 15), what);
            if (state.is(Blocks.OAK_LEAVES)) leaves++;
        }
        return leaves;
    }

    /** Fails where the near cubes round a column differ between two worlds; returns how many leaves they hold. */
    private static int assertSameCubes(EarthShorelineTest.SyntheticWorld expected, EarthShorelineTest.SyntheticWorld got, int cx, int cz) {
        int ground = expected.generator.surfaceY(cx << 4, cz << 4), leaves = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) for (int cy = ground >> 4; cy <= (ground >> 4) + 1; cy++) {
            leaves += same(expected.generator.generate(cx + dx, cy, cz + dz), got.generator.generate(cx + dx, cy, cz + dz),
                    "cube " + (cx + dx) + " " + cy + " " + (cz + dz));
        }
        return leaves;
    }

    @Test void aFarColumnMadeWithoutTheFieldsLeavesNothingBehind() throws Exception {
        withDirtTag(() -> {
            for (int level = 0; level <= 2; level++) {
                try (var expected = cropland(52.7, 5.6); var world = cropland(52.7, 5.6)) {
                    var up = new java.util.concurrent.atomic.AtomicBoolean();
                    long[] now = {1_000_000};
                    expected.generator.enableFields(rows(new java.util.concurrent.atomic.AtomicBoolean(true)), true);
                    world.generator.enableFields(rows(up), true);
                    world.generator.rules().clock = () -> now[0];
                    assertTrue(far(world, level).provisional, "level " + level);
                    up.set(true);
                    now[0] += FieldRules.LONGEST_PAUSE;
                    assertTrue(assertSameCubes(expected, world, world.homeX >> 4, world.homeZ >> 4) > 200, "a tree region");
                    var again = far(world, level);
                    assertFalse(again.provisional);
                    assertTrue(assertSameColumn(far(expected, level), again, "level " + level) > 0);
                }
            }
        });
    }

    /** Holds the named thread inside a method of a class, so that another can join what it is making, then fails it. */
    private static final class Trap {
        final java.util.concurrent.CountDownLatch caught = new java.util.concurrent.CountDownLatch(1), release = new java.util.concurrent.CountDownLatch(1);
        final String type, method;
        volatile Thread thread;

        Trap(String type, String method) {
            this.type = type;
            this.method = method;
        }

        FieldRules.Areas areas() {
            return (south, west, north, east) -> (lat, lon) -> {
                if (Thread.currentThread() == thread && inside(Thread.currentThread(), type, method)) {
                    thread = null;
                    caught.countDown();
                    try { release.await(); }
                    catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                    throw new FieldRules.Missing("field host went down");
                }
                return ROWED;
            };
        }
    }

    private static boolean inside(Thread thread, String type, String method) {
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (frame.getClassName().endsWith("." + type) && frame.getMethodName().contains(method)) return true;
        }
        return false;
    }

    private static <T> java.util.concurrent.FutureTask<T> start(java.util.concurrent.Callable<T> work) {
        var task = new java.util.concurrent.FutureTask<>(work);
        new Thread(task).start();
        return task;
    }

    /** Starts the second thread and returns once it waits on what another is making. */
    private static <T> java.util.concurrent.FutureTask<T> joining(java.util.concurrent.Callable<T> work) throws InterruptedException {
        var task = new java.util.concurrent.FutureTask<>(work);
        Thread thread = new Thread(task);
        thread.start();
        long end = System.nanoTime() + 60_000_000_000L;
        while (!inside(thread, "RotatingCache", "join")) {
            assertTrue(!task.isDone() && System.nanoTime() < end, "it never joined");
            Thread.sleep(5);
        }
        return task;
    }

    @Test void aLevelNoughtFarColumnGoesOnWhenTheNearColumnItJoinedLacksFields() throws Exception {
        try (var world = cropland(52.7, 5.6)) {
            Trap trap = new Trap("SurfaceGenerator", "column");
            world.generator.enableFields(trap.areas(), true);
            int cx = world.homeX >> 4, cz = world.homeZ >> 4;
            var near = new java.util.concurrent.FutureTask<>(() -> world.generator.generate(cx, 40 >> 4, cz));
            trap.thread = new Thread(near);
            trap.thread.start();
            assertTrue(trap.caught.await(60, java.util.concurrent.TimeUnit.SECONDS));
            var column = joining(() -> far(world, 0));
            trap.release.countDown();
            var failed = assertThrows(java.util.concurrent.ExecutionException.class, near::get);
            assertTrue(failed.getCause() instanceof MissingTerrainException, String.valueOf(failed.getCause()));
            assertTrue(column.get().provisional);
        }
    }

    @Test void aNearCubeThatJoinsAFarColumnsTreeListFailsRatherThanGoWithoutTrees() throws Exception {
        withDirtTag(() -> {
            try (var expected = cropland(52.7, 5.6); var world = cropland(52.7, 5.6)) {
                expected.generator.enableFields(rows(new java.util.concurrent.atomic.AtomicBoolean(true)), true);
                Trap trap = new Trap("Trees", "chunk");
                world.generator.enableFields(trap.areas(), true);
                int level = 1, x = world.homeX >> 4 + level, z = world.homeZ >> 4 + level;
                // The first chunk whose trees the far column lists: one north-west of it.
                int cx = (x << level) - 1, cz = (z << level) - 1;
                int cy = world.generator.surfaceY(cx << 4, cz << 4) >> 4;
                var column = new java.util.concurrent.FutureTask<>(() -> far(world, level));
                trap.thread = new Thread(column);
                trap.thread.start();
                assertTrue(trap.caught.await(60, java.util.concurrent.TimeUnit.SECONDS));
                var cube = joining(() -> world.generator.generate(cx, cy, cz));
                trap.release.countDown();
                assertTrue(column.get().provisional);
                var failed = assertThrows(java.util.concurrent.ExecutionException.class, cube::get);
                assertTrue(failed.getCause() instanceof MissingTerrainException, String.valueOf(failed.getCause()));
                assertTrue(assertSameCubes(expected, world, cx, cz) > 200);
                assertSameColumn(far(expected, level), far(world, level), "made again");
            }
        });
    }

    @Test void aSavedFarmSaysWhenItsFieldCannotBeHad() throws Exception {
        try (var world = cropland(49.1, -0.25)) {
            world.generator.enableFields((south, west, north, east) -> { throw new MissingTerrainException("field host is down"); }, true);
            int ground = world.generator.surfaceY(world.homeX, world.homeZ);
            LevelChunkSection saved = section();
            saved.setBlockState(world.homeX & 15, ground & 15, world.homeZ & 15, Blocks.FARMLAND.defaultBlockState(), false);
            var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
            world.generator.savedForFar(saved, world.homeX >> 4, ground >> 4, world.homeZ >> 4, () -> column.provisional = true);
            assertTrue(column.provisional);
            assertFalse(saved.getBlockState(world.homeX & 15, ground & 15, world.homeZ & 15).is(Blocks.FARMLAND), "the patches' colour meanwhile");
        }
    }

    /** Once a column's data is said to be there, making it reads nothing more: its trees' squares and, at the date line, both sides. */
    @Test void farDataIsReadyOnlyWhenEverythingTheColumnReadsIs() throws Exception {
        for (double[] place : new double[][] {{52.7, 5.6}, {49.1, 179.9995}}) {
            for (int level = 0; level <= FieldRules.LAST_FIELD_LEVEL; level++) {
                try (var world = cropland(place[0], place[1])) {
                    AtomicInteger read = new AtomicInteger();
                    world.generator.enableFields((south, west, north, east) -> {
                        read.incrementAndGet();
                        return (lat, lon) -> ROWED;
                    }, true);
                    int x = world.homeX >> 4 + level, z = world.homeZ >> 4 + level;
                    assertFalse(world.generator.farDataReady(level, x, z), "nothing is loaded yet");
                    for (long end = System.nanoTime() + 60_000_000_000L; !world.generator.farDataReady(level, x, z); Thread.sleep(5)) {
                        assertTrue(System.nanoTime() < end, "never ready");
                    }
                    int asked = read.get();
                    assertFalse(far(world, level).provisional);
                    assertEquals(asked, read.get(), "read more at level " + level + ", longitude " + place[1]);
                }
            }
        }
    }

    /** Loads what a square of blocks needs, then checks each of the columns given lies in a square that was loaded. */
    private static int assertReady(io.earthplatform.geography.globe.GlobeProjection grid, double west, double north, int size,
            Iterable<long[]> columns) throws InterruptedException {
        java.util.Set<String> loaded = java.util.concurrent.ConcurrentHashMap.newKeySet();
        FieldRules rules = new FieldRules((south, westmost, northmost, east) -> {
            loaded.add(Math.round(south / FieldRules.CELL) + " " + Math.round(westmost / FieldRules.CELL));
            return (lat, lon) -> FieldShapes.Hit.NONE;
        }, true, grid);
        for (long end = System.nanoTime() + 60_000_000_000L; !rules.ready(west, north, size); Thread.sleep(1)) {
            assertTrue(System.nanoTime() < end, "never ready");
        }
        for (long[] column : columns) {
            var point = grid.tryGeographic(column[0] + 0.5, column[1] + 0.5);
            if (point == null) continue;
            String key = (long) Math.floor(point.latitude() / FieldRules.CELL) + " " + (long) Math.floor(point.longitude() / FieldRules.CELL);
            assertTrue(loaded.contains(key), "square " + key + " under block " + column[0] + " " + column[1] + " of " + west + " " + north + " " + size);
        }
        return loaded.size();
    }

    @Test void readinessMissesNoSquareOfAFoldedWorld() throws Exception {
        var grid = new io.earthplatform.geography.globe.BteDymaxionProjection(1.0);
        // Where a corner of a square lying turned came in between samples 16 blocks apart: column, then block.
        long[][] places = {{167024, -321653, 2672403, -5146464}, {201883, -338236, 3230149, -5411747}, {195289, -331638, 3124654, -5306185}};
        for (long[] place : places) {
            assertReady(grid, place[0] * 16 - 16, place[1] * 16 - 16, 48, java.util.List.of(new long[] {place[2], place[3]}));
        }
    }

    @Test void readinessCoversEveryBlockOfTheSquare() throws Exception {
        var random = new java.util.Random(447);
        for (io.earthplatform.geography.globe.GlobeProjection grid : new io.earthplatform.geography.globe.GlobeProjection[] {
                GRID, new io.earthplatform.geography.globe.BteDymaxionProjection(1.0), new MercatorGrid(30)}) {
            for (int done = 0; done < 100;) {
                double[] block = grid.toBlock(random.nextDouble() * 110 - 55, random.nextDouble() * 360 - 180);
                int level = random.nextInt(FieldRules.LAST_FIELD_LEVEL + 1), size = (16 << level) + 32;
                long x0 = (long) Math.floor(block[0] / 16) * 16, z0 = (long) Math.floor(block[1] / 16) * 16;
                if (grid.tryGeographic(x0, z0) == null || grid.tryGeographic(x0 + size, z0 + size) == null) continue;
                var columns = new java.util.ArrayList<long[]>(size * size);
                for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) columns.add(new long[] {x0 + x, z0 + z});
                int squares = assertReady(grid, x0, z0, size, columns);
                if (grid.metresPerBlock() == 1) assertTrue(squares <= 25, "asked far too much: " + squares);
                done++;
            }
        }
    }

    @Test void readinessCoversASquarePartlyOffTheFoldedMapAndAsksNothingAtAPole() throws Exception {
        var grid = new io.earthplatform.geography.globe.BteDymaxionProjection(1.0);
        var random = new java.util.Random(75);
        for (int done = 0; done < 100;) {
            double[] on = grid.toBlock(random.nextDouble() * 140 - 70, random.nextDouble() * 360 - 180);
            double[] off = {on[0] + random.nextDouble() * 4_000_000 - 2_000_000, on[1] + random.nextDouble() * 4_000_000 - 2_000_000};
            if (grid.tryGeographic(off[0], off[1]) != null) continue;
            // Halving towards the edge of the map, then a square across it.
            for (int i = 0; i < 40; i++) {
                double[] middle = {(on[0] + off[0]) / 2, (on[1] + off[1]) / 2};
                if (grid.tryGeographic(middle[0], middle[1]) == null) off = middle;
                else on = middle;
            }
            int size = (16 << random.nextInt(FieldRules.LAST_FIELD_LEVEL + 1)) + 32;
            long x0 = (long) Math.floor(on[0]) - random.nextInt(size), z0 = (long) Math.floor(on[1]) - random.nextInt(size);
            var columns = new java.util.ArrayList<long[]>();
            for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) {
                var point = grid.tryGeographic(x0 + x + 0.5, z0 + z + 0.5);
                if (point != null && Math.abs(point.latitude()) <= 75) columns.add(new long[] {x0 + x, z0 + z});
            }
            if (columns.isEmpty()) continue;
            assertReady(grid, x0, z0, size, columns);
            done++;
        }
        double[] pole = grid.toBlock(86, 20);
        assertEquals(0, assertReady(grid, Math.floor(pole[0]), Math.floor(pole[1]), 48, List.of()));
    }

    @Test void whatAColumnIsMakingIsPutBackAndNeverTaken() {
        FieldRules rules = everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40);
        // A far column that lacked fields leaves nothing on the thread, inside another or after it.
        var outer = rules.beginFar();
        var inner = rules.beginFar();
        assertTrue(rules.goesWithout(new FieldRules.Missing("down")));
        assertTrue(rules.endFar(inner));
        assertFalse(rules.endFar(outer), "the inner column's lack is its own");
        assertFalse(rules.goesWithout(new FieldRules.Missing("down")), "no far column is being made");
        // Another column decided while this one is leaves this one's plot alone.
        Surface soil = rules.near(100, 200, () -> {
            Surface mine = plot(rules, 1);
            rules.near(101, 200, () -> mine);
            rules.decided(102, 200, () -> rules.cropland(102, 200, 11, 700, 0, false, 1, false, plains, () -> 0));
            rules.exact(() -> rules.cropland(5000, 5000, 11, 700, 0, false, 1, false, plains, () -> 0));
            return mine;
        });
        assertEquals(Blocks.FARMLAND, soil.top().getBlock());
        assertTrue(rules.known(100, 200).plant().is(Blocks.WHEAT));
        assertEquals(FieldRules.Plot.NONE, rules.known(101, 200), "nothing was decided for it");
    }

    @Test void treesAreAnsweredForAsOnAGreenWorldAndNoFieldIsAskedFor() throws Exception {
        try (var world = cropland(49.1, -0.25); var green = cropland(49.1, -0.25)) {
            AtomicInteger asked = new AtomicInteger();
            world.generator.enableFields((south, west, north, east) -> {
                asked.incrementAndGet();
                return wheat().area(south, west, north, east);
            }, true);
            world.generator.enableGreenFarmland();
            green.generator.enableGreenFarmland();
            int x0 = world.homeX & ~15, z0 = world.homeZ & ~15, wooded = 0;
            boolean[] was = new boolean[256];
            for (int i = 0; i < 256; i++) {
                was[i] = green.generator.wooded(x0 + (i & 15), z0 + (i >> 4));
                if (was[i]) wooded++;
            }
            assertTrue(wooded > 0, "a green world's cropland has its few trees");
            // Nothing in memory, on the server thread and off it.
            for (String name : new String[] {"Server thread", "worker"}) {
                Throwable[] thrown = new Throwable[1];
                Thread thread = new Thread(() -> {
                    try {
                        for (int i = 0; i < 256; i++) assertEquals(was[i], world.generator.wooded(x0 + (i & 15), z0 + (i >> 4)));
                    } catch (Throwable failure) { thrown[0] = failure; }
                }, name);
                thread.start();
                thread.join();
                assertNull(thrown[0], name);
            }
            assertEquals(0, asked.get(), "no field square asked for");
            // With the column and its fields in memory.
            world.generator.generate(x0 >> 4, 40 >> 4, z0 >> 4);
            assertTrue(asked.get() > 0);
            for (int i = 0; i < 256; i++) assertEquals(was[i], world.generator.wooded(x0 + (i & 15), z0 + (i >> 4)));
        }
    }

    /**
     * An edited flat field loses or keeps its far voxel exactly where an edited flat meadow does: the voxel needs a
     * quarter of its blocks, whatever they are.
     */
    @Test void anEditedFieldKeepsItsFarVoxelWhereBareGrassWould() throws Exception {
        var downsample = Class.forName("io.earthplatform.minecraft.cubic.far.FarServer")
                .getDeclaredMethod("downsample", LevelChunkSection.class, int.class, int.class, int.class, int.class);
        downsample.setAccessible(true);
        FieldRules.Plot wheat = decided(everywhere(NORMANDY, id(FieldRules.Crop.RIPE), 40), 100, 200);
        for (int height = 0; height < 16; height++) {
            LevelChunkSection grass = section(), field = section();
            for (int i = 0; i < 256; i++) for (int y = 0; y <= height; y++) {
                grass.setBlockState(i & 15, y, i >> 4, Blocks.GRASS_BLOCK.defaultBlockState(), false);
                field.setBlockState(i & 15, y, i >> 4, (y < height ? Blocks.DIRT : Blocks.FARMLAND).defaultBlockState(), false);
            }
            if (height < 15) for (int i = 0; i < 256; i++) field.setBlockState(i & 15, height + 1, i >> 4, Blocks.WHEAT.defaultBlockState(), false);
            int at = height;
            for (int i = 0; i < 256; i++) FieldRules.saved(field, i, at, () -> wheat, () -> Blocks.BAMBOO_BLOCK.defaultBlockState());
            boolean meadow = !((BlockState) downsample.invoke(null, grass, 0, 0, 0, 16)).isAir();
            BlockState seen = (BlockState) downsample.invoke(null, field, 0, 0, 0, 16);
            assertEquals(meadow, !seen.isAir(), "ground at " + height);
            if (meadow && height > 7) assertTrue(seen.is(Blocks.OAK_PLANKS) || seen.is(Blocks.DIRT), height + ": " + seen);
            // Up close, each block of the field's top is its crop's colour.
            assertTrue(field.getBlockState(0, height, 0).is(Blocks.OAK_PLANKS), "ground at " + height);
        }
    }

    /** A world with fields makes every surface a green world makes, except where the data has a field. */
    /** Where mapped fields run up to a cliff: crops on the level ground, and the cliff's rock as relief v3 draws it without fields, near and far. */
    @Test void fieldsLeaveACliffsRockAlone() throws Exception {
        // Level ground, then a face of about 70 degrees.
        try (var world = new EarthShorelineTest.SyntheticWorld(biomes, 49.1, -0.25, (dx, dz) -> 900 - 2.75 * Math.clamp(dx, 0, 300), (dx, dz) -> 40)) {
            EarthGenerator[] both = new EarthGenerator[2];
            for (int i = 0; i < 2; i++) {
                both[i] = new EarthGenerator(1234L, biomes, EarthSettings.at(49.1, -0.25), world.tiles, world.cover, null, null);
                both[i].enableAlpineFaces();
                both[i].data(null, true, true);
                both[i].enableReliefV3();
            }
            both[0].enableFields(wheat(), true);
            int crops = 0, sheer = 0;
            for (int dx = -200; dx < 290; dx += 3) for (int dz = 0; dz < 40; dz += 5) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                if (dx > -40 && dx < 20) continue;
                int slope = Math.abs(both[0].surfaceY(x + 1, z) - both[0].surfaceY(x - 1, z)) + Math.abs(both[0].surfaceY(x, z + 1) - both[0].surfaceY(x, z - 1));
                var with = both[0].nearSurface(x, z, both[0].surfaceY(x, z), both[0].waterY(x, z), slope);
                var without = both[1].nearSurface(x, z, both[1].surfaceY(x, z), both[1].waterY(x, z), slope);
                if (dx < 0) { if (with.top().is(Blocks.FARMLAND)) crops++; }
                else {
                    if (without.under().is(Blocks.DIRT) && slope <= FieldRules.STEEPEST) continue;
                    if (!without.under().is(Blocks.DIRT)) sheer++;
                    assertEquals(without, with, "near, at " + dx + " " + dz);
                }
            }
            assertTrue(crops > 300 && sheer > 300, crops + " crops, " + sheer + " of rock on the face");
            int rock = 0;
            for (int level = 0; level <= 3; level++) {
                var with = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                var without = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                int cx = world.homeX + 140 >> 4 + level, cz = world.homeZ >> 4 + level;
                both[0].farColumnCompact(level, cx, cz, with);
                both[1].farColumnCompact(level, cx, cz, without);
                for (int cell = 0; cell < 256; cell++) {
                    int x = (cx * 16 + (cell & 15) << level) - world.homeX;
                    if (x < 20 || x > 290 - (1 << level)) continue;
                    int top = without.packet.top(cell, s -> !s.isAir());
                    assertEquals(top, with.packet.top(cell, s -> !s.isAir()));
                    if (without.packet.block(cell & 15, top - 1, cell >> 4).is(Blocks.DIRT)) continue;
                    rock++;
                    for (int y = top; y > top - 4; y--)
                        assertEquals(without.packet.block(cell & 15, y, cell >> 4), with.packet.block(cell & 15, y, cell >> 4), "level " + level + " at " + x);
                }
            }
            assertTrue(rock > 300, rock + " far columns of rock");
        }
    }

    @Test void onlyFieldsOnCroplandChange() {
        EarthGenerator green = generator(), fields = generator(), empty = generator();
        green.enableGreenFarmland();
        fields.enableGreenFarmland();
        empty.enableGreenFarmland();
        fields.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(id(FieldRules.Crop.RIPE), NORMANDY, 40), true);
        empty.enableFields((south, west, north, east) -> (lat, lon) -> FieldShapes.Hit.NONE, true);
        assertFalse(green.fields());
        assertEquals("farmland=" + EarthGenerator.FARMLAND_FIELDS, fields.farFingerprint());
        assertFalse(green.farFingerprint().contains("farmland"));
        assertFalse(green.credits().contains("Fields of The World"));
        assertTrue(fields.credits().contains(FieldShapes.ATTRIBUTION));
        int[] codes = {10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100};
        int changed = 0;
        for (ClimateZone zone : ClimateZone.values()) for (int code : codes) for (int i = 0; i < 20; i++) {
            int x = i * 977 - 15000, z = i * 1301 + 4000, y = green.seaLevel() + 40 + i * 3;
            int roll = i * 7 % 100;
            var local = new EarthGenerator.Local(zone, 14.0, 22.0, 650, io.earthplatform.geography.globe.ClimateSource.ET);
            Surface was = green.covered(code, x, z, y, local, 0.1, roll, 0, 1);
            assertEquals(was, empty.rules().reading(() -> empty.covered(code, x, z, y, local, 0.1, roll, 0, 1)), "no field, no change");
            Surface now = fields.rules().reading(() -> fields.covered(code, x, z, y, local, 0.1, roll, 0, 1));
            if (code != 40 && code != 30) assertEquals(was, now, "only cropland has crops: " + code);
            else if (code == 30) assertEquals(was.top(), now.top(), "pasture keeps its ground");
            else if (!java.util.Objects.equals(was, now)) {
                // Farmland, or one of the field's wheel tracks.
                if (!now.top().is(Blocks.DIRT_PATH)) assertEquals(Blocks.FARMLAND, now.top().getBlock());
                changed++;
            }
        }
        assertTrue(changed > 50, "the sweep must reach fields: " + changed);
    }

    private static com.sun.net.httpserver.HttpServer server;
    private static io.earthplatform.geography.globe.TerrariumTileSource tiles;
    private static io.earthplatform.geography.globe.WorldCoverSource cover;

    /** Flat ground at the sea's level and no land cover, from a server on this machine. */
    @BeforeAll static void serve() throws java.io.IOException {
        var flat = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) flat.setRGB(x, y, 128 << 16);
        var png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(flat, "png", png);
        byte[] bytes = png.toByteArray();
        server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tiles/", exchange -> {
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.createContext("/cover/", exchange -> { exchange.sendResponseHeaders(404, -1); exchange.close(); });
        server.start();
        var base = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        tiles = new io.earthplatform.geography.globe.TerrariumTileSource(base.resolve("/tiles/"), null, true, 16, 2, java.time.Duration.ofSeconds(5));
        cover = new io.earthplatform.geography.globe.WorldCoverSource(base.resolve("/cover/"), null, true, 16, 2, java.time.Duration.ofSeconds(5));
    }

    @AfterAll static void stop() {
        if (cover != null) cover.close();
        if (tiles != null) tiles.close();
        if (server != null) server.stop(0);
    }

    private static EarthGenerator generator() {
        return new EarthGenerator(1234L, biomes, EarthSettings.at(0, 0), tiles, cover, null, null);
    }

    private static LevelChunkSection section() {
        PalettedContainer<BlockState> states = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(),
                PalettedContainer.Strategy.SECTION_STATES);
        PalettedContainerRO<Holder<Biome>> biome = new PalettedContainer<>(biomes.asHolderIdMap(), plains,
                PalettedContainer.Strategy.SECTION_BIOMES);
        return new LevelChunkSection(states, biome);
    }
}
