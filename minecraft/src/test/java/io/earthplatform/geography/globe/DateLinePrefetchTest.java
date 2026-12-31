package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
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
