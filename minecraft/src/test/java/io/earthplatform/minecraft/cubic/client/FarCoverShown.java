package io.earthplatform.minecraft.cubic.client;

import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/** What a far column's ground shows once the mesher has evened it out, for drawings made without the game. */
public final class FarCoverShown {
    private FarCoverShown() {}

    /** Binds what the mesher tells ground by, which a test has no tags for unless it says so: without them no block is ground. Gives back what was bound. */
    public static Map<TagKey<Block>, List<Holder<Block>>> bindGround() {
        var blocks = BuiltInRegistries.BLOCK;
        var previous = io.earthplatform.minecraft.cubic.TestTags.held(blocks);
        var tags = new java.util.HashMap<>(previous);
        tags.put(BlockTags.LEAVES, blocks.stream().filter(b -> b instanceof LeavesBlock).map(blocks::wrapAsHolder).toList());
        tags.put(BlockTags.LOGS, List.of(blocks.wrapAsHolder(Blocks.OAK_LOG)));
        // The ground tags as vanilla 1.21.1 lists them (data/minecraft/tags/block), which the test world does not load.
        tags.put(BlockTags.DIRT, holders(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.COARSE_DIRT, Blocks.MYCELIUM,
                Blocks.ROOTED_DIRT, Blocks.MOSS_BLOCK, Blocks.MUD, Blocks.MUDDY_MANGROVE_ROOTS));
        tags.put(BlockTags.SAND, holders(Blocks.SAND, Blocks.RED_SAND, Blocks.SUSPICIOUS_SAND));
        tags.put(BlockTags.SNOW, holders(Blocks.SNOW, Blocks.SNOW_BLOCK, Blocks.POWDER_SNOW));
        tags.put(BlockTags.ICE, holders(Blocks.ICE, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.FROSTED_ICE));
        tags.put(BlockTags.BASE_STONE_OVERWORLD, holders(Blocks.STONE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.TUFF, Blocks.DEEPSLATE));
        tags.put(BlockTags.TERRACOTTA, holders(Blocks.TERRACOTTA, Blocks.WHITE_TERRACOTTA, Blocks.ORANGE_TERRACOTTA, Blocks.MAGENTA_TERRACOTTA,
                Blocks.LIGHT_BLUE_TERRACOTTA, Blocks.YELLOW_TERRACOTTA, Blocks.LIME_TERRACOTTA, Blocks.PINK_TERRACOTTA, Blocks.GRAY_TERRACOTTA,
                Blocks.LIGHT_GRAY_TERRACOTTA, Blocks.CYAN_TERRACOTTA, Blocks.PURPLE_TERRACOTTA, Blocks.BLUE_TERRACOTTA, Blocks.BROWN_TERRACOTTA,
                Blocks.GREEN_TERRACOTTA, Blocks.RED_TERRACOTTA, Blocks.BLACK_TERRACOTTA));
        blocks.bindTags(tags);
        return previous;
    }

    /** Whether the mesher takes a block for ground, and may show what lies beside it in its place. */
    public static boolean ground(BlockState state) { return FarMesher.natural(state); }

    private static List<Holder<Block>> holders(Block... blocks) {
        return java.util.Arrays.stream(blocks).map(BuiltInRegistries.BLOCK::wrapAsHolder).toList();
    }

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
