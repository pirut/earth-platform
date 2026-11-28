package io.earthplatform.minecraft.fabric.mixin;

import io.earthplatform.minecraft.cubic.play.client.SodiumOptions;
import java.util.List;
import me.jellysquid.mods.sodium.client.gui.options.OptionPage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds Earth settings after Sodium constructs its stock pages. */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.gui.SodiumOptionsGUI", remap = false)
abstract class SodiumOptionsGuiMixin {
    @Shadow private List<OptionPage> pages;
    @Inject(method = "<init>", at = @At("TAIL"), require = 0)
    private void earthplatform$addOptions(CallbackInfo ci) { SodiumOptions.addPage(pages); }
}
