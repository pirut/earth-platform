package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A server of one climate for the whole world, whose heights are 1000 m everywhere. */
public final class ClimateServer implements AutoCloseable {
    final AtomicInteger asked = new AtomicInteger();
    /** The answer to every request; 206 gives the file. */
    public volatile int status = 206;
    private final HttpServer server;

    /** @param celsius the year's mean, at 1000 m */
    public ClimateServer(double celsius) throws Exception {
        Map<String, byte[]> served = new HashMap<>();
        int kelvin = (int) Math.round((celsius + 273.15) * 10);
        for (var layer : ClimateSource.Layer.values()) served.put("/" + layer.file, GlobeTest.syntheticClimate(switch (layer) {
            case KOPPEN -> ClimateSource.CFB;
            case RAIN -> 9000;
            default -> kelvin;
        }, Map.of()));
        server = LocalServers.create();
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            if (status != 206) {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
                return;
            }
            String[] span = exchange.getRequestHeaders().getFirst("Range").substring("bytes=".length()).split("-");
            byte[] file = served.get(exchange.getRequestURI().getPath());
            long from = Long.parseLong(span[0]), to = Math.min(file == null ? Long.MAX_VALUE : file.length - 1, Long.parseLong(span[1]));
            byte[] body;
            if (file != null) body = Arrays.copyOfRange(file, (int) from, (int) to + 1);
            else {
                // The heights, as geopotential.
                ByteBuffer floats = ByteBuffer.allocate((int) (to - from + 1)).order(ByteOrder.LITTLE_ENDIAN);
                while (floats.hasRemaining()) floats.putFloat(9806.65f);
                body = floats.array();
            }
            exchange.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + (file == null ? "*" : file.length));
            exchange.sendResponseHeaders(206, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    public ClimateSource source(Path cache) throws Exception {
        return new ClimateSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), cache, true, 256, 2, Duration.ofSeconds(5));
    }

    @Override public void close() { server.stop(0); }
}
