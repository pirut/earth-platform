package io.earthplatform.minecraft.cubic.far;

import io.earthplatform.geography.globe.DiskCache;
import io.earthplatform.geography.globe.NamedThreads;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import javax.annotation.Nullable;

/**
 * Far columns as they were made, kept on disk with the world, so a place seen before shows again
 * from a read rather than from the generator: without it every column of the far view (about
 * 17,000 at the default detail) was made again each time the world opened, some 40 s of every
 * core even with all the map data at hand.
 *
 * <p>Only a cache: anything in it can be made again, so a file that can't be read is dropped, never
 * repaired, and the whole store is emptied when the mod's build or the generator changes (the
 * {@code stamp}), since either may change what a column looks like. Columns over ground players
 * changed are taken out as their cubes are saved (see {@link #remove}).
 *
 * <p>Each level's columns lie in files of {@link #REGION} by {@link #REGION} columns, written as a
 * log: a column made is appended, one taken out is appended as an empty record, and the last
 * record of a key counts. A record cut short by a crash fails its length or checksum and ends the
 * file there. A file whose dead records outweigh its live ones is written out afresh. Every write
 * is compressed outside region locks and batched onto one writer thread, while concurrent reads
 * share per-region read locks and cold misses short-circuit lock-free via {@link #existingRegions}.
 */
public final class FarStore implements AutoCloseable {
    /** Columns along a side of one file: a level's square around a player lies in four to nine files. */
    static final int REGION = 32;
    private static final int MAGIC = 0x46415231, HEADER = 20, FORMAT = 1;
    /** Longest a file stays open after it was last used. */
    private static final long IDLE_NANOS = 120_000_000_000L;
    /** Dead bytes a file may hold before it is written out afresh, once they also outweigh the live ones. */
    private static final long COMPACT_BYTES = 1 << 20;
    /** Maximum queued ops drained into one batched region commit on the writer thread. */
    private static final int WRITE_BATCH_OPS = 64;
    /** Maximum prepared bytes combined into one batched commit before flushing to disk. */
    private static final int WRITE_BATCH_BYTES = 512 << 10;
    /** Maximum coalesced pending puts kept in memory; oldest puts are dropped first under sustained 20-worker bursts. */
    static final int MAX_PENDING_PUTS = 4096;
    /** Maximum per-key epoch entries kept before advancing the monotonic epoch floor and clearing the map. */
    static final int MAX_EPOCHS = 65_536;

    private static final ThreadLocal<Deflater> DEFLATER = ThreadLocal.withInitial(() -> new Deflater(Deflater.BEST_SPEED));
    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);
    private static final ThreadLocal<byte[]> ZIP_SCRATCH = ThreadLocal.withInitial(() -> new byte[8192]);
    private static final ThreadLocal<CRC32> CRC = ThreadLocal.withInitial(CRC32::new);

    private final Path directory;
    private final long limit;
    private final String stamp;
    private final Consumer<String> log;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(NamedThreads.daemon("Earth far store", Thread.NORM_PRIORITY - 2));
    private final Map<Long, Region> regions = new ConcurrentHashMap<>();
    /** Lock-free set of region keys whose {@code .far} file currently exists on disk (zero-syscall cold misses). */
    private final Set<Long> existingRegions = ConcurrentHashMap.newKeySet();
    /** Guard for coalesced/bounded pending puts and never-dropped pending removes. */
    private final Object writeLock = new Object();
    private final LinkedHashMap<Long, PendingOp> pendingPuts = new LinkedHashMap<>();
    private final ArrayDeque<PendingOp> pendingRemoves = new ArrayDeque<>();
    private final AtomicBoolean drainScheduled = new AtomicBoolean();
    private final Epochs epochs = new Epochs();
    /** Keys taken out whose empty record is not written yet, which read as absent meanwhile. */
    private final Map<Long, Integer> removing = new ConcurrentHashMap<>();
    private final AtomicLong hits = new AtomicLong(), misses = new AtomicLong(), puts = new AtomicLong();
    /** False until the stamp has been checked, and after a failure to write: nothing is read or kept then. */
    private volatile boolean ready;
    private volatile boolean closed;
    private long lastSweep = System.nanoTime();
    /** Writer-thread running total of bytes on disk and bytes appended since the last live trim. */
    private long storedBytes, writtenSinceTrim;

    private record PendingOp(long key, long epoch, boolean remove, boolean preFramed, @Nullable byte[] bytes, @Nullable Supplier<byte[]> supplier) {}

    /**
     * When the ground under each key last changed this session, by a count of all such changes. Whoever makes a column
     * reads its key's epoch before reading the ground, and the column is kept only while that is still the key's epoch.
     * Bounded, with a monotonic floor, so long sessions cannot leak entries.
     */
    static final class Epochs {
        private final Long2LongOpenHashMap changed = new Long2LongOpenHashMap();
        /** The epoch of every key not in {@link #changed}; higher than any given out before it was last raised. */
        private long floor;
        /** The changes so far, set once the last of them shows in {@link #of}. */
        private volatile long highest;

        Epochs() { changed.defaultReturnValue(-1); }

        /** Every change up to this count shows in what {@link #of} says from now on, and none after it is counted yet. */
        long now() { return highest; }

        synchronized long of(long key) { return Math.max(floor, changed.get(key)); }

        synchronized void bump(long key) {
            if (changed.size() >= MAX_EPOCHS && !changed.containsKey(key)) {
                // That counts as a change of every key, this one too.
                reset();
                return;
            }
            long next = highest + 1;
            changed.put(key, next);
            highest = next;
        }

        /** Every key's ground may have changed. */
        synchronized void reset() {
            long next = highest + 1;
            floor = next;
            highest = next;
            changed.clear();
            changed.trim();
        }

        synchronized int tracked() { return changed.size(); }
    }

    private record PreparedWrite(long key, boolean remove, @Nullable byte[] recordBytes, int packedLength) {}

    /**
     * @param stamp what the columns depend on beyond the ground: the mod's build and the generator; a store with
     *              another stamp is emptied
     * @param limit most bytes kept, the files used longest ago going first when the world opens; 0 for no limit
     */
    public FarStore(Path directory, String stamp, long limit, Consumer<String> log) {
        this.directory = directory;
        this.limit = limit;
        this.stamp = stamp;
        this.log = log;
        writer.execute(this::open);
    }

    /**
     * Any thread. Empties the store, for when what it holds may no longer match the world and nobody can say where,
     * as after a damaged save file was set aside and its ground made again without what was built on it.
     */
    public void empty() {
        if (closed) return;
        ready = false;
        // Columns still being made were made from the ground as it was before: they must not come in afterwards.
        epochs.reset();
        writer.execute(() -> {
            List<PendingOp> droppedRemoves;
            synchronized (writeLock) {
                pendingPuts.clear();
                droppedRemoves = new ArrayList<>(pendingRemoves);
                pendingRemoves.clear();
            }
            for (PendingOp op : droppedRemoves) {
                removing.computeIfPresent(op.key, (k, count) -> count <= 1 ? null : count - 1);
            }
            for (Region region : regions.values()) region.close();
            regions.clear();
            existingRegions.clear();
            try { Files.deleteIfExists(directory.resolve("stamp")); }
            catch (IOException failure) { log.accept("Far terrain is not kept on disk this session: " + failure); return; }
            open();
        });
    }

    private void open() {
        try {
            Path file = directory.resolve("stamp");
            String wanted = FORMAT + "|" + stamp, found = null;
            try { found = Files.readString(file, StandardCharsets.UTF_8); }
            catch (NoSuchFileException absent) { /* a new store */ }
            if (!wanted.equals(found)) {
                if (found != null && !closed) log.accept("Far terrain kept on disk was made by another build or another set of blocks and biomes ("
                        + changed(found, wanted) + "); it is made again as it is seen");
                clear();
                existingRegions.clear();
                storedBytes = 0;
                writtenSinceTrim = 0;
                Files.createDirectories(directory);
                Files.writeString(file, wanted, StandardCharsets.UTF_8);
            } else {
                existingRegions.clear();
                scanExistingAndTrim(null, true);
            }
            ready = true;
        } catch (IOException | RuntimeException failure) {
            log.accept("Far terrain is not kept on disk this session: " + failure);
        }
    }

    @Nullable private Long parseRegionKey(Path file) {
        Path rel;
        try { rel = directory.relativize(file); }
        catch (IllegalArgumentException ignored) { return null; }
        if (rel.getNameCount() != 2) return null;
        String fileName = rel.getName(1).toString();
        if (!fileName.endsWith(".far")) return null;
        String stem = fileName.substring(0, fileName.length() - 4);
        int dot = stem.indexOf('.');
        if (dot <= 0 || dot >= stem.length() - 1) return null;
        try {
            int level = Integer.parseInt(rel.getName(0).toString());
            int rx = Integer.parseInt(stem.substring(0, dot));
            int rz = Integer.parseInt(stem.substring(dot + 1));
            return Far.key(level, rx, rz);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * Which parts of a stamp differ, for the log: the stamp is {@code format|version|commit|generator|registry print}, and
     * the registry print is {@code blocks=...,biomes=...}. Nothing in it is private: a build, a generator and hashes.
     */
    static String changed(String found, String wanted) {
        String[] names = {"format", "version", "commit", "generator", "blocks", "biomes"};
        List<String> before = parts(found), now = parts(wanted);
        List<String> differences = new ArrayList<>();
        for (int i = 0; i < Math.max(before.size(), now.size()); i++) {
            String was = i < before.size() ? before.get(i) : "none", is = i < now.size() ? now.get(i) : "none";
            if (!was.equals(is)) differences.add((i < names.length ? names[i] : "part " + i) + " " + was + " -> " + is);
        }
        return differences.isEmpty() ? "no part differs" : String.join(", ", differences);
    }

    private static List<String> parts(String stamp) {
        List<String> parts = new ArrayList<>();
        for (String part : stamp.split("\\|")) {
            if (part.startsWith("blocks=")) {
                for (String half : part.split(",")) parts.add(half.substring(half.indexOf('=') + 1));
            } else {
                parts.add(part);
            }
        }
        return parts;
    }

    private void clear() throws IOException {
        if (!Files.isDirectory(directory)) return;
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path folder, IOException failure) throws IOException {
                if (!folder.equals(directory)) Files.delete(folder);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Walks the store directory to populate {@link #existingRegions} (when {@code populateIndex} is true) and,
     * if {@link #limit} is positive and exceeded, deletes the files used longest ago until the store fits in
     * nine tenths of its limit. {@code keep}, if non-null, is the region just written and is skipped. An open file
     * counts by its region's own size: Windows lists a file at the size it had when it was last closed, so a session's
     * new files were all listed as empty and the store grew past its limit until the world was opened again.
     */
    private void scanExistingAndTrim(@Nullable Path keep, boolean populateIndex) throws IOException {
        if (!Files.isDirectory(directory)) return;
        if (limit <= 0 && !populateIndex) return;
        record Kept(Path file, @Nullable Long regionKey, long size, long used, long nano) {}
        Map<Path, Map.Entry<Long, Region>> live = new HashMap<>();
        if (limit > 0) {
            for (Map.Entry<Long, Region> entry : regions.entrySet()) live.put(entry.getValue().file, entry);
        }
        List<Kept> files = limit > 0 ? new ArrayList<>() : null;
        long[] total = new long[1];
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (file.getFileName().toString().endsWith(".far")) {
                    Long rk = parseRegionKey(file);
                    if (populateIndex && rk != null) existingRegions.add(rk);
                    if (files != null) {
                        Map.Entry<Long, Region> entry = live.get(file);
                        long used = entry != null ? entry.getValue().usedMillis : attributes.lastModifiedTime().toMillis();
                        long nano = entry != null ? entry.getValue().used : Long.MIN_VALUE;
                        long size = entry != null ? entry.getValue().sizeOnDisk(attributes.size()) : attributes.size();
                        files.add(new Kept(file, rk, size, used, nano));
                        total[0] += size;
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (files == null) return;
        storedBytes = total[0];
        writtenSinceTrim = 0;
        if (total[0] <= limit) return;
        files.sort(Comparator.comparingLong(Kept::used).thenComparingLong(Kept::nano));
        long before = total[0], target = limit / 10 * 9;
        int removed = 0;
        for (Kept kept : files) {
            if (total[0] <= target) break;
            if (kept.file.equals(keep)) continue;
            // Another program (a backup, a virus scanner) can hold a file: it still counts, and a later trim tries again.
            Region region = kept.regionKey == null ? null : regionByKey(kept.regionKey);
            if (region != null && region.file.equals(kept.file)) {
                // Through its region even if it was closed when listed: a reader may have opened it since.
                existingRegions.remove(kept.regionKey);
                if (!region.delete()) {
                    existingRegions.add(kept.regionKey);
                    continue;
                }
                regions.remove(kept.regionKey, region);
            } else {
                try { Files.deleteIfExists(kept.file); }
                catch (IOException held) { continue; }
            }
            total[0] -= kept.size;
            removed++;
        }
        storedBytes = total[0];
        if (removed > 0) log.accept("Far terrain kept on disk trimmed from " + (before >> 20) + " MB to " + (total[0] >> 20) + " MB");
    }

    private static long regionKey(long key) {
        return Far.key(Far.level(key), Math.floorDiv(Far.x(key), REGION), Math.floorDiv(Far.z(key), REGION));
    }

    private Region regionByKey(long rk) {
        return regions.computeIfAbsent(rk, region -> new Region(directory.resolve(Integer.toString(Far.level(region)))
                .resolve(Far.x(region) + "." + Far.z(region) + ".far")));
    }

    /** How often a key has been taken out so far; given to {@link #put} with a column made from the ground as it is now. */
    public long epoch(long key) {
        if (Far.level(key) < Far.MIN_LEVEL) return 0;
        return epochs.of(key);
    }

    /** For tests: current tracked entries in the bounded epoch map. */
    int trackedEpochs() { return epochs.tracked(); }

    /** Any thread. The column kept for a key, as it was given to {@link #put}, or null. */
    @Nullable public byte[] get(long key) {
        if (!ready || closed || Far.level(key) < Far.MIN_LEVEL || removing.containsKey(key)) return null;
        long rk = regionKey(key);
        // Fast lock-free cold-miss short-circuit: zero Files.exists() syscalls and zero lock acquisitions.
        if (!existingRegions.contains(rk)) {
            misses.incrementAndGet();
            return null;
        }
        byte[] found = null;
        try { found = regionByKey(rk).read(key); }
        catch (java.nio.channels.ClosedChannelException stopped) {
            // A reader was interrupted (the world is closing), which closes the channel under it and under any
            // other thread reading the same file: the file is whole, so it is kept and opened again when next asked.
            Region interrupted = regions.get(rk);
            if (interrupted != null) interrupted.close();
        }
        catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted() || closed) return null;
            drop(key, failure);
        }
        (found == null ? misses : hits).incrementAndGet();
        return found;
    }

    /**
     * Any thread. Compresses and frames {@code column} on the calling worker thread before enqueuing
     * into the single writer thread, unless its key was taken out since {@code epoch} was read.
     */
    public void put(long key, long epoch, byte[] column) {
        if (!ready || closed || Far.level(key) < Far.MIN_LEVEL || epoch(key) != epoch) return;
        byte[] record = frameRecord(key, column);
        if (!ready || closed || epoch(key) != epoch) return;
        enqueuePut(new PendingOp(key, epoch, false, true, record, null));
    }

    /**
     * Any thread. Lazily serializes and keeps a column on the background writer thread when the caller
     * does not pre-encode on a worker thread.
     */
    public void put(long key, long epoch, Supplier<byte[]> columnSupplier) {
        if (!ready || closed || Far.level(key) < Far.MIN_LEVEL) return;
        enqueuePut(new PendingOp(key, epoch, false, false, null, columnSupplier));
    }

    /** Any thread. Takes a column out, as when the ground under it changed; it reads as absent from now on. */
    public void remove(long key) {
        if (closed || Far.level(key) < Far.MIN_LEVEL) return;
        removing.merge(key, 1, Integer::sum);
        synchronized (writeLock) {
            // Together with taking its place in the queue, so no column of the new epoch gets in before the removal.
            epochs.bump(key);
            pendingPuts.remove(key);
            pendingRemoves.addLast(new PendingOp(key, 0, true, false, null, null));
        }
        scheduleDrain();
    }

    private void enqueuePut(PendingOp op) {
        synchronized (writeLock) {
            // Already out of date: it must not take the place of a newer column still waiting to be written.
            if (epoch(op.key) != op.epoch) return;
            pendingPuts.remove(op.key);
            pendingPuts.put(op.key, op);
            if (pendingPuts.size() > MAX_PENDING_PUTS) {
                Iterator<Long> eldest = pendingPuts.keySet().iterator();
                if (eldest.hasNext()) { eldest.next(); eldest.remove(); }
            }
        }
        scheduleDrain();
    }

    private void scheduleDrain() {
        if (drainScheduled.compareAndSet(false, true)) {
            try {
                writer.execute(this::drainWrites);
            } catch (java.util.concurrent.RejectedExecutionException shutDown) {
                drainScheduled.set(false);
            }
        }
    }

    private boolean hasPendingWrites() {
        synchronized (writeLock) {
            return !pendingRemoves.isEmpty() || !pendingPuts.isEmpty();
        }
    }

    @Nullable private PendingOp pollWrite() {
        synchronized (writeLock) {
            PendingOp op = pendingRemoves.pollFirst();
            if (op != null) return op;
            Iterator<Map.Entry<Long, PendingOp>> it = pendingPuts.entrySet().iterator();
            if (!it.hasNext()) return null;
            PendingOp next = it.next().getValue();
            it.remove();
            return next;
        }
    }

    /** Writer thread: prepares records (serialization + Deflater + CRC32) outside locks and batches appends per region. */
    private void drainWrites() {
        while (true) {
            drainScheduled.set(false);
            while (processOneBatch()) { /* continue until queue empties */ }
            if (!hasPendingWrites() || !drainScheduled.compareAndSet(false, true)) return;
        }
    }

    private boolean processOneBatch() {
        List<PendingOp> ops = null;
        int preparedBytes = 0;
        Map<Long, List<PreparedWrite>> byRegion = null;
        while (true) {
            PendingOp op = pollWrite();
            if (op == null) break;
            if (ops == null) {
                ops = new ArrayList<>();
                byRegion = new LinkedHashMap<>();
            }
            ops.add(op);
            long rk = regionKey(op.key);
            if (op.remove) {
                if (ready) {
                    byRegion.computeIfAbsent(rk, unused -> new ArrayList<>()).add(new PreparedWrite(op.key, true, null, 0));
                }
            } else {
                if (!ready || epoch(op.key) != op.epoch) continue;
                byte[] record;
                if (op.preFramed) {
                    record = op.bytes;
                } else {
                    byte[] raw;
                    try {
                        raw = op.bytes != null ? op.bytes : (op.supplier != null ? op.supplier.get() : null);
                    } catch (RuntimeException failure) {
                        continue;
                    }
                    if (raw == null || !ready || epoch(op.key) != op.epoch) continue;
                    record = frameRecord(op.key, raw);
                }
                if (record == null || record.length < HEADER) continue;
                preparedBytes += record.length;
                byRegion.computeIfAbsent(rk, unused -> new ArrayList<>()).add(new PreparedWrite(op.key, false, record, record.length - HEADER));
            }
            if (ops.size() >= WRITE_BATCH_OPS || preparedBytes >= WRITE_BATCH_BYTES) break;
        }
        if (ops == null) return false;

        try {
            if (byRegion != null) {
                for (Map.Entry<Long, List<PreparedWrite>> entry : byRegion.entrySet()) {
                    long rk = entry.getKey();
                    List<PreparedWrite> batch = entry.getValue();
                    boolean anyPut = false;
                    int putCount = 0;
                    for (PreparedWrite w : batch) {
                        if (!w.remove) { anyPut = true; putCount++; }
                    }
                    if (!anyPut && !existingRegions.contains(rk)) continue;
                    Region target = regionByKey(rk);
                    try {
                        long delta = target.appendBatch(batch, anyPut);
                        if (anyPut) existingRegions.add(rk);
                        storedBytes = Math.max(0, storedBytes + delta);
                        if (delta > 0) writtenSinceTrim += delta;
                        if (putCount > 0) puts.addAndGet(putCount);
                        long slack = Math.max(1L, limit / 8);
                        if (limit > 0 && storedBytes > limit + slack && writtenSinceTrim >= slack) scanExistingAndTrim(target.file, false);
                    } catch (IOException | RuntimeException failure) {
                        dropRegion(rk, failure);
                    }
                }
            }
            sweep();
        } finally {
            for (PendingOp op : ops) {
                if (op.remove) removing.computeIfPresent(op.key, (k, count) -> count <= 1 ? null : count - 1);
            }
        }
        return hasPendingWrites();
    }

    /** A file that can't be read or written is deleted: all it held can be made again. */
    private void drop(long key, Exception failure) {
        dropRegion(regionKey(key), failure);
    }

    private void dropRegion(long rk, Exception failure) {
        existingRegions.remove(rk);
        Region region = regions.remove(rk);
        if (region == null) return;
        log.accept("Far terrain file " + region.file + " could not be used and is dropped: " + failure);
        region.delete();
    }

    /** Writer thread: closes files nobody has used for a while. */
    private void sweep() {
        long now = System.nanoTime();
        if (now - lastSweep < IDLE_NANOS / 4) return;
        lastSweep = now;
        // Closed, not forgotten: a reader may hold one, and two of a file would each keep their own idea of it.
        for (Region region : regions.values()) region.closeIfIdle(now);
    }

    /** Columns read from disk, asked for and not there, and written, since the world opened. */
    public String describe() { return hits + " far columns read from disk, " + misses + " not there, " + puts + " written"; }

    /** Waits for the writes asked for so far; for tests and for closing. */
    void flush() {
        try { writer.submit(this::drainWrites).get(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException impossible) { throw new IllegalStateException(impossible); }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        writer.execute(() -> {
            drainWrites();
            for (Region region : regions.values()) region.close();
            regions.clear();
        });
        writer.shutdown();
        try { writer.awaitTermination(10, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    /** ByteArrayOutputStream subclass exposing its backing array so frameRecord writes the header and CRC in place. */
    private static final class FrameBuffer extends ByteArrayOutputStream {
        FrameBuffer(int initialCapacity) { super(initialCapacity); }
        byte[] rawBuf() { return buf; }
        int length() { return count; }
    }

    /** Compresses {@code column} and frames the full log record (header + CRC32 + packed bytes) in a single buffer. */
    private static byte[] frameRecord(long key, byte[] column) {
        Deflater deflater = DEFLATER.get();
        deflater.reset();
        deflater.setInput(column);
        deflater.finish();
        FrameBuffer out = new FrameBuffer(HEADER + column.length / 4 + 64);
        // Reserve 20-byte header at offset 0..19.
        for (int i = 0; i < HEADER; i++) out.write(0);
        out.write((column.length >>> 24) & 0xFF);
        out.write((column.length >>> 16) & 0xFF);
        out.write((column.length >>> 8) & 0xFF);
        out.write(column.length & 0xFF);
        byte[] scratch = ZIP_SCRATCH.get();
        while (!deflater.finished()) out.write(scratch, 0, deflater.deflate(scratch));
        byte[] buf = out.rawBuf();
        int total = out.length();
        int packedLen = total - HEADER;
        CRC32 check = CRC.get();
        check.reset();
        check.update(buf, HEADER, packedLen);
        int crc = (int) check.getValue();
        ByteBuffer.wrap(buf, 0, HEADER).putInt(MAGIC).putLong(key).putInt(packedLen).putInt(crc);
        return total == buf.length ? buf : java.util.Arrays.copyOf(buf, total);
    }

    private static byte[] frameTombstone(long key) {
        CRC32 check = CRC.get();
        check.reset();
        byte[] out = new byte[HEADER];
        ByteBuffer buf = ByteBuffer.wrap(out);
        buf.putInt(MAGIC).putLong(key).putInt(0).putInt((int) check.getValue());
        return out;
    }

    private static byte[] inflate(byte[] packed, int offset, int length) throws IOException {
        if (length < 4) throw new IOException("Far column too short");
        int size = ((packed[offset] & 0xFF) << 24) | ((packed[offset + 1] & 0xFF) << 16)
                | ((packed[offset + 2] & 0xFF) << 8) | (packed[offset + 3] & 0xFF);
        if (size < 0 || size > 64 << 20) throw new IOException("Far column of " + size + " bytes");
        Inflater inflater = INFLATER.get();
        inflater.reset();
        try {
            inflater.setInput(packed, offset + 4, length - 4);
            byte[] bytes = new byte[size];
            int read = 0;
            while (read < size) {
                int n = inflater.inflate(bytes, read, size - read);
                if (n == 0 && (inflater.finished() || inflater.needsInput())) throw new IOException("Far column cut short");
                read += n;
            }
            return bytes;
        } catch (DataFormatException damaged) {
            throw new IOException(damaged);
        }
    }

    private static final class Region {
        final Path file;
        private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
        @Nullable private FileChannel channel;
        /** Where each live key's record starts, and its packed length. */
        @Nullable private Map<Long, long[]> index;
        private long size, live;
        private volatile long used = System.nanoTime();
        private volatile long usedMillis = System.currentTimeMillis();

        Region(Path file) { this.file = file; }

        /** Write lock held: opens the file and reads its records' headers; the file ends at the first one that can't be right. */
        private void openLocked(boolean create) throws IOException {
            used = System.nanoTime();
            usedMillis = System.currentTimeMillis();
            if (index != null && (channel != null || !create)) return;
            Map<Long, long[]> found = new HashMap<>();
            if (!create && !Files.exists(file)) { index = found; return; }
            Files.createDirectories(file.getParent());
            FileChannel opened = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                long end = opened.size(), at = 0, kept = 0;
                // Buffered 64 KiB header scanner: turns 1,000+ 20-byte pread syscalls into a handful of sequential reads.
                ByteBuffer scan = ByteBuffer.allocate(65536);
                long bufStart = 0, bufEnd = 0;
                while (at + HEADER <= end) {
                    if (at < bufStart || at + HEADER > bufEnd) {
                        scan.clear();
                        int want = (int) Math.min(scan.capacity(), end - at);
                        scan.limit(want);
                        bufStart = at;
                        int total = 0;
                        while (total < HEADER) {
                            int n = opened.read(scan, bufStart + total);
                            if (n < 0) break;
                            total += n;
                        }
                        bufEnd = bufStart + total;
                        if (at + HEADER > bufEnd) break;
                    }
                    int off = (int) (at - bufStart);
                    if (scan.getInt(off) != MAGIC) break;
                    long key = scan.getLong(off + 4);
                    int length = scan.getInt(off + 12);
                    if (length < 0 || at + HEADER + length > end) break;
                    long[] old = length == 0 ? found.remove(key) : found.put(key, new long[]{at, length});
                    if (old != null) kept -= old[1] + HEADER;
                    if (length > 0) kept += length + HEADER;
                    at += HEADER + length;
                }
                if (at < end) opened.truncate(at);
                size = at;
                live = kept;
                // Used now, so the trim at the next opening counts it among the latest.
                try { Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis())); }
                catch (IOException ignored) { /* only the trim's order */ }
            } catch (IOException | RuntimeException failure) {
                opened.close();
                throw failure;
            }
            channel = opened;
            index = found;
        }

        /** Concurrent readers share the read lock for pread; CRC32 and Inflater run outside all locks. */
        @Nullable byte[] read(long key) throws IOException {
            ByteBuffer record;
            int packedLen;
            while (true) {
                rwLock.readLock().lock();
                try {
                    if (index != null) {
                        used = System.nanoTime();
                        usedMillis = System.currentTimeMillis();
                        long[] place = index.get(key);
                        if (place == null || channel == null) return null;
                        packedLen = (int) place[1];
                        record = ByteBuffer.allocate(HEADER + packedLen);
                        while (record.hasRemaining()) {
                            if (channel.read(record, place[0] + record.position()) < 0) throw new IOException("Far column past the file's end");
                        }
                        break;
                    }
                } finally {
                    rwLock.readLock().unlock();
                }
                rwLock.writeLock().lock();
                try {
                    openLocked(false);
                } finally {
                    rwLock.writeLock().unlock();
                }
            }
            byte[] raw = record.array();
            int crc = ((raw[16] & 0xFF) << 24) | ((raw[17] & 0xFF) << 16) | ((raw[18] & 0xFF) << 8) | (raw[19] & 0xFF);
            CRC32 check = CRC.get();
            check.reset();
            check.update(raw, HEADER, packedLen);
            if ((int) check.getValue() != crc) throw new IOException("Far column fails its checksum");
            return inflate(raw, HEADER, packedLen);
        }

        /**
         * Appends a batch of pre-framed column records and tombstones under one write lock.
         * Returns the net change in this file's size in bytes (including any compaction).
         */
        long appendBatch(List<PreparedWrite> batch, boolean anyPut) throws IOException {
            rwLock.writeLock().lock();
            try {
                openLocked(anyPut);
                long before = size;
                if (channel == null) return 0;
                int totalBytes = 0;
                List<byte[]> toWrite = new ArrayList<>(batch.size());
                List<PreparedWrite> applied = new ArrayList<>(batch.size());
                Set<Long> adding = new HashSet<>();
                for (PreparedWrite w : batch) {
                    if (w.remove) {
                        // One put earlier in this batch is not in the index yet, and must go all the same.
                        if (!index.containsKey(w.key) && !adding.contains(w.key)) continue;
                        byte[] tombstone = frameTombstone(w.key);
                        toWrite.add(tombstone);
                        applied.add(w);
                        totalBytes += tombstone.length;
                    } else if (w.recordBytes != null) {
                        adding.add(w.key);
                        toWrite.add(w.recordBytes);
                        applied.add(w);
                        totalBytes += w.recordBytes.length;
                    }
                }
                if (toWrite.isEmpty()) return 0;
                long baseAt = size;
                if (toWrite.size() == 1) {
                    ByteBuffer buf = ByteBuffer.wrap(toWrite.get(0));
                    while (buf.hasRemaining()) channel.write(buf, baseAt + buf.position());
                } else {
                    ByteBuffer combined = ByteBuffer.allocate(totalBytes);
                    for (byte[] rec : toWrite) combined.put(rec);
                    combined.flip();
                    while (combined.hasRemaining()) channel.write(combined, baseAt + combined.position());
                }
                long at = baseAt;
                for (int i = 0; i < applied.size(); i++) {
                    PreparedWrite w = applied.get(i);
                    int recLen = toWrite.get(i).length;
                    long[] old = w.remove ? index.remove(w.key) : index.put(w.key, new long[]{at, w.packedLength});
                    if (old != null) live -= old[1] + HEADER;
                    if (!w.remove) live += w.packedLength + HEADER;
                    at += recLen;
                }
                size = at;
                if (size - live > Math.max(COMPACT_BYTES, live)) compactLocked();
                return size - before;
            } finally {
                rwLock.writeLock().unlock();
            }
        }

        /** Write lock held: writes the live records out to a new file using buffered 64 KiB I/O. */
        private void compactLocked() throws IOException {
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Map<Long, long[]> moved = new HashMap<>(index.size() * 2);
            long at = 0;
            ByteBuffer copyBuf = ByteBuffer.allocate(65536);
            ByteBuffer outBuf = ByteBuffer.allocate(65536);
            long outPos = 0;
            try (FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                for (Map.Entry<Long, long[]> entry : index.entrySet()) {
                    long[] place = entry.getValue();
                    int length = HEADER + (int) place[1];
                    if (copyBuf.capacity() < length) copyBuf = ByteBuffer.allocate(length);
                    copyBuf.clear().limit(length);
                    while (copyBuf.hasRemaining()) {
                        if (channel.read(copyBuf, place[0] + copyBuf.position()) < 0) throw new IOException("Far column past the file's end");
                    }
                    copyBuf.flip();
                    if (length > outBuf.capacity()) {
                        if (outBuf.position() > 0) {
                            outBuf.flip();
                            while (outBuf.hasRemaining()) outPos += out.write(outBuf, outPos);
                            outBuf.clear();
                        }
                        while (copyBuf.hasRemaining()) outPos += out.write(copyBuf, outPos);
                    } else {
                        if (outBuf.remaining() < length) {
                            outBuf.flip();
                            while (outBuf.hasRemaining()) outPos += out.write(outBuf, outPos);
                            outBuf.clear();
                        }
                        outBuf.put(copyBuf);
                    }
                    moved.put(entry.getKey(), new long[]{at, place[1]});
                    at += length;
                }
                if (outBuf.position() > 0) {
                    outBuf.flip();
                    while (outBuf.hasRemaining()) outPos += out.write(outBuf, outPos);
                }
            }
            channel.close();
            channel = null;
            DiskCache.moveReplacing(temp, file);
            channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
            index = moved;
            size = live = at;
        }

        void closeIfIdle(long now) {
            if (now - used < IDLE_NANOS) return;
            rwLock.writeLock().lock();
            try {
                if (now - used >= IDLE_NANOS) closeLocked();
            } finally {
                rwLock.writeLock().unlock();
            }
        }

        void close() {
            rwLock.writeLock().lock();
            try { closeLocked(); }
            finally { rwLock.writeLock().unlock(); }
        }

        private void closeLocked() {
            try { if (channel != null) channel.close(); }
            catch (IOException ignored) { /* nothing unwritten is lost: every append went straight to the file */ }
            channel = null;
            index = null;
        }

        /** The file's size now; {@code listed}, what its folder says, is right only while the file is closed. */
        long sizeOnDisk(long listed) {
            rwLock.readLock().lock();
            try { return channel != null ? size : listed; }
            finally { rwLock.readLock().unlock(); }
        }

        /** Whether the file is gone; one that another program holds stays, and is tried again the next time. */
        boolean delete() {
            rwLock.writeLock().lock();
            try {
                closeLocked();
                try { Files.deleteIfExists(file); }
                catch (IOException held) { return false; }
                return true;
            } finally {
                rwLock.writeLock().unlock();
            }
        }
    }
}
