package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Hand-written field tiles, a PMTiles file holding them and a local server for it. No network needed. */
final class FieldFixture {
    private FieldFixture() {}

    static byte[] gzip(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(raw); }
        catch (IOException impossible) { throw new AssertionError(impossible); }
        return out.toByteArray();
    }

    private static final class Message extends ByteArrayOutputStream {
        Message number(long n) {
            while ((n & ~127L) != 0) {
                write((int) (128 | n & 127));
                n >>>= 7;
            }
            write((int) n);
            return this;
        }
        Message delta(int d) { return number(((d << 1) ^ (d >> 31)) & 0xffffffffL); }
        Message field(int tag, byte[] bytes) {
            number(tag).number(bytes.length);
            writeBytes(bytes);
            return this;
        }
    }

    /** A rectangle in tile units, as a ring. */
    static int[] box(int x0, int y0, int x1, int y1) { return new int[] {x0, y0, x1, y0, x1, y1, x0, y1}; }

    /** A {@code fields} layer: each name with its rings (holes are further rings, wound the other way round or not). */
    static byte[] tile(Map<String, List<int[]>> fields) {
        Message layer = new Message().field(10, "fields".getBytes(UTF_8));
        List<String> names = new ArrayList<>(fields.keySet());
        for (int f = 0; f < names.size(); f++) {
            Message geometry = new Message();
            int x = 0, y = 0;
            for (int[] ring : fields.get(names.get(f))) {
                geometry.number(9).delta(ring[0] - x).delta(ring[1] - y).number(((ring.length / 2 - 1) << 3) | 2);
                x = ring[0];
                y = ring[1];
                for (int i = 2; i < ring.length; i += 2) {
                    geometry.delta(ring[i] - x).delta(ring[i + 1] - y);
                    x = ring[i];
                    y = ring[i + 1];
                }
                geometry.number(15);
            }
            Message feature = new Message().field(18, new Message().number(0).number(f).toByteArray()).number(24).number(3)
                    .field(34, geometry.toByteArray());
            layer.field(18, feature.toByteArray());
        }
        layer.field(26, "id".getBytes(UTF_8));
        for (String name : names) layer.field(34, new Message().field(10, name.getBytes(UTF_8)).toByteArray());
        layer.number(40).number(4096).number(120).number(2);
        return new Message().field(26, layer.toByteArray()).toByteArray();
    }

    static Map<String, List<int[]>> one(String name, int[]... rings) {
        Map<String, List<int[]>> fields = new LinkedHashMap<>();
        fields.put(name, List.of(rings));
        return fields;
    }

    /** A directory: {@code entries} are id, run, length, offset. */
    static byte[] directory(List<long[]> entries) {
        Message out = new Message().number(entries.size());
        long last = 0;
        for (long[] e : entries) {
            out.number(e[0] - last);
            last = e[0];
        }
        for (long[] e : entries) out.number(e[1]);
        for (long[] e : entries) out.number(e[2]);
        for (int i = 0; i < entries.size(); i++) {
            long[] e = entries.get(i), before = i == 0 ? null : entries.get(i - 1);
            out.number(before != null && before[3] + before[2] == e[3] ? 0 : e[3] + 1);
        }
        return out.toByteArray();
    }

    /**
     * A PMTiles file of zoom 13 tiles, keyed by {x, y}, with their bytes already compressed. With
     * {@code leaves}, the tiles are listed in a leaf directory under the root.
     */
    static byte[] archive(Map<int[], byte[]> tiles, boolean leaves) {
        TreeMap<Long, byte[]> byId = new TreeMap<>();
        tiles.forEach((at, bytes) -> byId.put(PmTiles.tileId(13, at[0], at[1]), bytes));
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        List<long[]> entries = new ArrayList<>();
        byId.forEach((id, bytes) -> {
            entries.add(new long[] {id, 1, bytes.length, data.size()});
            data.writeBytes(bytes);
        });
        byte[] leaf = new byte[0];
        byte[] root = gzip(directory(entries));
        if (leaves) {
            leaf = root;
            root = gzip(directory(List.of(new long[] {entries.get(0)[0], 0, leaf.length, 0})));
        }
        int leafAt = 127 + root.length, dataAt = leafAt + leaf.length;
        ByteBuffer file = ByteBuffer.allocate(dataAt + data.size()).order(ByteOrder.LITTLE_ENDIAN);
        file.put("PMTiles".getBytes(US_ASCII)).put((byte) 3);
        for (long v : new long[] {127, root.length, leafAt, 0, leafAt, leaf.length, dataAt, data.size()}) file.putLong(v);
        file.position(96);
        file.put((byte) 1).put((byte) 2).put((byte) 2).put((byte) 1).put((byte) 0).put((byte) 13);
        file.position(127);
        file.put(root).put(leaf).put(data.toByteArray());
        return file.array();
    }

    /** A file served by byte range, whose bytes, tag and replies a test can change. */
    static final class Server implements AutoCloseable {
        private final HttpServer server;
        volatile byte[] file;
        volatile String etag = "\"one\"";
        /** When not 0, every reply is this status and no data. */
        volatile int status;
        /** When set, every reply is this whole page with status 200, as a sign-in wall sends. */
        volatile byte[] page;
        /** When true, only reads from the start of the file are answered with {@code page}. */
        volatile boolean pageAtStartOnly;
        /** A Content-Range sent in place of the true one, this many more times; a format of first, last and total. */
        volatile String badRange;
        final java.util.concurrent.atomic.AtomicInteger badRanges = new java.util.concurrent.atomic.AtomicInteger();
        /** When true, each reply waits for its own latch in {@link #held}, in order of arrival. */
        volatile boolean gate;
        final List<java.util.concurrent.CountDownLatch> held = new CopyOnWriteArrayList<>();
        /** Milliseconds to hold a reply. */
        volatile long delay;
        /** The first byte asked for by each request. */
        final List<Long> asked = new CopyOnWriteArrayList<>();
        /** What to do with the next requests, one each: a status, "page", "total" (the wrong one), "range" or nothing. */
        final java.util.Queue<String> script = new java.util.concurrent.ConcurrentLinkedQueue<>();
        final URI uri;

        Server(byte[] file) throws IOException {
            this.file = file;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", exchange -> {
                try (exchange) {
                    String[] range = exchange.getRequestHeaders().getFirst("Range").substring(6).split("-");
                    long from = Long.parseLong(range[0]);
                    asked.add(from);
                    if (delay > 0) Thread.sleep(delay);
                    if (gate) {
                        var latch = new java.util.concurrent.CountDownLatch(1);
                        held.add(latch);
                        latch.await(30, java.util.concurrent.TimeUnit.SECONDS);
                    }
                    String next = script.poll();
                    if ("403".equals(next) || "500".equals(next)) {
                        exchange.sendResponseHeaders(Integer.parseInt(next), -1);
                        return;
                    }
                    byte[] wall = "page".equals(next) ? new byte[] {'n', 'o'} : page;
                    if (wall != null && (!pageAtStartOnly || from == 0)) {
                        exchange.sendResponseHeaders(200, wall.length);
                        exchange.getResponseBody().write(wall);
                        return;
                    }
                    if (status != 0) {
                        if (status == 429) exchange.getResponseHeaders().add("Retry-After", "1");
                        exchange.sendResponseHeaders(status, -1);
                        return;
                    }
                    byte[] now = this.file;
                    if (from >= now.length) {
                        exchange.sendResponseHeaders(416, -1);
                        return;
                    }
                    int to = (int) Math.min(Long.parseLong(range[1]) + 1, now.length);
                    if (etag != null) exchange.getResponseHeaders().add("ETag", etag);
                    String wrong = "total".equals(next) ? "bytes %1$d-%2$d/999999" : "range".equals(next) ? "bytes nonsense" : null;
                    exchange.getResponseHeaders().add("Content-Range", wrong != null ? String.format(wrong, from, to - 1) : badRanges.getAndDecrement() > 0 ? String.format(badRange, from, to - 1, now.length)
                            : "bytes " + from + "-" + (to - 1) + "/" + now.length);
                    exchange.sendResponseHeaders(206, to - from);
                    exchange.getResponseBody().write(Arrays.copyOfRange(now, (int) from, to));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fields.pmtiles");
            HostBackoff.clear(uri);
        }

        @Override public void close() {
            server.stop(0);
            HostBackoff.clear(uri);
        }
    }
}
