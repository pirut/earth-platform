package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A water cell the date line crosses has its corners at both ends of the world. Its stray water was looked for
 * from one to the other all the way round, several GB of arrays; now only at those two ends, with the same answers.
 */
class EarthDateLineStrayTest {
    private static final int PPD = WorldCoverSource.PIXELS_PER_DEGREE;
    private static final long ROUND = 360L * PPD;
    private static final double LATITUDE = 67.0;
    private static final long ROW = (long) Math.floor((90 - LATITUDE) * PPD);

    /** Mapped water from column {@code from} to {@code to} of the rows {@code row} and the next, in bare rock. */
    private record Patch(long row, long from, long to) {}

    private static EarthShorelineTest.SyntheticWorld world(double longitude, Patch... patches) throws Exception {
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(LATITUDE, longitude).metresPerBlock());
        double round = grid.worldWidthBlocks();
        double homeX = Math.floor(grid.blockX(new io.earthplatform.geography.GeoPoint(LATITUDE, longitude)));
        double homeZ = Math.floor(grid.blockZ(new io.earthplatform.geography.GeoPoint(LATITUDE, longitude)));
        // Ground rising steadily east, so every patch hangs on a slope.
        DoubleBinaryOperator ground = (dx, dz) -> 2000.0 + (dx - Math.rint(dx / round) * round) * 0.4;
        return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LATITUDE, longitude, ground, (dx, dz) -> {
            long row = (long) Math.floor((90 - grid.latitude(homeZ + dz)) * PPD);
            long column = (long) Math.floor((grid.longitude(homeX + dx) + 180) * PPD);
            for (Patch patch : patches) {
                if (row >= patch.row && row <= patch.row + 1 && Math.floorMod(column - patch.from, ROUND) <= patch.to - patch.from) return WorldCoverSource.WATER;
            }
            return WorldCoverSource.BARE;
        });
    }

    private static long key(long row, long column) { return row << 32 | Math.floorMod(column, ROUND); }

    /** The entries of the columns {@code from} to {@code to}. */
    private static Map<Long, Integer> columns(Long2IntOpenHashMap stray, long from, long to) {
        Map<Long, Integer> kept = new HashMap<>();
        stray.long2IntEntrySet().forEach(e -> {
            long column = e.getLongKey() & 0xFFFFFFFFL;
            if (column >= from && column <= to) kept.put(e.getLongKey(), e.getIntValue());
        });
        return kept;
    }

    /** A made-up world narrow enough to survey from end to end, as the old search did: the two ends give the same. */
    @Test
    void theTwoEndsGiveWhatTheWholeSurveyGives() throws Exception {
        EarthShorelineTest.bootRegistries();
        long c0 = (10 + 180L) * PPD, east = c0 + 40, west = c0 + 12_000, right = west + 40;
        Patch[] patches = {
                new Patch(ROW - 30, c0 + 10, c0 + 25),                 // small: stray
                new Patch(ROW - 20, c0 - 5, c0 + 8),                   // over the outer edge: water
                new Patch(ROW - 10, c0 + 30, c0 + 30 + 1999),          // 4000 pixels, far past the cell: stray
                new Patch(ROW, c0 + 30, c0 + 30 + 2999),               // 6000 pixels: water
                new Patch(ROW + 10, west + 10, west + 25),
                new Patch(ROW + 20, west + 12 - 1999, west + 12),
                new Patch(ROW + 30, west + 12 - 2999, west + 12),
        };
        try (EarthShorelineTest.SyntheticWorld world = world(10.0, patches)) {
            EarthGenerator generator = world.generator;
            int cx = Math.floorDiv(world.homeX, EarthGenerator.WATER_CELL), cz = Math.floorDiv(world.homeZ, EarthGenerator.WATER_CELL);
            long top = ROW - 100;
            Long2IntOpenHashMap whole = new Long2IntOpenHashMap(), ends = new Long2IntOpenHashMap();
            generator.straySearch(cx, cz, top, 200, c0, right, whole);
            for (long[] end : EarthGenerator.strayEnds(c0, right, east, west)) generator.straySearch(cx, cz, top, 200, end[0], end[1], ends);
            assertEquals(columns(whole, c0, east), columns(ends, c0, east));
            assertEquals(columns(whole, west, right), columns(ends, west, right));
            assertEquals(WorldCoverSource.BARE, ends.get(key(ROW - 30, c0 + 20)));
            assertFalse(ends.containsKey(key(ROW - 20, c0 + 4)), "over the outer edge");
            assertEquals(WorldCoverSource.BARE, ends.get(key(ROW - 10, c0 + 35)));
            assertFalse(ends.containsKey(key(ROW, c0 + 35)), "too large");
            assertEquals(WorldCoverSource.BARE, ends.get(key(ROW + 10, west + 20)));
            assertEquals(WorldCoverSource.BARE, ends.get(key(ROW + 20, west + 5)));
            assertFalse(ends.containsKey(key(ROW + 30, west + 5)), "too large");
        }
    }

    /** The cell on the line, whose whole survey no test heap holds. */
    @Test
    void theCellOnTheDateLineIsSurveyedAsFarAsTheWholeSurveyReached() throws Exception {
        EarthShorelineTest.bootRegistries();
        double longitude = 179.997;
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(LATITUDE, longitude).metresPerBlock());
        int cx = (int) Math.floor(grid.worldWidthBlocks() / 2 / EarthGenerator.WATER_CELL);
        // The columns of the cell's two edges: the whole survey reached 40 pixels inside each, not to the line.
        long west = (long) Math.floor((grid.longitude(cx * (double) EarthGenerator.WATER_CELL) + 180) * PPD);
        long east = (long) Math.floor((grid.longitude((cx + 1) * (double) EarthGenerator.WATER_CELL) + 180) * PPD);
        long home = (long) Math.floor((longitude + 180) * PPD);
        assertTrue(east > 40 && west > home - 400 && west + 40 < home, "the line is well inside the cell, the home column past the reach of its edges");
        Patch[] patches = {
                new Patch(ROW - 20, west + 12, west + 27),
                new Patch(ROW + 20, east - 27, east - 12),
                new Patch(ROW, home - 8, home + 7),
                new Patch(ROW + 30, ROUND - 8, ROUND + 7),
        };
        try (EarthShorelineTest.SyntheticWorld world = world(longitude, patches)) {
            assertEquals(cx, Math.floorDiv(world.homeX, EarthGenerator.WATER_CELL), "home shares its cell with the date line");
            Long2IntOpenHashMap stray = world.generator.computeStrayCell(cx, Math.floorDiv(world.homeZ, EarthGenerator.WATER_CELL));
            assertEquals(WorldCoverSource.BARE, stray.get(key(ROW - 20, west + 20)), "west of the line");
            assertEquals(WorldCoverSource.BARE, stray.get(key(ROW + 20, east - 20)), "east of the line");
            // Past the reach of the whole survey, and so water as it was there.
            assertFalse(stray.containsKey(key(ROW, home)));
            assertFalse(stray.containsKey(key(ROW + 30, ROUND)), "right across the line");
        }
    }
}
