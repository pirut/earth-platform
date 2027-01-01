package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The landmarks of {@link Landmark#ALL} in one world: where they stand, which way they face there, and what they put in
 * each column, near and far. A block and a voxel ask the same model how much of them is filled, so nothing depends on
 * which chunk asks, or when.
 */
final class Landmarks {
    /** Kept with a world. A change to what is drawn under it needs a new one. */
    static final String ID = "v1";
    /** Kept with saved far terrain. The number after it goes up with every change to their look until they are released, and that terrain is made again. */
    static final String LOOK = ID + ".3";

    /** What a landmark needs from the world around it, at full precision, as long as it takes to load. */
    interface Ground {
        int land(int x, int z);
        /** A mark on what this thread has lacked so far, and whether it lacked anything since. What it then made is not kept. */
        default long mark() { return 0; }
        default boolean lacked(long mark) { return false; }
        /** Whether the caller may not wait for what another thread is working out. */
        default boolean hurried() { return false; }
        /** Notes that what this thread is making may only be used while the test says so. */
        default void lacks(BooleanSupplier good) {}
    }

    private static final long RETRY = 30_000_000_000L;
    private static final double METRES = 20;
    /** How far out Minecraft goes, in blocks. */
    private static final double EDGE = 30_000_000;

    private final List<Placed> placed = new ArrayList<>();
    /** Those of them that keep trees away, which some do further out than they reach. */
    private final List<Placed> open, parks;
    private final int sea;
    /** Only a test has another one. */
    LongSupplier clock = System::nanoTime;

    Landmarks(GlobeProjection grid, int sea) { this(grid, sea, Landmark.ALL); }

    Landmarks(GlobeProjection grid, int sea, List<Landmark> all) {
        this.sea = sea;
        for (Landmark mark : all) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            if (at == null) continue;
            double up = Math.toDegrees(METRES/6_371_008.8), over = up/Math.cos(Math.toRadians(mark.latitude()));
            double[] n = grid.toBlock(mark.latitude()+up, mark.longitude()), s = grid.toBlock(mark.latitude()-up, mark.longitude());
            double[] e = grid.toBlock(mark.latitude(), mark.longitude()+over), w = grid.toBlock(mark.latitude(), mark.longitude()-over);
            if (n == null || s == null || e == null || w == null) continue;
            // Directions come from the projection, but lengths from what the rest of the city uses for a metre there.
            double scale = grid.groundMetresPerBlock(at[0], at[1]), metre = 1/scale;
            if (scale > Landmark.COARSEST_GROUND) continue;
            double[] east = unit(e[0]-w[0], e[1]-w[1], metre), north = unit(n[0]-s[0], n[1]-s[1], metre);
            double turn = Math.toRadians(mark.bearing()), sin = Math.sin(turn), cos = Math.cos(turn);
            double rx = east[0]*cos - north[0]*sin, rz = east[1]*cos - north[1]*sin;
            double fx = east[0]*sin + north[0]*cos, fz = east[1]*sin + north[1]*cos;
            // A cylindrical world goes on past its edge with the same places again, as often as Minecraft has room for.
            double around = grid.worldWidthBlocks();
            int first = grid.wrapsEastWest() ? (int) Math.ceil((-EDGE - at[0])/around) : 0, last = grid.wrapsEastWest() ? (int) Math.floor((EDGE - at[0])/around) : 0;
            for (int k = first; k <= last; k++) placed.add(new Placed(mark, at[0] + k*around, at[1], rx, rz, fx, fz));
        }
        open = placed.stream().filter(p -> p.mark.open() > 0).toList();
        parks = placed.stream().filter(p -> p.mark.kept() > 0).toList();
    }

    private static double[] unit(double x, double z, double length) {
        double by = length/Math.hypot(x, z);
        return new double[] {x*by, z*by};
    }

    /**
     * What of them the far view draws finer than the ground round them. For one whose summit nobody has looked for yet that is
     * all the ground its summit may be on. A client is told once, when its far terrain starts, and must not miss it: it keeps
     * that wider circle, also after the summit is found, until the player joins again or changes dimension.
     */
    List<Far.Sight> sights() {
        List<Far.Sight> out = new ArrayList<>();
        for (Placed p : placed) if (p.mark.finer() > 0) {
            Seat seat = p.seat;
            double x = seat == null ? p.x : seat.x, z = seat == null ? p.z : seat.z;
            out.add(new Far.Sight((int) Math.floor(x), (int) Math.floor(z), (int) Math.ceil((p.mark.seen() + (seat == null && !p.fixed() ? Landmark.SUMMIT_REACH : 0))/p.scale), p.mark.finer()));
        }
        return out;
    }

    /** Whether any landmark could have something in a square. This is all it costs everywhere else. */
    boolean near(int x0, int z0, int width) {
        for (Placed p : placed) if (p.near(x0, z0, width)) return true;
        return false;
    }

    /** How far a rectangle is from the round ground of the nearest landmark, wherever on it that comes to stand, in blocks. 0 if on it. */
    double distance(java.awt.geom.Rectangle2D box) {
        double near = Double.POSITIVE_INFINITY;
        for (Placed p : placed) near = Math.min(near, Math.hypot(Math.max(0, Math.max(box.getMinX() - p.x, p.x - box.getMaxX())),
                Math.max(0, Math.max(box.getMinY() - p.z, p.z - box.getMaxY()))) - p.radius);
        return Math.max(0, near);
    }

    /** What stands in one column of cells, or null if no landmark is near it. */
    @Nullable Stamp stamp(int x0, int z0, int step, Ground ground) { return stamp(null, x0, z0, step, ground); }

    /** The same, added to what others have there. */
    @Nullable Stamp stamp(@Nullable Stamp out, int x0, int z0, int step, Ground ground) {
        for (Placed p : placed) if (p.near(x0, z0, 16*step)) {
            if (out == null) out = new Stamp(x0, z0, step);
            p.stamp(p.settled(ground), out);
        }
        return out;
    }

    /** Whether a landmark fills one block's column. */
    boolean fills(int x, int z, Ground ground) {
        for (Placed p : placed) if (p.near(x, z, 1) && p.shape(p.settled(ground), x, z, 1) != Shape.NONE) return true;
        return false;
    }

    /** Whether part of a landmark is where somebody on the ground would have their feet or head, and it is not only far over them. */
    boolean stands(int x, int z, Ground ground) {
        for (Placed p : placed) if (p.near(x, z, 1)) {
            Seat seat = p.settled(ground);
            Shape shape = p.shape(seat, x, z, 1);
            if (shape == Shape.NONE) continue;
            double floor = p.mark.model().get().floor;
            int over = seat.y - (int) floor + shape.top - ground.land(x, z);
            // Over lower ground its foot goes on down to it.
            if (shape.has(over-1) || shape.has(over-2) || shape.bottom() <= floor && over > shape.rows.size()) return true;
        }
        return false;
    }

    /**
     * Whether a place is kept free of trees for a landmark. Who may not wait to find out where one stands gets an answer for now, and
     * {@link Ground#lacks} is told.
     */
    boolean open(int x, int z, Ground ground) {
        for (Placed p : open) if (p.nearOpen(x, z, 1)) {
            if (!p.fixed() && p.seat == null && ground.hurried()) ground.lacks(p.unseated());
            else if (p.open(p.fixed() ? null : p.settled(ground), x, z)) return true;
        }
        return false;
    }

    /** Whether a place lies on the {@link Landmark#kept} grounds of a landmark. */
    boolean grounds(int x, int z) {
        for (Placed p : parks) if (p.kept(x, z)) return true;
        return false;
    }

    /** Whether a square can have a place that is kept free of trees. */
    boolean nearOpen(int x0, int z0, int width) {
        for (Placed p : open) if (p.nearOpen(x0, z0, width)) return true;
        return false;
    }

    /** Lets go of the shapes worked out so far. They come out the same again. */
    void shed() { for (Placed p : placed) p.layouts.clear(); }
    /** How many are kept. */
    int kept() { return placed.stream().mapToInt(p -> p.layouts.size()).sum(); }

    /**
     * The test for what a tick made before anyone knew where a landmark stands. The tick may use it until then. All others make
     * their own at once, which finds the place, so nothing that is saved depends on who came first.
     */
    private record Unseated(AtomicBoolean found, long tick) implements BooleanSupplier {
        @Override public boolean getAsBoolean() { return !found.get() && Thread.currentThread().threadId() == tick; }
    }

    /** By how much of what the table says a clearing goes on past it at most, and by half of that on average. Its edge wanders, as that of a wood does. */
    static final double WANDER = .3;

    /** Between 0 and 1, the same for the same place in a landmark's own metres, and changing over about one unit. */
    private static double wander(double x, double z) { return (patch(x, z)*2 + patch(x*2.3 + 17, z*2.3 - 9))/3; }
    private static double patch(double x, double z) {
        int i = (int) Math.floor(x), j = (int) Math.floor(z);
        double u = x-i, v = z-j;
        u *= u*(3 - 2*u);
        v *= v*(3 - 2*v);
        return (corner(i, j)*(1-u) + corner(i+1, j)*u)*(1-v) + (corner(i, j+1)*(1-u) + corner(i+1, j+1)*u)*v;
    }
    private static double corner(int i, int j) { return (HashCommon.mix((long) i << 32 | j & 0xffffffffL) >>> 11)*0x1p-53; }

    /**
     * The same for a coarse or passing column, where the map's buildings are not drawn.
     *
     * @param ground the real ground, or null for a quick stand-in, which may not wait for it
     * @param drawn  the ground that is drawn there, for a guess until the real one is known
     */
    @Nullable Stamp distant(int x0, int z0, int step, @Nullable Ground ground, Ground drawn) {
        Stamp out = null;
        for (Placed p : placed) if (p.nearDistant(x0, z0, step)) {
            if (out == null) out = new Stamp(x0, z0, step);
            Seat seat = p.known(ground);
            if (seat == null) {
                seat = p.guess(step, ground == null, drawn);
                out.guessed = true;
            }
            p.stamp(seat, out);
        }
        for (Placed p : open) if (p.fixed() && p.nearOpen(x0, z0, 16*step)) {
            if (out == null) out = new Stamp(x0, z0, step);
            out.open.add(p);
        }
        return out;
    }

    /**
     * False while a column drawn from a guess would only come out the same. Where the ground could not be had, it is asked for
     * again from time to time by itself, not by making columns again: those are only made again so many times.
     */
    boolean ready(int x0, int z0, int step, Ground ground, Executor workers) {
        boolean ready = true;
        for (Placed p : placed) if (p.missed && p.seat == null && p.nearDistant(x0, z0, step)) {
            p.again(ground, workers);
            ready &= p.seat != null;
        }
        return ready;
    }

    /** Where a landmark stands: the middle of its foot, and the first block over what it stands on. */
    private record Seat(double x, double z, int y) {}

    /** A landmark in this world. Everything about it is worked out from the world's own settings and data. */
    private final class Placed {
        final Landmark mark;
        final double x, z, rx, rz, fx, fz;
        /** Metres to a block. */
        final double scale;
        /** Back from blocks to the model's metres. */
        final double ix, iz, jx, jz;
        /** Of the turn from the way it faces to the nearest of eight ways along or across blocks. */
        final double slantSin, slantCos;
        /** By how much a small statue is shrunk to its true size in blocks, for one a metre of which is a whole block in a world of nearly that scale. In larger voxels it has its true size. */
        final double whole;
        /** Whether a block is near enough to a metre for a {@link LandmarkModel.Carving}, and which way that is turned. */
        final boolean carved;
        final Rotation turned;
        final double minX, maxX, minZ, maxZ;
        /** Of the ground it can have anything on, in blocks. */
        final double radius;
        /** How far its clearing goes to either side, in blocks. Asked of every place that has trees. */
        private final double openWide, openDeep;
        private final ReentrantLock lock = new ReentrantLock();
        /** Set once, from ground that lacked nothing. */
        volatile Seat seat;
        /** Whether the ground could not be had yet, and when that was last tried. */
        volatile boolean missed;
        private volatile long missedAt;
        private final AtomicBoolean trying = new AtomicBoolean();
        /** By level and kind, the places guessed from ground that lacked nothing. */
        private final Map<Integer, Seat> guesses = new ConcurrentHashMap<>();
        private final Map<Foot, Layout> layouts = new ConcurrentHashMap<>();
        /** Whether there is a {@link #seat}, for tests that must not hold on to this world. */
        private final AtomicBoolean found = new AtomicBoolean();
        /** One for each thread that ticks a world, of which there is only one. */
        @Nullable private volatile Unseated unseated;

        Placed(Landmark mark, double x, double z, double rx, double rz, double fx, double fz) {
            this.mark = mark;
            this.x = x; this.z = z;
            this.rx = rx; this.rz = rz; this.fx = fx; this.fz = fz;
            double det = rx*fz - fx*rz;
            ix = fz/det; iz = -fx/det;
            jx = -rz/det; jz = rx/det;
            scale = 1/Math.hypot(rx, rz);
            double facing = Math.atan2(fz, fx), slant = Math.rint(facing/(Math.PI/4))*(Math.PI/4) - facing;
            slantSin = Math.sin(slant);
            slantCos = Math.cos(slant);
            carved = scale > .75 && scale < 1.34;
            whole = carved ? 1/scale : 1;
            // From south, where a carving looks, on to west, north and east.
            turned = Rotation.values()[Math.floorMod((int) Math.rint(facing/(Math.PI/2)) - 1, 4)];
            // Of one on a summit nobody knows better where its clearing is, so that is asked for as far out.
            double reach = fixed() ? mark.reach() : Math.max(mark.reach(), mark.open()*(1 + WANDER)) + Landmark.SUMMIT_REACH;
            // One voxel to spare: a cell at the edge can be filled for the sake of a thin part.
            double wide = reach*Math.hypot(rx, fx) + 1, deep = reach*Math.hypot(rz, fz) + 1;
            openWide = mark.open()*(1 + WANDER)*Math.hypot(rx, fx);
            openDeep = mark.open()*(1 + WANDER)*Math.hypot(rz, fz);
            minX = x-wide; maxX = x+wide; minZ = z-deep; maxZ = z+deep;
            // Without its clearing, which is only for the trees.
            radius = (mark.reach() + (fixed() ? 0 : Landmark.SUMMIT_REACH))*Math.max(Math.hypot(rx, fx), Math.hypot(rz, fz)) + 1;
            if (mark.footing() == Landmark.Footing.SEA) seat = new Seat(x, z, sea+1);
        }

        /** Whether its middle is known without the ground. */
        boolean fixed() { return mark.footing() != Landmark.Footing.SUMMIT; }
        /** Whether a square can have ground that is kept free of trees for it. */
        boolean nearOpen(int x0, int z0, int width) {
            if (!fixed()) return near(x0, z0, width);
            return x0 <= x+openWide && z0 <= z+openDeep && (double) x0+width >= x-openWide && (double) z0+width >= z-openDeep;
        }
        boolean near(int x0, int z0, int width) { return near((double) x0, z0, width); }
        private boolean near(double x0, double z0, double width) { return x0 <= maxX && z0 <= maxZ && x0+width >= minX && z0+width >= minZ; }
        /** With the cells round a column, whose ground it asks about too, and round those where a quay is kept clear. */
        boolean nearDistant(int x0, int z0, int step) {
            double more = (keepsQuay(step) ? 2.0 : 1.0)*step;
            return near(x0-more, z0-more, 16.0*step + 2*more);
        }
        boolean keepsQuay(int step) { return mark.footing() == Landmark.Footing.SEA && step <= 32; }

        /** Where it stands. One thread works it out, and others wait for that. Never from ground that lacked something. */
        Seat settled(Ground ground) {
            Seat known = seat;
            if (known != null) return known;
            if (ground.hurried()) throw missing();
            lock.lock();
            try { return seat != null ? seat : find(ground); }
            finally { lock.unlock(); }
        }

        /** Only under the lock. */
        private Seat find(Ground ground) {
            long before = ground.mark();
            Seat made = sit(ground);
            if (ground.lacked(before)) throw missing();
            seat = made;
            found.set(true);
            return made;
        }
        Unseated unseated() {
            long tick = Thread.currentThread().threadId();
            Unseated known = unseated;
            return known != null && known.tick == tick ? known : (unseated = new Unseated(found, tick));
        }
        private MissingTerrainException missing() { return new MissingTerrainException("Awaiting the ground of a landmark at " + (int) x + ", " + (int) z); }

        /** The same where nothing depends on having it now, or null, also for a while after it could not be had. */
        @Nullable Seat known(@Nullable Ground ground) {
            if (seat != null || ground == null) return seat;
            if (!ground.hurried()) look(ground, false);
            else if (!missed) {
                // For a worker to look at once.
                missedAt = clock.getAsLong() - RETRY;
                missed = true;
            }
            return seat;
        }

        private boolean resting() { return missed && clock.getAsLong() - missedAt < RETRY; }

        /** A failure is noted before the lock is let go, so that all who waited for it take it as theirs. */
        private void look(Ground ground, boolean anyway) {
            if (!anyway && resting()) return;
            lock.lock();
            try {
                if (seat != null || !anyway && resting()) return;
                try { find(ground); }
                catch (MissingTerrainException missing) { /* a guess until then */ }
                finally {
                    if (seat == null) {
                        missedAt = clock.getAsLong();
                        missed = true;
                    }
                }
            } finally { lock.unlock(); }
        }

        void again(Ground ground, Executor workers) {
            if (resting() || !trying.compareAndSet(false, true)) return;
            missedAt = clock.getAsLong();
            try {
                workers.execute(() -> {
                    try { look(ground, true); }
                    finally { trying.set(false); }
                });
            } catch (RejectedExecutionException closing) { trying.set(false); }
        }

        /** Where it seems to stand on the ground a level draws. */
        Seat guess(int step, boolean quick, Ground drawn) {
            int kind = quick ? -step : step;
            Seat known = guesses.get(kind);
            if (known != null) return known;
            long before = drawn.mark();
            // One height for each voxel, as it is drawn.
            Map<Long, Integer> heights = new HashMap<>();
            Seat made = sit((bx, bz) -> {
                int i = Math.floorDiv(bx, step), j = Math.floorDiv(bz, step);
                return heights.computeIfAbsent((long) i << 32 | j & 0xffffffffL, cell -> drawn.land(i*step + (step >> 1), j*step + (step >> 1)));
            });
            if (!drawn.lacked(before)) guesses.put(kind, made);
            return made;
        }

        private Seat sit(Ground land) {
            return switch (mark.footing()) {
                case SUMMIT -> summit(land);
                // The stamp puts the lowest row at the seat, and in these that is not what is level with the ground.
                case LEVEL -> new Seat(x, z, level(land) + 1 + (int) mark.model().get().floor);
                // What is square to the compass and alike on both sides of its middle comes out even if that is the middle of a block.
                case FLOOR, MAST -> new Seat(Math.floor(x) + .5, Math.floor(z) + .5, land.land((int) Math.floor(x), (int) Math.floor(z)) + 1 + (int) mark.model().get().floor);
                case LEDGE -> new Seat(x, z, land.land((int) Math.floor(x), (int) Math.floor(z)) + 1 + (int) mark.model().get().floor);
                case GROUND -> {
                    boolean square = mark.bearing() == 0;
                    yield new Seat(square ? Math.floor(x) + .5 : x, square ? Math.floor(z) + .5 : z, land.land((int) Math.floor(x), (int) Math.floor(z)) + 1);
                }
                default -> new Seat(x, z, land.land((int) Math.floor(x), (int) Math.floor(z)) + 1);
            };
        }

        private int level(Ground land) {
            int[] heights = new int[48];
            for (int i = 0; i < heights.length; i++) {
                double turn = Math.PI*2*i/heights.length, mx = Math.sin(turn)*Landmark.RING, mz = Math.cos(turn)*Landmark.RING;
                heights[i] = land.land((int) Math.floor(x + mx*rx + mz*fx), (int) Math.floor(z + mx*rz + mz*fz));
            }
            Arrays.sort(heights);
            return heights[heights.length/2];
        }

        private Seat summit(Ground land) {
            double bestX = 0, bestZ = 0;
            int best = Integer.MIN_VALUE;
            for (int step : new int[] {16, 4, 1}) {
                double cx = bestX, cz = bestZ;
                int reach = step == 16 ? Landmark.SUMMIT_REACH/16 : 5;
                for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                    double mx = cx + i*step, mz = cz + j*step;
                    if (Math.hypot(mx, mz) > Landmark.SUMMIT_REACH) continue;
                    int y = land.land((int) Math.floor(x + mx*rx + mz*fx), (int) Math.floor(z + mx*rz + mz*fz));
                    // On a level top, the place nearest to the real one.
                    if (y < best || y == best && Math.hypot(mx, mz) >= Math.hypot(bestX, bestZ)) continue;
                    best = y;
                    bestX = mx;
                    bestZ = mz;
                }
            }
            // In the middle of a block, so that both sides of a statue come out alike. Its height 0 is level with the top.
            return new Seat(Math.floor(x + bestX*rx + bestZ*fx) + .5, Math.floor(z + bestX*rz + bestZ*fz) + .5, best + 1 + (int) mark.model().get().floor);
        }

        void stamp(Seat seat, Stamp out) {
            int x0 = out.x0, z0 = out.z0, step = out.step;
            out.places.add(this);
            out.seats.add(seat);
            LandmarkModel model = mark.model().get();
            double floor = model.floor;
            for (int i = 0; i < 256; i++) {
                int cellX = x0 + (i & 15)*step, cellZ = z0 + (i >> 4)*step;
                Shape shape = shape(seat, cellX, cellZ, step);
                if (shape == Shape.NONE) continue;
                double dx = cellX + step*.5 - seat.x, dz = cellZ + step*.5 - seat.z, mx = dx*ix + dz*iz, mz = dx*jx + dz*jz;
                boolean grounded = shape.bottom() <= floor, airy = !grounded && mark.footing() == Landmark.Footing.MAST;
                int top = seat.y - (int) floor + shape.top;
                // The cell is not lowered for its sake, so it goes in the nearest voxels.
                if (airy && step > 1) top = Math.floorDiv(top + 1 + (step >> 1), step)*step - 1;
                Column made = new Column(shape, top, step, grounded, mark.footing().cuts && !model.lies.has(mx, mz), airy, model.yard.at(mx, mz), null);
                // Two that overlap: the higher one, whatever the order of the table.
                if (out.cells[i] == null || made.top > out.cells[i].top) out.cells[i] = made;
            }
        }

        /** @param seat not looked at for one that is {@link #fixed}, whose clearing is round its coordinates for everyone */
        boolean open(@Nullable Seat seat, int bx, int bz) {
            if (mark.open() <= 0) return false;
            double dx = bx+.5 - (fixed() ? x : seat.x), dz = bz+.5 - (fixed() ? z : seat.z), mx = dx*ix + dz*iz, mz = dx*jx + dz*jz, away = Math.hypot(mx, mz)/mark.open();
            return away < 1 || away < 1 + WANDER && away < 1 + WANDER*wander(mx*2/mark.open(), mz*2/mark.open());
        }

        /** Round its coordinates, which for the ones that have grounds is where they stand. */
        boolean kept(int bx, int bz) { return Math.hypot(bx+.5 - x, bz+.5 - z)*scale < mark.kept(); }

        Shape shape(Seat seat, int cellX, int cellZ, int step) { return layout(seat, step).at(Math.floorDiv(cellX, step), Math.floorDiv(cellZ, step)); }

        /** All cells of one size, so that each part can be seen to hold on to the rest. */
        private Layout layout(Seat seat, int step) {
            Foot foot = new Foot(seat.x, seat.z, step);
            Layout known = layouts.get(foot);
            if (known != null) return known;
            // Guesses that are not kept can come out in many places.
            if (layouts.size() > 64) layouts.clear();
            return layouts.computeIfAbsent(foot, this::lay);
        }

        private Layout lay(Foot foot) {
            LandmarkModel model = mark.model().get();
            int step = foot.step;
            double midX = (model.minX+model.maxX())*.5, midZ = (model.minZ+model.maxZ())*.5;
            double halfX = model.maxX()-midX, halfZ = model.maxZ()-midZ;
            double wide = Math.abs(rx)*halfX + Math.abs(fx)*halfZ;
            double deep = Math.abs(rz)*halfX + Math.abs(fz)*halfZ;
            double atX = foot.x + midX*rx + midZ*fx, atZ = foot.z + midX*rz + midZ*fz;
            int cx = (int) Math.floor((atX-wide)/step), cz = (int) Math.floor((atZ-deep)/step);
            Layout out = new Layout(cx, cz, (int) Math.floor((atX+wide)/step) - cx + 1, (int) Math.floor((atZ+deep)/step) - cz + 1);
            int[][] strokes = strokes(foot, model, out);
            boolean[] counted = model.counted(step*scale);
            int[][] stands = stands(foot, model);
            for (int j = 0; j < out.nz; j++) for (int i = 0; i < out.nx; i++) out.cells[j*out.nx + i] = sample(foot, model, (cx+i)*step, (cz+j)*step, step, counted, stands, strokes[j*out.nx + i]);
            if (step == 1 && carved) for (int f = 0; f < stands.length; f++) carve(model, model.figures.get(f), stands[f], out);
            out.tie(step, model.floor);
            return out;
        }

        /**
         * The block each {@link LandmarkModel.Figure} stands on, the same for voxels of every size: the one its place is in. Where they are drawn
         * so many blocks wide and would share a side with one before, it is the nearest that keeps them apart.
         */
        private int[][] stands(Foot foot, LandmarkModel model) {
            int[][] out = new int[model.figures.size()][];
            for (int f = 0; f < out.length; f++) {
                LandmarkModel.Figure figure = model.figures.get(f);
                double px = foot.x + figure.x()*rx + figure.z()*fx, pz = foot.z + figure.x()*rz + figure.z()*fz, least = Double.MAX_VALUE;
                int x = (int) Math.floor(px), z = (int) Math.floor(pz);
                out[f] = new int[] {x, z};
                if (whole == 1) continue;
                for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
                    // The one it is in goes first, whatever the others are away.
                    double off = i == 0 && j == 0 ? -1 : Math.hypot(x+i+.5 - px, z+j+.5 - pz);
                    boolean apart = off < least;
                    for (int k = 0; k < f && apart; k++) {
                        int gapX = Math.abs(out[k][0]-x-i) - figure.blocks(), gapZ = Math.abs(out[k][1]-z-j) - figure.blocks();
                        apart = Math.max(gapX, gapZ) > 0 || gapX == 0 && gapZ == 0;
                    }
                    if (apart) { least = off; out[f] = new int[] {x+i, z+j}; }
                }
            }
            return out;
        }

        /** Puts a {@link LandmarkModel.Carving} on what is there of the platform it stands on. */
        private void carve(LandmarkModel model, LandmarkModel.Figure figure, int[] stand, Layout out) {
            LandmarkModel.Carving carving = figure.carving();
            if (carving == null) return;
            int foot = (int) Math.floor(figure.low()), reach = carving.reach();
            Rotation turned = Rotation.values()[(this.turned.ordinal() + carving.turn()) % 4];
            for (int ahead = -reach; ahead <= reach; ahead++) for (int side = -reach; side <= reach; side++) {
                int dx = turned == Rotation.NONE ? side : turned == Rotation.CLOCKWISE_90 ? -ahead : turned == Rotation.CLOCKWISE_180 ? -side : ahead;
                int dz = turned == Rotation.NONE ? ahead : turned == Rotation.CLOCKWISE_90 ? side : turned == Rotation.CLOCKWISE_180 ? -ahead : -side;
                int i = stand[0] + dx - out.cx, j = stand[1] + dz - out.cz;
                if (i < 0 || j < 0 || i >= out.nx || j >= out.nz) continue;
                for (int up = 0; up < carving.high(); up++) {
                    LandmarkModel.Matter matter = carving.at(side, up, ahead);
                    if (matter == null) continue;
                    LandmarkModel.Matter placed = new LandmarkModel.Matter(matter.near().rotate(turned), matter.far(), matter.weight(), 0, 0);
                    Shape there = out.cells[j*out.nx + i];
                    out.cells[j*out.nx + i] = there == Shape.NONE ? new Shape(foot + up, List.of(placed), 1) : there.with(foot + up, placed);
                }
            }
        }

        /** By cell, the matter of the strokes that go through it, block by block up from the floor. */
        private int[][] strokes(Foot foot, LandmarkModel model, Layout out) {
            int[][] all = new int[out.nx*out.nz][];
            int step = foot.step, blocks = blocks(model, step);
            double voxel = step*scale;
            // What stands in a row already, by cell.
            Map<Integer, Set<Integer>> rows = new HashMap<>();
            for (int from = 0, to; from < model.lines.size(); from = to) {
                int part = model.lines.get(from).part();
                to = from + 1;
                while (part != 0 && to < model.lines.size() && model.lines.get(to).part() == part) to++;
                LandmarkModel.Part of = part == 0 ? null : model.parts.get(part-1);
                double fit = of == null ? 1 : of.fit(voxel), overX = 0, overZ = 0;
                if (of != null && of.opened(voxel)) {
                    double atX = foot.x + of.x()*rx + of.z()*fx, atZ = foot.z + of.x()*rz + of.z()*fz;
                    overX = (Math.floor(atX/step) + .5)*step - atX;
                    overZ = (Math.floor(atZ/step) + .5)*step - atZ;
                }
                Map<Integer, int[]> own = new HashMap<>();
                for (LandmarkModel.Line line : model.lines.subList(from, to)) if (line.in(voxel)) {
                    int count = (int) Math.ceil(line.length()*4);
                    for (int k = 0; k <= count; k++) {
                        double t = k/(double) count, mx = line.x0() + t*(line.x1()-line.x0()), mz = line.z0() + t*(line.z1()-line.z0());
                        if (of != null) { mx = of.x() + (mx-of.x())*fit; mz = of.z() + (mz-of.z())*fit; }
                        int i = Math.floorDiv((int) Math.floor(foot.x + overX + mx*rx + mz*fx), step) - out.cx, j = Math.floorDiv((int) Math.floor(foot.z + overZ + mx*rz + mz*fz), step) - out.cz;
                        int y = (int) Math.floor(line.y0() + t*(line.y1()-line.y0()) - model.floor);
                        if (i < 0 || j < 0 || i >= out.nx || j >= out.nz || y < 0 || y >= blocks) continue;
                        own.computeIfAbsent(j*out.nx + i, cell -> new int[blocks])[y] = line.matter();
                    }
                }
                // What is not half a voxel high is not seen, and leaves its place to others.
                if (of != null && own.values().stream().allMatch(made -> height(made)*2 < step)) continue;
                if (of != null && of.row() != 0) {
                    Set<Integer> row = rows.computeIfAbsent(of.row(), none -> new HashSet<>());
                    if (own.keySet().stream().anyMatch(cell -> row.contains(cell) || touches(out, row, cell))) continue;
                    row.addAll(own.keySet());
                }
                for (var entry : own.entrySet()) {
                    int[] made = entry.getValue();
                    if (part != 0) raise(made, step);
                    int[] there = all[entry.getKey()];
                    if (there == null) { all[entry.getKey()] = made; continue; }
                    for (int y = 0; y < blocks; y++) if (made[y] != 0) there[y] = made[y];
                }
            }
            return all;
        }

        private static boolean touches(Layout out, Set<Integer> row, int cell) {
            for (int side = 0; side < 4; side++) if (row.contains(out.beside(cell, side))) return true;
            return false;
        }

        /**
         * What stands on the foot is at least most of a voxel high. The far view takes anything lower for a part of the ground beside it, and
         * gives it the look of that.
         */
        private static void raise(int[] made, int step) {
            int least = least(step), high = height(made);
            if (made[0] != 0 && high < least) Arrays.fill(made, high, least, made[high-1]);
        }
        private static int least(int step) { return step == 1 ? 0 : step*3/4 + 1; }
        /** How many blocks there can be in a column of a model, with what is raised. */
        private static int blocks(LandmarkModel model, int step) { return Math.max((model.rows+1)/2, least(step)); }
        /** How many blocks up from the floor strokes reach. */
        private static int height(int[] made) {
            int high = made.length;
            while (high > 0 && made[high-1] == 0) high--;
            return high;
        }

        private Shape sample(Foot seat, LandmarkModel model, int cellX, int cellZ, int step, boolean[] counted, int[][] stands, @Nullable int[] forced) {
            double ox = cellX - seat.x, oz = cellZ - seat.z;
            // The cell's own extent in the model's metres.
            double midX = (ox+step*.5)*ix + (oz+step*.5)*iz, midZ = (ox+step*.5)*jx + (oz+step*.5)*jz;
            double halfX = step*.5*(Math.abs(ix)+Math.abs(iz)), halfZ = step*.5*(Math.abs(jx)+Math.abs(jz));
            if (midX+halfX < model.minX || midX-halfX > model.maxX() || midZ+halfZ < model.minZ || midZ-halfZ > model.maxZ()) return Shape.NONE;
            int side = Math.clamp((int) Math.ceil(step*2*Math.hypot(ix, iz)), 2, 16), width = model.matters.size() + 1;
            int blocks = blocks(model, step);
            int[] pile = null;
            for (int j = 0; j < side; j++) for (int i = 0; i < side; i++) {
                double wx = ox + (i+.5)*step/side, wz = oz + (j+.5)*step/side, mx = wx*ix + wz*iz, mz = wx*jx + wz*jz;
                int high = model.rows;
                for (int f = 0; f < stands.length; f++) {
                    LandmarkModel.Figure figure = model.figures.get(f);
                    boolean carves = step == 1 && carved && figure.carving() != null;
                    if (figure.blocks() == 0 && !carves) continue;
                    int low = (int) ((figure.low()-model.floor)*LandmarkModel.FINE);
                    if (figure.has(mx, mz)) high = low;
                    if (carves) continue;
                    // From the middle of the block it stands on, and turned.
                    double dx = seat.x + wx - stands[f][0] - .5, dz = seat.z + wz - stands[f][1] - .5, by = step == 1 ? whole : 1;
                    double tx = (dx*slantCos + dz*slantSin)*by, tz = (dz*slantCos - dx*slantSin)*by, ax = figure.x() + tx*ix + tz*iz, az = figure.z() + tx*jx + tz*jz;
                    int column = figure.has(ax, az) ? model.column(ax, az) : -1;
                    if (column < 0 || model.empty(column)) continue;
                    if (pile == null) pile = new int[blocks*2*width];
                    model.pile(column, pile, counted, low, model.rows);
                }
                int column = model.column(mx, mz);
                if (column < 0 || model.empty(column)) continue;
                if (pile == null) pile = new int[blocks*2*width];
                model.pile(column, pile, counted, 0, high);
            }
            if (pile == null && forced == null) return Shape.NONE;
            // Half a block, but a little less of a voxel: the sides of a big thing should not come and go with the distance.
            double enough = (step == 1 ? .5 : .4)*side*side;
            int top = blocks-1;
            while (top >= 0 && (forced == null || forced[top] == 0) && filled(pile, width, top, 1) < enough) top--;
            if (top < 0) return Shape.NONE;
            int rows = Math.ceilDiv(top+1, step), last = -1;
            LandmarkModel.Matter[] matters = new LandmarkModel.Matter[rows];
            for (int row = 0; row < rows; row++) {
                int from = top+1 - (row+1)*step, held = forced == null ? 0 : stroke(model, forced, Math.max(0, from), from+step);
                // Only the part of the lowest voxel over the foot counts, or it could end in the air.
                int over = Math.min(step, from+step);
                if (row > 0 && held == 0 && filled(pile, width, from+step-over, over) < enough*over) continue;
                int best = held, most = 0;
                // A thin thing is of its own colour, and not of what lies behind its strokes.
                if (pile != null && (held == 0 || model.matters.get(held-1).thin() == 0)) for (int m = 1; m < width; m++) {
                    int sum = 0;
                    for (int r = Math.max(0, from)*2; r < (from+step)*2; r++) sum += pile[r*width + m];
                    if (sum*model.matters.get(m-1).weight() > most) { most = sum*model.matters.get(m-1).weight(); best = m; }
                }
                for (LandmarkModel.Bands bands : model.bands) {
                    double middle = model.floor + from + step*.5;
                    if (step > 1 && bands.has(best, middle)) best = bands.at(middle, step);
                }
                matters[row] = model.matters.get(best-1);
                last = row;
            }
            return new Shape((int) model.floor + top, Arrays.asList(last+1 == rows ? matters : Arrays.copyOf(matters, last+1)), step);
        }

        /** The matter that strokes have most of between two heights, by its weight, or 0. */
        private static int stroke(LandmarkModel model, int[] forced, int from, int to) {
            int best = 0, most = 0;
            for (int m = 1; m <= model.matters.size(); m++) {
                int sum = 0;
                for (int y = from; y < to; y++) if (forced[y] == m) sum += model.matters.get(m-1).weight();
                if (sum > most) { most = sum; best = m; }
            }
            return best;
        }

        /** How many samples are filled in these blocks, where one that is filled to the top counts as one a block. */
        private static double filled(@Nullable int[] pile, int width, int from, int count) {
            if (pile == null) return 0;
            int sum = 0;
            for (int i = from*2*width; i < (from+count)*2*width; i++) sum += pile[i];
            return sum*.5;
        }
    }

    /** One cell of a landmark, whatever the ground is: rows of one voxel each, down from its exact top over the foot. */
    private record Shape(int top, List<LandmarkModel.Matter> rows, int step) {
        static final Shape NONE = new Shape(0, List.of(), 1);
        int bottom() { return top+1 - rows.size()*step; }
        boolean has(int row) { return row >= 0 && row < rows.size() && rows.get(row) != null; }
        /** The lower side of a row. */
        int under(int row) { return top+1 - (row+1)*step; }
        /** With one voxel more, whose lower side is some whole voxels from its own, over them or under them. */
        Shape with(int under, LandmarkModel.Matter matter) {
            int row = (under(0) - under)/step, over = Math.max(0, -row);
            List<LandmarkModel.Matter> more = new ArrayList<>(Collections.nCopies(over, null));
            more.addAll(rows);
            while (more.size() <= row) more.add(null);
            if (more.get(row + over) == null) more.set(row + over, matter);
            return new Shape(top + over*step, more, step);
        }
    }

    /** Where a model's middle is, and the size of its voxels. The height of its foot makes no difference to its shape. */
    private record Foot(double x, double z, int step) {}

    /** A whole landmark in voxels of one size. */
    private static final class Layout {
        final int cx, cz, nx, nz;
        final Shape[] cells;

        Layout(int cx, int cz, int nx, int nz) {
            this.cx = cx; this.cz = cz; this.nx = nx; this.nz = nz;
            cells = new Shape[nx*nz];
        }

        Shape at(int x, int z) {
            int i = x-cx, j = z-cz;
            return i < 0 || j < 0 || i >= nx || j >= nz ? Shape.NONE : cells[j*nx + i];
        }

        /**
         * Thin parts can come apart in voxels, or hang on by an edge alone. Each such piece is tied, by the shortest way from side
         * to side, to what leads down to the foot.
         */
        void tie(int step, double floor) {
            boolean[][] held = new boolean[cells.length][], seen = new boolean[cells.length][];
            for (int c = 0; c < cells.length; c++) held[c] = new boolean[cells[c].rows.size()];
            IntArrayList from = new IntArrayList();
            for (int c = 0; c < cells.length; c++) if (cells[c] != Shape.NONE && cells[c].bottom() <= floor) from.add(voxel(c, cells[c].rows.size()-1));
            flood(from, held);
            for (int c = 0; c < cells.length; c++) for (int r = 0; r < cells[c].rows.size(); r++) {
                if (held[c][r] || !cells[c].has(r)) continue;
                for (int k = 0; k < cells.length; k++) seen[k] = new boolean[held[k].length];
                IntArrayList piece = flood(IntArrayList.of(voxel(c, r)), seen);
                // Voxels by their cell and lower side, and how each was come to.
                List<long[]> way = new ArrayList<>();
                Set<Long> known = new HashSet<>();
                for (int k = 0; k < piece.size(); k++) {
                    int cell = piece.getInt(k) >>> 9, under = cells[cell].under(piece.getInt(k) & 511);
                    way.add(new long[] {cell, under, -1});
                    known.add((long) cell << 32 | under & 0xffffffffL);
                }
                int at = 0;
                while (way.get(at)[1] > floor && !touches(held, (int) way.get(at)[0], (int) way.get(at)[1], step)) {
                    int cell = (int) way.get(at)[0], under = (int) way.get(at)[1];
                    if (known.add((long) cell << 32 | under-step & 0xffffffffL)) way.add(new long[] {cell, under-step, at});
                    for (int side = 0; side < 4; side++) {
                        int next = beside(cell, side);
                        if (next < 0) continue;
                        // Its voxels need not be level with these.
                        int off = cells[next] == Shape.NONE ? 0 : Math.floorMod(cells[next].under(0) - under, step);
                        if (known.add((long) next << 32 | under+off-(off*2 > step ? step : 0) & 0xffffffffL)) way.add(new long[] {next, under+off-(off*2 > step ? step : 0), at});
                    }
                    at++;
                }
                int start = at;
                while (way.get(start)[2] >= 0) start = (int) way.get(start)[2];
                int first = (int) way.get(start)[0];
                LandmarkModel.Matter matter = cells[first].rows.get((cells[first].under(0) - (int) way.get(start)[1])/step);
                for (int k = at; way.get(k)[2] >= 0; k = (int) way.get(k)[2]) {
                    int cell = (int) way.get(k)[0], under = (int) way.get(k)[1], before = cells[cell].top;
                    boolean none = cells[cell] == Shape.NONE;
                    cells[cell] = none ? new Shape(under + step-1, List.of(matter), step) : cells[cell].with(under, matter);
                    boolean[] more = new boolean[cells[cell].rows.size()];
                    if (!none) System.arraycopy(held[cell], 0, more, (cells[cell].top - before)/step, held[cell].length);
                    held[cell] = more;
                }
                int end = (int) way.get(at)[0];
                flood(IntArrayList.of(voxel(end, (cells[end].under(0) - (int) way.get(at)[1])/step)), held);
                if (!held[c][r]) r--;
            }
            // Most columns of a wall or a floor are alike.
            Map<Shape, Shape> alike = new HashMap<>();
            for (int c = 0; c < cells.length; c++) if (cells[c] != Shape.NONE) cells[c] = alike.computeIfAbsent(cells[c], shape -> shape);
        }

        private static int voxel(int cell, int row) { return cell << 9 | row; }

        /** Everything filled that is reached side by side, itself marked too. */
        private IntArrayList flood(IntArrayList from, boolean[][] seen) {
            IntArrayList all = new IntArrayList(from);
            for (int k = 0; k < all.size(); k++) seen[all.getInt(k) >>> 9][all.getInt(k) & 511] = true;
            for (int k = 0; k < all.size(); k++) {
                int cell = all.getInt(k) >>> 9, row = all.getInt(k) & 511;
                for (int r = row-1; r <= row+1; r += 2) if (cells[cell].has(r) && !seen[cell][r]) { seen[cell][r] = true; all.add(voxel(cell, r)); }
                for (int side = 0; side < 4; side++) {
                    int next = beside(cell, side);
                    if (next < 0 || cells[next] == Shape.NONE) continue;
                    int level = Math.floorDiv(cells[next].under(0) - cells[cell].under(row), cells[cell].step);
                    for (int r = level-1; r <= level+1; r++)
                        if (cells[next].has(r) && !seen[next][r] && Math.abs(cells[next].under(r) - cells[cell].under(row)) < cells[cell].step) { seen[next][r] = true; all.add(voxel(next, r)); }
                }
            }
            return all;
        }

        /** Whether a voxel, filled or not, has one of these at a side, or over or under it. */
        private boolean touches(boolean[][] held, int cell, int under, int step) {
            for (int side = -1; side < 4; side++) {
                int next = side < 0 ? cell : beside(cell, side);
                if (next < 0 || cells[next] == Shape.NONE) continue;
                int level = Math.floorDiv(cells[next].under(0) - under, step);
                for (int r = Math.max(0, level-1); r <= level+1 && r < held[next].length; r++)
                    if (held[next][r] && Math.abs(cells[next].under(r) - under) < (side < 0 ? step+1 : step)) return true;
            }
            return false;
        }

        private int beside(int cell, int side) {
            int i = cell%nx + (side == 0 ? 1 : side == 1 ? -1 : 0), j = cell/nx + (side == 2 ? 1 : side == 3 ? -1 : 0);
            return i < 0 || j < 0 || i >= nx || j >= nz ? -1 : j*nx + i;
        }
    }

    /** All that landmarks do to one column of cells. */
    static final class Stamp {
        final Column[] cells = new Column[256];
        /** Drawn on a guess of the ground, to be made again once {@link #ready}. */
        boolean guessed;
        private final int x0, z0, step;
        private final List<Placed> places = new ArrayList<>(1);
        private final List<Seat> seats = new ArrayList<>(1);
        /** Those that keep trees away from some of it, though they may stand further off. */
        private final List<Placed> open = new ArrayList<>(0);

        private Stamp(int x0, int z0, int step) {
            this.x0 = x0;
            this.z0 = z0;
            this.step = step;
        }

        /** Where a cell is. */
        int x(int cell) { return x0 + (cell & 15)*step; }
        int z(int cell) { return z0 + (cell >> 4)*step; }

        /** Whether a landmark fills a cell, also one just outside the column. */
        boolean fills(int i, int j) {
            if (i >= 0 && j >= 0 && i < 16 && j < 16) return cells[j*16 + i] != null;
            for (int k = 0; k < places.size(); k++)
                if (places.get(k).shape(seats.get(k), x0 + i*step, z0 + j*step, step) != Shape.NONE) return true;
            return false;
        }

        /**
         * Whether the horizon makes up no district in a cell: where a landmark is, and right beside one that brings its own
         * ground, whose quay counts as built-up land. Past 32 m a cell is more than that quay.
         */
        boolean clears(int i, int j) {
            if (fills(i, j)) return true;
            for (int k = 0; k < places.size(); k++) if (places.get(k).keepsQuay(step))
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++)
                    if (places.get(k).shape(seats.get(k), x0 + (i+di)*step, z0 + (j+dj)*step, step) != Shape.NONE) return true;
            return false;
        }

        /** Whether a place is kept free of trees. */
        boolean open(int x, int z) {
            for (int i = 0; i < places.size(); i++) if (places.get(i).open(seats.get(i), x, z)) return true;
            for (Placed p : open) if (p.open(null, x, z)) return true;
            return false;
        }

        /** Whether a mapped building makes way for a landmark. The same for each column it reaches into. */
        boolean claims(CitySource.Building building) {
            double minX = Double.MAX_VALUE, minZ = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
            for (double[] ring : building.rings()) for (int i = 0; i < ring.length; i += 2) {
                minX = Math.min(minX, ring[i]); maxX = Math.max(maxX, ring[i]);
                minZ = Math.min(minZ, ring[i+1]); maxZ = Math.max(maxZ, ring[i+1]);
            }
            for (int i = 0; i < places.size(); i++) {
                Placed p = places.get(i);
                Seat seat = seats.get(i);
                // One that goes on where nobody asks the landmark would be cut in half.
                if (minX < p.minX || minZ < p.minZ || maxX > p.maxX || maxZ > p.maxZ) continue;
                double dx = (minX+maxX)*.5 - seat.x, dz = (minZ+maxZ)*.5 - seat.z;
                if (p.mark.claim().takes(dx*p.ix + dz*p.iz, dx*p.jx + dz*p.jz)) return true;
            }
            return false;
        }
    }

    /** A landmark in one cell of a plan. */
    static final class Column {
        private final Shape shape;
        private final int step;
        /** The highest block and the lowest. */
        final int top, low;
        /** Whether it stands on the ground here, which then goes up to it, rather than over it or on a building. */
        final boolean grounded;
        /** Whether ground that lies higher makes way for it. */
        final boolean cuts;
        /** Whether it is far over everything here, which stays just as it would be without it. */
        final boolean airy;
        /** What {@link LandmarkModel.Yard} says of it. */
        private final double yard;
        /** What a path that crosses a yard is made of. */
        @Nullable private final BlockState path;

        private Column(Shape shape, int top, int step, boolean grounded, boolean cuts, boolean airy, double yard, @Nullable BlockState path) {
            this.shape = shape;
            this.top = top;
            this.step = step;
            this.grounded = grounded;
            this.cuts = cuts;
            this.airy = airy;
            this.yard = yard;
            this.path = path;
            low = top+1 - shape.rows.size()*step;
        }

        /** Rows go down from the row the top is in. The engine then lowers a far cell until its top is where it should be. */
        private int row(int y) { return Math.floorDiv(top, step) - Math.floorDiv(y, step); }
        /** The same on ground this high, or null if there is nothing to see of it there. A yard meets that ground at its edge. */
        @Nullable Column on(int ground) {
            if (Double.isNaN(yard)) return !cuts && ground >= top ? null : this;
            // A landmark that cuts nothing away only lies on the ground there.
            int to = (int) Math.round(ground + yard*(cuts ? top-ground : Math.max(0, top-ground)));
            return to == ground ? null : to == top ? this : new Column(shape, to, step, grounded, cuts, airy, yard, null);
        }
        boolean yard() { return !Double.isNaN(yard); }
        /** With a path over it. */
        Column paved(BlockState path) { return new Column(shape, top, step, grounded, cuts, airy, yard, path); }
        boolean over(int y) { return row(y) < 0; }
        boolean under(int y) { return row(y) >= shape.rows.size(); }
        /** Where the middle of a voxel ends up once the cell is lowered. */
        int shown(int y) { return step == 1 ? y : top + 1 + (step >> 1) - (row(y)+1)*step; }
        @Nullable BlockState state(int y, CitySampling purpose) {
            if (path != null && row(y) == 0) return path;
            LandmarkModel.Matter matter = shape.rows.get(row(y));
            return matter == null ? null : purpose == CitySampling.FAR ? matter.far() : matter.near();
        }
        /** What goes down from its foot to ground that lies lower: more of the same. */
        BlockState fill(CitySampling purpose) {
            LandmarkModel.Matter matter = shape.rows.getLast();
            return purpose == CitySampling.FAR ? matter.far() : matter.near();
        }
    }
}
