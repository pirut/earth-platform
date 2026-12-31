package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterServer;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@link FaintRivers} in the world: ground, water and far terrain where the river map has a line among buildings. */
@Timeout(120)
class EarthFaintRiversTest {
    private static final int DRY = EarthGenerator.DRY, HALF = 160, STEP = 4, SIDE = 2 * HALF / STEP;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static SyntheticWorld town(int cover) throws Exception { return town(cover, 0); }

    /** Level ground, or with a step in it along the line, which is its bank. */
    private static SyntheticWorld town(int cover, int step) throws Exception {
        EarthSettings settings = new EarthSettings(36.2, -75.8, 1 / Math.cos(Math.toRadians(36.2)), MercatorGrid.PROJECTION_ID);
        return new SyntheticWorld(EarthShorelineTest.biomes, settings, (x, z) -> z < 0 ? 500 : 500 + step, (x, z) -> cover);
    }

    private static Object field(Object of, String name) throws Exception {
        Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** A source and a river map whose memories hold a line of the record's pixels, 12 long and one across, through home. */
    private static final class Line implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SIDE_PIXELS = 10 * SurfaceWaterSource.PIXELS_PER_DEGREE;
        final SurfaceWaterSource source = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap map;

        @SuppressWarnings("unchecked")
        Line(SyntheticWorld world, int percent) throws Exception {
            map = new RiverMap(source, new Drainage(world.tiles, null, 4), 64);
            GeoPoint home = world.generator.grid().tryGeographic(world.homeX, world.homeZ);
            int middle = (int) ((home.longitude() + 180) * SurfaceWaterSource.PIXELS_PER_DEGREE), line = (int) ((SurfaceWaterSource.NORTH - home.latitude()) * SurfaceWaterSource.PIXELS_PER_DEGREE);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) field(map, "memory");
            Map<Long, byte[]> seen = (Map<Long, byte[]>) field(source, "memory");
            int across = Math.ceilDiv(SIDE_PIXELS, TILE);
            for (int cy = line / TILE - 2; cy <= line / TILE + 2; cy++) for (int cx = middle / TILE - 2; cx <= middle / TILE + 2; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py;
                    boolean in = row == line && Math.abs(column - middle) < 6;
                    if (in) {
                        strength[py * TILE + px] = (byte) 255;
                        cells[py / CELL * (TILE / CELL) + px / CELL] = (byte) 255;
                    }
                    int sx = column % SIDE_PIXELS, sy = row % SIDE_PIXELS;
                    long key = (long) (row / SIDE_PIXELS * 64 + column / SIDE_PIXELS) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = (byte) (in ? percent : 0);
                }
                long key = (long) cy << 32 | cx;
                tiles.put(key, traced.newInstance(key, strength, cells, null));
            }
        }

        @Override public void close() { source.close(); }
    }

    private static EarthGenerator generator(SyntheticWorld world, Line line, int hydrology, SurfaceWaterSource record) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, line.map);
        if (hydrology == 4) generator.enableHydrologyV4(record); else generator.enableHydrologyV3();
        return generator;
    }

    /** Ground, water and the water of three far levels about home. */
    private static int[] columns(SyntheticWorld world, EarthGenerator generator, boolean parallel) {
        int[] all = new int[5 * SIDE * SIDE];
        var order = IntStream.range(0, SIDE * SIDE);
        (parallel ? order.parallel() : order).forEach(k -> {
            int x = world.homeX - HALF + k % SIDE * STEP, z = world.homeZ - HALF + k / SIDE * STEP;
            int[] out = new int[2];
            generator.ground(x, z, out);
            all[5 * k] = out[0];
            all[5 * k + 1] = out[1];
            for (int level = 1; level <= 3; level++) {
                generator.farGround(level, x, z, out);
                all[5 * k + 1 + level] = out[1];
            }
        });
        return all;
    }

    /** Columns with water near, or at a far level. */
    private static int wet(int[] columns, int level) {
        int wet = 0;
        for (int k = 1 + level; k < columns.length; k += 5) if (columns[k] != DRY) wet++;
        return wet;
    }

    @Test
    void aFaintLineAmongBuildingsIsGroundNearAndFarAndStaysInOlderWorlds() throws Exception {
        for (int step : new int[] {0, 6}) try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP, step); Line line = new Line(world, 2)) {
            int[] before = columns(world, generator(world, line, 3, null), true);
            int[] now = columns(world, generator(world, line, 4, line.source), true);
            for (int level = 0; level <= 3; level++) {
                assertTrue(wet(before, level) > 300, "v3 has it at level " + level + ": " + wet(before, level));
                assertEquals(0, wet(now, level), "level " + level);
            }
            assertArrayEquals(now, columns(world, generator(world, line, 4, line.source), false), "one thread or many");
            EarthGenerator none = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, null);
            none.enableHydrologyV4(line.source);
            assertArrayEquals(columns(world, none, true), now, "nor is a bank or a bed left of it");
        }
    }

    @Test
    void aLineSeenOftenEnoughOrOnGrassOrUnderTreesStays() throws Exception {
        for (int cover : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER, WorldCoverSource.CROPLAND, WorldCoverSource.BARE})
            try (SyntheticWorld world = town(cover); Line line = new Line(world, cover == WorldCoverSource.BUILT_UP ? FaintRivers.SEEN : 0)) {
                assertArrayEquals(columns(world, generator(world, line, 3, null), true), columns(world, generator(world, line, 4, line.source), true), "cover " + cover);
            }
    }

    @Test
    void whereTheRecordIsRefusedItStaysUntilItComes(@TempDir Path folder) throws Exception {
        try (SyntheticWorld world = town(WorldCoverSource.BUILT_UP); Line line = new Line(world, 2); SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder, true)) {
            EarthGenerator generator = generator(world, line, 4, record);
            int chunkX = world.homeX >> 4, chunkZ = world.homeZ >> 4;
            int[] home = new int[2];
            SlopeWater.Site shadows = (SlopeWater.Site) field(field(generator, "bothSlopes"), "site");
            for (int round = 0; round < 2; round++) {
                // First and last of all, so that what this thread remembers of it is asked for as soon as the record has come.
                generator.ground(world.homeX, world.homeZ, home);
                assertEquals(round == 0, home[1] != DRY, "round " + round);
                // What judges slopes in shadow keeps its verdicts, so it is told no river that is one only for now.
                if (round == 0) assertThrows(RefusedDataException.class, () -> shadows.water(world.homeX, world.homeZ));
                else assertFalse(shadows.water(world.homeX, world.homeZ));
                for (int level = 1; level <= 3; level++) {
                    FarColumn far = new FarColumn();
                    generator.farColumn(level, chunkX >> level, chunkZ >> level, far);
                    assertEquals(round == 0, far.provisional, "level " + level + ", round " + round);
                    assertEquals(round == 1, generator.farDataReady(level, chunkX >> level, chunkZ >> level), "level " + level + ", round " + round);
                }
                long mark = generator.lackMark();
                int[] columns = columns(world, generator, false);
                assertEquals(round == 0, wet(columns, 0) > 300, "round " + round);
                assertEquals(round == 0, generator.lackedSince(mark) != null);
                if (round > 0) assertArrayEquals(columns(world, generator(world, line, 4, record), true), columns, "as if it had always been there");
                if (round > 0) break;
                generator.ground(world.homeX, world.homeZ, home);
                server.status = 206;
                SurfaceWaterServer.forget(record);
                SurfaceWaterServer.fetch(record);
            }
        }
    }
}
