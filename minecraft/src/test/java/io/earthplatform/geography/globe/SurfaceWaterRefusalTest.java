package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A surface water file the server refuses, as a filtered network does, is not one that is not there. */
@Timeout(60)
class SurfaceWaterRefusalTest {
    private static final int SIDE = 40_000, BLOCK = 256 * 256;
    private static final double LATITUDE = 46.3, LONGITUDE = 12.1;

    /** A whole square whose every block is the same one, wet nine times in ten along a river 6 pixels wide. */
    private static byte[] square() throws Exception {
        int blocks = 157 * 157, tables = 8 + 2 + 9 * 12 + 4, data = tables + 8 * blocks;
        ByteBuffer out = ByteBuffer.allocate(data + BLOCK).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) 9);
        int[][] tags = {{256, SIDE}, {257, SIDE}, {258, 8}, {259, 1}, {277, 1}, {322, 256}, {323, 256}};
        for (int[] tag : tags) out.putShort((short) tag[0]).putShort((short) 4).putInt(1).putInt(tag[1]);
        out.putShort((short) 324).putShort((short) 4).putInt(blocks).putInt(tables);
        out.putShort((short) 325).putShort((short) 4).putInt(blocks).putInt(tables + 4 * blocks);
        out.putInt(0);
        for (int k = 0; k < blocks; k++) out.putInt(data);
        for (int k = 0; k < blocks; k++) out.putInt(BLOCK);
        for (int k = 0; k < BLOCK; k++) out.put((byte) (k % 256 >= 125 && k % 256 < 131 ? 90 : 0));
        return out.array();
    }

    /** A server of that square, whatever file is asked for, which answers with an error while {@link #status} is not 206. */
    private static final class Server implements AutoCloseable {
        final AtomicInteger asked = new AtomicInteger();
        volatile int status = 403;
        private final HttpServer server = LocalServers.create();

        Server() throws Exception {
            byte[] tiff = square();
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                asked.incrementAndGet();
                if (status != 206) exchange.sendResponseHeaders(status, -1);
                else {
                    String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
                    int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
                    exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                    exchange.sendResponseHeaders(206, to + 1 - from);
                    exchange.getResponseBody().write(tiff, from, to + 1 - from);
                }
                exchange.close();
            });
            server.start();
        }

        SurfaceWaterSource source(Path cache, boolean asksAgain) throws Exception {
            return new SurfaceWaterSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), cache, true, 64, 2, Duration.ofSeconds(5), asksAgain);
        }

        @Override public void close() { server.stop(0); }
    }

    /** The river's middle: 128 pixels into a block, and so many blocks east. */
    private static double river(int blocks) { return 10 + ((Math.floor((LONGITUDE - 10) * 4000 / 256) + blocks) * 256 + 128.5) / 4000; }

    private static boolean anySaved(Path folder) throws Exception {
        if (!Files.exists(folder)) return false;
        try (var files = Files.walk(folder)) { return files.anyMatch(Files::isRegularFile); }
    }

    @Test
    void aRefusalIsNoAnswerAndIsAskedAgainWhileAnAbsentFileIsKept(@TempDir Path folder) throws Exception {
        double longitude = river(0);
        Path saved = folder.resolve("rivers");
        try (Server server = new Server(); var other = Executors.newSingleThreadExecutor()) {
            try (var source = server.source(folder.resolve("water"), true)) {
                RiverMap rivers = new RiverMap(source, null, 16, true, saved, "refusal");
                for (int k = 0; k < 3; k++) {
                    assertEquals(0, source.occurrence(LATITUDE, longitude), "as before for all who only look");
                    assertThrows(RefusedDataException.class, () -> rivers.certainOccurrence(LATITUDE, longitude));
                    assertThrows(ExecutionException.class, () -> other.submit(() -> rivers.certainOccurrence(LATITUDE, longitude)).get());
                }
                assertEquals(0, rivers.strength(LATITUDE, longitude));
                assertEquals(1, server.asked.get(), "asked once, then left alone until the wait is over");
                assertFalse(anySaved(saved), "rivers traced without the record are not saved");
                server.status = 206;
                source.forgetRefusals();
                assertEquals(90, rivers.certainOccurrence(LATITUDE, longitude));
                assertEquals(90, other.submit(() -> source.occurrence(LATITUDE, longitude)).get(), "another thread remembers no refusal");
                assertTrue(rivers.strength(LATITUDE, longitude) > 0.5, "traced anew: " + rivers.strength(LATITUDE, longitude));
                assertTrue(anySaved(saved), "whole, it is saved");
            }
            server.status = 404;
            try (var source = server.source(folder.resolve("absent"), true)) {
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "no file is an answer: water was never seen");
                server.status = 403;
                source.forgetRefusals();
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "and is kept");
            }
        }
    }

    @Test
    void whoWaitedForAFileThatIsThenRefusedWaitsNoLongerAndIsToldTheHost(@TempDir Path folder) throws Exception {
        for (boolean asksAgain : new boolean[] {true, false}) try (Server server = new Server(); var source = server.source(folder.resolve("water" + asksAgain), asksAgain)) {
            GroundWaits waits = GroundWaits.begin();
            server.status = 500;
            var failed = assertThrows(MissingTerrainException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            assertFalse(failed instanceof RefusedDataException);
            HostBackoff.clear(failed.trouble().uri());
            waits.needed("cube", failed, () -> true);
            assertEquals(HostBackoff.Why.ERROR, waits.lacking().getFirst().why());
            server.status = 403;
            var refused = assertThrows(RefusedDataException.class, () -> source.certainOccurrence(LATITUDE, river(0)));
            assertEquals(403, refused.trouble().status());
            assertEquals(failed.trouble().uri(), refused.trouble().uri());
            assertEquals(0, waits.lacking().size(), "the ground is made without it");
        } finally { GroundWaits.begin(); }
    }

    @Test
    void aSourceThatDoesNotAskAgainKeepsItsRefusalForTheSessionAndSavesNoRiver(@TempDir Path folder) throws Exception {
        double longitude = river(0);
        Path saved = folder.resolve("rivers");
        try (Server server = new Server()) {
            try (var source = server.source(folder.resolve("water"), false)) {
                RiverMap rivers = new RiverMap(source, null, 16, true, saved, "refusal");
                assertEquals(0, rivers.strength(LATITUDE, longitude));
                server.status = 206;
                for (int k = 0; k < 2; k++) {
                    source.forgetRefusals();
                    rivers.askRefused();
                    assertEquals(0, rivers.strength(LATITUDE, longitude), "no river comes up beside ground made without it");
                    assertEquals(0, rivers.strength(LATITUDE, river(9)), "nor the rest of it farther on");
                    assertEquals(0, source.occurrence(LATITUDE, longitude));
                }
                assertEquals(1, server.asked.get());
                assertFalse(anySaved(saved), "and the next session does not find it dry");
            }
            try (var source = server.source(folder.resolve("water"), false)) {
                assertTrue(new RiverMap(source, null, 16, true, saved, "refusal").strength(LATITUDE, longitude) > 0.5);
            }
        }
    }

    @Test
    void riversTracedAtDifferentTimesAreMadeAnewTogether(@TempDir Path folder) throws Exception {
        long half = RangeFiles.FORBIDDEN_TTL_NANOS / 2 + 1;
        try (Server server = new Server(); var source = server.source(folder.resolve("water"), true)) {
            RiverMap rivers = new RiverMap(source, null, 16, true, null, null);
            assertEquals(0, rivers.strength(LATITUDE, river(0)));
            source.pass(half);
            assertEquals(0, rivers.strength(LATITUDE, river(9)), "a square traced later, by the same refusal");
            server.status = 206;
            source.pass(half);
            for (int blocks : new int[] {0, 9}) assertTrue(rivers.strength(LATITUDE, river(blocks)) > 0.5, blocks + " blocks east");
        }
    }

    @Test
    void whoWaitsForARefusedFileHasItAskedForAndIsTold(@TempDir Path folder) throws Exception {
        try (Server server = new Server(); var source = server.source(folder.resolve("water"), true)) {
            var arrived = source.arrivalCounter();
            source.askRefused();
            assertEquals(0, server.asked.get(), "nothing was refused yet");
            assertEquals(0, source.occurrence(LATITUDE, river(0)));
            source.pass(RangeFiles.FORBIDDEN_TTL_NANOS / 2);
            source.askRefused();
            Thread.sleep(100);
            assertEquals(1, server.asked.get(), "its wait goes on");
            assertEquals(0, arrived.getAsInt());
            server.status = 206;
            source.pass(RangeFiles.FORBIDDEN_TTL_NANOS / 2 + 1);
            source.askRefused();
            for (int wait = 0; wait < 1000 && arrived.getAsInt() == 0; wait++) Thread.sleep(10);
            assertEquals(1, arrived.getAsInt());
            assertEquals(90, source.occurrence(LATITUDE, river(0)));
        }
    }
}
