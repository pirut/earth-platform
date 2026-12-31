package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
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
 * Coming back to a view with a server that names what is still the same (see {@link FarChecks}), in singleplayer and on
 * another machine, through the real renderer and the real far server. {@link FarKeepTest} and {@link FarSureTest} go the
 * same ways with a server or client that does not know how to.
 */
@Timeout(1800) // Seconds as a rule, minutes on one busy core.
class FarSameTest {
    private static final int AWAY = 3_000_000;
    @TempDir Path world;
    private FarTrip.Host host;
    private FarTrip trip;
    private int columnsSent;
    private Minecraft game;
    private Thread renderThread;
    private int detail;
    private final long key = Far.key(1, 6, 0);

    @BeforeEach void open() throws Exception {
        game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        renderThread = FarRendererFixture.renderThread(Thread.currentThread());
        detail = (Far.outer() - 1) / 2;
        Far.detail(4);
    }

    @AfterEach void close() throws Exception {
        trip.close();
        if (host != null) host.close();
        Far.detail(detail);
        FarRendererFixture.renderThread(renderThread);
        FarRendererFixture.game(game);
    }

    private void begin(boolean remote) throws Exception {
        var land = new FarTrip.Samples(new SurfacePacketFixtures.Country(0));
        if (remote) trip = new FarTrip(host = new FarTrip.Host(world, land, 16L << 20, true), true);
        else trip = new FarTrip(world, land, 16L << 20, true);
        trip.set("keep", new FarKeepBudget(1L << 30));
        trip.checks = true;
        trip.delay = remote ? 3 : 0;
        trip.down = payload -> { if (payload instanceof CubePayloads.FarColumnData) columnsSent++; };
        trip.go(0, 0);
        trip.settle(3000);
        trip.go(AWAY, 0);
        trip.settle(3000);
        trip.ticks(400);
        assertFalse(trip.sent().contains(key));
    }

    private void build(int cubeX) throws Exception {
        var cube = new LevelChunkSection(SurfacePacketFixtures.biomes());
        for (int i = 0; i < 4096; i++) cube.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.GOLD_BLOCK.defaultBlockState(), false);
        var tag = trip.codec.writeGenerated(cubeX, 14, 0, cube, List.of());
        tag.remove(CubeCodec.UNTOUCHED);
        trip.storage.put(CubeKey.pack(cubeX, 14, 0), tag);
        trip.server.edited(cubeX, 0);
    }

    private boolean gold(long key) {
        var column = trip.columns.get(key);
        for (int cell = 0; cell < 256; cell++) for (int row = 0; row < column.rows(); row++)
            if (column.state(cell & 15, row, cell >> 4).is(Blocks.GOLD_BLOCK)) return true;
        return false;
    }

    private LongOpenHashSet unsure() throws Exception { return new LongOpenHashSet(((FarPlanHeld) trip.get("plannerHeld")).unsure.marked()); }

    private int made() throws Exception {
        int made = 0;
        for (String name : new String[] {"madeRuns", "madeDense"}) {
            var field = trip.server.getClass().getDeclaredField(name);
            field.setAccessible(true);
            made += Integer.parseInt(field.get(trip.server).toString());
        }
        return made;
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) void aViewComeBackToIsAskedAboutOnceAndNothingOfItIsSentOrMade(boolean remote) throws Exception {
        begin(remote);
        var view = FarTrip.view(0, 0);
        int meshes = trip.meshes, made = made();
        trip.asked.clear();
        columnsSent = 0;
        trip.go(0, 0);
        trip.settle(3000);
        trip.ticks(100);
        assertTrue(new LongOpenHashSet(trip.asked).containsAll(view));
        assertEquals(0, columnsSent);
        assertEquals(made, made());
        assertEquals(meshes, trip.meshes);
        assertEquals(trip.asked.size(), trip.server.same());
        var unsure = unsure();
        for (long key : view) assertTrue(trip.sent().contains(key) && !unsure.contains(key), "sure at once, and rightly");
        // And that was all: nothing is left to be asked about a minute later.
        assertEquals(new LongOpenHashSet(trip.asked).size(), trip.asked.size());
        trip.asked.clear();
        trip.ticks(1600);
        assertEquals(0, trip.asked.size());
        build(13);
        trip.ticks(20);
        assertTrue(gold(key), "and what is built next comes unasked");
        assertEquals(0, trip.asked.size());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) void whatWasBuiltThereMeanwhileShows(boolean remote) throws Exception {
        begin(remote);
        build(13);
        trip.ticks(20);
        assertFalse(gold(key));
        trip.go(0, 0);
        trip.settle(3000);
        assertTrue(gold(key));
        assertFalse(unsure().contains(key));
        // Away and back once more: that picture is the one it holds now.
        trip.go(AWAY, 0);
        trip.settle(3000);
        trip.ticks(400);
        int same = trip.server.same();
        columnsSent = 0;
        trip.go(0, 0);
        trip.settle(3000);
        assertTrue(gold(key));
        assertTrue(trip.server.same() - same >= FarTrip.view(0, 0).size());
        assertEquals(0, columnsSent);
    }

    /** The word is of the picture asked about: it does not settle a guess that has come in its place since. */
    @Test void aGuessThatCameSinceItWasAskedAboutIsAskedAboutAgain() throws Exception {
        begin(true);
        trip.asked.clear();
        trip.askedAt.clear();
        trip.go(0, 0);
        trip.until("asked about", () -> trip.askedAt.containsKey(key));
        trip.columns.get(key).picture = 0;
        int same = trip.server.same();
        trip.settle(3000);
        assertTrue(trip.server.same() > same);
        assertTrue(unsure().contains(key));
        trip.ticks(300);
        assertEquals(2, trip.asked.stream().filter(asked -> asked == key).count());
        assertNotEquals(0, trip.columns.get(key).picture, "sent this time");
        assertFalse(unsure().contains(key));
        assertTrue(trip.sent().contains(key));
    }

    /** Named as the same, and then the player goes off and comes back before the word arrives: it is from before what was built since. */
    @ParameterizedTest @ValueSource(booleans = {false, true}) void aWordThatWasLongOnItsWaySettlesNothing(boolean remote) throws Exception {
        begin(remote);
        trip.delay = 700;
        trip.askedAt.clear();
        trip.go(0, 0);
        trip.until("asked about", () -> trip.askedAt.containsKey(key));
        int until = trip.ticks + 710;
        trip.ticks(3);
        assertTrue(trip.sent().contains(key));
        trip.go(AWAY, 0);
        trip.ticks(210);
        assertFalse(trip.sent().contains(key));
        build(13);
        // Nothing asked for at home again gets there before that word is here, so that it is all there is to go by.
        trip.lost = any -> trip.ticks < until;
        trip.go(0, 0);
        trip.delay = 3;
        for (int i = 0; i < 2500 && !gold(key); i++) trip.tick();
        assertTrue(gold(key));
        trip.settle(3000);
        assertTrue(trip.sent().contains(key));
        assertFalse(unsure().contains(key));
    }
}
