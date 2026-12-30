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

    private static EarthDocks.World world(IntBinaryOperator cover) {
        return new EarthDocks.World() {
            @Override public int cover(int x, int z) { return cover.applyAsInt(x, z); }
            @Override public boolean sea(int sx, int sz) { return sx >= 0; }
            @Override public boolean beside(int x, int z) { return x >= -256; }
        };
    }

    @Test
    void waterIsLevelForAWayAndThenClimbsABlockAtATime() {
        EarthDocks docks = canal(WorldCoverSource.BUILT_UP);
        int before = 0;
        for (int x = 0; x > -1240; x--) {
            int slack = docks.slack(x, 20);
            if (x > -256 - EarthDocks.LEVEL + 2 * EarthDocks.STEP) assertEquals(0, slack, "at " + x);
            assertTrue(slack >= before && slack <= before + 1, "from " + before + " to " + slack + " at " + x);
            before = slack;
        }
        assertTrue(before >= 10, "a long canal reaches its own level: " + before);
        assertEquals(FREE, docks.slack(-3000, 20));
        assertEquals(FREE, docks.slack(-500, 200), "no water is near");
    }

    @Test
    void wildCoastsHaveNoDocks() {
        EarthDocks docks = canal(WorldCoverSource.GRASSLAND);
        for (int x = 200; x > -1200; x -= 13) assertEquals(FREE, docks.slack(x, 20));
    }

    @Test
    void aDamEndsTheWay() {
        EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE && Math.abs(x + 400) > 16 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP));
        assertEquals(0, docks.slack(-370, 20));
        assertEquals(FREE, docks.slack(-440, 20));
    }

    /** The canal crosses tiles, and each is made from its own surroundings alone. */
    @Test
    void anyOrderGivesTheSame() {
        List<int[]> places = new ArrayList<>();
        for (int x = -2100; x < 100; x += 37) for (int z = -30; z < 70; z += 9) places.add(new int[] {x, z});
        EarthDocks first = canal(WorldCoverSource.BUILT_UP), second = canal(WorldCoverSource.BUILT_UP);
        List<Integer> answers = places.stream().map(p -> first.slack(p[0], p[1])).toList();
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < places.size(); k++) order.add(k);
        Collections.shuffle(order, new Random(7));
        for (int k : order) assertEquals(answers.get(k), second.slack(places.get(k)[0], places.get(k)[1]));
        second.shed();
        for (int k : order) assertEquals(answers.get(k), second.slack(places.get(k)[0], places.get(k)[1]));
    }

    @Test
    void missingMapsAreAskedForAgain() {
        AtomicBoolean down = new AtomicBoolean(true);
        EarthDocks docks = new EarthDocks(world((x, z) -> {
            if (down.get()) throw new IllegalStateException("no map");
            return x >= 0 || z >= 0 && z < WIDE ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        }));
        assertThrows(RuntimeException.class, () -> docks.slack(-300, 20));
        down.set(false);
        assertEquals(0, docks.slack(-300, 20));
    }
}
