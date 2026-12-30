package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class LocalServersTest {
    @Test void aServerOnTheAddressOfOneThatStoppedAnsweringIsAsked() throws Exception {
        int port;
        try (var free = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) { port = free.getLocalPort(); }
        URI base = URI.create("http://127.0.0.1:" + port + "/");
        // What an earlier test leaves behind when its server is gone and something was still asking it.
        HostBackoff.failed(base, "Elevation tiles", new HttpConnectTimeoutException("an earlier server"));
        assertTrue(HostBackoff.isDown(base));

        float[] flat = new float[256 * 256];
        Arrays.fill(flat, 12);
        byte[] png = TerrariumTileSource.encode(flat);
        HttpServer server = LocalServers.create(port);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        });
        server.start();
        try (var tiles = new TerrariumTileSource(base, null, true, 4, 1, Duration.ofSeconds(10), List.of())) {
            assertEquals(12, tiles.tile(3, 1, 2)[0], 0.01);
        } finally {
            server.stop(0);
            HostBackoff.clear(base);
        }
    }
}
