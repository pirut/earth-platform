package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.zoom.ZoomTileData;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;

/**
 * The zoom patch's own store of tiles, apart from the near cubes (nothing that walks those, a Level getter, animateTick,
 * the minimap or cave search, sees it): which tiles the aim wants, which are being made, which are drawn, and the memory
 * they hold. No GL here; {@code M} is one cube's meshes, freed through {@link Freer}.
 *
 * <p>A tile is drawn ({@linkplain #active active}) only once every cube of its range has its mesh, and its halo came
 * with its cubes, so it is never half there. A tile the aim leaves is no longer drawn but is kept, so zooming out and
 * back draws it at once; unwanted tiles go, longest unwanted first, only when a new one needs their memory. A tile
 * being made counts as in flight until its last mesh is in and is never asked for twice; each ask has its own revision,
 * so a result for an ask since replaced or dropped is thrown away. Wanted tiles are bounded to {@code maxWanted}
 * (default {@link ZoomMask#MAX}, or {@link CubePayloads.ZoomPlan#MAX_COLUMNS} with the 2D mask texture), so the drawn
 * set and the shader mask always cover the exact same tiles.
 */
final class ZoomTileStore<M> {
    interface Freer<M> { void free(M mesh); }

    /** One making of a tile: its revision, range and meshes so far. */
    static final class Build<M> {
        final long revision;
        long serverRevision;
        boolean sourced;
        int minY, maxY;
        List<M> meshes = List.of();
        int left;
        long bytes, reserved;
        boolean water;
        /** The tick its last mesh came in. */
        long doneAt;

        Build(long revision, long reserved) { this.revision = revision; this.reserved = reserved; }

        int height() { return maxY - minY + 1; }
    }

    /** A tile: a cube column. */
    static final class Tile<M> {
        final long column;
        final int cx, cz;
        /** Drawn while wanted; null until a first making is done. */
        @Nullable Build<M> live;
        /** Being made; null when nothing is. */
        @Nullable Build<M> building;
        boolean wanted;
        long lastWanted;
        /** When a tile with no blocks (too tall, data pending, failed) may be asked for again. */
        long retryAt;
        @Nullable ZoomTileData.Status outcome;
        /** Server revision at which this tile was retired (e.g. TALL / INVALIDATED), to suppress duplicate notices. */
        long retiredServerRevision;
        /** Drawn, but to be made again (its blocks may have changed): made while the old making draws on. */
        boolean stale;

        Tile(long column) { this.column = column; cx = CubeKey.columnX(column); cz = CubeKey.columnZ(column); }
    }

    /** An ask to make: the tile and the revision its result must carry. */
    record Ask(long column, long revision) {}

    /** Ticks a tile too tall waits before it is asked for again, and one whose data is pending or that failed. */
    static final long TALL_RETRY = 20 * 60, PENDING_RETRY = 40, FAILED_RETRY = 20 * 10;

    private final Long2ObjectOpenHashMap<Tile<M>> tiles = new Long2ObjectOpenHashMap<>();
    private final List<Tile<M>> wantedOrder = new ArrayList<>();
    private final ZoomMemory memory;
    private final Freer<M> freer;
    private final int inFlightCap, maxWanted;
    private final long sectionBytes, meshBytes, cap;
    private long revisions;
    private int inFlight;

    /**
     * {@code cap} cubes a tile is at most; each of its cubes reserves {@code sectionBytes} for each of the nine decoded
     * cubes it is meshed from and {@code meshBytes} for its mesh until that is in.
     */
    ZoomTileStore(ZoomMemory memory, Freer<M> freer, int inFlightCap, int cap, long sectionBytes, long meshBytes) {
        this(memory, freer, inFlightCap, cap, sectionBytes, meshBytes, ZoomMask.MAX);
    }

    ZoomTileStore(ZoomMemory memory, Freer<M> freer, int inFlightCap, int cap, long sectionBytes, long meshBytes, int maxWanted) {
        this.memory = memory;
        this.freer = freer;
        this.inFlightCap = inFlightCap;
        this.cap = cap;
        this.sectionBytes = sectionBytes;
        this.meshBytes = meshBytes;
        this.maxWanted = maxWanted;
    }

    /** What a tile of {@code cubes} cubes reserves while it is made. */
    long estimate(long cubes) { return cubes * (9 * sectionBytes + meshBytes); }

    /**
     * Sets the tiles wanted now, nearest first (capped at {@link #maxWanted}), and returns those to ask for: wanted
     * ones neither drawn, nor being made, nor waiting to be asked again, while fewer than the cap are in flight and the
     * memory has room (made, if need be, by letting unwanted tiles go).
     */
    List<Ask> want(LongList wanted, long now) {
        for (Tile<M> tile : wantedOrder) tile.wanted = false;
        wantedOrder.clear();
        for (int i = 0; i < wanted.size() && wantedOrder.size() < maxWanted; i++) {
            long column = wanted.getLong(i);
            Tile<M> tile = tiles.computeIfAbsent(column, Tile::new);
            if (tile.wanted) continue;
            tile.wanted = true;
            tile.lastWanted = now;
            wantedOrder.add(tile);
        }
        // Unwanted tiles that hold nothing are forgotten once they may be asked for again.
        tiles.values().removeIf(tile -> !tile.wanted && tile.live == null && tile.building == null && now >= tile.retryAt);
        List<Ask> asks = new ArrayList<>();
        long estimate = estimate(cap);
        for (Tile<M> tile : wantedOrder) {
            if (inFlight >= inFlightCap) break;
            if (tile.live != null && !tile.stale || tile.building != null || now < tile.retryAt) continue;
            if (!memory.fits(estimate)) evictUnwanted(estimate);
            if (!memory.reserve(estimate)) break;
            tile.building = new Build<>(++revisions, estimate);
            inFlight++;
            asks.add(new Ask(tile.column, tile.building.revision));
        }
        return asks;
    }

    /**
     * A tile's source answered. True when it brought blocks for the ask still standing, to be meshed: the reservation is
     * cut to the range that came. False for a result no longer wanted (to be dropped) or with no blocks.
     */
    boolean sourced(long column, long revision, ZoomTileData.Status status, int minY, int maxY, boolean water, long now) {
        Tile<M> tile = tiles.get(column);
        Build<M> build = tile == null ? null : tile.building;
        if (build == null || build.revision != revision || build.sourced) return false;
        if (status != ZoomTileData.Status.READY || maxY < minY) {
            cancel(tile);
            tile.outcome = status;
            tile.retryAt = now + switch (status) {
                case TALL -> TALL_RETRY;
                case PENDING -> PENDING_RETRY;
                default -> FAILED_RETRY;
            };
            return false;
        }
        build.sourced = true;
        build.minY = minY;
        build.maxY = maxY;
        build.water = water;
        build.left = build.height();
        build.meshes = new ArrayList<>(Collections.nCopies(build.height(), null));
        long fits = estimate(build.height());
        if (fits < build.reserved) {
            memory.release(build.reserved - fits);
            build.reserved = fits;
        }
        tile.outcome = status;
        return true;
    }

    /**
     * Cancels a build still standing that failed to mesh, failed to upload, or would pass the memory budget: frees any
     * partial meshes, releases its reservation, keeps any earlier live version untouched, and backs off before retrying.
     */
    void fail(long column, long revision, long now) {
        Tile<M> tile = tiles.get(column);
        Build<M> build = tile == null ? null : tile.building;
        if (build == null || build.revision != revision) return;
        cancel(tile);
        tile.outcome = ZoomTileData.Status.FAILED;
        tile.retryAt = now + FAILED_RETRY;
    }

    /**
     * Checks before GPU upload that {@code (column, revision, cubeY)} still stands and that its real {@code bytes} fit
     * in the memory budget (evicting unwanted tiles if needed). If the bytes would pass the budget, cancels the build
     * so the tile stays LOD (or keeps its earlier making) and returns false.
     */
    boolean admit(long column, long revision, int cubeY, long bytes, long now) {
        return admit(column, revision, cubeY, bytes, 0L, now);
    }

    /**
     * Checks before GPU upload that {@code (column, revision, cubeY)} still stands and that moving its {@code queuedBytes}
     * of CPU native buffers plus its cube reservation to {@code bytes} of GPU memory fits in the budget (evicting
     * unwanted tiles if needed). If it would pass the budget, cancels the build and returns false.
     */
    boolean admit(long column, long revision, int cubeY, long bytes, long queuedBytes, long now) {
        Tile<M> tile = tiles.get(column);
        if (!accepts(tile, revision, cubeY)) return false;
        long delta = bytes - cubeReserve(tile.building) - queuedBytes;
        if (!makeRoom(delta)) {
            fail(column, revision, now);
            return false;
        }
        return true;
    }

    /**
     * One cube's mesh is in. True when it was the tile's last, which then draws (its earlier making, if any, freed).
     * A mesh for an ask no longer standing, or that would pass the memory budget, is freed here, and false returned.
     */
    boolean meshed(long column, long revision, int cubeY, M mesh, long bytes, long now) {
        return meshed(column, revision, cubeY, mesh, bytes, 0L, now);
    }

    boolean meshed(long column, long revision, int cubeY, M mesh, long bytes, long queuedBytes, long now) {
        return meshedOutcome(column, revision, cubeY, mesh, bytes, queuedBytes, now) == MeshOutcome.COMPLETE;
    }

    /** What became of one cube's mesh handed to {@link #meshedOutcome}. */
    enum MeshOutcome {
        /** Kept; the tile's build still waits on other cubes. */
        PARTIAL,
        /** Kept, and it was the last: the tile draws. */
        COMPLETE,
        /** Freed: its ask no longer stands (superseded, cancelled, or a duplicate). Nothing to retry. */
        STALE,
        /** Freed, and the build cancelled: its GPU bytes could not be committed within the budget. Worth a retry. */
        FAILED
    }

    /**
     * One cube's mesh is in. Distinguishes a build still waiting on cubes from one that failed to commit its GPU memory
     * (the build is cancelled, earlier live version kept, and the caller should schedule a retry if still wanted).
     */
    MeshOutcome meshedOutcome(long column, long revision, int cubeY, M mesh, long bytes, long queuedBytes, long now) {
        Tile<M> tile = tiles.get(column);
        if (!accepts(tile, revision, cubeY)) {
            if (queuedBytes > 0) memory.releaseQueued(queuedBytes);
            freer.free(mesh);
            return MeshOutcome.STALE;
        }
        Build<M> build = tile.building;
        long reserve = cubeReserve(build);
        if (!memory.commit(reserve, queuedBytes, bytes)) {
            long delta = bytes - reserve - queuedBytes;
            evictUnwanted(delta);
            if (!memory.commit(reserve, queuedBytes, bytes)) {
                if (queuedBytes > 0) memory.releaseQueued(queuedBytes);
                freer.free(mesh);
                fail(column, revision, now);
                return MeshOutcome.FAILED;
            }
        }
        build.reserved -= reserve;
        build.meshes.set(cubeY - build.minY, mesh);
        build.bytes += bytes;
        if (--build.left > 0) return MeshOutcome.PARTIAL;
        if (build.reserved > 0) {
            memory.release(build.reserved);
            build.reserved = 0;
        }
        if (tile.live != null) free(tile.live);
        build.doneAt = now;
        tile.live = build;
        tile.building = null;
        tile.stale = false;
        inFlight--;
        return MeshOutcome.COMPLETE;
    }

    /** The server revision a tile already holds: drawn, being made, or retired as TALL; -1 when none. */
    long heldServerRevision(long column) {
        Tile<M> tile = tiles.get(column);
        if (tile == null) return -1L;
        long held = tile.retiredServerRevision > 0 ? tile.retiredServerRevision : -1L;
        if (tile.live != null) held = Math.max(held, tile.live.serverRevision);
        if (tile.building != null) held = Math.max(held, tile.building.serverRevision);
        return held;
    }

    /** The server revision of a tile's build in flight, or -1. */
    long buildingServerRevision(long column, long revision) {
        Tile<M> tile = tiles.get(column);
        return tile != null && tile.building != null && tile.building.revision == revision ? tile.building.serverRevision : -1L;
    }

    private boolean accepts(@Nullable Tile<M> tile, long revision, int cubeY) {
        Build<M> build = tile == null ? null : tile.building;
        return build != null && build.revision == revision && build.sourced
                && cubeY >= build.minY && cubeY <= build.maxY
                && build.meshes.get(cubeY - build.minY) == null;
    }

    /** Portion of {@code build.reserved} traded in when one cube's real mesh bytes arrive (all of it on the last cube). */
    private long cubeReserve(Build<M> build) {
        return build.left <= 1 ? build.reserved : Math.min(build.reserved, meshBytes);
    }

    /** Whether every wanted tile not skipped as too tall is drawn (and at least one draws). */
    boolean wholeReady() {
        if (wantedOrder.isEmpty()) return false;
        int active = 0, tall = 0;
        for (Tile<M> tile : wantedOrder) {
            if (tile.live != null) active++;
            else if (tile.outcome == ZoomTileData.Status.TALL) tall++;
        }
        int target = wantedOrder.size() - tall;
        return target > 0 && active == target;
    }

    /** Has a drawn tile made again, as its blocks may have changed; it draws as it was until the new making is in. */
    void refresh(long column) {
        Tile<M> tile = tiles.get(column);
        if (tile != null && tile.live != null) tile.stale = true;
    }

    /** Has every drawn tile wanted now whose making is older than {@code ticks} made again. */
    void refreshOlder(long now, long ticks) {
        for (Tile<M> tile : wantedOrder) if (tile.live != null && now - tile.live.doneAt >= ticks) tile.stale = true;
    }

    /** Whether a tile's ask {@code revision} still stands, so its work is worth doing. */
    boolean stands(long column, long revision) {
        Tile<M> tile = tiles.get(column);
        return tile != null && tile.building != null && tile.building.revision == revision;
    }

    /**
     * Server-driven wanted list update: marks which columns are wanted now (capped at {@link #maxWanted}) and drops
     * unwanted empty entries, without creating client-side asks (the server pushes {@code ZoomTile} payloads).
     */
    void wantServerDriven(LongList wanted, long now) {
        for (Tile<M> tile : wantedOrder) tile.wanted = false;
        wantedOrder.clear();
        for (int i = 0; i < wanted.size() && wantedOrder.size() < maxWanted; i++) {
            long column = wanted.getLong(i);
            Tile<M> tile = tiles.computeIfAbsent(column, Tile::new);
            if (tile.wanted) continue;
            tile.wanted = true;
            tile.lastWanted = now;
            wantedOrder.add(tile);
        }
        tiles.values().removeIf(tile -> !tile.wanted && tile.live == null && tile.building == null && now >= tile.retryAt);
    }

    /**
     * Accepts a server-pushed tile at {@code serverRevision}. Returns the local build revision (> 0) if the tile
     * should be meshed and uploaded, or 0 when ignored (not wanted, already live/building at {@code >= serverRevision},
     * non-ready status, or out of memory). An older live version keeps drawing flicker-free until the new build completes.
     */
    long acceptServerTile(long column, long serverRevision, ZoomTileData.Status status, int minY, int maxY, boolean water, long now) {
        Tile<M> tile = tiles.get(column);
        if (tile == null || !tile.wanted) return 0L;
        if (status != ZoomTileData.Status.READY || maxY < minY) {
            cancel(tile);
            // Retire any live mesh and mask immediately when the tile becomes TALL or FAILED so far LOD resumes.
            if (tile.live != null && (status == ZoomTileData.Status.TALL || status == ZoomTileData.Status.FAILED)) {
                free(tile.live);
                tile.live = null;
            }
            tile.outcome = status;
            // Only terminal TALL retires the revision. A transient FAILED must not: the server retries and sends READY
            // at the same revision, which would otherwise be refused forever (and loop ZoomRetry).
            if (status == ZoomTileData.Status.TALL) tile.retiredServerRevision = Math.max(tile.retiredServerRevision, serverRevision);
            tile.retryAt = now + (status == ZoomTileData.Status.TALL ? TALL_RETRY : FAILED_RETRY);
            return 0L;
        }
        long heightLong = (long) maxY - (long) minY + 1L;
        if (heightLong < 1L || heightLong > CubePayloads.ZoomTile.MAX_HEIGHT) return 0L;
        if (tile.retiredServerRevision >= serverRevision) return 0L;
        if (tile.live != null && tile.live.serverRevision >= serverRevision && tile.building == null) return 0L;
        if (tile.building != null && tile.building.serverRevision >= serverRevision) return 0L;
        // The in-flight build cap holds for server-pushed tiles too (a replaced build frees its own slot first).
        if (tile.building == null && inFlight >= inFlightCap) return 0L;
        if (tile.building != null) cancel(tile);
        int height = (int) heightLong;
        long reserve = estimate(height);
        if (!memory.fits(reserve)) evictUnwanted(reserve);
        if (!memory.reserve(reserve)) return 0L;
        Build<M> build = new Build<>(++revisions, reserve);
        build.serverRevision = serverRevision;
        build.sourced = true;
        build.minY = minY;
        build.maxY = maxY;
        build.water = water;
        build.left = height;
        build.meshes = new ArrayList<>(Collections.nCopies(height, null));
        tile.building = build;
        tile.outcome = ZoomTileData.Status.READY;
        inFlight++;
        return build.revision;
    }

    /** A fresh pushed tile can stay in the bounded decode queue until an upload frees a build slot. */
    boolean waitingForBuildSlot(long column, long revision) {
        if (inFlight < inFlightCap) return false;
        Tile<M> tile = tiles.get(column);
        return tile != null && tile.wanted && tile.building == null && heldServerRevision(column) < revision;
    }

    /** The tiles drawn now: wanted and wholly made, nearest first (at most {@link #maxWanted}). */
    List<Tile<M>> active() {
        List<Tile<M>> out = new ArrayList<>();
        for (Tile<M> tile : wantedOrder) if (tile.live != null) out.add(tile);
        return out;
    }

    /** The tiles wanted now, nearest first. */
    List<Tile<M>> wanted() { return wantedOrder; }

    int inFlight() { return inFlight; }

    int size() { return tiles.size(); }

    @Nullable Tile<M> tile(long column) { return tiles.get(column); }

    /** Retires a tile's live mesh and cancels any in-flight build (e.g. server sent STATUS_INVALIDATED). */
    void retireServerTile(long column, long serverRevision, long now) {
        Tile<M> tile = tiles.get(column);
        if (tile == null) return;
        cancel(tile);
        if (tile.live != null) {
            free(tile.live);
            tile.live = null;
        }
        // Invalidated at serverRevision: that revision's data is gone, but a READY at the same revision (re-made) or
        // later is still taken, so only revisions below it are retired.
        tile.retiredServerRevision = Math.max(tile.retiredServerRevision, serverRevision - 1);
        tile.outcome = null;
        tile.retryAt = now;
    }

    boolean makeRoom(long bytes) {
        if (memory.fits(bytes)) return true;
        evictUnwanted(bytes);
        return memory.fits(bytes);
    }

    /** Lets unwanted tiles go, longest unwanted first, until {@code bytes} more fit or none is left. */
    void evictUnwanted(long bytes) {
        List<Tile<M>> unwanted = new ArrayList<>();
        for (Tile<M> tile : tiles.values()) if (!tile.wanted) unwanted.add(tile);
        unwanted.sort((a, b) -> Long.compare(a.lastWanted, b.lastWanted));
        for (Tile<M> tile : unwanted) {
            if (memory.fits(bytes)) return;
            drop(tile);
        }
    }

    /** Lets every tile go. */
    void clear() {
        for (Tile<M> tile : new ArrayList<>(tiles.values())) drop(tile);
        wantedOrder.clear();
    }

    private void drop(Tile<M> tile) {
        cancel(tile);
        if (tile.live != null) free(tile.live);
        tile.live = null;
        tiles.remove(tile.column);
    }

    private void cancel(Tile<M> tile) {
        Build<M> build = tile.building;
        if (build == null) return;
        memory.release(build.reserved);
        free(build);
        tile.building = null;
        inFlight--;
    }

    private void free(Build<M> build) {
        for (M mesh : build.meshes) if (mesh != null) freer.free(mesh);
        memory.free(build.bytes);
        build.bytes = 0;
        build.meshes = List.of();
    }
}
