package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The place a cartographer keeps for a map until it is known where it leads. */
class OwedMapsTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private enum Known { NOT_YET, NONE, FOUND }
    private int unsure;

    static MerchantOffer offer(String name) {
        ItemStack map = new ItemStack(Items.FILLED_MAP);
        map.set(DataComponents.ITEM_NAME, Component.literal(name));
        return new MerchantOffer(new ItemCost(Items.EMERALD), map, 1, 1, 0);
    }
    static List<String> names(MerchantOffers offers) { return offers.stream().map(o -> o.getResult().get(DataComponents.ITEM_NAME).getString()).toList(); }

    /** A trade that is a map to somewhere, or anything else if always found. */
    private final class Trade implements ItemListing {
        final String name;
        Known known;
        Trade(String name, Known known) { this.name = name; this.known = known; }
        @Override public MerchantOffer getOffer(net.minecraft.world.entity.Entity trader, RandomSource random) {
            if (known == Known.NOT_YET) unsure++;
            return known == Known.FOUND ? offer(name) : null;
        }
    }

    private void settle(OwedMaps owed, IntFunction<ItemListing[]> levels, MerchantOffers offers) { settle(owed, "cartographer", levels, offers); }
    private void settle(OwedMaps owed, String profession, IntFunction<ItemListing[]> levels, MerchantOffers offers) {
        owed.settle(profession, levels, trade -> trade.getOffer(null, null), () -> unsure, RandomSource.create(3), offers);
    }
    private static MerchantOffers offers(String... names) {
        MerchantOffers offers = new MerchantOffers();
        for (String name : names) offers.add(offer(name));
        return offers;
    }

    @Test void aMapIsDrawnInItsPlaceOnceItIsKnownWhereItLeads() {
        Trade compass = new Trade("compass", Known.FOUND), mansion = new Trade("mansion", Known.NOT_YET), trial = new Trade("trial", Known.FOUND);
        ItemListing[] third = {compass, mansion, trial};
        OwedMaps owed = new OwedMaps();
        assertTrue(owed.owe("cartographer", 3, third, mansion, 4));
        owed.drawn(3, third, () -> third, List.of(compass));
        MerchantOffers offers = offers("a", "b", "c", "d", "trial", "of a later level");
        for (int i = 0; i < 5; i++) settle(owed, level -> level == 3 ? third : null, offers);
        assertEquals(6, offers.size(), "nothing takes its place meanwhile");
        // The world is closed and opened again in between.
        CompoundTag saved = new CompoundTag();
        owed.save(saved);
        OwedMaps again = new OwedMaps();
        again.load(saved);
        assertFalse(again.isEmpty());
        mansion.known = Known.FOUND;
        settle(again, level -> level == 3 ? third : null, offers);
        assertEquals(List.of("a", "b", "c", "d", "mansion", "trial", "of a later level"), names(offers));
        assertTrue(again.isEmpty());
        settle(again, level -> third, offers);
        assertEquals(7, offers.size());
        CompoundTag none = new CompoundTag();
        again.save(none);
        assertTrue(none.isEmpty(), "a villager who owes nothing is saved as ever");
    }

    @Test void whereThereTrulyIsNoneAnotherTradeIsPickedAndNoneTwice() {
        for (int round = 0; round < 20; round++) {
            Trade a = new Trade("a", Known.FOUND), b = new Trade("b", Known.FOUND), one = new Trade("one", Known.NOT_YET), two = new Trade("two", Known.NOT_YET), three = new Trade("three", Known.NOT_YET);
            ItemListing[] all = {a, one, b, two, three};
            OwedMaps owed = new OwedMaps();
            owed.owe("cartographer", 2, all, one, 1);
            owed.owe("cartographer", 2, all, two, 1);
            owed.drawn(2, all, () -> all, new ArrayList<>(List.of(a, b, three)));
            MerchantOffers offers = offers("first");
            one.known = two.known = three.known = Known.NONE;
            settle(owed, level -> all, offers);
            assertEquals(List.of("a", "b", "first"), names(offers).stream().sorted().toList());
            assertTrue(owed.isEmpty());
        }
        // Another map that is not known either is waited for in its turn, and with nothing left there is nothing.
        Trade one = new Trade("one", Known.NONE), two = new Trade("two", Known.NOT_YET);
        ItemListing[] all = {one, two};
        OwedMaps owed = new OwedMaps();
        owed.owe("cartographer", 2, all, one, 0);
        owed.drawn(2, all, () -> all, List.of(two));
        MerchantOffers offers = new MerchantOffers();
        settle(owed, level -> all, offers);
        assertFalse(owed.isEmpty());
        two.known = Known.FOUND;
        settle(owed, level -> all, offers);
        assertEquals(List.of("two"), names(offers));
        assertTrue(owed.isEmpty());
    }

    /** A villager whose trades of a level are picked anew has those and no more. */
    @Test void aNewPickingOfALevelVoidsWhatWasOpenFromTheOldOne() {
        Trade map = new Trade("map", Known.NOT_YET), other = new Trade("other", Known.FOUND);
        ItemListing[] all = {map, other};
        OwedMaps owed = new OwedMaps();
        for (int level : new int[]{2, 3}) {
            owed.owe("cartographer", level, all, map, 0);
            owed.drawn(level, all, () -> all, List.of());
        }
        // Another mod gives it something of its own at that level, which is no new picking.
        owed.drawn(2, new ItemListing[]{other}, () -> all, List.of());
        CompoundTag before = new CompoundTag(), after = new CompoundTag();
        owed.save(before);
        assertEquals(2, before.getList(OwedMaps.TAG, 10).size());
        owed.drawn(2, all, () -> all, List.of());
        owed.save(after);
        assertEquals(1, after.getList(OwedMaps.TAG, 10).size());
        assertEquals(3, after.getList(OwedMaps.TAG, 10).getCompound(0).getInt("level"));
        map.known = Known.FOUND;
        MerchantOffers offers = offers("other");
        settle(owed, level -> level == 2 ? all : null, offers);
        assertEquals(List.of("other"), names(offers), "no extra trade");
    }

    /** A map that says where it leads, as vanilla's do. */
    private final class Map implements ItemListing, io.earthplatform.minecraft.cubic.mixin.EarthTreasureMapMixin {
        final Trade as;
        final net.minecraft.tags.TagKey<net.minecraft.world.level.levelgen.structure.Structure> to;
        Map(Trade as, net.minecraft.tags.TagKey<net.minecraft.world.level.levelgen.structure.Structure> to) { this.as = as; this.to = to; }
        @Override public MerchantOffer getOffer(net.minecraft.world.entity.Entity trader, RandomSource random) { return as.getOffer(trader, random); }
        @Override public net.minecraft.tags.TagKey<net.minecraft.world.level.levelgen.structure.Structure> earthplatform$destination() { return to; }
    }

    /** Mods add trades and put them in another order from one start of the game to the next. */
    @Test void aMapIsFoundAgainByWhereItLeads() {
        Trade known = new Trade("mansion", Known.NOT_YET);
        Map mansion = new Map(known, net.minecraft.tags.StructureTags.ON_WOODLAND_EXPLORER_MAPS);
        Map trial = new Map(new Trade("trial", Known.FOUND), net.minecraft.tags.StructureTags.ON_TRIAL_CHAMBERS_MAPS);
        Trade glass = new Trade("glass", Known.FOUND);
        ItemListing[] then = {glass, mansion, trial};
        OwedMaps owed = new OwedMaps();
        owed.owe("cartographer", 3, then, mansion, 1);
        owed.drawn(3, then, () -> then, List.of());
        known.known = Known.FOUND;
        for (ItemListing[] now : List.of(then, new ItemListing[]{mansion, glass, trial}, new ItemListing[]{glass, trial, glass, glass, mansion}, new ItemListing[]{glass, trial}, new ItemListing[]{})) {
            CompoundTag saved = new CompoundTag();
            owed.save(saved);
            OwedMaps loaded = new OwedMaps();
            loaded.load(saved);
            MerchantOffers offers = offers("a", "b");
            settle(loaded, level -> now, offers);
            assertEquals(List.of(now).contains(mansion) ? List.of("a", "mansion", "b") : List.of("a", "b"), names(offers));
            assertTrue(loaded.isEmpty());
        }
    }

    @Test void whatChangedMeanwhileOwesNothing() {
        Trade map = new Trade("map", Known.NOT_YET);
        ItemListing[] all = {map};
        assertFalse(new OwedMaps().owe("cartographer", 2, all, new Trade("not of the level", Known.NOT_YET), 0));
        assertFalse(new OwedMaps().owe("cartographer", 2, null, map, 0));
        for (String profession : List.of("cartographer", "farmer")) {
            OwedMaps owed = new OwedMaps();
            owed.owe("cartographer", 2, all, map, 0);
            owed.drawn(2, all, () -> all, List.of());
            MerchantOffers offers = new MerchantOffers();
            // Another job, or a mod taken out whose trades they were.
            settle(owed, profession, level -> profession.equals("farmer") ? all : null, offers);
            assertTrue(owed.isEmpty() && offers.isEmpty());
        }
    }
}
