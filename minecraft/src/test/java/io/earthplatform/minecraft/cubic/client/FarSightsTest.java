package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** What is drawn finer round the places a world names: only there, only as much as they say, and with no column left out. */
class FarSightsTest {
    private static final int HOLE = Far.DEFAULT_DETAIL, OUTER = 2 * Far.DEFAULT_DETAIL + 1, FINEST = Far.MIN_LEVEL;

    /** One plan, seen from a place. */
    private static final class Seen {
        final int bx, bz;
        final Far.Window window;
        final LongOpenHashSet split = new LongOpenHashSet();
        final LongArrayList asked = new LongArrayList();

        Seen(int bx, int bz, List<Far.Sight> sights) {
            this.bx = bx;
            this.bz = bz;
            window = new Far.Window(bx, bz, FINEST, HOLE, OUTER);
            FarSights.plan(sights, bx, bz, FINEST, HOLE, OUTER, window::contains, split, asked::add);
        }

        boolean ring(int level, int x, int z) { return Far.refined(level, x, z, bx, bz, FINEST, HOLE, OUTER); }

        /** The level drawn at a block, and that every column on the way down to it is there. */
        int level(int x, int z) {
            int level = Far.MAX_LEVEL;
            while (level > FINEST && (ring(level, Far.column(x, level), Far.column(z, level)) || split.contains(Far.key(level, Far.column(x, level), Far.column(z, level))))) {
                level--;
                long key = Far.key(level, Far.column(x, level), Far.column(z, level));
                assertTrue(window.contains(key) || asked.contains(key), "nobody asked for a column that is drawn, level " + level);
            }
            return level;
        }
    }

    private static int plain(int bx, int bz, int x, int z) { return new Seen(bx, bz, List.of()).level(x, z); }

    @Test void aSightIsDrawnAsMuchFinerAsItSays() {
        // From about 700 m to 20 km: what the sign, 2.6 km from the observatory, and a statue need.
        for (int finer = 0; finer <= Far.Sight.MAX_FINER; finer++) for (int away = 300; away < 20_000; away += 170) {
            Far.Sight sight = new Far.Sight(1000, -3000, 6, finer);
            int bx = 1000 - away, bz = -3000 + away / 3;
            Seen seen = new Seen(bx, bz, List.of(sight));
            int plain = plain(bx, bz, sight.x(), sight.z()), got = seen.level(sight.x(), sight.z());
            String at = finer + " finer, " + away + " blocks off";
            // One level finer reaches twice as far, two four times. Columns' own edges make it a level more or less where the levels change.
            int due = Math.max(FINEST, plain - finer);
            assertTrue(got >= due && got <= Math.min(plain, due + (finer == 0 ? 0 : 1)), at + ": " + got + ", and " + plain + " without");
            for (int corner = 0; corner < 4; corner++) {
                int x = sight.x() + (corner % 2 * 2 - 1) * sight.radius(), z = sight.z() + (corner / 2 * 2 - 1) * sight.radius();
                assertTrue(Math.abs(seen.level(x, z) - got) <= 1, at + ": its own corners go together");
            }
        }
        // Where the pictures were taken: 8 blocks a voxel becomes 2, and 32 becomes 8.
        Far.Sight sign = new Far.Sight(0, 0, 6, 2);
        assertEquals(3, plain(2100, 1500, 0, 0));
        assertEquals(1, new Seen(2100, 1500, List.of(sign)).level(0, 0));
        assertEquals(5, plain(6300, 0, 0, 0));
        assertEquals(3, new Seen(6300, 0, List.of(sign)).level(0, 0));
    }

    @Test void nothingElseIsSplitOrAskedFor() {
        Random random = new Random(7);
        for (int round = 0; round < 400; round++) {
            Far.Sight sight = new Far.Sight(random.nextInt(-40_000, 40_000), random.nextInt(-40_000, 40_000), random.nextInt(0, 80), random.nextInt(1, 3));
            Seen seen = new Seen(0, 0, List.of(sight));
            for (long key : seen.split) {
                int level = Far.level(key), width = Far.width(level);
                // The ones a sight touches, and one of the same size beside them.
                assertTrue(Math.abs(Far.x(key) * (long) width + width / 2 - sight.x()) <= sight.radius() + 2L * width
                        && Math.abs(Far.z(key) * (long) width + width / 2 - sight.z()) <= sight.radius() + 2L * width, "split far from the sight");
                assertFalse(seen.ring(level, Far.x(key), Far.z(key)), "split anyway");
                for (int q = 0; q < 4; q++) {
                    long child = Far.key(level - 1, 2 * Far.x(key) + (q & 1), 2 * Far.z(key) + (q >> 1));
                    assertTrue(seen.window.contains(child) || seen.asked.contains(child), "a child of a split column is missing, so it would never be drawn");
                }
            }
            LongOpenHashSet once = new LongOpenHashSet(seen.asked);
            assertEquals(once.size(), seen.asked.size(), "asked for twice");
            for (long key : once) {
                assertFalse(seen.window.contains(key), "asked for what the levels hold anyway");
                assertTrue(seen.split.contains(Far.key(Far.level(key) + 1, Far.x(key) >> 1, Far.z(key) >> 1)), "asked for what is not drawn");
            }
            // A few dozen columns, of the many thousand the levels hold.
            assertTrue(once.size() <= 64 * sight.finer(), once.size() + " columns for " + sight);
        }
    }

    @Test void aWorldWithoutSightsNearPlansAsBefore() {
        for (List<Far.Sight> sights : List.of(List.<Far.Sight>of(), List.of(new Far.Sight(5_000_000, 0, 50, 3), new Far.Sight(0, Integer.MIN_VALUE, 512, 3)),
                List.of(new Far.Sight(5000, 0, 50, 0)), List.of(new Far.Sight(20, 20, 50, 2)))) {
            Seen seen = new Seen(0, 0, sights);
            assertTrue(seen.split.isEmpty() && seen.asked.isEmpty(), sights + " asks for nothing");
        }
    }

    @Test void theGroundBesideASightIsNeverMoreThanOneLevelOff() {
        Random random = new Random(11);
        for (int round = 0; round < 60; round++) {
            Far.Sight sight = new Far.Sight(random.nextInt(-9000, 9000), random.nextInt(-9000, 9000), random.nextInt(0, 60), random.nextInt(1, 4));
            Seen seen = new Seen(0, 0, List.of(sight));
            int reach = 900, step = 32;
            for (int z = sight.z() - reach; z < sight.z() + reach; z += step) for (int x = sight.x() - reach; x < sight.x() + reach; x += step) {
                int here = seen.level(x, z);
                assertTrue(Math.abs(here - seen.level(x + step, z)) <= 1 && Math.abs(here - seen.level(x, z + step)) <= 1,
                        sight + ": two levels meet at " + x + ", " + z);
            }
        }
    }

    @Test void whatAZoomedViewSplitsAlreadyIsNotAskedForAgain() {
        Far.Sight sight = new Far.Sight(6000, 0, 6, 2);
        Seen alone = new Seen(0, 0, List.of(sight));
        LongOpenHashSet split = new LongOpenHashSet(alone.split);
        LongArrayList asked = new LongArrayList();
        FarSights.plan(List.of(sight), 0, 0, FINEST, HOLE, OUTER, alone.window::contains, split, asked::add);
        assertTrue(asked.isEmpty());
        assertEquals(alone.split, split);
    }

    @Test void aSightCannotAskForMoreThanIsAllowed() {
        Far.Sight wild = new Far.Sight(0, 0, Integer.MAX_VALUE, 99);
        assertEquals(Far.Sight.MAX_RADIUS, wild.radius());
        assertEquals(Far.Sight.MAX_FINER, wild.finer());
        Far.Sight none = new Far.Sight(0, 0, -5, -5);
        assertEquals(0, none.radius());
        assertEquals(0, none.finer());
    }

    @Test void thePlanAsksForASightsColumnsAndSplitsThem() {
        Far.Sight sight = new Far.Sight(6000, 0, 6, 2);
        Seen alone = new Seen(0, 0, List.of(sight));
        assertFalse(alone.asked.isEmpty());
        for (boolean with : new boolean[] {false, true}) {
            var out = new FarRenderer.PlanSnapshot(0, 0, null, FINEST, HOLE, OUTER, 1, 0, null, net.minecraft.world.phys.Vec3.ZERO, 0, 0,
                    FarZoom.Motion.STILL, 0, 0, null, new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>(), new LongOpenHashSet(), new LongOpenHashSet(),
                    new LongOpenHashSet(), new LongOpenHashSet(), false, new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap(), 20,
                    new FarRenderer.PlanResult(), null, false, with ? List.of(sight) : List.of()).compute().out();
            assertEquals(with ? alone.split : new LongOpenHashSet(), out.split);
            for (long key : alone.asked) {
                assertEquals(with, out.wanted.contains(key), "is kept");
                assertEquals(with, out.plan.contains(key), "is asked for");
            }
            LongOpenHashSet kept = new LongOpenHashSet();
            alone.window.forEach(kept::add);
            assertEquals(kept.size() + (with ? alone.asked.size() : 0), out.wanted.size());
        }
    }
}
