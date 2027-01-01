package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Mount;
import io.earthplatform.minecraft.cubic.earth.rooms.Room;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The rooms inside one building of a streets-v4 world. <b>Interiors plug in here.</b> Homes, as {@link CityHome} picks them,
 * get the rooms and furniture of the home planner; every other building keeps its bare shell.
 *
 * <p>{@link CityBuilding#rooms()} makes one the first time a near cube asks, and {@link RoomPlans} keeps it for the next, so
 * plan the whole building in the constructor and keep {@link #state} to a lookup. Zoomed and far views never get
 * here. Several workers can ask at once: a plan must not change after construction, and may depend only on the
 * building and its mapped surroundings, never on which cube asked first.
 *
 * <p>The constructor always runs on a worker, once however many ask, with no lock held, so it may wait for the map. If it
 * throws {@link io.earthplatform.geography.MissingTerrainException} nothing is kept and a later request runs it again.
 * The server thread never waits for it: while there is no plan, it has a worker make one and its own cube fails with
 * that exception, to be tried again like any cube whose map is missing.
 *
 * <p>For planning, {@link CityBuilding} gives its use, id, seed, outline, axes, storey height and walls.
 * {@link CityBuilding#sample} with a voxel of 1 gives any column of it, from which {@link CityBuilding.Slice#shell} reads
 * the blocks that stand there without rooms. {@link CityBuilding#whole} is the building a tower part belongs to, and
 * {@link CityBuilding#nearby} has the neighbours and streets. Asking a slice for its near state while planning would wait
 * for these same rooms and never end.
 *
 * <p>Keep a plan compact, and count it in {@link #bytes}: {@link RoomPlans} drops the oldest past its limit, and they are planned
 * again when needed. On real streets a furnished home takes 3 to 5 KB, and a tall Manhattan town house 18 KB.
 */
class CityRooms {
    final CityBuilding building;
    /** Null for a building left as it is. */
    @Nullable final HomePlan plan;
    private final CityDecor decor;
    private final Block steps;
    /** For {@link RoomPlans}, which guards it. */
    boolean kept;

    CityRooms(CityBuilding building) { this(building, building.home ? building.takeStart().plan() : null); }

    CityRooms(CityBuilding building, @Nullable HomePlan plan) {
        this.building = building;
        // With no place for a front door nothing is changed: lights behind walls would help nobody.
        this.plan = plan != null && plan.any() && (plan.furnished() || building.door().any()) ? plan : null;
        long look = CityBuilding.mix(building.id ^ building.seed ^ 0x486f6d65L);
        decor = this.plan == null ? null : CityDecor.of(building.region, building.area() * this.plan.floors(), look);
        Block floor = building.floor();
        steps = floor == POLISHED_ANDESITE ? POLISHED_ANDESITE_STAIRS : floor == SMOOTH_STONE ? STONE_BRICK_STAIRS
                : floor == BIRCH_PLANKS ? BIRCH_STAIRS : floor == SPRUCE_PLANKS ? SPRUCE_STAIRS : floor == DARK_OAK_PLANKS ? DARK_OAK_STAIRS : OAK_STAIRS;
    }

    /** About how much heap this holds. */
    int bytes() { return 96 + (plan == null ? 0 : plan.bytes()); }

    /**
     * The block at a height of one of the building's columns, facing included.
     *
     * @param s  the column, for its exact block, the way to the nearest outside wall (or courtyard) and the distance to it.
     *           {@link CityBuilding.Slice#shell} is what the building has there without rooms: walls, windows, slabs, or air to
     *           furnish. Working that out costs more than looking up a room, so ask for it only where it is needed
     * @return the block to place; the shell's own leaves it alone
     */
    BlockState state(CityBuilding.Slice s, int y) {
        int above = y - building.bottom();
        // The highest storey can reach up into the roof, which stays as it is.
        if (plan == null || above < 0 || y >= s.roof() || s.chimney() && y >= s.eave()) return s.shell(y);
        int floor = plan.floorAt(above), height = above - plan.level(floor);
        boolean shellWall = s.inset() < 1.05;
        // The outer wall has the front door already, for every view. Where nothing is planned, as another building's footprint
        // overlaps, and in what is left between the top ceiling and the roof, no dark space stays behind for monsters.
        if (floor >= plan.floors() || !plan.inside(s.x(), s.z())) {
            // Nobody outside can see the wall between two homes.
            if (shellWall && s.door() == 0 && HomeCell.element(plan.at(s.x(), floor, height, s.z())) == Element.WALL) return decor.wall().defaultBlockState();
            BlockState shell = s.shell(y);
            return !shellWall && above > 0 && shell.isAir() ? decor.wall().defaultBlockState() : shell;
        }
        int cell = plan.at(s.x(), floor, height, s.z());
        return switch (HomeCell.element(cell)) {
            // The floor, and the free space of an open-plan home, whatever the shell has there: the inner half of a thick wall,
            // a column in the middle, or a slab under the roof at head height.
            case EMPTY -> height > 0 && plan.furnished() ? over(s, y) : (height == 0 ? tiled(s, floor) ? decor.tile() : building.floor() : AIR).defaultBlockState();
            case AIR, OPENING, PASSAGE -> AIR.defaultBlockState();
            case WALL -> decor.wall().defaultBlockState();
            case GLASS -> building.pane(height).defaultBlockState();
            case DOOR -> CityHome.doorState(decor.wood().door(), cell);
            case STAIR -> facing(steps, CityHome.compass(cell));
            case LIGHT -> HomeCell.mount(cell) == Mount.WALL ? facing(WALL_TORCH, CityHome.compass(cell))
                    : LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, HomeCell.mount(cell) == Mount.CEILING);
            case FURNITURE -> furniture(cell);
        };
    }

    /** What fills the space a furnished home leaves between its rooms and the slope, where a lower roof beside it would leave a hole or the shell has a window. */
    private BlockState over(CityBuilding.Slice s, int y) {
        BlockState shell = s.shell(y);
        return shell.isAir() || shell.is(building.glazing()) ? decor.wall().defaultBlockState() : shell;
    }

    /** Kitchens and baths have tiles, but not upstairs, where they would show in the ceiling below. */
    private boolean tiled(CityBuilding.Slice s, int floor) {
        Room room = floor == 0 ? plan.room(s.x(), 0, s.z()) : null;
        return room == Room.KITCHEN || room == Room.BATHROOM || room == Room.TOILET;
    }

    private static BlockState facing(Block block, Direction way) { return block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, way); }

    private BlockState furniture(int cell) {
        Direction out = CityHome.compass(cell), back = out.getOpposite();
        CityDecor.Wood wood = decor.wood();
        int part = HomeCell.part(cell);
        return switch (HomeCell.furniture(cell)) {
            case BED -> facing(decor.bed(), back).setValue(BedBlock.PART, part == 0 ? BedPart.HEAD : BedPart.FOOT);
            case NIGHTSTAND -> worktop(wood.stairs(), back);
            case WARDROBE -> part % 3 == 1 ? closet(wood, out, part > 2, false) : wood.planks().defaultBlockState();
            case WIDE_WARDROBE -> part % 4 == 1 || part % 4 == 2 ? closet(wood, out, part > 3, part % 4 == 1) : wood.planks().defaultBlockState();
            case BOOKSHELF, WALL_SHELF -> BOOKSHELF.defaultBlockState();
            // Steps upside down: a flat top over a hollow front, so they look like furniture and not like crates.
            case DRESSER -> worktop(wood.stairs(), back);
            case CABINET -> part == 0 ? worktop(wood.stairs(), back) : BOOKSHELF.defaultBlockState();
            case CUPBOARD -> worktop(wood.stairs(), back);
            case HOOD -> worktop(decor.hood(), back);
            case COUNTER -> worktop(decor.counter(), back);
            // The two halves of a table stand on one leg in the middle, those of a desk on one at each end.
            case TABLE -> worktop(wood.stairs(), part == 0 ? out : back);
            case DESK -> worktop(wood.stairs(), part == 0 ? out.getCounterClockWise() : out.getClockWise());
            case SMALL_TABLE, BIG_TABLE -> wood.slab().defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            case COFFEE_TABLE -> wood.slab().defaultBlockState();
            case CHAIR -> facing(wood.stairs(), back);
            case SOFA, WIDE_SOFA, ARMCHAIR -> facing(decor.seat(), back);
            case SINK, BASIN, BATH -> WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 3);
            case TAP -> facing(TRIPWIRE_HOOK, out);
            case STOVE -> facing(SMOKER, out);
            case FRIDGE -> decor.modern() ? WHITE_CONCRETE.defaultBlockState() : part == 0 ? worktop(wood.stairs(), back) : BOOKSHELF.defaultBlockState();
            case TOILET -> facing(QUARTZ_STAIRS, back);
            case FLOOR_LAMP -> part == 0 ? wood.fence().defaultBlockState() : decor.lamp().defaultBlockState();
            case FIREPLACE -> hearth(part, back);
            case PLANT -> decor.plant().defaultBlockState();
            case VASE -> decor.flowers().defaultBlockState();
            case BIG_PLANT -> part == 0 ? decor.tub().defaultBlockState() : decor.bush().defaultBlockState().setValue(BlockStateProperties.PERSISTENT, true);
            case CURTAIN -> facing(decor.curtain(), out).setValue(BlockStateProperties.OPEN, true);
            case PICTURE -> facing(decor.picture(), out);
            case RUG, BIG_RUG -> decor.rug().defaultBlockState();
            case LARGE_RUG -> (part % 4 == 0 || part % 4 == 3 ? decor.border() : decor.rug()).defaultBlockState();
            // Joined on both sides, as people fit through between two loose posts.
            case RAILING -> {
                boolean across = out.getAxis() == Direction.Axis.Z;
                yield wood.fence().defaultBlockState().setValue(BlockStateProperties.EAST, across).setValue(BlockStateProperties.WEST, across)
                        .setValue(BlockStateProperties.NORTH, !across).setValue(BlockStateProperties.SOUTH, !across);
            }
        };
    }

    private static BlockState worktop(Block stairs, Direction high) { return facing(stairs, high).setValue(BlockStateProperties.HALF, Half.TOP); }

    /** Half of a shut door of a wardrobe, in its front. */
    private static BlockState closet(CityDecor.Wood wood, Direction out, boolean upper, boolean first) {
        return facing(wood.door(), out.getOpposite()).setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, upper ? DoubleBlockHalf.UPPER : DoubleBlockHalf.LOWER)
                .setValue(BlockStateProperties.DOOR_HINGE, first ? DoorHingeSide.RIGHT : DoorHingeSide.LEFT);
    }

    /** A chimney breast with a fire in it, or where nobody has one a sideboard with a lamp between plants. */
    private BlockState hearth(int part, Direction back) {
        if (decor.hearth() != null) return (part == 1 ? LANTERN : decor.hearth()).defaultBlockState();
        return part < 3 ? worktop(decor.wood().stairs(), back) : part == 4 ? decor.lamp().defaultBlockState() : part < 6 ? decor.plant().defaultBlockState() : AIR.defaultBlockState();
    }

    /**
     * The data of a block entity {@link #state} placed, such as a sign's text, with its {@code id}; the caller fills in
     * the position. Null, or data for another kind of block, gives the block an empty one of its own kind, which is
     * all that beds, chests and banners need to be drawn.
     */
    @Nullable CompoundTag blockEntity(int x, int y, int z, BlockState placed) { return null; }
}
