package io.earthplatform.minecraft.cubic.mixin.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.earthplatform.minecraft.cubic.compat.GrassierGrassCompat;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Grassier Grass copies the blocks it meshes with Minecraft's region cache, which looks the section up in the chunk's
 * array and fails outside the carrier; for a cube it gets a stand-in for the cube's blocks (see {@link GrassierGrassCompat}).
 */
@Pseudo
@Mixin(targets = "com.leonardoinc22.shortgrass.client.render.GrassSectionCache", remap = false)
abstract class GrassierGrassRegionMixin {
    @WrapOperation(method = "submitBuild", remap = false, at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/client/renderer/chunk/RenderRegionCache;createRegion(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/SectionPos;)Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;"))
    private static RenderChunkRegion earthplatform$cubeRegion(RenderRegionCache cache, Level level, SectionPos section, Operation<RenderChunkRegion> original) {
        return GrassierGrassCompat.inCubes(level, section) ? GrassierGrassCompat.region(level, section) : original.call(cache, level, section);
    }
}
