package io.earthplatform.minecraft.cubic.earth;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator.Shared;
import it.unimi.dsi.fastutil.HashCommon;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;

/**
 * Lava flows of relief v3's bare lava country: long lobes that run down the mountain, widen, fork and end in a rounded front,
 * younger ones over older. Each is followed down the survey's slope from a source on a fixed lattice, so a column has the same flow
 * over it at every voxel, in any order and on any thread. What rock a flow is made of is for {@link MountainGround} to say.
 */
final class LavaFlows {
    /** Heights in metres at a block, coarse enough that no gully turns a flow aside. */
    @FunctionalInterface interface Heights { double at(double x, double z); }

    /** One straight piece of a flow, from its narrower end to the wider: half widths {@code r0} and {@code r1} in blocks. */
    record Piece(double x0, double z0, double x1, double z1, double r0, double r1, double age, long flow) {}

    /** One flow's pieces, trunk first, in a box that holds all they can cover. */
    record Flow(double age, long flow, double widest, double west, double north, double east, double south, Piece[] pieces) {
        static Flow of(List<Piece> pieces) {
            double widest = 0, west = Double.MAX_VALUE, north = Double.MAX_VALUE, east = -Double.MAX_VALUE, south = -Double.MAX_VALUE;
            for (Piece p : pieces) {
                double r = Math.max(p.r0, p.r1), reach = reach(r);
                widest = Math.max(widest, r);
                west = Math.min(west, Math.min(p.x0, p.x1) - reach);
                north = Math.min(north, Math.min(p.z0, p.z1) - reach);
                east = Math.max(east, Math.max(p.x0, p.x1) + reach);
                south = Math.max(south, Math.max(p.z0, p.z1) + reach);
            }
            return new Flow(pieces.getFirst().age, pieces.getFirst().flow, widest, west, north, east, south, pieces.toArray(Piece[]::new));
        }

        boolean meets(double x0, double z0, double x1, double z1) { return east > x0 && west < x1 && south > z0 && north < z1; }
    }

    /** The flow over a column: its age, 0 for the youngest to 1, and how far inside its side the column lies, in blocks. */
    record Over(double age, double inside, long flow) {}

    /**
     * What a flow is before the ground has its say: its source, the length it may run, trunk and arm together, half its width, its age, and the
     * numbers by which it winds and forks. Each is drawn by itself, and none says anything of another.
     */
    record Source(double x, double z, double length, double wide, double age, double fork, boolean forks, double turn, double arm, double bend, double armBend, long flow) {}

    /** Keeps what was worked out from heights, as {@link EarthGenerator#shared} does: what was made while a tile lacked its neighbour only until that comes. */
    interface Keep { <V> V get(RotatingCache<Long, Shared<V>> kept, ConcurrentHashMap<Long, CompletableFuture<Shared<V>>> inFlight, long key, Supplier<V> make); }

    /** Blocks between sources, blocks a flow is followed at a time, the longest flow, and half the greatest width with its bulges. */
    static final int CELL = 350, STEP = 64, LONGEST = 3900, WIDEST = 190;
    /** Blocks across the squares whose flows are gathered once. */
    static final int TILE = 256;
    /** Blocks across the voxels from which on no flow is drawn: all but the fronts of the widest would be narrower than one. */
    static final int UNSEEN = 128;
    /**
     * How much flow lies over ground, as the mean number of flows over a column: 0.5 to 0.7 all over Etna and Mauna Loa, 0.85 on a smooth cone. Flows are strewn evenly and
     * independently, so the share of ground whose uppermost flow is younger than an age is 1 - exp(-THICK * age).
     */
    static final double THICK = 0.75;
    /** Rise per run under which a flow comes to rest, and the length under which it is none. */
    private static final double REST = 0.05, SHORTEST = 420;
    private static final Flow[] NONE = {};
    /** How far a side bulges beyond its piece's half width, as a share of it, and how rough it is, in blocks. */
    private static final double BULGE = 0.32, ROUGH = 5;
    /** How much broader a flow is just before its front than it would have grown by then. */
    private static final double FRONT = 1.25;

    private final long seed;
    private final Keep keep;
    private final RotatingCache<Long, Shared<Flow[]>> flows = new RotatingCache<>(1 << 13), tiles = new RotatingCache<>(1 << 10);
    private final ConcurrentHashMap<Long, CompletableFuture<Shared<Flow[]>>> flowsInFlight = new ConcurrentHashMap<>(), tilesInFlight = new ConcurrentHashMap<>();

    LavaFlows(long seed, Keep keep) {
        this.seed = seed;
        this.keep = keep;
    }

    void shed() {
        flows.shed();
        tiles.shed();
    }

    /** A flow's {@code k}th number from 0 to 1. Fully mixed, for a hash of one multiplication leaves the numbers of one flow a fixed step apart. */
    private static double part(long hash, int k) { return (HashCommon.murmurHash3(hash + k * 0x9E3779B97F4A7C15L) >>> 11) * 0x1.0p-53; }

    /** The source of one cell of the lattice, and all that is drawn for its flow. No two cells have the same {@link Source#flow}. */
    Source source(int i, int j) {
        long hash = HashCommon.murmurHash3(HashCommon.murmurHash3((long) i << 32 | j & 0xFFFFFFFFL) ^ seed);
        // Many are short and a few long, as the ground's own are.
        return new Source((i + part(hash, 1)) * CELL, (j + part(hash, 2)) * CELL, 900 + (LONGEST - 900) * part(hash, 3) * part(hash, 4),
                22 + 88 * part(hash, 5) * part(hash, 12), part(hash, 6), 0.15 + 0.4 * part(hash, 7), part(hash, 8) < 0.8,
                (part(hash, 9) < 0.5 ? -1 : 1) * (0.7 + 0.5 * part(hash, 10)), 0.45 + 0.6 * part(hash, 11), 6.28 * part(hash, 13), 6.28 * part(hash, 14), hash);
    }

    /**
     * The youngest flow over a column, or null between flows.
     *
     * @param metres metres to a block at a place, for slopes. A flow asks at its own source, so the first column to ask for it makes no difference
     * @param voxel  flows under two voxels wide grow thinner and under one are left out. Marks on walls go sooner, but flows run on for dozens of
     *               voxels and do not speckle, and with them gone too soon the country would turn darker on the way out
     */
    @Nullable Over over(Heights heights, Heights metres, MountainGround.Noise noise, int x, int z, int voxel) {
        if (voxel >= UNSEEN) return null;
        double bulge = Double.NaN, rough = 0, cx = x + 0.5, cz = z + 0.5;
        for (Flow f : tile(heights, metres, Math.floorDiv(x, TILE), Math.floorDiv(z, TILE))) {
            if (2 * f.widest <= voxel || !f.meets(cx, cz, cx, cz)) continue;
            if (Double.isNaN(bulge)) {
                // Sides bulge and pinch over a few dozen blocks and are rough close by.
                bulge = 1 + BULGE * noise.at(x / 95.0 + 61.7, z / 95.0 - 14.2);
                double kept = MountainGround.kept(15, voxel);
                if (kept > 0) rough = ROUGH * kept * noise.at(x / 15.0 - 33.6, z / 15.0 + 70.9);
            }
            boolean under = false;
            double inside = 0;
            for (Piece p : f.pieces) {
                double dx = p.x1 - p.x0, dz = p.z1 - p.z0, px = cx - p.x0, pz = cz - p.z0;
                double t = Mth.clamp((px * dx + pz * dz) / (dx * dx + dz * dz), 0, 1), radius = p.r0 + t * (p.r1 - p.r0);
                double shown = Math.min(1, 2 * radius / voxel - 1);
                if (shown <= 0) continue;
                double half = radius * bulge * (shown < 1 ? Math.sqrt(shown) : 1) + rough, ex = px - t * dx, ez = pz - t * dz;
                if (half <= 0 || ex * ex + ez * ez > half * half * (1 + 1e-9)) continue;
                double in = half - Math.hypot(ex, ez);
                // Of one flow's pieces the one the column lies deepest in says how far its side is.
                if (in > inside) { inside = in; under = true; }
            }
            // Youngest first: the first flow found is the one on top.
            if (under) return new Over(f.age, inside, f.flow);
        }
        return null;
    }

    /** As far from a piece of this half width as it can cover ground; noise reaches a hair over 1. */
    private static double reach(double radius) { return (1.01 + BULGE) * radius + 1.2 * ROUGH; }

    /** How much of that flow a voxel is too coarse for. Measured on slopes and cones, where it hardly differs. */
    static double gone(int voxel) { return voxel < 32 ? 0 : voxel < 64 ? 0.15 : voxel < UNSEEN ? 0.565 : 1; }

    private Flow[] tile(Heights heights, Heights metres, int tx, int tz) {
        return keep.get(tiles, tilesInFlight, (long) tx << 32 | tz & 0xFFFFFFFFL, () -> gather(heights, metres, tx, tz));
    }

    private Flow[] gather(Heights heights, Heights metres, int tx, int tz) {
        double west = (double) tx * TILE, north = (double) tz * TILE, far = LONGEST + WIDEST;
        List<Flow> here = new ArrayList<>();
        List<Piece> pieces = new ArrayList<>();
        for (int i = Mth.floor((west - far) / CELL); i <= Mth.floor((west + TILE + far) / CELL); i++)
            for (int j = Mth.floor((north - far) / CELL); j <= Mth.floor((north + TILE + far) / CELL); j++) {
                Source from = source(i, j);
                // Most sources are too far off for their own length and width: no height is read for those.
                double east = Math.max(Math.max(west - from.x, from.x - west - TILE), 0), south = Math.max(Math.max(north - from.z, from.z - north - TILE), 0);
                double most = from.length + reach(FRONT * from.wide);
                if (east * east + south * south > most * most) continue;
                for (Flow f : keep.get(flows, flowsInFlight, (long) i << 32 | j & 0xFFFFFFFFL, () -> flow(heights, metres, from))) {
                    if (!f.meets(west, north, west + TILE, north + TILE)) continue;
                    for (Piece p : f.pieces) {
                        double reach = reach(Math.max(p.r0, p.r1));
                        if (Math.max(p.x0, p.x1) + reach > west && Math.min(p.x0, p.x1) - reach < west + TILE
                                && Math.max(p.z0, p.z1) + reach > north && Math.min(p.z0, p.z1) - reach < north + TILE) pieces.add(p);
                    }
                    if (!pieces.isEmpty()) here.add(Flow.of(pieces));
                    pieces.clear();
                }
            }
        // Youngest first, so most columns are done after a few.
        here.sort(java.util.Comparator.comparingDouble(Flow::age).thenComparingLong(Flow::flow));
        return here.toArray(NONE);
    }

    /** The flow from a source, with its fork, or nothing where the ground is too level. */
    private static Flow[] flow(Heights heights, Heights metres, Source from) {
        double scale = metres.at(from.x, from.z);
        if (!(scale > 0)) return NONE;
        List<double[]> path = run(heights, scale, from.x, from.z, 0, 0, from.length, from.bend);
        int points = path.size();
        if ((points - 1) * STEP < SHORTEST) return NONE;
        List<Piece> pieces = new ArrayList<>();
        lay(pieces, path, 0.3 * from.wide, from.wide, from.age, from.flow);
        // Most of the longer ones part around a rise: an arm leaves to one side and finds its own way down.
        if (points > 14 && from.forks) {
            int fork = 3 + (int) ((points - 4) * from.fork);
            double[] at = path.get(fork), before = path.get(fork - 1);
            double ax = (at[0] - before[0]) / STEP, az = (at[1] - before[1]) / STEP, cos = Math.cos(from.turn), sin = Math.sin(from.turn);
            // Trunk and arm together are no longer than the flow may be, or the squares farther off would not know of it and cut it.
            double length = Math.min((points - fork) * STEP * from.arm, from.length - fork * STEP);
            List<double[]> arm = run(heights, scale, at[0], at[1], ax * cos - az * sin, ax * sin + az * cos, length, from.armBend);
            if (arm.size() > 4) lay(pieces, arm, 0.45 * from.wide, 0.8 * from.wide, from.age, from.flow);
        }
        return new Flow[] {Flow.of(pieces)};
    }

    /** Lays pieces along a path: a narrow channel at first, then ever wider, and broadest just before the front. */
    private static void lay(List<Piece> pieces, List<double[]> path, double from, double to, double age, long id) {
        int last = path.size() - 1;
        for (int k = 0; k < last; k++) {
            double[] a = path.get(k), b = path.get(k + 1);
            pieces.add(new Piece(a[0], a[1], b[0], b[1], width(from, to, (double) k / last), width(from, to, (double) (k + 1) / last), age, id));
        }
    }

    private static double width(double from, double to, double along) {
        return from + (to - from) * Math.sqrt(along) * (along > 0.8 ? 1 + (FRONT - 1) * (along - 0.8) / 0.2 : 1);
    }

    /** The way down from a point, a step at a time, until the length is used up or the ground is too level. {@code alongX} and {@code alongZ}: the way it sets out, or 0. */
    private static List<double[]> run(Heights heights, double metres, double x, double z, double alongX, double alongZ, double length, double bend) {
        List<double[]> path = new ArrayList<>();
        path.add(new double[] {x, z});
        double span = 1.5 * STEP;
        for (int left = (int) (length / STEP); left > 0; left--) {
            double dx = heights.at(x - span, z) - heights.at(x + span, z), dz = heights.at(x, z - span) - heights.at(x, z + span), fall = Math.hypot(dx, dz);
            if (!(fall / (2 * span * metres) >= REST)) break;
            // Lava keeps on the way it is going, so it rounds a bend instead of turning at once.
            // It winds a little to either side of the steepest way, for it dams itself up.
            double aside = 0.35 * Math.min(1, path.size() / 6.0) * Math.sin(bend += 0.42);
            alongX = 0.6 * alongX + 0.4 * (dx - aside * dz) / fall;
            alongZ = 0.6 * alongZ + 0.4 * (dz + aside * dx) / fall;
            double on = Math.hypot(alongX, alongZ);
            // At the bottom of a gully that turns back on itself.
            if (on < 0.15) break;
            alongX /= on;
            alongZ /= on;
            // Nor does it climb out of a hollow.
            if (alongX * dx + alongZ * dz < 0) break;
            path.add(new double[] {x += alongX * STEP, z += alongZ * STEP});
        }
        return path;
    }
}
