package io.earthplatform.minecraft.cubic.mixin;

import net.minecraft.BlockUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * The entry portal and vanilla's relative placement, owned by Entity in 1.20.1. Mixin 0.8.5 (Forge 47) takes only
 * accessors and invokers in an accessor interface, so the portal placement built from them is in
 * {@link io.earthplatform.minecraft.cubic.portal.NetherPortalInfo}.
 */
@Mixin(Entity.class)
public interface NetherPortalAccess {
    @Accessor("portalEntrancePos") BlockPos earthplatform$entrance();
    @Accessor("isInsidePortal") boolean earthplatform$insidePortal();
    @Invoker("getRelativePortalPosition") Vec3 earthplatform$relative(Direction.Axis axis, BlockUtil.FoundRectangle portal);
}
