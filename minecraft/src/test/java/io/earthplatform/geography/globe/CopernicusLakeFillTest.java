package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.DoubleBinaryOperator;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;

/** {@link CopernicusFill} over mapped lakes: one height each (#382, #396), and older pins as they were. */
class CopernicusLakeFillTest {
    private static final int SIDE = 256;

    /**
     * A lake: a box round a place, {@code length} m from north to south and {@code width} m across, its surface at
     * {@code level}, and the ground rising {@code rise} m from its shore over a kilometre.
     */
    private record Lake(double latitude, double longitude, double length, double width, double level, double rise) {
        /** Metres from the lake's shore; 0 in it. */
        double shore(double lat, double lon) {
            double north = Math.abs(lat - latitude) * 111_195 - length / 2;
            double east = Math.abs(lon - longitude) * 111_195 * StrictMath.cos(StrictMath.toRadians(latitude)) - width / 2;
            return StrictMath.hypot(Math.max(0, north), Math.max(0, east));
        }
        boolean in(double lat, double lon) { return shore(lat, lon) == 0; }
        double ground(double lat, double lon) { return level + rise * Math.min(1, shore(lat, lon) / 1000); }
        CopernicusFill fill(CopernicusSource dem, DoubleBinaryOperator tiles) {
            return new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, (lat, lon) -> false, this::in, 64);
        }
    }

    private interface Body { void run(CopernicusSource dem) throws Exception; }

    /** Serves one degree square of Copernicus at its real size: the ground within {@code reach} degrees of a place, flat past it. */
    private static void with(double latitude, double longitude, double reach, DoubleBinaryOperator ground, Body body) throws Exception {
        int south = (int) Math.floor(latitude), west = (int) Math.floor(longitude);
        double far = ground.applyAsDouble(latitude + reach, longitude + reach);
        byte[] file = ElevationArcticRepairTest.syntheticCog(south, west, south >= 60 ? 1800 : 2400, 3600, 1024, (lat, lon) ->
                Math.abs(lat - latitude) > reach || Math.abs(lon - longitude) > reach ? far : ground.applyAsDouble(lat, lon));
        HttpServer server = ElevationArcticRepairTest.cogServer(new HashMap<>(Map.of(CopernicusSource.name(south, west) + ".tif", file)));
        try (var dem = new CopernicusSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/cop/"), null, true, 64, 4, Duration.ofSeconds(20))) {
            body.run(dem);
        } finally {
            server.stop(0);
            ((ExecutorService) server.getExecutor()).shutdownNow();
        }
    }

    private static float[] tile(int zoom, int x, int y, DoubleBinaryOperator ground) {
        float[] t = new float[SIDE * SIDE];
        double[] lon = new double[SIDE];
        for (int px = 0; px < SIDE; px++) lon[px] = ElevationArcticRepairTest.tileLon(zoom, x, px);
        for (int py = 0; py < SIDE; py++) {
            double lat = ElevationArcticRepairTest.tileLat(zoom, y, py);
            for (int px = 0; px < SIDE; px++) t[py * SIDE + px] = (float) ground.applyAsDouble(lat, lon[px]);
        }
        return t;
    }

    private static float[] filled(CopernicusFill fill, DoubleBinaryOperator tiles, int zoom, int x, int y) {
        float[] values = tile(zoom, x, y, tiles);
        fill.apply(values, zoom, x, y);
        return values;
    }

    private static long crc(float[] values) {
        ByteBuffer bytes = ByteBuffer.allocate(values.length * 4);
        bytes.asFloatBuffer().put(values);
        CRC32 crc = new CRC32();
        crc.update(bytes.array());
        return crc.getValue();
    }

    /** The lowest and highest a fill leaves the lake, over every tile it lies in. */
    private static double[] surface(CopernicusFill fill, DoubleBinaryOperator tiles, Lake lake, int zoom) {
        double dLat = lake.length / 2 / 111_195, dLon = lake.width / 2 / 111_195 / Math.cos(Math.toRadians(lake.latitude));
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int y = ElevationArcticRepairTest.mercatorTileY(zoom, lake.latitude + dLat); y <= ElevationArcticRepairTest.mercatorTileY(zoom, lake.latitude - dLat); y++)
            for (int x = ElevationArcticRepairTest.mercatorTileX(zoom, lake.longitude - dLon); x <= ElevationArcticRepairTest.mercatorTileX(zoom, lake.longitude + dLon); x++) {
                float[] values = filled(fill, tiles, zoom, x, y);
                for (int i = 0; i < values.length; i++) {
                    if (!lake.in(ElevationArcticRepairTest.tileLat(zoom, y, i / SIDE), ElevationArcticRepairTest.tileLon(zoom, x, i % SIDE))) continue;
                    low = Math.min(low, values[i]);
                    high = Math.max(high, values[i]);
                }
            }
        return new double[] {low, high};
    }

    private static void level(double[] surface, double expected) {
        assertEquals(expected, surface[0], 1, "the lake's lowest, with its highest at " + surface[1]);
        assertEquals(expected, surface[1], 1, "the lake's highest, with its lowest at " + surface[0]);
    }

    /**
     * Copernicus sinks one end of a flat lake that meets its shore in the tiles. No real lake was met like it, and
     * keeping the tiles there undid the fill's own repairs, so it stays as the fill has it.
     */
    @Test
    void aLakeCopernicusDoesNotHoldLevelStaysAsV3LeftIt() throws Exception {
        Lake lake = new Lake(51.62, -116.46, 2000, 700, 1958, 17);
        DoubleBinaryOperator copernicus = (lat, lon) -> lake.ground(lat, lon) - 22 * Math.max(0, Math.min(1, 0.5 + (lat - lake.latitude) * 111_195 / 400));
        with(lake.latitude, lake.longitude, 0.1, copernicus, dem -> asV3(dem, lake::ground, lake, lake));
    }

    /** Three quarters of a lake at 100 m in Copernicus and the rest at 118 m, where the tiles are flat at 108 m: not level. */
    @Test
    void aLakeWithAHighEndInCopernicusIsNotLevel() throws Exception {
        Lake split = new Lake(51.62, -116.46, 4000, 1200, 108, 60);
        DoubleBinaryOperator two = (lat, lon) -> split.ground(lat, lon) - 8 + 18 * Math.max(0, Math.min(1, 0.5 + ((lat - split.latitude) * 111_195 - 1000) / 200));
        with(split.latitude, split.longitude, 0.1, two, dem -> asV3(dem, split::ground, split, split));
    }

    private static CopernicusFill v3(CopernicusSource dem, DoubleBinaryOperator tiles) {
        return new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, (lat, lon) -> false, true, 64);
    }

    private static CopernicusFill v4(CopernicusSource dem, DoubleBinaryOperator tiles, Lake... lakes) {
        return new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, (lat, lon) -> false,
                (lat, lon) -> java.util.Arrays.stream(lakes).anyMatch(lake -> lake.in(lat, lon)), 64);
    }

    /** Asserts that a lake's own water has the heights v3 gives it, whatever the water mapped round it. */
    private static void asV3(CopernicusSource dem, DoubleBinaryOperator tiles, Lake lake, Lake... mapped) {
        CopernicusFill before = v3(dem, tiles), after = v4(dem, tiles, mapped);
        int zoom = 13, seen = 0;
        double dLat = lake.length / 2 / 111_195, dLon = lake.width / 2 / 111_195 / Math.cos(Math.toRadians(lake.latitude));
        for (int y = ElevationArcticRepairTest.mercatorTileY(zoom, lake.latitude + dLat); y <= ElevationArcticRepairTest.mercatorTileY(zoom, lake.latitude - dLat); y++)
            for (int x = ElevationArcticRepairTest.mercatorTileX(zoom, lake.longitude - dLon); x <= ElevationArcticRepairTest.mercatorTileX(zoom, lake.longitude + dLon); x++) {
                float[] was = filled(before, tiles, zoom, x, y), is = filled(after, tiles, zoom, x, y);
                for (int i = 0; i < is.length; i++) {
                    double lat = ElevationArcticRepairTest.tileLat(zoom, y, i / SIDE), lon = ElevationArcticRepairTest.tileLon(zoom, x, i % SIDE);
                    if (!lake.in(lat, lon)) continue;
                    seen++;
                    assertEquals(was[i], is[i], 0.1, "the lake's own water at " + lat + ", " + lon);
                }
            }
        assertTrue(seen > 100);
    }

    /**
     * A lake left alone beside one that comes down 22 m, across the corner of four parts: the fade stops at its shore,
     * whether the sources agree over it or it was at odds and not level in Copernicus.
     */
    @Test
    void aFadeNeverEntersAnotherLake() throws Exception {
        Lake odd = new Lake(51.75, -116.265, 3000, 1200, 1936, 0), other = new Lake(51.75, -116.2477, 2000, 700, 1936, 0);
        for (double lean : new double[] {0, 22}) {
            DoubleBinaryOperator copernicus = (lat, lon) -> 1936 - (other.shore(lat, lon) < 200 ? lean * Math.max(0, Math.min(1, 0.5 + (lat - other.latitude) * 111_195 / 400)) : 0);
            DoubleBinaryOperator tiles = (lat, lon) -> 1936 + (other.shore(lat, lon) < 200 ? 4 : 22 * Math.max(0, 1 - odd.shore(lat, lon) / 400));
            with(odd.latitude, odd.longitude, 0.1, copernicus, dem -> {
                asV3(dem, tiles, other, odd, other);
                level(surface(v4(dem, tiles, odd, other), tiles, odd, 13), 1936);
            });
        }
    }

    /** Beyond SRTM, a river the regional shift alone puts right keeps the tiles' fine bed: short, and too long to be read whole. */
    @Test
    void aShiftAloneDoesNotTakeWaterFromTheTiles() throws Exception {
        for (double length : new double[] {6000, 40_000}) {
            Lake river = new Lake(64.3, 24.5, length, 640, 100, 60);
            DoubleBinaryOperator tiles = (lat, lon) -> river.ground(lat, lon) + 17;
            with(river.latitude, river.longitude, 0.3, river::ground, dem -> {
                CopernicusFill fill = river.fill(dem, tiles);
                for (double lat = river.latitude - 0.02; lat <= river.latitude + 0.02; lat += 0.001) {
                    assertEquals(17, fill.datum(lat, river.longitude), 1);
                    assertEquals(0, fill.weight(lat, river.longitude), 1e-6, "at " + lat + ", length " + length);
                }
            });
        }
    }

    /** Hiidenvesi (#396): an open lake the shift leaves uneven, by less than would show the sources differ, comes out level. */
    @Test
    void openWaterUnderAShiftIsLevelThoughTheSourcesNearlyAgree() throws Exception {
        Lake lake = new Lake(60.26, 24.67, 3000, 1500, 31.5, 30);
        DoubleBinaryOperator tiles = (lat, lon) -> lake.ground(lat, lon) + 17 + (lake.in(lat, lon) ? 1.8 * StrictMath.sin((lat - lake.latitude) * 111_195 / 250) : 0);
        with(lake.latitude, lake.longitude, 0.2, lake::ground, dem -> level(surface(lake.fill(dem, tiles), tiles, lake, 13), 31.5));
    }

    /** A thin arm at 100 m in Copernicus with a small broad end at 118 m, where the tiles are flat at 108 m: only the end has nodes clear of its shore, and they are level among themselves. */
    @Test
    void aBroadEndAboveTheRestOfItsLakeIsNotLevel() throws Exception {
        Lake arm = new Lake(51.62, -116.46, 16_600, 150, 108, 0), end = new Lake(arm.latitude + 9200 / 111_195.0, -116.46, 1900, 950, 108, 0);
        double join = arm.latitude + 8275 / 111_195.0;
        with(arm.latitude, arm.longitude, 0.2, (lat, lon) -> lat < join ? 100 : 118, dem -> {
            asV3(dem, (lat, lon) -> 108, arm, arm, end);
            asV3(dem, (lat, lon) -> 108, end, arm, end);
        });
    }

    /** What lies beside a river makes it no open water: three narrow channels with a dry node between them, short and long. */
    @Test
    void waterBesideARiverDoesNotMakeItBroad() throws Exception {
        for (double length : new double[] {6000, 40_000}) {
            Lake river = new Lake(64.3, 24.5, length, 400, 100, 0), left = new Lake(64.3, 24.5 - 0.0107, length, 400, 100, 0), right = new Lake(64.3, 24.5 + 0.0107, length, 400, 100, 0);
            DoubleBinaryOperator tiles = (lat, lon) -> 117;
            with(river.latitude, river.longitude, 0.3, (lat, lon) -> 100, dem -> {
                CopernicusFill fill = v4(dem, tiles, left, river, right);
                for (double lat = 64.28; lat <= 64.32; lat += 0.001) assertEquals(0, fill.weight(lat, river.longitude), 1e-6, "at " + lat + ", length " + length);
            });
        }
    }

    /** Beyond SRTM, a lake whose tiles lie far under Copernicus fades out over as much land as one that far above it. */
    @Test
    void aLakeUnderCopernicusFadesAsFarAsOneAboveIt() throws Exception {
        Lake lake = new Lake(64.3, 24.5, 4000, 2000, 100, 0);
        with(lake.latitude, lake.longitude, 0.2, (lat, lon) -> 100, dem -> {
            double[] weight = new double[2];
            for (int i = 0; i < 2; i++) {
                double sign = i == 0 ? 1 : -1;
                CopernicusFill fill = lake.fill(dem, (lat, lon) -> 100 + sign * 40 * Math.max(0, 1 - lake.shore(lat, lon) / 100));
                weight[i] = fill.weight(lake.latitude, lake.longitude + (1000 + 450) / (111_195 * Math.cos(Math.toRadians(lake.latitude))));
            }
            assertTrue(weight[0] > 0.3, "the fade 450 m off its shore: " + weight[0]);
            assertEquals(weight[0], weight[1], 0.05);
        });
    }

    /**
     * Two lakes with one dry node between them at 64 N, where a check pixel is two nodes wide. Each pixel of water has
     * its own lake's answer, but the fill reads between pixels: the water nearest the other lake, less than half a
     * pixel in from its own pixel's edge, takes a share of that lake's answer, a quarter at its first node. None past it.
     */
    @Test
    void aLakeOneNodeAwayReachesNoFurtherThanTheFirstNode() throws Exception {
        int row = (int) (64.3 * 900);
        for (int parity = 0; parity < 2; parity++) {
            // Copernicus's lake to the west ends with node gap - 1, the left lake begins with node gap + 1.
            int gap = (int) (24.5 * 900) + parity;
            double cell = 1 / 900.0, metres = 111_195 * Math.cos(Math.toRadians(64.3));
            Lake taken = new Lake(64.3, (gap - 10) * cell, 3000, 20 * cell * metres, 100, 0), left = new Lake(64.3, (gap + 11) * cell, 3000, 20 * cell * metres, 100, 0);
            DoubleBinaryOperator tiles = (lat, lon) -> 100 + (lon < (gap + 0.5) * cell && taken.shore(lat, lon) < 60 ? 22 : 0);
            with(64.3, 24.5, 0.2, (lat, lon) -> 100, dem -> {
                CopernicusFill fill = v4(dem, tiles, taken, left), alone = v4(dem, tiles, left);
                double lat = (row + 0.5) * cell;
                assertEquals(1, fill.weight(lat, (gap - 4.5) * cell), 0.01, "the west lake is Copernicus's");
                double first = fill.weight(lat, (gap + 1.5) * cell) - alone.weight(lat, (gap + 1.5) * cell);
                assertTrue(first <= 0.26, "the first node takes " + first);
                for (int node = 2; node < 15; node++)
                    assertEquals(alone.weight(lat, (gap + node + 0.5) * cell), fill.weight(lat, (gap + node + 0.5) * cell), 0.01, "node " + node);
            });
        }
    }

    /**
     * A shift worked out while a square of Copernicus was refused, or from tiles mended without a neighbour, serves
     * that check alone: once healed, the same fill has for the next part what a fresh one has.
     */
    @Test
    void aShiftFromReadsThatHealIsNotKept() throws Exception {
        Lake lake = new Lake(64.80, 24.992, 0.218 * 111_195, 600, 100, 0);
        double beside = 25.0015;
        String east = CopernicusSource.name(64, 25) + ".tif";
        Map<String, byte[]> files = new HashMap<>();
        // The regional shift ends with the west square: one worked out without the east square runs on to its edge.
        for (int west : new int[] {24, 25}) files.put(CopernicusSource.name(64, west) + ".tif", ElevationArcticRepairTest.syntheticCog(64, west, 1800, 3600, 1024, (lat, lon) -> lon < 25 ? 100 : 117));
        java.util.Set<String> refused = java.util.concurrent.ConcurrentHashMap.newKeySet();
        for (boolean square : new boolean[] {true, false}) {
            boolean[] healed = {false};
            CopernicusFill.Tiles tiles = new CopernicusFill.Tiles() {
                @Override public float[] tile(int zoom, int x, int y) {
                    float[] values = new float[SIDE * SIDE];
                    java.util.Arrays.fill(values, square || healed[0] ? 117 : 127);
                    return values;
                }
                @Override public GlobalElevation.Reading reading(int zoom, int x, int y) { return new GlobalElevation.Reading(tile(zoom, x, y), square || healed[0]); }
            };
            if (square) refused.add(east);
            HttpServer server = ElevationArcticRepairTest.cogServer(files, refused);
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/cop/");
            try (var dem = new CopernicusSource(base, null, true, 64, 4, Duration.ofSeconds(20)); var other = new CopernicusSource(base, null, true, 64, 4, Duration.ofSeconds(20))) {
                dem.setForbiddenTtlNanos(Duration.ofSeconds(2).toNanos());
                CopernicusFill same = new CopernicusFill(dem, tiles, (lat, lon) -> false, (lat, lon) -> false, lake::in, 64);
                same.weight(64.7, 24.9);
                refused.clear();
                healed[0] = true;
                if (square) Thread.sleep(2100);
                CopernicusFill fresh = new CopernicusFill(other, tiles, (lat, lon) -> false, (lat, lon) -> false, lake::in, 64);
                for (double lat = 64.70; lat < 64.74; lat += 0.004) {
                    assertEquals(fresh.weight(lat, beside), same.weight(lat, beside), 1e-6, (square ? "after a 403" : "after an unmended tile") + " at " + lat);
                }
            } finally {
                server.stop(0);
                ((ExecutorService) server.getExecutor()).shutdownNow();
            }
        }
    }

    /** A narrow arm goes on level from its lake, without a step at the join, and is a river far from it. */
    @Test
    void anArmOfALargeLakeGoesWithItAndFadesIntoARiver() throws Exception {
        Lake lake = new Lake(51.35, -116.5, 26_000, 2000, 1936, 0), arm = new Lake(51.35 + 20_000 / 111_195.0, -116.5, 14_100, 250, 1936, 0);
        DoubleBinaryOperator tiles = (lat, lon) -> 1936 + 9 * Math.max(0, 1 - Math.min(lake.shore(lat, lon), arm.shore(lat, lon)) / 400);
        with(51.45, lake.longitude, 0.4, (lat, lon) -> 1936, dem -> {
            CopernicusFill before = v3(dem, tiles), after = v4(dem, tiles, lake, arm);
            double join = lake.latitude + 13_000 / 111_195.0, last = 1;
            for (double metres = -1000; metres <= 13_000; metres += 60) {
                double lat = join + metres / 111_195, weight = after.weight(lat, lake.longitude);
                assertEquals(last, weight, 0.1, "a step " + metres + " m up the arm");
                if (metres < 1500) assertEquals(1, weight, 0.02, metres + " m up the arm");
                if (metres > 9000) assertEquals(before.weight(lat, lake.longitude), weight, 0.02, metres + " m up the river");
                last = weight;
            }
        });
    }

    /** Bow Lake (#382): flat in both, 22 m apart, and the fill's weight crosses it. It is Copernicus's whole, down to its shore. */
    @Test
    void aLakeStandingOverCopernicusComesDownWhole() throws Exception {
        Lake lake = new Lake(51.62, -116.46, 3000, 600, 1936, 300);
        DoubleBinaryOperator tiles = (lat, lon) -> lake.ground(lat, lon) + 22 * Math.max(0, 1 - lake.shore(lat, lon) / 400);
        with(lake.latitude, lake.longitude, 0.1, lake::ground, dem -> {
            level(surface(lake.fill(dem, tiles), tiles, lake, 13), 1936);
            double[] before = surface(new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, true, 64), tiles, lake, 13);
            assertTrue(before[1] - before[0] > 5, "v3 bends this lake, or the test shows nothing: " + before[0] + " to " + before[1]);
        });
    }

    /** Bodom (#396): the land stands 17 m too high and the lake is right. The shift is the land's, and the lake keeps its height. */
    @Test
    void aLakeAlreadyRightKeepsItsHeightWhileItsLandIsShifted() throws Exception {
        Lake lake = new Lake(60.26, 24.67, 3000, 1500, 22.5, 30);
        DoubleBinaryOperator tiles = (lat, lon) -> lake.ground(lat, lon) + (lake.in(lat, lon) ? 0 : 17);
        with(lake.latitude, lake.longitude, 0.2, lake::ground, dem -> {
            CopernicusFill fill = lake.fill(dem, tiles);
            for (double lat = lake.latitude - 0.03; lat <= lake.latitude + 0.03; lat += 0.002)
                for (double lon = lake.longitude - 0.04; lon <= lake.longitude + 0.04; lon += 0.004)
                    assertEquals(17, fill.datum(lat, lon), 1, "the land's shift at " + lat + ", " + lon);
            level(surface(fill, tiles, lake, 13), 22.5);
            // The land a little way off keeps the tiles' own detail, less the shift.
            assertEquals(0, fill.weight(lake.latitude, lake.longitude + 0.03), 1e-6);
        });
    }

    /** Whoever asks first, from one thread or several, a lake across two tiles and four parts comes out the same. */
    @Test
    void theOrderTilesAreAskedInDoesNotMatter() throws Exception {
        Lake lake = new Lake(60.25, 24.75, 3000, 1500, 22.5, 30);
        DoubleBinaryOperator tiles = (lat, lon) -> lake.ground(lat, lon) + (lake.in(lat, lon) ? 0 : 17);
        with(lake.latitude, lake.longitude, 0.2, lake::ground, dem -> {
            int zoom = 13, x = ElevationArcticRepairTest.mercatorTileX(zoom, lake.longitude), y = ElevationArcticRepairTest.mercatorTileY(zoom, lake.latitude);
            CopernicusFill one = lake.fill(dem, tiles), other = lake.fill(dem, tiles), many = lake.fill(dem, tiles);
            float[] left = filled(one, tiles, zoom, x, y), right = filled(one, tiles, zoom, x + 1, y);
            float[] rightFirst = filled(other, tiles, zoom, x + 1, y), leftLast = filled(other, tiles, zoom, x, y);
            assertArrayEquals(left, leftLast);
            assertArrayEquals(right, rightFirst);
            var a = CompletableFuture.supplyAsync(() -> filled(many, tiles, zoom, x + 1, y));
            var b = CompletableFuture.supplyAsync(() -> filled(many, tiles, zoom, x, y));
            assertArrayEquals(right, a.get());
            assertArrayEquals(left, b.get());
            level(surface(one, tiles, lake, zoom), 22.5);
        });
    }

    /** Lakes too long to be labelled whole, within SRTM and beyond it: one height from end to end. */
    @Test
    void aLakeLargerThanTheCapHasOneHeight() throws Exception {
        for (Lake lake : new Lake[] {new Lake(51.5, -116.5, 40_000, 3000, 1936, 300), new Lake(60.5, 24.5, 40_000, 5000, 76, 30)}) {
            assertTrue(lake.length / 111_195 * LakeSurfaces.GRID > LakeSurfaces.CAP, "the lake must be larger than the cap");
            boolean north = lake.latitude > 60;
            DoubleBinaryOperator tiles = (lat, lon) -> lake.ground(lat, lon) + (north ? lake.in(lat, lon) ? 0 : 17 : 22 * Math.max(0, 1 - lake.shore(lat, lon) / 400));
            with(lake.latitude, lake.longitude, 0.4, lake::ground, dem -> level(surface(lake.fill(dem, tiles), tiles, lake, 12), lake.level));
        }
    }

    /** Where the sources agree over a lake, as over most, and over a river running down its valley, nothing moves. */
    @Test
    void agreedLakesAndRiversStayAsV3LeftThem() throws Exception {
        Lake lake = new Lake(51.62, -116.46, 4000, 1000, 508, 300);
        for (String kind : new String[] {"lake", "river"}) {
            DoubleBinaryOperator copernicus = (lat, lon) -> lake.ground(lat, lon) + (kind.equals("lake") ? 0 : (lat - lake.latitude) * 111_195 * 0.01);
            DoubleBinaryOperator tiles = (lat, lon) -> copernicus.applyAsDouble(lat, lon) + (kind.equals("lake") ? 4 : 12);
            with(lake.latitude, lake.longitude, 0.1, copernicus, dem -> {
                CopernicusFill v3 = new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, true, 64), v4 = lake.fill(dem, tiles);
                int x = ElevationArcticRepairTest.mercatorTileX(13, lake.longitude), y = ElevationArcticRepairTest.mercatorTileY(13, lake.latitude);
                assertArrayEquals(filled(v3, tiles, 13, x, y), filled(v4, tiles, 13, x, y), kind);
            });
        }
    }

    /** A fjord between steep walls, whose edge the coarse check reads a few metres up, is the sea's: nothing in it moves. */
    @Test
    void waterJoinedToTheSeaIsNoLake() throws Exception {
        Lake fjord = new Lake(60.26, 24.67, 4000, 900, 0, 600);
        DoubleBinaryOperator tiles = (lat, lon) -> fjord.in(lat, lon) ? 0 : fjord.ground(lat, lon) * 1.1 + 7;
        with(fjord.latitude, fjord.longitude, 0.2, fjord::ground, dem -> {
            CopernicusFill v3 = new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, (lat, lon) -> false, true, 64), v4 = fjord.fill(dem, tiles);
            int x = ElevationArcticRepairTest.mercatorTileX(13, fjord.longitude), y = ElevationArcticRepairTest.mercatorTileY(13, fjord.latitude);
            assertArrayEquals(filled(v3, tiles, 13, x, y), filled(v4, tiles, 13, x, y));
        });
    }

    /** Mountain shadow that the land cover maps as water, a speck on a steep wall beyond SRTM, moves nothing; a pond under a shift is a lake. */
    @Test
    void specksOnSteepWallsAreNoLakesButPondsUnderAShiftAre() throws Exception {
        Lake pond = new Lake(60.26, 24.67, 300, 250, 40, 10), speck = new Lake(54234.5 / LakeSurfaces.GRID, 22203.5 / LakeSurfaces.GRID, 100, 100, 400, 900);
        DoubleBinaryOperator shifted = (lat, lon) -> pond.ground(lat, lon) + (pond.in(lat, lon) ? 0 : 17);
        with(pond.latitude, pond.longitude, 0.2, pond::ground, dem -> level(surface(pond.fill(dem, shifted), shifted, pond, 13), 40));
        DoubleBinaryOperator wall = (lat, lon) -> 400 + (lat - speck.latitude) * 111_195 * 0.8, tiles = (lat, lon) -> wall.applyAsDouble(lat, lon) + (speck.shore(lat, lon) < 300 ? 25 : 0);
        with(speck.latitude, speck.longitude, 0.2, wall, dem -> {
            CopernicusFill v3 = new CopernicusFill(dem, (z, x, y) -> tile(z, x, y, tiles), (lat, lon) -> false, (lat, lon) -> false, true, 64), v4 = speck.fill(dem, tiles);
            int x = ElevationArcticRepairTest.mercatorTileX(13, speck.longitude), y = ElevationArcticRepairTest.mercatorTileY(13, speck.latitude);
            assertArrayEquals(filled(v3, tiles, 13, x, y), filled(v4, tiles, 13, x, y));
        });
    }

    /**
     * Older pins give the very bytes they gave before {@link CopernicusFill#LAKE_ID}: recorded with the class as it
     * was at 708bd3fe, over ground with a shift, a lake, a coast, glacier dips, and tiles standing high and low.
     */
    @Test
    void olderPinsGiveTheBytesTheyGaveBefore() throws Exception {
        DoubleBinaryOperator ground = (lat, lon) -> {
            double h = 60 + 70 * StrictMath.sin(lat * 37) * StrictMath.cos(lon * 23) + 25 * StrictMath.sin(lon * 160);
            boolean lake = StrictMath.hypot((lat - 60.26) / 0.02, (lon - 24.67) / 0.05) < 1;
            return lake ? 22.5 : h < 5 ? 0 : h;
        };
        DoubleBinaryOperator tiles = (lat, lon) -> {
            double g = ground.applyAsDouble(lat, lon);
            if (g == 0) return lon > 24.8 ? 40 : 0;
            if (g == 22.5) return 22.5;
            if (lon < 24.52) return g - 18;
            double high = StrictMath.hypot((lat - 60.2) / 0.015, (lon - 24.55) / 0.03) < 1 ? 45 : 0;
            double sunk = StrictMath.hypot((lat - 60.33) / 0.015, (lon - 24.6) / 0.03) < 1 ? -60 : 0;
            return g + 17 + high + sunk;
        };
        StringBuilder found = new StringBuilder();
        with(60.26, 24.62, 0.36, ground, dem -> {
            CopernicusFill.Tiles check = (z, x, y) -> tile(z, x, y, tiles);
            CopernicusFill.Ice ice = (lat, lon) -> lat > 60.3;
            CopernicusFill.Wooded wooded = (lat, lon) -> lat < 60.2;
            for (CopernicusFill fill : new CopernicusFill[] {new CopernicusFill(dem, check, 64), new CopernicusFill(dem, check, ice, 64),
                    new CopernicusFill(dem, check, ice, true, 64), new CopernicusFill(dem, check, ice, wooded, true, 64)}) {
                long all = 0;
                int x = ElevationArcticRepairTest.mercatorTileX(12, 24.62), y = ElevationArcticRepairTest.mercatorTileY(12, 60.26);
                for (int dx = -2; dx <= 2; dx++) for (int dy = -1; dy <= 1; dy++) all = all * 31 + crc(filled(fill, tiles, 12, x + dx, y + dy));
                found.append(fill.id()).append(' ').append(Long.toHexString(all)).append('\n');
            }
        });
        assertEquals("""
                glo30-fill-v1 7e56e0ab4eb8f8b8
                glo30-fill-v2 95062f961287c923
                glo30-fill-v3 6433881515f60306
                glo30-fill-v3 f5edd7454cd3693e
                """, found.toString());
    }
}
