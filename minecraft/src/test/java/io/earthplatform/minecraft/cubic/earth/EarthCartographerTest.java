package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.far.FakeViewer;
import io.earthplatform.minecraft.cubic.gen.VanillaData;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Vanilla's own villager, and who is answered, in the loaded game: these need its classes as the mod changes them. */
class EarthCartographerTest {
    private static VanillaData data;
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception {
        EarthShorelineTest.bootRegistries();
        data = VanillaData.get();
    }
    @AfterAll static void giveBack() { VanillaData.giveBack(); }

    private static final class Cartographer extends Villager {
        private ServerLevel level;
        private BlockPos at;
        private int merit;
        private Cartographer() { super(null, null); }
        @Override public Level level() { return level; }
        @Override public BlockPos blockPosition() { return at; }
        @Override public VillagerData getVillagerData() { return new VillagerData(VillagerType.PLAINS, VillagerProfession.CARTOGRAPHER, merit); }
        static Cartographer in(ServerLevel level, BlockPos at, long seed) {
            Cartographer made = FakeGame.make(Cartographer.class);
            made.level = level;
            made.at = at;
            made.merit = 3;
            made.offers = new MerchantOffers();
            FakeGame.set(Entity.class, "random", made, RandomSource.create(seed));
            return made;
        }
        void learn() { updateTrades(); }
        OwedMaps owed() { return ((OwedMaps.Owner) (Object) this).earthplatform$owedMaps(); }
        void settle() { owed().settle(this, getRandom()); }
        /** Runs what the mod adds to one of the villager's methods. The rest of them needs a whole game round it. */
        void hook(String name, Object... with) throws Exception {
            for (var method : Villager.class.getDeclaredMethods()) if (method.getName().contains(name)) {
                method.setAccessible(true);
                method.invoke(this, with);
                return;
            }
            throw new AssertionError("no " + name + " in Villager");
        }
        List<String> names() { return OwedMapsTest.names(offers); }
    }

    /** As a map to a mansion is made, but for what is drawn on it: by the level's own search. */
    private static final ItemListing MAP = (trader, random) -> {
        BlockPos found = ((ServerLevel) trader.level()).findNearestMapStructure(StructureTags.VILLAGE, trader.blockPosition(), 100, true);
        return found == null ? null : OwedMapsTest.offer("map");
    };
    private static ItemListing other(String name) { return (trader, random) -> OwedMapsTest.offer(name); }

    /** A map that vanilla would give up for good on a cold search is there a little later, whatever came first. */
    @Test void aCartographerKeepsThePlaceOfAMapUntilTheWorldKnows() throws Exception {
        GeoPoint home = new GeoPoint(51.05, -1.30);
        var trades = VillagerTrades.TRADES.get(VillagerProfession.CARTOGRAPHER);
        ItemListing[] vanilla = trades.get(3);
        Thread server = Thread.currentThread();
        trades.put(3, new ItemListing[]{other("a"), MAP, other("b")});
        try {
            int waited = 0;
            for (long seed = 0; seed < 6; seed++) {
                Path folder = save.resolve("world-" + seed);
                try (var country = new StructureSitesTest.Country(home, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, folder)) {
                    country.structures.serverThread(() -> Thread.currentThread() == server);
                    var level = FakeGame.level(data.registries, country.city);
                    var drawn = new StructureSitesTest.Drawn(country.city.grid(), home, 4000);
                    Cartographer villager = Cartographer.in(level, new BlockPos((int) drawn.x, 70, (int) drawn.z), seed);
                    villager.learn();
                    if (villager.owed().isEmpty()) { // a map it did not pick
                        assertEquals(List.of("a", "b"), villager.names().stream().sorted().toList());
                        continue;
                    }
                    waited++;
                    assertEquals(1, villager.names().size(), "and nothing else in the place of the map");
                    CompoundTag saved = new CompoundTag();
                    villager.hook("saveOwedMaps", saved, null);
                    MerchantOffers kept = villager.getOffers();
                    villager = Cartographer.in(level, villager.at, seed);
                    villager.setOffers(kept);
                    villager.hook("loadOwedMaps", saved, null);
                    assertFalse(villager.owed().isEmpty(), "saved with the villager");
                    for (int i = 0; i < 30; i++, Thread.sleep(20)) villager.settle();
                    assertEquals(1, villager.names().size(), "the map of the country is still missing");
                    drawn.save(folder);
                    for (long until = System.currentTimeMillis() + 30_000; !villager.owed().isEmpty() && System.currentTimeMillis() < until; Thread.sleep(20)) {
                        villager.tickCount++;
                        villager.hook("drawOwedMaps", (Object) null);
                    }
                    assertEquals(2, villager.names().size());
                    assertTrue(villager.names().contains("map"));
                }
            }
            assertTrue(waited > 0, "nobody picked the map");
            // A world without the rule searches at once, as ever, and a villager there owes nothing.
            Path folder = save.resolve("old");
            try (var country = new StructureSitesTest.Country(home, WorldCoverSource.GRASSLAND, false, CityEarthGenerator.Style.HORIZON_V3, folder)) {
                country.structures.serverThread(() -> true);
                var drawn = new StructureSitesTest.Drawn(country.city.grid(), home, 200);
                Cartographer villager = Cartographer.in(FakeGame.level(data.registries, country.city), new BlockPos((int) drawn.x, 70, (int) drawn.z), 1);
                villager.learn();
                assertEquals(2, villager.names().size());
                assertTrue(villager.owed().isEmpty());
            }
        } finally { trades.put(3, vanilla); }
    }

    /** A map to a monument: never asked about, so it is looked for once, at the level-up, as in vanilla. With its ground missing it is given up. */
    @Test void aMapTheRuleHasNoSayInIsAskedForOnceAndLeavesNothingOpen() throws Exception {
        GeoPoint home = new GeoPoint(51.05, -1.30);
        var trades = VillagerTrades.TRADES.get(VillagerProfession.CARTOGRAPHER);
        ItemListing[] vanilla = trades.get(3);
        Thread server = Thread.currentThread();
        for (var tag : List.of(StructureTags.ON_TRIAL_CHAMBERS_MAPS, StructureTags.VILLAGE)) {
            int[] searches = {0};
            trades.put(3, new ItemListing[]{(trader, random) -> {
                searches[0]++;
                BlockPos found = ((ServerLevel) trader.level()).findNearestMapStructure(tag, trader.blockPosition(), 100, true);
                return found == null ? null : OwedMapsTest.offer("map");
            }});
            // Its map never comes, so neither does the ground of a city world.
            try (var country = new StructureSitesTest.Country(home, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, save.resolve("once" + searches.hashCode()))) {
                country.structures.serverThread(() -> Thread.currentThread() == server);
                double[] at = country.city.grid().toBlock(home);
                Cartographer villager = Cartographer.in(FakeGame.level(data.registries, country.city), new BlockPos((int) at[0], 70, (int) at[1]), 1);
                villager.learn();
                assertEquals(1, searches[0]);
                assertEquals(List.of(), villager.names());
                assertEquals(tag != StructureTags.VILLAGE, villager.owed().isEmpty(), tag.toString());
                for (int i = 0; i < 200; i++) {
                    villager.tickCount++;
                    villager.hook("drawOwedMaps", (Object) null);
                }
                assertEquals(tag == StructureTags.VILLAGE ? 1 + 200/40 : 1, searches[0], tag.toString());
            } finally { trades.put(3, vanilla); }
        }
    }

    /** Vanilla's maps are known for what they are, or nothing would be looked for ahead of them. */
    @Test void vanillasMapsAreLookedForAhead() {
        long maps = 0;
        for (ItemListing[] level : VillagerTrades.TRADES.get(VillagerProfession.CARTOGRAPHER).values()) for (ItemListing trade : level)
            if (trade instanceof io.earthplatform.minecraft.cubic.mixin.EarthTreasureMapMixin map) { maps++; assertNotNull(map.earthplatform$destination()); }
        assertEquals(3, maps, "ocean monument, mansion and trial chamber");
    }

    /** Somebody opens the trades of a new cartographer: by the time of the third level it is known where the mansion is, or that there is none. */
    @Test void whoTradesHasTheMapsLookedForAhead() throws Exception {
        GeoPoint home = new GeoPoint(51.05, -1.30);
        Thread server = Thread.currentThread();
        try (var country = new StructureSitesTest.Country(home, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, save.resolve("ahead"))) {
            country.structures.serverThread(() -> Thread.currentThread() == server);
            var drawn = new StructureSitesTest.Drawn(country.city.grid(), home, 4000).save(save.resolve("ahead"));
            int x = (int) drawn.x, z = (int) drawn.z;
            var mansions = data.registries.registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE).getOrThrow(net.minecraft.world.level.levelgen.structure.BuiltinStructures.WOODLAND_MANSION);
            Cartographer villager = Cartographer.in(FakeGame.level(data.registries, country.city), new BlockPos(x, 70, z), 1);
            villager.merit = 1;
            villager.hook("lookAhead", null, null);
            var ahead = OwedMaps.class.getDeclaredField("ahead");
            ahead.setAccessible(true);
            for (long until = System.currentTimeMillis() + 60_000; ((java.util.concurrent.atomic.AtomicBoolean) ahead.get(villager.owed())).get() && System.currentTimeMillis() < until;) Thread.sleep(20);
            assertTrue(country.city.search(s -> s == mansions, x, z, 100).complete(), "known at the first question on the server's thread");
        }
    }

    /** An answer that comes when its place is gone, or the player is elsewhere, is no answer. */
    @Test void anAnswerGoesOnlyToWhoIsStillWhereItWasLookedFor() throws Exception {
        try (var country = new StructureSitesTest.Country(new GeoPoint(51.05, -1.30), WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, save.resolve("there"))) {
            var overworld = FakeGame.level(data.registries, country.city);
            var nether = FakeGame.level(data.registries, null);
            var cubes = CubicLevel.of(overworld);
            FakeViewer player = FakeViewer.at(0, 0, false), respawned = FakeViewer.at(0, 0, false);
            Map<UUID, Object> online = new HashMap<>();
            DedicatedServer server = FakeGame.make(DedicatedServer.class);
            var list = FakeGame.make(DedicatedPlayerList.class);
            FakeGame.set(PlayerList.class, "playersByUUID", list, online);
            FakeGame.set(MinecraftServer.class, "playerList", server, list);
            FakeGame.set(MinecraftServer.class, "running", server, true);
            FakeGame.set(Entity.class, "level", player, overworld);
            online.put(player.getUUID(), player);
            assertTrue(StructureSearch.there(server, player, overworld, cubes));
            assertTrue(StructureSearch.there(server, null, overworld, cubes), "the console");

            FakeGame.set(Entity.class, "level", player, nether);
            assertFalse(StructureSearch.there(server, player, overworld, cubes), "in the Nether");
            assertTrue(StructureSearch.there(server, null, overworld, cubes));
            FakeGame.set(Entity.class, "level", player, overworld);
            online.put(player.getUUID(), respawned);
            assertFalse(StructureSearch.there(server, player, overworld, cubes), "died and came back");
            online.clear();
            assertFalse(StructureSearch.there(server, player, overworld, cubes), "left");
            online.put(player.getUUID(), player);
            FakeGame.set(net.minecraft.server.level.ServerPlayer.class, "disconnected", player, true);
            assertFalse(StructureSearch.there(server, player, overworld, cubes), "leaving");
            FakeGame.set(net.minecraft.server.level.ServerPlayer.class, "disconnected", player, false);
            assertTrue(StructureSearch.there(server, player, overworld, cubes));

            for (var now : new io.earthplatform.minecraft.cubic.CubeWorld[]{null, FakeGame.cubes(country.city)}) {
                ((CubicLevel) overworld).earthplatform$setCubes(now);
                assertFalse(StructureSearch.there(server, player, overworld, cubes), "closed, or opened anew");
                assertFalse(StructureSearch.there(server, null, overworld, cubes));
            }
            ((CubicLevel) overworld).earthplatform$setCubes(cubes);
            FakeGame.set(MinecraftServer.class, "running", server, false);
            assertFalse(StructureSearch.there(server, player, overworld, cubes), "stopping");
        }
    }
}
