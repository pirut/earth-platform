package io.earthplatform.minecraft.cubic.far;

import java.util.function.LongConsumer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.NamedThreads;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.Timings;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.cubic.net.Throttle;
import io.earthplatform.minecraft.diagnostics.PerfFailures;
import io.earthplatform.minecraft.platform.Platform;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Makes far-terrain columns for players on low-priority workers, so they never hold up the cubes
 * players stand in. Columns come from the generator with every saved cube folded in, and are
 * remade and pushed again when a player's edits are saved, so builds show from afar.
 */
public final class FarServer {
    /** Most far columns sent to a player in a tick, {@code -Dearthplatform.far.sendPerTick}. */
    @Nullable private static final Integer SEND_PER_TICK_OVERRIDE = Integer.getInteger("earthplatform.far.sendPerTick");
    private static final int SEND_PER_TICK = Math.max(1, SEND_PER_TICK_OVERRIDE != null ? SEND_PER_TICK_OVERRIDE : 1024);
    /** Local singleplayer sends are zero-copy pointer enqueues into {@link LocalPipe}; drain the full queue window per tick. */
    private static final int LOCAL_SEND_PER_TICK = SEND_PER_TICK_OVERRIDE != null ? SEND_PER_TICK : Math.max(SEND_PER_TICK, 4096);
    /** Most quick stand-ins sent to a player in a tick: small, and what fills the view on arriving. */
    private static final int PREVIEWS_PER_TICK = 1024;
    private static final int LOCAL_PREVIEWS_PER_TICK = Math.max(PREVIEWS_PER_TICK, 4096);
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final CubeGenerator generator;
    private final CubeStorage storage;
    private final CubeCodec codec;
    private final Registry<Biome> biomes;
    private final IdMap<Holder<Biome>> biomeIds;
    /** What players built, for the coarse levels whose voxels cover several cubes. */
    private final FarBuilds builds;
    /** In-memory index of cube columns known to have edited (non-untouched) saved cubes, and columns verified clean. */
    private final ReentrantReadWriteLock editIndexLock = new ReentrantReadWriteLock();
    private final LongOpenHashSet editedCubeColumns = new LongOpenHashSet();
    private volatile boolean anyEditedColumns;
    private final LongOpenHashSet cleanCubeColumns = new LongOpenHashSet();
    private static final int CLEAN_CACHE_MAX = 262_144;
    private static final byte[] EMPTY_BYTES = new byte[0];
    /** Summarizes saved builds off the server thread, in the order they were saved. */
    private final java.util.concurrent.ExecutorService summarizer = java.util.concurrent.Executors.newSingleThreadExecutor(
            NamedThreads.daemon("Earth far builds", Thread.MIN_PRIORITY));
    /** Coarse far columns made with a build showing, for diagnostics. */
    private final java.util.concurrent.atomic.AtomicIntegerArray builtColumns = new java.util.concurrent.atomic.AtomicIntegerArray(Far.MAX_LEVEL - Far.EDIT_LEVELS);
    /** Cube columns whose builds changed, so their coarse far columns are remade. */
    private final ConcurrentLinkedQueue<Long> rebuilt = new ConcurrentLinkedQueue<>();
    /** Cubes summarized since the world opened, which the reading of old saves leaves alone. */
    private final Set<Long> summarized = ConcurrentHashMap.newKeySet();
    /**
     * Far workers kept busy at once: {@code defaultBusy(cores)} (up to 20 on many-core CPUs, cooperatively yielding
     * to quick stand-ins via {@link FarWorkers#giveWay}). Set with {@code -Dearthplatform.far.threads}.
     */
    static final int WORKERS = Math.clamp(Integer.getInteger("earthplatform.far.threads", FarWorkers.defaultBusy(Runtime.getRuntime().availableProcessors())), 2, 20);
    /**
     * Most far columns made at once while most of them wait on downloads, as over a new place; see
     * {@link FarWorkers}. Only {@link #WORKERS} of them use the processor, so the rest need no cores:
     * it was once the cores less two at most, when columns waiting could not be told from columns at
     * work and more at once made a four-core server answer late. Set with
     * {@code -Dearthplatform.far.mostThreads}.
     */
    static final int MOST_WORKERS = Math.clamp(Integer.getInteger("earthplatform.far.mostThreads", mostWorkersFor(WORKERS)), WORKERS, 64);

    /** Far workers kept at work on a machine with {@code cores} processors, when nothing sets it. */
    public static int workersFor(int cores) { return Math.clamp((cores - 2) / 2, 2, 12); }

    /** Far columns made at once with {@code workers} of them at work, when nothing sets it. */
    public static int mostWorkersFor(int workers) { return workers + 36; }

    private final FarWorkers workers = new FarWorkers("Earth far terrain", WORKERS, MOST_WORKERS);
    /**
     * Columns made or read this session, the ones used longest ago going first once they pass {@link #CACHE_BYTES}.
     * At some 10 KB for a column of runs that is about half of one player's far view at the default detail; the rest
     * is read from the {@link FarStore}, or made again without one.
     */
    final Recent cache = new Recent(CACHE_BYTES);
    /** Keeps {@link Recent#shed} registered for as long as this server is alive. */
    @SuppressWarnings("unused")
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(this::shed);

    /** Memory is short: the real columns shrink, and the stand-ins, which can all be made again in moments, go. */
    private void shed() {
        cache.shed();
        // Null while this is being built: the hook is kept before the field below is set.
        if (MemoryPressure.high() && previewCache != null) previewCache.shed();
    }
    /** The columns kept on disk with the world (see {@link FarStore}), or null when they are not kept. */
    @Nullable private final FarStore store;
    /**
     * Whether far columns are kept on disk with the world. On in a released build; a development build, which has no
     * build number to tell its columns from the next one's, keeps them only with {@code -Dearthplatform.far.store=true}.
     */
    private static final String STORE = System.getProperty("earthplatform.far.store", "auto");
    /**
     * Columns that are only ground, water and cover (most of those at 8-block voxels and wider) are made, sent
     * and kept as vertical runs rather than filled voxel sections; the client meshes the runs as they are.
     */
    private static final boolean PACKETS = Boolean.parseBoolean(System.getProperty("earthplatform.far.surfacePackets", "true"));
    /** For checking: each column of runs is also made as sections and compared; one that differs is logged and sent as sections. */
    private static final boolean CHECK_PACKETS = Boolean.getBoolean("earthplatform.far.checkPackets");
    /** Most megabytes of far columns kept on disk per world; {@code -Dearthplatform.far.storeMb}, 0 for no limit. */
    private static final long STORE_BYTES = Math.max(0, Long.getLong("earthplatform.far.storeMb", 2048)) << 20;
    private static final long CACHE_BYTES = 96L << 20;

    /**
     * Immutable in-memory far column: retains the live {@link FarSurfacePacket} or {@link LevelChunkSection}s
     * for zero-copy singleplayer handoff via {@link LocalPipe}. The {@link CubePayloads.FarColumnData} bytes are kept
     * only once a remote player needs them; {@link FarStore} gets its own, which are not kept.
     */
    static final class Entry {
        final long key;
        final int bottom;
        final short[] drops;
        final boolean preview;
        @Nullable final FarSurfacePacket packet;
        @Nullable final LevelChunkSection[] sections;
        /** Roughly what the packet or the sections take in memory. */
        private final int directBytes;
        @Nullable private volatile CubePayloads.FarColumnData wire;
        /** What {@link Recent} counts this column as, 0 while it does not hold it; guarded by its stripe. */
        private int charged;

        private Entry(long key, int bottom, short[] drops, boolean preview,
                      @Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections,
                      @Nullable CubePayloads.FarColumnData wire) {
            this.key = key;
            this.bottom = bottom;
            this.drops = drops;
            this.preview = preview;
            this.packet = packet;
            this.sections = sections;
            this.wire = wire;
            this.directBytes = directBytes(packet, sections);
        }

        static Entry ofPacket(long key, int bottom, short[] drops, FarSurfacePacket packet, boolean preview) {
            return new Entry(key, bottom, drops, preview, packet, null, null);
        }

        static Entry ofSections(long key, int bottom, short[] drops, LevelChunkSection[] sections, boolean preview) {
            return new Entry(key, bottom, drops, preview, null, sections, null);
        }

        /** Keeps the wire form only if there is no other or {@code keepWire}: it is made again if a remote player asks. */
        static Entry fromWire(CubePayloads.FarColumnData wire, @Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections, boolean keepWire) {
            return new Entry(wire.key(), wire.bottom(), wire.drops(), wire.preview(), packet, sections,
                    keepWire || packet == null && sections == null ? wire : null);
        }

        private static int directBytes(@Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections) {
            // Its runs and offsets, and its own copy of the drops.
            if (packet != null) return packet.rawRuns().length * Long.BYTES + packet.rawOffsets().length * Integer.BYTES + DROPS_BYTES + 256;
            if (sections == null) return 0;
            int bytes = sections.length * Integer.BYTES;
            // The packed blocks and biomes, then the section's objects and palettes round them.
            for (LevelChunkSection s : sections) if (s != null) bytes += s.getSerializedSize() + 400;
            return bytes;
        }

        private static final int DROPS_BYTES = 256 * Short.BYTES;

        /** Roughly what is held in memory; it grows when the wire form is kept, and {@link FarServer#wire} tells {@link Recent}. */
        int size() {
            CubePayloads.FarColumnData w = wire;
            // The wire form's size counts the drops, which it shares.
            return directBytes + (w != null ? w.size() : DROPS_BYTES + 16);
        }

        boolean hasDirect() { return packet != null || sections != null; }

        LocalPipe.FarColumn toLocal() {
            return new LocalPipe.FarColumn(key, bottom, sections, drops, packet, preview, size());
        }

        long print() {
            if (hasDirect()) return FarPrints.ofDirect(bottom, packet, sections, drops);
            CubePayloads.FarColumnData w = wire;
            return w == null ? 0L : FarPrints.of(w);
        }

        boolean encoded() { return wire != null; }

        /** The wire form, encoded once and kept from then on. */
        CubePayloads.FarColumnData wire(IdMap<Holder<Biome>> biomeIds) {
            CubePayloads.FarColumnData ready = wire;
            if (ready != null) return ready;
            synchronized (this) { return wire = encode(biomeIds); }
        }

        /** The wire form, not kept if it was not already (synchronized so PalettedContainer.write never runs concurrently). */
        CubePayloads.FarColumnData encode(IdMap<Holder<Biome>> biomeIds) {
            synchronized (this) {
                CubePayloads.FarColumnData ready = wire;
                if (ready != null) return ready;
                if (packet != null) {
                    try {
                        byte[] encoded = packet.encode(biomeIds);
                        return new CubePayloads.FarColumnData(key, bottom, List.of(), drops, encoded, preview);
                    } catch (IOException tooLong) {
                        List<LevelChunkSection> materialized = packet.materialize(biomeIds);
                        List<byte[]> bytes = new ArrayList<>(materialized.size());
                        for (LevelChunkSection s : materialized) bytes.add(s == null ? EMPTY_BYTES : CubeCodec.sectionBytes(s));
                        return new CubePayloads.FarColumnData(key, bottom, bytes, drops, preview);
                    }
                }
                List<byte[]> bytes = new ArrayList<>(sections == null ? 0 : sections.length);
                if (sections != null) {
                    for (LevelChunkSection s : sections) bytes.add(s == null ? EMPTY_BYTES : CubeCodec.sectionBytes(s));
                }
                return new CubePayloads.FarColumnData(key, bottom, bytes, drops, preview);
            }
        }
    }

    /** Any thread. Finished columns sharded across 16 LRU stripes so far workers never contend on one lock. */
    static final class Recent {
        private static final int STRIPES = 16;
        private static final int STRIPE_MASK = STRIPES - 1;

        private final class Stripe {
            final java.util.LinkedHashMap<Long, Entry> columns = new java.util.LinkedHashMap<>(64, 0.75F, true);
            /** Always the sum of what the columns held are charged; only {@link #charge} changes it. */
            private long bytes;

            private void charge(Entry column, int size) {
                bytes += size - column.charged;
                column.charged = size;
            }

            synchronized Entry get(long key) { return columns.get(key); }

            synchronized void put(long key, Entry column, int epoch) {
                if (epochs.of(key) != epoch) return;
                Entry old = columns.put(key, column);
                if (old != null) charge(old, 0);
                charge(column, column.size());
                shed();
            }

            /** A column held may have changed size. */
            synchronized void recharge(Entry column) {
                if (column.charged == 0) return;
                charge(column, column.size());
                shed();
            }

            synchronized void shed() {
                long most = MemoryPressure.high() ? stripeBytes / 4 : stripeBytes;
                for (var it = columns.values().iterator(); bytes > most && columns.size() > 1; ) {
                    charge(it.next(), 0);
                    it.remove();
                }
            }

            synchronized void remove(long key) {
                epochs.bump(key);
                Entry old = columns.remove(key);
                if (old != null) charge(old, 0);
            }

            synchronized void clear() {
                for (Entry column : columns.values()) charge(column, 0);
                columns.clear();
            }

            synchronized void audit(long[] sums) {
                sums[0] += bytes;
                for (Entry column : columns.values()) {
                    sums[1] += column.charged;
                    sums[2] += column.size();
                }
            }

            synchronized boolean containsKey(long key) { return columns.containsKey(key); }
            synchronized int size() { return columns.size(); }
        }

        private final long stripeBytes;
        /** Kept here and not only by the {@link FarStore}, which level 0 and development builds go without. */
        private final FarStore.Epochs epochs = new FarStore.Epochs();
        private final Stripe[] stripes = new Stripe[STRIPES];

        Recent(long mostBytes) {
            stripeBytes = mostBytes / STRIPES;
            for (int i = 0; i < STRIPES; i++) stripes[i] = new Stripe();
        }

        private Stripe stripe(long key) { return stripes[(int) HashCommon.mix(key) & STRIPE_MASK]; }

        Entry get(long key) { return stripe(key).get(key); }
        /** To be read before the ground a column is made from, or the disk it is read from, and given to {@link #put}. */
        int epoch(long key) { return epochs.of(key); }
        /** Keeps a column, unless its key was taken out since {@code epoch} was read: its ground has changed since. */
        void put(long key, Entry column, int epoch) { stripe(key).put(key, column, epoch); }
        /** Counts a column by its size as it is now, if it is held. */
        void recharge(Entry column) { stripe(column.key).recharge(column); }
        /** Drops columns at once when memory runs short, rather than on the next one stored. */
        void shed() { for (Stripe s : stripes) s.shed(); }
        /** The ground under a column changed. */
        void remove(long key) { stripe(key).remove(key); }
        /** The ground may have changed anywhere. */
        void clear() {
            epochs.reset();
            for (Stripe s : stripes) s.clear();
        }
        /** For tests: the running total, the sum of what the columns held are charged, and the sum of their sizes now. */
        long[] audit() {
            long[] sums = new long[3];
            for (Stripe s : stripes) s.audit(sums);
            return sums;
        }
        boolean containsKey(long key) { return stripe(key).containsKey(key); }
        int size() {
            int total = 0;
            for (Stripe s : stripes) total += s.size();
            return total;
        }
    }

    // Quick stand-ins ----------------------------------------------------------------------------

    /**
     * Most quick stand-ins kept, and most one player may be waiting for: all eight levels hold some
     * 17,000 columns at the default detail and 37,000 at the sharpest normal setting.
     */
    private static final int PREVIEW_CACHE = 20480, PREVIEW_QUEUE = 40960;
    /**
     * Threads that make the stand-ins: more than the real columns' few at work, since a view's worth
     * is a few seconds of work in all and the real columns make way for it (see {@link FarWorkers#giveWay}).
     * Two cores are left to the game.
     */
    private static final int PREVIEW_WORKERS = Math.clamp(Integer.getInteger("earthplatform.far.previewThreads", previewWorkersFor(Runtime.getRuntime().availableProcessors(), WORKERS)), 1, 20);

    /**
     * Stand-in threads on a machine with {@code cores} processors and {@code workers} far workers, when
     * nothing sets it: the cores less two, at most eight, but never fewer than the far workers. A
     * clamp from the far workers up to eight threw on twenty or more cores, where there are more than
     * eight far workers.
     */
    public static int previewWorkersFor(int cores, int workers) { return Math.max(workers, Math.min(cores - 2, 8)); }
    /** Whether the real columns leave processors to stand-ins being made; {@code -Dearthplatform.far.giveWay=false} for comparing. */
    private static final boolean GIVE_WAY = !"false".equals(System.getProperty("earthplatform.far.giveWay"));
    /** Stand-ins being made and not waiting on data: the processors the real columns leave them (see {@link FarWorkers#giveWay}). */
    private final AtomicInteger previewsAtWork = new AtomicInteger();
    /** How far a player moves, in blocks, before the stand-ins' data is fetched round the new place. */
    private static final int PREVIEW_MOVE = 4 * Far.SIZE << Far.MAX_LEVEL;
    /** Whether this world's generator makes quick stand-ins for the coarsest levels (see {@link CubeGenerator#farPreviews}). */
    private final boolean previews;
    /** Whether this world's generator makes level 0's block-sized columns for zoomed views (see {@link CubeGenerator#farBlocks}). */
    private final boolean blocks;
    /**
     * Makes the stand-ins on a few low-priority threads of their own, never behind the real columns'
     * long queue: the ones players asked for first, in the order asked, then the ones made ahead of
     * an arrival.
     */
    private final java.util.concurrent.ThreadPoolExecutor previewWorkers = new java.util.concurrent.ThreadPoolExecutor(PREVIEW_WORKERS, PREVIEW_WORKERS, 30,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.PriorityBlockingQueue<>(), NamedThreads.numbered("Earth far stand-ins", Thread.NORM_PRIORITY - 1));
    private final java.util.concurrent.atomic.AtomicLong previewOrder = new java.util.concurrent.atomic.AtomicLong();
    private final RotatingCache<Long, Entry> previewCache = new RotatingCache<>(PREVIEW_CACHE);
    /** Stand-ins waiting or being made: true for one a player asked for, false for one only made ahead. */
    private final ConcurrentHashMap<Long, Boolean> previewMaking = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Entry> previewsMade = new ConcurrentLinkedQueue<>();
    private final AtomicInteger previewsSent = new AtomicInteger(), previewFailures = new AtomicInteger();
    private volatile long lastPreviewFailureLog;

    /** A stand-in to make: those asked for come before those made ahead, each in the order they came. */
    private final class PreviewJob implements Runnable, Comparable<PreviewJob> {
        final long key, order;
        PreviewJob(long key, boolean asked) {
            this.key = key;
            this.order = previewOrder.getAndIncrement() + (asked ? 0 : 1L << 50);
        }
        @Override public int compareTo(PreviewJob other) { return Long.compare(order, other.order); }
        @Override public void run() {
            if (closed || cache.containsKey(key) || previewCache.containsKey(key)) { previewMaking.remove(key); return; }
            // One waiting on data uses no processor: the real columns, which mostly wait on data over a new place, start meanwhile.
            io.earthplatform.geography.globe.DataWaits.watch(waiting -> previewsAtWork.addAndGet(waiting ? -1 : 1));
            previewsAtWork.incrementAndGet();
            try {
                FarColumn column = new FarColumn();
                generator.farPreview(Far.level(key), Far.x(key), Far.z(key), column);
                Entry data = column.sections.isEmpty() && column.packet != null
                        ? Entry.ofPacket(key, column.bottom, column.drops, column.packet, true)
                        : Entry.ofSections(key, column.bottom, column.drops, column.sections.toArray(LevelChunkSection[]::new), true);
                if (anyRemote()) data.wire(biomeIds);
                previewCache.put(key, data);
                previewsMade.add(data);
            } catch (RuntimeException failure) {
                // The real column comes all the same, and says so itself if its data cannot be had.
                if (closed) return;
                previewFailures.incrementAndGet();
                long now = System.currentTimeMillis();
                if (now - lastPreviewFailureLog > 10_000) {
                    lastPreviewFailureLog = now;
                    EarthPlatformMod.LOGGER.warn("Could not make the stand-in for far column {} ({} failures so far)", key, previewFailures.get(), failure);
                }
            } finally {
                previewsAtWork.decrementAndGet();
                io.earthplatform.geography.globe.DataWaits.watch(null);
                previewMaking.remove(key);
            }
        }
    }

    private void submitPreview(long key, boolean asked) {
        Boolean before = asked ? previewMaking.put(key, true) : previewMaking.putIfAbsent(key, false);
        // One made ahead that a player now asks for moves up the queue; its first place then finds it made.
        if (before == null || asked && !before) previewWorkers.execute(new PreviewJob(key, asked));
    }

    /**
     * Makes the stand-ins round a place ahead of a player arriving there, so they are ready to send
     * the moment the client asks: a travel knows where it lands seconds before it does.
     */
    public void warmPreviews(int bx, int bz) {
        if (closed || !previews) return;
        // The backdrop alone: the finer levels' stand-ins read far more, and fetched ahead they held up the landing itself.
        Far.around(bx, bz, Math.max(Far.PREVIEW_LEVEL, Far.BACKDROP_LEVEL), key -> {
            if (!cache.containsKey(key) && !previewCache.containsKey(key)) submitPreview(key, false);
        });
    }

    /** Whether the first real columns round a landing are made during the wait for it; {@code -Dearthplatform.far.warmGround=false} for comparing. */
    private static final boolean WARM_GROUND = !"false".equals(System.getProperty("earthplatform.far.warmGround"));
    /** The coarsest level whose real columns stand in for the finer ones (the client's {@code STAND_IN_LEVELS}). */
    private static final int GROUND_TOP = 6;

    /**
     * The real columns a client must hold before the ground at a place shows as more than the backdrop: the sixteen
     * level 6 columns under the coarsest column there, which that column waits for before it gives way, and at each
     * finer level the sixteen under the column two levels up, which let each level give way to the next down to
     * the finest at the place itself. Ninety-six columns, coarsest first.
     */
    static void ground(int bx, int bz, LongConsumer out) {
        for (int level = Math.min(GROUND_TOP, Far.MAX_LEVEL - 2); level >= Far.MIN_LEVEL; level--) {
            int x0 = Far.column(bx, level + 2) << 2, z0 = Far.column(bz, level + 2) << 2;
            for (int dz = 0; dz < 4; dz++) for (int dx = 0; dx < 4; dx++) out.accept(Far.key(level, x0 + dx, z0 + dz));
        }
    }

    /**
     * Makes the first real columns round a place (see {@link #ground}) ahead of a player landing there, on the far
     * workers, once the landing's own data is in: a second's work during a wait of several, where before the
     * client asked for them on landing and the ground stood as the backdrop's slab for two to three seconds.
     */
    public void warmGround(int bx, int bz) {
        if (closed || !WARM_GROUND) return;
        ground(bx, bz, key -> {
            if (cache.containsKey(key)) return;
            workers.execute(() -> {
                if (closed) return;
                try { make(key, true); }
                catch (RuntimeException | IOException | Error failure) { /* made when a player asks for it, and reported then */ }
            });
        });
    }

    /** Whether a player landing from a travel is sent the backdrop made ahead at once; {@code -Dearthplatform.far.pushBackdrop=false} for comparing. */
    private static final boolean PUSH_BACKDROP = !"false".equals(System.getProperty("earthplatform.far.pushBackdrop"));

    /**
     * Sends a player who has just landed at a place the backdrop stand-ins made ahead for it (see {@link
     * #warmPreviews}), without waiting to be asked: the client asks only once it has planned its new view, and
     * until the answer came the first second after a travel could be sky alone. Returns how many of the place's
     * columns were ready to go and how many there are, as {@code ready << 32 | all}.
     */
    public long sendWarmed(ServerPlayer player, int bx, int bz) {
        if (closed || !previews || !PUSH_BACKDROP) return 0;
        Session session = session(player);
        int[] counts = new int[2];
        Far.around(bx, bz, Math.max(Far.PREVIEW_LEVEL, Far.BACKDROP_LEVEL), key -> {
            counts[1]++;
            if (session.sent.contains(key)) return;
            Entry real = cache.get(key);
            if (real != null) {
                counts[0]++;
                if (session.queued.add(key)) session.outgoing.add(real);
                return;
            }
            Entry made = previewCache.get(key);
            if (made == null) return;
            counts[0]++;
            session.queue(made);
        });
        // And the first real ground made ahead (see warmGround), which the backdrop gives way to.
        if (WARM_GROUND) ground(bx, bz, key -> {
            counts[1]++;
            Entry real = cache.get(key);
            if (real == null || session.sent.contains(key)) return;
            counts[0]++;
            if (session.queued.add(key)) session.outgoing.add(real);
        });
        return (long) counts[0] << 32 | counts[1];
    }

    /**
     * Queues quick stand-ins for the coarsest levels' columns a player holds nothing for yet. Each is
     * sent as soon as it is made, ahead of the real columns, which the player asks for as before and
     * which replace them.
     */
    public void requestPreviews(ServerPlayer player, long[] keys) {
        if (closed || !previews) return;
        Session session = session(player);
        int bx = player.getBlockX(), bz = player.getBlockZ();
        boolean fine = false;
        for (long key : keys) if (Far.level(key) < Far.BACKDROP_LEVEL) { fine = true; break; }
        if (fine && (Math.abs(bx - session.preparedFineX) > PREVIEW_MOVE || Math.abs(bz - session.preparedFineZ) > PREVIEW_MOVE)) {
            session.preparedFineX = session.preparedX = bx;
            session.preparedFineZ = session.preparedZ = bz;
            net.minecraft.Util.ioPool().execute(() -> {
                try { generator.preparePreview(bx, bz); }
                catch (RuntimeException failure) { EarthPlatformMod.LOGGER.warn("Could not fetch the far stand-ins' data", failure); }
            });
        } else if (Math.abs(bx - session.preparedX) > PREVIEW_MOVE || Math.abs(bz - session.preparedZ) > PREVIEW_MOVE) {
            // The little they read, all at once, rather than piece by piece as the few threads making them come to it.
            session.preparedX = bx;
            session.preparedZ = bz;
            net.minecraft.Util.ioPool().execute(() -> {
                try { generator.preparePreview(bx, bz, Far.BACKDROP_LEVEL); }
                catch (RuntimeException failure) { EarthPlatformMod.LOGGER.warn("Could not fetch the far stand-ins' data", failure); }
            });
        }
        for (long key : keys) {
            // Round the player, or anywhere in reach for the few a zoomed view asks where it looks.
            if (!Far.valid(key) || !generator.farPreviews(Far.level(key)) || !Far.inReach(key, bx, bz) || session.sent.contains(key)) continue;
            Entry real = cache.get(key);
            if (real != null) {
                // The real column is at hand: it goes in the stand-in's place.
                if (session.queued.add(key)) session.outgoing.add(real);
                continue;
            }
            Entry made = previewCache.get(key);
            if (made != null) { session.queue(made); continue; }
            if (session.previewsWanted.size() >= PREVIEW_QUEUE) continue;
            session.previewsWanted.add(key);
            submitPreview(key, true);
        }
    }

    /** Stand-ins sent to players since the world opened. */
    public int previewsSent() { return previewsSent.get(); }
    /** What columns looked like, so an edited one remade the same is not sent again. */
    private final FarPrints prints = new FarPrints();
    private final ConcurrentLinkedQueue<Made> made = new ConcurrentLinkedQueue<>();
    private record Failed(@Nullable Session session, long key) {}
    /** Columns that could not be made, or were skipped as their player had moved away; only the owning session (or all if global) unqueues them. */
    private final ConcurrentLinkedQueue<Failed> failed = new ConcurrentLinkedQueue<>();
    /** Columns whose data could not be had, given back to be asked for again every few seconds. */
    private final ConcurrentLinkedQueue<Failed> missing = new ConcurrentLinkedQueue<>();
    private final AtomicInteger failures = new AtomicInteger(), skipped = new AtomicInteger(), unchanged = new AtomicInteger();
    private final AtomicInteger madeRuns = new AtomicInteger(), madeDense = new AtomicInteger(), wrongRuns = new AtomicInteger();
    private volatile long lastFailureLog;
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** Columns whose saved cubes changed and that players hold, to remake and push again. */
    private final LongOpenHashSet stale = new LongOpenHashSet();
    private int ticks;
    /** Set by {@link #close}; read by the far workers it interrupts. */
    private volatile boolean closed;

    /** A finished column for one player, or for everyone holding it when {@code player} is null. */
    private record Made(@Nullable UUID player, Entry column) {}

    /**
     * Whether the far workers make each player's waiting columns best first by that player's latest plan (see
     * {@link FarSchedule}), {@code -Dearthplatform.far.schedule=false} for the order they were asked in.
     */
    private static final boolean SCHEDULE = !"false".equals(System.getProperty("earthplatform.far.schedule"));
    /** The sessions whose waiting columns the far workers take from, in turn; and whose turn it is. */
    private volatile Session[] lanes = new Session[0];
    private final Runnable nextColumn = this::makeBest;
    private final java.util.concurrent.atomic.AtomicInteger turn = new java.util.concurrent.atomic.AtomicInteger();

    private static final class Session {
        final UUID id;
        Session(UUID id) { this.id = id; }
        /** Columns asked for and not yet taken by a far worker, best first; locked on itself. */
        final FarSchedule waiting = new FarSchedule();
        /** Its player is sent encoded columns: the far workers encode them, not the server's tick. */
        volatile boolean remote;
        /** Its player left the world: columns still queued for it are for nobody. */
        volatile boolean gone;
        final LongOpenHashSet queued = new LongOpenHashSet();
        final LongOpenHashSet sent = new LongOpenHashSet();
        final ArrayDeque<Entry> outgoing = new ArrayDeque<>();
        /** Quick stand-ins asked for and not made yet, and those ready to send, which go first. */
        final LongOpenHashSet previewsWanted = new LongOpenHashSet();
        final ArrayDeque<Entry> previews = new ArrayDeque<>();
        /** The keys of those ready to send, so one asked for again while it waits its turn goes once. */
        final LongOpenHashSet previewsQueued = new LongOpenHashSet();
        void queue(Entry standIn) { if (previewsQueued.add(standIn.key)) previews.add(standIn); }
        /** Where the stand-ins' data was last fetched round. */
        int preparedX = Integer.MIN_VALUE / 2, preparedZ = Integer.MIN_VALUE / 2, preparedFineX = Integer.MIN_VALUE / 2, preparedFineZ = Integer.MIN_VALUE / 2;
        /**
         * Columns queued that are farther off than the player's own levels reach (see {@link Far#near}),
         * which a zoomed view asked for where it looks; at most {@link FarServer#ZOOMED} at once.
         */
        final LongOpenHashSet zoomed = new LongOpenHashSet();
        void unqueue(long key) {
            queued.remove(key);
            zoomed.remove(key);
        }

        /** Where the player stands, so workers can skip columns asked for before the player moved far away. */
        volatile int bx, bz;
    }

    public FarServer(CubeGenerator generator, CubeStorage storage, CubeCodec codec, Registry<Biome> biomes) {
        this.generator = generator;
        this.storage = storage;
        this.codec = codec;
        this.biomes = biomes;
        this.biomeIds = biomes.asHolderIdMap();
        this.previews = generator.farPreviews(Far.MAX_LEVEL);
        this.blocks = generator.farBlocks();
        previewWorkers.allowCoreThreadTimeOut(true);
        this.builds = new FarBuilds(storage.directory().resolveSibling("builds"));
        this.store = openStore(storage.directory().resolveSibling("far"), generator, biomes);
        if (!builds.scanned()) {
            Thread scan = new Thread(this::scanOldSaves, "Earth far builds scan");
            scan.setDaemon(true);
            scan.setPriority(Thread.MIN_PRIORITY);
            scan.start();
        }
    }

    static String storeStamp(String version, String commit, CubeGenerator generator, String registries) {
        String mode = generator.farFingerprint();
        return version + "|" + commit + "|" + generator.id() + (mode.isEmpty() ? "" : "|" + mode) + "|" + registries;
    }

    @Nullable private static FarStore openStore(java.nio.file.Path directory, CubeGenerator generator, Registry<Biome> biomes) {
        String version = io.earthplatform.minecraft.diagnostics.BuildInfo.version(), commit = io.earthplatform.minecraft.diagnostics.BuildInfo.commit();
        boolean released = !version.equals("development") || !commit.equals("unknown");
        if (STORE.equals("false") || !released && !STORE.equals("true")) return null;
        return new FarStore(directory, storeStamp(version, commit, generator, registryPrint(biomes)),
                STORE_BYTES, EarthPlatformMod.LOGGER::info);
    }

    /**
     * What the kept columns' block state and biome ids mean, as {@code blocks=<print>/<count>,biomes=<print>/<count>}:
     * the names (and, for blocks, how many states each has) in id order. Kept columns hold those ids, so they are only
     * good for registries that give the same names the same ids; a mod added, removed or registering in another
     * order changes the print, as it must. The two halves are told apart so a log can say which one changed
     * (see {@link FarStore}); the print is the same on every boot of the same mods.
     */
    static String registryPrint(Registry<Biome> biomes) {
        long blocks = Block.BLOCK_STATE_REGISTRY.size();
        int blockCount = 0;
        for (Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
            blocks = blocks * 1_000_003L + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).hashCode();
            blocks = blocks * 31 + block.getStateDefinition().getPossibleStates().size();
            blockCount++;
        }
        long biomeHash = 0;
        int biomeCount = 0;
        for (Biome biome : biomes) {
            biomeHash = biomeHash * 1_000_003L + String.valueOf(biomes.getKey(biome)).hashCode();
            biomeCount++;
        }
        return "blocks=" + Long.toHexString(blocks) + "/" + blockCount + ",biomes=" + Long.toHexString(biomeHash) + "/" + biomeCount;
    }

    /** A column as {@link FarStore} keeps it: everything but its key. */
    static byte[] stored(CubePayloads.FarColumnData column) {
        int size = 8 + 512 + column.packet().length;
        for (byte[] section : column.sections()) size += 4 + section.length;
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(size);
        // A column of runs is told from one of sections by a count no column of sections has.
        if (column.compact()) out.putInt(column.bottom()).putInt(-column.packet().length).put(column.packet());
        else {
            out.putInt(column.bottom()).putInt(column.sections().size());
            for (byte[] section : column.sections()) out.putInt(section.length).put(section);
        }
        for (short drop : column.drops()) out.putShort(drop);
        return out.array();
    }

    /** The column {@link #stored} wrote for a key; fails on bytes it did not write. */
    static CubePayloads.FarColumnData stored(long key, byte[] bytes) {
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(bytes);
        int bottom = in.getInt(), count = in.getInt();
        if (count < -FarSurfacePacket.MAX_BYTES || count > Far.MAX_SECTIONS) throw new IllegalArgumentException("Far column of " + count + " sections");
        byte[] packet = new byte[Math.max(0, -count)];
        in.get(packet);
        List<byte[]> sections = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            byte[] section = new byte[in.getInt()];
            in.get(section);
            sections.add(section);
        }
        short[] drops = new short[256];
        for (int i = 0; i < 256; i++) drops[i] = in.getShort();
        if (in.hasRemaining()) throw new IllegalArgumentException("Far column with bytes left over");
        return new CubePayloads.FarColumnData(key, bottom, sections, drops, packet);
    }

    /** Far columns a player asked for that have not been sent yet: its own terrain is still on its way. */
    public int waiting(UUID player) {
        Session session = sessions.get(player);
        return session == null ? 0 : session.queued.size();
    }

    /** The most columns a player's zoomed view can have queued past its own levels (see {@link Session#zoomed}). */
    private static final int ZOOMED = 4096;

    /**
     * The most columns one player can have asked for and not yet been sent. A client keeps a few hundred outstanding
     * (see {@code earthplatform.far.inFlight}); without a limit a changed client could queue every column within
     * {@link Far#SLACK} of it at every level, over a million, and keep the far workers busy for hours. What is asked
     * past the limit is dropped, and a client asks again for what never comes.
     */
    static final int QUEUED = 4096;

    /** Whether a player with {@code queued} columns waiting may queue another. */
    static boolean mayQueue(int queued) { return queued < QUEUED; }

    /** Queues the columns a player asked for; ones outside that player's squares are ignored, but for a zoomed view's few. */
    public void request(ServerPlayer player, long[] keys) {
        if (closed) return;
        UUID id = player.getUUID();
        Session session = session(player);
        int bx = player.getBlockX(), bz = player.getBlockZ();
        session.bx = bx;
        session.bz = bz;
        // A request of no columns says the client has planned again: what it asks for next comes before all that waits.
        if (keys.length == 0) {
            if (SCHEDULE) synchronized (session.waiting) { session.waiting.again(); }
            return;
        }
        for (long key : keys) {
            if (!Far.valid(key)) continue;
            if (session.queued.contains(key)) {
                if (SCHEDULE) synchronized (session.waiting) {
                    if (session.waiting.waits(key)) session.waiting.put(key, session.zoomed.contains(key));
                }
                continue;
            }
            if (!mayQueue(session.queued.size())) { if (SCHEDULE) continue; else break; }
            if (Far.level(key) < Far.MIN_LEVEL && !blocks) continue;
            boolean zoomed = !Far.near(key, bx, bz);
            if (zoomed) {
                if (session.zoomed.size() >= ZOOMED || !Far.inReach(key, bx, bz)) continue;
                session.zoomed.add(key);
            }
            session.queued.add(key);
            Entry cached = cache.get(key);
            // One not encoded yet goes by a far worker for a remote player, which encodes it.
            if (cached != null && (!session.remote || cached.encoded())) session.outgoing.add(cached);
            else if (SCHEDULE) {
                synchronized (session.waiting) { session.waiting.put(key, zoomed); }
                workers.execute(nextColumn);
            }
            else submit(id, session, key, zoomed);
        }
    }

    /** Makes the column that is wanted most now, of all that wait: each player's best in turn. */
    private void makeBest() {
        Session[] all = lanes;
        if (all.length == 0) return;
        int first = Math.floorMod(turn.getAndIncrement(), all.length);
        for (int i = 0; i < all.length; i++) {
            Session session = all[(first + i) % all.length];
            if (session.gone) continue;
            long key;
            boolean zoomed;
            synchronized (session.waiting) {
                key = session.waiting.take();
                zoomed = session.waiting.zoomedTaken();
            }
            if (key == FarSchedule.NONE) continue;
            make(session.id, session, key, zoomed);
            return;
        }
        // Its column was for a player who has left.
        skipped.incrementAndGet();
    }

    /** A player's session, started on its first request with word of the Earth's scale and whether stand-ins are to be had. */
    private Session session(ServerPlayer player) {
        Session session = sessions.get(player.getUUID());
        if (session == null) {
            sessions.put(player.getUUID(), session = new Session(player.getUUID()));
            session.remote = !LocalPipe.isLocal(player, player.serverLevel().dimension());
            Session[] updated = java.util.Arrays.copyOf(lanes, lanes.length + 1);
            updated[updated.length - 1] = session;
            lanes = updated;
            if (generator instanceof EarthGenerator earth) Platform.INSTANCE.sendToPlayer(player, new CubePayloads.EarthScale(earth.grid().metresPerBlock(), previews, earth.grid().id()));
        }
        return session;
    }

    /** Any thread. Whether any player here is sent encoded columns. */
    private boolean anyRemote() {
        for (Session session : lanes) if (session.remote) return true;
        return false;
    }

    /** Whether cubes near players are waiting to be made; far columns then run no more than {@link #WORKERS} at once. */
    public void nearWaiting(boolean waiting) { workers.hold(waiting); }

    private void submit(@Nullable UUID player, @Nullable Session session, long key) { submit(player, session, key, false); }

    /** {@code zoomed} for a column a zoomed view asked for, which is made while the player stays within its reach. */
    private void submit(@Nullable UUID player, @Nullable Session session, long key, boolean zoomed) {
        workers.execute(() -> make(player, session, key, zoomed));
    }

    private void make(@Nullable UUID player, @Nullable Session session, long key, boolean zoomed) {
        {
            if (session != null && session.gone) { skipped.incrementAndGet(); return; }
            // After a teleport the old place's columns can be thousands deep in the queue: skip them.
            if (session != null && !(zoomed ? Far.inReach(key, session.bx, session.bz) : Far.near(key, session.bx, session.bz))) {
                skipped.incrementAndGet();
                failed.add(new Failed(session, key));
                return;
            }
            long start = System.nanoTime();
            try {
                Entry column = make(key, player != null, session != null ? session.remote : anyRemote());
                // Most saved edits (grass spreading, a placed torch) change nothing at a voxel's size.
                if (player != null || !prints.remadeSame(key)) made.add(new Made(player, column));
                else unchanged.incrementAndGet();
                Timings.FAR_MAKE.since(start);
            }
            catch (RuntimeException | IOException | Error failure) {
                // An Error as well (out of memory, a mod class failing to link): uncaught, the column stayed queued
                // for its player for good, and enough of them stopped that player's far terrain.
                // Closing the world interrupts columns still being made: nothing failed, so nothing to retry or report.
                if (closed) return;
                // Missing data is asked for again a few seconds on, not at once: with a data server down it fails at once again.
                if (failure instanceof MissingTerrainException) missing.add(new Failed(session, key));
                else failed.add(new Failed(session, key));
                failures.incrementAndGet();
                PerfFailures.record(PerfFailures.Stage.FAR_GENERATION,failure);
                long now = System.currentTimeMillis();
                if (now - lastFailureLog > 10_000) {
                    lastFailureLog = now;
                    EarthPlatformMod.LOGGER.warn("Could not make far column {} ({} failures so far)", key, failures.get(), failure);
                }
            }
        }
    }

    /** A saved cube changed: its columns at the levels that can show it get remade for everyone holding them. */
    public void edited(int cubeX, int cubeZ) {
        markColumnEdited(cubeX, cubeZ);
        for (int level = Far.FINEST_LEVEL; level <= Far.EDIT_LEVELS; level++) {
            long key = Far.key(level, cubeX >> level, cubeZ >> level);
            notePreEditPrint(key);
            forget(key);
            prints.edited(key);
            stale.add(key);
        }
    }

    private void markColumnEdited(int cubeX, int cubeZ) {
        long col = CubeKey.column(cubeX, cubeZ);
        editIndexLock.writeLock().lock();
        try {
            editedCubeColumns.add(col);
            anyEditedColumns = true;
            cleanCubeColumns.remove(col);
        } finally {
            editIndexLock.writeLock().unlock();
        }
    }

    private void notePreEditPrint(long key) {
        Entry prev = cache.get(key);
        if (prev != null) prints.made(key, prev.print());
    }

    /** A damaged save file was set aside: what was built there is gone from the ground, so from the far columns kept too. */
    public void savesLost() {
        editIndexLock.writeLock().lock();
        try {
            editedCubeColumns.clear();
            anyEditedColumns = false;
            cleanCubeColumns.clear();
        } finally {
            editIndexLock.writeLock().unlock();
        }
        if (store != null) store.empty();
        cache.clear();
    }

    /** The ground under a column changed: it is made again when next wanted, not taken from memory or the disk. */
    private void forget(long key) {
        // The store first: a column read from it after the cache's epoch moved on would pass for a new one.
        if (store != null && Far.level(key) >= Far.MIN_LEVEL) store.remove(key);
        cache.remove(key);
    }

    /** A column's wire form, encoded on first use, which changes what the cache counts it as. */
    CubePayloads.FarColumnData wire(Entry entry) {
        boolean first = !entry.encoded();
        CubePayloads.FarColumnData wire = entry.wire(biomeIds);
        if (first) cache.recharge(entry);
        return wire;
    }

    private Entry make(long key, boolean useCache) throws IOException { return make(key, useCache, anyRemote()); }

    /** {@code remote} if it is to be sent encoded, which is then done here rather than on the server's tick. */
    Entry make(long key, boolean useCache, boolean remote) throws IOException {
        if (useCache) {
            Entry cached = cache.get(key);
            if (cached != null) {
                if (remote) wire(cached);
                return cached;
            }
            Entry kept = kept(key, remote);
            if (kept != null) return kept;
        }
        int level = Far.level(key);
        boolean disk = store != null && level >= Far.MIN_LEVEL;
        // Read before the ground is: a column whose ground changes while it is made is then not kept.
        int epoch = disk ? store.epoch(key) : 0, cacheEpoch = cache.epoch(key);
        FarColumn column = new FarColumn();
        if (PACKETS) generator.farColumnCompact(level, Far.x(key), Far.z(key), column);
        else generator.farColumn(level, Far.x(key), Far.z(key), column);
        FarSurfacePacket runs = column.sections.isEmpty() && column.packet != null ? runs(level, Far.x(key), Far.z(key), column) : null;
        Entry data;
        if (runs != null) {
            data = Entry.ofPacket(key, column.bottom, column.drops, runs, false);
        } else {
            if (level <= Far.EDIT_LEVELS) foldSavedCubes(level, Far.x(key), Far.z(key), column);
            else foldBuilds(level, Far.x(key), Far.z(key), column);
            data = Entry.ofSections(key, column.bottom, column.drops, column.sections.toArray(LevelChunkSection[]::new), false);
        }
        (runs != null ? madeRuns : madeDense).incrementAndGet();
        if (prints.isPending(key)) prints.made(key, data.print());
        if (remote) data.wire(biomeIds);
        cache.put(key, data, cacheEpoch);
        previewCache.remove(key); // the real column is here: its stand-in is not asked for again
        if (disk) {
            store.put(key, epoch, stored(data.encode(biomeIds)));
        }
        return data;
    }

    /** Ensures all cube columns in {@code [minX, maxX] x [minZ, maxZ]} are indexed against {@link #storage}. */
    private void scanEditBox(int minX, int maxX, int minZ, int maxZ) throws IOException {
        LongOpenHashSet foundEdited = null;
        for (long cube : storage.savedIn(minX, maxX, minZ, maxZ)) {
            CompoundTag tag = storage.read(cube);
            if (tag != null && !tag.getBoolean(CubeCodec.UNTOUCHED)) {
                if (foundEdited == null) foundEdited = new LongOpenHashSet();
                foundEdited.add(CubeKey.column(CubeKey.x(cube), CubeKey.z(cube)));
            }
        }
        editIndexLock.writeLock().lock();
        try {
            if (cleanCubeColumns.size() > CLEAN_CACHE_MAX) cleanCubeColumns.clear();
            if (foundEdited != null) {
                for (LongIterator it = foundEdited.iterator(); it.hasNext(); ) {
                    long col = it.nextLong();
                    editedCubeColumns.add(col);
                    cleanCubeColumns.remove(col);
                }
                anyEditedColumns = true;
            }
            for (int cz = minZ; cz <= maxZ; cz++) {
                for (int cx = minX; cx <= maxX; cx++) {
                    long col = CubeKey.column(cx, cz);
                    if (!editedCubeColumns.contains(col)) cleanCubeColumns.add(col);
                }
            }
        } finally {
            editIndexLock.writeLock().unlock();
        }
    }

    /**
     * A column its generator left as runs alone, kept directly without encoding; or null once it has been filled into
     * sections instead, because something built stands in it or (see {@link #CHECK_PACKETS}) the runs came out wrong.
     */
    @Nullable private FarSurfacePacket runs(int level, int columnX, int columnZ, FarColumn column) throws IOException {
        FarSurfacePacket packet = column.packet;
        boolean built = level <= Far.EDIT_LEVELS ? edited(level, columnX, columnZ) : !builds.in(columnX << level,
                (columnX << level) + (1 << level) - 1, columnZ << level, (columnZ << level) + (1 << level) - 1).isEmpty();
        if (!built) return !CHECK_PACKETS || sameAsDense(level, columnX, columnZ, column) ? packet : null;
        column.sections.addAll(packet.materialize(biomeIds));
        return null;
    }

    /** Whether a saved cube that is no longer as generated stands over a column, so the column must show it. */
    private boolean edited(int level, int columnX, int columnZ) throws IOException {
        int cubes = 1 << level, minX = columnX * cubes, minZ = columnZ * cubes;
        int maxX = minX + cubes - 1, maxZ = minZ + cubes - 1;
        if (!storage.hasAnySavedIn(minX, maxX, minZ, maxZ)) {
            if (!anyEditedColumns) return false;
            editIndexLock.readLock().lock();
            try {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    for (int cx = minX; cx <= maxX; cx++) {
                        if (editedCubeColumns.contains(CubeKey.column(cx, cz))) return true;
                    }
                }
            } finally {
                editIndexLock.readLock().unlock();
            }
            return false;
        }
        boolean allKnown = true;
        editIndexLock.readLock().lock();
        try {
            for (int cz = minZ; cz <= maxZ; cz++) {
                for (int cx = minX; cx <= maxX; cx++) {
                    long col = CubeKey.column(cx, cz);
                    if (editedCubeColumns.contains(col)) return true;
                    if (allKnown && !cleanCubeColumns.contains(col)) allKnown = false;
                }
            }
        } finally {
            editIndexLock.readLock().unlock();
        }
        if (allKnown) return false;
        scanEditBox(minX, maxX, minZ, maxZ);
        editIndexLock.readLock().lock();
        try {
            for (int cz = minZ; cz <= maxZ; cz++) {
                for (int cx = minX; cx <= maxX; cx++) {
                    if (editedCubeColumns.contains(CubeKey.column(cx, cz))) return true;
                }
            }
        } finally {
            editIndexLock.readLock().unlock();
        }
        return false;
    }

    /** The check behind {@code far.checkPackets}: the same column made the long way, compared voxel for voxel. */
    private boolean sameAsDense(int level, int columnX, int columnZ, FarColumn column) {
        FarColumn dense = new FarColumn();
        generator.farColumn(level, columnX, columnZ, dense);
        List<LevelChunkSection> filled = column.packet.materialize(biomeIds);
        boolean same = dense.bottom == column.bottom && java.util.Arrays.equals(dense.drops, column.drops) && dense.sections.size() == filled.size();
        for (int i = 0; same && i < filled.size(); i++) {
            LevelChunkSection a = dense.sections.get(i), b = filled.get(i);
            boolean emptyA = a == null || a.hasOnlyAir(), emptyB = b == null || b.hasOnlyAir();
            same = emptyA == emptyB;
            if (!same || emptyA) continue;
            // Fine terrain and tree sections may insert identical states in different palette order.
            for (int j = 0; same && j < 4096; j++)
                same = a.getBlockState(j & 15, j >> 8, j >> 4 & 15) == b.getBlockState(j & 15, j >> 8, j >> 4 & 15);
            for (int j = 0; same && j < 64; j++)
                same = a.getBiomes().get(j & 3, j >> 4, j >> 2 & 3).equals(b.getBiomes().get(j & 3, j >> 4, j >> 2 & 3));
        }
        if (!same) {
            if (wrongRuns.getAndIncrement() < 20)
                EarthPlatformMod.LOGGER.warn("Far column level {} at {}, {} came out differently as runs; sent as sections", level, columnX, columnZ);
            column.bottom = dense.bottom;
            System.arraycopy(dense.drops, 0, column.drops, 0, 256);
            column.packet = null;
            column.sections.addAll(dense.sections);
        }
        return same;
    }

    /** The column kept on disk for a key, or null; one that can't be read back is made again. */
    @Nullable private Entry kept(long key, boolean remote) {
        if (store == null || Far.level(key) < Far.MIN_LEVEL) return null;
        int cacheEpoch = cache.epoch(key);
        byte[] bytes = store.get(key);
        if (bytes == null) return null;
        CubePayloads.FarColumnData wire;
        FarSurfacePacket packet = null;
        LevelChunkSection[] sections = null;
        try {
            wire = stored(key, bytes);
            // Unpack in parallel on this far worker thread when a local client is attached so warm disk hits stay zero-copy.
            if (LocalPipe.hasLocalClient()) {
                if (wire.compact()) {
                    packet = FarSurfacePacket.decode(wire.packet(), biomeIds);
                    if (packet.level() != Far.level(key)) {
                        store.remove(key);
                        return null;
                    }
                } else {
                    sections = new LevelChunkSection[wire.sections().size()];
                    for (int i = 0; i < sections.length; i++) {
                        byte[] sb = wire.sections().get(i);
                        if (sb.length > 0) sections[i] = CubeCodec.readSection(sb, biomes);
                    }
                }
            }
        } catch (IOException | RuntimeException damaged) {
            store.remove(key);
            return null;
        }
        Entry data = Entry.fromWire(wire, packet, sections, remote);
        if (prints.isPending(key)) prints.made(key, data.print());
        cache.put(key, data, cacheEpoch);
        previewCache.remove(key); // the real column is here: its stand-in is not asked for again
        return data;
    }

    // Saved cubes --------------------------------------------------------------------------------

    /**
     * Overwrites the voxels each saved cube covers with that cube's own blocks, downsampled. At level 0 the voxels
     * are blocks: each takes the saved block as it is, water and air too, so a pond filled or drained shows, and a
     * waterlogged block stays one; the voxel columns' drops then follow the ground and water as they now stand.
     */
    private void foldSavedCubes(int level, int columnX, int columnZ, FarColumn column) throws IOException {
        if (!edited(level, columnX, columnZ)) return;
        int perCube = 16 >> level, cubes = 1 << level;
        boolean blocks = level == Far.FINEST_LEVEL, folded = false;
        int minX = columnX * cubes, minZ = columnZ * cubes;
        for (long key : storage.savedIn(minX, minX + cubes - 1, minZ, minZ + cubes - 1)) {
            CompoundTag tag = storage.read(key);
            // Cubes saved just as generated already match the far terrain made from the generator.
            if (tag == null || tag.getBoolean(CubeCodec.UNTOUCHED)) continue;
            LevelChunkSection cube = generator.savedForFar(codec.read(tag).section(), CubeKey.x(key), CubeKey.y(key), CubeKey.z(key));
            int voxelY = (CubeKey.y(key) * 16) >> level, sectionIndex = (voxelY >> 4) - column.bottom;
            // Edits below the column's ground are out of sight from afar.
            if (sectionIndex < 0 || sectionIndex >= Far.MAX_SECTIONS) continue;
            LevelChunkSection target = section(column, sectionIndex);
            folded = true;
            int baseX = (CubeKey.x(key) - minX) * perCube, baseY = voxelY & 15, baseZ = (CubeKey.z(key) - minZ) * perCube;
            for (int y = 0; y < perCube; y++) for (int z = 0; z < perCube; z++) for (int x = 0; x < perCube; x++) {
                BlockState state = blocks ? blockVoxel(cube.getBlockState(x, y, z)) : downsample(cube, x << level, y << level, z << level, 1 << level);
                BlockState here = target.getBlockState(baseX + x, baseY + y, baseZ + z);
                if (blocks) {
                    if (here != state) target.setBlockState(baseX + x, baseY + y, baseZ + z, state, false);
                    continue;
                }
                // The generated voxels are lowered by their column's drop so the water meets its real
                // height, and a cube's own rows are not: swapping water and air between the two raised
                // the water over every saved cube into a lighter patch with a stepped outline. Edits that
                // matter from afar are to solid ground, so water and air keep the generated shape.
                if (here != state && !(waterOrAir(here) && waterOrAir(state))) target.setBlockState(baseX + x, baseY + y, baseZ + z, state, false);
            }
        }
        for (int i = 0; i < column.sections.size(); i++) {
            LevelChunkSection section = column.sections.get(i);
            if (section == null) continue;
            section.recalcBlockCounts();
            if (section.hasOnlyAir()) column.sections.set(i, null);
        }
        if (blocks && folded) blockDrops(column);
    }

    /**
     * A saved block as a level 0 voxel: itself, but water of any level, flowing or falling, is a full water voxel.
     * A far water voxel's level is the share of it filled (see {@link Far#fill}), not vanilla's flow, which read
     * falling water (level 8) as half full and left gaps down every waterfall. Waterlogged blocks stay as they are.
     */
    static BlockState blockVoxel(BlockState saved) {
        return saved.getBlock() == net.minecraft.world.level.block.Blocks.WATER ? net.minecraft.world.level.block.Blocks.WATER.defaultBlockState() : saved;
    }

    /**
     * A level 0 column's drops from its blocks: none under ground or a block on top, and under water the ninth of a
     * block that a still water block's surface stands below its top, as the near water is drawn (see {@link Far#WATER_SURFACE}).
     */
    static void blockDrops(FarColumn column) {
        short water = (short) Math.round((1 - Far.WATER_SURFACE) * Far.DROP_UNIT);
        for (int cell = 0; cell < 256; cell++) {
            int x = cell & 15, z = cell >> 4;
            BlockState top = null;
            for (int si = column.sections.size() - 1; si >= 0 && top == null; si--) {
                LevelChunkSection section = column.sections.get(si);
                if (section == null || section.hasOnlyAir()) continue;
                for (int y = 15; y >= 0; y--) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (!state.isAir()) { top = state; break; }
                }
            }
            column.drops[cell] = top != null && top.getBlock() == net.minecraft.world.level.block.Blocks.WATER ? water : 0;
        }
    }

    /** Stands the summarized builds under a coarse column on its ground. */
    private void foldBuilds(int level, int columnX, int columnZ, FarColumn column) {
        int cubes = 1 << level, minX = columnX * cubes, minZ = columnZ * cubes;
        var found = builds.in(minX, minX + cubes - 1, minZ, minZ + cubes - 1);
        if (found.isEmpty()) return;
        if (FarBuilds.fold(level, columnX, columnZ, found, column, this::section) > 0) builtColumns.incrementAndGet(level - Far.EDIT_LEVELS - 1);
        for (int i = 0; i < column.sections.size(); i++) {
            LevelChunkSection section = column.sections.get(i);
            if (section != null) section.recalcBlockCounts();
        }
    }

    // Builds -------------------------------------------------------------------------------------

    /**
     * An edited cube was saved: its build is summarized in the background, and the coarse columns
     * over it are remade if that changed. {@code states} must be the caller's own copy.
     */
    public void summarize(long cubeKey, PalettedContainer<BlockState> states) {
        if (closed) return;
        summarized.add(cubeKey);
        summarizer.execute(() -> {
            try {
                int x = CubeKey.x(cubeKey), y = CubeKey.y(cubeKey), z = CubeKey.z(cubeKey);
                if (builds.put(cubeKey, FarBuilds.summarize(states, x, y, z, generator::surfaceY))) rebuilt.add(cubeKey);
            } catch (RuntimeException failure) {
                EarthPlatformMod.LOGGER.warn("Could not summarize the build in cube {}", CubeKey.toString(cubeKey), failure);
            }
        });
    }

    /** Reads the builds in every edited cube saved before summaries were kept. */
    private void scanOldSaves() {
        long start = System.nanoTime();
        int[] counts = new int[2];
        try {
            storage.forEachSaved((cubeKey, tag) -> {
                if (closed) throw new java.util.concurrent.CancellationException();
                if (tag.getBoolean(CubeCodec.UNTOUCHED) || summarized.contains(cubeKey)) return;
                markColumnEdited(CubeKey.x(cubeKey), CubeKey.z(cubeKey));
                counts[0]++;
                FarBuilds.Summary summary = FarBuilds.summarize(codec.read(tag).section().getStates(),
                        CubeKey.x(cubeKey), CubeKey.y(cubeKey), CubeKey.z(cubeKey), generator::surfaceY);
                if (summary == null) return;
                // Decode off the summary worker, but install on it: a live save may have replaced or
                // demolished this build while the scan was reading it. The check and the put must be
                // ordered with live summaries, including a null summary which removes an old build.
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    if (closed) throw new java.util.concurrent.CancellationException();
                    if (!summarized.contains(cubeKey) && builds.putIfAbsent(cubeKey, summary)) {
                        counts[1]++;
                        rebuilt.add(cubeKey);
                    }
                }, summarizer).join();
            });
            builds.flush();
            builds.markScanned();
            if (counts[0] > 0) EarthPlatformMod.LOGGER.info("Far terrain: read {} builds in {} edited cubes saved before, in {} ms",
                    counts[1], counts[0], (System.nanoTime() - start) / 1_000_000);
        } catch (java.util.concurrent.CancellationException stopped) {
            // The world closed first; the next opening reads them again.
        } catch (IOException | RuntimeException failure) {
            if (!closed) EarthPlatformMod.LOGGER.warn("Could not read the builds of older saves for far terrain", failure);
        }
    }

    /** Writes the build summaries that changed. */
    public void flush() { if (!closed) summarizer.execute(builds::flush); }

    private static boolean waterOrAir(BlockState state) { return state.isAir() || state.getBlock() == Blocks.WATER; }

    private LevelChunkSection section(FarColumn column, int index) {
        while (column.sections.size() <= index) column.sections.add(null);
        LevelChunkSection section = column.sections.get(index);
        if (section != null) return section;
        Holder<Biome> biome = null;
        for (LevelChunkSection other : column.sections) if (other != null) { biome = other.getBiomes().get(2, 2, 2); break; }
        if (biome == null) biome = biomeIds.byIdOrThrow(0);
        section = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                new PalettedContainer<>(biomeIds, biome, PalettedContainer.Strategy.SECTION_BIOMES));
        column.sections.set(index, section);
        return section;
    }

    /**
     * The block standing for a size^3 box of a cube: the most common of the dry blocks seen from
     * above once a quarter of the box is unsubmerged solid ground/builds, else water up to the
     * highest water in it, else air. Solid seabed blocks sitting beneath water in the same box
     * never count toward the dry solid threshold, so shallow water (1..11 blocks deep) downsamples
     * to water instead of turning into dry sand/stone land.
     */
    static BlockState downsample(LevelChunkSection cube, int x0, int y0, int z0, int size) {
        int drySolid = 0, water = -1;
        Map<BlockState, Integer> seenDry = new IdentityHashMap<>();
        for (int z = z0; z < z0 + size; z++) for (int x = x0; x < x0 + size; x++) {
            boolean topDry = true, submerged = false;
            for (int y = y0 + size - 1; y >= y0; y--) {
                BlockState state = cube.getBlockState(x, y, z);
                if (state.isAir()) continue;
                // Plants and waterlogged blocks under water read as water from afar.
                var fluid = state.getFluidState();
                boolean isWater = !fluid.isEmpty() && (fluid.is(net.minecraft.world.level.material.Fluids.WATER)
                        || fluid.is(net.minecraft.world.level.material.Fluids.FLOWING_WATER)
                        || fluid.is(FluidTags.WATER));
                if (isWater) {
                    water = Math.max(water, y);
                    submerged = true;
                } else if (!submerged) {
                    drySolid++;
                    if (topDry) { seenDry.merge(state, 1, Integer::sum); topDry = false; }
                }
            }
        }
        if (drySolid * 4 < size * size * size) {
            if (water < 0) return AIR;
            BlockState filled = Far.water(water - y0 + Far.WATER_SURFACE, size);
            return filled == null ? Far.water(size / 16.0F, size) : filled;
        }
        BlockState best = AIR;
        int most = 0;
        for (var entry : seenDry.entrySet()) if (entry.getValue() > most) { most = entry.getValue(); best = entry.getKey(); }
        return best;
    }

    // Sending ------------------------------------------------------------------------------------

    /** Sends finished columns, a few per player per tick, remakes edited ones and forgets players who left. */
    public void tick(Iterable<ServerPlayer> players) {
        ticks++;
        for (Failed item; (item = failed.poll()) != null; ) {
            if (item.session != null) item.session.unqueue(item.key);
            else for (Session session : sessions.values()) session.unqueue(item.key);
        }
        if (ticks % 100 == 0) {
            for (Failed item; (item = missing.poll()) != null; ) {
                if (item.session != null) item.session.unqueue(item.key);
                else for (Session session : sessions.values()) session.unqueue(item.key);
            }
        }
        for (Long cube; (cube = rebuilt.poll()) != null; ) {
            int cubeX = CubeKey.x(cube), cubeZ = CubeKey.z(cube);
            for (int level = Far.EDIT_LEVELS + 1; level <= Far.MAX_LEVEL; level++) {
                long key = Far.key(level, cubeX >> level, cubeZ >> level);
                notePreEditPrint(key);
                forget(key);
                prints.edited(key);
                stale.add(key);
            }
        }
        workers.giveWay(GIVE_WAY ? previewsAtWork.get() : 0);
        for (Entry standIn; (standIn = previewsMade.poll()) != null; )
            for (Session session : sessions.values()) if (session.previewsWanted.remove(standIn.key)) session.queue(standIn);
        for (Made done; (done = made.poll()) != null; ) {
            if (done.player != null) {
                Session session = sessions.get(done.player);
                if (session != null) session.outgoing.add(done.column);
                continue;
            }
            for (Session session : sessions.values()) if (session.sent.contains(done.column.key)) session.outgoing.add(done.column);
        }
        if (!stale.isEmpty()) {
            for (LongIterator it = stale.iterator(); it.hasNext(); ) {
                long key = it.nextLong();
                boolean held = false;
                for (Session session : sessions.values()) held |= session.sent.contains(key);
                if (held) submit(null, null, key);
                else prints.dropped(key);
            }
            stale.clear();
        }
        Set<UUID> present = new HashSet<>();
        for (ServerPlayer player : players) {
            present.add(player.getUUID());
            Session session = sessions.get(player.getUUID());
            if (session == null) continue;
            session.bx = player.getBlockX();
            session.bz = player.getBlockZ();
            ResourceKey<Level> dimension = player.serverLevel().dimension();
            boolean local = LocalPipe.isLocal(player, dimension);
            session.remote = !local;
            int previewLimit = local ? LOCAL_PREVIEWS_PER_TICK : PREVIEWS_PER_TICK;
            int sendLimit = local ? LOCAL_SEND_PER_TICK : SEND_PER_TICK;
            int bytes = Throttle.allowance(player), n = 0;
            // Stand-ins first: they are what fills the view at once. One whose real column went out already is dropped.
            for (int standIns = 0; standIns < previewLimit && bytes > 0 && !session.previews.isEmpty(); ) {
                Entry standIn = session.previews.poll();
                session.previewsQueued.remove(standIn.key);
                if (session.sent.contains(standIn.key)) continue;
                bytes -= sendEntry(player, dimension, local, standIn);
                previewsSent.incrementAndGet();
                standIns++;
            }
            for (; n < sendLimit && bytes > 0 && !session.outgoing.isEmpty(); n++) {
                Entry column = session.outgoing.poll();
                session.unqueue(column.key);
                session.sent.add(column.key);
                bytes -= sendEntry(player, dimension, local, column);
            }
            if (ticks % 200 == 0) {
                int bx = player.getBlockX(), bz = player.getBlockZ();
                session.sent.removeIf(key -> !Far.near(key, bx, bz));
                session.previewsWanted.removeIf(key -> !Far.inReach(key, bx, bz));
            }
        }
        // Told it is gone, not only dropped: its queued columns each hold it, with the position it left at, so the
        // "moved away" test never skipped them and up to thousands were still made, ahead of everyone else's.
        boolean left = sessions.entrySet().removeIf(entry -> {
            if (present.contains(entry.getKey())) return false;
            entry.getValue().gone = true;
            return true;
        });
        if (left) {
            // Publish once per membership change. Preserve player order for round-robin service.
            Session[] updated = new Session[sessions.size()];
            int i = 0;
            for (Session lane : lanes) if (!lane.gone) updated[i++] = lane;
            lanes = updated;
        }
    }

    private int sendEntry(ServerPlayer player, ResourceKey<Level> dimension, boolean local, Entry entry) {
        if (local && entry.hasDirect() && LocalPipe.sendFar(dimension, entry.toLocal())) return 0;
        CubePayloads.FarColumnData wire = wire(entry);
        Platform.INSTANCE.sendToPlayer(player, wire);
        return wire.size();
    }

    public int cached() { return cache.size(); }
    /** What the columns kept on disk have saved so far, for diagnostics. */
    public String stored() { return store == null ? "far columns not kept on disk" : store.describe(); }
    /** How many far columns were made as runs and how many as sections, and with {@code far.checkPackets} how many runs came out wrong. */
    public String made() {
        return madeRuns.get() + " far columns made as runs, " + madeDense.get() + " as sections"
                + (CHECK_PACKETS ? ", " + wrongRuns.get() + " runs differed from their sections" : "");
    }
    /** Builds kept for the coarse levels, and how many coarse columns have shown one. */
    public String builds() {
        StringBuilder levels = new StringBuilder();
        for (int i = 0; i < builtColumns.length(); i++) levels.append(i == 0 ? "" : ", ").append("level ").append(Far.EDIT_LEVELS + 1 + i).append(": ").append(builtColumns.get(i));
        return builds.cubes() + " cubes with builds, shown in coarse far columns made (" + levels + ")";
    }
    /** Columns skipped because their player had moved far away before their turn came. */
    public int skipped() { return skipped.get(); }
    /** Edited columns remade the same as before, so not sent again. */
    public int unchanged() { return unchanged.get(); }

    public void close() {
        closed = true;
        workers.shutdownNow();
        previewWorkers.shutdownNow();
        // Summaries already asked for are written before the thread ends.
        summarizer.execute(builds::flush);
        summarizer.shutdown();
        try { summarizer.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        // Builds summarized by the last save: tick() takes their coarse columns out of the store, and no tick
        // follows the last save, so they stayed on disk without the build (or with one since torn down).
        for (Long cube; (cube = rebuilt.poll()) != null; ) {
            int cubeX = CubeKey.x(cube), cubeZ = CubeKey.z(cube);
            for (int level = Far.EDIT_LEVELS + 1; level <= Far.MAX_LEVEL; level++) forget(Far.key(level, cubeX >> level, cubeZ >> level));
        }
        sessions.clear();
        lanes = new Session[0];
        if (store != null) store.close();
    }
}
