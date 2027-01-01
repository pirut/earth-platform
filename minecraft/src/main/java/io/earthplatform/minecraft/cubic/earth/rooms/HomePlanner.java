package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * Plans the inside of detached and terraced homes. Free of shared state: call the static methods from any thread, or keep a
 * planner between {@link #door()} and {@link #plan()} to look for the front door only once.
 *
 * <p>The front door comes first, then a few places for the stairs, then many ways to divide each floor. The
 * best scoring combination is given doors and furnished. A piece of furniture is only placed if every free
 * block of its room can still be walked to, so nothing is ever shut in.
 */
public final class HomePlanner {
    private static final int MAX_FLOORS = 8, MIN_HEIGHT = 3, MAX_HEIGHT = 8, MIN_AREA = 16, MAX_AREA = 900, MAX_SIDE = 128;
    private static final int PLACES = 3, MORE_PLACES = 40, FIRST_TRIES = 4, MORE_TRIES = 8, LAST_TRIES = 30, MAX_WALL = 4;
    private static final int ENOUGH = 4;

    private final HomeShape shape;
    private final Site site;
    private final Dice dice;
    private final int[] layers;
    /** A furnished home's blocks and rooms, or null while nothing but a few entries is needed. */
    private short[] cells;
    private byte[] rooms;
    private long[] few = new long[16];
    private int fewCount;
    /** The free block inside the front door, or -1, and the side the door leads out to. */
    private int entrance = -1;
    private Side out;
    private int doorBlock = -1;
    /** The outer wall blocks the front door and the way through to it take up. */
    private final boolean[] passage;

    /** Why there is nothing to plan, known before anything is set aside for it. */
    private final HomePlan.Reason refused;
    private final HomePlan.Reason checked;

    /** Finds the place for the front door. One thread at a time may use a planner. */
    public HomePlanner(HomeShape shape) {
        this.shape = shape;
        refused = refuse(shape);
        if (refused != HomePlan.Reason.NONE) {
            checked = refused;
            site = null;
            dice = null;
            layers = new int[1];
            passage = null;
            return;
        }
        site = new Site(shape);
        dice = new Dice(shape.seed ^ 0x486f6d65506c616eL);
        layers = new int[shape.floors() + 1];
        for (int f = 0; f < shape.floors(); f++) layers[f + 1] = layers[f] + shape.floorHeight(f);
        passage = new boolean[site.size];
        checked = check();
        if (site.area > 0 && checked != HomePlan.Reason.TOO_LARGE) findEntrance();
    }

    /**
     * Never throws and never returns null. A shape it cannot plan gives an open-plan result with the reason. A
     * building that is no home, or far too big for one, is refused before any work is done and holds next to nothing.
     */
    public static HomePlan plan(HomeShape shape) { return new HomePlanner(shape).plan(); }

    /** Only the front door, see {@link #door()}. */
    public static HomePlan door(HomeShape shape) { return new HomePlanner(shape).door(); }

    /** Whether there is a place for a front door in a shape and room for a home behind it. */
    static boolean suits(HomeShape shape) {
        HomePlanner planner = new HomePlanner(shape);
        return planner.checked == HomePlan.Reason.NONE && planner.entrance >= 0;
    }

    /** Whether a building's box is longer than any home, so there is no use in making a shape of it. */
    public static boolean tooLong(int width, int depth) { return width > MAX_SIDE || depth > MAX_SIDE; }

    /**
     * Only the front door, exactly as {@link #plan()} hangs it, with the blocks that go with it: the way
     * through a thick wall, and what closes the gaps beside it. Far cheaper than a whole plan. Empty if there is no
     * place for one, and then {@link #plan()} has none either.
     */
    public HomePlan door() {
        fewCount = 0;
        if (doorBlock >= 0) hangFrontDoor();
        return made(null, null, HomePlan.pack(few, fewCount), refused != HomePlan.Reason.NONE ? refused : HomePlan.Reason.NO_ROOMS);
    }

    private HomePlan made(short[] cells, byte[] rooms, long[] few, HomePlan.Reason reason) {
        int at = -1;
        if (doorBlock >= 0) for (at = entrance; at == entrance || site.outerWall[at]; at += site.step[out.ordinal()]) { }
        return new HomePlan(shape, layers, cells, rooms, few, reason, at < 0 ? 0 : shape.minX + site.x(at) - 1, at < 0 ? 0 : shape.minZ + site.z(at) - 1, out);
    }

    private static HomePlan.Reason refuse(HomeShape shape) {
        if (shape.use != HomeUse.DETACHED && shape.use != HomeUse.TERRACED) return HomePlan.Reason.NOT_A_HOME;
        if (shape.floors() < 1 || shape.floors() > MAX_FLOORS) return HomePlan.Reason.FLOORS;
        for (int f = 0; f < shape.floors(); f++)
            if (shape.floorHeight(f) < MIN_HEIGHT || shape.floorHeight(f) > MAX_HEIGHT) return HomePlan.Reason.FLOORS;
        return tooLong(shape.width, shape.depth) || shape.area() > 2 * MAX_AREA ? HomePlan.Reason.TOO_LARGE : HomePlan.Reason.NONE;
    }

    /** The whole inside. Only once: after this the planner is used up. */
    public HomePlan plan() {
        if (refused != HomePlan.Reason.NONE) return made(null, null, new long[0], refused);
        fewCount = 0;
        settle();
        HomePlan.Reason reason = outcome;
        if (reason == HomePlan.Reason.NONE) furnish();
        if (reason != HomePlan.Reason.NONE && reason != HomePlan.Reason.TOO_LARGE) openPlan();
        if (doorBlock >= 0) hangFrontDoor();
        return made(cells, rooms, cells == null ? HomePlan.pack(few, fewCount) : null, reason);
    }

    private HomePlan.Reason check() {
        if (site.area + site.scraps < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        // Slanted walls pinch off a block or two at the corners, or a small back room. More than that is two buildings.
        if (site.scraps * 5 > site.area) return HomePlan.Reason.BROKEN;
        if (site.area < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        if (site.area > MAX_AREA) return HomePlan.Reason.TOO_LARGE;
        if (!site.roomy) return HomePlan.Reason.NO_ROOMS;
        return site.largestSquare(site.inside, new byte[site.size]) < 3 ? HomePlan.Reason.TOO_THIN : HomePlan.Reason.NONE;
    }

    /**
     * Picks an outer wall block with the inside on one side and open air on the other: in the entry the shell
     * leaves open if that can be done, or else on the street if there is one.
     */
    private void findEntrance() {
        float best = Float.NEGATIVE_INFINITY;
        for (int i : site.blocks) for (int s = 0; s < 4; s++) {
            // Right under a slope nobody gets through a door.
            if (site.low(0, i)) break;
            int step = site.step[s], thick = 0, at = i + step;
            boolean street = false, barred = false;
            while (thick < MAX_WALL && site.outerWall[at]) {
                barred |= shape.barred(site.shapeIndex(at));
                street |= shape.street(site.shapeIndex(at));
                thick++;
                at += step;
            }
            if (thick == 0 || barred || site.outerWall[at] || barred(at) || site.onShape(at) && barred(at + step) || site.onShape(at) && shape.cell(site.shapeIndex(at)) != HomeShape.OUTSIDE) continue;
            int across = site.step[s + 1 & 3], hung = -1, worth = Integer.MIN_VALUE, open = 0, shaded = 0;
            for (int k = 1; k <= thick; k++) {
                int wall = i + step * k;
                if (avoidable(i, step, across, thick, k)) continue;
                int gaps = (solid(wall + across) ? 0 : 1) + (solid(wall - across) ? 0 : 1);
                int shades = (shades(wall + across) ? 1 : 0) + (shades(wall - across) ? 1 : 0) + (shades(wall) ? 1 : 0);
                int value = (site.outerWall[wall + across] ? 1 : 0) + (site.outerWall[wall - across] ? 1 : 0)
                        + (shape.entry(site.shapeIndex(wall)) ? 40 : 0) - 3 * gaps - 3 * shades;
                if (value > worth) {
                    worth = value;
                    hung = wall;
                    open = gaps;
                    shaded = shades;
                }
            }
            if (hung < 0) continue;
            int jambs = (site.outerWall[hung + across] ? 1 : 0) + (site.outerWall[hung - across] ? 1 : 0);
            // A gap beside the door can be closed, but a place without one looks better, above all without one before a window.
            float score = (shape.entry(site.shapeIndex(hung)) ? 1000 : 0) + (street ? 300 : 0) + jambs * 9 - open * 40 - shaded * 45 - thick * 4 - (site.windows[hung] & 1) * 3
                    + dice.unit() * 8;
            for (int k = 1; k <= 3 && site.inside[i - step * k]; k++) score += 2;
            if (score <= best) continue;
            // Steps are fine if the ground asks for them, but a door on the level is easier.
            int steps = shape.ways.steps(shape.minX + site.x(at) - 1, shape.minZ + site.z(at) - 1, Side.of(s));
            score -= steps * 15;
            if (steps != HomeShape.Ways.NONE && score > best) {
                best = score;
                entrance = i;
                out = Side.of(s);
                doorBlock = hung;
            }
        }
        if (entrance >= 0) for (int step = site.step[out.ordinal()], at = entrance + step; site.outerWall[at]; at += step) passage[at] = true;
    }

    private boolean barred(int cell) { return site.onShape(cell) && shape.barred(site.shapeIndex(cell)); }

    /** True if a door this far out could be walked round: through a gap beside the way in, or a room beside the way out. */
    private boolean avoidable(int start, int step, int across, int thick, int door) {
        for (int k = 1; k <= thick; k++) for (int turn = -1; turn <= 1; turn += 2) {
            int beside = start + step * k + across * turn;
            if (k < door && !solid(beside)) return true;
            // Nothing can be put beside a door on the edge of the box.
            if (k == door && !site.onShape(beside)) return true;
            if (k > door && site.onShape(beside) && shape.cell(site.shapeIndex(beside)) == HomeShape.INSIDE) return true;
        }
        return false;
    }

    /** True for the inside, for outer wall the shell is known to have, and for a neighbour's. */
    private boolean solid(int cell) {
        return site.inside[cell] || site.outerWall[cell] && !shape.implied(site.shapeIndex(cell))
                || site.onShape(cell) && shape.taken(site.shapeIndex(cell));
    }

    /** True where the shell has nothing and the plan puts nothing. A furnished plan fills the scraps cut off from the home. */
    private boolean open(int cell) { return !solid(cell) && !(site.onShape(cell) && shape.cell(site.shapeIndex(cell)) == HomeShape.INSIDE); }

    /** True if a wall or door in this gap would cover the only open face of a ground floor window. */
    private boolean shades(int gap) {
        if (!open(gap)) return false;
        for (int step : site.step) {
            int pane = gap + step, faces = 0;
            if (site.inside[pane] || !solid(pane) || (site.windows[pane] & 1) == 0) continue;
            for (int s : site.step) if (open(pane + s)) faces++;
            if (faces == 1) return true;
        }
        return false;
    }

    private void hangFrontDoor() {
        // Not the shared dice, so the door is the same whether or not rooms were planned first.
        boolean right = new Dice(shape.seed ^ 0x68696e67654cL).chance(.5f);
        for (int at = 0; at < site.size; at++) {
            if (!site.outerWall[at] || !passage[at] && !shape.entry(site.shapeIndex(at))) continue;
            for (int h = 1; h <= 2; h++) put(0, h, at, at == doorBlock ? HomeCell.door(out.opposite(), h == 2, right, true)
                    : passage[at] ? HomeCell.PASSAGE : HomeCell.WALL);
        }
        // A shut door is a thin panel on the outer face of its block, so from an open side people could step in behind it.
        for (int turn = 1; turn <= 3; turn += 2) {
            int beside = doorBlock + site.step[out.ordinal() + turn & 3];
            if (solid(beside) || site.outerWall[beside] && shape.entry(site.shapeIndex(beside))) continue;
            short fill = shades(beside) ? HomeCell.GLASS : HomeCell.WALL;
            for (int h = 1; h <= 2; h++) put(0, h, beside, fill);
        }
    }

    void put(int floor, int height, int cell, short value) {
        int index = (layers[floor] + height) * shape.width * shape.depth + site.shapeIndex(cell);
        if (cells != null) cells[index] = value;
        else {
            if (fewCount == few.length) few = Arrays.copyOf(few, fewCount * 2);
            few[fewCount++] = (long) index << 32 | value & 0xffff;
        }
    }

    /** What a furnished home has in a block so far. */
    short get(int floor, int height, int cell) { return cells[(layers[floor] + height) * shape.width * shape.depth + site.shapeIndex(cell)]; }

    /** True for an outer wall block that the way to the front door runs through. */
    boolean leadsOut(int cell) { return passage[cell]; }

    /** What {@link #settle} came to, or null before it. */
    private HomePlan.Reason outcome;
    /** The divided floors of a home that gets rooms. */
    private Furnisher[] divided;

    /** Settles the stairs and how the floors are divided, which {@link #plan} goes on from. It comes out the same whether that is asked for apart or not. */
    public void settle() {
        if (outcome == null) outcome = refused != HomePlan.Reason.NONE ? refused : checked != HomePlan.Reason.NONE ? checked : entrance < 0 ? HomePlan.Reason.NO_ENTRANCE : divide();
    }

    /** Whether there will be rooms. Only once they are settled. */
    public boolean furnished() { return divided != null; }

    /** Whether there will be a room to sleep in. Only once they are settled. */
    public boolean sleeps() {
        if (divided != null) for (Furnisher furnisher : divided) for (int i : site.blocks) {
            int room = furnisher.layout.room[i];
            if (room >= 0 && (furnisher.layout.type[room] == Room.BEDROOM || furnisher.layout.type[room] == Room.STUDIO)) return true;
        }
        return false;
    }

    /**
     * How high the rooms or stairs right behind a block of the outer wall reach on the highest floor, in blocks over it: 0 if an inner wall is
     * there, also at the end of a niche, -1 if there is no more than filled space. Only once rooms are settled.
     */
    public int behind(int x, int z) {
        int at = (z - shape.minZ + 1) * site.stride + x - shape.minX + 1, floor = shape.floors() - 1, high = -1;
        for (int step : site.step) {
            int cell = at + step;
            if (!site.inside[cell]) continue;
            Layout layout = divided[floor].layout;
            Stairs stairs = divided[floor].stairs;
            if (used(layout, stairs, floor, cell) && !walled(layout, stairs, floor, cell)) high = Math.max(high, site.clear(floor, cell));
            else if (!niche(layout, floor, cell) || partition(layout, stairs, floor, cell)) high = Math.max(high, 0);
        }
        return high;
    }

    /** Whether a free block belongs to a room or to stairs, or is a niche beside such a block. */
    private boolean used(Layout layout, Stairs stairs, int floor, int cell) {
        if (lived(layout, stairs, floor, cell)) return true;
        for (int step : site.step) if (site.inside[cell + step] && lived(layout, stairs, floor, cell + step)) return true;
        return false;
    }

    /** Whether a niche ends at an inner wall with a room or stairs on its other side. */
    private boolean partition(Layout layout, Stairs stairs, int floor, int cell) {
        for (int step : site.step) if (site.inside[cell + step] && used(layout, stairs, floor, cell + step)) return true;
        return false;
    }

    private boolean lived(Layout layout, Stairs stairs, int floor, int cell) { return layout.room[cell] >= 0 || Stairs.taken(stairs.use[floor][cell]); }

    /** Whether a block is too low to stand in, but has a window that light could come in by. */
    private boolean niche(Layout layout, int floor, int cell) { return site.low(floor, cell) && layout.window(cell); }

    private HomePlan.Reason divide() {
        flooded = new boolean[site.size];
        queue = new int[site.area];
        int floors = shape.floors();
        HomePlan.Reason reason = HomePlan.Reason.NO_STAIRS;
        // If the first few staircases cut off part of the home, look at many more, then at winding ones, and in the end wall a corner up:
        // stairs to every floor matter more.
        Furnisher[] kept = null;
        int least = Integer.MAX_VALUE;
        for (int round = 0; round < (kept == null ? 5 : 3); round++) {
            Stairs[] places = floors == 1 ? new Stairs[]{Stairs.none(site)} : round == 2 || round == 3 ? Stairs.findWinding(site, entrance, dice, MORE_PLACES)
                    : Stairs.find(site, entrance, dice, round == 0 ? PLACES : MORE_PLACES, round == 0);
            if (places.length == 0) continue;
            reason = HomePlan.Reason.NO_ROOMS;
            Furnisher[] done = divide(places, round > 2 ? 2 : Math.min(round, 1));
            if (done == null) continue;
            int lacks = lacks(done);
            if (lacks < least) {
                least = lacks;
                kept = done;
            }
            // Winding stairs take less of a narrow house, and can leave room for what the straight ones do without.
            if (least > 0 && round < 2 && floors > 1) round = 1;
            else break;
        }
        divided = kept;
        return kept != null ? HomePlan.Reason.NONE : reason;
    }

    private void furnish() {
        int floors = shape.floors(), plane = shape.width * shape.depth;
        cells = new short[plane * layers[floors]];
        rooms = new byte[plane * floors];
        for (Furnisher furnisher : divided) writeWalls(furnisher.layout, furnisher.stairs, furnisher.floor);
        writeStairs(divided[0].stairs);
        // From the top, as a lamp can lie in the ceiling where something stands on it upstairs.
        for (int f = floors - 1; f >= 0; f--) divided[f].run();
        for (int at = 0; at < site.size; at++) if (site.outerWall[at] && !passage[at])
            for (int f = 0, lined = shape.lined(site.shapeIndex(at)) & ~site.windows[at]; f < floors; f++)
                if ((lined >> f & 1) != 0) for (int h = 1; h < shape.floorHeight(f); h++) put(f, h, at, HomeCell.WALL);
    }

    /** How many upper floors have no bed, and whether the home has no toilet. */
    private static int lacks(Furnisher[] done) {
        int lacks = 0;
        boolean bath = false;
        for (Furnisher furnisher : done) {
            boolean bed = furnisher.floor == 0;
            for (int k = 0; k < furnisher.layout.reached; k++) {
                Room room = furnisher.layout.type[furnisher.layout.order[k]];
                bed |= room == Room.BEDROOM;
                bath |= room == Room.BATHROOM || room == Room.TOILET;
            }
            if (!bed) lacks++;
        }
        return bath ? lacks : lacks + 1;
    }

    /** Divides every floor and hangs the doors, or gives null if that cannot be done well enough. */
    private Furnisher[] divide(Stairs[] places, int round) {
        int floors = shape.floors();
        Layout[] best = new Layout[floors], trial = new Layout[floors];
        Stairs stairs = null;
        float most = -500;
        int work = 0;
        for (Stairs place : places) {
            if (cutsOff(place, round)) continue;
            float total = place.score;
            // Two floors are enough to judge a staircase by, unless that has failed once.
            for (int f = 0; f < (round == 0 ? Math.min(floors, 2) : floors); f++) {
                trial[f] = tryFloor(place, f, trial[f], floors == 1 ? FIRST_TRIES * 4 : FIRST_TRIES * (round * 2 + 1), 0, false, round);
                total += trial[f].score;
                if (total < -500) break;
            }
            // The second time round the first few staircases that work will do.
            if (total > -500 && round > 0 && ++work == ENOUGH && total <= most) break;
            if (total <= most) continue;
            most = total;
            stairs = place;
            Layout[] swap = best;
            best = trial;
            trial = swap;
            if (work == ENOUGH) break;
        }
        if (stairs == null) return null;
        Furnisher[] done = new Furnisher[floors];
        boolean bath = false;
        for (int f = 0; f < floors; f++) {
            // The first floor up is where a bathroom goes. If it found no room there, a higher floor has to.
            best[f] = tryFloor(stairs, f, best[f], f < 2 ? MORE_TRIES : FIRST_TRIES + MORE_TRIES,
                    LAST_TRIES, f > 0 && !bath, round);
            if (best[f].score < -500) return null;
            done[f] = new Furnisher(this, site, best[f], stairs, f, entrance, dice);
            if (!done[f].hangDoors()) return null;
            for (int r = 0; r < best[f].rooms; r++) bath |= best[f].type[r] == Room.BATHROOM || best[f].type[r] == Room.TOILET;
        }
        return done;
    }

    // Used over and over, as many staircases are looked at.
    private boolean[] flooded;
    private int[] queue;

    /** True if stairs leave too much of a floor out of reach, or part of the way up, however the rooms are laid out. Quick to see, and spares a lot of tries. */
    private boolean cutsOff(Stairs stairs, int resort) {
        for (int f = 0; f < shape.floors(); f++) {
            byte[] use = stairs.use[f];
            if (stairs.ends[f].length == 0) continue;
            boolean[] seen = flooded;
            Arrays.fill(seen, false);
            int count = 0, open = 0;
            queue[count++] = stairs.ends[f][0];
            seen[queue[0]] = true;
            for (int head = 0; head < count; head++) for (int step : site.step) {
                int next = queue[head] + step;
                if (!site.inside[next] || seen[next] || use[next] != Stairs.NONE) continue;
                seen[next] = true;
                queue[count++] = next;
            }
            for (int end : stairs.ends[f]) if (!seen[end]) return true;
            if (f == 0 && !seen[entrance]) return true;
            for (int i : site.blocks) if (use[i] == Stairs.NONE) open++;
            if (open - count > Layout.mostLost(site, resort)) return true;
        }
        return false;
    }

    private final Layout[] spares = new Layout[MAX_FLOORS];

    /**
     * Keeps the better of what is there and some fresh tries, and goes on a while if the best is still flawed.
     * A layout that belongs to other stairs is not reused.
     */
    private Layout tryFloor(Stairs stairs, int floor, Layout have, int tries, int extra, boolean bath, int resort) {
        Layout best = have, other = spares[floor];
        if (best == null) best = new Layout(site, floor);
        if (other == null) other = new Layout(site, floor);
        if (best.owner != stairs || best.needsBath != bath) {
            best.owner = stairs;
            best.score = Float.NEGATIVE_INFINITY;
        }
        other.owner = stairs;
        best.needsBath = bath;
        other.needsBath = bath;
        best.resort = resort;
        other.resort = resort;
        // Small floors are quick to divide and hard to divide well.
        tries = tries * Math.clamp(100 / site.area, 1, 3);
        for (int k = 0; k < tries || k < tries + extra && best.flawed; k++) {
            other.divide(stairs, floor == 0 ? entrance : -1, dice, best.score);
            if (other.score > best.score) {
                Layout swap = best;
                best = other;
                other = swap;
            }
        }
        spares[floor] = other;
        return best;
    }

    /** Whether an inner wall stands in a block, or what is too low to stand in, but for a niche before a window that {@link #behind} counts. A door may still go through it. */
    private boolean walled(Layout layout, Stairs stairs, int floor, int cell) {
        return !site.inside[cell] || !lived(layout, stairs, floor, cell) && !(niche(layout, floor, cell)
                && (used(layout, stairs, floor, cell) || partition(layout, stairs, floor, cell)));
    }

    private void writeWalls(Layout layout, Stairs stairs, int floor) {
        int plane = shape.width * shape.depth, height = shape.floorHeight(floor);
        for (int i = 0; i < plane; i++) {
            if (shape.cell(i) != HomeShape.INSIDE) continue;
            int cell = (i / shape.width + 1) * site.stride + i % shape.width + 1;
            int room = layout.room[cell];
            if (room >= 0) rooms[floor * plane + i] = (byte) (layout.type[room].ordinal() + 1);
            // Under a slope the shell stays over the ceiling, and what is too low to stand in is wall but for the niche of a window by a room.
            int top = site.clear(floor, cell);
            boolean wall = walled(layout, stairs, floor, cell);
            for (int h = 1; h < height; h++) put(floor, h, cell, h > top ? HomeCell.EMPTY : wall && (h >= 3 || !layout.gap[cell]) ? HomeCell.WALL : HomeCell.AIR);
        }
    }

    private void writeStairs(Stairs stairs) {
        for (int f = 0; f < shape.floors() - 1; f++) {
            int height = shape.floorHeight(f);
            for (int k = 1; k <= height; k++) {
                int at = stairs.steps[f][k - 1];
                if (!stairs.over(f) && at != stairs.foot[f]) for (int h = 1; h < k; h++) put(f, h, at, HomeCell.WALL);
                if (k < height) put(f, k, at, HomeCell.stair(stairs.climb[f][k - 1]));
                if (k > 1 || Stairs.opensEarly(height)) put(f + 1, 0, k > 1 ? stairs.steps[f][k - 2] : stairs.foot[f], HomeCell.OPENING);
            }
            put(f + 1, 0, stairs.steps[f][height - 1], HomeCell.stair(stairs.climb[f][height - 1]));
        }
    }

    /** Lights every floor of a home that gets no rooms, so that nothing spawns in it. */
    private void openPlan() {
        int[] all = new int[shape.width * shape.depth];
        int count = 0;
        // Scraps cut off from the rest are empty space here too.
        for (int i = 0; i < all.length; i++) if (shape.cell(i) == HomeShape.INSIDE) all[count++] = (i / shape.width + 1) * site.stride + i % shape.width + 1;
        all = Arrays.copyOf(all, count);
        boolean[] open = new boolean[site.size];
        for (int i : all) open[i] = true;
        int[] line = new int[count];
        for (int f = 0; f < shape.floors(); f++) {
            int height = shape.floorHeight(f);
            byte[] near = new byte[site.size];
            for (int i : all) {
                if (i == entrance) continue;
                if (height > 3 ? site.x(i) % 7 == 3 && site.z(i) % 7 == 3 : (site.x(i) + site.z(i)) % 7 == 3 && torch(f, i) >= 0) light(f, i, open, near, line);
            }
            // A narrow or odd shape falls between the lights of the pattern. Each block that is still dark gets one as close as can be.
            for (int i : all) if (near[i] == 0) {
                int best = -1, most = -1, length = spread(i, height, open, null, line);
                for (int k = 0; k < length; k++) {
                    int at = line[k], free = 0;
                    if (at == entrance && count > 1) continue;
                    for (int step : site.step) if (open[at + step]) free++;
                    // A lamp on the floor is in the way, so it goes in a corner, and only where no wall can take a torch.
                    int worth = height > 3 ? 8 + free : torch(f, at) >= 0 ? 8 : 4 - free;
                    if (worth > most) {
                        most = worth;
                        best = at;
                    }
                }
                light(f, best < 0 ? i : best, open, near, line);
            }
        }
    }

    /** How many blocks away a light still leaves a floor well over the darkness monsters need. */
    private static final int SHINES = 8;

    private void light(int floor, int cell, boolean[] open, byte[] near, int[] line) {
        int height = shape.floorHeight(floor), wall = height > 3 ? -1 : torch(floor, cell);
        if (height > 3) put(floor, height - 1, cell, HomeCell.light(Mount.CEILING, Side.NORTH));
        else if (wall >= 0) put(floor, 2, cell, HomeCell.light(Mount.WALL, Side.of(wall).opposite()));
        else put(floor, 1, cell, HomeCell.light(Mount.TABLE, Side.NORTH));
        spread(cell, height, open, near, line);
    }

    /** Lists the blocks a light reaches across the floor, closest first, and marks them. */
    private int spread(int from, int height, boolean[] open, byte[] near, int[] line) {
        byte[] far = new byte[site.size];
        int count = 0;
        line[count++] = from;
        // Under a ceiling of six blocks and more some of the light is lost on the way down.
        far[from] = (byte) (1 + Math.clamp(height - 5, 0, 4));
        for (int head = 0; head < count; head++) {
            if (near != null) near[line[head]] = 1;
            if (far[line[head]] > SHINES) continue;
            for (int step : site.step) {
                int next = line[head] + step;
                if (!open[next] || far[next] != 0) continue;
                far[next] = (byte) (far[line[head]] + 1);
                line[count++] = next;
            }
        }
        return count;
    }

    /** The side of a block with a wall that can hold a torch, or -1. */
    private int torch(int floor, int cell) {
        for (int s = 0; s < 4; s++) {
            int wall = cell + site.step[s];
            // With no front door to close it, the shell's entry stays open.
            if (doorBlock < 0 && floor == 0 && site.outerWall[wall] && shape.entry(site.shapeIndex(wall))) continue;
            if (site.outerWall[wall] && solid(wall) && !passage[wall] && (site.windows[wall] >> floor & 1) == 0) return s;
        }
        return -1;
    }
}
