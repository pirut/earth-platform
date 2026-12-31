package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The way from the sea into docks, over drawn maps. */
class EarthDocksTest {
    private static final int WIDE = 40, FREE = Integer.MAX_VALUE;

    @BeforeAll
    static void registries() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** The sea east of 0 and its samples; a canal along z = 0 to 40 running west for ever; the rest is {@code land}. */
    private static EarthDocks canal(int land) {
        return new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WorldCoverSource.WATER : land));
    }

    private static EarthDocks.World world(IntBinaryOperator cover) { return world(cover, (x, z) -> 4); }

    private static EarthDocks.World world(IntBinaryOperator cover, IntBinaryOperator level) {
        return new EarthDocks.World() {
            @Override public int cover(int x, int z) { return cover.applyAsInt(x, z); }
            @Override public boolean sea(int sx, int sz) { return sx >= 0; }
            @Override public int level(int x, int z) { return x >= 0 ? 0 : level.applyAsInt(x, z); }
            @Override public boolean beside(int x, int z) { return x >= -256; }
            @Override public void known(int x0, int z0, int x1, int z1) {}
        };
    }

    private static final int WET = WorldCoverSource.WATER, TOWN = WorldCoverSource.BUILT_UP;
    /** Farthest west a canal through a town surely lies level: a sample's middle is read first, half a sample in. */
    private static final int WEST = -(EarthDocks.NEAR + EarthDocks.LEVEL - EarthDocks.SAMPLE);

    @Test
    void waterIsLevelForAWayAndThenClimbsABlockAtATime() {
        EarthDocks docks = canal(TOWN);
        int before = 0;
        for (int x = 0; x > -1110; x--) {
            int slack = docks.slack(x, 20, false);
            if (x > WEST) assertEquals(0, slack, "at " + x);
            assertTrue(slack >= before && slack <= before + 1, "from " + before + " to " + slack + " at " + x);
            before = slack;
        }
        assertTrue(before >= 20, "a long canal reaches its own level: " + before);
        assertEquals(FREE, docks.slack(-3000, 20, false));
        assertEquals(FREE, docks.slack(-500, 200, false), "no water is near");
        assertTrue(docks.joined(-600, 20) && !docks.joined(-600, 200));
    }

    /** A canal behind dry ground, however near the sea, is none of the sea's: a polder's lies under it. */
    @Test
    void waterBehindADikeIsNoDock() {
        EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || x < -200 && z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> -4));
        for (int x = -204; x > -1000; x -= 7) {
            assertEquals(FREE, docks.slack(x, 20, false), "at " + x);
            assertTrue(!docks.joined(x, 20));
        }
    }

    /** Water behind dry ground beside the sea climbs from the sea's level, not over a step where the sea's nearness ends. */
    @Test
    void waterBehindADikeClimbsToItsLevel() {
        EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || x < -200 && z >= 0 && z < WIDE ? WET : TOWN));
        int before = 0;
        for (int x = -204; x > -400; x--) {
            int level = Math.min(4, x >= -256 ? 0 : docks.slack(x, 20, true));
            assertTrue(level >= before && level <= before + 1, "from " + before + " to " + level + " at " + x);
            assertEquals(FREE, docks.slack(x, 20, false), "only down to the sea, never up to it");
            before = level;
        }
        assertEquals(4, before);
    }

    /** Gates thinner than the points lie apart end the way too, wherever they lie between them. */
    @Test
    void aLockEndsTheWay() {
        for (int at = -400; at > -408; at--) {
            int gate = at;
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < 100 && (x < gate - 6 || x >= gate) ? WET : TOWN));
            assertEquals(0, docks.slack(-380, 50, false));
            for (int z = 2; z < 100; z += 12) assertEquals(FREE, docks.slack(gate - 30, z, false), "gate at " + gate);
        }
    }

    /** A river keeps its level but for its mouth, and that has no step of more than a block. */
    @Test
    void aRiverKeepsItsLevel() {
        for (int height : new int[] {EarthDocks.MOST / 3, 13, 20}) {
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> height));
            int before = 0;
            for (int x = 40; x > -300; x--) {
                int level = Math.min(height, x >= 0 ? 0 : docks.slack(x, 20, false));
                assertTrue(level >= before && level <= before + 1, "from " + before + " to " + level + " at " + x);
                before = level;
            }
            assertEquals(height, before);
        }
    }

    /** Water beside a lake with a level of its own may stand as high, and less and less the farther off. */
    @Test
    void aLakeEndsTheWay() {
        EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> x < -300 ? EarthDocks.HELD + 3 : 3));
        assertEquals(3, docks.slack(-300, 20, false));
        assertEquals(0, docks.slack(-200, 20, false));
        for (int x = -200; x > -300; x--) assertTrue(docks.slack(x - 1, 20, false) - docks.slack(x, 20, false) <= 1, "at " + x);
        assertEquals(FREE, docks.slack(-330, 20, false));
    }

    @Test
    void wildCoastsHaveNoDocks() {
        EarthDocks docks = canal(WorldCoverSource.GRASSLAND);
        for (int x = 200; x > -1200; x -= 13) assertEquals(FREE, docks.slack(x, 20, false));
    }

    /** The canal crosses tiles, and each is made from its own surroundings alone. */
    @Test
    void anyOrderGivesTheSame() {
        List<int[]> places = new ArrayList<>();
        for (int x = -2100; x < 100; x += 37) for (int z = -30; z < 70; z += 9) places.add(new int[] {x, z});
        EarthDocks first = canal(WorldCoverSource.BUILT_UP), second = canal(WorldCoverSource.BUILT_UP);
        List<Integer> answers = places.stream().map(p -> first.slack(p[0], p[1], false)).toList();
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < places.size(); k++) order.add(k);
        Collections.shuffle(order, new Random(7));
        for (int k : order) assertEquals(answers.get(k), second.slack(places.get(k)[0], places.get(k)[1], false));
        second.shed();
        for (int k : order) assertEquals(answers.get(k), second.slack(places.get(k)[0], places.get(k)[1], false));
    }

    @Test
    void missingMapsAreAskedForAgain() {
        AtomicBoolean down = new AtomicBoolean(true);
        EarthDocks docks = new EarthDocks(world((x, z) -> {
            if (down.get()) throw new IllegalStateException("no map");
            return x >= 0 || z >= 0 && z < WIDE ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        }));
        assertThrows(RuntimeException.class, () -> docks.slack(-300, 20, false));
        down.set(false);
        assertEquals(0, docks.slack(-300, 20, false));
    }

    /** Water placed for want of data makes no answer that outlives it, for whoever asks. */
    @Test
    void whatWasLackingIsMadeAnewOnceItIsThere() {
        AtomicBoolean lacking = new AtomicBoolean(true);
        AtomicInteger noted = new AtomicInteger();
        EarthDocks.World map = world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            @Override public int cover(int x, int z) { return map.cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return map.sea(sx, sz); }
            @Override public int level(int x, int z) { return lacking.get() && x < 0 ? 20 : map.level(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) {}
            @Override public BooleanSupplier lackedSince(long mark) {
                if (!lacking.get()) return null;
                return () -> { noted.incrementAndGet(); return lacking.get(); };
            }
        });
        assertTrue(docks.slack(-300, 20, false) > 0);
        int once = noted.get();
        assertTrue(once > 0 && docks.slack(-300, 20, false) > 0 && noted.get() > once, "each who asks hears that it lacks data");
        lacking.set(false);
        assertEquals(0, docks.slack(-300, 20, false));
        assertEquals(0, docks.slack(-300, 20, false));
    }

    /** Where the server refused the map, it is not known what is sea, and nothing is kept. */
    @Test
    void refusedMapsAreNoSea() {
        AtomicBoolean refused = new AtomicBoolean(true);
        EarthDocks.World map = world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            @Override public int cover(int x, int z) { return refused.get() ? WorldCoverSource.NO_DATA : map.cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return refused.get() || map.sea(sx, sz); }
            @Override public int level(int x, int z) { return refused.get() ? 0 : map.level(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) { if (refused.get()) throw new IllegalStateException("refused"); }
        });
        assertThrows(RuntimeException.class, () -> docks.slack(-1000, 20, false));
        refused.set(false);
        assertEquals(canal(TOWN).slack(-1000, 20, false), docks.slack(-1000, 20, false));
        assertEquals(0, docks.slack(-300, 20, false));
    }
}
