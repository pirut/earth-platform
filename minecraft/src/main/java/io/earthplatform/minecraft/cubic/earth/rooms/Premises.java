package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nullable;

/**
 * What the planner is told about a building that is no home. Immutable. Arrays hold one entry for each column of the box, row by row, and are
 * never written to.
 *
 * @param minX    the box, which holds the outer walls too
 * @param tiers   what each column is on a storey, as in {@link HomeShape}: towers that step back have less room further up. The last one is the narrowest
 * @param tier    which of them each storey has
 * @param glass   one bit for each of them where a wall is a window
 * @param heights blocks from one floor to the next, the last one up to the lid over the rooms
 * @param uses    what each storey is for
 * @param frame   the building's own axes: a unit direction along it, the middle in both directions and half its length and width
 * @param shafts  its stairwells, the one people come in by first
 * @param tops    for each of them the height it goes up to over the lowest floor, where another part of the building goes on, or 0
 * @param below   blocks from the last floor of the part under this one, or 0 if it stands on the ground
 * @param ways    the blocks inside the front door and before doors to other parts of the building, on the ground floor; empty if this one has no front door
 */
public record Premises(int minX, int minZ, int width, int depth, long seed, byte[][] tiers, int[] tier, int[] glass, int[] heights, Use[] uses, Frame frame,
                       List<Shaft> shafts, int[] tops, int below, List<Way> ways, boolean lifts) {
    /** What a storey is for. */
    public enum Use {
        /** A corridor with homes behind doors. */
        FLATS,
        /** Desks, meeting rooms and a kitchenette. */
        OFFICES,
        /** The ground floor of flats or offices with a desk to report to. */
        LOBBY,
        /** A shop with a bit of everything. */
        SHOP,
        RESTAURANT, FAST_FOOD, CAFE, BAR, BAKERY,
        CLOTHES, GROCER, SALON, BANK, CHEMIST, BOOKS, HARDWARE,
        /** A corridor with hotel rooms, each with a bath. */
        ROOMS,
        CLASSROOMS,
        /** A corridor with beds for the sick in rows. */
        WARDS,
        /** Rooms to see a doctor in. */
        SURGERY,
        /** One high room for sports. */
        GYM,
        LIBRARY, MUSEUM,
        /** Seats in rows that look at a stage. */
        STAGE,
        /** One high room with racks. */
        STORE,
        /** One high room with benches. */
        CHURCH,
        /** Tables, chairs and seats, for whatever the map calls it. */
        COMMON;

        /** Whether people sit there in the evening, under lanterns. All others have plain lamps in the ceiling. */
        public boolean cosy() { return this == RESTAURANT || this == CAFE || this == BAR || this == CHURCH; }
    }

    /**
     * A block inside a door.
     *
     * @param out     the way that door looks: for the front door out of the building, for one to another part into this one
     * @param through how many blocks of this part's own wall the way from another part's door leads through
     * @param up      whether the floor behind that door is a block higher, so there is a step
     */
    public record Way(int x, int z, Side out, int through, boolean up) { }

    /** Whether the way to another part leads through a wall block of the ground floor at some height. */
    boolean opened(int x, int above, int z) {
        for (Way way : ways) {
            int h = above - (way.up ? 1 : 0);
            if (h < 1 || h > 2) continue;
            for (int k = 1; k <= way.through; k++) if (x == way.x - k * way.out.dx && z == way.z - k * way.out.dz) return true;
        }
        return false;
    }

    public record Frame(double ax, double az, double mid, double across, double reach, double depth) {
        double u(int x, int z) { return ax * (x + .5) + az * (z + .5) - mid; }
        double v(int x, int z) { return ax * (z + .5) - az * (x + .5) - across; }
    }

    /** What it costs a place for stairs to cut a floor in two, more than any that does not. */
    private static final double CUT = 1000;

    /** The storey from which a stairwell's last round leads up to where it ends. */
    int last(int shaft) { return tops[shaft] == 0 ? heights.length - 1 : Math.min(tops[shaft] / 4 - 1, heights.length - 1); }

    int index(int x, int z) { return x < minX || z < minZ || x - minX >= width || z - minZ >= depth ? -1 : (z - minZ) * width + x - minX; }
    byte[] cells(int floor) { return tiers[tier[floor]]; }

    /** Whether the ceiling over a column is the floor of a room, where a lamp can lie in it. */
    boolean roomOver(int floor, int i) {
        if (floor + 1 >= heights.length || cells(floor + 1)[i] != HomeShape.INSIDE || cells(floor)[i] != HomeShape.INSIDE) return false;
        for (int s = 0; s < shafts.size(); s++) if (last(s) > floor) for (int k = 0; k < Shaft.CELLS; k++) if (index(shafts.get(s).cellX(k), shafts.get(s).cellZ(k)) == i) return false;
        return true;
    }

    /** Whether a stairwell fits: all of it inside, with room to step out on at least one side of its front. */
    public static boolean fits(byte[] cells, int minX, int minZ, int width, int depth, Shaft shaft) {
        int free = 0;
        for (int k = 0; k < Shaft.CELLS; k++) if (!inside(cells, minX, minZ, width, depth, shaft.cellX(k), shaft.cellZ(k))) return false;
        for (int k = 0; k < 2; k++) if (inside(cells, minX, minZ, width, depth, shaft.frontX(k), shaft.frontZ(k))) free++;
        return free == 2;
    }

    private static boolean inside(byte[] cells, int minX, int minZ, int width, int depth, int x, int z) {
        return x >= minX && z >= minZ && x - minX < width && z - minZ < depth && cells[(z - minZ) * width + x - minX] == HomeShape.INSIDE;
    }

    /**
     * The best place for a stairwell of its own, or null. It lies beside the middle line, near the middle, and leaves the narrow buildings one side
     * free. If it can be, it does not cut a floor in two and is not in the way of a door.
     *
     * @param cells  the highest storey
     * @param ground the lowest one
     * @param doors  blocks at doors, x and z in turn
     * @param entry  whether the first of them is inside its own front door
     */
    @Nullable public static Shaft place(byte[] cells, byte[] ground, int minX, int minZ, int width, int depth, Frame frame, int[] doors, boolean entry) {
        double line = line(frame);
        Shaft best = null;
        double least = Double.MAX_VALUE;
        // In case the best one parts the stairs from the door.
        List<Place> places = new ArrayList<>();
        for (int z = minZ; z < minZ + depth; z++) for (int x = minX; x < minX + width; x++) {
            if (cells[(z - minZ) * width + x - minX] != HomeShape.INSIDE) continue;
            double from = 1.2 * Math.abs(frame.u(x, z)) + 3 * Math.abs(frame.v(x, z) - line);
            if (least < CUT && from - 12 > least) continue;
            for (Side into : Side.values()) for (int turn = 0; turn < 2; turn++) {
                Shaft shaft = new Shaft(x, z, into, turn == 1);
                double u = (frame.u(shaft.frontX(0), shaft.frontZ(0)) + frame.u(shaft.frontX(1), shaft.frontZ(1))) / 2;
                double v = (frame.v(shaft.frontX(0), shaft.frontZ(0)) + frame.v(shaft.frontX(1), shaft.frontZ(1))) / 2;
                double cost = 1.2 * Math.abs(u) + 3 * Math.abs(v - line) + 5 * Math.abs(into.dx * frame.ax + into.dz * frame.az) + (turn == 1 ? .01 : 0) + .001 * into.ordinal();
                if (least < CUT && cost >= least || !fits(cells, minX, minZ, width, depth, shaft) || ground != cells && !fits(ground, minX, minZ, width, depth, shaft)) continue;
                for (int k = 0; k < doors.length; k += 2) if (shaft.near(doors[k], doors[k + 1])) cost += CUT;
                cost += CUT * cuts(cells, minX, minZ, width, depth, shaft) + (ground == cells ? 0 : CUT * cuts(ground, minX, minZ, width, depth, shaft));
                places.add(new Place(shaft, cost));
                if (cost < least) {
                    least = cost;
                    best = shaft;
                }
            }
        }
        if (least < CUT) return best;
        places.sort(Comparator.comparingDouble(Place::cost));
        // Not every one, as that would take long.
        int looks = Math.clamp(2_000_000 / cells.length, 40, 400), step = Math.max(1, places.size() / looks);
        int all = count(ground) + count(cells), most = -1;
        for (int k = 0; k < places.size(); k += step) {
            Place place = places.get(k);
            int start = entry && doors.length > 0 ? (doors[1] - minZ) * width + doors[0] - minX : -1;
            int got = reached(ground, minX, minZ, width, place.shaft, start);
            if (got > 0) got += ground == cells ? got : reached(cells, minX, minZ, width, place.shaft, -1);
            if (got <= most) continue;
            most = got;
            best = place.shaft;
            // Forty blocks are the stairwell itself.
            if (got > all * .9 - 80) break;
        }
        // Stairs nobody can get to are worse than none.
        return most == 0 ? null : best;
    }

    private record Place(Shaft shaft, double cost) { }

    private static int count(byte[] cells) {
        int count = 0;
        for (byte cell : cells) if (cell == HomeShape.INSIDE) count++;
        return count;
    }

    /**
     * How many of some places can be walked to once the walls of some stairwells stand, or -1 if that cuts off a stairwell itself.
     *
     * @param from   a block to start from as an index, or -1 for the way in to the first stairwell
     * @param places more such blocks
     */
    public static int joined(byte[] cells, int minX, int minZ, int width, int depth, List<Shaft> shafts, int from, int... places) {
        boolean[] seen = new boolean[cells.length];
        for (int i = 0; i < cells.length; i++) seen[i] = cells[i] != HomeShape.INSIDE;
        for (Shaft shaft : shafts) for (int along = 0; along <= 4; along++) for (int across = -1; across <= 2; across++) {
            int px = shaft.x() + along * shaft.into().dx + across * shaft.side().dx - minX, pz = shaft.z() + along * shaft.into().dz + across * shaft.side().dz - minZ;
            if (px >= 0 && pz >= 0 && px < width && pz < depth) seen[pz * width + px] = true;
        }
        boolean[] shut = seen.clone();
        if (from < 0) from = (shafts.getFirst().frontZ(0) - minZ) * width + shafts.getFirst().frontX(0) - minX;
        if (shut[from]) return -1;
        int[] queue = new int[cells.length];
        int count = 0, got = 0;
        queue[count++] = from;
        seen[from] = true;
        for (int head = 0; head < count; head++) for (int step : new int[]{-width, 1, width, -1}) {
            int next = queue[head] + step;
            if (next < 0 || next >= cells.length || seen[next]) continue;
            seen[next] = true;
            queue[count++] = next;
        }
        for (Shaft shaft : shafts) for (int k = 0; k < 2; k++) {
            int front = (shaft.frontZ(k) - minZ) * width + shaft.frontX(k) - minX;
            if (shut[front] || !seen[front]) return -1;
        }
        for (int place : places) if (!shut[place] && seen[place]) got++;
        return got;
    }

    /** How many blocks of a storey can be walked to from a stairwell on it, or 0 if a door is not among them. */
    private static int reached(byte[] cells, int minX, int minZ, int width, Shaft shaft, int door) {
        boolean[] seen = new boolean[cells.length];
        int[] queue = new int[cells.length];
        int count = 0;
        for (int k = 0; k < 2; k++) {
            queue[count] = (shaft.frontZ(k) - minZ) * width + shaft.frontX(k) - minX;
            seen[queue[count++]] = true;
        }
        for (int head = 0; head < count; head++) for (int step : new int[]{-width, 1, width, -1}) {
            int next = queue[head] + step;
            if (next < 0 || next >= cells.length || seen[next] || cells[next] != HomeShape.INSIDE || shaft.walled(minX + next % width, minZ + next / width)) continue;
            seen[next] = true;
            queue[count++] = next;
        }
        return door >= 0 && !seen[door] ? 0 : count;
    }

    /** Into how many pieces more than one the free blocks round a stairwell and its walls fall. */
    private static int cuts(byte[] cells, int minX, int minZ, int width, int depth, Shaft shaft) {
        int runs = 0;
        boolean first = false, last = false;
        for (int k = 0; k < 22; k++) {
            // Round a box five blocks long and four wide.
            int along = k < 7 ? k - 1 : k < 12 ? 5 : k < 18 ? 16 - k : -1, across = k < 7 ? -2 : k < 12 ? k - 8 : k < 18 ? 3 : 20 - k;
            boolean free = inside(cells, minX, minZ, width, depth, shaft.x() + along * shaft.into().dx + across * shaft.side().dx, shaft.z() + along * shaft.into().dz + across * shaft.side().dz);
            if (k == 0) first = free;
            else if (free && !last) runs++;
            last = free;
        }
        if (first && !last) runs++;
        return Math.max(0, runs - 1);
    }

    /** How far from the middle line the corridor runs: in it, or along one side where there is no room for flats on both. */
    static double line(Frame frame) {
        double wide = 2 * frame.depth - 2;
        return wide >= 13 || wide < 8 ? 0 : 2.5 - frame.depth;
    }
}
