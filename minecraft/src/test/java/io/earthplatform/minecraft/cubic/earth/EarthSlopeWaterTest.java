package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.lang.reflect.Field;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link SlopeWater} in the world: columns and far terrain of worlds with {@code earth.hydrology=v4}. */
@Timeout(120)
class EarthSlopeWaterTest {
    private static final int DRY = EarthGenerator.DRY, HALF = 240, STEP = 5, SIDE = 2 * HALF / STEP;
    /** Too little of a slope for the older rules, which strip from 0.15 on. */
    private static final DoubleBinaryOperator OPEN = (x, z) -> 500 + 0.13 * Math.clamp(z, -400, 400);
    /** The same under a wall that keeps the morning sun off. */
    private static final DoubleBinaryOperator SHADED = (x, z) -> OPEN.applyAsDouble(x, z) + 3 * Math.clamp(z - 230, 0, 500);
    private static final IntBinaryOperator WATER = (x, z) -> inBody(x, z) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
    private static final IntBinaryOperator GRASS = (x, z) -> WorldCoverSource.GRASSLAND;

    private static boolean inBody(double x, double z) { return Math.abs(x) < 130 && Math.abs(z) < 200; }

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static EarthGenerator generator(SyntheticWorld world, RiverMap rivers, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, rivers);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        return generator;
    }

    /** Ground and water about home, by {@code order}, on one thread or many. */
    private static int[] columns(SyntheticWorld world, EarthGenerator generator, List<Integer> order, boolean parallel) {
        int[] all = new int[2 * SIDE * SIDE];
        (parallel ? order.parallelStream() : order.stream()).forEach(k -> {
            int[] out = new int[2];
            generator.ground(world.homeX - HALF + k % SIDE * STEP, world.homeZ - HALF + k / SIDE * STEP, out);
            all[2 * k] = out[0];
            all[2 * k + 1] = out[1];
        });
        return all;
    }

    private static List<Integer> inOrder() { return new ArrayList<>(IntStream.range(0, SIDE * SIDE).boxed().toList()); }

    private static int wet(int[] columns) {
        int wet = 0;
        for (int k = 1; k < columns.length; k += 2) if (columns[k] != DRY) wet++;
        return wet;
    }

    private static final int BODY = 260 * 400 / (STEP * STEP);

    @Test
    void aShadowedMountainsideTheLandCoverMapsAsWaterIsLand() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(SHADED, WATER)) {
            int before = wet(columns(world, generator(world, null, 3), inOrder(), true));
            assertTrue(before > BODY / 2, "v3 is left as it is: " + before);
            assertEquals(0, wet(columns(world, generator(world, null, 4), inOrder(), true)));
        }
    }

    @Test
    void theSameWaterUnderOpenSkyStays() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(OPEN, WATER)) {
            int wet = wet(columns(world, generator(world, null, 4), inOrder(), true));
            assertTrue(wet > BODY / 2, "a new lake on an old glacier's heights: " + wet);
        }
    }

    @Test
    void aShadowedBandOfTheRecordIsLandButForAStreamThatRunsDownIt() throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(SHADED, GRASS); Record none = new Record(world, 20, false); Record often = new Record(world, 70, false); Record stream = new Record(world, 20, true)) {
            int before = wet(columns(world, generator(world, none.map, 3), inOrder(), true));
            assertTrue(before > BODY / 2, "v3 is left as it is: " + before);
            assertEquals(0, wet(columns(world, generator(world, none.map, 4), inOrder(), true)));
            assertTrue(wet(columns(world, generator(world, often.map, 4), inOrder(), true)) > BODY / 2, "seen wet most of the time");
            int[] kept = columns(world, generator(world, stream.map, 4), inOrder(), true);
            assertTrue(wet(kept) > BODY / 20 && wet(kept) < BODY / 2, "a narrow stream: " + wet(kept));
            for (int k = 0; k < SIDE * SIDE; k++) if (kept[2 * k + 1] != DRY) assertTrue(Math.abs(k % SIDE * STEP - HALF) < 75, "beside the stream");
        }
    }

    @Test
    void nearAndFarAgreeAndNoOrderOrThreadChangesABlock() throws Exception {
        for (IntBinaryOperator cover : List.of(WATER, GRASS)) try (SyntheticWorld world = new SyntheticWorld(SHADED, cover); Record record = cover == GRASS ? new Record(world, 20, false) : null) {
            RiverMap rivers = record == null ? null : record.map;
            int[] first = columns(world, generator(world, rivers, 4), inOrder(), false);
            List<Integer> order = inOrder();
            Collections.reverse(order);
            assertArrayEquals(first, columns(world, generator(world, rivers, 4), order, false));
            Collections.shuffle(order, new Random(448));
            EarthGenerator generator = generator(world, rivers, 4);
            int[] out = new int[2];
            // The far view first.
            for (int far = 5; far >= 1; far--) for (int z = -HALF; z < HALF; z += 1 << far) for (int x = -HALF; x < HALF; x += 1 << far) {
                generator.farGround(far, world.homeX + x, world.homeZ + z, out);
                assertEquals(DRY, out[1], (cover == GRASS ? "record" : "cover") + ", level " + far + " at " + x + ", " + z);
            }
            assertArrayEquals(first, columns(world, generator, order, true));
            assertEquals(0, wet(first));
        }
    }

    /** A surface water record with the body drawn in it, seen wet so many percent of the time, and maybe a stream down its middle. */
    private static final class Record implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SQUARE = 10;
        private final SurfaceWaterSource source = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap map;

        @SuppressWarnings("unchecked")
        Record(SyntheticWorld world, int percent, boolean stream) throws Exception {
            map = new RiverMap(source, new Drainage(world.tiles, null, 4), 256);
            MercatorGrid grid = new MercatorGrid(world.generator.settings().metresPerBlock());
            GeoPoint home = grid.geographic(world.homeX, world.homeZ);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) memory(map);
            Map<Long, byte[]> seen = (Map<Long, byte[]>) memory(source);
            int perDegree = SurfaceWaterSource.PIXELS_PER_DEGREE, side = SQUARE * perDegree, across = Math.ceilDiv(side, TILE);
            int tx = (int) ((home.longitude() + 180) * perDegree) / TILE, ty = (int) ((SurfaceWaterSource.NORTH - home.latitude()) * perDegree) / TILE;
            for (int cy = ty - 3; cy <= ty + 3; cy++) for (int cx = tx - 3; cx <= tx + 3; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                long[] drained = new long[TILE * TILE / 64];
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py;
                    GeoPoint at = new GeoPoint(SurfaceWaterSource.NORTH - (row + 0.5) / perDegree, (column + 0.5) / perDegree - 180);
                    double x = grid.blockX(at) - world.homeX, z = grid.blockZ(at) - world.homeZ;
                    boolean in = inBody(x, z);
                    int k = py * TILE + px;
                    if (in) {
                        strength[k] = (byte) 255;
                        cells[py / CELL * (TILE / CELL) + px / CELL] = (byte) 255;
                        if (stream && Math.abs(x) < 40) drained[k >> 6] |= 1L << (k & 63);
                    }
                    int sx = column % side, sy = row % side;
                    long key = (long) (row / side * 64 + column / side) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = (byte) (in ? percent : 0);
                }
                long key = (long) cy << 32 | cx;
                tiles.put(key, traced.newInstance(key, strength, cells, drained));
            }
        }

        private static Object memory(Object of) throws Exception {
            Field field = of.getClass().getDeclaredField("memory");
            field.setAccessible(true);
            return field.get(of);
        }

        @Override public void close() { source.close(); }
    }
}
