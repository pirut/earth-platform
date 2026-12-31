package io.earthplatform.minecraft.cubic.client;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** What a far column's ground shows once the mesher has evened it out, for drawings made without the game. */
public final class FarCoverShown {
    private FarCoverShown() {}

    /** @param rows filled with the voxel row of each column's ground */
    @Nullable public static BlockState[] of(int level, List<LevelChunkSection> sections, short[] drops, int[] rows) {
        char[] down = new char[256];
        for (int cell = 0; cell < 256; cell++) down[cell] = (char) drops[cell];
        FarMesher.Job job = new FarMesher.Job(1, 1, level, 0, 0, 0, 0, sections.toArray(LevelChunkSection[]::new), down, null, null,
                null, false, new FarLooks(), new FarFaces(), null, new float[6], new float[4]);
        for (int cell = 0; cell < 256; cell++) rows[cell] = FarMesher.groundRow(job, cell & 15, cell >> 4);
        return level < FarMesher.COVER_FROM ? null : FarMesher.evenCover(job, rows);
    }
}
