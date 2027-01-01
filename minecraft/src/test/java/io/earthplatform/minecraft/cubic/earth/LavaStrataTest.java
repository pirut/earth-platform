package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.DoubleBinaryOperator;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Relief v3 shows the coloured beds of layered rock only where the rock map has no lava: one dry plateau cut by one valley,
 * laid once at the Grand Canyon and once on Tenerife, near and at the first far levels.
 */
class LavaStrataTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static final double[] CANYON = {36.1, -112.1}, TENERIFE = {28.32, -16.6};
    /** Level ground at the climate map's own height, where summers are hot. */
    private static final double LOW = EarthForestPlacementTest.HEIGHT;

    /** A plateau at 2,000 m and a valley across it, 3 km wide at the top, with its floor at 700 m. */
    private static double valley(double dx, double dz) { return Math.max(700, Math.min(2000, 700 + (Math.abs(dz) - 200) * 1.0)); }

    private interface Use { void run(EarthGenerator v2, EarthGenerator v3, int x, int z) throws Exception; }

    private static void worlds(double[] at, DoubleBinaryOperator heights, int koppen, int rain, Use use) throws Exception { worlds(at, heights, koppen, rain, WorldCoverSource.SHRUBLAND, use); }

    private static void worlds(double[] at, DoubleBinaryOperator heights, int koppen, int rain, int cover, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa(2731 + 180, 2731 + 240, rain * 10, koppen);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], heights, (dx, dz) -> cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var made = new ArrayList<EarthGenerator>();
            for (int k = 0; k < 2; k++) {
                var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null);
                earth.data(null, true, false);
                if (k == 0) earth.enableReliefV2(); else earth.enableReliefV3();
                made.add(earth);
            }
            use.run(made.get(0), made.get(1), world.homeX, world.homeZ);
        } finally { chelsa.stop(0); }
    }

    /** A dry steppe, where layered country is looked for. */
    private static void steppe(double[] at, Use use) throws Exception { worlds(at, LavaStrataTest::valley, ClimateSource.BSH, 380, use); }

    /** What slopes at the Grand Canyon are made of: a {@link #bed}, or the duller rock between the red ones. */
    private static boolean canyon(BlockState s) { return bed(s) || s.is(Blocks.GRANITE) || s.is(Blocks.PACKED_MUD) || s.is(Blocks.DRIPSTONE_BLOCK); }

    /** A bed of the coloured sequences. Not counted are granite, veins of which lie in any stone, and light grey terracotta, the soil under cold steppe's sagebrush. */
    private static boolean bed(BlockState s) {
        return s.getBlock().getDescriptionId().endsWith("terracotta") && !s.is(Blocks.LIGHT_GRAY_TERRACOTTA) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE);
    }

    /** The share of blocks of one kind down the valley's side: a far level's tops, or near all the ground's outer blocks. */
    private static double share(EarthGenerator earth, int homeX, int homeZ, int level, Predicate<BlockState> kind) {
        int all = 0, of = 0;
        for (int d = 400; d < 1300; d += 16 << level) {
            if (level == 0) {
                int[] at = new int[2];
                int cx = homeX >> 4, cz = homeZ + d >> 4;
                var cubes = new java.util.HashMap<Integer, LevelChunkSection>();
                for (int k = 0; k < 256; k += 5) {
                    int x = (cx << 4) + (k & 15), z = (cz << 4) + (k >> 4);
                    earth.ground(x, z, at);
                    for (int y = at[0]; y > at[0] - 3; y--) {
                        all++;
                        if (kind.test(cubes.computeIfAbsent(y >> 4, cy -> earth.generate(cx, cy, cz)).getBlockState(x & 15, y & 15, z & 15))) of++;
                    }
                }
                continue;
            }
            var column = new FarColumn();
            earth.farColumn(level, homeX >> 4 + level, homeZ + d >> 4 + level, column);
            for (int k = 0; k < 256; k++) for (int y = column.sections.size() * 16 - 1; y >= 0; y--) {
                var section = column.sections.get(y >> 4);
                BlockState s = section == null ? Blocks.AIR.defaultBlockState() : section.getBlockState(k & 15, y & 15, k >> 4);
                if (s.isAir()) continue;
                all++;
                if (kind.test(s)) of++;
                break;
            }
        }
        return of / (double) all;
    }

    @Test void theSameValleyShowsItsBedsAtTheGrandCanyonAndNoneOnTenerife() throws Exception {
        steppe(CANYON, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                double beds = share(v3, x, z, level, LavaStrataTest::canyon);
                // The first far level keeps soil on the same slopes as the ground up close, whose blocks here are counted three deep.
                assertTrue(beds > (level == 1 ? 0.35 : 0.6), "level " + level + " shows " + beds);
                assertTrue(share(v2, x, z, level, LavaStrataTest::bed) > 0.6, "v2 level " + level);
            }
        });
        steppe(TENERIFE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                assertEquals(0, share(v3, x, z, level, LavaStrataTest::bed), "level " + level);
                // Worlds that have them keep them.
                assertTrue(share(v2, x, z, level, LavaStrataTest::bed) > 0.6, "v2 level " + level);
            }
        });
    }

    @Test void lavaKeepsTheShapeItHad() throws Exception {
        steppe(TENERIFE, (v2, v3, x, z) -> {
            int[] before = new int[2], after = new int[2];
            for (int d = -1500; d < 1500; d += 7) {
                v2.ground(x + d / 3, z + d, before);
                v3.ground(x + d / 3, z + d, after);
                assertArrayEquals(before, after, "at " + d);
            }
        });
    }

    /** A place on Gran Canaria's coast where, for a kilometre and a half round, the rock map has no class but lava a cell away, and none half a cell away at the place itself. */
    private static double[] coast() {
        EarthMaps maps = EarthMaps.get();
        for (double lat = 27.725; lat < 28.2; lat += 0.005) for (double lon = -15.875; lon < -15.3; lon += 0.005) {
            double up = 1 / 111_195.0, over = up / Math.cos(Math.toRadians(lat));
            boolean inside = !lava(maps, lat, lon, 2750 * up, 2750 * over);
            for (int k = 0; inside && k < 9; k++) {
                double y = lat + (k / 3 - 1) * 1500 * up, w = lon + (k % 3 - 1) * 1500 * over;
                inside = maps.rock(y, w) == EarthMaps.NO_ROCK && (lava(maps, y, w, 2750 * up, 2750 * over) || lava(maps, y, w, 5500 * up, 5500 * over));
            }
            if (inside) return new double[] {lat, lon};
        }
        throw new AssertionError("no such coast");
    }

    private static boolean lava(EarthMaps maps, double lat, double lon, double up, double over) {
        return EarthMaps.volcanic(maps.rock(lat + up, lon)) || EarthMaps.volcanic(maps.rock(lat - up, lon))
                || EarthMaps.volcanic(maps.rock(lat, lon + over)) || EarthMaps.volcanic(maps.rock(lat, lon - over));
    }

    /** The rock map's cells along a coast are sea: Gran Canaria's cliffs there are lava as the rest of it is. */
    @Test void aCoastWithoutARockClassGoesByTheLandBesideIt() throws Exception {
        steppe(coast(), (v2, v3, x, z) -> {
            assertNotNull(v2.layers(x, z + 700));
            for (int d = -900; d <= 900; d += 50) assertEquals(null, v3.layers(x + d / 2, z + d), "at " + d);
        });
    }

    /** A strip of lava narrower than the reach of a cell and a bit is not passed over: El Hierro's, from the sea south of it. */
    @Test void aNarrowStripOfLavaIsFoundFromTheCoast() throws Exception {
        var rock = EarthGenerator.class.getDeclaredMethod("rock", int.class, int.class);
        rock.setAccessible(true);
        steppe(new double[] {27.73, -18.0}, (v2, v3, x, z) -> {
            int cell = (int) Math.floor(5500 / v3.metresPerBlock(x, z)), found = 0;
            for (int dz = -12000; dz <= 12000; dz += 200) for (int dx = -12000; dx <= 12000; dx += 200) {
                int bx = x + dx, bz = z + dz;
                if ((int) rock.invoke(v3, bx, bz) != EarthMaps.NO_ROCK || beside(rock, v3, bx, bz, cell) || !beside(rock, v3, bx, bz, cell / 2)) continue;
                found++;
                assertEquals(null, v3.layers(bx, bz));
            }
            assertTrue(found > 0, "columns such a strip lies between " + found);
        });
    }

    private static boolean beside(java.lang.reflect.Method rock, EarthGenerator earth, int x, int z, int out) throws Exception {
        return EarthMaps.volcanic((int) rock.invoke(earth, x + out, z)) || EarthMaps.volcanic((int) rock.invoke(earth, x - out, z))
                || EarthMaps.volcanic((int) rock.invoke(earth, x, z + out)) || EarthMaps.volcanic((int) rock.invoke(earth, x, z - out));
    }

    private static java.util.Map<String, Double> kinds(EarthGenerator earth, int x, int z, int level) {
        var seen = new java.util.TreeMap<String, Double>();
        share(earth, x, z, level, s -> { seen.merge(s.getBlock().getDescriptionId(), 1.0, Double::sum); return true; });
        return seen;
    }

    /** Its bare slopes are lava too, not the coloured bands of a dry cliff, and as black as those inland; worlds that have the bands keep them. */
    @Test void aLavaCoastsBareSlopesAreLavaNearAndFar() throws Exception {
        Predicate<BlockState> lava = s -> s.is(Blocks.SMOOTH_BASALT) || s.is(Blocks.BASALT) || s.is(Blocks.BLACKSTONE) || s.is(Blocks.TUFF) || s.is(Blocks.STONE) || s.is(Blocks.COARSE_DIRT);
        for (double[] at : List.of(coast(), TENERIFE)) worlds(at, LavaStrataTest::valley, ClimateSource.BSH, 380, WorldCoverSource.BARE, (v2, v3, x, z) -> {
            for (int level = 0; level <= 3; level++) {
                assertEquals(0, share(v3, x, z, level, LavaStrataTest::bed), "level " + level);
                int l = level;
                assertTrue(share(v3, x, z, level, lava) > 0.95, () -> "level " + l + ": " + kinds(v3, x, z, l));
                assertTrue(share(v2, x, z, level, LavaStrataTest::bed) > 0.6, "v2 level " + level);
            }
            // Footpaths over them are laid in stone, as on any lava.
            for (int d = 400; d < 1300; d += 40) assertTrue(v3.ledge(x + d, z + d, 1).is(Blocks.STONE), "path at " + d);
        });
    }

    @Test void dryScrubOnLavaHasNoLimestone() throws Exception {
        for (double[] at : List.of(CANYON, TENERIFE)) worlds(at, (dx, dz) -> LOW, ClimateSource.CSA, 450, (v2, v3, x, z) -> {
            int[] pale = new int[2];
            for (int k = 0; k < 4000; k++) {
                int cx = x + k % 64 * 9, cz = z + k / 64 * 9;
                for (int v = 0; v < 2; v++) if ((v == 0 ? v2 : v3).surface(cx, cz, EarthGenerator.SEA + (int) LOW, Integer.MIN_VALUE, 0, 1 << k % 4, null).top().is(Blocks.DIORITE)) pale[v]++;
            }
            assertTrue(pale[0] > 40, "v2 " + pale[0]);
            if (at == TENERIFE) assertEquals(0, pale[1]); else assertEquals(pale[0], pale[1]);
        });
    }

    /** Along the edge of the lava each column answers alike whichever is asked first, and by whichever thread. */
    @Test void everyOrderAndThreadAgree() throws Exception {
        DryMaps maps = DryMaps.get();
        // From one kind of rock to the other: the first such border south of the Grand Canyon.
        double[] edge = null;
        for (double lat = 35.975; edge == null && lat > 34; lat -= 0.05) for (double lon = -113.475; edge == null && lon < -111; lon += 0.05)
            if (DryMaps.volcanic(maps.rock(lat, lon)) && DryMaps.bedded(maps.rock(lat, lon + 0.05))) edge = new double[] {lat, lon + 0.025};
        assertNotNull(edge);
        double[] at = edge;
        steppe(at, (v2, v3, x, z) -> {
            var order = new ArrayList<>(IntStream.range(0, 4000).boxed().toList());
            Collections.shuffle(order, new Random(5));
            boolean[] first = new boolean[4000], second = new boolean[4000];
            for (int k : order) first[k] = v3.layers(x + k % 80 * 25 - 1000, z + 500 + k / 80 * 12) != null;
            steppe(at, (other, again, x2, z2) -> IntStream.range(0, 4000).parallel().forEach(k -> second[k] = again.layers(x2 + k % 80 * 25 - 1000, z2 + 500 + k / 80 * 12) != null));
            assertArrayEquals(first, second);
            int beds = 0;
            for (boolean b : first) if (b) beds++;
            assertTrue(beds > 400 && beds < 3600, "both kinds of rock: " + beds);
        });
    }
}
