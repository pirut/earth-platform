package io.earthplatform.minecraft.cubic.mixin;

import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a cartographer's map leads to. */
@Mixin(targets = "net.minecraft.world.entity.npc.VillagerTrades$TreasureMapForEmeralds")
public interface EarthTreasureMapMixin {
    @Accessor("destination") TagKey<Structure> earthplatform$destination();
}
