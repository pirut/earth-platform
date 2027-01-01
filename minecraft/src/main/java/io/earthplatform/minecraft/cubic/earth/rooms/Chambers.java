package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The storeys that are a corridor with rooms behind doors and no flats: classrooms, wards, treatment rooms and hotel rooms. {@link StoreyMaker}
 * divides the floor as it does for flats. Here each part gets its door and its furniture.
 */
final class Chambers {
    /** How a use wants its floor divided: the smallest room with its walls, the largest that small pieces are added to, how long rooms are, how deep two with the corridor between them, and whether each needs a window. */
    record Sizes(int least, int most, double length, double depth, boolean window) { }

    static Sizes sizes(Premises.Use use) {
        return switch (use) {
            case ROOMS -> new Sizes(30, 90, 7, 20, true);
            case CLASSROOMS -> new Sizes(42, 170, 10.5, 22, false);
            case WARDS -> new Sizes(36, 130, 9, 20, false);
            case SURGERY -> new Sizes(25, 70, 6.5, 16, false);
            default -> null;
        };
    }

    /** One room, with the box round its free blocks, the block inside its door and the way that door leads in. */
    private record Chamber(int number, int x0, int z0, int x1, int z1, int area, int inside, Side in) {
        int x() { return (x0 + x1) / 2; }
        int z() { return (z0 + z1) / 2; }
    }

    private final StoreyMaker m;
    private final int width, size;
    /** The room each block belongs to, its walls included. */
    private final short[] of;

    Chambers(StoreyMaker maker) {
        m = maker;
        width = m.width;
        size = m.size;
        of = new short[size];
    }

    void make(Premises.Use use) {
        List<Chamber> all = m.flats == 0 ? one() : open();
        // The one people come to first has a desk or seats.
        Chamber first = null;
        for (Chamber c : all) if (first == null || away(c) < away(first)) first = c;
        // Each keeps to its own room.
        m.rooms = of;
        for (Chamber c : all) { m.room = c.number; switch (use) {
            case ROOMS -> bedroom(c);
            case CLASSROOMS -> { if (c == first && all.size() > 5) office(c); else if (c.number % 7 == 3) study(c); else classroom(c); }
            case WARDS -> { if (c == first && all.size() > 1) waiting(c); else if (c.number % 5 == 4 || c.area < 24) treatment(c); else ward(c); }
            default -> {
                if (c == first && (all.size() > 1 || c.area > 90)) waiting(c);
                // A floor in one piece has several beds and desks.
                if (c != first || all.size() == 1) for (int left = c.area; left > 0; left -= 70) treatment(c);
            }
        } }
        m.rooms = null;
        m.corridorPieces();
    }

    /** A floor that is not divided is one room. */
    private List<Chamber> one() {
        int x0 = width, x1 = 0, z0 = size, z1 = 0, blocks = 0;
        for (int i = 0; i < size; i++) if (m.free[i]) {
            of[i] = 1;
            x0 = Math.min(x0, i % width);
            x1 = Math.max(x1, i % width);
            z0 = Math.min(z0, i / width);
            z1 = Math.max(z1, i / width);
            blocks++;
        }
        if (blocks == 0) return List.of();
        // Away from the way in.
        int dx = x0 + x1 - 2 * (m.access % width), dz = z0 + z1 - 2 * (m.access / width);
        return List.of(new Chamber(1, x0, z0, x1, z1, blocks, m.access, Math.abs(dx) > Math.abs(dz) ? dx > 0 ? Side.EAST : Side.WEST : dz > 0 ? Side.SOUTH : Side.NORTH));
    }

    private int away(Chamber c) { return Math.abs(c.inside % width - m.access % width) + Math.abs(c.inside / width - m.access / width); }

    /** Cuts a door into each room and turns its blocks into ones people walk on. What no door leads to is filled. */
    private List<Chamber> open() {
        int count = m.flats;
        for (int i = 0; i < size; i++) of[i] = (short) Math.max(0, m.label[i] - StoreyMaker.FLATS);
        long[] x = new long[count + 1], z = new long[count + 1];
        int[] n = new int[count + 1], door = new int[count + 1], way = new int[count + 1], best = new int[count + 1];
        for (int i = 0; i < size; i++) if (of[i] > 0) {
            x[of[i]] += i % width;
            z[of[i]] += i / width;
            n[of[i]]++;
        }
        // Where a room gets narrow, walls can part it. How many blocks each piece has, and where its blocks are in the queue.
        int[] queue = new int[size], blocks = new int[size], piece = new int[size];
        int end = 0;
        for (int i = 0; i < size; i++) if (of[i] > 0 && !wall(i) && piece[i] == 0) {
            int start = end;
            queue[end++] = i;
            piece[i] = start + 1;
            for (int head = start; head < end; head++) for (int s : m.step) {
                int next = queue[head] + s;
                if (of[next] != of[i] || piece[next] != 0 || wall(next)) continue;
                piece[next] = start + 1;
                queue[end++] = next;
            }
            blocks[start] = end - start;
        }
        // All doors first, as they lead to what is corridor now. Where two would stand side by side, the second room looks again.
        boolean[] taken = new boolean[size], look = new boolean[count + 1];
        Arrays.fill(look, true);
        for (boolean again = true; again; ) {
            doors(x, z, n, piece, blocks, look, taken, door, way, best);
            again = false;
            for (int k = 1; k <= count; k++) if (look[k]) {
                look[k] = false;
                if (best[k] == 0) continue;
                int back = -m.step[way[k]], thick = thick(door[k], back);
                if (best[k] > 2 && beside(door[k], back, thick, taken)) {
                    best[k] = 0;
                    look[k] = again = true;
                } else for (int d = 0; d < thick; d++) taken[door[k] + d * back] = true;
            }
        }
        // Blocks that have to stay free, before and behind doors above all.
        boolean[] held = m.keep.clone();
        for (int k = 1; k <= count; k++) if (best[k] > 0) held[door[k] + m.step[way[k]]] = held[door[k] - thick(door[k], -m.step[way[k]]) * m.step[way[k]]] = true;
        List<Chamber> found = new ArrayList<>();
        boolean[] seen = new boolean[size];
        for (int k = 1; k <= count; k++) {
            if (n[k] == 0 || best[k] == 0) continue;
            int back = -m.step[way[k]], thick = thick(door[k], back), inside = door[k] + thick * back, start = piece[inside] - 1;
            Side in = Side.of(way[k]).opposite();
            int x0 = width, x1 = 0, z0 = size, z1 = 0;
            for (int q = start; q < start + blocks[start]; q++) {
                int i = queue[q];
                seen[i] = true;
                x0 = Math.min(x0, i % width);
                x1 = Math.max(x1, i % width);
                z0 = Math.min(z0, i / width);
                z1 = Math.max(z1, i / width);
            }
            int beside = m.step[way[k] + 1 & 3], hangs = best[k] <= 2 ? 0 : shuts(door[k], back, beside, thick);
            if (best[k] <= 2) mend(door[k], back, beside, thick, held, true);
            for (int d = 0, i = door[k]; d < thick; d++, i += back) {
                seen[i] = true;
                for (int h = 1; h <= 2; h++) m.cells[h * size + i] = d == hangs ? HomeCell.door(in, h == 2, false, false) : HomeCell.AIR;
                m.keep[i] = true;
            }
            m.clear(door[k] - back, 1);
            m.clear(inside, 1);
            found.add(new Chamber(k, x0, z0, x1, z1, blocks[start], inside, in));
        }
        for (int i = 0; i < size; i++) if (of[i] > 0) {
            m.label[i] = best[of[i]] == 0 ? StoreyMaker.SOLID : StoreyMaker.OPEN;
            m.free[i] = seen[i] && !wall(i);
            if (!seen[i]) for (int h = 1; h < m.layers; h++) m.cells[h * size + i] = HomeCell.WALL;
        }
        // Nothing of these is left to plan later.
        m.flats = 0;
        return found;
    }

    /** The best place for the door of each room that looks for one. */
    private void doors(long[] x, long[] z, int[] n, int[] piece, int[] blocks, boolean[] look, boolean[] taken, int[] door, int[] way, int[] best) {
        for (int i = 0; i < size; i++) if (of[i] > 0 && wall(i)) for (int s = 0; s < 4; s++) {
            int k = of[i], out = i + m.step[s], thick = thick(i, -m.step[s]);
            if (!look[k] || !m.free[out] || thick == 0) continue;
            // Into the largest piece, and in a corner, so that the walls stay free for furniture, but not where the wall ends.
            int far = Math.abs((int) (i % width - x[k] / n[k])) + Math.abs((int) (i / width - z[k] / n[k])), beside = m.step[s + 1 & 3];
            int score = 1000 * blocks[piece[i - thick * m.step[s]] - 1] + 800 - 100 * thick + Math.min(far, 60)
                    - (m.label[i + beside] == StoreyMaker.OPEN || m.label[i - beside] == StoreyMaker.OPEN ? 50 : 0);
            // Where something has to be walled up beside the door only if the room gets none otherwise, and last with a hole beside it.
            if (beside(i, -m.step[s], thick, taken)) score = 1;
            else if (shuts(i, -m.step[s], beside, thick) < 0) score = mend(i, -m.step[s], beside, thick, m.keep, false) ? 2 : 1;
            if (score > best[k]) {
                best[k] = score;
                door[k] = i;
                way[k] = s;
            }
        }
    }

    /** Whether the door of another room is beside one. */
    private boolean beside(int i, int back, int thick, boolean[] taken) {
        int side = Math.abs(back) == 1 ? width : 1;
        for (int d = 0; d < thick; d++, i += back) if (taken[i - side] || taken[i + side]) return true;
        return false;
    }

    /**
     * Whether all holes beside a door in the first block of a wall can be walled up, or does that as far as it goes.
     *
     * @param held blocks that have to stay free
     */
    private boolean mend(int i, int back, int beside, int thick, boolean[] held, boolean now) {
        boolean whole = true;
        for (int d = 0, at = i; d < thick; d++, at += back) for (int next : new int[]{at - beside, at + beside}) {
            if (of[next] == of[i] || wall(next) || of[next] == 0 && m.label[next] != StoreyMaker.OPEN) continue;
            if (held[next] || !spare(next)) whole = false;
            else if (now) {
                if (of[next] == 0) m.label[next] = StoreyMaker.SOLID;
                m.free[next] = false;
                for (int h = 1; h < m.layers; h++) m.cells[h * size + next] = HomeCell.WALL;
            }
        }
        return whole;
    }

    /** Whether the blocks round one of a corridor or a room still are one piece without it. */
    private boolean spare(int i) {
        int pieces = 0;
        boolean[] same = new boolean[8];
        int[] round = {-width, 1 - width, 1, 1 + width, width, width - 1, -1, -1 - width};
        for (int k = 0; k < 8; k++) same[k] = of[i + round[k]] == of[i] && m.label[i + round[k]] == m.label[i] && !wall(i + round[k]);
        // Each ends somewhere on the way round. What touches only at a corner is no piece.
        for (int k = 0; k < 8; k += 2) if (same[k] && !(same[k + 1] && same[k + 2 & 7])) pieces++;
        return pieces < 2;
    }

    private boolean wall(int i) { return m.cells[size + i] == HomeCell.WALL; }

    /** Through how many blocks of wall a door leads from one of them inward, or 0 if there is no room behind. */
    private int thick(int i, int back) {
        for (int k = 1, at = i + back; k < 5 && of[at] == of[i]; k++, at += back) if (!wall(at)) return k;
        return 0;
    }

    /**
     * In which block of a wall, counted from the corridor, a door shuts a room off. Its leaf is at the near side of its block, so there is a way round
     * it if the corridor lies beside that block or one behind it. Nor may a room lie beside one before it, or another room beside any. -1 if there
     * is no such block, as at some corners.
     */
    private int shuts(int i, int back, int beside, int thick) {
        for (int d = 0; d < thick; d++) {
            boolean shut = true;
            for (int k = 0, at = i; k < thick && shut; k++, at += back) for (int side = -beside; side != 3 * beside; side += 2 * beside)
                shut &= (k < d || m.label[at + side] != StoreyMaker.OPEN) && (of[at + side] == 0 || wall(at + side) || k >= d && of[at + side] == of[i]);
            if (shut) return d;
        }
        return -1;
    }

    /**
     * Puts groups in rows into a room, from the side they have their back to.
     *
     * @param back    whether each has to stand at a wall, which may have windows
     * @param between how many blocks stay free between rows, and how many between two in a row
     */
    private int fill(Chamber c, Side facing, int wide, int deep, int between, int gap, boolean back, int most, StoreyMaker.Group group) {
        boolean turned = facing == Side.EAST || facing == Side.WEST;
        int w = turned ? deep : wide, d = turned ? wide : deep, count = 0;
        int lines = (turned ? c.x1 - c.x0 : c.z1 - c.z0) + 2 - deep, along = (turned ? c.z1 - c.z0 : c.x1 - c.x0) + 2 - wide;
        for (int line = 0; line < lines && count < most; line++) {
            boolean any = false;
            for (int k = 0; k < along && count < most; k++) {
                int x = facing == Side.EAST ? c.x0 + line : facing == Side.WEST ? c.x1 + 1 - w - line : c.x0 + k;
                int z = facing == Side.SOUTH ? c.z0 + line : facing == Side.NORTH ? c.z1 + 1 - d - line : c.z0 + k;
                if (of[z * width + x] != c.number || back && !m.walls(x, z, w, d, facing, true) || !m.place(x, z, facing, wide, deep, group)) continue;
                any = true;
                count++;
                k += wide + gap - 1;
            }
            if (any) line += deep + between - 1;
        }
        return count;
    }

    /** One group at some wall, those away from the door first. */
    private boolean one(Chamber c, int wide, int deep, StoreyMaker.Group group) {
        int turn = m.dice.below(2) * 2;
        for (Side facing : new Side[]{c.in.opposite(), Side.of(c.in.ordinal() + 1 + turn), Side.of(c.in.ordinal() + 3 - turn), c.in})
            if (fill(c, facing, wide, deep, 0, 0, true, 1, group) > 0) return true;
        return false;
    }

    private static final Side BACK = Side.NORTH, OUT = Side.SOUTH;

    /** Desks in rows that face a board, with the teacher's before it. */
    private void classroom(Chamber c) {
        // The board hangs on the wall with the most room for it, and that is hardly ever the one with windows.
        Side front = c.in;
        int most = -1000;
        for (Side side : Side.values()) {
            int room = 0;
            for (int i : edge(c, side)) if (hangs(c, i, side)) room++;
            if (side == c.in.opposite()) room -= 3;
            // Nor is it a long one with no place for more than a row before it.
            if ((side.dx == 0 ? c.z1 - c.z0 : c.x1 - c.x0) < 7) room -= 100;
            if (room > most) {
                most = room;
                front = side;
            }
        }
        int[] edge = edge(c, front);
        int middle = edge.length / 2;
        for (int k = Math.max(0, middle - 2); k < Math.min(edge.length, middle + 2); k++) if (hangs(c, edge[k], front)) m.hang(Furniture.BOARD, edge[k], front.opposite());
        // Two blocks before it stay free but for the teacher.
        int at = edge[middle] - m.step[front.ordinal()];
        m.near(at, 0, 2, 2, 2, false, front.opposite(), s -> {
            s.put(Furniture.CHAIR, 0, 0, 0, OUT);
            s.put(Furniture.DESK, 0, 1, 0, BACK);
        });
        int[] before = new int[3 * edge.length];
        int kept = 0;
        for (int i : edge) for (int k = 0; k < 3; k++) {
            int cell = i - k * m.step[front.ordinal()];
            if (of[cell] != c.number || m.keep[cell]) continue;
            m.keep[cell] = true;
            before[kept++] = cell;
        }
        // Pupils look at the board: their chairs stand behind the desks.
        if (fill(c, front.opposite(), 2, 2, 1, 1, false, Math.max(20, c.area / 12), s -> {
            s.put(Furniture.DESK, 0, 0, 0, BACK);
            s.put(Furniture.CHAIR, 0, 1, 0, BACK);
            s.put(Furniture.CHAIR, 1, 1, 0, BACK);
        }) == 0) fill(c, front.opposite(), 1, 2, 1, 1, false, 20, s -> {
            s.put(Furniture.SMALL_TABLE, 0, 0, 0, BACK);
            s.put(Furniture.CHAIR, 0, 1, 0, BACK);
        });
        for (int k = 0; k < kept; k++) m.keep[before[k]] = false;
        one(c, 1, 1, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
    }

    /** The free blocks along one side of a room's box. */
    private int[] edge(Chamber c, Side side) {
        boolean across = side == Side.NORTH || side == Side.SOUTH;
        int count = across ? c.x1 - c.x0 + 1 : c.z1 - c.z0 + 1;
        int[] found = new int[count];
        for (int k = 0; k < count; k++) found[k] = across ? (side == Side.NORTH ? c.z0 : c.z1) * width + c.x0 + k : (c.z0 + k) * width + (side == Side.WEST ? c.x0 : c.x1);
        return found;
    }

    /** Whether something flat can hang in a free block of a room, out of the way of its door, at a wall on one side. */
    private boolean hangs(Chamber c, int i, Side side) { return m.free[i] && of[i] == c.number && !m.keep[i] && m.walls(i % width, i / width, 1, 1, side.opposite(), false); }

    /** A table to work at together, and books. */
    private void study(Chamber c) {
        for (Side side : Side.values()) fill(c, side, 2, 1, 0, 1, true, 2, s -> {
            s.put(Furniture.BOOKSHELF, 0, 0, 0, OUT);
            s.put(Furniture.BOOKSHELF, 1, 0, 0, OUT);
        });
        fill(c, c.in, 4, 2, 2, 1, false, 4, StoreyMaker::bigTable);
    }

    private void office(Chamber c) {
        one(c, 1, 1, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
        fill(c, c.in.opposite(), 2, 2, 2, 1, false, 4, s -> {
            s.put(Furniture.CHAIR, 0, 0, 0, OUT);
            s.put(Furniture.DESK, 0, 1, 0, BACK);
            s.put(Furniture.SCREEN, 0, 1, 1, BACK);
        });
    }

    /** Beds along the walls, head to the wall, each with something to put things on. */
    private void ward(Chamber c) {
        one(c, 1, 1, StoreyMaker::basin);
        StoreyMaker.Group bed = s -> {
            s.put(Furniture.COT, 1, 0, 0, OUT);
            s.put(Furniture.NIGHTSTAND, 0, 0, 0, OUT);
        };
        // Two rows that look at each other, along the longer walls.
        boolean wide = c.x1 - c.x0 >= c.z1 - c.z0;
        int most = Math.max(10, c.area / 16), beds = fill(c, wide ? Side.SOUTH : Side.EAST, 2, 2, 1, 1, true, most, bed);
        beds += fill(c, wide ? Side.NORTH : Side.WEST, 2, 2, 1, 1, true, most, bed);
        // Along a slanted wall hardly any fits, so there they stand in rows.
        if (beds < c.area / 24) beds += fill(c, wide ? Side.EAST : Side.SOUTH, 2, 2, 2, 1, false, c.area / 12 - beds, bed);
        // Nor does it in a room two blocks deep.
        if (beds == 0) one(c, 1, 2, s -> s.put(Furniture.COT, 0, 0, 0, OUT));
        one(c, 1, 1, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
    }

    /** One bed to lie on, a desk with a screen, a basin and a cabinet. */
    private void treatment(Chamber c) {
        one(c, 1, 2, s -> s.put(Furniture.COT, 0, 0, 0, OUT));
        one(c, 1, 1, StoreyMaker::basin);
        one(c, 2, 2, StoreyMaker::desk);
        one(c, 1, 1, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
    }

    private void waiting(Chamber c) {
        if (c.area >= 24) m.near(c.z() * width + c.x(), 0, 3, 4, 2, false, null, StoreyMaker::reception);
        for (Side side : Side.values()) fill(c, side, 3, 1, 0, 1, true, 2, s -> { for (int k = 0; k < 3; k++) s.put(Furniture.CHAIR, k, 0, 0, OUT); });
        fill(c, c.in, 1, 1, 9, 9, true, 1, StoreyMaker::plant);
    }

    /** A hotel room: a bath behind a door of its own, a bed or two, a desk and a wardrobe. */
    private void bedroom(Chamber c) {
        if (c.area >= 22) bath(c);
        boolean twin = c.area >= 34 && m.dice.chance(.4f);
        StoreyMaker.Group bed = s -> {
            s.put(Furniture.BED, 1, 0, 0, OUT);
            s.put(Furniture.NIGHTSTAND, 0, 0, 0, OUT);
            s.put(Furniture.PLANT, 0, 0, 1, OUT);
        };
        // In a room two blocks deep there is only space for the bed.
        if (!one(c, 2, 2, bed)) one(c, 1, 2, s -> s.put(Furniture.BED, 0, 0, 0, OUT));
        if (twin) one(c, 2, 2, bed);
        one(c, 2, 2, s -> {
            s.put(Furniture.DESK, 1, 0, 0, OUT);
            s.put(Furniture.SCREEN, 1, 0, 1, OUT);
            s.put(Furniture.CHAIR, 1, 1, 0, BACK);
        });
        if (!one(c, 3, 2, s -> {
            s.put(Furniture.WARDROBE, 2, 0, 0, OUT);
            // Its doors look into the room and not at a wall.
            s.keep(1, 1);
        })) one(c, 1, 1, s -> s.put(Furniture.CABINET, 0, 0, 0, OUT));
        if (c.area > 50) one(c, 3, 3, StoreyMaker::seats);
    }

    /** Two walls of its own in a corner of the room without windows, one with a door in it. */
    private void bath(Chamber c) {
        for (Side facing : new Side[]{c.in, Side.of(c.in.ordinal() + 1), Side.of(c.in.ordinal() + 3), c.in.opposite()}) for (int hand = 0; hand < 2; hand++) {
            boolean left = hand == 0;
            for (int z = c.z0; z <= c.z1 - 2; z++) for (int x = c.x0; x <= c.x1 - 2; x++) {
                if (of[z * width + x] != c.number || !m.walls(x, z, 3, 3, facing, false)) continue;
                Side side = left ? facing.left() : facing.right();
                if (!m.walls(x, z, 3, 3, side.opposite(), false)) continue;
                // A group is counted from the right of somebody who looks out of it.
                int near = left ? 2 : 0, far = 2 - near;
                if (m.place(x, z, facing, 3, 3, s -> {
                    s.put(Furniture.TOILET, near, 0, 0, OUT);
                    s.put(Furniture.BASIN, 1, 0, 0, OUT);
                    s.put(Furniture.TAP, 1, 0, 1, OUT);
                    for (int k = 0; k < 3; k++) s.wall(far, k);
                    s.wall(1, 2);
                    s.door(near, 2);
                })) return;
            }
        }
    }
}
