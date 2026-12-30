package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;

/** A small canopy height file and a server of it, for tests. */
public final class CanopyFile {
    private CanopyFile() {}

    public interface Status { int get() throws InterruptedException; }

    /** As if the source's refusals were old: asked again at once. */
    public static void forgetRefusals(CanopySource source) {
        source.retryNanos = 0;
        source.forgetRefusals();
    }

    public static HttpServer serve(byte[] file) throws Exception { return serve(file, () -> 206); }

    /** A server of one file under every name, answering each request with the status given: 206 sends the range. */
    public static HttpServer serve(byte[] file, Status status) throws Exception {
        return serveByPath(file, path -> {
            try { return status.get(); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
        });
    }

    /** As {@link #serve(byte[], Status)}, the status given by the path asked for. */
    public static HttpServer serveByPath(byte[] file, java.util.function.ToIntFunction<String> status) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(run -> {
            Thread thread = new Thread(run);
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/", exchange -> {
            int code = status.applyAsInt(exchange.getRequestURI().getPath());
            if (code != 206) {
                exchange.sendResponseHeaders(code, -1);
                exchange.close();
                return;
            }
            String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
            int from = Integer.parseInt(range[0]), to = Math.min(file.length - 1, Integer.parseInt(range[1]));
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + file.length);
            exchange.sendResponseHeaders(206, to - from + 1);
            try (var out = exchange.getResponseBody()) { out.write(file, from, to - from + 1); }
        });
        server.start();
        return server;
    }

    /** The name of the file a place is read from. */
    public static String name(double latitude, double longitude) {
        double world = 128, radians = Math.toRadians(latitude);
        int x = (int) ((longitude + 180) / 360 * world), y = (int) ((1 - Math.log(Math.tan(radians) + 1 / Math.cos(radians)) / Math.PI) / 2 * world);
        return CanopySource.name(y << 7 | x);
    }

    /** A canopy file with its full image and six overviews, 17 m all over the first overview's first block and empty elsewhere. */
    public static byte[] bytes() {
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
