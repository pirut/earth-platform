package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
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

/** Going away and back, through the real renderer and the real far server (see {@link FarTrip}). */
@Timeout(1800) // Seconds as a rule, minutes on one busy core.
class FarKeepTest {
    private static final int AWAY = 3_000_000, TWO_MINUTES = 2400;
    @TempDir Path world;
    private FarTrip trip;
    private Minecraft game;
    private Thread renderThread;
    private int hole, detail;

    @BeforeEach void open() throws Exception {
        game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderThread = FarRendererFixture.renderThread(Thread.currentThread());
        hole = Far.hole();
        detail = (Far.outer() - 1) / 2;
        // The smallest view there is: some 2,000 columns.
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

    private FarKept kept() throws Exception { return (FarKept) trip.get("kept"); }

    /** Bytes held beside what the view wants, counted column by column. */
    private long keptBytes() throws Exception {
        var wanted = (LongOpenHashSet) trip.get("wantedKeys");
        return trip.columns.values().stream().filter(column -> !wanted.contains(column.key)).mapToLong(column -> column.ownBytes + column.bytes).sum();
    }

    private void loadAndLeave() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.settle(3000);
        trip.ticks(TWO_MINUTES);
    }

    @Test void comingBackAfterTwoMinutesTheOldViewStandsAtOnceAndNothingIsMeshedAgain() throws Exception {
        loadAndLeave();
        var view = FarTrip.view(0, 0);
        assertEquals(view.size(), trip.drawn(view), "all kept");
        assertTrue(kept().size() >= view.size());
        int meshes = trip.meshes;
        trip.asked.clear();
        trip.go(0, 0);
        trip.tick();
        assertEquals(view.size(), trip.drawn(view));
        trip.settle(3000);
        assertEquals(meshes, trip.meshes, "every column came back the same");
        assertTrue((int) trip.get("unchanged") >= view.size());
        for (long key : view) assertTrue(trip.sent().contains(key), "the server counts on the player to have it again");
        // Awake again, and the place left is laid by in its turn.
        for (long key : view) assertFalse(trip.columns.get(key).kept);
        for (long key : view) assertTrue(trip.columns.get(key).topIndex >= 0);
        // Asked for once, not at every plan; once more after a minute, and then no more.
        assertEquals(new LongOpenHashSet(trip.asked).size(), trip.asked.size());
        trip.asked.clear();
        trip.ticks(300);
        assertEquals(0, trip.asked.size());
        trip.ticks(1300);
        assertTrue(new LongOpenHashSet(trip.asked).containsAll(view));
        assertEquals(new LongOpenHashSet(trip.asked).size(), trip.asked.size());
        trip.asked.clear();
        trip.ticks(300);
        assertEquals(0, trip.asked.size());
    }

    private void build(int cubeX, int cubeZ) throws Exception {
        var cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < 4096; i++) cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.GOLD_BLOCK.defaultBlockState(), false);
        var tag = trip.codec.writeGenerated(cubeX, 14, cubeZ, cube, List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        trip.storage.put(CubeKey.pack(cubeX, 14, cubeZ), tag);
        trip.server.edited(cubeX, cubeZ);
    }

    private boolean gold(long key) {
        var column = trip.columns.get(key);
        assertNotNull(column, "the column is not held");
        for (int cell = 0; cell < 256; cell++) for (int row = 0; row < column.rows(); row++)
            if (column.state(cell & 15, row, cell >> 4).is(Blocks.GOLD_BLOCK)) return true;
        return false;
    }

    @Test void whatWasBuiltThereMeanwhileShows() throws Exception {
        loadAndLeave();
        long key = Far.key(1, 6, 0);
        assertFalse(gold(key));
        assertFalse(trip.sent().contains(key), "the server has forgotten that this player has it");
        build(13, 1);
        trip.ticks(20);
        int meshes = trip.meshes;
        trip.go(0, 0);
        trip.tick();
        assertTrue(trip.columns.get(key).meshed, "the old one is drawn meanwhile");
        trip.settle(3000);
        assertTrue(gold(key));
        assertTrue(trip.meshes > meshes && trip.meshes - meshes < 60, (trip.meshes - meshes) + " meshed for one house");
        // And once more, now that the server knows again.
        build(15, 1);
        trip.ticks(30);
        trip.settle(3000);
        assertTrue(gold(Far.key(1, 7, 0)));
    }

    /** The gap there was before columns were kept longer: away for a few seconds only. */
    @Test void whatWasBuiltThereWhileThePlayerWasGoneForTwentySecondsShows() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.ticks(400);
        long key = Far.key(1, 6, 0);
        assertFalse(trip.sent().contains(key));
        build(13, 1);
        trip.ticks(20);
        trip.go(0, 0);
        trip.settle(3000);
        assertTrue(gold(key));
    }

    /**
     * Asked for at home, on its way while the player goes off, far enough for the server to forget, and arriving once
     * the player is home again: it is from before what was built meanwhile, and says nothing of what the server knows.
     */
    @ParameterizedTest @ValueSource(ints = {3000, AWAY}) void anAnswerOnItsWayWhileThePlayerWasGoneIsNotTheLastWord(int step) throws Exception {
        long key = Far.key(1, 6, 0);
        trip.go(0, 0);
        trip.settle(3000);
        // Off and back, so that all is asked for once more.
        fly(step, 3);
        trip.ticks(400);
        assertFalse(trip.sent().contains(key));
        fly(-step, 3);
        trip.installing = false;
        for (int i = 0; i < 500 && !trip.sent().contains(key); i++) trip.tick();
        assertTrue(trip.sent().contains(key) && trip.requested.containsKey(key), "sent, and not here yet");
        fly(step, 3);
        trip.ticks(220);
        assertFalse(trip.sent().contains(key));
        build(13, 1);
        trip.ticks(20);
        trip.askedAt.clear();
        fly(-step, 3);
        trip.installing = true;
        trip.settle(3000);
        for (int i = 0; i < 300 && !gold(key); i++) trip.tick();
        assertTrue(gold(key));
        assertTrue(trip.sent().contains(key));
        trip.ticks(1500);
        trip.settle(3000);
        for (var at : trip.askedAt.values()) {
            assertTrue(at.size() <= 2, "asked for at " + at);
            assertTrue(at.size() < 2 || at.getInt(1) - at.getInt(0) >= 200, "asked for at " + at);
        }
        assertTrue(trip.askedAt.get(key).size() == 2);
        trip.asked.clear();
        trip.ticks(300);
        assertEquals(0, trip.asked.size(), "and it is not asked for for ever");
    }

    /** The finest level chosen for a player {@code over} blocks above the ground held at a block column. */
    private int chosen(int x, double over) throws Throwable {
        // Not by reflection, which would load every type the renderer's methods name, mixins among them.
        var ground = MethodHandles.privateLookupIn(FarRenderer.class, MethodHandles.lookup())
                .findVirtual(FarRenderer.class, "ground", MethodType.methodType(double.class, int.class, int.class, double.class));
        double at = (double) ground.invokeExact(trip.renderer, x, 8, Double.NaN);
        assertFalse(Double.isNaN(at), "no ground held at " + x);
        trip.renderer.chooseFinest(x, at + over, 8, 0, false);
        return (int) trip.get("finest");
    }

    /**
     * The height here is one where the margin against flapping holds the coarser level for whoever came down from
     * higher up. Coming back by teleport is not coming down: the view is as sharp as the first time.
     */
    @Test void aViewTeleportedBackToIsAsSharpAsTheFirstTime() throws Throwable {
        double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL), over = coarser * 0.9;
        trip.go(0, 0);
        trip.settle(3000);
        assertEquals(Far.MIN_LEVEL, chosen(8, over));
        trip.go(20000, 0);
        trip.settle(3000);
        assertTrue(chosen(20008, coarser * 8) > Far.MIN_LEVEL + 1);
        trip.go(0, 0);
        trip.settle(3000);
        assertEquals(Far.MIN_LEVEL, chosen(8, over));
        // Straight up and down again, without going anywhere else.
        assertTrue(chosen(8, coarser * 8) > Far.MIN_LEVEL + 1);
        assertEquals(Far.MIN_LEVEL, chosen(8, over));
        // Where the player only moved, the margin still holds.
        assertEquals(Far.MIN_LEVEL + 1, chosen(8, coarser * 1.1));
        assertEquals(Far.MIN_LEVEL + 1, chosen(8, over));
    }

    /** A column of stone {@code height} blocks tall from 0, under the block column (8, 8). */
    private static FarRenderer.Column stone(int level, int height) {
        int rows = height / Far.voxel(level);
        var sections = new LevelChunkSection[(rows + 15) / 16];
        for (int s = 0; s < sections.length; s++) sections[s] = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < rows * 256; i++) sections[i >> 12].setBlockState(i & 15, i >> 8 & 15, i >> 4 & 15, Blocks.STONE.defaultBlockState(), false);
        return new FarRenderer.Column(Far.key(level, 0, 0), 0, sections, new char[256], null, null, false);
    }

    @SuppressWarnings("unchecked") private FarPlaces<FarRenderer.Column> places() throws Exception {
        return (FarPlaces<FarRenderer.Column>) trip.get("places");
    }

    private int choose(double x, double y) throws Exception {
        trip.renderer.chooseFinest(x, y, 8, 0, false);
        return (int) trip.get("finest");
    }

    /** Columns are put in one by one, so the ground can come after the arrival, and coarse before fine. */
    @Test void groundThatLoadsAfterTheArrivalDoesNotLeaveTheViewCoarse() throws Exception {
        double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL), y = coarser * 2 - 3;
        assertEquals(1, choose(8, y), "no ground yet");
        places().add(stone(2, 12));
        assertEquals(2, choose(8, y), "coarse ground, far below");
        places().add(stone(1, (int) (y - coarser * 0.9) & ~1));
        assertEquals(1, choose(8, y), "the ground is nearer than that, within the margin");
        assertEquals(1, choose(8, y));
    }

    /** Ground read from two levels that disagree, as their columns come and go, settles on one level. */
    @Test void columnsComingAndGoingDoNotMakeTheLevelFlap() throws Exception {
        double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL), y = 152;
        int near = (int) (y - coarser * 0.9) & ~3, far = (int) (y - coarser * 1.1) & ~3;
        assertTrue(y - near >= coarser * 0.8 && y - near < coarser && y - far >= coarser);
        // The finer says far, the coarser near.
        var fine = stone(1, far);
        var rough = stone(2, near);
        places().add(rough);
        places().add(fine);
        assertEquals(2, choose(8, y));
        for (int i = 0; i < 3; i++) {
            places().remove(fine);
            assertEquals(2, choose(8, y), "the coarser ground alone");
            places().add(fine);
            assertEquals(2, choose(8, y), "the finer ground back");
        }
        places().remove(fine);
        places().remove(rough);
        // The finer says near, the coarser far, after an arrival somewhere else and back.
        choose(20000, y);
        fine = stone(1, near);
        rough = stone(2, far);
        places().add(rough);
        places().add(fine);
        assertEquals(1, choose(8, y));
        places().remove(fine);
        assertEquals(2, choose(8, y), "the coarser ground alone");
        for (int i = 0; i < 3; i++) {
            places().add(fine);
            assertEquals(2, choose(8, y), "the finer ground back, within the margin");
            places().remove(fine);
            assertEquals(2, choose(8, y));
        }
    }

    /** The player of {@link #chooseFinest}: where it stands, and the block column it flies from and back to. */
    private double atX = 8, atY;

    /** Moves there in ticks of at most {@code step} blocks, choosing the level in each. */
    private void move(double x, double y, double step) throws Exception {
        while (atX != x || atY != y) {
            atX += Math.clamp(x - atX, -step, step);
            atY += Math.clamp(y - atY, -step, step);
            choose(atX, atY);
        }
    }

    /** Stays for {@code ticks}, and returns the level then. */
    private int stay(int ticks) throws Exception {
        for (int i = 0; i < ticks; i++) choose(atX, atY);
        return (int) trip.get("finest");
    }

    /** The columns of the view planned and drawn here once it stands whole at the level chosen. */
    private LongOpenHashSet view() throws Exception {
        FarTrip.finestLevel = (int) trip.get("finest");
        trip.settle(3000);
        return new LongOpenHashSet((LongOpenHashSet) trip.get("wantedKeys"));
    }

    /** Arrives over the block column (8, 8), {@code over} blocks above its ground, and returns the ground's height. */
    private double arrive(double over) throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        double ground = -trip.renderer.chooseFinest(8, 0, 8, 0, false);
        atX = 8;
        atY = ground + over;
        choose(atX, atY);
        return ground;
    }

    /** The same place and height give the same view, however one got there. */
    @Test void theSamePlaceAndHeightGiveTheSameViewHoweverOneGotThere() throws Exception {
        int before = FarTrip.finestLevel;
        try {
            double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL), over = coarser * 0.9;
            double ground = arrive(over);
            var first = view();
            assertEquals(Far.MIN_LEVEL, FarTrip.finestLevel);

            // Straight up and down again: the margin holds on the way, and lets go once at rest.
            move(8, ground + coarser * 8, 20);
            var high = view();
            assertNotEquals(first, high);
            move(8, ground + over, 20);
            assertEquals(Far.MIN_LEVEL + 1, (int) trip.get("finest"), "just come down");
            assertEquals(Far.MIN_LEVEL + 1, stay(FarRenderer.REST_TICKS - 2));
            assertEquals(Far.MIN_LEVEL, stay(3));
            assertEquals(first, view(), "up and down");

            // Away at height and back.
            move(8, ground + coarser * 8, 20);
            move(6000, ground + coarser * 8, 200);
            move(8, ground + coarser * 8, 200);
            move(8, ground + over, 20);
            assertEquals(Far.MIN_LEVEL, stay(FarRenderer.REST_TICKS + 1));
            assertEquals(first, view(), "away and back");

            // There by teleport.
            choose(20000, ground + coarser * 8);
            choose(8, ground + over);
            assertEquals(Far.MIN_LEVEL, (int) trip.get("finest"));
            assertEquals(first, view(), "teleport");
        } finally {
            FarTrip.finestLevel = before;
        }
    }

    /** Barely moving counts as rest, flying does not. */
    @Test void onlyASlowPlayerLosesTheMargin() throws Exception {
        double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL);
        arrive(coarser * 1.1);
        assertEquals(Far.MIN_LEVEL + 1, (int) trip.get("finest"));
        double y = atY - coarser * 0.2, x = atX;
        move(x, y, 1);
        for (int i = 0; i < FarRenderer.REST_TICKS * 3; i++) assertEquals(Far.MIN_LEVEL + 1, choose(x + (i % 2) * 0.5, y), "flying");
        int level = 0;
        for (int i = 0; i <= FarRenderer.REST_TICKS; i++) level = choose(x + (i % 2) * 0.2, y);
        assertEquals(Far.MIN_LEVEL, level, "barely moving");
    }

    /** A paused player stands still and keeps its speed: the level its speed holds coarser stays. */
    @Test void aPlayerStandingStillWithSpeedIsNotAtRest() throws Exception {
        arrive(100);
        trip.renderer.chooseFinest(atX, atY, 8, 1000, false);
        int fast = (int) trip.get("finest");
        for (int i = 0; i < FarRenderer.REST_TICKS * 3; i++) {
            trip.renderer.chooseFinest(atX, atY, 8, 500, false);
            assertEquals(fast, (int) trip.get("finest"), "tick " + i);
        }
        assertEquals(Far.MIN_LEVEL, stay(FarRenderer.REST_TICKS + 1), "at rest once the speed is gone");
    }

    /** The edge a farther distance adds waits behind the stand-ins of the rings near by; the backdrop inside it does not. */
    @Test void theStandInsOfAFartherEdgeComeAfterTheRingsNearBy() {
        int before = Far.detail();
        try {
            Far.detail(22);
            // Looking south, at columns straight ahead.
            long ring = FarRenderer.standInOrder(Far.key(3, 0, 12), 0, 0, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer());
            long backdrop = FarRenderer.standInOrder(Far.key(Far.MAX_LEVEL, 0, 23), 0, 0, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer());
            long edge = FarRenderer.standInOrder(Far.key(Far.MAX_LEVEL, 0, 24), 0, 0, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer());
            long middle = FarRenderer.standInOrder(Far.key(3, 0, 1), 0, 0, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer());
            long behind = FarRenderer.standInOrder(Far.key(Far.MAX_LEVEL, 0, -2), 0, 0, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer());
            assertTrue(backdrop < ring && ring < edge && edge < middle && middle < behind, backdrop + " " + ring + " " + edge + " " + middle + " " + behind);
        } finally {
            Far.detail(before);
        }
    }

    /** What the finished plan asks for, in its order: the rings near by before the edge, and the edge all the same. */
    @Test void thePlanAsksForTheEdgesStandInsAfterTheRingsNearBy() {
        int before = Far.detail();
        try {
            Far.detail(22);
            int outer = Far.outer(), backdrop = Far.DEFAULT_OUTER;
            // Standing still, and moved on by more than a column of the coarsest level.
            for (int bx : new int[] {8, 3 * Far.width(Far.MAX_LEVEL) + 8}) {
                // The near gate shut: the ground round the player is still missing, so only the backdrop is asked for.
                var shut = previews(bx, Far.MIN_LEVEL, false);
                assertTrue(shut.size() > 0);
                for (long key : shut) assertTrue(Far.level(key) >= 7 && fromPlayer(key, bx) <= backdrop, Far.level(key) + " " + fromPlayer(key, bx));
                // Open, whenever that is: the rings near by, then the edge, all of it. What is in view comes first, as
                // ever, so the order is looked at among that.
                var open = previews(bx, Far.MIN_LEVEL, true);
                int firstEdge = -1, lastRing = -1, edge = 0;
                for (int i = 0; i < open.size(); i++) {
                    long key = open.getLong(i);
                    boolean past = Far.level(key) == Far.MAX_LEVEL && fromPlayer(key, bx) > backdrop;
                    boolean seen = FarRenderer.standInOrder(key, bx, 8, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer()) < 4L << 40;
                    if (past) {
                        edge++;
                        if (seen && firstEdge < 0) firstEdge = i;
                    } else if (seen && Far.level(key) < 7) lastRing = i;
                }
                assertEquals((2 * outer + 1) * (2 * outer + 1) - (2 * backdrop + 1) * (2 * backdrop + 1), edge);
                assertTrue(lastRing >= 0 && lastRing < firstEdge, "last ring " + lastRing + ", first of the edge " + firstEdge);
            }
        } finally {
            Far.detail(before);
        }
    }

    private static int fromPlayer(long key, int bx) {
        return Math.max(Math.abs(Far.x(key) - Far.column(bx, Far.level(key))), Math.abs(Far.z(key) - Far.column(8, Far.level(key))));
    }

    /**
     * High up the finest level drawn is the backdrop's, and the edge's columns are of the two finest: they have no say
     * in when the ground near by is in, so the edge is asked for as soon as that is.
     */
    @Test void highUpTheEdgeDoesNotWaitForItsOwnRealColumns() {
        int before = Far.detail();
        try {
            for (int detail : new int[] {22, 48}) {
                Far.detail(detail);
                var added = added(Far.BACKDROP_LEVEL);
                var asked = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(previews(8, Far.BACKDROP_LEVEL, true));
                assertTrue(added.size() > 0 && asked.containsAll(added), "distance " + detail + ": the edge");
            }
        } finally {
            Far.detail(before);
        }
    }

    /** With the extreme choices the level under the coarsest widens with the distance too: that is edge as well. */
    @Test void everythingAFartherDistanceAddsWaitsForTheRingsNearBy() {
        int before = Far.detail();
        try {
            Far.detail(48);
            Far.sharpness(4.0);
            var added = added(Far.MIN_LEVEL);
            assertTrue(added.longStream().anyMatch(key -> Far.level(key) < Far.MAX_LEVEL), "precondition");
            for (long key : previews(8, Far.MIN_LEVEL, false)) assertTrue(!added.contains(key), "asked with the ground missing");
            var open = previews(8, Far.MIN_LEVEL, true);
            int firstAdded = -1, lastRing = -1, seenAdded = 0;
            for (int i = 0; i < open.size(); i++) {
                long key = open.getLong(i);
                boolean seen = FarRenderer.standInOrder(key, 8, 8, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer()) < 4L << 40;
                if (added.contains(key)) seenAdded++;
                if (!seen) continue;
                if (added.contains(key)) { if (firstAdded < 0) firstAdded = i; }
                else if (Far.level(key) < Far.MAX_LEVEL) lastRing = i;
            }
            assertTrue(seenAdded > 0 && new it.unimi.dsi.fastutil.longs.LongOpenHashSet(open).containsAll(added), "all of it, in the end");
            assertTrue(lastRing >= 0 && lastRing < firstAdded, "last ring " + lastRing + ", first added " + firstAdded);
        } finally {
            Far.detail(before);
            Far.sharpness(1.0);
        }
    }

    /** The columns at (8, 8) that are not there at the default distance. */
    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet added(int finest) {
        var out = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        Far.around(8, 8, finest, Far.hole(), Far.outer(), out::add);
        Far.around(8, 8, finest, Far.hole(), Far.DEFAULT_OUTER, out::remove);
        return out;
    }

    /** The stand-ins a plan asks for at (bx, 8), with the two finest levels' columns held or not: those the default distance has. */
    private static it.unimi.dsi.fastutil.longs.LongArrayList previews(int bx, int finest, boolean near) {
        var columns = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<FarRenderer.Column>();
        if (near) new Far.Window(bx, 8, finest, Far.hole(), Math.min(Far.outer(), Far.DEFAULT_OUTER)).forEach(key -> {
            if (Far.level(key) <= finest + 1 && !Far.refined(Far.level(key), Far.x(key), Far.z(key), bx, 8, finest))
                columns.put(key, new FarRenderer.Column(key, 0, new net.minecraft.world.level.chunk.LevelChunkSection[0], new char[256], null, null, false));
        });
        var none = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        return new FarRenderer.PlanSnapshot(bx, 8, null, finest, Far.hole(), Far.outer(), 0, 1, null,
                net.minecraft.world.phys.Vec3.ZERO, 0, 0, FarZoom.Motion.STILL, 0, 0, null, columns, none, none, none, none, true,
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(), 0, new FarRenderer.PlanResult(), null, false, java.util.List.of()).compute().out().previews;
    }

    /** A height that swings a few blocks over a threshold, or crosses it slowly, changes the level once at most. */
    @Test void aHeightRoundAThresholdDoesNotFlap() throws Exception {
        double coarser = (double) Far.hole() * Far.width(Far.MIN_LEVEL);
        double threshold = arrive(coarser - 3) + coarser;
        assertEquals(Far.MIN_LEVEL, (int) trip.get("finest"));
        int changes = 0, level = Far.MIN_LEVEL;
        // Up and down, three blocks each way, every two to eight seconds.
        for (int period = 40; period <= 160; period += 40) {
            for (int i = 0; i < period * 10; i++) {
                int now = choose(atX, threshold + 3 * Math.sin(2 * Math.PI * i / period));
                if (now != level) changes++;
                level = now;
            }
        }
        assertEquals(1, changes, "swinging");
        // A block in a second, up through it and down again.
        atY = threshold - 3;
        assertEquals(Far.MIN_LEVEL, stay(FarRenderer.REST_TICKS + 1));
        changes = 0;
        level = Far.MIN_LEVEL;
        for (int i = -120; i <= 120; i++) {
            int now = choose(atX, threshold + 3 - Math.abs(i) * 0.05);
            if (now != level) changes++;
            level = now;
        }
        assertEquals(1, changes, "up through the threshold");
        assertEquals(Far.MIN_LEVEL + 1, level, "not yet down for long enough");
        for (int i = 0; i < 600; i++) {
            int now = choose(atX, threshold - 3 - i * 0.05);
            if (now != level) changes++;
            level = now;
        }
        assertEquals(2, changes, "and back down");
        assertEquals(Far.MIN_LEVEL, level);
    }

    /** In steps, the first shorter than {@link FarRenderer#leaveBehind} takes for a jump. */
    private void fly(int step, int steps) throws Exception {
        for (int i = 0; i < steps; i++) {
            trip.go(trip.bx + step, 0);
            trip.tick();
        }
    }

    /** A replay recorded from a snapshot has only what is sent after it, besides what is in it. */
    @Test void whatASnapshotForAReplayLeavesOutIsAskedForAgain() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(3000, 0);
        trip.settle(3000);
        trip.ticks(1400);
        var left = new LongOpenHashSet();
        for (var column : trip.columns.values()) if (column.kept) left.add(column.key);
        var sure = new LongOpenHashSet(left);
        sure.removeAll(((FarPlanHeld) trip.get("plannerHeld")).unsure.marked());
        assertTrue(sure.size() > 100, sure.size() + " left behind that the server still counts on");
        trip.renderer.snapshot(packet -> {});
        trip.asked.clear();
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(20);
        trip.settle(3000);
        for (long key : left) if (((LongOpenHashSet) trip.get("wantedKeys")).contains(key)) assertTrue(trip.asked.contains(key));
    }

    @Test void aSmallBudgetKeepsTheCoarserLevelsOfAViewWhole() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        long view = keptBytes(trip.columns.keySet());
        trip.set("keep", new FarKeepBudget(view * 6 / 10));
        trip.go(AWAY, 0);
        trip.settle(3000);
        trip.ticks(200);
        assertTrue(keptBytes() > view / 2, keptBytes() + " of " + view);
        var own = FarTrip.view(0, 0);
        int drawable = trip.drawable(own, 0, 0);
        assertTrue(drawable * 100 >= 50 * own.size(), drawable + " of " + own.size());
        // All of the levels from some one up, and none below.
        int[] held = new int[Far.MAX_LEVEL + 1], all = new int[Far.MAX_LEVEL + 1];
        for (long key : own) {
            all[Far.level(key)]++;
            if (trip.columns.containsKey(key)) held[Far.level(key)]++;
        }
        int partly = 0;
        for (int level = Far.MIN_LEVEL; level <= Far.MAX_LEVEL; level++) {
            if (held[level] > 0 && held[level] < all[level]) partly++;
            if (level > Far.MIN_LEVEL && held[level - 1] > 0) assertEquals(all[level], held[level]);
        }
        assertTrue(partly <= 1);
    }

    private long keptBytes(it.unimi.dsi.fastutil.longs.LongSet of) {
        return trip.columns.values().stream().filter(column -> of.contains(column.key)).mapToLong(column -> column.ownBytes + column.bytes).sum();
    }

    /** The same, for columns whose answers were here already when the snapshot was made, and put in only after it. */
    @Test void whatWaitedToBePutInAtASnapshotIsAskedForAgain() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(1300);
        var view = FarTrip.view(0, 0);
        trip.go(3000, 0);
        trip.settle(3000);
        trip.ticks(1400);
        var left = new LongOpenHashSet();
        for (long key : view) if (trip.columns.get(key).kept) left.add(key);
        assertTrue(left.size() > 100);
        // As if asked for again just before.
        var asks = (FarAsks) trip.get("asks");
        asks.asked(new it.unimi.dsi.fastutil.longs.LongArrayList(left), trip.ticks);
        trip.renderer.snapshot(packet -> {});
        var changed = (FarPlanColumns<?>) trip.get("changedColumns");
        for (long key : left) changed.answered(key, false, asks.first(key, trip.ticks), asks.last(key, trip.ticks), trip.ticks);
        trip.asked.clear();
        trip.go(0, 0);
        trip.settle(3000);
        // Not within ten seconds of the last time.
        trip.ticks(230);
        trip.settle(3000);
        var asked = new LongOpenHashSet(trip.asked);
        for (long key : left) assertTrue(asked.contains(key));
    }

    /** All of a view wanted again and none of it woken yet, as in the tick a player comes home with no room to spare. */
    @Test void takingAWholeViewBackIntoUseIsSharedOutOverTicks() throws Exception {
        loadAndLeave();
        int before = kept().size();
        assertTrue(before > 4 * 512);
        trip.set("wantedKeys", new LongOpenHashSet(trip.columns.keySet()));
        trip.set("keep", new FarKeepBudget(0));
        trip.set("ticks", ++trip.ticks);
        trip.renderer.evictSlice();
        int woken = before - kept().size();
        assertTrue(woken > 0 && woken <= 4 * 512, woken + " in one tick");
        assertEquals(before, kept().size() + woken);
    }

    @Test void aColumnLeftAgainBeforeItWasWokenStaysLaidBy() throws Exception {
        loadAndLeave();
        int before = kept().size();
        var waking = (it.unimi.dsi.fastutil.longs.LongArrayList) trip.get("waking");
        waking.addAll(FarTrip.view(0, 0));
        trip.tick();
        assertTrue(waking.isEmpty() || waking.size() < FarTrip.view(0, 0).size());
        assertEquals(before, kept().size());
    }

    /** What the renderer counts as kept. */
    private long tracked() throws Exception {
        return (long) trip.get("ownBytes") + (long) trip.get("vertexBytes") - (long) trip.get("wantedBytes");
    }

    @Test void theColumnsKeptAreAskedForAfterAllThoseMissing() throws Exception {
        loadAndLeave();
        var gone = new LongOpenHashSet();
        var view = FarTrip.view(0, 0);
        for (int i = 0; i < view.size(); i += 3) {
            trip.call("evict", trip.columns.get(view.getLong(i)));
            gone.add(view.getLong(i));
        }
        trip.asked.clear();
        trip.go(0, 0);
        trip.settle(3000);
        // The first time of each: a new plan tells the server the order anew of all it has not sent yet.
        var asked = new it.unimi.dsi.fastutil.longs.LongArrayList(new it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet(trip.asked));
        int lastMissing = -1, firstKept = Integer.MAX_VALUE;
        for (int i = 0; i < asked.size(); i++) {
            if (gone.contains(asked.getLong(i))) lastMissing = i;
            else firstKept = Math.min(firstKept, i);
        }
        assertTrue(lastMissing >= gone.size() - 1);
        assertTrue(firstKept > lastMissing, firstKept + " before " + lastMissing);
    }

    @Test void flyingOnAndOnMemoryStaysWithinTheBudget() throws Exception {
        // The least there is, full from the start: the player leaves two places for a third, and flies on from there.
        long budget = FarKeepBudget.LEAST;
        trip.set("keep", new FarKeepBudget(budget));
        for (int place = 2; place > 0; place--) {
            trip.go(-place * AWAY, 0);
            trip.settle(3000);
        }
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(100);
        assertTrue(keptBytes() > budget * 9 / 10, keptBytes() + " kept: the room is used");
        long most = 0;
        int over = 0, longestOver = 0;
        // 600 blocks a second.
        for (int tick = 0; tick < 900; tick++) {
            trip.go(trip.bx + 30, 0);
            trip.tick();
            long now = keptBytes();
            assertEquals(now, tracked(), "counted right at every tick, plans being made meanwhile");
            most = Math.max(most, now);
            longestOver = Math.max(longestOver, over = now > budget ? over + 1 : 0);
        }
        assertTrue(kept().size() > 0);
        // What one plan leaves behind comes on top, rows of several levels at once at the worst, and is gone in a few ticks.
        assertTrue(longestOver <= 10, longestOver + " ticks over");
        assertTrue(most <= budget * 11 / 10, most + " kept");
        assertTrue(most > budget * 9 / 10, most + " kept: the room is used");
        System.out.println("flight: " + most + " bytes kept at the most, of " + budget + ", over that for " + longestOver + " ticks at the longest");
        // The count kept as columns come and go is the one found by counting.
        assertEquals(trip.columns.values().stream().mapToLong(column -> column.ownBytes).sum(), trip.get("ownBytes"));
        assertEquals(trip.columns.values().stream().mapToLong(column -> column.bytes).sum(), trip.get("vertexBytes"));
        trip.settle(3000);
        trip.ticks(30);
        assertEquals(keptBytes(), tracked());
    }

    @Test void theLongestUnwantedGoFirst() throws Exception {
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.settle(3000);
        trip.go(2 * AWAY, 0);
        trip.settle(3000);
        trip.ticks(1400);
        var first = FarTrip.view(0, 0);
        var second = FarTrip.view(AWAY, 0);
        assertEquals(first.size(), trip.drawn(first));
        // Room for a little more than one of the two.
        trip.set("keep", new FarKeepBudget(keptBytes() * 5 / 8));
        trip.ticks(200);
        assertEquals(second.size(), trip.drawn(second));
        assertTrue(trip.drawn(first) < first.size() / 2, trip.drawn(first) + " of " + first.size());
    }

    @Test void whatChangedTheMeshesMeanwhileIsMeshedOnComingBack() throws Exception {
        loadAndLeave();
        int meshes = trip.meshes, held = trip.columns.size() - kept().size();
        // As after a resource reload.
        for (var column : trip.columns.values()) trip.call("renew", column);
        trip.settle(3000);
        assertEquals(held, trip.meshes - meshes, "those kept wait");
        meshes = trip.meshes;
        var view = FarTrip.view(0, 0);
        trip.go(0, 0);
        trip.settle(3000);
        assertTrue(trip.meshes - meshes >= view.size());
        for (long key : view) assertFalse(trip.columns.get(key).outdated);
    }

    @Test void aReplayKeepsWhatItKeptAndAsksForNothingAgain() throws Exception {
        FarRendererFixture.game(FarRendererFixture.replay());
        loadAndLeave();
        assertEquals(0, kept().size());
        assertEquals(FarTrip.view(0, 0).size(), trip.drawn(FarTrip.view(0, 0)));
        trip.asked.clear();
        trip.go(0, 0);
        trip.settle(3000);
        assertEquals(0, trip.asked.size());
    }

    @Test void leavingTheWorldLeavesNothing() throws Exception {
        loadAndLeave();
        assertTrue(kept().size() > 0);
        trip.renderer.close();
        assertEquals(0, kept().size());
        assertEquals(0, trip.columns.size());
        assertEquals(0L, trip.get("ownBytes"));
        assertEquals(0L, trip.get("vertexBytes"));
    }

    // The parts -----------------------------------------------------------------------------------

    @Test void theBudgetFitsTheMachine() {
        long gib = 1L << 30, mib = 1L << 20;
        assertEquals(448 * mib, FarKeepBudget.standard(8 * gib, 32 * gib, false));
        assertEquals(448 * mib, FarKeepBudget.standard(4 * gib, 0, false));
        assertEquals(256 * mib, FarKeepBudget.standard(2 * gib, 16 * gib, false));
        assertEquals(256 * mib, FarKeepBudget.standard(8 * gib, 8 * gib, false));
        assertEquals(128 * mib, FarKeepBudget.standard(8 * gib, 8 * gib, true));
        assertEquals(224 * mib, FarKeepBudget.standard(4 * gib, 36 * gib, true));
        assertEquals(FarKeepBudget.LEAST, FarKeepBudget.standard(gib / 4, 2 * gib, true));
        assertTrue(FarKeepBudget.here().bytes() >= FarKeepBudget.LEAST);
        var budget = new FarKeepBudget(100 * mib);
        assertEquals(mib, budget.over(101 * mib, 10, 1000));
        assertTrue(budget.over(99 * mib, 10, 1000) < 0);
        assertTrue(budget.over(mib, FarKeepBudget.COLUMNS + 1, 1000) > 0, "however small");
        assertTrue(FarKeepBudget.columns(59_000) >= 4000);
    }

    @Test void nothingIsKeptWhereThePlayerSaysSo() {
        String before = System.getProperty("earthplatform.far.keepMb");
        try {
            System.setProperty("earthplatform.far.keepMb", "0");
            assertEquals(0, FarKeepBudget.here().bytes());
            System.setProperty("earthplatform.far.keepMb", "20");
            assertEquals(20 << 20, FarKeepBudget.here().bytes());
        } finally {
            if (before == null) System.clearProperty("earthplatform.far.keepMb");
            else System.setProperty("earthplatform.far.keepMb", before);
        }
    }

    private static final int NONE = FarAsks.NONE, LONGEST = FarAsks.LONGEST;

    @Test void aColumnFarAwayIsAskedForOnComingHomeAndOnceMoreAfterAMinute() {
        var unsure = new FarUnsure();
        long key = Far.key(3, 0, 0);
        var held = new LongOpenHashSet(new long[] {key});
        int width = Far.width(3), edge = FarUnsure.reach(3) * width;
        unsure.stood(held, new int[] {1, 0, 0, 2, edge, 0});
        assertFalse(unsure.ask(key, true, 0, 0, 2), "never out of the server's sight");
        // Only passed through, between two plans.
        unsure.stood(held, new int[] {3, 0, 0, 4, edge + width, 0, 5, 0, 0});
        assertFalse(unsure.ask(key, false, edge + width, 0, 5), "not while it is far, still looked at through a zoom");
        assertTrue(unsure.ask(key, false, 0, 0, 5));
        assertTrue(unsure.ask(key, false, 0, 0, 6), "until it comes");
        unsure.answered(key, false, 5, 5, 8);
        assertFalse(unsure.ask(key, true, 0, 0, 8), "it is shown");
        assertFalse(unsure.ask(key, true, 0, 0, 4 + LONGEST));
        assertTrue(unsure.ask(key, true, 0, 0, 5 + LONGEST));
        assertTrue(unsure.ask(key, true, 0, 0, 300 + LONGEST), "until it comes");
        unsure.answered(key, false, 5, 5 + LONGEST, 7 + LONGEST);
        assertEquals(0, unsure.size());
        // Zoomed in on again after a while: asked for from afar, once.
        unsure.stood(held, new int[] {2000, 2 * edge, 0});
        assertTrue(unsure.ask(key, true, 2 * edge, 0, 2000));
        unsure.answered(key, false, 2000, 2000, 2001);
        unsure.stood(held, new int[] {2002, 2 * edge, 0});
        assertFalse(unsure.ask(key, false, 2 * edge, 0, 2002));
        assertTrue(unsure.ask(key, false, 0, 0, 2003), "and again on going there");
    }

    /** What comes before anything was asked for at home is from before, and it is still to be asked for at once. */
    @Test void whatComesBeforeItWasAskedForAtHomeLeavesItToBeAskedFor() {
        var unsure = new FarUnsure();
        long key = Far.key(0, 20, 0);
        var held = new LongOpenHashSet(new long[] {key});
        unsure.stood(held, new int[] {10, 0, 0});
        unsure.stood(held, new int[] {20, 3_600_000, 0});
        unsure.stood(held, new int[] {30, 0, 0});
        unsure.answered(key, false, 15, 15, 31);
        assertTrue(unsure.ask(key, false, 0, 0, 31));
        // Asked for by now; but it may be the one from before that came.
        unsure.answered(key, false, 15, 32, 33);
        assertEquals(1, unsure.size());
        assertFalse(unsure.ask(key, false, 0, 0, 33));
        // One nobody asked for does as well as any, late enough.
        unsure.answered(key, false, NONE, NONE, 29 + LONGEST);
        assertEquals(1, unsure.size());
        unsure.answered(key, false, NONE, NONE, 30 + LONGEST);
        assertEquals(0, unsure.size());
    }

    @Test void newLandIsSureAtOnceIfThePlayerWasThereSinceItWasFirstAskedFor() {
        var unsure = new FarUnsure();
        var none = new LongOpenHashSet();
        long key = Far.key(1, 6, 0);
        unsure.stood(none, new int[] {10, 0, 0, 20, 20_000, 0, 31, 0, 0});
        unsure.answered(key, true, 31, 31, 33);
        assertEquals(0, unsure.size());
        // From the first request on, for it may be that one's answer.
        for (int first : new int[] {15, 21, 30}) {
            unsure = new FarUnsure();
            unsure.stood(none, new int[] {10, 0, 0, 20, 20_000, 0, 31, 0, 0});
            unsure.answered(key, true, first, 32, 33);
            assertEquals(1, unsure.size(), "first asked for at " + first);
            assertFalse(unsure.ask(key, false, 0, 0, 40));
            assertTrue(unsure.ask(key, false, 0, 0, 31 + LONGEST));
        }
        // Never asked for, that is known of.
        unsure = new FarUnsure();
        unsure.stood(none, new int[] {10, 0, 0, 20, 20_000, 0, 31, 0, 0});
        unsure.answered(key, true, NONE, NONE, 33);
        assertEquals(1, unsure.size());
        assertTrue(unsure.ask(key, false, 0, 0, 33));
        // Come from what was still asked for from afar, by an old list, the player being there yet.
        unsure = new FarUnsure();
        unsure.stood(none, new int[] {50, 20_000, 0});
        unsure.answered(key, true, 50, 50, 50);
        assertEquals(1, unsure.size());
    }

    /** The server may have sent it before the request, as it does not know. */
    @Test void whatWasHeldBeforeAndThrownAwayIsNoNewLand() {
        var unsure = new FarUnsure();
        var none = new LongOpenHashSet();
        long key = Far.key(1, 6, 0);
        unsure.stood(none, new int[] {10, 0, 0});
        unsure.dropped(key);
        unsure.stood(none, new int[] {20, 20_000, 0, 31, 0, 0});
        unsure.answered(key, true, 31, 31, 33);
        assertEquals(1, unsure.size());
        assertTrue(unsure.ask(key, false, 0, 0, 31 + LONGEST));
        // Once the player has been far from it for long, nothing sent before can come any more.
        unsure = new FarUnsure();
        unsure.stood(none, new int[] {10, 0, 0});
        unsure.dropped(key);
        for (int tick = 20; tick < 6000; tick += 10) unsure.stood(none, new int[] {tick, 20_000, 0});
        unsure.stood(none, new int[] {6000, 0, 0});
        unsure.answered(key, true, 6001, 6001, 6003);
        assertEquals(0, unsure.size());
    }

    /** Thrown away just before a look, at 4810: the server, which has yet to forget it, sends what was built. */
    @ParameterizedTest @ValueSource(booleans = {false, true}) void oneThrownAwayJustBeforeALookIsNoNewLandAfterIt(boolean tooMany) {
        var unsure = new FarUnsure();
        var none = new LongOpenHashSet();
        long key = Far.key(1, 6, 0);
        for (int tick = 10; tick <= 4800; tick += 10) unsure.stood(none, new int[] {tick, 20_000, 0});
        unsure.dropped(key);
        if (tooMany) for (int i = 0; i < FarUnsure.MOST_DROPPED; i++) unsure.dropped(Far.key(0, i, 5000));
        for (int tick = 4810; tick <= 5100; tick += 10) unsure.stood(none, new int[] {tick, 20_000, 0});
        unsure.stood(none, new int[] {5110, 0, 0, 5130, 0, 0});
        unsure.answered(key, true, 5120, 5120, 5130);
        assertEquals(1, unsure.size());
    }

    /** It is told of no place the player stood at. */
    @Test void aReplayNotesNothingThrownAway() {
        for (boolean replay : new boolean[] {true, false}) {
            var known = new FarPlanHeld();
            var held = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<String>();
            for (int plan = 0; plan < 100; plan++) {
                var batch = new FarPlanColumns<String>();
                long key = Far.key(1, plan, 0), last = Far.key(1, plan - 1, 0);
                batch.set(key, "x", true);
                batch.answered(key, true, NONE, NONE, plan);
                if (plan > 0) batch.set(last, null, false);
                batch.dropped(Far.key(1, plan, 5));
                batch.apply(held, new LongOpenHashSet(), known, replay ? new int[0] : new int[] {plan, 0, 0}, plan);
            }
            assertEquals(replay ? 0 : 199, known.unsure.droppedCount());
        }
    }

    /** Too many to note: any may be one of them, until the player has been far from it for long. */
    @Test void tooManyThrownAwayAreForgottenAndNoneTakenForNew() {
        var unsure = new FarUnsure();
        var none = new LongOpenHashSet();
        long key = Far.key(1, 6, 0), away = Far.key(1, 600_000 / 32, 0);
        unsure.stood(none, new int[] {10, 0, 0});
        unsure.dropped(key);
        for (int i = 0; i < FarUnsure.MOST_DROPPED; i++) {
            unsure.dropped(Far.key(0, i, 5000));
            assertTrue(unsure.droppedCount() <= FarUnsure.MOST_DROPPED);
        }
        assertTrue(unsure.droppedCount() < 10);
        unsure.stood(none, new int[] {20, 20_000, 0, 31, 0, 0});
        unsure.answered(key, true, 31, 31, 33);
        assertEquals(1, unsure.size());
        assertTrue(unsure.ask(key, false, 0, 0, 31 + LONGEST), "one request more");
        unsure.gone(key);
        // At home all the while: what is near may still be one of them, and what is far is new land.
        for (int tick = 40; tick < 6000; tick += 10) unsure.stood(none, new int[] {tick, 0, 0});
        unsure.stood(none, new int[] {6000, 600_000, 0});
        unsure.answered(away, true, 6001, 6001, 6003);
        assertEquals(0, unsure.size());
        unsure.stood(none, new int[] {6010, 0, 0});
        unsure.answered(key, true, 6011, 6011, 6013);
        assertEquals(1, unsure.size());
    }

    /** As through a zoom: the player is there until last told of, not only at the tick of coming. */
    @Test void newLandThatComesWhileThePlayerStandsFarFromItIsNotSure() {
        var unsure = new FarUnsure();
        long key = Far.key(1, 6, 0);
        for (int tick = 10; tick <= 500; tick += 10) unsure.stood(new LongOpenHashSet(), new int[] {tick, 20_000, 0});
        unsure.answered(key, true, 100, 100, 500);
        assertEquals(1, unsure.size());
    }

    @Test void longAgoIsNotKnownAndSoNotTrusted() {
        var unsure = new FarUnsure();
        long key = Far.key(3, 0, 0);
        for (int tick = 0; tick < 20_000; tick++) unsure.stood(new LongOpenHashSet(), new int[] {tick, tick & 63, 0});
        unsure.doubt(19_500);
        unsure.answered(key, true, 19_400, 19_400, 19_999);
        assertEquals(1, unsure.size());
        unsure.answered(key, true, 19_990, 19_990, 19_999);
        assertEquals(0, unsure.size());
    }

    /** Standing still far off, off home at 201: it is far until then, not only until last told of. */
    @Test void aPlaceStoodAtLastsUntilThePlayerLeavesIt() {
        var unsure = new FarUnsure();
        long key = Far.key(1, 6, 0);
        var held = new LongOpenHashSet(new long[] {key});
        for (int tick = 10; tick <= 190; tick += 10) unsure.stood(held, new int[] {tick, 20_000, 0});
        unsure.stood(held, new int[] {201, 0, 0});
        unsure.answered(key, false, NONE, NONE, 200 + LONGEST);
        assertEquals(1, unsure.size());
        unsure.answered(key, false, NONE, NONE, 201 + LONGEST);
        assertEquals(0, unsure.size());
        unsure.answered(key, true, 191, 191, 210);
        assertEquals(1, unsure.size());
    }

    /** What is sent of a column that is sure says nothing of whether the server has it as the player's: it has. */
    @Test void whatIsSentUnaskedOfASureColumnLeavesItSure() {
        var unsure = new FarUnsure();
        long key = Far.key(1, 6, 0);
        unsure.stood(new LongOpenHashSet(new long[] {key}), new int[] {10, 0, 0});
        unsure.doubt(20);
        unsure.answered(key, false, NONE, NONE, 25);
        assertEquals(0, unsure.size());
    }

    @Test void ofTheRequestsTheFirstAndTheLastAreKept() {
        var asks = new FarAsks();
        var one = it.unimi.dsi.fastutil.longs.LongLists.singleton(1);
        assertEquals(NONE, asks.first(1, 5));
        assertFalse(asks.recent(1, 200, 5));
        for (int tick : new int[] {100, 301, 301 + LONGEST}) asks.asked(one, tick);
        int now = 301 + LONGEST;
        assertEquals(100, asks.first(1, now));
        assertEquals(now, asks.last(1, now));
        assertTrue(asks.recent(1, 200, now + 199));
        assertFalse(asks.recent(1, 200, now + 200));
        assertEquals(100, asks.first(1, now + LONGEST));
        assertEquals(NONE, asks.first(1, now + LONGEST + 1));
        assertEquals(NONE, asks.last(1, now + LONGEST + 1));
        // A row of its own.
        asks.asked(one, now + LONGEST + 1);
        assertEquals(now + LONGEST + 1, asks.first(1, now + LONGEST + 1));
        // Those over a minute old are dropped now and then.
        for (int key = 0; key < 200_000; key++) asks.asked(it.unimi.dsi.fastutil.longs.LongLists.singleton(key), 5000 + key / 10);
        assertTrue(asks.size() < 40_000, asks.size() + " kept");
    }

    /**
     * At the usual sharpness, home from afar, off again while it is still being asked for, and home again just after
     * the server has forgotten what is far, which it does every 200 ticks: twelve such trips. A plan takes a few ticks,
     * so the old list is asked from for a while after leaving, and what is sent then comes only once the player is back.
     */
    @ParameterizedTest @ValueSource(ints = {9_000, 20_000}) void noTripLeavesAColumnSureThatTheServerForgot(int far) throws Exception {
        Far.detail(detail);
        trip.go(0, 0);
        trip.settle(3000);
        trip.planTicks = 4;
        var wrong = new it.unimi.dsi.fastutil.ints.IntArrayList();
        int fromAfar = 0;
        // What the server sends is a while on its way, so much is still to be asked for on leaving home.
        trip.delay = 6;
        for (int turn = 0; turn < 12; turn++) {
            int home = 6 + turn, away = 5 + turn % 4;
            trip.go(far, 0);
            // Long enough for all of it to be asked for anew.
            trip.ticks(200);
            do trip.tick(); while (trip.ticks % 200 != 202 - away - home);
            trip.go(0, 0);
            trip.ticks(home);
            trip.go(far, 0);
            trip.asked.clear();
            trip.ticks(3);
            for (long key : trip.asked) if (!Far.near(key, far, 0)) fromAfar++;
            trip.installing = false;
            trip.ticks(away - 3);
            trip.go(0, 0);
            trip.ticks(8);
            trip.installing = true;
            trip.ticks(30);
            var marked = ((FarPlanHeld) trip.get("plannerHeld")).unsure.marked();
            var sent = trip.sent();
            int sure = 0, falsely = 0;
            for (long key : (LongOpenHashSet) trip.get("wantedKeys")) {
                if (!trip.columns.containsKey(key) || marked.contains(key)) continue;
                sure++;
                if (!sent.contains(key)) falsely++;
            }
            wrong.add(falsely);
            if (turn < 11) continue;
            // Home for long enough, all of it is sure, and rightly.
            for (int i = 0; i < 4000 && (i < 1300 || !settledSure()); i++) trip.tick();
            marked = ((FarPlanHeld) trip.get("plannerHeld")).unsure.marked();
            sent = trip.sent();
            sure = 0;
            for (long key : (LongOpenHashSet) trip.get("wantedKeys")) {
                if (!trip.columns.containsKey(key)) continue;
                assertTrue(sent.contains(key) && !marked.contains(key), "turn " + turn + ", level " + Far.level(key) + " at " + Far.x(key) + ", " + Far.z(key) + ", sent " + sent.contains(key)
                        + ", asked for at " + trip.askedAt.get(key) + ", now " + trip.ticks);
                sure++;
            }
            assertTrue(sure > 5_000, sure + " sure");
        }
        // Some 3,200 at 9,000 blocks, and 4,900 at 20,000.
        assertTrue(fromAfar > 1000, fromAfar + " asked for from afar");
        assertEquals(it.unimi.dsi.fastutil.ints.IntList.of(new int[12]), wrong, "falsely sure, by trip");
    }

    private boolean settledSure() throws Exception {
        var marked = ((FarPlanHeld) trip.get("plannerHeld")).unsure.marked();
        for (long key : (LongOpenHashSet) trip.get("wantedKeys")) if (marked.contains(key)) return false;
        return true;
    }

    /** A server that has gone quiet: each is asked for once before any is a second time. */
    @Test void whatTheServerNeverSendsIsNotAskedForTwiceBeforeTheRestOnce() throws Exception {
        loadAndLeave();
        var asked = new it.unimi.dsi.fastutil.longs.LongArrayList();
        trip.set("server", (java.util.function.Consumer<net.minecraft.network.protocol.common.custom.CustomPacketPayload>) payload -> {
            if (payload instanceof io.earthplatform.minecraft.cubic.net.CubePayloads.FarRequest request) asked.addElements(asked.size(), request.keys());
        });
        trip.go(0, 0);
        trip.ticks(1700);
        int all = new LongOpenHashSet(asked).size();
        assertTrue(all > 900 && asked.size() >= 2 * all, asked.size() + " times " + all);
        assertEquals(all, new LongOpenHashSet(asked.subList(0, all)).size());
    }

    /** What is missing has three quarters of the window as it is now, however many went out to ask again while it was larger. */
    @Test void requestsForHeldLandLeaveRoomInAWindowGrownSmaller() throws Exception {
        loadAndLeave();
        var again = (FarAgain) trip.get("again");
        var keys = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 1024; i++) keys.add(Far.key(1, 1_000 + i, 9));
        var out = new it.unimi.dsi.fastutil.longs.LongArrayList();
        again.plan(keys, key -> true);
        again.next(1024, 4096, key -> false, out);
        assertEquals(1024, out.size());
        for (long key : out) trip.requested.put(key, trip.ticks);
        var plan = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 2000; i++) plan.add(Far.key(1, 5_000 + i, 9));
        trip.set("plan", plan);
        trip.set("planned", 0);
        trip.set("replanned", false);
        trip.set("inFlight", new FarRequestWindow(512, 512));
        trip.asked.clear();
        java.lang.invoke.MethodHandle request = java.lang.invoke.MethodHandles.privateLookupIn(FarRenderer.class, java.lang.invoke.MethodHandles.lookup())
                .findVirtual(FarRenderer.class, "request", java.lang.invoke.MethodType.methodType(void.class));
        try { request.invoke(trip.renderer); }
        catch (Throwable failed) { throw new AssertionError(failed); }
        assertEquals(384, trip.asked.size());
    }

    /** Nor are more ever out than the server keeps for a player, those past their share of a smaller window included. */
    @Test void noMoreAreAskedForThanTheServerKeeps() throws Exception {
        loadAndLeave();
        var again = (FarAgain) trip.get("again");
        var keys = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 1024; i++) keys.add(Far.key(1, 1_000 + i, 9));
        var out = new it.unimi.dsi.fastutil.longs.LongArrayList();
        again.plan(keys, key -> true);
        again.next(1024, 4096, key -> false, out);
        for (long key : out) trip.requested.put(key, trip.ticks);
        var plan = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 4000; i++) plan.add(Far.key(1, 5_000 + i, 9));
        // The first of the plan are new.
        for (int i = 1400; i < 4000; i++) trip.requested.put(plan.getLong(i), trip.ticks);
        trip.set("plan", plan);
        trip.set("planned", 0);
        trip.set("replanned", true);
        trip.set("inFlight", new FarRequestWindow(2048, 2048));
        java.lang.invoke.MethodHandle request = java.lang.invoke.MethodHandles.privateLookupIn(FarRenderer.class, java.lang.invoke.MethodHandles.lookup())
                .findVirtual(FarRenderer.class, "request", java.lang.invoke.MethodType.methodType(void.class));
        try { request.invoke(trip.renderer); }
        catch (Throwable failed) { throw new AssertionError(failed); }
        assertEquals(4096, trip.requested.size());
    }

    @Test void aLongReplayDoesNotGatherPlaces() throws Exception {
        FarRendererFixture.game(FarRendererFixture.replay());
        for (int i = 0; i < 5000; i++) {
            trip.go(i * 100, 0);
            trip.stoodAt();
        }
        assertEquals(0, ((it.unimi.dsi.fastutil.ints.IntArrayList) trip.get("stood")).size());
    }

    @Test void askingAgainLeavesRoomForNewLandAndWhatNeverComesGoesLast() {
        var again = new FarAgain();
        var plan = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 3000; i++) plan.add(i);
        var came = new LongOpenHashSet();
        int window = 512;
        // The first 600 are never answered; plans follow each other, and requests are let go of at every other one.
        for (int turn = 0; turn < 200 && came.size() < 2400; turn++) {
            var keys = new it.unimi.dsi.fastutil.longs.LongArrayList();
            var left = new it.unimi.dsi.fastutil.longs.LongArrayList(plan);
            left.removeIf((long key) -> came.contains(key));
            again.plan(left, key -> true);
            assertTrue(again.waiting(window));
            again.next(512, window, key -> false, keys);
            assertTrue(keys.size() <= window / 4 && keys.size() > 0);
            assertFalse(again.waiting(window) && keys.size() == window / 4);
            for (long key : keys) {
                if (key < 600) again.letGo(key, true, turn);
                else { again.answered(key); came.add(key); }
            }
        }
        assertEquals(2400, came.size());
    }

    /** Those asked for just before use up none of the looks there are, which each plan begins again. */
    @Test void theEndOfALongListHasItsTurn() {
        var again = new FarAgain();
        var plan = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < 20_000; i++) plan.add(i);
        var asked = new LongOpenHashSet();
        for (int turn = 0; turn < 40; turn++) {
            var keys = new it.unimi.dsi.fastutil.longs.LongArrayList();
            again.plan(plan, key -> !asked.contains(key));
            again.next(512, 2048, asked::contains, keys);
            assertEquals(Math.min(512, 20_000 - asked.size()), keys.size());
            for (long key : keys) { again.answered(key); asked.add(key); }
        }
        assertEquals(20_000, asked.size());
        again.plan(plan, key -> !asked.contains(key));
        assertFalse(again.waiting(2048));
    }

    /** The server forgets by {@link Far#near}: wherever it would, the column is unsure here, a little earlier. */
    @Test void whatTheServerForgetsIsAlwaysUnsure() {
        Random random = new Random(3);
        for (int i = 0; i < 100_000; i++) {
            int level = random.nextInt(Far.MAX_LEVEL + 1), bx = random.nextInt(4_000_000) - 2_000_000, bz = random.nextInt(4_000_000) - 2_000_000;
            long key = Far.key(level, Far.column(bx, level) + random.nextInt(500) - 250, Far.column(bz, level) + random.nextInt(500) - 250);
            if (!Far.near(key, bx, bz)) assertFalse(FarUnsure.near(key, bx, bz));
            // And so it is for as long as a fast flight takes to tell the server.
            if (!Far.near(key, bx + 1000, bz)) assertFalse(FarUnsure.near(key, bx, bz));
        }
    }

    @Test void answersEvictionsAndLostPlansChangeWhatIsUnsure() {
        var known = new FarPlanHeld();
        var unsure = known.unsure;
        var held = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<String>();
        var meshed = new LongOpenHashSet();
        long a = Far.key(2, 1, 1), b = Far.key(2, 2, 1), c = Far.key(2, 3, 1);
        var batch = new FarPlanColumns<String>();
        for (long key : new long[] {a, b, c}) {
            batch.set(key, "x", true);
            batch.grew(key, 100, 1);
            batch.answered(key, true, 1, 1, 1);
        }
        assertEquals(200, batch.bytes(new LongOpenHashSet(new long[] {a, b})));
        assertEquals(2, batch.columns(new LongOpenHashSet(new long[] {a, b})));
        batch.apply(held, meshed, known, new int[] {1, 0, 0}, 2);
        assertEquals(0, unsure.size());
        batch = new FarPlanColumns<>();
        batch.apply(held, meshed, known, new int[] {10, 5_000_000, 0, 20, 0, 0}, 20);
        assertEquals(3, unsure.size());
        batch = new FarPlanColumns<>();
        batch.answered(a, false, 20, 20, 21 + LONGEST);
        // Too soon after: it may have been sent before the player went away.
        batch.answered(b, false, 20, 20, 21);
        batch.set(c, null, false);
        batch.grew(c, -100, -1);
        batch.grew(a, 50, 0);
        batch.kept(b, true);
        batch.apply(held, meshed, known, new int[] {30, 0, 0}, 30);
        assertFalse(unsure.ask(a, true, 0, 0, 30));
        assertFalse(unsure.ask(b, true, 0, 0, 30));
        assertTrue(unsure.ask(b, true, 0, 0, 30 + LONGEST));
        assertEquals(1, unsure.size());
        assertEquals(150, known.bytes.get(a));
        assertFalse(known.bytes.containsKey(c));
        assertTrue(known.kept.contains(b));
        batch = new FarPlanColumns<>();
        // Received before the snapshot and put in after it.
        batch.left(b, 31);
        batch.answered(b, false, 25, 25, 31);
        batch.apply(held, meshed, known, new int[] {32, 0, 0}, 32);
        assertTrue(unsure.ask(b, true, 0, 0, 32), "left out of a snapshot, whatever came before");
        unsure.answered(b, false, 25, 33, 34);
        assertFalse(unsure.ask(b, true, 0, 0, 34));
        assertFalse(unsure.ask(b, true, 0, 0, 31 + LONGEST), "as nothing sent until then would make it sure");
        assertTrue(unsure.ask(b, true, 0, 0, 32 + LONGEST));
        batch = new FarPlanColumns<>();
        batch.grew(a, 7, 0);
        batch.whole();
        batch.set(a, "x", true);
        batch.grew(a, 150, 1);
        batch.set(b, "x", true);
        batch.apply(held, meshed, known, new int[] {40, 0, 0}, 40);
        assertEquals(150, known.bytes.get(a));
        assertTrue(unsure.ask(a, false, 0, 0, 40), "an answer may have been lost with the plan that failed");
        unsure.answered(a, false, 39, 39, 41);
        assertTrue(unsure.ask(a, false, 0, 0, 41), "nor is it known where the player was until then");
        // Two in one batch, the first of them new land.
        known = new FarPlanHeld();
        unsure = known.unsure;
        long d = Far.key(2, 4, 1);
        batch = new FarPlanColumns<>();
        batch.set(d, "x", true);
        batch.answered(d, true, 42, 42, 43);
        batch.answered(d, false, 42, 42, 44);
        batch.apply(held, meshed, known, new int[] {41, 0, 0, 45, 0, 0}, 45);
        assertFalse(unsure.marked().contains(d));
        // Known to have been given at 47 or later, which the next in the same batch does not say of itself.
        unsure.left(d, 45);
        assertTrue(unsure.ask(d, true, 0, 0, 46));
        batch = new FarPlanColumns<>();
        batch.answered(d, false, NONE, 47, 48, 47);
        batch.answered(d, false, NONE, 47, 49);
        batch.apply(held, meshed, known, new int[] {50, 0, 0}, 50);
        assertFalse(unsure.marked().contains(d));
    }

    /** With a plan that failed, that a column came and was thrown away is lost too: what the server sends of it later is not new land. */
    @Test void whatWasThrownAwayBeforeAPlanThatFailedIsNoNewLand() {
        var known = new FarPlanHeld();
        var held = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<String>();
        long key = Far.key(1, 6, 0);
        // The batch before this one had the word of it.
        var batch = new FarPlanColumns<String>();
        batch.whole();
        batch.apply(held, new LongOpenHashSet(), known, new int[] {10, 0, 0}, 10);
        // Built on just before the player left, sent then, and here once the player is back and has asked.
        batch = new FarPlanColumns<>();
        batch.set(key, "x", true);
        batch.answered(key, true, 1412, 1412, 1467);
        batch.apply(held, new LongOpenHashSet(), known, new int[] {1385, 20_000, 0, 1411, 0, 0, 1470, 0, 0}, 1470);
        assertTrue(known.unsure.marked().contains(key));
    }

    @Test void columnsHoldTheSameOnlyWhenEverythingInThemIs() {
        var country = new SurfacePacketFixtures.Country(0);
        for (boolean runs : new boolean[] {true, false}) {
            var prints = new LongOpenHashSet();
            for (int i = 0; i < 40; i++) {
                var made = country.column(3, i, 7, runs);
                var again = new SurfacePacketFixtures.Country(0).column(3, i, 7, runs);
                assertEquals(runs, made.packet != null);
                long print = print(made);
                assertEquals(print, print(again));
                assertTrue(prints.add(print));
                again.drops[i]++;
                assertNotEquals(print, print(again), "a drop");
                if (runs) {
                    var edited = made.packet.withEdits(made.packet.revision(), made.packet.revision() + 1,
                            List.of(new io.earthplatform.minecraft.cubic.gen.FarSurfacePacket.Edit(3, 2, 5, Blocks.GOLD_BLOCK.defaultBlockState())));
                    assertNotEquals(print, FarContent.print(0, null, new char[256], null, edited));
                    assertNotEquals(FarContent.print(0, null, new char[256], null, made.packet), FarContent.print(0, null, new char[256], null, edited), "a block");
                    byte[] depths = new byte[256];
                    depths[77] = 9;
                    assertNotEquals(FarContent.print(0, null, new char[256], new byte[256], made.packet), FarContent.print(0, null, new char[256], depths, made.packet), "a depth");
                } else {
                    again.drops[i]--;
                    assertEquals(print, print(again));
                    again.sections.get(0).setBlockState(i & 15, 3, 9, Blocks.GOLD_BLOCK.defaultBlockState(), false);
                    assertNotEquals(print, print(again), "a block");
                }
            }
        }
    }

    private static long print(io.earthplatform.minecraft.cubic.gen.FarColumn column) {
        char[] drops = new char[256];
        for (int i = 0; i < 256; i++) drops[i] = (char) column.drops[i];
        return FarContent.print(column.bottom, column.packet != null ? null : column.sections.toArray(LevelChunkSection[]::new), drops, column.depths, column.packet);
    }

    @Test void theChainOfKeptColumnsHoldsItsOrder() {
        var packet = new SurfacePacketFixtures.Country(0).column(3, 0, 0, true).packet;
        List<FarRenderer.Column> all = new ArrayList<>(), chain = new ArrayList<>();
        for (int i = 0; i < 30; i++) all.add(new FarRenderer.Column(Far.key(3, i, 0), packet.bottom(), null, new char[256], null, packet, false));
        var kept = new FarKept();
        Random random = new Random(1);
        for (int step = 0; step < 5000; step++) {
            var column = all.get(random.nextInt(all.size()));
            if (chain.remove(column)) kept.remove(column);
            else { chain.add(column); kept.add(column, step); }
            kept.remove(all.stream().filter(other -> !other.kept).findAny().orElse(column));
            chain.removeIf(other -> !other.kept);
            assertEquals(chain.size(), kept.size());
            List<FarRenderer.Column> found = new ArrayList<>();
            for (var at = kept.first(); at != null; at = at.after) found.add(at);
            assertEquals(chain, found);
        }
        kept.clear();
        assertEquals(0, kept.size());
        assertNull(kept.first());
    }

    @Test void aSweepVisitsEveryColumnOnceAFewATime() {
        var sweep = new FarSweep<Integer>();
        List<Integer> all = new ArrayList<>(), seen = new ArrayList<>();
        for (int i = 0; i < 1000; i++) all.add(i);
        sweep.begin(all);
        long[] now = {0};
        int slices = 0;
        for (; sweep.running(); slices++) {
            int before = seen.size();
            sweep.slice(100, () -> now[0] += 60, seen::add);
            assertTrue(seen.size() - before <= 64);
        }
        assertTrue(slices > 10);
        assertEquals(all, seen);
        sweep.begin(all);
        sweep.clear();
        assertFalse(sweep.running());
    }

    @Test void aColumnGoneBackToHasItsPlaceAndIsFoundWithoutTheMap() {
        record Held(long key) {}
        var map = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Held>();
        int[] lookups = {0};
        var places = new FarPlaces<Held>(Held::key, key -> { lookups[0]++; return map.get(key); }, held -> true, held -> 0, (held, tick) -> {});
        Held here = new Held(Far.key(4, 3, 3)), there = new Held(Far.key(4, 3 + 256, 3));
        for (Held held : List.of(here, there)) { map.put(held.key, held); places.add(held); }
        assertSame(there, places.get(there.key));
        assertEquals(0, lookups[0], "the one in use is found directly");
        assertSame(here, places.get(here.key));
        assertEquals(1, lookups[0]);
        places.front(here);
        assertSame(here, places.get(here.key));
        assertTrue(places.meshed(4, 3, 3) && places.has(4, 3, 3));
        assertEquals(1, lookups[0]);
        assertSame(there, places.get(there.key));
        assertTrue(places.crowded(4, 3, 3));
    }
}
