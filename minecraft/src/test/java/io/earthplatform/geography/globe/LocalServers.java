package io.earthplatform.geography.globe;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;

/**
 * The tests' local HTTP servers. {@link HostBackoff} keeps what it knows of a host and port for the whole process, and
 * the tests run in one: a server given the port of one that an earlier test left marked as not answering would have its
 * first request fail at once, its data counted as missing. Linux hands out ports at random, so that happened now and
 * then there. A real data host keeps its address, so this is the tests' own.
 */
public final class LocalServers {
    private LocalServers() {}

    /** A server on a free port of 127.0.0.1, not yet started, with nothing held against its address. */
    public static HttpServer create() throws IOException { return create(0); }

    static HttpServer create(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        HostBackoff.clear(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"));
        return server;
    }
}
