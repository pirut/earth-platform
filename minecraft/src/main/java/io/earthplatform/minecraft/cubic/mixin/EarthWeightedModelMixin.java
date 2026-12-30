package io.earthplatform.minecraft.cubic.mixin;

import java.util.List;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.WeightedBakedModel;
import net.minecraft.util.random.WeightedEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The models a weighted one picks from: grass is one model turned four ways. */
@Mixin(WeightedBakedModel.class)
public interface EarthWeightedModelMixin {
    @Accessor("list") List<WeightedEntry.Wrapper<BakedModel>> earthplatform$choices();
}
