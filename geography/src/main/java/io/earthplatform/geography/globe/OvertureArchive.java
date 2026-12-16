package io.earthplatform.geography.globe;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.LongSupplier;

/** Shared by online Cities worlds. Discovery, refresh and recovery run only on a tile miss. */
final class OvertureArchive {
    enum Outcome { DATA, EMPTY, UNSUPPORTED, UNREACHABLE, UNUSABLE }
    record Tile(String release, Outcome outcome, byte[] data) {}
    private record Session(String release, OverturePMTiles tiles) {}

    private static final class Shared {
        static final OvertureArchive INSTANCE = new OvertureArchive(new OvertureHttp(),
                () -> System.nanoTime() / 1_000_000);
    }

    static OvertureArchive shared() { return Shared.INSTANCE; }

    private final OvertureHttp http;
    private final LongSupplier millis;
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> loading = new ConcurrentHashMap<>();

    // Guarded by this. No I/O or future waits under the lock. Only one caller can be
    // discovering a release or testing whether an outage has ended.
    private final Streak catalog = new Streak(), storage = new Streak();
    private Session current;
    private CompletableFuture<Void> opening;
    private long refreshAfter = Long.MIN_VALUE, retryAfter = Long.MIN_VALUE;
    private Outcome outage;

    OvertureArchive(OvertureHttp http, LongSupplier millis) {
        this.http = http;
        this.millis = millis;
    }

    Tile load(int x, int y) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        if (x < 0 || x >= 16384 || y < 0 || y >= 16384) throw new IOException("Outside z14 tile grid");
        long key = ((long) x << 32) | (y & 0xffffffffL);
        var own = new CompletableFuture<Tile>();
        var pending = loading.putIfAbsent(key, own);
        if (pending != null) return await(pending);
        try {
            Tile tile = read(x, y);
            own.complete(tile);
            return tile;
        } catch (Throwable error) {
            own.completeExceptionally(error);
            throw error;
        } finally {
            loading.remove(key, own);
        }
    }

    private static <T> T await(CompletableFuture<T> pending) throws IOException, InterruptedException {
        try {
            return DataWaits.get(pending);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof IOException io) throw io;
            if (cause instanceof RuntimeException e) throw e;
            if (cause instanceof Error e) throw e;
            // The owner was interrupted. Waiters still own their own interrupt status.
            throw new IOException("Overture load cancelled", cause);
        }
    }

    private Tile read(int x, int y) throws IOException, InterruptedException {
        int reads = 0;
        for (;;) {
            Session session;
            CompletableFuture<Void> pending;
            synchronized (this) {
                if (Thread.interrupted()) throw new InterruptedException();
                session = current;
                pending = opening;
                if (session == null && pending == null) {
                    if (millis.getAsLong() < retryAfter) {
                        if (outage != null) return new Tile("", outage, new byte[0]);
                        throw new IOException("Retrying Overture shortly");
                    }
                    opening = new CompletableFuture<>();
                }
            }
            if (pending != null) {
                await(pending);
                continue;
            }
            if (session != null) {
                if (++reads > 2) throw new IOException("Overture archive keeps changing");
                try {
                    Tile tile = tile(session, x, y);
                    synchronized (this) {
                        if (session != current) continue;
                        storage.success(tile);
                        return tile;
                    }
                } catch (IOException failure) {
                    synchronized (this) {
                        if (Thread.interrupted()) throw new InterruptedException();
                        if (session != current) continue;
                        current = null;
                        if (!refresh(failure)) return failed(storage, failure, true);
                        opening = new CompletableFuture<>();
                    }
                }
            }
            try {
                return discover(x, y, session != null);
            } finally {
                synchronized (this) {
                    opening.complete(null);
                    opening = null;
                }
            }
        }
    }

    // The first tile is part of the recovery check. Valid header bytes cannot prove
    // that leaf directories and tile data are still accessible.
    private Tile discover(int x, int y, boolean refreshing) throws IOException, InterruptedException {
        for (;;) {
            List<String> releases;
            try {
                releases = OvertureCatalog.releases(http.catalog());
                synchronized (this) { catalog.kind = null; }
            } catch (IOException failure) {
                return failed(catalog, failure, false);
            }
            Session session = null;
            try {
                session = open(releases);
                Tile tile = tile(session, x, y);
                synchronized (this) {
                    current = session;
                    storage.success(tile);
                    outage = null;
                    retryAfter = Long.MIN_VALUE;
                }
                return tile;
            } catch (IOException failure) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (refreshing || !refresh(failure)) return failed(storage, failure, session != null);
                refreshing = true;
            }
        }
    }

    private Session open(List<String> releases) throws IOException, InterruptedException {
        IOException last = null;
        for (String release : releases) {
            try {
                var header = http.prefix(release);
                var version = header.version();
                var tiles = OverturePMTiles.open(header.bytes(), version.total(),
                        (offset, length) -> http.read(version, offset, length));
                return new Session(release, tiles);
            } catch (OvertureHttp.Unavailable | OvertureHttp.RetryableReply temporary) {
                throw temporary;
            } catch (IOException invalid) {
                last = invalid;
            }
        }
        throw new IOException("No usable Overture buildings archive", last);
    }

    private static Tile tile(Session session, int x, int y) throws IOException, InterruptedException {
        byte[] data = session.tiles.tile(x, y);
        if (data == null) return new Tile(session.release, Outcome.UNSUPPORTED, new byte[0]);
        return new Tile(session.release, data.length == 0 ? Outcome.EMPTY : Outcome.DATA, data);
    }

    // Includes access denial (403), retirement (404/410), failed If-Match (412),
    // changed range metadata, and unreadable headers or directories.
    private synchronized boolean refresh(IOException failure) {
        long now = millis.getAsLong();
        if (failure instanceof OvertureHttp.Unavailable || failure instanceof OvertureHttp.RetryableReply
                || now < refreshAfter) return false;
        refreshAfter = now + 30_000;
        return true;
    }

    private synchronized Tile failed(Streak host, IOException failure, boolean tile) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        long now = millis.getAsLong();
        Outcome kind = failure instanceof OvertureHttp.Unavailable ? Outcome.UNREACHABLE : Outcome.UNUSABLE;
        if (host.kind != kind) {
            host.kind = kind;
            host.since = now;
            host.tile = tile;
        } else {
            host.tile |= tile;
        }
        long elapsed = now - host.since;
        outage = elapsed >= (kind == Outcome.UNREACHABLE ? 60_000 : 600_000) ? kind : null;
        retryAfter = now + (outage == null ? 5_000 : 30_000);
        if (outage == null) throw failure;
        return new Tile("", outage, new byte[0]);
    }

    /** Only actual failed probes advance this clock. A cooldown never establishes an outage. */
    private static final class Streak {
        Outcome kind;
        long since;
        boolean tile;

        void success(Tile result) {
            if (!tile || result.outcome == Outcome.DATA) kind = null;
        }
    }
}
