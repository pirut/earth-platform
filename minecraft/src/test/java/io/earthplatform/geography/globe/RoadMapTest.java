package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The map of roads: what is read of it, and what happens where it does not come. */
class RoadMapTest {
    private static final int X = RoadlessGroundTest.X, Y = RoadlessGroundTest.Y;
    @TempDir Path folder;
    private HttpServer server;
    private URI planet;
    /** Tiles, as x/y, whose answer is held back or refused. */
    private final Set<String> silent = ConcurrentHashMap.newKeySet(), refused = ConcurrentHashMap.newKeySet();
    private final AtomicInteger served = new AtomicInteger();
    /** Milliseconds each tile takes, and the names the requests give themselves. */
    private volatile int slowness;
    private final Set<String> agents = ConcurrentHashMap.newKeySet();

    @BeforeEach void start() throws IOException {
        server = LocalServers.create();
        server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
        planet = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/planet/");
        byte[] road = RoadlessGroundTest.road("", "motorway", -2000, 0, 2000, 0);
        server.createContext("/planet/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = path.endsWith("latest") ? ("{\"tiles\":[\"" + planet + "20260101_000000_pt/{z}/{x}/{y}.pbf\"]}").getBytes(StandardCharsets.UTF_8) : road;
            String tile = path.replaceAll(".*/12/", "").replace(".pbf", "");
            agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            try { if (!path.endsWith("latest")) Thread.sleep(slowness); } catch (InterruptedException stop) { }
            for (int k = 0; k < 100 && silent.contains(tile); k++) {
                try { Thread.sleep(50); } catch (InterruptedException stop) { break; }
            }
            if (!path.endsWith("latest")) served.incrementAndGet();
            if (refused.contains(tile)) exchange.sendResponseHeaders(404, -1);
            else {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private RoadMap open(long wait) { return new RoadMap(folder, planet, Duration.ofSeconds(8), wait); }

    private Path file(int x, int y) { return folder.resolve(x + "/" + y + ".mvt.gz"); }

    @Test void aTileIsKeptInTheWorldAndReadFromItAgain() {
        assertEquals(1, open(6000).at(X, Y).lines.size());
        assertTrue(Files.exists(file(X, Y)));
        int before = served.get();
        RoadMap again = open(6000);
        assertEquals(1, again.at(X, Y).lines.size());
        assertEquals(before, served.get());
        assertFalse(again.lacksAny());
    }

    @Test void aTileThatDoesNotComeHoldsNothingUpAndIsNeverSavedAsEmpty() throws Exception {
        String slow = X + "/" + Y, next = X + 1 + "/" + Y;
        silent.add(slow);
        silent.add(next);
        RoadMap map = open(700);
        long begun = System.nanoTime();
        assertSame(RoadLines.NONE, map.at(X, Y));
        long first = (System.nanoTime() - begun) / 1_000_000;
        assertTrue(first >= 600 && first < 4000, "waited " + first + " ms");
        assertFalse(Files.exists(file(X, Y)));
        assertTrue(map.lacksAny());
        assertTrue(map.lacking(RoadlessGroundTest.latitude(Y + 0.5), (X + 0.5) / 4096 * 360 - 180));
        assertFalse(map.lacking(RoadlessGroundTest.latitude(Y + 3.5), (X + 0.5) / 4096 * 360 - 180));
        // The next one is not waited for as long.
        begun = System.nanoTime();
        assertSame(RoadLines.NONE, map.at(X + 1, Y));
        assertTrue((System.nanoTime() - begun) / 1_000_000 < RoadMap.SHORT_WAIT + 2000);
        // What is lacking stays so for this session, whenever it comes: half of a lake must not be worked out with it.
        silent.clear();
        for (int k = 0; k < 200 && !Files.exists(file(X, Y)); k++) Thread.sleep(50);
        assertTrue(Files.exists(file(X, Y)), "the late tile is kept for the next time");
        assertSame(RoadLines.NONE, map.at(X, Y));
        assertEquals(1, map.at(X, Y + 1).lines.size(), "others are had as ever");
        RoadMap reopened = open(6000);
        assertEquals(1, reopened.at(X, Y).lines.size());
        assertFalse(reopened.lacksAny());
    }

    @Test void aRefusedTileIsLackingAtOnceAndAskedForAgainNextTime() {
        refused.add(X + "/" + Y);
        RoadMap map = open(6000);
        assertSame(RoadLines.NONE, map.at(X, Y));
        assertTrue(map.lacksAny());
        assertFalse(Files.exists(file(X, Y)));
        refused.clear();
        assertEquals(1, open(6000).at(X, Y).lines.size());
    }

    /** A line that is slow but works loses no tile, however long one waits for its turn behind others. */
    @Test void aTileWaitingItsTurnIsNotGivenUp() throws Exception {
        slowness = 450;
        RoadMap map = open(1000);
        long begun = System.nanoTime();
        // Forty at four a time are over four seconds of transfers, where one is waited for a second.
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<RoadLines>> all = new java.util.ArrayList<>();
            for (int k = 0; k < 40; k++) {
                int x = X + k % 8, y = Y + k / 8;
                all.add(pool.submit(() -> map.at(x, y)));
            }
            for (var one : all) assertEquals(1, one.get().lines.size());
        }
        assertTrue((System.nanoTime() - begun) / 1_000_000 > 2000, "they did wait their turn");
        assertFalse(map.lacksAny());
    }

    /** And one that is dead is given up as soon as ever, those behind it with it. */
    @Test void aDeadLineHoldsUpNobodyForLong() throws Exception {
        for (int k = 0; k < 24; k++) silent.add(X + k % 8 + "/" + (Y + k / 8));
        RoadMap map = open(700);
        long begun = System.nanoTime();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<java.util.concurrent.Future<RoadLines>> all = new java.util.ArrayList<>();
            for (int k = 0; k < 24; k++) {
                int x = X + k % 8, y = Y + k / 8;
                all.add(pool.submit(() -> map.at(x, y)));
            }
            for (var one : all) assertSame(RoadLines.NONE, one.get());
        }
        long took = (System.nanoTime() - begun) / 1_000_000;
        assertTrue(took < 4000, "took " + took + " ms");
        silent.clear();
    }

    /** The requests say what they are for, and nothing of who asks. */
    @Test void theRequestsNameTheRoads() {
        open(6000).at(X, Y);
        assertEquals(Set.of("EarthPlatform-Roads/1"), agents);
    }

    @Test void roadsOfNeighbouringTilesComeOnceEach() {
        RoadMap map = open(6000);
        // Every tile has the same road from one side to the other: across a tile's east edge there are two, not four.
        List<RoadMap.Trace> near = map.near(12, X, Y, 60);
        double length = 0;
        for (RoadMap.Trace trace : near) for (int i = 2; i < trace.points().length; i += 2)
            length += Math.abs(trace.points()[i] - trace.points()[i - 2]);
        double drawn = 0;
        for (RoadMap.Trace trace : map.near(12, X, Y, 0)) for (int i = 2; i < trace.points().length; i += 2) drawn += Math.abs(trace.points()[i] - trace.points()[i - 2]);
        assertEquals(256.0 * 4000 / RoadlessGroundTest.METRES, drawn, 1);
        assertTrue(length <= 3 * drawn + 1);
    }
}
