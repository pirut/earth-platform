package io.earthplatform.minecraft.cubic.earth.rooms;

/**
 * Plans the inside of detached and terraced homes. Pure and free of shared state: call it from any thread.
 *
 * <p>The front door comes first, then a few places for the stairs, then many ways to divide each floor. The
 * best scoring combination is given doors and furnished. A piece of furniture is only placed if every free
 * block of its room can still be walked to, so nothing is ever shut in.
 */
public final class HomePlanner {
    private static final int MAX_FLOORS = 8, MIN_HEIGHT = 3, MAX_HEIGHT = 8, MIN_AREA = 16, MAX_AREA = 900;
    private static final int MAX_PLANE = 1 << 18, MAX_BLOCKS = 1 << 20;
    private static final int PLACES = 3, FIRST_TRIES = 4, MORE_TRIES = 8;

    private final HomeShape shape;
    private final Site site;
    private final Dice dice;
    private final int[] layers;
    private final short[] cells;
    private final byte[] rooms;
    /** The free block inside the front door, or -1, and the side the door leads out to. */
    private int entrance = -1;
    private Side out;
    private int doorBlock = -1;

    private HomePlanner(HomeShape shape) {
        this.shape = shape;
        site = new Site(shape);
        dice = new Dice(shape.seed ^ 0x486f6d65506c616eL);
        layers = new int[shape.floors() + 1];
        for (int f = 0; f < shape.floors(); f++) layers[f + 1] = layers[f] + Math.clamp(shape.floorHeight(f), 0, 64);
        int plane = shape.width * shape.depth;
        cells = new short[plane * layers[shape.floors()]];
        rooms = new byte[plane * shape.floors()];
    }

    /**
     * Never throws and never returns null. A shape it cannot plan gives an open-plan result with the reason, and
     * one far too big for a home gives a plan with no floors at all.
     */
    public static HomePlan plan(HomeShape shape) {
        // Refuse a box no home could fill before making any arrays for it.
        long plane = (long) shape.width * shape.depth, height = 0;
        for (int f = 0; f < shape.floors(); f++) height += Math.clamp(shape.floorHeight(f), 1, 64);
        if (plane > MAX_PLANE || plane * height > MAX_BLOCKS)
            return new HomePlan(shape, new int[1], new short[0], new byte[0], HomePlan.Reason.TOO_LARGE);
        return new HomePlanner(shape).run();
    }

    private HomePlan run() {
        HomePlan.Reason reason = check();
        if (cells.length > 0 && site.area > 0) findEntrance();
        if (reason == HomePlan.Reason.NONE && entrance < 0) reason = HomePlan.Reason.NO_ENTRANCE;
        if (reason == HomePlan.Reason.NONE && !furnish()) reason = HomePlan.Reason.NO_STAIRS;
        if (reason != HomePlan.Reason.NONE && cells.length > 0) openPlan();
        if (doorBlock >= 0) hangFrontDoor();
        return new HomePlan(shape, layers, cells, rooms, reason);
    }

    private HomePlan.Reason check() {
        if (shape.use != HomeUse.DETACHED && shape.use != HomeUse.TERRACED) return HomePlan.Reason.NOT_A_HOME;
        if (shape.floors() < 1 || shape.floors() > MAX_FLOORS) return HomePlan.Reason.FLOORS;
        for (int f = 0; f < shape.floors(); f++)
            if (shape.floorHeight(f) < MIN_HEIGHT || shape.floorHeight(f) > MAX_HEIGHT) return HomePlan.Reason.FLOORS;
        if (site.area + site.scraps < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        // Slanted walls pinch off a block or two at the corners. More than that is two buildings.
        if (site.scraps * 12 > site.area) return HomePlan.Reason.BROKEN;
        if (site.area < MIN_AREA) return HomePlan.Reason.TOO_SMALL;
        if (site.area > MAX_AREA) return HomePlan.Reason.TOO_LARGE;
        return site.largestSquare(site.inside, new byte[site.size]) < 3 ? HomePlan.Reason.TOO_THIN : HomePlan.Reason.NONE;
    }

    /** Picks an outer wall block with the inside on one side and open air on the other, on the street if there is one. */
    private void findEntrance() {
        float best = Float.NEGATIVE_INFINITY;
        for (int i : site.blocks) {
            for (int s = 0; s < 4; s++) {
                int step = site.step[s], thick = 0, at = i + step;
                boolean street = false;
                while (thick < 3 && site.outerWall[at]) {
                    street |= shape.street(site.shapeIndex(at));
                    thick++;
                    at += step;
                }
                if (thick == 0 || site.outerWall[at] || site.onShape(at) && shape.cell(site.shapeIndex(at)) != HomeShape.OUTSIDE) continue;
                int across = site.step[s + 1 & 3], hung = -1, jambs = -1;
                for (int k = 1; k <= thick; k++) {
                    int wall = i + step * k, sides = (site.outerWall[wall + across] ? 1 : 0) + (site.outerWall[wall - across] ? 1 : 0);
                    if (sides > jambs) {
                        jambs = sides;
                        hung = wall;
                    }
                }
                float score = (street ? 100 : 0) + jambs * 9 - thick * 4 - (site.windows[hung] & 1) * 3 + dice.unit() * 8;
                for (int k = 1; k <= 3 && site.inside[i - step * k]; k++) score += 2;
                if (score > best) {
                    best = score;
                    entrance = i;
                    out = Side.of(s);
                    doorBlock = hung;
                }
            }
        }
    }

    private void hangFrontDoor() {
        if (layers[1] - layers[0] < 3) return;
        int step = site.step[out.ordinal()];
        boolean right = dice.chance(.5f);
        for (int at = entrance + step; site.onShape(at) && site.outerWall[at]; at += step) for (int h = 1; h <= 2; h++)
            put(0, h, at, at == doorBlock ? HomeCell.door(out.opposite(), h == 2, right, true) : HomeCell.PASSAGE);
    }

    void put(int floor, int height, int cell, short value) {
        cells[(layers[floor] + height) * shape.width * shape.depth + site.shapeIndex(cell)] = value;
    }

    /** True for the outer wall block just past the entrance, on the way out. */
    boolean leadsOut(int cell) { return cell == entrance + site.step[out.ordinal()]; }

    private boolean furnish() {
        int floors = shape.floors();
        Stairs[] places = floors == 1 ? new Stairs[]{Stairs.none(1, site.size)} : Stairs.find(site, entrance, dice, PLACES);
        Layout[] best = new Layout[floors], trial = new Layout[floors];
        Stairs stairs = null;
        float most = -500;
        for (Stairs place : places) {
            float total = place.score;
            // Two floors are enough to judge a staircase by.
            for (int f = 0; f < Math.min(floors, 2); f++) {
                trial[f] = tryFloor(place, f, trial[f], floors == 1 ? FIRST_TRIES * 4 : FIRST_TRIES);
                total += trial[f].score;
            }
            if (total <= most) continue;
            most = total;
            stairs = place;
            Layout[] swap = best;
            best = trial;
            trial = swap;
        }
        if (stairs == null) return false;
        for (int f = 0; f < floors; f++) {
            best[f] = tryFloor(stairs, f, best[f], f < 2 ? MORE_TRIES : FIRST_TRIES + MORE_TRIES);
            if (best[f].score < -500) return false;
        }
        for (int f = 0; f < floors; f++) new Furnisher(this, site, best[f], stairs, f, entrance, dice).run();
        for (int f = 0; f < floors; f++) writeWalls(best[f], stairs, f);
        writeStairs(stairs);
        return true;
    }

    private final Layout[] spares = new Layout[MAX_FLOORS];

    /** Keeps the better of what is there and some fresh tries. A layout that belongs to other stairs is not reused. */
    private Layout tryFloor(Stairs stairs, int floor, Layout have, int tries) {
        Layout best = have, other = spares[floor];
        if (best == null) best = new Layout(site, floor);
        if (other == null) other = new Layout(site, floor);
        if (best.owner != stairs) {
            best.owner = stairs;
            best.score = Float.NEGATIVE_INFINITY;
        }
        other.owner = stairs;
        // Small floors are quick to divide and hard to divide well.
        tries = tries * Math.clamp(100 / site.area, 1, 3);
        for (int k = 0; k < tries; k++) {
            other.divide(stairs, floor == 0 ? entrance : -1, dice);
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
            else if (!site.inside[cell] || stairs.use[floor][cell] == Stairs.NONE)
                for (int h = layout.gap[cell] ? 3 : 1; h < height; h++) put(floor, h, cell, HomeCell.WALL);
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
        for (int f = 0; f < shape.floors(); f++) {
            int height = layers[f + 1] - layers[f];
            if (height < 3) continue;
            for (int i = 0; i < site.size; i++) {
                if (!site.inside[i] || i == entrance) continue;
                if (height > 3) {
                    if (site.x(i) % 7 == 3 && site.z(i) % 7 == 3) put(f, height - 1, i, HomeCell.light(Mount.CEILING, Side.NORTH));
                } else if ((site.x(i) + site.z(i)) % 7 == 3) for (int s = 0; s < 4; s++) {
                    int wall = i + site.step[s];
                    if (!site.outerWall[wall] || wall == doorBlock || (site.windows[wall] >> f & 1) != 0) continue;
                    put(f, 2, i, HomeCell.light(Mount.WALL, Side.of(s).opposite()));
                    break;
                }
            }
        }
    }
}
