package io.earthplatform.minecraft.cubic.gen;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * One far-terrain column as a generator fills it: a stack of 16^3-voxel sections whose voxels are
 * 2^level blocks, each voxel holding the block that best stands for the blocks it covers.
 */
public final class FarColumn {
    /** The lowest section's Y in this level's section units; everything below counts as solid ground. */
    public int bottom;
    /** The column as runs. With sections too, both hold the same; with none, the runs alone are the column. */
    @javax.annotation.Nullable public FarSurfacePacket packet;
    /** Sections from the bottom upward; null for one that is all air. Everything above is air. */
    public final List<LevelChunkSection> sections = new ArrayList<>();
    /**
     * For each voxel column (x + 16 z), how far its whole stack is lowered, in 1/{@link
     * io.earthplatform.minecraft.cubic.far.Far#DROP_UNIT} blocks, so its top meets the real ground
     * or water height; from 0 up to one voxel.
     */
    public final short[] drops = new short[256];
    /**
     * Set by the generator where the terrain is real but one input was guessed, as its data could not be had. The
     * column is sent as any other, is neither cached nor kept on disk, and is made again once
     * {@link CubeGenerator#farDataReady} says so. Not a failure.
     *
     * <p>Earth sets it for buildings on finished columns of levels 4 to 8 with built-up land where a sheet of building heights was
     * missing: not loaded yet, but also offline, or with a server that refuses or has replaced the file, so the data
     * need not be on its way. For buildings never on quick stand-ins, on levels 0 to 3, or on columns that use no heights because the
     * world is too coarse or they lie off the map.
     *
     * <p>In a world with real fields it is also set on columns drawn without field data they wanted, on levels 0 to 4.
     */
    public boolean provisional;
}
