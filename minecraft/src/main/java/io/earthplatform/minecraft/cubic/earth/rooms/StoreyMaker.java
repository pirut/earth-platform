package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import javax.annotation.Nullable;

/**
 * Plans one storey of a building that is no home. Walls and stairwells come first, then a corridor with flats or an open floor, then furniture, and
 * lamps last. Furniture only goes where the free blocks round it stay joined to each other, so every free block can still be walked to.
 */
final class StoreyMaker {
    /** Blocks of a storey that are written down, the floor included. Higher up walls go on and the rest is air. */
    static final int LAYERS = 5;
    /** What a column is. Flats are numbered from one over {@link #FLATS}. */
    static final short OUTSIDE = 0, OPEN = 1, WALLS = 2, SHAFT = 3, SOLID = 4, FLATS = 8;
    /** The smallest flat with its walls, the largest one that small pieces are added to, and how long and deep they are mostly. */
    private static final int LEAST = 34, MOST = 230;
    private static final double LONG = 10.5, DEEP = 27;
    /** How many blocks away a lamp still leaves a floor well lit. */
    private static final int SHINES = 8;

    private final Premises p;
    private final int floor, plan, height;
    final int width, size, layers;
    final int[] step;
    private final byte[] in;
    final short[] cells, label;
    /** Where people can walk, and where nothing may be put all the same. */
    final boolean[] free, keep;
    /** Where each block belongs to one of several rooms, the room, and the one that is being furnished. */
    @Nullable short[] rooms;
    int room;
    final Dice dice;
    private final int[] queue;
    /** The stairwells of this storey, and the blocks inside its doors. */
    private final List<Shaft> shafts = new ArrayList<>();
    private int[] ways = {};
    int access = -1, flats;
    /** Where the button of the lift can be, and the way the lift looks. */
    private int[] calls = {};
    private Side caller;
    /** How this storey is divided if its rooms are no flats, or null if they are, or if it is not divided. */
    @Nullable private Chambers.Sizes sizes;
    /** The walls of flats with their doors in them, and the blocks before those, where a torch would be in the way. */
    private boolean[] hung = {};

    StoreyMaker(Premises premises, int floor, int plan) {
        p = premises;
        this.floor = floor;
        this.plan = plan;
        width = p.width();
        size = width * p.depth();
        height = p.heights()[floor];
        layers = Math.min(height, LAYERS);
        step = new int[]{-width, 1, width, -1};
        in = p.cells(floor);
        cells = new short[size * layers];
        label = new short[size];
        free = new boolean[size];
        keep = new boolean[size];
        queue = new int[size];
        dice = new Dice(p.seed() + plan * 0x5851f42d4c957f2dL ^ 0x53746f72657973L);
    }

    /** The space, the walls of the stairwells and the way in. */
    private void begin() {
        for (int i = 0; i < size; i++) if (in[i] == HomeShape.INSIDE) label[i] = OPEN;
        for (int k = 0; k < p.shafts().size(); k++) if (p.last(k) >= floor) shafts.add(p.shafts().get(k));
        for (Shaft shaft : shafts) stairwell(shaft);
        if (floor == 0) ways = p.ways().stream().mapToInt(way -> p.index(way.x(), way.z())).toArray();
        if (ways.length > 0) access = ways[0];
        else if (!shafts.isEmpty()) access = front(shafts.getFirst(), 0);
    }

    /** One hall with nothing but lamps, for a storey that nobody knows how to plan. */
    Storey hall() {
        begin();
        dropCutOff();
        raise();
        clearing();
        lamps();
        return new Storey(p, floor, layers, cells, label, 0, 0);
    }

    Storey make() {
        begin();
        if (p.lifts() && !shafts.isEmpty()) lift(shafts.getFirst());
        dropCutOff();
        int room = 0;
        for (short l : label) if (l == OPEN) room++;
        // A floor of one room or two has none to spare for a corridor.
        // Neither has a narrow wing of a school or a hospital: that is one long classroom or ward.
        if (room >= 90 && (p.uses()[floor] == Premises.Use.ROOMS || p.frame().depth() >= 5.5)) sizes = Chambers.sizes(p.uses()[floor]);
        if (p.uses()[floor] == Premises.Use.FLATS || sizes != null) {
            short[] whole = label.clone();
            divide();
            if (sizes != null && p.uses()[floor] != Premises.Use.ROOMS) {
                int behind = 0;
                for (short l : label) if (l >= FLATS) behind++;
                // So is a floor that would be more corridor than rooms.
                if (2 * behind < room) {
                    System.arraycopy(whole, 0, label, 0, size);
                    flats = 0;
                }
            }
        }
        raise();
        List<Integer> shared = flats == 0 || sizes != null ? List.of() : share();
        clearing();
        for (int i : calls) keep[i] = true;
        // Whoever opens the door of a flat has to get out of it.
        if (flats > 0 && sizes == null) for (int i = 0; i < size; i++) if (free[i] && doors(i)) keep[i] = true;
        // In a shed there is no room for more than a cupboard, whatever it belongs to.
        if (room < 24 && p.uses()[floor] != Premises.Use.CHURCH) common();
        else switch (p.uses()[floor]) {
            case FLATS -> {
                for (int i : shared) for (int k = 0; k < 2; k++) near(i, 0, 5, 3, 3, false, StoreyMaker::seats);
                corridorPieces();
            }
            case OFFICES -> offices();
            case LOBBY -> lobby();
            case SHOP -> shop();
            case STORE -> store();
            case CHURCH -> church(lengthwise(), false, 0, 3, StoreyMaker::altar, Furniture.CHAIR);
            case STAGE -> { if (!theatre()) common(); }
            case COMMON -> common();
            case ROOMS, CLASSROOMS, WARDS, SURGERY -> new Chambers(this).make(p.uses()[floor]);
            default -> new Fittings(this).make(p.uses()[floor]);
        }
        long seed = p.seed() ^ Dice.mix(plan + 1);
        if (flats > 0 && height <= 3) {
            Storey low = new Storey(p, floor, layers, cells, label, flats, seed);
            hung = new boolean[size];
            for (int flat = 1; flat <= flats; flat++) if (low.has(flat)) {
                HomePlan door = HomePlanner.door(low.shape(flat));
                int i = door.out() == null ? -1 : p.index(door.outX() - door.out().dx, door.outZ() - door.out().dz);
                if (i >= 0) hung[i] = hung[p.index(door.outX(), door.outZ())] = true;
            }
        }
        button(seed);
        lamps();
        return new Storey(p, floor, layers, cells, label, flats, seed);
    }

    /** Puts up the walls. Lift doors are there already. */
    private void raise() {
        for (int i = 0; i < size; i++) {
            if (label[i] == OUTSIDE || label[i] == SHAFT) continue;
            boolean wall = label[i] == WALLS || label[i] == SOLID || label[i] >= FLATS && walled(i);
            for (int h = 1; h < layers; h++) if (HomeCell.element(cells[h * size + i]) != Element.FURNITURE) cells[h * size + i] = wall ? HomeCell.WALL : HomeCell.AIR;
            free[i] = label[i] == OPEN;
        }
        for (int k = 0; k < ways.length; k++) {
            Premises.Way way = p.ways().get(k);
            if (way.up() && label[ways[k]] == OPEN) cells[size + ways[k]] = HomeCell.stair(way.out().opposite());
        }
    }

    /**
     * Turns flats that nobody could live in, for want of a place for their door or a decent room, into a hall for all. Gives a block of each. A
     * piece of corridor that nothing but such a flat led to is filled, and then a flat behind that has no door either.
     */
    private List<Integer> share() {
        List<Integer> shared = new ArrayList<>();
        boolean[] known = new boolean[flats + 1];
        // Each round takes a flat at least, and mostly one is enough.
        for (;;) {
            if (dropCutOff()) raise();
            Storey trial = new Storey(p, floor, layers, cells, label, flats, 0);
            boolean[] bad = new boolean[flats + 1];
            boolean any = false;
            for (int flat = 1; flat <= flats; flat++) if (!known[flat] && !HomePlanner.suits(trial.shape(flat))) any = bad[flat] = true;
            if (!any) break;
            for (int i = 0; i < size; i++) if (label[i] > FLATS && bad[label[i] - FLATS]) {
                if (!known[label[i] - FLATS]) shared.add(i);
                known[label[i] - FLATS] = true;
                label[i] = OPEN;
            }
            raise();
        }
        shared.removeIf(i -> !free[i]);
        return shared;
    }

    // Walls and ways ------------------------------------------------------------------------------------------------------------------------

    private int front(Shaft shaft, int k) { return p.index(shaft.frontX(k), shaft.frontZ(k)); }

    private void stairwell(Shaft shaft) {
        for (int k = 0; k < Shaft.CELLS; k++) label[p.index(shaft.cellX(k), shaft.cellZ(k))] = SHAFT;
        for (int k = 0; k < Shaft.CELLS; k++) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int i = p.index(shaft.cellX(k) + dx, shaft.cellZ(k) + dz);
            if (label[i] == OPEN && i != front(shaft, 0) && i != front(shaft, 1)) label[i] = WALLS;
        }
        // The corners beside the way in stay free: only what is next to a flight has to be closed.
        for (int side = -1; side <= 2; side += 3) {
            int i = p.index(shaft.frontX(side), shaft.frontZ(side));
            if (label[i] == WALLS) label[i] = OPEN;
        }
    }

    /** Lift doors beside the stairs, with nothing behind them, but not in front of a door or of other stairs. */
    private void lift(Shaft shaft) {
        boolean[] needed = new boolean[size];
        for (int way : ways) around(way, 1, needed);
        for (int k = 1; k < shafts.size(); k++) for (int front = 0; front < 2; front++) around(front(shafts.get(k), front), 1, needed);
        boolean[] before = walked();
        for (int first = 3; first >= -3; first -= 6) {
            int outer = first > 0 ? first + 2 : first - 1;
            boolean fits = true;
            for (int across = Math.min(first, outer); across <= Math.max(first + 1, outer) && fits; across++) for (int along = -1; along <= 2 && fits; along++)
                fits = label[at(shaft, along, across)] == OPEN && !(along >= 0 && needed[at(shaft, along, across)]);
            if (!fits || !whole(shaft, Math.min(first, outer), Math.max(first + 1, outer))) continue;
            for (int across = Math.min(first, outer); across <= Math.max(first + 1, outer); across++) for (int along = 0; along <= 2; along++) label[at(shaft, along, across)] = WALLS;
            // Between the lifts, the stairs and a slanted wall there can be a pocket that nobody gets into any more, and a front door may lead there.
            boolean[] after = walked();
            boolean cut = false;
            for (int i = 0; i < size && !cut; i++) cut = before[i] && !after[i] && label[i] == OPEN;
            if (cut) {
                for (int across = Math.min(first, outer); across <= Math.max(first + 1, outer); across++) for (int along = 0; along <= 2; along++) label[at(shaft, along, across)] = OPEN;
                continue;
            }
            Side out = shaft.into().opposite();
            // Pieces are counted to the right as they look out.
            boolean right = shaft.side() == out.right();
            for (int part = 0; part < 2 * Math.min(3, layers - 1); part++) {
                int across = right == (part % 2 == 0) ? first : first + 1;
                cells[(1 + part / 2) * size + at(shaft, 0, across)] = HomeCell.piece(Furniture.LIFT, out, part);
            }
            calls = new int[]{at(shaft, -1, outer), at(shaft, -1, first > 0 ? first - 1 : first + 2)};
            caller = out;
            return;
        }
    }

    /** The button beside the lift, where there still is a wall when all rooms are laid out, and no door of a flat. */
    private void button(long seed) {
        for (int i : calls) if (free[i] && !doorstep(i, seed) && cells[2 * size + i] == HomeCell.AIR && cells[2 * size + i - caller.dz * width - caller.dx] == HomeCell.WALL) {
            cells[2 * size + i] = HomeCell.piece(Furniture.BUTTON, caller, 0);
            return;
        }
    }

    /** Whether the door of a flat or a room is beside a block of the corridor. */
    private boolean doorstep(int i, long seed) {
        for (int s : step) if (HomeCell.element(cells[size + i + s]) == Element.DOOR) return true;
        if (flats == 0) return false;
        Storey now = new Storey(p, floor, layers, cells, label, flats, seed);
        for (int s : step) if (label[i + s] > FLATS && now.has(label[i + s] - FLATS)) {
            HomePlan door = HomePlanner.door(now.shape(label[i + s] - FLATS));
            if (door.out() != null && p.index(door.outX(), door.outZ()) == i) return true;
        }
        return false;
    }

    /** Whether the free blocks round the lifts and the stairs they stand beside are one piece. */
    private boolean whole(Shaft shaft, int low, int high) {
        low = Math.min(low, -1);
        high = Math.max(high, 2);
        int runs = 0, wide = high - low + 3, round = 2 * wide + 10;
        boolean first = false, last = false;
        for (int k = 0; k < round; k++) {
            // Along the front, down one side, along the back and up the other.
            int along = k < wide ? -1 : k < wide + 5 ? k - wide : k < 2 * wide + 5 ? 5 : 4 - (k - 2 * wide - 5);
            int across = k < wide ? low - 1 + k : k < wide + 5 ? high + 1 : k < 2 * wide + 5 ? high + 1 - (k - wide - 5) : low - 1;
            boolean free = label[at(shaft, along, across)] == OPEN;
            if (k == 0) first = free;
            else if (free && !last) runs++;
            last = free;
        }
        return runs + (first && !last ? 1 : 0) <= 1;
    }

    private int at(Shaft shaft, int along, int across) {
        int x = shaft.x() + along * shaft.into().dx + across * shaft.side().dx, z = shaft.z() + along * shaft.into().dz + across * shaft.side().dz;
        int i = p.index(x, z);
        return i < 0 ? 0 : i;
    }

    /** Fills what nobody can get to. True if there was any. */
    private boolean dropCutOff() {
        boolean[] seen = walked();
        boolean any = false;
        for (int i = 0; i < size; i++) if (label[i] == OPEN && !seen[i]) {
            label[i] = SOLID;
            any = true;
        }
        return any;
    }

    /** Where one can get to on this storey from its way in. */
    private boolean[] walked() {
        boolean[] seen = new boolean[size];
        if (access >= 0 && label[access] == OPEN) flood(access, OPEN, seen);
        return seen;
    }

    private int flood(int from, short of, boolean[] seen) {
        int count = 0;
        queue[count++] = from;
        seen[from] = true;
        for (int head = 0; head < count; head++) for (int s : step) {
            int next = queue[head] + s;
            if (label[next] != of || seen[next]) continue;
            seen[next] = true;
            queue[count++] = next;
        }
        return count;
    }

    /** A corridor along the building and flats on both sides of it, as long as the windows of the front allow. */
    private void divide() {
        Premises.Frame f = p.frame();
        boolean stairs = !shafts.isEmpty();
        int a = stairs ? front(shafts.getFirst(), 0) : access, b = stairs ? front(shafts.getFirst(), 1) : access;
        double length = sizes == null ? LONG : sizes.length(), depth = sizes == null ? DEEP : sizes.depth();
        double at = (u(a) + u(b)) / 2, line = stairs ? (v(a) + v(b)) / 2 : Premises.line(f);
        int strips = Math.max(1, (int) Math.round((2 * f.depth() - 2) / depth)), columns = Math.max(1, (int) Math.round((2 * f.reach() - 2) / length));
        double deep = 2 * f.depth() / strips, wide = 2 * f.reach() / columns;
        int home = Math.clamp((int) Math.floor((line + f.depth()) / deep), 0, strips - 1);
        double from = columns == 1 ? at - 1.6 : Math.min(at - 1.6, -f.reach() + wide - 2), to = columns == 1 ? at + 1.6 : Math.max(at + 1.6, f.reach() - wide + 2);
        for (int i = 0; i < size; i++) {
            if (label[i] != OPEN) continue;
            double u = u(i), v = v(i);
            int strip = Math.clamp((int) Math.floor((v + f.depth()) / deep), 0, strips - 1);
            double middle = strip == home ? line : -f.depth() + (strip + .5) * deep, low = -f.depth() + strip * deep;
            boolean corridor = Math.abs(v - middle) < 1.05 && u > from && u < to || strips > 1 && Math.abs(u - at) < 1.05 && v > -f.depth() + deep / 2 - 1 && v < f.depth() - deep / 2 + 1;
            if (corridor) continue;
            int side = v < middle ? 0 : 1;
            if (middle - low < 5) side = 1;
            else if (low + deep - middle < 5) side = 0;
            label[i] = (short) (1000 + (strip * 2 + side) * columns + Math.clamp((int) Math.floor((u + f.reach()) / wide), 0, columns - 1));
        }
        for (Shaft shaft : shafts) for (int k = 0; k < 2; k++) label[front(shaft, k)] = OPEN;
        label[access] = OPEN;
        if (stairs) join(access, front(shafts.getFirst(), 0));
        for (int k = 1; k < shafts.size(); k++) join(front(shafts.get(k), 0), access);
        for (int k = 1; k < ways.length; k++) if (label[ways[k]] != SOLID) join(ways[k], access);
        // Pieces of the corridor that a courtyard cuts off go to the flats beside them.
        boolean[] seen = new boolean[size];
        flood(access, OPEN, seen);
        for (int i = 0; i < size; i++) if (label[i] == OPEN && !seen[i]) label[i] = 999;
        merge();
    }

    private double u(int i) { return p.frame().u(p.minX() + i % width, p.minZ() + i / width); }
    private double v(int i) { return p.frame().v(p.minX() + i % width, p.minZ() + i / width); }

    /** Makes a way of two blocks between two places, along what is a corridor already where there is one. */
    private void join(int from, int to) {
        if (search(new int[]{from}, 1, to)) for (int k = 0; k < opened; k++) label[open[k]] = OPEN;
    }

    /** What {@link #search} needs, for the next time too: a large floor can ask hundreds of times. */
    private int[] cost, back, open;
    private IntList[] ring;
    /** How many blocks the way it found goes through that are no corridor yet, in {@link #open}. */
    private int opened;

    /** The shortest way from some blocks to another, or if that is -1, to any corridor. Steps through a corridor cost next to nothing, and along an outer wall more, as windows belong to rooms. */
    private boolean search(int[] from, int count, int to) {
        if (cost == null) {
            cost = new int[size];
            back = new int[size];
            open = new int[size];
            // Costs are small, so a ring of buckets does for a queue.
            ring = new IntList[8];
            for (int k = 0; k < ring.length; k++) ring[k] = new IntList();
        }
        Arrays.fill(cost, Integer.MAX_VALUE);
        for (IntList list : ring) list.count = 0;
        for (int k = 0; k < count; k++) {
            cost[from[k]] = 0;
            back[from[k]] = -1;
            ring[0].add(from[k]);
        }
        int end = -1;
        for (int now = 0, empty = 0; end < 0 && empty < ring.length; now++) {
            IntList list = ring[now % ring.length];
            empty = list.count == 0 ? empty + 1 : 0;
            for (int k = 0; k < list.count && end < 0; k++) {
                int at = list.of[k];
                if (cost[at] != now) continue;
                if (to < 0 ? label[at] == OPEN : at == to) { end = at; break; }
                for (int s : step) {
                    int next = at + s;
                    if (label[next] != OPEN && label[next] < FLATS) continue;
                    int more = now + (label[next] == OPEN ? 1 : beside(next) ? 6 : 3);
                    if (more >= cost[next]) continue;
                    cost[next] = more;
                    back[next] = at;
                    ring[more % ring.length].add(next);
                }
            }
            list.count = 0;
        }
        if (end < 0) return false;
        opened = 0;
        // Two blocks wide. What is in it already has no cost any more.
        for (int at = end; at >= 0; at = back[at]) if (label[at] != OPEN && cost[at] >= 0) {
            open(at);
            // The one across the corner only if one gets to it past one of the two beside it.
            boolean way = false;
            for (int s : new int[]{1, width}) {
                if (label[at + s] >= FLATS) open(at + s);
                way |= label[at + s] == OPEN || label[at + s] >= FLATS;
            }
            if (way && label[at + width + 1] >= FLATS) open(at + width + 1);
        }
        return true;
    }

    private void open(int i) {
        if (cost[i] < 0) return;
        cost[i] = -1;
        open[opened++] = i;
    }

    private boolean beside(int i) {
        for (int s : step) if (in[i + s] == HomeShape.OUTER_WALL) return true;
        return false;
    }

    private static final class IntList {
        int[] of = new int[64];
        int count;
        void add(int v) {
            if (count == of.length) of = Arrays.copyOf(of, count * 2);
            of[count++] = v;
        }
    }

    /** The pieces flats are made of while {@link #merge} joins them: what each block belongs to, and what is known of each piece. */
    private final class Pieces {
        final int[] of = new int[size], list = new int[size];
        final int glass = 1 << p.tier()[floor];
        /** The lowest block, and how many blocks, windows and places for a door it has. A piece that is gone has no blocks. */
        int[] first = new int[64], area = new int[64], light = new int[64], ways = new int[64];
        int count;
        private int x0, x1, z0, z1;

        void all() {
            for (int i = 0; i < size; i++) if (label[i] >= FLATS && of[i] == 0) measure(i);
        }

        private void measure(int start) {
            if (++count == first.length) {
                first = Arrays.copyOf(first, count * 2);
                area = Arrays.copyOf(area, count * 2);
                light = Arrays.copyOf(light, count * 2);
                ways = Arrays.copyOf(ways, count * 2);
            }
            int blocks = 0, lowest = start, windows = 0, doors = 0;
            queue[blocks++] = start;
            of[start] = count;
            for (int head = 0; head < blocks; head++) {
                int at = queue[head];
                lowest = Math.min(lowest, at);
                for (int s : step) {
                    int next = at + s;
                    if (label[next] == OPEN && doorway(at, s)) doors++;
                    if (in[next] == HomeShape.OUTER_WALL && (p.glass()[next] & glass) != 0) windows++;
                    if (label[next] != label[start] || of[next] != 0) continue;
                    of[next] = count;
                    queue[blocks++] = next;
                }
            }
            first[count] = lowest;
            area[count] = blocks;
            light[count] = windows;
            ways[count] = doors;
        }

        /** The blocks of a piece in reading order. */
        int[] blocks(int k) {
            int[] found = new int[area[k]];
            int[] left = list;
            int count = 0;
            left[count++] = first[k];
            of[first[k]] = 0;
            for (int head = 0; head < count; head++) for (int s : step) if (of[left[head] + s] == k) {
                of[left[head] + s] = 0;
                left[count++] = left[head] + s;
            }
            System.arraycopy(left, 0, found, 0, count);
            for (int i : found) of[i] = k;
            Arrays.sort(found);
            return found;
        }

        /** Gives all blocks of a piece another label, that of the piece {@code into} or, if that is 0, one that is no flat. Only what is near is looked at again. */
        void change(int k, int[] mine, int into, short to) {
            round(mine, mine.length);
            doors(-1);
            for (int i : mine) {
                label[i] = to;
                of[i] = into;
            }
            if (into > 0) {
                add(k, into);
                // It can lie between two pieces of the same flat.
                for (int i : mine) for (int s : step) {
                    int other = of[i + s];
                    if (other == 0 || other == into || label[i + s] != to) continue;
                    for (int j : blocks(other)) of[j] = into;
                    add(other, into);
                }
            }
            area[k] = 0;
            doors(1);
        }

        /** Opens the way that {@link #search} found. The pieces it goes through are measured again, as they may fall apart; of others only the doors can change. */
        void dig() {
            round(open, opened);
            doors(-1);
            int blocks = 0;
            for (int n = 0; n < opened; n++) {
                int k = of[open[n]];
                if (k == 0 || area[k] == 0) continue;
                // All of it, to start from.
                int from = blocks;
                list[blocks++] = first[k];
                of[first[k]] = 0;
                for (int head = from; head < blocks; head++) for (int s : step) if (of[list[head] + s] == k) {
                    of[list[head] + s] = 0;
                    list[blocks++] = list[head] + s;
                }
                area[k] = 0;
            }
            for (int n = 0; n < opened; n++) label[open[n]] = OPEN;
            // Those cut up are no pieces at the moment, and get their doors counted with the rest.
            doors(1);
            for (int n = 0; n < blocks; n++) if (label[list[n]] >= FLATS && of[list[n]] == 0) measure(list[n]);
        }

        /** Sets the box in which doors can change with some blocks. */
        private void round(int[] blocks, int count) {
            x0 = width;
            z0 = size;
            x1 = z1 = 0;
            for (int n = 0; n < count; n++) {
                x0 = Math.min(x0, blocks[n] % width);
                x1 = Math.max(x1, blocks[n] % width);
                z0 = Math.min(z0, blocks[n] / width);
                z1 = Math.max(z1, blocks[n] / width);
            }
            // A door looks five blocks into a flat, and what is wall there hangs on the blocks beside.
            x0 = Math.max(0, x0 - 6);
            x1 = Math.min(width - 1, x1 + 6);
            z0 = Math.max(0, z0 - 6);
            z1 = Math.min(size / width - 1, z1 + 6);
        }

        private void add(int k, int into) {
            first[into] = Math.min(first[into], first[k]);
            area[into] += area[k];
            light[into] += light[k];
            ways[into] += ways[k];
            area[k] = 0;
        }

        private void doors(int more) {
            for (int z = z0; z <= z1; z++) for (int i = z * width + x0; i <= z * width + x1; i++) if (of[i] != 0)
                for (int s : step) if (label[i + s] == OPEN && doorway(i, s)) ways[of[i]] += more;
        }
    }

    /** Joins what is too small for a flat, has no window or no way in to the flat beside it, digs ways to the rest, and numbers the flats. */
    private void merge() {
        int least = sizes == null ? LEAST : sizes.least(), largest = sizes == null ? MOST : sizes.most();
        boolean window = sizes == null || sizes.window();
        Pieces pieces = new Pieces();
        pieces.all();
        int[] piece = pieces.of;
        // Rooms without a window that are better than none.
        BitSet dark = new BitSet();
        // Each round leaves one piece or some blocks of flats less, so it comes to an end.
        for (;;) {
            int own = 0;
            // The smallest first, so that two halves of a flat find each other.
            for (int k = 1; k <= pieces.count; k++) {
                int area = pieces.area[k];
                if (area == 0 || area >= least && (!window || pieces.light[k] > 0 || dark.get(k)) && pieces.ways[k] > 0) continue;
                if (own == 0 || area < pieces.area[own] || area == pieces.area[own] && pieces.first[k] < pieces.first[own]) own = k;
            }
            if (own == 0) break;
            int badArea = pieces.area[own];
            boolean badWay = pieces.ways[own] > 0, badGlass = !window || pieces.light[own] > 0, digs = badArea >= least && (sizes == null ? badGlass : !badWay);
            int[] mine = pieces.blocks(own), border = new int[pieces.count + 1];
            // The piece beside it with the longest border.
            for (int i : mine) for (int s : step) border[piece[i + s]]++;
            border[own] = 0;
            int best = 0;
            for (int k = 1; k <= pieces.count; k++) if (border[k] > 2 && pieces.area[k] + badArea <= largest
                    && (best == 0 || border[k] > border[best] || border[k] == border[best] && pieces.first[k] < pieces.first[best])) best = k;
            if (best > 0 && !(digs && badArea > 60)) {
                pieces.change(own, mine, best, label[pieces.first[best]]);
                continue;
            }
            if (digs) {
                if (search(mine, badArea, -1)) {
                    pieces.dig();
                    continue;
                }
            }
            if (sizes != null && badArea >= least && badWay) {
                dark.set(own);
                continue;
            }
            // What lies between a corridor and another flat stays free, as it may be the only way to that.
            boolean corridor = false, between = false;
            for (int i : mine) for (int s : step) corridor |= label[i + s] == OPEN;
            for (int k = 1; k < border.length; k++) between |= border[k] > 0;
            pieces.change(own, mine, 0, badWay && (badGlass || badArea > 3) || corridor && between ? OPEN : SOLID);
        }
        // Numbered in reading order.
        Arrays.fill(piece, 0);
        for (int i = 0; i < size; i++) if (label[i] >= FLATS && piece[i] == 0) {
            int count = 0;
            queue[count++] = i;
            piece[i] = ++flats;
            for (int head = 0; head < count; head++) for (int s : step) if (piece[queue[head] + s] == 0 && label[queue[head] + s] == label[i]) {
                piece[queue[head] + s] = flats;
                queue[count++] = queue[head] + s;
            }
        }
        for (int i = 0; i < size; i++) if (piece[i] > 0) label[i] = (short) (FLATS + piece[i]);
    }

    /** Whether a door can lead from a flat to a corridor beside one of its blocks, with a room behind its wall. */
    private boolean doorway(int i, int out) {
        for (int k = 1, at = i - out; k < 5 && label[at] == label[i]; k++, at -= out) if (!walled(at)) return true;
        return false;
    }

    /** Whether a block of a flat is its wall: beside a corridor on every side, beside another flat on two, so walls are one block thick. */
    private boolean walled(int i) {
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) if (label[i + dz * width + dx] == OPEN) return true;
        return other(i, i + 1) || other(i, i + width) || other(i, i + width + 1);
    }

    private boolean other(int i, int next) { return label[next] >= FLATS && label[next] != label[i]; }

    // Furniture -----------------------------------------------------------------------------------------------------------------------------

    /** Keeps the ways in clear. */
    private void clearing() {
        for (int k = 0; k < ways.length; k++) clear(ways[k], k == 0 ? 2 : 1);
        for (Shaft shaft : shafts) for (int k = 0; k < 2; k++) clear(front(shaft, k), 1);
    }

    void clear(int i, int around) { around(i, around, keep); }

    private void around(int i, int far, boolean[] marked) {
        for (int dz = -far; dz <= far; dz++) for (int dx = -far; dx <= far; dx++) {
            int next = i + dz * width + dx;
            if (next >= 0 && next < size) marked[next] = true;
        }
    }

    int area() {
        int count = 0;
        for (boolean f : free) if (f) count++;
        return count;
    }

    /**
     * Whether something can stand in a box of blocks: all of them free, and the free ones round it in one piece, so that nobody is
     * shut in or kept out.
     */
    private boolean fits(int x, int z, int w, int d) {
        if (x < 1 || z < 1 || x + w >= width || z + d >= p.depth()) return false;
        for (int dz = 0; dz < d; dz++) for (int dx = 0; dx < w; dx++) {
            int i = (z + dz) * width + x + dx;
            if (!free[i] || keep[i] || rooms != null && rooms[i] != room) return false;
        }
        int runs = 0, first = -1;
        boolean last = false;
        for (int k = 0, round = 2 * (w + d) + 4; k < round; k++) {
            int dx, dz;
            if (k < w + 1) { dx = k - 1; dz = -1; }
            else if (k < w + d + 2) { dx = w; dz = k - w - 2; }
            else if (k < 2 * w + d + 3) { dx = 2 * w + d + 2 - k; dz = d; }
            else { dx = -1; dz = 2 * w + 2 * d + 3 - k; }
            boolean open = free[(z + dz) * width + x + dx];
            if (first < 0) first = open ? 1 : 0;
            else if (open && !last) runs++;
            last = open;
        }
        // It ends where it began.
        return first == 1 ? runs == 0 || runs == 1 && last : runs == 1;
    }

    /** Puts a piece down with part 0 in a block. */
    private void piece(Furniture kind, int x, int z, int lift, Side facing) {
        for (int part = 0; part < kind.parts(); part++) {
            int i = (z + kind.partZ(facing, part)) * width + x + kind.partX(facing, part), h = 1 + lift + kind.partY(part);
            if (h < layers) cells[h * size + i] = HomeCell.piece(kind, facing, part);
            if (!kind.walkable() && !kind.thin()) free[i] = false;
            // People can stand where bars hang down to the floor, but nothing else can.
            if (kind.thin() && lift == 0) keep[i] = true;
        }
    }

    /** A group of furniture in a box of its own, drawn as seen from the side it faces: x from the left, z from the back. */
    interface Group { void put(Spot spot); }
    final class Spot {
        final int x, z;
        final Side facing;
        final int wide, deep;
        Spot(int x, int z, Side facing, int wide, int deep) { this.x = x; this.z = z; this.facing = facing; this.wide = wide; this.deep = deep; }
        void put(Furniture kind, int across, int out, int lift, Side turned) {
            // Turned is told as if the group faced south, where east lies to the left of somebody who looks out of it.
            int i = at(across, out);
            piece(kind, i % width, i / width, lift, Side.of(turned.ordinal() + facing.ordinal() + 2));
        }
        void keep(int across, int out) { keep[at(across, out)] = true; }
        void wall(int across, int out) {
            int i = at(across, out);
            for (int h = 1; h < layers; h++) cells[h * size + i] = HomeCell.WALL;
            free[i] = false;
        }
        /** A door that leads in from the front. */
        void door(int across, int out) {
            int i = at(across, out);
            wall(across, out);
            for (int h = 1; h <= 2; h++) cells[h * size + i] = HomeCell.door(facing.opposite(), h == 2, false, false);
            free[i] = true;
            clear(i, 1);
        }
        private int at(int across, int out) {
            return switch (facing) {
                case SOUTH -> (z + out) * width + x + across;
                case NORTH -> (z + deep - 1 - out) * width + x + wide - 1 - across;
                case EAST -> (z + wide - 1 - across) * width + x + out;
                default -> (z + across) * width + x + deep - 1 - out;
            };
        }
    }

    boolean place(int x, int z, Side facing, int wide, int deep, Group group) {
        boolean turned = facing == Side.EAST || facing == Side.WEST;
        int w = turned ? deep : wide, d = turned ? wide : deep;
        if (!fits(x, z, w, d)) return false;
        group.put(new Spot(x, z, facing, wide, deep));
        if (w == 1 || d == 1 || reached(x, z, w, d)) return true;
        // Against a wall a place behind a counter could be shut in. All blocks of the box were free, so taking it back is simple.
        for (int dz = 0; dz < d; dz++) for (int dx = 0; dx < w; dx++) {
            int i = (z + dz) * width + x + dx;
            free[i] = true;
            for (int h = 1; h < layers; h++) cells[h * size + i] = HomeCell.AIR;
        }
        return false;
    }

    /** Whether all that is still free in a box can be walked to from round it. */
    private boolean reached(int x, int z, int w, int d) {
        long todo = 0, seen = 0;
        for (int dz = 0; dz < d; dz++) for (int dx = 0; dx < w; dx++) {
            int i = (z + dz) * width + x + dx;
            if (!free[i]) continue;
            long bit = 1L << dz * w + dx;
            todo |= bit;
            if (dx == 0 && free[i - 1] || dx == w - 1 && free[i + 1] || dz == 0 && free[i - width] || dz == d - 1 && free[i + width]) seen |= bit;
        }
        long west = 0;
        for (int dz = 0; dz < d; dz++) west |= 1L << dz * w;
        for (long last = 0; seen != last; ) {
            last = seen;
            seen |= (seen << w | seen >>> w | (seen & ~(west >>> 1 | 1L << d * w - 1)) << 1 | (seen & ~west) >>> 1) & todo;
        }
        return seen == todo;
    }

    /** Fills the floor with rows of a group, as close as they fit with a way between them. */
    int rows(Side facing, int wide, int deep, int between, int gap, Group group) {
        boolean turned = facing == Side.EAST || facing == Side.WEST;
        int lines = turned ? width : p.depth(), along = turned ? p.depth() : width, count = 0;
        for (int line = 2; line < lines; line += deep + between) for (int k = 1; k < along; k++)
            if (turned ? place(line, k, facing, wide, deep, group) : place(k, line, facing, wide, deep, group)) {
                count++;
                k += wide + gap - 1;
            }
        return count;
    }

    /** Puts a group as near to a block as it fits, but no closer than told, or nowhere. With a back it has to stand at a wall. */
    boolean near(int to, int least, int most, int wide, int deep, boolean back, Group group) { return near(to, least, most, wide, deep, back, null, group); }

    /** The same, facing one way only if one is given. */
    boolean near(int to, int least, int most, int wide, int deep, boolean back, @Nullable Side only, Group group) {
        int tx = to % width, tz = to / width;
        // No further than the floor goes, and only along the ring of blocks that far away.
        int end = Math.min(most, Math.max(Math.max(tx, width - tx), Math.max(tz, p.depth() - tz)) + Math.max(wide, deep));
        for (int far = least; far <= end; far++) for (int dz = -far; dz <= far; dz++) for (int dx = -far; dx <= far; dx += Math.abs(dz) == far ? 1 : 2 * far) {
            for (Side facing : Side.values()) {
                if (only != null && facing != only) continue;
                boolean turned = facing == Side.EAST || facing == Side.WEST;
                int w = turned ? deep : wide, d = turned ? wide : deep, x = tx + dx - w / 2, z = tz + dz - d / 2;
                if (x < 1 || z < 1 || x + w >= width || z + d >= p.depth() || back && !walls(x, z, w, d, facing, false)) continue;
                if (place(x, z, facing, wide, deep, group)) return true;
            }
        }
        return false;
    }

    /** Whether a box has a wall at its back, without windows unless those do no harm. */
    boolean walls(int x, int z, int w, int d, Side facing, boolean windows) {
        int bx = facing == Side.EAST ? x - 1 : facing == Side.WEST ? x + w : x, bz = facing == Side.SOUTH ? z - 1 : facing == Side.NORTH ? z + d : z;
        boolean along = facing == Side.NORTH || facing == Side.SOUTH;
        for (int k = 0; k < (along ? w : d); k++) {
            int i = along ? bz * width + bx + k : (bz + k) * width + bx;
            if (free[i] || cells[size + i] != HomeCell.WALL && in[i] != HomeShape.OUTER_WALL || !windows && (p.glass()[i] & (1 << p.tier()[floor])) != 0) return false;
        }
        return true;
    }

    private static final Side BACK = Side.NORTH, OUT = Side.SOUTH, RIGHT = Side.EAST, LEFT = Side.WEST;

    private static void desks(Spot s) {
        s.put(Furniture.CHAIR, 0, 0, 0, OUT);
        s.put(Furniture.CHAIR, 2, 0, 0, OUT);
        s.put(Furniture.DESK, 0, 1, 0, BACK);
        s.put(Furniture.DESK, 2, 1, 0, BACK);
        s.put(Furniture.SCREEN, 0, 1, 1, BACK);
        s.put(Furniture.SCREEN, 2, 1, 1, BACK);
        s.put(Furniture.DESK, 1, 2, 0, OUT);
        s.put(Furniture.DESK, 3, 2, 0, OUT);
        s.put(Furniture.SCREEN, 1, 2, 1, OUT);
        s.put(Furniture.SCREEN, 3, 2, 1, OUT);
        s.put(Furniture.CHAIR, 1, 3, 0, BACK);
        s.put(Furniture.CHAIR, 3, 3, 0, BACK);
    }

    private static void pair(Spot s) {
        s.put(Furniture.CHAIR, 0, 0, 0, OUT);
        s.put(Furniture.DESK, 0, 1, 0, BACK);
        s.put(Furniture.SCREEN, 0, 1, 1, BACK);
        s.put(Furniture.DESK, 1, 2, 0, OUT);
        s.put(Furniture.SCREEN, 1, 2, 1, OUT);
        s.put(Furniture.CHAIR, 1, 3, 0, BACK);
    }

    /** Something flat on a wall at the height of the eyes, where nothing may stand before it. */
    void hang(Furniture kind, int i, Side out) {
        if (cells[2 * size + i] != HomeCell.AIR) return;
        cells[2 * size + i] = HomeCell.piece(kind, out, 0);
        keep[i] = true;
    }

    static void basin(Spot s) {
        s.put(Furniture.BASIN, 0, 0, 0, OUT);
        s.put(Furniture.TAP, 0, 0, 1, OUT);
    }

    static void desk(Spot s) {
        s.put(Furniture.DESK, 1, 0, 0, OUT);
        s.put(Furniture.SCREEN, 1, 0, 1, OUT);
        s.put(Furniture.PLANT, 0, 0, 1, OUT);
        s.put(Furniture.CHAIR, 1, 1, 0, BACK);
    }

    static void table(Spot s) {
        s.put(Furniture.CHAIR, 0, 0, 0, RIGHT);
        s.put(Furniture.SMALL_TABLE, 1, 0, 0, OUT);
        s.put(Furniture.CHAIR, 2, 0, 0, LEFT);
    }

    static void bigTable(Spot s) {
        for (int k = 0; k < 2; k++) {
            s.put(Furniture.CHAIR, 0, k, 0, RIGHT);
            s.put(Furniture.CHAIR, 3, k, 0, LEFT);
        }
        // Part 0 of a wide piece is the one to the left of somebody who sits in front of it.
        s.put(Furniture.BIG_TABLE, 2, 0, 0, OUT);
        s.put(Furniture.VASE, 1, 0, 1, OUT);
    }

    static void seats(Spot s) {
        s.put(Furniture.WIDE_SOFA, 2, 0, 0, OUT);
        s.put(Furniture.COFFEE_TABLE, 1, 2, 0, OUT);
    }

    static void reception(Spot s) {
        s.put(Furniture.CHAIR, 1, 0, 0, OUT);
        for (int k = 0; k < 4; k++) s.put(Furniture.COUNTER, k, 1, 0, OUT);
        s.put(Furniture.SCREEN, 1, 1, 1, BACK);
        s.put(Furniture.VASE, 3, 1, 1, OUT);
    }

    static void kitchenette(Spot s) {
        s.put(Furniture.COUNTER, 0, 0, 0, OUT);
        s.put(Furniture.SINK, 1, 0, 0, OUT);
        s.put(Furniture.COUNTER, 2, 0, 0, OUT);
        s.put(Furniture.FRIDGE, 3, 0, 0, OUT);
        s.put(Furniture.CUPBOARD, 0, 0, 1, OUT);
        s.put(Furniture.TAP, 1, 0, 1, OUT);
        s.put(Furniture.PLANT, 2, 0, 1, OUT);
    }

    static void plant(Spot s) { s.put(Furniture.BIG_PLANT, 0, 0, 0, OUT); }

    void plants(int each) {
        int count = Math.clamp(area() / each, 1, 24);
        for (int k = 0, tries = count * 12; k < count && tries > 0; tries--) {
            int i = dice.below(size);
            if (free[i] && !keep[i] && corner(i) && place(i % width, i / width, Side.SOUTH, 1, 1, StoreyMaker::plant)) k++;
        }
    }

    /** Whether two sides of a block are taken, one beside the other. */
    private boolean corner(int i) {
        for (int s = 0; s < 4; s++) if (!free[i + step[s]] && !free[i + step[s + 1 & 3]]) return true;
        return false;
    }

    Side turn() { return Side.of(1 + dice.below(2)); }

    void corridorPieces() {
        for (int i = 0; i < size; i++) if (free[i] && !keep[i] && dice.chance(.08f) && corner(i) && !doors(i)) place(i % width, i / width, Side.SOUTH, 1, 1, StoreyMaker::plant);
    }

    /** Whether a flat may have its door at a block of the corridor. */
    private boolean doors(int i) {
        for (int s : step) if (label[i + s] >= FLATS && doorway(i + s, -s)) return true;
        return false;
    }

    private void offices() {
        int area = area();
        if (area > 60) near(access, 3, 14, 4, 1, true, StoreyMaker::kitchenette);
        int meeting = Math.clamp(area / 140, area > 90 ? 1 : 0, 8) * (1 + plan % 2) / (plan % 3 == 2 ? 2 : 1);
        meetingRooms(meeting);
        if (plan % 3 == 1) for (int k = 0; k < area / 250; k++) near(anywhere(), 0, 6, 3, 3, false, StoreyMaker::seats);
        Side way = turn();
        rows(way, 4, 4, 1 + plan % 2, 1, StoreyMaker::desks);
        // Where no block of four fits there may be room for two, or for one at the wall.
        rows(way, 2, 4, 1, 1, StoreyMaker::pair);
        rows(way.right(), 2, 4, 1, 1, StoreyMaker::pair);
        if (plan % 3 != 0 || area < 60) rows(way.opposite(), 2, 2, 2, 2, StoreyMaker::desk);
        plants(70);
    }

    int anywhere() {
        for (int k = 0; k < 40; k++) {
            int i = dice.below(size);
            if (free[i]) return i;
        }
        return Math.max(access, 0);
    }

    /** Rooms with glass walls at the windows, with a table for four. Beside a slanted wall they stand a little way off it, with four walls of their own. */
    private void meetingRooms(int count) {
        int glass = 1 << p.tier()[floor];
        for (int k = 0, tries = 80; k < count && tries > 0; tries--) {
            // From some block to the nearest wall, one way or another.
            int i = anywhere(), s = dice.below(4), far = 0;
            while (free[i + step[s]] && far++ < 200) i += step[s];
            if (in[i + step[s]] != HomeShape.OUTER_WALL || (p.glass()[i + step[s]] & glass) == 0) continue;
            boolean across = s % 2 == 0;
            int w = across ? 7 : 6, d = across ? 6 : 7;
            for (int off = 0; off < 7; off++, i -= step[s]) {
                int x = i % width - (s == 1 ? w - 1 : s == 3 ? 0 : w / 2), z = i / width - (s == 2 ? d - 1 : s == 0 ? 0 : d / 2);
                int door = doorway(x, z, w, d, Side.of(s)), before = door - step[s];
                if (!fits(x, z, w, d) || !free[before] || !free[before - step[s]]) continue;
                // At the wall only if all of that side is wall.
                boolean closed = false;
                for (int c = 0; c < (across ? w : d); c++) {
                    int at = across ? (s == 0 ? z - 1 : z + d) * width + x + c : (z + c) * width + (s == 3 ? x - 1 : x + w);
                    closed |= in[at] != HomeShape.OUTER_WALL;
                }
                meetingRoom(x, z, w, d, Side.of(s), closed);
                k++;
                break;
            }
        }
    }

    /** The block of a meeting room's door. */
    private int doorway(int x, int z, int w, int d, Side window) {
        return (window == Side.NORTH ? z + d - 1 : window == Side.SOUTH ? z : z + d / 2) * width + (window == Side.WEST ? x + w - 1 : window == Side.EAST ? x : x + w / 2);
    }

    /**
     * @param window the side towards the outer wall. The door is opposite
     * @param closed whether it has a wall of its own on that side too
     */
    private void meetingRoom(int x, int z, int w, int d, Side window, boolean closed) {
        for (int dz = 0; dz < d; dz++) for (int dx = 0; dx < w; dx++) {
            boolean west = dx == 0, east = dx == w - 1, north = dz == 0, south = dz == d - 1;
            int i = (z + dz) * width + x + dx;
            keep[i] = true;
            boolean open = !closed && (window == Side.NORTH && north && !west && !east || window == Side.SOUTH && south && !west && !east
                    || window == Side.WEST && west && !north && !south || window == Side.EAST && east && !north && !south);
            if (open || !(west || east || north || south)) continue;
            free[i] = false;
            // Glass between posts at the corners.
            boolean post = (west || east) && (north || south);
            for (int h = 1; h < layers; h++) cells[h * size + i] = post || h > 2 ? HomeCell.WALL : HomeCell.GLASS;
        }
        Side in = window;
        int i = doorway(x, z, w, d, window);
        for (int h = 1; h <= 2; h++) cells[h * size + i] = HomeCell.door(in, h == 2, false, false);
        free[i] = true;
        // Nothing may stand before the door.
        int out = i + step[in.opposite().ordinal()];
        clear(out, 1);
        int tx = x + (w - 4) / 2, tz = z + (d - 2) / 2;
        Spot spot = window == Side.NORTH || window == Side.SOUTH ? new Spot(tx, z + 2, Side.SOUTH, 4, 2) : new Spot(x + 2, z + (d - 4) / 2, Side.EAST, 4, 2);
        if (tz >= 0) bigTable(spot);
    }

    private void lobby() {
        near(access, 4, 14, 4, 2, false, StoreyMaker::reception);
        for (int k = 0; k < Math.clamp(area() / 90, 1, 6); k++) near(k == 0 ? access : anywhere(), 3, 14, 3, 3, false, StoreyMaker::seats);
        if (area() > 300) rows(turn(), 4, 2, 4, 3, StoreyMaker::bigTable);
        plants(45);
    }

    private void shop() {
        near(access, 3, 12, 4, 2, false, StoreyMaker::reception);
        int area = area();
        Side way = turn();
        int longest = area > 400 ? 7 : area > 120 ? 5 : 3;
        for (int wide = longest; wide >= 2; wide -= 2) {
            int each = wide;
            rows(way, each, 2, 2, 2, s -> {
                for (int k = 0; k < each; k++) {
                    s.put(Furniture.GOODS, k, 0, 0, BACK);
                    s.put(Furniture.GOODS, k, 1, 0, OUT);
                }
            });
        }
        if (area < 60) for (int k = 0; k < 4; k++) near(anywhere(), 0, 5, 2, 1, true, s -> { s.put(Furniture.GOODS, 0, 0, 0, OUT); s.put(Furniture.GOODS, 1, 0, 0, OUT); });
        plants(200);
    }

    private void common() {
        int area = area();
        if (area < 30) {
            near(anywhere(), 0, 6, 1, 1, true, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
            near(anywhere(), 0, 6, 2, 1, true, s -> s.put(Furniture.DRESSER, 1, 0, 0, OUT));
            return;
        }
        if (area > 60) near(access, 3, 12, 4, 2, false, StoreyMaker::reception);
        for (int k = 0; k < area / 200; k++) near(anywhere(), 0, 6, 3, 3, false, StoreyMaker::seats);
        Side way = turn();
        rows(way, 4, 2, 2, 2, StoreyMaker::bigTable);
        rows(way, 3, 1, 2, 2, StoreyMaker::table);
        plants(80);
    }

    private void store() {
        near(access, 3, 10, 4, 2, false, StoreyMaker::reception);
        Side way = turn();
        for (int wide = 8; wide >= 2; wide -= 3) {
            int each = wide;
            rows(way, each, 2, 3, 3, s -> {
                for (int k = 0; k < each; k++) {
                    s.put(Furniture.RACK, k, 0, 0, BACK);
                    s.put(Furniture.RACK, k, 1, 0, OUT);
                }
            });
        }
    }

    /** Benches or seats on both sides of a way down the middle, and what they look at, an altar or a stage, at the far end from the door. False if they are for a stage and there is no place for that, or none for a seat before it. */
    private boolean church(boolean along, boolean close, int shift, int across, Group altar, Furniture seat) {
        int x0 = width, x1 = 0, z0 = p.depth(), z1 = 0;
        for (int i = 0; i < size; i++) if (free[i]) {
            x0 = Math.min(x0, i % width);
            x1 = Math.max(x1, i % width);
            z0 = Math.min(z0, i / width);
            z1 = Math.max(z1, i / width);
        }
        int door = Math.max(access, 0);
        // Everybody looks at the altar.
        Side front = along ? door % width * 2 > x0 + x1 ? Side.WEST : Side.EAST : door / width * 2 > z0 + z1 ? Side.NORTH : Side.SOUTH;
        int end = front == Side.WEST ? x0 : front == Side.EAST ? x1 : front == Side.NORTH ? z0 : z1;
        int seen = Math.clamp(along ? x1 - x0 : z1 - z0, 1, 200);
        int inward = front == Side.WEST || front == Side.NORTH ? 1 : -1;
        boolean placed = false;
        for (int k = close ? 0 : 2; k < 14 && !placed; k++) {
            int at = end + inward * k, middle = middle(along, at) + shift;
            placed = along ? place(at, middle - across / 2, front.opposite(), across, 1, altar) : place(middle - across / 2, at, front.opposite(), across, 1, altar);
            if (placed) end = at;
        }
        if (!placed && across > 3) return false;
        int benches = 0;
        for (int k = close ? 2 : 4; k < (close ? seen + 1 : seen - 2); k += 2) for (int side = -1; side <= (close ? -1 : 1); side += 2) for (int wide = close ? 9 : 6; wide >= 2; wide -= 2) {
            // Before a stage that close nobody needs a way down the middle.
            int at = end + inward * k, middle = middle(along, at) + shift, from = close ? middle - wide / 2 : side < 0 ? middle - 1 - wide : middle + 2, each = wide;
            Group bench = s -> { for (int c = 0; c < each; c++) s.put(seat, c, 0, 0, OUT); };
            if (along ? place(at, from, front, wide, 1, bench) : place(from, at, front, wide, 1, bench)) { benches++; break; }
        }
        if (benches == 0 && across > 3) return false;
        plants(150);
        return true;
    }

    /** Seats before a stage. In a narrow house the rows go along it, close to the stage, and not where one comes in. */
    private boolean theatre() {
        if (theatre(lengthwise(), false, 0)) return true;
        for (int shift : new int[]{0, 4, -4, 6, -6}) if (theatre(!lengthwise(), true, shift)) return true;
        return false;
    }

    /** Puts up all of it, or nothing. */
    private boolean theatre(boolean along, boolean close, int shift) {
        short[] bare = cells.clone();
        boolean[] open = free.clone(), kept = keep.clone();
        if (church(along, close, shift, 5, Fittings::stage, Furniture.ARMCHAIR)) return true;
        System.arraycopy(bare, 0, cells, 0, bare.length);
        System.arraycopy(open, 0, free, 0, size);
        System.arraycopy(kept, 0, keep, 0, size);
        return false;
    }

    private boolean lengthwise() { return Math.abs(p.frame().ax()) > .7; }

    /** The middle of the nave where a line crosses it, as few churches stand along the grid. */
    private int middle(boolean along, int line) {
        int most = 0, middle = 0, run = 0, lines = along ? width : p.depth(), across = along ? p.depth() : width;
        if (line < 0 || line >= lines) return 0;
        for (int k = 0; k < across; k++) {
            run = in[along ? k * width + line : line * width + k] == HomeShape.INSIDE ? run + 1 : 0;
            if (run > most) {
                most = run;
                middle = k - run / 2;
            }
        }
        return middle;
    }

    private static void altar(Spot s) {
        s.put(Furniture.SMALL_TABLE, 0, 0, 0, OUT);
        s.put(Furniture.SMALL_TABLE, 1, 0, 0, OUT);
        s.put(Furniture.SMALL_TABLE, 2, 0, 0, OUT);
        s.put(Furniture.CANDLES, 0, 0, 1, OUT);
        s.put(Furniture.VASE, 1, 0, 1, OUT);
        s.put(Furniture.CANDLES, 2, 0, 1, OUT);
    }

    // Lamps ---------------------------------------------------------------------------------------------------------------------------------

    /** A lamp every seven blocks, and one more for each spot that leaves dark. */
    private void lamps() {
        byte[] far = new byte[size];
        boolean[] lit = new boolean[size];
        for (int i = 0; i < size; i++) {
            int x = i % width, z = i / width;
            if (label[i] == OPEN && z % 6 == 3 && (x + (z / 6 % 2) * 4) % 8 == 3) lamp(i, lit, far);
        }
        for (int i = 0; i < size; i++) if (!lit[i] && label[i] == OPEN && !dim(i) && cells[size + i] != HomeCell.GLASS) {
            // A few blocks on, so that it reaches further.
            int at = i;
            for (int s : new int[]{width, 1, width, 1, width}) if (label[at + s] == OPEN && !lit[at + s] && hangs(at + s)) at += s;
            if (!lamp(at, lit, far) && !lamp(i, lit, far)) for (int s : step) if (label[i + s] == OPEN && lamp(i + s, lit, far)) break;
        }
    }

    private boolean hangs(int i) {
        return height > 3 ? cells[(layers - 1) * size + i] == HomeCell.AIR : cells[size + i] == HomeCell.AIR && cells[2 * size + i] == HomeCell.AIR && torch(i) >= 0;
    }

    private boolean lamp(int i, boolean[] lit, byte[] far) {
        if (height > 3) {
            if (!hangs(i)) return false;
            cells[(layers - 1) * size + i] = HomeCell.light(height == layers && p.uses()[floor] != null && !p.uses()[floor].cosy() && p.roomOver(floor, i) ? Mount.INSET : Mount.CEILING, Side.NORTH);
        } else {
            int wall = torch(i);
            if (cells[2 * size + i] != HomeCell.AIR) return false;
            if (wall >= 0) cells[2 * size + i] = HomeCell.light(Mount.WALL, Side.of(wall).opposite());
            // Under a low ceiling with no wall about it stands on something, or on the floor.
            else if (cells[size + i] == HomeCell.AIR) {
                if (!fits(i % width, i / width, 1, 1)) return false;
                cells[size + i] = HomeCell.light(Mount.TABLE, Side.NORTH);
                free[i] = false;
            } else if (HomeCell.element(cells[size + i]) == Element.FURNITURE && HomeCell.furniture(cells[size + i]).flat()) cells[2 * size + i] = HomeCell.light(Mount.TABLE, Side.NORTH);
            else return false;
        }
        int count = 0;
        queue[count++] = i;
        far[i] = 1;
        for (int head = 0; head < count; head++) {
            lit[queue[head]] = true;
            if (far[queue[head]] > SHINES) continue;
            for (int s : step) {
                int next = queue[head] + s;
                if (label[next] != OPEN || far[next] != 0 || dim(next)) continue;
                far[next] = (byte) (far[queue[head]] + 1);
                queue[count++] = next;
            }
        }
        for (int k = 0; k < count; k++) far[queue[k]] = 0;
        return true;
    }

    /** Whether no light gets through a block: a wall, or a full shelf. */
    private boolean dim(int i) {
        short cell = cells[size + i];
        return cell == HomeCell.WALL || HomeCell.element(cell) == Element.FURNITURE && HomeCell.furniture(cell).dark();
    }

    private int torch(int i) {
        if (hung.length > 0 && hung[i]) return -1;
        for (int s = 0; s < 4; s++) {
            int wall = i + step[s];
            if (hung.length > 0 && hung[wall]) continue;
            if (in[wall] == HomeShape.OUTER_WALL ? (p.glass()[wall] & (1 << p.tier()[floor])) == 0 && !(floor == 0 && i == access) : cells[2 * size + wall] == HomeCell.WALL) return s;
        }
        return -1;
    }
}
