package io.earthplatform.minecraft.cubic.earth;

import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The rooms inside one building of a streets-v4 world. <b>Interiors plug in here.</b>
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
 * <p>Keep a plan compact. The building cache is limited by count, not size: up to 32,768 buildings. At the home planner's
 * median of 5.2 KB that is 170 MB when full of planned homes, and 620 MB if every one had its largest plan, 19 KB.
 */
class CityRooms {
    final CityBuilding building;

    CityRooms(CityBuilding building) { this.building = building; }

    /**
     * The block at an exact position between the building's ground floor and roof, facing included.
     *
     * @param floor  storeys above the building's own bottom; the storey's floor slab is its first row
     * @param wall   the way to the nearest outside wall (or courtyard)
     * @param inset  blocks to that wall, from the block's centre
     * @param shell  what the building has here without rooms: walls, windows, slabs, or air to furnish
     * @return the block to place; {@code shell} leaves it alone
     */
    BlockState state(int x, int y, int z, int floor, Direction wall, double inset, BlockState shell) { return shell; }

    /**
     * The data of a block entity {@link #state} placed, such as a sign's text, with its {@code id}; the caller fills in
     * the position. Null, or data for another kind of block, gives the block an empty one of its own kind, which is
     * all that beds, chests and banners need to be drawn.
     */
    @Nullable CompoundTag blockEntity(int x, int y, int z, BlockState placed) { return null; }
}
