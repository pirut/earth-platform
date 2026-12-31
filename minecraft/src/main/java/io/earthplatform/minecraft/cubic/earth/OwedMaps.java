package io.earthplatform.minecraft.cubic.earth;

import com.mojang.logging.LogUtils;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.mixin.EarthTreasureMapMixin;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import javax.annotation.Nullable;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

/**
 * The explorer maps a villager still has to draw. A cartographer picks two trades of a level once and keeps them. In an
 * Earth that keeps mansions clear of real places, where the nearest one is can be unknown just then, and vanilla would take
 * that for none and give another trade in its stead for good. So the place in the list is kept until it is known: then the
 * map is drawn, or, if there truly is none, another trade of the level is picked as vanilla does. Saved with the villager.
 */
public final class OwedMaps {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final String TAG = "earthplatform_owed_maps";

    /** A villager, who has these. */
    public interface Owner { OwedMaps earthplatform$owedMaps(); }

    /** The trades of one level as they were picked: by their place in the level's list, those not picked and those still open. */
    private static final class Draw {
        final String profession;
        final int level;
        final List<Integer> left = new ArrayList<>();
        final List<Open> open = new ArrayList<>();
        Draw(String profession, int level) { this.profession = profession; this.level = level; }
    }
    /** @param at where in the villager's offers it goes */
    private record Open(int listing, int at) {}

    private final List<Draw> draws = new ArrayList<>();
    @Nullable private Draw drawing;
    private final AtomicBoolean ahead = new AtomicBoolean();

    public boolean isEmpty() { return draws.isEmpty(); }

    /**
     * Keeps a place for a trade that could not be made yet.
     *
     * @param all the trades of the villager's level
     * @return false if the trade is none of them, so that it cannot be found again
     */
    public boolean owe(String profession, int level, @Nullable ItemListing[] all, ItemListing listing, int offers) {
        int index = indexOf(all, listing);
        if (index < 0) return false;
        if (drawing == null) drawing = new Draw(profession, level);
        drawing.open.add(new Open(index, offers + drawing.open.size()));
        return true;
    }

    /** Ends the picking of a level's trades. */
    public void drawn(java.util.function.Supplier<ItemListing[]> trades, List<ItemListing> left) {
        Draw draw = drawing;
        drawing = null;
        if (draw == null) return;
        ItemListing[] all = trades.get();
        for (ItemListing listing : left) {
            int index = indexOf(all, listing);
            if (index >= 0) draw.left.add(index);
        }
        draws.removeIf(old -> old.level == draw.level);
        draws.add(draw);
    }

    private static int indexOf(@Nullable ItemListing[] all, ItemListing listing) {
        if (all != null) for (int i = 0; i < all.length; i++) if (all[i] == listing) return i;
        return -1;
    }

    /**
     * Makes the trades that can be made by now.
     *
     * @param levels the trades of each level for the profession
     * @param ask makes a trade, or null
     * @param unsure changes whenever one is null for want of data ({@link CityEarthGenerator#unsureSearches})
     */
    void settle(String profession, IntFunction<ItemListing[]> levels, Function<ItemListing, MerchantOffer> ask, IntSupplier unsure,
                RandomSource random, MerchantOffers offers) {
        draws.removeIf(draw -> !draw.profession.equals(profession));
        for (Draw draw : List.copyOf(draws)) {
            ItemListing[] all = levels.apply(draw.level);
            for (Open open : List.copyOf(draw.open)) {
                draw.open.remove(open);
                Integer next = open.listing;
                while (next != null) {
                    if (all != null && next < all.length) {
                        int before = unsure.getAsInt();
                        MerchantOffer offer = ask.apply(all[next]);
                        if (offer != null) {
                            offers.add(Math.min(open.at, offers.size()), offer);
                            break;
                        }
                        if (unsure.getAsInt() != before) {
                            draw.open.add(new Open(next, open.at));
                            break;
                        }
                    }
                    next = draw.left.isEmpty() ? null : draw.left.remove(random.nextInt(draw.left.size()));
                }
            }
            if (draw.open.isEmpty()) draws.remove(draw);
        }
    }

    public void save(CompoundTag villager) {
        if (draws.isEmpty()) return;
        ListTag list = new ListTag();
        for (Draw draw : draws) {
            CompoundTag tag = new CompoundTag();
            tag.putString("profession", draw.profession);
            tag.putInt("level", draw.level);
            tag.putIntArray("left", draw.left);
            tag.putIntArray("open", draw.open.stream().flatMap(open -> java.util.stream.Stream.of(open.listing, open.at)).toList());
            list.add(tag);
        }
        villager.put(TAG, list);
    }

    public void load(CompoundTag villager) {
        draws.clear();
        for (Tag saved : villager.getList(TAG, Tag.TAG_COMPOUND)) {
            CompoundTag tag = (CompoundTag) saved;
            Draw draw = new Draw(tag.getString("profession"), tag.getInt("level"));
            for (int index : tag.getIntArray("left")) if (index >= 0) draw.left.add(index);
            int[] open = tag.getIntArray("open");
            for (int i = 0; i + 1 < open.length; i += 2) if (open[i] >= 0 && open[i + 1] >= 0) draw.open.add(new Open(open[i], open[i + 1]));
            if (!draw.open.isEmpty()) draws.add(draw);
        }
    }

    @Nullable private static CityEarthGenerator city(Level level) {
        return !level.isClientSide && CubicLevel.of(level) instanceof ServerCubeWorld cubes && cubes.generator() instanceof CityEarthGenerator city
                && city.keepsStructuresClear() ? city : null;
    }

    /** How often a search in a level found nothing for want of data, or 0 for ever where none does. */
    public static int unsure(Level level) {
        CityEarthGenerator city = city(level);
        return city == null ? 0 : city.unsureSearches();
    }

    /** The trades of a level of a villager's profession, as the villager looks them up. */
    @Nullable public static ItemListing[] trades(Villager villager, int level) {
        var profession = villager.getVillagerData().getProfession();
        var table = villager.level().enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE) ? VillagerTrades.EXPERIMENTAL_TRADES.get(profession) : null;
        if (table == null) table = VillagerTrades.TRADES.get(profession);
        return table == null ? null : table.get(level);
    }

    /** Makes what a villager owes, as far as it is known. */
    public void settle(Villager villager, RandomSource random) {
        if (city(villager.level()) == null) return;
        settle(villager.getVillagerData().getProfession().name(), level -> trades(villager, level), listing -> listing.getOffer(villager, random),
                () -> unsure(villager.level()), random, villager.getOffers());
    }

    /** Looks beside the game for what the maps of a villager's later levels lead to, so that most are known when they are drawn. */
    public void lookAhead(Villager villager) {
        CityEarthGenerator city = city(villager.level());
        if (city == null) return;
        List<EarthTreasureMapMixin> maps = new ArrayList<>();
        for (int level = villager.getVillagerData().getLevel() + 1; level <= 5; level++) {
            ItemListing[] trades = trades(villager, level);
            if (trades != null) for (ItemListing trade : trades) if (trade instanceof EarthTreasureMapMixin map) maps.add(map);
        }
        if (maps.isEmpty() || !ahead.compareAndSet(false, true)) return;
        var structures = villager.level().registryAccess().registryOrThrow(Registries.STRUCTURE);
        BlockPos at = villager.blockPosition();
        try {
            Util.ioPool().execute(() -> {
                try {
                    for (EarthTreasureMapMixin map : maps)
                        city.search(s -> structures.wrapAsHolder(s).is(map.earthplatform$destination()), at.getX(), at.getZ(), 100);
                } catch (RuntimeException | LinkageError failure) {
                    LOGGER.warn("Cubic world: could not look ahead for a cartographer's maps", failure);
                } finally { ahead.set(false); }
            });
        } catch (java.util.concurrent.RejectedExecutionException closing) { ahead.set(false); }
    }
}
