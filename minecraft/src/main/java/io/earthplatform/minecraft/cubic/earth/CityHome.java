package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlanner;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeShape;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeUse;
import io.earthplatform.minecraft.cubic.earth.rooms.Side;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** Which buildings of a streets-v4 world are homes, and what the home planner is told about one. */
final class CityHome {
    /** How far a street can be from the wall that faces it, front garden included. */
    static final int STREET = 40;
    private static final Direction[] COMPASS = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    /** The most columns of steps in front of a door. */
    private static final int MOST_STEPS = 4;
    /** How far outside its walls a home can place a block. */
    static final int REACH = MOST_STEPS + 1;
    /** What a step in a lane counts for beside steps elsewhere: any other way in is better. */
    private static final int IN_THE_LANE = 100;
    /** A yard of no more blocks than this, shut in all round, is no place for a front door. */
    private static final int YARD = 24;
    private static final Side[] SIDES = Side.values();

    private CityHome() {}

    /** Whether a front door is level with the ground outside, or has steps down from it, or a cut into higher ground and steps up. */
    enum Way { LEVEL, DOWN, UP }

    /**
     * What leads from the ground to a front door: the height of the highest block of each column, from the one just outside
     * the wall. A level door has a single one, which is left as it is and only kept clear.
     */
    record Porch(CityBuilding home, int startX, int startZ, Direction out, Way way, int[] tops) {
        static final Porch NONE = new Porch(null, 0, 0, Direction.NORTH, Way.LEVEL, new int[0]);
        int length() { return tops.length; }
        int x(int k) { return startX + out.getStepX() * k; }
        int z(int k) { return startZ + out.getStepZ() * k; }
        int y(int k) { return tops[k]; }
        boolean built() { return way != Way.LEVEL; }
        /** Whether the first step stands where cars drive, right in front of the door. */
        boolean inTheLane() { return built() && home.terrain().carriageway(startX, startZ); }
        BlockState block(int k) {
            // Right outside the door the ground stays flat: with a lintel over the door nobody can climb there.
            if (way == Way.UP && k == 0) return Blocks.STONE_BRICKS.defaultBlockState();
            return Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, way == Way.UP ? out : out.getOpposite());
        }
    }

    /** Whether something overhead leaves room to walk over a step, or over the ground at that height. The one rule for a way in, planned or built. */
    static boolean clear(int step, int overhead) { return overhead > step + 3; }

    /** The columns of a home and of a border round it. A home cannot change, so nor can they. */
    record Columns(int x0, int z0, int wide, CityBuilding.Slice[] slices) {
        @Nullable CityBuilding.Slice at(int x, int z) { return slices[(z - z0) * wide + x - x0]; }
    }

    /** The heights of the finished ground about a home, each looked up once. */
    static final class Footing {
        private final CityBuilding home;
        /** Held here for as long as the home is being planned, as the building itself has only a weak hold on them. */
        private Columns columns;
        private final int x0, z0, wide, deep;
        private final int[] known;
        /** Blocks with a slab on top, which count as high as the slab. */
        private final java.util.BitSet slabs = new java.util.BitSet();
        /** Blocks that can't be part of a way in: the home itself and its neighbours. */
        private final boolean[] shut;
        /** The lowest part of a building that hangs over a block, far up if there is none. */
        private final int[] over;
        /** Blocks known to lead on, so that this is looked into once and not for every wall block. */
        private final boolean[] open;

        Footing(CityBuilding home) {
            this.home = home;
            x0 = (int) Math.floor(home.minX) - REACH - 2;
            z0 = (int) Math.floor(home.minZ) - REACH - 2;
            wide = (int) Math.floor(home.maxX) + REACH + 3 - x0;
            deep = (int) Math.floor(home.maxZ) + REACH + 3 - z0;
            known = new int[wide * deep];
            shut = new boolean[known.length];
            open = new boolean[known.length];
            over = new int[known.length];
            java.util.Arrays.fill(over, Integer.MAX_VALUE);
            java.util.Arrays.fill(known, Integer.MAX_VALUE);
        }

        void shut(Lot other) { other.stand(x0, z0, wide, deep, shut); }
        boolean reached(Lot other) { return other.reaches(x0, z0, wide, deep); }
        void over(Lot other, int bottom) {
            boolean[] under = new boolean[over.length];
            other.stand(x0, z0, wide, deep, under);
            for (int i = 0; i < over.length; i++) if (under[i]) over[i] = Math.min(over[i], bottom);
        }
        private boolean clear(int x, int z, int step) { return CityHome.clear(home.bottom() + step, over[(z - z0) * wide + x - x0]); }
        void shut(int x, int z) { shut[(z - z0) * wide + x - x0] = true; }

        /** Counted from the home's floor block, or {@link CityPlan#NO_FOOTING}. */
        private int at(int x, int z) {
            int i = (z - z0) * wide + x - x0;
            if (x < x0 || z < z0 || x - x0 >= wide || z - z0 >= deep || shut[i]) return CityPlan.NO_FOOTING;
            if (known[i] != Integer.MAX_VALUE) return known[i];
            int y = home.terrain().footing(x, z);
            if (y == CityPlan.NO_FOOTING) return known[i] = y;
            if ((y & 1) != 0) slabs.set(i);
            return known[i] = (y + 1 >> 1) - home.bottom();
        }

        /** Whether people can walk on from a block, and are not in a yard with walls or drops all round. */
        private boolean leadsOn(int x, int z) {
            int start = (z - z0) * wide + x - x0;
            if (open[start]) return true;
            int[] reached = new int[YARD + 4];
            int count = 0;
            reached[count++] = start;
            for (int k = 0; k < count; k++) {
                int at = reached[k], ax = x0 + at % wide, az = z0 + at / wide, height = at(ax, az);
                // Past the edge of what is known here there is more ground.
                boolean on = count > YARD || ax == x0 || az == z0 || ax == x0 + wide - 1 || az == z0 + deep - 1;
                for (int s = 0; s < 4 && !on; s++) {
                    int next = at + SIDES[s].dx + SIDES[s].dz * wide, there = at(ax + SIDES[s].dx, az + SIDES[s].dz);
                    if (there == CityPlan.NO_FOOTING || there > height + 1 || there < height - 1
                            || !clear(ax + SIDES[s].dx, az + SIDES[s].dz, there)) continue;
                    if (open[next]) on = true;
                    boolean known = false;
                    for (int i = 0; i < count && !known; i++) known = reached[i] == next;
                    if (!known) reached[count++] = next;
                }
                if (!on) continue;
                for (int i = 0; i < count; i++) open[reached[i]] = true;
                return true;
            }
            return false;
        }

        /** The same as a number for the planner, see {@link HomeShape.Ways}. */
        int steps(int x, int z, Side out) {
            Porch porch = porch(x, z, out);
            return porch == null ? HomeShape.Ways.NONE : porch.built() ? porch.length() + (porch.inTheLane() ? IN_THE_LANE : 0) : 0;
        }

        /**
         * The way in from the first block outside a wall, or null if there is none. A door may be level with the ground or
         * one block over it. Otherwise steps go down to it, or up out of a cut. Past them people need a second block to stand on.
         */
        @Nullable Porch porch(int x, int z, Side side) {
            Direction out = COMPASS[side.ordinal()];
            int[] tops = new int[MOST_STEPS];
            Way way = Way.LEVEL;
            int level = 0;
            for (int k = 0; k <= MOST_STEPS; k++) {
                int cx = x + side.dx * k, cz = z + side.dz * k, here = at(cx, cz);
                if (here == CityPlan.NO_FOOTING) return null;
                // A slab over the height of the floor is left out right outside the door.
                if (k == 0 && here == 1 && slabs.get((cz - z0) * wide + cx - x0)) here = 0;
                boolean joins = switch (way) {
                    case LEVEL -> here == 0 || here == -1;
                    // A step's low edge is half a block up.
                    case DOWN -> here == level || here == level + 1;
                    case UP -> here >= level - 1 && here <= level + 1;
                };
                int next = at(cx + side.dx, cz + side.dz);
                if (joins && clear(cx, cz, here) && next != CityPlan.NO_FOOTING && next <= here + 1 && next >= here - 1
                        && clear(cx + side.dx, cz + side.dz, next) && leadsOn(cx, cz))
                    return new Porch(home, x, z, out, way, k == 0 ? new int[]{home.bottom() + here} : java.util.Arrays.copyOf(tops, k));
                // No steps far out on a street that cars use.
                boolean lane = home.terrain().carriageway(cx, cz);
                if (k == MOST_STEPS || k > 0 && lane) return null;
                if (way == Way.LEVEL) {
                    way = here > 0 || next > here + 1 ? Way.UP : Way.DOWN;
                    tops[0] = home.bottom();
                    // Nor a hole in it, even right outside the door.
                    if (way == Way.UP && lane) return null;
                    if (way == Way.DOWN) level = -1;
                } else if (way == Way.DOWN) {
                    if (here > level) return null;
                    tops[k] = home.bottom() + level--;
                } else {
                    if (here < level) return null;
                    tops[k] = home.bottom() + ++level;
                }
                if (!clear(cx, cz, tops[k] - home.bottom())) return null;
                // Digging must not let water in from the side.
                if (here > tops[k] - home.bottom()) for (int turn = -1; turn <= 1; turn += 2)
                    if (home.terrain().standingWater(cx + side.dz * turn, cz + side.dx * turn) > tops[k]) return null;
            }
            return null;
        }
    }

    /** The front door with what goes with it, on the ground floor of the plan, and what leads to it; both empty if there is no place for a door. */
    record Front(HomePlan door, Porch porch, boolean inner) {
        Front(HomePlan door, Porch porch) { this(door, porch, false); }

        static final Front NONE = new Front(HomePlan.NOTHING, Porch.NONE);
    }

    /** A home on its way from the map to a plan: where its front door goes is settled, the rooms are not. For one thread at a time. */
    static final class Start {
        private final CityBuilding home;
        private final HomePlanner planner;
        private final Footing ground;

        Start(CityBuilding home) {
            this.home = home;
            ground = new Footing(home);
            planner = new HomePlanner(shape(home, ground, true));
        }

        Front front() {
            HomePlan door = planner.door();
            Porch porch = door.out() == null ? null : ground.porch(door.outX(), door.outZ(), door.out());
            return new Front(door, porch == null ? Porch.NONE : porch);
        }

        /** The whole inside, once. Its front door is the one {@link #front} gives. */
        HomePlan plan() {
            HomePlan plan = planner.plan();
            if (plan.sleeps() || !home.sloped()) return plan;
            // Where no stairs lead up under the roof, or nobody could live there, the rooms end at the eaves. The ground floor and its door are the same.
            HomePlan lower = new HomePlanner(shape(home, ground, false)).plan();
            return lower.sleeps() || !plan.furnished() ? lower : plan;
        }
    }

    static HomeShape shape(CityBuilding home) { return shape(home, new Footing(home), true); }

    /**
     * Whether a building is a detached or terraced home, by its size in square metres and storeys and what the map says of it.
     * A shed of under 30 square metres is not. Up to 420 is a house if it is low; higher ones, up to six storeys, are town
     * houses if they stand on no more than 240. The map has to call it a home, or say nothing. One shop, bar or office counts
     * for the whole of a low building, but in one of three storeys or more it is only the tenant downstairs.
     */
    static boolean is(CityUse use, double squareMetres, int storeys, boolean house) {
        if (squareMetres < 30 || squareMetres > (house ? 420 : 240) || storeys > 6) return false;
        return switch (use) {
            case HOME, UNKNOWN -> true;
            case RETAIL, FOOD, OFFICE -> storeys >= 3;
            default -> false;
        };
    }

    /** The storeys of a real building from its height in metres. Where people mapped storeys, the map gives 3.66 m for each. */
    static int storeys(int height) { return (int) Math.round(height / 3.66); }

    /** Blocks from one floor of a home to the next: the floor, and three clear ones to stand up and look round in. */
    static final int STOREY = 4;

    /**
     * Blocks from one floor to the next in a home with so many between its lowest floor and its roof. Only six hold two low storeys
     * and no better two: a single one would leave a house of two storeys without its stairs.
     */
    static int storey(int room) { return squeezed(room) ? 3 : STOREY; }

    /** Whether the storeys in so many blocks are lower than in one block more. */
    static boolean squeezed(int room) { return room == 6; }

    /** How many storeys fit between the lowest floor and the roof, see {@link #heights}. */
    static int fit(int room, int storey) { return Math.max(0, storey == STOREY ? (room + 1) / storey : room / storey); }

    /**
     * The storeys that fit between the lowest floor of a home and its roof, each with its floor. All are {@link #STOREY} blocks high
     * but the highest one, which has what the others leave: a block less and still two clear ones, or a block more.
     */
    static int[] heights(int room, int storey) {
        int count = fit(room, storey);
        int[] heights = new int[count];
        java.util.Arrays.fill(heights, storey);
        if (count > 0) heights[count - 1] = Math.min(room - (count - 1) * storey, STOREY + 1);
        return heights;
    }

    /** The highest roof that leaves a house as many storeys as its mapped height can hold. It is two blocks high or more if there is room for that. */
    static int roof(int height) {
        for (int room = height - 2; room >= STOREY; room--) if (room % STOREY == 0 || room % STOREY == 3) return height - room;
        return 1;
    }

    /** The rise of a roof whose slopes the highest storey reaches up into: between them it still has three clear blocks. */
    static final int LOFT = 2;

    /**
     * Whether the highest storey of a house under a pitched roof lies half in it, because the map means a storey more than fits under the
     * eaves. So in one of 8, 11 or 12 metres. At 11 metres the storey in the middle is a block lower than the others.
     */
    static boolean loft(int height) { return height == 2 * STOREY || height == 3 * STOREY || height == 3 * STOREY - 1; }

    static double area(double[] ring) {
        double twice = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) twice += ring[j] * ring[i + 1] - ring[i] * ring[j + 1];
        return Math.abs(twice) / 2;
    }

    static Direction compass(int cell) { return COMPASS[HomeCell.facing(cell).ordinal()]; }

    static BlockState doorState(Block door, int cell) {
        return door.defaultBlockState().setValue(DoorBlock.FACING, compass(cell))
                .setValue(DoorBlock.HALF, HomeCell.upperHalf(cell) ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER)
                .setValue(DoorBlock.HINGE, HomeCell.hingeRight(cell) ? DoorHingeSide.RIGHT : DoorHingeSide.LEFT);
    }

    /** An empty shape for a home that has to stay as it is. */
    private static HomeShape plain() { return new HomeShape.Builder(0, 0, 0, 0).build(); }

    /** @param roofed whether the highest storey may reach up into the roof */
    private static HomeShape shape(CityBuilding home, Footing ground, boolean roofed) {
        int x0 = (int) Math.floor(home.minX) - 2, z0 = (int) Math.floor(home.minZ) - 2;
        int wide = (int) Math.floor(home.maxX) + 3 - x0, deep = (int) Math.floor(home.maxZ) + 3 - z0;
        // A sliver of a plot can be far longer than any home, and everything below is as large as its box.
        if (HomePlanner.tooLong(wide, deep)) return plain();
        var shape = new HomeShape.Builder(x0, z0, wide, deep).seed(CityBuilding.mix(home.id ^ home.seed ^ 0x526f6f6d73L));
        CitySource.Features around = home.nearby(STREET);
        List<Lot> lots = new ArrayList<>(around.buildings().size());
        for (CitySource.Building other : around.buildings()) lots.add(new Lot(other));
        boolean[] taken = new boolean[wide * deep], over = new boolean[taken.length];
        boolean terraced = false;
        for (Lot other : lots) {
            if (other.building.base() < 3) terraced |= other.stand(x0, z0, wide, deep, taken);
            else {
                if (!ground.reached(other)) continue;
                // A part that starts higher up wins the blocks it covers, and would cut beds and doors in two.
                int bottom = other.bottom(home.terrain());
                // Below the head of a door it can close a gap beside one, but no door can lead out under it.
                if (bottom <= home.top) other.stand(x0, z0, wide, deep, bottom > home.bottom() + 2 ? over : taken);
                // Lower steps can lead under what a level way in can't.
                ground.over(other, bottom);
                continue;
            }
            ground.shut(other);
        }
        int street = street(home.rings.getFirst(), around, lots).wall();
        CityBuilding.Slice[] columns = new CityBuilding.Slice[wide * deep];
        // The lowest block over the rooms that has to stay: a roof, or the filled space under it.
        int lid = home.top;
        for (int z = 1; z < deep - 1; z++) for (int x = 1; x < wide - 1; x++) {
            int i = z * wide + x;
            CityBuilding.Slice column = columns[i] = home.column(x0 + x + .5, z0 + z + .5, 1);
            if (column == null) continue;
            // Open water right through a home leaves a hole with no wall round it.
            if (home.terrain().cleared(x0 + x, z0 + z, column.roof())) return plain();
            // Where two footprints overlap the other building may win the block, and high ground can bury a whole column. Nothing is planned there.
            taken[i] |= over[i] || column.roof() < home.terrain().land(x0 + x, z0 + z);
            if (!taken[i]) lid = Math.min(lid, Math.min(column.roof(), column.eave()));
        }
        ground.columns = new Columns(x0, z0, wide, columns);
        home.keep(ground.columns);
        for (int i = 0; i < columns.length; i++) if (columns[i] != null) ground.shut(x0 + i % wide, z0 + i / wide);
        int[] heights = home.levels(lid - home.bottom(), roofed);
        int floors = heights.length, levels[] = new int[floors];
        for (int f = 1; f < floors; f++) levels[f] = levels[f - 1] + heights[f - 1];
        for (int i = 0; i < columns.length; i++) {
            int x = x0 + i % wide, z = z0 + i / wide;
            CityBuilding.Slice s = columns[i];
            if (s != null && !taken[i]) for (int f = 0; f < floors; f++) {
                // What is over a floor here: the slope, or a chimney that goes down through it.
                int slope = (s.chimney() ? s.eave() : s.roof()) - home.bottom() - levels[f];
                if (slope < heights[f]) shape.lower(x, f, z, heights[f] - Math.max(1, slope));
            }
            if (taken[i]) shape.taken(x, z);
            else if (s != null && (!s.edge() || enclosed(columns, taken, i, wide))) shape.inside(x, z);
            else if (s != null) {
                shape.outerWall(x, z);
                if (s.face() == street && !s.corner()) shape.street(x, z);
                for (int f = 0; f < floors; f++) for (int h = 1; h < heights[f]; h++)
                    if (s.shell(home.bottom() + levels[f] + h).is(home.glazing())) {
                        shape.window(x, f, z);
                        if (h == 1) shape.pane(x, f, z);
                    }
                for (int f = hidden(home, lots, columns, i, x0, z0, wide, levels, heights) - 1; f >= 0; f--) shape.lined(x, f, z);
            }
        }
        return shape.floors(heights).ways(ground::steps).use(terraced ? HomeUse.TERRACED : HomeUse.DETACHED).build();
    }

    /**
     * Whether a wall block has nothing but the home itself round it. Slanted walls are two blocks thick in places, which would leave a
     * narrow terraced house no room; the inner block becomes room, and the outside looks the same.
     */
    private static boolean enclosed(CityBuilding.Slice[] columns, boolean[] taken, int i, int wide) {
        for (int step : new int[]{-wide, -1, 1, wide}) if (columns[i + step] == null || taken[i + step]) return false;
        return true;
    }

    /** Up to which floor a wall block has the home itself or a home next door on every side, so that nobody outside sees it. */
    private static int hidden(CityBuilding home, List<Lot> lots, CityBuilding.Slice[] columns, int i, int x0, int z0, int wide, int[] levels, int[] heights) {
        int floors = heights.length;
        for (int step : new int[]{-wide, -1, 1, wide}) {
            int n = i + step;
            if (columns[n] != null) continue;
            double x = x0 + n % wide + .5, z = z0 + n / wide + .5;
            int up = 0;
            for (Lot other : lots) {
                if (x < other.west || x > other.east || z < other.north || z > other.south || other.building.base() != 0 || other.building.height() >= CityMassing.MIN_HEIGHT) continue;
                CityBuilding next = home.terrain().building(other.building, home.seed);
                CityBuilding.Slice wall = next.home && next.bottom() <= home.bottom() + 1 ? next.column(x, z, 1) : null;
                if (wall == null) continue;
                while (up < floors && home.bottom() + levels[up] + heights[up] <= wall.roof() + 1) up++;
            }
            floors = Math.min(floors, up);
            if (floors <= 0) return 0;
        }
        return floors;
    }

    /** A building nearby and its bounds, which rule most questions out at once. */
    static final class Lot {
        final CitySource.Building building;
        final double west, east, north, south;

        Lot(CitySource.Building building) {
            this.building = building;
            double[] outline = building.rings().getFirst();
            double w = Double.MAX_VALUE, e = -w, n = w, s = -w;
            for (int i = 0; i < outline.length; i += 2) {
                w = Math.min(w, outline[i]); e = Math.max(e, outline[i]);
                n = Math.min(n, outline[i + 1]); s = Math.max(s, outline[i + 1]);
            }
            west = w; east = e; north = n; south = s;
        }

        /** The lowest block of a part that starts higher up, see {@link CityHome#clear}. */
        int bottom(CityPlan.Terrain terrain) {
            int x = (int) Math.floor((west + east) / 2), z = (int) Math.floor((north + south) / 2);
            return Math.max(terrain.land(x, z), terrain.water(x, z)) + building.base();
        }

        boolean reaches(int x0, int z0, int wide, int deep) { return west < x0 + wide && east > x0 && north < z0 + deep && south > z0; }

        /** Marks the blocks of a box the building stands on; true if it has any. */
        boolean stand(int x0, int z0, int wide, int deep, boolean[] taken) {
            boolean any = false;
            int from = Math.max(0, (int) Math.floor(west) - x0), to = Math.min(wide - 1, (int) Math.floor(east) - x0);
            if (from > to) return false;
            boolean[] flip = new boolean[to - from + 2];
            for (int z = Math.max(0, (int) Math.floor(north) - z0); z < deep && z0 + z <= south; z++) {
                Arrays.fill(flip, false);
                // The same as stands for each block, but row by row, as large buildings have many blocks and many walls.
                double at = z0 + z + .5;
                for (double[] r : building.rings()) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) {
                    if (r[j + 1] > at == r[i + 1] > at) continue;
                    double cross = r[j] + (at - r[j + 1]) * (r[i] - r[j]) / (r[i + 1] - r[j + 1]);
                    int first = Math.clamp((int) Math.floor(cross - x0) - 1, from, to + 1);
                    while (first <= to && x0 + first + .5 < cross) first++;
                    // Everything west of the crossing.
                    flip[first - from] ^= true;
                }
                boolean in = false;
                for (int x = to; x >= from; x--) if (in ^= flip[x - from + 1]) any = taken[z * wide + x] = true;
            }
            return any;
        }
    }

    private static boolean stands(CitySource.Building b, double x, double z) {
        boolean in = false;
        for (double[] r : b.rings()) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[j + 1] > z != r[i + 1] > z && x < r[j] + (z - r[j + 1]) * (r[i] - r[j]) / (r[i + 1] - r[j + 1])) in = !in;
        return in;
    }

    /** The outline point that ends the wall a front door belongs in, with the street it looks at, if any, and how far that is from its middle. */
    record Facing(int wall, @Nullable CitySource.Road road, double away) {}

    /**
     * The wall a front door belongs in: the one that looks straight out at the closest street,
     * with no building in between. With no street about it is the longest wall that is clear of the neighbours; -1 if none is.
     */
    static Facing street(double[] r, CitySource.Features around, List<Lot> lots) {
        boolean clockwise = CityBuilding.clockwise(r);
        Facing best = new Facing(-1, null, 0);
        double least = Double.MAX_VALUE;
        for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) {
            double dx = r[i] - r[j], dz = r[i + 1] - r[j + 1], length = Math.hypot(dx, dz);
            if (length < 2) continue;
            double nx = (clockwise ? dz : -dz) / length, nz = (clockwise ? -dx : dx) / length;
            double mx = (r[i] + r[j]) / 2, mz = (r[i + 1] + r[j + 1]) / 2;
            if (built(lots, mx + nx * 1.5, mz + nz * 1.5)) continue;
            double cost = 1000 - length, reach = 0;
            CitySource.Road faced = null;
            for (CitySource.Road road : around.roads()) {
                if (road.bridge() || road.layer() != 0 || road.kind().equals("motorway") || road.kind().equals("trunk")) continue;
                double rx = road.endX() - road.x(), rz = road.endZ() - road.z(), square = rx * rx + rz * rz;
                double t = square == 0 ? 0 : Math.clamp(((mx - road.x()) * rx + (mz - road.z()) * rz) / square, 0, 1);
                double wx = road.x() + t * rx - mx, wz = road.z() + t * rz - mz, far = Math.hypot(wx, wz);
                if (far > STREET || far == 0) continue;
                double ahead = (wx * nx + wz * nz) / far;
                if (ahead < .5) continue;
                double away = far * (2 - ahead) + Math.max(0, 6 - length) * 2 + (street(road.kind()) ? 0 : 15);
                if (away >= cost || away >= least) continue;
                boolean seen = true;
                for (double d = 1.5; d < far && seen; d += 2) seen = !built(lots, mx + wx * d / far, mz + wz * d / far);
                if (!seen) continue;
                cost = away;
                faced = road;
                reach = far;
            }
            if (cost < least) {
                least = cost;
                best = new Facing(i, faced, reach);
            }
        }
        return best;
    }

    static boolean built(List<Lot> lots, double x, double z) {
        for (Lot b : lots) if (x >= b.west && x <= b.east && z >= b.north && z <= b.south && b.building.base() < 3 && stands(b.building, x, z)) return true;
        return false;
    }

    /** The lowest part of a building that hangs over a place, far up if there is none. */
    static int over(List<Lot> lots, CityPlan.Terrain terrain, double x, double z) {
        int over = Integer.MAX_VALUE;
        for (Lot b : lots) if (b.building.base() >= 3 && x >= b.west && x <= b.east && z >= b.north && z <= b.south && stands(b.building, x, z)) over = Math.min(over, b.bottom(terrain));
        return over;
    }

    /** Whether houses stand along it, unlike a drive, an alley or a path. */
    static boolean street(String kind) {
        return switch (kind) {
            case "primary", "secondary", "tertiary", "minor", "residential", "living_street", "unclassified", "pedestrian" -> true;
            default -> false;
        };
    }
}
