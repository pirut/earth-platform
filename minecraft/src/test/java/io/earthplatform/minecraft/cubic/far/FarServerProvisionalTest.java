package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Columns made with a guessed input, and remakes that fail for missing data. */
class FarServerProvisionalTest {
    private static Registry<Biome> biomes;
    private static Holder<Biome> plains;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
        plains = biomes.getHolderOrThrow(Biomes.PLAINS);
    }

    private enum Data { THERE, GUESSED, DOWN, BROKEN }

    /** One section of ground, grass where the data is there and stone where it is guessed. */
    private static final class Land implements CubeGenerator {
        volatile Data data = Data.THERE;
        volatile boolean ready;
        /** Whether missing data is behind another failure. */
        volatile boolean wrapped;
        /** What the ground is where it is guessed. */
        volatile Block guess = Blocks.STONE;
        /** What the ground really is. */
        volatile Block real = Blocks.GRASS_BLOCK;
        /** If set, the next column is held up while its print is taken, until {@link #print} is let go. */
        final AtomicReference<CountDownLatch> print = new AtomicReference<>();
        final CountDownLatch printing = new CountDownLatch(1);
        final AtomicInteger made = new AtomicInteger(), asked = new AtomicInteger();
        /** The column X of each column made, in turn. */
        final Queue<Integer> order = new ConcurrentLinkedQueue<>();
        @Override public String id() { return "provisional-test"; }
        @Override public LevelChunkSection generate(int cubeX, int cubeY, int cubeZ) { return section(); }
        @Override public int surfaceY(int x, int z) { return 63; }
        @Override public int seaLevel() { return 0; }
        @Override public boolean farDataReady(int level, int x, int z) {
            asked.incrementAndGet();
            return ready;
        }
        @Override public void farColumn(int level, int columnX, int columnZ, FarColumn out) {
            made.incrementAndGet();
            order.add(columnX);
            Block block = guess; // once: it changes under the workers
            Data now = data;
            if (now == Data.DOWN) {
                var none = new MissingTerrainException("no data");
                throw wrapped ? new java.util.concurrent.CompletionException(none) : none;
            }
            if (now == Data.BROKEN) throw new IllegalStateException("broken");
            out.provisional = now == Data.GUESSED;
            out.bottom = 0;
            CountDownLatch held = print.getAndSet(null);
            LevelChunkSection section = held == null ? section() : slowToPrint(printing, held);
            for (int y = 0; y < 8; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                section.setBlockState(x, y, z, (out.provisional ? block : real).defaultBlockState(), false);
            section.recalcBlockCounts();
            out.sections.add(section);
        }
    }

    private static LevelChunkSection section() {
        return new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES),
                new PalettedContainer<>(biomes.asHolderIdMap(), plains, PalettedContainer.Strategy.SECTION_BIOMES));
    }

    /** A section whose first look by {@link FarPrints} says so and waits. */
    private static LevelChunkSection slowToPrint(CountDownLatch printing, CountDownLatch held) {
        LevelChunkSection plain = section();
        return new LevelChunkSection(plain.getStates(), plain.getBiomes()) {
            @Override public boolean hasOnlyAir() {
                if (printing.getCount() > 0 && StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> frame.getClassName().equals(FarPrints.class.getName())))) {
                    printing.countDown();
                    try { assertTrue(held.await(60, TimeUnit.SECONDS)); }
                    catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
                }
                return super.hasOnlyAir();
            }
        };
    }

    private static final long KEY = Far.key(3, 0, 0), OTHER = Far.key(3, 1, 0);

    private static final class World implements AutoCloseable {
        final Land land = new Land();
        final CubeStorage storage;
        final CubeCodec codec = new CubeCodec(biomes);
        final FarServer server;
        final List<FakeViewer> players = new ArrayList<>();

        World(Path directory) throws Exception {
            storage = new CubeStorage(directory.resolve("cubes"));
            server = new FarServer(land, storage, codec, biomes);
            server.settle();
        }

        @Override public void close() throws Exception { server.close(); storage.close(); }

        FakeViewer join() {
            FakeViewer player = FakeViewer.at(0, 0, true);
            players.add(player);
            return player;
        }

        /** Server ticks, each once all the workers were given is done. */
        void tick(int ticks) throws Exception {
            for (int i = 0; i < ticks; i++) {
                FakeViewer.settle(server);
                server.tick(new ArrayList<>(players));
            }
        }

        /** Asks, and waits for it to arrive. */
        List<CubePayloads.FarColumnData> ask(FakeViewer player, long... keys) throws Exception {
            server.request(player, keys);
            tick(2);
            return columns(player);
        }

        /** A saved gold cube on the ground under the test column, and word of it. */
        void build() throws Exception { save(Blocks.GOLD_BLOCK); }

        void save(Block block) throws Exception {
            LevelChunkSection cube = section();
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                cube.setBlockState(x, y, z, block.defaultBlockState(), false);
            cube.recalcBlockCounts();
            var tag = codec.writeGenerated(0, 4, 0, cube, List.of());
            tag.remove(CubeCodec.UNTOUCHED);
            storage.put(CubeKey.pack(0, 4, 0), tag);
            server.edited(0, 0);
        }
    }

    private static Object field(Object of, String name) throws Exception {
        Field field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    private static List<CubePayloads.FarColumnData> columns(FakeViewer player) {
        List<CubePayloads.FarColumnData> columns = new ArrayList<>();
        for (var payload : player.take()) if (payload instanceof CubePayloads.FarColumnData column) columns.add(column);
        return columns;
    }

    private static boolean has(CubePayloads.FarColumnData column, Block block) throws Exception {
        for (byte[] bytes : column.sections()) {
            if (bytes.length == 0) continue;
            LevelChunkSection section = CubeCodec.readSection(bytes, biomes);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                if (section.getBlockState(x, y, z).is(block)) return true;
        }
        return false;
    }

    private static CubePayloads.FarColumnData only(List<CubePayloads.FarColumnData> columns) {
        assertEquals(1, columns.size(), "columns sent");
        return columns.get(0);
    }

    @Test void aProvisionalColumnIsSentAndKeptNowhere(@TempDir Path directory) throws Exception {
        long real = OTHER;
        try (World world = new World(directory)) {
            FarStore store = new FarStore(directory.resolve("kept"), "test", 0, message -> {});
            store.flush();
            Field field = FarServer.class.getDeclaredField("store");
            field.setAccessible(true);
            field.set(world.server, store); // development builds keep none on disk; this one does, to show what would be
            FakeViewer player = world.join();
            world.ask(player, real);
            world.land.data = Data.GUESSED;
            assertTrue(has(only(world.ask(player, KEY)), Blocks.STONE));
            assertTrue(world.server.cache.containsKey(real), "precondition: a real column is kept");
            assertFalse(world.server.cache.containsKey(KEY));
            assertEquals(0, ((AtomicInteger) field(world.server, "failures")).get());
        }
        FarStore again = new FarStore(directory.resolve("kept"), "test", 0, message -> {});
        again.flush();
        try {
            assertNotNull(again.get(real), "precondition: a real column is on disk");
            assertNull(again.get(KEY));
        } finally { again.close(); }
    }

    @Test void itIsMadeAgainOnceTheDataIsThereAndSentOnceToEveryHolder(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer near = world.join(), far = world.join();
            only(world.ask(near, KEY));
            only(world.ask(far, KEY));
            int made = world.land.made.get();
            world.tick(300);
            assertEquals(made, world.land.made.get(), "not ready, so not made");
            world.land.ready = true;
            world.tick(300);
            assertTrue(world.land.made.get() > made, "made again");
            assertTrue(columns(near).isEmpty(), "provisional again and the same: not sent");
            world.land.data = Data.THERE;
            world.tick(900);
            for (FakeViewer player : world.players) assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
            made = world.land.made.get();
            world.tick(900);
            assertEquals(made, world.land.made.get(), "no longer followed");
        }
    }

    @Test void oneThatStaysProvisionalIsGivenUpOnInTheEnd(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            world.land.ready = true;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            int made = world.land.made.get();
            world.tick(1000);
            int early = world.land.made.get() - made;
            assertTrue(early >= 2 && early <= 4, early + " remakes in the first 1,000 ticks: each waits twice as long");
            world.tick(40_000);
            made = world.land.made.get();
            int asked = world.land.asked.get();
            world.tick(20_000);
            assertEquals(made, world.land.made.get());
            assertEquals(asked, world.land.asked.get());
        }
    }

    @Test void anEditShowsOnAProvisionalColumnForBothPlayersWhoHoldIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer first = world.join(), second = world.join();
            world.land.data = Data.GUESSED;
            only(world.ask(first, KEY));
            only(world.ask(second, KEY));
            world.build();
            world.tick(3);
            for (FakeViewer player : world.players) assertTrue(has(only(columns(player)), Blocks.GOLD_BLOCK));
        }
    }

    /** The second player's guess already shows the build; the first holds the column from before it. */
    @Test void anotherPlayersGuessNeverStandsForWhatTheFirstWasSent(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer first = world.join(), second = world.join();
            world.land.data = Data.GUESSED;
            only(world.ask(first, KEY));
            LevelChunkSection cube = section();
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                cube.setBlockState(x, y, z, Blocks.GOLD_BLOCK.defaultBlockState(), false);
            cube.recalcBlockCounts();
            var tag = world.codec.writeGenerated(0, 4, 0, cube, List.of());
            tag.remove(CubeCodec.UNTOUCHED);
            world.storage.put(CubeKey.pack(0, 4, 0), tag);
            world.server.cache.clear();
            assertTrue(has(only(world.ask(second, KEY)), Blocks.GOLD_BLOCK));
            world.server.edited(0, 0);
            world.tick(3);
            assertTrue(has(only(columns(first)), Blocks.GOLD_BLOCK), "the first has not seen it");
            assertTrue(columns(second).isEmpty(), "the second has");
        }
    }

    @Test void onlyWhatIsOrWasProvisionalIsFollowed(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join(), waiting = world.join();
            waiting.writable(false);
            world.land.ready = true;
            only(world.ask(player, KEY));
            world.server.request(waiting, new long[] {KEY});
            world.server.edited(0, 0);
            int made = world.land.made.get();
            world.tick(1000);
            assertTrue(world.land.made.get() - made <= 2, (world.land.made.get() - made) + " makes");
            assertEquals(0, world.server.guesses.size());
        }
    }

    @Test void theRealColumnAfterAProvisionalOneIsNeverTakenAsUnchanged(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer first = world.join();
            only(world.ask(first, KEY));
            // An edit while it is held leaves the print of how it looks.
            world.server.edited(0, 0);
            world.tick(3);
            first.move(1_000_000, 0);
            world.tick(200);
            first.take();
            world.server.cache.clear();
            world.land.data = Data.GUESSED;
            FakeViewer second = world.join();
            only(world.ask(second, KEY));
            world.land.data = Data.THERE;
            // An edit that changes nothing from afar remakes it: it comes out as the first player had it.
            world.server.edited(0, 0);
            world.tick(3);
            assertTrue(has(only(columns(second)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void aRemakeWaitsForTheConnectionAndNeverGoesAfterWhatReplacedIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            only(world.ask(player, OTHER));
            player.writable(false);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            assertTrue(columns(player).isEmpty());
            // An edit while the remake waits: the build goes out, and the remake from before it never does.
            world.land.ready = false;
            world.build();
            world.tick(3);
            player.writable(true);
            world.tick(3);
            List<CubePayloads.FarColumnData> got = columns(player);
            assertEquals(2, got.size());
            assertTrue(got.get(0).key() == KEY && has(got.get(0), Blocks.GOLD_BLOCK), "the edit first");
            assertEquals(OTHER, got.get(1).key(), "then the remake still good");
            world.tick(3);
            assertTrue(columns(player).isEmpty());
        }
    }

    /** The edit's own remake finds no data, so nothing replaces the one waiting. */
    @Test void aRemakeFromBeforeAnEditNeverGoes(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.writable(false);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            world.land.data = Data.DOWN;
            world.build();
            world.tick(3);
            player.writable(true);
            world.tick(3);
            assertTrue(columns(player).isEmpty());
            world.land.data = Data.THERE;
            world.tick(600);
            assertTrue(has(only(columns(player)), Blocks.GOLD_BLOCK));
        }
    }

    @Test void aRemakeNeverGoesAfterTheSameColumnSentFromMemory(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join(), other = world.join();
            only(world.ask(player, KEY));
            player.writable(false);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            only(world.ask(other, KEY));
            world.server.request(player, new long[] {KEY});
            player.writable(true);
            world.tick(3);
            only(columns(player));
        }
    }

    @Test void oneAZoomedViewLookedAtIsStillFollowedPastWhereItsLevelReaches(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            long zoomed = Far.key(3, 500, 0);
            assertTrue(!Far.near(zoomed, 0, 0) && Far.inReach(zoomed, 0, 0), "precondition");
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, zoomed));
            world.tick(2000);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(200);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void aPlayerBackWithinTheMinuteStillGetsIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.move(1_000_000, 0);
            world.tick(600);
            player.move(0, 0);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(400);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
            // Gone for good, it is forgotten.
            world.land.data = Data.GUESSED;
            world.server.cache.clear();
            only(world.ask(player, OTHER));
            world.land.ready = false;
            player.move(1_000_000, 0);
            world.tick(2500);
            assertEquals(0, world.server.guesses.size());
        }
    }

    @Test void pastTheCapTheFarthestFromEveryPlayerGo(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.server.guesses.most = 64;
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            long[] keys = new long[96];
            for (int i = 0; i < keys.length; i++) keys[i] = Far.key(3, i, 0);
            // The farther two thirds fill it, then the nearest come.
            world.ask(player, java.util.Arrays.copyOfRange(keys, 32, 96));
            assertTrue(world.server.guesses.follows(keys[95]), "precondition");
            world.ask(player, java.util.Arrays.copyOfRange(keys, 0, 32));
            assertTrue(world.server.guesses.size() <= 64);
            assertTrue(world.server.guesses.follows(keys[0]), "the nearest is kept");
            assertFalse(world.server.guesses.follows(keys[95]), "the farthest is not");
        }
    }

    private static long[] row(int count) {
        long[] keys = new long[count];
        for (int i = 0; i < count; i++) keys[i] = Far.key(3, count - 1 - i, 0); // farthest first
        return keys;
    }

    @Test void theNearestAreRemadeFirstAndOnlyACoupleWhileColumnsAskedForWait(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            world.ask(player, row(90));
            world.land.data = Data.THERE;
            world.land.order.clear();
            world.land.ready = true;
            var waiting = (AtomicInteger) field(world.server, "waitingColumns");
            waiting.incrementAndGet();
            while (world.land.order.isEmpty()) {
                world.tick(1);
                FakeViewer.settle(world.server);
            }
            assertEquals(2, world.land.order.size());
            waiting.decrementAndGet();
            world.tick(1);
            FakeViewer.settle(world.server);
            List<Integer> made = new ArrayList<>(world.land.order);
            assertTrue(made.size() > 2 && made.size() <= 2 + FarServer.WORKERS, "made: " + made);
            assertTrue(made.stream().allMatch(x -> x < made.size() + 2), "made first: " + made);
        }
    }

    @Test void thousandsAreAllRemadeSoonAndAskedAboutAHundredATick(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            long[] keys = new long[3400];
            for (int i = 0; i < keys.length; i++) keys[i] = Far.key(3, i % 59 - 29, i / 59 - 29);
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            var got = new LongOpenHashSet();
            for (int from = 0; from < keys.length; from += 500)
                world.server.request(player, java.util.Arrays.copyOfRange(keys, from, Math.min(keys.length, from + 500)));
            for (int i = 0; got.size() < keys.length && i < 2000; i++) {
                world.tick(1);
                for (var column : columns(player)) got.add(column.key());
            }
            assertEquals(keys.length, got.size());
            world.land.data = Data.THERE;
            world.land.ready = true;
            got.clear();
            for (int i = 0; got.size() < keys.length && i < keys.length / FarServer.WORKERS + 400; i++) {
                int asked = world.land.asked.get();
                world.tick(1);
                assertTrue(world.land.asked.get() - asked <= FarGuesses.ASKED);
                for (var column : columns(player)) got.add(column.key());
            }
            assertEquals(keys.length, got.size(), "all remade and sent");
        }
    }

    @Test void aRefusedJobIsGivenBack(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            FakeViewer.pools(world.server).get(0).shutdown();
            world.land.ready = true;
            for (int i = 0; i < 300; i++) world.server.tick(new ArrayList<>(world.players));
            assertEquals(0, ((AtomicInteger) field(world.server, "remaking")).get());
            assertEquals(1, world.server.guesses.size(), "still followed");
        }
    }

    @Test void anEditWhoseRemakeHasNoDataIsTriedAgainEverMoreSlowly(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            world.land.data = Data.DOWN;
            int made = world.land.made.get();
            world.build();
            world.tick(1000);
            int tries = world.land.made.get() - made;
            assertTrue(tries >= 3 && tries <= 5, tries + " tries in 1,000 ticks");
            assertTrue(columns(player).isEmpty());
            world.land.data = Data.THERE;
            world.tick(1800);
            assertTrue(has(only(columns(player)), Blocks.GOLD_BLOCK));
            // Given up on once nobody holds it.
            world.land.data = Data.DOWN;
            world.server.edited(0, 0);
            world.tick(2);
            player.move(1_000_000, 0);
            world.tick(400);
            made = world.land.made.get();
            world.tick(3000);
            assertEquals(made, world.land.made.get());
        }
    }

    @Test void anEditWhoseRemakeHasWrappedMissingDataIsTriedAgain(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            world.land.data = Data.DOWN;
            world.land.wrapped = true;
            world.build();
            world.tick(1000);
            assertTrue(columns(player).isEmpty());
            world.land.data = Data.THERE;
            world.tick(1800);
            assertTrue(has(only(columns(player)), Blocks.GOLD_BLOCK));
        }
    }

    private static Object session(World world, FakeViewer player) throws Exception {
        return ((Map<?, ?>) field(world.server, "sessions")).get(player.getUUID());
    }

    /** Lets go of the columns kept in memory as room running short would: their ground has not changed. */
    private static void evict(World world) throws Exception {
        for (Object stripe : (Object[]) field(world.server.cache, "stripes")) {
            Field bytes = stripe.getClass().getDeclaredField("bytes");
            bytes.setAccessible(true);
            synchronized (stripe) { // as the cache does: the workers put columns in
                Map<?, ?> columns = (Map<?, ?>) field(stripe, "columns");
                for (Object column : columns.values()) {
                    Field charged = column.getClass().getDeclaredField("charged");
                    charged.setAccessible(true);
                    charged.setInt(column, 0);
                }
                columns.clear();
                bytes.setLong(stripe, 0);
            }
        }
    }

    /** A player who holds a guess and whose connection takes nothing for now. */
    private static FakeViewer stalledHolder(World world) throws Exception {
        world.land.data = Data.GUESSED;
        FakeViewer player = world.join();
        only(world.ask(player, KEY));
        player.writable(false);
        return player;
    }

    @Test void anEditUndoneWhileItWaitsDoesNotGoOutAfterAll(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.build();
            world.tick(3);
            world.save(Blocks.AIR);
            world.tick(3);
            player.writable(true);
            world.tick(3);
            for (var column : columns(player)) assertFalse(has(column, Blocks.GOLD_BLOCK), "the build is gone");
        }
    }

    @Test void aGuessThatCameBackToWhatIsHeldDropsTheOneWaiting(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer stalled = world.join(), other = world.join();
            only(world.ask(stalled, KEY));
            only(world.ask(other, KEY));
            stalled.writable(false);
            world.land.guess = Blocks.DIRT;
            world.land.ready = true;
            world.tick(300);
            assertTrue(has(only(columns(other)), Blocks.DIRT), "precondition");
            world.land.guess = Blocks.STONE;
            world.tick(600);
            assertTrue(has(only(columns(other)), Blocks.STONE), "precondition");
            world.land.ready = false;
            stalled.writable(true);
            world.tick(3);
            assertTrue(columns(stalled).isEmpty(), "it has the stone, and the dirt is old");
        }
    }

    @Test void aGuessNeverReplacesARealColumnStillToBeSent(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer stalled = world.join(), other = world.join();
            only(world.ask(stalled, KEY));
            only(world.ask(other, KEY));
            stalled.writable(false);
            world.land.data = Data.THERE;
            world.server.request(stalled, new long[] {KEY});
            world.tick(2);
            evict(world);
            world.land.data = Data.GUESSED;
            world.land.guess = Blocks.DIRT;
            world.land.ready = true;
            world.tick(150);
            assertTrue(has(only(columns(other)), Blocks.DIRT), "precondition: made again with a guess");
            stalled.writable(true);
            world.tick(3);
            assertTrue(has(only(columns(stalled)), Blocks.GRASS_BLOCK));
        }
    }

    /** The client asks again, and a remake of real ground ends before that request's make, which only guessed. */
    @Test void theOutboxSendsTheRemakeThatPassedTheMakeItWaitedFor(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            var remake = FarServer.class.getDeclaredMethod("remake", long.class);
            remake.setAccessible(true);
            remake.invoke(world.server, KEY);
            FakeViewer.settle(world.server);
            evict(world);
            world.land.data = Data.GUESSED;
            world.server.request(player, new long[] {KEY});
            world.tick(2);
            player.writable(true);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void anEditAfterARealColumnSentToOneWhoHadLeftArrives(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.move(1_000_000, 0);
            world.tick(400); // swept from what it was sent
            player.move(0, 0);
            world.land.data = Data.THERE;
            world.land.ready = true;
            List<CubePayloads.FarColumnData> real = new ArrayList<>();
            for (int i = 0; real.isEmpty() && i < 400; i++) {
                world.tick(1);
                real = columns(player);
            }
            assertTrue(has(only(real), Blocks.GRASS_BLOCK), "precondition");
            assertEquals(0, world.server.guesses.size(), "real and held by nobody as a guess: no longer followed, at once");
            world.build();
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GOLD_BLOCK));
        }
    }

    /** A make begun before an edit can end after it and hand over the column the cache has, made since. */
    @Test void aLateResultDoesNotAgeTheColumnItShares(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            Object session = session(world, player);
            Object waiting = ((Map<?, ?>) field(session, "later")).get(KEY);
            assertNotNull(waiting, "precondition");
            var constructor = Class.forName(FarServer.class.getName() + "$Made").getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            @SuppressWarnings("unchecked") Queue<Object> made = (Queue<Object>) field(world.server, "made");
            made.add(constructor.newInstance(session, -1L, waiting, world.server.cache.epoch(KEY) - 1, false));
            player.writable(true);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void aGuessSentFromNearIsStillFollowedWhileInReach(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.move(-64_000, 0);
            assertTrue(!Far.near(KEY, -64_000, 0) && Far.inReach(KEY, -64_000, 0), "precondition");
            world.tick(2000);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(200);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void makesThatFailDoNotUseUpItsTries(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            world.land.data = Data.DOWN;
            world.land.ready = true;
            int made = world.land.made.get();
            world.tick(60_000);
            int failed = world.land.made.get() - made;
            assertTrue(failed > FarGuesses.TRIES && failed < 25, failed + " makes: bounded, and still coming");
            world.land.data = Data.THERE;
            world.tick(FarGuesses.LONGEST_WAIT + 300);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void dataGoneAgainBeforeItsTurnIsNotMade(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            int made = world.land.made.get(), asked = world.land.asked.get();
            world.land.ready = true;
            for (int i = 0; world.land.asked.get() == asked; i++) world.tick(1);
            world.land.ready = false;
            world.tick(50);
            assertEquals(made, world.land.made.get());
        }
    }

    @Test void nothingIsMadeAgainWhileItsRemakeWaitsForAllWhoHoldIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            stalledHolder(world);
            world.land.guess = Blocks.DIRT;
            world.land.ready = true;
            int made = world.land.made.get();
            world.tick(300);
            int asked = world.land.asked.get();
            world.tick(20_000);
            assertEquals(1, world.land.made.get() - made);
            assertEquals(asked, world.land.asked.get(), "nor asked about");
        }
    }

    /** An edit takes the place of a finished column the client asked for again, and that one is then dropped unsent. */
    @Test void anEditInTheOutboxOutlivesTheDropOfItsPlace(@TempDir Path directory) throws Exception {
        for (String drop : new String[] {"forget", "room", "left"}) {
            try (World world = new World(directory.resolve(drop))) {
                FakeViewer player = world.join();
                only(world.ask(player, KEY));
                player.writable(false);
                world.server.request(player, new long[] {KEY});
                world.build();
                world.tick(3);
                if (drop.equals("forget")) world.server.forget(player, new long[] {KEY});
                if (drop.equals("room")) {
                    world.server.request(player, new long[0]);
                    long[] others = new long[FarServer.QUEUED];
                    for (int i = 0; i < others.length; i++) others[i] = Far.key(3, i % 64 + 1, i / 64);
                    world.server.request(player, others);
                }
                if (drop.equals("left")) player.move(1_000_000, 0);
                player.writable(true);
                world.tick(600);
                assertTrue(columns(player).stream().anyMatch(column -> column.key() == KEY && hasGold(column)), drop);
            }
        }
    }

    @Test void aColumnLetGoWithNothingToTellIsNotSent(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.writable(false);
            world.server.request(player, new long[] {KEY});
            world.tick(2);
            world.server.forget(player, new long[] {KEY});
            player.writable(true);
            world.tick(3);
            assertTrue(columns(player).isEmpty());
        }
    }

    /** The request is finished from memory with the edit that waited, and then let go. */
    @Test void aRequestThatTookAWaitingEditsPlaceStillDeliversIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            player.writable(false);
            world.build();
            world.tick(3);
            world.server.request(player, new long[] {KEY});
            world.server.forget(player, new long[] {KEY});
            player.writable(true);
            world.tick(3);
            assertTrue(hasGold(only(columns(player))));
        }
    }

    /** As on a mixed LAN host: the real column that waits was never encoded, and the player is remote. */
    @Test void anUnencodedRealRemakeIsEncodedForTheRequestNotMadeAgain(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            Object waiting = ((Map<?, ?>) field(session(world, player), "later")).get(KEY);
            Field wire = waiting.getClass().getDeclaredField("wire");
            wire.setAccessible(true);
            wire.set(waiting, null);
            evict(world);
            world.land.data = Data.GUESSED;
            int made = world.land.made.get();
            world.server.request(player, new long[] {KEY});
            player.writable(true);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
            assertEquals(made, world.land.made.get());
        }
    }

    /** The far workers are busy, so the real column that waits goes out before the one asked for is encoded. */
    @Test void aRemakeSentWhileItsRequestWaitsForTheEncoderIsSentOnce(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            Object waiting = ((Map<?, ?>) field(session(world, player), "later")).get(KEY);
            Field wire = waiting.getClass().getDeclaredField("wire");
            wire.setAccessible(true);
            wire.set(waiting, null);
            evict(world);
            var busy = new java.util.concurrent.CountDownLatch(1);
            var workers = FakeViewer.pools(world.server).get(0);
            for (int i = 0; i < 128; i++) workers.execute(() -> {
                try { busy.await(); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            world.server.request(player, new long[] {KEY});
            player.writable(true);
            world.server.tick(new ArrayList<>(world.players));
            busy.countDown();
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
        }
    }

    private static boolean hasGold(CubePayloads.FarColumnData column) {
        try { return has(column, Blocks.GOLD_BLOCK); }
        catch (Exception broken) { throw new AssertionError(broken); }
    }

    /**
     * One asks again while the ground has gold, and its make takes long to print. The gold is taken away, that edit's remake
     * comes out as the player has it, and the request is let go. The old make's print must not stand for what the player
     * has: gold built again later, the column no longer in memory, would come out "unchanged" and never be sent.
     */
    @Test void aMakeFromBeforeAnEditDoesNotSpeakForTheRemakeItEndsAfter(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            assertFalse(hasGold(only(world.ask(player, KEY))));
            world.build();
            var go = new CountDownLatch(1);
            world.land.print.set(go);
            world.server.request(player, new long[] {KEY});
            assertTrue(world.land.printing.await(60, TimeUnit.SECONDS), "the older make has its ground");
            world.save(Blocks.AIR);
            // The levels that can show the edit, each remade the same: only this one is held by the player.
            for (long end = System.nanoTime() + 60_000_000_000L; world.server.unchanged() == 0; Thread.sleep(1)) {
                assertTrue(System.nanoTime() < end, "the edit's remake did not end");
                world.server.tick(new ArrayList<>(world.players));
            }
            world.server.forget(player, new long[] {KEY});
            go.countDown();
            world.tick(3);
            assertTrue(columns(player).isEmpty(), "precondition: it has the ground as it is");
            evict(world);
            world.build();
            world.tick(3);
            assertTrue(hasGold(only(columns(player))));
        }
    }

    /**
     * An edit that changes nothing is remade slowly, and gold is built meanwhile. That remake comes out unchanged and
     * settles both edits; the gold's own is sent. Taken away again, the column no longer in memory, the gold must go.
     */
    @Test void aRemakeThatEndsAfterTheNextEditDoesNotSpeakForThatEditsOwn(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            assertFalse(hasGold(only(world.ask(player, KEY))));
            var go = new CountDownLatch(1);
            world.land.print.set(go);
            world.save(Blocks.AIR);
            world.server.tick(new ArrayList<>(world.players));
            assertTrue(world.land.printing.await(60, TimeUnit.SECONDS), "the first remake has its ground");
            world.build();
            go.countDown();
            world.tick(3);
            assertTrue(hasGold(only(columns(player))));
            evict(world);
            world.save(Blocks.AIR);
            world.tick(3);
            assertFalse(hasGold(only(columns(player))));
        }
    }

    /**
     * The same, but the gold is asked for before the next tick, let go again, and built once more. All that is in memory
     * then has gold, and the one remake of both comes out like it: the player, who has the ground without, must be sent it.
     */
    @Test void aRemakeFromBeforeAnEditLeavesItToThatEditsOwn(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            assertFalse(hasGold(only(world.ask(player, KEY))));
            var go = new CountDownLatch(1);
            world.land.print.set(go);
            world.save(Blocks.AIR);
            world.server.tick(new ArrayList<>(world.players));
            assertTrue(world.land.printing.await(60, TimeUnit.SECONDS), "the first remake has its ground");
            world.build();
            go.countDown();
            FakeViewer.settle(world.server);
            world.server.request(player, new long[] {KEY});
            FakeViewer.settle(world.server);
            world.server.forget(player, new long[] {KEY});
            assertTrue(world.server.cache.containsKey(KEY), "precondition: the gold is in memory");
            world.build();
            world.tick(3);
            assertTrue(hasGold(only(columns(player))));
        }
    }

    /** An edit's remake is a guess, and the real column follows. An edit then makes the ground look as the guess did. */
    @Test void aGuessMadeForAnEditIsNotTakenForWhatPlayersHave(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            world.land.data = Data.GUESSED;
            world.save(Blocks.AIR);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.STONE));
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(300);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK), "precondition: the real column came");
            evict(world);
            world.land.real = Blocks.STONE;
            world.server.edited(0, 0);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.STONE));
        }
    }

    /**
     * While gold's remake is slow, another player's request makes a guess, is let go, and made again as the ground is. The
     * gold is then saved once more, unchanged: its remake looks like all that is in memory, and the first has yet to see it.
     */
    @Test void aGuessDoesNotHideWhatOthersHoldFromAnEditBeingRemade(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer first = world.join(), second = world.join();
            assertFalse(hasGold(only(world.ask(first, KEY))));
            var go = new CountDownLatch(1);
            world.land.print.set(go);
            world.build();
            world.server.tick(new ArrayList<>(world.players));
            assertTrue(world.land.printing.await(60, TimeUnit.SECONDS), "the remake has its ground");
            long end = System.nanoTime() + 60_000_000_000L;
            world.land.data = Data.GUESSED;
            world.server.request(second, new long[] {KEY});
            for (; ((Queue<?>) field(world.server, "made")).isEmpty(); Thread.sleep(1)) assertTrue(System.nanoTime() < end, "no guess");
            world.server.forget(second, new long[] {KEY});
            world.land.data = Data.THERE;
            world.server.request(second, new long[] {KEY});
            for (; ((Queue<?>) field(world.server, "made")).size() < 2; Thread.sleep(1)) assertTrue(System.nanoTime() < end, "no real column");
            world.server.tick(new ArrayList<>(world.players));
            assertTrue(hasGold(only(columns(second))), "precondition: only the real one");
            assertTrue(columns(first).isEmpty(), "precondition");
            world.build();
            go.countDown();
            world.tick(3);
            // Twice: the older remake shows it already, and is out of date.
            var sent = columns(first);
            assertFalse(sent.isEmpty(), "the first was never sent the gold");
            for (var column : sent) assertTrue(hasGold(column));
        }
    }

    /** The same with no remake under way: it found no data and waits to try again, which the second save makes needless. */
    @Test void aGuessDoesNotHideWhatOthersHoldFromAnEditThatWaitsForData(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer first = world.join(), second = world.join();
            assertFalse(hasGold(only(world.ask(first, KEY))));
            world.land.data = Data.DOWN;
            world.build();
            world.tick(3);
            assertFalse(((Map<?, ?>) field(world.server, "retries")).isEmpty(), "precondition");
            world.land.data = Data.GUESSED;
            assertTrue(has(only(world.ask(second, KEY)), Blocks.STONE));
            world.land.data = Data.THERE;
            assertTrue(has(only(world.ask(second, KEY)), Blocks.GRASS_BLOCK));
            assertTrue(columns(first).isEmpty(), "precondition");
            world.build();
            world.tick(3);
            assertTrue(hasGold(only(columns(first))));
        }
    }

    /** Random crossed requests, forgets, stalls, edits and data coming and going: each time it ends on the ground as it is. */
    @Test void noRunLeavesAPlayerWithAStaleColumn(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            var random = new java.util.Random(1);
            long[] keys = {KEY, Far.key(2, 0, 0), Far.key(4, 0, 0)};
            FakeViewer player = world.join();
            var view = new java.util.HashMap<Long, Boolean>();
            boolean gold = false;
            for (int run = 0; run < 150; run++) {
                for (int step = 0; step < 12; step++) {
                    long key = keys[random.nextInt(keys.length)];
                    switch (random.nextInt(7)) {
                        case 0, 1 -> world.server.request(player, new long[] {key});
                        case 2 -> world.server.forget(player, new long[] {key});
                        case 3 -> player.writable(random.nextInt(3) == 0);
                        case 4 -> world.save((gold = !gold) ? Blocks.GOLD_BLOCK : Blocks.AIR);
                        case 5 -> world.tick(1 + random.nextInt(3));
                        default -> {
                            world.land.data = random.nextBoolean() ? Data.THERE : Data.GUESSED;
                            world.land.ready = world.land.data == Data.THERE;
                            if (random.nextBoolean()) evict(world);
                        }
                    }
                    for (var column : columns(player)) view.put(column.key(), hasGold(column));
                }
                player.writable(true);
                world.tick(5);
                for (var column : columns(player)) view.put(column.key(), hasGold(column));
                for (var seen : view.entrySet()) if (seen.getValue() != gold) {
                    // Printed as well: hosted builds log no more of a failure than its line.
                    String stale = "run " + run + ", key " + seen.getKey() + " (level " + Far.level(seen.getKey()) + "), gold on the ground " + gold + ", " + state(world, player, seen.getKey());
                    System.out.println("Stale far column: " + stale);
                    throw new AssertionError(stale);
                }
            }
        }
    }

    /** What a far server knows of a column a player was left with. */
    private static String state(World world, FakeViewer player, long key) throws Exception {
        Object session = session(world, player);
        var kept = world.server.cache.get(key);
        return "sent " + ((LongOpenHashSet) field(session, "sent")).contains(key)
                + ", later " + ((Map<?, ?>) field(session, "later")).containsKey(key)
                + ", outbox " + ((FarOutbox) field(session, "outbox")).contains(key)
                + ", stale " + ((LongOpenHashSet) field(world.server, "stale")).contains(key)
                + ", followed " + world.server.guesses.follows(key)
                + ", cached " + (kept == null ? "no" : Long.toHexString(kept.print()))
                + ", unchanged " + world.server.unchanged() + ", " + FakeViewer.pools(world.server);
    }

    /** The real column made again waits; the client asks once more, with nothing kept in memory, and the data gone. */
    @Test void aRequestIsFinishedFromTheRealRemakeThatWaits(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            evict(world);
            world.land.data = Data.GUESSED;
            int made = world.land.made.get();
            world.server.request(player, new long[] {KEY});
            player.writable(true);
            world.tick(3);
            assertTrue(has(only(columns(player)), Blocks.GRASS_BLOCK));
            assertEquals(made, world.land.made.get());
        }
    }

    @Test void aGuessThatEndsAfterTheRealColumnIsSentAsThat(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer late = world.join(), first = world.join();
            world.land.data = Data.GUESSED;
            world.server.request(late, new long[] {KEY});
            FakeViewer.settle(world.server);
            world.land.data = Data.THERE;
            world.server.request(first, new long[] {KEY});
            world.tick(3);
            assertTrue(has(only(columns(late)), Blocks.GRASS_BLOCK));
        }
    }

    @Test void oneGivenUpOnIsForgottenOnceNobodyHoldsIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            world.land.data = Data.GUESSED;
            world.land.ready = true;
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            world.tick(40_000);
            player.move(1_000_000, 0);
            world.tick(2000);
            assertEquals(0, world.server.guesses.size());
        }
    }

    @Test void anEditRemakeThatComesOutTheSameOrBrokenIsSettled(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = world.join();
            only(world.ask(player, KEY));
            for (Data after : new Data[] {Data.THERE, Data.BROKEN}) {
                world.land.data = Data.DOWN;
                world.server.edited(0, 0);
                world.tick(3);
                assertFalse(((Map<?, ?>) field(world.server, "retries")).isEmpty(), "precondition");
                world.land.data = after;
                world.tick(FarGuesses.LONGEST_WAIT + 100);
                assertTrue(((Map<?, ?>) field(world.server, "retries")).isEmpty(), after + " stayed");
            }
        }
    }

    @Test void aChangedBuildTakesItsRetryWithIt(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            long coarse = Far.key(Far.EDIT_LEVELS + 1, 0, 0);
            var retry = Class.forName(FarServer.class.getName() + "$Retry").getDeclaredConstructors()[0];
            retry.setAccessible(true);
            @SuppressWarnings("unchecked") Map<Long, Object> retries = (Map<Long, Object>) field(world.server, "retries");
            Object later = retry.newInstance();
            Field due = later.getClass().getDeclaredField("due");
            due.setAccessible(true);
            due.setInt(later, 1_000_000);
            retries.put(coarse, later);
            @SuppressWarnings("unchecked") Queue<Long> rebuilt = (Queue<Long>) field(world.server, "rebuilt");
            rebuilt.add(CubeKey.pack(0, 4, 0));
            world.server.tick(new ArrayList<>());
            assertFalse(retries.containsKey(coarse));
        }
    }

    @Test void aRefusedRequestLeavesTheRemakeThatWaits(@TempDir Path directory) throws Exception {
        try (World world = new World(directory)) {
            FakeViewer player = stalledHolder(world);
            world.land.data = Data.THERE;
            world.land.ready = true;
            world.tick(150);
            long[] others = new long[FarServer.QUEUED];
            for (int i = 0; i < others.length; i++) others[i] = Far.key(3, i % 64 + 1, i / 64);
            world.land.ready = false; // what waits is not to be made again
            world.server.request(player, others);
            world.server.request(player, new long[] {KEY});
            player.writable(true);
            world.tick(600);
            assertTrue(columns(player).stream().anyMatch(column -> column.key() == KEY));
        }
    }

    @Test void nothingIsMadeAfterClose(@TempDir Path directory) throws Exception {
        World world = new World(directory);
        world.land.data = Data.GUESSED;
        FakeViewer player = world.join();
        only(world.ask(player, KEY));
        world.land.ready = true;
        world.server.close();
        int made = world.land.made.get();
        for (int i = 0; i < 100; i++) world.server.tick(new ArrayList<>(world.players));
        assertEquals(made, world.land.made.get());
        world.storage.close();
    }
}
