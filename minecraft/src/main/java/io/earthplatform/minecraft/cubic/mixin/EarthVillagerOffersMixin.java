package io.earthplatform.minecraft.cubic.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import io.earthplatform.minecraft.cubic.earth.OwedMaps;
import java.util.ArrayList;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A villager who picks an explorer map while nobody knows yet where it leads keeps the place for it ({@link OwedMaps}). */
@Mixin(AbstractVillager.class)
abstract class EarthVillagerOffersMixin {
    @WrapOperation(method = "addOffersFromItemListings", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/npc/VillagerTrades$ItemListing;getOffer(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/util/RandomSource;)Lnet/minecraft/world/item/trading/MerchantOffer;"))
    private MerchantOffer earthplatform$oweMap(ItemListing listing, Entity trader, RandomSource random, Operation<MerchantOffer> original,
                                               @Local(argsOnly = true) MerchantOffers offers, @Local(ordinal = 1) LocalIntRef picked) {
        if (!((Object) this instanceof Villager villager)) return original.call(listing, trader, random);
        int before = OwedMaps.unsure(villager.level());
        MerchantOffer offer = original.call(listing, trader, random);
        if (offer == null && OwedMaps.unsure(villager.level()) != before) {
            var data = villager.getVillagerData();
            // It counts as picked, so nothing else takes its place.
            if (((OwedMaps.Owner) villager).earthplatform$owedMaps().owe(data.getProfession().name(), data.getLevel(), OwedMaps.trades(villager, data.getLevel()), listing, offers.size()))
                picked.set(picked.get() + 1);
        }
        return offer;
    }

    @Inject(method = "addOffersFromItemListings", at = @At("RETURN"))
    private void earthplatform$picked(MerchantOffers offers, ItemListing[] listings, int most, CallbackInfo done, @Local ArrayList<ItemListing> left) {
        if (!((Object) this instanceof Villager villager)) return;
        int level = villager.getVillagerData().getLevel();
        ((OwedMaps.Owner) villager).earthplatform$owedMaps().drawn(level, listings, () -> OwedMaps.trades(villager, level), left);
    }
}
