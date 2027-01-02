package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.Furniture;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Mount;
import io.earthplatform.minecraft.cubic.earth.rooms.Premises;
import io.earthplatform.minecraft.cubic.earth.rooms.Room;
import io.earthplatform.minecraft.cubic.earth.rooms.Storeys;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.block.state.properties.StairsShape;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The rooms inside one building of a streets-v4 world. <b>Interiors plug in here.</b> Homes, as {@link CityHome} picks them,
 * get the rooms and furniture of the home planner. Flats, offices, shops and the like get the {@link Storeys} that {@link CityIndoors} finds room for,
 * and places of worship one high {@link CityShrine}.
 *
 * <p>{@link CityBuilding#rooms()} makes one the first time a near cube asks, and {@link RoomPlans} keeps it for the next, so
 * plan the whole building in the constructor and keep {@link #state} to a lookup. Only the storeys of a building that is no home are planned when
 * {@link #prepare a cube} first needs them, as a tower has fifty and few people see them all. That too is done by a worker before the cube is
 * filled. Zoomed and far views never get here. Several workers can ask at once: a plan must not change after construction, and may depend only on the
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
    /** The storeys of a building that is no home, or null if it has none that people can get to. */
    @Nullable final Storeys storeys;
    /** The looks its flats take turns with. */
    private final CityDecor[] flats;
    private final CityDecor decor;
    /** The one high room of a place of worship, which is no storey, or null. */
    @Nullable final CityShrine shrine;
    /** Fewer houses than this within sight of a home, and it is a farm. */
    private static final int NEIGHBOURS = 3;
    /** The way tubes of light run on a ceiling: along the building. */
    private final Direction tubes;
    /** The block inside the front door of a building that is no home, or null. */
    @Nullable private final Premises.Way entry;
    private final Block steps;
    /** What lies between the steps of a stairwell. */
    private final Block landing;
    /** For {@link RoomPlans}, which guards both: whether it is kept, and what it counted as when last looked at. */
    boolean kept;
    long counted;

    CityRooms(CityBuilding building) { this(building, building.home ? building.takeStart().plan() : null, building.holy == null ? null : building.worship()); }

    /** Without the plan of a place of worship, which takes the map and a worker. */
    CityRooms(CityBuilding building, @Nullable HomePlan plan) { this(building, plan, null); }

    private CityRooms(CityBuilding building, @Nullable HomePlan plan, @Nullable CityWorship worship) {
        this.building = building;
        // With no place for a front door nothing is changed: lights behind walls would help nobody.
        this.plan = plan != null && plan.any() && (plan.furnished() || building.door().any()) ? plan : null;
        Premises premises = building.entered && building.holy == null ? CityIndoors.of(building).premises() : null;
        storeys = premises == null ? null : new Storeys(premises, building::logOnce);
        long look = CityBuilding.mix(building.id ^ building.seed ^ 0x486f6d65L);
        decor = this.plan == null && !building.entered && building.holy == null ? null : CityDecor.of(building.whole().region, this.plan == null ? 0 : building.area() * this.plan.floors(), look,
                this.plan != null && building.nearby(CityHome.STREET).buildings().size() < NEIGHBOURS);
        shrine = building.holy == null || this.plan != null ? null : new CityShrine(building, decor, worship);
        entry = premises == null || premises.ways().isEmpty() ? null : premises.ways().getFirst();
        tubes = premises != null && Math.abs(premises.frame().ax()) > .7 ? Direction.EAST : Direction.SOUTH;
        flats = new CityDecor[storeys == null ? 0 : 16];
        for (int k = 0; k < flats.length; k++) flats[k] = CityDecor.of(building.whole().region, k % 4 == 0 ? 1000 : 0, CityBuilding.mix(look + k + 1), false);
        Block floor = building.floor(), wall = building.entered ? decor.wall() : null;
        // A stairwell has steps in the tone of its walls.
        landing = wall == null ? floor : wall == SMOOTH_SANDSTONE || wall == WHITE_TERRACOTTA || wall == YELLOW_TERRACOTTA || wall == PACKED_MUD ? SMOOTH_SANDSTONE
                : wall == BIRCH_PLANKS ? BIRCH_PLANKS : wall == WHITE_CONCRETE ? POLISHED_DIORITE : POLISHED_ANDESITE;
        steps = wall != null ? landing == SMOOTH_SANDSTONE ? SMOOTH_SANDSTONE_STAIRS : landing == BIRCH_PLANKS ? BIRCH_STAIRS : landing == POLISHED_DIORITE ? POLISHED_DIORITE_STAIRS : POLISHED_ANDESITE_STAIRS : floor == POLISHED_ANDESITE ? POLISHED_ANDESITE_STAIRS : floor == SMOOTH_STONE ? STONE_BRICK_STAIRS
                : floor == BIRCH_PLANKS ? BIRCH_STAIRS : floor == SPRUCE_PLANKS ? SPRUCE_STAIRS : floor == DARK_OAK_PLANKS ? DARK_OAK_STAIRS : OAK_STAIRS;
    }

    /** About how much heap this holds. */
    long bytes() { return 96L + (plan == null ? 0 : plan.bytes()) + (storeys == null ? 0 : storeys.bytes()) + (shrine == null ? 0 : shrine.bytes()); }

    /** Whether all is planned that a cube reads, given by its first column and its heights. */
    boolean ready(int x0, int z0, int y0, int y1) {
        return storeys == null || storeys.plan(x0, z0, x0 + 15, z0 + 15, y0 - building.bottom(), y1 - building.bottom(), false);
    }

    /**
     * Plans what a cube reads and nobody has planned yet. That can take a while, so never on the server thread. A worker that is stopped on the way
     * throws what it does for a map that is missing, and the cube is tried again.
     */
    void prepare(int x0, int z0, int y0, int y1) {
        if (storeys != null && !storeys.plan(x0, z0, x0 + 15, z0 + 15, y0 - building.bottom(), y1 - building.bottom(), true))
            throw new MissingTerrainException("Interrupted while planning the rooms of building " + building.id);
    }

    /**
     * The block at a height of one of the building's columns, facing included.
     *
     * @param s  the column, for its exact block, the way to the nearest outside wall (or courtyard) and the distance to it.
     *           {@link CityBuilding.Slice#shell} is what the building has there without rooms: walls, windows, slabs, or air to
     *           furnish. Working that out costs more than looking up a room, so ask for it only where it is needed
     * @return the block to place; the shell's own leaves it alone
     */
    BlockState state(CityBuilding.Slice s, int y) {
        if (shrine != null) return shrine.state(s, y);
        if (building.entered) return entered(s, y);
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
        if (height == 0 && floor > 0 && plan.at(s.x(), floor, 0, s.z()) == 0) {
            int under = plan.at(s.x(), floor - 1, plan.floorHeight(floor - 1) - 1, s.z());
            if (HomeCell.element(under) == Element.LIGHT && HomeCell.mount(under) == Mount.INSET) return PEARLESCENT_FROGLIGHT.defaultBlockState();
        }
        return state(s, y, plan.at(s.x(), floor, height, s.z()), height, tiled(s, floor), decor);
    }

    /** The same in a building that is no home. */
    private BlockState entered(CityBuilding.Slice s, int y) {
        int above = y - building.bottom(), cell = storeys == null || s.door() != 0 && above < 3 ? Storeys.NOT_INSIDE : storeys.at(s.x(), above, s.z());
        if (cell == Storeys.NOT_INSIDE) {
            BlockState shell = s.shell(y);
            // Where nobody can go no dark space stays behind either: over the rooms, or in all of a building without a way in.
            if (above <= 0 || s.inset() < 1.05 || s.door() != 0) return shell;
            return shell.isAir() ? decor.wall().defaultBlockState() : shell;
        }
        // Most of a building is air, and needs no second look.
        int floor = storeys.floor(above), height = above - storeys.base(Math.min(floor, storeys.floors() - 1));
        if (cell == HomeCell.AIR && height > 2 && lid(s, floor, above, y)) return SMOOTH_QUARTZ_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
        if (cell == HomeCell.AIR) return (height != 1 ? AIR : storeys.lampUnder(s.x(), floor, s.z()) ? mat(s, floor) : floor == 0 && doormat(s) ? GRAY_CARPET : AIR).defaultBlockState();
        int flat = storeys.flat(s.x(), floor, s.z());
        if (height == 0 && cell == 0) return (storeys.lampUnder(s.x(), floor, s.z()) ? PEARLESCENT_FROGLIGHT : boards(s, floor)).defaultBlockState();
        if (HomeCell.element(cell) == Element.LIGHT && flat == 0 && HomeCell.mount(cell) != Mount.INSET) {
            Premises.Use use = storeys.use(Math.min(floor, storeys.floors() - 1));
            if (HomeCell.mount(cell) == Mount.CEILING) return use.cosy() ? LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true) : rod(ceiling(use) == null || chained(s, above) ? Direction.DOWN : tubes);
            // On the stairs it hangs over people's heads.
            if (HomeCell.mount(cell) == Mount.WALL && storeys.stairwell(s.x(), floor, s.z())) return rod(CityHome.compass(cell));
            if (use.cosy()) return HomeCell.mount(cell) == Mount.WALL ? facing(WALL_TORCH, CityHome.compass(cell)) : LANTERN.defaultBlockState();
        }
        if (HomeCell.element(cell) == Element.FLOOR) return landing.defaultBlockState();
        if (HomeCell.element(cell) == Element.FURNITURE && flat == 0) {
            BlockState own = fitting(s, y, cell, storeys.use(Math.min(floor, storeys.floors() - 1)));
            if (own != null) return own;
        }
        return state(s, y, cell, height, false, flat == 0 ? decor : flats[flat * 7 & 15]);
    }

    /** A floor is the ceiling below it too. Where that one has to be white or light grey, both are. Flats have boards, the same all over a building. */
    private Block boards(CityBuilding.Slice s, int floor) {
        if (storeys.stairwell(s.x(), floor, s.z())) return landing;
        Block under = floor > 0 && storeys.inside(s.x(), floor - 1, s.z()) ? ceiling(storeys.use(floor - 1)) : null;
        if (under != null) return under;
        Block own = storeys.flat(s.x(), floor, s.z()) > 0 ? decor.wood().light() : ground(storeys.use(floor));
        return own == null ? building.floor() : own;
    }

    /**
     * Whether a white ceiling hangs there: where no room is over a storey there is the roof, which is what people see from the street. Nobody hits
     * their head, on a step up to a door neither, and a window in the roof stays free.
     */
    private boolean lid(CityBuilding.Slice s, int floor, int above, int y) {
        if (floor == storeys.floors() || above != storeys.base(floor + 1) - 1 || storeys.inside(s.x(), floor + 1, s.z()) || storeys.stairwell(s.x(), floor, s.z())) return false;
        Premises.Use use = storeys.use(floor);
        return use != Premises.Use.STORE && ceiling(use) != null && !(floor == 0 && storeys.step(s.x(), s.z())) && !(s.shell(y + 1).getBlock() instanceof StainedGlassBlock);
    }

    /** Whether what is in a block hangs on a chain. */
    private boolean chained(CityBuilding.Slice s, int above) {
        int over = storeys.at(s.x(), above + 1, s.z());
        return over != Storeys.NOT_INSIDE && HomeCell.element(over) == Element.FURNITURE && HomeCell.furniture(over) == Furniture.CHAIN;
    }

    /** Whether a column is the one inside the front door of flats, offices or a hotel. */
    private boolean doormat(CityBuilding.Slice s) {
        Premises.Use use = storeys.use(0);
        return entry != null && entry.x() == s.x() && entry.z() == s.z() && (use == Premises.Use.FLATS || use == Premises.Use.LOBBY || use == Premises.Use.OFFICES || use == Premises.Use.ROOMS);
    }

    /** What lies on a lamp of the storey below, so that the floor does not shine. */
    private Block mat(CityBuilding.Slice s, int floor) {
        Block boards = boards(s, floor);
        return boards == WHITE_WOOL || boards == WHITE_CONCRETE || boards == WHITE_TERRACOTTA || boards == POLISHED_DIORITE ? WHITE_CARPET : boards == SMOOTH_STONE || boards == POLISHED_ANDESITE || boards == STONE_BRICKS ? LIGHT_GRAY_CARPET
                : boards == RED_TERRACOTTA ? RED_CARPET : boards == SMOOTH_SANDSTONE ? WHITE_CARPET : BROWN_CARPET;
    }

    /** The ceiling of rooms with bright light, or null where it is whatever the floor over it is made of. */
    @Nullable private static Block ceiling(Premises.Use use) {
        return switch (use) {
            case WARDS, SURGERY, CHEMIST, SALON, GROCER, BAKERY, FAST_FOOD, CLOTHES, SHOP, BANK, CLASSROOMS, HARDWARE, GYM, STORE -> WHITE_CONCRETE;
            // Upstairs it is a fitted carpet, and the mats over the lamps do not show in it.
            case OFFICES, LOBBY, ROOMS, BOOKS, LIBRARY, MUSEUM, STAGE, COMMON -> WHITE_WOOL;
            default -> null;
        };
    }

    private static BlockState rod(Direction way) { return END_ROD.defaultBlockState().setValue(BlockStateProperties.FACING, way); }

    /** The floor of what one should know at a glance, or null for the building's own. */
    @Nullable private Block ground(Premises.Use use) {
        return switch (use) {
            case WARDS, SURGERY, CHEMIST, SALON -> WHITE_CONCRETE;
            case GROCER, FAST_FOOD -> WHITE_TERRACOTTA;
            case GYM -> BIRCH_PLANKS;
            case BAR, LIBRARY, BOOKS -> SPRUCE_PLANKS;
            case CLASSROOMS, BAKERY, CAFE -> decor.wood().planks();
            case STAGE, ROOMS -> RED_TERRACOTTA;
            default -> null;
        };
    }

    /** The pieces that only shops and public buildings have, and goods by what is sold; null for what homes have too. */
    @Nullable private BlockState fitting(CityBuilding.Slice s, int y, int cell, Premises.Use use) {
        Direction out = CityHome.compass(cell), back = out.getOpposite();
        CityDecor.Wood wood = decor.wood();
        int part = HomeCell.part(cell);
        return switch (HomeCell.furniture(cell)) {
            case GOODS -> {
                Shelf shelf = switch (use) {
                    case GROCER -> FOOD;
                    case BAKERY -> BREAD;
                    case CHEMIST -> MEDICINE;
                    default -> GOODS;
                };
                BlockState found = goods(part == 0 ? shelf.under : shelf.on, s, part);
                yield found.isAir() ? worktop(wood.stairs(), back) : found;
            }
            case RACK -> goods(use == Premises.Use.HARDWARE ? TOOLS : BOXES, s, part);
            case BOTTLES -> goods(BOTTLES, s, part);
            case BOARD -> facing(use == Premises.Use.MUSEUM ? pick(PICTURES, s, 1) : use == Premises.Use.CLASSROOMS ? WARPED_TRAPDOOR : BIRCH_TRAPDOOR, out).setValue(BlockStateProperties.OPEN, true);
            case COT -> part < 2 ? SMOOTH_STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP) : (part == 2 ? WHITE_CARPET : LIGHT_BLUE_CARPET).defaultBlockState();
            case COUNTER -> use.cosy() ? null : worktop(SMOOTH_QUARTZ_STAIRS, back);
            case PANE -> pane(LIGHT_BLUE_STAINED_GLASS_PANE, out);
            case CHILLER -> (part == 0 ? WHITE_CONCRETE : LIGHT_BLUE_STAINED_GLASS).defaultBlockState();
            case CLOTH -> pick(CARPETS, s, 0).defaultBlockState();
            case RAIL -> part > 2 ? pick(CLOTHES, s, 0).defaultBlockState() : part == 1 ? AIR.defaultBlockState() : wood.fence().defaultBlockState();
            case DUMMY -> (part == 0 ? wood.fence() : pick(CLOTHES, s, 2)).defaultBlockState();
            case DISPLAY -> part == 0 ? CALCITE.defaultBlockState() : pick(EXHIBITS, s, 3).defaultBlockState();
            case STAGE -> (part % 5 == 0 || part % 5 == 4 ? RED_WOOL : WHITE_CONCRETE).defaultBlockState();
            case HOOP -> part < 2 ? IRON_BARS.defaultBlockState() : WHITE_CONCRETE.defaultBlockState();
            case LADDER -> facing(LADDER, out);
            case CAKE -> CAKE.defaultBlockState();
            // Seats in a theatre are red.
            case ARMCHAIR -> use == Premises.Use.STAGE ? seat(s, y, cell, CRIMSON_STAIRS) : null;
            case LARGE_RUG -> use == Premises.Use.GYM ? BLUE_CARPET.defaultBlockState() : null;
            default -> null;
        };
    }

    private static BlockState pane(Block block, Direction out) {
        // Joined on both sides, or it would be a post.
        boolean across = out.getAxis() == Direction.Axis.Z;
        return block.defaultBlockState().setValue(BlockStateProperties.EAST, across).setValue(BlockStateProperties.WEST, across)
                .setValue(BlockStateProperties.NORTH, !across).setValue(BlockStateProperties.SOUTH, !across);
    }

    private BlockState state(CityBuilding.Slice s, int y, int cell, int height, boolean tiled, CityDecor decor) {
        return switch (HomeCell.element(cell)) {
            // The floor, and the free space of an open-plan home, whatever the shell has there: the inner half of a thick wall,
            // a column in the middle, or a slab under the roof at head height.
            case EMPTY -> height > 0 && plan != null && plan.furnished() ? over(s, y) : (height == 0 ? tiled ? decor.tile() : plan != null && decor.upstairs() != null && y > building.bottom() ? decor.upstairs() : building.floor() : AIR).defaultBlockState();
            case AIR, OPENING, PASSAGE -> AIR.defaultBlockState();
            case WALL -> decor.wall().defaultBlockState();
            case FLOOR -> building.floor().defaultBlockState();
            case GLASS -> building.pane(height).defaultBlockState();
            case DOOR -> CityHome.doorState(decor.wood().door(), cell);
            case STAIR -> facing(steps, CityHome.compass(cell));
            // A slim lamp at home, and lanterns only where the house is an old one.
            case LIGHT -> switch (HomeCell.mount(cell)) {
                // Under a low roof there is no room for a lamp, so there is only its light.
                case WALL -> decor.modern() ? LIGHT.defaultBlockState().setValue(BlockStateProperties.LEVEL, 14) : facing(WALL_TORCH, CityHome.compass(cell));
                case CEILING -> decor.modern() ? rod(Direction.DOWN) : LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);
                case TABLE -> decor.modern() ? rod(Direction.UP) : LANTERN.defaultBlockState();
                case INSET -> AIR.defaultBlockState();
            };
            case FURNITURE -> furniture(s, y, cell, decor);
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

    private BlockState furniture(CityBuilding.Slice s, int y, int cell, CityDecor decor) {
        Direction out = CityHome.compass(cell), back = out.getOpposite();
        CityDecor.Wood wood = decor.wood();
        int part = HomeCell.part(cell);
        return switch (HomeCell.furniture(cell)) {
            case BED -> facing(decor.bed(), back).setValue(BedBlock.PART, part == 0 ? BedPart.HEAD : BedPart.FOOT);
            case NIGHTSTAND -> worktop(wood.stairs(), back);
            case WARDROBE -> part % 3 == 1 ? wood.front().defaultBlockState() : wood.planks().defaultBlockState();
            case WIDE_WARDROBE -> part % 4 == 1 || part % 4 == 2 ? wood.front().defaultBlockState() : wood.planks().defaultBlockState();
            case BOOKSHELF -> BOOKSHELF.defaultBlockState();
            case WALL_SHELF -> wood.slab().defaultBlockState();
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
            case CHAIR -> seat(s, y, cell, wood.stairs());
            case SOFA, WIDE_SOFA, ARMCHAIR -> seat(s, y, cell, decor.seat());
            case SINK, BASIN, BATH -> WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 3);
            case TAP -> facing(TRIPWIRE_HOOK, out);
            case STOVE -> facing(SMOKER, out);
            case FRIDGE -> decor.modern() ? WHITE_CONCRETE.defaultBlockState() : part == 0 ? worktop(wood.stairs(), back) : BOOKSHELF.defaultBlockState();
            case TOILET -> facing(QUARTZ_STAIRS, back);
            case FLOOR_LAMP -> part == 0 ? wood.fence().defaultBlockState() : decor.lamp().defaultBlockState();
            case FIREPLACE -> hearth(decor, part, back);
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
            case SCREEN -> pane(BLACK_STAINED_GLASS_PANE, out);
            case LIFT -> (part < 4 ? LIGHT_GRAY_CONCRETE : PEARLESCENT_FROGLIGHT).defaultBlockState();
            case BUTTON -> facing(STONE_BUTTON, out).setValue(BlockStateProperties.ATTACH_FACE, AttachFace.WALL);
            case CHAIN -> CHAIN.defaultBlockState();
            case CANDLES -> CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 3).setValue(BlockStateProperties.LIT, true);
            // All others are in no home, see fitting.
            default -> AIR.defaultBlockState();
        };
    }

    /**
     * What shelves hold, below and on top: small things, so that they look like goods and not like a wall of cubes. Air is a board of the shelf
     * itself. A crate is hollow, so none is below, where things stand on it, and a full one would give bone meal away.
     */
    private record Shelf(BlockState[] under, BlockState[] on) { }
    private static final BlockState BOARD = AIR.defaultBlockState();
    private static BlockState crate(int full) { return COMPOSTER.defaultBlockState().setValue(BlockStateProperties.LEVEL_COMPOSTER, full); }
    /** Jars, tins and bottles: candles nobody lit. */
    private static BlockState jars(Block candle) { return candle.defaultBlockState().setValue(BlockStateProperties.CANDLES, 4); }
    private static BlockState[] all(Object... from) {
        return java.util.Arrays.stream(from).map(b -> b instanceof Block block ? block.defaultBlockState() : (BlockState) b).toArray(BlockState[]::new);
    }
    private static final Shelf GOODS = new Shelf(all(BOARD, BOOKSHELF, BOARD, STRIPPED_SPRUCE_WOOD, BOARD),
            all(jars(RED_CANDLE), WHITE_CARPET, BOOKSHELF, jars(LIGHT_BLUE_CANDLE), POTTED_AZALEA, YELLOW_CARPET, jars(GREEN_CANDLE), OAK_SLAB, LIGHT_BLUE_CARPET, POTTED_RED_TULIP, jars(CANDLE), BOOKSHELF));
    private static final Shelf FOOD = new Shelf(all(STRIPPED_OAK_WOOD, BOARD, BOARD, STRIPPED_SPRUCE_WOOD, BOARD),
            all(jars(RED_CANDLE), crate(6), jars(ORANGE_CANDLE), crate(4), CAKE, crate(5), jars(LIME_CANDLE), SMOOTH_SANDSTONE_SLAB, jars(YELLOW_CANDLE), MOSS_CARPET, crate(6), jars(GREEN_CANDLE), jars(WHITE_CANDLE), crate(3)));
    private static final Shelf BREAD = new Shelf(all(BOARD, BOARD, STRIPPED_OAK_WOOD), all(SMOOTH_SANDSTONE_SLAB, CAKE, MUD_BRICK_SLAB, SMOOTH_SANDSTONE_SLAB, GRANITE_SLAB));
    private static final Shelf MEDICINE = new Shelf(all(WHITE_CONCRETE, LIME_CONCRETE, WHITE_CONCRETE),
            all(jars(WHITE_CANDLE), jars(LIME_CANDLE), jars(LIGHT_BLUE_CANDLE), WHITE_CARPET, jars(GREEN_CANDLE), jars(WHITE_CANDLE), LIME_CARPET));
    private static final Block[] BOXES = {SPRUCE_PLANKS, OAK_PLANKS, STRIPPED_OAK_WOOD, HAY_BLOCK, BIRCH_PLANKS, BROWN_WOOL, LIGHT_GRAY_WOOL};

    private static final Block[] TOOLS = {BRICKS, CRAFTING_TABLE, STRIPPED_SPRUCE_WOOD, OAK_PLANKS, TERRACOTTA, RED_CONCRETE, YELLOW_CONCRETE, STONE_BRICKS, BIRCH_PLANKS, LIGHT_GRAY_CONCRETE};
    private static final Block[] BOTTLES = {GREEN_STAINED_GLASS, BROWN_STAINED_GLASS, ORANGE_STAINED_GLASS, RED_STAINED_GLASS, YELLOW_STAINED_GLASS};
    private static final Block[] CLOTHES = {WHITE_WOOL, RED_WOOL, LIGHT_BLUE_WOOL, YELLOW_WOOL, PINK_WOOL, BLACK_WOOL, GREEN_WOOL, PURPLE_WOOL, BLUE_WOOL, LIGHT_GRAY_WOOL};
    private static final Block[] CARPETS = {WHITE_CARPET, RED_CARPET, LIGHT_BLUE_CARPET, YELLOW_CARPET, PINK_CARPET, GRAY_CARPET, GREEN_CARPET, PURPLE_CARPET, CYAN_CARPET, ORANGE_CARPET};
    private static final Block[] EXHIBITS = {GLASS, GLASS, CHISELED_STONE_BRICKS, POTTED_CACTUS, CHISELED_SANDSTONE, GLASS, CHISELED_DEEPSLATE, POTTED_BAMBOO, CHISELED_TUFF};
    private static final Block[] PICTURES = {CRIMSON_TRAPDOOR, MANGROVE_TRAPDOOR, BAMBOO_TRAPDOOR, DARK_OAK_TRAPDOOR, ACACIA_TRAPDOOR};

    /** One of some blocks, another one in each column. */
    private Block pick(Block[] from, CityBuilding.Slice s, int salt) { return from[(int) Math.floorMod(CityBuilding.mix(building.id + s.x() * 31L + s.z() * 1009L + salt), (long) from.length)]; }

    /** A shelf has one kind of goods for two blocks, and another one over it. */
    private BlockState goods(Block[] from, CityBuilding.Slice s, int part) { return from[kind(from.length, s, part)].defaultBlockState(); }
    private BlockState goods(BlockState[] from, CityBuilding.Slice s, int part) { return from[kind(from.length, s, part)]; }
    private int kind(int of, CityBuilding.Slice s, int part) { return (int) Math.floorMod(CityBuilding.mix(building.id + (s.x() >> 1) * 31L + (s.z() >> 1) * 1009L + part * 7L), (long) of); }

    /**
     * A seat, with the shape the game gives it at the first change beside it, so that it stays as it is. An end of a sofa looks along it: beside a
     * seat that looks into the room the game makes a corner of it, back and arm.
     */
    private BlockState seat(CityBuilding.Slice s, int y, int cell, Block seat) {
        int x = s.x(), z = s.z();
        Direction facing = turned(s, y, x, z, cell);
        Direction before = crossing(s, y, x, z, facing, facing), behind = before == null ? crossing(s, y, x, z, facing, facing.getOpposite()) : null;
        StairsShape shape = before != null ? before == facing.getCounterClockWise() ? StairsShape.OUTER_LEFT : StairsShape.OUTER_RIGHT
                : behind == null ? StairsShape.STRAIGHT : behind == facing.getCounterClockWise() ? StairsShape.INNER_LEFT : StairsShape.INNER_RIGHT;
        return facing(seat, facing).setValue(BlockStateProperties.STAIRS_SHAPE, shape);
    }

    /** The way the steps on one side of a block are turned if they make a corner with its own, or null. */
    @Nullable private Direction crossing(CityBuilding.Slice s, int y, int x, int z, Direction facing, Direction way) {
        Direction other = turned(s, y, x + way.getStepX(), z + way.getStepZ());
        if (other == null || other.getAxis() == facing.getAxis()) return null;
        Direction open = way == facing ? other.getOpposite() : other;
        return turned(s, y, x + open.getStepX(), z + open.getStepZ()) == facing ? null : other;
    }

    @Nullable private Direction turned(CityBuilding.Slice s, int y, int x, int z) { return turned(s, y, x, z, near(s, y, x, z)); }

    /** The way the steps in a block are turned if they are no upside down ones, be it stairs or a seat, or null. */
    @Nullable private Direction turned(CityBuilding.Slice s, int y, int x, int z, int cell) {
        if (!steps(cell)) return null;
        Direction out = CityHome.compass(cell), back = out.getOpposite();
        if (HomeCell.element(cell) == Element.STAIR) return out;
        Furniture kind = HomeCell.furniture(cell);
        if (kind != Furniture.SOFA && kind != Furniture.WIDE_SOFA) return back;
        // Two arms side by side would be none, so a short sofa has one. Nor is there one where other steps are beside or behind it.
        int part = HomeCell.part(cell), parts = kind.parts();
        Direction end = part == parts - 1 ? out.getClockWise() : part == 0 && parts > 2 ? out.getCounterClockWise() : null;
        return end == null || steps(near(s, y, x + end.getStepX(), z + end.getStepZ())) || steps(near(s, y, x + back.getStepX(), z + back.getStepZ())) ? back : end;
    }

    private static boolean steps(int cell) {
        return HomeCell.element(cell) == Element.STAIR || HomeCell.element(cell) == Element.FURNITURE && switch (HomeCell.furniture(cell)) {
            case CHAIR, ARMCHAIR, SOFA, WIDE_SOFA, TOILET -> true;
            default -> false;
        };
    }

    /** What is planned in a block near a column. Of another flat, which may not be planned yet, there is only the wall. */
    private int near(CityBuilding.Slice s, int y, int x, int z) {
        int above = y - building.bottom();
        if (plan != null) return plan.at(x, plan.floorAt(above), above - plan.level(plan.floorAt(above)), z);
        int floor = storeys.floor(above);
        return storeys.inside(x, floor, z) && storeys.flat(x, floor, z) == storeys.flat(s.x(), floor, s.z()) ? storeys.at(x, above, z) : HomeCell.AIR;
    }

    private static BlockState worktop(Block stairs, Direction high) { return facing(stairs, high).setValue(BlockStateProperties.HALF, Half.TOP); }

    /** A chimney breast with a fire in it, or where nobody has one a sideboard with a lamp between plants. */
    private static BlockState hearth(CityDecor decor, int part, Direction back) {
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
