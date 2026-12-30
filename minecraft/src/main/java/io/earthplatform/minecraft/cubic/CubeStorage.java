package io.earthplatform.minecraft.cubic;

import io.earthplatform.geography.globe.DiskCache;
import io.earthplatform.geography.globe.NamedThreads;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.stream.Stream;
import io.earthplatform.minecraft.EarthPlatformMod;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * Edited cubes only, grouped into 8x8x8-cube region files. Untouched cubes are regenerated from
 * the seed, so a world's save size follows what players changed, not what they visited. Asking for
 * a cube in a region with no file costs nothing, and regions read a while ago are let go once
 * saved, so memory stays flat however far players travel.
 *
 * <p>A region file that can't be decoded is set aside as {@code <name>.corrupt-<time>} and its area
 * generated again, so new edits there save normally. One that can't be read at all (permissions, a
 * failing disk) is left exactly as it is and never written for the rest of the session, so fixing it
 * and restarting brings its contents back.
 *
 * <p>Closing and {@link #flush} give up only on work that has <em>stalled</em>: a region whose read or write has
 * not completed for the stall timeout (30 s). Healthy regions are written by a few threads at once and may take
 * as long as they take, however many there are. Each region that is not simply free to write is saved on a thread
 * of its own, so a region whose file read never returns takes nothing from the others. A region still unsaved
 * when it is judged stalled is logged, with how many cubes had unsaved edits, and its edits are lost; its file is
 * not touched.
 *
 * <p>Once closed, a storage writes nothing more, whatever a thread left behind finishes later: the closed check and
 * the rename that follows it are one step under a lock, and {@link #close} takes that lock, waiting as long as it
 * must, so it never returns with a rename still to come. Waits in {@link #close} and {@link #flush} ignore
 * interrupts until they are done, then hand the interrupt back.
 */
public final class CubeStorage {
    /** A region file that could not be read: set aside as {@code keptAs}, or left alone and not saved to when that is null. */
    public record Problem(Path file, @Nullable Path keptAs) {}

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final int REGION_SHIFT = 3;
    /** How long a saved region stays in memory after it was last used. */
    private static final long KEEP_NANOS = 60_000_000_000L;
    /** How long a region's read or write may go without finishing before {@link #close} and {@link #flush} give up on it. */
    private static final long STALL_NANOS = 30_000_000_000L;
    /** Healthy regions written at once by the final save. */
    private static final int FINAL_WRITERS = 4;
    private static final long POLL_MILLIS = 10;
    private final Path directory;
    private final long stallNanos, keepNanos;
    private final Consumer<Path> beforeCommit, inCommit;
    /** When any region last finished a read or a write, so {@link #flush} can tell a slow disk from a stuck one. */
    private volatile long lastProgress = System.nanoTime();
    private final Map<Long, Region> regions = new ConcurrentHashMap<>();
    /** Region keys with saved cubes, from the directory listing plus regions written since. */
    private final Set<Long> known = ConcurrentHashMap.newKeySet();
    /** Region keys indexed by horizontal (rx, rz) column for O(box) savedIn() and hasAnySavedIn() queries. */
    private final Map<Long, Set<Long>> regionsByColumn = new ConcurrentHashMap<>();
    private volatile boolean listed;
    /** Compressing and writing a region takes tens of milliseconds, so it happens here, not on the server thread. */
    private final ExecutorService writer = Executors.newSingleThreadExecutor(NamedThreads.daemon("Earth cube writer"));
    private final AtomicBoolean writing = new AtomicBoolean();
    /** Closing has begun: nothing more is accepted. */
    private final AtomicBoolean closing = new AtomicBoolean();
    /** Closed for good: no write lands on a file after this. Set under the write lock, so none is half way. */
    private volatile boolean closed;
    /** Read-locked for the closed check and the rename or move after it, and nothing else; write-locked by {@link #close}. */
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    /** A {@link #flush} that outlived its wait, so the next does not wait on a writer that is stuck. */
    private volatile Future<?> stuck;

    private volatile Consumer<Problem> problems = problem -> {};

    public CubeStorage(Path directory) { this(directory, STALL_NANOS, KEEP_NANOS, file -> {}, file -> {}); }

    /** For tests: a short stall timeout, and a call just before each region file is replaced. */
    CubeStorage(Path directory, long stallNanos, Consumer<Path> beforeCommit) { this(directory, stallNanos, KEEP_NANOS, beforeCommit, file -> {}); }

    /**
     * For tests: also how long a saved region is kept, and a call inside the commit step, after the closed check and
     * just before a region file is replaced or set aside.
     */
    CubeStorage(Path directory, long stallNanos, long keepNanos, Consumer<Path> beforeCommit, Consumer<Path> inCommit) {
        this.directory = directory;
        this.stallNanos = stallNanos;
        this.keepNanos = keepNanos;
        this.beforeCommit = beforeCommit;
        this.inCommit = inCommit;
    }

    /** Called once per bad region file, on whichever thread first read it. */
    public void onProblem(Consumer<Problem> listener) { problems = listener; }

    /** The folder the region files are in. */
    public Path directory() { return directory; }

    /**
     * Any thread: every cube in the region files as last written, one region at a time, without
     * keeping them; for a one-off pass over a whole save in the background.
     */
    public void forEachSaved(java.util.function.BiConsumer<Long, CompoundTag> visit) throws IOException {
        listRegions();
        for (long region : known) {
            Region open = regions.get(region);
            Map<Long, CompoundTag> cubes = open != null ? open.copy() : decode(fileOf(region));
            // A file that won't decode goes through the region itself, which sets it aside or blocks it.
            if (cubes == null) cubes = region(CubeKey.pack(CubeKey.x(region) << REGION_SHIFT, CubeKey.y(region) << REGION_SHIFT,
                    CubeKey.z(region) << REGION_SHIFT)).copy();
            for (var entry : cubes.entrySet()) visit.accept(entry.getKey(), entry.getValue());
        }
    }

    /** The cubes in a region file, empty when there is none, or null when it can't be read or decoded. */
    @Nullable private static Map<Long, CompoundTag> decode(Path file) {
        try { return parse(Files.readAllBytes(file)); }
        catch (NoSuchFileException absent) { return new HashMap<>(); }
        catch (IOException | RuntimeException failure) { return null; }
    }

    private static Map<Long, CompoundTag> parse(byte[] bytes) throws IOException {
        CompoundTag all = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.unlimitedHeap()).getCompound("cubes");
        Map<Long, CompoundTag> cubes = new HashMap<>();
        for (String name : all.getAllKeys()) {
            try { cubes.put(Long.parseLong(name), all.getCompound(name)); }
            catch (NumberFormatException ignored) {}
        }
        return cubes;
    }

    private Path fileOf(long region) {
        return directory.resolve("r." + CubeKey.x(region) + "." + CubeKey.y(region) + "." + CubeKey.z(region) + ".nbt");
    }

    private static long regionKey(long cubeKey) {
        return CubeKey.pack(CubeKey.x(cubeKey) >> REGION_SHIFT, CubeKey.y(cubeKey) >> REGION_SHIFT, CubeKey.z(cubeKey) >> REGION_SHIFT);
    }

    private Region region(long cubeKey) {
        return regions.computeIfAbsent(regionKey(cubeKey), key -> new Region(fileOf(key)));
    }

    private void registerKnown(long regionKey) {
        if (known.add(regionKey)) {
            long col = CubeKey.column(CubeKey.x(regionKey), CubeKey.z(regionKey));
            regionsByColumn.computeIfAbsent(col, k -> ConcurrentHashMap.newKeySet()).add(regionKey);
        }
    }

    /** Lock-free fast check: false when regions are listed and no saved region exists for {@code cubeKey}. */
    public boolean hasRegion(long cubeKey) {
        return !listed || known.contains(regionKey(cubeKey));
    }

    /** Any thread: true if any saved region file overlaps cube columns {@code [minX..maxX] x [minZ..maxZ]}. */
    public boolean hasAnySavedIn(int minX, int maxX, int minZ, int maxZ) throws IOException {
        listRegions();
        if (regionsByColumn.isEmpty()) return false;
        int minRx = minX >> REGION_SHIFT, maxRx = maxX >> REGION_SHIFT;
        int minRz = minZ >> REGION_SHIFT, maxRz = maxZ >> REGION_SHIFT;
        long boxCells = (long) (maxRx - minRx + 1) * (maxRz - minRz + 1);
        if (boxCells <= regionsByColumn.size()) {
            for (int rz = minRz; rz <= maxRz; rz++) {
                for (int rx = minRx; rx <= maxRx; rx++) {
                    Set<Long> col = regionsByColumn.get(CubeKey.column(rx, rz));
                    if (col != null && !col.isEmpty()) return true;
                }
            }
            return false;
        }
        for (long region : known) {
            int rx = CubeKey.x(region), rz = CubeKey.z(region);
            if (rx >= minRx && rx <= maxRx && rz >= minRz && rz <= maxRz) return true;
        }
        return false;
    }

    /** Any thread. */
    @Nullable public CompoundTag read(long cubeKey) throws IOException {
        listRegions();
        if (!known.contains(regionKey(cubeKey))) return null;
        return region(cubeKey).get(cubeKey);
    }

    /** Owner thread: replaces the stored form of one cube; written by the next {@link #flush}. */
    public void put(long cubeKey, CompoundTag tag) throws IOException {
        if (closing.get()) throw new IOException("Cube storage is closed");
        region(cubeKey).put(cubeKey, tag);
        registerKnown(regionKey(cubeKey));
    }

    /** Any thread: keys of saved cubes in the cube columns minX..maxX, minZ..maxZ, at any height. */
    public LongList savedIn(int minX, int maxX, int minZ, int maxZ) throws IOException {
        listRegions();
        LongArrayList found = new LongArrayList();
        if (regionsByColumn.isEmpty()) return found;
        int minRx = minX >> REGION_SHIFT, maxRx = maxX >> REGION_SHIFT;
        int minRz = minZ >> REGION_SHIFT, maxRz = maxZ >> REGION_SHIFT;
        long boxCells = (long) (maxRx - minRx + 1) * (maxRz - minRz + 1);
        if (boxCells <= known.size()) {
            for (int rz = minRz; rz <= maxRz; rz++) {
                for (int rx = minRx; rx <= maxRx; rx++) {
                    Set<Long> col = regionsByColumn.get(CubeKey.column(rx, rz));
                    if (col == null) continue;
                    for (long region : col) collectSavedIn(region, minX, maxX, minZ, maxZ, found);
                }
            }
        } else {
            for (long region : known) {
                int rx = CubeKey.x(region), rz = CubeKey.z(region);
                if (rx < minRx || rx > maxRx || rz < minRz || rz > maxRz) continue;
                collectSavedIn(region, minX, maxX, minZ, maxZ, found);
            }
        }
        return found;
    }

    /**
     * Saved edits inside a fine LOD column's inclusive cube bounds. Reject whole vertical regions
     * before opening them. A far column spans at most 16 by 16 cube columns horizontally.
     */
    public LongList editedIn(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) throws IOException {
        listRegions();
        LongArrayList found = null;
        for (int rz = minZ >> REGION_SHIFT; rz <= maxZ >> REGION_SHIFT; rz++) {
            for (int rx = minX >> REGION_SHIFT; rx <= maxX >> REGION_SHIFT; rx++) {
                Set<Long> regionsHere = regionsByColumn.get(CubeKey.column(rx, rz));
                if (regionsHere == null) continue;
                for (long key : regionsHere) {
                    int ry = CubeKey.y(key);
                    if (ry < minY >> REGION_SHIFT || ry > maxY >> REGION_SHIFT) continue;
                    Region r = region(CubeKey.pack(rx << REGION_SHIFT, ry << REGION_SHIFT, rz << REGION_SHIFT));
                    for (long cube : r.editedKeys()) {
                        int x = CubeKey.x(cube), y = CubeKey.y(cube), z = CubeKey.z(cube);
                        if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) continue;
                        if (found == null) found = new LongArrayList();
                        found.add(cube);
                    }
                }
            }
        }
        return found == null ? LongList.of() : found;
    }

    private void collectSavedIn(long region, int minX, int maxX, int minZ, int maxZ, LongArrayList found) throws IOException {
        int rx = CubeKey.x(region), ry = CubeKey.y(region), rz = CubeKey.z(region);
        for (long key : region(CubeKey.pack(rx << REGION_SHIFT, ry << REGION_SHIFT, rz << REGION_SHIFT)).keys()) {
            int x = CubeKey.x(key), z = CubeKey.z(key);
            if (x >= minX && x <= maxX && z >= minZ && z <= maxZ) found.add(key);
        }
    }

    /** Any thread: keys of saved cubes at cube Y {@code minY} or above, anywhere; reads only the regions that reach that high. */
    public LongList savedFrom(int minY) throws IOException {
        listRegions();
        LongArrayList found = new LongArrayList();
        for (long region : known) {
            int rx = CubeKey.x(region), ry = CubeKey.y(region), rz = CubeKey.z(region);
            if ((ry << REGION_SHIFT) + (1 << REGION_SHIFT) - 1 < minY) continue;
            for (long key : region(CubeKey.pack(rx << REGION_SHIFT, ry << REGION_SHIFT, rz << REGION_SHIFT)).keys()) {
                if (CubeKey.y(key) >= minY) found.add(key);
            }
        }
        return found;
    }

    private void listRegions() throws IOException {
        if (listed) return;
        synchronized (this) {
            if (listed) return;
            if (Files.isDirectory(directory)) {
                try (Stream<Path> files = Files.list(directory)) {
                    files.forEach(file -> {
                        String[] parts = file.getFileName().toString().split("\\.");
                        if (parts.length != 5 || !parts[0].equals("r") || !parts[4].equals("nbt")) return;
                        try { registerKnown(CubeKey.pack(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]))); }
                        catch (NumberFormatException ignored) {}
                    });
                }
            }
            listed = true;
        }
    }

    private volatile long writeFailureLogged;

    /**
     * Owner thread: writes changed regions on the writer thread, unless a write is still going,
     * then lets go of regions nobody has used for a while that hold nothing unwritten.
     */
    public void flushLater() {
        if (closing.get()) return;
        startWrite();
        letGo();
    }

    /** Set when a write was asked for while one ran: regions that one had already passed may have changed since. */
    private volatile boolean again;

    /** Any thread: starts a write of the changed regions, or has the one under way run once more when it ends. */
    private void startWrite() {
        if (closing.get()) return;
        if (!writing.compareAndSet(false, true)) { again = true; return; }
        again = false;
        try {
                writer.execute(() -> {
                    try { writeAll(); }
                    catch (IOException | RuntimeException failure) {
                        // A write that keeps failing fails on every pass, every couple of seconds: said once a minute.
                        long now = System.nanoTime();
                        if (now - writeFailureLogged > TimeUnit.MINUTES.toNanos(1) || writeFailureLogged == 0) {
                            writeFailureLogged = now;
                            EarthPlatformMod.LOGGER.error("Could not write cube regions; trying again as the world runs", failure);
                        }
                    }
                    finally {
                        writing.set(false);
                        // Asked again while this pass ran: what it had gone past by then is written now, not at the next ask.
                        if (again) startWrite();
                    }
                });
        } catch (java.util.concurrent.RejectedExecutionException shutDown) {
            writing.set(false);
        }
    }

    /**
     * Owner thread: writes every changed region now, after any write already under way, and returns with them on
     * disk. It waits as long as regions keep finishing, however many there are, and gives up only when no read or
     * write has finished for the stall timeout: the writer is left to finish, a later flush does not wait on it
     * again while it stays stuck, and closing reports what could not be saved. Interrupts do not cut the wait short.
     */
    public void flush() throws IOException {
        if (closing.get()) return;
        long start = System.nanoTime();
        Future<?> earlier = stuck;
        if (earlier != null && !earlier.isDone()) {
            if (start - lastProgress > stallNanos) {
                EarthPlatformMod.LOGGER.error("An earlier write of cube regions in {} is still stuck; not waiting on it again", directory);
                letGo();
                return;
            }
        }
        Future<?> job = writer.submit(() -> { writeAll(); return null; });
        boolean interrupted = false;
        try {
            while (true) {
                try { job.get(POLL_MILLIS, TimeUnit.MILLISECONDS); break; }
                catch (TimeoutException slice) {
                    if (System.nanoTime() - Math.max(start, lastProgress) > stallNanos) {
                        stuck = job;
                        EarthPlatformMod.LOGGER.error("Writing cube regions in {} made no progress for {} s; going on without it. Closing reports what could not be saved",
                                directory, TimeUnit.NANOSECONDS.toSeconds(stallNanos));
                        break;
                    }
                }
                catch (InterruptedException failure) { interrupted = true; }
                catch (ExecutionException failure) { throw failure.getCause() instanceof IOException io ? io : new IOException(failure.getCause()); }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        letGo();
    }

    /**
     * Owner thread: the last write, then no more. Waits for every region that is still making progress; gives up
     * only on a region whose read or write has not finished for the stall timeout. Regions not saved by then are
     * logged at error level, edits and all, and left. Never returns while a write is part way through replacing a
     * file, and a stuck thread that finishes later writes nothing. Interrupts are held until it is done.
     */
    public void close() throws IOException {
        if (!closing.compareAndSet(false, true)) return;
        boolean interrupted = saveAll();
        interrupted |= fence();
        writer.shutdown();
        report();
        if (interrupted) Thread.currentThread().interrupt();
    }

    /**
     * No write lands after this returns, and none is half way through replacing a file: it takes the write lock, so
     * it waits for every rename in progress, however long. A rename takes microseconds on a healthy disk; one stuck
     * in the disk is logged and waited for, because returning would let it land over a world opened since.
     * Returns whether the thread was interrupted meanwhile.
     */
    private boolean fence() {
        boolean interrupted = false;
        while (true) {
            try {
                if (gate.writeLock().tryLock(5, TimeUnit.SECONDS)) break;
                EarthPlatformMod.LOGGER.error("A write of a cube region in {} is stuck replacing a file; still waiting for it, so that it cannot land over a world opened later", directory);
            } catch (InterruptedException failure) { interrupted = true; }
        }
        closed = true;
        gate.writeLock().unlock();
        return interrupted;
    }

    /** A thread working through the final save, and the region it is on. */
    private static final class Unit {
        final Thread thread;
        final boolean pooled;
        volatile Region region;
        volatile long progress = System.nanoTime();

        Unit(Runnable body, String name, boolean pooled) {
            this.thread = new Thread(body, name);
            this.thread.setDaemon(true);
            this.pooled = pooled;
        }

        boolean stalled(long now, long stallNanos) {
            Region on = region;
            return now - Math.max(progress, on == null ? 0 : on.progressAt) > stallNanos;
        }
    }

    /**
     * The final save, supervised from the calling thread. A few threads write the regions that are free to write; each
     * region that is not gets a thread of its own. Waits while any of them is making progress, and stops waiting for one
     * only when its region has gone the stall timeout without finishing a read or a write. Returns whether this thread
     * was interrupted meanwhile.
     */
    private boolean saveAll() {
        ConcurrentLinkedQueue<Region> queue = new ConcurrentLinkedQueue<>(regions.values());
        List<Unit> units = new CopyOnWriteArrayList<>();
        AtomicInteger numbered = new AtomicInteger();
        boolean interrupted = false;
        while (true) {
            long now = System.nanoTime();
            int pooled = 0;
            boolean busy = !queue.isEmpty();
            for (Unit unit : units) {
                if (!unit.thread.isAlive() || unit.stalled(now, stallNanos)) continue;
                busy = true;
                if (unit.pooled) pooled++;
            }
            if (!busy) return interrupted;
            if (!queue.isEmpty() && pooled < FINAL_WRITERS) {
                Unit[] self = new Unit[1];
                self[0] = new Unit(() -> finalWriter(self[0], queue, units), "Earth cube final save " + numbered.incrementAndGet(), true);
                units.add(self[0]);
                self[0].thread.start();
                continue;
            }
            try { Thread.sleep(POLL_MILLIS); }
            catch (InterruptedException failure) { interrupted = true; }
        }
    }

    /** One of the final save's threads: writes each region that is free to, and hands any other to a thread of its own. */
    private void finalWriter(Unit self, ConcurrentLinkedQueue<Region> queue, List<Unit> units) {
        try { Files.createDirectories(directory); }
        catch (IOException failure) { EarthPlatformMod.LOGGER.error("Could not create the cube region folder {}", directory, failure); }
        for (Region region; (region = queue.poll()) != null; ) {
            self.region = region;
            region.touch();
            if (!region.saveIfFree()) {
                Region mine = region;
                Unit[] helper = new Unit[1];
                helper[0] = new Unit(mine::saveWhenFree, "Earth cube region save " + mine.file.getFileName(), false);
                helper[0].region = mine;
                units.add(helper[0]);
                helper[0].thread.start();
            }
            self.region = null;
            self.progress = System.nanoTime();
        }
    }

    private void report() {
        List<String> lines = unsavedReport();
        if (lines.isEmpty()) return;
        for (String line : lines) EarthPlatformMod.LOGGER.error("{}", line);
        EarthPlatformMod.LOGGER.error("Shutting down without saving {} cube regions: the edits listed above are lost", lines.size());
    }

    /** One line per region whose edits are not on disk, each saying how many cubes and why. */
    List<String> unsavedReport() {
        List<String> lines = new ArrayList<>();
        for (Region region : regions.values()) {
            if (region.owed()) lines.add("Could not save cube region " + region.file + ": " + region.unsavedCubes() + " cubes with unsaved edits; " + region.why());
        }
        return lines;
    }

    private void writeAll() throws IOException {
        Files.createDirectories(directory);
        IOException first = null;
        for (Region region : regions.values()) {
            region.touch();
            // Each region on its own: one that cannot be written (a read-only file, one a sync or backup tool
            // holds open) must not keep the regions after it from being saved until the world closes.
            try { region.flush(); }
            catch (IOException | RuntimeException failure) {
                IOException io = failure instanceof IOException known ? known : new IOException("Could not write " + region.file, failure);
                if (first == null) first = io;
                else first.addSuppressed(io);
            }
            region.touch();
        }
        if (first != null) throw first;
    }

    private void letGo() {
        long now = System.nanoTime();
        regions.values().removeIf(region -> region.idle(now));
    }

    private final class Region {
        private final Path file;
        /** Held for the whole of a read, as a monitor was; nothing on the owner thread waits for it. */
        private final ReentrantLock lock = new ReentrantLock();
        private Map<Long, CompoundTag> cubes;
        /** Immutable once published. The same lock guards this index and its source map. */
        private long[] editedKeys;
        /** Edits made while the region was unread or in use: the owner thread never waits to make one. Taken in by the next user of the lock. */
        private final Map<Long, CompoundTag> early = new ConcurrentHashMap<>();
        /** Cubes taken in since the last write started, and cubes in a write that has not ended: for the count in a shutdown report. */
        private final Set<Long> pending = ConcurrentHashMap.newKeySet(), inFlight = ConcurrentHashMap.newKeySet();
        private volatile boolean loaded, dirty, writing;
        /** The file could not be read and is left alone: edits here live only until the server stops. */
        private volatile boolean blocked;
        private volatile Exception failure;
        private long used = System.nanoTime();
        /** When a read or a write of this region last finished, or the final save took it up: what a stall is measured from. */
        volatile long progressAt = System.nanoTime();

        Region(Path file) { this.file = file; }

        void touch() {
            long now = System.nanoTime();
            progressAt = now;
            lastProgress = now;
        }

        /** Lock held. */
        private Map<Long, CompoundTag> load() {
            used = System.nanoTime();
            if (cubes != null) return cubes;
            Map<Long, CompoundTag> read = new HashMap<>();
            cubes = read;
            try {
                byte[] bytes;
                try { bytes = Files.readAllBytes(file); }
                catch (NoSuchFileException absent) { loaded = true; return cubes; }
                catch (IOException failure) { block(failure); loaded = true; return cubes; }
                try { cubes = parse(bytes); }
                catch (IOException | RuntimeException failure) { setAside(failure); }
            } catch (Error fatal) {
                // Out of memory part way through, most likely. Left as the empty map above, the region read as
                // holding nothing, its area generated again, and the next write replaced the whole file with
                // only those new cubes. Unread instead, so the next caller reads the file again.
                cubes = null;
                throw fatal;
            }
            loaded = true;
            return cubes;
        }

        /** Lock held: the cubes, with the edits made meanwhile laid over them. */
        private Map<Long, CompoundTag> open() {
            Map<Long, CompoundTag> all = load();
            touch();
            for (var entry : early.entrySet()) {
                long key = entry.getKey();
                CompoundTag tag = entry.getValue();
                all.put(key, tag);
                editedKeys = null;
                pending.add(key);
                dirty = true;
                // A newer edit of the same cube stays, and is taken in next time.
                early.remove(key, tag);
            }
            return all;
        }

        /** Keeps the damaged file under a new name and starts the region empty, so its area generates again and saves normally. */
        private void setAside(Exception failure) {
            String stamp = LocalDateTime.now().format(STAMP);
            Path kept = file.resolveSibling(file.getFileName() + ".corrupt-" + stamp);
            for (int n = 2; Files.exists(kept); n++) kept = file.resolveSibling(file.getFileName() + ".corrupt-" + stamp + "-" + n);
            // The commit step: only the closed check and the move, so close() can always wait for it.
            gate.readLock().lock();
            try {
                // A reader left behind by a closed storage must not move a file in a world opened since.
                if (closed) return;
                try {
                    inCommit.accept(file);
                    DiskCache.moveNew(file, kept);
                }
                catch (IOException moveFailure) {
                    failure.addSuppressed(moveFailure);
                    block(failure);
                    return;
                }
            } finally {
                gate.readLock().unlock();
            }
            EarthPlatformMod.LOGGER.error("Region file {} is damaged; kept it as {} and generating its area again", file, kept, failure);
            problems.accept(new Problem(file, kept));
        }

        private void block(Exception failure) {
            blocked = true;
            EarthPlatformMod.LOGGER.error("Could not read region file {}; leaving it as it is, and edits in its area are not saved until the game restarts",
                    file, failure);
            problems.accept(new Problem(file, null));
        }

        Map<Long, CompoundTag> copy() {
            lock.lock();
            try { return new HashMap<>(open()); }
            finally { lock.unlock(); }
        }

        CompoundTag get(long key) {
            lock.lock();
            try { return open().get(key); }
            finally { lock.unlock(); }
        }

        long[] editedKeys() {
            lock.lock();
            try {
                Map<Long, CompoundTag> all = open();
                if (editedKeys == null) {
                    LongArrayList keys = new LongArrayList();
                    for (var entry : all.entrySet())
                        if (!entry.getValue().getBoolean(CubeCodec.UNTOUCHED)) keys.add(entry.getKey().longValue());
                    editedKeys = keys.toLongArray();
                }
                return editedKeys;
            } finally {
                lock.unlock();
            }
        }

        long[] keys() {
            lock.lock();
            try {
                Map<Long, CompoundTag> all = open();
                long[] keys = new long[all.size()];
                int i = 0;
                for (long key : all.keySet()) keys[i++] = key;
                return keys;
            } finally {
                lock.unlock();
            }
        }

        /**
         * Owner thread. A region already read, and free, takes the edit now. One not read yet, or in use, keeps it
         * until its next user: the owner thread never reads a file or waits on one being read.
         */
        void put(long key, CompoundTag tag) {
            early.put(key, tag);
            if (loaded && lock.tryLock()) {
                try { open(); }
                finally { lock.unlock(); }
            }
        }

        /**
         * Unused for a while with everything written, so dropping it and reading the file again later loses nothing.
         * A blocked region is kept, so a file fixed while the server runs is still not written over. One in use is not idle.
         */
        boolean idle(long now) {
            if (!lock.tryLock()) return false;
            try { return !blocked && !dirty && !writing && early.isEmpty() && now - used > keepNanos; }
            finally { lock.unlock(); }
        }

        /** Edits not on disk, and nothing to say they never will be. */
        boolean owed() { return !blocked && (dirty || writing || !early.isEmpty()); }

        int unsavedCubes() {
            Set<Long> all = new HashSet<>(early.keySet());
            all.addAll(pending);
            all.addAll(inFlight);
            return all.size();
        }

        String why() {
            Exception failed = failure;
            if (failed != null) return "writing it failed: " + failed;
            if (writing) return "a write of it did not finish";
            if (!loaded && lock.isLocked()) return "reading its file did not return";
            if (lock.isLocked()) return "it stayed in use";
            return "it was not reached in time";
        }

        /** Final save, first try: writes the region if nothing stands in its way. False when it has to wait for something. */
        boolean saveIfFree() {
            if (!lock.tryLock()) return false;
            boolean ready;
            try { ready = !owed() || loaded && !writing; }
            finally { lock.unlock(); }
            if (!ready) return false;
            // A write that failed outright is not tried again: it is reported.
            return !attempt() || !owed();
        }

        /** On a thread of its own: waits for the region's lock, reads it if it must, writes it, until it is saved or the storage closes. */
        void saveWhenFree() {
            while (true) {
                if (closed || !attempt() || !owed()) return;
                try { Thread.sleep(10); }
                catch (InterruptedException interrupted) { return; }
            }
        }

        private boolean attempt() {
            try { flush(); return true; }
            catch (IOException | RuntimeException problem) {
                failure = problem;
                return false;
            }
        }

        /** Writer thread: snapshots the cubes under the lock, then compresses and writes without holding it. */
        void flush() throws IOException {
            if (closed) return;
            CompoundTag all = new CompoundTag();
            lock.lock();
            try {
                // One write of a region at a time, so an older snapshot never lands over a newer one.
                if (writing || !dirty && early.isEmpty()) return;
                Map<Long, CompoundTag> open = open();
                if (!dirty || blocked) return;
                // Stored cube tags are replaced, never changed, so sharing them with the snapshot is safe.
                for (var entry : open.entrySet()) all.put(Long.toString(entry.getKey()), entry.getValue());
                dirty = false;
                writing = true;
                inFlight.addAll(pending);
                pending.clear();
            } finally {
                lock.unlock();
            }
            boolean written = false;
            Path temp = file.resolveSibling(file.getFileName() + "." + Long.toHexString(ThreadLocalRandom.current().nextLong()) + ".tmp");
            try {
                // Closed meanwhile: skip the compression and the sync, nothing would be committed.
                if (closed) return;
                CompoundTag root = new CompoundTag();
                root.putInt("v", CubeCodec.VERSION);
                root.put("cubes", all);
                // Through a plain stream with BEST_SPEED GZIP: NbtIo's path variant opens synchronously,
                // and BEST_SPEED cuts region compression time ~3x with minimal size increase.
                try (java.io.OutputStream raw = new java.io.BufferedOutputStream(Files.newOutputStream(temp), 1 << 16);
                     java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(raw, 1 << 16) {
                         { def.setLevel(java.util.zip.Deflater.BEST_SPEED); }
                     };
                     java.io.DataOutputStream dataOut = new java.io.DataOutputStream(gz)) {
                    NbtIo.write(root, dataOut);
                }
                if (closed) return;
                // On disk before it takes the old file's place: renamed while still in the system's buffers, a power
                // cut could leave an empty file where the region was, and with it every edit in the region.
                try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(temp, java.nio.file.StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                beforeCommit.accept(file);
                written = commit(temp);
            } finally {
                if (!written) {
                    try { Files.deleteIfExists(temp); }
                    catch (IOException ignored) {}
                }
                lock.lock();
                try {
                    writing = false;
                    if (written) { inFlight.clear(); failure = null; }
                    else dirty = true;
                } finally {
                    lock.unlock();
                }
                touch();
            }
        }

        /**
         * The one place a region file is replaced, and only while the storage is open: a thread left behind by close finds it
         * shut. The closed check and the rename are one step under the gate's read lock, and nothing else is, so close() can
         * wait for every rename that has begun.
         */
        private boolean commit(Path temp) throws IOException {
            gate.readLock().lock();
            try {
                if (closed) {
                    EarthPlatformMod.LOGGER.error("Dropped a late write of cube region {}: the storage had already closed", file);
                    return false;
                }
                inCommit.accept(file);
                DiskCache.moveReplacing(temp, file);
                return true;
            } finally {
                gate.readLock().unlock();
            }
        }
    }
}
