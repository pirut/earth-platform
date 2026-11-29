package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Biomes come from cubes, and a box is loaded only when every cube it touches is. Level overrides
 * LevelReader's defaults here: Mixin 0.8.5 (Forge 47) cannot inject into an interface. Other levels
 * get the defaults' own bodies: Mixin turns a {@code LevelReader.super} call here into an interface
 * call on Level, which the JVM rejects.
 */
@Mixin(Level.class)
abstract class CubicLevelReaderMixin implements LevelReader {
    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z) {
        CubeWorld cubes = CubicLevel.at((Level) (Object) this, x << 2, z << 2);
        if (cubes != null) {
            Holder<Biome> biome = cubes.getNoiseBiome(x, y, z);
            if (biome != null) return biome;
        }
        ChunkAccess chunk = getChunk(QuartPos.toSection(x), QuartPos.toSection(z), ChunkStatus.BIOMES, false);
        return chunk != null ? chunk.getNoiseBiome(x, y, z) : getUncachedNoiseBiome(x, y, z);
    }

    @Override
    public boolean hasChunksAt(int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
        CubeWorld cubes = CubicLevel.at((Level) (Object) this, fromX, fromZ);
        if (cubes == null) return toY >= getMinBuildHeight() && fromY < getMaxBuildHeight() && hasChunksAt(fromX, fromZ, toX, toZ);
        for (int cy = fromY >> 4; cy <= toY >> 4; cy++) for (int cz = fromZ >> 4; cz <= toZ >> 4; cz++) for (int cx = fromX >> 4; cx <= toX >> 4; cx++) {
            if (cubes.cube(CubeKey.pack(cx, cy, cz)) == null) return false;
        }
        return true;
    }
}
