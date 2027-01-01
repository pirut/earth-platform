package io.earthplatform.minecraft.cubic.earth.rooms;

/** Hangs the doors of one floor and fills its rooms. */
final class Furnisher {
    /** Every block in front must be free, and stays free. */
    private static final int FRONT = 1;
    /** Every block of the back row must stand against a wall, not just one. */
    private static final int FLUSH = 2;
    /** Prefers a window behind it. */
    private static final int VIEW = 4;
    /** With {@link #FRONT}, leaves a second block free in front, to stand back from a worktop. */
    private static final int DEEP = 8;
    /** Rather not in a corner: with room on both sides one sees what it is. */
    private static final int OPEN = 16;
    private static final int TRIES = 6;

    final HomePlanner plan;
    private final Site site;
    final Layout layout;
    final Stairs stairs;
    private final byte[] room;
    final int floor;
    private final int height, entrance;
    private final Dice dice;
    /** Taken by furniture, two blocks high, or to be left free for walking. */
    private final boolean[] solid, high, keep, flat;
    /** Doors to hang once the home is settled: the block, then the way it leads and its hinge. */
    private final int[] doors = new int[64];
    private final boolean[] door;
    private int hung;
    private final int[] list, queue, seen;
    private int stamp, count, here;
    /** Blocks of the room that furniture stands on. */
    private int used;
    /** The pieces in the room: corner block, facing, width and depth. */
    private final int[] pieces = new int[256];
    private int placed;
    private final int[] spots = new int[TRIES];
    private final float[] values = new float[TRIES];
    /** Whether the piece being placed goes in however full the room is, and whether it is a rail, which nobody has to walk up to. */
    private boolean needed, rail;
    /** How high the piece being placed is. */
    private int size;
    /** Where the last piece went. */
    private int at;
    private Side facing;

    Furnisher(HomePlanner plan, Site site, Layout layout, Stairs stairs, int floor, int entrance, Dice dice) {
        this.plan = plan;
        this.site = site;
        this.layout = layout;
        this.stairs = stairs;
        this.floor = floor;
        this.entrance = floor == 0 ? entrance : -1;
        this.dice = dice;
        room = layout.room;
        height = site.shape.floorHeight(floor);
        solid = new boolean[site.size];
        high = new boolean[site.size];
        keep = new boolean[site.size];
        flat = new boolean[site.size];
        door = new boolean[site.size];
        list = new int[site.size];
        queue = new int[site.size];
        seen = new int[site.size];
    }

    /** Makes every doorway. False if a room the layout counts on cannot be given one. */
    boolean hangDoors() {
        int reached = 0;
        for (int k = 0; k < layout.reached; k++) reached |= 1 << layout.order[k];
        java.util.Arrays.fill(layout.gap, false);
        if (entrance >= 0) keep[entrance] = true;
        for (int end : stairs.ends[floor]) keep[end] = true;
        for (int k = 1; k < layout.reached; k++) if (!connect(layout.from[layout.order[k]], layout.order[k], true)) return false;
        // Kitchens, dining rooms and living rooms often open into each other as well.
        for (int a = 0; a < layout.rooms; a++) for (int b = a + 1; b < layout.rooms; b++)
            if ((reached >> a & reached >> b & 1) != 0 && layout.from[a] != b && layout.from[b] != a && a > 0
                    && layout.type[a].open() && layout.type[b].open() && layout.contact(a, b) > 0 && dice.chance(.6f)) connect(a, b, false);
        for (int i : site.blocks) if (room[i] >= 0 && (reached >> room[i] & 1) == 0) room[i] = -1;
        clearStubs();
        return true;
    }

    /** Gives bits of wall that part nothing, and hold no door, to the room they stand in. */
    private void clearStubs() {
        for (boolean more = true; more; ) {
            more = false;
            for (int i : site.blocks) {
                if (room[i] >= 0 || layout.gap[i] || stairs.use[floor][i] != Stairs.NONE) continue;
                int one = -1;
                boolean needed = false;
                for (int row = i - site.stride; row <= i + site.stride; row += site.stride) for (int c = row - 1; c <= row + 1; c++) {
                    needed |= layout.gap[c] || Stairs.taken(stairs.use[floor][c]) || room[c] >= 0 && one >= 0 && room[c] != one;
                    if (room[c] >= 0) one = room[c];
                }
                boolean touches = false;
                for (int s : site.step) touches |= room[i + s] >= 0;
                if (needed || !touches) continue;
                room[i] = (byte) one;
                layout.area[one]++;
                more = true;
            }
        }
    }

    void run() {
        for (int k = 0; k < hung; k++) for (int h = 1; h <= 2; h++)
            plan.put(floor, h, doors[k] >> 3, HomeCell.door(Side.of(doors[k]), h == 2, (doors[k] & 4) != 0, false));
        // The kitchen and dining room come first: if the table does not fit there, it goes in the living room.
        for (int turn = 0; turn < 2; turn++) for (int k = 0; k < layout.reached; k++) {
            here = layout.order[k];
            if ((layout.type[here] == Room.KITCHEN || layout.type[here] == Room.DINING) != (turn == 0)) continue;
            count = used = placed = 0;
            for (int i : site.blocks) if (room[i] == here) list[count++] = i;
            railings();
            // They stand in nobody's way, so they don't count.
            used = placed = 0;
            fill(layout.type[here]);
            lights();
            dress(layout.type[here]);
        }
        brighten();
    }

    private boolean connect(int a, int b, boolean needed) {
        Room from = layout.type[a], to = layout.type[b];
        boolean arch = from.open() && to.open() && dice.chance(.55f);
        int best = -1, way = 0, kind = 0;
        // First a doorway with solid wall on both sides, then one right beside another, then a mere opening.
        for (; kind < (needed ? 3 : 1) && best < 0; kind++) {
            float most = Float.NEGATIVE_INFINITY;
            for (int i : site.blocks) {
                if (room[i] >= 0 || layout.gap[i]) continue;
                for (int s = 0; s < 4; s++) {
                    int step = site.step[s], across = site.step[s + 1 & 3];
                    if (room[i - step] != a || room[i + step] != b) continue;
                    boolean beside = layout.gap[i + across] || layout.gap[i - across];
                    if (kind == 0 && beside || (kind < 2 ? !layout.doorway(i, s) : !layout.opening(i, s))) continue;
                    // Never take the wall a door hangs on.
                    if (kind == 2 && (door[i + across] || door[i - across])) continue;
                    // A door near a corner leaves the longest walls free for furniture.
                    float value = dice.unit() * 3 + (wall(i + step + across) || wall(i + step - across) ? 3 : 0)
                            + (wall(i - step + across) || wall(i - step - across) ? 1.5f : 0);
                    if (value > most) {
                        most = value;
                        best = i;
                        way = s;
                    }
                }
            }
        }
        if (best < 0) return false;
        int step = site.step[way], across = site.step[way + 1 & 3];
        if (kind == 3 && !(from.open() && to.open())) {
            if (moved(best, -step, across, a, b) || moved(best, step, across, b, a)) return true;
            if (framed(best, step, across, b) || framed(best, -step, across, a)) kind = 2;
        }
        boolean beside = layout.gap[best + across] || layout.gap[best - across];
        boolean byArch = layout.gap[best + across] && !door[best + across] || layout.gap[best - across] && !door[best - across];
        open(best, step);
        if (kind == 3 || byArch) return true;
        if (arch && !beside) {
            for (int wide = best + across, k = 0; k < 2; k++, wide = best - across) {
                int past = wide + wide - best;
                if (room[wide - step] == a && room[wide + step] == b && site.inside[wide] && layout.doorway(wide, way) && !layout.gap[past]) {
                    open(wide, step);
                    break;
                }
            }
            return true;
        }
        door[best] = true;
        doors[hung++] = best << 3 | (wall(best + step + across) ? 4 : 0) | way;
        return true;
    }

    /**
     * At the end of a passage there is often no wall beside the way through, but there is one block further back in the passage: the door goes
     * there, and what was to be the way through belongs to the room behind it.
     *
     * @param back the way from the opening into the passage
     */
    private boolean moved(int opening, int back, int across, int passage, int behind) {
        int cell = opening + back;
        if (room[cell + back] != passage || keep[cell] || layout.gap[cell + back] || !wall(cell + across) || !wall(cell - across)) return false;
        // The stairs begin or end there.
        for (int end : stairs.ends[floor]) if (end == cell) return false;
        for (int side = -across, k = 0; k < 2; side = across, k++) if (room[opening + side] != behind && !wall(opening + side)) return false;
        room[opening] = (byte) behind;
        room[cell] = -1;
        layout.area[behind]++;
        layout.area[passage]--;
        open(cell, back);
        door[cell] = true;
        int way = 0;
        while (site.step[way] != -back) way++;
        doors[hung++] = cell << 3 | (wall(opening + across) ? 4 : 0) | way;
        return true;
    }

    /**
     * Puts a block of wall on either side of a way through that has none, so that a door can hang there. It is taken from a corner of the room
     * the way leads to, which has to be as easy to walk about in as before.
     */
    private boolean framed(int opening, int on, int across, int into) {
        if (layout.area[into] < 16) return false;
        boolean[] left = new boolean[site.size];
        for (int i : site.blocks) left[i] = room[i] == into && i != opening - across && i != opening + across;
        if (site.largestSquare(left, new byte[site.size]) < 3) return false;
        for (int turn = 0; turn < 2; turn++) for (int side = -across, k = 0; k < 2; side = across, k++) {
            int cell = opening + side;
            if (turn == 1) {
                if (wall(cell)) continue;
                room[cell] = -1;
                layout.area[into]--;
            } else if (!wall(cell) && (room[cell] != into || keep[cell] || (site.beside[cell] >> floor & 1) != 0 || room[cell + on] != into || room[cell + 2 * on] != into
                    || room[cell + side] == into && room[cell + side + on] != into || room[cell - on] >= 0)) return false;
        }
        return true;
    }

    private void open(int cell, int step) {
        layout.gap[cell] = true;
        keep[cell - step] = true;
        keep[cell + step] = true;
    }

    /** Solid from floor to ceiling: an outer wall or an inner one, but no doorway and nothing of the stairs. */
    private boolean wall(int cell) {
        return room[cell] < 0 && !layout.gap[cell]
                && (site.inside[cell] ? !Stairs.taken(stairs.use[floor][cell]) : site.outerWall[cell] && (floor > 0 || !plan.leadsOut(cell)));
    }

    /** Whether something can hang on a wall at a height: it has to go up that far, and have no window. */
    private boolean holds(int h, int cell) { return wall(cell) && !layout.window(cell) && h <= site.clear(floor, cell); }

    /** Nothing goes before glass that reaches the floor, where people outside would see its back, unless the room is no use without it. */
    private boolean free(int cell) {
        return room[cell] == here && !solid[cell] && !keep[cell] && (needed || (site.shown[cell] >> floor & 1) == 0);
    }

    private boolean byWindow(int cell) {
        return (site.beside[cell] >> floor & 1) != 0;
    }

    /** True if every free block of the room can be walked to from every other. */
    private boolean whole() {
        int open = 0, start = -1;
        for (int k = 0; k < count; k++) if (!solid[list[k]]) {
            open++;
            start = list[k];
        }
        if (start < 0) return false;
        int found = 0, head = 0;
        stamp++;
        seen[start] = stamp;
        queue[found++] = start;
        while (head < found) {
            int c = queue[head++];
            for (int s : site.step) if (room[c + s] == here && !solid[c + s] && seen[c + s] != stamp) {
                seen[c + s] = stamp;
                queue[found++] = c + s;
            }
        }
        return found == open;
    }

    /** Finds the best place against a wall for something this big and takes it. */
    private boolean take(int width, int depth, boolean tall, int flags) {
        java.util.Arrays.fill(values, Float.NEGATIVE_INFINITY);
        for (int k = 0; k < count; k++) for (int f = 0; f < 4; f++) {
            float value = judge(list[k], f, width, depth, tall, flags);
            if (!(value > values[TRIES - 1])) continue;
            int slot = TRIES - 1;
            for (; slot > 0 && values[slot - 1] < value; slot--) {
                values[slot] = values[slot - 1];
                spots[slot] = spots[slot - 1];
            }
            values[slot] = value;
            spots[slot] = list[k] * 4 + f;
        }
        for (int k = 0; k < TRIES && values[k] > Float.NEGATIVE_INFINITY; k++)
            if (occupy(spots[k] >> 2, spots[k] & 3, width, depth, tall, (flags & DEEP) != 0 ? 2 : (flags & FRONT) != 0 ? 1 : 0)) return true;
        return false;
    }

    private float judge(int cell, int f, int width, int depth, boolean tall, int flags) {
        int ahead = site.step[f], right = site.step[f + 1 & 3], backed = 0, view = 0;
        for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) {
            int c = cell + right * w + ahead * d;
            if (!free(c) || tall && byWindow(c) || site.clear(floor, c) < size) return Float.NEGATIVE_INFINITY;
        }
        int clear = 0;
        if ((flags & DEEP) != 0) for (int w = 0; w < width; w++) {
            int back = cell + right * w + ahead * (depth + 1);
            if (room[back - ahead] != here || room[back] != here || solid[back]) return Float.NEGATIVE_INFINITY;
        }
        for (int w = 0; w < width; w++) {
            int back = cell + right * w - ahead, front = cell + right * w + ahead * depth;
            if (wall(back)) backed++;
            if (layout.window(back)) view++;
            if (room[front] == here && !solid[front]) clear++;
        }
        if (backed == 0 || (flags & FLUSH) != 0 && backed < width || clear == 0 || (flags & FRONT) != 0 && clear < width)
            return Float.NEGATIVE_INFINITY;
        float value = backed * 2f / width + clear * 1f / width + dice.unit() * 2.5f;
        for (int beside = cell - right, k = 0; k < 2; beside = cell + right * width, k++)
            if ((flags & OPEN) == 0 ? wall(beside) : room[beside] == here && !solid[beside]) value += 1.5f;
        if ((flags & VIEW) != 0 && view > 0) value += 2.5f;
        // Only after the dice, so that the rest of the home stays as it would be.
        return tall && byDoor(cell, f, width, depth) ? Float.NEGATIVE_INFINITY : value;
    }

    /** Whether something would stand beside a door, if only across a corner: whoever comes in should see the room, and not the side of a cupboard. */
    private boolean byDoor(int cell, int f, int width, int depth) {
        int ahead = site.step[f], right = site.step[f + 1 & 3];
        for (int w = -1; w <= width; w++) for (int d = -1; d <= depth; d++) if (layout.gap[cell + right * w + ahead * d] || cell + right * w + ahead * d == entrance) return true;
        return false;
    }

    /** Whether one can walk up to a piece from some side. */
    private boolean within(int cell, int f, int width, int depth) {
        int ahead = site.step[f], right = site.step[f + 1 & 3];
        for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) for (int s : site.step) {
            int c = cell + right * w + ahead * d + s;
            if (room[c] == here && !solid[c]) return true;
        }
        return false;
    }

    /** Whether the table of a room has its place, if that is where people eat. */
    private boolean eaten;

    private boolean shutsOff() {
        for (int k = 0; k < placed; k++) if (!within(pieces[k] >> 8, pieces[k] >> 6 & 3, pieces[k] >> 3 & 7, pieces[k] & 7)) return true;
        return false;
    }

    /** Takes the blocks for a piece if the room can still be walked. Half of a small room stays free, so past that a piece is left out. {@code front} rows before it stay free. */
    private boolean occupy(int cell, int f, int width, int depth, boolean tall, int front) {
        int ahead = site.step[f], right = site.step[f + 1 & 3], more = width * depth;
        // A small living room is also the way through the house, but people have to eat somewhere.
        int most = !layout.type[here].lounge() || count >= 40 || here == layout.dining && !eaten ? 50 : count < 20 ? 36 : 42;
        if (used > 0 && !needed && (used + more) * 100 > count * most) return false;
        for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) solid[cell + right * w + ahead * d] = true;
        if (!whole() || !rail && !within(cell, f, width, depth) || shutsOff()) {
            for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) solid[cell + right * w + ahead * d] = false;
            return false;
        }
        used += more;
        if (!rail && placed < pieces.length) pieces[placed++] = cell << 8 | f << 6 | width << 3 | depth;
        for (int w = 0; w < width; w++) {
            if (tall) for (int d = 0; d < depth; d++) high[cell + right * w + ahead * d] = true;
            for (int d = 0; d < front; d++) keep[cell + right * w + ahead * (depth + d)] = true;
        }
        at = cell;
        facing = Side.of(f);
        return true;
    }

    private void write(Furniture kind, int cell, Side side) {
        for (int part = 0; part < kind.parts(); part++) {
            int c = cell + kind.partX(side, part) + kind.partZ(side, part) * site.stride;
            plan.put(floor, 1 + kind.partY(part), c, HomeCell.piece(kind, side, part));
            flat[c] = kind.flat();
        }
    }

    private boolean place(Furniture kind, int flags) {
        size = kind.height;
        boolean taken = take(kind.width, kind.depth, kind.tall(), flags);
        size = 0;
        if (!taken) return false;
        write(kind, at, facing);
        return true;
    }

    /** For what a room is no use without, however small it is. */
    private boolean must(Furniture kind, int flags) {
        needed = true;
        boolean placed = place(kind, flags);
        needed = false;
        return placed;
    }

    /** Puts a one-block piece in a given block. */
    private boolean set(Furniture kind, int cell, Side side) {
        if (!free(cell) || kind.tall() && byWindow(cell) || !occupy(cell, side.ordinal(), 1, 1, kind.tall(), 0)) return false;
        write(kind, cell, side);
        return true;
    }

    private void lamp(int cell) {
        plan.put(floor, 2, cell, HomeCell.light(Mount.TABLE, Side.NORTH));
        high[cell] = true;
    }

    private void fill(Room type) {
        int area = layout.area[here];
        eaten = false;
        switch (type) {
            case BEDROOM -> bedroom(area);
            case BATHROOM -> bathroom(area);
            case TOILET -> {
                must(Furniture.TOILET, FRONT);
                place(Furniture.BASIN, FRONT);
            }
            case KITCHEN -> {
                kitchen(area >= 14 ? 6 : 5);
                if (here == layout.dining && !table()) eatInTheLivingRoom();
                if (area >= 14) place(Furniture.CABINET, FRONT);
                if (area >= 18 && dice.chance(.5f)) place(Furniture.PLANT, VIEW);
            }
            case DINING -> {
                if (!table()) eatInTheLivingRoom();
                sideboard();
                place(Furniture.CABINET, FRONT | FLUSH);
                if (area >= 14) place(Furniture.BIG_PLANT, 0);
                if (area >= 22) place(Furniture.CABINET, FRONT | FLUSH);
                if (area >= 26) place(Furniture.PLANT, VIEW);
                rug(area >= 20 ? Furniture.BIG_RUG : Furniture.RUG);
            }
            case LIVING -> living(area);
            case GREAT_ROOM -> {
                // In a small one the sink and the stove go first, or the table takes the last wall for them.
                boolean tight = area < 20;
                if (tight) kitchen(2);
                if (here == layout.dining && table()) layout.dining = -1;
                if (!tight) kitchen(5);
                living(area - 8);
            }
            case STUDIO -> {
                bed(false);
                // Little room is left, so a place to eat comes before a long worktop.
                boolean fed = here == layout.dining && table();
                if (fed) layout.dining = -1;
                kitchen(fed ? 3 : 4);
                if (area >= 24) place(Furniture.WARDROBE, FRONT | FLUSH);
                living(area - 16);
            }
            case STUDY -> {
                if (place(Furniture.DESK, FLUSH | VIEW)) seat();
                place(Furniture.BOOKSHELF, FRONT);
                if (area >= 7) place(Furniture.BOOKSHELF, FRONT);
                if (area >= 9) place(Furniture.ARMCHAIR, 0);
                if (area >= 11) place(Furniture.FLOOR_LAMP, 0);
                for (int n = 14; n <= Math.min(area, 38); n += 8) place(Furniture.BOOKSHELF, FRONT);
                if (area >= 16) place(Furniture.BIG_PLANT, 0);
                if (area >= 24) place(Furniture.SOFA, FRONT | FLUSH);
                rug(area >= 24 ? Furniture.LARGE_RUG : area >= 16 ? Furniture.BIG_RUG : Furniture.RUG);
            }
            case STORE -> {
                boolean dressing = here > 0 && layout.type[layout.from[here]] == Room.BEDROOM;
                if (area > 2 && !(dressing && area > 5 && place(Furniture.WARDROBE, FRONT | FLUSH))) place(Furniture.CABINET, 0);
                if (area > 5) place(Furniture.DRESSER, FRONT | FLUSH);
                if (area > 8) place(Furniture.CABINET, 0);
                if (area > 12) place(Furniture.WARDROBE, FRONT | FLUSH);
                if (area <= 5) shelves();
            }
            case HALL, LANDING -> {
                if (area >= 10 && dice.chance(.6f)) sideboard();
                else if (area >= 6) place(Furniture.SMALL_TABLE, 0);
                if (area >= 9) place(dice.chance(.5f) ? Furniture.PLANT : Furniture.CHAIR, 0);
                if (area >= 12) place(Furniture.BOOKSHELF, FRONT);
                if (area >= 18) place(Furniture.BIG_PLANT, 0);
                if (area >= 22 && place(Furniture.SOFA, FRONT | FLUSH)) place(Furniture.BOOKSHELF, FRONT | FLUSH);
                if (area >= 30) place(Furniture.ARMCHAIR, VIEW);
                corners(area - 34, false);
                if (area >= 14) rug(area >= 26 ? Furniture.LARGE_RUG : Furniture.RUG);
            }
        }
    }

    private void eatInTheLivingRoom() {
        for (int r = 0; r < layout.rooms; r++) if (layout.type[r].lounge()) layout.dining = r;
    }

    /** Fences the stair opening off wherever that leaves the rest of the room to walk on. */
    private void railings() {
        if (floor == 0 || here > 0) return;
        needed = rail = true;
        // Along a dead end only the last block can be fenced at first, then the one before it.
        for (boolean more = true; more; ) {
            more = false;
            for (int k = 0; k < count; k++) for (int s = 0; s < 4; s++) {
                int c = list[k];
                more |= site.inside[c + site.step[s]] && stairs.open(floor, c + site.step[s]) && set(Furniture.RAILING, c, Side.of(s));
            }
        }
        needed = rail = false;
    }

    private void bed(boolean twin) {
        boolean placed = twin && take(2, 2, false, FLUSH | OPEN);
        if (placed) {
            write(Furniture.BED, at, facing);
            write(Furniture.BED, at + site.step[facing.right().ordinal()], facing);
        } else {
            twin = false;
            // Where people sleep, cook and eat in one room it stands in a corner.
            placed = layout.type[here] != Room.STUDIO && place(Furniture.BED, FLUSH | OPEN) || place(Furniture.BED, 0) || must(Furniture.BED, 0);
        }
        if (!placed) return;
        int pillow = at, right = site.step[facing.right().ordinal()];
        Side side = facing;
        boolean first = set(Furniture.NIGHTSTAND, pillow - right, side);
        if (first) lamp(pillow - right);
        int other = pillow + right * (twin ? 2 : 1);
        if ((twin || !first) && set(Furniture.NIGHTSTAND, other, side) && !first) lamp(other);
    }

    private void bedroom(int area) {
        bed(area >= 10);
        // In a small room one wardrobe is enough, and a shelf would hide the bed.
        if ((area < 16 || !place(Furniture.WIDE_WARDROBE, FRONT | FLUSH)) && !place(Furniture.WARDROBE, FRONT | FLUSH) && area >= 14) place(Furniture.CABINET, FRONT);
        if (area >= 14 && dice.chance(.6f) && place(Furniture.DESK, FLUSH | VIEW)) seat();
        else if (area >= 16) sideboard();
        if (area >= 18 && dice.chance(.6f)) place(Furniture.BOOKSHELF, FRONT);
        if (area >= 18) place(dice.chance(.5f) ? Furniture.ARMCHAIR : Furniture.PLANT, VIEW);
        if (area >= 22) place(Furniture.BIG_PLANT, 0);
        if (area >= 24) place(Furniture.FLOOR_LAMP, 0);
        if (area >= 32 && place(Furniture.SOFA, FRONT | FLUSH)) corner(false);
        corners(area - 36, false);
        rug(area >= 26 ? Furniture.LARGE_RUG : area >= 14 ? Furniture.BIG_RUG : Furniture.RUG);
    }

    private void bathroom(int area) {
        if (area >= 6) place(Furniture.BATH, FLUSH);
        must(Furniture.TOILET, FRONT);
        place(Furniture.BASIN, FRONT);
        if (area >= 9) place(Furniture.CABINET, FRONT);
        if (area >= 12) place(Furniture.PLANT, VIEW);
    }

    /** Lays the units along the longest free wall with two blocks of floor in front, the sink under a window if there is one. */
    private void kitchen(int most) {
        int start = -1, way = 0, length = 0;
        float best = 0;
        for (int k = 0; k < count; k++) for (int f = 0; f < 4; f++) {
            int right = site.step[f + 1 & 3], n = 0, view = 0;
            for (int c = list[k]; n < most && unit(c, f); c += right, n++) if (layout.window(c - site.step[f])) view = 1;
            float value = n + view + dice.unit() + (n > 0 && wall(list[k] - right) ? .7f : 0);
            if (n > 0 && value > best) {
                best = value;
                start = list[k];
                way = f;
                length = n;
            }
        }
        boolean sink = false, stove = false, fridge = false;
        if (start >= 0) {
            int right = site.step[way + 1 & 3], ahead = site.step[way], wet = -1;
            Side side = Side.of(way);
            for (int n = 0; n < length; n++) if (layout.window(start + right * n - ahead)
                    && (wet < 0 || Math.abs(2 * n - length) < Math.abs(2 * wet - length))) wet = n;
            if (wet < 0) wet = length / 2;
            sink = unitAt(Furniture.SINK, start + right * wet, side);
            int hot = wet >= length - 1 - wet ? 0 : length - 1, cold = hot == 0 ? length - 1 : 0;
            // Leave a worktop between the sink and the stove where the wall is long enough.
            if (Math.abs(hot - wet) > 2) hot += hot == 0 ? 1 : -1;
            if (hot != wet) stove = unitAt(Furniture.STOVE, start + right * hot, side);
            // At the end of the row, or further in where a door is beside that.
            for (int n = cold; length >= 4 && !fridge && n != wet && n != hot; n += cold == 0 ? 1 : -1) fridge = !byWindow(start + right * n) && unitAt(Furniture.FRIDGE, start + right * n, side);
            for (int n = 0; n < length; n++) unitAt(Furniture.COUNTER, start + right * n, side);
        }
        if (!sink && !must(Furniture.SINK, FRONT | DEEP | VIEW)) must(Furniture.SINK, FRONT | VIEW);
        if (!stove && !must(Furniture.STOVE, FRONT | DEEP)) must(Furniture.STOVE, FRONT);
        if (!fridge) place(Furniture.FRIDGE, FRONT);
        if (length < 4) place(Furniture.COUNTER, FRONT | DEEP);
    }

    private boolean unit(int cell, int f) {
        int front = cell + site.step[f], back = front + site.step[f];
        return free(cell) && wall(cell - site.step[f]) && room[front] == here && !solid[front] && room[back] == here && !solid[back];
    }

    private boolean unitAt(Furniture kind, int cell, Side side) {
        if (!free(cell) || kind.tall() && byDoor(cell, side.ordinal(), 1, 1) || !occupy(cell, side.ordinal(), 1, 1, kind.tall(), 2)) return false;
        write(kind, cell, side);
        return true;
    }

    /** A chair on the near side of the desk just placed. */
    private void seat() {
        int ahead = site.step[facing.ordinal()], right = site.step[facing.right().ordinal()], desk = at;
        Side back = facing.opposite();
        if (!set(Furniture.CHAIR, desk + ahead, back)) set(Furniture.CHAIR, desk + ahead + right, back);
    }

    private void living(int area) {
        // The table needs the most open floor, so it goes first.
        if (here == layout.dining) table();
        eaten = true;
        boolean wide = area >= 15 && place(Furniture.WIDE_SOFA, FRONT | FLUSH), sofa = wide || place(Furniture.SOFA, FRONT | FLUSH) || place(Furniture.SOFA, FRONT);
        int low = -1;
        Side along = facing;
        if (sofa) {
            int right = site.step[facing.right().ordinal()], seat = at;
            low = corner(wide);
            if (area >= 14) armchair(low, along);
            if (set(Furniture.SMALL_TABLE, seat - right, along)) lamp(seat - right);
        }
        boolean hearth = area >= 20 && height > 3 && place(Furniture.FIREPLACE, FRONT | FLUSH);
        for (int n = 0, shelves = area >= 22 ? 2 : 1; n < shelves; n++) place(Furniture.BOOKSHELF, FRONT | FLUSH);
        if (area >= 20) place(Furniture.FLOOR_LAMP, 0);
        if (area >= 20) place(Furniture.PLANT, VIEW);
        if (area >= 24) place(Furniture.BIG_PLANT, 0);
        if (area >= 30 || !hearth && area >= 18) sideboard();
        corners(area - 46, true);
        Furniture rug = area >= 20 ? Furniture.LARGE_RUG : area >= 14 ? Furniture.BIG_RUG : Furniture.RUG;
        if (low < 0 || !round(low, along, Furniture.LARGE_RUG) && !round(low, along, Furniture.BIG_RUG)) rug(rug);
    }

    /** A large room has a corner for each thing people do in it. */
    private void corners(int area, boolean table) {
        if (area <= 0) return;
        for (int left = area, corner = dice.below(4); left > 0; left -= 26, corner++) switch (corner & 3) {
            case 0 -> {
                if (!place(Furniture.WIDE_SOFA, FRONT | FLUSH)) break;
                Side side = facing;
                armchair(corner(true), side);
                place(Furniture.FLOOR_LAMP, 0);
            }
            case 1 -> {
                if (place(Furniture.DESK, FLUSH | VIEW)) seat();
                place(Furniture.CABINET, FRONT | FLUSH);
                place(Furniture.PLANT, VIEW);
            }
            case 2 -> {
                for (int n = 0; n < 3; n++) place(Furniture.BOOKSHELF, FRONT | FLUSH);
                place(Furniture.ARMCHAIR, VIEW);
            }
            default -> {
                sideboard();
                place(Furniture.BIG_PLANT, 0);
                if (table && left > 26) dine(Furniture.SMALL_TABLE, Furniture.CHAIR);
            }
        }
    }

    /** A low table before the sofa just placed, with a way between them. Gives the block it stands in, or -1. */
    private int corner(boolean wide) {
        int right = site.step[facing.right().ordinal()], low = at + site.step[facing.ordinal()] * 2;
        Side side = facing;
        if (set(Furniture.COFFEE_TABLE, low + right, side)) return low + right;
        return set(Furniture.COFFEE_TABLE, low, side) ? low : wide && set(Furniture.COFFEE_TABLE, low + 2 * right, side) ? low + 2 * right : -1;
    }

    /** An armchair at one end of a low table, which it looks at. */
    private void armchair(int table, Side sofa) {
        if (table < 0) return;
        int right = site.step[sofa.right().ordinal()];
        if (!set(Furniture.ARMCHAIR, table + right, sofa.right().opposite())) set(Furniture.ARMCHAIR, table - right, sofa.right());
    }

    /** Lays a rug under a low table and what stands round it. False if it would not lie flat within the room, or hardly be seen. */
    private boolean round(int table, Side side, Furniture kind) {
        for (int shift = 1; shift <= kind.width - 2; shift++) {
            int corner = table - site.step[side.right().ordinal()] * shift - site.step[side.ordinal()], seen = 0;
            boolean fits = true;
            for (int part = 0; part < kind.parts() && fits; part++) {
                int c = corner + kind.partX(side, part) + kind.partZ(side, part) * site.stride;
                fits = c >= 0 && c < room.length && room[c] == here;
                if (fits && !solid[c]) seen++;
            }
            if (!fits || seen * 3 < kind.parts() * 2) continue;
            for (int part = 0; part < kind.parts(); part++) {
                int c = corner + kind.partX(side, part) + kind.partZ(side, part) * site.stride;
                if (plan.get(floor, 1, c) == HomeCell.AIR) plan.put(floor, 1, c, HomeCell.piece(kind, side, part));
            }
            return true;
        }
        return false;
    }

    /** A low cabinet. */
    private void sideboard() { place(Furniture.DRESSER, FRONT | FLUSH); }

    private boolean table() {
        int area = layout.area[here];
        // The big one would fill a living room, and only suits a dining room.
        return area >= 30 && !layout.type[here].lounge() && dine(Furniture.BIG_TABLE, Furniture.CHAIR) || area >= 10 && dine(Furniture.TABLE, Furniture.CHAIR) || dine(Furniture.SMALL_TABLE, Furniture.CHAIR);
    }

    /** Stands a table where the most chairs fit round it, with a chair at each free side. */
    private boolean dine(Furniture kind, Furniture seat) {
        int spot = -1, way = 0;
        float best = 1.9f;
        for (int k = 0; k < count; k++) for (int f = 0; f < (kind == Furniture.TABLE ? 2 : 1); f++) {
            int ahead = site.step[f], right = site.step[f + 1 & 3], chairs = 0, clear = 0;
            boolean fits = true;
            for (int w = 0; w < kind.width && fits; w++) for (int d = 0; d < kind.depth && fits; d++)
                fits = free(list[k] + right * w + ahead * d);
            if (!fits) continue;
            for (int w = -1; w <= kind.width; w++) for (int d = -1; d <= kind.depth; d++) {
                int c = list[k] + right * w + ahead * d;
                boolean across = w < 0 || w >= kind.width, along = d < 0 || d >= kind.depth;
                if (!across && !along) continue;
                if (room[c] == here && !solid[c]) {
                    clear++;
                    if (across != along && !keep[c]) chairs++;
                }
            }
            float value = Math.min(chairs, 6) + clear * .25f + dice.unit() * 1.5f;
            if (chairs >= 2 && value > best) {
                best = value;
                spot = list[k];
                way = f;
            }
        }
        if (spot < 0 || !occupy(spot, way, kind.width, kind.depth, false, 0)) return false;
        Side side = Side.of(way);
        int ahead = site.step[way], right = site.step[way + 1 & 3], chairs = 0, most = layout.type[here].lounge() ? 4 : 6;
        for (int d = 0; d < kind.depth; d++) {
            if (chair(seat, spot - right + ahead * d, side.right(), chairs)) chairs++;
            if (chair(seat, spot + right * kind.width + ahead * d, side.left(), chairs)) chairs++;
        }
        for (int w = 0; w < kind.width && chairs < most; w++) {
            if ((chairs < 2 || dice.chance(.5f)) && chair(seat, spot + right * w - ahead, side, chairs)) chairs++;
            if ((chairs < 2 || dice.chance(.5f)) && chair(seat, spot + right * w + ahead * kind.depth, side.opposite(), chairs)) chairs++;
        }
        if (chairs == 0) {
            // A table nobody can sit at is no dining table.
            for (int w = 0; w < kind.width; w++) for (int d = 0; d < kind.depth; d++) solid[spot + right * w + ahead * d] = false;
            used -= kind.width * kind.depth;
            placed--;
            return false;
        }
        write(kind, spot, side);
        return true;
    }

    /** A table is no use with fewer than two chairs. */
    private boolean chair(Furniture kind, int cell, Side side, int others) {
        needed = others < 2;
        boolean placed = set(kind, cell, side);
        needed = false;
        return placed;
    }

    /** Lays a rug on open floor, as near the middle of the room as it goes. */
    private void rug(Furniture kind) {
        if (!dice.chance(.85f)) return;
        long sumX = 0, sumZ = 0;
        for (int k = 0; k < count; k++) {
            sumX += site.x(list[k]);
            sumZ += site.z(list[k]);
        }
        float x = (float) sumX / count, z = (float) sumZ / count, best = Float.MAX_VALUE;
        int spot = -1, way = 0;
        for (int k = 0; k < count; k++) for (int f = 0; f < 2; f++) {
            boolean fits = true;
            for (int part = 0; part < kind.parts() && fits; part++) {
                int c = list[k] + kind.partX(Side.of(f), part) + kind.partZ(Side.of(f), part) * site.stride;
                fits = room[c] == here && !solid[c];
            }
            if (!fits) continue;
            int last = kind.parts() - 1;
            float dx = site.x(list[k]) + kind.partX(Side.of(f), last) * .5f - x, dz = site.z(list[k]) + kind.partZ(Side.of(f), last) * .5f - z;
            float value = dx * dx + dz * dz;
            if (value < best) {
                best = value;
                spot = list[k];
                way = f;
            }
        }
        if (spot >= 0) write(kind, spot, Side.of(way));
        else if (kind == Furniture.LARGE_RUG) rug(Furniture.BIG_RUG);
        else if (kind == Furniture.BIG_RUG) rug(Furniture.RUG);
    }

    /** One fixed light for a small room, more for a big one, as far apart as they go. */
    private void lights() {
        int x0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z0 = x0, z1 = x1;
        for (int k = 0; k < count; k++) {
            x0 = Math.min(x0, site.x(list[k]));
            x1 = Math.max(x1, site.x(list[k]));
            z0 = Math.min(z0, site.z(list[k]));
            z1 = Math.max(z1, site.z(list[k]));
        }
        // One in the middle does not reach the ends of a long passage. It takes one more for each.
        int wanted = 1 + Math.max(count / 26, (x1 - x0 + z1 - z0) / 22 * 2), placed = 0;
        int[] lit = new int[wanted];
        // Lamps hang where three blocks are clear. In a room with no such place, or none left there, they go on a wall.
        boolean hanging = false;
        for (int k = 0; k < count && !hanging; k++) hanging = hangs(list[k]);
        while (placed < wanted) {
            int best = -1, way = 0;
            float most = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < count; k++) {
                int c = list[k], side = -1;
                if (hanging) {
                    if (!hangs(c)) continue;
                    side = 0;
                } else {
                    if (high[c] || height > 3 && !clear(2, c)) continue;
                    for (int s = 0; s < 4; s++) if (holds(2, c + site.step[s])) side = s;
                    if (side < 0) continue;
                }
                float apart = 0;
                if (placed == 0) for (int j = 0; j < count; j++) apart -= gap(c, list[j]) / (float) count;
                else {
                    apart = Float.MAX_VALUE;
                    for (int j = 0; j < placed; j++) apart = Math.min(apart, gap(c, lit[j]));
                    if (apart < 3) continue;
                }
                // Best of all it lies in the ceiling, where nobody sees it from upstairs.
                if (hanging && sinks(c)) apart += 2;
                if (apart > most) {
                    most = apart;
                    best = c;
                    way = side;
                }
            }
            if (best < 0) {
                if (placed == 0) standIn();
                return;
            }
            if (hanging) lantern(best);
            else plan.put(floor, 2, best, HomeCell.light(Mount.WALL, Side.of(way).opposite()));
            lit[placed++] = best;
        }
    }

    /** How high over the floor a lamp hangs at most. In a higher room it hangs from a chain. */
    private static final int HANGS = 4;

    /** Whether a wall or a large piece of furniture stands on the ceiling over a block. That floor is furnished already. */
    private boolean sinks(int cell) {
        if (floor + 1 >= site.shape.floors() || site.clear(floor, cell) != height - 1 || height - 1 > HANGS || plan.get(floor + 1, 0, cell) != HomeCell.EMPTY) return false;
        int over = plan.get(floor + 1, 1, cell);
        return HomeCell.element(over) == Element.WALL || HomeCell.element(over) == Element.FURNITURE && switch (HomeCell.furniture(over)) {
            case BOOKSHELF, WARDROBE, WIDE_WARDROBE, BED -> true;
            default -> false;
        };
    }

    private void lantern(int cell) {
        if (sinks(cell)) {
            plan.put(floor, height - 1, cell, HomeCell.light(Mount.INSET, Side.NORTH));
            return;
        }
        int top = site.clear(floor, cell), at = Math.min(top, HANGS);
        plan.put(floor, at, cell, HomeCell.light(Mount.CEILING, Side.NORTH));
        for (int h = at + 1; h <= top; h++) plan.put(floor, h, cell, HomeCell.piece(Furniture.CHAIN, Side.NORTH, 0));
    }

    /** More lamps for what is still dark with all the furniture in place, as round the corner of a hall: no monster may find a floor to stand on. */
    private void brighten() {
        int plane = site.size;
        byte[] light = new byte[plane * height];
        int[] line = new int[light.length];
        boolean[] given = new boolean[plane];
        int known = 0;
        for (int h = 1; h < height; h++) for (int i : site.blocks) {
            int there = plan.get(floor, h, i);
            if (HomeCell.element(there) != Element.LIGHT && !(HomeCell.element(there) == Element.FURNITURE && HomeCell.furniture(there) == Furniture.FLOOR_LAMP && HomeCell.part(there) == 1)) continue;
            light[h * plane + i] = SHINES;
            line[known++] = h * plane + i;
        }
        spread(light, line, known);
        for (int dark : site.blocks) {
            if (light[plane + dark] > 0 || room[dark] < 0 || given[dark] || !clears(1, dark)) continue;
            given[dark] = true;
            // Of all places whose light gets there, the one with the most dark blocks round it.
            byte[] far = new byte[light.length];
            far[plane + dark] = NEAR;
            line[0] = plane + dark;
            int seen = spread(far, line, 1), best = -1, way = 0, most = -1;
            for (int k = 0; k < seen; k++) {
                int cell = line[k] % plane, h = line[k] / plane, side = -1;
                if (room[cell] < 0) continue;
                if (site.clear(floor, cell) >= 3) {
                    if (h != Math.min(site.clear(floor, cell), HANGS) || !hangs(cell)) continue;
                } else {
                    if (h != 2 || high[cell] || plan.get(floor, 2, cell) != HomeCell.AIR) continue;
                    for (int s = 0; s < 4; s++) if (holds(2, cell + site.step[s])) side = s;
                    if (side < 0) continue;
                }
                int open = 0;
                for (int j : site.blocks) if (light[plane + j] == 0 && room[j] >= 0 && gap(cell, j) < NEAR) open++;
                if (open <= most) continue;
                most = open;
                best = line[k];
                way = side;
            }
            // No place under the ceiling: the nearest one on a wall.
            for (int k = 0; k < seen && best < 0; k++) {
                int cell = line[k] % plane;
                if (line[k] / plane != 2 || room[cell] < 0 || high[cell] || plan.get(floor, 2, cell) != HomeCell.AIR) continue;
                for (int s = 0; s < 4; s++) if (holds(2, cell + site.step[s])) {
                    best = line[k];
                    way = s;
                }
            }
            if (best >= 0) {
                int cell = best % plane;
                if (way < 0) lantern(cell);
                else plan.put(floor, 2, cell, HomeCell.light(Mount.WALL, Side.of(way).opposite()));
            } else {
                // None there either. A corner can have a standing one, if that is not where one gets to a piece of furniture.
                int ways = 0;
                for (int s : site.step) if (clears(1, dark + s)) ways++;
                if (ways != 1 || keep[dark] || site.clear(floor, dark) < 2 || plan.get(floor, 1, dark) != HomeCell.AIR || plan.get(floor, 2, dark) != HomeCell.AIR || serves(dark)) continue;
                write(Furniture.FLOOR_LAMP, dark, Side.NORTH);
                best = 2 * plane + dark;
            }
            light[best] = SHINES;
            line[0] = best;
            spread(light, line, 1);
        }
    }

    /** Whether a piece of furniture beside a block could not be got at without it. */
    private boolean serves(int cell) {
        for (int s : site.step) {
            int there = plan.get(floor, 1, cell + s);
            if (HomeCell.element(there) != Element.FURNITURE || HomeCell.furniture(there).walkable()) continue;
            boolean other = false;
            for (int t : site.step) other |= cell + s + t != cell && room[cell + s + t] >= 0 && clears(1, cell + s + t);
            if (!other) return true;
        }
        return false;
    }

    /** How bright a lamp is, and how near the next one comes to a dark place. */
    private static final byte SHINES = 14, NEAR = 10;

    /** Lets light go on from some blocks of this storey, and lists all those it reaches. Each is a height times the size of the site, and a block. */
    private int spread(byte[] light, int[] line, int count) {
        java.util.ArrayDeque<Integer> todo = new java.util.ArrayDeque<>();
        for (int k = 0; k < count; k++) todo.add(line[k]);
        while (!todo.isEmpty()) {
            int at = todo.remove(), cell = at % site.size, h = at / site.size;
            for (int k = 0; k < 6; k++) {
                int next = k < 4 ? cell + site.step[k] : cell, up = k < 4 ? h : k == 4 ? h + 1 : h - 1;
                if (up < 1 || up >= height || light[up * site.size + next] >= light[at] - 1 || !clears(up, next)) continue;
                boolean first = light[up * site.size + next] == 0;
                light[up * site.size + next] = (byte) (light[at] - 1);
                if (first && count < line.length) line[count++] = up * site.size + next;
                todo.add(up * site.size + next);
            }
        }
        return count;
    }

    /** Whether light goes through a block for certain: air, and what is thin. */
    private boolean clears(int h, int cell) {
        if (!site.inside[cell]) return false;
        int there = plan.get(floor, h, cell);
        return switch (HomeCell.element(there)) {
            case AIR, OPENING, PASSAGE, LIGHT -> true;
            case FURNITURE -> HomeCell.furniture(there).walkable() || HomeCell.furniture(there).thin() || HomeCell.furniture(there) == Furniture.CHAIN;
            default -> false;
        };
    }

    /** Whether a lamp can hang over a block: nobody bumps into it there, nor on the way to the stairs. */
    private boolean hangs(int cell) {
        int top = site.clear(floor, cell);
        for (int h = Math.min(top, HANGS); h < top; h++) if (plan.get(floor, h, cell) != HomeCell.AIR) return false;
        return top >= 3 && plan.get(floor, top, cell) == HomeCell.AIR && (stairs.steps[floor] == null || cell != stairs.foot[floor]);
    }

    private boolean clear(int h, int cell) { return h < height && plan.get(floor, h, cell) == HomeCell.AIR; }

    private void hang(Furniture kind, int h, int cell, int side) { plan.put(floor, h, cell, HomeCell.piece(kind, Side.of(side), 0)); }

    /** Shelves on the walls of a closet, over people's heads. */
    private void shelves() {
        for (int k = 0, left = 2; k < count && left > 0; k++) for (int s = 0; s < 4; s++) {
            int back = list[k] + site.step[s];
            // Two blocks stay free for the lamp, which hangs in one of them.
            if (left == 0 || count < 3 && k > 0 || !holds(3, back) || byWindow(list[k]) || !clear(3, list[k]) || height > 3 && count == 1) continue;
            hang(Furniture.WALL_SHELF, 3, list[k], s + 2 & 3);
            left--;
        }
    }

    /** Hangs curtains on both sides of the widest window, and leaves the others free. */
    private void curtains() {
        int from = -1, to = -1, way = 0;
        float best = 0;
        for (int k = 0; k < count; k++) for (int s = 0; s < 4; s++) {
            int pane = site.step[s], across = site.step[s + 1 & 3], end = list[k], wide = 1;
            if (!layout.window(end + pane) || room[end - across] == here && layout.window(end - across + pane)) continue;
            for (; room[end + across] == here && layout.window(end + across + pane); end += across) wide++;
            int sides = (drapes(list[k] - across, pane) ? 1 : 0) + (drapes(end + across, pane) ? 1 : 0);
            float value = sides == 0 ? 0 : sides * 10 + wide;
            if (value <= best) continue;
            best = value;
            from = list[k] - across;
            to = end + across;
            way = s;
        }
        for (int side = from, k = 0; k < 2 && from >= 0; side = to, k++) if (drapes(side, site.step[way]))
            for (int h = 2; h <= 3; h++) hang(Furniture.CURTAIN, h, side, way + 2 & 3);
    }

    /** Whether a curtain can hang in a block, on the wall one step on. */
    private boolean drapes(int cell, int wall) {
        // Under a slope the wall beside a window can end below it.
        return room[cell] == here && !byStairs(cell) && clear(2, cell) && clear(3, cell) && holds(2, cell + wall) && holds(3, cell + wall);
    }

    /** Curtains, pictures, and what hangs over sinks, worktops and desks. Nothing here takes any floor. */
    private void dress(Room type) {
        if (height > 3 && (type.lounge() || type == Room.BEDROOM)) curtains();
        int vases = 2;
        for (int k = 0; k < count; k++) {
            int c = list[k], cell = plan.get(floor, 1, c);
            if (HomeCell.element(cell) == Element.FURNITURE) {
                Furniture piece = HomeCell.furniture(cell);
                int out = HomeCell.facing(cell).ordinal(), back = c - site.step[out];
                boolean held = holds(2, back), over = holds(3, back) && !byWindow(c) && clear(3, c);
                switch (piece) {
                    case SINK, BASIN -> { if (held && clear(2, c)) hang(Furniture.TAP, 2, c, out); }
                    case BATH -> { if (held && HomeCell.part(cell) == 0 && clear(2, c)) hang(Furniture.TAP, 2, c, out); }
                    case STOVE -> { if (over) hang(Furniture.HOOD, 3, c, out); }
                    case COUNTER, DESK -> { if (over) hang(piece == Furniture.DESK ? Furniture.WALL_SHELF : Furniture.CUPBOARD, 3, c, out); }
                    case TABLE, BIG_TABLE, DRESSER, SMALL_TABLE -> {
                        if (HomeCell.part(cell) == piece.parts() - 1 && vases > 0 && clear(2, c) && dice.chance(.7f)) {
                            hang(Furniture.VASE, 2, c, out);
                            vases--;
                        }
                    }
                    default -> {}
                }
            }
        }
        if (type != Room.BATHROOM && type != Room.TOILET && type != Room.STORE && type != Room.KITCHEN) picture();
    }

    /** Whether people get on or off the stairs there. They need all of the block. */
    private boolean byStairs(int cell) {
        for (int end : stairs.ends[floor]) if (end == cell) return true;
        return false;
    }

    /** Hangs a picture over something low, or else on a bare wall. */
    private void picture() {
        if (height < 4 || count < 9 || dice.chance(.25f)) return;
        int spot = -1, way = 0;
        float best = Float.NEGATIVE_INFINITY;
        for (int k = 0; k < count; k++) {
            int c = list[k];
            if (!clear(3, c) || !clear(2, c)) continue;
            for (int s = 0; s < 4; s++) {
                int back = c + site.step[s];
                if (!holds(3, back)) continue;
                float value = (solid[c] ? 4 : 0) + dice.unit() * 3;
                if (value > best) {
                    best = value;
                    spot = c;
                    way = s;
                }
            }
        }
        if (spot >= 0) hang(Furniture.PICTURE, 3, spot, way + 2 & 3);
    }

    /** Where every wall is glass or furniture, a lamp on a table has to do. */
    private void standIn() {
        for (int k = 0; k < count; k++) if (flat[list[k]] && !high[list[k]]) {
            lamp(list[k]);
            return;
        }
        if (place(Furniture.SMALL_TABLE, 0)) lamp(at);
    }

    private int gap(int a, int b) { return Math.abs(site.x(a) - site.x(b)) + Math.abs(site.z(a) - site.z(b)); }
}
