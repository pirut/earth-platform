package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What stands where a big city stood in a world without cities, on synthetic ground laid at real places. */
class WildTownTest {
    private static final double[] CAIRO = {30.05, 31.24}, LAGOS = {6.52, 3.37}, RIYADH = {24.68, 46.72}, EVERGLADES = {25.75, -80.75},
            SUNDARBANS = {21.95, 89.5}, TIGNES = {45.3, 6.58}, STEPPE = {49.8, 73.1};
    private static final int TOWN = WorldCoverSource.BUILT_UP, BARE = WorldCoverSource.BARE, CROP = WorldCoverSource.CROPLAND, GRASS = WorldCoverSource.GRASSLAND,
            SHRUB = WorldCoverSource.SHRUBLAND, MANGROVES = WorldCoverSource.MANGROVES;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** The ground as it was, as it is in a world without cities, and as it is where no map of roads says so. */
    interface Use { void run(EarthGenerator old, EarthGenerator wild, EarthGenerator v3, int x, int z) throws Exception; }

    private void worlds(double[] at, int koppen, double mean, double warmest, int rain, DoubleBinaryOperator heights, IntBinaryOperator cover, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + mean) * 10), (int) Math.round((273.15 + warmest) * 10), rain * 10, koppen);
        var roads = RoadFixture.map(folder, new Object[] {"", "motorway", at[0] + 0.03, at[1], at[0] + 0.03, at[1] + 0.001});
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], heights, cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var made = new EarthGenerator[3];
            for (int k = 0; k < 3; k++) {
                made[k] = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null, null,
                        new BareEarth(world.tiles, world.cover, null), k == 1 ? roads : null);
                made[k].enableForestV2();
                if (k == 0) made[k].enableReliefV2(); else made[k].enableReliefV3();
            }
            use.run(made[0], made[1], made[2], world.homeX, world.homeZ);
        } finally { chelsa.stop(0); }
    }

    private static BlockState top(EarthGenerator earth, int level, int x, int z) {
        int[] at = new int[2];
        earth.farGround(level, x, z, at);
        Surface made = level == 0 ? earth.surface(x, z, at[0], at[1], 0) : earth.farSurface(level, x, z, at[0], at[1], 0);
        return at[1] == DRY ? made.top() : Blocks.BEDROCK.defaultBlockState();
    }

    /** The share of a square's columns with one of these on top, in percent; the square's middle and half its side. */
    private static double share(EarthGenerator earth, int level, int x, int z, int half, Block... blocks) {
        int found = 0, all = 0, step = Math.max(half / 24, 1 << level);
        for (int j = -half; j < half; j += step) for (int i = -half; i < half; i += step) {
            BlockState top = top(earth, level, (x + i) >> level << level, (z + j) >> level << level);
            all++;
            for (Block block : blocks) if (top.is(block)) { found++; break; }
        }
        return 100.0 * found / all;
    }

    /** A river plain 20 m up with fields west of a city full of bare lots, whose east end stands on the desert 60 m over it. */
    private void cairo(Use use) throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> x < 1600 ? 20 : Math.min(80, 20 + (x - 1600) * 0.3),
                (x, z) -> x < -1700 ? Math.floorMod(z, 500) < 250 ? CROP : GRASS : x > 2900 ? BARE : Math.floorMod(x, 190) < 60 && Math.floorMod(z, 230) < 60 ? BARE : TOWN, use);
    }

    @Test void aDesertRiversCityGoesBackToItsGreenPlainAndSandAtTheEdge() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x - 600, z, 600, Blocks.MUD, Blocks.WATER) > 3, "older worlds keep the marsh they have");
            for (int level : new int[] {0, 3, 4, 5, 6}) {
                assertEquals(0, share(wild, level, x, z, 1400, Blocks.MUD, Blocks.WATER, Blocks.CALCITE, Blocks.DIORITE), "marsh or salt at level " + level);
                assertTrue(share(wild, level, x, z, 1200, Blocks.GRASS_BLOCK) > 97, "green plain at level " + level);
                assertTrue(share(wild, level, x + 2450, z, 250, Blocks.SAND, Blocks.RED_SAND) > 90, "sand over the valley at level " + level);
            }
        });
    }

    @Test void groveAndOpenGrassBothStandOnThePlain() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            int thick = 0, open = 0;
            int[] at = new int[2];
            for (int j = -600; j < 600; j += 40) for (int i = -600; i < 600; i += 40) {
                wild.farGround(0, x + i, z + j, at);
                int trees = wild.surface(x + i, z + j, at[0], at[1], 0).trees();
                if (trees >= 10) thick++; else if (trees <= 1) open++;
                assertTrue(trees * 24 * 256 / 100 <= wild.maxTreeRoll(x + i, z + j, at[0], at[1]) || wild.maxTreeRoll(x + i, z + j, at[0], at[1]) < 0,
                        "the bound the trees are planted by");
            }
            assertTrue(thick > 40 && open > 400, thick + " in groves, " + open + " open");
        });
    }

    @Test void noCityStoodOnASaltPanButARealOneStays() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : BARE, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x, z, 600, Blocks.CALCITE, Blocks.DIORITE) > 90, "the fault");
            for (int level : new int[] {0, 3}) assertEquals(0, share(wild, level, x, z, 800, Blocks.CALCITE, Blocks.DIORITE), "level " + level);
            assertTrue(share(wild, 0, x + 2500, z, 300, Blocks.CALCITE, Blocks.DIORITE) > 90, "the pan beside it");
        });
    }

    @Test void noSawgrassInTheDesertButMappedMarshAndTheEvergladesStay() throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> 20, (x, z) -> x < 0 ? GRASS : WorldCoverSource.WETLAND, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x - 800, z, 600, Blocks.MUD, Blocks.WATER) > 10, "the fault");
            assertEquals(0, share(v3, 0, x - 800, z, 600, Blocks.MUD, Blocks.WATER), "on mapped grass");
            assertTrue(share(v3, 0, x + 800, z, 600, Blocks.MUD, Blocks.WATER) > 10, "on mapped marsh");
        });
        worlds(EVERGLADES, ClimateSource.AW, 24, 28, 1400, (x, z) -> 12, (x, z) -> GRASS, (old, wild, v3, x, z) ->
                assertEquals(share(old, 0, x, z, 800, Blocks.MUD, Blocks.WATER), share(v3, 0, x, z, 800, Blocks.MUD, Blocks.WATER), "the Everglades"));
    }

    @Test void mangrovesStandAtTheWaterNotAllOverALowCity() throws Exception {
        worlds(LAGOS, ClimateSource.AW, 27, 29, 1500, (x, z) -> 3, (x, z) -> Math.abs(x) < 1500 ? TOWN : Math.abs(x) < 4000 ? WorldCoverSource.MANGROVES : WorldCoverSource.TREE_COVER, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x, z, 800, Blocks.MUD) > 50, "the fault");
            assertEquals(0, share(wild, 0, x, z, 800, Blocks.MUD));
        });
    }

    /** As {@link #cairo}, with blocks of flats 36 m high on it that the survey read as ground; streets and lots lie between. */
    private void roofs(Use use) throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> (x < 1600 ? 20 : Math.min(80, 20 + (x - 1600) * 0.3))
                        + (x > -1700 && x < 2900 && Math.floorMod((int) Math.floor(x), 120) < 75 && Math.floorMod((int) Math.floor(z), 120) < 75 ? 36 : 0),
                (x, z) -> x < -1700 ? Math.floorMod(z, 500) < 250 ? CROP : GRASS : x > 2900 ? BARE : TOWN, use);
    }

    @Test void roofsInTheHeightsDoNotTurnThePlainToSandFromAfar() throws Exception {
        roofs((old, wild, v3, x, z) -> {
            for (int level : new int[] {0, 3, 4, 5, 6, 7, 8}) {
                double green = share(wild, level, x - 200, z, 1000, Blocks.GRASS_BLOCK);
                assertTrue(green > 97, "green plain at level " + level + ": " + green);
            }
        });
    }

    @Test void mangrovesAloneRoundATownDoNotMakeItMud() throws Exception {
        worlds(SUNDARBANS, ClimateSource.AM, 27, 29, 2400, (x, z) -> 3, (x, z) -> Math.abs(x) < 1500 && Math.abs(z) < 1500 ? TOWN : MANGROVES, (old, wild, v3, x, z) -> {
            for (int level : new int[] {0, 4, 6}) assertEquals(0, share(wild, level, x, z, 1000, Blocks.MUD), "level " + level);
            assertTrue(share(wild, 0, x + 3000, z, 300, Blocks.MUD) > 50, "the mangroves themselves stay");
        });
    }

    @Test void fieldsFarOffDoNotMakeADesertCityGreen() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : x > 7500 ? CROP : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x, z, 900, Blocks.GRASS_BLOCK)));
    }

    @Test void aTownFarUnderTheFieldsIsNoFloodPlain() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> x < -1000 ? 660 : Math.max(600, 660 - (x + 1000) * 0.2), (x, z) -> x < -1000 ? CROP : x < 1400 ? TOWN : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x + 900, z, 300, Blocks.GRASS_BLOCK)));
    }

    @Test void bareLotsInAWetTropicalCityAreNoDesert() throws Exception {
        worlds(LAGOS, ClimateSource.AW, 27, 29, 1500, (x, z) -> 30, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : x > 2500 ? GRASS : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x, z, 900, Blocks.SAND, Blocks.RED_SAND)));
    }

    /** What the trees are planted by where a column is not made yet may never be under what the column then has. */
    private static int mostOver(EarthGenerator earth, int x, int z, int half, int step) throws Exception {
        var full = Class.forName("io.earthplatform.minecraft.cubic.gen.Trees").getDeclaredMethod("full", SurfaceGenerator.Tree.class);
        full.setAccessible(true);
        int over = Integer.MIN_VALUE;
        int[] at = new int[2];
        for (int j = -half; j < half; j += step) for (int i = -half; i < half; i += step) {
            earth.farGround(0, x + i, z + j, at);
            int bound = earth.maxTreeRoll(x + i, z + j, at[0], at[1]);
            if (bound < 0) continue;
            Surface made = earth.surface(x + i, z + j, at[0], at[1], 0);
            for (int roll = 0; roll < 10; roll++) over = Math.max(over, made.trees() * (int) full.invoke(null, made.tree(roll)) * 256 / 100 - bound);
        }
        return over;
    }

    @Test void theTreeBoundHoldsInAnAlpineTownAndAmongScrub() throws Exception {
        worlds(TIGNES, ClimateSource.DFC, 12, 20.5, 1400, (x, z) -> 1800, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : GRASS,
                (old, wild, v3, x, z) -> assertTrue(mostOver(wild, x, z, 800, 20) <= 0, "in the belt of dwarf pines: " + mostOver(wild, x, z, 800, 20)));
        worlds(STEPPE, ClimateSource.BSK, 3, 20, 300, (x, z) -> 500, (x, z) -> {
            double far = Math.hypot(x, z), turn = Math.toDegrees(Math.atan2(z, x));
            return far < 210 ? TOWN : far > 600 ? GRASS : turn > 20 && turn < 160 ? SHRUB : turn > -110 && turn < -20 ? BARE : TOWN;
        }, (old, wild, v3, x, z) -> assertTrue(mostOver(wild, x, z, 100, 2) <= 0, "in scrub with grass beyond: " + mostOver(wild, x, z, 100, 2)));
    }

    private static Object field(EarthGenerator earth, String name) throws Exception {
        var field = EarthGenerator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(earth);
    }

    @Test void theCellsGoWithTheOtherCachesAndEachPreviewHasItsOwn() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            @SuppressWarnings("unchecked") var cells = (EarthGenerator.HydroCache<Object>) field(wild, "wildCells");
            int[] counts = new int[5];
            for (int level = 1; level <= 4; level++) {
                wild.previewing(level);
                try { top(wild, level, x, z); } finally { wild.previewing(0); }
                counts[level] = cells.size();
                assertTrue(counts[level] > counts[level - 1], "a stand-in of level " + level + " reads heights of its own zoom");
            }
            top(wild, 0, x, z);
            // What forget() does as a land cover file that was refused arrives.
            var asOf = EarthGenerator.class.getDeclaredField("cachesAsOf");
            asOf.setAccessible(true);
            asOf.setInt(wild, asOf.getInt(wild) - 1);
            var forget = EarthGenerator.class.getDeclaredMethod("forget");
            forget.setAccessible(true);
            forget.invoke(wild);
            assertEquals(0, cells.size(), "after a land cover file arrived");
            for (int k = 0; k < 100_000; k++) cells.put(k, "more than it keeps at hand");
            int kept = cells.size();
            wild.shedCaches();
            assertTrue(cells.size() < kept, "when memory is short");
        });
    }

    @Test void theServerThreadNeverWaitsForTheLandRoundATown() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            // All else the column needs is at hand.
            int[] at = new int[2];
            wild.farGround(0, x, z, at);
            top(wild, 0, x - 2600, z);
            var told = new int[1];
            var green = new boolean[1];
            var failed = new Throwable[1];
            Thread server = new Thread(() -> {
                try {
                    for (int k = 0; k < 600; k++) try {
                        green[0] = top(wild, 0, x, z).is(Blocks.GRASS_BLOCK);
                        return;
                    } catch (MissingTerrainException later) {
                        if (later.getMessage().contains("wild land")) told[0]++;
                        Thread.sleep(50);
                    }
                } catch (Throwable t) { failed[0] = t; }
            }, "Server thread");
            server.start();
            server.join(60_000);
            assertEquals(null, failed[0]);
            assertTrue(told[0] > 0, "told to ask again");
            assertTrue(green[0], "and answered as any other thread");
        });
    }

    /** The filled-in classes meet along one line, and the plain is calm: no column stands alone among four others of another ground. */
    @Test void theFilledInGroundHasNoSingleSpecks() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            assertTrue(alone(wild, x + 1500, z) <= 2, "along the desert's edge: " + alone(wild, x + 1500, z));
            assertEquals(0, alone(wild, x - 1100, z), "on the plain");
        });
    }

    /** How many columns of a strip 300 blocks by 60 have none beside them with the same of grass, mud, pool and sand on top. */
    private static int alone(EarthGenerator earth, int x, int z) {
        var ground = new Block[302][62];
        for (int i = 0; i < 302; i++) for (int j = 0; j < 62; j++) {
            Block top = top(earth, 0, x + i, z + j).getBlock();
            ground[i][j] = top == Blocks.RED_SAND ? Blocks.SAND : top;
        }
        int alone = 0;
        for (int i = 1; i <= 300; i++) for (int j = 1; j <= 60; j++) {
            Block is = ground[i][j];
            if (is != ground[i - 1][j] && is != ground[i + 1][j] && is != ground[i][j - 1] && is != ground[i][j + 1]) alone++;
        }
        return alone;
    }
}
