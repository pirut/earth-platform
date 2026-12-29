package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import io.earthplatform.minecraft.cubic.earth.rooms.Mount;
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
import net.minecraft.world.level.block.state.properties.SlabType;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The rooms inside one building of a streets-v4 world. <b>Interiors plug in here.</b> Homes, as {@link CityHome} picks them,
 * get the rooms and furniture of the home planner; every other building keeps its bare shell.
 *
 * <p>{@link CityBuilding#rooms()} makes one the first time a near cube asks, and keeps it as long as the building, so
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
 * <p>Keep a plan compact. The building cache is limited by count, not size: up to 32,768 buildings. On real
 * streets a furnished home takes 3 to 5 KB, and a tall Manhattan town house 18 KB: 160 MB, or 590 MB, when full of them.
 */
class CityRooms {
    private static final Block[] WALLS = {CALCITE, WHITE_TERRACOTTA, SMOOTH_SANDSTONE, BIRCH_PLANKS, WHITE_CONCRETE};
    private static final Block[] BEDS = {RED_BED, BLUE_BED, GREEN_BED, WHITE_BED, LIGHT_GRAY_BED, CYAN_BED, YELLOW_BED, BROWN_BED};
    private static final Block[] CARPETS = {RED_CARPET, BLUE_CARPET, GREEN_CARPET, WHITE_CARPET, LIGHT_GRAY_CARPET, CYAN_CARPET, YELLOW_CARPET, BROWN_CARPET};
    private static final Block[] PLANTS = {POTTED_FERN, POTTED_AZALEA, POTTED_BAMBOO, POTTED_FLOWERING_AZALEA, POTTED_CORNFLOWER, POTTED_OXEYE_DAISY};
    private static final Block[] SEATS = {DARK_OAK_STAIRS, SPRUCE_STAIRS, BRICK_STAIRS, SANDSTONE_STAIRS, MUD_BRICK_STAIRS, WARPED_STAIRS};
    /** One kind of wood for all the furniture of a home. */
    private record Wood(Block planks, Block log, Block slab, Block stairs, Block door, Block fence) {}
    private static final Wood[] WOODS = {
        new Wood(OAK_PLANKS, STRIPPED_OAK_LOG, OAK_SLAB, OAK_STAIRS, OAK_DOOR, OAK_FENCE),
        new Wood(SPRUCE_PLANKS, STRIPPED_SPRUCE_LOG, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_DOOR, SPRUCE_FENCE),
        new Wood(BIRCH_PLANKS, STRIPPED_BIRCH_LOG, BIRCH_SLAB, BIRCH_STAIRS, BIRCH_DOOR, BIRCH_FENCE),
        new Wood(DARK_OAK_PLANKS, STRIPPED_DARK_OAK_LOG, DARK_OAK_SLAB, DARK_OAK_STAIRS, DARK_OAK_DOOR, DARK_OAK_FENCE)
    };

    final CityBuilding building;
    /** Null for a building left as it is. */
    @Nullable final HomePlan plan;
    private final Block wall, bed, carpet, plant, seat, steps;
    private final Wood wood;

    CityRooms(CityBuilding building) { this(building, building.home ? CityHome.plan(building) : null); }

    CityRooms(CityBuilding building, @Nullable HomePlan plan) {
        this.building = building;
        // With no place for a front door nothing is changed: lights behind walls would help nobody.
        this.plan = plan != null && plan.any() && (plan.furnished() || building.door().any()) ? plan : null;
        long look = CityBuilding.mix(building.id ^ building.seed ^ 0x486f6d65L);
        wall = pick(WALLS, look);
        bed = pick(BEDS, look >>> 8);
        carpet = pick(CARPETS, look >>> 16);
        plant = pick(PLANTS, look >>> 24);
        seat = pick(SEATS, look >>> 32);
        wood = pick(WOODS, look >>> 40);
        Block floor = building.floor();
        steps = floor == POLISHED_ANDESITE ? POLISHED_ANDESITE_STAIRS : floor == SMOOTH_STONE ? STONE_BRICK_STAIRS
                : floor == BIRCH_PLANKS ? BIRCH_STAIRS : floor == SPRUCE_PLANKS ? SPRUCE_STAIRS : floor == DARK_OAK_PLANKS ? DARK_OAK_STAIRS : OAK_STAIRS;
    }

    private static <T> T pick(T[] from, long roll) { return from[(int) Math.floorMod(roll, (long) from.length)]; }

    /**
     * The block at an exact position between the building's ground floor and roof, facing included.
     *
     * @param floor  storeys above the building's own bottom; the storey's floor slab is its first row
     * @param wall   the way to the nearest outside wall (or courtyard)
     * @param inset  blocks to that wall, from the block's centre
     * @param shell  what the building has here without rooms: walls, windows, slabs, or air to furnish
     * @return the block to place; {@code shell} leaves it alone
     */
    BlockState state(int x, int y, int z, int floor, Direction wall, double inset, BlockState shell) {
        if (plan == null || floor < 0 || floor >= plan.floors()) return shell;
        int height = y - building.bottom - floor * building.storey;
        boolean shellWall = inset < 1.05;
        // The outer wall has the front door already, for every view. Where another building's footprint overlaps nothing is planned.
        if (!plan.inside(x, z)) return !shellWall && height > 0 && shell.isAir() ? this.wall.defaultBlockState() : shell;
        int cell = plan.at(x, floor, height, z);
        return switch (HomeCell.element(cell)) {
            // The floor, and the free space of an open-plan home. Some of the rooms' blocks were the inner half of a thick wall.
            case EMPTY -> !shellWall ? shell : (height == 0 ? building.floor() : AIR).defaultBlockState();
            case AIR, OPENING, PASSAGE -> AIR.defaultBlockState();
            case WALL -> this.wall.defaultBlockState();
            case GLASS -> building.glazing().defaultBlockState();
            case DOOR -> CityHome.doorState(wood.door, cell);
            case STAIR -> facing(steps, CityHome.compass(cell));
            case LIGHT -> HomeCell.mount(cell) == Mount.WALL ? facing(WALL_TORCH, CityHome.compass(cell))
                    : LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, HomeCell.mount(cell) == Mount.CEILING);
            case FURNITURE -> furniture(cell);
        };
    }

    private static BlockState facing(Block block, Direction way) { return block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, way); }

    private BlockState furniture(int cell) {
        Direction out = CityHome.compass(cell), back = out.getOpposite();
        return switch (HomeCell.furniture(cell)) {
            case BED -> facing(bed, back).setValue(BedBlock.PART, HomeCell.part(cell) == 0 ? BedPart.HEAD : BedPart.FOOT);
            case NIGHTSTAND -> wood.planks.defaultBlockState();
            case WARDROBE, WIDE_WARDROBE -> wood.log.defaultBlockState();
            case BOOKSHELF -> BOOKSHELF.defaultBlockState();
            case DESK, SMALL_TABLE, TABLE, BIG_TABLE -> wood.slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            case COFFEE_TABLE -> wood.slab.defaultBlockState();
            case CHAIR -> facing(wood.stairs, back);
            case SOFA, WIDE_SOFA, ARMCHAIR -> facing(seat, back);
            case COUNTER -> SMOOTH_QUARTZ.defaultBlockState();
            case SINK, BASIN, BATH -> WATER_CAULDRON.defaultBlockState().setValue(LayeredCauldronBlock.LEVEL, 3);
            case STOVE -> facing(SMOKER, out);
            case FRIDGE -> WHITE_CONCRETE.defaultBlockState();
            case TOILET -> facing(QUARTZ_STAIRS, back);
            case FLOOR_LAMP -> HomeCell.part(cell) == 0 ? wood.fence.defaultBlockState() : LANTERN.defaultBlockState();
            case PLANT -> plant.defaultBlockState();
            case RUG, BIG_RUG -> carpet.defaultBlockState();
            // Joined on both sides, as people fit through between two loose posts.
            case RAILING -> {
                boolean across = out.getAxis() == Direction.Axis.Z;
                yield wood.fence.defaultBlockState().setValue(BlockStateProperties.EAST, across).setValue(BlockStateProperties.WEST, across)
                        .setValue(BlockStateProperties.NORTH, !across).setValue(BlockStateProperties.SOUTH, !across);
            }
        };
    }

    /**
     * The data of a block entity {@link #state} placed, such as a sign's text, with its {@code id}; the caller fills in
     * the position. Null, or data for another kind of block, gives the block an empty one of its own kind, which is
     * all that beds, chests and banners need to be drawn.
     */
    @Nullable CompoundTag blockEntity(int x, int y, int z, BlockState placed) { return null; }
}
