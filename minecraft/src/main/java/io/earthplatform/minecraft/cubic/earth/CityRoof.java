package io.earthplatform.minecraft.cubic.earth;

import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The shape of one pitched roof in streets-v4, worked out from the whole outline, so any column of it is the same whoever asks.
 *
 * <p>An outline that is nearly a rectangle gets one straight ridge along its longer side, whatever nooks its walls have. One made
 * of wings, like an L or a T, gets a ridge for each, and they meet in valleys. Any other, and one round a courtyard, slopes up
 * from its nearest wall. Heights are in blocks over the top of the walls.
 */
final class CityRoof {
    /** What the top block of a column is, kept in {@link CityBuilding.Slice#kit}: a whole block, a slab, or stairs that go up one way. */
    static final int FULL = 16, SLAB = 17, STAIRS = 18;
    /** The most wings one roof has. */
    private static final int WINGS = 5;

    /** A rectangle in the roof's own directions, with its ridge along the first or across. */
    private record Wing(double u0, double u1, double v0, double v1, boolean along, boolean hip, double cap) {
        double half() { return along ? (v1 - v0) / 2 : (u1 - u0) / 2; }
    }

    private final List<double[]> outline;
    private final double pitch, cos, sin;
    private final Wing[] wings;
    // Without wings: the outline and courtyards with their small nooks left out, which walls are gables, and which corners point inwards.
    private final double[][] rings;
    private final boolean[][] gables, inner;
    private final double cap;
    /** How many blocks the highest one is over the lowest. */
    final int rise;
    /** Whether it had to be cut off below its ridge. */
    final boolean flat;
    /** Blocks from the eaves in to the ridge at its widest, whether it is cut off or not. */
    final double half;
    /** Whether a wall goes up into it somewhere, and does not end at the eaves all round. */
    final boolean gabled;
    /** The block of its chimney. */
    private final int stackX, stackZ;

    /** Where a column is in the roof: how high the slope is there, and the way up. Each caller has its own. */
    private static final class Spot { double height, upX, upZ; }

    private CityRoof(List<double[]> outline, double pitch, double cos, double sin, Wing[] wings, double[][] rings, boolean[][] gables, boolean[][] inner, double cap, int rise, boolean flat, double half) {
        this.half = half;
        boolean gabled = false;
        if (wings != null) for (Wing w : wings) gabled |= !w.hip;
        else for (boolean[] ring : gables) for (boolean gable : ring) gabled |= gable;
        this.gabled = gabled;
        this.outline = outline; this.pitch = pitch; this.cos = cos; this.sin = sin; this.wings = wings;
        this.rings = rings; this.gables = gables; this.inner = inner; this.cap = cap; this.rise = rise; this.flat = flat;
        if (wings == null) { stackX = stackZ = Integer.MIN_VALUE; return; }
        // Near one end and a block off the ridge.
        Wing w = wings[0];
        double u = w.along ? w.u1 - Math.min(2, (w.u1 - w.u0) / 4) : (w.u0 + w.u1) / 2 + 1, v = w.along ? (w.v0 + w.v1) / 2 + 1 : w.v1 - Math.min(2, (w.v1 - w.v0) / 4);
        stackX = (int) Math.floor(cos*u - sin*v);
        stackZ = (int) Math.floor(sin*u + cos*v);
    }

    /**
     * @param most the most blocks it may rise; one that would rise further ends in a flat top
     * @param hip  whether it slopes on all sides rather than ending in gables
     */
    static CityRoof of(List<double[]> outline, double pitch, int most, boolean hip) {
        double[] outer = simple(outline.getFirst(), 1);
        double angle = angle(outer), cos = Math.cos(angle), sin = Math.sin(angle);
        double[] frame = bounds(outline.getFirst(), cos, sin);
        // Up to a few degrees off, a straight ridge is worth more than one that follows the walls to the letter.
        double long0 = Math.max(frame[1] - frame[0], frame[3] - frame[2]) / 2;
        double off = angle - Math.rint(angle / (Math.PI/2)) * Math.PI/2;
        if (Math.abs(Math.sin(off)) * long0 < .75) {
            cos = 1; sin = 0;
            frame = bounds(outline.getFirst(), 1, 0);
        }
        if (outline.size() == 1) {
            List<Wing> wings = wings(outer, frame, cos, sin, pitch, most, hip);
            if (wings != null) {
                int rise = 0;
                boolean flat = false;
                double half = 0;
                for (Wing w : wings) {
                    half = Math.max(half, w.half());
                    rise = Math.max(rise, (int) Math.floor(w.cap + 1e-9));
                    flat |= w.cap + 1 < w.half() * pitch;
                }
                return new CityRoof(outline, pitch, cos, sin, wings.toArray(Wing[]::new), null, null, null, 0, rise, flat, half);
            }
        }
        double[][] rings = new double[outline.size()][];
        boolean[][] gables = new boolean[rings.length][], inner = new boolean[rings.length][];
        for (int r = 0; r < rings.length; r++) {
            double[] ring = rings[r] = r == 0 ? outer : simple(outline.get(r), 1);
            int n = ring.length / 2;
            gables[r] = new boolean[n];
            inner[r] = new boolean[n];
            boolean clockwise = CityBuilding.clockwise(ring);
            for (int i = 0; i < n; i++) inner[r][i] = turn(ring, i) > 0 != clockwise == (r == 0);
            if (r == 0 && !hip) for (int i = 0; i < n; i++) {
                // The wall that ends at corner i. A short one between two longer ones that run back is a gable.
                int before = (i + n - 1) % n;
                double length = length(ring, i);
                if (inner[r][i] || inner[r][before] || length > 14 || gables[r][before] || gables[r][(i + 1) % n]) continue;
                gables[r][i] = square(ring, i) && square(ring, before) && length(ring, (i + 1) % n) > length && length(ring, before) > length;
            }
        }
        CityRoof open = new CityRoof(outline, pitch, cos, sin, null, rings, gables, inner, Double.MAX_VALUE, 0, false, 0);
        double most0 = 0, step = Math.max(1, Math.sqrt((frame[1] - frame[0]) * (frame[3] - frame[2])) / 48);
        double[] box = bounds(outline.getFirst(), 1, 0);
        Spot spot = new Spot();
        for (double z = box[2] + step/2; z < box[3]; z += step) for (double x = box[0] + step/2; x < box[1]; x += step)
            if (inside(outline, x, z)) { open.at(x, z, spot); most0 = Math.max(most0, spot.height); }
        double cap = cap(most0 / pitch, pitch, most);
        return new CityRoof(outline, pitch, cos, sin, null, rings, gables, inner, cap, (int) Math.floor(cap + 1e-9), cap + 1 < most0, most0 / pitch);
    }

    /** Where the slope ends in a level ridge: just under the highest point, so that no column falls short of it. */
    private static double cap(double half, double pitch, int most) {
        double ridge = Math.max(0, Math.floor((half - .5) * pitch * 2 + 1e-6) / 2);
        // Cut off flat on whole blocks.
        return ridge > most + .5 ? most : ridge;
    }

    private void at(double x, double z, Spot out) {
        out.height = 0;
        out.upX = 1;
        out.upZ = 0;
        if (wings != null) {
            double u = cos*x + sin*z, v = cos*z - sin*x;
            // Corners less than a block apart count as one, so a wall can lie a little outside its wing. Only what is in no wing goes by that.
            if (!wing(u, v, 0, out)) wing(u, v, 1, out);
            return;
        }
        skeleton(x, z, out);
    }

    /** The highest slope at a point of the wings that reach within so much of it; false if none does. */
    private boolean wing(double u, double v, double slack, Spot out) {
        boolean any = false;
        for (Wing w : wings) {
            if (u < w.u0 - slack || u > w.u1 + slack || v < w.v0 - slack || v > w.v1 + slack) continue;
            any = true;
            double du = Math.min(u - w.u0, w.u1 - u), dv = Math.min(v - w.v0, w.v1 - v);
            boolean end = w.hip && (w.along ? du < dv : dv < du), along = w.along != end;
            double height = Math.min(w.cap, Math.max(0, along ? dv : du) * pitch);
            if (height <= out.height) continue;
            out.height = height;
            double way = along ? v - w.v0 < w.v1 - v ? 1 : -1 : u - w.u0 < w.u1 - u ? 1 : -1;
            out.upX = along ? -sin*way : cos*way;
            out.upZ = along ? cos*way : sin*way;
        }
        return any;
    }

    /** Without wings a slope goes up from the nearest wall that is not a gable. */
    private void skeleton(double x, double z, Spot out) {
        double least = Double.MAX_VALUE;
        for (int r = 0; r < rings.length; r++) {
            double[] ring = rings[r];
            for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                if (gables[r][i/2]) continue;
                double dx = ring[i] - ring[j], dz = ring[i+1] - ring[j+1], length = Math.hypot(dx, dz);
                if (length == 0) continue;
                dx /= length;
                dz /= length;
                double along = (x - ring[j])*dx + (z - ring[j+1])*dz, side = (x - ring[j])*dz - (z - ring[j+1])*dx;
                double past = Math.max(-along, along - length), distance = Math.abs(side);
                // Beyond an inward corner both slopes go on and meet in a valley. Beyond any other there is nothing to slope from.
                if (past > 0) distance = inner[r][(along < 0 ? j : i) / 2] ? Math.max(distance, past) : Math.hypot(distance, past);
                if (distance >= least) continue;
                least = distance;
                out.upX = side > 0 ? dz : -dz;
                out.upZ = side > 0 ? -dx : dx;
            }
        }
        if (least < 2 && !inside(List.of(rings), x, z)) {
            // Outside a corner that was left out of the outline the wall is behind, not ahead.
            out.upX = -out.upX;
            out.upZ = -out.upZ;
            least = 0;
        }
        out.height = least == Double.MAX_VALUE ? 0 : Math.min(cap, least * pitch);
    }

    /** How wide the part of it is that lies so many blocks over the eaves, or 0 if none does. */
    double width(int over) { return over > rise ? 0 : Math.max(0, 2 * (half - Math.max(0, over) / pitch)); }

    boolean chimney(double x, double z) { return Math.floor(x) == stackX && Math.floor(z) == stackZ; }

    /** How many blocks the highest one of the roof is over the lowest, at a point, with what that block is: {@code over << 8 | shape}. */
    int top(double x, double z) {
        Spot spot = new Spot();
        at(x, z, spot);
        double height = spot.height;
        int over = Math.min(rise, (int) Math.floor(height + 1e-6));
        Direction up = Math.abs(spot.upX) >= Math.abs(spot.upZ) ? spot.upX > 0 ? Direction.EAST : Direction.WEST : spot.upZ > 0 ? Direction.SOUTH : Direction.NORTH;
        int shape = height - over < .5 + 1e-6 ? SLAB : FULL;
        if (pitch >= .75) {
            at(x + up.getStepX(), z + up.getStepZ(), spot);
            // Nobody climbs a stair that faces the open air beside a corner.
            if (Math.floor(spot.height + 1e-6) > over && inside(outline, x + up.getStepX(), z + up.getStepZ())) shape = STAIRS + up.get2DDataValue();
        }
        return over << 8 | shape;
    }

    static BlockState state(CityRoofKit.Tile tile, int shape) {
        return shape == SLAB ? tile.slab().defaultBlockState() : shape < STAIRS ? tile.full().defaultBlockState()
                : tile.stairs().defaultBlockState().setValue(StairBlock.FACING, Direction.from2DDataValue(shape - STAIRS));
    }

    /** Splits an outline into the rectangles it is made of, or null if it isn't. */
    @Nullable private static List<Wing> wings(double[] ring, double[] frame, double cos, double sin, double pitch, int most, boolean hip) {
        double[] own = new double[ring.length];
        for (int i = 0; i < ring.length; i += 2) {
            own[i] = cos*ring[i] + sin*ring[i+1];
            own[i+1] = cos*ring[i+1] - sin*ring[i];
        }
        double area = CityHome.area(own), box = (frame[1] - frame[0]) * (frame[3] - frame[2]);
        Wing whole = wing(frame[0], frame[1], frame[2], frame[3], pitch, most, hip);
        if (area > .8 * box && ridged(own, whole)) return List.of(whole);
        double[] us = lines(own, 0), vs = lines(own, 1);
        int nu = us.length - 1, nv = vs.length - 1;
        if (nu < 1 || nv < 1 || nu > 14 || nv > 14) return null;
        boolean[][] in = new boolean[nu][nv], done = new boolean[nu][nv];
        double cells = 0, wrong = 0;
        for (int i = 0; i < nu; i++) for (int j = 0; j < nv; j++) {
            double size = (us[i+1] - us[i]) * (vs[j+1] - vs[j]), covered = covered(own, us[i], us[i+1], vs[j], vs[j+1]);
            if (in[i][j] = covered > size / 2) cells += size;
            // Slanting or round walls, which rectangles would miss: what a cell has too much must not make up for what another lacks.
            double off = in[i][j] ? size - covered : covered;
            wrong += off;
            if (off > Math.max(6, .04 * area)) return null;
        }
        if (wrong > .1 * area) return null;
        List<Wing> found = new ArrayList<>();
        double left = cells;
        while (left > .06 * cells && found.size() < WINGS) {
            double best = 0;
            int[] at = null;
            for (int i = 0; i < nu; i++) for (int j = 0; j < nv; j++) {
                int end = nv;
                for (int k = i; k < nu; k++) {
                    for (int l = j; l < end; l++) if (!in[k][l]) end = l;
                    if (end == j) break;
                    // Every depth from here on is only narrower, so the widest that fits is the one to weigh.
                    double fresh = 0;
                    for (int a = i; a <= k; a++) for (int b = j; b < end; b++) if (!done[a][b]) fresh += (us[a+1] - us[a]) * (vs[b+1] - vs[b]);
                    double score = fresh > 0 ? fresh + .2 * (us[k+1] - us[i]) * (vs[end] - vs[j]) : 0;
                    if (score > best) {
                        best = score;
                        at = new int[] {i, k + 1, j, end};
                    }
                }
            }
            if (at == null) break;
            for (int a = at[0]; a < at[1]; a++) for (int b = at[2]; b < at[3]; b++) if (!done[a][b]) {
                done[a][b] = true;
                left -= (us[a+1] - us[a]) * (vs[b+1] - vs[b]);
            }
            Wing next = wing(us[at[0]], us[at[1]], vs[at[2]], vs[at[3]], pitch, most, hip);
            // A lean-to is not worth a ridge: it stays level with the top of the walls.
            if (!found.isEmpty() && next.half() < 1.6) continue;
            // Two ridges side by side on one body would leave a gutter between them.
            boolean joined = false;
            for (int k = 0; k < found.size() && !joined; k++) {
                Wing w = found.get(k);
                if (w.along != next.along) continue;
                double shared = w.along ? Math.min(w.v1, next.v1) - Math.max(w.v0, next.v0) : Math.min(w.u1, next.u1) - Math.max(w.u0, next.u0);
                if (shared < Math.min(w.half(), next.half())) continue;
                double u0 = Math.min(w.u0, next.u0), u1 = Math.max(w.u1, next.u1), v0 = Math.min(w.v0, next.v0), v1 = Math.max(w.v1, next.v1);
                Wing both = wing(u0, u1, v0, v1, pitch, most, hip);
                // Only if the outline fills it but for small nooks.
                if (both.along != w.along || covered(own, u0, u1, v0, v1) < .9 * (u1 - u0) * (v1 - v0)) continue;
                found.set(k, both);
                joined = true;
            }
            if (!joined) found.add(next);
        }
        return found.isEmpty() || left > .15 * cells ? null : found;
    }

    /** Whether the ridge of a box lies in the outline from end to end, but for a nook of a block or two. */
    private static boolean ridged(double[] own, Wing w) {
        List<double[]> shape = List.of(own);
        double from = w.along ? w.u0 : w.v0, to = w.along ? w.u1 : w.v1, middle = w.along ? (w.v0 + w.v1) / 2 : (w.u0 + w.u1) / 2;
        for (double at = from + 2; at < to - 2; at++) if (!inside(shape, w.along ? at : middle, w.along ? middle : at)) return false;
        return true;
    }

    /** How much of a rectangle lies in an outline. */
    private static double covered(double[] ring, double u0, double u1, double v0, double v1) {
        double[] cut = ring;
        for (int side = 0; side < 4; side++) {
            int axis = side >> 1;
            double line = side == 0 ? u0 : side == 1 ? u1 : side == 2 ? v0 : v1, way = (side & 1) == 0 ? 1 : -1;
            double[] next = new double[cut.length * 2];
            int n = 0;
            for (int i = 0, j = cut.length - 2; i < cut.length; j = i, i += 2) {
                double a = (cut[j + axis] - line) * way, b = (cut[i + axis] - line) * way;
                if (a < 0 != b < 0) {
                    double t = a / (a - b);
                    next[n++] = cut[j] + t * (cut[i] - cut[j]);
                    next[n++] = cut[j+1] + t * (cut[i+1] - cut[j+1]);
                }
                if (b >= 0) { next[n++] = cut[i]; next[n++] = cut[i+1]; }
            }
            if (n < 6) return 0;
            cut = Arrays.copyOf(next, n);
        }
        return CityHome.area(cut);
    }

    private static Wing wing(double u0, double u1, double v0, double v1, double pitch, int most, boolean hip) {
        boolean along = u1 - u0 >= v1 - v0;
        double half = Math.min(u1 - u0, v1 - v0) / 2;
        return new Wing(u0, u1, v0, v1, along, hip, cap(half, pitch, most));
    }

    /** The places of the corners along one axis, those within a block of one another taken as one. */
    private static double[] lines(double[] own, int axis) {
        double[] all = new double[own.length / 2];
        for (int i = 0; i < all.length; i++) all[i] = own[i*2 + axis];
        Arrays.sort(all);
        double[] out = new double[all.length];
        int n = 0;
        for (int i = 0; i < all.length; ) {
            int j = i;
            double sum = 0;
            while (j < all.length && all[j] - all[i] < 1) sum += all[j++];
            out[n++] = sum / (j - i);
            i = j;
        }
        return Arrays.copyOf(out, n);
    }

    /** The direction most of the walls run in or across, a longer wall counting for more. */
    private static double angle(double[] ring) {
        double c = 0, s = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double dx = ring[i] - ring[j], dz = ring[i+1] - ring[j+1], a = 4 * Math.atan2(dz, dx), weight = dx*dx + dz*dz;
            c += Math.cos(a) * weight;
            s += Math.sin(a) * weight;
        }
        return Math.atan2(s, c) / 4;
    }

    private static double[] bounds(double[] ring, double cos, double sin) {
        double[] out = {Double.MAX_VALUE, -Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < ring.length; i += 2) {
            double u = cos*ring[i] + sin*ring[i+1], v = cos*ring[i+1] - sin*ring[i];
            out[0] = Math.min(out[0], u); out[1] = Math.max(out[1], u);
            out[2] = Math.min(out[2], v); out[3] = Math.max(out[3], v);
        }
        return out;
    }

    /** An outline without the corners that stand out less than so many blocks from the line between their neighbours. */
    static double[] simple(double[] ring, double least) {
        List<double[]> points = new ArrayList<>(ring.length / 2);
        for (int i = 0; i < ring.length; i += 2) points.add(new double[] {ring[i], ring[i+1]});
        while (points.size() > 4) {
            int n = points.size(), flattest = -1;
            double by = least;
            for (int i = 0; i < n; i++) {
                double[] a = points.get((i + n - 1) % n), p = points.get(i), b = points.get((i + 1) % n);
                double dx = b[0] - a[0], dz = b[1] - a[1], length = Math.hypot(dx, dz);
                double out = length < 1e-9 ? 0 : Math.abs((p[0] - a[0])*dz - (p[1] - a[1])*dx) / length;
                if (out < by) {
                    by = out;
                    flattest = i;
                }
            }
            if (flattest < 0) break;
            points.remove(flattest);
        }
        double[] out = new double[points.size() * 2];
        for (int i = 0; i < out.length; i++) out[i] = points.get(i / 2)[i & 1];
        return out;
    }

    /** More than 0 where the outline turns right on the map after corner i. */
    private static double turn(double[] ring, int i) {
        int n = ring.length / 2, a = (i + n - 1) % n * 2, b = i * 2, c = (i + 1) % n * 2;
        return (ring[b] - ring[a]) * (ring[c+1] - ring[b+1]) - (ring[b+1] - ring[a+1]) * (ring[c] - ring[b]);
    }

    private static boolean square(double[] ring, int i) {
        return Math.abs(turn(ring, i)) > .85 * length(ring, i) * length(ring, (i + 1) % (ring.length / 2));
    }

    /** The length of the wall that ends at corner i. */
    private static double length(double[] ring, int i) {
        int n = ring.length / 2, a = (i + n - 1) % n * 2;
        return Math.hypot(ring[i*2] - ring[a], ring[i*2+1] - ring[a+1]);
    }

    private static boolean inside(List<double[]> rings, double x, double z) {
        boolean in = false;
        for (double[] r : rings) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[j+1] > z != r[i+1] > z && x < r[j] + (z - r[j+1]) * (r[i] - r[j]) / (r[i+1] - r[j+1])) in = !in;
        return in;
    }
}
