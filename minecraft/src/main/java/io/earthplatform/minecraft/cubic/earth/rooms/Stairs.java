package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * Where the stairs run: a straight flight per floor in a strip one block wide, or two strips side by side when
 * there are more than two floors, each flight turning back beside the one below. A flight that climbs a floor
 * of height h takes h blocks, with one free block before it and one after it. The floor above is open over the
 * first h of those, which leaves three clear blocks over every step but the last.
 */
final class Stairs {
    /** What a floor has in a block. TOP is the last step, level with the floor. */
    static final byte NONE = 0, FLIGHT = 1, HOLE = 2, TOP = 3;

    final byte[][] use;
    /** Blocks on each floor that must stay clear and reachable: before a flight and after one. */
    final int[][] ends;
    final Side[] climb;
    final int[] first;
    float score;

    private Stairs(int floors, int size) {
        use = new byte[floors][size];
        ends = new int[floors][];
        Arrays.fill(ends, new int[0]);
        climb = new Side[floors];
        first = new int[floors];
    }

    static Stairs none(int floors, int size) { return new Stairs(floors, size); }

    /** Lays the flights, starting from a corner of the strip. */
    static Stairs lay(Site site, int start, Side side, int across, int length) {
        int floors = site.shape.floors();
        Stairs stairs = new Stairs(floors, site.size);
        int along = site.step[side.ordinal()];
        for (int f = 0; f < floors - 1; f++) {
            boolean back = (f & 1) != 0;
            int height = site.shape.floorHeight(f), step = back ? -along : along;
            int at = start + (back ? across + along * (length - 1) : 0);
            stairs.climb[f] = back ? side.opposite() : side;
            stairs.first[f] = at + step;
            stairs.end(f, at);
            stairs.end(f + 1, at + step * (height + 1));
            for (int k = 0; k <= height; k++) {
                if (k > 0) stairs.use[f][at + step * k] = FLIGHT;
                stairs.use[f + 1][at + step * k] = k == height ? TOP : HOLE;
            }
        }
        return stairs;
    }

    private void end(int floor, int cell) {
        ends[floor] = Arrays.copyOf(ends[floor], ends[floor].length + 1);
        ends[floor][ends[floor].length - 1] = cell;
    }

    /** The best few places for the stairs, best first. Fewer, or none, if the building has no room for them. */
    static Stairs[] find(Site site, int entrance, Dice dice, int keep, boolean apart) {
        int floors = site.shape.floors(), lanes = floors > 2 ? 2 : 1, length = 0;
        for (int f = 0; f < floors - 1; f++) length = Math.max(length, site.shape.floorHeight(f) + 2);
        int[] starts = new int[keep], sides = new int[keep], turns = new int[keep];
        float[] scores = new float[keep];
        Arrays.fill(scores, Float.NEGATIVE_INFINITY);
        for (int s = 0; s < 4; s++) {
            int along = site.step[s];
            int[] run = new int[site.size];
            for (int n = 0, i = along > 0 ? site.size - 1 : 0; n < site.size; n++, i += along > 0 ? -1 : 1)
                if (site.inside[i]) run[i] = run[i + along] + 1;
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
        return 10f * Math.max(near, far) / length - 1.5f * windows - (nearGap + farGap) * 1.2f - away * .35f;
    }
}
