package io.earthplatform.minecraft.cubic.far;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubeStorage;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When a far server only says that a column a player holds is still the same, and when it sends it again. */
class FarServerSameTest {
    private static final class Land extends SurfacePacketFixtures.Country {
        final AtomicInteger made = new AtomicInteger();
        volatile boolean guessed;
        volatile CountDownLatch hold;
        Land() { super(0); }
        @Override public boolean farDataReady(int level, int x, int z) { return !guessed; }
        @Override public void farColumnCompact(int level, int columnX, int columnZ, FarColumn out) {
            made.incrementAndGet();
            boolean guess = guessed;
            super.farColumnCompact(level, columnX, columnZ, out);
            CountDownLatch held = hold;
            if (held != null) try { held.await(); } catch (InterruptedException closing) { Thread.currentThread().interrupt(); }
            if (guess) {
                out.provisional = true;
                out.drops[0] = 99;
            }
        }
    }

    private static final long KEY = Far.key(1, 6, 0), COARSE = Far.key(6, 0, 0);
    private static final long[] KEYS = {KEY, Far.key(1, 7, 0), Far.key(2, 9, 1), COARSE, Far.key(8, 0, -1)};

    /** A client, as far as it matters here: which picture it has of each column. */
    private final class Client {
        final FakeViewer viewer = FakeViewer.at(0, 0, true);
        final Map<Long, CubePayloads.FarColumnData> has = new HashMap<>();
        final Map<Long, CubePayloads.FarAsOf> said = new HashMap<>();
        CubePayloads.FarAsOf last;
        private int serial = 100;

        /** Ticks until all is made and sent; the columns that came. */
        List<Long> come() throws Exception {
            var came = new java.util.ArrayList<Long>();
            for (int i = 0; i < 3; i++) {
                FakeViewer.settle(server);
                server.tick(List.of(viewer));
                for (CustomPacketPayload packet : viewer.take()) {
                    if (packet instanceof CubePayloads.FarAsOf now) last = now;
                    if (!(packet instanceof CubePayloads.FarColumnData column)) continue;
                    came.add(column.key());
                    has.put(column.key(), column);
                    if (last == null) said.remove(column.key());
                    else said.put(column.key(), last);
                }
            }
            return came;
        }

        List<Long> ask(long... keys) throws Exception {
            server.request(viewer, keys);
            return come();
        }

        /** Asks again for what it holds; the columns named as the same. */
        List<Long> check(long... keys) {
            int[] asOf = Arrays.stream(keys).mapToInt(key -> said.containsKey(key) ? said.get(key).asOf() : 0).toArray();
            return check(last == null ? 0 : last.stamp(), keys, asOf);
        }

        List<Long> check(int stamp, long[] keys, int[] asOf) {
            viewer.take();
            server.check(viewer, new CubePayloads.FarCheck(++serial, stamp, keys, asOf));
            var named = new java.util.ArrayList<Long>();
            for (var packet : viewer.take()) {
                var same = (CubePayloads.FarSame) packet;
                assertEquals(serial, same.serial());
                for (int i = 0; i < keys.length; i++) if ((same.same()[i >> 6] >>> i & 1) != 0) named.add(keys[i]);
            }
            return named;
        }
    }

    private final Land land = new Land();
    private CubeStorage storage;
    private CubeCodec codec;
    private FarServer server;
    private Client client;

    @BeforeEach void open(@TempDir Path world) throws Exception {
        codec = new CubeCodec(SurfacePacketFixtures.biomes());
        storage = new CubeStorage(world.resolve("cubes"));
        server = new FarServer(land, storage, codec, SurfacePacketFixtures.biomes());
        ((Thread) FakeViewer.get(FarServer.class, "scan", server)).join();
        server.settle();
        client = new Client();
    }

    @AfterEach void close() throws Exception {
        if (land.hold != null) land.hold.countDown();
        server.close();
        storage.close();
    }

    private static List<Long> list(long... keys) { return Arrays.stream(keys).boxed().toList(); }

    private LevelChunkSection gold() {
        var cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < 4096; i++) cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.GOLD_BLOCK.defaultBlockState(), false);
        return cube;
    }

    private void build() throws Exception {
        var tag = codec.writeGenerated(12, 14, 0, gold(), List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        storage.put(CubeKey.pack(12, 14, 0), tag);
        server.edited(12, 0);
    }

    private static boolean gold(CubePayloads.FarColumnData column) {
        for (byte[] bytes : column.sections()) {
            if (bytes.length == 0) continue;
            var section = CubeCodec.readSection(bytes, SurfacePacketFixtures.biomes());
            for (int i = 0; i < 4096; i++) if (section.getBlockState(i & 15, i >> 8, i >> 4 & 15).is(Blocks.GOLD_BLOCK)) return true;
        }
        return false;
    }

    /** Far enough for the server to forget it all, and back. */
    private void awayAndBack() throws Exception {
        client.viewer.move(3_000_000, 0);
        for (int i = 0; i < 201; i++) server.tick(List.of(client.viewer));
        client.viewer.move(0, 0);
    }

    @Test void whatHasNotChangedIsNamedWithNothingMadeOrSent() throws Exception {
        assertEquals(KEYS.length, client.ask(KEYS).size());
        awayAndBack();

        client.said.keySet().forEach(key -> assertTrue(client.said.get(key).asOf() > 0));
        int made = land.made.get();
        assertEquals(list(KEYS), client.check(KEYS));
        assertEquals(List.of(), client.come());
        assertEquals(made, land.made.get());
        assertEquals(KEYS.length, server.same());
    }

    @Test void whatWasBuiltMeanwhileIsSentAndTheRestNamed() throws Exception {
        client.ask(KEYS);
        awayAndBack();
        build();
        // Nobody holds it now, so nothing is made of the edit.
        server.tick(List.of(client.viewer));
        assertEquals(list(KEYS[1], KEYS[2], KEYS[3], KEYS[4]), client.check(KEYS));
        assertEquals(list(KEY), client.come());
        assertTrue(gold(client.has.get(KEY)));
        // As it is now, it is the same from now on.
        assertEquals(list(KEYS), client.check(KEYS));
        assertEquals(List.of(), client.come());
    }

    @Test void whatIsBuiltAfterItWasNamedIsSentUnasked() throws Exception {
        client.ask(KEYS);
        awayAndBack();
        assertEquals(list(KEYS), client.check(KEYS));
        build();
        assertEquals(list(KEY), client.come());
        assertTrue(gold(client.has.get(KEY)));
        server.summarize(CubeKey.pack(3, 14, 0), gold().getStates().copy());
        server.settle();
        // Known to have changed, and not taken in yet.
        assertFalse(client.check(KEYS).contains(COARSE));
        assertTrue(client.come().contains(COARSE));
    }

    @Test void aGuessIsNeverNamed() throws Exception {
        land.guessed = true;
        client.ask(KEY);
        assertEquals(0, client.said.get(KEY).asOf());
        assertEquals(List.of(), client.check(KEY));
        assertEquals(1, client.come().size(), "sent again, still a guess");
        // Whatever the client says of it.
        assertEquals(List.of(), client.check(client.last.stamp(), new long[] {KEY}, new int[] {(int) server.cache.now() + 1}));
        land.guessed = false;
        assertEquals(List.of(), client.check(KEY));
        client.come();
        assertNotEquals(99, client.has.get(KEY).drops()[0]);
        assertTrue(client.said.get(KEY).asOf() > 0);
        assertEquals(list(KEY), client.check(KEY));
    }

    @Test void aColumnSentAsItWasBeforeAnEditIsNotNamedAfterIt() throws Exception {
        land.hold = new CountDownLatch(1);
        server.request(client.viewer, new long[] {KEY});
        while (land.made.get() == 0) Thread.sleep(1);
        build();
        land.hold.countDown();
        FakeViewer.settle(server);
        server.tick(List.of(client.viewer));
        var sent = client.viewer.take();
        var said = (CubePayloads.FarAsOf) sent.stream().filter(CubePayloads.FarAsOf.class::isInstance).findFirst().orElseThrow();
        assertEquals(0, said.asOf(), "made while the ground changed");
        client.come();
        assertTrue(gold(client.has.get(KEY)));
    }

    @Test void nothingIsNamedOnceAllMayHaveChangedNorToAnotherRunOfTheServer() throws Exception {
        client.ask(KEYS);
        int[] asOf = new int[KEYS.length];
        Arrays.fill(asOf, client.last.asOf());
        assertEquals(List.of(), client.check(client.last.stamp() + 1, KEYS, asOf));
        assertEquals(KEYS.length, client.come().size());
        assertEquals(List.of(), client.check(client.last.stamp(), KEYS, new int[KEYS.length]));
        client.come();
        server.savesLost();
        assertEquals(List.of(), client.check(KEYS));
        assertEquals(KEYS.length, client.come().size());
        // Out of reach it is not even an answer.
        client.viewer.move(3_000_000, 0);
        assertEquals(List.of(), client.check(KEY));
        assertEquals(List.of(), client.come());
    }

    private void changes(long count) throws Exception { changes(FakeViewer.get(server.cache.getClass(), "epochs", server.cache), count); }

    private static void changes(Object epochs, long count) throws Exception {
        var highest = FarStore.Epochs.class.getDeclaredField("highest");
        highest.setAccessible(true);
        highest.setLong(epochs, count);
    }

    /** A world changed so often that the count no longer fits what is said of a column. */
    @Test void pastTheHighestCountThatCanBeSaidAllIsSentAgain() throws Exception {
        client.ask(COARSE);
        changes(Integer.MAX_VALUE - 1L);
        client.ask(KEY);
        assertEquals(Integer.MAX_VALUE, client.said.get(KEY).asOf());
        assertEquals(list(KEY, COARSE), client.check(KEY, COARSE));
        build();
        assertEquals(list(KEY), client.come());
        assertTrue(gold(client.has.get(KEY)));
        assertEquals(0, client.said.get(KEY).asOf());
        assertEquals(List.of(), client.check(KEY));
        assertEquals(list(KEY), client.come());
        // Neither what was last said nor the highest there is.
        assertEquals(List.of(), client.check(client.last.stamp(), new long[] {KEY}, new int[] {Integer.MAX_VALUE}));
        assertEquals(list(KEY), client.come());
        assertEquals(list(COARSE), client.check(COARSE), "not changed since that was said");
    }

    @Test void theCountGoesOnPastTheHighestInt() throws Exception {
        var epochs = new FarStore.Epochs();
        changes(epochs, Integer.MAX_VALUE - 1L);
        for (int i = 0; i < 4; i++) {
            long before = epochs.now();
            if (i == 2) epochs.reset();
            else epochs.bump(7);
            assertTrue(epochs.of(7) > before && epochs.of(7) == epochs.now());
        }
    }

    /** One that was never sent it, too. */
    @Test void aCountNotReachedYetNamesNothing() throws Exception {
        client.ask(COARSE);
        int next = (int) server.cache.now() + 1, stamp = client.last.stamp();
        for (int asOf : new int[] {next + 1, 1000, Integer.MAX_VALUE, 0, -1, Integer.MIN_VALUE}) {
            assertEquals(List.of(), client.check(stamp, new long[] {COARSE}, new int[] {asOf}), "" + asOf);
            assertEquals(list(COARSE), client.come());
        }
        assertEquals(list(COARSE), client.check(stamp, new long[] {COARSE}, new int[] {next}));
    }

    /** Questions of one column each, and more than any client asks: the answers are few, and what is not looked at is refused. */
    @Test void manyQuestionsAreNotAnsweredWithAsManyPackets() throws Exception {
        client.ask(KEY);
        int named = 0;
        for (int i = 0; i < 5000; i++) named += client.check(KEY).size();
        assertTrue(named > 500 && named <= FarServer.KEYS_AT_ONCE / FarServer.KEYS_PER_CHECK, named + " packets");
        server.tick(List.of(client.viewer));
        assertTrue(client.viewer.take().stream().anyMatch(CubePayloads.FarRefused.class::isInstance));
        named = 0;
        for (int i = 0; i < 5000; i++) named += client.check(KEY).size();
        assertTrue(named > 0 && named <= FarServer.KEYS_PER_TICK / FarServer.KEYS_PER_CHECK, named + " a tick");
    }

    /** All a busy client asks in a tick is answered in it. */
    @Test void aBusyClientIsAnsweredInFull() throws Exception {
        client.ask(KEY);
        long[] keys = new long[512];
        for (int i = 0; i < keys.length; i++) keys[i] = Far.key(1, i % 32 - 16, i / 32 - 8);
        int[] asOf = new int[keys.length];
        Arrays.fill(asOf, client.last.asOf());
        for (int tick = 0; tick < 100; tick++) {
            for (int i = 0; i < 6; i++) assertEquals(keys.length, client.check(client.last.stamp(), keys, asOf).size());
            server.tick(List.of(client.viewer));
        }
    }

    /** It may name any place there is: what is noted of it has an end, and past that columns are sent as ever. */
    @Test void whatIsNotedForOneClientHasAnEnd() throws Exception {
        client.ask(KEYS);
        var sessions = (Map<?, ?>) FakeViewer.get(FarServer.class, "sessions", server);
        Object session = sessions.values().iterator().next();
        var sent = (it.unimi.dsi.fastutil.longs.LongOpenHashSet) FakeViewer.get(session.getClass(), "sent", session);
        for (int i = 0; sent.size() < FarServer.MOST_NAMED - 1; i++) sent.add(Far.key(0, i & 1023, i >> 10));
        sent.remove(KEY);
        while (sent.size() < FarServer.MOST_NAMED - 1) sent.add(Far.key(0, 5000 + sent.size(), 0));
        assertEquals(list(KEY), client.check(KEY));
        sent.remove(COARSE);
        sent.add(Far.key(0, -5000, 0));
        assertEquals(List.of(), client.check(COARSE));
        assertEquals(list(COARSE), client.come());
    }

    @Test void theServerSaysWhichQuestionItHadRead() throws Exception {
        client.ask(KEY);
        assertEquals(0, client.last.heard());
        client.check(0, new long[] {KEY}, new int[1]);
        client.come();
        assertEquals(client.serial, client.last.heard());
    }

    @Test void anOlderClientIsToldNothingNew() throws Exception {
        client.viewer.knowsRefusals(false);
        assertEquals(KEYS.length, client.ask(KEYS).size());
        assertNull(client.last);
        assertEquals(List.of(), client.check(KEYS));
        assertEquals(KEYS.length, client.come().size());
    }

    /** As many changes as are counted one by one: past that nothing is taken as the same that may not be. */
    @Test void theCountOfChangesIsNeverBehindWhatChanged() {
        var epochs = new FarStore.Epochs();
        long before = epochs.now();
        assertTrue(epochs.of(7) <= before);
        epochs.bump(7);
        assertTrue(epochs.of(7) > before && epochs.of(7) <= epochs.now());
        assertTrue(epochs.of(8) <= before, "another");
        long between = epochs.now();
        for (int i = 0; i <= FarStore.MAX_EPOCHS; i++) epochs.bump(1000 + i);
        for (long key : new long[] {7, 8, 1000}) assertTrue(epochs.of(key) > between && epochs.of(key) <= epochs.now());
    }
}
