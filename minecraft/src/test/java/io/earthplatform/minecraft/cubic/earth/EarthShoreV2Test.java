package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Shore v2 against drawn maps from a local server: land to the west, sea to the east, and the elevation's sea mask in squares. */
class EarthShoreV2Test {
    private static final int SEA = EarthGenerator.SEA, DRY = SurfaceGenerator.DRY;
    /** Blocks across the drawn beach, the steps of the drawn sea mask, and how far it reaches inland of the coast. */
    private static final int BEACH = 80, STEP = 64, BITE = 60;

    @BeforeAll
    static void registries() throws Exception { EarthShorelineTest.bootRegistries(); }

    // The drawn coast, in blocks from home ----------------------------------------------------------

    /** Where the coast crosses a row. */
    private static double coast(double z) { return 45 * Math.sin(z / 170) + 0.3 * z; }

    private static double stepped(double x, double z) {
        double cx = (Math.floor(x / STEP) + 0.5) * STEP, cz = (Math.floor(z / STEP) + 0.5) * STEP;
        return cx > coast(cz) - BITE ? -3 : Math.min(9, 1.5 + (coast(z) - x) * 0.02);
    }

    private static int sandy(int x, int z) {
        if (x > 1500) return WorldCoverSource.NO_DATA;
        double in = coast(z) - x;
        return in < 0 ? WorldCoverSource.WATER : in < BEACH ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
    }

    private static int marshy(int x, int z) {
        int code = sandy(x, z);
        return code == WorldCoverSource.BARE || code == WorldCoverSource.GRASSLAND ? WorldCoverSource.WETLAND : code;
    }

    private static SyntheticWorld world(DoubleBinaryOperator metres, IntBinaryOperator cover, boolean v2) throws Exception {
        SyntheticWorld world = new SyntheticWorld(metres, cover);
        pin(world.generator, v2);
        return world;
    }

    private static void pin(EarthGenerator earth, boolean v2) {
        earth.enableHydrologyV2();
        if (v2) earth.enableShoreV2(); else earth.enableShoreV1();
    }

    private static EarthGenerator again(SyntheticWorld world, EarthSettings settings) {
        EarthGenerator earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, settings, world.tiles, world.cover, null, null);
        pin(earth, true);
        return earth;
    }

    /** A square of columns as a level samples them, ground first and then the surface. */
    private static final class Square {
        final int n, voxel, x0, z0;
        final int[] height, water;
        final SurfaceGenerator.Surface[] surface;

        Square(EarthGenerator earth, int x0, int z0, int size, int level) {
            this.x0 = x0; this.z0 = z0;
            voxel = 1 << level; n = size / voxel;
            height = new int[n * n]; water = new int[n * n]; surface = new SurfaceGenerator.Surface[n * n];
            int[] out = new int[2];
            for (int k = 0; k < n * n; k++) {
                earth.farGround(level, x(k), z(k), out);
                height[k] = out[0]; water[k] = out[1];
            }
            for (int k = 0; k < n * n; k++)
                surface[k] = level == 0 ? earth.surface(x(k), z(k), height[k], water[k], slope(k)) : earth.farSurface(level, x(k), z(k), height[k], water[k], slope(k));
        }

        int x(int k) { return x0 + k % n * voxel + (voxel >> 1); }
        int z(int k) { return z0 + k / n * voxel + (voxel >> 1); }
        boolean wet(int k) { return water[k] > height[k]; }
        boolean sand(int k) { return !wet(k) && surface[k].top().is(Blocks.SAND); }

        private int slope(int k) {
            int i = k % n, j = k / n;
            return (Math.abs(height[i + 1 < n ? k + 1 : k] - height[i > 0 ? k - 1 : k]) + Math.abs(height[j + 1 < n ? k + n : k] - height[j > 0 ? k - n : k])) / voxel;
        }

        /** Blocks of the waterline that lie in dead straight runs of 24 or more. */
        int straight() {
            int total = 0;
            for (int axis = 0; axis < 2; axis++) for (int line = 1; line < n; line++) {
                int run = 0, before = 0;
                for (int q = 0; q <= n; q++) {
                    int side = 0;
                    if (q < n) {
                        int k = axis == 0 ? line * n + q : q * n + line;
                        if (wet(k) != wet(axis == 0 ? k - n : k - 1)) side = wet(k) ? 1 : 2;
                    }
                    if (side != 0 && side == before) run++;
                    else {
                        if (run >= 24) total += run;
                        run = side == 0 ? 0 : 1;
                    }
                    before = side;
                }
            }
            return total;
        }

        String digest() throws Exception {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (int k = 0; k < n * n; k++)
                sha.update((height[k] + " " + water[k] + " " + surface[k].top() + " " + surface[k].under() + " " + surface[k].biome().unwrapKey().orElseThrow().location() + "\n").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha.digest());
        }
    }

    private static Square square(SyntheticWorld world, int dx, int dz, int size, int level) {
        return new Square(world.generator, Math.floorDiv(world.homeX + dx, 128) * 128, Math.floorDiv(world.homeZ + dz, 128) * 128, size, level);
    }

    // The tests -------------------------------------------------------------------------------------

    /** The digests were made with the generator as it was before shore v2 had rules. */
    @Test
    void v1StaysAsItWas() throws Exception {
        try (SyntheticWorld sand = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, false);
             SyntheticWorld marsh = world(EarthShoreV2Test::stepped, EarthShoreV2Test::marshy, false)) {
            assertEquals(List.of("e26bacee55cd7098b350ac8008eb8d23b4641363547655810085ec980dd5603f", "11fceef8a28c0c745c1e4f0405996f3c9b10a9184433a93df5a111bceac5a0ad", "848e2061c014aa4c496f0315a3ada736095f758865868417878678b3a3701be4"),
                    List.of(square(sand, -192, -192, 384, 0).digest(), square(sand, -512, -512, 1024, 3).digest(), square(marsh, -192, -192, 384, 0).digest()));
        }
    }

    @Test
    void groundAwayFromWaterIsV1s() throws Exception {
        DoubleBinaryOperator hills = (x, z) -> 12 + 9 * Math.sin(x / 90) * Math.cos(z / 130);
        IntBinaryOperator cover = (x, z) -> switch (Math.floorMod(Math.floorDiv(x, 100) + Math.floorDiv(z, 140), 4)) {
            case 0 -> WorldCoverSource.BARE;
            case 1 -> WorldCoverSource.WETLAND;
            case 2 -> WorldCoverSource.TREE_COVER;
            default -> WorldCoverSource.GRASSLAND;
        };
        try (SyntheticWorld v1 = world(hills, cover, false); SyntheticWorld v2 = world(hills, cover, true)) {
            assertEquals(square(v1, -192, -192, 384, 0).digest(), square(v2, -192, -192, 384, 0).digest());
            for (int level : new int[] {2, 4, 7}) assertEquals(square(v1, -512, -512, 1024, level).digest(), square(v2, -512, -512, 1024, level).digest());
        }
    }

    @Test
    void squaresOfTheSeaMaskLeaveNoStraightEdge() throws Exception {
        try (SyntheticWorld v1 = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, false);
             SyntheticWorld v2 = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            int before = square(v1, -256, -256, 512, 0).straight(), after = square(v2, -256, -256, 512, 0).straight();
            assertTrue(before > 300, "the drawn mask should bite into v1's coast: " + before);
            assertEquals(0, after);
        }
    }

    @Test
    void beachIsAsWideAsItIsMapped() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            Square s = square(world, -256, -256, 512, 0);
            double total = 0;
            int rows = 0;
            for (int j = 0; j < s.n; j++) {
                // Along a row the slanting coast's beach is as wide as it is drawn.
                double edge = world.homeX + coast(s.z(j * s.n) - world.homeZ) - s.x0;
                if (edge < BEACH + 40 || edge > s.n - 20) continue;
                int sand = 0;
                for (int i = 0; i < s.n; i++) if (s.sand(j * s.n + i)) sand++;
                assertTrue(sand > BEACH - 30 && sand < BEACH + 30, "row " + j + " has " + sand + " blocks of sand");
                total += sand;
                rows++;
            }
            assertTrue(rows > 200, "rows " + rows);
            assertEquals(BEACH, total / rows, 8);
        }
    }

    @Test
    void beachClimbsFromTheWaterWithoutWalls() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            Square s = square(world, -256, -256, 512, 0);
            for (int k = 1; k < s.n * s.n; k++) {
                if (!s.sand(k)) continue;
                assertTrue(s.height[k] >= SEA, "a pit in the beach at " + s.x(k) + " " + s.z(k));
                if (k % s.n > 0 && s.sand(k - 1)) assertTrue(Math.abs(s.height[k] - s.height[k - 1]) <= 2, "a wall in the beach at " + s.x(k) + " " + s.z(k));
            }
        }
    }

    @Test
    void marshStaysMarsh() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::marshy, true)) {
            Square s = square(world, -256, -256, 512, 0);
            int marsh = 0;
            for (int k = 0; k < s.n * s.n; k++) {
                double in = coast(s.z(k) - world.homeZ) - (s.x(k) - world.homeX);
                if (in < 24) continue;
                marsh++;
                assertTrue(!s.wet(k) && s.height[k] >= SEA && !s.sand(k), "drowned, or sand, " + in + " blocks in: " + s.height[k] + " " + s.water[k] + " " + s.surface[k].top());
            }
            assertTrue(marsh > 50_000, "marsh " + marsh);
        }
    }

    @Test
    void cliffsKeepTheirFaces() throws Exception {
        DoubleBinaryOperator cliff = (x, z) -> coast(z) - x < 0 ? -8 : Math.min(70, 2 + (coast(z) - x) * 2.2);
        IntBinaryOperator grass = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > coast(z) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld v1 = world(cliff, grass, false); SyntheticWorld v2 = world(cliff, grass, true)) {
            Square a = square(v1, -192, -192, 384, 0), b = square(v2, -192, -192, 384, 0);
            double before = 0, after = 0;
            int lost = 0;
            for (int j = 0; j < a.n; j++) {
                int was = rise(a, j), is = rise(b, j);
                before += was;
                after += is;
                if (was - is > 5) lost++;
            }
            assertTrue(before / a.n > 25, "drawn cliffs should be steep: " + before / a.n);
            assertEquals(before / a.n, after / a.n, 0.5);
            assertTrue(lost <= a.n / 50, lost + " rows lost more than 5 blocks");
        }
    }

    private static int rise(Square s, int row) {
        int most = 0;
        for (int i = 20; i < s.n; i++) most = Math.max(most, s.height[row * s.n + i - 20] - s.height[row * s.n + i]);
        return most;
    }

    @Test
    void isletsStayAndLonePixelsGo() throws Exception {
        // An islet 60 blocks across, and one land cover pixel of noise, off the coast.
        IntBinaryOperator cover = (x, z) -> Math.hypot(x - 330, z) < 30 || Math.abs(x - 330) < 4 && Math.abs(z - 110) < 4 ? WorldCoverSource.BARE : sandy(x, z);
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, cover, true)) {
            int islet = 0, noise = 0;
            int[] out = new int[2];
            for (int dz = -50; dz <= 140; dz++) for (int dx = 280; dx <= 380; dx++) {
                world.ground(dx, dz, out);
                if (out[1] != DRY && out[1] > out[0]) continue;
                if (dz < 60) islet++; else noise++;
            }
            assertEquals(Math.PI * 30 * 30, islet, 700);
            assertEquals(0, noise);
        }
    }

    @Test
    void wideTidalFlatIsOneBankOfSand() throws Exception {
        // A bank 1400 blocks across, whose middle the survey has three metres under the sea.
        DoubleBinaryOperator metres = (x, z) -> Math.hypot(x, z) < 400 ? -3 : Math.hypot(x, z) < 700 ? 0.4 : -5;
        IntBinaryOperator cover = (x, z) -> Math.hypot(x, z) < 700 ? WorldCoverSource.BARE : Math.hypot(x, z) < 1600 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA;
        try (SyntheticWorld world = world(metres, cover, true)) {
            Square s = square(world, -768, -768, 1536, 2);
            for (int k = 0; k < s.n * s.n; k++) {
                double r = Math.hypot(s.x(k) - world.homeX, s.z(k) - world.homeZ);
                if (r < 670) assertTrue(!s.wet(k) && s.height[k] >= SEA && s.sand(k), "no sand " + r + " blocks from the middle: " + s.height[k] + " " + s.surface[k].top());
                if (r > 730) assertTrue(s.wet(k), "dry " + r + " blocks from the middle");
            }
        }
    }

    @Test
    void columnsAreTheSameInAnyOrderAndOnAnyThread() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            sameInAnyOrder(world, EarthSettings.at(36.2, -75.8), world.homeX, world.homeZ);
        }
    }

    @Test
    void columnsAreTheSameInAnyOrderOnAnotherProjection() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            EarthSettings settings = EarthSettings.at(36.2, -75.8, BteDymaxionProjection.PROJECTION_ID);
            int[] home = again(world, settings).block(36.2, -75.8);
            Square s = sameInAnyOrder(world, settings, home[0], home[1]);
            assertEquals(0, s.straight());
        }
    }

    /** Asks for a square across tile borders in rows, and shuffled on eight threads of a new generator. */
    private static Square sameInAnyOrder(SyntheticWorld world, EarthSettings settings, int x, int z) throws Exception {
        int size = 320, x0 = Math.floorDiv(x, 256) * 256 - size / 2, z0 = Math.floorDiv(z, 256) * 256 - size / 2;
        Square rows = new Square(again(world, settings), x0, z0, size, 0);
        EarthGenerator other = again(world, settings);
        int[] height = new int[size * size], water = new int[size * size];
        List<Integer> order = new ArrayList<>();
        for (int k = 0; k < size * size; k++) order.add(k);
        Collections.shuffle(order, new Random(7));
        List<Future<?>> parts = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int t = 0; t < 8; t++) {
                List<Integer> part = order.subList(order.size() * t / 8, order.size() * (t + 1) / 8);
                parts.add(pool.submit(() -> {
                    int[] out = new int[2];
                    for (int k : part) {
                        other.ground(rows.x(k), rows.z(k), out);
                        height[k] = out[0]; water[k] = out[1];
                        assertEquals(rows.surface[k], other.surface(rows.x(k), rows.z(k), out[0], out[1], rows.slope(k)));
                    }
                }));
            }
            for (Future<?> part : parts) part.get();
        }
        assertArrayEquals(rows.height, height);
        assertArrayEquals(rows.water, water);
        return rows;
    }

    @Test
    void farTerrainKeepsTheWaterlineAndTheBeach() throws Exception {
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            Square near = square(world, -512, -512, 1024, 0);
            double sand = share(near);
            for (int level = 1; level <= 6; level++) {
                Square far = square(world, -512, -512, 1024, level);
                int differ = 0;
                for (int k = 0; k < far.n * far.n; k++) {
                    if (far.wet(k) == near.wet((far.z(k) - near.z0) * near.n + far.x(k) - near.x0)) continue;
                    differ++;
                    double off = Math.abs(coast(far.z(k) - world.homeZ) - (far.x(k) - world.homeX));
                    assertTrue(off < 12 + far.voxel, "voxel " + far.voxel + " is on the wrong side " + off + " blocks from the coast");
                }
                if (level <= 3) assertTrue(differ <= far.n * far.n / 1000, "voxel " + far.voxel + ": " + differ);
                assertEquals(sand, share(far), 0.02, "sand at voxel " + far.voxel);
            }
        }
    }

    private static double share(Square s) {
        int sand = 0;
        for (int k = 0; k < s.n * s.n; k++) if (s.sand(k)) sand++;
        return (double) sand / (s.n * s.n);
    }

    @Test
    void missingLandCoverIsAskedForAgainAndNeverSea() throws Exception {
        AtomicBoolean down = new AtomicBoolean(true);
        IntBinaryOperator cover = (x, z) -> {
            if (down.get()) throw new IllegalStateException("host down");
            return sandy(x, z);
        };
        int[] out = new int[2], want = new int[2];
        try (SyntheticWorld broken = world(EarthShoreV2Test::stepped, cover, true); SyntheticWorld whole = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
            int dx = (int) coast(0) - 30;
            assertThrows(RuntimeException.class, () -> broken.ground(dx, 0, out));
            down.set(false);
            for (int tries = 0; ; tries++) {
                try { broken.ground(dx, 0, out); break; }
                catch (RuntimeException waiting) {
                    if (tries > 200) throw waiting;
                    Thread.sleep(100);
                }
            }
            whole.ground(dx, 0, want);
            assertArrayEquals(want, out);
            assertEquals(DRY, out[1]);
        }
    }
}
