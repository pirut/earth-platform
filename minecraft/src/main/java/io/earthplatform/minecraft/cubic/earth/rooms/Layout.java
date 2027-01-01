package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * One way to divide a floor into rooms. A core room (hall, landing or living room) is laid round the front
 * door and the stairs, what is left is cut into rectangles, and the pieces that really fall inside the
 * building are cleaned up, given a purpose and scored. The planner tries many and keeps the best.
 */
final class Layout {
    private static final int MAX = 16;
    /** The share of a floor that may be given up. */
    private static final float MOST_LOST = .06f;
    /** Rooms to live in are at least this wide and long, all but the bath, the hall and the closets. */
    private static final int WIDE = 3;
    /** Floors up to this area are not cut up: a small home is one open living room and kitchen below, and bedrooms above. */
    private static final int SMALL = 66;
    /** What a wall block that parts nothing costs. */
    private static final float IDLE = 1.2f;

    final Site site;
    final int floor;
    final int[] windows;
    /** The room each open block belongs to, or -1 in walls and stairs. Room 0 holds the front door or the landing. */
    final byte[] room;
    int rooms;
    final Room[] type = new Room[MAX];
    final int[] area = new int[MAX], square = new int[MAX], lit = new int[MAX];
    /** The room each room is entered from, or -1. */
    final int[] from = new int[MAX];
    /** Rooms in an order where each comes after the one it is entered from. */
    final int[] order = new int[MAX];
    int reached;
    /** The room with the dining table. */
    int dining;
    float score;
    /** Doors and open doorways, once the furnisher has made them. */
    final boolean[] gap;
    /** The stairs this was made for. */
    Stairs owner;
    /** Set if no lower floor has a bathroom. */
    boolean needsBath;
    /** Counts up when nothing better was found. In the narrowest houses the stairs always cut a few blocks off, and in slanted ones a corner. */
    int resort;
    /** Fit for use, but worth a few more tries: a bathroom or bedroom is missing, a bedroom leads to another, or one is as large as two. */
    boolean flawed;

    private final byte[] label, squares;
    /** The step that led to a block. */
    private final int[] came;
    private final int[] queue, contact = new int[MAX * MAX], loose = new int[MAX * MAX];
    private final int[] left = new int[MAX], right = new int[MAX], top = new int[MAX], bottom = new int[MAX];
    /** By label. There can be more labels than rooms: cuts under way still add theirs after the limit is met. */
    private final int[] sides = new int[128];
    private final boolean[] seen;
    private int labels;
    /** Inner wall blocks that end on a window. */
    private int blinded;

    Layout(Site site, int floor) {
        this.site = site;
        this.floor = floor;
        room = new byte[site.size];
        label = new byte[site.size];
        squares = new byte[site.size];
        queue = new int[site.size];
        came = new int[site.size];
        seen = new boolean[site.size];
        gap = new boolean[site.size];
        windows = site.windows;
        Arrays.fill(label, (byte) -1);
        Arrays.fill(room, (byte) -1);
    }

    boolean window(int cell) { return (windows[cell] >> floor & 1) != 0; }

    /** Divides the floor afresh, and stops early once it cannot score more than the mark to beat. The home needs a clear block at every end of the stairs and inside the front door. */
    void divide(Stairs stairs, int entrance, Dice dice, float beat) {
        byte[] use = stairs.use[floor];
        int[] ends = stairs.ends[floor];
        core(use, ends, entrance, dice);
        for (int round = 0; round < 3 && absorb(use, ends, entrance); round++) {}
        if (dice.chance(floor > 0 ? .85f : .3f) && corridors(use, ends, entrance)) absorb(use, ends, entrance);
        walls(use);
        findRooms(entrance >= 0 ? entrance : ends[0]);
        score = 0;
        for (int end : ends) if (room[end] != 0) score -= 1000;
        // Stairs nobody can reach rule it out, whatever the rooms are like.
        flawed = true;
        if (score < 0) return;
        assign();
        rate();
        // From here on the score only goes down.
        if (score > beat) connect(beat);
    }

    private void core(byte[] use, int[] ends, int entrance, Dice dice) {
        int x0 = Integer.MAX_VALUE, z0 = x0, x1 = -1, z1 = -1;
        for (int i = -1; i < ends.length; i++) {
            int c = i < 0 ? entrance : ends[i];
            if (c < 0) continue;
            x0 = Math.min(x0, site.x(c)); x1 = Math.max(x1, site.x(c));
            z0 = Math.min(z0, site.z(c)); z1 = Math.max(z1, site.z(c));
        }
        if (floor > 0) for (int i : site.blocks) if (Stairs.taken(use[i])) {
            x0 = Math.min(x0, site.x(i)); x1 = Math.max(x1, site.x(i));
            z0 = Math.min(z0, site.z(i)); z1 = Math.max(z1, site.z(i));
        }
        boolean small = floor == 0 && site.area <= SMALL;
        boolean lounge = floor == 0 && dice.chance(small ? .95f : site.shape.use == HomeUse.TERRACED ? .6f : .45f);
        float reach = small && lounge ? .8f : lounge ? Math.min(.4f, 36f / site.area) : floor == 0 ? .2f : .05f;
        int grow = lounge ? 6 : 2;
        x0 = dice.chance(reach) ? site.minX : Math.max(site.minX, x0 - grow(grow, dice));
        x1 = dice.chance(reach) ? site.maxX : Math.min(site.maxX, x1 + grow(grow, dice));
        z0 = dice.chance(reach) ? site.minZ : Math.max(site.minZ, z0 - grow(grow, dice));
        z1 = dice.chance(reach) ? site.maxZ : Math.min(site.maxZ, z1 + grow(grow, dice));
        labels = 1;
        int target = 14 + dice.below(22);
        if (dice.chance(.5f)) {
            cut(site.minX, site.minZ, site.maxX, z0 - 1, target, dice);
            cut(site.minX, z1 + 1, site.maxX, site.maxZ, target, dice);
            cut(site.minX, z0, x0 - 1, z1, target, dice);
            cut(x1 + 1, z0, site.maxX, z1, target, dice);
        } else {
            cut(site.minX, site.minZ, x0 - 1, site.maxZ, target, dice);
            cut(x1 + 1, site.minZ, site.maxX, site.maxZ, target, dice);
            cut(x0, site.minZ, x1, z0 - 1, target, dice);
            cut(x0, z1 + 1, x1, site.maxZ, target, dice);
        }
        paint(x0, z0, x1, z1, 0);
        for (int i : site.blocks) if (Stairs.taken(use[i])) label[i] = 0;
    }

    private void paint(int x0, int z0, int x1, int z1, int value) {
        for (int z = z0; z <= z1; z++) for (int i = z * site.stride + x0, end = i + x1 - x0; i <= end; i++)
            if (site.inside[i] && !site.low(floor, i)) label[i] = (byte) value;
    }

    private static int grow(int most, Dice dice) { return dice.chance(.5f) ? 0 : dice.below(most + 1); }

    /** Cuts a rectangle across its long side until the rooms are small enough. Sizes count one wall. */
    private void cut(int x0, int z0, int x1, int z1, int target, Dice dice) {
        int w = x1 - x0 + 1, d = z1 - z0 + 1;
        if (w <= 0 || d <= 0) return;
        int longest = Math.max(w, d);
        if (w * d > target && longest >= 7 && labels < MAX - 6) {
            // Every so often cut off a strip the size of a bathroom. Both parts of any other cut are wide enough to live in.
            int at = longest == 7 || dice.chance(.25f) ? dice.chance(.5f) ? WIDE : longest - WIDE : WIDE + 1 + dice.below(longest - 2 * WIDE - 1);
            if (w >= d) {
                cut(x0, z0, x0 + at - 1, z1, target, dice);
                cut(x0 + at, z0, x1, z1, target, dice);
            } else {
                cut(x0, z0, x1, z0 + at - 1, target, dice);
                cut(x0, z0 + at, x1, z1, target, dice);
            }
            return;
        }
        paint(x0, z0, x1, z1, labels);
        labels++;
    }

    /** Gives slivers and scraps to the neighbour they touch most. */
    private boolean absorb(byte[] use, int[] ends, int entrance) {
        int[] step = site.step;
        boolean changed = false;
        Arrays.fill(seen, false);
        for (int i : site.blocks) {
            if (seen[i] || label[i] < 0) continue;
            byte own = label[i];
            int count = 0, head = 0, x0 = site.maxX, x1 = 0, z0 = site.maxZ, z1 = 0;
            boolean fixed = false;
            Arrays.fill(sides, 0, labels, 0);
            seen[i] = true;
            queue[count++] = i;
            while (head < count) {
                int at = queue[head++], x = site.x(at), z = site.z(at);
                x0 = Math.min(x0, x); x1 = Math.max(x1, x);
                z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                if (own == 0 && !fixed) {
                    fixed = Stairs.taken(use[at]) || at == entrance;
                    for (int end : ends) fixed |= at == end;
                }
                for (int s = 0; s < 4; s++) {
                    int next = at + step[s], other = label[next];
                    if (other != own) {
                        if (other >= 0) sides[other]++;
                    } else if (!seen[next]) {
                        seen[next] = true;
                        queue[count++] = next;
                    }
                }
            }
            if (fixed || count >= 6 && Math.min(x1 - x0, z1 - z0) >= 1) continue;
            int best = -1;
            for (int l = 0; l < labels; l++) if (sides[l] > 0 && (best < 0 || sides[l] > sides[best])) best = l;
            if (best < 0) continue;
            for (int k = 0; k < count; k++) label[queue[k]] = (byte) best;
            changed = true;
        }
        return changed;
    }

    /** Lengthens the core with a passage one block wide to every room that does not touch it. */
    private boolean corridors(byte[] use, int[] ends, int entrance) {
        // Most layouts need none.
        long all = 0, beside = 0;
        for (int i : site.blocks) if (label[i] > 0) {
            long bit = 1L << label[i];
            all |= bit;
            if ((beside & bit) == 0) for (int s : site.step) if (label[i + s] == 0) beside |= bit;
        }
        if (all == beside) return false;
        int start = entrance >= 0 ? entrance : ends[0], count = 0, head = 0;
        long touched = 0;
        Arrays.fill(seen, false);
        seen[start] = true;
        came[start] = 0;
        queue[count++] = start;
        // Blocks of the core first, then outward, so the first block met of any room is the nearest.
        for (int k = 0; k < count; k++) for (int s : site.step) {
            int next = queue[k] + s;
            if (label[next] != 0 || seen[next] || use[next] != Stairs.NONE) continue;
            seen[next] = true;
            came[next] = 0;
            queue[count++] = next;
        }
        for (int k = 0; k < count; k++) for (int s : site.step) if (label[queue[k] + s] > 0) touched |= 1L << label[queue[k] + s];
        boolean changed = false;
        while (head < count) {
            int at = queue[head++];
            for (int s : site.step) {
                int next = at + s;
                if (label[next] < 0 || seen[next] || use[next] != Stairs.NONE) continue;
                seen[next] = true;
                came[next] = s;
                queue[count++] = next;
                int to = label[next];
                if (to == 0 || (touched >> to & 1) != 0) continue;
                touched |= 1L << to;
                changed = true;
                // One step into the room, so that its door has a wall on both sides.
                for (int b = next; came[b] != 0; b -= came[b]) label[b] = 0;
            }
        }
        return changed;
    }

    /** Where two rooms meet, the later one gives up a block for the wall. */
    private void walls(byte[] use) {
        for (int i : site.blocks) {
            byte own = label[i];
            boolean open = use[i] == Stairs.NONE;
            if (open && own > 0) for (int s : site.step) if (label[i + s] >= 0 && label[i + s] < own) {
                open = false;
                break;
            }
            room[i] = (byte) (open ? -2 : -1);
        }
    }

    private void findRooms(int start) {
        rooms = 0;
        fill(start);
        // The stairs can cut the core room in two. The far part becomes a room of its own, so wall it off from them.
        for (int i : site.blocks) if (room[i] == -2 && label[i] == 0) for (int s : site.step)
            if (site.inside[i + s] && stairs(i + s)) room[i] = -1;
        for (int i : site.blocks) if (room[i] == -2) {
            if (rooms < MAX) fill(i); else room[i] = -1;
        }
        // The largest square each room holds says more about its use than its area.
        Arrays.fill(contact, 0);
        Arrays.fill(loose, 0);
        blinded = 0;
        for (int i : site.blocks) {
            int r = room[i];
            if (r >= 0) {
                int s = 1;
                if (room[i - 1] == r && room[i - site.stride] == r && room[i - site.stride - 1] == r)
                    s += Math.min(squares[i - 1], Math.min(squares[i - site.stride], squares[i - site.stride - 1]));
                squares[i] = (byte) Math.min(s, 100);
                if (s > square[r]) square[r] = s;
            } else if (!site.low(floor, i)) {
                boolean wall = !stairs(i);
                if (wall && (site.beside[i] >> floor & 1) != 0) blinded++;
                for (int s = 1; s <= 2; s++) {
                    int a = room[i - site.step[s]], b = room[i + site.step[s]];
                    if (a < 0 || b < 0 || a == b) continue;
                    int[] kind = doorway(i, s) ? contact : opening(i, s) ? loose : null;
                    if (kind == null) continue;
                    kind[a * MAX + b]++;
                    kind[b * MAX + a]++;
                }
            }
        }
    }

    private void fill(int start) {
        byte id = (byte) rooms++;
        int count = 0, head = 0, light = 0, x0 = site.maxX, x1 = 0, z0 = site.maxZ, z1 = 0;
        room[start] = id;
        queue[count++] = start;
        while (head < count) {
            int at = queue[head++], x = site.x(at), z = site.z(at);
            x0 = Math.min(x0, x); x1 = Math.max(x1, x);
            z0 = Math.min(z0, z); z1 = Math.max(z1, z);
            for (int s : site.step) {
                if (room[at + s] == -2) {
                    room[at + s] = id;
                    queue[count++] = at + s;
                } else if (window(at + s)) light++;
            }
        }
        area[id] = count;
        lit[id] = light;
        square[id] = 1;
        left[id] = x0; right[id] = x1; top[id] = z0; bottom[id] = z1;
    }

    /** True if a door in this wall block, passed along the given side, would have solid wall to its left and right. */
    boolean doorway(int cell, int side) {
        if (site.low(floor, cell)) return false;
        int across = site.step[side + 1 & 3];
        return jamb(cell + across) && jamb(cell - across);
    }

    /** True if this wall block could at least be left out, for a way through with no door in it. */
    boolean opening(int cell, int side) {
        int across = site.step[side + 1 & 3];
        return !site.low(floor, cell) && !stairs(cell) && !stairs(cell + across) && !stairs(cell - across);
    }

    // Stairs have no room either, but nobody can hang a door on them.
    private boolean jamb(int cell) { return room[cell] < 0 && (site.inside[cell] ? !stairs(cell) : site.outerWall[cell]); }

    private boolean stairs(int cell) { return Stairs.taken(owner.use[floor][cell]); }

    /** The unassigned room that suits a purpose best, or -1. */
    private int pick(float ideal, int minSquare, int least, float windowWorth, float closeWorth, int closeTo) {
        int best = -1;
        float most = Float.NEGATIVE_INFINITY;
        for (int r = 0; r < rooms; r++) {
            if (type[r] != null || square[r] < minSquare || area[r] < least) continue;
            float value = -off(area[r], ideal) + (lit[r] > 0 ? windowWorth : 0)
                    + (closeTo >= 0 && contact[closeTo * MAX + r] > 0 ? closeWorth : 0);
            if (value > most) {
                most = value;
                best = r;
            }
        }
        return best;
    }

    private static float off(float area, float ideal) {
        float ratio = area > ideal ? area / ideal : ideal / area;
        return (ratio - 1) * 5;
    }

    /** How many rooms from this one on are wide and large enough for a bed. */
    private int fit(int first) {
        int count = 0;
        for (int r = first; r < rooms; r++) if (square[r] >= WIDE && area[r] >= 9) count++;
        return count;
    }

    /** Whether this is the last floor of a high house that has no bath yet. The floors below have the beds. */
    private boolean washes() { return needsBath && floor > 1 && floor == site.shape.floors() - 1; }

    private void assign() {
        Arrays.fill(type, null);
        dining = -1;
        int floors = site.shape.floors();
        boolean core = area[0] >= 14 && square[0] >= 3;
        if (floor > 0) {
            type[0] = Room.LANDING;
            // In a narrow house the stairs come up into the bedroom, which leaves the other room for the bath. Only on
            // the top floor: anywhere else people would have to walk through it to get further up.
            boolean loft = floor == floors - 1 && area[0] >= 9 && square[0] >= WIDE && (fit(1) == 0 || (floor == 1 || needsBath) && rooms == 2 && area[0] >= 11 && area[1] <= 14);
            if (loft) type[0] = Room.BEDROOM;
            int bath = floor == 1 || floor == 3 || rooms > 4 || needsBath ? pick(8, 2, 4, 0, 1, 0) : -1;
            // A floor with a single room is worth more as a bedroom, but in a high narrow house the last one is the bath if there is none yet.
            if (bath >= 0 && (rooms > 2 || loft || washes() && area[bath] <= 16)) type[bath] = Room.BATHROOM;
            int beds = loft ? 1 : 0;
            for (int r = pick(400, WIDE, 9, 0, 0, -1); r >= 0; r = pick(400, WIDE, 9, 0, 0, -1)) {
                type[r] = beds >= 4 || beds >= 1 && floor >= 2 && area[r] < 14 ? Room.STUDY : Room.BEDROOM;
                beds++;
            }
        } else if (floors == 1) {
            type[0] = core ? Room.LIVING : Room.HALL;
            int bath = pick(7, 2, 4, -1, 2, 0);
            if (bath >= 0) type[bath] = Room.BATHROOM;
            int living = 0;
            if (!core) {
                living = pick(32, 3, 12, 4, 2, 0);
                if (living >= 0) type[living] = Room.LIVING;
            }
            int bed = pick(16, WIDE, 9, 3, 0, -1);
            if (bed >= 0) type[bed] = Room.BEDROOM;
            int kitchen = living < 0 ? -1 : pick(14, 3, 9, 1, 3, living);
            if (kitchen >= 0 && (area[living] < 40 || rooms > 4)) type[kitchen] = Room.KITCHEN;
            else if (living >= 0) type[living] = Room.GREAT_ROOM;
            if (living < 0 && core) type[0] = Room.GREAT_ROOM;
            int only = Math.max(living, 0);
            if (bed < 0 && area[only] >= 12 && square[only] >= WIDE) type[only] = Room.STUDIO;
            for (int r = pick(400, WIDE, 9, 0, 0, -1), n = 0; r >= 0; r = pick(400, WIDE, 9, 0, 0, -1), n++)
                type[r] = n < 2 ? Room.BEDROOM : Room.STUDY;
        } else {
            type[0] = core ? Room.LIVING : Room.HALL;
            int living = 0;
            if (!core) {
                living = pick(30, 3, 10, 4, 1, 0);
                if (living >= 0) type[living] = Room.LIVING;
            }
            int kitchen = living < 0 ? -1 : pick(18, 3, 9, 2, 3, living);
            if (kitchen >= 0) type[kitchen] = Room.KITCHEN;
            else if (living >= 0) type[living] = Room.GREAT_ROOM;
            int toilet = -1;
            for (int r = 0; r < rooms; r++) if (type[r] == null && area[r] >= 2 && area[r] <= 9
                    && (toilet < 0 || area[r] < area[toilet])) toilet = r;
            if (toilet >= 0) type[toilet] = Room.TOILET;
            int table = pick(16, 3, 9, 2, 4, kitchen);
            if (table >= 0) type[table] = Room.DINING;
            for (int r = pick(400, WIDE, 9, 0, 0, -1), n = 0; r >= 0; r = pick(400, WIDE, 9, 0, 0, -1), n++)
                type[r] = n == 0 ? Room.STUDY : Room.BEDROOM;
        }
        for (int r = 0; r < rooms; r++) if (type[r] == null) type[r] = Room.STORE;
        if (floor > 0) return;
        for (int r = 0; r < rooms; r++) if (type[r] == Room.DINING) dining = r;
        for (int r = 0; r < rooms && dining < 0; r++) if (type[r] == Room.KITCHEN && area[r] >= 14 && square[r] >= 3) dining = r;
        for (int r = 0; r < rooms && dining < 0; r++) if (type[r].lounge()) dining = r;
    }

    private void rate() {
        int stores = 0, beds = 0, baths = 0, kitchens = 0, lounges = 0, floorSpace = 0;
        boolean vast = false, large = site.area > SMALL;
        for (int r = 0; r < rooms; r++) {
            Room t = type[r];
            floorSpace += area[r];
            if (sleeps(t)) beds++;
            if (t == Room.BATHROOM || t == Room.TOILET) baths++;
            if (t == Room.KITCHEN || t == Room.GREAT_ROOM || t == Room.STUDIO) kitchens++;
            if (t.lounge()) lounges++;
            boolean open = floor == 0 && site.area <= SMALL;
            float ideal = switch (t) {
                case HALL -> 9;
                case LANDING -> 8;
                case LIVING -> 28;
                case GREAT_ROOM, STUDIO -> open ? Math.max(30, site.area * .85f) : 36;
                case KITCHEN -> 15;
                case DINING -> 15;
                case BATHROOM -> 8;
                case TOILET -> 4;
                case BEDROOM -> 16;
                case STUDY -> 11;
                case STORE -> 3;
            };
            float cost = Math.min(off(area[r], ideal), 20);
            // Two bedrooms are worth more than a hall with a bed in it, but not more than the bathroom of a small home.
            if (t == Room.BEDROOM && large && area[r] > 34) cost += (area[r] - 34) * .6f;
            vast |= large && t == Room.BEDROOM && area[r] > 40;
            if (r == 0 && t == Room.BEDROOM) cost += 6 + Math.max(0, area[r] - 26);
            if (t == Room.HALL || t == Room.LANDING) cost = area[r] > ideal ? (area[r] - ideal) * (t == Room.LANDING ? 1.3f : .8f) : 0;
            // Long thin or ragged rooms are hard to furnish.
            int box = (right[r] - left[r] + 1) * (bottom[r] - top[r] + 1);
            cost += (1 - (float) area[r] / box) * (r == 0 ? 3 : 8);
            int wanted = switch (t) {
                case LIVING, GREAT_ROOM, STUDIO, BEDROOM, DINING, KITCHEN -> 3;
                case STUDY -> WIDE;
                case BATHROOM -> 2;
                default -> 1;
            };
            if (square[r] < wanted) cost += 5 * (wanted - square[r]);
            float shape = (float) area[r] / (square[r] * square[r]);
            if (r > 0 && shape > 2.5f) cost += (shape - 2.5f) * 3;
            if (lit[r] == 0) cost += switch (t) {
                case LIVING, GREAT_ROOM, STUDIO, BEDROOM -> 7;
                case KITCHEN, DINING, STUDY -> 3;
                default -> 0;
            };
            if (t == Room.BATHROOM && area[r] > 9) cost += (area[r] - 9) * .8f;
            if (t == Room.STORE) cost += 3 + 4 * stores++;
            score -= cost;
        }
        if (floor == 0) score -= (kitchens == 0 ? 25 : 0) + (lounges == 0 ? 25 : 0) + (baths == 0 ? 9 : 0);
        boolean bath = baths > 0 || floor != 1 && !needsBath && site.shape.floors() > 1;
        flawed = !bath || beds == 0 && !(baths > 0 && washes()) && (floor > 0 || site.shape.floors() == 1);
        flawed |= vast;
        if (!bath) score -= 22;
        // There are few windows under a slope, and each is missed.
        score -= blinded * (site.slopes(floor) ? 40 : 5);
        if (floor > 0 || site.shape.floors() == 1) score -= beds > 0 || baths > 0 && washes() ? 0 : 25;
        // Only small houses do without a kitchen of their own.
        if (floor == 0 && dining >= 0 && (type[dining] == Room.STUDIO || type[dining] == Room.GREAT_ROOM)) {
            int fine = type[dining] == Room.STUDIO || site.shape.floors() > 1 ? SMALL : 60;
            score -= Math.clamp((site.area - fine) * .6f, 0, 40);
        }
        // More bedrooms are better, up to a point, so big floors are not cut into a few halls.
        if (floor > 0) score += Math.min(beds, 4) * 5;
        else if (site.area > SMALL) score += Math.min(rooms, 6) * 2;
        score += 30f * floorSpace / site.area;
    }

    /**
     * Decides which room each room is entered from, halls first. A small room that can only be reached through a
     * bedroom becomes that bedroom's bathroom or dressing room. Leaving out more than a few blocks of floor
     * because no way in can be made rules the layout out.
     */
    private void connect(float beat) {
        Arrays.fill(from, -1);
        order[0] = 0;
        reached = 1;
        int done = 1, suites = 0;
        while (true) {
            int a = -1, b = -1;
            float least = 1000;
            for (int k = 0; k < reached; k++) for (int r = 0; r < rooms; r++) {
                // A closet with room for nothing but its door is better as wall.
                if (type[r] == Room.STORE && area[r] < 2) continue;
                int doors = contact[order[k] * MAX + r];
                if ((done >> r & 1) != 0 || doors == 0 && loose[order[k] * MAX + r] == 0) continue;
                float cost = passing(type[order[k]], type[r]) - Math.min(doors, 4) * .1f + (doors == 0 ? 4 : 0);
                if (cost < least) {
                    least = cost;
                    a = order[k];
                    b = r;
                }
            }
            if (a < 0) break;
            if (closed(type[a]) && (type[b] == Room.BEDROOM || type[b] == Room.STUDY)) {
                boolean wasBed = type[b] == Room.BEDROOM;
                if (type[a] == Room.BATHROOM && !closed(type[from[a]]) && area[a] >= 9 && square[a] >= WIDE && area[b] >= 4 && area[b] <= 14) {
                    // Better to walk through the bedroom to the bath than the other way round.
                    type[a] = Room.BEDROOM;
                    type[b] = Room.BATHROOM;
                    suites |= 1 << a;
                    least = 8;
                } else if (type[a] == Room.BEDROOM && (suites >> a & 1) == 0 && area[b] >= 4 && area[b] <= 14 && square[b] >= 2) {
                    type[b] = Room.BATHROOM;
                    suites |= 1 << a;
                    least = 8;
                } else if (area[b] <= 14) {
                    type[b] = Room.STORE;
                    least = 9 + Math.max(0, area[b] - 5) * 1.5f;
                } else if (type[b] == Room.BEDROOM) flawed = true;
                if (wasBed && floor > 0 && type[a] != Room.BEDROOM && type[b] != Room.BEDROOM) score -= 5;
            }
            from[b] = a;
            order[reached++] = b;
            done |= 1 << b;
            score -= Math.max(0, least);
        }
        if (floor > 0 || site.shape.floors() == 1) {
            boolean bed = false;
            for (int k = 0; k < reached; k++) bed |= sleeps(type[order[k]]) || type[order[k]] == Room.BATHROOM && washes();
            if (!bed) {
                flawed = true;
                score -= 30;
            }
        }
        if (score <= beat) return;
        int kept = 0;
        for (int k = 0; k < reached; k++) kept += area[order[k]];
        int lost = -kept;
        for (int i : site.blocks) if (label[i] >= 0 && !stairs(i) && !divides(i, done)) lost++;
        score -= lost * 3 + idle() * IDLE;
        if (lost > mostLost(site, resort)) score -= 1000;
    }

    /** How many blocks of a floor may be left out of reach. */
    static float mostLost(Site site, int resort) {
        return Math.max(resort > 0 && site.area < 45 ? 5 : 3, site.area * (resort > 1 ? .22f : MOST_LOST));
    }

    /** Whether people have their beds there. All in one room is for small homes: any other has a bedroom with a door. */
    private boolean sleeps(Room room) { return room == Room.BEDROOM || room == Room.STUDIO && site.area <= SMALL; }

    /** Counts wall blocks that part no two rooms, such as the middle of a thick wall. */
    private int idle() {
        int count = 0, down = site.stride;
        for (int i : site.blocks) {
            if (room[i] >= 0 || stairs(i) || site.low(floor, i)) continue;
            int one = -1;
            boolean needed = false;
            for (int row = i - down; row <= i + down && !needed; row += down) for (int c = row - 1; c <= row + 1; c++) {
                int r = room[c];
                if (r < 0 ? stairs(c) : one >= 0 && r != one) {
                    needed = true;
                    break;
                }
                if (r >= 0) one = r;
            }
            if (!needed) count++;
        }
        return count;
    }

    /** True for a wall block beside a room that is kept, so it is there to part rooms. */
    private boolean divides(int cell, int kept) {
        if (room[cell] >= 0) return false;
        for (int s : site.step) if (room[cell + s] >= 0 && (kept >> room[cell + s] & 1) != 0) return true;
        return false;
    }

    private static boolean closed(Room room) {
        return switch (room) {
            case BEDROOM, STUDY, BATHROOM, TOILET, STORE -> true;
            default -> false;
        };
    }

    private static float passing(Room a, Room b) {
        return switch (a) {
            case HALL, LANDING -> 0;
            case LIVING, GREAT_ROOM, STUDIO, DINING -> b == Room.TOILET || b == Room.BATHROOM ? 2 : 1;
            case KITCHEN -> b == Room.BEDROOM || b == Room.BATHROOM ? 5 : b == Room.STUDY ? 3 : 1.5f;
            case BEDROOM -> b == Room.BATHROOM || b == Room.STORE ? 5 : 45;
            case STUDY -> b == Room.STORE ? 6 : 45;
            case BATHROOM, TOILET, STORE -> 60;
        };
    }

    int contact(int a, int b) { return contact[a * MAX + b]; }
}
