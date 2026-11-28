package io.earthplatform.minecraft.cubic.portal;

import io.earthplatform.minecraft.cubic.mixin.NetherPortalAccess;
import net.minecraft.BlockUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.Vec3;
import javax.annotation.Nullable;

/** Where an entity leaving a nether portal lands at a cubic exit, placed relative to the portal it entered as vanilla does. */
public final class NetherPortalInfo {
    private NetherPortalInfo() {}

    /**
     * The portal block an entity is travelling through, or null when this dimension change is not a
     * nether portal's (a command, another mod's teleport) or the entrance is unknown. Vanilla's
     * Entity.handleNetherPortal calls changeDimension while isInsidePortal is still set, and only
     * clears it after changeDimension returns; portalEntrancePos is never cleared, so it can be
     * stale or, for an entity that never stood in a portal, null.
     */
    @Nullable public static BlockPos entrance(Entity entity) {
        NetherPortalAccess access = (NetherPortalAccess) entity;
        return access.earthplatform$insidePortal() ? access.earthplatform$entrance() : null;
    }

    public static PortalInfo of(Entity entity, CubicPortals.Exit exit) {
        NetherPortalAccess access = (NetherPortalAccess) entity;
        BlockPos entrance = access.earthplatform$entrance();
        BlockState state = entity.level().getBlockState(entrance);
        Direction.Axis axis = state.getOptionalValue(NetherPortalBlock.AXIS).orElse(Direction.Axis.X);
        Vec3 relative = new Vec3(0.5, 0, 0);
        if (state.hasProperty(NetherPortalBlock.AXIS)) {
            BlockUtil.FoundRectangle rectangle = BlockUtil.getLargestRectangleAround(entrance, axis, 21, Direction.Axis.Y, 21,
                    pos -> entity.level().getBlockState(pos) == state);
            relative = access.earthplatform$relative(axis, rectangle);
        }
        return PortalShape.createPortalInfo(exit.level(), exit.portal(), axis, relative, entity,
                entity.getDeltaMovement(), entity.getYRot(), entity.getXRot());
    }
}
