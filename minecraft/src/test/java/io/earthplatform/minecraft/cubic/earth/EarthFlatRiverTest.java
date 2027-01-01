package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import java.util.Arrays;
import java.util.TreeSet;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A wide flat river with treetops in it is no drowned valley in worlds with {@code earth.hydrology=v4}; a reservoir over its old valley still is. */
@Timeout(120)
class EarthFlatRiverTest {
    private static final int SPAN = 112, DRY = EarthGenerator.DRY, SEA = EarthGenerator.SEA;

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /** Water from row 49 to 62 with columns of treetops in it, so many each time, and shores of a height. */
    private static EarthGenerator.SteppedWater window(int treetops, float shores, boolean flatRivers) {
        float[] water = new float[SPAN * SPAN], ground = new float[SPAN * SPAN];
        Arrays.fill(water, Float.NaN);
        Arrays.fill(ground, Float.NaN);
        for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
            if (j < 49 || j > 62) ground[j * SPAN + i] = shores;
            else water[j * SPAN + i] = i % 10 < treetops ? 20 + i % 3 * 3 : 8 + i % 2 * 0.4F;
        }
        return EarthGenerator.drownedGround(SPAN, water, ground, new boolean[SPAN * SPAN], () -> {}, new boolean[SPAN * SPAN],
                (wi, wj, di, dj) -> ground[dj * SPAN + di], new IntArrayFIFOQueue(), true, 64, flatRivers);
    }

    @Test
    void flatWaterUnderLowShoresIsNoDrownedValley() {
        assertEquals(8, window(2, 9, true).sunk()[55 * SPAN + 53], "the level it was surveyed at");
        float[] before = window(2, 9, false).sunk();
        assertNotNull(before, "older worlds keep theirs");
        assertEquals(9, before[55 * SPAN + 53], "as high as its shores");
    }

    @Test
    void waterUnderItsShoresOrMostlyNotLevelStaysDrowned() {
        assertEquals(12, window(2, 12, true).sunk()[55 * SPAN + 53], "a valley floor, filled 4 m deep since");
        assertEquals(9, window(6, 9, true).sunk()[55 * SPAN + 53], "less than half of it level");
    }

    @Test
    void halfAnAnswerLiftsTheWaterHalfway() {
        // The water's middle is 8.4 m and its lower quarter 8; the shores stand 1.25 m over the middle, half way along the ramp.
        float[] sunk = window(2, 9.65F, true).sunk();
        assertNotNull(sunk);
        for (int i = 48; i < 64; i++) assertEquals(8.825F, sunk[55 * SPAN + i], 1e-3, "column " + i);
    }

    /** The water a flat terrace lies under, with the old river's channel cut 30 m into it, one column wide, and two columns of old hills. */
    @Test
    void aChannelCutIntoAFlatTerraceIsADrownedValley() {
        float[] water = new float[SPAN * SPAN], ground = new float[SPAN * SPAN];
        Arrays.fill(water, Float.NaN);
        Arrays.fill(ground, Float.NaN);
        for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) {
            if (j < 49 || j > 62) ground[j * SPAN + i] = 100.8F;
            else water[j * SPAN + i] = i == 55 ? 70 : i % 17 == 3 ? 112 : 100;
        }
        float[] sunk = EarthGenerator.drownedGround(SPAN, water, ground, new boolean[SPAN * SPAN], () -> {}, new boolean[SPAN * SPAN],
                (wi, wj, di, dj) -> ground[dj * SPAN + di], new IntArrayFIFOQueue(), true, 64, true).sunk();
        assertNotNull(sunk);
        for (int i = 48; i < 64; i++) assertEquals(100.8F, sunk[55 * SPAN + i], "no trench over the old channel, column " + i);
    }

    private static double[] metres(int count, java.util.function.IntToDoubleFunction at) { return IntStream.range(0, count).mapToDouble(at).sorted().toArray(); }
    private static double[] shores(double metres) { return metres(16, k -> metres); }

    @Test
    void theAnswerGoesOverByDegrees() {
        double[] flat = metres(100, k -> k < 80 ? 9 : 30);
        assertEquals(0, EarthGenerator.drownedShare(flat, shores(10)));
        assertEquals(0.5, EarthGenerator.drownedShare(flat, shores(10.25)), 1e-9);
        assertEquals(1, EarthGenerator.drownedShare(flat, shores(10.5)));
        assertEquals(1, EarthGenerator.drownedShare(flat, metres(15, k -> 9)), "too few shores to tell by");
        assertEquals(0.5, EarthGenerator.drownedShare(metres(100, k -> k < 60 ? 9 : 30), shores(9)), 1e-9, "less of it level");
        assertEquals(1, EarthGenerator.drownedShare(metres(100, k -> k < 50 ? 9 : k < 75 ? 30 : 5), shores(9)));
        assertEquals(0.5, EarthGenerator.drownedShare(metres(100, k -> k < 3 ? 6 : k < 90 ? 9 : 30), shores(9)), 1e-9, "some of it far below");
        assertEquals(1, EarthGenerator.drownedShare(metres(100, k -> k < 3 ? 5 : k < 90 ? 9 : 30), shores(9)));
        assertEquals(0, EarthGenerator.drownedShare(metres(100, k -> k < 1 ? 5 : k < 90 ? 9 : 30), shores(9)), "a stray sample is no channel");
    }

    private static int[] surface(SyntheticWorld world, int hydrology, int half, int step) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, null, null);
        if (hydrology == 4) generator.enableHydrologyV4(); else generator.enableHydrologyV3();
        int side = 2 * half / step;
        int[] all = new int[side * side];
        IntStream.range(0, side * side).parallel().forEach(k -> {
            int[] out = new int[2];
            generator.ground(world.homeX - half + k % side * step, world.homeZ - half + k / side * step, out);
            all[k] = out[1];
        });
        return all;
    }

    private static TreeSet<Integer> levels(int[] surface) {
        TreeSet<Integer> levels = new TreeSet<>();
        for (int level : surface) if (level != DRY) levels.add(level);
        return levels;
    }

    /** A river 3 km wide from one side of the world to the other, so that it is no lake, with the water as told between its banks. */
    private static final IntBinaryOperator RIVER = (x, z) -> Math.abs(z) < 1500 ? WorldCoverSource.WATER : WorldCoverSource.TREE_COVER;

    /** Hilltops and tree islands 60 m across, 12 m over the floor, every 300 m but for a lane down the middle of the river. */
    private static double stepped(double x, double z, double floor) { return Math.floorMod((int) Math.floor(x), 300) < 60 && Math.floorMod((int) Math.floor(z), 300) >= 240 && Math.abs(z) < 1300 ? floor + 12 : floor; }

    /** Shores of a height, and the banks that slope down from them under the last 400 blocks of the water to its floor. */
    private static double banks(double z, double shores, double floor) {
        double out = Math.max(0, Math.min(1, (Math.abs(z) - 1000) / 400));
        return floor + (shores - floor) * out;
    }

    /** The water's levels down the middle of the river over 12 km, every 16 blocks. */
    private static int[] along(DoubleBinaryOperator metres) throws Exception {
        try (SyntheticWorld world = new SyntheticWorld(metres, RIVER)) {
            world.generator.enableHydrologyV4();
            int[] all = new int[750];
            IntStream.range(0, all.length).parallel().forEach(k -> {
                int[] out = new int[2];
                world.ground(-6000 + 16 * k, 100, out);
                all[k] = out[1];
            });
            return all;
        }
    }

    private static void noStepOverOne(int[] levels, String what) {
        for (int k = 1; k < levels.length; k++) if (levels[k] != DRY && levels[k - 1] != DRY)
            assertTrue(Math.abs(levels[k] - levels[k - 1]) <= 1, what + ": a step from " + (levels[k - 1] - SEA) + " to " + (levels[k] - SEA) + " at " + (16 * k - 6000));
    }

    /** The floor falls away under a level reservoir, so somewhere along it the answer turns from river to reservoir. */
    @ParameterizedTest
    @CsvSource({"0.1, 1.2", "0.2, 1.2", "0.3, 1.2", "0.1, 8", "0.2, 8", "0.3, 8", "0.3, 4"})
    void aReservoirHeldLevelOverAFallingFloorHasNoWall(double fall, double deep) throws Exception {
        int[] levels = along((x, z) -> banks(z, 40.4, stepped(x, z, Math.min(40, 40.4 - deep - fall * x / 1000))));
        noStepOverOne(levels, "a fall of " + fall + " m a km, " + deep + " m deep");
        if (deep > 4) for (int level : levels) assertEquals(SEA + 40, level, "as high as its shores");
    }

    @ParameterizedTest
    @CsvSource({"0.1, 1.2", "0.2, 1.2", "0.3, 1.2", "0.1, 8", "0.2, 8", "0.3, 8"})
    void shoresThatRiseAlongTheRiverStandNoWall(double rise, double above) throws Exception {
        noStepOverOne(along((x, z) -> banks(z, Math.max(30.2, 30 + above + rise * x / 1000), stepped(x, z, 30))), "shores rising " + rise + " m a km, " + above + " m up");
    }

    @Test
    void aFloodedForestDoesNotLiftTheRiver() throws Exception {
        DoubleBinaryOperator metres = (x, z) -> Math.abs(z) >= 1500 ? 31.8 : Math.floorMod((int) Math.floor(x / 200), 5) == 0 && Math.abs(z) < 900 ? 48 : 30;
        try (SyntheticWorld world = new SyntheticWorld(metres, RIVER)) {
            int[] older = surface(world, 3, 1000, 25);
            assertTrue(Arrays.stream(older).filter(level -> level > SEA + 30 && level <= SEA + 31).count() * 3 > older.length, "older worlds lift it toward the trees on its banks: " + levels(older));
            int[] now = surface(world, 4, 1000, 25);
            assertEquals(SEA + 30, levels(now).first());
            assertTrue(Arrays.stream(now).filter(level -> level == SEA + 30).count() * 2 > now.length, "the river lies where it was seen: " + levels(now));
        }
    }

    @Test
    void aReservoirOverItsOldValleyKeepsItsShoresLevel() throws Exception {
        // From the old river, 300 blocks wide, the valley climbs in terraces to today's shores.
        DoubleBinaryOperator metres = (x, z) -> Math.abs(z) >= 1500 ? 122 : 30 + 10 * Math.floor(Math.max(0, Math.abs(z) - 150) / 150);
        try (SyntheticWorld world = new SyntheticWorld(metres, RIVER)) {
            int[] before = surface(world, 3, 1000, 25), now = surface(world, 4, 1000, 25);
            assertEquals(levels(before), levels(now));
            assertTrue(levels(now).first() >= SEA + 100, "at its shores: " + levels(now));
        }
    }

    /** Worlds on the sampling grid, in metres by sample: the survey, and whether it is water. */
    private interface Survey { double metres(int x, int z); }
    private interface Wet { boolean at(int x, int z); }

    /** The water's level at each sample of a strip of cells, each answered from its own window, as the generator does. */
    private static float[][] strip(Survey survey, Wet wet, boolean flatRivers) {
        int cells = 14, rows = 4;
        float[][] out = new float[16 * cells][16 * rows];
        IntStream.range(0, cells * rows).parallel().forEach(c -> {
            int ox = (c % cells - cells / 2) * 16 - 48, oz = (c / cells - rows / 2) * 16 - 48;
            float[] water = new float[SPAN * SPAN], ground = new float[SPAN * SPAN];
            Arrays.fill(water, Float.NaN);
            Arrays.fill(ground, Float.NaN);
            for (int j = 0; j < SPAN; j++) for (int i = 0; i < SPAN; i++) (wet.at(ox + i, oz + j) ? water : ground)[j * SPAN + i] = (float) survey.metres(ox + i, oz + j);
            float[] sunk = EarthGenerator.drownedGround(SPAN, water, ground, new boolean[SPAN * SPAN], () -> {}, new boolean[SPAN * SPAN],
                    (wi, wj, di, dj) -> ground[dj * SPAN + di], new IntArrayFIFOQueue(), true, 64, flatRivers).sunk();
            for (int j = 0; j < 16; j++) for (int i = 0; i < 16; i++) {
                int at = (48 + j) * SPAN + 48 + i;
                out[c % cells * 16 + i][c / cells * 16 + j] = sunk == null || Float.isNaN(sunk[at]) ? water[at] : sunk[at];
            }
        });
        return out;
    }

    /** No wall of more than 2 blocks that the water does not have without the rule, which never lifts water either. */
    private static void noNewWall(Survey survey, Wet wet, String what) {
        float[][] on = strip(survey, wet, true), off = strip(survey, wet, false);
        int walls = 0;
        float worst = 0;
        String where = "";
        for (int x = 0; x < on.length; x++) for (int z = 0; z < on[0].length; z++) for (int d = 0; d < 2; d++) {
            int nx = x + 1 - d, nz = z + d;
            if (nx >= on.length || nz >= on[0].length) continue;
            assertTrue(!(on[x][z] > off[x][z] + 1e-3), what + ": water lifted from " + off[x][z] + " to " + on[x][z]);
            float step = Math.abs(on[x][z] - on[nx][nz]), before = Math.abs(off[x][z] - off[nx][nz]);
            if (!(step > 2) || before > 2) continue;
            walls++;
            if (step > worst) { worst = step; where = on[x][z] + " beside " + on[nx][nz] + " at " + x + ", " + z + " where it was " + off[x][z] + " beside " + off[nx][nz]; }
        }
        assertEquals(0, walls, what + ": " + where);
    }

    /** Tree islands 12 m high, one sample in five by five. */
    private static double islands(int x, int z, double floor) { return Math.floorMod(x, 5) == 0 && Math.floorMod(z, 5) == 4 ? floor + 12 : floor; }

    @ParameterizedTest
    @CsvSource({"1, 8", "2, 8", "3, 8", "4, 8", "5, 8", "6, 8", "7, 8", "1, 12", "2, 12", "3, 12", "4, 12", "5, 12", "6, 12", "7, 12"})
    void banksOfTwoHeightsStandNoWall(int seed, double high) {
        // Patches four samples long; from one end of 12 km to the other the wooded ones go from a quarter of them to three quarters.
        Survey survey = (x, z) -> Math.abs(z) < 23 ? islands(x, z, 30)
                : 30 + (new java.util.Random(seed * 1_000_003L + Math.floorDiv(x, 4) * 7_919L + (z < 0 ? 104_729 : 0)).nextInt(1000) < 500 + wooded(x) ? high : 0.5);
        noNewWall(survey, (x, z) -> Math.abs(z) < 23, "seed " + seed);
    }
    private static int wooded(int x) { return Math.max(-250, Math.min(250, x * 500 / 188)); }

    @Test
    void aBluffBesideALowRiverStandsNoWall() {
        noNewWall((x, z) -> Math.abs(z) < 23 ? islands(x, z, 30) : x < 5 ? 30.5 : 39 + Math.floorMod(x + z, 4), (x, z) -> Math.abs(z) < 23, "bluff");
        noNewWall((x, z) -> Math.abs(z) < 13 ? islands(x, z, 100) : x < 4 ? 100.8 : 104.75, (x, z) -> Math.abs(z) < 13, "banks that rise at once");
    }

    @Test
    void aNarrowOldChannelInWideningWaterLeavesNoTrench() {
        Wet wet = (x, z) -> Math.abs(z) < 20 + Math.max(0, Math.min(188, x + 94)) * 15 / 188;
        noNewWall((x, z) -> !wet.at(x, z) ? 100.8 : z == 3 ? 30 : 100, wet, "channel");
    }

    @Test
    void waterSeenOverItsShoresIsNotLiftedOverThem() {
        noNewWall((x, z) -> Math.abs(z) < 23 ? islands(x, z, 33) : 30.5, (x, z) -> Math.abs(z) < 23, "a survey in a flood");
    }

    @Test
    void aPatchOfFloodedForestStandsNoWall() {
        noNewWall((x, z) -> Math.abs(z) >= 23 ? 30.5 : x >= 6 && x < 10 && z >= 2 && z < 6 ? 42 : 30, (x, z) -> Math.abs(z) < 23, "patch");
    }
}
