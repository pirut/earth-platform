package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/** A server of one surface water square, whatever file is asked for, which answers with errors as told. */
public final class SurfaceWaterServer implements AutoCloseable {
    private static final int SIDE = 40_000, BLOCK = 256 * 256, BLOCKS = 157 * 157, TABLES = 8 + 2 + 9 * 12 + 4, DATA = TABLES + 8 * BLOCKS;

    /** A whole square whose every block is the same one, wet nine times in ten along a river 6 pixels wide. */
    private static byte[] square() {
        ByteBuffer out = ByteBuffer.allocate(DATA + BLOCK).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) 9);
        int[][] tags = {{256, SIDE}, {257, SIDE}, {258, 8}, {259, 1}, {277, 1}, {322, 256}, {323, 256}};
        for (int[] tag : tags) out.putShort((short) tag[0]).putShort((short) 4).putInt(1).putInt(tag[1]);
        out.putShort((short) 324).putShort((short) 4).putInt(BLOCKS).putInt(TABLES);
        out.putShort((short) 325).putShort((short) 4).putInt(BLOCKS).putInt(TABLES + 4 * BLOCKS);
        out.putInt(0);
        for (int k = 0; k < BLOCKS; k++) out.putInt(DATA);
        for (int k = 0; k < BLOCKS; k++) out.putInt(BLOCK);
        for (int k = 0; k < BLOCK; k++) out.put((byte) (k % 256 >= 125 && k % 256 < 131 ? 90 : 0));
        return out.array();
    }

    final AtomicInteger asked = new AtomicInteger();
    /** The answer to all requests, and those to requests for the tables and for a part of the picture where all else is well; 206 gives the file. */
    public volatile int status = 403, tables = 206, blocks = 206;
    private final HttpServer server;

    public SurfaceWaterServer() throws Exception {
        byte[] tiff = square();
        server = LocalServers.create();
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
            int from = Integer.parseInt(span[0]), to = Math.min(tiff.length - 1, Integer.parseInt(span[1]));
            int answer = status != 206 || from == 0 ? status : from >= DATA ? blocks : tables;
            if (answer != 206) exchange.sendResponseHeaders(answer, -1);
            else {
                exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + tiff.length);
                exchange.sendResponseHeaders(206, to + 1 - from);
                exchange.getResponseBody().write(tiff, from, to + 1 - from);
            }
            exchange.close();
        });
        server.start();
    }

    URI base() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"); }

    public SurfaceWaterSource source(Path cache, boolean asksAgain) throws Exception {
        return new SurfaceWaterSource(base(), cache, true, 64, 2, Duration.ofSeconds(5), asksAgain);
    }

    /** The middle of the first river at or east of a longitude, and so many blocks farther on: 128 pixels into a block. */
    public static double river(double longitude, int blocks) {
        double west = Math.floor(longitude / 10) * 10;
        return west + ((Math.floor((longitude - west) * 4000 / 256) + blocks) * 256 + 128.5) / 4000;
    }

    /** The wait after every refusal is over. */
    public static void forget(SurfaceWaterSource source) { source.forgetRefusals(); }

    /** Has a source ask for what was refused, and waits until it has it. */
    public static void fetch(SurfaceWaterSource source) throws InterruptedException {
        IntSupplier arrived = source.arrivalCounter();
        int before = arrived.getAsInt();
        for (int wait = 0; wait < 1000 && arrived.getAsInt() == before; wait++) {
            source.askRefused();
            Thread.sleep(10);
        }
        if (arrived.getAsInt() == before) throw new AssertionError("never arrived");
    }

    @Override public void close() { server.stop(0); }
}
