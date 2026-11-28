package io.earthplatform.minecraft.forge.mixin;

import net.minecraftforge.common.world.ForgeChunkManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The block or entity behind a Forge forced-chunk ticket (chunk-loader blocks, turtles, entities through
 * {@code ForgeChunkManager}), so the Earth keeps the cubes round it loaded, not just the carrier chunk.
 * A Forge class, so nothing to remap.
 */
@Mixin(value = ForgeChunkManager.TicketOwner.class, remap = false)
public interface TicketOwnerAccess {
    @Accessor("owner")
    Comparable<?> earthplatform$owner();
}
