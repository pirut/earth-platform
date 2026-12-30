package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The canopy height map's file names and what it answers without a network. */
class CanopySourceTest {
    @Test void filesAreNamedByQuadkey() {
        // Zoom 7 tiles (x, y) as y << 7 | x: the Sierra Nevada's sequoia groves and the middle of the Amazon.
        assertEquals("0230121.tif", CanopySource.name(50 << 7 | 21));
        assertEquals("2101003.tif", CanopySource.name(65 << 7 | 41));
        assertEquals("0000000.tif", CanopySource.name(0));
        assertEquals("3333333.tif", CanopySource.name(127 << 7 | 127));
    }

    @Test void placesWithoutAFileHaveNoReading(@TempDir Path cache) throws Exception {
        // The source remembers a file the bucket does not have, as over open ocean, and answers without asking again.
        Files.write(cache.resolve("0230121.tif.none"), new byte[0]);
        try (CanopySource canopy = new CanopySource(CanopySource.AWS_CANOPY, cache, false, 4, 1, Duration.ofSeconds(1))) {
            assertEquals(CanopySource.UNKNOWN, canopy.metres(36.5647, -118.7515, 1));
            assertEquals(CanopySource.UNKNOWN, canopy.metres(89.0, 0, 1), "past the map's northern edge");
            assertThrows(RuntimeException.class, () -> canopy.metres(-4.6, -63.2, 1), "offline, and not in the cache");
            assertThrows(IllegalArgumentException.class, () -> canopy.metres(0, 0, 7));
        }
    }

    @Test void aReadThatMayNotWaitAsksAndAnswersLater(@TempDir Path cache) throws Exception {
        byte[] file = oneFile();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int from = Integer.parseInt(range[0]), to = Math.min(file.length - 1, Integer.parseInt(range[1]));
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + file.length);
            exchange.sendResponseHeaders(206, to - from + 1);
            try (var out = exchange.getResponseBody()) { out.write(file, from, to - from + 1); }
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        // Tile (64, 64) begins at the equator and the meridian.
        double latitude = -0.01, longitude = 0.01;
        try (CanopySource offline = new CanopySource(base, cache, false, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(CanopySource.NOT_LOADED, offline.loadedMetres(latitude, longitude, 1), "nothing cached: no wait and no failure");
        }
        try (CanopySource canopy = new CanopySource(base, cache, true, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(CanopySource.NOT_LOADED, canopy.loadedMetres(latitude, longitude, 1));
            int metres = CanopySource.NOT_LOADED;
            for (int i = 0; i < 500 && metres == CanopySource.NOT_LOADED; i++) {
                Thread.sleep(10);
                metres = canopy.loadedMetres(latitude, longitude, 1);
            }
            assertEquals(17, metres);
        } finally {
            server.stop(0);
        }
        try (CanopySource offline = new CanopySource(base, cache, false, 4, 1, Duration.ofSeconds(5))) {
            assertEquals(17, offline.loadedMetres(latitude, longitude, 1), "kept on disk");
        }
    }

    /** A canopy file with its full image and six overviews, 17 m all over the first overview's first block and empty elsewhere. */
    private static byte[] oneFile() {
        Deflater deflater = new Deflater();
        byte[] block = new byte[512 * 512], packed = new byte[4096];
        Arrays.fill(block, (byte) 17);
        deflater.setInput(block);
        deflater.finish();
        int length = deflater.deflate(packed);
        deflater.end();
        int levels = CanopySource.MAX_OVERVIEW + 1, entries = 7, directory = 2 + entries * 12 + 4, first = 8;
        int arrays = first + levels * directory, at = arrays, data = arrays;
        for (int level = 0; level < levels; level++) data += 8 * (64 >> level) * (64 >> level);
        ByteBuffer out = ByteBuffer.allocate(data + length).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(first);
        for (int level = 0; level < levels; level++) {
            int blocks = (64 >> level) * (64 >> level);
            out.position(first + level * directory);
            out.putShort((short) entries);
            int[][] tags = {{256, 32768 >> level}, {257, 32768 >> level}, {259, 8}, {322, 512}, {323, 512}};
            for (int[] tag : tags) out.putShort((short) tag[0]).putShort((short) 4).putInt(1).putInt(tag[1]);
            // The last level has one block, whose offset and length stand in the entry itself.
            out.putShort((short) 324).putShort((short) 4).putInt(blocks).putInt(blocks == 1 ? 0 : at);
            out.putShort((short) 325).putShort((short) 4).putInt(blocks).putInt(blocks == 1 ? 0 : at + 4 * blocks);
            out.putInt(level + 1 < levels ? first + (level + 1) * directory : 0);
            if (level == 1) out.putInt(at, data).putInt(at + 4 * blocks, length);
            at += 8 * blocks;
        }
        out.position(data);
        out.put(packed, 0, length);
        return out.array();
    }
}
