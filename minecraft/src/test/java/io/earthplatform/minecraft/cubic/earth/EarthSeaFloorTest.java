package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.ElevationLayer;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.far.Far;
import java.io.DataInputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Worlds with {@code earth.seaFloor=v1}: the floor in columns and far terrain, and the strip of land at Nahant. */
@Timeout(120)
class EarthSeaFloorTest {
    private static final int SEA = EarthGenerator.SEA, DRY = EarthGenerator.DRY;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /**
     * A survey of the land that has the flat surface of the sea over real depths, as the one at the Golden Gate, up to a line of
     * longitude: another line in every zoom.
     */
    private record Surface(double longitude) implements ElevationLayer {
        @Override public String id() { return "surface"; }
        @Override public void refine(int zoom, int tx, int ty, float[] values) {
            for (int k = 0; k < values.length; k++) {
                double at = (tx * 256.0 + k % 256 + 0.5) / (256.0 * (1 << zoom)) * 360 - 180;
                if (values[k] < 0 && at < longitude + (15 - zoom) * 0.003) values[k] = -0.3f;
            }
        }
    }

    /** Depth of the drawn sea: a shore at x = -900, and a slope from there. */
    private static double drawn(double x) { return x < -900 ? 6 : -(12 + (x + 900) / 150); }

    private static EarthGenerator generator(SyntheticWorld world, TerrariumTileSource tiles, boolean pinned) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), tiles, world.cover, null, null);
        generator.enableHydrologyV2();
        generator.enableShoreV1();
        if (pinned) generator.enableSeaFloor();
        return generator;
    }

    private static SyntheticWorld coast() throws Exception {
        return new SyntheticWorld((x, z) -> drawn(x), (x, z) -> x < -900 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER);
    }

    private static int bed(EarthGenerator generator, int level, int x, int z) {
        int[] out = new int[2];
        int voxel = 1 << level;
        generator.farGround(level, Math.floorDiv(x, voxel) * voxel + voxel / 2, Math.floorDiv(z, voxel) * voxel + voxel / 2, out);
        return out[0];
    }

    /** The highest step between neighbouring columns of near ground on a line out to sea, and the most a far level is off it. */
    private static int[] worst(SyntheticWorld world, EarthGenerator generator) {
        int step = 0, off = 0, before = 0;
        for (int dx = -700; dx <= 900; dx++) {
            int bed = bed(generator, 0, world.homeX + dx, world.homeZ);
            if (dx > -700) step = Math.max(step, Math.abs(bed - before));
            before = bed;
            if (Math.floorMod(world.homeX + dx, 64) != 32) continue;
            for (int level = 1; level <= Far.MAX_LEVEL; level++) off = Math.max(off, Math.abs(bed(generator, level, world.homeX + dx, world.homeZ) - bed));
        }
        return new int[] {step, off};
    }

    @Test
    void theFloorIsOneAtEveryLevelAndHasNoEdgeWhereASurveyEnds() throws Exception {
        try (SyntheticWorld world = coast()) {
            double longitude = world.generator.settings().longitude();
            try (TerrariumTileSource tiles = new TerrariumTileSource(world.terrariumBase, null, true, 128, 8, Duration.ofSeconds(10), List.of(new Surface(longitude)))) {
                int[] older = worst(world, generator(world, tiles, false));
                assertTrue(older[0] >= 5 && older[1] >= 5, "the edge and the levels' own floors this is about: " + older[0] + ", " + older[1]);
                int[] now = worst(world, generator(world, tiles, true));
                assertTrue(now[0] <= 2, "a step of " + now[0] + " between two columns");
                assertTrue(now[1] <= 2, "a far level " + now[1] + " off near ground");
                EarthGenerator pinned = generator(world, tiles, true);
                for (int dx : new int[] {-600, 0, 800})
                    assertEquals(drawn(dx), bed(pinned, 0, world.homeX + dx, world.homeZ) - SEA, 2, "the bathymetry's own depth at " + dx);
            }
        }
    }

    @Test
    void theFloorIsTheSameInAnyOrderAndFromManyThreads() throws Exception {
        try (SyntheticWorld world = coast()) {
            List<Integer> order = new ArrayList<>(IntStream.range(0, 50 * 50).boxed().toList());
            int[] first = beds(world, generator(world, world.tiles, true), order, false);
            for (int turn = 0; turn < 2; turn++) {
                Collections.shuffle(order, new Random(turn));
                assertArrayEquals(first, beds(world, generator(world, world.tiles, true), order, true));
            }
        }
    }

    private static int[] beds(SyntheticWorld world, EarthGenerator generator, List<Integer> order, boolean threads) {
        int[] all = new int[order.size()];
        (threads ? order.parallelStream() : order.stream()).forEach(k -> all[k] = bed(generator, k % 7, world.homeX - 1100 + k % 50 * 41, world.homeZ - 1000 + k / 50 * 43));
        return all;
    }

    @Test
    void onlyThePinnedWorldsStampNamesTheFloor() throws Exception {
        try (SyntheticWorld world = coast()) {
            String older = generator(world, world.tiles, false).farFingerprint(), now = generator(world, world.tiles, true).farFingerprint();
            assertEquals(older + ",seaFloor=v1", now);
        }
    }

    // The strip of land from Lynn to Nahant, as recorded: USGS 3DEP heights, ESA WorldCover, JRC surface water -------------------

    /** What the data have round the strip, 1800 m each way. */
    private static final class Strip {
        final double latitude, longitude;
        final int step, side, column, row, wide, high;
        final byte[] decimetres, cover, seen, river, drained;

        Strip() throws Exception {
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(EarthSeaFloorTest.class.getResourceAsStream("/seafloor/nahant-strip.bin.gz")))) {
                latitude = in.readDouble();
                longitude = in.readDouble();
                step = in.readInt();
                side = in.readInt();
                decimetres = in.readNBytes(side * side);
                cover = in.readNBytes(side * side);
                column = in.readInt();
                row = in.readInt();
                wide = in.readInt();
                high = in.readInt();
                seen = in.readNBytes(wide * high);
                river = in.readNBytes(wide * high);
                drained = in.readNBytes(wide * high);
            }
        }

        /** The cell of the heights and the cover a point so many blocks, here metres, from the middle is in, or -1. */
        int cell(double x, double z) {
            int i = (int) Math.floor(x / step + side / 2.0), j = (int) Math.floor(z / step + side / 2.0);
            return i < 0 || j < 0 || i >= side || j >= side ? -1 : j * side + i;
        }

        double metres(double x, double z) {
            int k = cell(x, z);
            return k < 0 ? -5 : decimetres[k] / 10.0;
        }

        int cover(int x, int z) {
            int k = cell(x, z);
            return k < 0 ? WorldCoverSource.WATER : cover[k];
        }

        /** Whether a column is the strip's own ground: well over the sea, and no water in the land cover. */
        boolean ground(int x, int z) { return metres(x, z) >= 1.5 && cover(x, z) != WorldCoverSource.WATER; }

        SyntheticWorld world() throws Exception { return new SyntheticWorld(EarthShorelineTest.biomes, latitude, longitude, this::metres, this::cover); }
    }

    /** The surface water record and the river map with the strip's own values, and open sea round it. */
    private static final class Water implements AutoCloseable {
        private static final int TILE = 256, CELL = 16, SQUARE = 10;
        final SurfaceWaterSource record = new SurfaceWaterSource(URI.create("http://127.0.0.1/"), null, false, 64, 1, Duration.ofSeconds(1));
        final RiverMap rivers;

        @SuppressWarnings("unchecked")
        Water(SyntheticWorld world, Strip strip) throws Exception {
            rivers = new RiverMap(record, new Drainage(world.tiles, null, 4), 256);
            var traced = Class.forName(RiverMap.class.getName() + "$Traced").getDeclaredConstructor(long.class, byte[].class, byte[].class, long[].class);
            traced.setAccessible(true);
            Map<Long, Object> tiles = (Map<Long, Object>) memory(rivers);
            Map<Long, byte[]> seen = (Map<Long, byte[]>) memory(record);
            int side = SQUARE * SurfaceWaterSource.PIXELS_PER_DEGREE, across = Math.ceilDiv(side, TILE);
            int tx = strip.column / TILE, ty = strip.row / TILE;
            for (int cy = ty - 2; cy <= ty + 2; cy++) for (int cx = tx - 2; cx <= tx + 2; cx++) {
                byte[] strength = new byte[TILE * TILE], cells = new byte[(TILE / CELL) * (TILE / CELL)];
                long[] drained = new long[TILE * TILE / 64];
                for (int py = 0; py < TILE; py++) for (int px = 0; px < TILE; px++) {
                    int column = cx * TILE + px, row = cy * TILE + py, k = py * TILE + px, i = column - strip.column, j = row - strip.row;
                    boolean in = i >= 0 && j >= 0 && i < strip.wide && j < strip.high;
                    if (in) {
                        strength[k] = strip.river[j * strip.wide + i];
                        if (strip.drained[j * strip.wide + i] != 0) drained[k >> 6] |= 1L << (k & 63);
                        int cell = py / CELL * (TILE / CELL) + px / CELL;
                        cells[cell] = (byte) Math.max(cells[cell] & 0xFF, strength[k] & 0xFF);
                    }
                    int sx = column % side, sy = row % side;
                    long key = (long) (row / side * 64 + column / side) << 32 | sy / TILE * across + sx / TILE;
                    seen.computeIfAbsent(key, any -> new byte[TILE * TILE])[sy % TILE * TILE + sx % TILE] = in ? strip.seen[j * strip.wide + i] : 90;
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

        @Override public void close() { record.close(); }
    }

    /** Every eighth column's water round the strip, at one level. */
    private static boolean[] wet(SyntheticWorld world, Water water, boolean pinned, int level) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null, water.rivers);
        generator.enableHydrologyV4(water.record);
        generator.enableShoreV1();
        if (pinned) generator.enableSeaFloor();
        boolean[] wet = new boolean[200 * 200];
        IntStream.range(0, wet.length).parallel().forEach(k -> {
            int[] out = new int[2];
            generator.farGround(level, world.homeX + x(k), world.homeZ + z(k), out);
            wet[k] = out[1] != DRY && out[1] > out[0];
        });
        return wet;
    }

    private static int x(int k) { return (k % 200 - 100) * 8 + 4; }
    private static int z(int k) { return (k / 200 - 100) * 8 + 4; }

    private static int drowned(Strip strip, boolean[] wet) {
        int drowned = 0;
        for (int k = 0; k < wet.length; k++) if (wet[k] && strip.ground(x(k), z(k))) drowned++;
        return drowned;
    }

    @Test
    void theStripAtNahantHasNoChannelDownItsMiddle() throws Exception {
        Strip strip = new Strip();
        try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
            for (int level : new int[] {0, 3}) {
                boolean[] older = wet(world, water, false, level), now = wet(world, water, true, level);
                int before = drowned(strip, older), left = drowned(strip, now);
                assertTrue(before > 150, "level " + level + ", the channel this is about: " + before);
                assertTrue(left < before / 5, "level " + level + ": " + left + " of " + before + " columns are still water");
                for (int k = 0; k < now.length; k++) if (now[k] != older[k])
                    assertTrue(older[k] && strip.metres(x(k), z(k)) > 0, "only the strip changes, not the shore: " + x(k) + ", " + z(k));
            }
        }
    }

    @Test
    void aCreekDownTheSameStripStays() throws Exception {
        // The same ground, with water seen along the river map's line, and then with a stream drained along it.
        for (boolean stream : new boolean[] {false, true}) {
            Strip strip = new Strip();
            for (int k = 0; k < strip.seen.length; k++) if (strip.river[k] != 0) {
                if (stream) strip.drained[k] = 1;
                else strip.seen[k] = (byte) Math.max(strip.seen[k], 60);
            }
            try (SyntheticWorld world = strip.world(); Water water = new Water(world, strip)) {
                int before = drowned(strip, wet(world, water, false, 0)), now = drowned(strip, wet(world, water, true, 0));
                assertTrue(before > 150 && now > before * 9 / 10, (stream ? "a stream: " : "a creek: ") + now + " of " + before);
            }
        }
    }
}
