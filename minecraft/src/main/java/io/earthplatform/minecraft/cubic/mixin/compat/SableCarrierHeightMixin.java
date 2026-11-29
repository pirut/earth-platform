package io.earthplatform.minecraft.cubic.mixin.compat;

import io.earthplatform.minecraft.cubic.compat.CreateSchematicCompat;
import io.earthplatform.minecraft.cubic.compat.CubicSchematicLevel;
import io.earthplatform.minecraft.cubic.compat.SableCarrier;
import io.earthplatform.minecraft.cubic.compat.SableCompat;
import net.minecraft.world.level.LevelReader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The build range a level reports: widened to the cubic range for Create/Catnip schematic levels
 * (plain {@code SchematicLevel}) backed by a cubic level (checked first so Sable's tall carrier does
 * not cap them at Y 320), and widened to the Overworld range for the cubic carrier itself when Sable needs room for ships.
 */
@Mixin(LevelReader.class)
interface SableCarrierHeightMixin {
    @Inject(method = "getMinBuildHeight()I", at = @At("HEAD"), cancellable = true)
    private void earthplatform$carrierBottom(CallbackInfoReturnable<Integer> result) {
        if (this instanceof CubicSchematicLevel schematic && schematic.earthplatform$cubicSchematic()) {
            result.setReturnValue(CreateSchematicCompat.CUBIC_MIN_Y);
            return;
        }
        if (this instanceof SableCarrier carrier && carrier.earthplatform$tallCarrier()) result.setReturnValue(SableCompat.CARRIER_MIN_Y);
    }

    @Inject(method = "getHeight()I", at = @At("HEAD"), cancellable = true)
    private void earthplatform$carrierHeight(CallbackInfoReturnable<Integer> result) {
        if (this instanceof CubicSchematicLevel schematic && schematic.earthplatform$cubicSchematic()) {
            result.setReturnValue(CreateSchematicCompat.CUBIC_HEIGHT);
            return;
        }
        if (this instanceof SableCarrier carrier && carrier.earthplatform$tallCarrier()) result.setReturnValue(SableCompat.CARRIER_HEIGHT);
    }
}
