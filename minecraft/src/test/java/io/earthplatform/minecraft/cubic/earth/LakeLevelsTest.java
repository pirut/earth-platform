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
import java.util.Arrays;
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
        // A dam ten metres high over a quarter of the shore, and one of thirty over a third: the water was measured.
        assertEquals(300, Country.of(lake, (x, z) -> lake.at(x, z) ? 300 : x < -200 ? 290 : 301).levels().at(0, 0).surface(), 1e-6);
        assertEquals(300, Country.of(lake, (x, z) -> lake.at(x, z) ? 300 : x < -150 ? 270 : 301).levels().at(0, 0).surface(), 1e-6);
        // A pond of one cell has one reading, which proves nothing: it does not stand fifteen metres over its bank.
        assertFalse(Country.of((x, z) -> x >= 0 && x < 8 && z >= 0 && z < 8, (x, z) -> x >= 0 && x < 8 && z >= 0 && z < 8 ? 48 : 33).levels().at(4, 4).level());
        // A tarn under walls twelve metres high all round.
        Answer tarn = Country.of(lake, (x, z) -> lake.at(x, z) ? 900 : 912).levels().at(0, 0);
        assertTrue(tarn.level(), tarn.toString());
        assertEquals(900, tarn.surface(), 1e-6);
    }

    // Water at more than one height, joined ------------------------------------------------------

    private static Wet river(double x0, double x1, double width) { return (x, z) -> x >= x0 && x < x1 && Math.abs(z) < width / 2; }

    private static Wet either(Wet a, Wet b) { return (x, z) -> a.at(x, z) || b.at(x, z); }

    /** No column may stand more than a few metres over or under its own ground, however the water is told apart. */
    private static void fits(LakeLevels levels, Wet water, LakeLevels.Ground ground, int x0, int z0, int x1, int z1, double most) {
        for (int[] at : columns(water, x0, z0, x1, z1, 9)) {
            Answer answer = levels.at(at[0], at[1]);
            if (answer.level()) assertEquals(ground.metres(at[0], at[1]), answer.surface(), most, "at " + at[0] + "," + at[1] + " " + answer);
        }
    }

    @Test
    void aRiverIsCutOffTheLakeItLeavesOrFeeds() {
        // Radius of the lake, length of the river, and how far it falls (or climbs) from the lake.
        for (int[] c : new int[][] {{1500, 1500, -60}, {1500, 1500, 60}, {600, 800, 32}, {600, 800, -32}, {100, 3000, -60}, {300, 900, -20}, {300, 400, 14}}) {
            for (int shift : new int[] {0, 8, 72}) {
                int radius = c[0], end = radius + c[1];
                Wet lake = circle(shift, 0, radius), water = either(lake, river(shift, shift + end, 24));
                LakeLevels.Ground ground = (x, z) -> 500 + c[2] * Math.clamp((x - shift - radius) / (double) c[1], 0, 1);
                LakeLevels levels = Country.of(water, ground).levels();
                String what = Arrays.toString(c) + " moved " + shift;
                assertEquals(500, only(levels, columns(lake, shift - radius, -radius, shift + radius - 20, radius, 23)).surface(), 1e-6, what);
                assertFalse(levels.at(shift + end - 5, 0).level(), what);
                assertFalse(levels.at(shift + radius + c[1] / 2, 0).level(), what);
                fits(levels, water, ground, shift + radius, -20, shift + end, 20, 5);
            }
        }
    }

    @Test
    void aNoisyLakeKeepsItsLevelOverItsOutlet() {
        Wet lake = circle(0, 0, 300), water = either(lake, river(0, 1100, 24));
        LakeLevels.Ground ground = (x, z) -> 100 - 12 * Math.clamp((x - 300) / 800.0, 0, 1) + noise(x, z, 3);
        LakeLevels levels = Country.of(water, ground).levels();
        double surface = only(levels, columns(lake, -300, -300, 280, 300, 11)).surface();
        assertTrue(surface >= 97 && surface <= 100, "" + surface);
        assertFalse(levels.at(1090, 0).level());
    }

    @Test
    void joinedLakesAtDifferentHeightsKeepTheirOwn() {
        // By a channel one cell wide.
        Wet big = (x, z) -> x >= 0 && x < 400 && z >= 0 && z < 400, small = (x, z) -> x >= 440 && x < 640 && z >= 0 && z < 200;
        Wet joined = (x, z) -> big.at(x, z) || small.at(x, z) || x >= 400 && x < 440 && z >= 96 && z < 104;
        LakeLevels levels = Country.of(joined, (x, z) -> x < 420 ? 100 : 70).levels();
        assertEquals(100, only(levels, columns(big, 0, 0, 400, 400, 7)).surface(), 1e-6);
        assertEquals(70, only(levels, columns(small, 440, 0, 640, 200, 7)).surface(), 1e-6);
        // A smaller lake and a pond touching a big one.
        for (int[] c : new int[][] {{150, 88}, {20, 85}, {60, 110}}) {
            Wet lake = circle(0, 0, 400), other = circle(395 + c[0], 0, c[0]);
            LakeLevels two = Country.of(either(lake, other), (x, z) -> lake.at(x, z) ? 100 : x < 395 ? 101 : c[1]).levels();
            assertEquals(100, two.at(0, 0).surface(), 1e-6);
            assertEquals(100, two.at(-300, 100).surface(), 1e-6);
            Answer own = two.at(395 + c[0], 0);
            if (own.level()) assertEquals(c[1], own.surface(), 1, "radius " + c[0]);
        }
        // Two as big as each other over a wide neck: no telling whose level the neck is.
        Wet west = circle(0, 0, 300), east = circle(500, 0, 300);
        for (double rough : new double[] {0, 3}) {
            LakeLevels.Ground ground = (x, z) -> (x < 250 ? 100 : 88) + noise(x, z, rough);
            // But for the few columns whose cell the twelve metre step itself cuts through.
            LakeLevels both = Country.of(either(west, east), ground).levels();
            fits(both, either(west, east), ground, -300, -300, 240, 300, 7);
            fits(both, either(west, east), ground, 260, -300, 800, 300, 7);
            fits(both, either(west, east), ground, 240, -300, 260, 300, 12 + 2 * rough);
        }
    }

    @Test
    void aRiverIsARiverWhereverTheGridCutsIt() {
        for (int shift = 0; shift < 128; shift += 8) {
            int s = shift;
            Wet bend = (x, z) -> x >= s && x < s + 280 && Math.abs(z - s - 50 * Math.sin((x - s) / 280.0 * 2 * Math.PI)) < 18;
            Object[][] rivers = {
                    {"240 by 40 falling 12", (Wet) (x, z) -> x >= s && x < s + 240 && z >= s && z < s + 40, 12 / 240.0},
                    {"1024 by 80 falling 9", (Wet) (x, z) -> x >= s && x < s + 1024 && z >= s && z < s + 80, 9 / 1024.0},
                    {"bend falling 15", bend, 15 / 280.0},
                    {"4 km by 200 falling 6", (Wet) (x, z) -> x >= s && x < s + 4000 && z >= s && z < s + 200, 6 / 4000.0},
                    {"stream falling 14", (Wet) (x, z) -> x >= s && x < s + 200 && z >= s && z < s + 16, 14 / 200.0}};
            for (Object[] river : rivers) {
                double fall = (double) river[2];
                LakeLevels levels = Country.of((Wet) river[1], (x, z) -> 200 - (x - s) * fall).levels();
                for (int[] at : columns((Wet) river[1], s, s - 80, s + 4000, s + 210, 13))
                    assertEquals(Why.SLOPES, levels.at(at[0], at[1]).why(), river[0] + " moved " + s);
            }
        }
    }

    @Test
    void aCutBodyIsCutTheSameForEveryAsker() throws Exception {
        Wet lake = circle(31, -17, 260), pond = circle(900, 210, 60);
        Wet water = (x, z) -> lake.at(x, z) || pond.at(x, z) || x >= 0 && x < 900 && Math.abs(z - x / 4.0) < 14;
        LakeLevels.Ground ground = (x, z) -> 100 - 20 * Math.clamp((x - 290) / 550.0, 0, 1) + noise(x, z, 2);
        List<int[]> columns = columns(water, -240, -290, 980, 290, 5);
        LakeLevels first = Country.of(water, ground).levels();
        java.util.Map<Integer, Answer> expected = new java.util.concurrent.ConcurrentHashMap<>();
        for (int k = 0; k < columns.size(); k++) expected.put(k, first.at(columns.get(k)[0], columns.get(k)[1]));
        assertTrue(new HashSet<>(expected.values()).size() > 1, "the river is told from the lake");
        Random random = new Random(400);
        for (int run = 0; run < 4; run++) {
            LakeLevels levels = Country.of(water, ground).levels();
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<?>> all = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    List<Integer> order = new ArrayList<>(expected.keySet());
                    Collections.shuffle(order, random);
                    all.add(pool.submit(() -> { for (int k : order) assertEquals(expected.get(k), levels.at(columns.get(k)[0], columns.get(k)[1])); }));
                }
                for (Future<?> one : all) one.get(50, TimeUnit.SECONDS);
            } finally { pool.shutdownNow(); }
        }
    }

    // Land between waters ------------------------------------------------------------------------

    @Test
    void aWarpedDamOnePixelWidePartsTwoLakes() {
        // The map as the world reads it: a pixel is under five blocks at 60 north, and the read point wanders by some blocks.
        for (int seed = 0; seed < 200; seed++) {
            double a = seed * 0.7, b = seed * 1.3, pixel = 4.6 + seed % 5;
            LakeLevels.WaterMap map = (x, z) -> {
                double wx = x + 3 * Math.sin(z / 13.0 + a) + 2 * Math.sin(x / 9.0 + b), wz = z + 3 * Math.sin(x / 13.0 + b);
                if (Math.abs(wx) > 200 || Math.abs(wz) > 90) return Water.NONE;
                return Math.floor((wx + 0.1 * wz) / pixel) == 0 ? Water.NONE : Water.LAKE;
            };
            LakeLevels levels = new LakeLevels(map, (x, z) -> x + 0.1 * z < 2 ? 100 : 104);
            for (int z = -60; z <= 60; z += 30) {
                assertEquals(100, levels.at(-120, z).surface(), 1e-6, "seed " + seed);
                assertEquals(104, levels.at(120, z).surface(), 1e-6, "seed " + seed);
            }
        }
    }

    @Test
    void aSteepRiverIsNoStairOfPonds() {
        // Falling so fast that no stretch of it near one height is long.
        Wet river = river(0, 600, 40);
        LakeLevels levels = Country.of(river, (x, z) -> 300 - x * 0.2).levels();
        for (int x = 4; x < 600; x += 8) assertEquals(Why.SLOPES, levels.at(x, 4).why(), "at " + x);
    }

    @Test
    void aRiverThroughAWideBendDoesNotTakeItsLevel() {
        // The bend has the shape of a small lake with a river in and out, so it may have a level: its own, not the river's.
        Wet river = either(river(0, 3000, 24), circle(1500, 0, 45));
        LakeLevels.Ground ground = (x, z) -> 300 - x * 0.0024;
        LakeLevels levels = Country.of(river, ground).levels();
        fits(levels, river, ground, 0, -50, 3000, 50, 2);
        for (int x = 4; x < 3000; x += 24) if (Math.abs(x - 1500) > 700) assertEquals(Why.SLOPES, levels.at(x, 4).why(), "at " + x);
        // A falling stretch may take the level while its ground reads within 1.5 m of it: 625 blocks here, and a few cells.
        int farthest = 0;
        for (int x = 4; x < 3000; x += 8) if (levels.at(x, 4).level()) farthest = Math.max(farthest, Math.abs(x - 1500));
        assertTrue(farthest <= 660, "the bend's level runs " + farthest + " blocks");
    }

    @Test
    void waterJoinedRoundASpitIsOneLake() {
        // A spit from the north lies between two cells' middles; the water goes round its end, in the next world a wall shuts it.
        for (boolean shut : new boolean[] {false, true}) {
            Wet lake = (x, z) -> x >= -400 && x < 8 && z >= -200 && z < 200, bay = (x, z) -> x >= 8 && x < 16 && z >= 0 && z < 8;
            Wet wet = (x, z) -> (lake.at(x, z) || bay.at(x, z)) && !(x >= 7 && x < 9 && z < (shut ? 200 : 6));
            LakeLevels levels = Country.of(wet, (x, z) -> x < 9 ? 40 : 51).levels();
            assertEquals(40, levels.at(0, 4).surface(), 1e-6);
            assertEquals(shut ? 51 : 40, levels.at(12, 4).surface(), 1e-6, "shut " + shut);
        }
    }

    @Test
    void aColumnAnswersForItselfNotForItsCell() {
        // The cell's middle is lake; a path two blocks wide crosses it, with other water on its far side.
        Wet west = (x, z) -> x >= -200 && x < 5 && Math.abs(z) < 100, east = (x, z) -> x >= 7 && x < 200 && Math.abs(z) < 100;
        LakeLevels levels = Country.of(either(west, east), (x, z) -> x < 7 ? 50 : 53).levels();
        assertEquals(50, levels.at(4, 20).surface(), 1e-6);
        assertEquals(Why.NOT_WATER, levels.at(5, 20).why(), "the path is dry");
        assertEquals(Why.NOT_WATER, levels.at(6, 20).why());
        assertEquals(53, levels.at(7, 20).surface(), 1e-6);
    }

    @Test
    void narrowWaterIsReadWhateverItsAlignment() {
        // Canals one cell wide, 64 apart and joined at one end: parts enough that the finder thins its readings.
        for (int shift = 0; shift < 32; shift += 8) {
            int s = shift;
            Wet canals = (x, z) -> x >= s && x < s + 4000 && z >= s && z < s + 4000
                    && (Math.floorMod((int) z - s, 64) < 8 || x < s + 8);
            LakeLevels levels = Country.of(canals, (x, z) -> 40).levels();
            for (int x : new int[] {3, 2000, 3990}) assertEquals(40, levels.at(s + x, s + 68).surface(), 1e-6, "moved " + s);
            // And an arm one cell wide of a lake so large that its middle is read thinly.
            LakeLevels arm = Country.of(either(circle(0, 0, 1300), (x, z) -> x >= 0 && x < 3000 && z >= s && z < s + 8), (x, z) -> 40 - Math.max(0, x - 1500) * 0.04).levels();
            for (int x : new int[] {0, 1400}) assertEquals(40, arm.at(x, s + 4).surface(), 1e-6, "arm moved " + s);
            assertEquals(Why.SLOPES, arm.at(2300, s + 4).why(), "arm moved " + s);
        }
    }

    @Test
    void everySingleCellKeepsItsOwnNumber() {
        // Alternate cells of one tile wet, none joined: 128 ponds, each on its own ground.
        LakeLevels levels = Country.of((x, z) -> x >= 0 && z >= 0 && x < 128 && z < 128 && (((int) x >> 3) + ((int) z >> 3)) % 2 == 0,
                (x, z) -> 10 + (z >> 3) * 0.16 + (x >> 3) * 0.01).levels();
        Set<Answer> seen = new HashSet<>();
        for (int j = 0; j < 16; j++) for (int i = 0; i < 16; i++) if ((i + j) % 2 == 0) seen.add(levels.at(i * 8 + 4, j * 8 + 4));
        assertEquals(128, seen.size());
    }

    @Test
    void threadsDoNotFollowTheSameLargeWaterTogether() throws Exception {
        Wet lake = (x, z) -> x >= 0 && x < 3000 && z >= 0 && z < 3000;
        LakeLevels levels = Country.of(lake, (x, z) -> 100).levels();
        onThreads(levels, columns(lake, 0, 0, 3000, 3000, 131), 8, new Random(1));
        assertEquals(1, levels.largeFollowed());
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
        assertTrue(water <= 4 * 256 + 6 * 290, "a pond reads four tiles' cells and three points along each of its own cells' joins: " + water);
        assertTrue(ground <= 600, "and only its own ground and shore: " + ground);
        assertSame(first, levels.at(-20, 30));
        assertTrue(country.waterReads.get() - water <= 5, "only the column itself and the blocks to its cell's middle");
        assertEquals(ground, country.groundReads.get());

        // A pond in every part of a wide country: far more than the caches hold.
        LakeLevels many = new LakeLevels((x, z) -> Math.floorMod(x, 128) < 40 && Math.floorMod(z, 128) < 40 ? Water.LAKE : Water.NONE, (x, z) -> 5, 64, 64);
        for (int k = 0; k < 2000; k++) assertTrue(many.at(k * 128 + 20, 20).level());
        assertTrue(many.cached() <= 2 * (64 + 64), "bounded: " + many.cached());
    }

    // Lakes told from rivers: LakeLevelsScoreTest counts how well over many maps ------------------

    @Test
    void aShortOutletThatFallsHasNoLevel() {
        Wet water = either(circle(0, 0, 200), river(190, 360, 40));
        LakeLevels.Ground ground = (x, z) -> 100 - Math.clamp((x - 200) / 160.0, 0, 1) * 16;
        LakeLevels levels = Country.of(water, ground).levels();
        assertEquals(100, levels.at(0, 0).surface(), 1e-6);
        fits(levels, water, ground, 190, -20, 360, 20, 4);
        assertFalse(levels.at(340, 0).level());
    }

    @Test
    void aRiverOfTwoArmsHasNoLevel() {
        // Both its springs lie at one height.
        Wet arms = (x, z) -> x < 0 && x > -600 && Math.abs(Math.abs(z) + x * 0.6) < 40, water = either(arms, river(-20, 500, 64));
        LakeLevels levels = Country.of(water, (x, z) -> 190 - x * 0.01).levels();
        for (int[] at : columns(water, -600, -400, 500, 400, 17)) assertFalse(levels.at(at[0], at[1]).level(), at[0] + "," + at[1]);
    }

    @Test
    void readingsThatDisagreeDoNotMoveAMeasuredSurface() {
        Wet lake = circle(0, 0, 200);
        LakeLevels.Ground ground = (x, z) -> lake.at(x, z) && Math.floorMod(x * 31 + z * 17, 100) < 31 ? 86 : 100;
        assertEquals(100, Country.of(lake, ground).levels().at(0, 0).surface(), 1e-6);
    }

    @Test
    void aGoodLakeKeepsItsLevelBesideOneWithoutAny() {
        Wet bad = circle(0, 0, 300), good = circle(560, 0, 120), water = either(either(bad, good), river(290, 450, 24));
        // Drowned under thirty metres, a mountainside, and never read.
        LakeLevels.Ground[] grounds = {(x, z) -> bad.at(x, z) ? 70 + noise(x, z, 2) : 100, (x, z) -> bad.at(x, z) ? 100 + noise(x >> 5, z >> 5, 60) : 100,
                (x, z) -> bad.at(x, z) ? Double.NaN : 100};
        for (LakeLevels.Ground ground : grounds) {
            LakeLevels levels = Country.of(water, ground).levels();
            assertFalse(levels.at(0, 0).level());
            assertEquals(100, only(levels, columns(good, 440, -120, 680, 120, 7)).surface(), 1e-6);
        }
    }

    @Test
    void anIslandOrAWideBayDoesNotPartALakeOnASlope() {
        Wet island = (x, z) -> circle(0, 0, 160).at(x, z) && !circle(60, 20, 70).at(x, z), bay = either(circle(0, 0, 160), circle(150, 40, 80));
        LakeLevels.Ground slope = (x, z) -> 20 + x * 0.045;
        for (Wet lake : List.of(island, bay)) only(Country.of(lake, slope).levels(), columns(lake, -160, -160, 240, 160, 7)).surface();
    }

    @Test
    void theCountryInsideARiversLoopIsNoIsland() {
        // Two arms round a field, from a spring to where they meet twelve metres below.
        Wet loop = (x, z) -> { double far = Math.hypot(x, z); return far > 280 && far < 320; };
        LakeLevels.Ground ground = (x, z) -> 100 - x * 0.02;
        fits(Country.of(loop, ground).levels(), loop, ground, -320, -320, 320, 320, 4.5);
    }

    @Test
    void waterAcrossAPeninsulaDoesNotAnswerForANarrowArm() {
        // An arm at the lake's own height runs back beside it behind a spit two cells wide; and one that falls away does not.
        Wet lake = (x, z) -> x >= 0 && x < 800 && z >= 0 && z < 400, arm = (x, z) -> x >= 0 && x < 832 && z >= 416 && z < 424 || x >= 792 && x < 832 && z >= 384 && z < 424;
        Wet water = either(lake, arm);
        LakeLevels.Ground ground = (x, z) -> z < 408 ? 100 : 100 - Math.max(0, 780 - x) * 0.03;
        LakeLevels levels = Country.of(water, ground).levels();
        assertEquals(100, levels.at(400, 200).surface(), 1e-6);
        for (int x = 4; x < 790; x += 8) {
            Answer own = levels.at(x, 420);
            if (own.level()) assertEquals(ground.metres(x, 420), own.surface(), 2.5, "at " + x);
        }
    }

    @Test
    void threadsThatWaitAreHandedTheAnswer() throws Exception {
        // A cache that holds next to nothing drops the answers as they are found.
        Wet lake = circle(0, 0, 700);
        Country once = Country.of(lake, (x, z) -> 100);
        once.levels().at(0, 0);
        java.util.concurrent.CountDownLatch asked = new java.util.concurrent.CountDownLatch(8);
        Country country = new Country((x, z) -> lake.at(x, z) ? Water.LAKE : Water.NONE, (x, z) -> {
            try {
                asked.await();
                if (x == 4 && z == 4) Thread.sleep(300);
            } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return 100;
        });
        LakeLevels levels = new LakeLevels(country.map, country.ground, 1024, 1);
        List<Thread> threads = new java.util.ArrayList<>();
        AtomicLong right = new AtomicLong();
        for (int t = 0; t < 8; t++) {
            int x = (t - 4) * 150;
            Thread thread = new Thread(() -> { asked.countDown(); if (levels.at(x, 0).surface() == 100) right.incrementAndGet(); });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) thread.join();
        assertEquals(8, right.get());
        assertTrue(country.groundReads.get() <= 2 * once.groundReads.get(), "read " + country.groundReads.get() + " for " + once.groundReads.get());
    }

    @Test
    void anInterruptedWaitIsNotAMissingTile() throws Exception {
        java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1), go = new java.util.concurrent.CountDownLatch(1);
        Wet lake = circle(0, 0, 60);
        LakeLevels levels = new LakeLevels((x, z) -> lake.at(x, z) ? Water.LAKE : Water.NONE, (x, z) -> {
            reading.countDown();
            try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return 100;
        });
        Thread first = new Thread(() -> levels.at(0, 0));
        first.start();
        reading.await();
        Throwable[] thrown = {null};
        Thread second = new Thread(() -> { try { levels.at(0, 0); } catch (Throwable t) { thrown[0] = t; } });
        second.start();
        second.interrupt();
        second.join();
        go.countDown();
        first.join();
        assertEquals("Interrupted", thrown[0].getClass().getSimpleName());
        assertEquals(100, levels.at(0, 0).surface(), 1e-6);
    }

    @Test
    void waterPastTheLimitIsSoonFoundOut() {
        Country country = Country.of((x, z) -> x >= 0 && x < 40000 && z >= 0 && z < 4000, (x, z) -> 5);
        assertEquals(Why.TOO_BIG, country.levels().at(20000, 2000).why());
        assertTrue(country.waterReads.get() < 1_000_000, "read " + country.waterReads.get());
        // Nothing lies between two cells of sea.
        Country sea = new Country((x, z) -> x < 300 && z < 300 ? Water.SEA : Water.LAKE, (x, z) -> 5);
        sea.levels().at(299, 303);
        assertTrue(sea.waterReads.get() < 2000, "read " + sea.waterReads.get());
    }

    @Test
    void aLakeOnClimbingGroundKeepsItsLevelWhateverJoinsIt() {
        // The lake of #329 with a stream out of its low side, however long; and over a neck beside a larger level lake.
        LakeLevels.Ground ground = (x, z) -> 23.5 + 7.5 * Math.clamp(x / 75.0, -1, 1);
        for (int stream : new int[] {0, 600, 1200, 3000}) {
            LakeLevels levels = Country.of(either(circle(0, 0, 75), river(-60 - stream, -60, 24)), ground).levels();
            for (int x = -40; x <= 60; x += 10) {
                Answer answer = levels.at(x, 0);
                assertTrue(answer.level() && answer.surface() >= 15 && answer.surface() <= 19, stream + " of stream: " + answer);
            }
        }
        LakeLevels both = Country.of(either(either(circle(0, 0, 75), river(-300, -60, 24)), circle(-420, 0, 150)), ground).levels();
        assertEquals(16, both.at(-420, 0).surface(), 1e-6);
        assertEquals(17, both.at(20, 0).surface(), 2);
    }

    @Test
    void aRiverOfTwoMouthsHasNoLevel() {
        Wet arms = (x, z) -> x > 0 && x < 600 && Math.abs(Math.abs(z) - x * 0.6) < 40, water = either(arms, river(-500, 20, 64));
        LakeLevels levels = Country.of(water, (x, z) -> 190 - x * 0.01).levels();
        for (int[] at : columns(water, -500, -400, 600, 400, 17)) assertFalse(levels.at(at[0], at[1]).level(), at[0] + "," + at[1]);
    }

    @Test
    void aGoodLakeTouchingABadOneKeepsItsLevel() {
        Wet bad = circle(0, 0, 300), good = circle(380, 0, 90), water = either(bad, good);
        LakeLevels.Ground[] grounds = {(x, z) -> good.at(x, z) || !bad.at(x, z) ? 100 : 70 + noise(x, z, 2),
                (x, z) -> good.at(x, z) || !bad.at(x, z) ? 100 : 100 + noise(x >> 5, z >> 5, 60), (x, z) -> good.at(x, z) || !bad.at(x, z) ? 100 : Double.NaN};
        for (LakeLevels.Ground ground : grounds) {
            LakeLevels levels = Country.of(water, ground).levels();
            assertFalse(levels.at(0, 0).level());
            for (int x = 330; x < 460; x += 10) assertEquals(100, levels.at(x, 0).surface(), 1e-6, "at " + x);
        }
    }

    @Test
    void aLakeNobodyMeasuredTakesNoLevelThroughAChannel() {
        // The one without readings is the smaller, then the larger.
        for (int[] radius : new int[][] {{300, 120}, {120, 300}}) for (int gap : new int[] {16, 40, 80, 200}) {
            int to = radius[0] + gap;
            Wet read = circle(0, 0, radius[0]), unread = circle(to + radius[1], 0, radius[1]), water = either(either(read, unread), river(radius[0] - 10, to + 10, 48));
            LakeLevels levels = Country.of(water, (x, z) -> unread.at(x, z) ? Double.NaN : 100).levels();
            for (int[] at : columns(read, -300, -300, radius[0] - 40, 300, 7)) assertEquals(100, levels.at(at[0], at[1]).surface(), 1e-6);
            int given = 0;
            // But for the few cells at the mouth.
            for (int[] at : columns(unread, to + 60, -300, to + 600, 300, 7)) if (levels.at(at[0], at[1]).why() != Why.UNREAD) given++;
            assertEquals(0, given, "the unread lake is " + radius[1] + " wide, " + gap + " off");
        }
    }

    @Test
    void waterAcrossAnIslandDoesNotAnswerForANarrowArm() {
        // A canal round the back of a long island one cell wide, joined to the lake at both ends, lies far lower halfway.
        Wet lake = (x, z) -> x >= 0 && x < 1600 && z >= 0 && z < 400, canal = (x, z) -> x >= 0 && x < 1600 && z >= 408 && z < 416 || (x >= 0 && x < 8 || x >= 1592 && x < 1600) && z >= 400 && z < 416;
        LakeLevels.Ground ground = (x, z) -> z < 408 ? 100 : 100 - Math.max(0, 700 - Math.abs(x - 800)) * 0.03;
        LakeLevels levels = Country.of(either(lake, canal), ground).levels();
        assertEquals(100, levels.at(800, 200).surface(), 1e-6);
        for (int x = 4; x < 1600; x += 8) {
            Answer own = levels.at(x, 412);
            if (own.level()) assertEquals(ground.metres(x, 412), own.surface(), 5.5, "at " + x);
        }
        // Nor does the canal's low shore draw a rough lake down.
        LakeLevels rough = Country.of(either(lake, canal), (x, z) -> ground.metres(x, z) + noise(x, z, 3)).levels();
        assertEquals(97, rough.at(800, 200).surface(), 2.5);
    }

    @Test
    void anotherLakeDoesNotTakeAnAnswerStillAwaited() throws Exception {
        // Three wait in turn at one lock: for the first lake, a second and the first again. The cache holds next to nothing.
        Wet west = circle(2000, 2000, 700), east = circle(6000, 2000, 700);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        Country country = new Country((x, z) -> either(west, east).at(x, z) ? Water.LAKE : Water.NONE, (x, z) -> {
            try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return 100;
        });
        LakeLevels levels = new LakeLevels(country.map, country.ground, 1024, 1);
        List<Thread> threads = new java.util.ArrayList<>();
        AtomicLong right = new AtomicLong();
        for (int x : new int[] {2000, 6000, 1500, 6300}) {
            Thread thread = new Thread(() -> { if (levels.at(x, 2000).surface() == 100) right.incrementAndGet(); });
            threads.add(thread);
            thread.start();
            // The first is in the ground, each other in the queue.
            while (threads.size() == 1 ? country.groundReads.get() == 0 : thread.getState() != Thread.State.WAITING) Thread.sleep(1);
        }
        go.countDown();
        for (Thread thread : threads) thread.join();
        assertEquals(4, right.get());
        assertEquals(2, levels.largeFollowed());
        assertTrue(levels.cached() <= 2 * 1024 + 2, "nothing is kept once nobody waits: " + levels.cached());
    }

    @Test
    void locksDoNotShareWhatTheyHandOn() throws Exception {
        // The middle lake lies across the line between two locks and is asked for from both sides at once. Then each lock
        // finds a lake of its own, and stops in the ground of another while a last thread waits for what was found.
        int[] middles = {LakeLevels.SPAN, 6000, 26000, 11000, 31000};
        Wet lakes = (x, z) -> { for (int middle : middles) if (circle(middle, 2000, 640).at(x, z)) return true; return false; };
        long[] parts = new long[3];
        for (int k = 0; k < 3; k++) {
            LakeLevels alone = Country.of(lakes, (x, z) -> 100).levels();
            alone.at(middles[k], 2000);
            parts[k] = alone.known();
        }
        CountDownLatch go = new CountDownLatch(1), stopped = new CountDownLatch(2), on = new CountDownLatch(1);
        Set<Integer> stops = Collections.synchronizedSet(new HashSet<>());
        LakeLevels levels = new LakeLevels((x, z) -> lakes.at(x, z) ? Water.LAKE : Water.NONE, (x, z) -> {
            try {
                go.await();
                int stop = Math.abs(x - 11000) < 700 ? 0 : Math.abs(x - 31000) < 700 ? 1 : -1;
                if (stop >= 0) {
                    if (stops.add(stop)) stopped.countDown();
                    on.await();
                }
            } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return 100;
        }, 1024, 1);
        List<Thread> threads = new ArrayList<>();
        AtomicLong right = new AtomicLong();
        for (int x : new int[] {LakeLevels.SPAN - 200, LakeLevels.SPAN + 200, 6000, 26000, 11000, 31000, 6300, 26300}) {
            Thread thread = new Thread(() -> { if (levels.at(x, 2000).surface() == 100) right.incrementAndGet(); });
            threads.add(thread);
            thread.start();
            // Each waits before the next one comes: for the ground, for the other's answer or for its lock.
            while (thread.getState() != Thread.State.WAITING) Thread.sleep(1);
        }
        go.countDown();
        stopped.await();
        long held = levels.held();
        on.countDown();
        for (Thread thread : threads) thread.join();
        assertEquals(8, right.get());
        assertEquals(2 * parts[0] + parts[1] + parts[2], held, "each lock holds the middle lake and its own, not the other's");
        assertEquals(0, levels.held());
    }

    @Test
    void nothingIsHeldForAWaiterWhoGaveUp() throws Exception {
        Wet lake = circle(0, 0, 640);
        for (int round = 0; round < 30; round++) {
            java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1), go = new java.util.concurrent.CountDownLatch(1);
            LakeLevels levels = new LakeLevels((x, z) -> lake.at(x, z) ? Water.LAKE : Water.NONE, (x, z) -> {
                reading.countDown();
                try { go.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                return 100;
            }, 1, 1);
            Thread first = new Thread(() -> levels.at(0, 0)), second = new Thread(() -> { try { levels.at(200, 0); } catch (LakeLevels.Interrupted gaveUp) { /* as it should */ } });
            first.start();
            reading.await();
            second.start();
            while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
            go.countDown();
            // About when the first gives its lock back, a little sooner or later each round.
            while (levels.known() == 0) Thread.onSpinWait();
            for (int k = 0; k < round * 40; k++) Thread.onSpinWait();
            second.interrupt();
            first.join();
            second.join();
            assertEquals(0, levels.held(), "round " + round);
        }
    }

    @Test
    void aFewBadReadingsInOpenWaterLeaveNoHoleOrTower() {
        Wet lake = circle(0, 0, 173);
        List<int[]> patches = new ArrayList<>(List.of(new int[] {-51, 13, 24, 18, -25}));
        Random random = new Random(432);
        while (patches.size() < 500) {
            int[] p = {random.nextInt(321) - 160, random.nextInt(321) - 160, 8 + random.nextInt(53), 8 + random.nextInt(53), (6 + random.nextInt(35)) * (random.nextBoolean() ? 1 : -1)};
            if (Math.hypot(Math.abs(p[0]) + p[2] / 2.0, Math.abs(p[1]) + p[3] / 2.0) < 173 - 12) patches.add(p);
        }
        patchesLeaveNoMark(lake, columns(lake, -172, -172, 173, 173, 8), patches);
    }

    private static void patchesLeaveNoMark(Wet lake, List<int[]> columns, List<int[]> patches) {
        for (int[] p : patches) {
            LakeLevels levels = Country.of(lake, (x, z) -> lake.at(x, z) && Math.abs(x - p[0]) * 2 < p[2] && Math.abs(z - p[1]) * 2 < p[3] ? 100 + p[4] : 100).levels();
            for (int[] at : columns) {
                Answer answer = levels.at(at[0], at[1]);
                assertTrue(answer.level() && Math.abs(answer.surface() - 100) < 0.5, Arrays.toString(p) + " at " + at[0] + "," + at[1] + ": " + answer);
            }
        }
    }

    @Test
    void badReadingsInTheSmallerHalfOfALakeLeaveNoHoleOrTower() {
        // Two round basins, and two joined by a wide band. The patches lie in the smaller basin, away from the middle of the pool.
        Wet basins = either(circle(-150, 0, 173), circle(101, 0, 112));
        patchesLeaveNoMark(basins, columns(basins, -323, -173, 213, 173, 8), List.of(new int[] {110, 0, 48, 48, 21}));
        Wet lake = either(either(circle(0, 0, 200), circle(220, 0, 135)), (x, z) -> x >= 0 && x < 220 && Math.abs(z) < 135);
        List<int[]> patches = new ArrayList<>(List.of(new int[] {280, 0, 44, 44, -25}, new int[] {280, 0, 44, 44, 25}));
        Random random = new Random(432);
        while (patches.size() < 300) {
            int[] p = {220 + random.nextInt(135), random.nextInt(261) - 130, 8 + random.nextInt(49), 8 + random.nextInt(49), (6 + random.nextInt(35)) * (random.nextBoolean() ? 1 : -1)};
            if (Math.hypot(p[0] - 220 + p[2] / 2.0, Math.abs(p[1]) + p[3] / 2.0) < 135 - 12) patches.add(p);
        }
        patchesLeaveNoMark(lake, columns(lake, -200, -200, 355, 200, 8), patches);
    }

    @Test
    void theWidestLakeLyingHighLeavesTheWaterBesideItItsOwnAnswer() {
        // An arm nearly as wide to the west and a longer, narrower one to the east, both far under the lake between them.
        Wet west = (x, z) -> Math.hypot(x - Math.clamp(x, -800, 0), z) < 80, east = (x, z) -> Math.hypot(x - Math.clamp(x, 0, 1600), z) < 62, all = either(either(west, east), circle(0, 0, 100));
        // Read in full, so it has a level.
        LakeLevels flat = Country.of(all, (x, z) -> x > -60 && x < 140 ? 130 : 100).levels();
        for (int x : new int[] {-800, -200, 700, 1500}) assertEquals(100, flat.at(x, 0).surface(), 1e-6, "at " + x);
        assertEquals(130, flat.at(40, 0).surface(), 1e-6);
        // The arms fall.
        Wet[] waters = {all, (x, z) -> all.at(x, z) && !(x >= 96 && x < 112 && Math.abs(z) >= 40 && Math.abs(z) < 48)};
        LakeLevels.Ground[] grounds = {(x, z) -> x > -60 && x < 130 ? 150 : x < 0 ? 100 + 0.02 * x : 100 - 0.011 * (x - 130),
                // And beside the lake nobody read them; what is left of the broad middle there lies in two parts.
                (x, z) -> x > -60 && (x < 84 || x < 108 && Math.abs(z) < 24) ? 150 : x > 0 && x < 190 ? Double.NaN : x < 0 ? 100 + 0.02 * x : 100 - 0.011 * (x - 84)};
        for (int k = 0; k < 2; k++) {
            LakeLevels levels = Country.of(waters[k], grounds[k]).levels(), backwards = Country.of(waters[k], grounds[k]).levels();
            assertEquals(150, levels.at(0, 0).surface(), 1e-6);
            for (int x : new int[] {-800, 700, 1500}) assertEquals(Why.SLOPES, levels.at(x, 0).why(), "at " + x);
            List<int[]> columns = columns(waters[k], -900, -104, 1700, 104, 11);
            for (int[] at : columns.reversed()) assertEquals(levels.at(at[0], at[1]), backwards.at(at[0], at[1]));
        }
    }

    @Test
    void aScrapOfWaterHasTheAnswerOfTheGreaterWaterBesideIt() {
        // 16 by 24 blocks of water, 10 off a lake, on ground 5 m higher; and the same with a river from another map there, or nothing.
        Wet lake = (x, z) -> x >= -200 && x < 0 && Math.abs(z) < 90, scrap = (x, z) -> x >= 10 && x < 26 && z >= 0 && z < 24;
        LakeLevels.Ground ground = (x, z) -> x < 3 ? 100 : 105;
        List<int[]> columns = columns(scrap, 0, -10, 40, 40, 1);
        LakeLevels both = Country.of(either(lake, scrap), ground).levels();
        assertEquals(100, only(both, columns).surface(), 1e-6, "asked before its lake");
        assertSame(both.at(-50, 0), both.at(20, 10));
        assertEquals(105, only(Country.of(scrap, ground).levels(), columns).surface(), 1e-6, "a pond alone keeps its own");
        LakeLevels.WaterMap river = new LakeLevels.WaterMap() {
            @Override public Water at(int x, int z) { return scrap.at(x, z) ? Water.LAKE : Water.NONE; }
            @Override public boolean river(int x, int z) { return x >= -6 && x < 4; }
        };
        assertEquals(Why.SCRAP, only(new LakeLevels(river, ground), columns).why());
        // Beside the sea, at its height, it is the sea's.
        LakeLevels.WaterMap coast = (x, z) -> scrap.at(x, z) ? Water.LAKE : lake.at(x, z) ? Water.SEA : Water.NONE;
        assertEquals(Why.SEA, only(new LakeLevels(coast, (x, z) -> x < 3 ? 0 : 3), columns).why());
        // A pond of more than a few cells is a lake of its own.
        Wet pond = (x, z) -> x >= 10 && x < 74 && z >= 0 && z < 64;
        assertEquals(105, Country.of(either(lake, pond), ground).levels().at(40, 30).surface(), 1e-6);
    }

    /** Level at every wet column of some water for voxels of several sizes, which must not be the lake's beside it. */
    private static void keepsOffTheLake(LakeLevels levels, List<int[]> columns, double lake, double own) {
        for (int[] at : columns) for (int size = 1; size <= 32; size *= 2) {
            Answer answer = levels.at(at[0], at[1], size);
            if (answer.level()) assertEquals(own, answer.surface(), 1.5, "size " + size + " at " + at[0] + ", " + at[1] + ", lake at " + lake);
        }
    }

    @Test
    void aStreamBelowABankKeepsOffTheLakesLevel() {
        for (int below : new int[] {6, 10, 15}) for (int bank = 12; bank <= 17; bank++) for (int wide : new int[] {4, 7, 11}) for (int bend : new int[] {0, 3}) {
            int from = bank;
            Wet lake = (x, z) -> x >= -200 && x < 0 && Math.abs(z) < 150;
            Wet stream = (x, z) -> { double edge = from + bend * (1 + Math.sin(z / 15)); return x >= edge && x < edge + wide && Math.abs(z) < 140; };
            LakeLevels levels = Country.of(either(lake, stream), (x, z) -> x < from - 6 ? 100 : 100 - below).levels();
            keepsOffTheLake(levels, columns(stream, 0, -140, 60, 140, 3), 100, 100 - below);
            assertEquals(100, levels.at(-20, 0).surface(), 1e-6);
        }
    }

    @Test
    void aTailraceUnderADamKeepsOffTheReservoirsLevel() {
        // Water let out 13 m below a dam 10 blocks wide, in a cut of its own.
        for (int wide : new int[] {8, 14, 24}) {
            Wet reservoir = (x, z) -> x >= -300 && x < 0 && Math.abs(z) < 150, race = (x, z) -> x >= 10 && x < 90 && Math.abs(z) < wide / 2;
            LakeLevels levels = Country.of(either(reservoir, race), (x, z) -> x < 5 ? 100 : 87).levels();
            keepsOffTheLake(levels, columns(race, 0, -20, 90, 20, 1), 100, 87);
            // The same with a spillway of water over the dam between them.
            Wet spill = (x, z) -> x >= 0 && x < 10 && Math.abs(z) < 2;
            keepsOffTheLake(Country.of(either(reservoir, either(race, spill)), (x, z) -> x < 5 ? 100 : 87).levels(), columns(race, 30, -20, 90, 20, 1), 100, 87);
        }
    }

    @Test
    void aScrapsNeighbourIsCountedAcrossTiles() {
        // Three cells by four of water beside a scrap, six of them on either side of a tile's border at x = 128.
        Wet pond = (x, z) -> x >= 112 && x < 144 && z >= 0 && z < 24, scrap = (x, z) -> x >= 112 && x < 128 && z >= 34 && z < 50;
        LakeLevels levels = Country.of(either(pond, scrap), (x, z) -> z < 29 ? 100 : 103).levels();
        assertEquals(100, only(levels, columns(pond, 112, 0, 144, 24, 3)).surface(), 1e-6);
        assertEquals(100, only(levels, columns(scrap, 112, 34, 128, 50, 3)).surface(), 1e-6);
    }

    @Test
    void aLakeJoinsTheSeaAsOneAndIsAskedOnce() {
        Wet lake = circle(0, 0, 300);
        AtomicLong asked = new AtomicLong();
        for (boolean joins : new boolean[] {true, false}) {
            asked.set(0);
            LakeLevels levels = new LakeLevels(new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean joinsSea(int x, int z) { asked.incrementAndGet(); return joins; }
            }, (x, z) -> 1.6);
            assertEquals(joins ? 0 : 1.6, only(levels, columns(lake, -300, -300, 300, 300, 7)).surface(), 1e-5);
            assertEquals(1, asked.get());
        }
    }

    // Strips along steep shores -----------------------------------------------------------------

    private static Wet box(double x0, double z0, double x1, double z1) { return (x, z) -> x >= x0 && x < x1 && z >= z0 && z < z1; }

    /** Every column of a lake read as deep as {@code read} on its water has its one level, 100. */
    private static void isOneLake(String what, Wet lake, LakeLevels.Ground read, double dry) {
        for (int shift : new int[] {0, 3, 60}) {
            Wet moved = (x, z) -> lake.at(x - shift, z - shift);
            LakeLevels.Ground ground = (x, z) -> moved.at(x, z) ? read.metres(x - shift, z - shift) : dry;
            LakeLevels levels = Country.of(moved, ground).levels();
            for (int[] at : columns(moved, -100, -300, 1800, 500, 5)) {
                Answer answer = levels.at(at[0], at[1]);
                assertTrue(answer.level(), what + " moved " + shift + " at " + at[0] + ", " + at[1] + " " + answer);
                assertEquals(100, answer.surface(), 0.5, what + " moved " + shift + " at " + at[0] + ", " + at[1]);
            }
        }
    }

    @Test
    void aStripReadHighAtTheFootOfAWallIsTheLakes() {
        Wet lake = box(0, 0, 1600, 160);
        isOneLake("side", lake, (x, z) -> x >= 400 && x < 1000 && z >= 112 ? 112 + noise(x, z, 4) : 100, 160);
        for (int over : new int[] {8, 12, 20, 28}) isOneLake("end, " + over + " m up", lake, (x, z) -> x >= 1528 ? 100 + over + noise(x, z, 4) : 100, 160);
    }

    @Test
    void aStripReadLowAtADamIsTheLakes() {
        for (int under : new int[] {12, 20}) isOneLake("low strip", box(0, 0, 1600, 160), (x, z) -> x >= 1528 ? 100 - under + noise(x, z, 4) : 100, 103);
    }

    @Test
    void aCoveAndANarrowGorgeAtADamAreTheLakes() {
        Wet cove = either(box(0, 0, 1600, 300), box(600, 300, 696, 348));
        isOneLake("cove", cove, (x, z) -> z >= 300 ? 114 + noise(x, z, 4) : 100, 160);
        Wet gorge = either(box(0, 0, 1600, 160), box(1600, 16, 1640, 112));
        for (int off : new int[] {-12, 12}) isOneLake("gorge", gorge, (x, z) -> x >= 1600 ? 100 + off + noise(x, z, 4) : 100, 160);
    }

    /** Both waters of a real step keep their height, but for the cells it runs through. */
    private static void keepsItsStep(String what, Wet high, Wet low, LakeLevels.Ground ground, double highest, double lowest) {
        Wet all = either(high, low);
        LakeLevels levels = Country.of(all, ground).levels();
        for (Wet one : List.of(high, low)) {
            Wet other = one == high ? low : high;
            for (int[] at : columns(one, -400, -400, 2400, 400, 5)) {
                boolean near = false;
                for (int d = -16; d <= 16 && !near; d += 4) near = other.at(at[0] + d, at[1]) || other.at(at[0], at[1] + d);
                if (near) continue;
                Answer answer = levels.at(at[0], at[1]);
                assertTrue(answer.level(), what + " at " + at[0] + ", " + at[1] + " " + answer);
                assertEquals(one == high ? highest : lowest, answer.surface(), 1.5, what + " at " + at[0] + ", " + at[1]);
            }
        }
    }

    @Test
    void waterUnderADamKeepsItsOwnLevel() {
        Wet reservoir = box(-300, -150, 0, 150);
        // As a strip along the whole dam, and noisy; only its low banks tell it from water read too low.
        keepsItsStep("tailrace", reservoir, box(0, -40, 40, 40), (x, z) -> x < 0 ? 100 : 87 + noise(x, z, 2), 100, 86.5);
        Wet spill = either(reservoir, box(0, -4, 12, 4));
        keepsItsStep("spillway", spill, box(12, -40, 76, 40), (x, z) -> x < 12 ? 100 : 87 + noise(x, z, 2), 100, 86.5);
    }

    @Test
    void pondsThatTouchKeepTheLevelsTheyWereMeasuredAt() {
        Wet pond = box(-160, -80, 0, 80);
        keepsItsStep("two ponds", pond, box(0, -48, 64, 48), (x, z) -> x < 0 ? 100 : x < 64 ? 93 : 101, 100, 93);
        keepsItsStep("over a bund", box(0, -48, 64, 48), pond, (x, z) -> x < 0 ? 100 : 107, 107, 100);
    }

    @Test
    void aBarrageAcrossAStraightLakeKeepsItsStep() {
        for (int at : new int[] {200, 400, 2200}) keepsItsStep("barrage at " + at, box(0, -160, at, 160), box(at, -160, 2400, 160), (x, z) -> (x < at ? 100 : 92) + noise(x, z, 1), 100, 91.5);
        // A pool of a river between a lake and a weir, 60 blocks wide and 300 long.
        keepsItsStep("weir pool", box(-400, -200, 0, 200), box(0, -32, 300, 32), (x, z) -> (x < 0 ? 100 : 92) + noise(x, z, 1), 100, 91.5);
    }

    @Test
    void aSlopingReachIsNoStripOfItsLake() {
        Wet lake = box(-400, -200, 0, 200), reach = box(0, -24, 600, 24);
        LakeLevels levels = Country.of(either(lake, reach), (x, z) -> x < 0 ? 100 : 100 + x * 0.04).levels();
        assertEquals(100, levels.at(-100, 0).surface(), 1e-6);
        assertFalse(levels.at(400, 0).level());
        assertFalse(levels.at(590, 0).level());
    }

    // A scrap and the water beside it -----------------------------------------------------------

    /** The lake of Alleghe about the bay under its western bank: level but for the bay, which the survey reads up to 28 m over it. */
    private static LakeLevels bay(Wet bay, LakeLevels.Ground ground) {
        Wet lake = circle(300, 0, 300);
        return Country.of((x, z) -> lake.at(x, z) || bay.at(x, z), (x, z) -> lake.at(x, z) ? 964 + noise(x, z, 0.3) : ground.metres(x, z)).levels();
    }

    @Test
    void aBayReadUpItsBankIsTheLakesWhereWaterWasSeen() {
        Wet bay = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56;
        LakeLevels levels = bay(bay, (x, z) -> 966 - 0.3 * Math.min(x, 0));
        Answer lake = levels.at(300, 0), found = levels.at(-60, 0);
        assertTrue(lake.level());
        assertFalse(found.level() && found.surface() < 965, "the finder alone cannot tell it from a slope: " + found);
        assertEquals(lake, found.inlet().lake);
        int[] asked = {0};
        assertTrue(found.inlet().bay((x, z) -> { asked[0]++; assertTrue(bay.at(x, z)); return z > -30; }));
        assertTrue(found.inlet().bay((x, z) -> { throw new AssertionError("asked twice"); }));
        assertEquals(found.inlet().columns.length, asked[0]);
        assertFalse(bay(bay, (x, z) -> 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet().bay((x, z) -> z > 30), "seldom seen wet: a slope in shadow");
        // Nothing is kept where the record cannot be read.
        LakeLevels.Inlet again = bay(bay, (x, z) -> 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet();
        assertThrows(IllegalStateException.class, () -> again.bay((x, z) -> { throw new IllegalStateException(); }));
        assertTrue(again.bay((x, z) -> true));
    }

    @Test
    void aSpeckBetweenALakeAndAStripOfItIsTheLakesAndAScrapHighOverItIsNot() {
        // At Alleghe a cell read 8 m over the lake, between it and a strip that was the lake's too.
        Wet lake = (x, z) -> x >= 0 && x < 400 && z >= -200 && z < 240, strip = (x, z) -> x >= -16 && x < 0 && z >= 0 && z < 160, speck = (x, z) -> x >= -8 && x < 0 && z >= -8 && z < 0;
        LakeLevels levels = Country.of((x, z) -> lake.at(x, z) || strip.at(x, z) || speck.at(x, z), (x, z) -> strip.at(x, z) ? 982 : speck.at(x, z) ? 972 : 964).levels();
        assertEquals(964, levels.at(-12, 80).surface(), 1e-6);
        assertEquals(964, levels.at(-4, -4).surface(), 1e-6);
        // Four cells that the cells' own lines cut off, 12 m over it.
        Wet scrap = (x, z) -> x >= -20 && x < -4 && z >= -16 && z < 16;
        LakeLevels apart = Country.of((x, z) -> lake.at(x, z) || scrap.at(x, z), (x, z) -> lake.at(x, z) ? 964 : 980).levels();
        assertEquals(980, apart.at(-12, -4).surface(), 1e-6);
        assertEquals(null, apart.at(-12, -4).inlet());
    }

    @Test
    void aRiverOrASlopeThatLeadsOnOrLowWaterIsNoBay() {
        Wet river = (x, z) -> x > -700 && x <= 30 && Math.abs(z) < 28;
        assertEquals(null, bay(river, (x, z) -> 964 - 0.05 * Math.min(x, 0)).at(-300, 0).inlet());
        Wet upper = (x, z) -> x > -400 && x < -90 && Math.abs(z) < 150, rapids = (x, z) -> x >= -90 && x <= 30 && Math.abs(z) < 56;
        assertEquals(null, bay((x, z) -> upper.at(x, z) || rapids.at(x, z), (x, z) -> x < -90 ? 991 : 964 - 0.3 * Math.min(x, 0)).at(-50, 0).inlet(), "rapids between two lakes");
        assertEquals(null, bay(rapids, (x, z) -> 960 + 0.3 * Math.min(x, 0)).at(-50, 0).inlet(), "the valley under a dam");
    }

    @Test
    void aReachOfARiverAboveALakeIsNoBay() {
        Wet reach = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56;
        LakeLevels.Ground up = (x, z) -> 966 - 0.3 * Math.min(x, 0);
        assertTrue(bay(reach, up).at(-60, 0).inlet() != null, "with nothing beyond");
        for (int gap : new int[] {8, 16, 24}) {
            Wet beyond = (x, z) -> x <= -96 - gap && x > -700 && Math.abs(z) < 28;
            assertEquals(null, bay((x, z) -> reach.at(x, z) || beyond.at(x, z), up).at(-60, 0).inlet(), "cut by a bridge of " + gap);
            Wet lake = circle(300, 0, 300);
            LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) || reach.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean river(int x, int z) { return beyond.at(x, z); }
            };
            assertEquals(null, new LakeLevels(map, (x, z) -> lake.at(x, z) ? 964 : up.metres(x, z)).at(-60, 0).inlet(), "on the other map from " + gap + " on");
        }
        Wet narrow = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 28;
        assertEquals(null, bay(narrow, up).at(-60, 0).inlet(), "it goes back farther than its mouth is wide");
        Wet broad = (x, z) -> x > -300 && x <= 60 && Math.abs(z) < 170;
        assertTrue(bay(broad, (x, z) -> 965 - 0.12 * Math.min(x, 0)).at(-250, 0).inlet() != null, "too steep for a river so broad");
        Answer gentle = bay(broad, (x, z) -> 965 - 0.08 * Math.min(x, 0)).at(-250, 0);
        assertFalse(gentle.level());
        assertEquals(null, gentle.inlet(), "a broad river may climb no more than this");
        // As at Alleghe: along the back of the bay to the lake, where another river begins.
        Wet rim = (x, z) -> x <= -96 && x > -140 && z > -56 && z < 88 || x > -140 && x < 90 && z > 64 && z < 88 || x > 0 && x < 24 && z > 64 && z < 700;
        LakeLevels.WaterMap edged = new LakeLevels.WaterMap() {
            @Override public Water at(int x, int z) { return circle(300, 0, 300).at(x, z) || reach.at(x, z) ? Water.LAKE : Water.NONE; }
            @Override public boolean river(int x, int z) { return rim.at(x, z); }
        };
        assertTrue(new LakeLevels(edged, (x, z) -> circle(300, 0, 300).at(x, z) ? 964 : up.metres(x, z)).at(-60, 0).inlet() != null, "a rim of the other map leads nowhere");
    }

    @Test
    void aRiverOfTheOtherMapThatJoinsMoreWaterToAReachLeadsOn() {
        Wet reach = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56, lake = circle(300, 0, 300);
        for (int gap : new int[] {24, 40, 56, 80, 96, 160}) for (boolean joined : new boolean[] {true, false}) {
            Wet beyond = (x, z) -> x <= -96 - gap && x > -700 && Math.abs(z) < 28;
            LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) || reach.at(x, z) || beyond.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean river(int x, int z) { return joined && x <= -90 && x > -110 - gap && Math.abs(z) < 28; }
            };
            LakeLevels.Inlet inlet = new LakeLevels(map, (x, z) -> lake.at(x, z) ? 964 : 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet();
            assertEquals(!joined && gap > 24, inlet != null, "a gap of " + gap + ", joined " + joined);
        }
    }

    @Test
    void aScrapOfTheLakesMapOnARiverIsNoDeadEnd() {
        Wet reach = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56, lake = circle(300, 0, 300);
        for (int kind = 0; kind < 2; kind++) for (int length = 40; length <= 64; length += 8) for (int start : new int[] {-104, -128, -168}) {
            // Beside a river 3 blocks wide, in the same cells; or in one 8 wide, whose cells' middles it fills.
            int from = start - length, beside = kind == 0 ? 3 : 0;
            Wet scrap = (x, z) -> x >= from && x < start && z >= beside && z < 8, stream = kind == 0 ? (x, z) -> x < -90 && x > -700 && z >= 0 && z < 3 : (x, z) -> x < -90 && x > -700 && z >= 0 && z < 8;
            for (boolean river : new boolean[] {true, false}) {
                LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
                    @Override public Water at(int x, int z) { return lake.at(x, z) || reach.at(x, z) || scrap.at(x, z) ? Water.LAKE : Water.NONE; }
                    @Override public boolean river(int x, int z) { return river && stream.at(x, z) && !scrap.at(x, z); }
                };
                LakeLevels.Inlet inlet = new LakeLevels(map, (x, z) -> lake.at(x, z) ? 964 : 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet();
                assertEquals(!river, inlet != null, "kind " + kind + ", " + length + " long from " + start + ", river " + river);
            }
        }
    }

    @Test
    void aRiverThatComesInBesideTheLakesCornerLeadsOn() {
        // All of it that lies by the bay lies as near the lake, and from there it goes away from both.
        Wet reach = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56, lake = circle(300, 0, 300);
        for (int far : new int[] {110, 700}) {
            LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) || reach.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean river(int x, int z) { return x > -32 && x < -8 && z > 56 && z < far; }
            };
            LakeLevels.Inlet inlet = new LakeLevels(map, (x, z) -> lake.at(x, z) ? 964 : 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet();
            assertEquals(far == 110, inlet != null, "as far as " + far);
        }
    }

    @Test
    void aRiverAlongALakesShoreIsFollowedOnlySoFar() {
        // It never gets 100 m off the lake, nor to it. In doubt the water by the shore is no bay.
        Wet reach = (x, z) -> x > -90 && x <= 30 && Math.abs(z) < 56, lake = (x, z) -> x > 0 && x < 800 && Math.abs(z) < 3000;
        for (int along : new int[] {400, 2900}) {
            int[] asked = {0};
            LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) || reach.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean river(int x, int z) {
                    asked[0]++;
                    return x > -88 && x < -48 && Math.abs(z) < along;
                }
            };
            assertEquals(along == 400, new LakeLevels(map, (x, z) -> lake.at(x, z) ? 964 : 966 - 0.3 * Math.min(x, 0)).at(-60, 0).inlet() != null, "for " + along);
            assertTrue(asked[0] < 16_000, "asked " + asked[0]);
        }
    }

    @Test
    void aBaysAnswerIsSharedAndAsksFewColumns() {
        Wet bay = (x, z) -> x > -90 && x <= 40 && Math.abs(z) < 130;
        LakeLevels levels = bay(bay, (x, z) -> 966 - 0.3 * Math.min(x, 0));
        Set<Answer> kinds = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (int[] at : columns(bay, -88, -126, 0, 126, 8)) if (levels.at(at[0], at[1]).inlet() != null) kinds.add(levels.at(at[0], at[1]));
        assertTrue(kinds.size() == 1 || kinds.size() == 2, "answers: " + kinds.size());
        assertTrue(kinds.iterator().next().inlet().columns.length <= 200);
    }

    @Test
    void stripsAreGivenBackUntilNoneIsLeft() {
        String[] rows = "335 343 131 4.45 54 543 044 135 0.3 212 21 40 .25 21 0532 .2.143 30 24 14".split(" ");
        LakeLevels levels = Country.of((x, z) -> {
            if (x >= 0) return x < 160 && z >= 0 && z < 160;
            int row = Math.floorDiv((int) Math.floor(z), 8), at = -1 - Math.floorDiv((int) Math.floor(x), 8);
            return row >= 0 && row < rows.length && at < rows[row].length() && rows[row].charAt(at) != '.';
        }, (x, z) -> {
            int row = Math.floorDiv(z, 8), at = -1 - Math.floorDiv(x, 8);
            return x >= 0 || row < 0 || row >= rows.length || at >= rows[row].length() || rows[row].charAt(at) == '.' ? 100 : 100 + 5 * (rows[row].charAt(at) - '0');
        }).levels();
        assertEquals(100, levels.at(-4, 60).surface(), 1e-6);
    }

    @Test
    void aScrapTakesNothingAcrossDryGroundFromWaterItDoesNotTouch() {
        // Water 2.5 or 3 m under a lake it lies 6 or 8 dry blocks from. A thread of water leads it to a pond as low, no nearer.
        for (int dam : new int[] {6, 8}) for (double under : new double[] {2.5, 3}) {
            Wet lake = box(-300, -100, 0, 100), scrap = box(dam, 0, 24, 24), pond = either(box(24, 9, 32, 12), box(32, -40, 140, 60));
            LakeLevels levels = Country.of(either(lake, either(scrap, pond)), (x, z) -> x < dam / 2 ? 100 : 100 - under).levels();
            for (int[] at : columns(scrap, 0, 0, 24, 24, 1)) assertEquals(100 - under, levels.at(at[0], at[1]).surface(), 1e-6, "dam of " + dam);
            assertEquals(100, levels.at(-20, 0).surface(), 1e-6);
        }
    }

    @Test
    void aStreamAboveALakeKeepsOffItsLevelAtEverySize() {
        // 3 blocks wide on ground at 130 m, 6 dry blocks from a lake at 100 m.
        Wet lake = box(-300, -200, 0, 200), stream = box(6, -150, 9, 150);
        LakeLevels levels = Country.of(either(lake, stream), (x, z) -> x < 3 ? 100 : 130).levels();
        keepsOffTheLake(levels, columns(stream, 0, -150, 20, 150, 1), 100, 130);
    }

    @Test
    void aSteepStreamThatTouchesALakeLeavesItsLevelBehind() {
        // It runs down to the lake 3 blocks wide, a metre in every block.
        Wet lake = box(-300, -200, 0, 200), stream = box(0, 0, 60, 3);
        LakeLevels.Ground ground = (x, z) -> 100 + Math.max(0, x);
        LakeLevels levels = Country.of(either(lake, stream), ground).levels();
        for (int[] at : columns(stream, 0, 0, 60, 3, 1)) for (int size = 1; size <= 32; size *= 2) {
            Answer answer = levels.at(at[0], at[1], size);
            if (answer.level()) assertTrue(ground.metres(at[0], at[1]) <= answer.surface() + 8 + 1e-6, "size " + size + " at " + at[0] + " " + answer);
        }
    }

    @Test
    void aPondAcrossDryGroundKeepsItsLevelBesideWaterWithoutOne() {
        Wet scrap = box(10, 0, 26, 24), beside = box(-300, -90, 0, 90);
        LakeLevels.WaterMap coast = (x, z) -> scrap.at(x, z) ? Water.LAKE : beside.at(x, z) ? Water.SEA : Water.NONE;
        assertEquals(25, only(new LakeLevels(coast, (x, z) -> x < 3 ? 0 : 25), columns(scrap, 0, 0, 40, 40, 1)).surface(), 1e-6, "on a cliff over the sea");
        assertEquals(Why.SEA, only(new LakeLevels(coast, (x, z) -> x < 3 ? 0 : 3), columns(scrap, 0, 0, 40, 40, 1)).why(), "at its height");
        // Under a reservoir too large to follow.
        Wet huge = (x, z) -> x < 0;
        LakeLevels levels = Country.of(either(huge, scrap), (x, z) -> x < 3 ? 100 : 80).levels();
        assertEquals(Why.TOO_BIG, levels.at(-50, 0).why());
        assertEquals(80, only(levels, columns(scrap, 0, 0, 40, 40, 1)).surface(), 1e-6);
    }

    @Test
    void aLakeUnderTheSeaBehindADikeStaysThereWhereverTheGridLies() {
        // A dike 20 blocks wide is less than the 64 between the samples in which water is followed to the sea.
        for (int shift = 0; shift < 64; shift += 4) {
            int west = shift;
            Wet lake = box(west, 0, west + 300, 200);
            LakeLevels levels = new LakeLevels(new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) ? Water.LAKE : x < west - 20 ? Water.SEA : Water.NONE; }
                @Override public boolean joinsSea(int x, int z) { return true; }
            }, (x, z) -> x < west - 20 ? 0 : x < west ? 3 : -4);
            assertEquals(-4, only(levels, columns(lake, 0, 0, 400, 200, 7)).surface(), 1e-6, "moved " + shift);
        }
    }

    // Sea and ice, specks, chains, harbours -----------------------------------------------------

    /** A finder's answers at some places asked in one order, each as the world sees it: its surface, or none. */
    private static double[] surfaces(LakeLevels levels, List<int[]> places, List<Integer> order) {
        double[] found = new double[places.size()];
        for (int k : order) {
            Answer answer = levels.at(places.get(k)[0], places.get(k)[1], places.get(k)[2]);
            found[k] = answer.level() ? answer.surface() : Double.NaN;
        }
        return found;
    }

    private static void sameInAnyOrder(String what, LakeLevels.WaterMap map, LakeLevels.Ground ground, List<int[]> places) {
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < places.size(); k++) order.add(k);
        double[] first = surfaces(new LakeLevels(map, ground), places, order);
        for (int turn = 0; turn < 6; turn++) {
            Collections.shuffle(order, new Random(turn));
            // Each of the first few places once in front.
            if (turn < places.size()) Collections.swap(order, 0, order.indexOf(turn));
            double[] again = surfaces(new LakeLevels(map, ground), places, order);
            for (int k = 0; k < first.length; k++) assertEquals(first[k], again[k], 0, what + " turn " + turn + " at " + Arrays.toString(places.get(k)));
        }
    }

    @Test
    void aFjordBetweenSeaAndIceTellsAPondTheSameFromBothEnds() {
        for (double height : new double[] {0, 2, 10, 30}) for (int z0 : new int[] {40, 33}) {
            LakeLevels.WaterMap map = (x, z) -> z >= 0 && z < 32 ? x < -64 ? Water.SEA : x >= 192 ? Water.GLACIER : Water.LAKE : x >= 48 && x < 64 && z >= z0 && z < z0 + 16 ? Water.LAKE : Water.NONE;
            sameInAnyOrder("ground " + height, map, (x, z) -> height, List.of(new int[] {52, 44, 1}, new int[] {164, 12, 1}, new int[] {-40, 12, 1}, new int[] {60, 36, 16}, new int[] {52, 44, 32}));
        }
    }

    @Test
    void drawnMapsWithSeaAndIceHaveOneAnswerInAnyOrder() {
        int seas = 0, ices = 0, levels = 0;
        for (int map = 0; map < 60; map++) {
            Random r = new Random(448_000 + map);
            // Waters over each other, some ending in the sea or in ice, and ponds of a few cells between them.
            List<Wet> lakes = new ArrayList<>(), sea = new ArrayList<>(), ice = new ArrayList<>();
            for (int k = 0; k < 24; k++) {
                double x = r.nextInt(600), z = r.nextInt(600), wide = k < 6 ? 60 + r.nextInt(300) : 8 + r.nextInt(16), high = k < 6 ? 16 + r.nextInt(50) : 8 + r.nextInt(16);
                lakes.add(box(x, z, x + wide, z + high));
                // The first is a fjord from the sea to ice, the next two have one of them.
                if (k < 2) sea.add(box(x - 60, z, x, z + high));
                if (k == 0 || k == 2) ice.add(box(x + wide, z, x + wide + 60, z + high));
            }
            LakeLevels.WaterMap water = (x, z) -> sea.stream().anyMatch(w -> w.at(x, z)) ? Water.SEA : ice.stream().anyMatch(w -> w.at(x, z)) ? Water.GLACIER : lakes.stream().anyMatch(w -> w.at(x, z)) ? Water.LAKE : Water.NONE;
            double slope = r.nextInt(3) * 0.03;
            LakeLevels.Ground ground = (x, z) -> 6 + slope * x + noise(x >> 5, z >> 5, 5);
            List<int[]> places = new ArrayList<>();
            for (int z = 4; z < 700; z += 12) for (int x = -60; x < 1020; x += 12) if (water.at(x, z) != Water.NONE) places.add(new int[] {x, z, 1 << r.nextInt(6)});
            sameInAnyOrder("map " + map, water, ground, places);
            LakeLevels one = new LakeLevels(water, ground);
            for (int[] at : places) {
                Why why = one.at(at[0], at[1]).why();
                if (why == Why.SEA) seas++; else if (why == Why.GLACIER) ices++; else if (why == Why.LEVEL) levels++;
            }
        }
        assertTrue(seas > 1000 && ices > 1000 && levels > 1000, seas + " " + ices + " " + levels);
    }

    @Test
    void specksReadLowAtADamsEdgeAreTheLakesAndATailraceIsNot() {
        Wet lake = box(0, 0, 320, 160);
        // One to four cells at the dam read 12 m low, and so does its crest; past it the valley falls away.
        for (Wet speck : List.of(box(320, 40, 328, 48), box(320, 40, 328, 56), box(320, 40, 328, 72), box(320, 40, 336, 56))) {
            LakeLevels levels = Country.of(either(lake, speck), (x, z) -> x < 320 ? 100 : speck.at(x, z) || x < 344 ? 88 : 60).levels();
            for (int[] at : columns(speck, 320, 0, 336, 160, 3)) assertEquals(100, levels.at(at[0], at[1]).surface(), 1e-6);
        }
        // A scrap the cells cut off that a thread of water joins to the lake.
        Wet scrap = either(box(328, 40, 344, 56), box(320, 41, 328, 44));
        LakeLevels cut = Country.of(either(lake, scrap), (x, z) -> x < 320 ? 100 : x < 352 ? 88 : 60).levels();
        assertEquals(100, cut.at(332, 44).surface(), 1e-6);
        // Water let out under a dam, 16 blocks across, with low banks in the bottom of its valley.
        for (Wet race : List.of(box(320, 40, 336, 56), either(box(328, 40, 344, 56), box(320, 41, 328, 44)))) {
            LakeLevels levels = Country.of(either(lake, race), (x, z) -> x < 320 ? 1214 : 1202).levels();
            assertEquals(1202, levels.at(332, 44).surface(), 1e-6);
            assertEquals(1214, levels.at(100, 80).surface(), 1e-6);
        }
    }

    @Test
    void aPieceIsJudgedAgainstTheLevelItEndsUpWith() {
        // Two strips one behind the other off a lake at 100 m, and a pool behind them. Its banks at 87 m reach up to the
        // strips, whose ground is at 92 and 80, but not to the lake they are given to.
        Wet lake = box(0, 0, 552, 176), first = box(552, 0, 616, 160), second = box(616, 48, 624, 160), pool = box(624, 72, 656, 120), all = either(either(lake, first), either(second, pool));
        LakeLevels levels = Country.of(all, (x, z) -> (x < 552 ? 100 : x < 616 ? all.at(x, z) ? 92 : 101 : 80) + (all.at(x, z) ? x < 552 ? 0 : noise(x, z, 4) : x < 552 ? 7 : x < 616 ? 0 : 7)).levels();
        assertEquals(100, levels.at(276, 88).surface(), 1e-6);
        assertEquals(100, levels.at(584, 80).surface(), 1e-6);
        assertEquals(80, levels.at(640, 96).surface(), 4);
    }

    @Test
    void anIslandsShoreIsABankToo() {
        // A cove read 14 m low, with a low island and a low far side: more low banks than high ones, but not without the island.
        Wet island = box(656, 64, 688, 96), cove = (x, z) -> x >= 640 && x < 696 && z >= 48 && z < 112 && !island.at(x, z), lake = box(0, 0, 640, 160);
        LakeLevels levels = Country.of(either(lake, cove), (x, z) -> x < 640 ? 100 : cove.at(x, z) ? 86 + noise(x, z, 3) : island.at(x, z) || x >= 696 ? 86 : 104).levels();
        assertEquals(100, levels.at(300, 80).surface(), 1e-6);
        assertEquals(86, levels.at(692, 60).surface(), 3);
    }

    @Test
    void aVoxelWithADryMiddleTouchesNothing() {
        // Seven metres over the lake and six dry blocks from it; the voxel holds water of both, and its middle none.
        Wet lake = box(-200, -100, 5, 100), pond = box(11, -100, 200, 100);
        LakeLevels levels = Country.of(either(lake, pond), (x, z) -> x < 5 ? 100 : 107).levels();
        for (int size : new int[] {16, 32}) {
            Answer answer = levels.at(8, 8, size);
            assertFalse(answer.level() && answer.surface() < 106, "size " + size + " " + answer);
        }
    }

    @Test
    void aPondBehindAThinDryCliffKeepsItsLevelBesideWaterWithoutOne() {
        for (int cliff = 1; cliff <= 4; cliff++) {
            Wet scrap = box(cliff + 4, 0, cliff + 20, 24), sea = box(-300, -90, 4, 90), huge = (x, z) -> x < 4;
            LakeLevels.WaterMap coast = (x, z) -> scrap.at(x, z) ? Water.LAKE : sea.at(x, z) ? Water.SEA : Water.NONE;
            assertEquals(25, new LakeLevels(coast, (x, z) -> x < 4 ? 0 : 25).at(16, 12).surface(), 1e-6, "sea, " + cliff);
            assertEquals(Why.SEA, new LakeLevels(coast, (x, z) -> x < 4 ? 0 : 3).at(16, 12).why(), "sea at its height, " + cliff);
            assertEquals(80, Country.of(either(huge, scrap), (x, z) -> x < 4 ? 100 : 80).levels().at(16, 12).surface(), 1e-6, "too big, " + cliff);
        }
    }

    @Test
    void aHarbourWithALowQuayStillJoinsTheSea() {
        // A fifth of its quays read 3 to 4 m under the sea, the rest over it. Behind a dike all of them do.
        for (boolean polder : new boolean[] {false, true}) {
            Wet basin = box(0, 0, 300, 200);
            LakeLevels levels = new LakeLevels(new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return basin.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean joinsSea(int x, int z) { return true; }
            }, (x, z) -> basin.at(x, z) ? -5 + noise(x, z, 2) : polder || z >= 200 && x > 100 ? -4 : 2);
            double level = only(levels, columns(basin, 0, 0, 300, 200, 7)).surface();
            if (polder) assertTrue(level < -3, "" + level); else assertEquals(0, level, 1e-6);
        }
    }

    @Test
    void aBedNobodyReadIsNoLimit() {
        // The lake's cells a narrow stream touches round a bend have no height; the lake has a level all the same.
        Wet lake = box(-300, -200, 0, 200), stream = either(box(0, 29, 16, 32), box(13, 32, 16, 42));
        LakeLevels levels = Country.of(either(lake, stream), (x, z) -> x >= -16 && x < 0 && z >= 0 && z < 64 ? Double.NaN : x < 0 ? 100 : 106).levels();
        assertEquals(100, levels.at(14, 38, 1).surface(), 1e-6);
    }

    @Test
    void aQuayBetweenTwoBasinsIsAShoreOfBoth() {
        // Two docks 80 by 320 with 8 blocks of quay between them, open to each other at their north end. The quay and the
        // land round that end lie over the sea, the rest of the shore under it.
        for (int shift : new int[] {0, 8, 64, 100}) for (int mirror : new int[] {1, -1}) for (double[] beds : new double[][] {{-5, -8}, {-8, -5}}) {
            Wet west = box(0, 0, 80, 320), east = box(88, 0, 168, 320), joined = either(west, either(east, box(80, 0, 88, 8)));
            LakeLevels levels = harbour((x, z) -> joined.at(mirror * (x - shift), z), (x, z) -> {
                double u = mirror * (x - shift);
                return joined.at(u, z) ? u < 84 ? beds[0] : beds[1] : u >= 80 && u < 88 || z < 64 ? 2 : -4;
            });
            for (int u : new int[] {40, 128}) assertEquals(0, levels.at(shift + mirror * u, 200).surface(), 1e-6, "moved " + shift + ", mirrored " + mirror + ", at " + u);
        }
    }

    @Test
    void twoBasinsJoinTheSeaWhereverTheGridLies() {
        // Beds at -6 and -1, most of the shore at -4, and at +2 a quay one cell wide between them and the land round their north end.
        for (int shift : new int[] {0, 8, 64, 72}) for (boolean mirror : new boolean[] {false, true}) {
            Wet basins = either(either(box(0, 0, 64, 64), box(72, 0, 136, 64)), box(64, 0, 72, 8));
            LakeLevels levels = harbour((x, z) -> basins.at(mirror ? shift - 1 - x : x - shift, z), (x, z) -> {
                int u = mirror ? shift - 1 - x : x - shift;
                return basins.at(u, z) ? u < 68 ? -6 : -1 : u >= 64 && u < 72 || z < 21 ? 2 : -4;
            });
            for (int u : new int[] {32, 104}) assertEquals(0, levels.at(mirror ? shift - 1 - u : shift + u, 32).surface(), 1e-6, "moved " + shift + ", mirrored " + mirror + ", at " + u);
        }
    }

    @Test
    void aScrapLargerThanASpeckStaysLowThoughTheLandFallsOn() {
        // Joined to the lake by a thread of water, 12 m under it, on land that falls away: four cells are its blurred edge, six are not.
        Wet lake = box(0, 0, 320, 160), thread = box(320, 41, 328, 44);
        for (int wide : new int[] {16, 24}) {
            Wet scrap = either(box(328, 40, 328 + wide, 56), thread);
            LakeLevels levels = Country.of(either(lake, scrap), (x, z) -> x < 320 ? 100 : x < 336 + wide && z >= 32 && z < 64 ? 88 : 60).levels();
            assertEquals(wide == 16 ? 100 : 88, levels.at(332, 44).surface(), 1e-6, "wide " + wide);
        }
    }

    private static LakeLevels harbour(Wet water, LakeLevels.Ground ground) {
        return new LakeLevels(new LakeLevels.WaterMap() {
            @Override public Water at(int x, int z) { return water.at(x, z) ? Water.LAKE : Water.NONE; }
            @Override public boolean joinsSea(int x, int z) { return true; }
        }, ground);
    }

    // Lagoons beside the sea -------------------------------------------------------------------

    /** Ground the survey tells nothing of: patches of 64 blocks up to 30 m either way about a height. */
    private static double blurred(int x, int z, double about) { return about + noise(x >> 6, z >> 6, 30); }

    private static LakeLevels beside(boolean sea, Wet water, LakeLevels.Ground ground) {
        return new LakeLevels(new LakeLevels.WaterMap() {
            @Override public Water at(int x, int z) { return water.at(x, z) ? Water.LAKE : Water.NONE; }
            @Override public boolean nearSea(int x, int z) { return sea; }
        }, ground);
    }

    @Test
    void aLagoonWhoseGroundTellsNothingHasTheSeasLevel() {
        // Rodrigo de Freitas in Rio, 700 m from the ocean: half of its ground reads under 3 m, between -32 and 85.
        Wet lagoon = circle(0, 0, 700);
        LakeLevels.Ground ground = (x, z) -> lagoon.at(x, z) ? blurred(x, z, 2) : 6;
        Answer whole = only(beside(true, lagoon, ground), columns(lagoon, -700, -700, 700, 700, 9));
        assertTrue(whole.unmeasured(), whole.toString());
        assertEquals(0, whole.surface());
        assertEquals(-4, whole.bed(-25, 4), "no reading is a bed");
        // Rio's reads rougher than that in places and smoother in others: this is as smooth as water with a level may be, but about no level.
        LakeLevels.Ground smoother = (x, z) -> lagoon.at(x, z) ? noise(x >> 6, z >> 6, 19) : 6;
        assertTrue(only(beside(true, lagoon, smoother), columns(lagoon, -700, -700, 700, 700, 9)).unmeasured());
        LakeLevels inland = beside(false, lagoon, ground);
        for (int[] at : columns(lagoon, -700, -700, 700, 700, 90)) assertFalse(inland.at(at[0], at[1]).unmeasured(), "far from the sea");
    }

    @Test
    void groundOverTheSeaOrAPoldersShoreIsNoLagoon() {
        Wet water = circle(0, 0, 700);
        List<int[]> columns = columns(water, -700, -700, 700, 700, 90);
        LakeLevels.Ground slope = (x, z) -> 2 + (x + 700) * 0.1, high = (x, z) -> water.at(x, z) ? blurred(x, z, 25) : 30, low = (x, z) -> water.at(x, z) ? blurred(x, z, 0) : -4,
                // The foot of a mountain in shadow: most of it low, but all of it over the sea. And a bay with its middle well up a mountain.
                foot = (x, z) -> !water.at(x, z) ? 10 : noise(x >> 6, z >> 6, 1) < 0.2 ? 5 + noise(x >> 3, z >> 3, 4) : 50, up = (x, z) -> !water.at(x, z) ? 10 : noise(x >> 6, z >> 6, 1) < -0.35 ? -3 : 30 + noise(x >> 6, z >> 6, 30);
        for (LakeLevels.Ground ground : List.of(slope, high, low, foot, up)) {
            LakeLevels levels = beside(true, water, ground);
            for (int[] at : columns) assertFalse(levels.at(at[0], at[1]).unmeasured(), "at " + at[0] + ", " + at[1]);
        }
    }

    @Test
    void aLagoonsCoveIsItsOwnWhateverItReadsAndARiverIsNot() {
        Wet round = circle(0, 0, 700), cove = box(600, -250, 1000, 250), river = box(-2200, -20, -600, 20);
        Wet all = (x, z) -> round.at(x, z) || cove.at(x, z) || river.at(x, z);
        LakeLevels.Ground ground = (x, z) -> x < -690 ? 3 + (-690 - x) * 0.02 : x > 720 ? 45 : all.at(x, z) ? blurred(x, z, 2) : 6;
        LakeLevels levels = beside(true, all, ground);
        for (int[] at : columns(cove, 600, -250, 1000, 250, 7)) assertTrue(levels.at(at[0], at[1]).unmeasured(), "cove at " + at[0] + ", " + at[1] + " " + levels.at(at[0], at[1]));
        for (int[] at : columns(river, -2200, -20, -1000, 20, 7)) assertFalse(levels.at(at[0], at[1]).unmeasured(), "river at " + at[0] + ", " + at[1]);
        List<int[]> places = new ArrayList<>();
        for (int[] at : columns(all, -2200, -700, 1000, 700, 61)) places.add(new int[] {at[0], at[1], 1});
        LakeLevels.WaterMap map = new LakeLevels.WaterMap() {
            @Override public Water at(int x, int z) { return all.at(x, z) ? Water.LAKE : Water.NONE; }
            @Override public boolean nearSea(int x, int z) { return x > 500; }
        };
        assertTrue(new LakeLevels(map, ground).at(-600, 0).unmeasured(), "the sea near one side of it is near enough");
        sameInAnyOrder("lagoon", map, ground, places);
    }

    @Test
    void waterReadUnderTheSeaBesideItHasTheSeasLevelUnlessItsShoreLiesLowToo() {
        // Lagoa da Conceicao, Florianopolis: read at -1.5 m all over, behind a mile of dunes.
        Wet lagoon = circle(0, 0, 400);
        record Case(boolean sea, double shore, double level) {}
        for (Case of : List.of(new Case(true, 2, 0), new Case(true, -1, -1.5), new Case(false, 2, -1.5))) {
            LakeLevels.Ground ground = (x, z) -> lagoon.at(x, z) ? -1.5 : of.shore;
            assertEquals(of.level, only(beside(of.sea, lagoon, ground), columns(lagoon, -400, -400, 400, 400, 9)).surface(), 1e-6, of.toString());
        }
        // A basin that opens on it, read two metres over the sea, is one with it. One behind a strip of land, or well over the sea, is a lake of its own.
        for (double[] of : new double[][] {{0, 2, 0}, {24, 2, 2}, {0, 9, 9}}) {
            Wet basin = circle(700 + (int) of[0], 0, 390), whole = (x, z) -> lagoon.at(x, z) && x < 390 || basin.at(x, z) && x >= 390 + of[0];
            LakeLevels levels = beside(true, whole, (x, z) -> !whole.at(x, z) ? 10 : x >= 390 ? of[1] : -1.5);
            for (int[] at : columns(basin, 600, -300, 1000, 300, 19)) assertEquals(of[2], levels.at(at[0], at[1]).surface(), 1e-6, Arrays.toString(of));
        }
        // Over the sea it was measured there, and stays: Slapton Ley stands 3 m over the beach before it.
        assertEquals(1.5, only(beside(true, lagoon, (x, z) -> lagoon.at(x, z) ? 1.5 : 3), columns(lagoon, -400, -400, 400, 400, 9)).surface(), 1e-6);
    }

    @Test
    void allThatTouchesALagoonIsItsOwnThoughItsGroundReadsFarUnderIt() {
        Wet round = circle(0, 0, 700), thread = box(690, 1, 704, 4), scrap = box(704, 0, 720, 16);
        Wet all = (x, z) -> round.at(x, z) || thread.at(x, z) || scrap.at(x, z);
        LakeLevels levels = beside(true, all, (x, z) -> scrap.at(x, z) || thread.at(x, z) || z < -690 ? -25 : round.at(x, z) ? blurred(x, z, 2) : 6);
        for (Wet part : List.of(thread, scrap)) for (int[] at : columns(part, 690, 0, 720, 16, 1))
            assertTrue(levels.at(at[0], at[1], 1).unmeasured(), at[0] + ", " + at[1] + " " + levels.at(at[0], at[1], 1));
        assertTrue(levels.at(0, -702, 32).unmeasured(), "a wide voxel of its shore");
        assertFalse(levels.at(0, -702, 1).level(), "a dry column of it");
    }

    @Test
    void aReservoirByTheCoastIsNoLagoonForItsShoreStandsHigh() {
        // A valley flooded after its survey, its floor about the sea's level, behind a dam 80 blocks wide.
        Wet water = circle(0, 0, 700);
        for (double shore : new double[] {15, 25, 45}) {
            LakeLevels levels = beside(true, water, (x, z) -> water.at(x, z) ? blurred(x, z, 2) : x > 600 && Math.abs(z) < 40 ? 3 : shore);
            for (int[] at : columns(water, -700, -700, 700, 700, 90)) assertFalse(levels.at(at[0], at[1]).unmeasured(), "shore at " + shore);
        }
        // Hills on three sides of it are no dam: a third of Rio's shore is a mountain's foot.
        assertTrue(only(beside(true, water, (x, z) -> water.at(x, z) ? blurred(x, z, 2) : x > 300 ? 2 : 45), columns(water, -700, -700, 700, 700, 19)).unmeasured());
    }

    @Test
    void waterFarUnderTheSeaBesideItKeepsItsLevel() {
        // Quarries, a salt pan and a polder's lake behind its dike, all with a rim over the sea.
        Wet water = circle(0, 0, 400);
        for (double level : new double[] {-55, -18, -5, -4})
            assertEquals(level, only(beside(true, water, (x, z) -> water.at(x, z) ? level : 5), columns(water, -400, -400, 400, 400, 9)).surface(), 1e-6);
        // Nor is one a lagoon for want of a level: a pit with a rough floor.
        LakeLevels pit = beside(true, water, (x, z) -> water.at(x, z) ? blurred(x, z, -25) : 5);
        for (int[] at : columns(water, -400, -400, 400, 400, 40)) assertFalse(pit.at(at[0], at[1]).unmeasured());
        // Nor does one that opens on a lagoon go with it.
        Wet lagoon = circle(0, 0, 400), basin = circle(700, 0, 390), whole = (x, z) -> lagoon.at(x, z) && x < 390 || basin.at(x, z) && x >= 390;
        LakeLevels levels = beside(true, whole, (x, z) -> !whole.at(x, z) ? 10 : x >= 390 ? -6 : -1.5);
        assertEquals(0, levels.at(0, 0).surface(), 1e-6);
        assertEquals(-6, levels.at(800, 0).surface(), 1e-6);
    }

    @Test
    void aBasinBesideALagoonWhoseGroundTellsNothingFollowsItToo() {
        Wet lagoon = circle(0, 0, 400), basin = circle(1000, 0, 390), strait = box(300, -90, 700, 90), whole = (x, z) -> lagoon.at(x, z) || basin.at(x, z) || strait.at(x, z);
        for (double[] of : new double[][] {{1.8, 0}, {-1.5, 0}, {9, 9}}) {
            LakeLevels levels = beside(true, whole, (x, z) -> !whole.at(x, z) ? 6 : x < 480 ? blurred(x, z, 2) : of[0]);
            assertTrue(levels.at(0, 0).unmeasured());
            for (int[] at : columns(basin, 700, -300, 1400, 300, 19)) assertEquals(of[1], levels.at(at[0], at[1]).surface(), 1e-6, Arrays.toString(of));
        }
    }

    /** What a refused file leaves open is no answer: it is thrown, not worked out again for each column, and found once the file has come. */
    @Test
    void aLakeThatOnlyARefusedFileCouldJudgeIsJudgedOnceItCame() {
        for (double ground : new double[] {-1.5, 1, Double.NaN}) for (boolean sea : new boolean[] {false, true}) {
            Wet lake = circle(0, 0, 400);
            AtomicLong arrivals = new AtomicLong(), asked = new AtomicLong();
            LakeLevels levels = new LakeLevels(new LakeLevels.WaterMap() {
                @Override public Water at(int x, int z) { return lake.at(x, z) ? Water.LAKE : Water.NONE; }
                @Override public boolean nearSea(int x, int z) { return joinsSea(x, z); }
                @Override public boolean joinsSea(int x, int z) {
                    asked.incrementAndGet();
                    if (arrivals.get() == 0) throw new io.earthplatform.geography.RefusedDataException("refused");
                    return sea;
                }
                @Override public int arrivals() { return (int) arrivals.get(); }
            }, (x, z) -> !lake.at(x, z) ? 5 : Double.isNaN(ground) ? blurred(x, z, 2) : ground);
            assertThrows(io.earthplatform.geography.RefusedDataException.class, () -> levels.at(0, 0));
            long before = asked.get();
            for (int[] at : columns(lake, -400, -400, 400, 400, 40)) assertThrows(io.earthplatform.geography.RefusedDataException.class, () -> levels.at(at[0], at[1]));
            assertEquals(before, asked.get(), "asked once");
            assertEquals(0, levels.known(), "nothing of it is kept");
            arrivals.incrementAndGet();
            Answer answer = levels.at(0, 0);
            if (Double.isNaN(ground)) assertEquals(sea, answer.unmeasured()); else assertEquals(sea ? 0 : ground, answer.surface(), 1e-6);
        }
    }
}
