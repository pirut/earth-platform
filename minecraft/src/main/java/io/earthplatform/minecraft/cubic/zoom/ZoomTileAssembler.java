package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Iterator;
import javax.annotation.Nullable;

/**
 * Bounded client-side reassembler for framed {@link CubePayloads.ZoomTile} packets. Enforces strict per-tile part
 * count, per-tile aggregate byte cap, total buffered byte cap, max concurrent partial assemblies, and staleness
 * expiration so malformed or abandoned frames can never leak client memory. Notifies an optional {@link DropListener}
 * whenever a partial is expired, evicted, or dropped due to capacity so callers can schedule rate-limited retries.
 */
public final class ZoomTileAssembler {
    public static final int MAX_PENDING = 64;
    public static final long MAX_TOTAL_BYTES = 8L * 1024 * 1024;
    public static final long TIMEOUT_NANOS = 10_000_000_000L;

    /** Callback notified whenever a partial assembly is expired, evicted, or rejected due to capacity. */
    @FunctionalInterface
    public interface DropListener {
        void onDrop(long column, long revision);
    }

    private static final class Partial {
        final long revision;
        final int partCount;
        final byte[][] parts;
        int received;
        int bytes;
        long updatedAt;

        Partial(long revision, int partCount, long now) {
            this.revision = revision;
            this.partCount = partCount;
            this.parts = new byte[partCount][];
            this.updatedAt = now;
        }
    }

    private final Long2ObjectLinkedOpenHashMap<Partial> pending = new Long2ObjectLinkedOpenHashMap<>();
    @Nullable private final DropListener onDrop;
    private long totalBufferedBytes = 0L;

    public ZoomTileAssembler() {
        this(null);
    }

    public ZoomTileAssembler(@Nullable DropListener onDrop) {
        this.onDrop = onDrop;
    }

    /**
     * Accepts one {@link CubePayloads.ZoomTile} part for a READY tile. Returns the complete reassembled body bytes
     * once all parts have arrived, or {@code null} if more parts are needed or the frame was rejected.
     */
    @Nullable
    public byte[] accept(CubePayloads.ZoomTile frame, long nowNanos) {
        if (frame.status() != CubePayloads.ZoomTile.STATUS_READY) return null;
        int partCount = frame.partCount();
        int partIndex = frame.partIndex();
        byte[] data = frame.data();
        if (partCount < 1 || partCount > CubePayloads.ZoomTile.MAX_PARTS || partIndex < 0 || partIndex >= partCount) return null;
        if (data == null || data.length > CubePayloads.ZoomTile.MAX_PART_BYTES) return null;
        long col = CubeKey.column(frame.cx(), frame.cz());
        if (partCount == 1) {
            remove(col);
            return data.length <= CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES ? data : null;
        }
        Partial partial = pending.getAndMoveToLast(col);
        // Immediately expire a stale partial for this column BEFORE reuse so evictToFit can never detach it underneath us.
        if (partial != null && nowNanos - partial.updatedAt > TIMEOUT_NANOS) {
            long expiredRev = partial.revision;
            remove(col);
            partial = null;
            notifyDrop(col, expiredRev);
        }
        if (partial != null && frame.revision() < partial.revision) return null;
        if (partial != null && (frame.revision() > partial.revision || partial.partCount != partCount)) {
            remove(col);
            partial = null;
        }
        if (partial == null) {
            evictToFit(col, data.length, nowNanos, true);
            if (pending.size() >= MAX_PENDING || totalBufferedBytes + data.length > MAX_TOTAL_BYTES) {
                notifyDrop(col, frame.revision());
                return null;
            }
            partial = new Partial(frame.revision(), partCount, nowNanos);
            pending.put(col, partial);
        }
        if (partial.parts[partIndex] != null) return null; // duplicate part
        if ((long) partial.bytes + data.length > CubePayloads.ZoomTile.MAX_TILE_WIRE_BYTES) {
            remove(col);
            notifyDrop(col, frame.revision());
            return null;
        }
        if (totalBufferedBytes + data.length > MAX_TOTAL_BYTES) {
            evictToFit(col, data.length, nowNanos, false);
            if (pending.get(col) != partial || totalBufferedBytes + data.length > MAX_TOTAL_BYTES) {
                remove(col);
                notifyDrop(col, frame.revision());
                return null;
            }
        }
        // Invariant guard: never mutate a detached partial or desynchronize totalBufferedBytes.
        if (pending.get(col) != partial) {
            notifyDrop(col, frame.revision());
            return null;
        }
        partial.parts[partIndex] = data;
        partial.received++;
        partial.bytes += data.length;
        partial.updatedAt = nowNanos;
        totalBufferedBytes += data.length;

        if (partial.received < partial.partCount) return null;

        remove(col);
        byte[] joined = new byte[partial.bytes];
        int offset = 0;
        for (byte[] part : partial.parts) {
            System.arraycopy(part, 0, joined, offset, part.length);
            offset += part.length;
        }
        return joined;
    }

    /** Drops expired partial assemblies (notifying {@link #onDrop} if wanted) and any column no longer in {@code wanted}. */
    public void prune(@Nullable LongSet wanted, long nowNanos) {
        Iterator<Long2ObjectLinkedOpenHashMap.Entry<Partial>> it = pending.long2ObjectEntrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            long col = entry.getLongKey();
            Partial p = entry.getValue();
            boolean expired = nowNanos - p.updatedAt > TIMEOUT_NANOS;
            boolean unwanted = wanted != null && !wanted.contains(col);
            if (expired || unwanted) {
                totalBufferedBytes = Math.max(0L, totalBufferedBytes - p.bytes);
                it.remove();
                if (expired && !unwanted) notifyDrop(col, p.revision);
            }
        }
    }

    public void remove(long col) {
        Partial removed = pending.remove(col);
        if (removed != null) totalBufferedBytes = Math.max(0L, totalBufferedBytes - removed.bytes);
    }

    public void clear() {
        pending.clear();
        totalBufferedBytes = 0L;
    }

    public int pendingCount() { return pending.size(); }
    public long bufferedBytes() { return totalBufferedBytes; }

    private void notifyDrop(long col, long revision) {
        if (onDrop != null) onDrop.onDrop(col, revision);
    }

    /** Evicts expired and oldest partial assemblies other than {@code protectedCol} until the incoming part fits. */
    private void evictToFit(long protectedCol, int incomingBytes, long nowNanos, boolean needSlot) {
        // 1. Prune expired partials (never touching protectedCol).
        Iterator<Long2ObjectLinkedOpenHashMap.Entry<Partial>> expireIt = pending.long2ObjectEntrySet().iterator();
        while (expireIt.hasNext()) {
            var entry = expireIt.next();
            long col = entry.getLongKey();
            if (col == protectedCol) continue;
            Partial p = entry.getValue();
            if (nowNanos - p.updatedAt > TIMEOUT_NANOS) {
                totalBufferedBytes = Math.max(0L, totalBufferedBytes - p.bytes);
                expireIt.remove();
                notifyDrop(col, p.revision);
            }
        }
        // 2. Evict oldest partials in LRU order (never evicting protectedCol) until slot and byte budgets fit.
        Iterator<Long2ObjectLinkedOpenHashMap.Entry<Partial>> lruIt = pending.long2ObjectEntrySet().iterator();
        while (lruIt.hasNext() && ((needSlot && pending.size() >= MAX_PENDING) || totalBufferedBytes + incomingBytes > MAX_TOTAL_BYTES)) {
            var entry = lruIt.next();
            long col = entry.getLongKey();
            if (col == protectedCol) continue;
            Partial p = entry.getValue();
            totalBufferedBytes = Math.max(0L, totalBufferedBytes - p.bytes);
            lruIt.remove();
            notifyDrop(col, p.revision);
        }
    }
}
