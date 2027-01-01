package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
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
    private static final double[] CAIRO = {30.05, 31.24}, LAGOS = {6.52, 3.37}, RIYADH = {24.68, 46.72}, EVERGLADES = {25.75, -80.75};
    private static final int TOWN = WorldCoverSource.BUILT_UP, BARE = WorldCoverSource.BARE, CROP = WorldCoverSource.CROPLAND, GRASS = WorldCoverSource.GRASSLAND;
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
                made[k] = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null, null, null, k == 1 ? roads : null);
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
            for (int level : new int[] {0, 3}) {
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
