package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntBinaryOperator;

/** A made-up building height map on a local server, for tests in any package. */
public final class HeightMapFixture implements AutoCloseable {
    /** The raw value of a cell with nothing built. */
    public static final int NOTHING = -32767;
    /** The map's north edge, and the side of a cell in {@link #town}: some 90 m, as in DLR's. */
    public static final double NORTH = HeightFixture.NORTH, TOWN_CELL = 1 / 1200.0, TOWN_WEST = 10;

    public final AtomicInteger requests = new AtomicInteger();
    /** Most requests that were ever being answered at once. */
    public final AtomicInteger together = new AtomicInteger();
    private final AtomicInteger open = new AtomicInteger();
    /** Runs before each answer, so a test can keep one back. */
    public volatile Runnable before = () -> {};
    /** Answers every request with an error. */
    public volatile boolean down;
    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final URI uri;
    private final byte[] file;

    /** @param decimetres a cell's height by column from the west edge and row from the north */
    public HeightMapFixture(double west, double cell, int width, int height, IntBinaryOperator decimetres) throws IOException {
        HeightFixture made = new HeightFixture();
        made.west = west;
        made.cell = cell;
        made.width = width;
        made.height = height;
        made.tile = BuildingHeightMap.SIDE;
        made.lzw = false;
        made.sample = decimetres;
        file = made.build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.setExecutor(threads);
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/heights.tif");
    }

    /** One degree each way, 49 to 50 north and 10 to 11 east. */
    public static HeightMapFixture town(IntBinaryOperator decimetres) throws IOException {
        return new HeightMapFixture(TOWN_WEST, TOWN_CELL, 1200, 1200, decimetres);
    }

    public BuildingHeightMap map(Path cache, boolean network) throws IOException { return map(cache, network, 0); }

    /** @param retryNanos how long a sheet that failed, or the whole server, is left alone at first */
    public BuildingHeightMap map(Path cache, boolean network, long retryNanos) throws IOException {
        BuildingHeightSource source = new BuildingHeightSource(uri, "\"one\"", cache, network, 4, 1, Duration.ofSeconds(20));
        source.retryNanos = retryNanos;
        return new BuildingHeightMap(source, 48);
    }

    /** Lets a host that has been {@link #down} be asked again at once. */
    public void up() {
        down = false;
        HostBackoff.clear(uri);
    }

    private void serve(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        together.accumulateAndGet(open.incrementAndGet(), Math::max);
        try (exchange) {
            before.run();
            if (down) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            String range = exchange.getRequestHeaders().getFirst("Range");
            int from = Integer.parseInt(range.substring(6, range.indexOf('-')));
            int last = Math.min(Integer.parseInt(range.substring(range.indexOf('-') + 1)), file.length - 1);
            exchange.getResponseHeaders().set("ETag", "\"one\"");
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + last + "/" + file.length);
            exchange.sendResponseHeaders(206, last - from + 1);
            exchange.getResponseBody().write(Arrays.copyOfRange(file, from, last + 1));
        } finally { open.decrementAndGet(); }
    }

    @Override public void close() {
        server.stop(0);
        threads.shutdownNow();
        HostBackoff.clear(uri);
    }
}
