package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * Where the stairs run: a straight flight per floor in a strip one block wide, each right over the one below, which leaves three
 * clear blocks between them; people walk back beside it to go on up. Where storeys are lower than that the flights turn back in a
 * second strip beside the first. A flight that climbs a floor of height h takes h blocks, with one free block before it and one
 * after it. The floor above is open over all but the last of them, and in low storeys over the block before them too, which leaves
 * three clear blocks over every step but the last.
 *
 * The highest of several flights may climb a storey a block lower, as nothing is over it.
 *
 * <p>A house too narrow for that has winding stairs: four steps round a square of two by two blocks, right over each other in every storey.
 */
final class Stairs {
    private static final int WINDING = 4;
    /** What a floor has in a block. TOP is the last step, level with the floor. LOW is no part of the stairs: there the roof leaves no room to stand. */
    static final byte NONE = 0, FLIGHT = 1, HOLE = 2, TOP = 3, LOW = 4;

    final byte[][] use;
    /** Blocks on each floor that must stay clear and reachable: before a flight and after one. */
    final int[][] ends;
    /** The blocks of each flight from the lowest step up, and the way each step leads. The last is level with the floor above. */
    final int[][] steps;
    final Side[][] climb;
    /** The block people start each flight from. */
    final int[] foot;
    /** Whether the flights lie over each other. */
    private final boolean stacked;
    float score;

    private Stairs(Site site, boolean stacked) {
        int floors = site.shape.floors();
        this.stacked = stacked;
        use = new byte[floors][site.size];
        for (int f = 0; f < floors; f++) for (int i : site.blocks) if (site.low(f, i)) use[f][i] = LOW;
        ends = new int[floors][];
        Arrays.fill(ends, new int[0]);
        steps = new int[floors][];
        climb = new Side[floors][];
        foot = new int[floors];
    }

    static Stairs none(Site site) { return new Stairs(site, true); }

    /** Whether a use is that of stairs. */
    static boolean taken(byte use) { return use != NONE && use != LOW; }

    /** Three clear blocks over a floor are enough to go up from it, so nothing has to be open over the block before the first step. */
    static boolean opensEarly(int height) { return height < 4; }

    private static boolean stacks(HomeShape shape) {
        int last = shape.floors() - 2;
        for (int f = 0; f <= last; f++) {
            int height = shape.floorHeight(f);
            // Nothing is over the last flight, so that storey can be a block lower.
            if (f == last && f > 0 && height == shape.floorHeight(0) - 1) continue;
            if (opensEarly(height) || height != shape.floorHeight(0)) return false;
        }
        return true;
    }

    /** Whether the floor is open at a block, with a flight over it or not. */
    boolean open(int floor, int cell) { return use[floor][cell] == HOLE || use[floor][cell] == FLIGHT && over(floor) && cell != steps[floor - 1][steps[floor - 1].length - 1]; }

    /** Whether a flight has the one below right under it, so that nothing may fill the space between. */
    boolean over(int floor) { return stacked && floor > 0; }

    /** Lays the flights, starting from a corner of the strip. */
    static Stairs lay(Site site, int start, Side side, int across, int length) {
        int floors = site.shape.floors();
        Stairs stairs = new Stairs(site, stacks(site.shape));
        int along = site.step[side.ordinal()];
        for (int f = 0; f < floors - 1; f++) {
            boolean back = !stairs.stacked && (f & 1) != 0;
            int height = site.shape.floorHeight(f), step = back ? -along : along;
            int at = start + (back ? across + along * (length - 1) : 0);
            stairs.climb[f] = new Side[height];
            Arrays.fill(stairs.climb[f], back ? side.opposite() : side);
            stairs.steps[f] = new int[height];
            for (int k = 0; k < height; k++) stairs.steps[f][k] = at + step * (k + 1);
            stairs.foot[f] = at;
            stairs.end(f, at);
            stairs.end(f + 1, at + step * (height + 1));
            for (int k = 0; k <= height; k++) {
                if (k > 0) stairs.use[f][at + step * k] = FLIGHT;
                if (k > 0 || opensEarly(height)) stairs.use[f + 1][at + step * k] = k == height ? TOP : HOLE;
            }
        }
        return stairs;
    }

    /** Whether four steps lead from every floor to the next. */
    private static boolean winds(HomeShape shape) { return stacks(shape) && shape.floorHeight(0) == WINDING; }

    /** Lays stairs that wind up round a square. People come to a corner of it, and go up past it to the side. */
    private static Stairs wind(Site site, int corner, Side side, Side on) {
        int floors = site.shape.floors(), u = site.step[side.ordinal()], v = site.step[on.ordinal()];
        Stairs stairs = new Stairs(site, true);
        stairs.end(0, corner);
        for (int f = 0; f < floors - 1; f++) {
            int height = site.shape.floorHeight(f);
            int[] steps = stairs.steps[f] = Arrays.copyOf(new int[]{corner + u, corner + u + v, corner + v, corner}, height);
            stairs.climb[f] = Arrays.copyOf(new Side[]{side, on, side.opposite(), on.opposite()}, height);
            stairs.foot[f] = corner;
            // A storey a block lower has one step less, and people leave the stairs a corner earlier.
            stairs.end(f + 1, height == WINDING ? corner - v : corner + v - u);
            if (opensEarly(height)) stairs.use[f + 1][corner] = HOLE;
            for (int k = 0; k < height; k++) {
                boolean top = k == height - 1;
                if (!top) stairs.use[f][steps[k]] = FLIGHT;
                stairs.use[f + 1][steps[k]] = top ? TOP : HOLE;
            }
        }
        return stairs;
    }

    /** The best places for winding stairs, best first. */
    static Stairs[] findWinding(Site site, int entrance, Dice dice, int keep) {
        if (!winds(site.shape)) return new Stairs[0];
        boolean shorter = site.shape.floorHeight(site.shape.floors() - 2) < WINDING, straight = site.shape.floors() > 2 || !shorter;
        int[] places = new int[keep];
        float[] scores = new float[keep];
        Arrays.fill(scores, Float.NEGATIVE_INFINITY);
        for (int corner : site.blocks) for (int s = 0; s < 4; s++) for (int turn = 1; turn <= 3; turn += 2) {
            int u = site.step[s], v = site.step[s + turn & 3];
            if (!clear(site, corner) || !clear(site, corner + u) || !clear(site, corner + v) || !clear(site, corner + u + v)
                    || straight && !clear(site, corner - v) || shorter && !clear(site, corner + v - u)) continue;
            if (corner + u == entrance || corner + v == entrance || corner + u + v == entrance) continue;
            float score = dice.unit() * 4 - Math.abs(site.x(corner) - site.x(entrance)) * .2f - Math.abs(site.z(corner) - site.z(entrance)) * .2f;
            for (int cell : new int[]{corner + u, corner + u + v, corner + v}) for (int step : site.step) {
                if (!site.inside[cell + step]) score += 3;
                if (site.windows[cell + step] != 0) score -= 6;
            }
            if (!(score > scores[keep - 1])) continue;
            int slot = keep - 1;
            for (; slot > 0 && scores[slot - 1] < score; slot--) {
                scores[slot] = scores[slot - 1];
                places[slot] = places[slot - 1];
            }
            scores[slot] = score;
            places[slot] = corner << 3 | s << 1 | turn >> 1;
        }
        int found = 0;
        while (found < keep && scores[found] > Float.NEGATIVE_INFINITY) found++;
        Stairs[] result = new Stairs[found];
        for (int k = 0; k < found; k++) {
            int s = places[k] >> 1 & 3;
            result[k] = wind(site, places[k] >> 3, Side.of(s), Side.of(s + ((places[k] & 1) << 1) + 1 & 3));
            result[k].score = scores[k];
        }
        return result;
    }

    private void end(int floor, int cell) {
        ends[floor] = Arrays.copyOf(ends[floor], ends[floor].length + 1);
        ends[floor][ends[floor].length - 1] = cell;
    }

    /** The best few places for the stairs, best first. Fewer, or none, if the building has no room for them. */
    static Stairs[] find(Site site, int entrance, Dice dice, int keep, boolean apart) {
        int floors = site.shape.floors(), lanes = floors > 2 && !stacks(site.shape) ? 2 : 1, length = 0;
        for (int f = 0; f < floors - 1; f++) length = Math.max(length, site.shape.floorHeight(f) + 2);
        int[] starts = new int[keep], sides = new int[keep], turns = new int[keep];
        float[] scores = new float[keep];
        Arrays.fill(scores, Float.NEGATIVE_INFINITY);
        for (int s = 0; s < 4; s++) {
            int along = site.step[s];
            int[] run = new int[site.size];
            for (int n = 0, i = along > 0 ? site.size - 1 : 0; n < site.size; n++, i += along > 0 ? -1 : 1)
                if (clear(site, i)) run[i] = run[i + along] + 1;
            for (int turn = 1; turn <= 3; turn += 2) {
                int across = site.step[s + turn & 3];
                for (int start : site.blocks) {
                    if (run[start] < length || lanes == 2 && run[start + across] < length) continue;
                    float score = score(site, start, along, across, lanes, length, entrance) + dice.unit() * 7;
                    if (!(score > scores[keep - 1])) continue;
                    // If they are to be apart, keep one per strip, so the choices differ in more than a block along the same wall.
                    int slot = keep - 1;
                    for (int k = 0; k < keep; k++) if (apart && scores[k] > Float.NEGATIVE_INFINITY && sides[k] == s
                            && line(site, starts[k], s) == line(site, start, s)) slot = k;
                    if (scores[slot] >= score) continue;
                    while (slot > 0 && scores[slot - 1] < score) {
                        scores[slot] = scores[slot - 1];
                        starts[slot] = starts[slot - 1];
                        sides[slot] = sides[slot - 1];
                        turns[slot] = turns[slot - 1];
                        slot--;
                    }
                    scores[slot] = score;
                    starts[slot] = start;
                    sides[slot] = s;
                    turns[slot] = turn;
                }
            }
        }
        int found = 0;
        while (found < keep && scores[found] > -1000) found++;
        Stairs[] result = new Stairs[found];
        for (int k = 0; k < found; k++) {
            result[k] = lay(site, starts[k], Side.of(sides[k]), site.step[sides[k] + turns[k] & 3], length);
            result[k].score = scores[k];
        }
        return result;
    }

    /** Whether stairs can run through a block: it is inside, and no floor is too low there. */
    private static boolean clear(Site site, int cell) { return site.inside[cell] && site.low[cell] == 0; }

    private static int line(Site site, int cell, int side) { return (side & 1) == 0 ? site.x(cell) : site.z(cell); }

    private static float score(Site site, int start, int along, int across, int lanes, int length, int entrance) {
        int windows = 0, near = 0, far = 0, nearGap = 0, farGap = 0;
        for (int k = 0; k < length; k++) {
            int at = start + along * k, other = at + across * (lanes - 1);
            if (at == entrance && k > 0 && k < length - 1) return -10000;
            if (!site.inside[at - across]) near++;
            else if (!site.inside[at - across * 2] || !site.inside[at - across * 3]) nearGap++;
            if (!site.inside[other + across]) far++;
            else if (!site.inside[other + across * 2] || !site.inside[other + across * 3]) farGap++;
            if (site.windows[at - across] != 0) windows++;
            if (site.windows[other + across] != 0) windows++;
        }
        int away = Math.abs(site.x(start) - site.x(entrance)) + Math.abs(site.z(start) - site.z(entrance));
        return 10f * Math.max(near, far) / length - 4 * windows - (nearGap + farGap) * 1.2f - away * .35f;
    }
}
