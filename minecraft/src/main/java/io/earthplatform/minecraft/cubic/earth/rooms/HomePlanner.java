package io.earthplatform.minecraft.cubic.earth.rooms;

import java.util.Arrays;

/**
 * Plans the inside of detached and terraced homes. Pure and free of shared state: call it from any thread.
 *
 * <p>The front door comes first, then a few places for the stairs, then many ways to divide each floor. The
 * best scoring combination is given doors and furnished. A piece of furniture is only placed if every free
 * block of its room can still be walked to, so nothing is ever shut in.
 */
public final class HomePlanner {
    private static final int MAX_FLOORS = 8, MIN_HEIGHT = 3, MAX_HEIGHT = 8, MIN_AREA = 16, MAX_AREA = 900, MAX_SIDE = 128;
    private static final int PLACES = 3, FIRST_TRIES = 4, MORE_TRIES = 8, LAST_TRIES = 30, MAX_WALL = 4;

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

    private HomePlanner(HomeShape shape) {
        this.shape = shape;
        site = new Site(shape);
        dice = new Dice(shape.seed ^ 0x486f6d65506c616eL);
        layers = new int[shape.floors() + 1];
        for (int f = 0; f < shape.floors(); f++) layers[f + 1] = layers[f] + shape.floorHeight(f);
        passage = new boolean[site.size];
    }

    /**
     * Never throws and never returns null. A shape it cannot plan gives an open-plan result with the reason. A
     * building that is no home, or far too big for one, is refused before any work is done and holds next to nothing.
     */
    public static HomePlan plan(HomeShape shape) {
        HomePlan.Reason reason = refuse(shape);
        return reason == HomePlan.Reason.NONE ? new HomePlanner(shape).run()
                : new HomePlan(shape, new int[1], null, null, new long[0], reason);
    }

    private static HomePlan.Reason refuse(HomeShape shape) {
        if (shape.use != HomeUse.DETACHED && shape.use != HomeUse.TERRACED) return HomePlan.Reason.NOT_A_HOME;
        if (shape.floors() < 1 || shape.floors() > MAX_FLOORS) return HomePlan.Reason.FLOORS;
        for (int f = 0; f < shape.floors(); f++)
            if (shape.floorHeight(f) < MIN_HEIGHT || shape.floorHeight(f) > MAX_HEIGHT) return HomePlan.Reason.FLOORS;
        return shape.width > MAX_SIDE || shape.depth > MAX_SIDE ? HomePlan.Reason.TOO_LARGE : HomePlan.Reason.NONE;
    }

    private HomePlan run() {
        HomePlan.Reason reason = check();
        if (site.area > 0 && reason != HomePlan.Reason.TOO_LARGE) findEntrance();
        if (reason == HomePlan.Reason.NONE && entrance < 0) reason = HomePlan.Reason.NO_ENTRANCE;
        if (reason == HomePlan.Reason.NONE) reason = furnish();
        if (reason != HomePlan.Reason.NONE && reason != HomePlan.Reason.TOO_LARGE) openPlan();
        if (doorBlock >= 0) hangFrontDoor();
        return new HomePlan(shape, layers, cells, rooms, cells == null ? HomePlan.pack(few, fewCount) : null, reason);
    }

    private HomePlan.Reason check() {
        if (site.area + site.scraps < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        // Slanted walls pinch off a block or two at the corners. More than that is two buildings.
        if (site.scraps * 12 > site.area) return HomePlan.Reason.BROKEN;
        if (site.area < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        if (site.area > MAX_AREA) return HomePlan.Reason.TOO_LARGE;
        return site.largestSquare(site.inside, new byte[site.size]) < 3 ? HomePlan.Reason.TOO_THIN : HomePlan.Reason.NONE;
    }

    /**
     * Picks an outer wall block with the inside on one side and open air on the other: in the entry the shell
     * leaves open if that can be done, or else on the street if there is one.
     */
    private void findEntrance() {
        float best = Float.NEGATIVE_INFINITY;
        for (int i : site.blocks) for (int s = 0; s < 4; s++) {
            int step = site.step[s], thick = 0, at = i + step;
            boolean street = false;
            while (thick < MAX_WALL && site.outerWall[at]) {
                street |= shape.street(site.shapeIndex(at));
                thick++;
                at += step;
            }
            if (thick == 0 || site.outerWall[at] || site.onShape(at) && shape.cell(site.shapeIndex(at)) != HomeShape.OUTSIDE) continue;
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
            if (score > best) {
                best = score;
                entrance = i;
                out = Side.of(s);
                doorBlock = hung;
            }
        }
        if (entrance >= 0) for (int step = site.step[out.ordinal()], at = entrance + step; site.outerWall[at]; at += step) passage[at] = true;
    }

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

    /** True for the inside, and for outer wall the shell is known to have. */
    private boolean solid(int cell) { return site.inside[cell] || site.outerWall[cell] && !shape.implied(site.shapeIndex(cell)); }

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
        boolean right = dice.chance(.5f);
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

    /** True for an outer wall block that the way to the front door runs through. */
    boolean leadsOut(int cell) { return passage[cell]; }

    private HomePlan.Reason furnish() {
        int floors = shape.floors();
        // If the first few staircases leave rooms nobody can get into, look further before giving up.
        for (int round = 0; round < 2; round++) {
            Stairs[] places = floors == 1 ? new Stairs[]{Stairs.none(1, site.size)}
                    : Stairs.find(site, entrance, dice, round == 0 ? PLACES : PLACES * 3);
            if (places.length == 0) return HomePlan.Reason.NO_STAIRS;
            Furnisher[] done = divide(places, round);
            if (done == null) continue;
            int plane = shape.width * shape.depth;
            cells = new short[plane * layers[floors]];
            rooms = new byte[plane * floors];
            for (Furnisher furnisher : done) writeWalls(furnisher.layout, furnisher.stairs, furnisher.floor);
            writeStairs(done[0].stairs);
            for (Furnisher furnisher : done) furnisher.run();
            return HomePlan.Reason.NONE;
        }
        return HomePlan.Reason.NO_ROOMS;
    }

    /** Divides every floor and hangs the doors, or gives null if that cannot be done well enough. */
    private Furnisher[] divide(Stairs[] places, int round) {
        int floors = shape.floors();
        Layout[] best = new Layout[floors], trial = new Layout[floors];
        Stairs stairs = null;
        float most = -500;
        for (Stairs place : places) {
            float total = place.score;
            // Two floors are enough to judge a staircase by, unless that has failed once.
            for (int f = 0; f < (round == 0 ? Math.min(floors, 2) : floors); f++) {
                trial[f] = tryFloor(place, f, trial[f], floors == 1 ? FIRST_TRIES * 4 : FIRST_TRIES * (round * 2 + 1), 0, false, round > 0);
                total += trial[f].score;
                if (total < -500) break;
            }
            if (total <= most) continue;
            most = total;
            stairs = place;
            Layout[] swap = best;
            best = trial;
            trial = swap;
            // The second time round any staircase that works will do.
            if (round > 0) break;
        }
        if (stairs == null) return null;
        Furnisher[] done = new Furnisher[floors];
        boolean bath = false;
        for (int f = 0; f < floors; f++) {
            // The first floor up is where a bathroom goes. If it found no room there, a higher floor has to.
            best[f] = tryFloor(stairs, f, best[f], f < 2 ? MORE_TRIES : FIRST_TRIES + MORE_TRIES,
                    LAST_TRIES, f > 0 && !bath, round > 0);
            if (best[f].score < -500) return null;
            done[f] = new Furnisher(this, site, best[f], stairs, f, entrance, dice);
            if (!done[f].hangDoors()) return null;
            for (int r = 0; r < best[f].rooms; r++) bath |= best[f].type[r] == Room.BATHROOM || best[f].type[r] == Room.TOILET;
        }
        return done;
    }

    private final Layout[] spares = new Layout[MAX_FLOORS];

    /**
     * Keeps the better of what is there and some fresh tries, and goes on a while if the best is still flawed.
     * A layout that belongs to other stairs is not reused.
     */
    private Layout tryFloor(Stairs stairs, int floor, Layout have, int tries, int extra, boolean bath, boolean lastResort) {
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
        best.lastResort = lastResort;
        other.lastResort = lastResort;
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

    private void writeWalls(Layout layout, Stairs stairs, int floor) {
        int plane = shape.width * shape.depth, height = shape.floorHeight(floor);
        for (int i = 0; i < plane; i++) {
            if (shape.cell(i) != HomeShape.INSIDE) continue;
            int cell = (i / shape.width + 1) * site.stride + i % shape.width + 1;
            int room = layout.room[cell];
            if (room >= 0) rooms[floor * plane + i] = (byte) (layout.type[room].ordinal() + 1);
            boolean wall = room < 0 && (!site.inside[cell] || stairs.use[floor][cell] == Stairs.NONE);
            for (int h = 1; h < height; h++) put(floor, h, cell, wall && (h >= 3 || !layout.gap[cell]) ? HomeCell.WALL : HomeCell.AIR);
        }
    }

    private void writeStairs(Stairs stairs) {
        for (int f = 0; f < shape.floors() - 1; f++) {
            int height = shape.floorHeight(f), step = site.step[stairs.climb[f].ordinal()], first = stairs.first[f];
            for (int k = 1; k <= height; k++) {
                int at = first + step * (k - 1);
                for (int h = 1; h < k; h++) put(f, h, at, HomeCell.WALL);
                if (k < height) put(f, k, at, HomeCell.stair(stairs.climb[f]));
                put(f + 1, 0, at - step, HomeCell.OPENING);
            }
            put(f + 1, 0, first + step * (height - 1), HomeCell.stair(stairs.climb[f]));
        }
    }

    private void openPlan() {
        for (int f = 0; f < shape.floors(); f++) for (int i : site.blocks) {
            if (i == entrance) continue;
            int height = shape.floorHeight(f);
            if (height > 3) {
                if (site.x(i) % 7 == 3 && site.z(i) % 7 == 3) put(f, height - 1, i, HomeCell.light(Mount.CEILING, Side.NORTH));
            } else if ((site.x(i) + site.z(i)) % 7 == 3) for (int s = 0; s < 4; s++) {
                int wall = i + site.step[s];
                // With no front door to close it, the shell's entry stays open.
                if (doorBlock < 0 && f == 0 && site.outerWall[wall] && shape.entry(site.shapeIndex(wall))) continue;
                if (!site.outerWall[wall] || passage[wall] || (site.windows[wall] >> f & 1) != 0) continue;
                put(f, 2, i, HomeCell.light(Mount.WALL, Side.of(s).opposite()));
                break;
            }
        }
    }
}
