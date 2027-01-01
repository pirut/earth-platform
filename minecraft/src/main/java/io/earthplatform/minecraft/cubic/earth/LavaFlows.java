package io.earthplatform.minecraft.cubic.earth;

import java.util.ArrayList;
import java.util.List;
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
    record Piece(double x0, double z0, double x1, double z1, double r0, double r1, double age, int flow) {}

    /** The flow over a column: its age, 0 for the youngest to 1, and how far inside its side the column lies, in blocks. */
    record Over(double age, double inside, int flow) {}

    /** Blocks between sources, blocks a flow is followed at a time, the longest flow, and half the greatest width with its bulges. */
    static final int CELL = 350, STEP = 64, LONGEST = 3900, WIDEST = 190;
    /** Blocks across the squares whose flows are gathered once. */
    static final int TILE = 256;
    /** Rise per run under which a flow comes to rest, and the length under which it is none. */
    private static final double REST = 0.05, SHORTEST = 420;
    private static final Piece[] NONE = {};

    private final long seed;
    private final EarthGenerator.HydroCache<Piece[]> flows = new EarthGenerator.HydroCache<>(1 << 13), tiles = new EarthGenerator.HydroCache<>(1 << 9);

    LavaFlows(long seed) { this.seed = seed; }

    void shed() {
        flows.shed();
        tiles.shed();
    }

    private static double part(long hash, int k) { return (it.unimi.dsi.fastutil.HashCommon.mix(hash + k * 0x9E3779B97F4A7C15L) >>> 11) * 0x1.0p-53; }

    /**
     * The youngest flow over a column, or null between flows.
     *
     * @param metres metres to a block at a place, for slopes. A flow asks at its own source, so the first column to ask for it makes no difference
     * @param voxel  a voxel flows narrower than two of are left out of, as marks on walls are, so that nothing speckles
     */
    @Nullable Over over(Heights heights, Heights metres, MountainGround.Noise noise, int x, int z, int voxel) {
        Piece[] near = tile(heights, metres, Math.floorDiv(x, TILE), Math.floorDiv(z, TILE));
        if (near.length == 0) return null;
        // Sides bulge and pinch over a few dozen blocks and are rough close by.
        double bulge = 1 + 0.32 * noise.at(x / 95.0 + 61.7, z / 95.0 - 14.2), rough = 5 * MountainGround.kept(15, voxel) * noise.at(x / 15.0 - 33.6, z / 15.0 + 70.9);
        Piece best = null;
        double inside = 0;
        for (Piece p : near) {
            if (best != null && p.flow != best.flow && p.age >= best.age) continue;
            double dx = p.x1 - p.x0, dz = p.z1 - p.z0, px = x + 0.5 - p.x0, pz = z + 0.5 - p.z0;
            double t = Mth.clamp((px * dx + pz * dz) / (dx * dx + dz * dz), 0, 1), radius = p.r0 + t * (p.r1 - p.r0);
            double shown = MountainGround.kept(2 * radius, voxel);
            if (shown <= 0) continue;
            double in = radius * bulge * Math.sqrt(shown) + rough - Math.hypot(px - t * dx, pz - t * dz);
            if (in <= 0) continue;
            // Of one flow's pieces the one the column lies deepest in says how far its side is.
            if (best == null || p.flow != best.flow || in > inside) { inside = in; best = p; }
        }
        return best == null ? null : new Over(best.age, inside, best.flow);
    }

    private Piece[] tile(Heights heights, Heights metres, int tx, int tz) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) tx << 32 | tz & 0xFFFFFFFFL);
        Piece[] made = tiles.get(key);
        if (made != null) return made;
        double west = (double) tx * TILE, north = (double) tz * TILE, reach = LONGEST + WIDEST;
        List<Piece> here = new ArrayList<>();
        for (int i = Mth.floor((west - reach) / CELL); i <= Mth.floor((west + TILE + reach) / CELL); i++)
            for (int j = Mth.floor((north - reach) / CELL); j <= Mth.floor((north + TILE + reach) / CELL); j++)
                for (Piece p : flow(heights, metres, i, j))
                    if (Math.max(p.x0, p.x1) + WIDEST > west && Math.min(p.x0, p.x1) - WIDEST < west + TILE
                            && Math.max(p.z0, p.z1) + WIDEST > north && Math.min(p.z0, p.z1) - WIDEST < north + TILE) here.add(p);
        // Youngest first, so most columns are done after a few. Two of one age keep the lattice's order.
        here.sort(java.util.Comparator.comparingDouble(Piece::age));
        made = here.toArray(NONE);
        tiles.put(key, made);
        return made;
    }

    /** The flow from one cell's source, with its fork, or nothing where the ground is too level. */
    private Piece[] flow(Heights heights, Heights metres, int i, int j) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) i << 32 | j & 0xFFFFFFFFL);
        Piece[] made = flows.get(key);
        if (made != null) return made;
        long hash = key ^ seed;
        double x = (i + part(hash, 1)) * CELL, z = (j + part(hash, 2)) * CELL;
        double scale = metres.at(x, z);
        if (!(scale > 0)) { flows.put(key, NONE); return NONE; }
        // Many are short and a few long, as the ground's own are.
        double length = 900 + (LONGEST - 900) * part(hash, 3) * part(hash, 4), wide = 22 + 88 * part(hash, 5) * part(hash, 12), age = part(hash, 6);
        List<double[]> path = run(heights, scale, x, z, 0, 0, length, 6.28 * part(hash, 13));
        List<Piece> pieces = new ArrayList<>();
        if ((path.size() - 1) * STEP >= SHORTEST) {
            int id = (int) hash;
            lay(pieces, path, 0.3 * wide, wide, age, id);
            // Most of the longer ones part around a rise: an arm leaves to one side and finds its own way down.
            int points = path.size(), fork = 3 + (int) ((points - 4) * (0.15 + 0.4 * part(hash, 7)));
            if (points > 14 && part(hash, 8) < 0.8) {
                double[] from = path.get(fork), before = path.get(fork - 1);
                double turn = (part(hash, 9) < 0.5 ? -1 : 1) * (0.7 + 0.5 * part(hash, 10)), ax = (from[0] - before[0]) / STEP, az = (from[1] - before[1]) / STEP;
                List<double[]> arm = run(heights, scale, from[0], from[1], ax * Math.cos(turn) - az * Math.sin(turn), ax * Math.sin(turn) + az * Math.cos(turn),
                        (points - fork) * STEP * (0.45 + 0.6 * part(hash, 11)), 6.28 * part(hash, 14));
                if (arm.size() > 4) lay(pieces, arm, 0.45 * wide, 0.8 * wide, age, id);
            }
        }
        made = pieces.toArray(NONE);
        flows.put(key, made);
        return made;
    }

    /** Lays pieces along a path: a narrow channel at first, then ever wider, and broadest just before the front. */
    private static void lay(List<Piece> pieces, List<double[]> path, double from, double to, double age, int id) {
        int last = path.size() - 1;
        for (int k = 0; k < last; k++) {
            double[] a = path.get(k), b = path.get(k + 1);
            pieces.add(new Piece(a[0], a[1], b[0], b[1], width(from, to, (double) k / last), width(from, to, (double) (k + 1) / last), age, id));
        }
    }

    private static double width(double from, double to, double along) {
        return from + (to - from) * Math.sqrt(along) * (along > 0.8 ? 1 + 0.25 * (along - 0.8) / 0.2 : 1);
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
