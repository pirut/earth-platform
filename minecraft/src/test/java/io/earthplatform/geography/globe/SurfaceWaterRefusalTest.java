package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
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

    @Test
    void aRefusalIsNoAnswerAndIsAskedAgainWhileAnAbsentFileIsKept(@TempDir Path folder) throws Exception {
        byte[] tiff = square();
        int[] status = {403};
        AtomicInteger asked = new AtomicInteger();
        HttpServer server = LocalServers.create();
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            if (status[0] != 206) exchange.sendResponseHeaders(status[0], -1);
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
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        // The river's middle: 128 pixels into a block.
        double longitude = 10 + (Math.floor((LONGITUDE - 10) * 4000 / 256) * 256 + 128.5) / 4000;
        Path saved = folder.resolve("rivers");
        try (var other = Executors.newSingleThreadExecutor()) {
            try (var source = new SurfaceWaterSource(base, folder.resolve("water"), true, 64, 2, Duration.ofSeconds(5))) {
                RiverMap rivers = new RiverMap(source, null, 16, true, saved, "refusal");
                for (int k = 0; k < 3; k++) {
                    assertEquals(0, source.occurrence(LATITUDE, longitude), "as before for all who only look");
                    assertThrows(MissingTerrainException.class, () -> rivers.certainOccurrence(LATITUDE, longitude));
                    assertThrows(ExecutionException.class, () -> other.submit(() -> rivers.certainOccurrence(LATITUDE, longitude)).get());
                }
                assertEquals(0, rivers.strength(LATITUDE, longitude));
                assertEquals(1, asked.get(), "asked once, then left alone until the wait is over");
                assertFalse(Files.exists(saved) && Files.walk(saved).anyMatch(Files::isRegularFile), "rivers traced without the record are not saved");
                status[0] = 206;
                source.forgetRefusals();
                assertEquals(90, rivers.certainOccurrence(LATITUDE, longitude));
                assertEquals(90, other.submit(() -> source.occurrence(LATITUDE, longitude)).get(), "another thread remembers no refusal");
                RiverMap after = new RiverMap(source, null, 16, true, saved, "refusal");
                assertTrue(after.strength(LATITUDE, longitude) > 0.5, "traced anew: " + after.strength(LATITUDE, longitude));
            }
            status[0] = 404;
            try (var source = new SurfaceWaterSource(base, folder.resolve("absent"), true, 64, 2, Duration.ofSeconds(5))) {
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "no file is an answer: water was never seen");
                status[0] = 403;
                source.forgetRefusals();
                assertEquals(0, source.certainOccurrence(LATITUDE, longitude), "and is kept");
            }
        } finally { server.stop(0); }
    }
}
