package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * The inside of a place of worship: one high room, seats or carpet, and what people turn to at its far end. It is told where the room is, how high it is
 * in each column and which way it looks, and keeps two bytes for each column, as all that stands there does so on one floor.
 *
 * <p>{@code u} counts blocks towards the altar, niche, ark or shrine, and {@code v} across. Every free column can be walked to from a door and has light.
 * One where that cannot be done is closed.
 */
public final class Sanctuary {
    /** What the map says is believed there. Plain is for where it does not. */
    public enum Faith { CHURCH, MOSQUE, SYNAGOGUE, TEMPLE, PLAIN }
    /** What stands in a column. */
    public enum Thing {
        NONE, SEAT, PILLAR, ALTAR, ALTAR_END, STAND, FONT, NICHE, NICHE_SIDE, ARK, ARK_SIDE, TABLE, TABLE_END, SHRINE, SHRINE_END;
        /** Whether it is so high that light does not pass over it. */
        private boolean high() { return this == PILLAR || this == NICHE || this == NICHE_SIDE || this == ARK || this == ARK_SIDE; }
    }
    /** The floor of a column: the usual one, the way down the middle, what is round the altar, and every fourth line of a carpet. */
    public enum Zone { FLOOR, WAY, CHANCEL, LINE }

    /**
     * @param top   the highest free block over the floor in each column, or 0 where there is no room
     * @param arch  openings in walls inside, which stay free
     * @param posts those of them in which pillars can stand
     * @param ax    the way people look, as a unit vector
     * @param doors the columns inside the doors
     */
    public record Shape(int x0, int z0, int wide, int deep, byte[] top, boolean[] arch, boolean[] posts, double ax, double az, int[] doors, Faith faith) { }

    /** Smaller ones, in columns, have seats and an altar and nothing more. */
    private static final int CHAPEL = 110;
    /** Seats in a row before the next way, and rows before a way across. */
    private static final int ROW = 9, ROWS = 12;
    /** How high lamps hang, and how far apart. */
    private static final int LAMP = 5, LAMPS = 6;
    /** How far a lamp on the floor would light well, in steps. */
    private static final int GLOW = 10;
    /** From one pair of pillars to the next, and how far beside the nave there are seats. */
    private static final int BAY = 6, AISLE = 9;
    private static final Thing[] THINGS = Thing.values();
    private static final Zone[] ZONES = Zone.values();

    public final int x0, z0, wide, deep;
    public final Faith faith;
    /** Whether it is no more than a chapel. */
    public final boolean small;
    /** The compass side people look to. */
    public final Side toward;
    private final byte[] top;
    /** What stands there in the lower four bits, then the floor in two, and a lamp in one. */
    private final byte[] cells;

    private final double ax, az;
    private final int[] doors, step;
    /** For planning alone. */
    private boolean[] arch, posts;
    private int[] queue;
    /** How far apart rows of seats are: every second line along the compass, and a little more across it, so that the steps in the lines leave a way. */
    private final double pitch;
    private double v0;

    public Sanctuary(Shape s) {
        x0 = s.x0; z0 = s.z0; wide = s.wide; deep = s.deep; faith = s.faith; ax = s.ax; az = s.az; arch = s.arch; posts = s.posts;
        top = s.top.clone();
        cells = new byte[top.length];
        queue = new int[top.length];
        step = new int[]{-wide, 1, wide, -1};
        toward = Math.abs(ax) > Math.abs(az) ? ax > 0 ? Side.EAST : Side.WEST : az > 0 ? Side.SOUTH : Side.NORTH;
        pitch = 1 + Math.abs(ax) + Math.abs(az);
        // Nobody gets under a lower ceiling, and nothing is free along the edge of the box.
        for (int i = 0; i < top.length; i++) if (top[i] < 2 || i % wide == 0 || i % wide == wide - 1 || i < wide || i >= top.length - wide) top[i] = 0;
        doors = Arrays.stream(s.doors).filter(i -> top[i] > 0).toArray();
        close();
        int count = 0;
        for (byte t : top) if (t > 0) count++;
        small = count < CHAPEL;
        if (count > 0) {
            furnish();
            clear();
            // Where no lamp can hang it is closed, and that can cut off what is behind it. What is then in the way can be a light itself, so they start again.
            while (light()) {
                close();
                clear();
                for (int i = 0; i < cells.length; i++) cells[i] &= ~64;
            }
        }
        arch = posts = null;
        queue = null;
    }

    // What is where -------------------------------------------------------------------------------------------------------------------------

    /** The index of a column, or -1 outside the box. */
    public int index(int x, int z) { return x < x0 || z < z0 || x >= x0 + wide || z >= z0 + deep ? -1 : (z - z0) * wide + x - x0; }
    /** The highest free block over the floor, or 0 where no room is. */
    public int top(int i) { return top[i]; }
    public Thing thing(int i) { return THINGS[cells[i] & 15]; }
    public Zone zone(int i) { return ZONES[cells[i] >> 4 & 3]; }
    /** How high over the floor a lamp hangs in a column, or 0. */
    public int lamp(int i) { return (cells[i] & 64) == 0 ? 0 : hangs(i); }
    /** Whether somebody can stand in a column. */
    public boolean free(int i) { return top[i] > 0 && (cells[i] & 15) == 0; }
    /** Blocks towards the altar, for what is drawn along the room. */
    public int along(int x, int z) { return (int) Math.floor(ax * (x + .5) + az * (z + .5)); }
    public long bytes() { return 200L + 2L * top.length; }

    private int hangs(int i) { return Math.min(top[i], LAMP); }
    private void put(int i, Thing thing) { cells[i] = (byte) (cells[i] & ~15 | thing.ordinal()); }
    private void lay(int i, Zone zone) { cells[i] = (byte) (cells[i] & ~48 | zone.ordinal() << 4); }
    private double u(int i) { return ax * (x0 + i % wide + .5) + az * (z0 + i / wide + .5); }
    private double v(int i) { return ax * (z0 + i / wide + .5) - az * (x0 + i % wide + .5) - v0; }
    private int at(double u, double v) { return index((int) Math.floor(ax * u - az * (v + v0)), (int) Math.floor(az * u + ax * (v + v0))); }

    // What stands there ---------------------------------------------------------------------------------------------------------------------

    private void furnish() {
        int[] heights = new int[128];
        int count = 0, tallest = 0;
        for (byte t : top) if (t > 0) { heights[t]++; count++; }
        for (int h = 127, n = 0; h > 0 && tallest == 0; h--) if ((n += heights[h]) * 4 >= count) tallest = h;
        int high = (int) Math.ceil(tallest * .6);
        // The middle line of the high part. Quarters, so that a side chapel does not move it.
        double[] across = new double[count];
        int n = 0;
        for (int i = 0; i < top.length; i++) if (top[i] >= high && !arch[i]) across[n++] = v(i);
        Arrays.sort(across, 0, n);
        v0 = Math.rint((across[n / 4] + across[n - 1 - n / 4])) / 2;
        // The longest stretch of it in the room. Walls inside have openings, so a few blocks between do not end it.
        double first = Double.MAX_VALUE, last = -first;
        for (int i = 0; i < top.length; i++) if (top[i] > 0) { first = Math.min(first, u(i)); last = Math.max(last, u(i)); }
        double a = first, b = first - 1, from = Double.NaN, to = 0;
        for (double u = first; u <= last + 1; u++) {
            int i = at(u, 0);
            if (i >= 0 && top[i] > 0) {
                if (Double.isNaN(from) || u - to > 3) from = u;
                to = u;
                if (to - from > b - a) { a = from; b = to; }
            }
        }
        if (b < a) return;
        int length = (int) (b - a) + 1;
        double[] sides = new double[length];
        for (int k = 0; k < length; k++) sides[k] = Math.min(side(a + k, 1), side(a + k, -1));
        Arrays.sort(sides);
        double half = sides[length / 2];
        // The same through openings, into the aisles.
        for (int k = 0; k < length; k++) sides[k] = Math.min(aisle(a + k, 1, half + AISLE), aisle(a + k, -1, half + AISLE));
        Arrays.sort(sides);
        double aisles = sides[length / 2];
        boolean narrow = small || length < 9 || half < 2.5;
        double way = half >= 7 ? 1.1 : .6;
        // What people look at, and how far from the wall behind it.
        boolean seats = faith != Faith.MOSQUE && faith != Faith.TEMPLE, back = faith == Faith.CHURCH || faith == Faith.PLAIN;
        double end = back ? b - (length < 9 ? 0 : narrow ? 1 : Math.clamp(Math.round(length * .1), 2, Math.min(9, (int) half))) : b;
        double ring = narrow ? 1.5 : Math.min(half * .4 + 1, 5);
        for (int i = 0; i < top.length; i++) if (top[i] > 0) {
            double u = u(i), v = Math.abs(v(i));
            if (faith == Faith.MOSQUE) {
                if (Math.floorMod((int) Math.floor(b + .5 - u), 4) == 3) lay(i, Zone.LINE);
            } else if (u > end - ring && v <= half + .6) lay(i, Zone.CHANCEL);
            else if (v < way && u >= a - .5) lay(i, Zone.WAY);
        }
        boolean[] kept = doorways();
        // Left and right of the way at once, and in one line with those between the seats.
        for (int i = 0; i < top.length; i++) if (!small && posts[i] && top[i] > 0 && !kept[i] && Math.abs(v(i)) > way + 1 && Math.floorMod((int) Math.floor(end - ring - u(i)), BAY) == 2) put(i, Thing.PILLAR);
        // A slanted wall has steps, and some of them stand further in.
        double wall = pitch < 2.01 ? b : b - .7;
        switch (faith) {
            case CHURCH -> line(end, 1.6, Thing.ALTAR, Thing.ALTAR_END);
            case PLAIN -> line(end, narrow ? .6 : 1.6, Thing.TABLE, Thing.TABLE_END);
            case MOSQUE -> line(wall, 1.6, Thing.NICHE, Thing.NICHE_SIDE);
            case SYNAGOGUE -> line(wall, 1.6, Thing.ARK, Thing.ARK_SIDE);
            case TEMPLE -> line(b - (length < 9 ? 0 : 1), 1.6, Thing.SHRINE, Thing.SHRINE_END);
        }
        double stands = Math.min(half - .6, 4.5);
        if (!narrow && faith != Faith.MOSQUE) for (int k = -1; k <= 1; k += 2) near(end - .2, k * stands, Thing.STAND, kept);
        if (!narrow && faith == Faith.CHURCH) near(a + 2, way + 2, Thing.FONT, kept);
        // A table to read at in the middle of the seats.
        double desk = Double.NaN;
        if (!narrow && faith == Faith.SYNAGOGUE) {
            desk = Math.floor((a + b) / 2) + .5;
            near(desk, 0, Thing.TABLE, kept);
            for (int i = 0; i < top.length; i++) if (top[i] > 0 && Math.hypot(u(i) - desk, v(i)) < 2.6) lay(i, Zone.CHANCEL);
        }
        // Wide rooms have pillars in the ways between the seats, or all over where there are none.
        double row = Math.clamp(Math.round((half - 2 - way) * .6), 4, ROW);
        boolean pillars = half >= 9;
        if (pillars) for (int i = 0; i < top.length; i++) if (top[i] > 0 && cells[i] >> 4 != Zone.CHANCEL.ordinal() && !kept[i] && (cells[i] & 15) == 0 && open(i)) {
            double v = Math.abs(v(i));
            int k = (int) Math.floor(end - ring - u(i));
            if (k < 1 || v > half + .6) continue;
            if (seats ? Math.floor(v - way) == row && k % BAY == 2 : Math.floorMod((int) Math.floor(v), 8) == 5 && k % 8 == 3) put(i, Thing.PILLAR);
        }
        if (!seats) return;
        double front = end - ring - (narrow ? 0 : 1), behind = a + (narrow ? 1.5 : Math.clamp(length * .08, 3, 8));
        double margin = half >= 7 ? 2 : half >= 3.5 ? 1 : 0;
        for (int i = 0; i < top.length; i++) {
            if (top[i] < 3 || arch[i] || kept[i] || cells[i] != 0) continue;
            double u = u(i), v = Math.abs(v(i));
            int k = (int) Math.floor((front - u) / pitch);
            if (u > front || u < behind || front - u - k * pitch >= 1 || k % (ROWS + 1) == ROWS || v < way || v > half + .1 - margin && (v < half || v > aisles - 1 || beside(i)) || Math.hypot(u - desk, v) < 3.5) continue;
            if (half < 9 || v > half || (v - way) % (row + 2) < row) put(i, Thing.SEAT);
        }
    }

    /** How far the room goes on beside the middle line before a wall, a pillar or a low part. */
    private double side(double u, int way) {
        double v = 0;
        int middle = at(u, 0), least = middle < 0 ? 0 : top[middle] * 6 / 10;
        if (least == 0) return 0;
        for (int i; (i = at(u, way * (v + 1))) >= 0 && top[i] >= least && !arch[i]; ) v++;
        return v + .5;
    }

    /** The same through openings and under lower ceilings, up to some distance. */
    private double aisle(double u, int way, double most) {
        double v = 0;
        for (int i; v < most && (i = at(u, way * (v + 1))) >= 0 && top[i] >= 4; ) v++;
        return v + .5;
    }

    /** Whether there is an opening next to a column, where people walk. */
    private boolean beside(int i) {
        for (int dz = -wide; dz <= wide; dz += wide) for (int dx = -1; dx <= 1; dx++) if (arch[i + dz + dx]) return true;
        return false;
    }

    /** Things side by side across the middle line, with others at both ends. */
    private void line(double u, double reach, Thing middle, Thing end) {
        int first = -1, last = -1, centre = -1;
        // At an angle the line has steps, and no gaps.
        double thick = pitch < 2.01 ? .5 : .7;
        for (int i = 0; i < top.length; i++) {
            if (top[i] < 3 || arch[i] || Math.abs(v(i)) > reach || u(i) - u < -thick || u(i) - u >= thick) continue;
            put(i, middle);
            if (first < 0 || v(i) < v(first)) first = i;
            if (last < 0 || v(i) > v(last)) last = i;
            if (centre < 0 || Math.abs(v(i)) < Math.abs(v(centre))) centre = i;
        }
        if (first == last) return;
        put(first, end);
        put(last, end);
        put(centre, middle);
    }

    private void near(double u, double v, Thing thing, boolean[] kept) {
        int i = at(u, v);
        if (i >= 0 && top[i] > 3 && !arch[i] && !kept[i] && (cells[i] & 15) == 0) put(i, thing);
    }

    /** Whether all columns round one are room, and none of them an opening. */
    private boolean open(int i) {
        for (int dz = -wide; dz <= wide; dz += wide) for (int dx = -1; dx <= 1; dx++) if (top[i + dz + dx] == 0 || arch[i + dz + dx]) return false;
        return true;
    }

    /** Three steps round each door, where nothing stands. */
    private boolean[] doorways() {
        boolean[] kept = new boolean[top.length];
        for (int door : doors) for (int i = 0; i < top.length; i++)
            if (Math.abs(i % wide - door % wide) + Math.abs(i / wide - door / wide) <= 3) kept[i] = true;
        return kept;
    }

    // Ways and light ------------------------------------------------------------------------------------------------------------------------

    /** Closes what no door leads to, whatever stands there. */
    private void close() {
        boolean[] seen = new boolean[top.length];
        int n = 0;
        for (int door : doors) if (top[door] > 0 && !seen[door]) { seen[door] = true; queue[n++] = door; }
        for (int k = 0; k < n; k++) for (int s : step) {
            int next = queue[k] + s;
            if (top[next] > 0 && !seen[next]) { seen[next] = true; queue[n++] = next; }
        }
        for (int i = 0; i < top.length; i++) if (!seen[i]) { top[i] = 0; cells[i] = 0; }
    }

    /** Takes away what stands between a door and a free column. */
    private void clear() {
        boolean[] reached = new boolean[top.length];
        int n = 0;
        for (int door : doors) if (top[door] > 0) { cells[door] &= ~15; n = reach(door, reached, n); }
        int[] from = new int[top.length];
        Arrays.fill(from, -1);
        int[] seen = new int[top.length];
        for (int i = 0; i < top.length; i++) {
            if (!free(i) || reached[i]) continue;
            // The shortest way to where people get, through whatever is there.
            int count = 0, met = -1;
            seen[count++] = i;
            from[i] = i;
            for (int k = 0; k < count && met < 0; k++) for (int s : step) {
                int next = seen[k] + s;
                if (top[next] == 0 || from[next] >= 0) continue;
                from[next] = seen[k];
                seen[count++] = next;
                if (reached[next]) { met = next; break; }
            }
            for (int c = met; c >= 0; c = from[c]) {
                cells[c] &= ~15;
                if (c == i) break;
            }
            for (int k = 0; k < count; k++) from[seen[k]] = -1;
            reach(i, reached, 0);
        }
    }

    private int reach(int start, boolean[] reached, int n) {
        if (reached[start]) return n;
        int head = n;
        reached[start] = true;
        queue[n++] = start;
        for (; head < n; head++) for (int s : step) {
            int next = queue[head] + s;
            if (free(next) && !reached[next]) { reached[next] = true; queue[n++] = next; }
        }
        return n;
    }

    /** Hangs lamps in lines, and then one wherever it is still dark. True if some columns had to be closed as none can hang there. */
    private boolean light() {
        boolean[] lit = new boolean[top.length];
        int[] dist = new int[top.length];
        Arrays.fill(dist, -1);
        double first = Double.MAX_VALUE, last = -first, most = 0;
        for (int i = 0; i < top.length; i++) if (top[i] > 0) {
            first = Math.min(first, u(i)); last = Math.max(last, u(i)); most = Math.max(most, Math.abs(v(i)));
            // Those stand.
            if (thing(i) == Thing.STAND) shine(i, 2, lit, dist, true);
        }
        for (int j = 0; j <= (int) (most / LAMPS) + 1; j++) for (int turn = 1; turn >= (j == 0 ? 1 : -1); turn -= 2) for (double u = last - 4; u > first; u -= LAMPS) {
            int i = at(u, j * LAMPS * turn);
            if (i >= 0 && hooks(i) && shine(i, hangs(i), lit, dist, false) >= 16) hang(i, lit, dist);
        }
        boolean closed = false;
        for (int i = 0; i < top.length; i++) {
            if (top[i] == 0 || lit[i] || thing(i).high()) continue;
            // Four steps away at most, and where most is free round it.
            int best = -1, worth = -1, count = 0;
            queue[count++] = i;
            dist[i] = 0;
            for (int k = 0; k < count; k++) {
                int c = queue[k], round = 0;
                if (hooks(c)) for (int s : step) if (top[c + s] > 2) round += dist[c] < 4 ? 2 : 1;
                if (hooks(c) && round > worth) { worth = round; best = c; }
                if (dist[c] < 4) for (int s : step) if (top[c + s] > 0 && dist[c + s] < 0 && !thing(c + s).high()) { dist[c + s] = dist[c] + 1; queue[count++] = c + s; }
            }
            for (int k = 0; k < count; k++) dist[queue[k]] = -1;
            if (best >= 0) hang(best, lit, dist);
            else { top[i] = 0; cells[i] = 0; closed = true; }
        }
        return closed;
    }

    private boolean hooks(int i) { return top[i] >= 3 && !arch[i] && (free(i) || thing(i) == Thing.SEAT && top[i] > 3); }

    private void hang(int i, boolean[] lit, int[] dist) {
        cells[i] |= 64;
        shine(i, hangs(i), lit, dist, true);
    }

    /** How many dark columns a lamp at some height lights well, and marks them if it is to hang there. */
    private int shine(int lamp, int height, boolean[] lit, int[] dist, boolean mark) {
        int reach = GLOW - height, count = 0, dark = 0;
        queue[count++] = lamp;
        dist[lamp] = 0;
        for (int k = 0; k < count; k++) {
            int c = queue[k];
            if (!lit[c]) { dark++; if (mark) lit[c] = true; }
            if (dist[c] < reach) for (int s : step) if (top[c + s] > 0 && dist[c + s] < 0 && !thing(c + s).high()) { dist[c + s] = dist[c] + 1; queue[count++] = c + s; }
        }
        for (int k = 0; k < count; k++) dist[queue[k]] = -1;
        return dark;
    }
}
