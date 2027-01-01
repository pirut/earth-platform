package io.earthplatform.geography.globe;

import io.earthplatform.geography.RefusedDataException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Breakwaters, harbour walls and piers, for worlds without cities. The land cover has them as built-up land, as it has the deck of
 * a bridge, and the rule that clears decks back to the water cut them up.
 *
 * <p>Told apart by shape, on the land cover's own pixels. A wall is land narrower than {@link #WIDE} metres, long for its width,
 * most of it built-up, low, with open water along most of its sides, and joined to the land beyond at one place or at none. The
 * water beside it is the sea's, at the sea's level, and not a lake's or the Caspian's. A bridge ends on land at both ends. What lies beside a bridge of the road map ({@link BridgeWater}) is never a wall, as the land
 * cover may show half a deck. Each wall is judged whole, and one longer than {@link #LONGEST} is left as it is: so every tile
 * that holds a part of one comes to the same answer, whatever is asked first. Nothing is settled by a part of a place that goes
 * on past what has been looked at, but for what the whole can only have more of.
 *
 * <p>Where a server refuses the land cover there are no walls for now, and who made something so is told ({@link World}).
 */
public final class HarborWalls {
    /** Coarsest overview with walls: the one that far terrain reads for the widest voxels shore v2 has. */
    public static final int LAST_OVERVIEW = 3;

    private static final int WATER = WorldCoverSource.WATER, NO_DATA = WorldCoverSource.NO_DATA, BUILT_UP = WorldCoverSource.BUILT_UP, GRASS = WorldCoverSource.GRASSLAND, BARE = 60;
    /** Metres across from which land is no wall. */
    static final double WIDE = 120;
    /** Metres of the longest wall, along either axis. */
    static final double LONGEST = 2500;
    /** Metres that the shortest reaches out from the land, and how many times its width that is at least. */
    static final double SHORTEST = 100, SLENDER = 2.5;
    /** Metres of the longest place that is a fort or a dolphin of its own when it lies in the water alone, and the shortest, and its built-up share at least. */
    private static final double LONE = 120, LEAST = 40, LONE_BUILT = 0.8;
    /** Metres along either axis of a wider place, such as a pier's head, that still belongs to its wall. */
    private static final double HEAD = 180;
    /** Metres along the shore within which two places where a wall meets the land are one. */
    private static final double ROOT = 60;
    /** Metres across from which water is open. */
    private static final double OPEN = 60;
    /** Share of a wall's pixels that are built-up, and of its sides that lie on open water, at least. */
    private static final double BUILT = 0.6, BARED = 0.5;
    /**
     * Share of its pixels that are trees, shrubs, fields or marsh, and that the road map has homes at, at most. Streets on land
     * dug out between canals are as narrow and as built-up as a wall: in Florida the map has homes on 0.77 and more of them
     * and 0.08 to 0.24 is green. The walls of five harbours have no homes, and 0.05 and less.
     */
    private static final double WILD = 0.15, HOMES = 0.3;
    /** Share of its pixels that the road map's bridges open, at most: a deck shown half is a bridge, but a bridge may end on a wall. */
    private static final double DECK = 0.2;
    /** Metres over the sea of a wall's ground at any place, of all of it in the mean, and of the lowest water beside it, at most: the surveys spread a wall's
     * own height over the water next to it. */
    private static final double HIGHEST = 15, HIGH = 6, SEA = 2;
    /** Metres from a wall at which the height of the water is read. */
    private static final double BESIDE = 90;
    private static final int LEVEL_ZOOM = 12;
    /** Pixels across a tile, and those round it that are looked at first. */
    private static final int TILE = 256, FIRST = 64;
    /** Places along a wall at which the sea is looked for. */
    private static final int SEAS = 12;
    /** Pixels between the places where the ground's height is read. */
    private static final int EVERY = 3;

    /** What the land cover has at a place, at an overview. Throws where that cannot be had. */
    interface Cover { int code(double latitude, double longitude, int overview); }
    /** What the road map has: whether its bridges have water at a place, and whether it has homes there. */
    interface Bridges {
        boolean opens(double latitude, double longitude, int overview);
        default boolean homes(double latitude, double longitude) { return false; }
        /** Whether either may be wrong at a place, as a tile of the map is lacking; and told of each place whose ground was made by such an answer. */
        default boolean unsure(double latitude, double longitude) { return false; }
        default void leans(double latitude, double longitude) {}
    }

    /** What the world has that the walls stand in. */
    public interface World {
        /** Whether water at a place, in the finest land cover, is the sea at its own level. It must ask for no walls. */
        boolean sea(double latitude, double longitude);
        /** How many refused files of the land cover have come since; and told, with that number, of an answer made without one. */
        int arrivals();
        void lacks(int asOf);
        /** A mark on what this thread has lacked so far, and the test of whether what it made since may still be used, or null if it lacked nothing. */
        long lackMark();
        BooleanSupplier lackedSince(long mark);
        /** Another number each time the world has dropped what it kept of the land cover: what was made by that goes with it. */
        default int age() { return 0; }
    }

    private final Cover cover;
    private final Bridges bridges;
    private final GlobalElevation.Tiles tiles;
    private final World world;
    private final LruMap<Long, Walls> memory = new LruMap<>(64);
    private static final int KEPT = 256;
    private final ConcurrentHashMap<Long, CompletableFuture<Walls>> making = new ConcurrentHashMap<>();
    private final ThreadLocal<Recent> recent = ThreadLocal.withInitial(Recent::new);
    /** Told of each piece of narrow land that is judged, for surveys. */
    Consumer<Piece> judged = piece -> {};

    private static final class Recent { long key = -1; Walls walls; }

    /**
     * The pixels of a tile that are walls, or null for none.
     *
     * @param good where something was lacking, the test of whether they may still be used: it notes the lack again for whatever is made of them
     * @param age  the {@link World#age} they were begun at: {@link World#sea} looks far along the water, where nothing tells of a file it lacks
     */
    private record Walls(BitSet pixels, BooleanSupplier good, int age) {}

    private boolean stand(Walls walls) { return walls.age == world.age() && (walls.good == null || walls.good.getAsBoolean()); }

    /** One piece of narrow land of some pixels, in metres. */
    record Piece(int pixels, double latitude, double longitude, double length, double width, double built, double bared, int roots, boolean bridge, double ground, double highest,
                 double water, double wild, double homes, boolean wall) {}

    public HarborWalls(WorldCoverSource cover, BridgeWater bridges, GlobalElevation.Tiles tiles, World world) {
        this(cover::certainCode, new Bridges() {
            @Override public boolean opens(double latitude, double longitude, int overview) { return bridges.opens(latitude, longitude, overview); }
            @Override public boolean homes(double latitude, double longitude) { return bridges.homes(latitude, longitude); }
            @Override public boolean unsure(double latitude, double longitude) { return bridges.unsure(latitude, longitude); }
            @Override public void leans(double latitude, double longitude) { bridges.leans(latitude, longitude); }
        }, tiles, world);
    }

    HarborWalls(Cover cover, Bridges bridges, GlobalElevation.Tiles tiles, World world) {
        this.cover = cover;
        this.bridges = bridges;
        this.tiles = tiles;
        this.world = world;
    }

    private static double perDegree(int overview) { return (double) WorldCoverSource.PIXELS_PER_DEGREE / (1 << overview); }

    /** Whether the land cover's pixel at a place, of an overview, is a wall's. */
    public boolean holds(double latitude, double longitude, int overview) {
        if (overview > LAST_OVERVIEW || Math.abs(latitude) >= MercatorGrid.MAX_LATITUDE) return false;
        double per = perDegree(overview);
        long px = Math.floorMod((long) Math.floor((longitude + 180) * per), Math.round(360 * per)), py = (long) Math.floor((90 - latitude) * per);
        BitSet pixels = walls(Math.floorDiv(px, TILE), Math.floorDiv(py, TILE), overview).pixels;
        return pixels != null && pixels.get((int) (Math.floorMod(py, TILE) * TILE + Math.floorMod(px, TILE)));
    }

    /** Whether any pixel within some of a box is a wall's. */
    public boolean mayHold(double south, double west, double north, double east, int overview) {
        if (overview > LAST_OVERVIEW) return false;
        double per = perDegree(overview);
        long round = Math.round(360 * per), x0 = (long) Math.floor((west + 180) * per) - ROOM, x1 = (long) Math.floor((east + 180) * per) + ROOM;
        long y0 = Math.max(0, (long) Math.floor((90 - north) * per) - ROOM), y1 = (long) Math.floor((90 - south) * per) + ROOM;
        for (long ty = Math.floorDiv(y0, TILE); ty <= Math.floorDiv(y1, TILE); ty++) for (long tx = Math.floorDiv(x0, TILE); tx <= Math.floorDiv(x1, TILE); tx++) {
            // A world's width is not a whole number of tiles: the last one is narrower, and its pixels past the edge are nobody's.
            long left = tx * TILE;
            if (left < 0 || left + TILE > round) return true;
            BitSet pixels = walls(tx, ty, overview).pixels;
            if (pixels == null) continue;
            int i0 = (int) Math.max(0, x0 - left), i1 = (int) Math.min(TILE - 1, x1 - left);
            for (int j = (int) Math.max(0, y0 - ty * TILE); j <= Math.min(TILE - 1, y1 - ty * TILE); j++) {
                int next = pixels.nextSetBit(j * TILE + i0);
                if (next >= 0 && next <= j * TILE + i1) return true;
            }
        }
        return false;
    }

    /** Pixels round a box that {@link #mayHold} counts with it, as a shore is read some pixels from its own. */
    private static final int ROOM = 8;

    private Walls walls(long tx, long ty, int overview) {
        long key = (long) overview << 58 | tx << 29 | ty;
        Recent last = recent.get();
        if (last.key == key && stand(last.walls)) return last.walls;
        while (true) {
            Walls walls;
            synchronized (memory) { walls = memory.get(key); }
            if (walls == null || !stand(walls)) {
                walls = RotatingCache.singleFlight(making, key, () -> {
                    synchronized (memory) {
                        Walls hit = memory.get(key);
                        if (hit != null && stand(hit)) return hit;
                    }
                    Walls made = make(tx * TILE, ty * TILE, overview);
                    synchronized (memory) { memory.putAndTrim(key, made, KEPT); }
                    return made;
                });
                // Those who waited for another thread lack what it lacked. What came while they were made makes them anew.
                if (!stand(walls)) continue;
            }
            last.key = key;
            last.walls = walls;
            return walls;
        }
    }

    private Walls make(long left, long top, int overview) {
        int age = world.age(), asOf = world.arrivals();
        long mark = world.lackMark();
        BitSet pixels = null;
        try { pixels = make(left, top, overview, 0); }
        catch (RefusedDataException refused) {
            if (Thread.currentThread().isInterrupted()) throw refused;
            world.lacks(asOf);
        }
        // The bridges, and the sea, may have stood in for what was refused, too, and told of it.
        BooleanSupplier good = world.lackedSince(mark);
        return new Walls(pixels == null || pixels.isEmpty() ? null : pixels, good, age);
    }

    /** The walls of a tile, looked for with some room round it first and with more until all of each is seen. */
    BitSet make(long left, long top, int overview, int first) {
        for (int round = first; ; round++) {
            BitSet pixels = new Window(left, top, overview, round).walls();
            if (pixels != null) return pixels;
        }
    }

    /** The land cover of a tile and of some of what lies round it, as an array of rows. */
    private final class Window {
        final int overview, across, down, width, height, edgeX, edgeY;
        final long left, top;
        final double per, north;
        /** By row, the metres across a pixel: every rule goes by a pixel's own row, so that it holds alike in every window. */
        final double[] east;
        final byte[] codes;
        /** Land too wide for a wall, that is no wall's head either; and water wide enough to be open. */
        boolean[] wide, open;
        /** Land that may be walls; and wide land that may yet be a wall's head, as it goes on past what is seen. */
        boolean[] narrow, unsure;

        /** @param round 0 for a little room round the tile, 1 for more, 2 for all that a wall in it can need, and so on */
        Window(long tileLeft, long tileTop, int overview, int round) {
            this.overview = overview;
            per = perDegree(overview);
            north = 2 * Math.PI * MercatorGrid.RADIUS / 360 / per;
            double least = Math.min(eastAt(tileTop), eastAt(tileTop + TILE - 1)), reach = WIDE + OPEN + 2 * north;
            edgeX = (int) Math.ceil(1.1 * reach / least) + 2;
            edgeY = (int) Math.ceil(reach / north) + 2;
            int room = FIRST << 2 * Math.min(round, 2), mostX = (int) Math.ceil(1.1 * (LONGEST + 2 * HEAD) / least) + 2, mostY = (int) Math.ceil((LONGEST + 2 * HEAD) / north) + 2;
            across = edgeX + (round >= 2 ? (round - 1) * mostX : Math.min(room, mostX));
            down = edgeY + (round >= 2 ? (round - 1) * mostY : Math.min(room, mostY));
            left = tileLeft - across;
            top = tileTop - down;
            width = TILE + 2 * across;
            height = TILE + 2 * down;
            codes = new byte[width * height];
            east = new double[height];
            for (int j = 0; j < height; j++) east[j] = eastAt(top + j);
        }

        private double eastAt(long row) { return Math.max(0.05, Math.cos(Math.toRadians(latitude(row)))) * north; }
        private double latitude(long row) { return Math.clamp(90 - (row + 0.5) / per, -90, 90); }
        private double longitude(long column) { double at = (column + 0.5) / per; return at - 360 * Math.floor(at / 360) - 180; }

        /** The walls in the tile, or null if more must be seen round it. */
        BitSet walls() {
            boolean[] water = new boolean[codes.length], land = new boolean[codes.length];
            int wet = 0;
            for (int j = 0, at = 0; j < height; j++) for (int i = 0; i < width; i++, at++) {
                int code = cover.code(latitude(top + j), longitude(left + i), overview);
                codes[at] = (byte) code;
                if (water[at] = code == WATER || code == NO_DATA) wet++;
                else land[at] = true;
            }
            BitSet walls = new BitSet();
            if (wet == 0 || wet == codes.length) return walls;
            wide = opened(water, WIDE);
            narrow = new boolean[codes.length];
            unsure = new boolean[codes.length];
            // By the window's edge land looks wider or narrower than it is: nothing there is told.
            for (int at = 0; at < codes.length; at++) {
                if (!seen(at)) wide[at] = false;
                else narrow[at] = land[at] && !wide[at];
            }
            heads();
            // Of a wall that lies in the next tile, this one may hold no more than the edge of its head, which is wide land here.
            boolean any = false;
            for (int at = 0; at < codes.length && !any; at++) any = narrow[at] || unsure[at];
            if (!any) return walls;
            open = opened(land, OPEN);
            boolean[] seen = new boolean[codes.length];
            int[] piece = new int[codes.length], box = new int[4];
            for (int j = down; j < down + TILE; j++) for (int i = across; i < across + TILE; i++) {
                int at = j * width + i;
                // A head of its own, or a part of one: whether it is a wall's hangs on the rest.
                if (unsure[at]) return null;
                if (!narrow[at] || seen[at]) continue;
                int count = flood(narrow, at, seen, piece, box);
                // These two hold for the whole of it as for a part.
                if (longer(box, LONGEST) || towers(piece, count)) continue;
                if (cut(box) || unsure(piece, count)) return null;
                if (longest(box) > LONGEST || !wall(piece, count)) continue;
                for (int k = 0; k < count; k++) {
                    int x = piece[k] % width - across, y = piece[k] / width - down;
                    if (x >= 0 && y >= 0 && x < TILE && y < TILE) walls.set(y * TILE + x);
                }
            }
            return walls;
        }

        private boolean seen(int at) {
            int x = at % width, y = at / width;
            return x >= edgeX && y >= edgeY && x < width - edgeX && y < height - edgeY;
        }

        /** Whether something reaches the end of what is seen, so that there may be more of it. */
        private boolean cut(int[] box) { return box[0] <= edgeX || box[1] <= edgeY || box[2] >= width - edgeX - 1 || box[3] >= height - edgeY - 1; }

        /** The metres of a box along the longer axis, once all of it is seen: its width goes by the narrowest pixels in it, which lie in its first or last row. */
        private double longest(int[] box) {
            return Math.max((box[3] - box[1] + 1) * north, (box[2] - box[0] + 1) * Math.min(east[box[1]], east[box[3]]));
        }

        /**
         * Whether something is {@link #longest longer} than some metres, however much more of it there is past what is seen: one that
         * is not reaches no row farther off than that, and so has no narrower pixels than those rows.
         */
        private boolean longer(int[] box, double metres) {
            int rows = (int) Math.ceil(metres / north);
            return (box[3] - box[1] + 1) * north > metres || (box[2] - box[0] + 1) * Math.min(eastAt(top + box[1] - rows), eastAt(top + box[3] + rows)) > metres;
        }

        /** Whether a piece meets wide land that may be its head, or may be the land it comes from. */
        private boolean unsure(int[] piece, int count) {
            for (int k = 0; k < count; k++) for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) if (unsure[piece[k] + b * width + a]) return true;
            return false;
        }

        /** Whether the ground of a piece is somewhere too high for a wall: told from what is seen of it, as inland most of it lies farther out. */
        private boolean towers(int[] piece, int count) {
            for (int k = 0; k < count; k++) {
                int x = piece[k] % width, y = piece[k] / width;
                if (reads(x, y) && metres(x, y) > HIGHEST) return true;
            }
            return false;
        }

        /** What is left of the places that are not {@code other} once all narrower than some metres is taken off. */
        private boolean[] opened(boolean[] other, double metres) {
            double reach = metres / 2 + north / 2;
            boolean[] near = near(other, reach);
            for (int at = 0; at < near.length; at++) near[at] = !near[at];
            return near(near, reach);
        }

        /** The places within some metres of one that is set. */
        private boolean[] near(boolean[] set, double reach) {
            boolean[] out = new boolean[set.length];
            // By pixel, how many along its row the nearest one is.
            int[] along = new int[set.length];
            for (int j = 0; j < height; j++) {
                int row = j * width;
                for (int i = 0, d = width; i < width; i++) along[row + i] = d = set[row + i] ? 0 : d + 1;
                for (int i = width - 1, d = width; i >= 0; i--) along[row + i] = Math.min(along[row + i], d = set[row + i] ? 0 : d + 1);
            }
            int rows = (int) (reach / north);
            for (int j = 0; j < height; j++) for (int dy = -rows; dy <= rows; dy++) {
                if (j + dy < 0 || j + dy >= height) continue;
                int most = (int) (Math.sqrt(reach * reach - dy * north * (dy * north)) / east[j]), to = j * width, from = (j + dy) * width;
                for (int i = 0; i < width; i++) if (along[from + i] <= most) out[to + i] = true;
            }
            return out;
        }

        /** Gives the walls the small wide places that are their heads, and notes those of which too little is seen to say. */
        private void heads() {
            boolean[] seen = new boolean[codes.length];
            int[] piece = new int[codes.length], box = new int[4];
            for (int at = 0; at < codes.length; at++) {
                if (!wide[at] || seen[at]) continue;
                int count = flood(wide, at, seen, piece, box);
                if (longer(box, HEAD)) continue;
                boolean cut = cut(box);
                if (!cut && longest(box) > HEAD) continue;
                for (int k = 0; k < count; k++) {
                    if (cut) unsure[piece[k]] = true;
                    else { narrow[piece[k]] = true; wide[piece[k]] = false; }
                }
            }
        }

        /** All that hangs together with a place, also by corners; the count, and the box of its pixels, last ones included. */
        private int flood(boolean[] set, int from, boolean[] seen, int[] out, int[] box) {
            int count = 1;
            box[0] = box[2] = from % width;
            box[1] = box[3] = from / width;
            out[0] = from;
            seen[from] = true;
            for (int k = 0; k < count; k++) {
                int x = out[k] % width, y = out[k] / width;
                box[0] = Math.min(box[0], x);
                box[1] = Math.min(box[1], y);
                box[2] = Math.max(box[2], x);
                box[3] = Math.max(box[3], y);
                for (int b = Math.max(0, y - 1); b <= Math.min(height - 1, y + 1); b++) for (int a = Math.max(0, x - 1); a <= Math.min(width - 1, x + 1); a++) {
                    int next = b * width + a;
                    if (set[next] && !seen[next]) { seen[next] = true; out[count++] = next; }
                }
            }
            return count;
        }

        private boolean wall(int[] piece, int count) {
            int first, built = 0, sides = 0, bared = 0, grounds = 0, roots = 0;
            double area = 0, ground = 0, highest = Double.NEGATIVE_INFINITY, water = Double.POSITIVE_INFINITY;
            int decks = 0, wild = 0;
            int[] root = new int[count];
            // In one order whichever tile asks, so that no sum differs in its last digit.
            Arrays.sort(piece, 0, count);
            first = piece[0];
            for (int k = 0; k < count; k++) {
                int at = piece[k], x = at % width, y = at / width;
                area += east[y] * north;
                if (codes[at] == BUILT_UP) built++;
                else if (codes[at] != GRASS && codes[at] != BARE) wild++;
                if (bridges.opens(latitude(top + y), longitude(left + x), Math.min(overview, BridgeWater.LAST_OVERVIEW))) decks++;
                boolean meets = false;
                for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) {
                    int next = at + b * width + a;
                    meets |= wide[next];
                    if (a * b != 0 || codes[next] != WATER && codes[next] != NO_DATA) continue;
                    sides++;
                    if (open[next]) bared++;
                }
                if (meets) root[roots++] = at;
                if (reads(x, y)) {
                    double metres = metres(x, y);
                    ground += metres;
                    grounds++;
                    highest = Math.max(highest, metres);
                    water = Math.min(water, beside(x, y, BESIDE));
                }
            }
            if (grounds == 0) { ground = highest = metres(first % width, first / width); grounds = 1; }
            // A pier a pixel wide may slip between the places that are read; and right beside it the water has the pier's own height.
            for (double off = BESIDE; water == Double.POSITIVE_INFINITY && off > north; off /= 2) water = beside(first % width, first / width, off);
            boolean bridge = decks > DECK * count;
            int places = places(root, roots);
            // Out from the land: the blunt tip of a headland is long along the shore alone.
            double length = roots == 0 ? lone(piece, count, first) : out(piece, count, root, roots), across = area / length;
            boolean lone = places == 0 && length >= LEAST && length < LONE && built >= LONE_BUILT * count;
            boolean wall = (lone || length >= SHORTEST && length >= SLENDER * across && built >= BUILT * count) && bared >= BARED * sides && places <= 1 && !bridge
                    && highest <= HIGHEST && ground <= HIGH * grounds && water <= SEA && wild <= WILD * count;
            double homes = 0;
            if (wall) for (int k = 0; k < count; k++) if (bridges.homes(latitude(top + piece[k] / width), longitude(left + piece[k] % width))) homes++;
            wall &= homes <= HOMES * count;
            wall = wall && atSea(piece, count);
            // Homes and decks only ever speak against a wall: one that stands for want of them makes all the ground it lies on unsure.
            boolean leans = false;
            for (int k = 0; wall && k < count && !leans; k++) leans = bridges.unsure(latitude(top + piece[k] / width), longitude(left + piece[k] % width));
            for (int k = 0; leans && k < count; k++) bridges.leans(latitude(top + piece[k] / width), longitude(left + piece[k] % width));
            judged.accept(new Piece(count, latitude(top + first / width), longitude(left + first % width), length, across, (double) built / count, (double) bared / Math.max(1, sides),
                    places, bridge, ground / grounds, highest, water, (double) wild / count, homes / count, wall));
            return wall;
        }

        /** The lowest water in eight places some metres from one, or infinity for none. */
        private double beside(int x, int y, double metres) {
            double water = Double.POSITIVE_INFINITY;
            for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) {
                int i = x + (int) Math.round(a * metres / east[y]), j = y + (int) Math.round(b * metres / north), next = j * width + i;
                if (i >= 0 && j >= 0 && i < width && j < height && (codes[next] == WATER || codes[next] == NO_DATA)) water = Math.min(water, metres(i, j));
            }
            return water;
        }

        /** Whether the sea lies beside a piece: at one of {@value #SEAS} places along it at most, in the order of its pixels. */
        private boolean atSea(int[] piece, int count) {
            int every = Math.max(1, count / SEAS);
            for (int k = every / 2; k < count; k += every) {
                int x = piece[k] % width, y = piece[k] / width;
                for (int d = 0; d < 4; d++) {
                    int dx = d < 2 ? 2 * d - 1 : 0, dy = d < 2 ? 0 : 2 * d - 5;
                    // The next water that way.
                    for (int step = 1; step * (dx == 0 ? north : east[y]) <= WIDE && inside(x + step * dx, y + step * dy); step++) {
                        int i = x + step * dx, j = y + step * dy, code = codes[j * width + i];
                        if (code != WATER && code != NO_DATA) continue;
                        if (world.sea(latitude(top + j), longitude(left + i))) return true;
                        break;
                    }
                }
            }
            return false;
        }
        private boolean inside(int x, int y) { return x >= 0 && y >= 0 && x < width && y < height; }

        /** The length of a piece alone in the water: from the pixel farthest from its first to the one farthest from that. */
        private double lone(int[] piece, int count, int first) {
            int[] end = {first};
            out(piece, count, end, 1);
            return out(piece, count, end, 1);
        }

        /** The metres from where a piece meets the land to its farthest pixel, which takes the first place in {@code root}. */
        private double out(int[] piece, int count, int[] root, int roots) {
            double most = 0;
            int farthest = root[0];
            for (int k = 0; k < count; k++) {
                int x = piece[k] % width, y = piece[k] / width;
                double least = Double.POSITIVE_INFINITY;
                for (int n = 0; n < roots && least >= most; n++) {
                    double dx = (root[n] % width - x) * east[y], dy = (root[n] / width - y) * north;
                    least = Math.min(least, dx * dx + dy * dy);
                }
                if (least > most || least == most && piece[k] < farthest) { most = least; farthest = piece[k]; }
            }
            root[0] = farthest;
            return Math.sqrt(most) + north;
        }

        /** In how many places a wall meets the land. */
        private int places(int[] root, int count) {
            if (count * north > 4 * ROOT + 4 * WIDE) return 2;
            BitSet left = new BitSet();
            left.set(0, count);
            int[] queue = new int[count];
            int places = 0;
            for (int first; (first = left.nextSetBit(0)) >= 0; places++) {
                int size = 1;
                queue[0] = first;
                left.clear(first);
                for (int k = 0; k < size; k++) {
                    int x = root[queue[k]] % width, y = root[queue[k]] / width;
                    for (int n = left.nextSetBit(0); n >= 0; n = left.nextSetBit(n + 1))
                        if (Math.hypot((root[n] % width - x) * east[y], (root[n] / width - y) * north) <= ROOT + 1.5 * north) { left.clear(n); queue[size++] = n; }
                }
            }
            return places;
        }

        private boolean reads(int x, int y) { return Math.floorMod(left + x, EVERY) == 0 && Math.floorMod(top + y, EVERY) == 0; }

        private double metres(int x, int y) {
            int size = TerrariumTileSource.TILE_SIZE;
            long side = (long) size << LEVEL_ZOOM;
            long gx = Math.floorMod((long) Math.floor((longitude(left + x) + 180) / 360 * side), side), gy = Math.clamp((long) Math.floor(RoadMap.row(latitude(top + y)) * side), 0, side - 1);
            return tiles.tile(LEVEL_ZOOM, (int) (gx / size), (int) (gy / size))[(int) (gy % size) * size + (int) (gx % size)];
        }
    }
}
