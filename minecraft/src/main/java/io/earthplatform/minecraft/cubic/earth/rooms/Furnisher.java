package io.earthplatform.minecraft.cubic.earth.rooms;

/** Hangs the doors of one floor and fills its rooms. */
final class Furnisher {
    /** Every block in front must be free, and stays free. */
    private static final int FRONT = 1;
    /** Every block of the back row must stand against a wall, not just one. */
    private static final int FLUSH = 2;
    /** Prefers a window behind it. */
    private static final int VIEW = 4;
    private static final int TRIES = 6;

    private final HomePlanner plan;
    private final Site site;
    private final Layout layout;
    private final Stairs stairs;
    private final byte[] room;
    private final int floor, height, entrance;
    private final Dice dice;
    /** Taken by furniture, two blocks high, or to be left free for walking. */
    private final boolean[] solid, high, keep;
    private final int[] list, queue, seen;
    private int stamp, count, here;
    private final int[] spots = new int[TRIES];
    private final float[] values = new float[TRIES];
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
        list = new int[site.size];
        queue = new int[site.size];
        seen = new int[site.size];
    }

    void run() {
        int reached = 0;
        for (int k = 0; k < layout.reached; k++) reached |= 1 << layout.order[k];
        for (int i : site.blocks) if (room[i] >= 0 && (reached >> room[i] & 1) == 0) room[i] = -1;
        if (entrance >= 0) keep[entrance] = true;
        for (int end : stairs.ends[floor]) keep[end] = true;
        for (int k = 1; k < layout.reached; k++) connect(layout.from[layout.order[k]], layout.order[k]);
        // Kitchens, dining rooms and living rooms often open into each other as well.
        for (int a = 0; a < layout.rooms; a++) for (int b = a + 1; b < layout.rooms; b++)
            if ((reached >> a & reached >> b & 1) != 0 && layout.from[a] != b && layout.from[b] != a && a > 0
                    && layout.type[a].open() && layout.type[b].open() && layout.contact(a, b) > 0 && dice.chance(.6f)) connect(a, b);
        // The kitchen comes first: if the table does not fit there, it goes in the living room.
        for (int turn = 0; turn < 2; turn++) for (int k = 0; k < layout.reached; k++) {
            here = layout.order[k];
            if ((layout.type[here] == Room.KITCHEN) != (turn == 0)) continue;
            count = 0;
            for (int i : site.blocks) if (room[i] == here) list[count++] = i;
            fill(layout.type[here]);
            lights();
        }
    }

    private void connect(int a, int b) {
        Room from = layout.type[a], to = layout.type[b];
        boolean arch = from.open() && to.open() && dice.chance(.55f);
        int best = -1, way = 0;
        float most = Float.NEGATIVE_INFINITY;
        for (int i : site.blocks) {
            if (room[i] >= 0) continue;
            for (int s = 0; s < 4; s++) {
                int step = site.step[s], across = site.step[s + 1 & 3];
                if (room[i - step] != a || room[i + step] != b || !layout.doorway(i, s) || layout.gap[i + across] || layout.gap[i - across]) continue;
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
        if (best < 0) return;
        int step = site.step[way], across = site.step[way + 1 & 3];
        open(best, step);
        if (arch) {
            for (int wide = best + across, k = 0; k < 2; k++, wide = best - across)
                if (room[wide - step] == a && room[wide + step] == b && site.inside[wide] && layout.doorway(wide, way)) {
                    open(wide, step);
                    break;
                }
            return;
        }
        boolean right = wall(best + step + across);
        for (int h = 1; h <= 2; h++) plan.put(floor, h, best, HomeCell.door(Side.of(way), h == 2, right, false));
    }

    private void open(int cell, int step) {
        layout.gap[cell] = true;
        keep[cell - step] = true;
        keep[cell + step] = true;
    }

    /** Solid from floor to ceiling: an outer wall or an inner one, but no doorway and nothing of the stairs. */
    private boolean wall(int cell) {
        return room[cell] < 0 && !layout.gap[cell] && (!site.inside[cell] || stairs.use[floor][cell] == Stairs.NONE)
                && (entrance < 0 || !plan.leadsOut(cell));
    }

    private boolean free(int cell) { return room[cell] == here && !solid[cell] && !keep[cell]; }

    private boolean byWindow(int cell) {
        for (int s : site.step) if (layout.window(cell + s)) return true;
        return false;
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
            if (occupy(spots[k] >> 2, spots[k] & 3, width, depth, tall, (flags & FRONT) != 0)) return true;
        return false;
    }

    private float judge(int cell, int f, int width, int depth, boolean tall, int flags) {
        int ahead = site.step[f], right = site.step[f + 1 & 3], backed = 0, view = 0;
        for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) {
            int c = cell + right * w + ahead * d;
            if (!free(c) || tall && byWindow(c)) return Float.NEGATIVE_INFINITY;
        }
        int clear = 0;
        for (int w = 0; w < width; w++) {
            int back = cell + right * w - ahead, front = cell + right * w + ahead * depth;
            if (wall(back)) backed++;
            if (layout.window(back)) view++;
            if (room[front] == here && !solid[front]) clear++;
        }
        if (backed == 0 || (flags & FLUSH) != 0 && backed < width || clear == 0 || (flags & FRONT) != 0 && clear < width)
            return Float.NEGATIVE_INFINITY;
        float value = backed * 2f / width + clear * 1f / width + dice.unit() * 2.5f;
        if (wall(cell - right)) value += 1.5f;
        if (wall(cell + right * width)) value += 1.5f;
        if ((flags & VIEW) != 0 && view > 0) value += 2.5f;
        return value;
    }

    private boolean occupy(int cell, int f, int width, int depth, boolean tall, boolean front) {
        int ahead = site.step[f], right = site.step[f + 1 & 3];
        for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) solid[cell + right * w + ahead * d] = true;
        if (!whole()) {
            for (int w = 0; w < width; w++) for (int d = 0; d < depth; d++) solid[cell + right * w + ahead * d] = false;
            return false;
        }
        for (int w = 0; w < width; w++) {
            if (tall) for (int d = 0; d < depth; d++) high[cell + right * w + ahead * d] = true;
            if (front) keep[cell + right * w + ahead * depth] = true;
        }
        at = cell;
        facing = Side.of(f);
        return true;
    }

    private void write(Furniture kind, int cell, Side side) {
        for (int part = 0; part < kind.parts(); part++)
            plan.put(floor, 1 + kind.partY(part), cell + kind.partX(side, part) + kind.partZ(side, part) * site.stride,
                    HomeCell.piece(kind, side, part));
    }

    private boolean place(Furniture kind, int flags) {
        if (!take(kind.width, kind.depth, kind.tall(), flags)) return false;
        write(kind, at, facing);
        return true;
    }

    /** Puts a one-block piece in a given block. */
    private boolean set(Furniture kind, int cell, Side side) {
        if (!free(cell) || kind.tall() && byWindow(cell) || !occupy(cell, side.ordinal(), 1, 1, kind.tall(), false)) return false;
        write(kind, cell, side);
        return true;
    }

    private void lamp(int cell) {
        plan.put(floor, 2, cell, HomeCell.light(Mount.TABLE, Side.NORTH));
        high[cell] = true;
    }

    private void fill(Room type) {
        int area = layout.area[here];
        switch (type) {
            case BEDROOM -> bedroom(area);
            case BATHROOM -> bathroom(area);
            case TOILET -> {
                place(Furniture.TOILET, FRONT);
                place(Furniture.BASIN, FRONT);
            }
            case KITCHEN -> {
                kitchen(area >= 14 ? 6 : 5);
                if (here == layout.dining && !table()) eatInTheLivingRoom();
                if (area >= 18 && dice.chance(.5f)) place(Furniture.PLANT, VIEW);
            }
            case DINING -> {
                table();
                place(Furniture.BOOKSHELF, FRONT | FLUSH);
                if (place(Furniture.SMALL_TABLE, 0)) lamp(at);
                if (area >= 14) place(Furniture.PLANT, VIEW);
                rug(Furniture.RUG);
            }
            case LIVING -> living(area);
            case GREAT_ROOM -> {
                kitchen(5);
                living(area - 8);
            }
            case STUDIO -> {
                bed(false);
                kitchen(4);
                if (area >= 24) place(Furniture.WARDROBE, FRONT);
                living(area - 16);
            }
            case STUDY -> {
                if (place(Furniture.DESK, FLUSH | VIEW)) seat();
                place(Furniture.BOOKSHELF, FRONT);
                if (area >= 7) place(Furniture.BOOKSHELF, FRONT);
                if (area >= 9) place(Furniture.ARMCHAIR, 0);
                if (area >= 11) place(Furniture.FLOOR_LAMP, 0);
                rug(Furniture.RUG);
            }
            case STORE -> { if (area > 2) place(Furniture.BOOKSHELF, 0); }
            case HALL, LANDING -> {
                if (area >= 6 && place(Furniture.SMALL_TABLE, 0)) lamp(at);
                if (area >= 9) place(dice.chance(.5f) ? Furniture.PLANT : Furniture.CHAIR, 0);
                if (area >= 12) place(Furniture.BOOKSHELF, FRONT);
            }
        }
    }

    private void eatInTheLivingRoom() {
        for (int r = 0; r < layout.rooms; r++) if (layout.type[r].lounge()) layout.dining = r;
    }

    private void bed(boolean twin) {
        boolean placed = twin && take(2, 2, false, FLUSH);
        if (placed) {
            write(Furniture.BED, at, facing);
            write(Furniture.BED, at + site.step[facing.right().ordinal()], facing);
        } else {
            twin = false;
            placed = place(Furniture.BED, 0);
        }
        if (!placed) return;
        int pillow = at, right = site.step[facing.right().ordinal()];
        Side side = facing;
        boolean first = set(Furniture.NIGHTSTAND, pillow - right, side);
        if (first) lamp(pillow - right);
        int other = pillow + right * (twin ? 2 : 1);
        if ((twin || !first) && set(Furniture.NIGHTSTAND, other, side)) lamp(other);
    }

    private void bedroom(int area) {
        bed(area >= 13 && dice.chance(.8f));
        if (area < 10 || !place(Furniture.WIDE_WARDROBE, FRONT | FLUSH)) place(Furniture.WARDROBE, FRONT);
        if (area >= 14 && dice.chance(.7f) && place(Furniture.DESK, FLUSH | VIEW)) seat();
        if (area >= 11 && dice.chance(.6f)) place(Furniture.BOOKSHELF, FRONT);
        if (area >= 18) place(dice.chance(.5f) ? Furniture.ARMCHAIR : Furniture.PLANT, VIEW);
        if (area >= 24) place(Furniture.FLOOR_LAMP, 0);
        rug(area >= 16 ? Furniture.BIG_RUG : Furniture.RUG);
    }

    private void bathroom(int area) {
        if (area >= 6) place(Furniture.BATH, FLUSH);
        place(Furniture.TOILET, FRONT);
        place(Furniture.BASIN, FRONT);
        if (area >= 14) place(Furniture.PLANT, VIEW);
    }

    /** Lays the units along the longest free wall, the sink under a window if there is one. */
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
            if (length >= 4 && cold != wet) fridge = !byWindow(start + right * cold) && unitAt(Furniture.FRIDGE, start + right * cold, side);
            for (int n = 0; n < length; n++) unitAt(Furniture.COUNTER, start + right * n, side);
        }
        if (!sink) place(Furniture.SINK, FRONT | VIEW);
        if (!stove) place(Furniture.STOVE, FRONT);
        if (!fridge) place(Furniture.FRIDGE, FRONT);
        if (length < 4) place(Furniture.COUNTER, FRONT);
    }

    private boolean unit(int cell, int f) {
        int front = cell + site.step[f];
        return free(cell) && wall(cell - site.step[f]) && room[front] == here && !solid[front];
    }

    private boolean unitAt(Furniture kind, int cell, Side side) {
        if (!free(cell) || !occupy(cell, side.ordinal(), 1, 1, kind.tall(), true)) return false;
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
        boolean sofa = area >= 18 && place(Furniture.WIDE_SOFA, FRONT | FLUSH) || place(Furniture.SOFA, FRONT);
        if (sofa) {
            int ahead = site.step[facing.ordinal()], right = site.step[facing.right().ordinal()], seat = at;
            Side side = facing;
            if (!set(Furniture.COFFEE_TABLE, seat + ahead * 2, side)) set(Furniture.COFFEE_TABLE, seat + ahead * 2 + right, side);
            if (set(Furniture.SMALL_TABLE, seat - right, side)) lamp(seat - right);
        }
        if (here == layout.dining) table();
        for (int n = 0, shelves = area >= 22 ? 2 : 1; n < shelves; n++) place(Furniture.BOOKSHELF, FRONT | FLUSH);
        if (area >= 14) place(Furniture.ARMCHAIR, 0);
        if (area >= 16) place(Furniture.FLOOR_LAMP, 0);
        if (area >= 20) place(Furniture.PLANT, VIEW);
        if (area >= 34) place(Furniture.ARMCHAIR, VIEW);
        rug(area >= 16 ? Furniture.BIG_RUG : Furniture.RUG);
    }

    private boolean table() {
        int area = layout.area[here];
        return area >= 30 && dine(Furniture.BIG_TABLE) || area >= 10 && dine(Furniture.TABLE) || dine(Furniture.SMALL_TABLE);
    }

    /** Stands a table where the most chairs fit round it, with a chair at each free side. */
    private boolean dine(Furniture kind) {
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
        if (spot < 0 || !occupy(spot, way, kind.width, kind.depth, false, false)) return false;
        Side side = Side.of(way);
        write(kind, spot, side);
        int ahead = site.step[way], right = site.step[way + 1 & 3], chairs = 0;
        for (int d = 0; d < kind.depth; d++) {
            if (set(Furniture.CHAIR, spot - right + ahead * d, side.right())) chairs++;
            if (set(Furniture.CHAIR, spot + right * kind.width + ahead * d, side.left())) chairs++;
        }
        for (int w = 0; w < kind.width && chairs < 6; w++) {
            if (chairs < 2 || dice.chance(.5f)) set(Furniture.CHAIR, spot + right * w - ahead, side);
            if (chairs < 2 || dice.chance(.5f)) set(Furniture.CHAIR, spot + right * w + ahead * kind.depth, side.opposite());
        }
        return true;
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
        else if (kind == Furniture.BIG_RUG) rug(Furniture.RUG);
    }

    /** One fixed light for a small room, more for a big one, as far apart as they go. */
    private void lights() {
        int wanted = 1 + count / 26, placed = 0;
        int[] lit = new int[wanted];
        while (placed < wanted) {
            int best = -1, way = 0;
            float most = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < count; k++) {
                int c = list[k], side = -1;
                if (height > 3) {
                    // Nobody bumps into a lamp on the stairs.
                    if (stairs.climb[floor] != null && c == stairs.first[floor] - site.step[stairs.climb[floor].ordinal()]) continue;
                    side = 0;
                } else {
                    if (high[c]) continue;
                    for (int s = 0; s < 4; s++) if (wall(c + site.step[s]) && !layout.window(c + site.step[s])) side = s;
                    if (side < 0) continue;
                }
                float apart = 0;
                if (placed == 0) for (int j = 0; j < count; j++) apart -= gap(c, list[j]) / (float) count;
                else {
                    apart = Float.MAX_VALUE;
                    for (int j = 0; j < placed; j++) apart = Math.min(apart, gap(c, lit[j]));
                    if (apart < 3) continue;
                }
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
            if (height > 3) plan.put(floor, height - 1, best, HomeCell.light(Mount.CEILING, Side.NORTH));
            else plan.put(floor, 2, best, HomeCell.light(Mount.WALL, Side.of(way).opposite()));
            lit[placed++] = best;
        }
    }

    /** Where every wall is glass or furniture, a lamp on a low piece has to do. */
    private void standIn() {
        for (int k = 0; k < count; k++) if (solid[list[k]] && !high[list[k]]) {
            lamp(list[k]);
            return;
        }
    }

    private int gap(int a, int b) { return Math.abs(site.x(a) - site.x(b)) + Math.abs(site.z(a) - site.z(b)); }
}
