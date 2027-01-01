package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Relief v3's glaciers and summer-dry soil: the rules alone, and a whole generator on a synthetic glacier. */
class MountainGroundTest {
    private static final Set<Block> BLUE = Set.of(Blocks.PACKED_ICE, Blocks.BLUE_ICE), ROCK = Set.of(Blocks.ANDESITE, Blocks.GRAVEL, Blocks.TUFF);
    /** Mean colours of the blocks' top textures (grass as in a dry biome). */
    private static final Map<Block, int[]> COLOUR = Map.of(Blocks.SNOW_BLOCK, new int[] {249, 254, 254}, Blocks.CALCITE, new int[] {223, 224, 220},
            Blocks.DIORITE, new int[] {188, 188, 188}, Blocks.PACKED_ICE, new int[] {141, 180, 250}, Blocks.BLUE_ICE, new int[] {116, 168, 253},
            Blocks.ANDESITE, new int[] {136, 136, 136}, Blocks.GRAVEL, new int[] {131, 127, 126}, Blocks.TUFF, new int[] {108, 109, 102},
            Blocks.COARSE_DIRT, new int[] {119, 85, 59}, Blocks.GRASS_BLOCK, new int[] {120, 125, 65});
    private static final int HALF = 400;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** A tongue of ice 800 blocks wide that falls to the east between rock walls. */
    private static EarthShorelineTest.SyntheticWorld world(double latitude, double longitude) throws Exception {
        var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude,
                (dx, dz) -> 2600 - 0.12 * dx + 0.8 * Math.max(0, Math.abs(dz) - HALF),
                (dx, dz) -> Math.abs(dz) < HALF ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE);
        world.generator.enableAlpineFaces();
        world.generator.enableReliefV3();
        return world;
    }

    private static Surface at(EarthShorelineTest.SyntheticWorld world, int dx, int dz, int y, int voxel) {
        return world.generator.surface(world.homeX + dx, world.homeZ + dz, y, EarthGenerator.DRY, 0, voxel, null);
    }

    private static double share(EarthShorelineTest.SyntheticWorld world, int y, int reach, Set<Block> blocks) {
        int hits = 0, all = 0;
        for (int dz = -reach; dz < reach; dz += 5) for (int dx = -500; dx < 500; dx += 7, all++)
            if (blocks.contains(at(world, dx, dz, y, 1).top().getBlock())) hits++;
        return (double) hits / all;
    }

    /** The highest ground, in steps of 50, with next to no snow left on the ice. */
    private static int bare(EarthShorelineTest.SyntheticWorld world) {
        for (int y = EarthGenerator.SEA + 4500; y > EarthGenerator.SEA; y -= 50) if (share(world, y, 200, Set.of(Blocks.SNOW_BLOCK)) < 0.002) return y;
        throw new AssertionError("no bare ice at any height");
    }

    @Test void snowAboveTheLineAndPaleIceWithLittleBlueBelowIt() throws Exception {
        try (var world = world(46, 8)) {
            assertEquals(1, share(world, EarthGenerator.SEA + 4500, 300, Set.of(Blocks.SNOW_BLOCK)), "all snow high up");
            int bare = bare(world);
            double last = 1;
            for (int y = bare + 1000; y >= bare; y -= 100) {
                double snow = share(world, y, 200, Set.of(Blocks.SNOW_BLOCK));
                assertTrue(snow <= last + 0.02, "less snow lower down");
                last = snow;
            }
            double blue = share(world, bare, 200, BLUE), pale = share(world, bare, 200, Set.of(Blocks.CALCITE, Blocks.DIORITE));
            assertTrue(blue < 0.02, "blue on gently sloping ice " + blue);
            assertTrue(pale > 0.75, "pale and grey ice " + pale);
            // The bare ice's biome has no snowfall, which would lie on it near and cover it far.
            for (int dx = 0; dx < 200; dx++) {
                Surface s = at(world, dx, 0, bare, 1);
                if (!s.top().is(Blocks.SNOW_BLOCK)) assertTrue(s.biome().value().getBaseTemperature() >= 0.15);
            }
            world.generator.enableReliefV2();
            assertTrue(share(world, bare, 200, BLUE) > 0.5, "the pinned old rule is as blue as it was");
        }
    }

    /** Blue cracks a block or two wide were bright flecks along every steep glacier edge. */
    @Test void crevassesOnSteepIceAreGreyAtEveryVoxel() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 2600 - 0.5 * dx, (dx, dz) -> WorldCoverSource.SNOW_AND_ICE)) {
            world.generator.enableAlpineFaces();
            world.generator.enableReliefV3();
            int cracks = 0, all = 0;
            for (int dz = -200; dz < 200; dz += 5) for (int dx = -500; dx < 500; dx += 7, all++) {
                var top = MountainGround.cracksAndSnow(noise(), world.homeX + dx, world.homeZ + dz, 1, 0, 0.5, 1, 1);
                if (top == null) continue;
                assertTrue(top.is(Blocks.DIORITE) || top.is(Blocks.SNOW_BLOCK), () -> "a crack of " + top);
                if (top.is(Blocks.DIORITE)) cracks++;
            }
            assertTrue(cracks > 0.01 * all && cracks < 0.15 * all, "crevasses in an icefall " + cracks + " of " + all);
            for (int voxel : new int[] {1, 2, 4, 8, 32}) for (int dx = -40; dx < 40; dx++) for (int dz = -40; dz < 40; dz++)
                assertFalse(BLUE.contains(at(world, dx * voxel, dz * voxel, 700, voxel).top().getBlock()), "blue at voxel " + voxel);
        }
    }

    /** Rock faces falling to the east at a slope, on ground the map shows as bare. */
    private static EarthShorelineTest.SyntheticWorld bareFace(double latitude, double longitude) throws Exception {
        var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, (dx, dz) -> 2600 - 1.5 * dx, (dx, dz) -> WorldCoverSource.BARE);
        world.generator.enableAlpineFaces();
        world.generator.data(null, true, true);
        world.generator.enableReliefV3();
        return world;
    }

    /** The rock map gives one class to a whole river basin, plains and valley floors too. */
    @Test void levelLimestoneGroundStaysAsItWas() throws Exception {
        for (double[] place : new double[][] {{33.75, 89.75, 5000}, {37.25, 32.25, 2000}, {72.25, -89.75, 200}}) {
            assertEquals(EarthMaps.CARBONATE, EarthMaps.get().rock(place[0], place[1]));
            for (double slope : new double[] {0, 0.15}) try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, place[0], place[1],
                    (dx, dz) -> place[2] - slope * dx, (dx, dz) -> WorldCoverSource.BARE)) {
                world.generator.enableAlpineFaces();
                world.generator.data(null, true, true);
                int y = EarthGenerator.SEA + (int) place[2];
                for (int voxel : new int[] {1, 4, 16}) {
                    var seen = new java.util.ArrayList<java.util.List<Surface>>();
                    for (boolean v3 : new boolean[] {false, true}) {
                        if (v3) world.generator.enableReliefV3(); else world.generator.enableReliefV2();
                        var ground = new java.util.ArrayList<Surface>();
                        for (int dz = 0; dz < 50; dz++) for (int dx = 0; dx < 50; dx++)
                            ground.add(world.generator.surface(world.homeX + dx * 3 * voxel, world.homeZ + dz * 3 * voxel, y, EarthGenerator.DRY, 0, voxel, null));
                        seen.add(ground);
                    }
                    assertEquals(seen.get(0), seen.get(1), place[0] + " at slope " + slope + ", voxel " + voxel);
                }
            }
        }
    }

    /** Dry limestone is capped with calcite in level beds, which on a sheer face are the plainest stripes of all. */
    @Test void sheerDryLimestoneWearsNoCalciteCaps() throws Exception {
        for (int mean : new int[] {2751, 2851}) {
            var chelsa = EarthForestPlacementTest.chelsa(mean, mean + 100, 3000, ClimateSource.ET);
            try (var world = bareFace(37.75, 43.25);
                 var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
                EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(37.75, 43.25), world.tiles, world.cover, climate, null);
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                int[] calcite = new int[2];
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                    for (int dy = 0; dy < 80; dy++) for (int dz = 0; dz < 40; dz++) {
                        Surface s = earth.surface(world.homeX + dy, world.homeZ + 5 * dz, EarthGenerator.SEA + 1800 + dy, EarthGenerator.DRY, 12, 1, null);
                        if (s.top().is(Blocks.CALCITE) && !s.under().is(Blocks.CALCITE)) calcite[pass]++;
                        if (pass == 1 && s.under().is(Blocks.STONE)) assertFalse(s.top().is(Blocks.CALCITE) || s.top().is(Blocks.DIORITE), () -> "capped by " + s.top());
                    }
                }
                assertTrue(calcite[0] > 50, "v2 has the caps, or this proves nothing: " + calcite[0]);
                assertEquals(0, calcite[1]);
            } finally { chelsa.stop(0); }
        }
    }

    /** Of every rock class: a face is the rock its top shows, or stone under stone. */
    @Test void sheerDryWallsAreOneRockFromTopToFoot() throws Exception {
        for (int rock : new int[] {EarthMaps.SILICICLASTIC, EarthMaps.MIXED_SEDIMENTARY, EarthMaps.BASIC_PLUTONIC}) {
            double[] at = null;
            for (double lat = 30.25; at == null && lat < 60; lat += 0.5) for (double lon = 60.25; at == null && lon < 120; lon += 0.5)
                if (EarthMaps.get().rock(lat, lon) == rock) at = new double[] {lat, lon};
            assertTrue(at != null, "no place of class " + rock);
            var chelsa = EarthForestPlacementTest.chelsa(2751, 2851, 3000, ClimateSource.ET);
            try (var world = bareFace(at[0], at[1]);
                 var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
                EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null);
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                for (int voxel : new int[] {1, 8}) {
                    int capped = 0, own = 0;
                    for (boolean v3 : new boolean[] {false, true}) {
                        if (v3) earth.enableReliefV3(); else earth.enableReliefV2();
                        for (int dy = 0; dy < 80; dy++) for (int dz = 0; dz < 40; dz++) {
                            Surface s = earth.surface(world.homeX + dy, world.homeZ + 5 * voxel * dz, EarthGenerator.SEA + 1800 + dy, EarthGenerator.DRY, 12, voxel, null);
                            boolean cap = s.under().is(Blocks.STONE) && (s.top().is(Blocks.SANDSTONE) || s.top().is(Blocks.TERRACOTTA) || s.top().is(Blocks.SMOOTH_BASALT));
                            if (!v3) { if (cap) capped++; continue; }
                            assertFalse(cap, () -> "class " + rock + ": " + s.top() + " over " + s.under());
                            if (s.top().is(Blocks.SANDSTONE) || s.top().is(Blocks.TERRACOTTA) || s.top().is(Blocks.SMOOTH_BASALT)) { own++; assertEquals(s.top(), s.under()); }
                        }
                    }
                    System.out.println("sheer dry wall, class " + rock + ", voxel " + voxel + ": v2 capped " + capped + ", v3 capped 0, its own rock to the foot " + own);
                    assertTrue(capped > 200, "v2 has the caps, or this proves nothing: class " + rock + ", " + capped);
                    assertTrue(own > (rock == EarthMaps.BASIC_PLUTONIC ? 2200 : 200), "class " + rock + " keeps its own rock: " + own);
                }
            } finally { chelsa.stop(0); }
        }
    }

    /** Snow, pale ice and crevasses over packed ice showed it bright blue down every step. */
    @Test void noBlueShowsDownTheStepsOfAGlacier() throws Exception {
        try (var world = world(46, 8)) {
            for (int y : new int[] {bare(world), EarthGenerator.SEA + 4500}) for (int steps : new int[] {1, 2, 4, 8}) for (int voxel : new int[] {1, 2, 4})
                for (int dx = -300; dx < 300; dx += 7) for (int dz = -200; dz < 200; dz += 9) {
                    Surface s = world.generator.surface(world.homeX + dx, world.homeZ + dz, y, EarthGenerator.DRY, steps, voxel, null);
                    assertFalse(BLUE.contains(s.top().getBlock()) || BLUE.contains(s.under().getBlock()), () -> "blue under " + s.top());
                }
        }
    }

    private static java.util.Map<Block, Integer> tops(EarthShorelineTest.SyntheticWorld world, int y, int slope, int voxel) {
        java.util.Map<Block, Integer> tops = new java.util.HashMap<>();
        for (int dz = 0; dz < 60; dz++) for (int dx = 0; dx < 60; dx++)
            tops.merge(world.generator.surface(world.homeX + dx * 3 * voxel, world.homeZ + dz * 3 * voxel, y, EarthGenerator.DRY, slope, voxel, null).top().getBlock(), 1, Integer::sum);
        return tops;
    }

    @Test void aSheerFaceWearsNoCapOfPaleOrDarkRock() throws Exception {
        try (var world = bareFace(37.7459, -119.5332)) {
            int y = EarthGenerator.SEA + 2500;
            for (int voxel : new int[] {1, 2, 4, 8}) {
                // A top of any other rock than what the face shows under it is a cap. Granite's pale walls are one rock all the way down.
                var sheer = new java.util.HashMap<Block, Integer>();
                for (int dz = 0; dz < 60; dz++) for (int dx = 0; dx < 60; dx++) {
                    Surface s = world.generator.surface(world.homeX + dx * 3 * voxel, world.homeZ + dz * 3 * voxel, y, EarthGenerator.DRY, 12, voxel, null);
                    sheer.merge(s.top().getBlock(), 1, Integer::sum);
                    assertSame(s.top(), s.under(), "a cap at voxel " + voxel);
                    assertTrue(s.top().is(Blocks.STONE) || world.generator.cliffRock(s.under()) || s.top().is(Blocks.ANDESITE), s.top() + " shows down a face");
                }
                assertFalse(sheer.containsKey(Blocks.TUFF), "sheer at voxel " + voxel + ": " + sheer);
                assertTrue(sheer.getOrDefault(Blocks.DIORITE, 0) + sheer.getOrDefault(Blocks.CALCITE, 0) > 1000, "sheer at voxel " + voxel + ": " + sheer);
                var slab = tops(world, y, 3, voxel);
                assertTrue(slab.getOrDefault(Blocks.DIORITE, 0) > 300, "a granite slab stays pale: " + slab);
            }
            world.generator.enableReliefV2();
            assertTrue(tops(world, y, 12, 1).getOrDefault(Blocks.DIORITE, 0) > 300, "the pinned old rule keeps its caps");
        }
    }

    @Test void highLimestoneIsPaleNearAndFarAndInV3Alone() throws Exception {
        try (var world = bareFace(46.38, 12.05)) {
            assertEquals(EarthMaps.CARBONATE, EarthMaps.get().rock(46.38, 12.05));
            Set<Block> pale = Set.of(Blocks.DIORITE, Blocks.CALCITE);
            int y = EarthGenerator.SEA + 2500;
            for (int voxel : new int[] {1, 4, 8}) {
                for (int slope : new int[] {1, 3}) {
                    var slab = tops(world, y, slope, voxel);
                    assertTrue(slab.entrySet().stream().filter(e -> pale.contains(e.getKey())).mapToInt(java.util.Map.Entry::getValue).sum() > 2400, "slope " + slope + ", voxel " + voxel + ": " + slab);
                }
                // A sheer wall is one rock from top to foot, near and far: pale enough to stay so where the game shades it, in broad stretches weathered grey, with a few darker streaks.
                for (int slope : new int[] {MountainGround.SHEER, 7, 12}) {
                    int calcite = 0, diorite = 0, stone = 0;
                    for (int dz = 0; dz < 60; dz++) for (int dx = 0; dx < 60; dx++) {
                        Surface s = world.generator.surface(world.homeX + 3 * dx * voxel, world.homeZ + 3 * dz * voxel, y, EarthGenerator.DRY, slope, voxel, null);
                        assertEquals(s.top(), s.under(), "side at voxel " + voxel + ", slope " + slope);
                        assertTrue(s.under().is(Blocks.STONE) || world.generator.cliffRock(s.under()), "drawn to the foot: " + s.under());
                        if (s.top().is(Blocks.CALCITE)) calcite++; else if (s.top().is(Blocks.DIORITE)) diorite++; else if (s.top().is(Blocks.STONE)) stone++;
                    }
                    String seen = "voxel " + voxel + ", slope " + slope + ": calcite " + calcite + ", diorite " + diorite + ", stone " + stone;
                    assertEquals(3600, calcite + diorite + stone, seen);
                    assertTrue(calcite > 1800 && calcite + diorite > 2700 && stone < 900, seen);
                    // A streak is about a voxel wide at four blocks, and there is none where it would only speckle.
                    if (voxel < 4) assertTrue(stone > 50, seen); else if (voxel >= 8) assertEquals(0, stone, seen);
                }
                for (int dx = 0; dx < 200; dx++) {
                    Surface s = world.generator.surface(world.homeX + dx * voxel, world.homeZ, y, EarthGenerator.DRY, 3, voxel, null);
                    if (pale.contains(s.top().getBlock())) assertSame(s.top(), s.under(), "pale under its top");
                }
            }
            world.generator.enableReliefV2();
            var old = tops(world, y, 3, 1);
            assertFalse(old.containsKey(Blocks.CALCITE), "v2 " + old);
        }
        // The same rule on the class the map gives other rock leaves it alone.
        try (var world = bareFace(46.61, 12.30)) {
            var other = tops(world, EarthGenerator.SEA + 2500, 3, 1);
            assertFalse(other.containsKey(Blocks.CALCITE), "metamorphic " + other);
        }
    }

    /** The blocks a cliff shows four and more below its rim: cubes as they are played in, far voxels of every size and the quick stand-in. */
    @Test void wallsAreTheirOwnRockToTheFootNearFarAndInThePreview() throws Exception {
        double[] basalt = null;
        for (double lat = 45.25; basalt == null && lat < 48; lat += 0.25) for (double lon = -121.75; basalt == null && lon < -117; lon += 0.25)
            if (EarthMaps.get().rock(lat, lon) == EarthMaps.BASIC_VOLCANIC) basalt = new double[] {lat, lon};
        assertTrue(basalt != null);
        for (boolean lime : new boolean[] {true, false}) {
            double[] at = lime ? new double[] {46.38, 12.05} : basalt;
            Block own = lime ? Blocks.CALCITE : Blocks.SMOOTH_BASALT;
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], (dx, dz) -> 3000 - 5 * dx, (dx, dz) -> WorldCoverSource.BARE)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                earth.enableReliefV3();
                for (int level = 0; level <= 3; level++) for (boolean preview : new boolean[] {false, true}) {
                    FarColumn column = new FarColumn();
                    if (preview) earth.farPreview(level, world.homeX >> 4 + level, world.homeZ >> 4 + level, column);
                    else earth.farColumnCompact(level, world.homeX >> 4 + level, world.homeZ >> 4 + level, column);
                    int rows = 0, shown = 0;
                    for (int cell = 0; cell < 256; cell++) {
                        if ((cell & 15) == 15) continue;
                        int top = column.packet.top(cell, s -> !s.isAir()), beside = column.packet.top(cell + 1, s -> !s.isAir());
                        for (int row = beside + 1; row < top; row++) { rows++; if (column.packet.block(cell & 15, row, cell >> 4).is(own)) shown++; }
                    }
                    String seen = own + " voxel " + (1 << level) + (preview ? ", preview: " : ": ") + shown + " of " + rows;
                    assertTrue(rows > 300 && shown > 0.7 * rows, seen);
                }
                assertTrue(nearShare(earth, world, own) > 0.65, "near, " + own);
                earth.enableReliefV2();
                assertTrue(nearShare(earth, world, own) < 0.1, "v2 keeps the stone, " + own);
            }
        }
    }

    /** How much of an eastward cliff's side is a block, four and more below the rim, in the cubes of one column. */
    private static double nearShare(EarthGenerator earth, EarthShorelineTest.SyntheticWorld world, Block own) {
        int cx = world.homeX >> 4, cz = world.homeZ >> 4, rows = 0, shown = 0;
        Map<Integer, net.minecraft.world.level.chunk.LevelChunkSection> cubes = new java.util.HashMap<>();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 15; x++) {
            int top = earth.surfaceY((cx << 4) + x, (cz << 4) + z), beside = earth.surfaceY((cx << 4) + x + 1, (cz << 4) + z);
            for (int y = beside + 1; y <= top - 4; y++) {
                rows++;
                if (cubes.computeIfAbsent(y >> 4, cy -> earth.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>())).getBlockState(x, y & 15, z).is(own)) shown++;
            }
        }
        assertTrue(rows > 100, "a cliff, " + rows);
        return shown / (double) rows;
    }

    /**
     * A lone summit 3000 m over its foot in mapped rock of each kind, round or on an oval ridge. The map calls Etna mixed sediment and
     * Taranaki loose sediment; Elbrus stands in gneiss and Orizaba in limestone, but so do the Dachstein and Athos, which are not round.
     */
    @Test void aConeIsLavaWhereAVolcanoIsListed() throws Exception {
        record Case(String like, double lat, double lon, Set<Integer> rock, double oval, boolean lava) {}
        Set<Integer> hard = Set.of(EarthMaps.CARBONATE, EarthMaps.METAMORPHIC);
        for (Case c : List.of(new Case("Etna", 37.75, 14.99, Set.of(EarthMaps.MIXED_SEDIMENTARY), 0.36, true), new Case("Taranaki", -39.30, 174.06, Set.of(EarthMaps.SEDIMENT), 0.36, true),
                new Case("Dachstein", 47.475, 13.606, hard, 0.05, false), new Case("Elbrus", 43.353, 42.439, hard, 0.36, true),
                new Case("Kinabalu", 6.075, 116.558, Set.of(EarthMaps.MIXED_SEDIMENTARY), 0.05, false)))
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, c.lat, c.lon, (dx, dz) -> {
                double r = Math.max(1, Math.hypot(dx, dz));
                return 500 + Math.max(0, 3200 - 0.35 * r * (1 + c.oval * (dx * dx - dz * dz) / (r * r)));
            }, (dx, dz) -> WorldCoverSource.BARE)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                for (boolean v3 : new boolean[] {false, true}) {
                    if (v3) earth.enableReliefV3(); else earth.enableReliefV2();
                    for (int steps : new int[] {0, 12}) for (int voxel : new int[] {1, 8}) {
                        int lava = 0, basalt = 0, all = 0;
                        Map<String, Integer> tops = new java.util.TreeMap<>();
                        for (int dx = -1200; dx <= 1200; dx += 150) for (int dz = -1200; dz <= 1200; dz += 150, all++) {
                            assertTrue(c.rock.contains(EarthMaps.get().rock(c.lat, c.lon)), c.like);
                            Surface s = earth.surface(world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + 3000, EarthGenerator.DRY, steps, voxel, null);
                            // Its walls are smooth basalt with streaks of stone; its gentler ground wears loose lava over basalt.
                            boolean wall = v3 && c.lava && steps == 12;
                            if (s.under().is(Blocks.SMOOTH_BASALT) || wall && s.under().is(Blocks.STONE)) lava++;
                            if (wall && s.under().is(Blocks.SMOOTH_BASALT)) { basalt++; assertSame(s.under(), s.top()); }
                            tops.merge(s.top().getBlock() + "/" + s.under().getBlock(), 1, Integer::sum);
                        }
                        String seen = c.like + (v3 ? " v3" : " v2") + ", steps " + steps + ", voxel " + voxel + ": lava " + lava + " of " + all + " " + tops;
                        if (v3) System.out.println(seen);
                        if (v3 && c.lava && steps == 12) assertTrue(basalt > 0.6 * all, seen);
                        if (!v3 || c.lava) assertTrue(lava > 0.75 * all, seen); else assertEquals(0, lava, seen);
                    }
                }
            }
    }

    /** One mountain gets one answer: whole, with no straight edge where the old search's cells met, from every home and in both kinds of map. */
    @Test void aConeGetsOneAnswerInEveryWorld() throws Exception {
        for (double[] at : new double[][] {{19.030, -97.268}, {-16.817, -179.967}})
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], (dx, dz) -> {
                double r = Math.max(1, Math.hypot(dx, dz));
                return 500 + Math.max(0, 3200 - 0.35 * r * (1 + 0.36 * (dx * dx - dz * dz) / (r * r)));
            }, (dx, dz) -> WorldCoverSource.BARE)) {
                for (EarthSettings home : List.of(EarthSettings.at(at[0], at[1]), EarthSettings.at(0, 0), EarthSettings.at(37.7, -122.4), EarthSettings.at(51, 0),
                        EarthSettings.at(at[0], at[1], io.earthplatform.geography.globe.BteDymaxionProjection.PROJECTION_ID))) {
                    EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, home, world.tiles, world.cover, null, null), again = new EarthGenerator(1234L, EarthShorelineTest.biomes, home, world.tiles, world.cover, null, null);
                    for (EarthGenerator e : List.of(earth, again)) { e.enableAlpineFaces(); e.data(null, true, true); e.enableReliefV3(); }
                    int[] top = earth.block(at[0], at[1]);
                    int x0 = top[0], z0 = top[1];
                    int[] north = earth.block(at[0] + 0.01, at[1]);
                    double metres = 0.01 * Volcanoes.DEGREE / Math.hypot(north[0] - x0, north[1] - z0);
                    int inside = 0, lava = 0, outside = 0, strays = 0, border = 0, borderTurns = 0;
                    int step = Math.max(1, (int) (130 / metres)), reach = (int) (8000 / metres);
                    List<int[]> asked = new ArrayList<>();
                    for (int x = -reach; x <= reach; x += step) for (int z = -reach; z <= reach; z += step) asked.add(new int[] {x0 + x, z0 + z});
                    boolean[] first = new boolean[asked.size()];
                    for (int i = 0; i < first.length; i++) {
                        int[] p = asked.get(i);
                        first[i] = earth.cone(p[0], p[1]);
                        double r = Math.hypot(p[0] - x0, p[1] - z0) * metres;
                        if (r < 3400) { inside++; if (first[i]) lava++; }
                        if (r > 6200) { outside++; if (first[i]) strays++; }
                    }
                    // The other way round and on many threads.
                    boolean[] second = new boolean[first.length];
                    IntStream.range(0, first.length).parallel().forEach(i -> { int[] p = asked.get(first.length - 1 - i); second[first.length - 1 - i] = again.cone(p[0], p[1]); });
                    assertArrayEquals(first, second);
                    int cell = Math.floorDiv(x0, 1024) * 1024;
                    for (int x = cell - 2048; x <= cell + 3072; x += 1024) for (int d = -reach; d < reach; d += 3) {
                        if (Math.hypot(x - x0, d) * metres > 3800) continue;
                        border++;
                        if (earth.cone(x - 1, z0 + d) != earth.cone(x, z0 + d)) borderTurns++;
                    }
                    String seen = Arrays.toString(at) + " from home " + home.latitude() + ", " + metres + " m a block: lava " + lava + " of " + inside + ", outside " + strays + " of " + outside + ", at cell borders " + borderTurns + " of " + border;
                    System.out.println("one cone, " + seen);
                    assertTrue(inside > 1000 && lava == inside && strays == 0 && border > 100 && borderTurns == 0, seen);
                }
            }
    }

    /** A summit so sharp that it stands a kilometre over its foot only close to its top, and away from the listed place, still makes a cone. */
    @Test void aSharpTopIsNotMissed() throws Exception {
        for (int height : new int[] {1100, 900})
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 40.822, 14.426, (dx, dz) -> 500 + Math.max(0, height - 0.9 * Math.hypot(dx - 300, dz - 300)), (dx, dz) -> WorldCoverSource.BARE)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                earth.enableReliefV3();
                for (int dx = -300; dx <= 900; dx += 100) for (int dz = -300; dz <= 900; dz += 100)
                    if (Math.hypot(dx - 300, dz - 300) < 600) assertEquals(height > 1000, earth.cone(world.homeX + dx, world.homeZ + dz), height + " m at " + dx + " " + dz);
            }
    }

    /** Orizaba stands in mapped limestone: ground too steep for its ice is lava, with real slopes and at every level, not speckled with pale rock. */
    @Test void facesThroughAConesIceAreLavaToo() throws Exception {
        assertEquals(EarthMaps.CARBONATE, EarthMaps.get().rock(19.03, -97.27));
        List<String> wrong = new ArrayList<>();
        for (int degrees : new int[] {42, 46, 50, 54, 58, 62})
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 19.03, -97.268, (dx, dz) -> {
                double steep = Math.tan(Math.toRadians(degrees));
                return Math.max(500, 5600 - steep * Math.hypot(dx, dz) + 3 * Math.sin(dz / 9.0) * Math.sin(dx / 11.0));
            }, (dx, dz) -> WorldCoverSource.SNOW_AND_ICE)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                earth.enableReliefV3();
                for (int level = 0; level <= 3; level++) {
                    int dark = 0, streak = 0, pale = 0, ice = 0, turns = 0, pairs = 0;
                    Map<String, Integer> tops = new java.util.TreeMap<>();
                    for (int cx = 0; cx < Math.max(2, 16 >> level); cx++) for (int cz = 0; cz < Math.max(1, 4 >> level); cz++) {
                        FarColumn column = new FarColumn();
                        earth.farColumnCompact(level, (world.homeX + 600 >> 4 + level) + cx, (world.homeZ + 100 >> 4 + level) + cz, column);
                        int[] kind = new int[256];
                        for (int cell = 0; cell < 256; cell++) {
                            Block top = column.packet.block(cell & 15, column.packet.top(cell, s -> !s.isAir()), cell >> 4).getBlock();
                            tops.merge(top.toString(), 1, Integer::sum);
                            if (top == Blocks.SMOOTH_BASALT || top == Blocks.BASALT) { dark++; kind[cell] = 1; }
                            else if (top == Blocks.STONE || top == Blocks.ANDESITE || top == Blocks.TUFF) { streak++; kind[cell] = 2; }
                            else if (top == Blocks.DIORITE || top == Blocks.CALCITE) { pale++; kind[cell] = 3; }
                            else ice++;
                            if ((cell & 15) > 0 && kind[cell] > 0 && kind[cell - 1] > 0) { pairs++; if (kind[cell] != kind[cell - 1]) turns++; }
                        }
                    }
                    // The glacier's own pale ice and debris are calcite and diorite too: a few flecks of them, and none where no ice is left.
                    int rock = dark + streak;
                    String seen = degrees + " degrees, voxel " + (1 << level) + ": rock " + rock + ", ice " + ice + ", dark " + dark + ", grey " + streak + ", pale " + pale + ", turns " + turns + " of " + pairs + " " + tops;
                    System.out.println("faces through ice, " + seen);
                    if (degrees >= 50 && (rock == 0 || dark < 0.9 * rock) || pale > (ice == 0 ? 0 : 0.01 * (rock + ice)) || turns > 0.4 * pairs || degrees >= 50 && turns > 0.1 * pairs) wrong.add(seen);
                }
            }
        assertEquals(List.of(), wrong);
    }

    /** Basalt of 40 to 50 degrees: as much of it is dark far off as close by. */
    @Test void steepBasaltIsAsDarkFarOffAsCloseBy() throws Exception {
        double[] at = null;
        for (double lat = 45.25; at == null && lat < 48; lat += 0.25) for (double lon = -121.75; at == null && lon < -117; lon += 0.25)
            if (EarthMaps.get().rock(lat, lon) == EarthMaps.BASIC_VOLCANIC) at = new double[] {lat, lon};
        assertTrue(at != null);
        var probe = new io.earthplatform.geography.globe.MercatorGrid(EarthSettings.at(at[0], at[1]).metresPerBlock());
        double metres = probe.groundMetresPerBlock(0, probe.blockZ(new io.earthplatform.geography.GeoPoint(at[0], at[1])));
        for (double rise : new double[] {0.95, 1.0, 1.05})
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], (dx, dz) -> 2600 - rise * metres * dx + 3 * Math.sin(dz / 9) * Math.sin(dx / 11), (dx, dz) -> WorldCoverSource.BARE)) {
                EarthGenerator earth = world.generator;
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                earth.enableReliefV3();
                double near = 0;
                StringBuilder seen = new StringBuilder("rise " + rise);
                for (int level = 0; level <= 5; level++) {
                    // Every voxel size over the same 1024 blocks down the slope and 8192 along it, in chunks spread evenly, for the rock differs from flow to flow.
                    int chunks = Math.min(8, 64 >> level), apart = (64 >> level) / chunks, side = 16 * chunks, dark = 0, turns = 0;
                    boolean[] wall = new boolean[side * side * 8];
                    for (int k = 0; k < chunks * chunks * 8; k++) {
                        FarColumn column = new FarColumn();
                        int cx = k % chunks, cz = k / chunks;
                        earth.farColumnCompact(level, (world.homeX >> 4 + level) + cx * apart, (world.homeZ >> 4 + level) + cz * apart, column);
                        for (int cell = 0; cell < 256; cell++)
                            wall[(cz * 16 + (cell >> 4)) * side + cx * 16 + (cell & 15)] = column.packet.block(cell & 15, column.packet.top(cell, s -> !s.isAir()), cell >> 4).is(Blocks.SMOOTH_BASALT);
                    }
                    for (int i = 0; i < wall.length; i++) { if (wall[i]) dark++; if (i % 16 > 0 && wall[i] != wall[i - 1]) turns++; }
                    double share = dark / (double) wall.length;
                    seen.append(String.format(java.util.Locale.ROOT, ", voxel %d: %.1f%% dark, %.1f%% turns", 1 << level, 100 * share, 100.0 * turns / wall.length));
                    if (level == 0) near = share;
                    assertEquals(near, share, 0.08, seen::toString);
                }
                System.out.println(seen);
            }
    }

    /** Marks on walls stay in place, streaks fade out where they would only speckle, and a limestone wall is weathered over as much of it from any distance. */
    @Test void marksOnWallsStayInPlaceAndFadeWithDistance() {
        MountainGround.Noise noise = noise();
        for (boolean lime : new boolean[] {true, false}) {
            int[] streaks = new int[8], scars = new int[8], moved = new int[8];
            for (int i = 0; i < 300; i++) for (int j = 0; j < 300; j++) {
                int x = i * 40, z = j * 40;
                Block near = wall(noise, lime, x, z, 1), behind = lime ? MountainGround.limestoneWall(noise, x, z, Double.NEGATIVE_INFINITY, 1).getBlock() : Blocks.SMOOTH_BASALT;
                for (int level = 0; level < 8; level++) {
                    Block here = wall(noise, lime, x, z, 1 << level);
                    if (here == Blocks.STONE) { assertTrue(level < 3, "a streak at voxel " + (1 << level)); assertSame(near, here, "a streak that is not there close by"); streaks[level]++; }
                    else if (here != behind) moved[level]++;
                    if (here == Blocks.DIORITE) scars[level]++;
                }
            }
            System.out.println((lime ? "limestone" : "basalt") + " wall: streaks at voxels 1, 2, 4 " + streaks[0] + ", " + streaks[1] + ", " + streaks[2] + "; weathered from 1 to 128 " + Arrays.toString(scars) + ", elsewhere than near " + Arrays.toString(moved) + " of 90000");
            assertTrue(streaks[1] >= 0.95 * streaks[0] && streaks[2] > (lime ? 0.15 * streaks[0] : 0) && streaks[0] > 1000, Arrays.toString(streaks));
            for (int level = 0; level < 6; level++) assertTrue(moved[level] < 0.08 * 90000, "moved at voxel " + (1 << level) + ": " + moved[level]);
            if (lime) for (int level = 0; level < 7; level++) assertEquals(0.24, scars[level] / 90000.0, 0.04, "weathered at voxel " + (1 << level));
            for (int voxel = 8; voxel <= 64; voxel *= 2) {
                int lone = 0;
                for (int i = 0; i < 300; i++) for (int j = 0; j < 300; j++) {
                    Block here = wall(noise, lime, i * voxel, j * voxel, voxel);
                    if (here != wall(noise, lime, (i + 1) * voxel, j * voxel, voxel) && here != wall(noise, lime, (i - 1) * voxel, j * voxel, voxel)
                            && here != wall(noise, lime, i * voxel, (j + 1) * voxel, voxel) && here != wall(noise, lime, i * voxel, (j - 1) * voxel, voxel)) lone++;
                }
                System.out.println((lime ? "limestone" : "basalt") + " wall at voxel " + voxel + ": voxels on their own " + lone);
                assertTrue(lone < 0.005 * 90000, "speckles at voxel " + voxel + ": " + lone);
            }
        }
    }

    private static Block wall(MountainGround.Noise noise, boolean lime, int x, int z, int voxel) {
        double streaks = MountainGround.wallStreak(noise, x - 431.7, z + 268.9, 60, 25, voxel);
        return (lime ? MountainGround.limestoneWall(noise, x, z, streaks, voxel) : MountainGround.basaltWall(noise, x, z, streaks, voxel)).getBlock();
    }

    /** Four kinds of lava rock in clumps a few blocks across came out as camouflage from afar. */
    @Test void bareLavaLiesInLongStreamsDownTheSlope() {
        MountainGround.Noise noise = noise();
        for (boolean old : new boolean[] {true, false}) { Map<Block, Integer> close = new java.util.HashMap<>(); for (int voxel : new int[] {1, 2, 4, 8, 16, 32, 64}) {
            int along = 0, across = 0, moved = 0, all = 0;
            Map<Block, Integer> seen = new java.util.HashMap<>();
            for (int i = 0; i < 300; i++) for (int j = 0; j < 300; j++, all++) {
                int x = i * 40, z = j * 40;
                Block here = lava(noise, x, z, old, voxel);
                seen.merge(here, 1, Integer::sum);
                if (here != lava(noise, x + 8, z, old, voxel)) along++;
                if (here != lava(noise, x, z + 8, old, voxel)) across++;
                if (here != lava(noise, x, z, old, 1)) moved++;
            }
            String said = (old ? "weathered" : "fresh") + " lava at voxel " + voxel + ": " + seen + ", turns in 8 blocks along the slope " + along + ", across it " + across + ", unlike near " + moved + " of " + all;
            System.out.println(said);
            assertTrue(Set.of(Blocks.SMOOTH_BASALT, Blocks.TUFF, Blocks.BLACKSTONE).containsAll(seen.keySet()), said);
            assertTrue(seen.get(Blocks.SMOOTH_BASALT) > 0.3 * all && seen.get(old ? Blocks.TUFF : Blocks.BLACKSTONE) > 0.2 * all, said);
            assertTrue(along < 0.08 * all && across < (old ? 0.2 : 0.3) * all && (voxel > 8 || across > 2.5 * along), said);
            // Coarser voxels than that cannot show the streams, but the mountain keeps its colour: as much of each rock as close by.
            if (voxel <= 16) assertTrue(moved < (voxel <= 4 ? 0.05 : voxel <= 8 ? 0.08 : old ? 0.12 : 0.35) * all, said);
            if (voxel == 1) close.putAll(seen);
            for (Block rock : close.keySet()) assertEquals(close.get(rock), seen.getOrDefault(rock, 0), 0.04 * all, said);
            Block rare = old ? Blocks.BLACKSTONE : Blocks.TUFF;
            assertTrue(seen.getOrDefault(rare, 0) > 0.6 * close.get(rare) && seen.getOrDefault(rare, 0) < 1.6 * close.get(rare), rare + ", " + said);
        } }
    }

    /** Lava where the ground falls to the east. */
    private static Block lava(MountainGround.Noise noise, int x, int z, boolean old, int voxel) { return MountainGround.lava(noise, x, z, 60, 0, 0.3, old, voxel).getBlock(); }

    /** Where the ground has next to no fall its direction turns about: streams along it made stars and pinwheels on summits, saddles and lava fields. */
    @Test void levelLavaHasFieldsAndNoPinwheels() {
        MountainGround.Noise noise = noise();
        for (int voxel : new int[] {1, 8}) for (boolean old : new boolean[] {true, false}) {
            // On level ground the direction of the fall means nothing, a hair's breadth of it least of all.
            for (int i = 0; i < 4000; i++) {
                int x = i * 7919 % 20011, z = i * 104729 % 20021;
                BlockState level = MountainGround.lava(noise, x, z, 0, 0, 0, old, voxel);
                for (double turn = 0; turn < 6.2; turn += 0.7) assertSame(level, MountainGround.lava(noise, x, z, 1e-3 * Math.cos(turn), 1e-3 * Math.sin(turn), 0.02, old, voxel));
            }
            // A summit and a saddle: round a small circle about their middle the rock hardly turns, as it did about every ray of a star.
            for (boolean saddle : new boolean[] {false, true}) {
                int turns = 0, star = 0, streams = 0;
                for (int k = 0; k < 40; k++) for (int radius : new int[] {20, 40, 600}) {
                    Block last = null, ray = null;
                    for (int a = 0; a <= 360; a += 3) {
                        int dx = (int) Math.round(radius * Math.cos(Math.toRadians(a))), dz = (int) Math.round(radius * Math.sin(Math.toRadians(a)));
                        // The height is 2000 -+ r^2 / 1600: a fall of 2.5 and 5 % on the small circles, 75 % on the wide one.
                        double fx = -dx / 800.0, fz = (saddle ? 1 : -1) * dz / 800.0;
                        Block here = MountainGround.lava(noise, k * 7001 + dx, k * 3001 + dz, 48 * fx, 48 * fz, Math.hypot(fx, fz), old, voxel).getBlock();
                        if (last != null && here != last) { if (radius == 600) streams++; else turns++; }
                        last = here;
                    // What the direction alone would draw there.
                    Block along = MountainGround.lava(noise, k * 7001 + dx, k * 3001 + dz, 48 * fx, 48 * fz, 1, old, voxel).getBlock();
                    if (ray != null && along != ray && radius < 600) star++;
                    ray = along;
                    }
                }
                String said = (saddle ? "saddle" : "summit") + ", voxel " + voxel + (old ? ", weathered" : ", fresh") + ": turns on 80 small circles " + turns + " where streams would make " + star + ", on 40 wide ones " + streams;
                System.out.println("level lava, " + said);
                assertTrue(turns < 0.6 * star, said);
                assertTrue(streams > 6 * 40, "streams show where it falls: " + said);
            }
        }
    }

    /** A real gentle lava field, Holuhraun's plain: broad stretches of one rock, not stripes to the east. */
    @Test void aLevelLavaFieldHasNoStripes() throws Exception {
        for (double slope : new double[] {0, 0.01, 0.04}) try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 64.87, -16.83, (dx, dz) -> 700 + slope * dz + 0.6 * Math.sin(dx / 70.0) * Math.sin(dz / 90.0), (dx, dz) -> WorldCoverSource.BARE)) {
            EarthGenerator earth = world.generator;
            earth.enableAlpineFaces();
            earth.data(null, true, true);
            earth.enableReliefV3();
            int lava = 0, east = 0, south = 0;
            for (int dx = -800; dx < 800; dx += 16) for (int dz = -800; dz < 800; dz += 16) {
                Surface s = at(world, dx, dz, EarthGenerator.SEA + 700, 1), e = at(world, dx + 16, dz, EarthGenerator.SEA + 700, 1), z = at(world, dx, dz + 16, EarthGenerator.SEA + 700, 1);
                if (!s.under().is(Blocks.SMOOTH_BASALT) || !e.under().is(Blocks.SMOOTH_BASALT) || !z.under().is(Blocks.SMOOTH_BASALT)) continue;
                lava++;
                if (s.top() != e.top()) east++;
                if (s.top() != z.top()) south++;
            }
            String said = "slope " + slope + ": " + lava + " columns of lava, turns to the east " + east + ", to the south " + south;
            System.out.println("lava field, " + said);
            assertTrue(lava > 3000, said);
            assertTrue(east < 0.12 * lava && south < 0.12 * lava, said);
        }
    }

    /** The same on Etna itself, near and far; the pinned older rule keeps its clumps. */
    @Test void etnaIsCalmerThanItWasAndOldWorldsKeepTheirs() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 37.75, 14.99, (dx, dz) -> 500 + Math.max(0, 3200 - 0.35 * Math.hypot(dx, dz)), (dx, dz) -> WorldCoverSource.BARE)) {
            EarthGenerator earth = world.generator;
            earth.enableAlpineFaces();
            earth.data(null, true, true);
            for (int voxel : new int[] {1, 4, 8}) {
                int[] turns = new int[2], pairs = new int[2];
                int lava = 0;
                for (int pass = 0; pass < 2; pass++) {
                    if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                    for (int i = 0; i < 100; i++) for (int j = 0; j < 100; j++) {
                        int dx = 300 + 8 * i, dz = 8 * j - 400;
                        Surface s = at(world, dx, dz, EarthGenerator.SEA + 3000, voxel);
                        if (pass == 1 && s.under().is(Blocks.SMOOTH_BASALT) && Set.of(Blocks.SMOOTH_BASALT, Blocks.TUFF, Blocks.BLACKSTONE).contains(s.top().getBlock())) lava++;
                        Surface next = at(world, dx + 8, dz, EarthGenerator.SEA + 3000, voxel);
                        // A made-up climate, so grass grows on part of it: only lava is compared with lava.
                        if (s.under().is(Blocks.SMOOTH_BASALT) && next.under().is(Blocks.SMOOTH_BASALT)) { pairs[pass]++; if (s.top() != next.top()) turns[pass]++; }
                    }
                }
                System.out.println("Etna at voxel " + voxel + ": turns in 8 blocks, v2 " + turns[0] + ", v3 " + turns[1] + " of " + Arrays.toString(pairs) + ", lava " + lava);
                assertTrue(lava > 7000 && pairs[1] <= lava, "lava " + lava);
                assertTrue(turns[0] > 0.35 * pairs[0] && turns[1] < 0.2 * pairs[1], "voxel " + voxel + ": " + Arrays.toString(turns));
            }
        }
    }

    /** Turf over mapped grass beside bare rock, of a summer mean and a height. */
    @Test void highTurfIsThinBrownAndBrokenAndLowTurfIsNot() throws Exception {
        for (int summer : new int[] {2732 + 72, 2732 + 214, 2732 + 300}) for (int height : new int[] {2500, 700}) {
            var chelsa = EarthForestPlacementTest.chelsa(summer - 70, summer, 15000, ClimateSource.ET);
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 45.97, 7.8, (dx, dz) -> height, (dx, dz) -> dx < 0 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND);
                 var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
                EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(45.97, 7.8), world.tiles, world.cover, climate, null);
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                boolean high = summer < 2732 + 249 && height > 2000;
                for (int voxel : new int[] {1, 2, 8}) {
                    double[] green = new double[2], broken = new double[2], brown = new double[2];
                    for (int pass = 0; pass < 2; pass++) {
                        if (pass == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                        assertEquals(pass == 1 && high, earth.wildTurf(world.homeX + 200, world.homeZ, EarthGenerator.SEA + height), "a mapped lawn, pass " + pass);
                        int all = 0;
                        for (int dx = 100; dx < 700; dx += 5) for (int dz = -300; dz < 300; dz += 5, all++) {
                            Surface s = earth.surface(world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + height, EarthGenerator.DRY, 0, voxel, null);
                            if (s.top().is(Blocks.GRASS_BLOCK)) green[pass]++; else if (s.top().is(Blocks.PODZOL)) brown[pass]++; else if (!s.top().is(Blocks.MOSS_BLOCK)) broken[pass]++;
                        }
                        green[pass] /= all; brown[pass] /= all; broken[pass] /= all;
                    }
                    String seen = "summer " + (summer - 2732) / 10.0 + " C (" + earth.local(world.homeX + 200, world.homeZ, EarthGenerator.SEA + height).warmest() + " there) at " + height + " m, voxel " + voxel + ": green " + Arrays.toString(green) + ", brown " + Arrays.toString(brown) + ", rock " + Arrays.toString(broken);
                    System.out.println("turf, " + seen);
                    if (high) assertTrue(green[1] < 0.6 && brown[1] > 0.15 && broken[1] > 0.05 && broken[1] < 0.5, seen);
                    else assertTrue(green[1] > 0.7 && broken[1] < 0.02, seen);
                }
            } finally { chelsa.stop(0); }
        }
    }

    /** As cool as an alpine summer all year round, the paramo of the Andes is closed and green; and lawns of high towns stay lawns. */
    @Test void tropicalHighlandsStayGreenAndHighTownsKeepTheirLawns() throws Exception {
        for (boolean tropical : new boolean[] {true, false}) {
            // 3,850 m: the warmest quarter there is about 7 degrees, and the year's mean a degree or eight below it.
            int summer = 2732 + 320, mean = summer - (tropical ? 8 : 80);
            var chelsa = EarthForestPlacementTest.chelsa(mean, summer, 15000, ClimateSource.ET);
            double lat = tropical ? -0.68 : 45.97, lon = tropical ? -78.44 : 7.8;
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, lat, lon, (dx, dz) -> 3850, (dx, dz) -> dx < -1000 && Math.abs(dz) > 60 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND);
                 var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
                EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(lat, lon), world.tiles, world.cover, climate, null);
                earth.enableAlpineFaces();
                earth.data(null, true, true);
                int y = EarthGenerator.SEA + 3850, bare = 0, was = 0, all = 0;
                for (boolean v3 : new boolean[] {false, true}) {
                    if (v3) earth.enableReliefV3(); else earth.enableReliefV2();
                    for (int dx = 100; dx < 700; dx += 5) for (int dz = -300; dz < 300; dz += 5) {
                        boolean open = !earth.surface(world.homeX + dx, world.homeZ + dz, y, EarthGenerator.DRY, 0, 1, null).under().is(Blocks.DIRT);
                        if (v3) { all++; if (open) bare++; } else if (open) was++;
                    }
                }
                var there = earth.local(world.homeX + 200, world.homeZ, y);
                String said = (tropical ? "paramo" : "alp") + ", mean " + there.temperature() + ", warmest quarter " + there.warmest() + ": bare " + bare + " of " + all + ", in v2 " + was;
                System.out.println("high turf, " + said);
                // Some of the paramo is cinder from its volcanoes, as before.
            if (tropical) assertEquals(was, bare, said); else assertTrue(bare > was + 300, said);
                assertEquals(!tropical, earth.wildTurf(world.homeX + 200, world.homeZ, y), said);
                assertFalse(earth.wildTurf(world.homeX - 1500, world.homeZ, y), "a park in a town, " + said);
                assertFalse(earth.wildTurf(world.homeX + 200, world.homeZ, EarthGenerator.SEA + 899), "low ground");
            } finally { chelsa.stop(0); }
        }
    }

    /** The game's textures on average, red, green and blue from 0 to 255, for the grounds and paths below. */
    private static int[] colour(net.minecraft.world.level.block.state.BlockState s) {
        String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
        return switch (name) {
            case "stone" -> new int[] {125, 125, 125}; case "andesite" -> new int[] {136, 136, 137}; case "tuff" -> new int[] {108, 109, 103}; case "diorite" -> new int[] {189, 188, 189};
            case "calcite" -> new int[] {223, 224, 221}; case "gravel" -> new int[] {132, 127, 127}; case "coarse_dirt" -> new int[] {119, 86, 59}; case "dirt_path" -> new int[] {148, 122, 65};
            case "grass_block" -> new int[] {100, 129, 60}; case "podzol" -> new int[] {92, 63, 24}; case "snow_block" -> new int[] {249, 254, 254}; case "deepslate" -> new int[] {80, 80, 83};
            case "dripstone_block" -> new int[] {134, 108, 93}; case "terracotta" -> new int[] {152, 94, 68}; case "light_gray_terracotta" -> new int[] {135, 107, 98};
            case "red_terracotta" -> new int[] {143, 61, 47}; case "orange_terracotta" -> new int[] {162, 84, 38}; case "brown_terracotta" -> new int[] {77, 51, 36}; case "white_terracotta" -> new int[] {210, 178, 161};
            case "yellow_terracotta" -> new int[] {186, 133, 35}; case "cyan_terracotta" -> new int[] {87, 91, 91}; case "sandstone" -> new int[] {224, 214, 170}; case "red_sandstone" -> new int[] {181, 98, 31}; case "granite" -> new int[] {149, 103, 86};
            case "moss_block" -> new int[] {89, 110, 45}; case "sand" -> new int[] {219, 207, 163}; case "red_sand" -> new int[] {190, 103, 33}; case "dirt" -> new int[] {134, 96, 67};
            case "smooth_basalt", "basalt" -> new int[] {73, 72, 78}; case "blackstone" -> new int[] {42, 36, 42};
            default -> throw new AssertionError("no colour for " + s);
        };
    }

    private static double bright(int[] c) { return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]; }

    /** A path up and along rough slopes is one long line: it goes over between rock and brown seldom, is seen beside its ground and is never loud, near and far. */
    @Test void aPathOnRoughGroundIsLongPiecesOfOneQuietRock() throws Exception {
        var wrong = new java.util.ArrayList<String>();
        record Ground(String name, double lat, double lon, int mean, int summer, int rain, int koppen, java.util.function.IntBinaryOperator cover) {}
        java.util.function.IntBinaryOperator mixed = (dx, dz) -> Math.floorMod(Math.floorDiv(dx, 30) * 7 + Math.floorDiv(dz, 30) * 13, 5) < 2 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        for (Ground g : List.of(new Ground("scree", 45.97, 7.80, 2712, 2782, 12000, ClimateSource.ET, (dx, dz) -> WorldCoverSource.BARE),
                new Ground("limestone", 46.38, 12.05, 2712, 2782, 12000, ClimateSource.ET, (dx, dz) -> WorldCoverSource.BARE),
                new Ground("mixed turf", 45.97, 7.80, 2712, 2782, 12000, ClimateSource.ET, mixed),
                new Ground("canyon beds", 36.07, -112.13, 2872, 2992, 3000, ClimateSource.BSK, (dx, dz) -> WorldCoverSource.SHRUBLAND),
                // Lava in dry country is lava and no canyon: Teide.
                new Ground("dry lava", 28.27, -16.64, 2872, 2992, 3000, ClimateSource.BSK, (dx, dz) -> WorldCoverSource.BARE),
                // Dry cliffs under scrub are drawn as grey rock, not in canyon beds. Only the steepest slope is one.
                new Ground("dry scrub cliffs", 45.97, 7.80, 2872, 2992, 3000, ClimateSource.BSK, (dx, dz) -> WorldCoverSource.SHRUBLAND)))
            for (double slope : new double[] {0.40, 0.50, 0.62, 1.1}) {
                if (g.name.equals("dry scrub cliffs") && slope < 1) continue;
                var chelsa = EarthForestPlacementTest.chelsa(g.mean, g.summer, g.rain, g.koppen);
                int foot = g.name.startsWith("canyon") ? 1300 : 2500;
                try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, g.lat, g.lon, (dx, dz) -> foot + slope * dx + 1.5 * Math.sin(dx / 6.0 + dz / 17.0) * Math.sin(dz / 8.0), g.cover);
                     var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
                    EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(g.lat, g.lon), world.tiles, world.cover, climate, null);
                    earth.enableAlpineFaces();
                    earth.data(null, true, true);
                    earth.enableReliefV3();
                    if (g.name.startsWith("canyon")) {
                        var field = EarthGenerator.class.getDeclaredField("strata");
                        field.setAccessible(true);
                        field.set(earth, new io.earthplatform.minecraft.cubic.gen.Strata(1, new io.earthplatform.minecraft.cubic.gen.Strata.Globe() {
                            @Override public double metres(double x, double z) { return Math.abs(z - world.homeZ) > 8000 ? 2200 : 800; }
                            @Override public double metresPerBlock(double z) { return 1; }
                            @Override public boolean arid(double x, double z) { return true; }
                        }, EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.BADLANDS)));
                    }
                    var brown = Blocks.DIRT_PATH.defaultBlockState();
                    int changes = 0, inRock = 0, beside = 0, quiet = 0, all = 600;
                    double off = 0, apart = 0;
                    int seen = 0;
                    boolean canyon = g.name.startsWith("canyon"), loud = g.name.equals("limestone") || g.name.equals("dry lava");
                    net.minecraft.world.level.block.state.BlockState last = null;
                    var kinds = new java.util.TreeMap<String, Integer>();
                    var grounds = new java.util.TreeMap<String, Integer>();
                    int[] far = new int[9];
                    for (int i = 0; i < all; i++) {
                        int x = world.homeX + (int) Math.round(60 * Math.sin(i / 50.0)), z = world.homeZ + i - 300;
                        var laid = earth.ledge(x, z, 1);
                        var path = laid == null ? brown : laid;
                        if (last != null && path != last) changes++;
                        last = path;
                        kinds.merge(path.getBlock().toString().replaceAll(".*:|}", ""), 1, Integer::sum);
                        for (int voxel = 2; voxel <= 8; voxel *= 2) {
                            var there = earth.ledge(Math.floorDiv(x, voxel) * voxel + voxel / 2, Math.floorDiv(z, voxel) * voxel + voxel / 2, voxel);
                            if (there == null ? laid == null : laid != null && there == MountainGround.dressed(laid)) far[voxel]++;
                        }
                        if (laid == null) continue;
                        inRock++;
                        for (int side : new int[] {-3, 3}) {
                            int bx = x + side, y = earth.surfaceY(bx, z);
                            int steps = Math.abs(earth.surfaceY(bx + 1, z) - earth.surfaceY(bx - 1, z)) + Math.abs(earth.surfaceY(bx, z + 1) - earth.surfaceY(bx, z - 1));
                            var ground = earth.surface(bx, z, y, EarthGenerator.DRY, steps, 1, null).top();
                            grounds.merge(ground.getBlock().toString().replaceAll(".*:|}", ""), 1, Integer::sum);
                            // Snow patches are brighter than any rock a path could be laid in.
                            if (ground.is(Blocks.SNOW_BLOCK)) continue;
                            int[] a = colour(path), b = colour(ground);
                            double contrast = Math.abs(bright(a) - bright(b)), distance = Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
                            beside++;
                            off += contrast;
                            apart += distance;
                            if (distance >= 25) seen++;
                            if (contrast >= (canyon ? 0 : 10) && contrast <= (loud ? 90 : 60)) quiet++;
                        }
                    }
                    String said = g.name + " at " + slope + ": in rock " + inRock + " of " + all + ", " + changes + " changes, off the ground by " + Math.round(off / Math.max(1, beside)) + ", in colour by " + Math.round(apart / Math.max(1, beside)) + " and by 25 or more on " + 100 * seen / Math.max(1, beside) + " %, quiet and seen "
                            + 100 * quiet / Math.max(1, beside) + " %, as near at voxels 2, 4, 8: " + far[2] + " " + far[4] + " " + far[8] + ", " + kinds + " on " + grounds;
                    System.out.println("path, " + said);
                    // Limestone is brighter than any quiet rock. Canyon paths differ in colour more than in light, and one bed has the path's own tone. The bumps make a slope of 0.40 gentle enough for a brown path here and there.
                    if (changes > 12 || far[2] < all * 0.97 || far[4] < all * 0.95 || far[8] < all * 0.93 || inRock > 0 && 100 * quiet < 80 * beside || off < (canyon ? 0 : 15) * beside || off > (loud ? 70 : 40) * beside || 100 * seen < 80 * beside || apart < 30 * beside || !g.name.startsWith("mixed") && inRock < 0.95 * all) wrong.add(said);
                } finally { chelsa.stop(0); }
            }
        assertTrue(wrong.isEmpty(), String.join("\n", wrong));
    }

    /** Diorite, basalt and calcite lie under some tops of older worlds too, whose cliffs must stay stone. */
    @Test void onlyReliefV3NamesNewCliffRocks() throws Exception {
        try (var world = world(46, 8)) {
            EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(46, 8), world.tiles, world.cover, null, null);
            for (int relief = 0; relief <= 3; relief++) {
                if (relief == 1) earth.enableReliefV1(); else if (relief == 2) earth.enableReliefV2(); else if (relief == 3) earth.enableReliefV3();
                for (Block rock : List.of(Blocks.DIORITE, Blocks.SMOOTH_BASALT, Blocks.CALCITE, Blocks.DEEPSLATE, Blocks.ANDESITE)) assertEquals(relief == 3, earth.cliffRock(rock.defaultBlockState()), rock + " in relief v" + relief);
                assertTrue(earth.cliffRock(Blocks.SANDSTONE.defaultBlockState()));
                assertFalse(earth.cliffRock(Blocks.STONE.defaultBlockState()) || earth.cliffRock(Blocks.DIRT.defaultBlockState()));
            }
        }
    }

    @Test void rockLiesAlongTheSides() throws Exception {
        try (var world = world(46, 8)) {
            int y = bare(world), side = 0, middle = 0;
            for (int dx = -500; dx < 500; dx += 3) for (int k = 0; k < 20; k++) {
                if (ROCK.contains(at(world, dx, HALF - 25 + k / 2, y, 1).top().getBlock())) side++;
                if (ROCK.contains(at(world, dx, -40 + 4 * k, y, 1).top().getBlock())) middle++;
            }
            assertTrue(side > 3 * middle && side > 334 * 20 / 2, "side " + side + ", middle " + middle);
        }
    }

    @Test void marksRunWithTheIceAndAreNotRoundSpots() {
        MountainGround.Noise noise = noise();
        for (double angle : new double[] {0, 0.3, 1.1, 2, 2.9, 4.4}) {
            double flowX = Math.cos(angle), flowZ = Math.sin(angle);
            int along = 0, across = 0;
            for (int k = 0; k < 20000; k++) {
                int x = (int) (k * 7919L % 6000), z = (int) (k * 104729L % 6007);
                Block here = ice(noise, x, z, flowX, flowZ);
                if (here != ice(noise, x + (int) Math.round(14 * flowX), z + (int) Math.round(14 * flowZ), flowX, flowZ)) along++;
                if (here != ice(noise, x - (int) Math.round(14 * flowZ), z + (int) Math.round(14 * flowX), flowX, flowZ)) across++;
            }
            assertTrue(across > 1.8 * along, "at " + angle + ": along " + along + ", across " + across);
        }
    }

    private static Block ice(MountainGround.Noise noise, int x, int z, double flowX, double flowZ) {
        var top = MountainGround.cracksAndSnow(noise, x, z, flowX, flowZ, 0.1, 1, 1);
        if (top != null) return top.getBlock();
        double lines = MountainGround.lines(noise, x, z, flowX, flowZ, 1);
        return (MountainGround.rocky(lines, 1, 0, 1) ? MountainGround.moraine(noise, x, z, false, 1) : MountainGround.ice(noise, x, z, lines, flowX, flowZ, 1, 0, 1)).getBlock();
    }

    private static MountainGround.Noise noise() {
        var simplex = new net.minecraft.world.level.levelgen.synth.SimplexNoise(net.minecraft.util.RandomSource.create(5));
        return simplex::getValue;
    }

    @Test void farGlacierHasTheMeanColourOfTheNearOne() throws Exception {
        try (var world = world(46, 8)) {
            int bare = bare(world);
            for (int y : new int[] {bare, bare + 250}) {
                double[] near = mean(world, y, 1, 3);
                for (int voxel : new int[] {4, 16}) {
                    double[] far = mean(world, y, voxel, voxel);
                    for (int c = 0; c < 3; c++) assertEquals(near[c], far[c], 6, "voxel " + voxel + " at " + y + ": " + Arrays.toString(near) + " " + Arrays.toString(far));
                }
            }
        }
    }

    /** Mean colour of the same ice, short of the sides where the land cover frays into the walls. */
    private static double[] mean(EarthShorelineTest.SyntheticWorld world, int y, int voxel, int step) {
        double[] sum = new double[3];
        int all = 0;
        for (int dz = -320; dz < 320; dz += step) for (int dx = -1024; dx < 1024; dx += step, all++) {
            Block top = at(world, dx + voxel / 2, dz + voxel / 2, y, voxel).top().getBlock();
            int[] colour = COLOUR.get(top);
            assertTrue(colour != null, () -> top + " on a glacier");
            for (int c = 0; c < 3; c++) sum[c] += colour[c];
        }
        for (int c = 0; c < 3; c++) sum[c] /= all;
        return sum;
    }

    @Test void sameGroundInAnyOrderOnAnyThreadAndAcrossBorders() throws Exception {
        int side = 12;
        int[][] forward;
        List<Integer> order = new ArrayList<>(IntStream.range(0, side * side).boxed().toList());
        try (var world = world(46, 8)) {
            forward = new int[side * side][];
            for (int k : order) forward[k] = tops(world, k, side);
            // Across chunk borders, and the borders of the 256-block squares terrain is kept in, tops change as often as within them.
            int y = bare(world);
            int[] changes = new int[2], pairs = new int[2];
            for (int dz = -300; dz < 300; dz += 3) for (int dx = -512; dx < 512; dx++) {
                int border = (world.homeX + dx & 15) == 0 ? 1 : 0;
                pairs[border]++;
                if (at(world, dx, dz, y, 1).top() != at(world, dx - 1, dz, y, 1).top()) changes[border]++;
            }
            double inside = (double) changes[0] / pairs[0], over = (double) changes[1] / pairs[1];
            assertEquals(inside, over, 0.35 * inside, "changes inside and over chunk borders");
        }
        Collections.shuffle(order, new Random(3));
        try (var world = world(46, 8)) {
            int[][] other = new int[side * side][];
            order.parallelStream().forEach(k -> other[k] = tops(world, k, side));
            for (int k = 0; k < side * side; k++) assertArrayEquals(forward[k], other[k], "column " + k);
        }
    }

    private static int[] tops(EarthShorelineTest.SyntheticWorld world, int k, int side) {
        int cx = (world.homeX >> 4) + k % side - side / 2, cz = (world.homeZ >> 4) + k / side - side / 2;
        int[] tops = new int[257];
        for (int i = 0; i < 256; i++)
            tops[i] = Block.getId(world.generator.surface((cx << 4) + (i & 15), (cz << 4) + (i >> 4), 1500 + EarthGenerator.SEA, EarthGenerator.DRY, 0, 1, null).top());
        FarColumn far = new FarColumn();
        world.generator.farColumnCompact(2, cx, cz, far);
        int hash = far.bottom;
        if (far.packet != null) for (int cell = 0; cell < 256; cell++)
            for (int run = far.packet.firstRun(cell); run < far.packet.afterLastRun(cell); run++) hash = 31 * hash + Block.getId(far.packet.runState(run));
        tops[256] = hash;
        return tops;
    }

    @Test void summerDrySoilIsMixedGroundAndRedLandKeepsItsColour() throws Exception {
        var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        Surface soil = new Surface(plains, Blocks.COARSE_DIRT.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 7, 0, 0, 200, 210, false);
        Surface grass = new Surface(plains, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 7, 0, 0, 200, 210, false);
        var dry = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 14, 22, 700, ClimateSource.CSA);
        var desert = new EarthGenerator.Local(ClimateZone.HOT_DESERT, 22, 32, 100, ClimateSource.BWH);
        try (var sierra = world(37.75, -119.53); var utah = world(37.2, -110)) {
            EarthGenerator earth = sierra.generator;
            double[][] means = new double[2][3];
            int coarse = 0, all = 0;
            for (int voxel : new int[] {1, 16}) {
                int count = 0;
                for (int dz = 0; dz < 1024; dz += voxel == 1 ? 5 : 16) for (int dx = 0; dx < 1024; dx += voxel == 1 ? 5 : 16, count++) {
                    int x = sierra.homeX + dx + voxel / 2, z = sierra.homeZ + dz + voxel / 2;
                    Surface s = earth.summerDrySoil(soil, WorldCoverSource.GRASSLAND, dry, x, z, voxel);
                    assertEquals(soil.trees(), s.trees());
                    assertSame(soil.biome(), s.biome());
                    if (voxel == 1) { all++; if (s.top().is(Blocks.COARSE_DIRT)) coarse++; }
                    int[] colour = COLOUR.get(s.top().getBlock());
                    for (int c = 0; c < 3; c++) means[voxel == 1 ? 0 : 1][c] += colour[c];
                    assertFalse(earth.summerDrySoil(soil, WorldCoverSource.BARE, dry, x, z, voxel).top().is(Blocks.GRASS_BLOCK), "bare ground gets no turf");
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.TREE_COVER, dry, x, z, voxel), "woods keep their floor");
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.CROPLAND, dry, x, z, voxel));
                    assertSame(soil, earth.summerDrySoil(soil, WorldCoverSource.GRASSLAND, desert, x, z, voxel), "deserts keep theirs");
                    assertSame(grass, earth.summerDrySoil(grass, WorldCoverSource.GRASSLAND, dry, x, z, voxel));
                    assertSame(soil, utah.generator.summerDrySoil(soil, WorldCoverSource.GRASSLAND, dry, utah.homeX + dx, utah.homeZ + dz, voxel), "red land stays red");
                }
                for (int c = 0; c < 3; c++) means[voxel == 1 ? 0 : 1][c] /= count;
            }
            assertTrue(coarse > 0 && coarse < 0.45 * all, "coarse dirt on " + coarse + " of " + all);
            assertArrayEquals(means[0], means[1], 6, "near and far");
        }
    }

    @Test void theChoiceIsPinnedAndStampsFarTerrain() throws Exception {
        try (var world = world(46, 8)) {
            EarthGenerator earth = world.generator;
            assertTrue(earth.reliefV3() && earth.reliefV2() && !earth.reliefV1());
            String v3 = earth.farFingerprint();
            assertTrue(v3.contains("relief=v3"));
            earth.enableReliefV2();
            assertFalse(earth.reliefV3());
            assertEquals(v3.replace("v3", "v2"), earth.farFingerprint());
            earth.enableReliefV3();
            earth.enableReliefV1();
            assertTrue(earth.reliefV1() && !earth.reliefV2() && !earth.reliefV3());
            assertNotEquals(v3, earth.farFingerprint());
        }
    }

    /** A straight tongue {@code wide} metres across, bare ice, on a world of so many metres a block. */
    private static EarthShorelineTest.SyntheticWorld tongue(double wide, double metres, int beside) throws Exception {
        EarthSettings home = EarthSettings.at(46, 8);
        var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(46, 8, home.metresPerBlock() * metres),
                (dx, dz) -> 1500 - 0.05 * metres * dx, (dx, dz) -> Math.abs(dz) * metres < wide / 2 ? WorldCoverSource.SNOW_AND_ICE : beside);
        world.generator.enableAlpineFaces();
        world.generator.enableReliefV3();
        return world;
    }

    /** Share of rock, then mean colour, from wall to wall at a height where all ice is bare. */
    private static double[] wallToWall(EarthShorelineTest.SyntheticWorld world, double wide, double metres, int voxel) {
        double[] sum = new double[4];
        // Fewer blocks where each is many metres: the test's own map server draws all the land they span.
        int all = 0, along = metres > 1 ? 1000 : 4000, step = metres > 1 ? 11 : 47;
        for (double dz = -wide / 2 + 1; dz < wide / 2; dz += 4) for (int dx = -along; dx < along; dx += step, all++) {
            Surface s = at(world, dx, (int) Math.floor(dz / metres), 700, voxel);
            // Wide pixels of the map put some ground beside the ice inside its lines: only the glacier counts.
            if (!s.under().is(Blocks.PACKED_ICE)) { all--; continue; }
            Block top = s.top().getBlock();
            int[] colour = COLOUR.get(top);
            if (ROCK.contains(top)) sum[0]++;
            for (int c = 0; c < 3; c++) sum[c + 1] += colour[c];
        }
        for (int c = 0; c < 4; c++) sum[c] /= all;
        return sum;
    }

    @Test void farVoxelsKeepTheMarginAsWideAsItIs() throws Exception {
        StringBuilder seen = new StringBuilder();
        boolean good = true;
        for (int wide : new int[] {300, 800}) try (var world = tongue(wide, 1, WorldCoverSource.BARE)) {
            double[] near = wallToWall(world, wide, 1, 1);
            for (int voxel = 1; voxel <= 128; voxel *= 2) {
                double[] far = wallToWall(world, wide, 1, voxel);
                seen.append(wide).append(" wide, voxel ").append(voxel).append(' ').append(Arrays.toString(Arrays.stream(far).map(v -> Math.round(v * 100) / 100.0).toArray())).append('\n');
                good &= Math.abs(far[0] - near[0]) < 0.125;
                for (int c = 1; c < 4; c++) good &= Math.abs(far[c] - near[c]) < 14;
            }
        }
        System.out.println(seen);
        assertTrue(good, seen::toString);
    }

    @Test void theMarginIsMeasuredInMetres() throws Exception {
        double[] shares = new double[2];
        for (int k = 0; k < 2; k++) try (var world = tongue(600, k == 0 ? 1 : 4, WorldCoverSource.BARE)) { shares[k] = wallToWall(world, 600, k == 0 ? 1 : 4, 1)[0]; }
        System.out.println("rock on 600 m at 1 and 4 m a block " + Arrays.toString(shares));
        assertEquals(shares[0], shares[1], 0.1);
    }

    @Test void rockThinsEvenlyFromAStraightSide() throws Exception {
        try (var world = tongue(1200, 1, WorldCoverSource.BARE)) {
            double[] share = new double[12];
            for (int k = 0; k < share.length; k++) {
                int hits = 0, all = 0;
                for (int dx = -4000; dx < 4000; dx += 7) for (int d = 0; d < 8; d += 2, all++)
                    if (ROCK.contains(at(world, dx, 600 - 16 - 8 * k - d, 700, 1).top().getBlock())) hits++;
                share[k] = (double) hits / all;
            }
            System.out.println("rock by distance from 16 m, every 8 m " + Arrays.toString(share));
            for (int k = 1; k < share.length; k++) assertTrue(share[k] < share[k - 1] + 0.05, Arrays.toString(share));
            assertTrue(share[0] > 0.6 && share[11] < 0.12, Arrays.toString(share));
        }
    }

    @Test void oneStrayPixelLeavesCleanIceClean() throws Exception {
        double[] shares = new double[2];
        for (int k = 0; k < 2; k++) {
            int stray = k;
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 1500 - 0.05 * dx,
                    (dx, dz) -> stray == 1 && Math.floorMod(dx, 400) < 13 && Math.floorMod(dz, 400) < 13 ? WorldCoverSource.BARE : WorldCoverSource.SNOW_AND_ICE)) {
                world.generator.enableAlpineFaces();
                world.generator.enableReliefV3();
                int hits = 0, all = 0;
                // Round the strays but clear of them and the ragged hole they melt.
                for (int gx = -4; gx < 4; gx++) for (int gz = -4; gz < 4; gz++) for (int dx = -80; dx < 93; dx += 4) for (int dz = -80; dz < 93; dz += 4) {
                    if (dx > -30 && dx < 43 && dz > -30 && dz < 43) continue;
                    all++;
                    if (ROCK.contains(at(world, gx * 400 + dx, gz * 400 + dz, 700, 1).top().getBlock())) hits++;
                }
                shares[k] = (double) hits / all;
            }
        }
        System.out.println("rock without and with stray pixels " + Arrays.toString(shares));
        assertEquals(shares[0], shares[1], 0.02);
    }

    @Test void theRaggedEdgeIsTheSameOnBothSidesOfHome() throws Exception {
        // A default world has just one metre a block at home and a hair more or less north and south of it.
        StringBuilder seen = new StringBuilder();
        double worst = 0;
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 3500,
                (dx, dz) -> Math.floorMod(dz, 400) < 200 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
            world.generator.enableAlpineFaces();
            world.generator.enableReliefV3();
            for (int voxel = 1; voxel <= 16; voxel *= 2) for (int y : new int[] {3500, 700}) {
                double[] share = new double[2];
                int[] all = new int[2];
                for (int row = -10; row < 10; row++) for (int in = 1; in < 14; in += 3) for (int dx = -2000; dx < 2000; dx += 17) {
                    int side = row < 0 ? 0 : 1;
                    Surface s = at(world, dx, row * 400 + in, y, voxel);
                    all[side]++;
                    if (y == 700 ? ROCK.contains(s.top().getBlock()) : s.under().is(Blocks.PACKED_ICE)) share[side]++;
                }
                for (int side = 0; side < 2; side++) share[side] /= all[side];
                seen.append("voxel ").append(voxel).append(y == 700 ? " rock " : " snow ").append(Arrays.toString(share)).append('\n');
                worst = Math.max(worst, Math.abs(share[0] - share[1]));
            }
        }
        System.out.println("north and south of home\n" + seen);
        assertTrue(worst < 0.06, seen::toString);
    }

    @Test void oneStrayPixelMakesNoMoraineAtAnyVoxelOrScale() throws Exception {
        StringBuilder seen = new StringBuilder();
        double worst = 0;
        for (int metres : new int[] {1, 4}) for (int voxel = 1; voxel <= 64; voxel *= 4) {
            // As large as the pixel the voxel reads, and the pixels far apart.
            int size = (int) (9.27 * (1 << Math.max(0, (int) Math.floor(Math.log(voxel * metres / 9.27) / Math.log(2)))) / metres), apart = Math.max(400, 12 * voxel);
            double[] shares = new double[2];
            for (int k = 0; k < 2; k++) {
                int stray = k;
                EarthSettings home = EarthSettings.at(46, 8);
                try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(46, 8, home.metresPerBlock() * metres), (dx, dz) -> 1500 - 0.05 * dx,
                        (dx, dz) -> stray == 1 && Math.floorMod(dx, apart) < size && Math.floorMod(dz, apart) < size ? WorldCoverSource.BARE : WorldCoverSource.SNOW_AND_ICE)) {
                    world.generator.enableAlpineFaces();
                    world.generator.enableReliefV3();
                    int hits = 0, all = 0, wide = size + 2 * Math.max(72 / metres, 77 * voxel / 64), step = Math.max(1, wide / 28);
                    for (int gx = -4; gx < 4; gx++) for (int gz = -4; gz < 4; gz++) for (int dx = 0; dx < wide; dx += step) for (int dz = 0; dz < wide; dz += step) {
                        int x = gx * apart + dx - (wide - size) / 2, z = gz * apart + dz - (wide - size) / 2;
                        Surface s = at(world, x, z, 700, voxel);
                        if (!s.under().is(Blocks.PACKED_ICE)) continue;
                        all++;
                        if (ROCK.contains(s.top().getBlock())) hits++;
                    }
                    shares[k] = (double) hits / all;
                }
            }
            seen.append(metres).append(" m a block, voxel ").append(voxel).append(' ').append(Arrays.toString(shares)).append('\n');
            worst = Math.max(worst, Math.abs(shares[1] - shares[0]));
        }
        System.out.println("rock round no pixel and one\n" + seen);
        assertTrue(worst < 0.02, seen::toString);
    }

    @Test void gentleIceBesideWaterIsNoRock() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -74.5, 0.5, (dx, dz) -> 30, (dx, dz) -> dz < 0 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.WATER)) {
            world.generator.enableAlpineFaces();
            world.generator.enableReliefV3();
            assertEquals(WorldCoverSource.WATER, world.generator.cover(world.homeX, world.homeZ + 60, 1));
            for (int voxel = 1; voxel <= 16; voxel *= 2) for (int dx = -400; dx < 400; dx += 5) for (int dz = -40; dz < -8 - voxel; dz += 3)
                assertTrue(at(world, dx, dz, EarthGenerator.SEA + 30, voxel).under().is(Blocks.PACKED_ICE), "ice beside water at voxel " + voxel);
        }
    }

    @Test void aSteepFrontWarmsAsTheGlacierBesideItDoes() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 78, 16, (dx, dz) -> 300 - 1.6 * dx, (dx, dz) -> WorldCoverSource.SNOW_AND_ICE)) {
            EarthGenerator earth = world.generator;
            earth.enableAlpineFaces();
            earth.enableReliefV3();
            StringBuilder seen = new StringBuilder();
            double before = 0, jump = 0, cold = -1, blueBefore = 1, fall = 0;
            boolean blue = true;
            // The rest is snow on ground that a hair less steep would be, no face.
            Set<Integer> face = new java.util.HashSet<>();
            for (double warmest : new double[] {-1, -0.01, 0.01, 1, 2.3, 2.374, 2.376, 2.45, 2.6, 2.8, 3.05, 3.3, 3.6, 3.9, 4.3, 5}) {
                var local = new EarthGenerator.Local(ClimateZone.TUNDRA, -6, warmest, 500, ClimateSource.ET);
                int rock = 0, ice = 0, snow = 0, all = 0;
                for (int dx = -60; dx < 60; dx += 2) for (int dz = -300; dz < 300; dz += 7, all++) {
                    Block top = earth.covered(WorldCoverSource.SNOW_AND_ICE, world.homeX + dx, world.homeZ + dz, EarthGenerator.SEA + 200, local, 1.6, 50, 4, 1).top().getBlock();
                    if (ROCK.contains(top)) rock++;
                    if (top == Blocks.BLUE_ICE) ice++;
                    if (warmest == -1 && top == Blocks.BLUE_ICE) face.add(all);
                    if (top == Blocks.SNOW_BLOCK && face.contains(all)) snow++;
                }
                double share = (double) rock / all;
                seen.append(warmest).append(" C rock ").append(share).append(" blue ").append((double) ice / all).append(" snow on the face ").append(snow).append('\n');
                blue &= snow == 0;
                fall = Math.max(fall, blueBefore - (double) ice / face.size());
                blueBefore = (double) ice / face.size();
                if (cold < 0) cold = ice;
                // All ice while it is too cold to melt, and no step to bare rock at 0 C.
                if (warmest < 2.375) blue &= rock == 0 && ice == cold && ice > all / 2;
                jump = Math.max(jump, share - before);
                before = share;
            }
            System.out.println("steep front\n" + seen);
            assertTrue(blue && jump < 0.15 && fall < 0.3, seen::toString);
        }
    }

    @Test void theRaggedEdgeFadesOutWithoutASeamAtAParallel() throws Exception {
        // The voxel's metres at home, where they pass the middle of the fade: a block's metres shrink toward the poles.
        StringBuilder seen = new StringBuilder();
        double seam = 0, step = 0, first = 1;
        for (int voxel : new int[] {8, 16}) {
            double before = -1;
            for (double metres : new double[] {4, 5, 5.9, 6.1, 7, 8}) {
                EarthSettings home = EarthSettings.at(55, 8);
                try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(55, 8, home.metresPerBlock() * metres / voxel), (dx, dz) -> 3500,
                        (dx, dz) -> Math.floorMod(dz, 400) < 200 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
                    world.generator.enableAlpineFaces();
                    world.generator.enableReliefV3();
                    // The strip a few voxels in from the edge, wherever the map's pixels lay it.
                    double share = 0;
                    int all = 0;
                    for (int row = -6; row < 6; row++) for (int in = -voxel; in < 3 * voxel; in += voxel / 4) for (int dx = -3000; dx < 3000; dx += 37) {
                        int x = world.homeX + dx, z = world.homeZ + row * 400 + in;
                        if (world.generator.cover(x, z, voxel) != WorldCoverSource.SNOW_AND_ICE || world.generator.cover(x, z - 2 * voxel, voxel) == WorldCoverSource.SNOW_AND_ICE) continue;
                        all++;
                        if (!at(world, dx, row * 400 + in, 3500, voxel).under().is(Blocks.PACKED_ICE)) share++;
                    }
                    share /= all;
                    seen.append("voxel ").append(voxel).append(" of ").append(metres).append(" m frayed ").append(share).append(" of ").append(all).append('\n');
                    if (metres == 6.1) seam = Math.max(seam, Math.abs(share - before));
                    if (before >= 0) step = Math.max(step, Math.abs(share - before)); else first = Math.min(first, share);
                    before = share;
                    if (metres == 8) assertEquals(0, share, seen::toString);
                }
            }
        }
        System.out.println(seen);
        assertTrue(first > 0.3 && seam < 0.08 && step < 0.3, seen::toString);
        try (var world = world(46, 8)) {
            // At a metre a block every voxel is on the flat, whichever side of home.
            for (int dz : new int[] {-20000, 0, 20000}) for (int voxel = 1; voxel <= 128; voxel *= 2)
                assertEquals(voxel <= 4 ? 1 : 0, world.generator.raggedness(world.homeX, world.homeZ + dz, voxel));
        }
    }

    /** The share of columns under rock that a margin makes at full melt, whatever lines cross it. */
    private static double rock(EarthShorelineTest.SyntheticWorld world, double dx, double dz) { return rock(world, dx, dz, 1); }

    private static double rock(EarthShorelineTest.SyntheticWorld world, double dx, double dz, int voxel) {
        var margin = world.generator.iceMargin(world.homeX + (int) Math.floor(dx), world.homeZ + (int) Math.floor(dz), voxel);
        double low = -20, high = 20;
        for (int k = 0; k < 40; k++) {
            double middle = (low + high) / 2;
            if (MountainGround.rocky(middle, 1, margin.edge(), margin.share())) high = middle; else low = middle;
        }
        return 1 / (1 + Math.exp(low / 0.22));
    }

    @Test void rockDoesNotJumpAtTheParallelWhereTheGridChanges() throws Exception {
        // On a thread of its own: a thread keeps what it remembers of each world, and the tests' heap is small.
        var run = new java.util.concurrent.FutureTask<Void>(() -> { acrossTheParallel(); return null; });
        Thread.ofPlatform().start(run);
        run.get();
    }

    private static void acrossTheParallel() throws Exception {
        StringBuilder seen = new StringBuilder();
        double worst = 0, steep = 0;
        // Yosemite's scale, at the parallel where a quarter of 72 m is 32 blocks: grids of 32 and of 16 give way there.
        double yosemite = EarthSettings.at(EarthSettings.DEFAULT_LATITUDE, EarthSettings.DEFAULT_LONGITUDE).metresPerBlock();
        int parallel = -7311988;
        var map = new io.earthplatform.geography.globe.MercatorGrid(yosemite);
        assertTrue(map.groundMetresPerBlock(0.5, parallel - 0.5) <= 0.5625 && map.groundMetresPerBlock(0.5, parallel + 0.5) >= 0.5625);
        double latitude = map.latitude(parallel);
        var settings = new EarthSettings(latitude, 8, yosemite);
        int homeZ = (int) Math.floor(map.blockZ(new io.earthplatform.geography.GeoPoint(latitude, 8)));
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, settings, (dx, dz) -> 1500,
                (dx, dz) -> dz + homeZ >= -7312075 && dz + homeZ < -7311898 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
            assertEquals(homeZ, world.homeZ);
            for (int voxel : new int[] {1, 8}) {
                double before = -1, most = 0;
                StringBuilder rows = new StringBuilder();
                for (int z = parallel - 6; z < parallel + 6; z++) {
                    double row = 0;
                    for (int dx = 0; dx < 512; dx++) row += rock(world, dx, z - homeZ, voxel) / 512;
                    if (before >= 0) most = Math.max(most, Math.abs(row - before));
                    rows.append(' ').append(Math.round(row * 1000) / 1000.0);
                    before = row;
                }
                seen.append("parallel seam voxel ").append(voxel).append(": most ").append(most).append(", rows").append(rows).append('\n');
                worst = Math.max(worst, most);
            }
            // Rows on toward the pole, where a block of the map is a millimetre and then nothing.
            for (int north = 1 << 23; north <= 1 << 29; north += 1 << 21) for (int voxel : new int[] {1, 16}) {
                double ragged = world.generator.raggedness(world.homeX, -north, voxel);
                assertTrue(ragged >= 0 && ragged <= 1);
            }
            assertEquals(1, world.generator.raggedness(world.homeX, Integer.MIN_VALUE / 2, 1));
        }
        // Between two powers the finer grid alone is too fine for the margin.
        for (double metres : new double[] {1.5, 3}) {
            double home = EarthSettings.at(46, 8).metresPerBlock(), most = 0;
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(46, 8, home * metres), (dx, dz) -> 1500,
                    (dx, dz) -> Math.hypot(dx, dz) * metres < 100 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
                for (int in : new int[] {4, 10, 20, 30}) for (int k = 0; k < 640; k++) {
                    double r = (100 - in) / metres, a = 2 * Math.PI * k / 640, b = a + 4 / metres / r;
                    most = Math.max(most, Math.abs(rock(world, r * Math.cos(a), r * Math.sin(a)) - rock(world, r * Math.cos(b), r * Math.sin(b))));
                }
            }
            seen.append("scale seam ").append(metres).append(" m a block, over 4 m round a patch: ").append(most).append('\n');
            steep = Math.max(steep, most);
        }
        System.out.println(seen);
        assertTrue(worst < 0.05 && steep < 0.12, seen::toString);
    }

    @Test void narrowIceHasNoSeamsInItsMargin() throws Exception {
        StringBuilder seen = new StringBuilder();
        double worst = 0;
        // Along the side of a tongue that tapers from 300 m to 60 m.
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 1500,
                (dx, dz) -> Math.abs(dz) < 90 - 0.05 * dx ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
            for (int in : new int[] {2, 6, 12, 20}) {
                double most = 0, where = 0;
                for (int dx = -1200; dx < 1200; dx++) {
                    double jump = Math.abs(rock(world, dx, 90 - 0.05 * dx - in) - rock(world, dx + 4, 90 - 0.05 * dx - in));
                    if (jump > most) { most = jump; where = 180 - 0.1 * dx; }
                }
                seen.append("taper seam ").append(in).append(" m in: ").append(most).append(" at ").append(where).append(" m wide\n");
                worst = Math.max(worst, most);
            }
        }
        // Round a patch of 200 m.
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 1500,
                (dx, dz) -> Math.hypot(dx, dz) < 100 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
            for (int in : new int[] {4, 10, 20, 30}) {
                double most = 0, least = 1, highest = 0, r = 100 - in;
                double[] sixteenth = new double[16];
                for (int k = 0; k < 640; k++) {
                    double a = 2 * Math.PI * k / 640, b = a + 4 / r;
                    double here = rock(world, r * Math.cos(a), r * Math.sin(a));
                    most = Math.max(most, Math.abs(here - rock(world, r * Math.cos(b), r * Math.sin(b))));
                    sixteenth[(k + 20) / 40 % 16] += here / 40;
                }
                for (double v : sixteenth) { least = Math.min(least, v); highest = Math.max(highest, v); }
                seen.append("patch seam ").append(in).append(" m in: ").append(most).append(", by direction ").append(least).append(" to ").append(highest).append('\n');
                worst = Math.max(worst, most);
            }
        }
        // Across a tongue of 100 m.
        try (var world = tongue(100, 1, WorldCoverSource.BARE)) {
            double most = 0;
            seen.append("across seam");
            for (int dz = -49; dz < 45; dz++) {
                double here = 0, there = 0;
                for (int dx = 0; dx < 64; dx++) { here += rock(world, dx, dz) / 64; there += rock(world, dx, dz + 4) / 64; }
                if (dz < 0 && dz % 4 == -1) seen.append(' ').append(Math.round(here * 100) / 100.0);
                most = Math.max(most, Math.abs(here - there));
            }
            seen.append(", most ").append(most).append('\n');
            worst = Math.max(worst, most);
        }
        System.out.println(seen);
        assertTrue(worst < 0.15, seen::toString);
    }

    @Test void smallIceKeepsItsMiddle() throws Exception {
        double[] ice = new double[6];
        for (int k = 0; k < 6; k++) {
            boolean round = k < 3;
            double half = new int[] {40, 60, 100, 30, 45, 75}[k];
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8, (dx, dz) -> 1500 - 0.05 * dx, (dx, dz) ->
                    Math.hypot(round ? Math.floorMod(dx, 500) - 250 : 0, Math.floorMod(dz, 500) - 250) < half ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
                world.generator.enableAlpineFaces();
                world.generator.enableReliefV3();
                int all = 0;
                for (int gx = -5; gx < 5; gx++) for (int gz = -5; gz < 5; gz++) for (int dx = 0; dx < 500; dx += round ? 5 : 21) for (int dz = 0; dz < 500; dz += 5) {
                    if (Math.hypot(round ? dx - 250 : 0, dz - 250) >= half) continue;
                    all++;
                    Block top = at(world, gx * 500 + dx, gz * 500 + dz, 700, 1).top().getBlock();
                    if (Set.of(Blocks.CALCITE, Blocks.DIORITE, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.SNOW_BLOCK).contains(top)) ice[k]++;
                }
                ice[k] /= all;
            }
        }
        System.out.println("ice on round patches of 80, 120 and 200 m and tongues of 60, 90 and 150 m " + Arrays.toString(ice));
        for (double share : ice) assertTrue(share > 0.45, Arrays.toString(ice));
    }

    @Test void missingCoverIsNoWallAndPolarIceFrontsStayIce() throws Exception {
        try (var gap = tongue(400, 1, WorldCoverSource.NO_DATA); var open = tongue(4000, 1, WorldCoverSource.BARE)) {
            assertEquals(wallToWall(open, 400, 1, 1)[0], wallToWall(gap, 400, 1, 1)[0], 0.03, "the map's end is not a side");
        }
        // The Antarctic coast, where the land cover ends: an icefall steeper than 45 degrees down to the sea.
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -75, 0,
                (dx, dz) -> Math.max(20, 300 - 1.6 * dx), (dx, dz) -> dz < 0 ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.NO_DATA)) {
            world.generator.enableAlpineFaces();
            world.generator.enableReliefV3();
            for (int voxel : new int[] {1, 8, 64}) for (int dx = 0; dx < 160; dx += 5) for (int dz = -100; dz < 0; dz += 5) {
                Surface s = at(world, dx, dz, EarthGenerator.SEA + 200, voxel);
                assertFalse(ROCK.contains(s.top().getBlock()), () -> s + " on a polar ice front");
                assertTrue(s.biome().value().getBaseTemperature() < 0.15, () -> s + " is warm");
            }
        }
    }

    @Test void farMarksSpanSeveralVoxels() throws Exception {
        MountainGround.Noise noise = noise();
        StringBuilder seen = new StringBuilder();
        double worst = 0;
        try (var world = world(46, 8)) {
            for (int voxel = 8; voxel <= 128; voxel *= 2) {
                int soil = 0, cool = 0, ice = 0, whole = 0, all = 0;
                for (int i = 0; i < 120; i++) for (int j = 0; j < 120; j++, all++) {
                    int x = i * voxel, z = j * voxel;
                    for (int k = 0; k < 2; k++) {
                        double here = grain(x, z), there = grain(x + voxel, z);
                        if (MountainGround.soil(noise, x, z, true, k == 1, true, here, voxel) != MountainGround.soil(noise, x + voxel, z, true, k == 1, true, there, voxel)) {
                            if (k == 0) soil++; else cool++;
                        }
                    }
                    double a = MountainGround.lines(noise, x, z, 0.6, 0.8, voxel), b = MountainGround.lines(noise, x + voxel, z, 0.6, 0.8, voxel);
                    if (MountainGround.ice(noise, x, z, a, 0.6, 0.8, 1, 0, voxel) != MountainGround.ice(noise, x + voxel, z, b, 0.6, 0.8, 1, 0, voxel)) ice++;
                    int dx = (i - 60) * 4, dz = j * 2 - 120;
                    if (at(world, dx, dz, 700, voxel).top() != at(world, dx, dz + voxel, 700, voxel).top()) whole++;
                }
                double[] shares = {(double) soil / all, (double) cool / all, (double) ice / all, (double) whole / all};
                seen.append("voxel ").append(voxel).append(" soil, cool soil, ice, glacier ").append(Arrays.toString(shares)).append('\n');
                for (double share : shares) worst = Math.max(worst, share);
            }
        }
        System.out.println(seen);
        assertTrue(worst < 0.45, seen::toString);
    }

    private static double grain(int x, int z) { return new Random(x * 341873128712L + z * 132897987541L).nextDouble(); }

    @Test void streaksPeakAlikeInEveryDirection() {
        MountainGround.Noise noise = noise();
        double least = 1, most = 0;
        for (int k = 0; k <= 8; k++) {
            double angle = Math.PI / 16 * (1 + k / 8.0);
            int high = 0, all = 200000;
            for (int i = 0; i < all; i++)
                if (MountainGround.lines(noise, (int) (i * 7919L % 200003), (int) (i * 104729L % 200017), Math.cos(angle), Math.sin(angle), 1) > 0.8) high++;
            least = Math.min(least, (double) high / all);
            most = Math.max(most, (double) high / all);
        }
        double[] values = new double[200000];
        for (int i = 0; i < values.length; i++) values[i] = MountainGround.lines(noise, (int) (i * 7919L % 200003), (int) (i * 104729L % 200017), 0.8, 0.6, 1);
        Arrays.sort(values);
        StringBuilder q = new StringBuilder("lines quantiles");
        for (double p : new double[] {0.5, 0.6, 0.7, 0.8, 0.9, 0.95, 0.98, 0.99, 0.999}) q.append(' ').append(p).append('=').append(Math.round(values[(int) (p * values.length)] * 1000) / 1000.0);
        System.out.println(q + "; share over 0.8 from " + least + " to " + most);
        assertTrue(most < 1.4 * least, least + " to " + most);
    }

    @Test void glacierDoesNotDependOnAPreviewBeforeIt() throws Exception {
        int voxel = 8, level = 3;
        List<int[]> spots = new ArrayList<>();
        for (int dx = -300; dx < 300; dx += 8) for (int dz = 330; dz < 400; dz += 8) spots.add(new int[] {dx, dz});
        Block[][] seen = new Block[4][];
        for (int order = 0; order < 2; order++) try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 46, 8,
                (dx, dz) -> 2600 - 0.5 * dx + 0.8 * Math.max(0, dz - HALF),
                // Dark rock beside the ice that the map takes for ponds, on a slope: the full cover knows it for land.
                (dx, dz) -> dz < HALF ? WorldCoverSource.SNOW_AND_ICE : dz < HALF + 50 && Math.floorMod(dx, 60) < 40 ? WorldCoverSource.WATER : WorldCoverSource.BARE)) {
            world.generator.enableAlpineFaces();
            world.generator.enableReliefV3();
            for (int turn = 0; turn < 2; turn++) {
                boolean preview = turn == order;
                world.generator.previewing(preview ? level : 0);
                try {
                    seen[order * 2 + (preview ? 0 : 1)] = spots.stream().map(s -> at(world, s[0], s[1], 700, voxel).top().getBlock()).toArray(Block[]::new);
                } finally { world.generator.previewing(0); }
            }
        }
        assertFalse(Arrays.equals(seen[0], seen[1]), "the two covers differ here, or this proves nothing");
        assertArrayEquals(seen[0], seen[2], "previews");
        assertArrayEquals(seen[1], seen[3], "final answers");
    }

    @Test void plantsAndTurfNeedEarthUnderThem() throws Exception {
        var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
        var dry = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 14, 22, 700, ClimateSource.CSA);
        Surface earth = new Surface(plains, Blocks.DIRT.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 200, 210, false,
                io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree.OAK, true);
        Surface lava = new Surface(plains, Blocks.COARSE_DIRT.defaultBlockState(), Blocks.BASALT.defaultBlockState(), 0, 0, 0, 200, 210, false);
        try (var world = world(37.75, -119.53)) {
            world.generator.disableCoarseDirt();
            int rock = 0;
            for (int dx = 0; dx < 600; dx += 3) for (int dz = 0; dz < 600; dz += 7) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                // As imagery hands it over in a world without coarse dirt, then as the surface leaves the generator.
                Surface s = world.generator.withoutCoarseDirt(world.generator.summerDrySoil(earth, WorldCoverSource.SHRUBLAND, dry, x, z, 1));
                assertFalse(s.top().is(Blocks.COARSE_DIRT));
                if (!s.top().is(Blocks.DIRT)) { assertFalse(s.scrub(), () -> "scrub on " + s.top()); if (!s.top().is(Blocks.GRASS_BLOCK)) rock++; }
                assertFalse(world.generator.summerDrySoil(lava, WorldCoverSource.SHRUBLAND, dry, x, z, 1).top().is(Blocks.GRASS_BLOCK), "turf on lava");
            }
            assertTrue(rock > 0);
        }
    }
}
