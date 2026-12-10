package io.earthplatform.minecraft.cubic.zoom;

import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;

/**
 * The cubes and sky tops of one zoom patch tile, read-only copies ready for the mesher or wire: every cube Y from
 * {@link #minY} to {@link #maxY} across the tile's 3x3 column neighbourhood, so each cube of the centre column has all
 * 26 neighbours without touching the world's own cubes.
 *
 * <p>{@link #topHalo} and {@link #bottomHalo} optionally carry the 9 outside-served-range vertical halo sections at
 * {@code maxY + 1} and {@code minY - 1} in {@link ZoomReducedHalo} compact byte format (4-bit opacity + 4-bit block
 * light only — never real block IDs, and lossless through wire and lighting).
 */
public record ZoomTileData(int cx, int cz, int minY, int maxY, Status status,
                           @Nullable PalettedContainer<BlockState>[] states,
                           @Nullable PalettedContainerRO<Holder<Biome>>[] biomes,
                           @Nullable int[][] tops, long sourceNanos, int hidden,
                           @Nullable byte[][] topHalo,
                           @Nullable byte[][] bottomHalo) {

    public ZoomTileData(int cx, int cz, int minY, int maxY, Status status,
                        @Nullable PalettedContainer<BlockState>[] states, @Nullable PalettedContainerRO<Holder<Biome>>[] biomes,
                        @Nullable int[][] tops, long sourceNanos, int hidden) {
        this(cx, cz, minY, maxY, status, states, biomes, tops, sourceNanos, hidden, null, null);
    }

    /** What came of asking for a tile. */
    public enum Status {
        /** The blocks are here. */
        READY,
        /** Taller than the cap: the tile stays far terrain. */
        TALL,
        /** The generator's data is on its way: ask again later. */
        PENDING,
        /** It could not be had (the world closed, or the generator failed). */
        FAILED
    }

    /** Cubes tall. */
    public int height() { return maxY - minY + 1; }

    /** Where the cube {@code dx}, {@code dz} (each -1 to 1) from the tile's column and at cube Y {@code y} lies in {@link #states}. */
    public static int index(int minY, int y, int dx, int dz) { return ((y - minY) * 3 + (dz + 1)) * 3 + (dx + 1); }

    /** A tile with no blocks. */
    public static ZoomTileData empty(int cx, int cz, int minY, int maxY, Status status, long sourceNanos) {
        return new ZoomTileData(cx, cz, minY, maxY, status, null, null, null, sourceNanos, 0, null, null);
    }
}
