package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Singleplayer's far columns, through the real renderer without a game or GL: made on a decoder thread, put in the world on this one. */
@Timeout(60)
class FarLocalColumnsTest {
    private static final int LEVEL = 3;

    private FarRenderer renderer;
    private Object pipe;
    private Minecraft game;
    private Thread renderThread;
    private Long2ObjectOpenHashMap<FarRenderer.Column> columns;
    private Long2IntOpenHashMap requested;
    private FarSurfacePacket packet;
    private short[] drops;
    /** Holds the decoder threads until released. */
    private CountDownLatch hold;

    @SuppressWarnings("unchecked") @BeforeEach void open() throws Exception {
        game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderThread = FarRendererFixture.renderThread(Thread.currentThread());
        var made = new SurfacePacketFixtures.Country(0).column(LEVEL, 0, 0, true);
        packet = made.packet;
        assertNotNull(packet);
        drops = made.drops.clone();
        drops[5] = (short) 40_000;
        start();
    }

    @SuppressWarnings("unchecked") private void start() throws Exception {
        renderer = FarRendererFixture.renderer();
        pipe = LocalPipe.attach(FarRendererFixture.DIMENSION);
        columns = (Long2ObjectOpenHashMap<FarRenderer.Column>) FarRendererFixture.get(renderer, "columns");
        requested = (Long2IntOpenHashMap) FarRendererFixture.get(renderer, "requested");
    }

    @AfterEach void close() throws Exception {
        if (hold != null) hold.countDown();
        LocalPipe.detach(FarRendererFixture.DIMENSION, pipe);
        FarRendererFixture.renderThread(renderThread);
        FarRendererFixture.game(game);
    }

    private static List<ExecutorService> decoders() throws Exception {
        var found = new java.util.ArrayList<ExecutorService>();
        for (String name : new String[] {"REAL_DECODER", "PREVIEW_DECODER"}) {
            Object lane = FarRendererFixture.get(null, name);
            var worker = lane.getClass().getDeclaredField("worker");
            worker.setAccessible(true);
            found.add((ExecutorService) worker.get(lane));
        }
        return found;
    }

    /** Keeps every decoder thread busy, so nothing given to them is made before {@link #hold} is let go. */
    private void holdDecoders() throws Exception {
        hold = new CountDownLatch(1);
        CountDownLatch release = hold;
        for (ExecutorService worker : decoders()) {
            int threads = worker instanceof java.util.concurrent.ThreadPoolExecutor pool ? pool.getCorePoolSize() : 1;
            for (int i = 0; i < threads; i++) worker.execute(() -> {
                try { release.await(); } catch (InterruptedException ignored) {}
            });
        }
    }

    /** Waits for the decoder threads to finish what they were given so far. */
    private static void settleDecoders() throws Exception {
        for (ExecutorService worker : decoders()) {
            int threads = worker instanceof java.util.concurrent.ThreadPoolExecutor pool ? pool.getCorePoolSize() : 1;
            var all = new java.util.concurrent.CyclicBarrier(threads + 1);
            for (int i = 0; i < threads; i++) worker.execute(() -> {
                try { all.await(); } catch (Exception ignored) {}
            });
            all.await();
        }
    }

    private void send(int x, int z, boolean preview) { send(Far.key(LEVEL, x, z), preview, drops); }

    private void send(long key, boolean preview, short[] drops) {
        assertTrue(LocalPipe.sendFar(FarRendererFixture.DIMENSION, new LocalPipe.FarColumn(key, packet.bottom(), null, drops, packet, preview, 100)));
    }

    private void frames(int count) throws Exception {
        for (int i = 0; i < count; i++) {
            Thread.sleep(2);
            renderer.installFrame();
        }
    }

    private void until(java.util.function.BooleanSupplier done) throws Exception {
        for (int i = 0; i < 5000 && !done.getAsBoolean(); i++) frames(1);
        assertTrue(done.getAsBoolean());
    }

    @Test void aLocalColumnIsMadeOffTheRenderThreadAndIsTheSameColumn() throws Exception {
        holdDecoders();
        for (int i = 0; i < 40; i++) send(i, 0, false);
        frames(5);
        assertEquals(0, columns.size(), "nothing is made on this thread while the decoders are busy");
        hold.countDown();
        until(() -> columns.size() == 40);
        char[] unsigned = new char[drops.length];
        for (int i = 0; i < drops.length; i++) unsigned[i] = (char) drops[i];
        for (int i = 0; i < 40; i++) {
            long key = Far.key(LEVEL, i, 0);
            var made = columns.get(key);
            var direct = new FarRenderer.Column(key, packet.bottom(), null, unsigned, null, packet, false);
            assertSame(packet, made.packet);
            assertArrayEquals(direct.drops, made.drops);
            assertEquals(direct.top, made.top);
            assertEquals(direct.box, made.box);
            assertEquals(direct.bottom, made.bottom);
            assertFalse(made.preview);
        }
    }

    @Test void betweenTicksAColumnIsDueAtTheNextTickAsIfInstalledThere() throws Exception {
        FarRendererFixture.set(FarRenderer.class, renderer, "ticks", 100);
        send(0, 0, false);
        until(() -> columns.size() == 1);
        assertEquals(101, columns.get(Far.key(LEVEL, 0, 0)).due);
        // Its neighbour coming after it, at a tick: due at that one.
        send(50, 50, false);
        settleDecoders();
        for (int i = 0; i < 5000 && columns.size() < 2; i++) { Thread.sleep(2); renderer.install(); }
        assertEquals(100, columns.get(Far.key(LEVEL, 50, 50)).due);
    }

    @Test void aStandInNeverTakesTheRealColumnsPlace() throws Exception {
        long key = Far.key(LEVEL, 0, 0);
        // Both waiting at once, then a stand-in after the real one is in.
        send(key, true, drops);
        send(key, false, drops);
        until(() -> columns.size() == 1);
        assertFalse(columns.get(key).preview);
        var real = columns.get(key);
        send(key, true, drops);
        frames(20);
        assertSame(real, columns.get(key));
        assertFalse(LocalPipe.hasFar(FarRendererFixture.DIMENSION));
    }

    @Test void sentAgainWhileTheFirstIsOnADecoderTheLastOneCounts() throws Exception {
        long key = Far.key(LEVEL, 0, 0);
        holdDecoders();
        send(key, false, drops);
        frames(3);
        short[] later = drops.clone();
        later[0] = 77;
        send(key, false, later);
        frames(3);
        hold.countDown();
        until(() -> columns.size() == 1);
        settleDecoders();
        frames(20);
        assertEquals(77, columns.get(key).drops[0]);
        assertEquals(0, FarRendererFixture.get(renderer, "replaced"), "the first was never installed");
    }

    @Test void closingTheWorldDropsWhatIsOnADecoder() throws Exception {
        holdDecoders();
        for (int i = 0; i < 100; i++) send(i, 0, i % 3 == 0);
        frames(3);
        renderer.close();
        hold.countDown();
        settleDecoders();
        var queue = (FarDecodeQueue<?>) FarRendererFixture.get(renderer, "decodes");
        assertEquals(0, queue.size());
        assertEquals(0, columns.size());
    }

    @Test void aTeleportDropsWhatIsOnADecoderForThePlaceLeft() throws Exception {
        int width = Far.width(LEVEL), away = 4_000_000, there = Far.column(away, LEVEL);
        renderer.leaveBehind(0, 0);
        holdDecoders();
        for (int i = 0; i < 30; i++) {
            send(i % 6, i / 6, false);
            requested.put(Far.key(LEVEL, i % 6, i / 6), 0);
        }
        send(there, there, false);
        requested.put(Far.key(LEVEL, there, there), 0);
        frames(3);
        // Flying on a little lets go of nothing.
        renderer.leaveBehind(width, 0);
        assertEquals(31, requested.size());
        // One still in the pipe goes too.
        send(9, 9, false);
        requested.put(Far.key(LEVEL, 9, 9), 0);
        renderer.leaveBehind(away, away);
        assertEquals(new LongOpenHashSet(new long[] {Far.key(LEVEL, there, there)}), requested.keySet(),
                "those of the place left may be asked for again");
        hold.countDown();
        until(() -> columns.size() == 1);
        settleDecoders();
        frames(20);
        assertEquals(new LongOpenHashSet(new long[] {Far.key(LEVEL, there, there)}), columns.keySet());
    }

    @Test void aTeleportKeepsANewerVersionOfAColumnStillHeld() throws Exception {
        long edited = Far.key(LEVEL, 0, 0), fresh = Far.key(LEVEL, 1, 0), standIn = Far.key(LEVEL, 2, 0);
        renderer.leaveBehind(0, 0);
        send(edited, false, drops);
        send(standIn, true, drops);
        until(() -> columns.size() == 2);
        holdDecoders();
        short[] later = drops.clone();
        later[0] = 77;
        for (long key : new long[] {edited, fresh, standIn}) {
            send(key, false, later);
            requested.put(key, 0);
        }
        frames(3);
        renderer.leaveBehind(4_000_000, 0);
        renderer.leaveBehind(0, 0);
        assertEquals(new LongOpenHashSet(new long[] {edited}), requested.keySet(), "the others are asked for again");
        hold.countDown();
        until(() -> columns.get(edited).drops[0] == 77);
        settleDecoders();
        frames(20);
        assertEquals(new LongOpenHashSet(new long[] {edited, standIn}), columns.keySet());
        assertTrue(columns.get(standIn).preview);
    }

    @Test void aTeleportForgetsTheStandInsAskedForAlongWithTheColumnsDropped() throws Exception {
        var asked = (Long2IntOpenHashMap) FarRendererFixture.get(renderer, "previewsAsked");
        renderer.leaveBehind(0, 0);
        holdDecoders();
        for (int i = 0; i < 4; i++) {
            send(i, 0, i % 2 == 0);
            asked.put(Far.key(LEVEL, i, 0), 0);
            requested.put(Far.key(LEVEL, i, 0), 0);
        }
        frames(3);
        renderer.leaveBehind(4_000_000, 0);
        assertTrue(asked.isEmpty());
        assertEquals(new LongOpenHashSet(new long[] {Far.key(LEVEL, 0, 0), Far.key(LEVEL, 2, 0)}), requested.keySet(),
                "only the stand-ins of these came: their real columns are still on their way");
    }

    @Test void aJumpInAReplayDropsNothing() throws Exception {
        FarRendererFixture.game(FarRendererFixture.replay());
        assertTrue(CubicClient.inReplay());
        renderer.leaveBehind(0, 0);
        holdDecoders();
        for (int i = 0; i < 30; i++) send(i, 0, i % 3 == 0);
        frames(3);
        renderer.leaveBehind(4_000_000, 0);
        // Back in a game, only what is a jump from where the replay ended up counts as one.
        FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderer.leaveBehind(4_000_000, 0);
        hold.countDown();
        until(() -> columns.size() == 30);
    }

    @Test void atOneMillisecondATickAndManyFramesColumnsKeepComing() throws Exception {
        FarRendererFixture.set(FarRenderer.class, renderer, "installs", new FarInstallBudget(1_000_000));
        for (int i = 0; i < 1500; i++) send(i % 50, i / 50, false);
        for (long end = System.nanoTime() + 20_000_000_000L; columns.size() < 1500 && System.nanoTime() < end; ) {
            java.util.concurrent.locks.LockSupport.parkNanos(500_000);
            renderer.installFrame();
        }
        assertEquals(1500, columns.size());
    }

    @Test void closingAndJumpingWhileTheDecodersRunNeverPutsAnOldColumnIn() throws Exception {
        Random random = new Random(5);
        for (int round = 0; round < 60; round++) {
            for (int i = 0; i < 400; i++) send(random.nextInt(60), random.nextInt(60), random.nextInt(4) == 0);
            renderer.leaveBehind(0, 0);
            for (int i = random.nextInt(4); i > 0; i--) renderer.installFrame();
            if (round % 2 == 0) {
                int held = columns.size();
                renderer.leaveBehind(8_000_000, 0);
                for (int i = 0; i < 10; i++) renderer.installFrame();
                assertEquals(held, columns.size(), "round " + round);
            }
            LocalPipe.detach(FarRendererFixture.DIMENSION, pipe);
            renderer.close();
            for (int i = 0; i < 3; i++) renderer.installFrame();
            assertEquals(0, columns.size(), "round " + round);
            start();
        }
    }

    @Test void columnsLeftBehindGoInSlicesAndOneWantedAgainHalfwayStays() throws Exception {
        for (int x = 0; x < 50; x++) for (int z = 0; z < 40; z++) send(x, z, false);
        until(() -> columns.size() == 2000);
        // Room for none: what the view does not want goes, however many there are.
        // A thousand bytes each, too few for more than one tick's worth to go in one.
        for (var column : columns.values()) column.ownBytes = 1000;
        FarRendererFixture.set(FarRenderer.class, renderer, "ownBytes", 2_000_000L);
        FarRendererFixture.set(FarRenderer.class, renderer, "keep", new FarKeepBudget(0));
        FarRendererFixture.set(FarRenderer.class, renderer, "ticks", 5000);
        renderer.evict();
        assertEquals(2000, columns.size(), "nothing goes in the tick of the plan");
        // A tick or a few to list them, then the first go.
        int now = 5000;
        while (columns.size() == 2000 && now < 5100) {
            FarRendererFixture.set(FarRenderer.class, renderer, "ticks", ++now);
            renderer.evictSlice();
        }
        int left = columns.size();
        assertTrue(left < 2000 && left >= 2000 - 512, "" + left);
        renderer.evictSlice();
        assertEquals(left, columns.size(), "once a tick");
        var again = new LongOpenHashSet();
        for (var it = columns.keySet().iterator(); again.size() < 25; ) again.add(it.nextLong());
        FarRendererFixture.set(FarRenderer.class, renderer, "wantedKeys", again);
        for (int tick = now + 1; tick < 5600; tick++) {
            FarRendererFixture.set(FarRenderer.class, renderer, "ticks", tick);
            renderer.evictSlice();
        }
        assertEquals(again, columns.keySet());
        assertEquals(2000 - 25, renderer.takeWorkCounts().freed() + pendingFreed());
    }

    /** What was freed since the last frame began is not counted until the next one does. */
    private long pendingFreed() throws Exception {
        var work = (FarWorkCounts) FarRendererFixture.get(renderer, "work");
        work.frame();
        return work.take().freed();
    }
}
