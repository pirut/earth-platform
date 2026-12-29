package io.earthplatform.geography.globe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Which mapped lakes take Copernicus whole, for {@link CopernicusFill#LAKE_ID}. The fill's weight is worked out pixel
 * by pixel and knows no lakes, so where the tiles and Copernicus disagree over one it crossed the lake: Bow Lake, flat
 * at 1958 m in the tiles and at 1936 m in Copernicus, came out as a slope between the two (#382), and Finnish lakes
 * that the tiles had right were bent by a shift meant for the land round them (#396).
 *
 * <p>Lakes are found on one lattice for the whole globe, {@value #GRID} nodes to a degree each way (about 120 m), and
 * every lake's answer depends on its nodes alone. So every part of the check that a lake reaches into, whichever is
 * asked first, finds the same answer for it. A lake is the water nodes joined side to side:
 *
 * <ul>
 *   <li>The two sources are at odds over it when, at more than a tenth of its nodes, the tiles, less the regional
 *       shift, stand more than {@value #ODDS} m above Copernicus, or, beyond SRTM, as far under it. Under a shift,
 *       which is the land's and not the lake's, half its nodes {@value #SHIFT_ODDS} m off are enough, and open water, which
 *       has no fine bed to lose, is at odds by the shift alone.</li>
 *   <li>A lake at odds takes Copernicus, which holds most lakes flat, where it is level there to within
 *       {@value #LEVEL} m: see {@link #level}. Every other lake is left as the fill has it.</li>
 *   <li>A lake of more than {@value #CAP} nodes from end to end is never read whole. Each of its nodes takes
 *       Copernicus by how far the tiles stand from it round about, wholly from {@value #LARGE_TO} m, so
 *       where the two meet they are near each other. Whether Copernicus holds such a lake level from end to end is not
 *       asked: where it has two levels, joined from flights of different years, the lake takes both. Within SRTM only broad water does, and the arms
 *       that join it for some kilometres, fading out along them: rivers do not.</li>
 * </ul>
 *
 * The choice covers the lake and its shore, then fades out over the land. It never enters other water: a lake that is
 * left, or that takes less of Copernicus, keeps its own answer up to its shore.
 */
final class LakeSurfaces {
    /** Lattice nodes per degree of latitude and of longitude; each is the middle of its cell. */
    static final int GRID = 900;
    /** Most nodes from end to end, north to south or west to east, of a lake that is looked at whole. */
    static final int CAP = 200;
    /**
     * Fewest nodes of a lake, about a tenth of a square kilometre. Fewer are a pond only under a regional shift, which
     * would sink it, and on gentle ground, where Copernicus round it ranges no more than {@value #GENTLE} m: the land
     * cover also maps the shadows of steep mountains as water. What is no pond counts as land.
     */
    private static final int SMALLEST = 12;
    private static final double GENTLE = 40;
    /** Metres between the sources up to which a lake is left alone. Lakes they agree on differ by up to four. */
    static final double ODDS = 5;
    /** Metres of regional shift from which a lake may be sunk by it, and metres between the sources that then show it is. */
    static final double SHIFTED = 1, SHIFT_ODDS = 2;
    /** Metres up to which Copernicus holds a lake level: see {@link #level}. */
    static final double LEVEL = 6;
    /** Metres between the sources from which a node of a large lake begins to take Copernicus, and wholly does. */
    private static final double LARGE_FROM = 2, LARGE_TO = 4, SHIFTED_TO = 3;
    /** Nodes either side over which a large lake's difference is averaged, and Copernicus must be level. */
    private static final int LARGE_REACH = 2;
    /** Rows either side of which broad water covers at least {@value #BROAD_SHARE}: at a lake's straight shore it covers half. */
    private static final int BROAD = 5;
    private static final double BROAD_SHARE = 0.45;
    /** That share in the middle of open water, about a kilometre across: a lake's and no river's, but of the very widest. */
    private static final double OPEN_SHARE = 0.75;
    /** Nodes of the window past those that reach the part: a lake that may run through them, and what {@link #round} reads beside it. */
    private static final int MARGIN = CAP + 20;
    /** Metres along the water from broad water up to which an arm is wholly the lake's, and from which it is a river. Shorter above 68 degrees: see {@link #east}. */
    private static final int ARM_FULL = 2500, ARM_NONE = 7500;
    /** Copernicus this near the sea's level or under is the sea's, or a tidal flat's, not a lake's. */
    static final double SEA = 1;
    /** Metres from a lake's nodes that its choice holds wholly: past its edge, which lies up to a cell from them. */
    private static final double SHORE = 150;
    /** Metres over which it then fades: at least, for each metre the tiles stand from Copernicus, and at most. */
    private static final double FADE = 170, FADE_PER_METRE = 15, FADE_MOST = 900;
    /** Metres past another lake's shore over which that lake's answer gives way to a fade. */
    private static final double GIVE_WAY = 300;
    static final double METRES_PER_DEGREE = 111_195;

    /** What lakes are weighed by. */
    interface Sources {
        boolean water(double latitude, double longitude);
        double copernicus(double latitude, double longitude);
        double tiles(double latitude, double longitude);
        /** Metres of regional shift the tiles carry at a point. */
        double shift(double latitude, double longitude);
        /** Loads together what {@link #tiles} and {@link #shift} will read at these points, of which {@code count} are given. */
        void ahead(double[] latitudes, double[] longitudes, int count);
    }

    /** Labels of the lattice's nodes; a node of a lake already looked at whole has {@link #WHOLE}. */
    private static final byte UNKNOWN = 0, DRY = 1, WET = 2, LARGE = 3, SEAWATER = 4, WHOLE = 5;

    private final Sources sources;
    /** The window's first lattice row, from the south, and column, and its size. */
    private final int gy0, gx0, down, across;
    /** The nodes near enough to reach the part. */
    private final int coreSouth, coreNorth, coreWest, coreEast;
    private byte[] label;
    /** Copernicus, the regional shift, and the tiles less that shift above Copernicus, at nodes read so far. */
    private float[] copernicus, shifted, above;
    /** Each decided node's share of Copernicus, NaN where there is no lake, and the metres that share fades over. */
    private float[] share, fade;
    private int[] queue = new int[256];
    /** Water nodes counted from a south-west corner, summed up and across, and the rows and columns they were counted over. */
    private int[] water;
    /** The same nodes a bit each, by row, with an empty word after each row. */
    private long[] packed;
    private int packedAcross;
    private int countedTop, countedBottom, countedLeft, countedRight, countedAcross;

    // The part whose check pixels are written.
    private final double north, west;
    private final int height, width, row0, column0, rows, columns;

    private LakeSurfaces(Sources sources, int south, int west, int height, int width, int row0, int column0, int rows, int columns) {
        this.sources = sources;
        this.north = south + 1.0;
        this.west = west;
        this.height = height;
        this.width = width;
        this.row0 = row0;
        this.column0 = column0;
        this.rows = rows;
        this.columns = columns;
        double low = north - (double) (row0 + rows) / height, high = north - (double) row0 / height;
        double left = west + (double) column0 / width, right = west + (double) (column0 + columns) / width;
        // Nodes near enough to reach the part, and their neighbours, then as far again as a lake through one of them may run.
        double reach = (SHORE + FADE_MOST) / METRES_PER_DEGREE;
        double reachEast = reach / Math.max(0.05, Math.cos(Math.toRadians(Math.min(89, Math.max(Math.abs(low), Math.abs(high)) + reach))));
        coreSouth = (int) Math.floor((low - reach) * GRID) - 2;
        coreNorth = (int) Math.floor((high + reach) * GRID) + 2;
        coreWest = (int) Math.floor((left - reachEast) * GRID) - 2;
        coreEast = (int) Math.floor((right + reachEast) * GRID) + 2;
        gy0 = coreSouth - MARGIN;
        gx0 = coreWest - MARGIN;
        down = coreNorth - coreSouth + 1 + 2 * MARGIN;
        across = coreEast - coreWest + 1 + 2 * MARGIN;
    }

    /** Looks for inland water among the nodes that reach the part, and only where there is some makes the window ready. */
    private boolean anyWater() {
        int side = coreEast - coreWest + 1, count = (coreNorth - coreSouth + 1) * side, first = 0;
        while (first < count && !inland((coreSouth + first / side + 0.5) / GRID, CopernicusSource.wrap((coreWest + first % side + 0.5) / GRID))) first++;
        if (first == count) return false;
        label = new byte[down * across];
        copernicus = new float[label.length];
        shifted = new float[label.length];
        above = new float[label.length];
        share = new float[label.length];
        fade = new float[label.length];
        Arrays.fill(above, Float.NaN);
        Arrays.fill(share, Float.NaN);
        return true;
    }

    private boolean inland(double latitude, double longitude) {
        return Math.abs(latitude) < 85 && sources.water(latitude, longitude) && Math.abs((float) sources.copernicus(latitude, longitude)) > SEA;
    }

    /**
     * The share of Copernicus that the lakes in and round a part of a degree square ask at its check pixels, or null
     * where none asks any.
     *
     * @param south,west,height,width     the degree square of the part, and its check pixels down and across
     * @param row0,column0,rows,columns   the part's own check pixels
     */
    static float[] choose(Sources sources, int south, int west, int height, int width, int row0, int column0, int rows, int columns) {
        LakeSurfaces lakes = new LakeSurfaces(sources, south, west, height, width, row0, column0, rows, columns);
        return lakes.anyWater() && lakes.decide() ? lakes.lay() : null;
    }

    private double latitude(int node) { return (gy0 + node / across + 0.5) / GRID; }
    private double longitude(int node) { return CopernicusSource.wrap((gx0 + node % across + 0.5) / GRID); }
    private boolean core(int node) {
        int y = gy0 + node / across, x = gx0 + node % across;
        return y >= coreSouth && y <= coreNorth && x >= coreWest && x <= coreEast;
    }

    /** Finds the lakes that reach the part and decides each; returns whether any takes Copernicus. */
    private boolean decide() {
        List<int[]> whole = new ArrayList<>();
        int[] large = new int[256], asked = new int[256];
        int larges = 0, asks = 0;
        for (int gy = coreSouth; gy <= coreNorth; gy++)
            for (int gx = coreWest; gx <= coreEast; gx++) {
                int node = (gy - gy0) * across + gx - gx0;
                if (!wet(node)) {
                    // The sea is other water too: no lake's fade enters it.
                    if (label[node] == SEAWATER) share[node] = 0;
                    continue;
                }
                if (label[node] == WET) {
                    int count = flood(node);
                    if (count > 0) {
                        whole.add(Arrays.copyOf(queue, count));
                        while (asks + count > asked.length) asked = Arrays.copyOf(asked, 2 * asked.length);
                        System.arraycopy(queue, 0, asked, asks, count);
                        asks += count;
                    }
                }
                if (label[node] == LARGE) {
                    if (larges == large.length) large = Arrays.copyOf(large, 2 * larges);
                    large[larges++] = node;
                }
            }
        if (whole.isEmpty() && larges == 0) return false;
        double[] latitudes = new double[asks + larges], longitudes = new double[asks + larges];
        for (int i = 0; i < latitudes.length; i++) {
            int node = i < asks ? asked[i] : large[i - asks];
            latitudes[i] = latitude(node);
            longitudes[i] = longitude(node);
        }
        sources.ahead(latitudes, longitudes, latitudes.length);
        boolean any = false;
        for (int[] nodes : whole) any |= whole(nodes);
        if (larges > 0) any |= large(Arrays.copyOf(large, larges));
        return any;
    }

    /** Whether a node is inland water, looked up once. */
    private boolean wet(int node) {
        if (label[node] == UNKNOWN) {
            double latitude = latitude(node), longitude = longitude(node);
            if (Math.abs(latitude) >= 85 || !sources.water(latitude, longitude)) label[node] = DRY;
            else {
                copernicus[node] = (float) sources.copernicus(latitude, longitude);
                // NaN is a square of open ocean.
                label[node] = Math.abs(copernicus[node]) > SEA ? WET : SEAWATER;
            }
        }
        return label[node] != DRY && label[node] != SEAWATER;
    }

    /** Reads the tiles and the shift at a node of water, once. */
    private void read(int node) {
        if (above[node] == above[node]) return;
        double latitude = latitude(node), longitude = longitude(node), shift = sources.shift(latitude, longitude);
        shifted[node] = (float) shift;
        above[node] = (float) (sources.tiles(latitude, longitude) - shift - copernicus[node]);
    }

    /**
     * Labels the lake through a node, and returns how many nodes it has, which then lead the queue; 0 for a large
     * one, and for the edge of a fjord or the mouth of a river, where the sea's own rules hold and which is left.
     * A large lake is only followed until it is known to be one: any walk that meets its nodes is in it too.
     */
    private int flood(int start) {
        int head = 0, tail = 0, top = start / across, bottom = top, left = start % across, right = left;
        boolean large = false, sea = false;
        queue[tail++] = start;
        label[start] = WHOLE;
        while (head < tail && !large) {
            int node = queue[head++], y = node / across, x = node % across;
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
            left = Math.min(left, x);
            right = Math.max(right, x);
            for (int j = -across; j <= across && !sea; j += across) for (int k = -1; k <= 1; k++) if (!wet(node + j + k)) sea |= label[node + j + k] == SEAWATER;
            // The window holds a cap's width round every start, so no lake within the cap meets its edge.
            if (bottom - top >= CAP || right - left >= CAP) { large = true; break; }
            for (int n = 0; n < 4; n++) {
                int next = side(node, n);
                if (!wet(next)) continue;
                if (label[next] == LARGE) { large = true; break; }
                if (label[next] != WET) continue;
                label[next] = WHOLE;
                if (tail == queue.length) queue = Arrays.copyOf(queue, 2 * tail);
                queue[tail++] = next;
            }
        }
        if (large) for (int i = 0; i < tail; i++) label[queue[i]] = LARGE;
        else if (sea) for (int i = 0; i < tail; i++) share[queue[i]] = 0;
        return large || sea ? 0 : tail;
    }

    private int side(int node, int n) { return n == 0 ? node - 1 : n == 1 ? node + 1 : n == 2 ? node - across : node + across; }

    /** Decides for a lake read whole, and returns whether it takes Copernicus. */
    private boolean whole(int[] nodes) {
        int count = nodes.length, off = 0, sunk = 0, shift = 0;
        if (count < SMALLEST && !pond(nodes)) return false;
        float[] difference = new float[count];
        for (int i = 0; i < count; i++) {
            read(nodes[i]);
            float a = difference[i] = above[nodes[i]];
            if (a > ODDS || a < -ODDS && beyondSrtm(latitude(nodes[i]))) off++;
            if (Math.abs(shifted[nodes[i]]) <= SHIFTED) continue;
            shift++;
            if (Math.abs(a) > SHIFT_ODDS) sunk++;
        }
        boolean takes = (off * 10 > count || sunk * 2 > count || shift * 2 > count && open(nodes)) && level(nodes);
        Arrays.sort(difference);
        for (int node : nodes) {
            share[node] = takes ? 1 : 0;
            fade[node] = fade(difference[count / 2]);
        }
        return takes;
    }

    /** Whether a lake read whole has open water: see {@link #OPEN_SHARE}. */
    private boolean open(int[] nodes) {
        if (nodes.length < OPEN_SHARE * (2 * BROAD + 1) * (2 * BROAD + 1)) return false;
        int top = down, bottom = 0, left = across, right = 0;
        for (int node : nodes) {
            top = Math.min(top, node / across);
            bottom = Math.max(bottom, node / across);
            left = Math.min(left, node % across);
            right = Math.max(right, node % across);
        }
        count(top, bottom, left, right);
        for (int node : nodes) if (round(node, OPEN_SHARE)) return true;
        return false;
    }

    private static float fade(double above) { return (float) Math.max(FADE, Math.min(FADE_MOST, FADE_PER_METRE * Math.abs(above))); }

    /**
     * Whether Copernicus holds a lake level: from its lowest tenth to its middle, and, over the nodes with water all
     * round, from that same middle to their highest tenth. At this grid a narrow lake's nodes are mostly half shore, which
     * only ever stands higher, so a lake with too few nodes clear of its shore is judged by its lower half alone.
     */
    private boolean level(int[] nodes) {
        float[] all = new float[nodes.length], inner = new float[nodes.length];
        int count = 0;
        for (int i = 0; i < nodes.length; i++) {
            all[i] = copernicus[nodes[i]];
            if (inner(nodes[i])) inner[count++] = all[i];
        }
        Arrays.sort(all);
        if (all[all.length / 2] - all[all.length / 10] > LEVEL) return false;
        if (count < SMALLEST) return true;
        Arrays.sort(inner, 0, count);
        return inner[count - 1 - count / 10] - all[all.length / 2] <= LEVEL;
    }

    /** Whether the eight nodes round a node are all water. */
    private boolean inner(int node) {
        for (int j = -across; j <= across; j += across) for (int k = -1; k <= 1; k++) if (!wet(node + j + k)) return false;
        return true;
    }

    /** Whether a few nodes of water are a pond the regional shift would sink: see {@link #SMALLEST}. */
    private boolean pond(int[] nodes) {
        double low = Double.MAX_VALUE, high = -Double.MAX_VALUE;
        for (int node : nodes) {
            read(node);
            if (Math.abs(shifted[node]) <= SHIFTED) return false;
            for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) {
                int near = node + j * across + k;
                double cop = sources.copernicus(latitude(near), longitude(near));
                low = Math.min(low, cop);
                high = Math.max(high, cop);
            }
        }
        return high - low <= GENTLE;
    }

    /** Decides for the nodes of large lakes round the part, each from the nodes near it, and returns whether any takes Copernicus. */
    private boolean large(int[] nodes) {
        float[] cop = new float[(2 * LARGE_REACH + 1) * (2 * LARGE_REACH + 1)], difference = new float[cop.length];
        // NaN here is a node whose surroundings are not level, which goes with the nodes beside it.
        float[] odds = new float[nodes.length], sunk = new float[nodes.length];
        int[] taking = new int[nodes.length];
        int takers = 0;
        for (int i = 0; i < nodes.length; i++) {
            int node = nodes[i], count = 0;
            boolean sea = false;
            float lowest = Float.MAX_VALUE, highest = -Float.MAX_VALUE, most = 0;
            for (int j = 0; j <= 2 * LARGE_REACH; j++) {
                box[j] = 0;
                for (int k = 0, at = node + (j - LARGE_REACH) * across - LARGE_REACH; k <= 2 * LARGE_REACH; k++, at++) if (wet(at)) box[j] |= 1L << k;
            }
            joined(LARGE_REACH, LARGE_REACH, Integer.MAX_VALUE);
            for (int j = -LARGE_REACH; j <= LARGE_REACH; j++) for (int k = -LARGE_REACH; k <= LARGE_REACH; k++) {
                int near = node + j * across + k;
                if ((joint[j + LARGE_REACH] >>> k + LARGE_REACH & 1) == 0) { sea |= label[near] == SEAWATER; continue; }
                read(near);
                cop[count] = copernicus[near];
                lowest = Math.min(lowest, copernicus[near]);
                highest = Math.max(highest, copernicus[near]);
                most = Math.max(most, Math.abs(above[near]));
                difference[count++] = above[near];
            }
            // Most lakes are agreed on, and need no more than that.
            if (sea || most <= LARGE_FROM && Math.abs(shifted[node]) <= SHIFTED) continue;
            Arrays.sort(difference, 0, count);
            double middle = difference[count / 2];
            fade[node] = fade(middle);
            if (beyondSrtm(latitude(node))) {
                // Their size alone: a lake sunk at one end and right at the other is not right between them.
                for (int k = 0; k < count; k++) difference[k] = Math.abs(difference[k]);
                Arrays.sort(difference, 0, count);
                middle = difference[count / 2];
            }
            odds[i] = (float) CopernicusFill.ramp(middle, LARGE_FROM, LARGE_TO);
            sunk[i] = (float) CopernicusFill.ramp(Math.abs(shifted[node]), SHIFTED, SHIFTED_TO);
            if (odds[i] == 0 && sunk[i] == 0) continue;
            if (highest - lowest > LEVEL) Arrays.sort(cop, 0, count);
            if (highest - lowest > LEVEL && cop[count / 2] - cop[count / 10] > LEVEL) odds[i] = Float.NaN;
            else taking[takers++] = node;
        }
        if (takers == 0) {
            for (int node : nodes) share[node] = 0;
            return false;
        }
        taking = Arrays.copyOf(taking, takers);
        boolean within = false, shift = false;
        for (int node : taking) {
            within |= CopernicusFill.beyondSrtm(latitude(node)) < 1;
            shift |= Math.abs(shifted[node]) > SHIFTED;
        }
        int[] broad = within ? arms(taking, BROAD_SHARE) : null, open = shift ? arms(taking, OPEN_SHARE) : null;
        float[] taken = new float[label.length];
        for (int i = 0; i < nodes.length; i++) {
            if (odds[i] != odds[i]) continue;
            double lake = broad == null ? 1 : Math.max(arm(broad[nodes[i]]), CopernicusFill.beyondSrtm(latitude(nodes[i])));
            taken[nodes[i]] = (float) Math.max(odds[i] * lake, open == null ? 0 : sunk[i] * arm(open[nodes[i]]));
        }
        boolean any = false;
        for (int i = 0; i < nodes.length; i++) {
            float most = odds[i] == odds[i] ? taken[nodes[i]] : 0;
            // A cell's reach, so that a rough node or two in a level lake leaves no pit.
            for (int j = -across; j <= across; j += across) for (int k = -1; k <= 1; k++)
                if (j == 0 || k == 0 || wet(nodes[i] + j) || wet(nodes[i] + k)) most = Math.max(most, taken[nodes[i] + j + k]);
            share[nodes[i]] = most;
            fade[nodes[i]] = (float) Math.max(FADE, fade[nodes[i]]);
            any |= most > 0;
        }
        return any;
    }

    /** How much of a lake's an arm is, by the metres along the water from its broad part. */
    private static double arm(int metres) { return 1 - CopernicusFill.ramp(metres, ARM_FULL, ARM_NONE); }

    /**
     * Metres along the water, up to {@link #ARM_NONE}, from nodes with a share of water round them to all that near
     * the given nodes. In whole metres, so that the order it walks in does not show.
     */
    private int[] arms(int[] nodes, double share) {
        int[] metres = new int[label.length];
        Arrays.fill(metres, ARM_NONE);
        int top = down, bottom = 0, left = across, right = 0, step = (int) Math.round(METRES_PER_DEGREE / GRID);
        for (int node : nodes) {
            top = Math.min(top, node / across);
            bottom = Math.max(bottom, node / across);
            left = Math.min(left, node % across);
            right = Math.max(right, node % across);
        }
        // The farthest a walk of that length can come from, inside the window.
        int far = ARM_NONE / step + 1, shortest = Math.min(east(top), east(bottom)), farEast = ARM_NONE / shortest + 1;
        top = Math.max(1, top - far);
        bottom = Math.min(down - 2, bottom + far);
        left = Math.max(1, left - farEast);
        right = Math.min(across - 2, right + farEast);
        count(top, bottom, left, right);
        for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++) {
            int node = y * across + x;
            if (wet(node) && round(node, share)) metres[node] = 0;
        }
        Walk walk = new Walk();
        for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++)
            if (metres[y * across + x] == 0) walkOn(y * across + x, step, top, bottom, left, right, metres, walk);
        while (walk.size > 0) {
            long next = walk.nearest();
            int node = (int) next;
            if (next >>> 32 <= metres[node]) walkOn(node, step, top, bottom, left, right, metres, walk);
        }
        return metres;
    }

    /** Nodes to walk on from, each under its metres in the upper half of a long, the nearest first: a binary heap. */
    private static final class Walk {
        private long[] heap = new long[256];
        private int size;

        void add(long value) {
            if (size == heap.length) heap = Arrays.copyOf(heap, 2 * size);
            int at = size++;
            for (int up; at > 0 && heap[up = (at - 1) / 2] > value; at = up) heap[at] = heap[up];
            heap[at] = value;
        }

        long nearest() {
            long top = heap[0], last = heap[--size];
            int at = 0;
            for (int next; (next = 2 * at + 1) < size; at = next) {
                if (next + 1 < size && heap[next + 1] < heap[next]) next++;
                if (heap[next] >= last) break;
                heap[at] = heap[next];
            }
            heap[at] = last;
            return top;
        }
    }

    /** Metres a step east or west is, in a row; never so short that a walk could leave the window: from 68 degrees on it counts as more than it is. */
    private int east(int row) {
        return Math.max(ARM_NONE / (CAP - 40), (int) Math.round(METRES_PER_DEGREE / GRID * Math.cos(Math.toRadians((gy0 + row + 0.5) / GRID))));
    }

    private void walkOn(int node, int step, int top, int bottom, int left, int right, int[] metres, Walk walk) {
        int east = 0;
        for (int n = 0; n < 4; n++) {
            int side = side(node, n);
            if (metres[side] <= metres[node] || !wet(side)) continue;
            int y = side / across, x = side % across;
            if (y < top || y > bottom || x < left || x > right) continue;
            if (n < 2 && east == 0) east = east(y);
            int there = metres[node] + (n < 2 ? east : step);
            if (there >= metres[side]) continue;
            metres[side] = there;
            walk.add((long) there << 32 | side);
        }
    }

    /** Counts the water from the south-west up over some rows and columns, and what {@link #round} reads past them. */
    private void count(int top, int bottom, int left, int right) {
        int wide = Math.max(wide(top), wide(bottom));
        top = Math.max(1, top - BROAD);
        bottom = Math.min(down - 2, bottom + BROAD);
        left = Math.max(1, left - wide);
        right = Math.min(across - 2, right + wide);
        if (water != null && top >= countedTop && bottom <= countedBottom && left >= countedLeft && right <= countedRight) return;
        // A row and a column of zeros lie before the first.
        countedAcross = right - left + 2;
        water = new int[(bottom - top + 2) * countedAcross];
        packedAcross = (right - left >> 6) + 2;
        packed = new long[(bottom - top + 1) * packedAcross];
        for (int y = top, at = countedAcross + 1; y <= bottom; y++, at++) for (int x = left, run = 0; x <= right; x++, at++) {
            if (wet(y * across + x)) {
                run++;
                packed[(y - top) * packedAcross + (x - left >> 6)] |= 1L << x - left;
            }
            water[at] = water[at - countedAcross] + run;
        }
        countedTop = top;
        countedBottom = bottom;
        countedLeft = left;
        countedRight = right;
    }

    /** Columns either side that are as far as {@value #BROAD} rows. */
    private int wide(int row) { return (int) Math.round(BROAD / Math.max(0.3, Math.cos(Math.toRadians((gy0 + row + 0.5) / GRID)))); }

    /**
     * Whether a counted node has at least a share of its own water within {@value #BROAD} rows, and as far to either
     * side. Only water joined to it inside that box is its own: a lake or river beside it makes it no broader.
     */
    private boolean round(int node, double share) {
        int y = node / across, x = node % across, wide = wide(y), all = (2 * BROAD + 1) * (2 * wide + 1);
        int top = Math.max(countedTop, y - BROAD) - 1, bottom = Math.min(countedBottom, y + BROAD), left = Math.max(countedLeft, x - wide) - 1, right = Math.min(countedRight, x + wide);
        int to = (bottom - countedTop + 1) * countedAcross - countedLeft + 1, from = (top - countedTop + 1) * countedAcross - countedLeft + 1;
        int count = water[to + right] - water[from + right] - water[to + left] + water[from + left];
        // Most nodes are settled here: too little water of any kind, or nothing but water.
        if ((float) count / all < share) return false;
        if (count == all) return true;
        for (int j = 0; j <= 2 * BROAD; j++) {
            box[j] = 0;
            int row = y + j - BROAD - countedTop, column = Math.max(countedLeft, x - wide) - countedLeft;
            if (row < 0 || row > countedBottom - countedTop) continue;
            int word = row * packedAcross + (column >> 6);
            long bits = packed[word] >>> column;
            if ((column & 63) != 0) bits |= packed[word + 1] << -column;
            box[j] = bits << Math.max(0, countedLeft - (x - wide)) & (1L << 2 * wide + 1) - 1;
        }
        return (float) joined(BROAD, wide, (int) Math.ceil(share * all)) / all >= share;
    }

    /** The rows of a box round a node, a bit for each node: its water, and what of that is joined to the node inside the box. */
    private final long[] box = new long[2 * BROAD + 1], joint = new long[2 * BROAD + 1];

    /**
     * Finds what of the water in {@link #box} is joined side to side to its middle, into {@link #joint}, and returns
     * how many nodes that is. It may stop short once it has {@code enough}.
     */
    private int joined(int high, int wide, int enough) {
        int all = 0;
        for (int j = 0; j <= 2 * high; j++) {
            joint[j] = 0;
            all += Long.bitCount(box[j]);
        }
        if (all == (2 * high + 1) * (2 * wide + 1)) {
            System.arraycopy(box, 0, joint, 0, 2 * high + 1);
            return all;
        }
        joint[high] = 1L << wide;
        int count = 1;
        for (boolean more = true; more && count < all && count < enough; ) {
            more = false;
            // From the middle down, up the whole box, and back to the middle.
            for (int n = 0; n <= 4 * high; n++) {
                int j = n <= high ? high + n : n <= 3 * high ? 3 * high - n : n - 3 * high;
                long was = joint[j], now = was | (j > 0 ? joint[j - 1] : 0) | (j < 2 * high ? joint[j + 1] : 0);
                now &= box[j];
                for (long last = 0; now != last; ) {
                    last = now;
                    now |= (now << 1 | now >>> 1) & box[j];
                }
                if (now == was) continue;
                joint[j] = now;
                count += Long.bitCount(now ^ was);
                more = true;
            }
        }
        return count;
    }

    /**
     * Lays the shares over the part's check pixels. A pixel of water has its own lake's. One of land has the most
     * that a shore near it gives, whole at the shore and fading past it, but no more than other water still nearer
     * lets by. Of a lake's nodes only those at an edge, or beside a lower share, reach out.
     */
    private float[] lay() {
        float[] shares = new float[rows * columns], from = new float[shares.length], cap = null;
        int[] own = new int[shares.length];
        float[] sum = new float[shares.length];
        for (int gy = coreSouth; gy <= coreNorth; gy++) for (int gx = coreWest; gx <= coreEast; gx++) {
            int node = (gy - gy0) * across + gx - gx0;
            float value = share[node];
            if (value != value) continue;
            int r = (int) Math.floor((north - latitude(node)) * height) - row0, c = (int) Math.floor(((gx + 0.5) / GRID - west) * width) - column0;
            if (r >= 0 && r < rows && c >= 0 && c < columns) {
                own[r * columns + c]++;
                sum[r * columns + c] += value;
            }
            if (value > 0 && edge(node, value)) reach(node, gx, SHORE + fade[node], shares, from, null);
        }
        for (int gy = coreSouth; gy <= coreNorth; gy++) for (int gx = coreWest; gx <= coreEast; gx++) {
            int node = (gy - gy0) * across + gx - gx0;
            float value = share[node];
            if (!(value < 1) || !edge(node, 2)) continue;
            if (cap == null) {
                cap = new float[shares.length];
                Arrays.fill(cap, 1);
            }
            reach(node, gx, SHORE + GIVE_WAY, shares, from, cap);
        }
        for (int i = 0; i < shares.length; i++) {
            if (own[i] > 0) shares[i] = sum[i] / own[i];
            else if (cap != null) shares[i] = Math.min(shares[i], cap[i]);
        }
        return shares;
    }

    /** Whether a node has land, or water with a lower share than {@code value}, beside it; with 2, land alone. */
    private boolean edge(int node, float value) {
        for (int j = -across; j <= across; j += across) for (int k = -1; k <= 1; k++) {
            float beside = share[node + j + k];
            if (beside != beside || value <= 1 && beside < value || !core(node + j + k)) return true;
        }
        return false;
    }

    /**
     * Goes over the pixels within some metres of a node. With no caps, raises {@code shares} to the node's fading share,
     * and keeps the metres it came {@code from}. With them, lowers {@code cap} to what the node's own answer lets by.
     */
    private void reach(int node, int gx, double reach, float[] shares, float[] from, float[] cap) {
        double latitude = latitude(node), longitude = (gx + 0.5) / GRID, cos = Math.cos(Math.toRadians(latitude)), degrees = reach / METRES_PER_DEGREE;
        float value = share[node];
        int top = Math.max(row0, (int) Math.floor((north - latitude - degrees) * height)), bottom = Math.min(row0 + rows - 1, (int) Math.ceil((north - latitude + degrees) * height));
        int left = Math.max(column0, (int) Math.floor((longitude - west - degrees / cos) * width)), right = Math.min(column0 + columns - 1, (int) Math.ceil((longitude - west + degrees / cos) * width));
        for (int r = top; r <= bottom; r++) {
            double dy = (north - (r + 0.5) / height - latitude) * METRES_PER_DEGREE;
            for (int c = left; c <= right; c++) {
                int at = (r - row0) * columns + c - column0;
                if (cap != null && shares[at] <= value) continue;
                double dx = (west + (c + 0.5) / width - longitude) * cos * METRES_PER_DEGREE;
                float metres = (float) Math.sqrt(dx * dx + dy * dy);
                if (cap != null) {
                    cap[at] = Math.min(cap[at], (float) (value + (1 - value) * between(from[at], metres)));
                    continue;
                }
                float faded = (float) (value * (1 - CopernicusFill.ramp(metres, SHORE, reach)));
                if (faded > shares[at] || faded == shares[at] && faded > 0 && metres < from[at]) {
                    shares[at] = faded;
                    from[at] = metres;
                }
            }
        }
    }

    /** How much of a fade that came {@code from} metres passes a point {@code other} metres from other water: 0 at that water's shore, 1 at its own. */
    private static double between(double from, double other) {
        double past = Math.max(0, other - SHORE), own = Math.max(0, from - SHORE);
        if (past == 0 && own == 0) return from < other ? 1 : from > other ? 0 : 0.5;
        return CopernicusFill.ramp(past / Math.min(GIVE_WAY, past + own), 0, 1);
    }

    private static boolean beyondSrtm(double latitude) { return CopernicusFill.beyondSrtm(latitude) > 0; }
}
