package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.FieldShapes;
import java.util.HashMap;
import java.util.function.DoubleBinaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A real field follows the slope of its hillside, not of one block step. */
class FieldSlopeTest {
    private static final String NORMANDY = "30UYV_0_0-35518";
    /** Blocks across the square looked at, in whole chunks. */
    private static final int SIDE = 32;
    private static net.minecraft.core.Registry<Biome> biomes;

    @BeforeAll static void boot() throws java.io.IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var lookup = VanillaRegistries.createLookup();
        lookup.lookupOrThrow(Registries.BIOME).listElements()
                .forEach(holder -> registry.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        try (var in = FieldSlopeTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            Biome lake = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup), json).getOrThrow();
            registry.register(net.minecraft.resources.ResourceKey.create(Registries.BIOME,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")), lake, RegistrationInfo.BUILT_IN);
        }
        biomes = registry;
    }

    /** Cropland everywhere, in one wheat field with no edge in sight, over ground of this shape. */
    private static EarthShorelineTest.SyntheticWorld wheat(DoubleBinaryOperator elevation) throws java.io.IOException {
        return wheat(EarthSettings.at(49.1, -0.25), elevation);
    }

    private static EarthShorelineTest.SyntheticWorld wheat(EarthSettings settings, DoubleBinaryOperator elevation) throws java.io.IOException {
        var world = new EarthShorelineTest.SyntheticWorld(biomes, settings, elevation, (dx, dz) -> 40);
        long id = 0;
        while (FieldRules.Region.BOCAGE.crop(id) != FieldRules.Crop.RIPE || FieldRules.Region.BOCAGE.bound(id) != FieldRules.Bound.NONE) id++;
        long ripe = id;
        world.generator.enableFields((south, west, north, east) -> (lat, lon) -> new FieldShapes.Hit(ripe, NORMANDY, 40), true);
        return world;
    }

    /** Which columns of the square of chunks at home are farmland, as their generated cubes show. */
    private static boolean[][] farmland(EarthShorelineTest.SyntheticWorld world) {
        boolean[][] field = new boolean[SIDE][SIDE];
        var cubes = new HashMap<net.minecraft.core.Vec3i, LevelChunkSection>();
        int cx0 = world.homeX >> 4, cz0 = world.homeZ >> 4;
        for (int dz = 0; dz < SIDE; dz++) for (int dx = 0; dx < SIDE; dx++) {
            int x = (cx0 << 4) + dx, z = (cz0 << 4) + dz, y = world.generator.surfaceY(x, z);
            var at = new net.minecraft.core.Vec3i(x >> 4, y >> 4, z >> 4);
            var cube = cubes.computeIfAbsent(at, c -> world.generator.generate(c.getX(), c.getY(), c.getZ()));
            // A field's tracks, and the straw along its steps, are its ground as much as its farmland.
            var ground = cube.getBlockState(x & 15, y & 15, z & 15);
            field[dz][dx] = ground.is(Blocks.FARMLAND) || ground.is(Blocks.DIRT_PATH) || ground.is(Blocks.STRIPPED_OAK_WOOD)
                    || ground.is(Blocks.OAK_PLANKS);
        }
        return field;
    }

    private static int count(boolean[][] field, boolean lone) {
        int found = 0;
        for (int z = 1; z < SIDE - 1; z++) for (int x = 1; x < SIDE - 1; x++) {
            if (field[z][x] && (!lone || !field[z][x - 1] && !field[z][x + 1] && !field[z - 1][x] && !field[z + 1][x])) found++;
        }
        return found;
    }

    private static final int INSIDE = (SIDE - 2) * (SIDE - 2);

    /** Ground rising along x at about 60 degrees, in ledges four blocks wide, for as far as is looked at and beyond. */
    private static final DoubleBinaryOperator FACE = (dx, dz) -> 40 + 7 * Math.floorDiv((int) Math.floor(dx) + 64, 4);

    @Test void noFieldColumnsStandAloneOnASteepFace() throws Exception {
        try (var world = wheat(FACE)) {
            boolean[][] field = farmland(world);
            assertEquals(0, count(field, true), "lone farmland blocks, of " + count(field, false) + " farmland on the face");
            assertEquals(0, count(field, false), "no farmland on a face of 60 degrees");
        }
    }

    /** About 50 degrees: the same along x. */
    private static final DoubleBinaryOperator BANK = (dx, dz) -> 40 + Math.floor((dx + 96) * 1.19);

    /**
     * A block is a metre up and across wherever the world was started, so the steepest hillside a field lies on is the
     * same at every home, and in either projection.
     */
    @Test void theSteepestHillsideFarmedIsTheSameWhereverTheWorldWasStarted() throws Exception {
        for (var home : new EarthSettings[] {EarthSettings.at(0.1, 37.3), EarthSettings.at(60.2, 24.9),
                EarthSettings.at(49.1, -0.25, io.earthplatform.geography.globe.BteDymaxionProjection.PROJECTION_ID)}) {
            String where = home.latitude() + " " + home.projection();
            for (var face : new DoubleBinaryOperator[] {FACE, BANK}) {
                try (var world = wheat(home, face)) {
                    assertEquals(0, count(farmland(world), false), "farmland on a face of " + (face == FACE ? 60 : 50) + " degrees at " + where);
                }
            }
            // About 36 degrees, farmed everywhere: the ground looked at is ground that grows fields.
            try (var world = wheat(home, (dx, dz) -> 40 + 2 * Math.floorDiv((int) Math.floor(dx) + 96, 3))) {
                assertEquals(INSIDE, count(farmland(world), false), "no holes in a field on a hillside at " + where);
            }
        }
    }

    @Test void aFieldOnAHillsideHasNoHolesWhereAStepIsTwoBlocks() throws Exception {
        // About 36 degrees: two blocks up every three along x, and one every four along z.
        try (var world = wheat((dx, dz) -> 40 + 2 * Math.floorDiv((int) Math.floor(dx) + 96, 3) + Math.floorDiv((int) Math.floor(dz) + 96, 4))) {
            assertEquals(INSIDE, count(farmland(world), false));
        }
    }

    @Test void aFieldOnAGentleSlopeHasNoHolesWhereAStepIsTwoBlocks() throws Exception {
        try (var world = wheat((dx, dz) -> 40 + 2 * Math.floorDiv((int) Math.floor(dx) + 96, 9) + 2 * Math.floorDiv((int) Math.floor(dz) + 96, 13))) {
            assertEquals(INSIDE, count(farmland(world), false));
        }
    }

    /**
     * Up close a wheat field's steps beside its tracks are straw. From far off every column is the field's far block or a
     * track, so that no line of another colour follows a step.
     */
    @Test void noStepOfAWheatFieldShowsFromFarOff() throws Exception {
        try (var world = wheat((dx, dz) -> 40 + 2 * Math.floorDiv((int) Math.floor(dx) + 96, 3) + Math.floorDiv((int) Math.floor(dz) + 96, 4))) {
            assertEquals(INSIDE, count(farmland(world), false));
            int cx0 = world.homeX >> 4, cz0 = world.homeZ >> 4, straw = 0;
            var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
            for (int cz = cz0; cz < cz0 + SIDE / 16; cz++) for (int cx = cx0; cx < cx0 + SIDE / 16; cx++) {
                column.sections.clear();
                column.packet = null;
                world.generator.farColumn(0, cx, cz, column);
                for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
                    int x = (cx << 4) + dx, z = (cz << 4) + dz, y = world.generator.surfaceY(x, z);
                    var near = world.generator.generate(cx, y >> 4, cz).getBlockState(dx, y & 15, dz);
                    if (near.is(Blocks.STRIPPED_OAK_WOOD)) straw++;
                    var far = column.sections.get((y >> 4) - column.bottom).getBlockState(dx, y & 15, dz);
                    assertTrue(far.is(Blocks.OAK_PLANKS) || far.is(Blocks.DIRT_PATH), far + " at " + x + " " + z + ", near " + near);
                }
            }
            assertTrue(straw > 0, "the slope has steps beside a track");
        }
    }

    @Test void everyLevelJudgesTheSlopeTheSame() throws Exception {
        try (var face = wheat(FACE); var hill = wheat((dx, dz) -> 40 + 2 * Math.floorDiv((int) Math.floor(dx) + 96, 3))) {
            for (var world : new EarthShorelineTest.SyntheticWorld[] {face, hill}) {
                boolean farmed = world == hill;
                for (int level = 0; level <= FieldRules.LAST_FIELD_LEVEL; level++) {
                    // Whatever step the level's own voxels make: none, two, three or five blocks.
                    for (int slope : new int[] {0, 2, 3, 5}) {
                        for (int dx = 0; dx < 24; dx++) {
                            int x = world.homeX + dx, z = world.homeZ, y = world.generator.surfaceY(x, z);
                            var top = world.generator.farSurface(level, x, z, y, io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY, slope).top();
                            // Up close a wheat field also has its wheel tracks, and straw along its steps.
                            boolean field = top.is(Blocks.OAK_PLANKS) || level == 0 && (top.is(Blocks.DIRT_PATH) || top.is(Blocks.STRIPPED_OAK_WOOD));
                            if (field != farmed) {
                                assertTrue(false, (farmed ? "hillside" : "face") + " level " + level + " slope " + slope + " x " + dx + ": " + top);
                            }
                        }
                    }
                }
            }
        }
    }
}
