package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntBinaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Real fields drawn as fields (#343), in worlds pinned to {@link #PIN}. On WorldCover cropland, where Fields of The
 * World has a field, the field gets one crop, a grass strip at its edges and, where the country has them, a hedge or a
 * row of trees. In hedge country, fields mapped as grassland get the strip and the hedge too and keep their grass.
 * Elsewhere the ground is as before.
 *
 * <p>Each column is decided once, with its ground: the ground itself, and a {@link Plot} saying what stands on it and
 * what it looks like from far off. Plants, far columns and saved cubes read that decision; none decides again.
 *
 * <p>A field's crop depends on its own name alone: a number made from the name, and the part of the world the 100 km
 * satellite square the name starts with lies in. So one field has one crop wherever it is asked from, across every
 * border. Which columns get fields at all also follows the column's own climate and slope.
 *
 * <p>A square is loaded on its own thread, and ground waits {@value #PATIENCE} ms for it at most; after that the cube or
 * column is tried again later, while the load goes on. A failed load is tried again, less and less often, and near
 * ground waits through it. It is made as green farmland only once nothing at all has come from the host for
 * {@value #SILENCE} ms of asking, or once one square has failed for as long, while others may load; a square that comes
 * from the host ends the first, and loading that square the second. Nothing made so is kept as an answer, but cubes saved
 * in the meantime stay green. Offline, and where the file stays unreadable, the ground is green at once and stays so. A
 * far column never waits for a host that fails: it is made without the fields and marked to be made again. The server
 * thread never waits.
 */
final class FieldRules {
    /** The value of {@code earth.farmland} for real fields. */
    static final String PIN = EarthGenerator.FARMLAND_FIELDS;
    /** Far levels up to this one show each field's own crop colour; coarser ones patches, without reading fields. */
    static final int LAST_FIELD_LEVEL = 4;

    /** Degrees to a side of the squares fields are asked for in: a few kilometres. */
    static final double CELL = 0.04;
    /** Squares, and cube columns' plots, kept. */
    private static final int MOST_CELLS = 128, MOST_COLUMNS = 4096;
    /**
     * The most a hillside may rise over two blocks, along x and z summed, for a field to lie on it. One block's steps say
     * nothing of it: a ledge on a steep face is level, and a gentle slope steps two blocks here and there.
     */
    static final int STEEPEST = 2;
    /** How far into a field its grass strip reaches, and the edge lines with it, in blocks. */
    private static final double STRIP = 1.5, NEAR_EDGE = 3.5;
    /** A voxel this many blocks across or wider draws no strips and nothing between fields. */
    private static final int NO_EDGES = 4;
    /** How far into a field the machines turn, in blocks, and the blocks across a patch of another tone. */
    private static final double HEADLAND = 3, PATCH = 28;
    /** How far round a column a field's edge is looked for, in blocks: past the strip, and past where bales may lie. */
    private static final double EDGE_BLOCKS = 4;
    /** The most ground between samples when asking whether a square of blocks has its fields, and squares round the Earth. */
    private static final int SAMPLE_METRES = 1000, TURN = (int) Math.round(360 / CELL);
    /** The blocks between samples of a box at a folded map's edge, and the latitude past which nothing is farmed. */
    private static final int EDGE_STEP = 16, LAST_CROPLAND = 75;
    /**
     * How long a square that failed is left alone, doubling each time it fails again: up to the short pause while the
     * host may only be having a hiccup, up to the longest once it has been away; milliseconds.
     */
    static final long FIRST_PAUSE = 5_000, SHORT_PAUSE = 15_000, LONGEST_PAUSE = 240_000;
    /** How long ground waits for a square on its way, and how long nothing must come from the host for it to be away. */
    static final long PATIENCE = 2_000, SILENCE = 60_000;
    /**
     * The longest there may be between two asks of one stretch of failures: well above the longest a cube waits before
     * it is tried again, which is a minute.
     */
    static final long ASKING = 3 * SILENCE;
    /** The fewest times a square has failed before ground over it is made without it. */
    private static final int SQUARE_TRIES = 3;
    /** The longest ground made without fields is used again before it is made afresh, in milliseconds. */
    private static final long KEPT_LACKING = 10_000;
    /** How often a square whose file does not read is asked for before it is taken to have none. */
    private static final int UNREADABLE_TRIES = 3;

    /** What a field is sown with, in the order of each {@link Region}'s shares. Soya counts as potatoes, vegetables as beet. */
    enum Sown { CEREAL, MAIZE, BEET, POTATOES, RAPESEED, FLAX, GRASS, FALLOW }

    /**
     * How a field looks: its crop, and for cereals the state of its season. {@code farTop} is the block whose colour
     * from the top is nearest to what the field's blocks average seen at a slant (its plants, and the ground between them).
     */
    enum Crop {
        /** Ripe wheat. A younger crop would go on growing and leave its far colour behind, so every crop is grown. */
        RIPE, STUBBLE, PLOUGHED,
        /** Large ferns, dark and two blocks high. */
        MAIZE,
        /** Carrot tops stand in for sugar beet and vegetables. */
        BEET, POTATOES,
        /** Sunflowers, for the yellow of rape in flower. */
        RAPESEED, FLAX, GRASS, FALLOW
    }

    enum Bound { NONE, HEDGE, TREES }

    /** The tree cover of a column of a row of trees and of a shelter belt, percent. */
    static final int ROW_TREES = 180, BELT_TREES = 900;

    /**
     * A part of the world: how many fields in a hundred grow each {@link Crop}, how many have a hedge or trees, and the
     * blocks across its fields, for the patches drawn where no fields are read.
     */
    enum Region {
        // Shares in a hundred of each Sown. Normandy, the polders, Lombardy and Iowa are from public crop areas (see
        // docs/FIELDS.md); the others are estimates.
        BOCAGE(new int[] {46, 21, 2, 5, 10, 6, 9, 1}, Bound.HEDGE, 60, 256),
        BRITISH(new int[] {40, 4, 6, 4, 6, 0, 38, 2}, Bound.HEDGE, 60, 288),
        LOW_COUNTRIES(new int[] {27, 5, 38, 19, 0, 1, 9, 1}, Bound.TREES, 12, 256),
        PO_VALLEY(new int[] {25, 35, 3, 6, 0, 0, 30, 1}, Bound.TREES, 20, 256),
        MEDITERRANEAN(new int[] {60, 6, 8, 2, 0, 0, 6, 18}, Bound.NONE, 0, 288),
        EUROPE(new int[] {52, 12, 8, 4, 8, 0, 13, 3}, Bound.NONE, 0, 384),
        CORN_BELT(new int[] {1, 52, 1, 41, 0, 0, 4, 1}, Bound.NONE, 0, 512),
        NORTH_AMERICA(new int[] {40, 25, 3, 22, 0, 0, 6, 4}, Bound.NONE, 0, 512),
        SOUTH_ASIA(new int[] {70, 8, 12, 0, 0, 0, 5, 5}, Bound.NONE, 0, 256),
        ELSEWHERE(new int[] {45, 15, 10, 6, 0, 0, 16, 8}, Bound.NONE, 0, 384);

        private final int[] shares;
        final Bound bound;
        private final int bounded;
        final int patch;

        Region(int[] shares, Bound bound, int bounded, int patch) {
            this.shares = shares;
            this.bound = bound;
            this.bounded = bounded;
            this.patch = patch;
        }

        static Region at(double latitude, double longitude) {
            if (latitude >= 45.5 && latitude < 50 && longitude >= -5.5 && longitude < 0.9) return BOCAGE;
            if (latitude >= 50 && latitude < 59 && longitude >= -10.7 && longitude < 1.6) return BRITISH;
            if (latitude >= 50.5 && latitude < 53.8 && longitude >= 2.5 && longitude < 7.3) return LOW_COUNTRIES;
            if (latitude >= 44.3 && latitude < 46 && longitude >= 7 && longitude < 13) return PO_VALLEY;
            if (latitude >= 30 && latitude < 44.3 && longitude >= -10 && longitude < 40) return MEDITERRANEAN;
            if (latitude >= 44.3 && latitude < 66 && longitude >= -10 && longitude < 60) return EUROPE;
            // Not central Kansas, south-west of the maize: that is wheat country.
            if (latitude >= 37 && latitude < 47 && longitude >= -100 && longitude < -80.5 && !(latitude < 40 && longitude < -96.5)) return CORN_BELT;
            if (latitude >= 15 && longitude >= -140 && longitude < -52) return NORTH_AMERICA;
            if (latitude >= 5 && latitude < 37 && longitude >= 60 && longitude < 98) return SOUTH_ASIA;
            return ELSEWHERE;
        }

        /** Whether rows of trees may stand near a place: the regions that have them, with room for a square's reach. */
        static boolean treeRowsNear(double latitude, double longitude) {
            return latitude >= 49 && latitude < 55.3 && longitude >= 1 && longitude < 8.8
                    || latitude >= 42.8 && latitude < 47.5 && longitude >= 5.5 && longitude < 14.5;
        }

        Crop crop(long id) {
            int roll = (int) Long.remainderUnsigned(id, 100), sum = 0;
            for (Sown sown : Sown.values()) if (roll < (sum += shares[sown.ordinal()])) return look(sown, id);
            return Crop.GRASS;
        }

        /** Cereals in late summer: of ten fields six ripe, three cut and one ploughed again. */
        private static Crop look(Sown sown, long id) {
            return switch (sown) {
                case CEREAL -> {
                    int state = (int) Long.remainderUnsigned(id >>> 41, 10);
                    yield state < 6 ? Crop.RIPE : state < 9 ? Crop.STUBBLE : Crop.PLOUGHED;
                }
                case MAIZE -> Crop.MAIZE;
                case BEET -> Crop.BEET;
                case POTATOES -> Crop.POTATOES;
                case RAPESEED -> Crop.RAPESEED;
                case FLAX -> Crop.FLAX;
                case GRASS -> Crop.GRASS;
                case FALLOW -> Crop.FALLOW;
            };
        }

        Bound bound(long id) { return Long.remainderUnsigned(id >>> 17, 100) < bounded ? bound : Bound.NONE; }
    }

    /** The letters of UTM's 100 km squares from west to east, in turn by zone. */
    private static final String[] COLUMNS = {"ABCDEFGH", "JKLMNPQR", "STUVWXYZ"};

    /** The part of the world a field's name places it in. */
    static Region region(String name) {
        // A tile of the source names its fields "<square>_..._n": one square, one region.
        int cut = name.indexOf('_');
        String key = cut < 0 ? name : name.substring(0, cut);
        Region known = REGIONS.get(key);
        if (known != null) return known;
        if (REGIONS.size() >= 4096) REGIONS.clear();
        return REGIONS.computeIfAbsent(key, k -> placed(name));
    }

    private static final ConcurrentHashMap<String, Region> REGIONS = new ConcurrentHashMap<>();

    private static Region placed(String name) {
        double[] at = square(name);
        return at == null ? Region.ELSEWHERE : Region.at(at[0], at[1]);
    }

    /**
     * The middle, roughly, of the satellite square a name such as {@code 30UYV_0_0-35518} starts with: its UTM zone, its
     * latitude band and its 100 km square's two letters. Null for a name of another shape.
     */
    @Nullable static double[] square(String name) {
        int digits = 0;
        while (digits < name.length() && digits < 2 && Character.isDigit(name.charAt(digits))) digits++;
        if (digits == 0 || name.length() < digits + 3) return null;
        int zone = Integer.parseInt(name.substring(0, digits));
        if (zone < 1 || zone > 60) return null;
        int band = "CDEFGHJKLMNPQRSTUVWX".indexOf(name.charAt(digits));
        int column = COLUMNS[(zone - 1) % 3].indexOf(name.charAt(digits + 1));
        int row = "ABCDEFGHJKLMNPQRSTUV".indexOf(name.charAt(digits + 2));
        if (band < 0 || column < 0 || row < 0) return null;
        // Rows repeat every 2,000 km, and start five letters on in even zones; the band says which repeat.
        if (zone % 2 == 0) row = (row + 15) % 20;
        double middle = -76 + 8 * band, south = middle < 0 ? 10_000_000 : 0, expected = south + middle * 111_132;
        double northing = row * 100_000.0 + 50_000;
        northing += Math.round((expected - northing) / 2_000_000) * 2_000_000.0;
        double latitude = (northing - south) / 111_132;
        double east = (column + 1) * 100_000.0 + 50_000 - 500_000;
        return new double[] {latitude, zone * 6 - 183 + east / (111_320 * Math.cos(Math.toRadians(latitude)))};
    }

    /** Where what a thread lacks is noted: the generator's one list, for all the data it can lack. */
    interface Noted {
        /** A mark that moves whenever the calling thread makes or uses something that lacks data. */
        long mark();

        /** Notes that what the calling thread is making may be used only while {@code good} says so. */
        void lacks(BooleanSupplier good);
    }

    /** Counts only, for rules with no generator. */
    private static Noted counted() {
        ThreadLocal<long[]> count = ThreadLocal.withInitial(() -> new long[1]);
        return new Noted() {
            @Override public long mark() { return count.get()[0]; }
            @Override public void lacks(BooleanSupplier good) { count.get()[0]++; }
        };
    }

    /** The fields over a box, as {@link FieldShapes#area} gives them. */
    interface Areas {
        Lookup area(double south, double west, double north, double east);

        /** As {@link FieldShapes#replies}; -1 where that cannot be told, and every box that comes is taken for a reply. */
        default long replies() { return -1; }
    }

    /** As {@link FieldShapes.Area#at}. */
    interface Lookup {
        FieldShapes.Hit at(double latitude, double longitude);

        /** The same, looking for the field's edge no further than this. */
        default FieldShapes.Hit at(double latitude, double longitude, double reachMetres) { return at(latitude, longitude); }

        /** As {@link FieldShapes.Area#border}; without the outlines, the one field the column is in. */
        default FieldShapes.Border border(double latitude, double longitude, double reachMetres) {
            FieldShapes.Hit hit = at(latitude, longitude, reachMetres);
            return hit.inField() ? new FieldShapes.Border(hit.id(), hit.name(), -hit.edgeMetres(), 0, null, FieldShapes.Border.FAR, hit.eastWest())
                    : FieldShapes.Border.NONE;
        }
    }

    private static final Lookup NOTHING = (latitude, longitude) -> FieldShapes.Hit.NONE;

    /** Fields that could not be had yet; a kind of missing terrain, so that whoever waits for that waits for this. */
    static final class Missing extends MissingTerrainException {
        private static final long serialVersionUID = 1L;
        Missing(String message) { super(message); }
        Missing(MissingTerrainException why) { super(why.getMessage(), why.trouble()); }
    }

    /**
     * What one column's field puts there, decided with its ground.
     *
     * @param soil   the ground the decision set, which must still be there for the rest to hold; null for nothing
     * @param plant  what stands on it, or null
     * @param above  what stands on that, or null
     * @param farTop what a far column shows instead of the soil, where it draws no plants; or null
     */
    record Plot(@Nullable Block soil, @Nullable BlockState plant, @Nullable BlockState above, @Nullable BlockState farTop) {
        static final Plot NONE = new Plot(null, null, null, null);
    }

    /** A plot worked out again, and whether it was made without fields it wanted. */
    record Decided(Plot plot, boolean lacked) {}

    private record Recent(long key, Lookup lookup) {}

    /**
     * A square that has not loaded: when it may be asked for again and how long that pause is, when its stretch of
     * failures began and last went on, how often it failed in it, and whether a good square has already had it asked for
     * ahead of its pause.
     */
    private record Failure(long until, long pause, MissingTerrainException why, long first, long last, int tries, boolean released) {
        /** Whether this square alone has failed long enough for ground to be made without it. */
        boolean givenUp() { return tries >= SQUARE_TRIES && last - first >= SILENCE; }
    }

    /** What a thread is making: what each of the calls below sets for its own length and then puts back. */
    private record Loading(CompletableFuture<Lookup> lookup, long started) {}

    record Scope(boolean reading, boolean far, boolean column, boolean missed, Plot plot, long wanted, long onGrass, long inField,
                 @Nullable DoubleSupplier meadow, @Nullable Crop crop) {}

    /** What a thread is making, and its last answers. */
    private static final class Work {
        /** Whether the surface being made is one that is drawn; false for probes such as a biome search. */
        boolean reading;
        /** Whether a column that lacks fields is drawn without them, as a far column is; otherwise it throws. */
        boolean far;
        /** Whether a far column is being made, whatever surface of it is. */
        boolean column;
        /** Whether fields were wanted and could not be had. */
        boolean missed;
        /** The column whose plot is wanted, and that plot. Decisions for other columns leave it alone. */
        long wanted;
        Plot plot = Plot.NONE;
        /** The column of the surface being made, where it was decided to have something standing on grass. */
        long onGrass = NOWHERE;
        /** The column last drawn from a field, whose step faces {@link #edged} may dress. */
        long inField = NOWHERE;
        /**
         * Where that column's field is grassland in hedge country, where nothing but the hedge stands high, how its
         * hillside rises; else null.
         */
        @Nullable DoubleSupplier meadow;
        /** The crop of that column, or null in a field's strip and in grassland. */
        @Nullable Crop crop;
        final long[] columns = new long[1 << 10];
        final FieldShapes.Hit[] hits = new FieldShapes.Hit[1 << 10];
        final boolean[] edged = new boolean[1 << 10];
        /** The last chunk whose plots were looked up. */
        long chunk;
        @Nullable Plot[] chunkPlots;

        Scope enter() { return new Scope(reading, far, column, missed, plot, wanted, onGrass, inField, meadow, crop); }

        void leave(Scope was) {
            reading = was.reading;
            far = was.far;
            column = was.column;
            missed = was.missed;
            plot = was.plot;
            wanted = was.wanted;
            onGrass = was.onGrass;
            inField = was.inField;
            meadow = was.meadow;
            crop = was.crop;
        }

        void want(int x, int z) {
            wanted = packed(x, z);
            plot = Plot.NONE;
        }

        void decide(int x, int z, Plot made) {
            if (made.plant() != null && made.soil() == Blocks.GRASS_BLOCK) onGrass = packed(x, z);
            if (wanted == packed(x, z)) plot = made;
        }
    }

    private static final long NOWHERE = Long.MIN_VALUE;

    private static long packed(int x, int z) { return (long) x << 32 | z & 0xFFFFFFFFL; }

    private final Noted noted;
    private final Areas areas;
    private final boolean online;
    private final GlobeProjection grid;
    private final RotatingCache<Long, Lookup> cells = new RotatingCache<>(MOST_CELLS);
    private final ConcurrentHashMap<Long, Loading> loading = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Failure> failures = new ConcurrentHashMap<>();
    /** How often each square's file did not read. */
    private final ConcurrentHashMap<Long, Integer> unreadable = new ConcurrentHashMap<>();
    /**
     * The host, not a square: since when nothing has come from it (-1 while it answers), its last failure and answer,
     * whether it is away, and how often it has come back.
     */
    private long silentSince = -1, lastSilent, lastAnswer = Long.MIN_VALUE;
    private volatile boolean away;
    private final AtomicLong answers = new AtomicLong();
    @Nullable private volatile Unheard unheard;
    /** Whether a load has failed since a square last came from the host, and whether the host was away in that time. */
    private boolean failedSince, wasAway;
    /** Each cube column's plots as its near cubes were decided, by column in the chunk. */
    private final RotatingCache<Long, Plot[]> plots = new RotatingCache<>(MOST_COLUMNS);
    private final ThreadLocal<Recent> recent = new ThreadLocal<>();
    private final ThreadLocal<Work> work = ThreadLocal.withInitial(Work::new);
    /** Milliseconds, for the pauses after failures and the host's silence. */
    LongSupplier clock = () -> System.nanoTime() / 1_000_000;
    /** As {@link #PATIENCE}. */
    long patience = PATIENCE;

    /** The land cover at a column, by WorldCover's classes; null where none is read. */
    @Nullable IntBinaryOperator cover;
    /** Whether each field asked about is mapped as grassland. */
    private final ConcurrentHashMap<List<FieldShapes.Spot>, Boolean> grassed = new ConcurrentHashMap<>();
    private static final int MOST_FIELDS = 1 << 14;

    FieldRules(Areas areas, boolean online, GlobeProjection grid) {
        this(areas, online, grid, counted());
    }

    FieldRules(Areas areas, boolean online, GlobeProjection grid, Noted noted) {
        this.noted = noted;
        this.areas = areas;
        this.online = online;
        this.grid = grid;
    }

    // What the thread is making ------------------------------------------------------------------

    /**
     * Makes a surface only to ask about it, whatever the thread is making: no field is read for it, and nothing the
     * thread is making hears of it.
     */
    <T> T probing(Supplier<T> make) {
        Work now = work.get();
        Scope was = now.enter();
        now.reading = false;
        try { return make.get(); }
        finally { now.leave(was); }
    }

    /** Makes a surface that is drawn, so that fields count for it. */
    <T> T reading(Supplier<T> make) {
        Work now = work.get();
        boolean was = now.reading;
        now.reading = true;
        now.inField = NOWHERE;
        try { return make.get(); }
        finally { now.reading = was; }
    }

    /**
     * Makes a surface that is kept or shared, such as the one trees are placed by: it has its fields or it throws,
     * even while a far column is being made.
     */
    <T> T exact(Supplier<T> make) {
        Work now = work.get();
        boolean reading = now.reading, far = now.far, missed = now.missed;
        now.reading = true;
        now.far = false;
        try { return make.get(); }
        finally {
            now.reading = reading;
            now.far = far;
            now.missed = missed;
        }
    }

    /** Makes the cover of a near column, which must have its fields, and keeps its plot. */
    Surface near(int x, int z, Supplier<Surface> make) {
        Work now = work.get();
        Scope was = now.enter();
        now.far = false;
        now.want(x, z);
        try {
            long mark = noted.mark();
            Surface made = make.get();
            Plot[] column = chunkPlots(now, x, z);
            if (column == null) {
                long key = chunk(x >> 4, z >> 4);
                Plot[] fresh = new Plot[256];
                column = plots.putIfAbsent(key, fresh);
                if (column == null) column = fresh;
                now.chunk = key;
                now.chunkPlots = column;
            }
            column[(z & 15) << 4 | x & 15] = noted.mark() == mark ? standing(made, now.plot) : null;
            return made;
        } finally { now.leave(was); }
    }

    private static long chunk(int cx, int cz) { return it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL); }

    /** The plots of a column's chunk, looked up once as a chunk's columns are gone through; or null. */
    @Nullable private Plot[] chunkPlots(Work now, int x, int z) {
        long key = chunk(x >> 4, z >> 4);
        // Looked up afresh at each chunk's first column, so that one dropped and made again is not written past.
        if (now.chunkPlots == null || now.chunk != key || (x & 15 | z & 15) == 0) {
            now.chunk = key;
            now.chunkPlots = plots.get(key);
        }
        return now.chunkPlots;
    }

    /** A near column's plot, or null when it is no longer kept. */
    @Nullable Plot known(int x, int z) {
        Plot[] column = chunkPlots(work.get(), x, z);
        return column == null ? null : column[(z & 15) << 4 | x & 15];
    }

    /** Makes a column's surface again and gives the plot that was decided with it. */
    Decided decided(int x, int z, Supplier<Surface> make) {
        Work now = work.get();
        Scope was = now.enter();
        now.reading = true;
        now.missed = false;
        now.want(x, z);
        Decided decided;
        try {
            Surface made = make.get();
            decided = new Decided(standing(made, now.plot), now.missed);
        } finally { now.leave(was); }
        // The column that asked lacks what its own surface lacked.
        if (decided.lacked) now.missed = true;
        return decided;
    }

    /** The plot, unless a later rule changed the ground it was made for. */
    private static Plot standing(Surface made, Plot plot) {
        return plot.soil() != null && made.top().is(plot.soil()) ? plot : Plot.NONE;
    }

    /** Starts a far column; give what this returns to {@link #endFar}. */
    Scope beginFar() {
        Work now = work.get();
        Scope was = now.enter();
        now.far = true;
        now.column = true;
        now.missed = false;
        return was;
    }

    /** Ends a far column: whether it lacks fields it wanted. */
    boolean endFar(Scope was) {
        Work now = work.get();
        boolean missed = now.missed;
        now.leave(was);
        return missed;
    }

    /**
     * Whether the far column being made may go on after this failure, which it then lacks. A field square that another
     * thread was loading for a near column fails with that thread's exception, so the failure is what tells.
     */
    boolean goesWithout(RuntimeException failure) {
        Work now = work.get();
        if (!now.far || !(failure instanceof Missing)) return false;
        now.missed = true;
        return true;
    }

    // The one decision ---------------------------------------------------------------------------

    /** Crops, strips and hedges only where the climate grows them: not in the cold, and not in rice country. */
    private static boolean grows(double temperature, double rain) {
        return !(temperature < -3) && !(rain > 1500 && temperature > 18);
    }

    /**
     * The ground of a cropland column, or null to leave it as it was: outside every field, on a steep hillside, in the
     * cold, and in rice country, where the paddies stay green.
     *
     * @param temperature the column's mean yearly temperature, °C
     * @param rain        its yearly rain, mm
     * @param voxel       the blocks a voxel is across: 1 up close
     * @param sketch      whether to draw patches and read no fields, as quick stand-ins do
     * @param hillside    how the ground round the column rises, as {@link #STEEPEST} counts it; asked only inside a field
     */
    @Nullable Surface cropland(int x, int z, double temperature, double rain, int slope, boolean rocky, int voxel, boolean sketch,
                               Holder<Biome> plains, DoubleSupplier hillside) {
        Work now = work.get();
        // Rice country keeps its green paddies, and gets only the banks between them.
        boolean crops = grows(temperature, rain), paddy = !crops && !(temperature < -3);
        if (!now.reading || !crops && !paddy) return null;
        // Patches read no fields: their voxels are wide, and their own steps are the hillside's slope.
        if (sketch || voxel > 1 << LAST_FIELD_LEVEL) return !crops || rocky || slope > STEEPEST ? null : patches(x, z, plains);
        // Rice country gets nothing but its banks: where none can be drawn, no field is read for it.
        if (paddy) {
            GeoPoint at = voxel < NO_EDGES ? grid.tryGeographic(x + 0.5, z + 0.5) : null;
            FieldEdges.Kind kind = at == null ? null : FieldEdges.kind(at.latitude(), at.longitude(), true);
            if (kind == null || kind == FieldEdges.Kind.NONE || kind == FieldEdges.Kind.OPEN) return null;
        }
        FieldShapes.Hit hit;
        try {
            hit = at(x, z, voxel < NO_EDGES);
        } catch (MissingTerrainException missing) {
            now.missed = true;
            if (!now.far) throw missing;
            // Green, as the near ground is made without them.
            return null;
        }
        double blocks = hit.inField() ? hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5) : 0;
        GeoPoint point = voxel < NO_EDGES && (!hit.inField() || blocks < NEAR_EDGE) ? grid.tryGeographic(x + 0.5, z + 0.5) : null;
        Stand stand = point == null ? null : standing(x, z, point, paddy, voxel);
        if (stand == null && (!crops || !hit.inField())) return null;
        if (hillside.getAsDouble() > STEEPEST) return null;
        now.meadow = null;
        now.crop = null;
        if (stand != null) {
            if (hit.inField()) now.inField = packed(x, z);
            return standing(stand, x, z, plains, dirt(), voxel);
        }
        now.inField = packed(x, z);
        Region region = region(hit.name());
        // Mown short, so that the strip shows between two fields of grass. Open fields have none: one crop meets the next.
        if (point != null && blocks < STRIP && FieldEdges.kind(point.latitude(), point.longitude(), false) != FieldEdges.Kind.OPEN) {
            return new Surface(plains, grass(), dirt(), 0, 0, 0, 0, 0, false);
        }
        Crop crop = region.crop(hit.id());
        now.crop = crop;
        BlockState planted = planted(crop);
        // Tracks, swaths and furrows are a block wide: only near ground draws them, as a wider voxel would sample them
        // into dashes. Patches are broad and are the same at every level.
        BlockState line = voxel == 1
                ? line(crop, hit.id(), x, z, hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5), alongX(x, z, hit)) : null;
        if (line != null) {
            now.decide(x, z, new Plot(line.getBlock(), null, null, line));
            return new Surface(plains, line, dirt(), 0, 0, 0, 0, 0, false);
        }
        if (planted != null) {
            Block soil = planted.getBlock() instanceof CropBlock ? Blocks.FARMLAND : Blocks.GRASS_BLOCK;
            now.decide(x, z, new Plot(soil, planted, upperHalf(planted), farColour(crop)));
            return new Surface(plains, soil.defaultBlockState(), dirt(), 0, 0, 0, 0, 0, false);
        }
        if (crop == Crop.STUBBLE) {
            // Bales left in rows, on bare earth: a path under a solid block would turn to dirt.
            if (voxel == 1 && Math.floorMod(x, 9) == 4 && Math.floorMod(z, 6) == 2
                    && hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5) > 3) {
                now.decide(x, z, new Plot(Blocks.ROOTED_DIRT, Blocks.HAY_BLOCK.defaultBlockState(), null, farColour(crop)));
                return new Surface(plains, Blocks.ROOTED_DIRT.defaultBlockState(), dirt(), 0, 0, 0, 0, 0, false);
            }
            // Noted, so that a path under a low crown can be turned to grass, as farmland is.
            now.decide(x, z, new Plot(Blocks.DIRT_PATH, null, null, farColour(crop)));
            return new Surface(plains, farColour(crop), dirt(), 0, 0, 0, 0, 0, false);
        }
        // Rooted dirt grows no grass, and unlike coarse dirt is left as it is in every world.
        if (crop == Crop.PLOUGHED) {
            return new Surface(plains, toned(hit.id(), x, z) ? turned() : farColour(crop), dirt(), 0, 0, 0, 0, 0, false);
        }
        return new Surface(plains, grass(), dirt(), 0, 0, 0, crop == Crop.GRASS ? 450 : 250, crop == Crop.GRASS ? 0 : 340, false);
    }

    /**
     * The ground of a grassland column: where the country has something between its fields, a mapped field gets its
     * edge and its mown strip, and everything inside it, and every other column, stays as it was made. No fields are
     * read where nothing stands between them.
     */
    Surface pasture(Surface made, int x, int z, double temperature, double rain, int voxel, boolean sketch, DoubleSupplier hillside) {
        Work now = work.get();
        if (!now.reading || sketch || voxel >= NO_EDGES || !grows(temperature, rain) || !made.top().is(Blocks.GRASS_BLOCK)) return made;
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return made;
        FieldEdges.Kind kind = FieldEdges.kind(point.latitude(), point.longitude(), false);
        // Banks are round the crops that hold water, and open country has nothing.
        if (kind == FieldEdges.Kind.NONE || kind == FieldEdges.Kind.OPEN || kind == FieldEdges.Kind.BUND) return made;
        FieldShapes.Hit hit;
        try {
            hit = at(x, z, point, true);
        } catch (MissingTerrainException missing) {
            now.missed = true;
            if (!now.far) throw missing;
            return made;
        }
        double blocks = hit.inField() ? hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5) : 0;
        Stand stand = !hit.inField() || blocks < NEAR_EDGE ? standing(x, z, point, false, voxel) : null;
        if (hit.inField()) {
            now.inField = packed(x, z);
            now.meadow = hillside;
            now.crop = null;
        } else if (stand == null) return made;
        // Deep in the field nothing changes but a step, so the hillside is not asked for here.
        if (stand == null && blocks >= STRIP || hillside.getAsDouble() > STEEPEST) return made;
        if (stand != null) return standing(stand, x, z, made.biome(), made.under(), voxel);
        return new Surface(made.biome(), made.top(), made.under(), 0, 0, 0, 0, 0, false);
    }

    // Between the fields ------------------------------------------------------------------------

    /** What stands on a column that is on an edge's line. */
    private enum Stand { HEDGE, WALL, DITCH, TRACK, ROW, BELT, BUND, FENCE, GATE }

    /**
     * What stands on a column for the edge it is on, or null off every line and in a line's openings. The same from
     * either of the edge's two fields, and whoever asks.
     *
     * @param voxel the blocks a voxel is across: a line is drawn no thinner, so that none falls between the samples
     */
    @Nullable private Stand standing(int x, int z, GeoPoint point, boolean paddy, int voxel) {
        FieldEdges.Kind kind = FieldEdges.kind(point.latitude(), point.longitude(), paddy);
        if (kind == FieldEdges.Kind.NONE || kind == FieldEdges.Kind.OPEN) return null;
        double block = grid.groundMetresPerBlock(x + 0.5, z + 0.5), width = Math.max(voxel, FieldEdges.WIDTH);
        double widest = kind == FieldEdges.Kind.BELT ? Math.max(voxel, FieldEdges.BELT_WIDTH) : width;
        FieldShapes.Border border = border(x, z, point, widest * block);
        if (border.metres() == FieldShapes.Border.FAR || !FieldEdges.on(border, block, widest)) return null;
        long pair = FieldEdges.pair(border);
        boolean own = FieldEdges.has(point.latitude(), point.longitude(), paddy, pair);
        if (kind == FieldEdges.Kind.BELT && own) return Stand.BELT;
        // A belt's width is a belt's alone: a fence is one line.
        if (widest > width && !FieldEdges.on(border, block, width)) return null;
        // A row of trees takes the place of a ditch or a margin where the region has such rows.
        if ((kind == FieldEdges.Kind.DITCH || kind == FieldEdges.Kind.MARGIN) && region(border.name()).bound(pair) == Bound.TREES) return Stand.ROW;
        // Openings, at even steps along the line, and one in every outline however short.
        boolean gate = border.gate() || FieldEdges.shared(border) && border.otherGate();
        int phase = Math.floorMod((alongX(x, z, border.eastWest()) ? x : z) + (int) (pair >>> 44), FieldEdges.GATES);
        return switch (kind) {
            case HEDGE -> own && phase >= 2 && !gate ? Stand.HEDGE : null;
            case WALL -> own && phase >= 2 && !gate ? Stand.WALL : null;
            case DITCH -> own && phase >= 2 && !gate ? Stand.DITCH : null;
            case BUND -> own ? Stand.BUND : null;
            case MARGIN, BELT -> {
                if (own) yield Stand.TRACK;
                boolean pasture = grassField(border.name(), border.id(), border.within())
                        || FieldEdges.shared(border) && grassField(border.otherName(), border.otherId(), border.otherWithin());
                yield !pasture ? null : phase == 0 || gate ? Stand.GATE : Stand.FENCE;
            }
            case NONE, OPEN -> null;
        };
    }

    /**
     * Whether a field is pasture: sown with grass, or mapped as grassland in most of the places asked inside it. The
     * same for every column of its outline in one of the source's tiles.
     */
    private boolean grassField(String name, long id, List<FieldShapes.Spot> within) {
        if (region(name).crop(id) == Crop.GRASS) return true;
        IntBinaryOperator mapped = cover;
        if (mapped == null || within.isEmpty()) return false;
        Boolean known = grassed.get(within);
        if (known != null) return known;
        int grass = 0;
        try {
            for (FieldShapes.Spot spot : within) {
                double[] at = grid.toBlock(spot.latitude(), spot.longitude());
                if (mapped.applyAsInt((int) Math.floor(at[0]), (int) Math.floor(at[1])) == WorldCoverSource.GRASSLAND) grass++;
            }
        } catch (MissingTerrainException missing) {
            // So that a far column goes on without it, as without the field itself.
            throw missing instanceof Missing ? missing : new Missing(missing);
        }
        if (grassed.size() >= MOST_FIELDS) grassed.clear();
        boolean mostly = grass * 2 > within.size();
        grassed.put(within, mostly);
        return mostly;
    }

    /** As {@link #standing}, which asks for land cover: data not to be had is a field not to be had. */
    @Nullable private Stand fencing(int x, int z) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return null;
        IntBinaryOperator mapped = cover;
        if (mapped != null) {
            // Only farmland and grassland are given fences.
            int code = mapped.applyAsInt(x, z);
            if (code != WorldCoverSource.CROPLAND && code != WorldCoverSource.GRASSLAND) return null;
        }
        return standing(x, z, point, false, 1);
    }

    private boolean fenced(int x, int z) {
        try {
            Stand stand = fencing(x, z);
            return stand == Stand.FENCE || stand == Stand.GATE;
        } catch (MissingTerrainException missing) {
            Work now = work.get();
            now.missed = true;
            if (!now.far) throw missing instanceof Missing ? missing : new Missing(missing);
            return false;
        }
    }

    /** The surface of a column something stands on; plants and blocks over it are left to the dressing. */
    private Surface standing(Stand stand, int x, int z, Holder<Biome> biome, BlockState under, int voxel) {
        Work now = work.get();
        BlockState top = grass();
        switch (stand) {
            case HEDGE -> {
                // The nearest far level past blocks draws no plants, so there the hedge is its leaves lying as ground.
                if (voxel == 2) top = leaves();
                else now.decide(x, z, hedge(x, z));
            }
            case WALL, BUND -> {
                boolean wall = stand == Stand.WALL;
                BlockState block = !wall ? Blocks.MUD_BRICK_SLAB.defaultBlockState()
                        : (Math.floorMod(x * 31 + z * 17, 5) == 0 ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE).defaultBlockState();
                BlockState seen = wall ? block : Blocks.PACKED_MUD.defaultBlockState();
                if (voxel == 2) top = seen;
                else now.decide(x, z, new Plot(Blocks.GRASS_BLOCK, block, null, seen));
            }
            case DITCH -> {
                top = Blocks.WATER.defaultBlockState();
                if (voxel == 1) now.inField = packed(x, z);
            }
            case TRACK -> {
                top = Blocks.DIRT_PATH.defaultBlockState();
                if (voxel == 1) now.decide(x, z, new Plot(Blocks.DIRT_PATH, null, null, top));
            }
            case ROW -> { return new Surface(biome, top, under, ROW_TREES, 0, 0, 0, 0, false); }
            case BELT -> { return new Surface(biome, top, under, BELT_TREES, 0, 0, 0, 0, false); }
            // Rails are too thin to show from far off.
            case FENCE, GATE -> { if (voxel == 1) now.decide(x, z, new Plot(Blocks.GRASS_BLOCK, rails(stand, x, z), null, null)); }
        }
        return new Surface(biome, top, under, 0, 0, 0, 0, 0, false);
    }

    /** A fence joined to the columns of its line beside it, or a gate across its line. */
    private BlockState rails(Stand stand, int x, int z) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        double block = grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        if (stand == Stand.GATE) {
            // The column's own outlines were read for it to be a gate, so they are at hand.
            boolean alongX = point == null || alongX(x, z, border(x, z, point, FieldEdges.WIDTH * block).eastWest());
            return Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.FACING, alongX ? Direction.NORTH : Direction.EAST);
        }
        return Blocks.OAK_FENCE.defaultBlockState()
                .setValue(FenceBlock.NORTH, fenced(x, z - 1)).setValue(FenceBlock.SOUTH, fenced(x, z + 1))
                .setValue(FenceBlock.WEST, fenced(x - 1, z)).setValue(FenceBlock.EAST, fenced(x + 1, z));
    }

    /**
     * The block of a column in one of a field's lines, or null between them: wheel tracks through wheat, rape and the
     * root crops, a ring of them where the machines turn at the field's edge, swaths of straw on stubble, furrows on
     * ploughed land and mown stripes on grass. They run in the field's line direction ({@link FieldShapes.Hit#eastWest}), on x or z.
     *
     * @param blocks how far the column is from the field's edge
     * @param alongX whether the field's line direction ({@link FieldShapes.Hit#eastWest}) runs along x
     */
    @Nullable private static BlockState line(Crop crop, long id, int x, int z, double blocks, boolean alongX) {
        int across = (alongX ? z : x) + (int) (id >>> 50);
        boolean headland = blocks >= HEADLAND && blocks < HEADLAND + 1, inside = blocks >= EDGE_BLOCKS;
        return switch (crop) {
            case RIPE, RAPESEED, FLAX, BEET, POTATOES -> {
                int at = Math.floorMod(across, 20);
                yield headland || inside && (at == 0 || at == 3) ? Blocks.DIRT_PATH.defaultBlockState() : null;
            }
            case STUBBLE -> headland || inside && Math.floorMod(across, 7) == 0 ? straw() : null;
            case PLOUGHED -> inside && Math.floorMod(across, 6) < 2 ? turned() : null;
            case GRASS, FALLOW -> inside && Math.floorMod(across, 10) < 3 ? moss() : null;
            case MAIZE -> null;
        };
    }

    /** Whether a column lies in one of the broad patches where a field's tone differs a little. */
    private static boolean toned(long id, int x, int z) {
        return noise((x + 0.5) / PATCH, (z + 0.5) / PATCH, id) > 0.35;
    }

    /**
     * The same surface with sides that match its top, for a field's column that stands above a neighbour where nothing
     * tall grows: a block's step would else show the dirt sides of farmland, paths and grass as a dark line through the
     * field. Where the lower neighbour carries a tall crop or a hedge, that stands before the side, and the column keeps
     * its own ground and plant, so that no line of another colour follows the step. Wheat stands only on farmland, so a
     * wheat column that changes is a row the colour of straw; the root crops' row is moss with tufts. Only the near
     * ground changes: from far off the column keeps its field's own block.
     *
     * <p>What stands on a neighbour is told from the fields alone. A city's roads and buildings are not asked: its plan
     * is made from this ground, and a column must not wait for the plan that waits for it.
     *
     * @param ground the ground's height at a column; asked only for a field's column
     */
    Surface edged(Surface made, int x, int z, IntBinaryOperator ground) {
        Work now = work.get();
        if (!now.reading) return made;
        if (made.top().is(Blocks.WATER)) return banked(made, x, z, ground);
        if (now.inField != packed(x, z)) return made;
        BlockState top = made.top();
        boolean farmland = top.is(Blocks.FARMLAND), path = top.is(Blocks.DIRT_PATH);
        if (!farmland && !path && !top.is(Blocks.GRASS_BLOCK)) return made;
        DoubleSupplier slope = now.meadow;
        boolean meadow = slope != null;
        Crop crop = now.crop;
        int y = ground.applyAsInt(x, z);
        boolean bare = false;
        for (int side = 0; side < 4 && !bare; side++) {
            int bx = x + (side == 0 ? -1 : side == 1 ? 1 : 0), bz = z + (side == 2 ? -1 : side == 3 ? 1 : 0);
            bare = ground.applyAsInt(bx, bz) < y && !standsTall(bx, bz, meadow);
        }
        // A steep meadow is left as it is, its steps included. Cropland that steep is in no field here.
        if (!bare || meadow && slope.getAsDouble() > STEEPEST) return made;
        // Kept only for a column whose plot is wanted; the crop is at hand for any.
        Plot plot = now.wanted == packed(x, z) && now.plot.soil() != null && top.is(now.plot.soil()) ? now.plot : Plot.NONE;
        BlockState soil = path ? Blocks.OAK_PLANKS.defaultBlockState() : farmland && crop == Crop.RIPE ? straw() : moss();
        BlockState plant = plot.plant();
        if (farmland) plant = soil.is(Blocks.MOSS_BLOCK) && plant != null ? Blocks.SHORT_GRASS.defaultBlockState() : null;
        // Far columns, whose short steps show their top's own sides, keep the block of the columns beside them.
        BlockState far = plot.farTop() != null ? plot.farTop() : top;
        now.decide(x, z, new Plot(soil.getBlock(), plant, plant == plot.plant() ? plot.above() : null, far));
        return topped(made, soil);
    }

    /** Water stays in its trench only where the ground stands at least as high all round it; else the ground is grass. */
    Surface banked(Surface made, int x, int z, IntBinaryOperator ground) {
        if (!work.get().reading || !made.top().is(Blocks.WATER)) return made;
        int level = ground.applyAsInt(x, z);
        boolean held = ground.applyAsInt(x - 1, z) >= level && ground.applyAsInt(x + 1, z) >= level
                && ground.applyAsInt(x, z - 1) >= level && ground.applyAsInt(x, z + 1) >= level;
        return held ? made : topped(made, grass());
    }

    /**
     * Whether something about as high as a block stands on a column's ground: a field's wheat, maize or rape, or a
     * hedge. Not its tracks and strips, nor low crops, stubble and bare soil, nor anything outside a field. The column
     * must be beside one just drawn from a field, and no field is a reason to say no.
     */
    private boolean standsTall(int x, int z, boolean meadow) {
        Work now = work.get();
        try {
            FieldShapes.Hit hit = at(x, z, true);
            double blocks = hit.inField() ? hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5) : 0;
            if (!hit.inField() || blocks < NEAR_EDGE) {
                GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
                Stand stand = point == null ? null : standing(x, z, point, false, 1);
                if (stand != null) return stand == Stand.HEDGE || stand == Stand.WALL;
            }
            if (!hit.inField() || blocks < STRIP || meadow) return false;
            Region region = region(hit.name());
            Crop crop = region.crop(hit.id());
            if (crop != Crop.RIPE && crop != Crop.MAIZE && crop != Crop.RAPESEED) return false;
            return line(crop, hit.id(), x, z, blocks, alongX(x, z, hit)) == null;
        } catch (MissingTerrainException missing) {
            now.missed = true;
            if (!now.far) throw missing instanceof Missing ? missing : new Missing(missing);
            return false;
        }
    }

    /** Whether the line direction of a column's field ({@link FieldShapes.Hit#eastWest}) runs along the blocks' x axis. */
    private boolean alongX(int x, int z, FieldShapes.Hit hit) {
        return alongX(x, z, hit.eastWest());
    }

    private boolean alongX(int x, int z, boolean eastWest) {
        // On a turned cube face east lies nearer the z axis than the x axis.
        double[] east = grid.eastUnit(x + 0.5, z + 0.5);
        return eastWest == Math.abs(east[0]) >= Math.abs(east[1]);
    }

    private static Plot hedge(int x, int z) {
        return new Plot(Blocks.GRASS_BLOCK, leaves(), Math.floorMod(x * 31 + z * 17, 7) < 2 ? leaves() : null, leaves());
    }

    /**
     * Cropland read from no data, the same at every level: patches about the size of the region's fields, their edges
     * bent, each in the colour of one of its crops.
     */
    private Surface patches(int x, int z, Holder<Biome> plains) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        Region region = point == null ? Region.ELSEWHERE : Region.at(point.latitude(), point.longitude());
        int size = region.patch;
        double bend = size * 0.4, wave = size * 1.6;
        long row = (long) Math.floor((z + bend * noise(x / wave, z / wave, 0x46494532L)) / size);
        // Each row of patches starts somewhere else, so that the corners do not meet in a grid.
        long column = (long) Math.floor((x + bend * noise(x / wave, z / wave, 0x46494531L) + Math.floorMod(mixed(row, 7), size)) / size);
        return new Surface(plains, farColour(region.crop(mixed(column, row))), dirt(), 0, 0, 0, 0, 0, false);
    }

    private static long mixed(long a, long b) {
        long hash = (a * 0x9E3779B97F4A7C15L + b) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ hash >>> 31) * 0x94D049BB133111EBL;
        return hash ^ hash >>> 29;
    }

    /** Smooth noise from -1 to 1, one wave to a unit. */
    private static double noise(double x, double z, long salt) {
        long x0 = (long) Math.floor(x), z0 = (long) Math.floor(z);
        double fx = x - x0, fz = z - z0, sx = fx * fx * (3 - 2 * fx), sz = fz * fz * (3 - 2 * fz);
        double north = corner(x0, z0, salt) * (1 - sx) + corner(x0 + 1, z0, salt) * sx;
        double south = corner(x0, z0 + 1, salt) * (1 - sx) + corner(x0 + 1, z0 + 1, salt) * sx;
        return north * (1 - sz) + south * sz;
    }

    private static double corner(long x, long z, long salt) { return (mixed(mixed(x, salt), z) >>> 11) * 0x1.0p-52 - 1; }

    // Reading the decision -----------------------------------------------------------------------

    /** What a far column shows for a surface decided with this plot: the colour or hedge in place of bare soil. */
    Surface far(Surface made, Plot plot, int level) {
        if (level > LAST_FIELD_LEVEL || plot.farTop() == null || !made.top().is(plot.soil())) return made;
        return topped(made, plot.farTop());
    }

    /** Whether a near column with this ground may show its field's block instead from far off, its step's side included. */
    static boolean mayHaveFarTop(BlockState top) {
        return top.is(Blocks.FARMLAND) || top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.ROOTED_DIRT) || stepBlock(top);
    }

    /** What {@link #edged} puts in place of a field's ground. */
    private static boolean stepBlock(BlockState top) {
        return top.is(Blocks.STRIPPED_OAK_WOOD) || top.is(Blocks.OAK_PLANKS) || top.is(Blocks.MOSS_BLOCK);
    }

    /** A near column as a far column shows it, where its plot is no longer to be had: the patches' colour for farmland. */
    Surface sketched(Surface made, int x, int z) {
        return made.top().is(Blocks.FARMLAND) ? topped(made, patches(x, z, made.biome()).top()) : made;
    }

    private static Surface topped(Surface made, BlockState top) {
        return new Surface(made.biome(), top, made.under(), made.trees(), made.spruce(), made.birch(), made.grass(), made.flowers(),
                made.ferns(), made.broadleaf(), made.scrub(), made.stand());
    }

    /** Before each surface is decided: what an earlier one stood on grass says nothing of it, though it be at the same column. */
    void newSurface() {
        Work now = work.get();
        now.onGrass = NOWHERE;
        now.inField = NOWHERE;
    }

    /** Whether the column being made was just decided to have something on grass, which imagery must not turn to soil. */
    boolean standsOnGrass(int x, int z) { return work.get().onGrass == packed(x, z); }

    /** The patches' colour at a column, for where its field cannot be had. */
    BlockState patch(int x, int z, Holder<Biome> plains) { return patches(x, z, plains).top(); }

    /**
     * A plot as it stands on ground at this height. A tall plant over ground at local height 14 would lie in two cubes,
     * which cannot see each other, and whatever is in one half's place would leave the other alone: a low plant of much
     * the same colour stands there instead. A fern is all but maize's colour; a dandelion is the nearest to rape's.
     */
    static Plot fitted(Plot plot, int ground) {
        if (plot.above() == null || !(plot.plant().getBlock() instanceof DoublePlantBlock) || Math.floorMod(ground, 16) != 14) return plot;
        Block low = plot.plant().is(Blocks.LARGE_FERN) ? Blocks.FERN : Blocks.DANDELION;
        return new Plot(plot.soil(), low.defaultBlockState(), null, plot.farTop());
    }

    /**
     * One column of a saved cube as it shows from far off: where the column's plot still stands, at the height it was
     * made, its ground shows the field's colour and its plant goes, as plants are not drawn from there. Anything else,
     * such as a player's own flowers or a crop at another height, is left as it is.
     *
     * @param column  as {@code z * 16 + x}
     * @param ground  the generated ground's height in this cube; it may be in the cube below
     * @param plot    the column's plot, fitted to its ground, or null where its field cannot be had; asked at most once
     * @param patches what farmland shows where the field cannot be had
     * @return whether anything changed
     */
    static boolean saved(LevelChunkSection cube, int column, int ground, Supplier<Plot> plot, Supplier<BlockState> patches) {
        // A tall plant never lies in two cubes, so ground further below than one has nothing of its plant here.
        if (ground < -1 || ground > 15) return false;
        int x = column & 15, z = column >> 4;
        BlockState soil = ground < 0 ? null : cube.getBlockState(x, ground, z);
        boolean tilled = soil != null && soil.is(Blocks.FARMLAND);
        // Grass at the top of the cube may have its plant in the next, out of sight from here.
        boolean unseen = ground == 15 && soil.is(Blocks.GRASS_BLOCK);
        int foot = ground + 1;
        boolean stem = foot <= 15 && sown(cube.getBlockState(x, foot, z));
        boolean step = soil != null && stepBlock(soil);
        if (!tilled && !unseen && !stem && !step) return false;
        Plot decided = plot.get();
        if (decided == null) {
            if (tilled) cube.setBlockState(x, ground, z, patches.get(), false);
            boolean crop = stem && cube.getBlockState(x, foot, z).getBlock() instanceof CropBlock;
            if (crop) cube.setBlockState(x, foot, z, Blocks.AIR.defaultBlockState(), false);
            return tilled || crop;
        }
        // A step's own block, where the field put it: from far off the field's block, as on generated ground, and no tuft.
        boolean dressed = step && soil.is(decided.soil()) && decided.farTop() != null && !soil.is(decided.farTop().getBlock());
        if (dressed) {
            // A hedge's leaves still stand on it.
            cube.setBlockState(x, ground, z, decided.farTop().is(Blocks.OAK_LEAVES) ? grass() : decided.farTop(), false);
            if (foot <= 15 && decided.plant() != null && decided.plant().is(Blocks.SHORT_GRASS)
                    && cube.getBlockState(x, foot, z).is(Blocks.SHORT_GRASS)) {
                cube.setBlockState(x, foot, z, Blocks.AIR.defaultBlockState(), false);
            }
        }
        if (decided.plant() == null || !sown(decided.plant()) || soil != null && !tilled && !soil.is(decided.soil())) return dressed;
        boolean stood = false;
        // On the field's farmland, here or in the cube below, any crop goes, whatever was planted there since.
        if (stem && (tilled || soil == null && decided.soil() == Blocks.FARMLAND) && cube.getBlockState(x, foot, z).getBlock() instanceof CropBlock) {
            cube.setBlockState(x, foot, z, Blocks.AIR.defaultBlockState(), false);
            stood = true;
        }
        if (decided.above() == null) {
            // A crop by its kind, whatever its age.
            if (stem && cube.getBlockState(x, foot, z).is(decided.plant().getBlock())) {
                cube.setBlockState(x, foot, z, Blocks.AIR.defaultBlockState(), false);
                stood = true;
            }
        } else if (stem && foot < 15 && cube.getBlockState(x, foot, z) == decided.plant() && cube.getBlockState(x, foot + 1, z) == decided.above()) {
            // Both halves in their places, or neither: two flowers that only share a kind with them stay.
            cube.setBlockState(x, foot, z, Blocks.AIR.defaultBlockState(), false);
            cube.setBlockState(x, foot + 1, z, Blocks.AIR.defaultBlockState(), false);
            stood = true;
        }
        // Harvested farmland keeps its field's colour; bare grass is left, unless its plant would be in the next cube.
        boolean recolour = !dressed && soil != null && (tilled || stood || unseen);
        if (recolour) cube.setBlockState(x, ground, z, decided.farTop(), false);
        return dressed || stood || recolour;
    }

    private static boolean sown(BlockState state) { return state.getBlock() instanceof CropBlock || fieldPlant(state); }

    /** Whether a column of a saved cube holds anything a field's look puts there, but for the grass under a plant. */
    static boolean mayShow(LevelChunkSection cube, int column) {
        for (int y = 0; y < 16; y++) {
            BlockState state = cube.getBlockState(column & 15, y, column >> 4);
            if (mayShow(state)) return true;
        }
        return false;
    }

    static boolean mayShow(BlockState state) { return state.is(Blocks.FARMLAND) || stepBlock(state) || sown(state); }

    /** The plot of a column of a cube, as {@code z * 16 + x}, whose ground is at this height. */
    interface Plots { Plot at(int column, int ground); }

    /**
     * Stands the crops, bales and hedges on a cube's ground.
     *
     * @param ground the ground's height at a column
     * @param plots  the plot of a column, as {@code z * 16 + x} in the cube; asked only where its plant would be in this cube
     */
    void plant(LevelChunkSection section, int cx, int cy, int cz, IntBinaryOperator ground, Plots plots) {
        int y0 = cy << 4;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4), height = ground.applyAsInt(x, z), y = height + 1 - y0;
            // A plant and the half above it are always in one cube, so only the cube holding its foot plants it.
            if (y < 0 || y > 15) continue;
            Plot plot = fitted(plots.at(i, height), height);
            if (plot.plant() == null) {
                if (plot.soil() == Blocks.DIRT_PATH) changed |= underCrown(section, i, y, plot.soil());
                continue;
            }
            boolean tall = plot.plant().getBlock() instanceof DoublePlantBlock;
            // The ground is in this cube unless the plant is at its foot; there the caller has answered for it.
            if (y > 0 && !section.getBlockState(i & 15, y - 1, i >> 4).is(plot.soil())) continue;
            BlockState here = section.getBlockState(i & 15, y, i >> 4);
            // Half a tall plant would break: none where something is in the way of its top.
            if (tall && !section.getBlockState(i & 15, y + 1, i >> 4).isAir()) continue;
            // Short grass and flowers that the ground's own scattering put there give way.
            if (!here.isAir() && !(here.canBeReplaced() && here.getFluidState().isEmpty())) {
                if (plot.soil() == Blocks.FARMLAND) changed |= underCrown(section, i, y, plot.soil());
                continue;
            }
            section.setBlockState(i & 15, y, i >> 4, plot.plant(), false);
            changed = true;
            // A hedge is two high in places, but only where both halves are in one cube.
            if (plot.above() != null && y < 15 && section.getBlockState(i & 15, y + 1, i >> 4).isAir()) {
                section.setBlockState(i & 15, y + 1, i >> 4, plot.above(), false);
            }
        }
        if (changed) section.recalcBlockCounts();
    }

    /** Farmland or a path under something solid, such as a low crown, turns to dirt at its first neighbour update: grass instead. */
    private static boolean underCrown(LevelChunkSection section, int column, int y, Block ground) {
        int x = column & 15, z = column >> 4;
        if (y <= 0 || !section.getBlockState(x, y - 1, z).is(ground) || !section.getBlockState(x, y, z).isSolid()) return false;
        section.setBlockState(x, y - 1, z, grass(), false);
        return true;
    }

    // The data -----------------------------------------------------------------------------------

    /**
     * The field at a column, or {@link FieldShapes.Hit#NONE}; never NONE for want of data that may still come.
     *
     * @param edged whether how near the field's edge is matters; it is only looked for a few blocks round
     */
    FieldShapes.Hit at(int x, int z, boolean edged) { return at(x, z, null, edged); }

    private FieldShapes.Hit at(int x, int z, @Nullable GeoPoint point, boolean edged) {
        Work now = work.get();
        long packed = packed(x, z);
        int slot = (int) (packed * 0x9E3779B97F4A7C15L >>> 54);
        FieldShapes.Hit known = now.hits[slot];
        if (known != null && now.columns[slot] == packed && (now.edged[slot] || !edged)) return known;
        if (point == null) point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return FieldShapes.Hit.NONE;
        Lookup lookup = square(point);
        if (lookup == null) return FieldShapes.Hit.NONE;
        double latitude = point.latitude(), longitude = point.longitude();
        double reach = edged ? Math.min(FieldShapes.REACH, EDGE_BLOCKS * grid.groundMetresPerBlock(x + 0.5, z + 0.5)) : 0;
        FieldShapes.Hit hit = lookup.at(latitude, longitude, reach);
        now.columns[slot] = packed;
        now.hits[slot] = hit;
        now.edged[slot] = edged;
        return hit;
    }

    /** The outlines near a column, no further than this or than two fields sharing a line may lie. */
    private FieldShapes.Border border(int x, int z, GeoPoint point, double width) {
        Lookup lookup = square(point);
        return lookup == null ? FieldShapes.Border.NONE
                // Far enough that a column in one field's own line sees the other field where they share one.
                : lookup.border(point.latitude(), point.longitude(), FieldEdges.SHARED_METRES + width + 1);
    }

    /** The loaded square a place is in, or null where ground is made without it for now. */
    @Nullable private Lookup square(GeoPoint point) {
        Work now = work.get();
        int row = (int) Math.floor(point.latitude() / CELL), column = (int) Math.floor(point.longitude() / CELL);
        long key = key(row, column);
        Recent last = recent.get();
        if (last != null && last.key == key) return last.lookup;
        Lookup lookup;
        try {
            lookup = cell(key, row, column, true);
        } catch (MissingTerrainException missing) {
            // Near ground waits and tries again, unless the host is away. What a far column makes for near ground is not
            // to be kept without fields: it goes on without them itself.
            if (now.column || !without(key)) throw new Missing(missing);
            // No field for now, and nothing kept, so that the answer comes when the square does.
            now.missed = true;
            noted.lacks(unheard());
            return null;
        }
        recent.set(new Recent(key, lookup));
        return lookup;
    }

    private static long key(int row, int column) { return (long) row << 32 | column & 0xFFFFFFFFL; }

    /** Whether ground over a square that cannot be had just now is made without it. */
    private boolean without(long key) {
        Failure failed = failures.get(key);
        if (!away && (failed == null || !failed.givenUp())) return false;
        if (!"Server thread".equals(Thread.currentThread().getName())) return true;
        // The server thread is told to ask again while the square is asked for, or is due to be.
        return failed != null && clock.getAsLong() < failed.until && !loading.containsKey(key);
    }

    /** The test for ground made without fields now: one for all made until the host is heard from or its time is up. */
    private Unheard unheard() {
        Unheard test = unheard;
        if (test != null && test.getAsBoolean()) return test;
        synchronized (answers) {
            test = unheard;
            if (test == null || !test.getAsBoolean()) unheard = test = new Unheard(answers, clock);
            return test;
        }
    }

    /**
     * Whether ground made without fields may still be used: until the host is heard from, and not for long, and then never
     * again. It holds only what it reads: a shared thread may outlive the world.
     */
    private static final class Unheard implements BooleanSupplier {
        private final AtomicLong answers;
        private final LongSupplier clock;
        private final long heard, until;
        private volatile boolean over;

        Unheard(AtomicLong answers, LongSupplier clock) {
            this.answers = answers;
            this.clock = clock;
            heard = answers.get();
            until = clock.getAsLong() + KEPT_LACKING;
        }

        @Override public boolean getAsBoolean() {
            if (!over && (answers.get() != heard || clock.getAsLong() >= until)) over = true;
            return !over;
        }
    }

    /**
     * A square's fields, loading them on their own thread. The server thread never waits: it is told to ask again.
     *
     * @param hurried whether to wait only until the load has been on its way for {@link #patience}
     */
    private Lookup cell(long key, int row, int column, boolean hurried) {
        Lookup ready = cells.get(key);
        if (ready != null) return ready;
        if ("Server thread".equals(Thread.currentThread().getName())) {
            later(key, row, column);
            throw new MissingTerrainException("Field shapes here are not loaded yet");
        }
        Failure failed = failures.get(key);
        if (failed != null && clock.getAsLong() < failed.until) throw new MissingTerrainException(failed.why.getMessage(), failed.why.trouble());
        // While the host is away one square at a time is tried, and the rest of the ground is not held up for it.
        if (hurried && away && !loading.isEmpty() && !loading.containsKey(key)) {
            throw new MissingTerrainException("The field host is not answering");
        }
        Loading load = asking(key, row, column);
        try {
            if (!hurried) return load.lookup.get();
            return load.lookup.get(Math.max(0, load.started + patience * 1_000_000 - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            throw new MissingTerrainException("Field shapes here are still loading");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new MissingTerrainException("Interrupted waiting for field shapes");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof Error error) throw error;
            throw new MissingTerrainException("Field shapes failed: " + failure.getCause());
        }
    }

    /** The load of a square on its way, started if there is none. It goes on whether or not it is waited for. */
    private Loading asking(long key, int row, int column) {
        Loading mine = new Loading(new CompletableFuture<>(), System.nanoTime()), other = loading.putIfAbsent(key, mine);
        if (other != null) return other;
        Thread.ofVirtual().name("earth-fields").start(() -> {
            try {
                Lookup made = cells.get(key);
                if (made == null) {
                    made = load(key, row, column);
                    cells.putIfAbsent(key, made);
                }
                loading.remove(key, mine);
                mine.lookup.complete(made);
            } catch (Throwable failure) {
                loading.remove(key, mine);
                mine.lookup.completeExceptionally(failure);
            }
        });
        return mine;
    }

    private Lookup load(long key, int row, int column) {
        Failure failed = failures.get(key);
        if (failed != null && clock.getAsLong() < failed.until) throw new MissingTerrainException(failed.why.getMessage(), failed.why.trouble());
        // A hair wide, so that rounding never leaves one of the square's own points outside it.
        double hair = 1e-9;
        long began = clock.getAsLong(), replies = areas.replies();
        try {
            Lookup made = areas.area(Math.max(-90, row * CELL - hair), column * CELL - hair,
                    Math.min(90, (row + 1) * CELL + hair), (column + 1) * CELL + hair);
            // Only what came over the network says the host is there: a square from the disk cache says nothing of it.
            if (replies < 0 || areas.replies() != replies) answered(true);
            failures.remove(key);
            unreadable.remove(key);
            return made;
        } catch (MissingTerrainException missing) {
            // Offline nothing will ever come, so the ground stays as it was.
            if (!online) return NOTHING;
            // A reply may have come before the failure.
            boolean heard = replies >= 0 && areas.replies() != replies;
            if (missing instanceof FieldShapes.Unreadable) {
                if (replies < 0 || heard) answered(false);
                // Still broken after its tries: no fields here, and that is kept.
                if (unreadable.merge(key, 1, Integer::sum) >= UNREADABLE_TRIES) {
                    failures.remove(key);
                    return NOTHING;
                }
            } else if (heard) answered(false);
            else silent(began);
            failed(key, began, missing);
            throw missing;
        }
    }

    /** Notes a square's failure and how long it is left alone. */
    private synchronized void failed(long key, long began, MissingTerrainException why) {
        failedSince = true;
        long now = clock.getAsLong();
        Failure before = failures.get(key);
        // Its failures are counted while it is asked: one long after the last starts them anew.
        boolean anew = before == null || !before.givenUp() && began - before.last > ASKING;
        long first = anew ? now : before.first;
        int tries = anew ? 1 : before.tries + 1;
        boolean givenUp = tries >= SQUARE_TRIES && now - first >= SILENCE;
        long pause = anew ? FIRST_PAUSE : Math.min(before.pause * 2, away || givenUp ? LONGEST_PAUSE : SHORT_PAUSE);
        // Full: the square that failed longest ago is forgotten.
        if (before == null && failures.size() >= MOST_COLUMNS) {
            failures.entrySet().stream().min(java.util.Comparator.comparingLong(entry -> entry.getValue().last))
                    .ifPresent(oldest -> failures.remove(oldest.getKey()));
        }
        failures.put(key, new Failure(now + pause, pause, why, first, now, tries, !anew && before.released));
    }

    /**
     * Something came from the host, so it is not away. Where it was a square and loads had failed, the squares left alone
     * are asked for again, each keeping the count of its failures: after the host was away, every one at once, and one not
     * given up with its pauses short again; else each once ahead of its pause, so that one which fails by itself is asked
     * for less and less often. Only loading a square forgets it.
     */
    private synchronized void answered(boolean loaded) {
        lastAnswer = clock.getAsLong();
        silentSince = -1;
        away = false;
        if (!loaded || !failedSince) return;
        failedSince = false;
        answers.incrementAndGet();
        boolean back = wasAway;
        wasAway = false;
        failures.replaceAll((key, failed) -> {
            if (!back && failed.released) return failed;
            // One given up in the outage is given up again only once it has failed once more since: until then ground
            // waits for it, however slowly it loads.
            boolean again = back && failed.givenUp();
            return new Failure(lastAnswer, back && !failed.givenUp() ? FIRST_PAUSE : failed.pause, failed.why,
                    again ? lastAnswer - SILENCE : failed.first, again ? lastAnswer - 1 : failed.last, failed.tries, !back);
        });
    }

    /** A load that began then got nothing from the host. */
    private synchronized void silent(long began) {
        // One that was on its way when the host last answered says nothing of it since.
        if (began < lastAnswer) return;
        long now = clock.getAsLong();
        // Silence is counted while the host is asked: a failure long after the last one starts it anew.
        if (silentSince < 0 || !away && began - lastSilent > ASKING) silentSince = began;
        lastSilent = now;
        if (now - silentSince >= SILENCE) away = wasAway = true;
    }

    /** Loads a square on its own thread, unless it was lately refused. */
    private void later(long key, int row, int column) {
        Failure failed = failures.get(key);
        if (failed != null && clock.getAsLong() < failed.until) return;
        asking(key, row, column);
    }

    /**
     * Whether the fields under a square of blocks are all in memory; those that are not are set loading. Never loads on
     * the caller. The square is sampled no more than {@value #SAMPLE_METRES} m apart, its corners included, and each
     * sample asks for every field square within that spacing of it, so none is missed however the grid lies; a few
     * beyond the square may be asked for too.
     */
    boolean ready(double west, double north, double size) {
        double scale = grid.metresPerBlock(), step = Math.min(size, SAMPLE_METRES / scale);
        // A box partly off a folded map may have every corner off it and ground inside: looked at much more closely.
        for (double y : new double[] {north, north + size}) {
            for (double x : new double[] {west, west + size}) if (grid.tryGeographic(x, y) == null) step = Math.min(step, EDGE_STEP);
        }
        double round = step * scale;
        int steps = (int) Math.ceil(size / step);
        boolean ready = true;
        for (int j = 0; j <= steps; j++) for (int i = 0; i <= steps; i++) {
            GeoPoint point = grid.tryGeographic(west + Math.min(i * step, size), north + Math.min(j * step, size));
            // No cropland lies so near a pole, so no column there reads a field; and the squares are slivers.
            if (point == null || Math.abs(point.latitude()) > LAST_CROPLAND) continue;
            double north0 = round / 111_000, east = north0 / Math.cos(Math.toRadians(Math.min(89, Math.abs(point.latitude()) + north0)));
            int lastRow = (int) Math.floor((point.latitude() + north0) / CELL);
            int lastColumn = (int) Math.floor((point.longitude() + east) / CELL);
            for (int row = (int) Math.floor((point.latitude() - north0) / CELL); row <= lastRow; row++) {
                for (int at = (int) Math.floor((point.longitude() - east) / CELL); at <= lastColumn; at++) {
                    // Round the date line.
                    int column = Math.floorMod(at + TURN / 2, TURN) - TURN / 2;
                    long key = key(row, column);
                    if (cells.get(key) != null) continue;
                    later(key, row, column);
                    ready = false;
                }
            }
        }
        return ready;
    }

    /** Loads the fields over a box, for a player arriving; from a worker thread only. */
    void prefetch(double south, double west, double north, double east) {
        for (int row = (int) Math.floor(south / CELL); row <= (int) Math.floor(north / CELL); row++) {
            for (int column = (int) Math.floor(west / CELL); column <= (int) Math.floor(east / CELL); column++) {
                cell(key(row, column), row, column, false);
            }
        }
    }

    // Blocks -------------------------------------------------------------------------------------

    private static BlockState grass() { return Blocks.GRASS_BLOCK.defaultBlockState(); }

    private static BlockState dirt() { return Blocks.DIRT.defaultBlockState(); }

    /** The block nearest to ripe wheat in colour whose six faces are alike. */
    private static BlockState straw() { return Blocks.STRIPPED_OAK_WOOD.defaultBlockState(); }

    /**
     * Ploughed ground's other tone, for its furrows and patches. Not coarse dirt: a world pinned without it turns that
     * to grass, and imagery recolours it.
     */
    private static BlockState turned() { return Blocks.TERRACOTTA.defaultBlockState(); }

    private static BlockState moss() { return Blocks.MOSS_BLOCK.defaultBlockState(); }

    private static BlockState leaves() { return Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true); }

    /** The plant of a field's every column, or null where its ground is its whole look. */
    @Nullable private static BlockState planted(Crop crop) {
        return switch (crop) {
            case RIPE -> grown(Blocks.WHEAT);
            case BEET -> grown(Blocks.CARROTS);
            case POTATOES -> grown(Blocks.POTATOES);
            case MAIZE -> Blocks.LARGE_FERN.defaultBlockState();
            case RAPESEED -> Blocks.SUNFLOWER.defaultBlockState();
            case FLAX -> Blocks.CORNFLOWER.defaultBlockState();
            case STUBBLE, PLOUGHED, GRASS, FALLOW -> null;
        };
    }

    private static BlockState grown(Block crop) { return ((CropBlock) crop).getStateForAge(((CropBlock) crop).getMaxAge()); }

    @Nullable private static BlockState upperHalf(BlockState plant) {
        return plant.getBlock() instanceof DoublePlantBlock ? plant.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER) : null;
    }

    /** Whether a block is a plant only a field's look puts on grass. */
    static boolean fieldPlant(BlockState state) {
        return state.is(Blocks.LARGE_FERN) || state.is(Blocks.SUNFLOWER) || state.is(Blocks.CORNFLOWER) || state.is(Blocks.FERN)
                || state.is(Blocks.DANDELION);
    }

    /**
     * The block that stands for a look seen from far off, where no plants are drawn; docs/FIELDS.md has the measured
     * colours. Browns are ploughed and cut fields only, each a single field, never a region's (#342).
     */
    private static BlockState farColour(Crop crop) {
        return (switch (crop) {
            case RIPE -> Blocks.OAK_PLANKS;
            case STUBBLE -> Blocks.DIRT_PATH;
            case PLOUGHED -> Blocks.ROOTED_DIRT;
            case MAIZE -> Blocks.GREEN_CONCRETE;
            case BEET, POTATOES -> Blocks.LIME_TERRACOTTA;
            case RAPESEED -> Blocks.BAMBOO_BLOCK;
            case FLAX -> Blocks.FLOWERING_AZALEA_LEAVES;
            case GRASS, FALLOW -> Blocks.GRASS_BLOCK;
        }).defaultBlockState();
    }

}
