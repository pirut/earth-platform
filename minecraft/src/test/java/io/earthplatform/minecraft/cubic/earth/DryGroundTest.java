package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What relief v3 paints dry country with: one plateau cut by one valley, laid at real places, looked at close by and at three far levels. */
class DryGroundTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static final int SEA = EarthGenerator.SEA;

    /** A plateau at 1,400 m and a valley across it with sides of 30 degrees and a floor 400 m wide that dips 40 m to its middle. */
    private static double valley(double dx, double dz) {
        double out = Math.abs(dz);
        return out < 200 ? 800 - 40 * Math.cos(out / 200 * Math.PI / 2) : Math.min(1400, 800 + (out - 200) * 0.58);
    }

    private static void desert(double[] at, CanyonBedsTest.Use use) throws Exception { CanyonBedsTest.worlds(at, DryGroundTest::valley, ClimateSource.BWH, 23, 32, 100, WorldCoverSource.BARE, use); }

    private static boolean orange(BlockState s) { return s.is(Blocks.RED_SAND) || s.is(Blocks.RED_SANDSTONE) || s.is(Blocks.ORANGE_TERRACOTTA) || s.is(Blocks.RED_TERRACOTTA); }

    private static boolean reddish(BlockState s) { return orange(s) || s.is(Blocks.TERRACOTTA) || s.is(Blocks.GRANITE); }

    private static boolean sand(BlockState s) { return s.is(Blocks.SAND) || s.is(Blocks.RED_SAND); }

    /** The share of a strip's ground with a top of some kind, from {@code from} to {@code to} blocks south of the valley's middle, in voxels of {@code 1 << level}. */
    private static double share(EarthGenerator earth, int x, int z, int from, int to, int level, Predicate<BlockState> kind) { return seen(earth, x, z, from, to, level).entrySet().stream().filter(e -> kind.test(e.getKey())).mapToDouble(Map.Entry::getValue).sum(); }

    private static Map<BlockState, Double> seen(EarthGenerator earth, int x, int z, int from, int to, int level) {
        var seen = new HashMap<BlockState, Double>();
        int n = 1500, voxel = 1 << level;
        for (int k = 0; k < n; k++) {
            int bx = Math.floorDiv(x - 700 + k * 389 % 1400, voxel) * voxel + voxel / 2, bz = Math.floorDiv(z + from + k * 97 % (to - from), voxel) * voxel + voxel / 2;
            seen.merge(earth.surface(bx, bz, earth.surfaceY(bx, bz), Integer.MIN_VALUE, 4, voxel, null).top(), 1.0 / n, Double::sum);
        }
        return seen;
    }

    private static final Map<String, double[]> NOT_RED = Map.of("Hoover Dam", new double[] {35.995, -114.80}, "Death Valley", new double[] {36.45, -116.87}, "Atacama coast", new double[] {-24.5, -70.3},
            "Atacama core", new double[] {-24.0, -69.3}, "Socotra", new double[] {12.50, 53.98}, "Jebel Shams", new double[] {23.24, 57.26}, "Masada", new double[] {31.32, 35.35},
            "St Catherine", new double[] {28.54, 33.95}, "Fuerteventura", new double[] {28.35, -14.05}, "Guadalupe", new double[] {29.03, -118.28});

    /** Layered country was found by its climate and shape alone, and all of it got the red canyons of the American Southwest. */
    @Test void rockThatIsNotRedHasNoRedGround() throws Exception {
        for (var place : NOT_RED.entrySet()) desert(place.getValue(), (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double orange = share(v3, x, z, -1200, 1200, level, DryGroundTest::orange);
                assertTrue(orange < 0.02, place.getKey() + " level " + level + ": " + orange + " " + seen(v3, x, z, -1200, 1200, level));
            }
        });
    }

    @Test void redRockStaysRed() throws Exception {
        for (double[] at : List.of(new double[] {36.10, -112.10}, new double[] {37.25, -112.95}, new double[] {29.57, 35.42}, new double[] {26.62, 37.93})) desert(at, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double red = share(v3, x, z, 260, 1100, level, DryGroundTest::reddish);
                assertTrue(red > 0.5, at[0] + ", " + at[1] + " level " + level + ": " + red + " " + seen(v3, x, z, 260, 1100, level));
            }
        });
    }

    /** Pale sand lay in patches with hard edges on every slope. It gathers on the valley floor, between grit, and as red as the rock. */
    @Test void sandLiesInHollowsAndNotOnSlopes() throws Exception {
        for (var at : List.of(new double[] {12.50, 53.98}, new double[] {36.10, -112.10}, new double[] {23.24, 57.26})) desert(at, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double slope = share(v3, x, z, 300, 1000, level, DryGroundTest::sand), floor = share(v3, x, z, -60, 60, level, s -> sand(s) || s.is(Blocks.WHITE_TERRACOTTA));
                assertTrue(slope < 0.01, at[0] + " level " + level + " slope " + slope);
                assertTrue(floor > 0.12 && floor < 0.85, at[0] + " level " + level + " floor " + floor);
            }
        });
    }

    /**
     * What a place is painted with does not change with the distance it is seen from. Drifts and streaks too small for the voxels of the third level
     * give way there to the ground they lie on: it may have less of them, but it is about as bright and has nothing on it that is not there close by.
     */
    @Test void nearAndFarHaveTheSameColours() throws Exception {
        for (var place : NOT_RED.entrySet()) desert(place.getValue(), (v2, v3, x, z) -> {
            var near = seen(v3, x, z, -1200, 1200, 0);
            for (int level = 1; level <= 3; level++) {
                var far = seen(v3, x, z, -1200, 1200, level);
                double apart = 0;
                for (BlockState s : near.keySet()) apart += Math.abs(near.get(s) - far.getOrDefault(s, 0.0));
                for (BlockState s : far.keySet()) if (!near.containsKey(s)) apart += far.get(s);
                double strange = far.entrySet().stream().filter(e -> near.getOrDefault(e.getKey(), 0.0) < 0.01).mapToDouble(Map.Entry::getValue).sum();
                String seen = place.getKey() + " level " + level + ": " + near + " " + far;
                assertTrue(level == 3 || apart / 2 < 0.12, apart / 2 + " " + seen);
                assertTrue(strange < 0.02, strange + " " + seen);
                assertEquals(bright(near), bright(far), 7, seen);
            }
        });
    }

    private static double bright(Map<BlockState, Double> seen) { return seen.entrySet().stream().mapToDouble(e -> e.getValue() * DryGroundRulesTest.bright(e.getKey())).sum(); }

    /** Only what the ground is made of is new, never its height. */
    @Test void theGroundKeepsItsShape() throws Exception {
        desert(NOT_RED.get("Hoover Dam"), (v2, v3, x, z) -> {
            for (int d = -1500; d < 1500; d += 7) assertEquals(v2.surfaceY(x + d / 3, z + d), v3.surfaceY(x + d / 3, z + d), "at " + d);
        });
    }

    /** The Namib's dunes are sand on their steepest faces too. */
    @Test void aDuneHasNoRockHoweverSteep() throws Exception {
        for (double rise : new double[] {0.5, 0.73, 1.2}) CanyonBedsTest.worlds(new double[] {-24.73, 15.47}, (dx, dz) -> 900 + dx * rise, ClimateSource.BWH, 30, 33, 45, WorldCoverSource.BARE, (v2, v3, x, z) ->
            assertEquals(1, share(v3, x, z, -300, 300, 0, s -> s.is(Blocks.RED_SAND)), 1e-9, "rise " + rise));
    }

    /** What the blocks of an even slope are made of: the tops, or what lies under them and shows on its steps. */
    private static Map<BlockState, Double> slope(EarthGenerator earth, int x, int z, double rise, int level, boolean side) {
        var seen = new HashMap<BlockState, Double>();
        int n = 1500, voxel = 1 << level, steps = (int) Math.ceil(2 * rise);
        for (int k = 0; k < n; k++) {
            int bx = Math.floorDiv(x - 700 + k * 389 % 1400, voxel) * voxel + voxel / 2, bz = Math.floorDiv(z - 300 + k * 97 % 600, voxel) * voxel + voxel / 2;
            var ground = earth.surface(bx, bz, earth.surfaceY(bx, bz), Integer.MIN_VALUE, steps, voxel, null);
            seen.merge(side ? ground.under() : ground.top(), 1.0 / n, Double::sum);
        }
        return seen;
    }

    private static double of(Map<BlockState, Double> seen, Block... blocks) { return seen.entrySet().stream().filter(e -> List.of(blocks).contains(e.getKey().getBlock())).mapToDouble(Map.Entry::getValue).sum(); }

    private static void slopes(double[] at, double rise, int cover, CanyonBedsTest.Use use) throws Exception {
        CanyonBedsTest.worlds(at, (dx, dz) -> 1400 + Math.max(-900, Math.min(900, dz * rise)), ClimateSource.BWH, 23, 32, 100, cover, use);
    }

    /** From a slope of 0.6 on the coarse map took over again, which calls both places sandstone: a third of Hoover Dam's old lava was sandstone and terracotta close by, two thirds of it far off. */
    @Test void steepVolcanicHillsAreNoSandstone() throws Exception {
        for (double[] at : new double[][] {{36.016, -114.737}, {28.35, -14.05}}) for (double rise : new double[] {0.6, 0.9, 1.1, 1.3}) slopes(at, rise, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) for (boolean side : new boolean[] {false, true}) {
                var seen = slope(v3, x, z, rise, level, side);
                assertEquals(0, of(seen, Blocks.SANDSTONE, Blocks.TERRACOTTA, Blocks.CALCITE, Blocks.DIORITE, Blocks.BLACKSTONE), at[0] + " rise " + rise + " level " + level + ": " + seen);
            }
        });
    }

    /** The finer map has the last word on walls of any steepness: granite the coarse map calls basalt, and old dark rock that passed for young lava and got its black specks. */
    @Test void sheerWallsAreTheRockOfTheFinerMap() throws Exception {
        for (double[] at : new double[][] {{35.975, -117.975}, {36.016, -114.737}, {29.73, -114.72}, {28.54, 33.95}}) for (double rise : new double[] {1.3, 2.6}) slopes(at, rise, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                var side = slope(v3, x, z, rise, level, true);
                assertEquals(0, of(side, Blocks.SMOOTH_BASALT, Blocks.BLACKSTONE, Blocks.CALCITE, Blocks.DIORITE, Blocks.SANDSTONE), at[0] + " rise " + rise + " level " + level + ": " + side);
                assertEquals(0, of(slope(v3, x, z, rise, level, false), Blocks.BLACKSTONE, Blocks.CALCITE, Blocks.DIORITE, Blocks.SANDSTONE, Blocks.TERRACOTTA));
            }
        });
    }

    /** Sand seas, pale, tan and red, two of them rock on both maps: from a slope of 0.14 on their sides showed banded rock, and from 0.36 nothing else. */
    private static final Map<String, double[]> DUNES = Map.ofEntries(Map.entry("Liwa", new double[] {22.88, 53.78}), Map.entry("Erg Chebbi", new double[] {31.15, -3.98}), Map.entry("Grand Erg Oriental", new double[] {31.0, 7.5}),
            Map.entry("Nafud", new double[] {28.3, 40.5}), Map.entry("Taklamakan", new double[] {38.5, 82.0}), Map.entry("Badain Jaran", new double[] {39.85, 102.1}), Map.entry("Great Sand Sea", new double[] {26.6, 26.3}),
            Map.entry("Wahiba", new double[] {22.0, 58.7}), Map.entry("Ubari", new double[] {26.9, 13.2}), Map.entry("Algodones", new double[] {32.95, -115.1}), Map.entry("Huacachina", new double[] {-14.09, -75.77}),
            Map.entry("White Sands", new double[] {32.82, -106.27}), Map.entry("Sossusvlei", new double[] {-24.73, 15.30}), Map.entry("pale Namib", new double[] {-24.3, 14.9}), Map.entry("Dunhuang", new double[] {40.04, 94.62}),
            Map.entry("Rig-e Yalan", new double[] {30.3, 59.45}), Map.entry("Erg Iguidi", new double[] {27.6, -4.6}), Map.entry("Cerro Blanco", new double[] {-14.87, -74.83}), Map.entry("Kelso", new double[] {34.91, -115.74}));

    /** Rock as bright as sand or on ground mapped as loose, and hills that stand in the sand or beside it. */
    private static final Map<String, double[]> NO_DUNES = Map.ofEntries(Map.entry("Wadi Rum", new double[] {29.57, 35.42}), Map.entry("Hisma", new double[] {28.6, 35.5}), Map.entry("AlUla", new double[] {26.62, 37.93}),
            Map.entry("Tassili", new double[] {25.6, 9.0}), Map.entry("Ennedi", new double[] {17.05, 21.9}), Map.entry("Monument Valley", new double[] {36.98, -110.10}), Map.entry("Fossil Rock", new double[] {25.155, 55.838}),
            Map.entry("Jebel Faya", new double[] {25.10, 55.835}), Map.entry("Jebel Buhais", new double[] {25.02, 55.795}), Map.entry("Mides", new double[] {34.40, 7.92}), Map.entry("Font's Point", new double[] {33.26, -116.23}),
            Map.entry("Theban Hills", new double[] {25.72, 32.58}), Map.entry("Valley of the Kings", new double[] {25.74, 32.60}), Map.entry("White Desert", new double[] {27.3, 28.1}), Map.entry("Lut kaluts", new double[] {30.6, 58.0}),
            Map.entry("Siwa escarpment", new double[] {29.3, 25.5}), Map.entry("Paracas", new double[] {-13.85, -76.3}), Map.entry("Umm Sinman", new double[] {28.01, 40.91}));

    @Test void dunesAreSandAsFarAsSandCanLie() throws Exception {
        for (var place : DUNES.entrySet()) for (double rise : new double[] {0.16, 0.3, 0.5, 0.65}) slopes(place.getValue(), rise, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) for (boolean side : new boolean[] {false, true}) {
                var seen = slope(v3, x, z, rise, level, side);
                double sand = seen.entrySet().stream().filter(e -> side ? e.getKey().is(Blocks.SANDSTONE) || e.getKey().is(Blocks.RED_SANDSTONE) : sand(e.getKey())).mapToDouble(Map.Entry::getValue).sum();
                assertEquals(1, sand, 1e-9, place.getKey() + " rise " + rise + " level " + level + ": " + seen);
                assertEquals(null, v3.layers(x, z), place.getKey());
            }
        });
    }

    /** No measure told sand from rock: a rule by brightness, loose ground and walls near by took these hills for dunes, or those dunes for rock. Where the seas are is known by name now. */
    @Test void rockOutsideTheSandSeasStaysRock() throws Exception {
        for (var place : NO_DUNES.entrySet()) for (double rise : new double[] {0.4, 0.65}) slopes(place.getValue(), rise, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                var seen = slope(v3, x, z, rise, level, false);
                assertTrue(of(seen, Blocks.SAND, Blocks.RED_SAND) < 0.02, place.getKey() + " rise " + rise + " level " + level + ": " + seen);
            }
        });
    }

    /** At the edge of a sea its sand runs out over some kilometres, at every level alike, and no answer depends on the one before. */
    @Test void aSandSeaHasASoftEdge() throws Exception {
        int mixed = 0;
        for (double lat = 23.49; lat < 23.585; lat += 0.01) {
            int[] found = new int[1];
            slopes(new double[] {lat, 53.3}, 0.5, WorldCoverSource.BARE, (v2, v3, x, z) -> {
                int n = 400, near = 0, far = 0;
                boolean[] sand = new boolean[n];
                for (int k = 0; k < n; k++) {
                    int bx = Math.floorDiv(x - 700 + k * 389 % 1400, 8) * 8 + 4, bz = Math.floorDiv(z - 300 + k * 97 % 600, 8) * 8 + 4;
                    if (sand[k] = sand(v3.surface(bx, bz, v3.surfaceY(bx, bz), Integer.MIN_VALUE, 1, 1, null).top())) near++;
                    if (sand(v3.surface(bx, bz, v3.surfaceY(bx, bz), Integer.MIN_VALUE, 1, 8, null).top())) far++;
                }
                for (int k = n - 1; k >= 0; k--) {
                    int bx = Math.floorDiv(x - 700 + k * 389 % 1400, 8) * 8 + 4, bz = Math.floorDiv(z - 300 + k * 97 % 600, 8) * 8 + 4;
                    assertEquals(sand[k], sand(v3.surface(bx, bz, v3.surfaceY(bx, bz), Integer.MIN_VALUE, 1, 1, null).top()));
                }
                assertEquals(near, far, 0.12 * n);
                found[0] = near;
            });
            if (found[0] > 20 && found[0] < 380) mixed++;
        }
        assertTrue(mixed > 0);
    }

    /** Young lava under scrub and grass was painted from the coarse map, which has sandstone there, and in old lava's brown clay. */
    @Test void youngLavaIsLavaUnderScrubAndGrassToo() throws Exception {
        for (double[] at : new double[][] {{29.05, -13.65}, {29.03, -118.28}, {18.79, -110.97}, {-0.80, -91.10}}) for (int cover : new int[] {WorldCoverSource.SHRUBLAND, WorldCoverSource.GRASSLAND, WorldCoverSource.BARE})
            for (double rise : new double[] {0.3, 0.7, 2}) CanyonBedsTest.worlds(at, (dx, dz) -> 620 + Math.max(-600, Math.min(600, dz * rise)), ClimateSource.BWH, 23, 32, 100, cover, (v2, v3, x, z) -> {
                for (int level = 0; level <= 3; level += 3) for (boolean side : new boolean[] {false, true}) {
                    var seen = slope(v3, x, z, rise, level, side);
                    for (BlockState s : seen.keySet()) assertTrue(!s.getBlock().getDescriptionId().matches(".*(sandstone|terracotta|granite|diorite|calcite|andesite)"), at[0] + " cover " + cover + " rise " + rise + " level " + level + ": " + seen);
                }
            });
    }

    /** Young lava keeps its own look: black and grey. */
    @Test void youngLavaStaysBlack() throws Exception {
        slopes(new double[] {29.05, -13.65}, 0.3, WorldCoverSource.BARE, (v2, v3, x, z) -> assertTrue(of(slope(v3, x, z, 0.3, 0, true), Blocks.SMOOTH_BASALT) > 0.6, slope(v3, x, z, 0.3, 0, true).toString()));
    }

    /** Old lava rusts as red as the Namib's sand, and was laid in orange sand for it, bare and under scrub. */
    @Test void rustyVolcanicGroundIsNoRedSand() throws Exception {
        for (double[] at : new double[][] {{-25.975, -70.425}, {-21.375, -68.575}, {29.03, -118.28}}) for (int cover : new int[] {WorldCoverSource.BARE, WorldCoverSource.SHRUBLAND}) slopes(at, 0.01, cover, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                var seen = slope(v3, x, z, 0.01, level, false);
                assertTrue(of(seen, Blocks.RED_SAND, Blocks.ORANGE_TERRACOTTA, Blocks.WHITE_TERRACOTTA) < 0.02, at[0] + " cover " + cover + " level " + level + ": " + seen);
            }
        });
        // Real dunes stay.
        slopes(new double[] {-24.73, 15.47}, 0.3, WorldCoverSource.BARE, (v2, v3, x, z) -> assertTrue(of(slope(v3, x, z, 0.3, 0, false), Blocks.RED_SAND) > 0.9));
    }

    /** A plain's single stones are its own, and not the rock of the hills round it. */
    @Test void aLimestonePlainHasNoAndesiteOnIt() throws Exception {
        slopes(new double[] {23.24, 57.26}, 0.01, WorldCoverSource.BARE, (v2, v3, x, z) -> assertEquals(0, of(slope(v3, x, z, 0.01, 0, false), Blocks.ANDESITE), slope(v3, x, z, 0.01, 0, false).toString()));
    }

    /** A terrace 180 m high with a sheer front, where the engine finds no layered country. */
    private static double terrace(double dx, double dz) { return dz < 0 ? 600 : Math.min(780, 600 + dz * 12); }

    /** Each height of a cliff has its bed, near and far. Outside layered country a cliff was one block from rim to foot, the one its top lay in. */
    @Test void aCliffOutsideLayeredCountryHasItsBeds() throws Exception {
        for (double[] at : new double[][] {{23.24, 57.26}, {31.32, 35.35}, {-23.63, 132.73}}) CanyonBedsTest.worlds(at, DryGroundTest::terrace, ClimateSource.BWH, 23, 32, 100, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            assertEquals(null, v2.layers(x, z));
            var near = new HashMap<Integer, BlockState>();
            var cubes = new HashMap<Long, LevelChunkSection>();
            int[] ground = new int[2];
            for (int dz = -4; dz <= 20; dz++) {
                int bx = x + 3, bz = z + dz;
                v3.ground(bx, bz, ground);
                int top = ground[0];
                v3.ground(bx, bz - 1, ground);
                // What the step down to the next column shows.
                for (int y = ground[0] + 1; y < top; y++) {
                    int cy = y >> 4;
                    BlockState s = cubes.computeIfAbsent((long) cy << 32 | bz >> 4 & 0xFFFFFFFFL, c -> v3.generate(bx >> 4, cy, bz >> 4)).getBlockState(bx & 15, y & 15, bz & 15);
                    if (!s.getBlock().getDescriptionId().endsWith("_ore")) near.put(y, s);
                }
            }
            assertTrue(near.size() > 110, "the cliff shows " + near.size());
            assertTrue(new HashSet<>(near.values()).size() >= 3, at[0] + ": " + new HashSet<>(near.values()));
            int same = 0;
            for (var e : near.entrySet()) if (v3.layers(x + 3, z + 8).at(e.getKey()) == e.getValue()) same++;
            assertTrue(same > 0.9 * near.size(), at[0] + ": level beds " + same + " of " + near.size());
            for (int level = 2; level <= 3; level++) {
                int v = 1 << level, width = 16 * v, cx = Math.floorDiv(x, width), cz = Math.floorDiv(z + 8, width), i = (Math.floorDiv(z + 8, v) & 15) << 4 | Math.floorDiv(x, v) & 15;
                var column = new FarColumn();
                v3.farColumn(level, cx, cz, column);
                var far = new HashSet<BlockState>();
                for (int s = 0; s < column.sections.size(); s++) if (column.sections.get(s) != null) for (int y = 0; y < 16; y++) {
                    int height = (column.bottom * 16 + s * 16 + y) * v;
                    if (height > SEA + 620 && height < SEA + 700) far.add(column.sections.get(s).getBlockState(i & 15, y, i >> 4));
                }
                assertTrue(far.size() >= 2, at[0] + " level " + level + ": " + far);
            }
        });
    }

    /** The floor of American desert scrub, near by: cacti in drifts of sand, and dead bushes where they can stay. */
    @Test void desertScrubKeepsItsCactiAndBushes() throws Exception {
        for (double[] at : new double[][] {{32.25, -111.2}, {32.0, -112.8}, {29.73, -114.72}, {26.62, 37.93}, {36.43, -114.51}, {36.15, -115.43}}) CanyonBedsTest.worlds(at, (dx, dz) -> 700 + dx * 0.01, ClimateSource.BWH, 22, 31, 250, WorldCoverSource.SHRUBLAND, (v2, v3, x, z) -> {
            int[] old = plants(v2, x, z), now = plants(v3, x, z);
            String seen = at[0] + ": " + java.util.Arrays.toString(old) + " before, " + java.util.Arrays.toString(now) + " after, of " + now[3];
            assertTrue(now[0] >= 0.6 * old[0] && now[0] <= 2 * old[0], "cacti, bushes, loose bushes " + seen);
            assertTrue(now[1] > 0.7 * old[1] && now[1] < 1.4 * old[1], "cacti, bushes, loose bushes " + seen);
            assertEquals(0, now[2], "cacti, bushes, loose bushes " + seen);
        });
    }

    /** Cacti, dead bushes, those of them on ground that drops them at the next update, and the columns looked at. */
    private static int[] plants(EarthGenerator earth, int x, int z) {
        int[] found = new int[4], ground = new int[2];
        for (int c = 0; c < 400; c++) {
            int cx = (x >> 4) + c % 20 * 3, cz = (z >> 4) + c / 20 * 3;
            var cubes = new HashMap<Integer, LevelChunkSection>();
            for (int k = 0; k < 256; k++) {
                earth.ground((cx << 4) + (k & 15), (cz << 4) + (k >> 4), ground);
                int y = ground[0];
                BlockState on = cubes.computeIfAbsent(y + 1 >> 4, cy -> earth.generate(cx, cy, cz)).getBlockState(k & 15, y + 1 & 15, k >> 4);
                found[3]++;
                if (on.is(Blocks.CACTUS)) found[0]++;
                if (!on.is(Blocks.DEAD_BUSH)) continue;
                found[1]++;
                BlockState under = cubes.computeIfAbsent(y >> 4, cy -> earth.generate(cx, cy, cz)).getBlockState(k & 15, y & 15, k >> 4);
                String name = under.getBlock().getDescriptionId();
                if (!name.endsWith("terracotta") && !name.endsWith("sand") && !name.endsWith("dirt")) found[2]++;
            }
        }
        return found;
    }

    /** A world without the rock maps goes by the regions it always went by. */
    @Test void aWorldWithoutTheMapsStillHasItsOutback() throws Exception {
        var chelsa = EarthForestPlacementTest.chelsa(2962, 3052, 1000, ClimateSource.BWH);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -25.2, 131.0, (dx, dz) -> 600, (dx, dz) -> WorldCoverSource.SHRUBLAND);
             var climate = new ClimateSource(java.net.URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(-25.2, 131.0), world.tiles, world.cover, climate, null);
            earth.data(null, false, false);
            earth.enableReliefV3();
            assertTrue(share(earth, world.homeX, world.homeZ, -1200, 1200, 0, s -> s.is(Blocks.RED_SAND)) > 0.5, () -> seen(earth, world.homeX, world.homeZ, -1200, 1200, 0).toString());
        } finally { chelsa.stop(0); }
    }
}
