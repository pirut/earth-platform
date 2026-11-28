package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * Mekanism 10.4's Digital Miner builds a {@link PathNavigationRegion} on the server thread and
 * scans it on a worker thread ({@code ThreadMinerSearch}). In a cubic level the carrier chunks in
 * that region are empty; snapshotting the loaded cubes covering the miner's box lets the search
 * thread read real Earth blocks safely without touching live server maps.
 */
public final class MekanismCompat {
    private MekanismCompat() {}

    @Nullable
    public static PathNavigationRegion minerRegion(Level level, BlockPos min, BlockPos max) {
        CubeWorld world = CubicLevel.of(level);
        if (world == null || !world.isOwnerThread()) return null;
        int x0 = Math.min(min.getX(), max.getX()) >> 4, x1 = Math.max(min.getX(), max.getX()) >> 4;
        int y0 = Math.min(min.getY(), max.getY()) >> 4, y1 = Math.max(min.getY(), max.getY()) >> 4;
        int z0 = Math.min(min.getZ(), max.getZ()) >> 4, z1 = Math.max(min.getZ(), max.getZ()) >> 4;
        Long2ObjectOpenHashMap<Cube> found = new Long2ObjectOpenHashMap<>();
        for (Cube cube : world.cubes()) {
            if (cube.x >= x0 && cube.x <= x1 && cube.y >= y0 && cube.y <= y1 && cube.z >= z0 && cube.z <= z1) {
                found.put(cube.key, cube);
            }
        }
        return new CubicMinerRegion(level, found);
    }

    private static final class CubicMinerRegion extends PathNavigationRegion {
        private final Long2ObjectOpenHashMap<Cube> cubes;

        private CubicMinerRegion(Level level, Long2ObjectOpenHashMap<Cube> cubes) {
            super(level, BlockPos.ZERO, BlockPos.ZERO);
            this.cubes = cubes;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            Cube cube = cubes.get(CubeKey.ofBlock(pos));
            return cube == null ? Blocks.AIR.defaultBlockState() : cube.getShared(pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            Cube cube = cubes.get(CubeKey.ofBlock(pos));
            return cube == null ? Blocks.AIR.defaultBlockState().getFluidState()
                    : cube.getShared(pos.getX(), pos.getY(), pos.getZ()).getFluidState();
        }

        /** Block entities live in a plain map the server thread changes; the search never needs them. */
        @Override
        @Nullable
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getMinBuildHeight() {
            return CubeWorld.MIN_Y;
        }

        @Override
        public int getHeight() {
            return CubeWorld.MAX_Y - CubeWorld.MIN_Y + 1;
        }
    }
}
