package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.BuildingHeightSource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.HeightMapFixture;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The measured skyline of streets-v4 on made-up maps of heights and land cover. */
class CitySkylineTest {
    private static final double LAT = 49.5, LON = 10.5;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static SyntheticWorld land(IntBinaryOperator cover) throws Exception {
        return new SyntheticWorld(EarthShorelineTest.biomes, LAT, LON, (x, z) -> 20, cover);
    }

    private static SyntheticWorld builtUp() throws Exception { return land((x, z) -> WorldCoverSource.BUILT_UP); }

    private CityEarthGenerator city(SyntheticWorld land, CityEarthGenerator.Style style, BuildingHeightMap heights) {
        return new CityEarthGenerator(1234L, EarthShorelineTest.biomes, land.generator.settings(), land.tiles, land.cover,
                null, null, null, null, folder.resolve("world"), false, style, heights);
    }

    private CityEarthGenerator streets(SyntheticWorld land, BuildingHeightMap heights) {
        return city(land, CityEarthGenerator.Style.STREETS_V4, heights);
    }

    private static int column(int block, int level) { return Math.floorDiv(block, Far.SIZE << level); }

    private static FarColumn far(CityEarthGenerator city, int level, int cx, int cz) {
        FarColumn out = new FarColumn();
        city.farColumn(level, cx, cz, out);
        return out;
    }

    private static FarColumn preview(CityEarthGenerator city, int level, int cx, int cz) {
        FarColumn out = new FarColumn();
        city.farPreview(level, cx, cz, out);
        return out;
    }

    /** Makes a column again once its heights are there, as the far server does with a provisional one. */
    private static FarColumn awaited(CityEarthGenerator city, int level, int cx, int cz) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; ; Thread.sleep(5)) {
            FarColumn made = far(city, level, cx, cz);
            if (!made.provisional) return made;
            while (!city.farDataReady(level, cx, cz)) {
                assertTrue(System.nanoTime() < end, "the heights never came");
                Thread.sleep(5);
            }
        }
    }

    /** Blocks, drops and where the column starts, as one number. */
    private static long digest(FarColumn column) {
        long hash = column.bottom * 31L + Arrays.hashCode(column.drops);
        var sections = column.packet != null && column.sections.isEmpty()
                ? column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : column.sections;
        for (LevelChunkSection section : sections) for (int i = 0; i < 4096; i++)
            hash = hash * 1_000_003 + (section == null ? 0 : Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        return hash;
    }

    /** How far each cell of a column is raised, 0 for not at all, row by row. */
    private static int[] lifts(CityHorizon horizon, int level, int cx, int cz) {
        int[] out = new int[256];
        raise(horizon, level, cx, cz, out, 0, 256);
        return out;
    }

    private static void raise(CityHorizon horizon, int level, int cx, int cz, int[] out, int from, int to) {
        int v = 1 << level, x0 = cx * 16 * v + v / 2, z0 = cz * 16 * v + v / 2;
        int[] sample = new int[2];
        for (int i = from; i < to; i++) {
            sample[0] = 0;
            sample[1] = EarthGenerator.DRY;
            horizon.raise(x0 + i % 16 * v, z0 + i / 16 * v, sample);
            out[i] = sample[0];
        }
    }

    private static int[] measured(CityEarthGenerator city, CityHeightSource heights, int level, int cx, int cz) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; ; Thread.sleep(5)) {
            CityHorizon horizon = new CityHorizon(city, level, cx, cz, heights).real();
            int[] made = lifts(horizon, level, cx, cz);
            if (!horizon.provisional()) return made;
            assertTrue(System.nanoTime() < end, "the heights never came");
        }
    }

    private int[] lifts(SyntheticWorld land, BuildingHeightMap map, int level) throws InterruptedException { return lifts(land, map, level, 0); }

    /** The columns up to {@code around} columns from home. */
    private int[] lifts(SyntheticWorld land, BuildingHeightMap map, int level, int around) throws InterruptedException {
        CityEarthGenerator city = streets(land, map);
        CityHeightSource heights = new CitySkyline(city.grid(), map, () -> false);
        int[] all = {};
        for (int j = -around; j <= around; j++) for (int i = -around; i <= around; i++) {
            int[] one = measured(city, heights, level, column(land.homeX, level) + i, column(land.homeZ, level) + j);
            all = Arrays.copyOf(all, all.length + 256);
            System.arraycopy(one, 0, all, all.length - 256, 256);
        }
        return all;
    }

    @Test void aColumnWithoutItsHeightsIsProvisionalAndNeverFails() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 300 + (x * 31 + y * 17) % 900);
             var map = server.map(folder.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = streets(land, map), inferred = streets(land, null);
            for (int level = 4; level <= 8; level++) {
                int cx = column(land.homeX, level), cz = column(land.homeZ, level);
                FarColumn made = far(city, level, cx, cz), compact = new FarColumn(), plain = far(inferred, level, cx, cz);
                city.farColumnCompact(level, cx, cz, compact);
                assertTrue(made.provisional && compact.provisional, "never to be stored, at level " + level);
                assertFalse(plain.provisional);
                assertEquals(digest(plain), digest(made), "real terrain with the inferred skyline at level " + level);
                assertEquals(digest(plain), digest(compact));
                assertFalse(city.farDataReady(level, cx, cz));
                assertFalse(preview(city, level, cx, cz).provisional, "a stand-in is replaced anyway");
                assertEquals(digest(preview(inferred, level, cx, cz)), digest(preview(city, level, cx, cz)), "stand-in at level " + level);
            }
            server.up();
            for (int level = 4; level <= 8; level++) {
                int cx = column(land.homeX, level), cz = column(land.homeZ, level);
                long measured = digest(awaited(city, level, cx, cz));
                assertNotEquals(digest(far(inferred, level, cx, cz)), measured);
                assertNotEquals(digest(preview(inferred, level, cx, cz)), digest(preview(city, level, cx, cz)), "stand-ins follow at level " + level);
                assertEquals(measured, digest(far(city, level, cx, cz)));
                assertTrue(city.farDataReady(level, cx, cz));
            }
            for (int level = 0; level < 4; level++) assertTrue(city.farDataReady(level, 0, 0), "mapped buildings need no heights");
        }
    }

    /** The skyline adds to the flag: a column whose terrain was guessed stays provisional with every height there. */
    @Test void aReadySkylineKeepsWhatTheTerrainGuessed() throws Exception {
        int level = 6;
        try (var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            for (boolean compact : new boolean[] {false, true}) for (boolean guessed : new boolean[] {false, true}) try (var warm = builtUp(); var land = builtUp()) {
                int cx = column(land.homeX, level), cz = column(land.homeZ, level);
                awaited(streets(warm, map), level, cx, cz);
                // Nothing of this land is loaded yet, so its elevation is asked for while the terrain is being made.
                CityEarthGenerator city = streets(land, map);
                FarColumn made = new FarColumn();
                land.terrariumGate = tile -> {
                    if (guessed) made.provisional = true;
                    return true;
                };
                if (compact) city.farColumnCompact(level, cx, cz, made);
                else city.farColumn(level, cx, cz, made);
                assertTrue(land.terrariumRequests.get() > 0);
                assertTrue(city.farDataReady(level, cx, cz), "the skyline has its heights");
                assertEquals(guessed, made.provisional, compact ? "as runs" : "as sections");
            }
        }
    }

    /** What a column is made from is settled at its first building, however much arrives while the rest is made. */
    @Test void aColumnNeverMixesMeasuredAndInferredHeights() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 1500); var map = server.map(folder.resolve("cache"), true)) {
            CityEarthGenerator city = streets(land, map);
            CityHeightSource heights = new CitySkyline(city.grid(), map, () -> false);
            int level = 6, cx = column(land.homeX, level), cz = column(land.homeZ, level);
            int[] plain = lifts(new CityHorizon(city, level, cx, cz), level, cx, cz);
            for (boolean real : new boolean[] {true, false}) {
                try (var fresh = server.map(folder.resolve("cache" + real), true)) {
                    CityHorizon horizon = new CityHorizon(city, level, cx, cz, new CitySkyline(city.grid(), fresh, () -> false));
                    if (real) horizon.real();
                    int[] out = new int[256];
                    raise(horizon, level, cx, cz, out, 0, 100);
                    measured(city, new CitySkyline(city.grid(), fresh, () -> false), level, cx, cz);
                    raise(horizon, level, cx, cz, out, 100, 256);
                    assertArrayEquals(plain, out);
                    assertEquals(real, horizon.provisional());
                }
            }
            assertFalse(Arrays.equals(plain, measured(city, heights, level, cx, cz)));
        }
    }

    /** With many metres to a block a column would need more of the map than memory keeps, so it keeps the old skyline, for good. */
    @Test void aWorldTooCoarseForTheMapKeepsTheInferredSkyline() throws Exception {
        MercatorGrid home = new MercatorGrid(1 / Math.cos(Math.toRadians(80))), coarse = new MercatorGrid(54);
        for (int level = 0; level <= 8; level++) {
            assertFalse(CitySkyline.tooCoarse(home, level), "one metre to a block at 80 degrees, level " + level);
            assertFalse(CitySkyline.tooCoarse(new BteDymaxionProjection(), level));
        }
        assertFalse(CitySkyline.tooCoarse(coarse, 6));
        assertTrue(CitySkyline.tooCoarse(coarse, 7));
        assertTrue(CitySkyline.tooCoarse(coarse, 8));
        try (var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            CitySkyline skyline = new CitySkyline(coarse, map, () -> false);
            double[] at = coarse.toBlock(LAT, LON);
            assertFalse(skyline.column(8, column((int) at[0], 8), column((int) at[1], 8), true).provisional());
            assertTrue(skyline.ready(8, column((int) at[0], 8), column((int) at[1], 8)));
            assertEquals(0, server.requests.get());
            // At every other level the measured heights come, however coarse.
            for (int level = 4; level <= 6; level++) assertTrue(awaited(skyline, level, column((int) at[0], level), column((int) at[1], level)).lift((int) at[0], (int) at[1], 1 << level, -1) > 0);
        }
    }

    /** On a turned projection the sheets a column needs differ from place to place, but not whether it is measured. */
    @Test void aLevelIsMeasuredEverywhereOrNowhereOnATurnedProjection() throws Exception {
        // DLR's cells, on a town-sized map: only how its sheets lie matters here.
        try (var server = new HeightMapFixture(10, 2.8 / 3600, 1024, 1024, (x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            while (!map.laidOut()) Thread.sleep(2);
            // From here on nothing more is loaded, so a column that wants heights can only be provisional.
            map.close();
            double[][] cities = {{40.71, -74.01}, {51.51, -0.13}, {59.33, 18.07}, {64.15, -21.94}, {78.22, 15.65}, {80, -60}, {-54.8, -68.3}, {1.35, 103.8}, {66.5, 179.9}};
            for (double metres : new double[] {1, 2, 3.5, 7, 12, 14, 15, 19, 50}) {
                BteDymaxionProjection grid = new BteDymaxionProjection(metres);
                CitySkyline skyline = new CitySkyline(grid, map, () -> true);
                for (int level = 4; level <= 8; level++) for (double[] city : cities) {
                    double[] at = grid.toBlock(city[0], city[1]);
                    for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++)
                        assertEquals(!CitySkyline.tooCoarse(grid, level),
                                skyline.column(level, column((int) at[0], level) + i, column((int) at[1], level) + j, true).provisional(),
                                metres + " m, level " + level + " at " + city[0] + ", " + city[1]);
                }
            }
        }
    }

    /** Blocks from a longitude to the next column of level 1. */
    private static double beyond(double metres, double longitude) {
        double x = new MercatorGrid(metres).toBlock(LAT, longitude)[0];
        return (Math.floor(x / 32) + 1) * 32 - x;
    }

    /** Small voxels sample lots whose middles lie half a lot outside the column, which is many map cells at a coarse scale. */
    @Test void lotsPastTheEdgeOfASmallColumnAreMeasuredToo() throws Exception {
        try (var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            // A scale at which a sheet of the map ends between the column and the middle of the lots to its west.
            double metres = 400, edge = HeightMapFixture.TOWN_WEST + 512 * HeightMapFixture.TOWN_CELL;
            while (beyond(metres, edge) < 6 || beyond(metres, edge) > 14) metres++;
            MercatorGrid grid = new MercatorGrid(metres);
            double[] at = grid.toBlock(LAT, edge);
            int cx = column((int) at[0], 1) + 1, cz = column((int) at[1], 1);
            CityHeightSource heights = awaited(new CitySkyline(grid, map, () -> false), 1, cx, cz);
            for (int z : new int[] {-2, 33}) for (int x : new int[] {-2, 33}) assertTrue(heights.lift((cx << 5) + x, (cz << 5) + z, 2, -1) > 20, "not the lowest roof");
        }
    }

    @Test void columnsAreTheSameInAnyOrderAndOnAnyThread() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 50 + (x * 131 + y * 717) % 2000)) {
            List<int[]> columns = new ArrayList<>();
            for (int level = 4; level <= 7; level++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++)
                columns.add(new int[] {level, column(land.homeX, level) + i, column(land.homeZ, level) + j});
            List<Long> forward = new ArrayList<>(), backward = new ArrayList<>(), together = new ArrayList<>();
            try (var map = server.map(folder.resolve("one"), true)) {
                CityEarthGenerator city = streets(land, map);
                for (int[] c : columns) forward.add(digest(awaited(city, c[0], c[1], c[2])));
            }
            try (var map = server.map(folder.resolve("two"), true)) {
                CityEarthGenerator city = streets(land, map);
                for (int[] c : columns.reversed()) backward.add(digest(awaited(city, c[0], c[1], c[2])));
                Collections.reverse(backward);
            }
            try (var map = server.map(folder.resolve("three"), true); var threads = Executors.newFixedThreadPool(4)) {
                CityEarthGenerator city = streets(land, map);
                List<Future<Long>> made = new ArrayList<>();
                for (int[] c : columns) made.add(threads.submit(() -> digest(awaited(city, c[0], c[1], c[2]))));
                for (var each : made) together.add(each.get());
            }
            assertEquals(forward, backward);
            assertEquals(forward, together);
        }
    }

    @Test void lowMapsStayLowAndTowersStayTall() throws Exception {
        try (var land = builtUp(); var low = HeightMapFixture.town((x, y) -> 60);
             var map = low.map(folder.resolve("low"), true)) {
            for (int level = 0; level <= 8; level++) {
                int[] lifts = level < 4 ? previewLifts(land, map, level) : lifts(land, map, level);
                for (int lift : lifts) assertTrue(lift >= 3 && lift <= 9, "six metres drawn as " + lift + " at level " + level);
            }
        }
        // A lone tower's cell in ten by ten of three-storey houses.
        try (var land = builtUp(); var towers = HeightMapFixture.town((x, y) -> x % 10 == 0 && y % 10 == 0 ? 2000 : 100);
             var map = towers.map(folder.resolve("towers"), true)) {
            for (int level = 4; level <= 8; level++) {
                // Towers stand some 900 m apart, further than the finest columns are wide.
                int[] lifts = lifts(land, map, level, level == 4 ? 3 : level == 5 ? 1 : 0);
                int highest = Arrays.stream(lifts).max().orElseThrow();
                double typical = Arrays.stream(lifts).sorted().skip(lifts.length / 2).findFirst().orElseThrow();
                assertTrue(highest <= 200, "taller than the tower: " + highest);
                assertTrue(highest >= (level <= 5 ? 190 : 50), "the tower is lost at level " + level + ": " + highest);
                if (level <= 6) assertTrue(typical <= 20, "a slab at level " + level + ": " + typical);
            }
        }
    }

    /** A coarse voxel holds many lots, and a tower on one of them is not strewn over with streets and yards. */
    @Test void aLoneTowerStandsInACoarseVoxelOfHouses() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> x % 10 == 0 && y % 10 == 0 ? 1500 : 80);
             var map = server.map(folder.resolve("towers"), true)) {
            CityEarthGenerator city = streets(land, map);
            CityHeightSource heights = new CitySkyline(city.grid(), map, () -> false);
            for (int level = 6; level <= 8; level++) {
                int towers = 0, flat = 0, v = 1 << level;
                for (int cz = -1; cz <= 1; cz++) for (int cx = -1; cx <= 1; cx++) {
                    int px = column(land.homeX, level) + cx, pz = column(land.homeZ, level) + cz;
                    // What the heights alone come to, which has no streets, and the same with them.
                    int[] known = measured(city, heights, level, px, pz);
                    CityHorizon drawn = new CityHorizon(city, level, px, pz, heights).real().roofs(city, 1234);
                    int[] lifts = lifts(drawn, level, px, pz);
                    assertFalse(drawn.provisional());
                    for (int i = 0; i < 256; i++) {
                        if (known[i] >= CityGrain.TOWERS) {
                            assertEquals(known[i], lifts[i], "level " + level + ", at " + (px * 16 + i % 16) * v + ", " + (pz * 16 + i / 16) * v);
                            towers++;
                        } else if (lifts[i] == 0) flat++;
                    }
                }
                assertTrue(towers > 20, towers + " towers at level " + level);
                assertTrue(level == 8 || flat > 200, "no streets and yards round them, " + flat + " at level " + level);
            }
        }
    }

    private int[] previewLifts(SyntheticWorld land, BuildingHeightMap map, int level) throws InterruptedException {
        lifts(land, map, 4);
        CityEarthGenerator city = streets(land, map);
        int cx = column(land.homeX, level), cz = column(land.homeZ, level);
        return lifts(new CityHorizon(city, level, cx, cz, new CitySkyline(city.grid(), map, () -> false)), level, cx, cz);
    }

    @Test void unevenLotsKeepTheMapsAverage() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 300); var map = server.map(folder.resolve("cache"), true)) {
            for (int level = 4; level <= 6; level++) {
                int[] lifts = lifts(land, map, level);
                assertEquals(30, Arrays.stream(lifts).average().orElseThrow(), 5, "level " + level);
                assertTrue(Arrays.stream(lifts).distinct().count() > 5, "a flat plate at level " + level);
            }
        }
    }

    @Test void builtUpLandTheMapDoesNotHaveIsASmallTown() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> HeightMapFixture.NOTHING); var map = server.map(folder.resolve("cache"), true)) {
            for (int level = 4; level <= 8; level++)
                for (int lift : lifts(land, map, level)) assertTrue(lift >= 4 && lift <= 7, lift + " at level " + level);
        }
    }

    @Test void waterAndOpenLandAreNeitherRaisedNorAskedAbout() throws Exception {
        for (int cover : new int[] {WorldCoverSource.WATER, WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER}) {
            try (var land = land((x, z) -> cover); var server = HeightMapFixture.town((x, y) -> 1000); var map = server.map(folder.resolve("cache"), true)) {
                CityEarthGenerator city = streets(land, map), without = streets(land, null);
                for (int level = 4; level <= 8; level++) {
                    int cx = column(land.homeX, level), cz = column(land.homeZ, level);
                    assertEquals(digest(far(without, level, cx, cz)), digest(far(city, level, cx, cz)), "cover " + cover);
                    assertEquals(digest(preview(without, level, cx, cz)), digest(preview(city, level, cx, cz)));
                }
                assertEquals(0, server.requests.get(), "cover " + cover);
            }
        }
    }

    /** One built-up cell alone is a road or a stray reading, unless the map has buildings there. */
    @Test void aLoneBlockIsRaisedOnlyWhereTheMapHasOne() throws Exception {
        for (int decimetres : new int[] {200, HeightMapFixture.NOTHING}) {
            try (var land = land((x, z) -> Math.abs(x) <= 40 && Math.abs(z) <= 40 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND);
                 var server = HeightMapFixture.town((x, y) -> decimetres); var map = server.map(folder.resolve("lone" + decimetres), true)) {
                assertEquals(decimetres > 0, Arrays.stream(lifts(land, map, 6)).anyMatch(lift -> lift > 0));
            }
        }
    }

    @Test void anOfflineWorldAsksNobody() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), false)) {
            CityEarthGenerator city = streets(land, map);
            int cx = column(land.homeX, 6), cz = column(land.homeZ, 6);
            FarColumn made = far(city, 6, cx, cz);
            assertTrue(made.provisional);
            assertEquals(digest(far(streets(land, null), 6, cx, cz)), digest(made));
            assertFalse(city.farDataReady(6, cx, cz));
            assertEquals(digest(preview(streets(land, null), 6, cx, cz)), digest(preview(city, 6, cx, cz)));
            assertEquals(0, server.requests.get());
        }
    }

    @Test void olderStylesNeverLookAtTheMap() throws Exception {
        try (var land = builtUp(); var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            CityEarthGenerator v3 = city(land, CityEarthGenerator.Style.HORIZON_V3, map), plain = city(land, CityEarthGenerator.Style.HORIZON_V3, null);
            for (int level = 4; level <= 8; level++) {
                int cx = column(land.homeX, level), cz = column(land.homeZ, level);
                assertEquals(digest(far(plain, level, cx, cz)), digest(far(v3, level, cx, cz)));
                assertEquals(digest(preview(plain, level, cx, cz)), digest(preview(v3, level, cx, cz)));
            }
            assertEquals(0, server.requests.get());
            assertEquals(plain.farFingerprint(), v3.farFingerprint());
            assertEquals(plain.credits(), v3.credits());
            CityEarthGenerator v4 = streets(land, map);
            assertTrue(v4.farFingerprint().endsWith(",skyline=" + CitySkyline.STAMP + ",streets=v2,infill=v1,far=" + CityGrain.STAMP), v4.farFingerprint());
            assertTrue(v4.credits().contains(BuildingHeightSource.ATTRIBUTION + " (heights modified)"));
        }
    }

    /** Heights change halfway across the map; each projection must put the step at the same longitude. */
    @Test void heightsLieWhereTheyShouldInBothProjections() throws Exception {
        try (var server = HeightMapFixture.town((x, y) -> x < 600 ? 60 : 1500); var map = server.map(folder.resolve("cache"), true)) {
            for (GlobeProjection grid : List.of(new MercatorGrid(1 / Math.cos(Math.toRadians(LAT))), new BteDymaxionProjection())) {
                double[] home = grid.toBlock(LAT, LON);
                for (int level = 4; level <= 8; level++) {
                    int cx = column((int) Math.floor(home[0]), level), cz = column((int) Math.floor(home[1]), level), v = 1 << level, seen = 0;
                    CityHeightSource heights = awaited(new CitySkyline(grid, map, () -> false), level, cx, cz);
                    for (int i = 0; i < 256; i++) {
                        int x = cx * 16 * v + i % 16 * v + v / 2, z = cz * 16 * v + i / 16 * v + v / 2;
                        GeoPoint at = grid.tryGeographic(x + 0.5, z + 0.5);
                        double east = (at.longitude() - LON) * 111195 * Math.cos(Math.toRadians(LAT));
                        // A cell and the neighbourhood it leans on reach some 200 m.
                        if (Math.abs(east) < 250 + v) continue;
                        int lift = heights.lift(x, z, v, -1);
                        assertTrue(heights.stands(x, z));
                        if (east < 0) assertTrue(lift >= 3 && lift <= 9, grid.id() + " " + level + " west " + lift);
                        else assertTrue(lift >= 60 && lift <= 200, grid.id() + " " + level + " east " + lift);
                        seen++;
                    }
                    if (level >= 6) assertTrue(seen > 50, "seen " + seen);
                }
            }
            CityHeightSource off = new CitySkyline(new BteDymaxionProjection(), map, () -> false).column(4, 195_312, 195_312, true);
            assertEquals(17, off.lift(50_000_000, 50_000_000, 16, 17), "off the flat map there is no place to look up");
        }
    }

    @Test void aColumnAcrossTheDateLineHasHeightsOnBothSides() throws Exception {
        try (var server = new HeightMapFixture(-180, 0.1, 3600, 520, (x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            MercatorGrid grid = new MercatorGrid(1);
            int edge = (int) (grid.worldWidthBlocks() / 2), level = 8, cx = column(edge, level), cz = column((int) grid.toBlock(10, 0)[1], level);
            CityHeightSource heights = awaited(new CitySkyline(grid, map, () -> false), level, cx, cz);
            for (int i = 0; i < 16; i++) {
                int lift = heights.lift(cx * 4096 + i * 256 + 128, cz * 4096 + 128, 256, -1);
                assertTrue(lift >= 20 && lift <= 60, "lift " + lift);
            }
        }
    }

    @Test void theServerThreadNeverWaits() throws Exception {
        try (var server = HeightMapFixture.town((x, y) -> 400); var map = server.map(folder.resolve("cache"), true)) {
            map.hold();
            MercatorGrid grid = new MercatorGrid(1 / Math.cos(Math.toRadians(LAT)));
            double[] home = grid.toBlock(LAT, LON);
            int cx = column((int) home[0], 5), cz = column((int) home[1], 5);
            CitySkyline skyline = new CitySkyline(grid, map, () -> true);
            assertTrue(skyline.column(5, cx, cz, true).provisional());
            long began = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                assertTrue(skyline.column(5, cx + 3, cz, true).provisional());
                assertFalse(skyline.ready(5, cx + 3, cz));
            }
            assertTrue(System.nanoTime() - began < 1_000_000_000L);
        }
    }

    private static CityHeightSource awaited(CitySkyline skyline, int level, int cx, int cz) throws InterruptedException {
        for (long end = System.nanoTime() + 20_000_000_000L; ; Thread.sleep(5)) {
            CityHeightSource heights = skyline.column(level, cx, cz, true);
            if (!heights.provisional()) return heights;
            assertTrue(System.nanoTime() < end, "the heights never came");
        }
    }
}
