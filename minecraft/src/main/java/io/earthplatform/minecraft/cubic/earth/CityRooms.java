package io.earthplatform.minecraft.cubic.earth;

import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The rooms inside one building of a streets-v4 world. <b>Interiors plug in here.</b>
 *
 * <p>{@link CityBuilding#rooms()} makes one the first time a near cube asks, and keeps it as long as the building, so
 * plan the whole building in the constructor (its {@link CityBuilding#use}, seed and shape are ready by then) and keep
 * {@link #state} to a lookup. Zoomed and far views never get here. Several workers can ask at once: a plan must
 * not change after construction, and may depend only on the building, never on which cube asked first.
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
     * The data of a block entity {@link #state} placed, such as a chest or sign, with its {@code id}; the caller
     * fills in the position. Null leaves the block with the data a new one has.
     */
    @Nullable CompoundTag blockEntity(int x, int y, int z, BlockState placed) { return null; }
}
