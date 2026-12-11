package io.earthplatform.minecraft.cubic.mixin;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Direct access to a section's block/fluid counts and containers so local section copies skip {@code recalcBlockCounts()}. */
@Mixin(LevelChunkSection.class)
public interface LevelChunkSectionAccess {
    @Accessor("nonEmptyBlockCount") short earthplatform$nonEmptyBlockCount();
    @Accessor("nonEmptyBlockCount") void earthplatform$setNonEmptyBlockCount(short count);
    @Accessor("tickingBlockCount") short earthplatform$tickingBlockCount();
    @Accessor("tickingBlockCount") void earthplatform$setTickingBlockCount(short count);
    @Accessor("tickingFluidCount") short earthplatform$tickingFluidCount();
    @Accessor("tickingFluidCount") void earthplatform$setTickingFluidCount(short count);
    @Mutable @Accessor("states") void earthplatform$setStates(PalettedContainer<BlockState> states);
    @Accessor("biomes") void earthplatform$setBiomes(PalettedContainerRO<Holder<Biome>> biomes);
}
