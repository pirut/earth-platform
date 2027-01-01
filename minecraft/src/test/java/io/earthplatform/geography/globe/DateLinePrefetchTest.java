package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A map gives a box that crosses the date line with its west east of its east. Everything in it is loaded ahead, on both sides,
 * so that whoever arrives on Taveuni or at the coast of Chukotka there waits for nothing afterwards.
 */
class DateLinePrefetchTest {
    private record Box(String name, double south, double west, double north, double east) {}

    private static final List<Box> BOXES = List.of(new Box("Taveuni", -16.95, 179.85, -16.75, -179.9), new Box("Chukotka", 68.56, 179.85, 68.64, -179.85));

    private interface Read { void at(double latitude, double longitude); }

    /** Reads a box all over, on both sides of the line. */
    private static void read(Box box, Read read) {
        for (int j = 0; j <= 20; j++) {
            double latitude = box.south + (box.north - box.south) * j / 20;
            for (int i = 0; i < 20; i++) {
                read.at(latitude, box.west + (180 - box.west) * i / 20);
                read.at(latitude, -180 + (box.east + 180) * (i + 1) / 20);
            }
        }
    }

    /** Hills with valleys between them, and the tiles asked for. */
    private static GlobalElevation.Tiles hills(Set<String> asked) {
        return (zoom, x, y) -> {
            asked.add(zoom + "/" + x + "/" + y);
            float[] out = new float[256 * 256];
            for (int k = 0; k < out.length; k++) out[k] = (float) (300 + 100 * Math.sin((k % 256) * Math.PI / 32) + (k / 256));
            return out;
        };
    }

    @Test void streamsAreDrainedOnBothSides() {
        for (Box box : BOXES) {
            Set<String> asked = ConcurrentHashMap.newKeySet();
            Drainage drainage = new Drainage(hills(asked), null, 16);
            drainage.prefetch(box.south, box.west, box.north, box.east);
            int before = asked.size();
            assertTrue(before > 0, box.name);
            AtomicInteger steps = new AtomicInteger();
            drainage.links(box.south, box.west, box.north, 179.9999, (a, b, c, d, e) -> steps.incrementAndGet());
            drainage.links(box.south, -180, box.north, box.east, (a, b, c, d, e) -> steps.incrementAndGet());
            assertEquals(before, asked.size(), box.name);
            assertEquals(2, drainage.cachedRegions(), box.name + ": the tile either side of the line, and no others");
        }
    }

    @Test void riversAreTracedOnBothSides(@TempDir Path folder) throws Exception {
        for (Box box : BOXES) try (SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder.resolve(box.name), false)) {
            server.status = 206;
            RiverMap rivers = new RiverMap(record, 256);
            rivers.prefetch(box.south, box.west, box.north, box.east);
            int before = server.asked.get();
            assertTrue(before > 0, box.name);
            read(box, rivers::strength);
            assertEquals(before, server.asked.get(), box.name);
        }
    }

    /** A river is drawn from the pixels round a place too: at the edge of a square that takes the next one. */
    @Test void riversAreTracedAcrossTheEdgesOfTheBox(@TempDir Path folder) throws Exception {
        // From the line, where the first square begins, to just short of where it ends.
        double south = -16.9, north = -16.9 + 1.0 / 128, east = -179.9361;
        for (double west : new double[] {180, -180}) try (SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder.resolve("edge" + west), false)) {
            server.status = 206;
            RiverMap rivers = new RiverMap(record, 256);
            rivers.prefetch(south, west, north, east);
            int before = server.asked.get();
            assertTrue(before > 0);
            for (double latitude : new double[] {south, north}) for (double longitude : new double[] {-180, east}) rivers.strength(latitude, longitude);
            assertEquals(before, server.asked.get(), "from " + west);
        }
        // North and south alike: from the top row of a square to its last.
        double top = SurfaceWaterSource.NORTH - 256.0 * 400 / SurfaceWaterSource.PIXELS_PER_DEGREE, bottom = top - 255.9 / SurfaceWaterSource.PIXELS_PER_DEGREE;
        try (SurfaceWaterServer server = new SurfaceWaterServer(); SurfaceWaterSource record = server.source(folder.resolve("rows"), false)) {
            server.status = 206;
            RiverMap rivers = new RiverMap(record, 256);
            rivers.prefetch(bottom, 10.03, top, 10.031);
            int before = server.asked.get();
            rivers.strength(top, 10.03);
            rivers.strength(bottom, 10.03);
            assertEquals(before, server.asked.get());
        }
    }

    @Test void theCanopyIsLoadedOnBothSides(@TempDir Path folder) throws Exception {
        Set<String> files = ConcurrentHashMap.newKeySet();
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = CanopyFile.serveByPath(CanopyFile.bytes(), path -> {
            asked.incrementAndGet();
            files.add(path);
            return 206;
        });
        try (CanopySource canopy = new CanopySource(base(server), folder, true, 64, 2, Duration.ofSeconds(5))) {
            for (Box box : BOXES) {
                files.clear();
                canopy.prefetch(box.south, box.west, box.north, box.east, 1);
                assertEquals(2, files.size(), box.name);
                int before = asked.get();
                read(box, (latitude, longitude) -> canopy.metres(latitude, longitude, 1));
                assertEquals(before, asked.get(), box.name);
            }
        } finally { server.stop(0); }
    }

    @Test void theLandCoverIsLoadedOnBothSides(@TempDir Path folder) throws Exception {
        Set<String> files = ConcurrentHashMap.newKeySet();
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = CanopyFile.serveByPath(new byte[0], path -> {
            asked.incrementAndGet();
            files.add(path);
            return 404;
        });
        try (WorldCoverSource cover = new WorldCoverSource(base(server), folder, true, 64, 2, Duration.ofSeconds(5))) {
            for (Box box : BOXES) {
                files.clear();
                cover.prefetch(box.south, box.west, box.north, box.east, 0);
                int south = Math.floorDiv((int) Math.floor(box.south), 3) * 3;
                assertEquals(Set.of("/" + WorldCoverSource.name(south, 177), "/" + WorldCoverSource.name(south, -180)), files, box.name);
                int before = asked.get();
                read(box, (latitude, longitude) -> cover.code(latitude, longitude, 0));
                assertEquals(before, asked.get(), box.name);
            }
        } finally { server.stop(0); }
    }

    /** A land cover file whose every full-size block holds data. */
    private static byte[] wholeCover() throws Exception {
        byte[] file = GlobeTest.syntheticCover();
        ByteBuffer out = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        // The tables of the first level follow its directory: where each of 36 by 36 blocks is, and how long. One of them has data.
        int blocks = 36 * 36, offsets = 8 + 2 + 11 * 12 + 4, one = 2 * 36 + 3, at = out.getInt(offsets + 4 * one), length = out.getInt(offsets + 4 * (blocks + one));
        assertTrue(at > 0 && length > 0);
        for (int k = 0; k < blocks; k++) {
            out.putInt(offsets + 4 * k, at);
            out.putInt(offsets + 4 * (blocks + k), length);
        }
        return file;
    }

    /** The last blocks of a file are cut short, so blocks counted on from the west of a box miss them. */
    @Test void theLandCoverIsLoadedUpToTheEdgesOfItsFiles(@TempDir Path folder) throws Exception {
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = CanopyFile.serveByPath(wholeCover(), path -> {
            asked.incrementAndGet();
            return 206;
        });
        List<Box> boxes = List.of(BOXES.get(0), BOXES.get(1), new Box("a file's corner", -15.05, 2.9, -14.95, 3.05), new Box("one place", 47.5, 8.5, 47.5, 8.5));
        try {
            for (Box box : boxes) try (WorldCoverSource cover = new WorldCoverSource(base(server), folder.resolve(box.name), true, 256, 2, Duration.ofSeconds(5))) {
                cover.prefetch(box.south, box.west, box.north, box.east, 0);
                int before = asked.get();
                assertTrue(before > 1, box.name);
                if (box.east < box.west) {
                    read(box, (latitude, longitude) -> assertTrue(cover.code(latitude, longitude, 0) != WorldCoverSource.NO_DATA));
                    if (box == BOXES.get(0)) cover.code(-16.83, 179.999, 0);
                } else for (int j = 0; j <= 50; j++) for (int i = 0; i <= 50; i++)
                    cover.code(box.south + (box.north - box.south) * j / 50, box.west + (box.east - box.west) * i / 50, 0);
                assertEquals(before, asked.get(), box.name);
            }
        } finally { server.stop(0); }
    }

    /** A climate that a server refuses is missing, and not a place without one: what is made from it is not kept. */
    @Test void aRefusedClimateIsNoAnswer(@TempDir Path folder) throws Exception {
        for (int status : new int[] {403, 503}) try (ClimateServer server = new ClimateServer(20); ClimateSource climate = server.source(folder.resolve("refused" + status))) {
            server.status = status;
            assertThrows(MissingTerrainException.class, () -> climate.at(-16.83, 179.95, 0));
        }
    }

    @Test void theClimateIsLoadedOnBothSides(@TempDir Path folder) throws Exception {
        try (ClimateServer server = new ClimateServer(20)) {
            for (Box box : BOXES) for (boolean coarse : new boolean[]{false, true})
                try (ClimateSource climate = server.source(folder.resolve(box.name + coarse))) {
                    if (coarse) climate.prefetchCoarse(box.south, box.west, box.north, box.east);
                    else climate.prefetch(box.south, box.west, box.north, box.east);
                    int before = server.asked.get();
                    if (coarse) read(box, (latitude, longitude) -> climate.coarse(latitude, longitude, 0));
                    else read(box, (latitude, longitude) -> climate.at(latitude, longitude, 0));
                    assertEquals(before, server.asked.get(), box.name + (coarse ? ", coarse" : ""));
                }
        }
    }

    private static URI base(HttpServer server) { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }
}
