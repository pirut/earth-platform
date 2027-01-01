package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** What is drawn finer round the places a world names: only there, only as much as they say, and with no column left out. */
class FarSightsTest {
    private static final int HOLE = Far.DEFAULT_DETAIL, OUTER = 2 * Far.DEFAULT_DETAIL + 1, FINEST = Far.MIN_LEVEL;

    /** The choices for how sharp far terrain is: four normal ones and two extreme ones. */
    private static final double[] SCALES = {1, 1.3, 1.6, 2, 3, 4};

    /** One plan, seen from a place. */
    private static final class Seen {
        final int bx, bz, finest, hole, outer;
        final Far.Window window;
        final LongOpenHashSet split = new LongOpenHashSet(), held;
        final LongArrayList asked = new LongArrayList();

        Seen(int bx, int bz, List<Far.Sight> sights) { this(bx, bz, FINEST, HOLE, OUTER, sights); }

        Seen(int bx, int bz, int finest, int hole, int outer, List<Far.Sight> sights) {
            this.bx = bx;
            this.bz = bz;
            this.finest = finest;
            this.hole = hole;
            this.outer = outer;
            window = new Far.Window(bx, bz, finest, hole, outer);
            FarSights.plan(sights, bx, bz, finest, hole, outer, window::contains, split, asked::add);
            held = new LongOpenHashSet(asked);
        }

        /** Whether a column is held once all that was asked for has come. */
        boolean here(long key) { return window.contains(key) || held.contains(key); }

        /** Whether the walk draws a column with its children, from a place the player has moved on to since: it wants to, and has all four. */
        boolean open(int level, int x, int z, int fromX, int fromZ) {
            if (level <= finest || !Far.refined(level, x, z, fromX, fromZ, finest, hole, outer) && !split.contains(Far.key(level, x, z))) return false;
            for (int q = 0; q < 4; q++) if (!here(Far.key(level - 1, 2 * x + (q & 1), 2 * z + (q >> 1)))) return false;
            return true;
        }

        /** The level drawn at a block, or one past the coarsest where there is no far terrain. */
        int level(int x, int z) { return level(x, z, bx, bz); }

        int level(int x, int z, int fromX, int fromZ) {
            int level = Far.MAX_LEVEL;
            if (!window.contains(Far.key(level, Far.column(x, level), Far.column(z, level)))) return level + 1;
            while (open(level, Far.column(x, level), Far.column(z, level), fromX, fromZ)) level--;
            return level;
        }

        /** What must be so of every plan, whatever the sights. */
        void check(String at) {
            assertTrue(asked.size() <= MOST, at + ": asked for " + asked.size());
            assertEquals(held.size(), asked.size(), at + ": asked for twice");
            for (long key : held) {
                int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                assertFalse(window.contains(key), at + ": asked for what the levels hold anyway");
                long parent = Far.key(level + 1, x >> 1, z >> 1);
                assertTrue(here(parent), at + ": asked for a level " + level + " whose parent nobody asked for");
                assertTrue(split.contains(parent), at + ": asked for what is not drawn");
                for (int q = 0; q < 4; q++) assertTrue(held.contains(Far.key(level, x & ~1 | q & 1, z & ~1 | q >> 1)), at + ": a level " + level + " without its three sisters");
            }
            for (long key : split) {
                int level = Far.level(key), x = Far.x(key), z = Far.z(key);
                assertTrue(here(key), at + ": a level " + level + " is split that nobody holds");
                assertTrue(open(level, x, z, bx, bz), at + ": a level " + level + " is split without its children");
                assertTrue(level == Far.MAX_LEVEL || open(level + 1, x >> 1, z >> 1, bx, bz), at + ": a level " + level + " is split under one that is not");
            }
        }

        /**
         * A sight is drawn down to where neither it nor the levels round the player want it finer. The coarsest level's own ring
         * may hold columns that count as the middle of their level, though nobody holds what is under them: those need asking for.
         */
        void checkDrawn(Far.Sight sight, String at) {
            for (int corner = 0; corner < 5; corner++) {
                int x = sight.x() + (corner == 4 ? 0 : (corner % 2 * 2 - 1) * sight.radius()), z = sight.z() + (corner == 4 ? 0 : (corner / 2 * 2 - 1) * sight.radius());
                int level = level(x, z);
                if (level > Far.MAX_LEVEL || level <= finest) continue;
                assertFalse(Far.refined(level, Far.column(x, level), Far.column(z, level), bx, bz, finest, hole, outer),
                        at + ": level " + level + " at " + x + ", " + z + " of " + sight + " waits for finer columns nobody asked for");
            }
        }

        /** Levels side by side differ by one at the most round what was asked for, or by no more than without the sights. */
        void checkSides(String at) {
            Seen plain = new Seen(bx, bz, finest, hole, outer, List.of());
            for (long key : held) {
                int level = Far.level(key), width = Far.width(level), x0 = Far.x(key) * width, z0 = Far.z(key) * width;
                if (split.contains(key)) continue;
                for (int side = 0; side < 4; side++) for (int along = 0; along < width; along += Far.width(Far.MIN_LEVEL)) {
                    int inX = side == 0 ? x0 : side == 1 ? x0 + width - 1 : x0 + along, inZ = side == 2 ? z0 : side == 3 ? z0 + width - 1 : z0 + along;
                    int outX = side == 0 ? x0 - 1 : side == 1 ? x0 + width : inX, outZ = side == 2 ? z0 - 1 : side == 3 ? z0 + width : inZ;
                    int in = level(inX, inZ), out = level(outX, outZ);
                    if (out > Far.MAX_LEVEL) continue;
                    int was = Math.abs(plain.level(inX, inZ) - plain.level(outX, outZ));
                    assertTrue(Math.abs(in - out) <= Math.max(1, was), at + ": level " + in + " beside " + out + " at " + inX + ", " + inZ + ", and " + was + " apart without sights");
                }
            }
        }
    }

    /** As many columns as all sights together may ask for. */
    private static final int MOST = 4096;

    private static Far.Sight sight(Random random, int bx, int bz, int reach) {
        return new Far.Sight(bx + random.nextInt(-reach, reach), bz + random.nextInt(-reach, reach), random.nextInt(4) == 0 ? random.nextInt(513) : random.nextInt(80), random.nextInt(1, 4));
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
            seen.check(sight.toString());
            for (long key : seen.split) {
                int level = Far.level(key), width = Far.width(level);
                // The ones a sight touches, and one of the same size beside them.
                assertTrue(Math.abs(Far.x(key) * (long) width + width / 2 - sight.x()) <= sight.radius() + 2L * width
                        && Math.abs(Far.z(key) * (long) width + width / 2 - sight.z()) <= sight.radius() + 2L * width, "split far from the sight");
            }
            // A few dozen columns, of the many thousand the levels hold.
            assertTrue(seen.asked.size() <= 64 * sight.finer(), seen.asked.size() + " columns for " + sight);
        }
    }

    @Test void aWorldWithoutSightsNearPlansAsBefore() {
        for (List<Far.Sight> sights : List.of(List.<Far.Sight>of(), List.of(new Far.Sight(5_000_000, 0, 50, 3), new Far.Sight(0, Integer.MIN_VALUE, 512, 3)),
                List.of(new Far.Sight(5000, 0, 50, 0)))) {
            Seen seen = new Seen(0, 0, sights);
            assertTrue(seen.split.isEmpty() && seen.asked.isEmpty(), sights + " asks for nothing");
        }
        Seen near = new Seen(0, 0, List.of(new Far.Sight(20, 20, 50, 2)));
        assertTrue(near.asked.isEmpty(), "what is drawn at its finest asks for nothing");
        for (long key : near.split) assertTrue(Far.refined(Far.level(key), Far.x(key), Far.z(key), 0, 0, FINEST, HOLE, OUTER), "and splits nothing else");
    }

    /** As those of a zoomed view: whoever split them has asked for what is under them. */
    @Test void whatIsSplitAlreadyStaysAndIsNotAskedForAgain() {
        Far.Sight sight = new Far.Sight(6000, 0, 6, 2);
        Seen alone = new Seen(0, 0, List.of(sight));
        LongOpenHashSet split = new LongOpenHashSet(alone.split);
        LongArrayList asked = new LongArrayList();
        FarSights.plan(List.of(sight), 0, 0, FINEST, HOLE, OUTER, alone.window::contains, split, asked::add);
        assertTrue(asked.isEmpty());
        assertEquals(alone.split, split);

        // So many that the furthest is left out, which needs some of what is split already and more.
        Random random = new Random(53);
        Far.Sight last = new Far.Sight(25_000, 0, 512, 3);
        List<Far.Sight> sights = new ArrayList<>(List.of(last));
        for (int i = 0; i < 1023; i++) sights.add(new Far.Sight(random.nextInt(-20_000, 20_001), random.nextInt(-20_000, 20_001), 512, 3));
        LongOpenHashSet before = new Seen(0, 0, List.of(new Far.Sight(last.x(), last.z(), last.radius(), 2))).split, needs = new Seen(0, 0, List.of(last)).split;
        assertTrue(needs.containsAll(before) && needs.size() > before.size(), "the sight needs these and more");
        assertFalse(new Seen(0, 0, sights).split.containsAll(before), "no other sight splits them all");
        split = new LongOpenHashSet(before);
        asked.clear();
        FarSights.plan(sights, 0, 0, FINEST, HOLE, OUTER, alone.window::contains, split, asked::add);
        assertFalse(split.containsAll(needs), "the sight is left out");
        assertTrue(split.containsAll(before), "what was split already still is");
        assertTrue(asked.size() <= MOST, "asked for " + asked.size());
        for (long key : asked) assertFalse(before.contains(Far.key(Far.level(key) + 1, Far.x(key) >> 1, Far.z(key) >> 1)), "asked for again");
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

    /** Every distance and sharpness there is, with players and sights anywhere, near the borders of the coarsest columns more often than not. */
    @Test void everyPlanHoldsTogetherAtEverySetting() {
        Random random = new Random(41);
        for (int detail = 4; detail <= Far.MAX_DETAIL; detail++) for (double scale : SCALES) for (int round = 0; round < 6; round++) {
            int hole = Far.hole(scale, detail), outer = 2 * detail + 1, finest = random.nextBoolean() ? random.nextInt(7) : FINEST;
            int bx = random.nextInt(-3_000_000, 3_000_000), bz = random.nextInt(-3_000_000, 3_000_000), top = Far.width(Far.MAX_LEVEL);
            List<Far.Sight> sights = new ArrayList<>();
            for (int i = random.nextInt(1, 6); i > 0; i--) {
                Far.Sight sight = sight(random, bx, bz, random.nextBoolean() ? 6000 : (outer + 1) * top);
                // On the inner or outer edge of the coarsest level's own ring, where an extreme sharpness has the levels jump.
                if (random.nextBoolean()) sight = new Far.Sight((Far.column(bx, Far.MAX_LEVEL) + (random.nextBoolean() ? 1 : -1) * (outer - random.nextInt(2))) * top + random.nextInt(-90, 90),
                        sight.z(), sight.radius(), sight.finer());
                sights.add(sight);
            }
            String at = "detail " + detail + ", sharpness " + scale + ", finest " + finest + ", player " + bx + ", " + bz + ", " + sights;
            Seen seen = new Seen(bx, bz, finest, hole, outer, sights);
            seen.check(at);
            seen.checkSides(at);
            for (Far.Sight sight : sights) seen.checkDrawn(sight, at);
        }
    }

    /** With an extreme sharpness the coarsest level keeps a ring whose next finer columns would count as the middle of theirs, but are not there. */
    @Test void aSightInTheCoarsestRingIsAskedForAllTheWayDown() {
        int detail = 4, outer = 9, hole = Far.hole(4, detail), bx = 68265, bz = 56887, border = 32768;
        assertEquals(Far.MAX_HOLE, 48);
        // The finest level is 5 or 6 for who is high up or as fast as the jet stream.
        for (int finest = FINEST; finest <= 6; finest++) for (int finer = 1; finer <= 3; finer++) for (int off = -3000; off <= 1000; off += 250) for (int radius : new int[] {0, 30, 512}) {
            Far.Sight sight = new Far.Sight(border + off, bz, radius, finer);
            String at = "hole 48, finest " + finest + ", " + sight;
            Seen seen = new Seen(bx, bz, finest, 48, outer, List.of(sight));
            seen.check(at);
            seen.checkSides(at);
            seen.checkDrawn(sight, at);
        }
        // The same with what the sharpest setting gives.
        Far.Sight ring = new Far.Sight(border - 2000, bz, 20, 1);
        Seen seen = new Seen(bx, bz, FINEST, hole, outer, List.of(ring));
        seen.check("the ring");
        assertEquals(Far.MAX_LEVEL, new Seen(bx, bz, FINEST, hole, outer, List.of()).level(ring.x(), ring.z()));
        assertTrue(seen.level(ring.x(), ring.z()) < Far.MAX_LEVEL - 1, "drawn at level " + seen.level(ring.x(), ring.z()));
    }

    /** The longest list a server can send, of the widest and finest sights there are. */
    @Test void allSightsTogetherAskForNoMoreThanTheyMay() {
        Random random = new Random(43);
        for (int reach : new int[] {0, 3000, 20_000, 150_000}) for (double scale : SCALES) for (int detail : new int[] {4, Far.DEFAULT_DETAIL, Far.MAX_DETAIL}) {
            int hole = Far.hole(scale, detail), outer = 2 * detail + 1;
            List<Far.Sight> sights = new ArrayList<>();
            for (int i = 0; i < 1024; i++) sights.add(new Far.Sight(random.nextInt(-reach, reach + 1), random.nextInt(-reach, reach + 1), 512, 3));
            String at = "1024 within " + reach + " blocks, detail " + detail + ", sharpness " + scale;
            Seen seen = new Seen(0, 0, FINEST, hole, outer, sights);
            seen.check(at);
            if (scale == 1 || scale == 4) seen.checkSides(at);
            // The nearest is drawn as it is alone: the far ones are left out.
            Far.Sight nearest = Collections.min(sights, java.util.Comparator.comparingInt(s -> Math.max(Math.abs(s.x()), Math.abs(s.z()))));
            Seen alone = new Seen(0, 0, FINEST, hole, outer, List.of(nearest));
            assertTrue(seen.held.containsAll(alone.held), at + ": the nearest one lacks something");
            for (int again = 0; again < 3; again++) {
                Collections.shuffle(sights, random);
                Seen other = new Seen(0, 0, FINEST, hole, outer, sights);
                assertEquals(seen.held, other.held, at + ": the order of the list counts");
                assertEquals(seen.split, other.split, at + ": the order of the list counts");
            }
        }
    }

    /** The plan is made every ten ticks and the walk goes by where the player is now. What a sight is drawn at must not go coarser in between. */
    @Test void aStepOverARingsEdgeDoesNotCoarsenASight() {
        // One whose third level the player's levels split from 0, and no more from a block further off.
        Far.Sight sight = new Far.Sight(1408, 0, 6, 2);
        assertTrue(Far.refined(3, 11, 0, 0, 0, FINEST, HOLE, OUTER) && !Far.refined(3, 11, 0, -1, 0, FINEST, HOLE, OUTER));
        Seen seen = new Seen(0, 0, List.of(sight));
        assertEquals(1, seen.level(1408, 0));
        assertEquals(1, seen.level(1408, 0, -1, 0), "one block further off, before the next plan");
        Random random = new Random(47);
        for (int detail = 4; detail <= Far.MAX_DETAIL; detail += 2) for (double scale : SCALES) for (int round = 0; round < 40; round++) {
            int hole = Far.hole(scale, detail), outer = 2 * detail + 1;
            // On the edge of a column of some level, from where a step goes into the next.
            int width = Far.width(random.nextInt(1, 8)), bx = random.nextInt(-400, 400) * width, bz = random.nextInt(-400, 400) * width;
            int level = random.nextInt(1, 8), ring = (Far.hole(level, hole, outer) + random.nextInt(2)) * Far.width(level);
            sight = new Far.Sight(bx + (random.nextBoolean() ? ring : -ring) + random.nextInt(-60, 60), bz + random.nextInt(-ring, ring + 1), random.nextInt(60), random.nextInt(1, 4));
            seen = new Seen(bx, bz, FINEST, hole, outer, List.of(sight));
            for (int step = 0; step < 4; step++) for (int corner = 0; corner < 5; corner++) {
                int toX = bx + (step == 0 ? -1 : step == 1 ? 1 : 0), toZ = bz + (step == 2 ? -1 : step == 3 ? 1 : 0);
                int x = sight.x() + (corner == 4 ? 0 : (corner % 2 * 2 - 1) * sight.radius()), z = sight.z() + (corner == 4 ? 0 : (corner / 2 * 2 - 1) * sight.radius());
                assertTrue(seen.level(x, z, toX, toZ) <= seen.level(x, z), "detail " + detail + ", sharpness " + scale + ", from " + bx + ", " + bz + " to " + toX + ", " + toZ + ", " + sight
                        + ": level " + seen.level(x, z) + " becomes " + seen.level(x, z, toX, toZ));
            }
        }
    }

    /** At the very edge of what a block's number can be. */
    @Test void aSightAtTheEndOfTheNumbersIsNoTrouble() {
        for (int end : new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            int bx = end > 0 ? end - 3000 : end + 3000;
            Seen seen = new Seen(bx, 0, List.of(new Far.Sight(end, 0, 512, 2)));
            seen.check("at " + end);
            assertFalse(seen.asked.isEmpty(), "at " + end + " it is drawn finer");
        }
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
