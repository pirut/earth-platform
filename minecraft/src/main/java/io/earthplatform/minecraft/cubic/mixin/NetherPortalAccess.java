package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.portal.CubicPortals;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.PortalInfo;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.BlockUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The entry portal and vanilla's relative placement, owned by Entity in 1.20.1. */
@Mixin(Entity.class)
public interface NetherPortalAccess {
    @Accessor("portalEntrancePos") BlockPos earthplatform$entrance();
    @Invoker("getRelativePortalPosition") Vec3 earthplatform$relative(Direction.Axis axis, BlockUtil.FoundRectangle portal);
    static PortalInfo earthplatform$portalInfo(Entity entity, CubicPortals.Exit exit) {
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
