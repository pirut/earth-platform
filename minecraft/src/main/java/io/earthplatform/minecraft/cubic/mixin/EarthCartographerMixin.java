package io.earthplatform.minecraft.cubic.mixin;

import io.earthplatform.minecraft.cubic.earth.OwedMaps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A villager's {@link OwedMaps}: saved, looked for ahead when somebody trades, and drawn once nobody does. */
@Mixin(Villager.class)
abstract class EarthCartographerMixin extends AbstractVillager implements OwedMaps.Owner {
    @Unique private OwedMaps earthplatform$owed;

    private EarthCartographerMixin(EntityType<? extends AbstractVillager> type, Level level) { super(type, level); }

    @Override public OwedMaps earthplatform$owedMaps() {
        if (earthplatform$owed == null) earthplatform$owed = new OwedMaps();
        return earthplatform$owed;
    }

    @Inject(method = "startTrading", at = @At("HEAD"))
    private void earthplatform$lookAhead(Player player, CallbackInfo callback) { earthplatform$owedMaps().lookAhead((Villager) (Object) this); }

    @Inject(method = "customServerAiStep", at = @At("TAIL"))
    private void earthplatform$drawOwedMaps(CallbackInfo callback) {
        if (earthplatform$owed != null && !earthplatform$owed.isEmpty() && tickCount % 40 == 0 && !isTrading()) earthplatform$owed.settle((Villager) (Object) this, random);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void earthplatform$saveOwedMaps(CompoundTag tag, CallbackInfo callback) { if (earthplatform$owed != null) earthplatform$owed.save(tag); }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void earthplatform$loadOwedMaps(CompoundTag tag, CallbackInfo callback) { if (tag.contains(OwedMaps.TAG)) earthplatform$owedMaps().load(tag); }
}
