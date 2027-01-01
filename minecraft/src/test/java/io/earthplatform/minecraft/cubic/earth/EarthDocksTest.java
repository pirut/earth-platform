package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.BiPredicate;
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

    private static EarthDocks.World world(IntBinaryOperator cover, IntBinaryOperator level) { return world(cover, level, (x, z) -> 6); }

    private static EarthDocks.World world(IntBinaryOperator cover, IntBinaryOperator level, IntBinaryOperator ground) {
        return world(cover, level, ground, (x, z) -> false);
    }

    /** With bridges that were taken away: {@code opened} blocks are water of no lake's. */
    private static EarthDocks.World world(IntBinaryOperator cover, IntBinaryOperator level, IntBinaryOperator ground, BiPredicate<Integer, Integer> opened) {
        return new EarthDocks.World() {
            @Override public boolean opened(int x, int z) { return opened.test(x, z); }
            @Override public int cover(int x, int z) { return cover.applyAsInt(x, z); }
            @Override public boolean sea(int sx, int sz) { return sx >= 0; }
            @Override public int level(int x, int z) { return x >= 0 ? 0 : level.applyAsInt(x, z); }
            @Override public int ground(int x, int z) { return ground.applyAsInt(x, z); }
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

    /** A few pixels of water in a quay take the harbour's level, and low ground beside them rises to it; a basin by itself does not. */
    @Test
    void puddlesTakeTheHarboursLevel() {
        for (int wide : new int[] {4, 11, 30}) {
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE || x >= -400 && x < -400 + wide && z >= -4 - wide && z < -4 ? WET : TOWN));
            for (int x = -400; x < -400 + wide; x++) for (int z = -4 - Math.min(wide, 6); z < -4; z++)
                assertEquals(wide < 12 ? 0 : FREE, docks.slack(x, z, true), wide + " wide, at " + x + " " + z);
        }
        // On low ground, beside the canal's own bank, and at patches' edges.
        EarthDocks alone = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> -3, (x, z) -> -3));
        for (int wide : new int[] {4, 11, 30}) for (int west : new int[] {-400, -390, -388}) {
            IntBinaryOperator cover = (x, z) -> x >= 0 || z >= 0 && z < WIDE || x >= west && x < west + wide && z >= -4 - wide && z < -4 ? WET : TOWN;
            EarthDocks docks = new EarthDocks(world(cover, (x, z) -> -3, (x, z) -> -3));
            for (int k = 0; k < Math.min(wide, 11); k++) for (int off = 1; off <= 12; off++) {
                int bank = wide < 12 && off <= 6 ? off / 2 : FREE;
                for (int x : new int[] {west - off, west + wide - 1 + off})
                    assertEquals(Math.min(bank, alone.beside(x, -5 - k)), docks.beside(x, -5 - k), wide + " wide, " + off + " beside it, at " + x + " " + (-5 - k));
                if (wide < 12) assertEquals(Math.min(bank, alone.beside(west + k, -4 - wide - off)), docks.beside(west + k, -4 - wide - off), wide + " wide, " + off + " behind it");
            }
        }
    }

    /** Where the harbour's water runs on in place of a bridge's deck, low ground rises to it from there. */
    @Test
    void lowGroundRisesBesideADeckToo() {
        EarthDocks.World map = world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> -3, (x, z) -> -3);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            @Override public int cover(int x, int z) { return map.cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return map.sea(sx, sz); }
            @Override public int level(int x, int z) { return map.level(x, z); }
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public int deck(int x, int z) { return z >= -12 && z < 0 ? 0 : EarthDocks.NO_DECK; }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) {}
        });
        for (int x = -500; x < -300; x++) {
            assertEquals(0, docks.beside(x, -13));
            for (int z = -14; z > -19; z--) assertEquals((-13 - z + 1) / 2, docks.beside(x, z), "at " + z);
            assertEquals(FREE, docks.beside(x, -25));
        }
    }

    /** The level a column's water gets, {@code own} being the older rules'. */
    private static int level(EarthDocks docks, int x, int z, int own) {
        return own > 0 ? Math.min(own, docks.slack(x, z, true)) : -Math.min(-own, docks.slack(x, z, false));
    }

    /** Asserts that of the water columns of a box no two side by side stand more than a block apart; gives the lowest and the highest. */
    private static int[] smooth(String what, EarthDocks docks, IntBinaryOperator cover, IntBinaryOperator own, int x0, int z0, int x1, int z1) {
        int[] before = new int[z1 - z0], ends = {FREE, -FREE};
        boolean[] was = new boolean[z1 - z0];
        for (int x = x0; x < x1; x++) for (int z = z0; z < z1; z++) {
            int k = z - z0;
            boolean wet = cover.applyAsInt(x, z) == WET, north = k > 0 && was[k - 1], west = x > x0 && was[k];
            int level = wet ? x >= 0 ? 0 : level(docks, x, z, own.applyAsInt(x, z)) : 0;
            if (wet && north) assertTrue(Math.abs(level - before[k - 1]) <= 1, what + ": from " + before[k - 1] + " to " + level + " going south at " + x + " " + z);
            if (wet && west) assertTrue(Math.abs(level - before[k]) <= 1, what + ": from " + before[k] + " to " + level + " going east at " + x + " " + z);
            before[k] = level;
            was[k] = wet;
            if (!wet) continue;
            ends[0] = Math.min(ends[0], level);
            ends[1] = Math.max(ends[1], level);
        }
        return ends;
    }

    /** Gates thinner than the points lie apart end the way too, wherever they lie between them: behind them all water has its own level. */
    @Test
    void aLockEndsTheWay() {
        for (int own : new int[] {-4, 3}) for (int thick = 2; thick <= 10; thick += 2) for (int at = -400; at > -408; at--) {
            int gate = at, behind = at - thick;
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE && (x < behind || x >= gate) ? WET : TOWN, (x, z) -> own));
            for (int z = 0; z < WIDE; z++) {
                for (int x = gate; x < gate + 40; x++) assertEquals(0, docks.slack(x, z, own > 0));
                for (int x = behind - 60; x < behind; x++) {
                    assertEquals(FREE, docks.slack(x, z, own > 0), "a gate of " + thick + " at " + gate + ", at " + x + " " + z);
                    assertTrue(!docks.joined(x, z));
                }
            }
        }
    }

    /** So does a dyke that runs aslant of the points. */
    @Test
    void aSlantingDykeEndsTheWay() {
        for (double slope : new double[] {0.4, 1, -1, 2.3}) for (int at = 0; at < 8; at += 3) {
            int shift = at;
            IntBinaryOperator past = (x, z) -> (int) Math.floor(x + 500 + shift - slope * (z - 100));
            IntBinaryOperator cover = (x, z) -> x >= 0 || z >= 0 && z < 200 && (past.applyAsInt(x, z) < 0 || past.applyAsInt(x, z) >= 6) ? WET : TOWN;
            EarthDocks docks = new EarthDocks(world(cover, (x, z) -> -4));
            for (int x = -780; x < -230; x++) for (int z = 0; z < 200; z++) if (cover.applyAsInt(x, z) == WET)
                if (past.applyAsInt(x, z) < 0 || x > -600) assertEquals(past.applyAsInt(x, z) < 0 ? FREE : 0, docks.slack(x, z, false), "slope " + slope + " at " + x + " " + z);
        }
    }

    /** Water on the two sides of a pier is as far from the sea as the way round its end. */
    @Test
    void theWayGoesRoundAPier() {
        for (int thick = 8; thick <= 10; thick++) for (int end = -1010; end < -1002; end++) {
            int pier = 24 + thick, tip = end;
            IntBinaryOperator cover = (x, z) -> x >= 0 || x > tip - 24 && z >= 0 && z < pier + 24 && (z < 24 || x < tip || z >= pier && x < -600) ? WET : TOWN;
            for (int own : new int[] {-20, 20}) {
                // A river does not climb, so the water is one only where the height is told from.
                EarthDocks docks = new EarthDocks(world(cover, (x, z) -> own < 0 ? own : 6));
                smooth("pier of " + thick + " to " + tip, docks, cover, (x, z) -> own, tip - 24, 0, -600, pier + 24);
                int near = docks.slack(-800, 23, own > 0), far = docks.slack(-800, pier, own > 0);
                assertTrue(near == 0 && far >= 15, near + " and " + far + " behind the pier");
            }
        }
    }

    /** No water joined to other water stands more than a block over it: out of a town, to the end of reach, and up rivers and creeks however they run. */
    @Test
    void climbsHaveNoSteps() {
        IntBinaryOperator wild = (x, z) -> WorldCoverSource.GRASSLAND;
        for (int own : new int[] {-20, -4, 4, 13, 30, EarthDocks.MOST}) {
            for (int town : new int[] {-300, -500, -640, -2000}) {
                IntBinaryOperator cover = (x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : x >= town ? TOWN : wild.applyAsInt(x, z);
                int[] ends = smooth("own level " + own + ", town to " + town, new EarthDocks(world(cover, (x, z) -> own)), cover, (x, z) -> own, -1900, 0, 40, WIDE);
                assertEquals(own, own < 0 ? ends[0] : ends[1]);
                assertEquals(0, own < 0 ? ends[1] : ends[0]);
            }
            // Mouths at other slants, and beds too narrow for the points.
            for (double slope : new double[] {-1, 0.3, 0.7, 1}) for (int wide : new int[] {3, 7, 12, 60}) {
                if (wide == 3 && Math.abs(own) > 20) continue;
                IntBinaryOperator cover = (x, z) -> x >= 0 || Math.abs(z - slope * x) * 2 < wide * Math.hypot(1, slope) ? WET : TOWN;
                int reach = (int) (1300 * Math.abs(slope)) + 60;
                smooth("own level " + own + ", " + wide + " wide, slope " + slope, new EarthDocks(world(cover, (x, z) -> own)), cover, (x, z) -> own,
                        -1300, slope > 0 ? -reach : -60, 40, slope > 0 ? 60 : reach);
            }
        }
    }

    /** A canal no wider than the points lie apart is followed too where it runs aslant of them. */
    @Test
    void aSlantingCanalIsFollowed() {
        for (int at = 0; at < 8; at++) {
            int shift = at;
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || Math.abs(x + z + shift) < 8 ? WET : TOWN));
            for (int x = -500; x < 0; x++) assertEquals(0, docks.slack(x, -x - shift, true), "shifted by " + shift + ", at " + x);
        }
    }

    /** Low ground rises to a dock's water at its edge and falls from there, and stays as it is behind a dike and past other water. */
    @Test
    void lowGroundFallsFromTheQuay() {
        // From the south: the dock, 60 blocks of low ground, or a dike or a ditch 12 blocks from the dock and more low ground.
        for (int kind = 0; kind < 3; kind++) for (int own : new int[] {-4, -9}) {
            int what = kind;
            IntBinaryOperator cover = (x, z) -> x >= 0 || z >= 0 && z < WIDE || what == 2 && z >= -16 && z < -12 ? WET : TOWN;
            IntBinaryOperator ground = (x, z) -> what == 1 && z >= -6 && z < -2 ? 3 : own;
            EarthDocks docks = new EarthDocks(world(cover, (x, z) -> own, ground));
            for (int x = -1100; x < -300; x += 3) {
                int before = -Math.min(-own, docks.slack(x, 0, false));
                for (int z = -1; z > -60; z--) {
                    int free = docks.beside(x, z), at = Math.max(ground.applyAsInt(x, z), free == FREE ? -FREE : -free);
                    String where = "ground " + what + " of " + own + " at " + x + " " + z;
                    if (z == -1 && what != 1) assertTrue(at >= -docks.slack(x, 0, false), where);
                    if (cover.applyAsInt(x, z) == WET || what == 1 && z < -6 || what == 2 && z < -16) {
                        if (z < (what == 1 ? -6 : -16)) assertEquals(own, at, "beyond, " + where);
                        continue;
                    }
                    if (what != 1) assertTrue(at >= before - 1 && at <= Math.max(before, own), "from " + before + " to " + at + ", " + where);
                    before = at;
                }
                for (int z = -1; z > -57 && what == 0; z--) {
                    int here = Math.max(own, -Math.min(99, docks.beside(x, z))), on = Math.max(own, -Math.min(99, docks.beside(x, z - 2)));
                    assertTrue(Math.abs(here - on) <= 1, "over two blocks from " + here + " to " + on + " at " + x + " " + z);
                }
            }
        }
    }

    /** A river keeps its level but for its mouth, and that has no step of more than a block. */
    @Test
    void aRiverKeepsItsLevel() {
        for (int height : new int[] {8, 13, 20}) {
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
        assertTrue(docks.slack(-300, 20, false) >= 3);
        assertEquals(0, docks.slack(-200, 20, false));
        for (int x = -200; x > -300; x--) assertTrue(docks.slack(x - 1, 20, false) - docks.slack(x, 20, false) <= 1, "at " + x);
        assertEquals(FREE, docks.slack(-345, 20, false));
    }

    /** A lake 4 blocks over the sea keeps its level behind 128 blocks of town, and by water it was always open to, however near the harbour; a bridge that went elsewhere changes nothing. */
    @Test
    void aLakeNoBridgePartedKeepsItsLevel() {
        for (int land : new int[] {128, 24, 3, 0}) {
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || x < -land && x >= -700 && z >= 0 && z < 300 || x >= -300 && z >= 500 && z < 540 ? WET : TOWN,
                    (x, z) -> z < 400 && x < -land ? EarthDocks.HELD + 4 : 4, (x, z) -> 6, (x, z) -> z >= 500 && z < 540 && x < -100 && x >= -128));
            for (int x = -land - 1; x >= -700; x--) for (int z = 0; z < 300; z += 7) assertEquals(FREE, docks.opened(x, z), land + " blocks of land, at " + x + " " + z);
            assertEquals(0, docks.slack(-200, 520, false));
        }
    }

    /** Where a bridge was taken away between them the harbour's water leads into the lake, however thick the bridge, and in any order; a lake beside that one is none of it. */
    @Test
    void aLakeABridgePartedIsTheHarbours() {
        for (int thick : new int[] {2, 3, 9, 28, 61}) for (int at = 0; at < 8; at += 3) {
            int east = -150 - at, west = east - thick;
            EarthDocks.World world = world((x, z) -> x >= 0 || x >= -700 && z >= 0 && z < 40 || x < west && x >= -700 && z >= 60 && z < 200 ? WET : TOWN,
                    (x, z) -> x < west ? EarthDocks.HELD + 4 : 4, (x, z) -> 6, (x, z) -> x < east && x >= west && z >= 0 && z < 40);
            EarthDocks docks = new EarthDocks(world), other = new EarthDocks(world);
            for (int x = west - 1; x >= -600; x -= 3) for (int z = 0; z < 40; z += 3) assertEquals(0, docks.opened(x, z), thick + " thick, at " + x + " " + z);
            for (int x = west - 1; x >= -700; x -= 3) for (int z = 60; z < 200; z += 3) assertEquals(FREE, docks.opened(x, z), "the lake beside, at " + x + " " + z);
            for (int x = -700; x < west; x += 5) for (int z = 199; z >= 0; z -= 11) assertEquals(docks.opened(x, z), other.opened(x, z), "asked from the west, at " + x + " " + z);
        }
    }

    /** The bridge may lie farther out on the way to the lake. Over another canal, or over one that is only a way round, it parted nothing. */
    @Test
    void aBridgeFartherOutOpensALakeOnlyOnItsWay() {
        for (int row : new int[] {0, 500, 1000, 1030}) {
            EarthDocks past = new EarthDocks(world((x, z) -> x >= 0 || x >= -800 && z >= row && z < row + 40 ? WET : TOWN,
                    (x, z) -> x < -400 ? EarthDocks.HELD + 2 : 2, (x, z) -> 6, (x, z) -> x < -100 && x >= -120));
            // Another canal from the sea, 50 blocks beside the first; in the second world it meets the first before the lake.
            for (int x = -401; x > -620; x -= 3) assertEquals(0, past.opened(x, row + 20), "at " + x + ", row " + row);
            for (boolean meets : new boolean[] {false, true}) {
                EarthDocks beside = new EarthDocks(world((x, z) -> x >= 0 || x >= -800 && z >= row && z < row + 40 || x >= -300 && z >= row + 90 && z < row + 130
                        || meets && x >= -300 && x < -260 && z >= row && z < row + 130 ? WET : TOWN,
                        (x, z) -> x < -400 ? EarthDocks.HELD + 2 : 2, (x, z) -> 6, (x, z) -> z >= row + 90 && x < -100 && x >= -120));
                for (int x = -401; x > -620; x -= 3) assertEquals(FREE, beside.opened(x, row + 20), "meets " + meets + ", at " + x + ", row " + row);
            }
        }
    }

    /** More than the tide's height over the sea, or under it, a lake is a river's or a polder's and no bridge parted it. */
    @Test
    void aBridgeOpensNoHighLakeAndNoPolder() {
        for (int level : new int[] {-3, 0, EarthGenerator.TIDAL + 1}) {
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN, (x, z) -> x < -180 ? EarthDocks.HELD + level : 4, (x, z) -> 6, (x, z) -> x < -150 && x >= -180));
            for (int x = -181; x > -500; x -= 3) assertEquals(FREE, docks.opened(x, 20), "level " + level + " at " + x);
        }
    }

    /** Nor does a lake's height pass a dyke into the canal beside the one it ends. */
    @Test
    void aLakeRaisesNoWaterBehindADyke() {
        for (int at = 0; at < 8; at++) for (int thick : new int[] {2, 4, 6}) {
            int dyke = 24 + at, past = dyke + thick;
            EarthDocks docks = new EarthDocks(world((x, z) -> x >= 0 || z >= 0 && z < past + 24 && (z < dyke || z >= past) ? WET : TOWN,
                    (x, z) -> x < -300 && z < dyke ? EarthDocks.HELD + 3 : 3));
            for (int x = -420; x < 0; x++) for (int z = past; z < past + 24; z++) assertEquals(0, docks.slack(x, z, true), "dyke of " + thick + " at " + dyke + ", at " + x + " " + z);
            assertTrue(docks.slack(-299, 10, true) >= 3);
        }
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
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) {}
            @Override public BooleanSupplier lackedSince(long mark) {
                if (!lacking.get()) return null;
                return () -> { noted.incrementAndGet(); return lacking.get(); };
            }
        });
        // By a quay the way is followed block by block, and that is kept by itself.
        assertTrue(docks.slack(-300, 20, false) > 0 && docks.slack(-300, 1, false) > 0 && docks.beside(-300, -1) > 0);
        int once = noted.get();
        assertTrue(once > 0 && docks.slack(-300, 20, false) > 0 && noted.get() > once, "each who asks hears that it lacks data");
        lacking.set(false);
        for (int again = 0; again < 2; again++) {
            assertEquals(0, docks.slack(-300, 20, false));
            assertEquals(0, docks.slack(-300, 1, false));
            assertEquals(0, docks.beside(-300, -1));
        }
    }

    /** Who waits while another makes what then no longer stands makes it anew. */
    @Test
    void whoWaitedIsGivenNothingOld() throws Exception {
        AtomicBoolean lacking = new AtomicBoolean(true);
        CountDownLatch making = new CountDownLatch(1), go = new CountDownLatch(1);
        EarthDocks.World map = world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            /** Whether what this thread makes began with the file away. */
            final ThreadLocal<Boolean> old = ThreadLocal.withInitial(() -> false);
            @Override public int cover(int x, int z) { return old.get() && x < 0 ? TOWN : map.cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return map.sea(sx, sz); }
            @Override public int level(int x, int z) { return map.level(x, z); }
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) {
                old.set(lacking.get());
                if (!lacking.get()) return;
                making.countDown();
                try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            }
            @Override public BooleanSupplier lackedSince(long mark) { return old.get() ? lacking::get : null; }
        });
        var first = CompletableFuture.supplyAsync(() -> docks.slack(-1100, 20, false));
        making.await();
        int[] answer = {-1};
        Thread second = new Thread(() -> answer[0] = docks.slack(-1100, 20, false));
        second.start();
        // It waits for what the first, who is half way, is making, and not for a class to load.
        while (second.getState() != Thread.State.WAITING || Arrays.stream(second.getStackTrace()).noneMatch(at -> at.getMethodName().equals("singleFlight"))) Thread.sleep(1);
        lacking.set(false);
        go.countDown();
        second.join();
        int slack = canal(TOWN).slack(-1100, 20, false);
        assertTrue(slack < FREE);
        assertEquals(slack, answer[0]);
        assertEquals(slack, first.get());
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
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) { if (refused.get()) throw new IllegalStateException("refused"); }
        });
        assertThrows(RuntimeException.class, () -> docks.slack(-1000, 20, false));
        refused.set(false);
        assertEquals(canal(TOWN).slack(-1000, 20, false), docks.slack(-1000, 20, false));
        assertEquals(0, docks.slack(-300, 20, false));
    }

    /** While the map is refused, column after column asks in vain, and little is set aside for each. */
    @Test
    void askingInVainCostsLittle() {
        EarthDocks.World map = world((x, z) -> WET);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            @Override public int cover(int x, int z) { return map.cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return map.sea(sx, sz); }
            @Override public int level(int x, int z) { return map.level(x, z); }
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) { throw new IllegalStateException("refused"); }
        });
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (int k = 0; k < 20; k++) assertThrows(IllegalStateException.class, () -> docks.slack(-1000, 20, false));
        long before = threads.getCurrentThreadAllocatedBytes();
        for (int k = 0; k < 100; k++) assertThrows(IllegalStateException.class, () -> docks.slack(-1000, 20, false));
        long each = (threads.getCurrentThreadAllocatedBytes() - before) / 100;
        assertTrue(each < 100_000, each + " bytes for each");
    }

    /** A thread goes on with the tile it asked last, but not once what that lacked has come, nor in another tile. */
    @Test
    void theTileAskedLastIsAskedWhetherItStands() {
        AtomicBoolean there = new AtomicBoolean();
        AtomicInteger asked = new AtomicInteger();
        EarthDocks.World map = world((x, z) -> x >= 0 || z >= 0 && z < WIDE ? WET : TOWN), wild = world((x, z) -> x >= 0 ? WET : TOWN);
        EarthDocks docks = new EarthDocks(new EarthDocks.World() {
            @Override public int cover(int x, int z) { return (there.get() ? map : wild).cover(x, z); }
            @Override public boolean sea(int sx, int sz) { return there.get() && map.sea(sx, sz); }
            @Override public int level(int x, int z) { return map.level(x, z); }
            @Override public int ground(int x, int z) { return map.ground(x, z); }
            @Override public boolean beside(int x, int z) { return map.beside(x, z); }
            @Override public void known(int x0, int z0, int x1, int z1) { asked.incrementAndGet(); }
            @Override public BooleanSupplier lackedSince(long mark) { return there.get() ? null : () -> !there.get(); }
        });
        for (int x = -300; x > -400; x--) assertEquals(FREE, docks.slack(x, 20, false));
        assertEquals(1, asked.get(), "one tile for them all");
        there.set(true);
        assertEquals(0, docks.slack(-400, 20, false), "made anew");
        assertEquals(FREE, docks.slack(-9000, 20, false));
        assertEquals(0, docks.slack(-400, 20, false));
        assertEquals(3, asked.get());
    }
}
