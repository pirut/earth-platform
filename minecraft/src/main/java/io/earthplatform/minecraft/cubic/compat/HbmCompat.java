package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeWorld;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * HBM's Nuclear Tech (NTM Continuum) traces a nuclear blast's rays on worker threads, reading blocks
 * straight from chunks, between the level's bottom and top. In the cubic level the chunks are empty
 * carriers 16 blocks tall, so every ray flew through air and no crater was made.
 */
public final class HbmCompat {
    private HbmCompat() {}

    /** Blocks kept above and below a blast's reach, so a ray that ends on the edge is still inside. */
    private static final int MARGIN = 16;

    /** The lowest Y a blast centred at {@code y} with the given reach can touch. */
    public static int blastBottom(int y, int reach) { return Math.max(CubeWorld.MIN_Y, clampedY(y) - Math.max(0, reach) - MARGIN); }

    /** One above the highest Y a blast centred at {@code y} with the given reach can touch. */
    public static int blastTop(int y, int reach) { return Math.min(CubeWorld.MAX_Y + 1, clampedY(y) + Math.max(0, reach) + MARGIN); }

    private static int clampedY(int y) { return Math.max(CubeWorld.MIN_Y, Math.min(CubeWorld.MAX_Y, y)); }

    /**
     * The loaded cubes a blast can reach, taken on the server thread for the rays to read from theirs.
     * A cube's blocks stay safe to read off the thread through {@link Cube#getShared}; a cube that was not
     * loaded reads as air and keeps its blocks.
     */
    public static final class Blast {
        private final Long2ObjectOpenHashMap<Cube> cubes = new Long2ObjectOpenHashMap<>();

        public Blast(CubeWorld world, int x, int y, int z, int reach) {
            int bottom = blastBottom(y, reach), top = blastTop(y, reach) - 1, across = Math.max(0, reach) + MARGIN;
            for (int cx = (x - across) >> 4; cx <= (x + across) >> 4; cx++)
                for (int cz = (z - across) >> 4; cz <= (z + across) >> 4; cz++)
                    for (int cy = bottom >> 4; cy <= top >> 4; cy++) {
                        long key = CubeKey.pack(cx, cy, cz);
                        Cube cube = world.cube(key);
                        if (cube != null) cubes.put(key, cube);
                    }
        }

        public int cubes() { return cubes.size(); }

        /** The block at a position, from any thread. */
        public BlockState state(BlockPos pos) {
            Cube cube = cubes.get(CubeKey.ofBlock(pos));
            return cube == null ? CubeWorld.UNLOADED : cube.getShared(pos.getX(), pos.getY(), pos.getZ());
        }
    }
}
