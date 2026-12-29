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

    /** Copernicus sinks one end of a flat lake that meets its shore in the tiles: the tiles' lake stands whole. */
    @Test
    void aLakeOnlyTheTilesHoldLevelStaysAtTheirHeight() throws Exception {
        Lake lake = new Lake(51.62, -116.46, 2000, 700, 1958, 17);
        DoubleBinaryOperator copernicus = (lat, lon) -> lake.ground(lat, lon) - 22 * Math.max(0, Math.min(1, 0.5 + (lat - lake.latitude) * 111_195 / 400));
        with(lake.latitude, lake.longitude, 0.1, copernicus, dem -> level(surface(lake.fill(dem, lake::ground), lake::ground, lake, 13), 1958));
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
