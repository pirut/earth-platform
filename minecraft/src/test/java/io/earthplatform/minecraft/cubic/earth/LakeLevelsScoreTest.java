package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.earth.LakeLevels.Answer;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Water;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * How well {@link LakeLevels} tells lakes from rivers over several hundred drawn maps, the same
 * ones every run. A rule that mends one drawing and breaks another shows here.
 */
class LakeLevelsScoreTest {
    private static final int MAPS = 40, STEP = 4;

    /** One lake or river: how far outside it a point is (negative within), and its true surface there. */
    interface Shape { double outside(double u, double v); double surface(double u, double v); }

    private record Oval(double u, double v, double a, double b, double level) implements Shape {
        @Override public double outside(double x, double z) { return (Math.hypot((x - u) / a, (z - v) / b) - 1) * Math.min(a, b); }
        @Override public double surface(double x, double z) { return level; }
    }

    /** A river along a line of points, falling evenly from one end to the other. */
    record River(double[] line, double width, double from, double to) implements Shape {
        private double[] nearest(double x, double z) {
            double best = Double.MAX_VALUE, at = 0, length = 0;
            for (int k = 0; k + 3 < line.length; k += 2) {
                double dx = line[k + 2] - line[k], dz = line[k + 3] - line[k + 1], step = Math.hypot(dx, dz);
                double t = Math.clamp(((x - line[k]) * dx + (z - line[k + 1]) * dz) / (step * step), 0, 1);
                double off = Math.hypot(x - line[k] - t * dx, z - line[k + 1] - t * dz);
                if (off < best) { best = off; at = length + t * step; }
                length += step;
            }
            return new double[] {best, at / length};
        }
        @Override public double outside(double x, double z) { return nearest(x, z)[0] - width / 2; }
        @Override public double surface(double x, double z) { return from + (to - from) * nearest(x, z)[1]; }
    }

    /** What the survey reads over a point, from the true surface or bank there. */
    interface Survey { double reads(double u, double v, double truth, int x, int z); }

    /** A map: its waters, lakes first; the land within them; and the survey over it all, whose truth may be unknown. */
    static final class Drawing {
        final List<Shape> lakes = new ArrayList<>(), rivers = new ArrayList<>(), islands = new ArrayList<>(), unknown = new ArrayList<>();
        Survey survey = (u, v, truth, x, z) -> truth;
        boolean tilted;
        double noise, cos, sin, moveX, moveZ;
        int seed;

        /**
         * The surface a column ought to have. On tilted ground nobody can tell a lake's true height;
         * it should lie as low as its lowest shore, that it may not stand over it, and a river follows its ground.
         */
        double truth(Shape shape, double u, double v, int x, int z) {
            double drawn = shape.surface(u, v);
            if (!tilted) return drawn;
            if (!lakes.contains(shape)) return survey.reads(u, v, drawn, x, z);
            return lows.computeIfAbsent(shape, own -> {
                double low = Double.MAX_VALUE;
                for (Shape lake : lakes) {
                    Oval o = (Oval) lake;
                    // A bay is one lake with the lake it opens to.
                    if (o != own && (o.level != ((Oval) own).level || o.outside(((Oval) own).u, ((Oval) own).v) > ((Oval) own).a)) continue;
                    for (double t = 0; t < 2 * Math.PI; t += 0.05) low = Math.min(low, survey.reads(o.u + o.a * Math.cos(t), o.v + o.b * Math.sin(t), o.level, 0, 0));
                }
                return low;
            });
        }
        private final java.util.Map<Shape, Double> lows = new java.util.HashMap<>();

        double u(int x, int z) { return (x - moveX) * cos + (z - moveZ) * sin; }
        double v(int x, int z) { return (z - moveZ) * cos - (x - moveX) * sin; }

        Shape at(double u, double v) {
            for (Shape island : islands) if (island.outside(u, v) < 0) return null;
            for (List<Shape> some : List.of(lakes, unknown, rivers)) for (Shape shape : some) if (shape.outside(u, v) < 0) return shape;
            return null;
        }

        double ground(int x, int z) {
            double u = u(x, z), v = v(x, z), nearest = Double.MAX_VALUE, truth = 0;
            Shape own = at(u, v);
            if (own != null) truth = own.surface(u, v);
            else {
                for (List<Shape> some : List.of(lakes, unknown, rivers)) for (Shape shape : some) {
                    double off = Math.abs(shape.outside(u, v));
                    if (off < nearest) { nearest = off; truth = shape.surface(u, v) + 1 + 0.05 * off; }
                }
            }
            return survey.reads(u, v, truth, x, z) + (random(x, z, seed) * 2 - 1) * noise;
        }
    }

    private static double random(int x, int z, int seed) {
        long h = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL) ^ seed * 0x165667B19E3779F9L;
        h = (h ^ h >>> 31) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 29) * 0x94D049BB133111EBL;
        return (h >>> 40) / (double) (1 << 24);
    }

    private static double in(Random r, double low, double high) { return low + r.nextDouble() * (high - low); }

    private interface Family { void draw(Drawing d, Random r); }

    /** A river from a point outward, bending a little, that falls (or climbs) by so many metres a kilometre. */
    private static River leaving(Random r, double u, double v, double angle, double length, double width, double level, double perKilometre) {
        double[] line = new double[10];
        line[0] = u;
        line[1] = v;
        double walked = 0;
        for (int k = 1; k < 5; k++) {
            double step = length / 4;
            line[2 * k] = line[2 * k - 2] + step * Math.cos(angle);
            line[2 * k + 1] = line[2 * k - 1] + step * Math.sin(angle);
            angle += in(r, -0.35, 0.35);
            walked += step;
        }
        return new River(line, width, level, level - perKilometre * walked / 1000);
    }

    private static void lakeWithRivers(Drawing d, Random r, boolean inlet, boolean outlet) {
        double a = in(r, 80, 260), b = a * in(r, 0.4, 1), width = in(r, 16, Math.min(40, b * 0.6)), fall = in(r, 4, 15);
        d.lakes.add(new Oval(0, 0, a, b, 100));
        // A river starts at the lake's edge, so its fall is counted from there.
        if (outlet) d.rivers.add(leaving(r, a - 4, 0, in(r, -0.4, 0.4), in(r, 300, 1200), width, 100, fall));
        if (inlet) d.rivers.add(leaving(r, 4 - a, 0, Math.PI + in(r, -0.4, 0.4), in(r, 300, 1200), width, 100, -fall));
        d.noise = in(r, 0, 2);
    }

    private static void chain(Drawing d, Random r, int lakes) {
        double u = 0, level = 100, before = 0;
        for (int k = 0; k < lakes; k++) {
            double a = in(r, 80, 220), b = a * in(r, 0.6, 1);
            if (k > 0) {
                double gap = in(r, 20, 200), width = Math.min(in(r, 8, 120), 1.4 * Math.min(b, before)), next = level - in(r, 0, 15);
                double from = u + 4, to = u + gap;
                // The neck reaches into both lakes, which lie over it.
                d.rivers.add(new River(new double[] {from - 40, 0, from, 0}, width, level, level));
                d.rivers.add(new River(new double[] {from, 0, to, 0}, width, level, next));
                d.rivers.add(new River(new double[] {to, 0, to + 40, 0}, width, next, next));
                u = to - 4;
                level = next;
            }
            d.lakes.add(new Oval(u + a, 0, a, b, level));
            u += 2 * a;
            before = b;
        }
        d.noise = in(r, 0, 2);
    }

    private static void tilt(Drawing d, Random r) {
        // Inkerman's ground climbs 15 metres from one shore to the other.
        double slope = in(r, 8, 18) / (2 * ((Oval) d.lakes.getFirst()).a), angle = in(r, 0, 2 * Math.PI);
        d.survey = (u, v, truth, x, z) -> truth + slope * (u * Math.cos(angle) + v * Math.sin(angle));
        d.tilted = true;
        d.noise = in(r, 0, 1);
    }

    private static void beside(Drawing d, Random r, double gap) {
        double bad = in(r, 200, 350), good = in(r, 80, 150), width = in(r, 16, 48);
        int kind = r.nextInt(3);
        double depth = in(r, 20, 40);
        d.unknown.add(new Oval(0, 0, bad, bad, 100));
        d.lakes.add(new Oval(bad + gap + good, 0, good, good, 100));
        if (gap > 0) d.rivers.add(new River(new double[] {bad - 4, 0, bad + gap + 4, 0}, width, 100, 100));
        d.noise = in(r, 0, 1.5);
        d.survey = (u, v, truth, x, z) -> Math.hypot(u, v) >= bad || d.lakes.getFirst().outside(u, v) < 0 ? truth
                : kind == 0 ? truth - depth + 4 * random(x, z, 7) : kind == 1 ? truth + (random(x >> 5, z >> 5, 8) - 0.5) * 120 : Double.NaN;
    }

    private static final Object[][] FAMILIES = {
            {"lake, outlet", (Family) (d, r) -> lakeWithRivers(d, r, false, true)},
            {"lake, inlet", (Family) (d, r) -> lakeWithRivers(d, r, true, false)},
            {"lake, both", (Family) (d, r) -> lakeWithRivers(d, r, true, true)},
            {"island and outlet", (Family) (d, r) -> {
                lakeWithRivers(d, r, false, true);
                Oval lake = (Oval) d.lakes.getFirst();
                double radius = r.nextInt(4) == 0 ? 5 : in(r, 5, Math.min(124, 0.7 * lake.b)), room = lake.b - radius - 12;
                double angle = in(r, 0, 2 * Math.PI), off = room * r.nextDouble();
                d.islands.add(new Oval(off * Math.cos(angle), off * Math.sin(angle), radius, radius, 104));
            }},
            {"two lakes", (Family) (d, r) -> chain(d, r, 2)},
            {"three lakes", (Family) (d, r) -> chain(d, r, 3)},
            {"Y river", (Family) (d, r) -> {
                double width = in(r, 16, 80), arm = in(r, 6, 12) * width, tail = in(r, 6, 12) * width, slope = in(r, 5, 20) / (arm + tail), spread = in(r, 0.35, 0.9);
                double fork = 100 + slope * tail;
                d.rivers.add(new River(new double[] {0, 0, tail, 0}, width, fork, 100));
                for (int side = -1; side <= 1; side += 2)
                    d.rivers.add(new River(new double[] {0, 0, -arm * Math.cos(spread), side * arm * Math.sin(spread)}, width * in(r, 0.7, 1), fork, fork + slope * arm));
                d.noise = in(r, 0, 1.5);
            }},
            {"braided river", (Family) (d, r) -> {
                double width = in(r, 16, 40), eye = in(r, 6, 14) * width, out = in(r, 0.8, 2.2) * width, u = 0, slope = in(r, 0.008, 0.03), level = 100;
                for (int k = 0; k < 3; k++) {
                    double end = u + eye, next = level - slope * eye;
                    for (int side = -1; side <= 1; side += 2)
                        d.rivers.add(new River(new double[] {u, 0, u + eye / 3, side * out, u + 2 * eye / 3, side * out, end, 0}, width, level, next));
                    u = end;
                    level = next;
                }
                d.noise = in(r, 0, 1.5);
            }},
            {"bending river", (Family) (d, r) -> {
                double width = in(r, 16, 120), wave = in(r, 5, 9) * width, high = in(r, 0.5, 2) * width;
                double[] line = new double[50];
                for (int k = 0; k < 25; k++) {
                    line[2 * k] = k * wave / 12;
                    line[2 * k + 1] = high * Math.sin(k * Math.PI / 6);
                }
                d.rivers.add(new River(line, width, 100, 100 - in(r, 6, 30)));
                d.noise = in(r, 0, 1.5);
            }},
            {"short wide outlet", (Family) (d, r) -> {
                double radius = in(r, 80, 260), width = in(r, 24, 56), length = in(r, 2, 5) * width;
                d.lakes.add(new Oval(0, 0, radius, radius, 100));
                d.rivers.add(new River(new double[] {radius - 4, 0, radius + length, 0}, width, 100, 100 - in(r, 0.06, 0.12) * length));
                d.noise = in(r, 0, 1.5);
            }},
            {"tilted, bay", (Family) (d, r) -> {
                double a = in(r, 70, 200), b = a * in(r, 0.6, 1), angle = in(r, 0, 2 * Math.PI), bay = b * in(r, 0.35, 0.8);
                d.lakes.add(new Oval(0, 0, a, b, 100));
                d.lakes.add(new Oval(a * Math.cos(angle), b * Math.sin(angle), bay, bay, 100));
                tilt(d, r);
            }},
            {"tilted, island", (Family) (d, r) -> {
                double a = in(r, 70, 200), b = a * in(r, 0.6, 1), radius = in(r, 5, 0.6 * b), angle = in(r, 0, 2 * Math.PI), off = (b - radius - 12) * r.nextDouble();
                d.lakes.add(new Oval(0, 0, a, b, 100));
                d.islands.add(new Oval(off * Math.cos(angle), off * Math.sin(angle), radius, radius, 104));
                tilt(d, r);
            }},
            {"beside a bad lake", (Family) (d, r) -> beside(d, r, in(r, 60, 250))},
            {"flat, bad readings", (Family) (d, r) -> {
                double a = in(r, 80, 260), b = a * in(r, 0.5, 1), share = in(r, 0.13, 0.4), off = in(r, 8, 40) * (r.nextInt(3) == 0 ? 1 : -1);
                boolean patch = r.nextBoolean();
                d.lakes.add(new Oval(0, 0, a, b, 100));
                d.survey = (u, v, truth, x, z) -> {
                    double inward = Math.hypot(u / a, v / b);
                    return inward < 1 && (patch ? inward < Math.sqrt(share) : random(x, z, 9) < share) ? truth + off : truth;
                };
            }},
            {"tilted, rivers", (Family) (d, r) -> {
                int which = r.nextInt(3);
                lakeWithRivers(d, r, which != 0, which != 1);
                // The survey is wrong over the lake; along the rivers it stays off by as much as where they meet it.
                double half = in(r, 4, 9), a = ((Oval) d.lakes.getFirst()).a, angle = in(r, 0, 2 * Math.PI);
                d.survey = (u, v, truth, x, z) -> truth + half * Math.clamp((u * Math.cos(angle) + v * Math.sin(angle)) / a, -1, 1);
                d.tilted = true;
                d.noise = in(r, 0, 1);
            }},
            {"tilted, two lakes", (Family) (d, r) -> { chain(d, r, 2); tilt(d, r); }},
            {"river, two mouths", (Family) (d, r) -> {
                double width = in(r, 16, 80), arm = in(r, 6, 12) * width, tail = in(r, 6, 12) * width, slope = in(r, 5, 20) / (arm + tail), spread = in(r, 0.35, 0.9);
                d.rivers.add(new River(new double[] {0, 0, tail, 0}, width, 100, 100 + slope * tail));
                for (int side = -1; side <= 1; side += 2)
                    d.rivers.add(new River(new double[] {0, 0, -arm * Math.cos(spread), side * arm * Math.sin(spread)}, width * in(r, 0.7, 1), 100, 100 - slope * arm));
                d.noise = in(r, 0, 1.5);
            }},
            {"touching a bad lake", (Family) (d, r) -> beside(d, r, -in(r, 4, 20))}};

    /** For each family the most lakes lost, rivers given a level, and columns over four and over seven metres off: a little over what the rule does now. */
    private static final int[][] LIMITS = {
            {0, 3, 50, 0}, {0, 1, 50, 0}, {0, 1, 50, 0}, {0, 1, 50, 0}, {1, 7, 1100, 120}, {3, 13, 1500, 270}, {0, 5, 50, 0}, {0, 11, 100, 0}, {0, 1, 50, 0}, {0, 1, 50, 0},
            {7, 0, 1500, 0}, {1, 0, 50, 0}, {0, 0, 50, 0}, {0, 0, 50, 0}, {1, 5, 3500, 2500}, {14, 26, 6500, 3600}, {0, 2, 50, 0}, {0, 0, 50, 0}};

    /** What came of one map. */
    private record Score(int lakes, int lost, int rivers, int given, int columns, int over4, int over7, double jump) {}

    private static Drawing drawing(int family, int map) {
        Random r = new Random(Long.getLong("earth.lakes.seed", 432) * 1000 + 1000L * family + map);
        Drawing d = new Drawing();
        double angle = in(r, 0, 2 * Math.PI);
        d.cos = Math.cos(angle);
        d.sin = Math.sin(angle);
        d.moveX = r.nextInt(4096);
        d.moveZ = r.nextInt(4096);
        d.seed = r.nextInt();
        ((Family) FAMILIES[family][1]).draw(d, r);
        return d;
    }

    private static Score score(int family, int map) {
        Drawing d = drawing(family, map);
        // The window that holds it all.
        double reach = 0;
        for (List<Shape> some : List.of(d.lakes, d.unknown, d.rivers)) for (Shape shape : some) {
            if (shape instanceof Oval o) reach = Math.max(reach, Math.hypot(o.u, o.v) + o.a);
            else if (shape instanceof River river) for (int k = 0; k < river.line.length; k += 2) reach = Math.max(reach, Math.hypot(river.line[k], river.line[k + 1]) + river.width);
        }
        int size = (int) (2 * reach / STEP) + 2, x0 = (int) (d.moveX - reach), z0 = (int) (d.moveZ - reach);
        LakeLevels levels = new LakeLevels((x, z) -> d.at(d.u(x, z), d.v(x, z)) == null ? Water.NONE : Water.LAKE, d::ground);
        // Some are asked for backwards too, of a finder that knows nothing yet.
        LakeLevels other = map % 8 == 0 ? new LakeLevels((x, z) -> d.at(d.u(x, z), d.v(x, z)) == null ? Water.NONE : Water.LAKE, d::ground) : null;
        if (other != null) for (int j = size - 1; j >= 0; j -= 5) for (int i = size - 1; i >= 0; i -= 5)
            assertEquals(other.at(x0 + i * STEP, z0 + j * STEP), levels.at(x0 + i * STEP, z0 + j * STEP));
        double[] above = new double[size];
        Arrays.fill(above, Double.NaN);
        int[] wet = new int[d.lakes.size()], level = new int[wet.length];
        double[] heights = new double[wet.length];
        for (int k = 0; k < wet.length; k++) heights[k] = d.truth(d.lakes.get(k), 0, 0, 0, 0);
        int columns = 0, over4 = 0, over7 = 0, own = 0, given = 0;
        double jump = 0;
        for (int j = 0; j < size; j++) {
            double left = Double.NaN;
            for (int i = 0; i < size; i++) {
                int x = x0 + i * STEP, z = z0 + j * STEP;
                double u = d.u(x, z), v = d.v(x, z);
                Shape shape = d.at(u, v);
                double here = Double.NaN;
                if (shape != null && !d.unknown.contains(shape)) {
                    Answer answer = levels.at(x, z);
                    double truth = d.truth(shape, u, v, x, z);
                    // Without a level the world keeps today's rule, which follows the ground; on tilted ground neither is the truth.
                    here = answer.level() ? answer.surface() : d.tilted ? Double.NaN : truth;
                    columns++;
                    int lake = d.lakes.indexOf(shape);
                    if (lake >= 0) {
                        wet[lake]++;
                        if (answer.level() && Math.abs(answer.surface() - truth) <= 4) level[lake]++;
                    } else if (Arrays.stream(heights).allMatch(o -> Math.abs(o - truth) > 4)) {
                        own++;
                        if (answer.level()) given++;
                    }
                    if (answer.level()) {
                        if (Math.abs(answer.surface() - truth) > 4) over4++;
                        if (Math.abs(answer.surface() - truth) > 7) over7++;
                    }
                    if (!Double.isNaN(left - here)) jump = Math.max(jump, Math.abs(here - left));
                    if (!Double.isNaN(above[i] - here)) jump = Math.max(jump, Math.abs(here - above[i]));
                }
                left = above[i] = here;
            }
        }
        // A lake keeps its level if four fifths of it lie within four metres of the truth; a river, away from the lakes' heights, has none if nine tenths have none.
        int lost = 0;
        for (int k = 0; k < wet.length; k++) if (level[k] < 0.8 * wet[k]) lost++;
        return new Score(wet.length, lost, own > 40 ? 1 : 0, own > 40 && given > 0.1 * own ? 1 : 0, columns, over4, over7, jump);
    }

    @Test
    void lakesKeepOneLevelAndRiversGetNone() {
        int lakes = 0, lost = 0, rivers = 0, given = 0, steep = 0;
        long columns = 0, over4 = 0, over7 = 0;
        StringBuilder over = new StringBuilder();
        long[] first = new long[8];
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "SCORE %-20s %11s %12s %8s %8s %12s %9s%n", "", "lakes lost", "rivers given", "over 4 m", "over 7 m", "jumps over 4", "largest"));
        for (int f = 0; f < FAMILIES.length; f++) {
            int family = f;
            Score[] all = IntStream.range(0, MAPS).parallel().mapToObj(map -> score(family, map)).toArray(Score[]::new);
            int[] sum = new int[8];
            double jump = 0;
            StringBuilder worst = new StringBuilder();
            for (int map = 0; map < MAPS; map++) {
                Score s = all[map];
                int[] each = {s.lakes, s.lost, s.rivers, s.given, s.columns, s.over4, s.over7, s.jump > 4 ? 1 : 0};
                for (int k = 0; k < each.length; k++) sum[k] += each[k];
                jump = Math.max(jump, s.jump);
                if (s.lost + s.given > 0 || s.over4 > 200) worst.append(' ').append(map).append(s.lost > 0 ? "L" : "").append(s.given > 0 ? "R" : "").append(s.over7 > 0 ? "7" : "").append(':').append(s.over4);
            }
            text.append(String.format(Locale.ROOT, "SCORE %-20s %4d of %3d %5d of %3d %8d %8d %6d of %2d %9.1f%s%n", FAMILIES[f][0], sum[1], sum[0], sum[3], sum[2], sum[5], sum[6], sum[7], MAPS, jump,
                    Boolean.getBoolean("earth.lakes.worst") ? worst : ""));
            int[] most = LIMITS[f], came = {sum[1], sum[3], sum[5], sum[6]};
            for (int k = 0; k < most.length; k++) if (came[k] > most[k]) over.append(FAMILIES[f][0]).append(": ").append(came[k]).append(" over ").append(most[k]).append(System.lineSeparator());
            // The first fourteen keep the limits they had together; the columns of tilted ground were not counted then.
            if (f < 14) for (int k = 0; k < sum.length; k++) if (k < 4 || k == 7 || f != 10 && f != 11) first[k] += sum[k];
            lakes += sum[0]; lost += sum[1]; rivers += sum[2]; given += sum[3]; columns += sum[4]; over4 += sum[5]; over7 += sum[6]; steep += sum[7];
        }
        text.append(String.format(Locale.ROOT, "SCORE %-20s %4d of %3d %5d of %3d %8d %8d %6d of %d, %d columns in all%n", "all", lost, lakes, given, rivers, over4, over7, steep, MAPS * FAMILIES.length, columns));
        System.out.print(text);
        if (Long.getLong("earth.lakes.seed", 432) == 432) {
            assertEquals("", over.toString(), text.toString());
            assertTrue(first[1] <= 8 && first[3] * 100 <= first[2] * 15 && first[7] * 100 <= MAPS * 14 * 15, text.toString());
            assertTrue(first[5] * 1200 <= first[4] && first[6] * 5000 <= first[4], text.toString());
        }
        // And over them all, whatever the seed. Of the rivers with a level most are necks and eddies near their own
        // height, so the columns that stand far off their water are what counts.
        assertTrue(lost * 100 <= lakes * 5 && given * 100 <= rivers * 18 && steep * 100 <= MAPS * FAMILIES.length * 12, text.toString());
        assertTrue(over4 * 100 <= columns && over7 * 500 <= columns, text.toString());
    }
}
