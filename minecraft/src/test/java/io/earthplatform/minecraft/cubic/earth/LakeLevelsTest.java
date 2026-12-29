package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.earth.LakeLevels.Answer;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Water;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Why;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link LakeLevels}: one body of water, one level (#329, #400), over land and water drawn here. */
@Timeout(60)
class LakeLevelsTest {
    @FunctionalInterface private interface Wet { boolean at(double x, double z); }

    /** A drawn piece of country that counts what is read of it. */
    private static final class Country {
        final AtomicLong waterReads = new AtomicLong(), groundReads = new AtomicLong();
        final LakeLevels.WaterMap map;
        final LakeLevels.Ground ground;

        Country(LakeLevels.WaterMap map, LakeLevels.Ground ground) {
            this.map = (x, z) -> { waterReads.incrementAndGet(); return map.at(x, z); };
            this.ground = (x, z) -> { groundReads.incrementAndGet(); return ground.metres(x, z); };
        }

        static Country of(Wet lake, LakeLevels.Ground ground) {
            return new Country((x, z) -> lake.at(x, z) ? Water.LAKE : Water.NONE, ground);
        }

        LakeLevels levels() { return new LakeLevels(map, ground); }
    }

    private static Wet circle(double cx, double cz, double radius) {
        return (x, z) -> (x - cx) * (x - cx) + (z - cz) * (z - cz) < radius * radius;
    }

    /** Noise up to {@code metres} either way, the same at a point whoever asks. */
    private static double noise(int x, int z, double metres) {
        long h = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        h = (h ^ h >>> 31) * 0xBF58476D1CE4E5B9L;
        return ((h >>> 40) / (double) (1 << 24) * 2 - 1) * metres;
    }

    /** Every {@code step}-th water column in a square. */
    private static List<int[]> columns(Wet lake, int x0, int z0, int x1, int z1, int step) {
        List<int[]> at = new ArrayList<>();
        for (int z = z0; z < z1; z += step) for (int x = x0; x < x1; x += step) if (lake.at(x, z)) at.add(new int[] {x, z});
        assertFalse(at.isEmpty());
        return at;
    }

    private static Answer only(LakeLevels levels, List<int[]> columns) {
        Set<Answer> seen = new HashSet<>();
        for (int[] at : columns) seen.add(levels.at(at[0], at[1]));
        assertEquals(1, seen.size(), "one answer over the whole body, got " + seen);
        return seen.iterator().next();
    }

    @Test
    void aSmallLakeOnClimbingGroundHasOneSurface() {
        // Inkerman (#329): a lake 150 m across whose ground the survey climbs from 16 to 31 m.
        Wet lake = circle(0, 0, 75);
        Country country = Country.of(lake, (x, z) -> 23.5 + 7.5 * Math.clamp(x / 75.0, -1, 1));
        List<int[]> columns = columns(lake, -80, -80, 80, 80, 1);
        Answer answer = only(country.levels(), columns);
        assertTrue(answer.level(), answer.toString());
        assertTrue(answer.surface() >= 16 && answer.surface() <= 19, "low on its ground: " + answer);
        for (int[] at : columns) {
            double bed = answer.bed(country.ground.metres(at[0], at[1]), 2);
            assertTrue(bed <= answer.surface() - 2, "water over the bed everywhere");
        }
    }

    @Test
    void aPitAndASpikeDoNotMoveALevelLake() {
        // Merimbula (#400): a height tile with a pit 1638 m deep under the water.
        Wet lake = circle(0, 0, 200);
        LakeLevels.Ground ground = (x, z) -> Math.hypot(x - 40, z) < 30 ? -1638 : Math.hypot(x + 60, z + 20) < 20 ? 60 : 1;
        Answer answer = only(Country.of(lake, ground).levels(), columns(lake, -200, -200, 200, 200, 3));
        assertTrue(answer.level(), answer.toString());
        assertEquals(1, answer.surface(), 1e-6);
        assertEquals(-3, answer.bed(-1638, 4), 1e-6, "a pit no lake has is filled to the lake's own depth");
        assertEquals(-3, answer.bed(60, 4), 1e-6, "a spike is cut down to it");
        assertEquals(-3, answer.bed(1, 4), 1e-6);
        assertEquals(-9, answer.bed(-9, 4), 1e-6, "a bed the survey may really have measured stays");
    }

    @Test
    void twoLakesTwentyMetresApartKeepTheirOwnLevels() {
        for (int gap : new int[] {-23, -10, 0, 3, 11}) {
            Wet west = (x, z) -> x >= gap - 200 && x < gap && Math.abs(z) < 90, east = (x, z) -> x >= gap + 20 && x < gap + 220 && Math.abs(z) < 90;
            LakeLevels levels = Country.of((x, z) -> west.at(x, z) || east.at(x, z), (x, z) -> x < gap + 10 ? 100 : 106).levels();
            assertEquals(100, only(levels, columns(west, -300, -100, 300, 100, 1)).surface(), 1e-6);
            assertEquals(106, only(levels, columns(east, -300, -100, 300, 100, 1)).surface(), 1e-6);
        }
    }

    @Test
    void aSlopingRiverReachHasNoAnswer() {
        // 900 m of river 40 m wide, bent, falling 14 m.
        Wet river = (x, z) -> x >= 0 && x < 900 && Math.abs(z - 80 * Math.sin(x / 150.0)) < 20;
        Answer answer = only(Country.of(river, (x, z) -> 200 - x * 14 / 900.0 + noise(x, z, 1)).levels(), columns(river, 0, -120, 900, 120, 2));
        assertEquals(Why.SLOPES, answer.why());
        assertFalse(answer.level());
        assertThrows(IllegalStateException.class, answer::surface);
    }

    @Test
    void aRiverRoundAHairpinHasNoAnswer() {
        // Down one side and back up the other: both ends lie side by side, 16 m apart in height.
        double r = 250, length = Math.PI * r;
        Wet river = (x, z) -> z >= 0 && Math.abs(Math.hypot(x, z) - r) < 20;
        LakeLevels.Ground ground = (x, z) -> 300 - 16 * Math.atan2(Math.max(0, z), x) * r / length;
        assertEquals(Why.SLOPES, only(Country.of(river, ground).levels(), columns(river, -280, 0, 280, 280, 3)).why());
    }

    @Test
    void aNoisyLakeIsNotARiver() {
        Wet round = circle(500, -300, 260), narrow = (x, z) -> x >= 0 && x < 1000 && Math.abs(z) < 40;
        for (Wet lake : List.of(round, narrow)) {
            Answer answer = only(Country.of(lake, (x, z) -> 50 + noise(x, z, 3)).levels(), columns(lake, 0, -600, 1000, 100, 5));
            assertTrue(answer.level(), answer.toString());
            assertTrue(answer.surface() >= 47 && answer.surface() <= 50, answer.toString());
        }
    }

    @Test
    void theAnswerDoesNotDependOnWhoAsksFirst() throws Exception {
        // One bent lake, moved so the finder's cells cut it at other places each time.
        Random random = new Random(329);
        for (int[] move : new int[][] {{0, 0}, {1, 7}, {-64, 127}, {513, -1029}, {-100_003, 77_777}}) {
            Wet lake = (x, z) -> {
                double dx = x - move[0], dz = z - move[1];
                return Math.hypot(dx, dz) < 160 || Math.abs(dz - dx / 2) < 35 && dx >= 0 && dx < 420;
            };
            LakeLevels.Ground ground = (x, z) -> 70 + noise(x, z, 3);
            List<int[]> columns = columns(lake, move[0] - 200, move[1] - 200, move[0] + 450, move[1] + 300, 3);
            Answer first = null;
            for (int run = 0; run < 6; run++) {
                Collections.shuffle(columns, random);
                Answer answer = only(Country.of(lake, ground).levels(), columns);
                if (first == null) first = answer;
                assertEquals(first, answer);
                assertTrue(answer.level());
            }
            Country shared = Country.of(lake, ground);
            assertEquals(first, onThreads(shared.levels(), columns, 8, random));
            Country alone = Country.of(lake, ground);
            only(alone.levels(), columns);
            assertEquals(alone.groundReads.get(), shared.groundReads.get(), "the body's ground is read once however many ask");
        }
    }

    private static Answer onThreads(LakeLevels levels, List<int[]> columns, int threads, Random random) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Answer>> found = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                List<int[]> mine = new ArrayList<>(columns);
                Collections.shuffle(mine, new Random(random.nextLong()));
                found.add(pool.submit(() -> { start.await(); return only(levels, mine); }));
            }
            start.countDown();
            Set<Answer> seen = new HashSet<>();
            for (Future<Answer> answer : found) seen.add(answer.get(50, TimeUnit.SECONDS));
            assertEquals(1, seen.size(), "every thread the same: " + seen);
            return seen.iterator().next();
        } finally { pool.shutdownNow(); }
    }

    @Test
    void aLakeTwelveKilometresLongHasOneLevel() {
        Wet lake = (x, z) -> x >= -5000 && x < 7000 && Math.abs(z - 500 * Math.sin(x / 1500.0)) < 260;
        LakeLevels.Ground ground = (x, z) -> 100 + noise(x, z, 3);
        List<int[]> columns = columns(lake, -5000, -800, 7000, 800, 37);
        LakeLevels forward = Country.of(lake, ground).levels(), back = Country.of(lake, ground).levels();
        Answer one = only(forward, columns);
        Collections.reverse(columns);
        assertEquals(one, only(back, columns));
        assertTrue(one.level(), one.toString());
        assertTrue(one.surface() >= 97 && one.surface() <= 100, one.toString());
    }

    @Test
    void waterPastTheCapHasNoAnswerFromAnyEnd() {
        // Longer than the cap: the middle is over a cap's half from both ends.
        int half = LakeLevels.SPAN * 3 / 4;
        Wet canal = (x, z) -> Math.abs(x) < half && Math.abs(z) < 12;
        Country country = Country.of(canal, (x, z) -> 10);
        for (int x : new int[] {0, half - 5, -half + 5, 1234}) assertEquals(Why.TOO_BIG, country.levels().at(x, 0).why());
        assertEquals(0, only2(country, half).groundReads.get(), "no ground is read for water past the cap");
    }

    private static Country only2(Country country, int half) {
        LakeLevels levels = country.levels();
        for (int x = -half + 1; x < half; x += 200) assertEquals(Why.TOO_BIG, levels.at(x, 0).why());
        return country;
    }

    @Test
    void theSeaAndGlacierWaterAreNeverLevelled() {
        // A lagoon open to the sea at one end, and a lake with a glacier in it.
        LakeLevels.WaterMap map = (x, z) -> {
            if (Math.abs(z) < 100 && x >= 0 && x < 600) return x < 40 ? Water.SEA : Water.LAKE;
            if (Math.abs(z - 1000) < 100 && x >= 0 && x < 600) return x < 40 ? Water.GLACIER : Water.LAKE;
            return Water.NONE;
        };
        LakeLevels levels = new LakeLevels(map, (x, z) -> 1);
        for (int x : new int[] {5, 60, 590}) {
            assertEquals(Why.SEA, levels.at(x, 0).why());
            assertEquals(Why.GLACIER, levels.at(x, 1000).why());
        }
        assertEquals(Why.NOT_WATER, levels.at(300, 500).why());
    }

    @Test
    void waterDoesNotStandOverItsLowBankButAnOutletDoesNotDrainIt() {
        // The west quarter of the shore, 90 m wide, lies five metres down: that is a bank.
        Wet lake = circle(0, 0, 120);
        LakeLevels.Ground low = (x, z) -> x < -90 ? 45 : 50 + noise(x, z, 2);
        Answer banked = Country.of(lake, low).levels().at(0, 0);
        assertEquals(45, banked.surface(), 1e-6, "down to the bank: " + banked);
        // A gap 16 m wide with a stream's bed six metres down is an outlet: the lake keeps its level.
        LakeLevels.Ground outlet = (x, z) -> x < -110 && Math.abs(z) < 8 ? 44 : 50;
        Answer kept = Country.of(lake, outlet).levels().at(0, 0);
        assertEquals(50, kept.surface(), 1e-6, "an outlet is no bank: " + kept);
    }

    @Test
    void aSurfaceTheSurveyMeasuredStandsOverItsBlurredShore() {
        // Bled: water flat to centimetres, and a shore the survey blurs to three metres under it over much of its length.
        Wet lake = circle(0, 0, 300);
        LakeLevels.Ground ground = (x, z) -> lake.at(x, z) ? 475 : x < 0 ? 472 : 476;
        assertEquals(475, Country.of(lake, ground).levels().at(0, 0).surface(), 1e-6);
        // The world raises ground up to four blocks under the water beside it, and no more.
        LakeLevels.Ground lower = (x, z) -> lake.at(x, z) ? 475 : x < 0 ? 469 : 476;
        assertEquals(473, Country.of(lake, lower).levels().at(0, 0).surface(), 1e-6);
    }

    @Test
    void aLakeJoinedToFarLowerWaterHasNoAnswer() {
        // Lohjanjärvi: a rough lake at 100 m joined to another 14 m lower, together too round for a river.
        Wet lake = (x, z) -> Math.abs(z) < 300 && x >= 0 && x < 900;
        LakeLevels.Ground ground = (x, z) -> (x < 700 ? 100 : 86) + noise(x, z, 3);
        assertEquals(Why.ROUGH, only(Country.of(lake, ground).levels(), columns(lake, 0, -300, 900, 300, 7)).why());
    }

    @Test
    void drownedValleysAndMountainsidesHaveNoAnswer() {
        // A reservoir filled after the survey: a valley under it, its shore all round 60 m up.
        Wet lake = circle(0, 0, 200);
        assertEquals(Why.DROWNED, Country.of(lake, (x, z) -> Math.min(160, 100 + Math.hypot(x, z) * 0.3)).levels().at(0, 0).why());
        // A shadow mapped as water on a face climbing 200 m.
        assertEquals(Why.ROUGH, Country.of(lake, (x, z) -> 500 + x / 2.0).levels().at(0, 0).why());
    }

    @Test
    void theShoresLastColumnsTakeTheLakesLevel() {
        // Columns whose own cell reads dry at its middle, and a creek too thin for the grid.
        Wet lake = (x, z) -> x >= 0 && x < 203 && z >= 0 && z < 203;
        LakeLevels levels = Country.of(lake, (x, z) -> 30).levels();
        assertEquals(30, levels.at(202, 100).surface(), 1e-6);
        assertEquals(30, levels.at(202, 202).surface(), 1e-6);
        // Beside the lake over three blocks of land: another water, not this one.
        Wet both = (x, z) -> lake.at(x, z) || x >= 206 && x < 208 && z >= 0 && z < 203;
        assertFalse(Country.of(both, (x, z) -> 30).levels().at(207, 100).level());
    }

    @Test
    void groundThatCannotBeReadIsNotRemembered() {
        Wet lake = circle(0, 0, 60);
        boolean[] offline = {true};
        LakeLevels levels = Country.of(lake, (x, z) -> {
            if (offline[0]) throw new IllegalStateException("no tile");
            return 12;
        }).levels();
        assertThrows(IllegalStateException.class, () -> levels.at(0, 0));
        offline[0] = false;
        assertEquals(12, levels.at(0, 0).surface(), 1e-6);
        assertEquals(Why.UNREAD, Country.of(lake, (x, z) -> Double.NaN).levels().at(0, 0).why());
    }

    @Test
    void askingAgainReadsNothingAndTheCacheIsBounded() {
        Wet lake = circle(0, 0, 75);
        Country country = Country.of(lake, (x, z) -> 20);
        LakeLevels levels = country.levels();
        Answer first = levels.at(0, 0);
        long water = country.waterReads.get(), ground = country.groundReads.get();
        assertTrue(water <= 9 * 256, "a pond reads a few cells' cover: " + water);
        assertTrue(ground <= 600, "and only its own ground and shore: " + ground);
        assertSame(first, levels.at(-20, 30));
        assertEquals(water, country.waterReads.get());
        assertEquals(ground, country.groundReads.get());

        // A pond in every part of a wide country: far more than the caches hold.
        LakeLevels many = new LakeLevels((x, z) -> Math.floorMod(x, 128) < 40 && Math.floorMod(z, 128) < 40 ? Water.LAKE : Water.NONE, (x, z) -> 5, 64, 64);
        for (int k = 0; k < 2000; k++) assertTrue(many.at(k * 128 + 20, 20).level());
        assertTrue(many.cached() <= 2 * (64 + 64), "bounded: " + many.cached());
    }
}
