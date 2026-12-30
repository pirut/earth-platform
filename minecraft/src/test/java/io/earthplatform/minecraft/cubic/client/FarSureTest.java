package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * When a held column is asked for and what makes it sure (see {@link FarUnsure}), through the real renderer and the real
 * far server, with requests lost and columns long on their way.
 */
@Timeout(1800) // Seconds as a rule, minutes on one busy core.
class FarSureTest {
    private static final int AWAY = 3_000_000;
    /** Out of the view from home, and near enough for the server to go on sending what is built there. */
    private static final int BESIDE = 3000;
    @TempDir Path world;
    private FarTrip trip;
    private Minecraft game;
    private Thread renderThread;
    private int hole, detail;
    /** A column in the view from home, of the cubes 12 and 13, 0 and 1. */
    private final long key = Far.key(1, 6, 0);

    @BeforeEach void open() throws Exception {
        game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderThread = FarRendererFixture.renderThread(Thread.currentThread());
        hole = Far.hole();
        detail = (Far.outer() - 1) / 2;
        Far.detail(4);
        trip = new FarTrip(world, new FarTrip.Samples(new SurfacePacketFixtures.Country(0)), 16L << 20, true);
        trip.set("keep", new FarKeepBudget(1L << 30));
    }

    @AfterEach void close() throws Exception {
        trip.close();
        Far.detail(detail);
        assertEquals(hole, Far.hole());
        FarRendererFixture.renderThread(renderThread);
        FarRendererFixture.game(game);
    }

    private void build(int cubeX, int cubeZ) throws Exception {
        var cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < 4096; i++) cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.GOLD_BLOCK.defaultBlockState(), false);
        var tag = trip.codec.writeGenerated(cubeX, 14, cubeZ, cube, List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        trip.storage.put(CubeKey.pack(cubeX, 14, cubeZ), tag);
        trip.server.edited(cubeX, cubeZ);
    }

    /** How many of the column's cells have gold: 64 for each cube built. */
    private int gold() {
        var column = trip.columns.get(key);
        assertNotNull(column, "the column is not held");
        int cells = 0;
        for (int cell = 0; cell < 256; cell++) for (int row = 0; row < column.rows(); row++)
            if (column.state(cell & 15, row, cell >> 4).is(Blocks.GOLD_BLOCK)) { cells++; break; }
        return cells;
    }

    private LongOpenHashSet unsure() throws Exception { return new LongOpenHashSet(((FarPlanHeld) trip.get("plannerHeld")).unsure.marked()); }

    /** Up to {@code before} ticks before the server next forgets what is far, which it does every 200. */
    private void untilBeforeSweep(int before) throws Exception {
        do trip.tick(); while (trip.ticks % 200 != 200 - before);
    }

    /** Long enough at home for all to be sure. */
    private void aMinuteAndMore() throws Exception { trip.ticks(1700); }

    /** All that is held of the view is sure, and the server does know the player has it. */
    private void assertAllSure() throws Exception {
        var unsure = unsure();
        var sent = trip.sent();
        int view = 0;
        for (long wanted : (LongOpenHashSet) trip.get("wantedKeys")) {
            if (!trip.columns.containsKey(wanted)) continue;
            view++;
            assertFalse(unsure.contains(wanted));
            assertTrue(sent.contains(wanted));
        }
        assertTrue(view > 500, view + " in the view");
    }

    /** At a small view, and at the usual sharpness. */
    @ParameterizedTest @ValueSource(ints = {4, 11}) void aTripCostsTwoRequestsAColumnAtMost(int sharpness) throws Exception {
        Far.detail(sharpness);
        trip.delay = 25;
        // Some of the first requests are never answered, as when the server has too much to do.
        trip.lost = lost -> lost % 3 == 0 && trip.ticks < 100;
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.ticks(300);
        assertFalse(trip.sent().contains(key));
        build(13, 1);
        trip.askedAt.clear();
        var held = new LongOpenHashSet(trip.columns.keySet());
        trip.go(0, 0);
        trip.settle(3000);
        assertEquals(64, gold(), "shown at once, not after a minute");
        aMinuteAndMore();
        int most = 0, asked = 0, times = 0;
        for (long wanted : FarTrip.view(0, 0)) {
            assertTrue(held.contains(wanted), "all kept");
            var at = trip.askedAt.get(wanted);
            assertNotNull(at, "asked for");
            asked++;
            times += at.size();
            most = Math.max(most, at.size());
            for (int i = 1; i < at.size(); i++) assertTrue(at.getInt(i) - at.getInt(i - 1) >= 200, at + "");
        }
        System.out.println("home after 300 ticks: " + asked + " columns asked for " + times + " times, " + most + " at the most");
        assertTrue(most <= 2, most + " times");
        assertAllSure();
        // What is built now comes of itself.
        trip.asked.clear();
        build(12, 0);
        trip.until("the second cube built there", () -> gold() >= 128);
        assertEquals(128, gold());
        trip.ticks(1500);
        assertEquals(0, trip.asked.size());
    }

    /**
     * Two requests are out, the first lost and the third long in the server's queue, when the second is answered; the
     * third is answered just before the server forgets, and comes once the player is home again and has asked anew.
     */
    @Test void anAnswerFromBeforeTheTripMakesNothingSure() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.ticks(400);
        assertFalse(trip.sent().contains(key));
        trip.askedAt.clear();
        trip.delay = 250;
        trip.lost = lost -> lost == key;
        trip.go(0, 0);
        until(1);
        trip.lost = lost -> false;
        until(2);
        trip.lost = lost -> lost == key;
        until(3);
        trip.go(BESIDE, 0);
        // Until those are no longer remembered, for being over a minute old.
        int from = trip.ticks;
        trip.ticks(1250);
        assertEquals(3, trip.askedAt.get(key).size(), "nobody looks at it");
        assertTrue(trip.ticks - from >= 1200);
        untilBeforeSweep(8);
        trip.server.request(trip.player, new long[] {key});
        trip.until("the column on its way", () -> trip.onItsWay(key));
        trip.go(AWAY, 0);
        trip.tick();
        trip.until("the column forgotten by the server", () -> !trip.sent().contains(key));
        assertTrue(trip.onItsWay(key));
        build(13, 1);
        trip.go(0, 0);
        until(4);
        trip.until("the column off its way", () -> !trip.onItsWay(key));
        trip.ticks(5);
        assertEquals(0, gold(), "from before");
        trip.delay = 0;
        trip.lost = lost -> false;
        aMinuteAndMore();
        assertEquals(64, gold());
        assertAllSure();
    }

    /** Until the column was asked for so many times since this was last cleared. */
    private void until(int times) throws Exception {
        for (int i = 0; i < 3000; i++) {
            var at = trip.askedAt.get(key);
            if (at != null && at.size() >= times) return;
            trip.tick();
        }
        fail("asked for " + trip.askedAt.get(key));
    }

    /** What the server sends of itself is no answer to what is asked for while it is on its way. */
    @Test void anEditPushedJustBeforeTheServerForgetsMakesNothingSure() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        // So that nothing asked for is remembered.
        trip.ticks(1300);
        trip.askedAt.clear();
        trip.delay = 60;
        untilBeforeSweep(20);
        build(13, 1);
        for (int i = 0; i < 15 && !trip.onItsWay(key); i++) trip.tick();
        assertTrue(trip.onItsWay(key));
        trip.go(AWAY, 0);
        trip.tick();
        trip.until("the column forgotten by the server", () -> !trip.sent().contains(key));
        build(12, 0);
        trip.lost = lost -> lost == key;
        trip.go(0, 0);
        until(1);
        assertTrue(trip.onItsWay(key));
        trip.until("the column off its way", () -> !trip.onItsWay(key));
        trip.ticks(5);
        assertEquals(64, gold(), "the first is here, and the second not");
        trip.lost = lost -> false;
        aMinuteAndMore();
        assertEquals(128, gold());
        assertAllSure();
    }

    /** The server goes on counting it as sent, and what it sends of it later is no new land. */
    @Test void whatAJumpThrewAwayBeforeItWasHeldIsNoNewLand() throws Exception {
        trip.installing = false;
        trip.go(0, 0);
        trip.tick();
        trip.until("the column sent, long before the server forgets", () -> trip.sent().contains(key) && trip.ticks % 200 <= 150);
        trip.go(AWAY, 0);
        trip.tick();
        trip.installing = true;
        trip.go(BESIDE, 0);
        trip.ticks(1300);
        assertFalse(trip.columns.containsKey(key));
        assertTrue(trip.sent().contains(key));
        trip.askedAt.clear();
        trip.delay = 60;
        untilBeforeSweep(20);
        build(13, 1);
        for (int i = 0; i < 15 && !trip.onItsWay(key); i++) trip.tick();
        assertTrue(trip.onItsWay(key));
        trip.go(AWAY, 0);
        trip.tick();
        trip.until("the column forgotten by the server", () -> !trip.sent().contains(key));
        build(12, 0);
        trip.lost = lost -> lost == key;
        trip.go(0, 0);
        until(1);
        assertTrue(trip.onItsWay(key));
        trip.until("the column off its way", () -> !trip.onItsWay(key));
        trip.ticks(5);
        assertEquals(64, gold(), "the first is here, and the second not");
        trip.lost = lost -> false;
        aMinuteAndMore();
        assertEquals(128, gold());
        assertAllSure();
    }

    /** Asked for from afar as a stand-in, and answered with the column itself, which comes after the first real request. */
    @Test void anOldAnswerToAStandInsRequestIsNoNewLand() throws Exception {
        trip.go(AWAY, 0);
        trip.ticks(20);
        trip.set("previewPlan", new it.unimi.dsi.fastutil.longs.LongArrayList(new long[] {key}));
        trip.set("previewCursor", 0);
        var ask = java.lang.invoke.MethodHandles.privateLookupIn(FarRenderer.class, java.lang.invoke.MethodHandles.lookup())
                .findVirtual(FarRenderer.class, "askPreviews", java.lang.invoke.MethodType.methodType(void.class));
        try { ask.invoke(trip.renderer); }
        catch (Throwable failed) { throw new AssertionError(failed); }
        var window = (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap) trip.get("previewsAsked");
        assertTrue(window.containsKey(key));
        trip.ticks(230);
        assertFalse(window.containsKey(key), "it takes no more room in the window");
        trip.lost = lost -> lost == key;
        trip.askedAt.clear();
        trip.go(0, 0);
        until(1);
        var old = new SurfacePacketFixtures.Country(0).column(1, 6, 0, true);
        assertTrue(LocalPipe.sendFar(FarRendererFixture.DIMENSION, new LocalPipe.FarColumn(key, old.bottom, null, new short[256], old.packet, false, 0)));
        trip.ticks(30);
        assertTrue(trip.columns.containsKey(key));
        assertFalse(trip.sent().contains(key));
        assertTrue(unsure().contains(key));
        trip.lost = lost -> false;
        aMinuteAndMore();
        assertAllSure();
    }

    /** One that cannot be read is let go of as well: what is held may be old, and what is not is no new land. */
    @Test void whatCannotBeReadMakesAColumnUnsure() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(1300);
        assertAllSure();
        var unsure = ((FarPlanHeld) trip.get("plannerHeld")).unsure;
        int dropped = unsure.droppedCount();
        long nowhere = Far.key(1, 0, 150);
        assertFalse(trip.columns.containsKey(nowhere));
        trip.askedAt.clear();
        var other = new SurfacePacketFixtures.Country(0).column(3, 0, 0, true);
        for (long unread : new long[] {key, nowhere})
            assertTrue(LocalPipe.sendFar(FarRendererFixture.DIMENSION, new LocalPipe.FarColumn(unread, other.bottom, null, new short[256], other.packet, false, 0)));
        trip.ticks(40);
        assertEquals(dropped + 1, unsure.droppedCount());
        assertEquals(1, trip.askedAt.size());
        assertTrue(trip.askedAt.containsKey(key));
        aMinuteAndMore();
        assertAllSure();
    }

    /** Flashback makes one every so often. */
    @Test void snapshotsDoNotKeepAColumnFromBeingSettled() throws Exception {
        // A view left long ago, for the snapshots to leave out.
        trip.go(0, AWAY);
        trip.settle(3000);
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(1300);
        trip.go(AWAY, 0);
        trip.ticks(300);
        assertFalse(trip.sent().contains(key));
        trip.go(0, 0);
        assertTrue(trip.columns.values().stream().anyMatch(column -> column.kept));
        for (int i = 0; i < 2500; i++) {
            if (i % 600 == 0) trip.renderer.snapshot(packet -> {});
            trip.tick();
        }
        assertAllSure();
    }

    /** The game stands still while the server takes the player away and brings them back: no tick sees them there. */
    @Test void awayAndBackWithinOneTickIsATripToo() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(1300);
        trip.go(AWAY, 0);
        for (int i = 0; i < 200; i++) trip.server.tick(List.of(trip.player));
        assertFalse(trip.sent().contains(key));
        build(13, 1);
        trip.go(0, 0);
        trip.renderer.movedTo(AWAY, 0);
        trip.renderer.movedTo(0, 0);
        trip.ticks(100);
        trip.settle(3000);
        assertEquals(64, gold());
        aMinuteAndMore();
        assertAllSure();
    }
}
