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
import it.unimi.dsi.fastutil.longs.Long2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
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
import net.minecraft.world.level.block.AzaleaBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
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
    /** One in this many of a tick's columns and bytes goes first to edited columns the player already sees, so a build shows while a view is still being sent. */
    private static final int EDIT_SHARE = 8;
    /**
     * The part of a remote player's tick, one in this many, that stand-ins for columns out of view may take before the
     * real columns. They are as large as the columns they stand in for, so unlimited they doubled what a view cost.
     */
    private static final int STAND_IN_SHARE = 8;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private final CubeGenerator generator;
    private final CubeStorage storage;
    private final CubeCodec codec;
    private final Registry<Biome> biomes;
    private final IdMap<Holder<Biome>> biomeIds;
    /** What players built, for the coarse levels whose voxels cover several cubes. */
    private final FarBuilds builds;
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
        /** See {@link FarColumn#depths}. */
        @Nullable final byte[] depths;
        final boolean preview;
        @Nullable final FarSurfacePacket packet;
        @Nullable final LevelChunkSection[] sections;
        /** Roughly what the packet or the sections take in memory. */
        private final int directBytes;
        @Nullable private volatile CubePayloads.FarColumnData wire;
        /** What {@link Recent} counts this column as, 0 while it does not hold it; guarded by its stripe. */
        private int charged;
        /**
         * Made with one input guessed (see {@link FarColumn#provisional}), and then its {@link #print}; and the
         * cache's epoch for its key when its ground was read. All set as it is made, before anyone else has it.
         */
        boolean provisional;
        long guessPrint;
        long epoch;

        /** Whether {@code than} is a newer picture of the same place than this: of later ground, or real where this is guessed. */
        boolean older(Entry than) { return epoch < than.epoch || epoch == than.epoch && provisional && !than.provisional; }
        /** See {@link #print}; 0 until it is worked out. */
        private volatile long print;

        private Entry(long key, int bottom, short[] drops, @Nullable byte[] depths, boolean preview,
                      @Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections,
                      @Nullable CubePayloads.FarColumnData wire) {
            this.key = key;
            this.bottom = bottom;
            this.drops = drops;
            this.depths = depths;
            this.preview = preview;
            this.packet = packet;
            this.sections = sections;
            this.wire = wire;
            this.directBytes = directBytes(packet, sections);
        }

        static Entry ofPacket(long key, int bottom, short[] drops, @Nullable byte[] depths, FarSurfacePacket packet, boolean preview) {
            return new Entry(key, bottom, drops, depths, preview, packet, null, null);
        }

        static Entry ofSections(long key, int bottom, short[] drops, @Nullable byte[] depths, LevelChunkSection[] sections, boolean preview) {
            return new Entry(key, bottom, drops, depths, preview, null, sections, null);
        }

        private byte[] wireDepths() { return depths == null ? EMPTY_BYTES : depths; }

        /** Keeps the wire form only if there is no other or {@code keepWire}: it is made again if a remote player asks. */
        static Entry fromWire(CubePayloads.FarColumnData wire, @Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections, boolean keepWire) {
            return new Entry(wire.key(), wire.bottom(), wire.drops(), wire.deep() ? wire.depths() : null, wire.preview(), packet, sections,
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
            return directBytes + (w != null ? w.size() : DROPS_BYTES + 16 + (depths == null ? 0 : depths.length));
        }

        boolean hasDirect() { return packet != null || sections != null; }

        LocalPipe.FarColumn toLocal(@Nullable CubePayloads.FarAsOf said) {
            return new LocalPipe.FarColumn(key, bottom, sections, drops, packet, preview, size(), said, depths);
        }

        /** Its fingerprint (see {@link FarPrints}), worked out once. */
        long print() {
            if (print != 0) return print;
            if (hasDirect()) return print = FarPrints.withDepths(FarPrints.ofDirect(bottom, packet, sections, drops), depths);
            CubePayloads.FarColumnData w = wire;
            return w == null ? 0L : (print = FarPrints.of(w));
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
                        return new CubePayloads.FarColumnData(key, bottom, List.of(), drops, encoded, preview, wireDepths());
                    } catch (IOException tooLong) {
                        List<LevelChunkSection> materialized = packet.materialize(biomeIds);
                        List<byte[]> bytes = new ArrayList<>(materialized.size());
                        for (LevelChunkSection s : materialized) bytes.add(s == null ? EMPTY_BYTES : CubeCodec.sectionBytes(s));
                        return new CubePayloads.FarColumnData(key, bottom, bytes, drops, EMPTY_BYTES, preview, wireDepths());
                    }
                }
                List<byte[]> bytes = new ArrayList<>(sections == null ? 0 : sections.length);
                if (sections != null) {
                    for (LevelChunkSection s : sections) bytes.add(s == null ? EMPTY_BYTES : CubeCodec.sectionBytes(s));
                }
                return new CubePayloads.FarColumnData(key, bottom, bytes, drops, EMPTY_BYTES, preview, wireDepths());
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

            synchronized void put(long key, Entry column, long epoch) {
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
        long epoch(long key) { return epochs.of(key); }
        /** The changes counted so far: a key whose {@link #epoch} is no higher has not changed since. */
        long now() { return epochs.now(); }
        /** Keeps a column, unless its key was taken out since {@code epoch} was read: its ground has changed since. */
        void put(long key, Entry column, long epoch) { stripe(key).put(key, column, epoch); }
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
     * Most quick stand-ins kept, and most one player may be waiting for, ready ones not sent yet included, and most jobs
     * making them that player may have started and that have not run: a client asks for 4,096 at most before some come.
     */
    private static final int PREVIEW_CACHE = 20480;
    static final int PREVIEW_QUEUE = 16384;
    /** Most ready stand-ins gone over at once for those in view, so a long queue costs the server's tick no more. */
    private static final int PREVIEW_LOOK = 4096;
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
    /**
     * Threads of their own for the stand-ins past the default distance's reach: thousands of them, each waiting on its
     * own downloads, and on the same threads they held up what is near, for every player.
     */
    private static final int EDGE_WORKERS = Math.max(1, PREVIEW_WORKERS / 2);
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
    /** The same for the stand-ins past the default distance (see {@link #EDGE_WORKERS}). */
    private final java.util.concurrent.ThreadPoolExecutor edgeWorkers = new java.util.concurrent.ThreadPoolExecutor(EDGE_WORKERS, EDGE_WORKERS, 30,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.PriorityBlockingQueue<>(), NamedThreads.numbered("Earth far stand-ins, edge", Thread.MIN_PRIORITY));
    private final java.util.concurrent.atomic.AtomicLong previewOrder = new java.util.concurrent.atomic.AtomicLong();
    private final RotatingCache<Long, Entry> previewCache = new RotatingCache<>(PREVIEW_CACHE);
    /** Stand-ins waiting or being made. */
    private final ConcurrentHashMap<Long, PreviewJob> previewMaking = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<PreviewDone> previewsDone = new ConcurrentLinkedQueue<>();
    private final AtomicInteger previewsSent = new AtomicInteger(), previewFailures = new AtomicInteger();
    private volatile long lastPreviewFailureLog;

    /** Stand-in jobs in the queue that nobody waits for any more. */
    private final AtomicInteger previewsUnwanted = new AtomicInteger();
    /**
     * Unwanted stand-in jobs left in the queue, to be skipped at their turn, before a tick goes through it for them; and
     * a quarter of the queue at least, so going through it is paid for by the jobs it takes out.
     */
    private static final int UNWANTED_JOBS = 1024;

    /** Takes the stand-in jobs nobody waits for out of the queue, and off the count of the player who started them. */
    private void discardUnwanted() {
        if (previewsUnwanted.get() <= Math.max(UNWANTED_JOBS, (previewWorkers.getQueue().size() + edgeWorkers.getQueue().size()) / 4)) return;
        previewWorkers.getQueue().removeIf(job -> ((PreviewJob) job).discard());
        edgeWorkers.getQueue().removeIf(job -> ((PreviewJob) job).discard());
    }

    /** A job that ended with its stand-in, or without one: it failed, or the real column was there first. */
    private record PreviewDone(PreviewJob job, @Nullable Entry made) {}

    /**
     * A stand-in to make: those asked for come before those made ahead, each in the order they came. One that nobody
     * waits for by the time its turn comes is not made.
     */
    private final class PreviewJob implements Runnable, Comparable<PreviewJob> {
        final long key, order;
        /** The jobs its player has started and that have not run (see {@link Session#previewJobs}); null for one made ahead. */
        @Nullable private final AtomicInteger started;
        private boolean ahead, begun, over;
        /** Whether it stands in the edge's queue. Set by the server's thread before the job is queued, read by the thread that runs it. */
        private boolean edge;
        private int players;

        PreviewJob(long key, @Nullable AtomicInteger started) {
            this.key = key;
            this.started = started;
            this.ahead = started == null;
            this.players = ahead ? 0 : 1;
            this.order = previewOrder.getAndIncrement() + (ahead ? 1L << 50 : 0);
            if (!ahead) started.incrementAndGet();
        }

        /** Another player waits for it too; false if it is over, or stands behind all that players asked for. */
        synchronized boolean join() {
            if (over || ahead && !begun) return false;
            if (unwanted()) previewsUnwanted.decrementAndGet();
            players++;
            return true;
        }
        synchronized void leave() {
            players--;
            if (unwanted()) previewsUnwanted.incrementAndGet();
        }
        /** One a player asked for takes its place. */
        synchronized void giveWay() {
            if (begun || !ahead) return;
            ahead = false;
            previewsUnwanted.incrementAndGet();
        }
        /** Whether it stands in the queue for nobody. */
        private boolean unwanted() { return !ahead && players == 0 && !begun && !over; }
        /** Takes it out of the count of jobs if nobody wants it; true if it is then to leave the queue. */
        synchronized boolean discard() {
            if (!unwanted()) return over;
            over = true;
            previewsUnwanted.decrementAndGet();
            previewMaking.remove(key, this);
            if (started != null) started.decrementAndGet();
            return true;
        }
        private synchronized boolean begin() {
            if (unwanted()) {
                previewsUnwanted.decrementAndGet();
                over = true;
            }
            begun = true;
            return !over;
        }
        private synchronized void end() { over = true; }

        @Override public int compareTo(PreviewJob other) { return Long.compare(order, other.order); }
        @Override public void run() {
            Entry made = null;
            boolean makes = begin();
            try { if (makes && !closed) made = make(); }
            finally {
                end();
                previewMaking.remove(key, this);
                if (started != null) started.decrementAndGet();
                // Told last: whoever joined it before its end is waiting for this.
                if (makes) previewsDone.add(new PreviewDone(this, made));
            }
        }

        @Nullable private Entry make() {
            if (cache.containsKey(key)) return null;
            Entry before = previewCache.get(key);
            if (before != null) return before;
            // One waiting on data uses no processor: the real columns, which mostly wait on data over a new place, start meanwhile.
            // The edge's take none from them: made while nothing else is, they would slow the real columns for the far edge alone.
            boolean counted = !edge;
            if (counted) {
                io.earthplatform.geography.globe.DataWaits.watch(waiting -> previewsAtWork.addAndGet(waiting ? -1 : 1));
                previewsAtWork.incrementAndGet();
            }
            try {
                FarColumn column = new FarColumn();
                generator.farPreview(Far.level(key), Far.x(key), Far.z(key), column);
                Entry data = column.sections.isEmpty() && column.packet != null
                        ? Entry.ofPacket(key, column.bottom, column.drops, column.depths, column.packet, true)
                        : Entry.ofSections(key, column.bottom, column.drops, column.depths, column.sections.toArray(LevelChunkSection[]::new), true);
                if (anyRemote()) data.wire(biomeIds);
                previewCache.put(key, data);
                return data;
            } catch (RuntimeException failure) {
                // The real column comes all the same, and says so itself if its data cannot be had.
                if (closed) return null;
                previewFailures.incrementAndGet();
                long now = System.currentTimeMillis();
                if (now - lastPreviewFailureLog > 10_000) {
                    lastPreviewFailureLog = now;
                    EarthPlatformMod.LOGGER.warn("Could not make the stand-in for far column {} ({} failures so far)", key, previewFailures.get(), failure);
                }
                return null;
            } finally {
                if (counted) previewsAtWork.decrementAndGet();
                io.earthplatform.geography.globe.DataWaits.watch(null);
            }
        }
    }

    /**
     * Whether a column lies in an edge a farther distance added ({@link Far#added}, which the client orders by). By its
     * coarsest ancestor: the default distance's square reaches {@link Far#DEFAULT_OUTER} coarsest columns, and gives the
     * finer levels a middle one short of that, as the coarsest level keeps its outer ring.
     */
    static boolean pastDefaultReach(long key, int bx, int bz) {
        int shift = Far.MAX_LEVEL - Far.level(key);
        int away = Math.max(Math.abs((Far.x(key) >> shift) - Far.column(bx, Far.MAX_LEVEL)),
                Math.abs((Far.z(key) >> shift) - Far.column(bz, Far.MAX_LEVEL)));
        return away > (shift == 0 ? Far.DEFAULT_OUTER : Far.DEFAULT_OUTER - 1);
    }

    /** A stand-in still waiting in the edge's queue, for a column that is near a player by now, moves to the others. */
    private void nearer(PreviewJob job) {
        if (!job.edge || !edgeWorkers.getQueue().remove(job)) return;
        job.edge = false;
        previewWorkers.execute(job);
    }

    /** Has a stand-in made for a player that does not wait for it yet; false if that player has too many under way. */
    private boolean awaitStandIn(Session session, long key, boolean edge) {
        PreviewJob job = previewMaking.get(key);
        if (job == null || !job.join()) {
            if (session.previewJobs.get() >= PREVIEW_QUEUE) return false;
            job = new PreviewJob(key, session.previewJobs);
            // One made ahead that a player now asks for moves up the queue.
            PreviewJob before = previewMaking.put(key, job);
            if (before != null) before.giveWay();
            job.edge = edge;
            (edge ? edgeWorkers : previewWorkers).execute(job);
        }
        session.standIn(key).job = job;
        return true;
    }

    /**
     * Makes the stand-ins round a place ahead of a player arriving there, so they are ready to send
     * the moment the client asks: a travel knows where it lands seconds before it does.
     */
    public void warmPreviews(int bx, int bz) {
        if (closed || !previews) return;
        // The backdrop alone: the finer levels' stand-ins read far more, and fetched ahead they held up the landing itself.
        backdrop(bx, bz, key -> {
            if (cache.containsKey(key) || previewCache.containsKey(key)) return;
            PreviewJob job = new PreviewJob(key, null);
            if (previewMaking.putIfAbsent(key, job) == null) previewWorkers.execute(job);
        });
    }

    /** The backdrop's columns round a place, as far as the default distance: a farther one's edge is asked for in its turn. */
    private static void backdrop(int bx, int bz, LongConsumer out) {
        Far.around(bx, bz, Math.max(Far.PREVIEW_LEVEL, Far.BACKDROP_LEVEL), Far.hole(), Math.min(Far.outer(), Far.DEFAULT_OUTER), out);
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
        // No tick may have come since it landed: without this the stand-ins below queued behind the last view's.
        session.at(player.getBlockX(), player.getBlockZ());
        int[] counts = new int[2];
        // Before what is left of the place the player came from.
        session.outbox.again();
        backdrop(bx, bz, key -> {
            counts[1]++;
            if (session.sent.contains(key)) return;
            Entry real = cache.get(key);
            if (real != null) {
                counts[0]++;
                session.offer(real, false, false);
                return;
            }
            Entry made = previewCache.get(key);
            if (made == null || session.standIns.size() >= PREVIEW_QUEUE) return;
            counts[0]++;
            session.queue(made);
        });
        // And the first real ground made ahead (see warmGround), which the backdrop gives way to.
        if (WARM_GROUND) ground(bx, bz, key -> {
            counts[1]++;
            Entry real = cache.get(key);
            if (real == null || session.sent.contains(key)) return;
            counts[0]++;
            session.offer(real, false, false);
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
        session.at(bx, bz);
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
        int allowed = session.allowed(keys.length);
        for (int i = 0; i < keys.length; i++) {
            long key = keys[i];
            // Round the player, or anywhere in reach for the few a zoomed view asks where it looks.
            if (!Far.valid(key) || !generator.farPreviews(Far.level(key)) || !Far.inReach(key, bx, bz)) continue;
            // The real column went out already, or there is no room: said, or the client keeps a place for the stand-in for ten seconds.
            boolean zoomed = !Far.near(key, bx, bz);
            if (i >= allowed || session.sent.contains(key)) { session.refuseStandIn(key); continue; }
            Entry real = cache.get(key);
            if (real != null) {
                // The real column is at hand: it goes in the stand-in's place.
                if (session.outbox.contains(key) || makeRoom(session)) session.offer(real, zoomed, true);
                else session.refuseStandIn(key);
                continue;
            }
            session.refusedStandIns.remove(key);
            StandIn waits = session.standIns.get(key);
            if (waits == null) {
                Entry made = previewCache.get(key);
                if (session.standIns.size() >= PREVIEW_QUEUE || made == null && !awaitStandIn(session, key, pastDefaultReach(key, bx, bz))) {
                    session.refuseStandIn(key);
                    continue;
                }
                if (made != null) session.queue(made);
                waits = session.standIns.get(key);
            }
            waits.zoomed = zoomed;
            if (waits.job != null && !pastDefaultReach(key, bx, bz)) nearer(waits.job);
        }
    }

    /** Stand-ins sent to players since the world opened. */
    public int previewsSent() { return previewsSent.get(); }
    /** What columns looked like, so an edited one remade the same is not sent again. */
    private final FarPrints prints = new FarPrints();
    private final ConcurrentLinkedQueue<Made> made = new ConcurrentLinkedQueue<>();
    /**
     * Columns that could not be made, or were skipped as their player had moved away; that player may ask for them
     * again. Another player waiting on the same column has a make of its own, so it is not let go for them. Only the
     * request it was made for ends with it: the player may have let go of the column and asked again since, or left and
     * come back.
     */
    private record Skipped(Session session, long key, long request) {}

    private final ConcurrentLinkedQueue<Skipped> failed = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Skipped> skippedKeys = new ConcurrentLinkedQueue<>();
    /** Columns whose data could not be had, given back to be asked for again every few seconds. */
    private final ConcurrentLinkedQueue<Skipped> missing = new ConcurrentLinkedQueue<>();
    /** Edited columns whose remake for their holders failed for want of data, to be put off and tried again. */
    private final ConcurrentLinkedQueue<Long> lost = new ConcurrentLinkedQueue<>();
    /** Edited columns whose remake needs no other: it came out unchanged, or failed for a reason that stays. */
    private final ConcurrentLinkedQueue<Long> settled = new ConcurrentLinkedQueue<>();
    /** Provisional columns that could not be made again. */
    private final ConcurrentLinkedQueue<Long> unremade = new ConcurrentLinkedQueue<>();
    private static final class Retry { int tries, due; }
    private final Long2ObjectLinkedOpenHashMap<Retry> retries = new Long2ObjectLinkedOpenHashMap<>();
    /** Columns players were sent with a guess. Server thread. They are in no cache. */
    final FarGuesses guesses = new FarGuesses();
    /** Remakes of them queued or being made. */
    private final AtomicInteger remaking = new AtomicInteger();
    /** Most remakes under way while players' columns wait to be made; most failed edit remakes looked at a tick. */
    private static final int REMADE_WHILE_WAITING = 2, RETRIES_A_TICK = 16;
    /**
     * How long after a player was last near enough to hold a column it is still followed for that player: a client
     * keeps one a minute after it last wanted it.
     */
    private static final int LINGER = 1400;
    private final FarGuesses.Players holders = new FarGuesses.Players() {
        @Override public boolean holds(long key) {
            for (Session session : sessions.values()) if (session.held.containsKey(key)) return true;
            return false;
        }

        @Override public boolean awaited(long key) {
            long epoch = cache.epoch(key);
            boolean held = false;
            for (Session session : sessions.values()) {
                if (!session.held.containsKey(key)) continue;
                Entry waits = session.waits(key);
                if (waits == null || waits.epoch != epoch) return false;
                held = true;
            }
            return held;
        }

        @Override public int[] places() {
            int[] places = new int[2 * sessions.size()];
            int i = 0;
            for (Session session : sessions.values()) {
                places[i++] = session.bx;
                places[i++] = session.bz;
            }
            return places;
        }
    };
    private final AtomicInteger failures = new AtomicInteger(), skipped = new AtomicInteger(), unchanged = new AtomicInteger();
    private final AtomicInteger madeRuns = new AtomicInteger(), madeDense = new AtomicInteger(), wrongRuns = new AtomicInteger();
    private volatile long lastFailureLog;
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** Columns whose saved cubes changed and that players hold, to remake and push again. */
    private final LongOpenHashSet stale = new LongOpenHashSet();
    private int ticks;
    /** Set by {@link #close}; read by the far workers it interrupts. */
    private volatile boolean closed;

    /**
     * A finished column for one player's request, or for everyone holding it when {@code session} is null.
     * {@code epoch} is from before its ground was read (see {@link Recent#epoch}).
     */
    private record Made(@Nullable Session session, long request, Entry column, long epoch, boolean remake) {}

    /**
     * Whether the far workers make each player's waiting columns best first by that player's latest plan (see
     * {@link FarSchedule}), {@code -Dearthplatform.far.schedule=false} for the order they were asked in.
     */
    private static final boolean SCHEDULE = !"false".equals(System.getProperty("earthplatform.far.schedule"));
    /** The sessions whose waiting columns the far workers take from, in turn; and whose turn it is. */
    private volatile Session[] lanes = new Session[0];
    private final Runnable nextColumn = this::makeBest;
    private final java.util.concurrent.atomic.AtomicInteger turn = new java.util.concurrent.atomic.AtomicInteger();
    /**
     * Columns waiting in all sessions, changed under the lock of the session's; and jobs given to the far workers that
     * have not begun. Each job makes the best column there is when it begins, or nothing if none waits. Whenever a
     * column starts to wait there are as many jobs not begun as columns waiting, so each gets one; and never more
     * are started, so a client that asks and forgets over and over cannot pile them up.
     */
    private final AtomicInteger waitingColumns = new AtomicInteger(), waitingJobs = new AtomicInteger();

    /** A stand-in one player waits for: its place in the order, and the job making it until it is made. */
    private static final class StandIn {
        final long turn;
        @Nullable PreviewJob job;
        @Nullable Entry made;
        /** Asked for from too far off to be of the view round the player: by a zoomed one. */
        boolean zoomed;
        StandIn(long turn) { this.turn = turn; }
        /** Whether its place is still worth sending to a player who stands here; the rule real columns go by, and in reach. */
        boolean wantedAt(long key, int bx, int bz) { return Far.inReach(key, bx, bz) && FarServer.wantedAt(key, zoomed, bx, bz); }
    }

    private static final class Session {
        /** The player's connection: one who left and came back has another, and holds nothing sent over this one. */
        @Nullable final Object connection;
        Session(@Nullable Object connection) { this.connection = connection; }
        /** Columns asked for and not yet taken by a far worker, best first; locked on itself. */
        final FarSchedule waiting = new FarSchedule();
        /** Its player is sent encoded columns: the far workers encode them, not the server's tick. */
        volatile boolean remote;
        /** Its player left the world: columns still queued for it are for nobody. */
        volatile boolean gone;
        /** Columns asked for and not sent yet, waiting, being made or finished, in the order to send them. */
        final FarOutbox outbox = new FarOutbox();
        final LongOpenHashSet sent = new LongOpenHashSet();
        /** What was last sent of each column sent with a guess and not yet replaced, while the player may hold it. */
        final Long2ObjectOpenHashMap<Held> held = new Long2ObjectOpenHashMap<>();
        /** The number of the last {@link CubePayloads.FarCheck} read, and what was last said of the columns sent since, this tick. */
        int heard;
        @Nullable CubePayloads.FarAsOf said;
        /** Provisional columns made again, sent once nothing asked for and no edit waits. */
        final Long2ObjectLinkedOpenHashMap<Entry> later = new Long2ObjectLinkedOpenHashMap<>();
        /** Where the player stood when the ready remakes were last put in order. */
        int rankedX = Integer.MIN_VALUE / 2, rankedZ = Integer.MIN_VALUE / 2;
        /** Edited columns made again that the player already sees, oldest edit first, each once with its newest make (see {@link FarServer#EDIT_SHARE}). */
        final Long2ObjectLinkedOpenHashMap<Entry> edits = new Long2ObjectLinkedOpenHashMap<>();
        /**
         * The quick stand-ins asked for and not sent yet, and by turn those ready to send. Several threads make them, so
         * the order they finish in is chance; the order they are sent in is not.
         */
        final Long2ObjectOpenHashMap<StandIn> standIns = new Long2ObjectOpenHashMap<>();
        final Long2ObjectAVLTreeMap<StandIn> ready = new Long2ObjectAVLTreeMap<>();
        /** Jobs started for this player's stand-ins that have not run, those let go of since among them. */
        final AtomicInteger previewJobs = new AtomicInteger();
        private long firstTurn, nextTurn;
        StandIn standIn(long key) {
            StandIn standIn = standIns.get(key);
            if (standIn == null) standIns.put(key, standIn = new StandIn(nextTurn++));
            return standIn;
        }
        void queue(Entry made) {
            refusedStandIns.remove(made.key);
            StandIn standIn = standIn(made.key);
            standIn.made = made;
            ready.put(standIn.turn, standIn);
        }
        void dropStandIn(long key) {
            StandIn standIn = standIns.remove(key);
            if (standIn != null) dropped(standIn);
        }
        private void dropped(StandIn standIn) {
            if (standIn.made != null) ready.remove(standIn.turn);
            else if (standIn.job != null) standIn.job.leave();
        }
        /** Where the player stood when its stand-ins were last gone over for those left behind. */
        int sweptX, sweptZ;
        void sweepStandIns(int bx, int bz, java.util.function.Consumer<PreviewJob> near) {
            sweptX = bx;
            sweptZ = bz;
            for (var it = standIns.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
                var entry = it.next();
                StandIn standIn = entry.getValue();
                if (standIn.wantedAt(entry.getLongKey(), bx, bz)) {
                    if (standIn.job != null && standIn.made == null && !pastDefaultReach(entry.getLongKey(), bx, bz)) near.accept(standIn.job);
                    continue;
                }
                refuseStandIn(entry.getLongKey());
                it.remove();
                dropped(standIn);
            }
        }
        /** Queues a real column that is at hand without a far worker, unless it is queued already; {@code forStandIn} if it goes in place of a stand-in the client asked for. */
        void offer(Entry real, boolean zoomed, boolean forStandIn) {
            // One about to be refused is one the client waits for: if this does not go out either, it is still to be told.
            boolean wasRefused = refused.remove(real.key), wasRefusedStandIn = refusedStandIns.remove(real.key);
            if (!outbox.contains(real.key)) {
                outbox.offer(real, zoomed);
                outboxTook(real);
            }
            if (wasRefused) outbox.asked(real.key);
            if (standIns.containsKey(real.key)) {
                // One of the two answers for the stand-in: this column if it is ready to go, else the stand-in still to come.
                forStandIn = outbox.finished(real.key);
                if (forStandIn) dropStandIn(real.key);
            }
            if (forStandIn || wasRefusedStandIn) outbox.forStandIn(real.key);
        }
        /** The newest make of a column still to be sent: in the outbox, among the edits or for later. */
        @Nullable Entry waits(long key) {
            Entry waits = outbox.column(key);
            if (waits == null) waits = edits.get(key);
            return waits != null ? waits : later.get(key);
        }
        /**
         * The one place that says what is to be sent as this player's newest picture, of a column made again: whatever
         * of it waited is dropped, and this one waits instead, in the outbox if the client's request is still there
         * with a column, else in {@code queue} (or among the edits if one of it waits there). Nothing waits if the
         * player has just this guess already. One older than what waits changes nothing. Whether it now waits.
         */
        boolean newest(Entry column, Long2ObjectLinkedOpenHashMap<Entry> queue) {
            long key = column.key;
            Entry waits = waits(key);
            if (waits != null && column.older(waits)) return false;
            later.remove(key);
            if (outbox.finished(key)) {
                edits.remove(key);
                outbox.replaced(key);
                return outbox.finish(column);
            }
            Held has = held.get(key);
            if (column.provisional && has != null && has.print == column.guessPrint) {
                edits.remove(key);
                return false;
            }
            (edits.containsKey(key) ? edits : queue).put(key, column);
            return true;
        }
        /** The outbox has taken a finished column: nothing of it waits elsewhere, and a newer one that did goes in its place. */
        void outboxTook(Entry column) {
            Entry waited = edits.remove(column.key), remade = later.remove(column.key);
            if (waited == null || remade != null && waited.older(remade)) waited = remade;
            if (waited == null) return;
            if (column.older(waited)) outbox.finish(waited);
            outbox.replaced(column.key);
        }
        /**
         * A column left the outbox unsent. If it had taken the place of an edit that waited, a player with an older
         * form of it would keep that for good: it waits among the edits instead.
         */
        void unsent(@Nullable FarOutbox.Item item) {
            if (item == null || !item.replaced()) return;
            Entry column = item.column;
            if (column == null || !sent.contains(column.key) && !held.containsKey(column.key)) return;
            Entry edit = edits.get(column.key);
            if (edit == null || edit.older(column)) edits.put(column.key, column);
        }
        /** A column that was to be sent and will not be: said as what the client asked for, the column, a stand-in or both. */
        void refuse(FarOutbox.Item item) {
            if (item.asked()) refuse(item.key);
            if (item.forStandIn()) refuseStandIn(item.key);
        }
        /** Columns and stand-ins asked for that will not come, for the client to be told of (see {@link CubePayloads.FarRefused}). */
        final LongLinkedOpenHashSet refused = new LongLinkedOpenHashSet(), refusedStandIns = new LongLinkedOpenHashSet();
        void refuse(long key) { if (refused.size() < QUEUED) refused.add(key); }
        void refuseStandIn(long key) { if (refusedStandIns.size() < PREVIEW_QUEUE) refusedStandIns.add(key); }
        /** Keys the client may still send now, asked for or let go (see {@link FarServer#KEYS_PER_TICK}). */
        private int keysLeft = KEYS_AT_ONCE;
        /** How many of {@code count} keys just come to look at. */
        int allowed(int count) {
            int allowed = Math.min(count, keysLeft);
            keysLeft -= allowed;
            return allowed;
        }
        void tick() {
            keysLeft = Math.min(KEYS_AT_ONCE, keysLeft + KEYS_PER_TICK);
            // The client may have begun its world anew over the same connection, as on respawning: said again each tick.
            said = null;
        }
        /** Stand-ins that may still go this tick. */
        int standInsLeft;
        /** Where the stand-ins' data was last fetched round. */
        int preparedX = Integer.MIN_VALUE / 2, preparedZ = Integer.MIN_VALUE / 2, preparedFineX = Integer.MIN_VALUE / 2, preparedFineZ = Integer.MIN_VALUE / 2;
        /** Where the player stands, so workers can skip columns asked for before the player moved far away. */
        volatile int bx, bz;
        /**
         * Notes where the player stands. After a jump, stand-ins asked for go before all that were waiting: a coarse
         * column of the view left may still be in reach, so it is not dropped, but the new view does not wait for it.
         */
        void at(int x, int z) {
            if (Math.abs((long) x - bx) >= Far.width(Far.MAX_LEVEL) || Math.abs((long) z - bz) >= Far.width(Far.MAX_LEVEL)) {
                firstTurn -= 1L << 32;
                nextTurn = firstTurn;
            }
            bx = x;
            bz = z;
        }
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
        edgeWorkers.allowCoreThreadTimeOut(true);
        this.builds = new FarBuilds(storage.directory().resolveSibling("builds"));
        this.store = openStore(storage.directory().resolveSibling("far"), generator, biomes);
        if (builds.scanned()) scan = null;
        else {
            scan = new Thread(this::scanOldSaves, "Earth far builds scan");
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
        int size = 8 + 512 + column.packet().length + (column.deep() ? 256 : 0);
        for (byte[] section : column.sections()) size += 4 + section.length;
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(size);
        // A column of runs is told from one of sections by a count no column of sections has.
        if (column.compact()) out.putInt(column.bottom()).putInt(-column.packet().length).put(column.packet());
        else {
            out.putInt(column.bottom()).putInt(column.sections().size());
            for (byte[] section : column.sections()) out.putInt(section.length).put(section);
        }
        for (short drop : column.drops()) out.putShort(drop);
        // Last, and only where there is water: a column kept before there were any reads as one without.
        if (column.deep()) out.put(column.depths());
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
        byte[] depths = new byte[in.remaining() == 256 ? 256 : 0];
        in.get(depths);
        if (in.hasRemaining()) throw new IllegalArgumentException("Far column with bytes left over");
        return new CubePayloads.FarColumnData(key, bottom, sections, drops, packet, false, depths);
    }

    /** Far columns a player asked for that have not been sent yet: its own terrain is still on its way. */
    public int waiting(UUID player) {
        Session session = sessions.get(player);
        return session == null ? 0 : session.outbox.size();
    }

    /** The most columns a player's zoomed view can have queued past its own levels (see {@link FarOutbox.Item#zoomed}). */
    private static final int ZOOMED = 4096;

    /**
     * The most columns one player can have asked for and not yet been sent. A client keeps a few hundred outstanding
     * (see {@code earthplatform.far.inFlight}); without a limit a changed client could queue every column within
     * {@link Far#SLACK} of it at every level, over a million, and keep the far workers busy for hours. What is asked
     * past the limit takes the place of what an older plan asked for, or is refused, and the client is told which
     * (see {@link CubePayloads.FarRefused}); one that cannot be told asks again for what never comes.
     */
    static final int QUEUED = 4096;

    /** Whether a player with {@code queued} columns waiting may queue another. */
    static boolean mayQueue(int queued) { return queued < QUEUED; }

    /**
     * Keys looked at from one client, asked for or let go, a tick on average and at once. A client at its busiest, zoomed
     * and turning, sends under 3,000 a tick; at once allows for a second or so of a busy client's after a stall.
     */
    static final int KEYS_PER_TICK = 4096, KEYS_AT_ONCE = 16 * KEYS_PER_TICK;
    /** What each question about held columns counts for besides its keys, as it may be answered with a packet of its own. A client asks a few a tick, of up to 512. */
    static final int KEYS_PER_CHECK = 64;
    /** Columns counted as a player's past which none is named without being sent: far more than a client holds, or it may name any place there is. */
    static final int MOST_NAMED = 1 << 18;

    /** Queues the columns a player asked for; ones outside that player's squares are ignored, but for a zoomed view's few. */
    public void request(ServerPlayer player, long[] keys) {
        if (closed) return;
        Session session = session(player);
        int bx = player.getBlockX(), bz = player.getBlockZ();
        session.at(bx, bz);
        // A request of no columns says the client has planned again: what it asks for next comes before all that waits.
        if (keys.length == 0) {
            session.outbox.again();
            if (SCHEDULE) synchronized (session.waiting) { session.waiting.again(); }
            return;
        }
        request(session, keys, keys.length, session.allowed(keys.length));
    }

    /** Queues the first {@code count} of the columns asked for; those past the first {@code allowed} are refused. */
    private void request(Session session, long[] keys, int count, int allowed) {
        int bx = session.bx, bz = session.bz;
        for (int i = 0; i < count; i++) {
            long key = keys[i];
            if (!Far.valid(key)) continue;
            if (i >= allowed) { session.refuse(key); continue; }
            if (session.outbox.contains(key)) {
                long request = session.outbox.ask(key, false);
                if (SCHEDULE) synchronized (session.waiting) {
                    if (session.waiting.waits(key)) session.waiting.put(key, session.outbox.zoomed(key), request);
                }
                continue;
            }
            if (Far.level(key) < Far.MIN_LEVEL && !blocks) continue;
            boolean zoomed = !Far.near(key, bx, bz);
            if (zoomed && !Far.inReach(key, bx, bz)) continue;
            if (!makeRoom(session) || zoomed && session.outbox.zoomed() >= ZOOMED) { session.refuse(key); continue; }
            session.refused.remove(key);
            long request = session.outbox.ask(key, zoomed);
            Entry cached = cache.get(key);
            // Else the real column made again that waits for this player, while it is of the ground as it is.
            if (cached == null) {
                Entry remade = session.later.get(key);
                if (remade != null && !remade.provisional && remade.epoch == cache.epoch(key)) cached = remade;
            }
            // One not encoded yet goes by a far worker for a remote player, which encodes it.
            if (cached != null && (!session.remote || cached.encoded())) {
                session.outbox.finish(cached);
                session.outboxTook(cached);
            }
            else if (cached != null && cached == session.later.get(key)) {
                // By key, a worker might find nothing kept and make a guess that replaces it: it is handed this one to encode.
                Entry real = cached;
                workers.execute(() -> {
                    if (closed || session.gone) return;
                    try {
                        wire(real);
                        made.add(new Made(session, request, real, real.epoch, false));
                    } catch (RuntimeException | Error failure) {
                        if (closed) return;
                        failed.add(new Skipped(session, key, request));
                        EarthPlatformMod.LOGGER.warn("Could not encode far column {}", key, failure);
                    }
                });
            }
            else if (SCHEDULE) {
                synchronized (session.waiting) { if (session.waiting.put(key, zoomed, request)) waitingColumns.incrementAndGet(); }
                while (waitingJobs.get() < waitingColumns.get()) {
                    waitingJobs.incrementAndGet();
                    workers.execute(nextColumn);
                }
            }
            else workers.execute(() -> make(session, key, zoomed, request));
        }
    }

    /** Tells one run of a world's far server from the next, whose count of changes begins anew. */
    private final int stamp = java.util.concurrent.ThreadLocalRandom.current().nextInt();
    private int same;

    /**
     * Columns a player holds and asks for again, with what was said of them when they were sent: those whose ground has
     * not changed since are named at once, with nothing read or made, and count as sent now; the others are asked for.
     */
    public void check(ServerPlayer player, CubePayloads.FarCheck check) {
        if (closed || check.keys().length == 0) return;
        Session session = session(player);
        session.at(player.getBlockX(), player.getBlockZ());
        session.heard = check.serial();
        long[] keys = check.keys(), others = new long[keys.length];
        long[] named = new long[keys.length + 63 >> 6];
        boolean told = check.stamp() == stamp && Platform.INSTANCE.canSendToPlayer(player, CubePayloads.FarSame.TYPE), any = false;
        int allowed = Math.max(0, session.allowed(KEYS_PER_CHECK + keys.length) - KEYS_PER_CHECK), count = 0;
        for (int i = 0; i < allowed; i++) {
            if (told && stillSame(session, keys[i], check.asOf()[i])) {
                named[i >> 6] |= 1L << i;
                any = true;
                same++;
            } else others[count++] = keys[i];
        }
        int past = keys.length - allowed;
        System.arraycopy(keys, allowed, others, count, past);
        if (any) Platform.INSTANCE.sendToPlayer(player, new CubePayloads.FarSame(check.serial(), named));
        request(session, others, count + past, count);
    }

    /** Whether a real column sent {@code asOf} then is still what this player would be sent, which it then counts as. */
    private boolean stillSame(Session session, long key, int asOf) {
        // A count not reached yet was never said, and nothing would show what changes until it is.
        if (asOf <= 0 || asOf > cache.now() + 1 || session.sent.size() >= MOST_NAMED) return false;
        if (!Far.valid(key) || cache.epoch(key) >= asOf || Far.level(key) < Far.MIN_LEVEL && !blocks) return false;
        if (!Far.near(key, session.bx, session.bz) && !Far.inReach(key, session.bx, session.bz)) return false;
        // A build summarized and not taken in yet: the next tick notes the change.
        if (Far.level(key) > Far.EDIT_LEVELS && !rebuilt.isEmpty()) return false;
        // Something of it is still to be sent, or a guess was the last that was.
        if (session.held.containsKey(key) || session.outbox.contains(key) || session.waits(key) != null) return false;
        session.refused.remove(key);
        session.sent.add(key);
        return true;
    }

    /** What to say of a real column about to be sent (see {@link CubePayloads.FarAsOf}): 0 if it is guessed, or its ground has changed since it was made. */
    private CubePayloads.FarAsOf said(Session session, Entry entry) {
        // In this order: a change counted by now shows in the epoch, and a later one is found by its count.
        long now = cache.now();
        // A count too high to be said names nothing any more.
        int asOf = !entry.provisional && cache.epoch(entry.key) == entry.epoch && now < Integer.MAX_VALUE ? (int) now + 1 : 0;
        CubePayloads.FarAsOf last = session.said;
        return last != null && last.asOf() == asOf && last.heard() == session.heard ? last : new CubePayloads.FarAsOf(stamp, asOf, session.heard);
    }

    /** Whether a player may queue one more column, once one that only an older plan asked for has made way if it must. */
    private boolean makeRoom(Session session) {
        if (mayQueue(session.outbox.size())) return true;
        long outdated = SCHEDULE ? session.outbox.outdated() : FarSchedule.NONE;
        if (outdated == FarSchedule.NONE) return false;
        session.refuse(session.outbox.item(outdated));
        letGo(session, outdated);
        return true;
    }

    /** Lets go of a column for one player: not made if it still waits, and not sent. One being made is kept in memory for whoever asks. */
    private void letGo(Session session, long key) {
        session.unsent(session.outbox.item(key));
        session.outbox.drop(key);
        waitsNoMore(session, key);
    }

    private void waitsNoMore(Session session, long key) {
        synchronized (session.waiting) { if (session.waiting.drop(key)) waitingColumns.decrementAndGet(); }
    }

    /** Lets go of the columns and stand-ins a client says it no longer wants (see {@link CubePayloads.FarForget}). */
    public void forget(ServerPlayer player, long[] keys) {
        Session session = sessions.get(player.getUUID());
        // Without the schedule each column has a job of its own, which cannot be taken back or over.
        if (closed || session == null || session.connection != player.connection || !SCHEDULE) return;
        int allowed = session.allowed(keys.length);
        for (int i = 0; i < allowed; i++) {
            long key = keys[i];
            letGo(session, key);
            session.dropStandIn(key);
            session.refused.remove(key);
            session.refusedStandIns.remove(key);
        }
    }

    /** Makes the column that is wanted most now, of all that wait: each player's best in turn. */
    private void makeBest() {
        // Before looking: a column put after this look has another job (see waitingJobs).
        waitingJobs.decrementAndGet();
        if (closed) return;
        Session[] all = lanes;
        int first = all.length == 0 ? 0 : Math.floorMod(turn.getAndIncrement(), all.length);
        for (int i = 0; i < all.length; i++) {
            Session session = all[(first + i) % all.length];
            long key, request;
            boolean zoomed;
            synchronized (session.waiting) {
                key = session.waiting.take();
                if (key == FarSchedule.NONE) continue;
                waitingColumns.decrementAndGet();
                zoomed = session.waiting.zoomedTaken();
                request = session.waiting.requestTaken();
            }
            make(session, key, zoomed, request);
            return;
        }
    }

    /** A player's session, started on its first request with word of the Earth's scale and whether stand-ins are to be had. */
    private Session session(ServerPlayer player) {
        Session session = sessions.get(player.getUUID());
        if (session != null && session.connection != player.connection) {
            sessions.remove(player.getUUID());
            end(session);
            session = null;
        }
        if (session == null) {
            sessions.put(player.getUUID(), session = new Session(player.connection));
            session.remote = !LocalPipe.isLocal(player, player.serverLevel().dimension());
            session.sweptX = session.bx = player.getBlockX();
            session.sweptZ = session.bz = player.getBlockZ();
            Session[] updated = java.util.Arrays.copyOf(lanes, lanes.length + 1);
            updated[updated.length - 1] = session;
            lanes = updated;
            if (generator instanceof EarthGenerator earth) Platform.INSTANCE.sendToPlayer(player, new CubePayloads.EarthScale(earth.grid().metresPerBlock(), previews, earth.grid().id()));
            java.util.List<Far.Sight> sights = generator.sights();
            if (!sights.isEmpty() && Platform.INSTANCE.canSendToPlayer(player, CubePayloads.FarSights.TYPE)) Platform.INSTANCE.sendToPlayer(player, new CubePayloads.FarSights(sights));
        }
        return session;
    }

    /** A player left: nothing more is made for it. */
    private void end(Session session) {
        // Told it is gone, not only dropped: columns being made hold it, with the position it left at, so the
        // "moved away" test never skipped them and up to thousands were still made, ahead of everyone else's.
        session.gone = true;
        int waited;
        synchronized (session.waiting) {
            waited = session.waiting.clear();
            waitingColumns.addAndGet(-waited);
        }
        skipped.addAndGet(waited);
        for (StandIn standIn : session.standIns.values()) session.dropped(standIn);
        session.standIns.clear();
        // Preserve player order for round-robin service.
        lanes = java.util.Arrays.stream(lanes).filter(lane -> lane != session).toArray(Session[]::new);
    }

    /** Any thread. Whether any player here is sent encoded columns. */
    private boolean anyRemote() {
        for (Session session : lanes) if (session.remote) return true;
        return false;
    }

    /** Whether cubes near players are waiting to be made; far columns then run no more than {@link #WORKERS} at once. */
    public void nearWaiting(boolean waiting) { workers.hold(waiting); }

    /**
     * Makes a column for one player's request, {@code zoomed} if a zoomed view asked for it, which is made while the
     * player stays within its reach; or for everyone holding it, after an edit, if {@code session} is null.
     */
    private void make(@Nullable Session session, long key, boolean zoomed, long request) {
        make(session, key, zoomed, request, false);
    }

    /** What this world's ground waits for. */
    private final io.earthplatform.geography.globe.GroundWaits waits = io.earthplatform.geography.globe.GroundWaits.current();
    private static final long ASKED_AGAIN_NANOS = 30_000_000_000L;

    /** {@code remake} for a provisional column made again, its data there now. */
    private void make(@Nullable Session session, long key, boolean zoomed, long request, boolean remake) {
        {
            if (closed) return;
            if (session != null && session.gone) { skipped.incrementAndGet(); return; }
            // After a teleport the old place's columns can be thousands deep in the queue: skip them
            // for this player only so another player waiting on the same key is not unqueued.
            if (session != null && !wantedAt(key, zoomed, session.bx, session.bz)) {
                skipped.incrementAndGet();
                skippedKeys.add(new Skipped(session, key, request));
                return;
            }
            long start = System.nanoTime();
            try {
                long epoch = cache.epoch(key);
                Entry column = make(key, session != null, session != null ? session.remote : anyRemote());
                // Most saved edits (grass spreading, a placed torch) change nothing at a voxel's size.
                // One with a guess in it is always sent: noted as what players have, it would be taken for the real one later.
                if (session != null || remake || column.provisional || !prints.remadeSame(key, column.print(), () -> cache.epoch(key) == epoch)) made.add(new Made(session, request, column, epoch, remake));
                else {
                    unchanged.incrementAndGet();
                    settled.add(key);
                }
                if (session != null) waits.done(List.of(session, key));
                Timings.FAR_MAKE.since(start);
            }
            catch (RuntimeException | IOException | Error failure) {
                // An Error as well (out of memory, a mod class failing to link): uncaught, the column stayed queued
                // for its player for good, and enough of them stopped that player's far terrain.
                // Closing the world interrupts columns still being made: nothing failed, so nothing to retry or report.
                if (closed) return;
                // Missing data is asked for again a few seconds on, not at once: with a data server down it fails at once again.
                if (session != null) (isMissingTerrain(failure) ? missing : failed).add(new Skipped(session, key, request));
                else if (remake) unremade.add(key);
                else (isMissingTerrain(failure) ? lost : settled).add(key);
                failures.incrementAndGet();
                PerfFailures.record(PerfFailures.Stage.FAR_GENERATION,failure);
                // With no session its players all have the column, as it was before the edit or with a guess in it: nobody waits for it.
                if (session != null) {
                    // Its player asks for it again some seconds after it was dropped.
                    long failed = System.nanoTime();
                    waits.needed(List.of(session, key), failure, () -> !closed && !session.gone && wantedAt(key, zoomed, session.bx, session.bz)
                            && (session.outbox.contains(key) || System.nanoTime() - failed < ASKED_AGAIN_NANOS));
                }
                long now = System.currentTimeMillis();
                if (now - lastFailureLog > 10_000) {
                    lastFailureLog = now;
                    EarthPlatformMod.LOGGER.warn("Could not make far column {} ({} failures so far)", key, failures.get(), failure);
                }
            }
        }
    }

    /** Makes a provisional column again for everyone holding it, now that its data is there. */
    private void remake(long key) {
        remaking.incrementAndGet();
        try {
            workers.execute(() -> make(null, key, false, 0, true), remaking::decrementAndGet);
        } catch (java.util.concurrent.RejectedExecutionException refused) {
            remaking.decrementAndGet();
            guesses.untried(key);
        }
    }

    /** A saved cube changed: its columns at the levels that can show it get remade for everyone holding them. */
    public void edited(int cubeX, int cubeZ) {
        for (int level = Far.FINEST_LEVEL; level <= Far.EDIT_LEVELS; level++) {
            long key = Far.key(level, cubeX >> level, cubeZ >> level);
            notePreEditPrint(key);
            prints.edited(key, this::forget);
            retries.remove(key);
            stale.add(key);
        }
    }

    private void notePreEditPrint(long key) {
        // One some player holds with a guess must not come out "unchanged" against what another was sent.
        if (guesses.follows(key)) {
            prints.dropped(key);
            return;
        }
        Entry prev = cache.get(key);
        if (prev != null) prints.made(key, prev.print());
    }

    /** A damaged save file was set aside: what was built there is gone from the ground, so from the far columns kept too. */
    public void savesLost() {
        if (store != null) store.empty();
        cache.clear();
    }

    /** The ground under a column changed: it is made again when next wanted, not taken from memory or the disk. */
    private void forget(long key) {
        // The store first: a column read from it after the cache's epoch moved on would pass for a new one.
        if (store != null && Far.level(key) >= Far.MIN_LEVEL) store.remove(key);
        cache.remove(key);
        for (Session session : sessions.values()) session.later.remove(key);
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
        long epoch = disk ? store.epoch(key) : 0, cacheEpoch = cache.epoch(key);
        FarColumn column = new FarColumn();
        if (PACKETS) generator.farColumnCompact(level, Far.x(key), Far.z(key), column);
        else generator.farColumn(level, Far.x(key), Far.z(key), column);
        // The section budget bounds every edit that can affect this column, including towers
        // rising above its generated surface. Reuse this exact selection for the overlay below.
        LongList edits = LongList.of();
        if (level <= Far.EDIT_LEVELS) {
            int x = Far.x(key) << level, z = Far.z(key) << level, span = (1 << level) - 1;
            edits = storage.editedIn(x, x + span, column.bottom << level,
                    ((column.bottom + Far.MAX_SECTIONS) << level) - 1, z, z + span);
        }
        FarSurfacePacket runs = column.sections.isEmpty() && column.packet != null
                ? runs(level, Far.x(key), Far.z(key), column, !edits.isEmpty()) : null;
        Entry data;
        if (runs != null) {
            data = Entry.ofPacket(key, column.bottom, column.drops, column.depths, runs, false);
        } else {
            if (level <= Far.EDIT_LEVELS) foldSavedCubes(level, Far.x(key), Far.z(key), column, edits);
            else foldBuilds(level, Far.x(key), Far.z(key), column);
            data = Entry.ofSections(key, column.bottom, column.drops, column.depths, column.sections.toArray(LevelChunkSection[]::new), false);
        }
        (runs != null ? madeRuns : madeDense).incrementAndGet();
        data.epoch = cacheEpoch;
        if (column.provisional) {
            // Sent, but kept nowhere and with no print: what is made once the data is there must count as new.
            data.provisional = true;
            data.guessPrint = data.print();
            prints.guessed(key);
        }
        else if (prints.isPending(key)) prints.madeSince(key, data.print());
        if (remote) data.wire(biomeIds);
        if (!column.provisional) cache.put(key, data, cacheEpoch);
        previewCache.remove(key); // the real column is here: its stand-in is not asked for again
        if (disk && !column.provisional) {
            store.put(key, epoch, stored(data.encode(biomeIds)));
        }
        return data;
    }

    /**
     * A column its generator left as runs alone, kept directly without encoding; or null once it has been filled into
     * sections instead, because something built stands in it or (see {@link #CHECK_PACKETS}) the runs came out wrong.
     */
    @Nullable private FarSurfacePacket runs(int level, int columnX, int columnZ, FarColumn column, boolean edited) {
        FarSurfacePacket packet = column.packet;
        boolean built = level <= Far.EDIT_LEVELS ? edited : !builds.in(columnX << level,
                (columnX << level) + (1 << level) - 1, columnZ << level, (columnZ << level) + (1 << level) - 1).isEmpty();
        if (!built) return !CHECK_PACKETS || sameAsDense(level, columnX, columnZ, column) ? packet : null;
        column.sections.addAll(packet.materializeForEdits(biomeIds));
        return null;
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
        column.provisional |= dense.provisional;
        if (!same) {
            if (wrongRuns.getAndIncrement() < 20)
                EarthPlatformMod.LOGGER.warn("Far column level {} at {}, {} came out differently as runs; sent as sections", level, columnX, columnZ);
            column.bottom = dense.bottom;
            System.arraycopy(dense.drops, 0, column.drops, 0, 256);
            column.depths = dense.depths;
            column.poured = dense.poured;
            column.packet = null;
            column.sections.addAll(dense.sections);
        }
        return same;
    }

    /** The column kept on disk for a key, or null; one that can't be read back is made again. */
    @Nullable private Entry kept(long key, boolean remote) {
        if (store == null || Far.level(key) < Far.MIN_LEVEL) return null;
        long cacheEpoch = cache.epoch(key);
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
        data.epoch = cacheEpoch;
        if (prints.isPending(key)) prints.madeSince(key, data.print());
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
    private void foldSavedCubes(int level, int columnX, int columnZ, FarColumn column, LongList edits) throws IOException {
        if (edits.isEmpty()) return;
        int perCube = 16 >> level, cubes = 1 << level;
        boolean blocks = level == Far.FINEST_LEVEL;
        FarBeds beds = FarBeds.of(level, columnX, columnZ, column);
        long touched = 0; // Far.MAX_SECTIONS is 64.
        int minX = columnX * cubes, minZ = columnZ * cubes;
        for (LongIterator it = edits.iterator(); it.hasNext();) {
            long key = it.nextLong();
            int voxelY = (CubeKey.y(key) * 16) >> level, sectionIndex = (voxelY >> 4) - column.bottom;
            // Edits below the column's ground are out of sight from afar.
            if (sectionIndex < 0 || sectionIndex >= Far.MAX_SECTIONS) continue;
            CompoundTag tag = storage.read(key);
            // Cubes saved just as generated already match the far terrain made from the generator.
            if (tag == null || tag.getBoolean(CubeCodec.UNTOUCHED)) continue;
            LevelChunkSection cube = generator.savedForFar(codec.read(tag).section(), CubeKey.x(key), CubeKey.y(key), CubeKey.z(key),
                    () -> column.provisional = true);
            LevelChunkSection target = section(column, sectionIndex);
            touched |= 1L << sectionIndex;
            if (beds != null) beds.cube(CubeKey.x(key), CubeKey.y(key), CubeKey.z(key), cube);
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
        if (touched == 0) return;
        for (; touched != 0; touched &= touched - 1) {
            int i = Long.numberOfTrailingZeros(touched);
            LevelChunkSection section = column.sections.get(i);
            if (section == null) continue;
            section.recalcBlockCounts();
            if (section.hasOnlyAir()) column.sections.set(i, null);
        }
        if (blocks) blockDrops(column);
    }

    /**
     * A saved block as a level 0 voxel: itself, but water of any level, flowing or falling, is a full water voxel.
     * A far water voxel's level is the share of it filled (see {@link Far#fill}), not vanilla's flow, which read
     * falling water (level 8) as half full and left gaps down every waterfall. Waterlogged blocks stay as they are.
     */
    static BlockState blockVoxel(BlockState saved) {
        if (saved.isAir()) return saved;
        if (smallPlant(saved)) return AIR;
        return saved.getBlock() == net.minecraft.world.level.block.Blocks.WATER ? net.minecraft.world.level.block.Blocks.WATER.defaultBlockState() : saved;
    }

    /**
     * A flower, grass tuft, sapling, crop, sugar cane, vine, moss carpet or other growth one can walk through and that
     * holds no water. A far
     * voxel is drawn as a whole cube, so each would stand as a block of its own colour: meadows seen from above were
     * grids of cubes wherever saved cubes had been folded in. Shrubs with a body, such as azaleas, are not among them.
     */
    static boolean smallPlant(BlockState state) {
        if (state.isAir()) return false;
        Block block = state.getBlock();
        // Moss carpet and bamboo shoots are no plants by their classes, and both are thin.
        if (block == net.minecraft.world.level.block.Blocks.MOSS_CARPET || block == net.minecraft.world.level.block.Blocks.BAMBOO_SAPLING) return true;
        return (block instanceof BushBlock && !(block instanceof AzaleaBlock) || block instanceof SugarCaneBlock
                || block instanceof net.minecraft.world.level.block.VineBlock || block instanceof net.minecraft.world.level.block.GlowLichenBlock
                // Cave vines and the Nether's weeping and twisting vines.
                || block instanceof net.minecraft.world.level.block.GrowingPlantBlock
                || block instanceof net.minecraft.world.level.block.HangingRootsBlock)
                && !state.blocksMotion() && state.getFluidState().isEmpty();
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

    /** For tests: waits until every summary asked for so far is kept. */
    void settle() throws Exception { summarizer.submit(() -> {}).get(); }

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

    /** Reads the builds of older saves, or null when that was done before. */
    @Nullable private final Thread scan;
    private volatile boolean scanStopped;
    private static final long SCAN_WAIT_NANOS = 10_000_000_000L;
    /** When waiting for the scan ends, from the first wait on; 0 before it. */
    private long scanUntil;

    /** The world is closing: the scan of old saves ends at its next cube, keeps nothing more and is done over at the next opening. */
    public void stopScan() { scanStopped = true; }

    /** Waits for the scan to end, before the generator and the saves it reads are let go of; ten seconds at most, over all calls. */
    public void awaitScan() {
        stopScan();
        if (scan == null || scan == Thread.currentThread()) return;
        boolean interrupted = false;
        boolean first = scanUntil == 0;
        if (first) scanUntil = System.nanoTime() + SCAN_WAIT_NANOS | 1;
        for (long left; scan.isAlive() && (left = (scanUntil - System.nanoTime()) / 1_000_000) > 0; ) {
            try { scan.join(left); }
            catch (InterruptedException interrupt) { interrupted = true; }
        }
        if (first && scan.isAlive()) EarthPlatformMod.LOGGER.warn("Reading the builds of older saves did not stop in time; what it still reads is not kept");
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void checkScan() {
        if (closed || scanStopped) throw new java.util.concurrent.CancellationException();
    }

    /** Reads the builds in every edited cube saved before summaries were kept. */
    private void scanOldSaves() {
        long start = System.nanoTime();
        int[] counts = new int[2];
        try {
            storage.forEachSaved((cubeKey, tag) -> {
                checkScan();
                if (tag.getBoolean(CubeCodec.UNTOUCHED) || summarized.contains(cubeKey)) return;
                counts[0]++;
                FarBuilds.Summary summary = FarBuilds.summarize(codec.read(tag).section().getStates(),
                        CubeKey.x(cubeKey), CubeKey.y(cubeKey), CubeKey.z(cubeKey), generator::surfaceY);
                if (summary == null) return;
                // Decode off the summary worker, but install on it: a live save may have replaced or
                // demolished this build while the scan was reading it. The check and the put must be
                // ordered with live summaries, including a null summary which removes an old build.
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    // On this thread, so never after close() has written the summaries.
                    checkScan();
                    if (!summarized.contains(cubeKey) && builds.putIfAbsent(cubeKey, summary)) {
                        counts[1]++;
                        rebuilt.add(cubeKey);
                    }
                }, summarizer).join();
            });
            // Saves are closed with the world, and a scan they cut short can end as if it had read everything.
            checkScan();
            // One that could not be written would be missing for good if the scan counted as done.
            if (!builds.flush()) {
                EarthPlatformMod.LOGGER.warn("Far terrain: the builds of older saves could not all be written; they are read again at the next opening");
                return;
            }
            checkScan();
            builds.markScanned();
            if (counts[0] > 0) EarthPlatformMod.LOGGER.info("Far terrain: read {} builds in {} edited cubes saved before, in {} ms",
                    counts[1], counts[0], (System.nanoTime() - start) / 1_000_000);
        } catch (java.util.concurrent.CancellationException stopped) {
            // The world closed first; the next opening reads them again.
        } catch (IOException | RuntimeException failure) {
            // A cancel on the summary thread arrives wrapped.
            if (!closed && !scanStopped) EarthPlatformMod.LOGGER.warn("Could not read the builds of older saves for far terrain", failure);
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
     * to water instead of turning into dry sand/stone land. Small plants are left out (see {@link #smallPlant}).
     */
    static BlockState downsample(LevelChunkSection cube, int x0, int y0, int z0, int size) {
        int drySolid = 0, water = -1;
        Map<BlockState, Integer> seenDry = new IdentityHashMap<>();
        for (int z = z0; z < z0 + size; z++) for (int x = x0; x < x0 + size; x++) {
            boolean topDry = true, submerged = false;
            for (int y = y0 + size - 1; y >= y0; y--) {
                BlockState state = cube.getBlockState(x, y, z);
                if (state.isAir() || smallPlant(state)) continue;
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
        for (Skipped skip; (skip = skippedKeys.poll()) != null; ) unmade(skip, true);
        // Not said: asked for again at once, a column that cannot be made would only fail again.
        for (Skipped skip; (skip = failed.poll()) != null; ) unmade(skip, false);
        if (ticks % 100 == 0) for (Skipped skip; (skip = missing.poll()) != null; ) unmade(skip, false);
        for (Long cube; (cube = rebuilt.poll()) != null; ) {
            int cubeX = CubeKey.x(cube), cubeZ = CubeKey.z(cube);
            for (int level = Far.EDIT_LEVELS + 1; level <= Far.MAX_LEVEL; level++) {
                long key = Far.key(level, cubeX >> level, cubeZ >> level);
                notePreEditPrint(key);
                prints.edited(key, this::forget);
                retries.remove(key);
                stale.add(key);
            }
        }
        workers.giveWay(GIVE_WAY ? previewsAtWork.get() : 0);
        for (PreviewDone done; (done = previewsDone.poll()) != null; ) {
            long key = done.job.key;
            for (Session session : sessions.values()) {
                StandIn waits = session.standIns.get(key);
                if (waits == null || waits.made != null) continue;
                if (done.made != null) session.queue(done.made);
                else if (waits.job == done.job) {
                    session.dropStandIn(key);
                    // The real column was there first: the client may use the stand-in's place for another. One that failed is not said, or it would only fail again.
                    if (cache.containsKey(key)) session.refuseStandIn(key);
                }
            }
        }
        for (Made done; (done = made.poll()) != null; ) {
            // A guess that ends after the real column of the same ground was made: that one goes in its place. On a mixed
            // LAN host it may be encoded on the tick then, which is accepted.
            if (done.column.provisional) {
                Entry real = cache.get(done.column.key);
                if (real != null && real.epoch == cache.epoch(done.column.key)) done = new Made(done.session, done.request, real, real.epoch, done.remake);
            }
            if (done.remake) {
                remade(done);
                continue;
            }
            // Its ground changed while it was made: it may show it as it was, and an older make can come after a newer one.
            // It goes out all the same, so an area that changes all the time still shows, and is made once more.
            boolean outOfDate = cache.epoch(done.column.key) != done.epoch;
            if (done.session != null) {
                // Nobody's any more if the client let it go meanwhile.
                if (!done.session.gone && done.session.outbox.finish(done.column, done.request)) {
                    done.session.outboxTook(done.column);
                    if (outOfDate) remakeForAll(done.column.key);
                }
                continue;
            }
            if (outOfDate) remakeForAll(done.column.key);
            long key = done.column.key;
            retries.remove(key);
            for (Session session : sessions.values()) {
                // One made before the edit and still to be sent goes out as it is now, in its own place.
                if (session.outbox.finished(key) || session.sent.contains(key) || session.held.containsKey(key))
                    session.newest(done.column, session.edits);
            }
        }
        if (!closed) tryAgain();
        if (!stale.isEmpty()) {
            for (LongIterator it = stale.iterator(); it.hasNext(); ) {
                long key = it.nextLong();
                boolean held = false;
                held = holdsForEdit(key);
                if (held) workers.execute(() -> make(null, key, false, 0));
                else prints.dropped(key);
            }
            stale.clear();
        }
        if (!closed) remakeGuesses();
        Set<UUID> present = new HashSet<>();
        for (ServerPlayer player : players) {
            Session session = sessions.get(player.getUUID());
            if (session == null || session.connection != player.connection) continue;
            present.add(player.getUUID());
            session.at(player.getBlockX(), player.getBlockZ());
            ResourceKey<Level> dimension = player.serverLevel().dimension();
            boolean local = LocalPipe.isLocal(player, dimension);
            session.remote = !local;
            session.tick();
            int previewLimit = local ? LOCAL_PREVIEWS_PER_TICK : PREVIEWS_PER_TICK;
            int sendLimit = local ? LOCAL_SEND_PER_TICK : SEND_PER_TICK;
            int allowed = Throttle.allowance(player), bytes = allowed, n = 0;
            if (bytes > 0) bytes -= sendRefused(player, session);
            // Edits the player can see have a small share of their own, ahead of everything a new view brings.
            for (int left = bytes, share = left / EDIT_SHARE; n < Math.max(1, sendLimit / EDIT_SHARE) && bytes > 0 && left - bytes <= share && !session.edits.isEmpty(); ) {
                int sent = sendEdit(player, session, dimension, local);
                if (sent < 0) continue;
                bytes -= sent;
                n++;
            }
            if (ticks % 200 == 0 || Math.abs((long) session.bx - session.sweptX) >= Far.width(Far.MAX_LEVEL) || Math.abs((long) session.bz - session.sweptZ) >= Far.width(Far.MAX_LEVEL))
                session.sweepStandIns(session.bx, session.bz, this::nearer);
            // Stand-ins first: they are what fills the view at once. For a remote player that is those in view, then a share
            // of the tick for the rest, so the ground looked at does not wait behind stand-ins for what is behind the player.
            session.standInsLeft = previewLimit;
            if (local) bytes -= sendStandIns(player, session, dimension, true, false, bytes);
            else {
                bytes -= sendStandIns(player, session, dimension, false, true, bytes);
                bytes -= sendStandIns(player, session, dimension, false, false, Math.min(bytes, allowed / STAND_IN_SHARE));
            }
            while (n < sendLimit && bytes > 0) {
                FarOutbox.Item next = session.outbox.take();
                if (next == null) break;
                // Finished for a place the player has since left: skipped, as it is when that shows before it is made.
                if (!wantedAt(next.key, next.zoomed, session.bx, session.bz)) {
                    skipped.incrementAndGet();
                    session.refuse(next);
                    session.unsent(next);
                    continue;
                }
                session.sent.add(next.key);
                session.dropStandIn(next.key);
                waitsNoMore(session, next.key);
                bytes -= send(player, session, dimension, local, next.column);
                n++;
            }
            // What the view left over goes to the rest of the stand-ins and edits.
            bytes -= sendStandIns(player, session, dimension, local, false, bytes);
            while (n < sendLimit && bytes > 0 && !session.edits.isEmpty()) {
                int sent = sendEdit(player, session, dimension, local);
                if (sent < 0) continue;
                bytes -= sent;
                n++;
            }
            // Provisional columns made again, once nothing else is ready to go.
            while (n < sendLimit && bytes > 0 && !session.later.isEmpty()) {
                Entry column = session.later.removeFirst();
                // Its ground has changed since: still followed, and made again.
                if (cache.epoch(column.key) != column.epoch || !session.held.containsKey(column.key)) continue;
                // A real column answers a request still waiting for it, which would send it once more.
                if (!column.provisional && session.outbox.contains(column.key) && !session.outbox.finished(column.key)) {
                    session.dropStandIn(column.key);
                    letGo(session, column.key);
                }
                bytes -= send(player, session, dimension, local, column);
                n++;
            }
            if (ticks % 200 == 0) sweep(session, player.getBlockX(), player.getBlockZ());
        }
        sessions.entrySet().removeIf(entry -> {
            if (present.contains(entry.getKey())) return false;
            end(entry.getValue());
            return true;
        });
        // After those who left: a player who came back again and again, each time with a new count of jobs, piled them up.
        discardUnwanted();
    }

    /** What a player was last sent of a column with a guess. */
    private static final class Held {
        long print;
        /** The tick the player was last near enough to want it. */
        int wanted;
    }

    /** Sends a column, noting whether its player now holds a guess. */
    private int send(ServerPlayer player, Session session, ResourceKey<Level> dimension, boolean local, Entry entry) {
        if (!entry.preview) {
            session.later.remove(entry.key);
            Entry edit = session.edits.get(entry.key);
            if (edit != null && !entry.older(edit)) session.edits.remove(entry.key);
            // What it holds is to be sent the edits to it, guessed or not.
            session.sent.add(entry.key);
            if (!entry.provisional) {
                if (session.held.remove(entry.key) != null && !holders.holds(entry.key)) guesses.drop(entry.key);
            } else {
                Held held = session.held.get(entry.key);
                if (held == null) session.held.put(entry.key, held = new Held());
                held.print = entry.guessPrint;
                held.wanted = ticks;
                guesses.follow(entry.key);
            }
        }
        return sendEntry(player, session, dimension, local, entry);
    }

    private void unhold(long key) {
        for (Session session : sessions.values()) {
            session.held.remove(key);
            session.later.remove(key);
        }
    }

    /** Forgets what a player has left too far behind to be holding still. */
    private void sweep(Session session, int bx, int bz) {
        session.sent.removeIf(key -> {
            if (Far.near(key, bx, bz)) return false;
            if (!session.held.containsKey(key)) session.later.remove(key);
            return true;
        });
        for (var it = session.held.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            Held held = entry.getValue();
            // In reach, not near: a zoomed view may show it, and have held it since it was sent from near.
            if (Far.inReach(entry.getLongKey(), bx, bz)) held.wanted = ticks;
            else if (ticks - held.wanted > LINGER) {
                session.later.remove(entry.getLongKey());
                it.remove();
            }
        }
    }

    /** A provisional column made again: for those who hold the guess, or have one still to be sent. */
    private void remade(Made done) {
        long key = done.column.key;
        // The ground changed while it was made: the edit's own remake is the one to send.
        if (cache.epoch(key) != done.column.epoch) {
            guesses.untried(key);
            return;
        }
        boolean news = false;
        for (Session session : sessions.values()) {
            if (!session.outbox.finished(key) && !session.held.containsKey(key)) continue;
            Entry waited = session.waits(key);
            if (session.newest(done.column, session.later)
                    && !(waited != null && waited.provisional && waited.guessPrint == done.column.guessPrint)) news = true;
        }
        if (!done.column.provisional) guesses.untried(key);
        else if (news) guesses.changed(key);
        else guesses.same(key);
        if (!news) unchanged.incrementAndGet();
    }

    private boolean holdsForEdit(long key) {
        for (Session session : sessions.values())
            if (session.sent.contains(key) || session.held.containsKey(key) || session.outbox.finished(key)) return true;
        return false;
    }

    /** Puts off the edit remakes that found no data, longer each time, and takes up those whose turn has come. */
    private void tryAgain() {
        // Before the new failures: only one under way is done with.
        for (Long key; (key = settled.poll()) != null; ) {
            Retry retry = retries.get((long) key);
            if (retry != null && retry.due == Integer.MAX_VALUE) retries.remove((long) key);
        }
        for (Long key; (key = lost.poll()) != null; ) {
            Retry retry = retries.get((long) key);
            if (retry == null) retries.put((long) key, retry = new Retry());
            retry.due = ticks + Math.min(FarGuesses.LONGEST_WAIT, 100 << Math.min(retry.tries++, 16));
        }
        for (int left = Math.min(retries.size(), RETRIES_A_TICK); left > 0; left--) {
            long key = retries.firstLongKey();
            Retry retry = retries.getAndMoveToLast(key);
            boolean underWay = retry.due == Integer.MAX_VALUE;
            if (ticks < retry.due && !underWay) continue;
            if (!holdsForEdit(key)) retries.remove(key);
            else if (!underWay) {
                retry.due = Integer.MAX_VALUE; // until it is made or fails again
                stale.add(key);
            }
        }
    }

    /**
     * Asks after the data of the provisional columns, and makes those again whose data is there: as many at once as
     * there are far workers, but only a couple while players' columns wait, which these must not hold up.
     */
    private void remakeGuesses() {
        for (Long key; (key = unremade.poll()) != null; ) guesses.failed(key);
        guesses.begin(ticks, holders, this::unhold);
        if (guesses.size() == 0) return;
        if (ticks % 20 == 0) {
            boolean moved = false;
            for (Session session : sessions.values()) {
                if (Math.abs((long) session.bx - session.rankedX) <= 512 && Math.abs((long) session.bz - session.rankedZ) <= 512) continue;
                session.rankedX = session.bx;
                session.rankedZ = session.bz;
                moved = true;
            }
            if (moved) guesses.rank(holders);
        }
        java.util.function.LongPredicate dataReady = key -> generator.farDataReady(Far.level(key), Far.x(key), Far.z(key));
        // Read once: quick ones finish as more are given out.
        for (int room = (waitingColumns.get() > 0 ? REMADE_WHILE_WAITING : WORKERS) - remaking.get(); room > 0; room--) {
            long key = guesses.next(holders, dataReady);
            if (key == FarSchedule.NONE) break;
            remake(key);
        }
        guesses.ask(holders, dataReady);
    }

    /** Has a column that went out as it was before an edit made again, and sent to whoever holds it even if it comes out as others had it. */
    private void remakeForAll(long key) {
        prints.differ(key);
        stale.add(key);
    }

    /**
     * Whether data that could not be had is behind a failure, however far it is wrapped. Looks at most 32 causes
     * deep, as a chain can lead back to itself.
     */
    static boolean isMissingTerrain(@Nullable Throwable failure) {
        for (int depth = 0; failure != null && depth < 32; depth++, failure = failure.getCause())
            if (failure instanceof MissingTerrainException) return true;
        return false;
    }

    /** A column asked for that was not made: its player may ask for it again, and with {@code say} is told to. */
    private void unmade(Skipped skip, boolean say) {
        FarOutbox.Item item = skip.session.outbox.item(skip.key);
        if (!skip.session.gone && skip.session.outbox.drop(skip.key, skip.request) && say) skip.session.refuse(item);
    }

    /** Whether a column is worth making or sending to a player at a place; {@code zoomed} for one a zoomed view asked for. */
    private static boolean wantedAt(long key, boolean zoomed, int bx, int bz) { return zoomed ? Far.inReach(key, bx, bz) : Far.near(key, bx, bz); }

    /**
     * Sends stand-ins that are ready, in the order they were asked for, up to {@code most} bytes; only those in view of
     * a player if {@code inView}. Returns the bytes they took. A remote player is sent the real column instead if that
     * is at hand by now: it is no larger, and sending both spent the connection twice on one place.
     */
    private int sendStandIns(ServerPlayer player, Session session, ResourceKey<Level> dimension, boolean local, boolean inView, int most) {
        int spent = 0;
        double yaw = Math.toRadians(player.getYRot()), lookX = -Math.sin(yaw), lookZ = Math.cos(yaw);
        int look = inView ? PREVIEW_LOOK : Integer.MAX_VALUE;
        for (var it = session.ready.values().iterator(); session.standInsLeft > 0 && spent < most && it.hasNext() && look-- > 0; ) {
            StandIn waited = it.next();
            Entry standIn = waited.made;
            if (inView && !inView(standIn.key, session.bx, session.bz, lookX, lookZ)) continue;
            it.remove();
            session.standIns.remove(standIn.key);
            // One whose real column went out already is dropped, and one for a place left behind.
            if (session.sent.contains(standIn.key)) continue;
            if (!waited.wantedAt(standIn.key, session.bx, session.bz)) { session.refuseStandIn(standIn.key); continue; }
            Entry real = local ? null : cache.get(standIn.key);
            if (real != null && real.encoded()) {
                letGo(session, standIn.key);
                session.sent.add(standIn.key);
                spent += send(player, session, dimension, false, real);
            } else {
                spent += send(player, session, dimension, local, standIn);
                previewsSent.incrementAndGet();
            }
            session.standInsLeft--;
        }
        return spent;
    }

    /** Whether a column is within 60 degrees of where a player looks, or right round the player, as the client counts its view. */
    private static boolean inView(long key, int bx, int bz, double lookX, double lookZ) {
        int width = Far.width(Far.level(key));
        double x = (Far.x(key) + 0.5) * width - bx, z = (Far.z(key) + 0.5) * width - bz, length = Math.sqrt(x * x + z * z);
        return length < width || x * lookX + z * lookZ >= 0.5 * length;
    }

    /** Sends the edited column waiting longest; the bytes it took, or -1 if the player has left it behind since. */
    private int sendEdit(ServerPlayer player, Session session, ResourceKey<Level> dimension, boolean local) {
        Entry column = session.edits.removeFirst();
        return session.sent.contains(column.key) || session.held.containsKey(column.key) ? send(player, session, dimension, local, column) : -1;
    }

    /** Tells a client which columns and stand-ins it asked for will not come, in one packet; returns its size. */
    private static int sendRefused(ServerPlayer player, Session session) {
        if (session.refused.isEmpty() && session.refusedStandIns.isEmpty()) return 0;
        if (!Platform.INSTANCE.canSendToPlayer(player, CubePayloads.FarRefused.TYPE)) {
            session.refused.clear();
            session.refusedStandIns.clear();
            return 0;
        }
        var packet = new CubePayloads.FarRefused(first(session.refused), first(session.refusedStandIns));
        Platform.INSTANCE.sendToPlayer(player, packet);
        return packet.size();
    }

    /** Takes out as many keys as one packet holds, those longest there first. */
    private static long[] first(LongLinkedOpenHashSet keys) {
        long[] out = new long[Math.min(keys.size(), CubePayloads.FarRefused.MAX_KEYS)];
        for (int i = 0; i < out.length; i++) out[i] = keys.removeFirstLong();
        return out;
    }

    private int sendEntry(ServerPlayer player, Session session, ResourceKey<Level> dimension, boolean local, Entry entry) {
        CubePayloads.FarAsOf said = entry.preview ? null : said(session, entry);
        if (local && entry.hasDirect() && LocalPipe.sendFar(dimension, entry.toLocal(said))) return 0;
        CubePayloads.FarColumnData wire = wire(entry);
        int size = wire.size();
        if (said != null && said != session.said && Platform.INSTANCE.canSendToPlayer(player, CubePayloads.FarAsOf.TYPE)) {
            Platform.INSTANCE.sendToPlayer(player, session.said = said);
            size += CubePayloads.FarAsOf.SIZE;
        }
        boolean deep = wire.deep() && Platform.INSTANCE.canSendToPlayer(player, CubePayloads.FarDeepColumn.TYPE);
        Platform.INSTANCE.sendToPlayer(player, deep ? new CubePayloads.FarDeepColumn(wire) : wire);
        return deep ? size : size - wire.depths().length;
    }

    public int cached() { return cache.size(); }
    /** For tests: stand-ins kept. */
    int previewCached() { return previewCache.size(); }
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
    /** Columns asked for again and only said to be the same. */
    public int same() { return same; }
    /** Edited columns remade the same as before, so not sent again. */
    public int unchanged() { return unchanged.get(); }

    public void close() {
        awaitScan();
        closed = true;
        workers.shutdownNow();
        previewWorkers.shutdownNow();
        edgeWorkers.shutdownNow();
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
        retries.clear();
        lanes = new Session[0];
        if (store != null) store.close();
    }
}
