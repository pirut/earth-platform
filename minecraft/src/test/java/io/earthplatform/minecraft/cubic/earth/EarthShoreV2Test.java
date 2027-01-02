package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.DataWaits;
import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.MemoryPressureTestBridge;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
                if (k >= s.n && s.sand(k - s.n)) assertTrue(Math.abs(s.height[k] - s.height[k - s.n]) <= 2, "a wall in the beach at " + s.x(k) + " " + s.z(k));
            }
        }
    }

    /** The real tiles hold exactly 0 where they are sea, and the sea's mark is read from that. */
    @Test
    void markedSeaDoesNotCoverTheMappedBeach() throws Exception {
        DoubleBinaryOperator marked = (x, z) -> Math.max(0, stepped(x, z));
        try (SyntheticWorld v1 = world(marked, EarthShoreV2Test::sandy, false); SyntheticWorld v2 = world(marked, EarthShoreV2Test::sandy, true)) {
            Square a = square(v1, -256, -256, 512, 0), b = square(v2, -256, -256, 512, 0);
            assertTrue(a.straight() > 300, "the drawn mark should bite into v1's coast: " + a.straight());
            assertEquals(0, b.straight());
            int beach = 0;
            for (int k = 0; k < b.n * b.n; k++) {
                double in = coast(b.z(k) - v2.homeZ) - (b.x(k) - v2.homeX);
                if (in < 14 || in > BEACH - 14) continue;
                beach++;
                assertTrue(b.sand(k) && b.height[k] >= SEA, "no beach " + in + " blocks in: " + b.height[k] + " " + b.surface[k].top());
            }
            assertTrue(beach > 10_000, "beach " + beach);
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
                int dry = 0, other = 0, off = 0;
                for (int k = 0; k < far.n * far.n; k++) {
                    int at = (far.z(k) - near.z0) * near.n + far.x(k) - near.x0;
                    if (far.wet(k) || near.wet(at)) continue;
                    dry++;
                    if (far.sand(k) != near.sand(at)) other++;
                    if (Math.abs(far.height[k] - near.height[at]) > 2) off++;
                }
                assertTrue(other <= dry * (level <= 3 ? 0.03 : 0.06), "voxel " + far.voxel + ": sand differs at " + other + " of " + dry);
                assertTrue(off <= dry * 0.01, "voxel " + far.voxel + ": height differs at " + off + " of " + dry);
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
    void widestVoxelsAreV1s() throws Exception {
        // Once with depths under the drawn mask, and once marked as sea by zeros.
        for (int top : new int[] {-9, 0}) try (SyntheticWorld v1 = world((x, z) -> Math.max(top, stepped(x, z)), EarthShoreV2Test::sandy, false);
                                              SyntheticWorld v2 = world((x, z) -> Math.max(top, stepped(x, z)), EarthShoreV2Test::sandy, true)) {
            for (int level : new int[] {7, 8}) assertEquals(square(v1, -2048, -2048, 4096, level).digest(), square(v2, -2048, -2048, 4096, level).digest(), "level " + level);
        }
    }

    @Test
    void townsFarOffAreTheSameHoweverWarmTheThread() throws Exception {
        // Houses down to the water, where the waterline moves pixels.
        IntBinaryOperator town = (x, z) -> { int code = sandy(x, z); return code == WorldCoverSource.BARE && Math.floorMod(x + z, 40) < 20 ? WorldCoverSource.BUILT_UP : code; };
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, town, true)) {
            EarthSettings settings = EarthSettings.at(36.2, -75.8);
            EarthGenerator cold = again(world, settings), warm = again(world, settings), mixed = again(world, settings);
            int built = 0, moved = 0;
            for (int voxel : new int[] {16, 32, 64}) for (int dz = -768; dz < 768; dz += voxel) for (int dx = -512; dx < 512; dx += voxel) {
                int x = world.homeX + dx, z = world.homeZ + dz;
                boolean want = cold.isWorldCoverBuiltUp(x, z, voxel);
                int code = warm.cover(x, z, voxel);
                assertEquals(want, warm.isWorldCoverBuiltUp(x, z, voxel), "after its cover, voxel " + voxel + " at " + dx + " " + dz);
                assertEquals(want, mixed.isWorldCoverBuiltUp(x, z, voxel));
                mixed.cover(x, z, voxel);
                assertEquals(want, mixed.isWorldCoverBuiltUp(x, z, voxel));
                if (want) built++;
                if (want != (code == WorldCoverSource.BUILT_UP)) moved++;
            }
            assertTrue(built > 100 && moved > 0, "built " + built + ", moved " + moved);
        }
    }

    @Test
    void quaysAndLotsBesideTheBeachAreNoSand() throws Exception {
        // A block of houses down to the water with a bare lot amid it.
        IntBinaryOperator town = (x, z) -> {
            int code = sandy(x, z);
            if (code == WorldCoverSource.WATER || code == WorldCoverSource.NO_DATA || Math.abs(z) > 80) return code;
            double in = coast(z) - x;
            return in > 180 ? code : Math.abs(z) < 25 && in > 40 && in < 90 ? WorldCoverSource.BARE : WorldCoverSource.BUILT_UP;
        };
        try (SyntheticWorld world = world(EarthShoreV2Test::stepped, town, true)) {
            Square s = square(world, -256, -128, 512, 0);
            int houses = 0, lot = 0;
            for (int k = 0; k < s.n * s.n; k++) {
                int dz = s.z(k) - world.homeZ;
                double in = coast(dz) - (s.x(k) - world.homeX);
                if (s.wet(k) || Math.abs(dz) > 64 || in < 14 || in > 100) continue;
                boolean bare = Math.abs(dz) < 12 && in > 52 && in < 78;
                if (bare) lot++; else if (Math.abs(dz) > 38 || in < 28) houses++; else continue;
                assertTrue(!s.sand(k), (bare ? "sand on the lot " : "sand among houses ") + in + " blocks in, row " + dz);
            }
            assertTrue(houses > 3000 && lot > 400, houses + " " + lot);
        }
    }

    /** Waikiki's and Nice's beaches lie between the houses and the sea: no lot, though buildings stand round about. */
    @Test
    void townsOwnBeachIsSandAndItsQuaysAreNot() throws Exception {
        // 24 blocks of bare ground by the sea with the town behind, and a short gap in it where the town comes to the water. The coast
        // runs aslant, so houses stand 40 blocks off on two sides of the beach. Once on the open sea, once in a harbour of 600 by 300
        // blocks that a channel joins to it.
        for (boolean harbour : new boolean[] {false, true}) for (int level : new int[] {0, 2}) {
            IntBinaryOperator town = (x, z) -> {
                double in = (z - x) * Math.sqrt(0.5), along = (z + x) * Math.sqrt(0.5);
                if (x > 1500) return WorldCoverSource.NO_DATA;
                if (in < 0) return !harbour || in < -900 || Math.abs(along) < (in > -300 ? 300 : 110) ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
                return in < 24 && Math.abs(along - 60) > 14 ? WorldCoverSource.BARE : WorldCoverSource.BUILT_UP;
            };
            try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 43.69, 7.26, (x, z) -> town.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER || x > 1500 ? -3 : 1.5, town)) {
                pin(world.generator, true);
                Square s = square(world, -256, -128, 512, level);
                int sand = 0, all = 0, houses = 0, edge = 0, edges = 0;
                for (int k = 0; k < s.n * s.n; k++) {
                    int dx = s.x(k) - world.homeX, dz = s.z(k) - world.homeZ;
                    double in = (dz - dx) * Math.sqrt(0.5), along = (dz + dx) * Math.sqrt(0.5);
                    if (s.wet(k) || in < 0 || in > 120 || Math.abs(along) > 120) continue;
                    boolean gap = Math.abs(along - 60) < 8;
                    if (gap && in < 5) { edges++; if (s.sand(k)) edge++; }
                    if (Math.abs(along - 60) > 24 && in > 10 && in < 18) { all++; if (s.sand(k)) sand++; }
                    if (in > 50) { houses++; assertTrue(!s.sand(k), "sand among houses " + in + " blocks in, level " + level); }
                }
                String at = "level " + level + ": " + sand + " of " + all + ", where the town comes to the water " + edge + " of " + edges;
                assertTrue(all > 1000 >> 2 * level && houses > all && edges > 2, at);
                // Ground among buildings takes what grows wild near by, here sand in patches.
                if (harbour) assertTrue(sand < 0.5 * all && edge < 0.1 * edges, "sand on a quay, " + at);
                else assertTrue(sand > 0.9 * all && (level > 0 || edge > 0.5 * edges), at);
            }
        }
    }

    /** Copacabana's beach lies five or six blocks above the sea, and ended 50 blocks from the water as a wild one does at its dunes. */
    @Test
    void highBeachRunsOnToThePromenade() throws Exception {
        for (int behind : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND}) for (int level : new int[] {0, 2}) {
            try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, -22.97, -43.18, (x, z) -> x < 0 ? -3 : Math.min(6.5, 0.5 + x / 6),
                    (x, z) -> x < 0 ? WorldCoverSource.WATER : x < 110 ? WorldCoverSource.BARE : behind)) {
                pin(world.generator, true);
                Square s = square(world, -64, -128, 256, level);
                int all = 0, sand = 0;
                for (int k = 0; k < s.n * s.n; k++) {
                    int dx = s.x(k) - world.homeX;
                    if (dx > 86 && dx < 100) { all++; if (s.sand(k)) sand++; }
                }
                assertTrue(all > 1000 >> 2 * level && (behind == WorldCoverSource.BUILT_UP ? sand > 0.9 * all : sand < 0.5 * all), "cover behind " + behind + ", level " + level + ": " + sand + " of " + all);
            }
        }
    }

    /** Lake Michigan's beaches went back to grass, as cleared land does. A pond's bare bank still does. */
    @Test
    void wideLakeHasABeachAndAPondHasNone() throws Exception {
        for (int wide : new int[] {6000, 400}) for (int level : new int[] {0, 2}) {
            IntBinaryOperator lake = (x, z) -> x > 0 && x < wide && Math.abs(z) < wide / 2 ? WorldCoverSource.WATER : x > -50 && x <= 0 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
            try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 43.05, -86.25, (x, z) -> x > 0 && x < wide && Math.abs(z) < wide / 2 ? 176 : 178, lake)) {
                pin(world.generator, true);
                Square s = square(world, -128, -64, 256, level);
                int all = 0, sand = 0;
                for (int k = 0; k < s.n * s.n; k++) {
                    int dx = s.x(k) - world.homeX;
                    if (s.wet(k) || dx > -14 || Math.abs(s.z(k) - world.homeZ) > 128) continue;
                    if (dx > -36) { all++; if (s.sand(k)) sand++; }
                    else if (dx < -64) assertTrue(!s.sand(k), "sand on grass at " + dx);
                }
                assertTrue(all > 1000 >> 2 * level && (wide > 1000 ? sand > 0.9 * all : sand == 0), "lake of " + wide + ", level " + level + ": " + sand + " of " + all);
            }
        }
    }

    /** How much of some columns is sand, by level, in a world with shore v2. */
    private static double sandShare(SyntheticWorld world, int level, int x0, int z0, int size, java.util.function.BiPredicate<Integer, Integer> where) {
        Square s = square(world, x0, z0, size, level);
        int all = 0, sand = 0;
        for (int k = 0; k < s.n * s.n; k++) {
            if (s.wet(k) || !where.test(s.x(k) - world.homeX, s.z(k) - world.homeZ)) continue;
            all++;
            if (s.sand(k)) sand++;
        }
        assertTrue(all > 0, "no such columns");
        return (double) sand / all;
    }

    private static SyntheticWorld byLake(DoubleBinaryOperator metres, IntBinaryOperator cover) throws Exception {
        SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 43.05, -86.25, metres, cover);
        pin(world.generator, true);
        return world;
    }

    /** The sea lies 370 blocks behind half of a lake's beach: in the margin of the coast's tiles there, but too far to be the beach's own. */
    @Test
    void lakeBeachDoesNotEndWhereATileSeesTheSea() throws Exception {
        try (SyntheticWorld world = byLake((x, z) -> x < 0 ? 30 : x > 420 && z > 0 ? -3 : 31.5,
                (x, z) -> x < 0 && x > -6000 || x > 420 && z > 0 ? WorldCoverSource.WATER : x >= 0 && x < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND)) {
            for (int level = 0; level <= 4; level++) for (int part = -2; part < 2; part++) {
                int from = part * 256;
                double share = sandShare(world, level, -128, from - 128, 512, (x, z) -> x > 14 && x < 36 && z >= from && z < from + 256);
                assertTrue(share > 0.9, "level " + level + ", from " + from + ": " + share);
            }
        }
    }

    /** A pit behind a wood, and bare fields on a bluff, lie as near a wide lake as its beach does. */
    @Test
    void bareGroundThatIsNotDownByTheLakeIsNoBeach() throws Exception {
        IntBinaryOperator pit = (x, z) -> x < 0 && x > -6000 ? WorldCoverSource.WATER : x >= 70 && x < 200 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
        IntBinaryOperator bluff = (x, z) -> x < 0 && x > -6000 ? WorldCoverSource.WATER : x >= 0 && x < 200 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld behind = byLake((x, z) -> x < 0 ? 176 : 178, pit); SyntheticWorld high = byLake((x, z) -> x < 0 ? 176 : Math.min(206, 176 + 2 + Math.max(0, x - 30)), bluff)) {
            for (int level = 0; level <= 4; level++) {
                assertEquals(0, sandShare(behind, level, -128, -128, 512, (x, z) -> x > 80 && x < 190), "a pit, level " + level);
                assertEquals(0, sandShare(high, level, -128, -128, 512, (x, z) -> x > 70 && x < 190), "a bluff, level " + level);
            }
            assertTrue(sandShare(high, 0, -128, -128, 512, (x, z) -> x > 2 && x < 24) > 0.8, "the beach below it");
        }
    }

    /** A pond in a pit of bare ground lies 160 blocks from a wide lake, beyond a wood: near wide water, but it is not wide itself. */
    @Test
    void pondBesideAWideLakeHasNoBeach() throws Exception {
        IntBinaryOperator cover = (x, z) -> x < 0 && x > -6000 || x >= 160 && x < 220 && Math.abs(z) < 60 ? WorldCoverSource.WATER
                : x >= 80 && x < 160 && Math.abs(z) < 120 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
        try (SyntheticWorld world = byLake((x, z) -> cover.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER ? 176 : 178, cover)) {
            for (int level = 0; level <= 4; level++) assertEquals(0, sandShare(world, level, -128, -128, 512, (x, z) -> x > 88 && x < 150 && Math.abs(z) < 50), "level " + level);
        }
    }

    /** A strip of land narrower than the water's samples lie apart, farther off than the water's near edge, parts a pond from a wide lake: the pond is not wide. */
    @Test
    void narrowStripFarOutPartsAPondFromTheLake() throws Exception {
        for (int pond = 240; pond < 272; pond += 8) {
            int end = pond;
            IntBinaryOperator cover = (x, z) -> x >= 0 && x < end && Math.abs(z) < 64 || x < -152 && x > -6000 || x >= end + 31 && x < 6000 ? WorldCoverSource.WATER
                    : x < 0 && Math.abs(z) < 120 && x >= -60 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
            try (SyntheticWorld world = byLake((x, z) -> cover.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER ? 176 : 178, cover)) {
                for (int level = 0; level <= 3; level++)
                    assertEquals(0, sandShare(world, level, -128, -128, 256, (x, z) -> x > -54 && x < -4 && Math.abs(z) < 50), "pond of " + end + ", level " + level);
            }
        }
    }

    /** Beyond an arm of a reservoir and its dry dam the river lies far lower. The level by the beach is the arm's. */
    @Test
    void riverBelowADamIsNotTheLakesLevel() throws Exception {
        DoubleBinaryOperator river = (x, z) -> x > 60 && x < 190 && z < -16 && z > -70 ? 1 : 0;
        IntBinaryOperator cover = (x, z) -> x < 0 && x > -6000 || x < 190 && x >= 0 && Math.abs(z) < 8 || river.applyAsDouble(x, z) > 0 ? WorldCoverSource.WATER
                : x >= 0 && x < 190 && z >= 8 && z < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = byLake((x, z) -> river.applyAsDouble(x, z) > 0 ? 150 : cover.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER ? 176 : 178, cover)) {
            var field = EarthGenerator.class.getDeclaredField("shoreV2");
            field.setAccessible(true);
            EarthShoreV2 coast = (EarthShoreV2) field.get(world.generator);
            assertEquals(SEA + 176, world.generator.waterLevelAt(0, world.homeX + 175, world.homeZ));
            assertTrue(world.generator.waterLevelAt(0, world.homeX + 175, world.homeZ - 40) < SEA + 160, "the river lies lower");
            for (int v = 1; v <= 4; v *= 2) for (int z = 20; z < 38; z++) for (int x = 166; x < 185; x++)
                assertTrue(coast.lakeBeach(world.homeX + x, world.homeZ + z, SEA + 178, v), "at " + x + " " + z + ", voxels of " + v);
        }
    }

    /** The survey has the floor of a valley that a reservoir fills, and a dam's foot beside a narrow arm of it: the water stands by the beach all the same. */
    @Test
    void drownedValleyAndAnArmByADamHaveBeaches() throws Exception {
        IntBinaryOperator lake = (x, z) -> x < 0 && x > -6000 ? WorldCoverSource.WATER : x >= 0 && x < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = byLake((x, z) -> x < 0 ? Math.max(120, 168 + x / 6 + 10 * Math.sin(x / 90) * Math.sin(z / 90)) : 177, lake)) {
            for (int level = 0; level <= 4; level++) {
                int surface = world.generator.waterLevelAt(level, world.homeX - 40, world.homeZ);
                assertTrue(surface >= SEA + 169, "the reservoir is filled, level " + level + ": " + (surface - SEA));
                double share = sandShare(world, level, -128, -128, 256, (x, z) -> x > 14 && x < 36);
                assertTrue(share > 0.9, "level " + level + ": " + share);
            }
        }
        IntBinaryOperator arm = (x, z) -> x < 0 && x > -6000 || x < 190 && x >= 0 && Math.abs(z) < 12 ? WorldCoverSource.WATER
                : x >= 0 && x < 190 && z >= 12 && z < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = byLake((x, z) -> arm.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER ? 176 : x > 0 && z < -22 ? 150 : 178, arm)) {
            for (int level = 0; level <= 2; level++) {
                double share = sandShare(world, level, 0, -128, 256, (x, z) -> x > 165 && x < 185 && z > 20 && z < 38);
                assertTrue(share > 0.8, "by the dam, level " + level + ": " + share);
            }
        }
    }

    /** Past the coast's own beaches, and short of as far as it looks, a lake's beach belongs to the lake. */
    @Test
    void lakeBeachGoesOnWhereTheCoastsEnd() throws Exception {
        try (SyntheticWorld world = byLake((x, z) -> x < 0 ? 30 : x > 320 ? -3 : 31.5,
                (x, z) -> x < 0 && x > -6000 || x > 320 ? WorldCoverSource.WATER : x >= 0 && x < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND)) {
            for (int level = 0; level <= 4; level++) {
                double share = sandShare(world, level, -128, -128, 256, (x, z) -> x > 14 && x < 36);
                assertTrue(share > 0.9, "level " + level + ": " + share);
            }
        }
    }

    /** The bare way to a lake ends at the edge of a refused file, which holds the lake: no beach for now, and it is noted. Another lake, behind a wood, is wide. */
    @Test
    void bareWayIntoARefusedFileIsNotedAndMadeAgain() throws Exception {
        double away = 0.0004;
        // Where the files meet just inside a cell of the water samples, so that no sample of the column's own cell lies in the refused one.
        double lat = 43.05;
        for (double at = lat; ; at += 1e-5) {
            EarthSettings settings = EarthSettings.at(at, -87 + away);
            double edge = io.earthplatform.geography.globe.GlobeProjection.of(settings.projection(), settings.metresPerBlock()).toBlock(new GeoPoint(at, -87))[0];
            double in = edge - EarthGenerator.WATER_CELL * Math.floor(edge / EarthGenerator.WATER_CELL);
            if (in > 6 && in < 24) { lat = at; break; }
        }
        double home = lat;
        IntBinaryOperator cover = (x, z) -> x < -40 && x > -6000 || x > 150 && x < 6000 ? WorldCoverSource.WATER : x < 60 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
        DoubleBinaryOperator metres = (x, z) -> cover.applyAsInt((int) x, (int) z) == WorldCoverSource.WATER ? 176 : 178;
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, home, -87 + away, metres, cover);
             SyntheticWorld next = new SyntheticWorld(EarthShorelineTest.biomes, home, -87 - away, metres, (x, z) -> WorldCoverSource.WATER)) {
            for (boolean floor : new boolean[] {false, true}) refused(world, next, "W090", (source, arrive) -> {
                EarthGenerator late = late(world, source, floor);
                long mark = late.lackMark();
                assertEquals(0, sandyBank(late, world), "no lake yet");
                assertTrue(late.lackedSince(mark) != null, "it is known to lack the file");
                // The rule itself says so, whatever else asks for the file.
                var coast = EarthGenerator.class.getDeclaredField("shoreV2");
                coast.setAccessible(true);
                long rule = late.lackMark();
                assertTrue(!((EarthShoreV2) coast.get(late)).lakeBeach(world.homeX + 4, world.homeZ, SEA + 178, 1));
                assertTrue(late.lackedSince(rule) != null, "the lake's rule knows it");
                arrive.call();
                whenThere(() -> sandyBank(late, world));
                mark = late.lackMark();
                int sand = sandyBank(late, world);
                assertTrue(sand > 40, "a beach once the file is there: " + sand);
                assertEquals(null, late.lackedSince(mark));
            });
        }
    }

    /** One bare way leads to the edge of a refused file. What is read for a column by it lies some blocks off: in that file, though the column does not. */
    @Test
    void bareWayIsNotedByThePixelsReadAndNotByTheColumns() throws Exception {
        double away = 0.0004, lat = 43.05;
        IntBinaryOperator cover = (x, z) -> x > 150 && x < 6000 ? WorldCoverSource.WATER : x < 60 && Math.abs(z) < 9 ? WorldCoverSource.BARE : WorldCoverSource.TREE_COVER;
        DoubleBinaryOperator metres = (x, z) -> x > 150 ? 176 : 178;
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, lat, -87 + away, metres, cover);
             SyntheticWorld next = new SyntheticWorld(EarthShorelineTest.biomes, lat, -87 - away, metres, (x, z) -> WorldCoverSource.WATER)) {
            refused(world, next, "W090", (source, arrive) -> {
                EarthGenerator late = late(world, source, true);
                var coast = EarthGenerator.class.getDeclaredField("shoreV2");
                coast.setAccessible(true);
                EarthShoreV2 shore = (EarthShoreV2) coast.get(late);
                var way = EarthShoreV2.class.getDeclaredMethod("runsToALake", int.class, int.class, int.class, int.class, double.class);
                way.setAccessible(true);
                int edge = (int) Math.floor(late.grid().toBlock(new GeoPoint(lat, -87))[0]), near = 0;
                for (int x = edge + 1; x < edge + 40; x++) for (int z = world.homeZ - 5; z <= world.homeZ + 5; z++) {
                    boolean reached = false, within = true;
                    for (int k = 0; k < 16; k++) for (int r = 8; r < 140; r += 8) {
                        int px = (int) Math.floor(x + Math.cos(Math.PI * k / 8) * r), pz = (int) Math.floor(z + Math.sin(Math.PI * k / 8) * r), code = late.cover(px, pz, 1);
                        if (code == WorldCoverSource.BARE) continue;
                        if (code == WorldCoverSource.NO_DATA) {
                            reached = true;
                            within &= late.grid().tryGeographic(px + 0.5, pz + 0.5).longitude() > -87;
                        }
                        break;
                    }
                    if (!reached) continue;
                    if (within) near++;
                    long mark = late.lackMark();
                    way.invoke(shore, x, z, SEA + 178, 1, 140.0);
                    assertTrue(late.lackedSince(mark) != null, "from " + (x - edge) + " blocks off the edge, row " + (z - world.homeZ));
                }
                assertTrue(near >= 4, "columns on this side whose pixels lie on the other: " + near);
            });
        }
    }

    private static int sandyBank(EarthGenerator earth, SyntheticWorld world) {
        int sand = 0;
        for (int dz = -24; dz < 24; dz++) if (earth.surface(world.homeX + 4, world.homeZ + dz, SEA + 178, DRY, 0).top().is(Blocks.SAND)) sand++;
        return sand;
    }

    /** By its width alone a river has beaches, whichever way it runs. */
    @Test
    void riversHaveBeachesByTheirWidthAlone() throws Exception {
        for (int wide : new int[] {800, 1300, 1700, 2400}) for (double turn : new double[] {0, 11, 22.5, 37, 45, 90}) {
            double c = Math.cos(Math.toRadians(turn)), s = Math.sin(Math.toRadians(turn));
            try (SyntheticWorld world = byLake((x, z) -> x * c + z * s < 0 && x * c + z * s > -wide ? 30 : 32, (x, z) -> {
                double in = x * c + z * s;
                return in < 0 && in > -wide ? WorldCoverSource.WATER : in >= 0 && in < 50 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
            })) {
                double share = sandShare(world, 1, -256, -256, 512, (x, z) -> x * c + z * s > 14 && x * c + z * s < 36);
                assertTrue(wide > 2000 ? share > 0.9 : share == 0, wide + " blocks wide, turned by " + turn + ": " + share);
            }
        }
    }

    /** Reynisfjara is black down to the water: a strip of pale sand ran along it. */
    @Test
    void lavaCoastHasNoPaleSand() throws Exception {
        for (int level : new int[] {0, 2}) try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 63.404, -19.045, EarthShoreV2Test::stepped, EarthShoreV2Test::sandy)) {
            pin(world.generator, true);
            Square s = square(world, -256, -128, 512, level);
            int dry = 0;
            for (int k = 0; k < s.n * s.n; k++) {
                if (s.wet(k)) continue;
                dry++;
                assertTrue(!s.sand(k), "pale sand at " + (s.x(k) - world.homeX) + " " + (s.z(k) - world.homeZ) + ", level " + level);
            }
            assertTrue(dry > 5000 >> 2 * level, "" + dry);
        }
    }

    /** Counts dry columns the tide never comes to: none raised to the sea's level, and none beach sand where v1 has other ground. */
    private static int low(DoubleBinaryOperator metres, IntBinaryOperator cover, int dx, int dz, int size, int level, DoubleBinaryOperator dry, int depth) throws Exception {
        try (SyntheticWorld v1 = world(metres, cover, false); SyntheticWorld v2 = world(metres, cover, true)) {
            Square a = square(v1, dx, dz, size, level), b = square(v2, dx, dz, size, level);
            int count = 0;
            for (int k = 0; k < a.n * a.n; k++) {
                int x = a.x(k) - v1.homeX, z = a.z(k) - v1.homeZ;
                if (dry.applyAsDouble(x, z) <= 0) continue;
                String at = "level " + level + " at " + x + " " + z;
                assertTrue(!b.wet(k), "flooded, " + at);
                assertEquals(SEA + depth, b.height[k], 1, at);
                // V1 floods some of a polder's marsh, where the water samples lie near it.
                if (!a.wet(k)) assertEquals(a.surface[k].top(), b.surface[k].top(), at);
                count++;
            }
            return count;
        }
    }

    /** Docks past the sea's samples stood blocks over the harbour, behind straight steps. */
    @Test
    void docksLieLevelWithTheHarbour() throws Exception {
        DoubleBinaryOperator metres = (x, z) -> x > 0 ? -3 : 6;
        // A town by the sea, and a dock running a long way in between two rows of the sea's samples. Its row is known once the world is.
        int[] row = {0};
        IntBinaryOperator cover = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA
                : x > 0 || Math.abs(z - row[0]) < 14 && x > -900 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld v1 = world(metres, cover, false); SyntheticWorld v2 = world(metres, cover, true)) {
            row[0] = -Math.floorMod(v1.homeZ, EarthDocks.SAMPLE);
            for (SyntheticWorld world : new SyntheticWorld[] {v1, v2}) world.generator.enableHydrologyV4();
            assertEquals(v1.homeZ, v2.homeZ);
            int[] out = new int[2];
            int raised = 0;
            for (int x = -800; x < 0; x += 7) for (int level : new int[] {0, 2}) {
                v1.generator.farGround(level, v1.homeX + x, v1.homeZ + row[0], out);
                if (out[1] > SEA) raised++;
                v2.generator.farGround(level, v2.homeX + x, v2.homeZ + row[0], out);
                assertEquals(SEA, out[1], "level " + level + ", " + -x + " blocks up the dock");
                assertTrue(out[0] < SEA);
            }
            assertTrue(raised > 40, "the drawn dock should stand over v1's sea: " + raised);
        }
    }

    /** Low ground by a dock rises to its water at the edge, falls from there a block for two, and behind a dike keeps its height. */
    @Test
    void lowGroundByADockHasNoWall() throws Exception {
        int[] row = {0};
        // North of the dock low ground runs on; south of it a dike lies 8 to 24 blocks away.
        DoubleBinaryOperator metres = (x, z) -> x > 0 ? -3 : Math.abs(z - row[0] - 30) < 8 ? 4 : -5;
        IntBinaryOperator cover = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA
                : x > 0 || Math.abs(z - row[0]) < 14 && x > -900 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = world(metres, cover, true)) {
            row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
            world.generator.enableHydrologyV4();
            int[] out = new int[2];
            int fell = 0;
            // Past the last samples of the sea, beside which all shallow ground rises to it.
            for (int x = -600; x < -400; x++) {
                int[] ground = new int[161];
                boolean[] wet = new boolean[161];
                for (int k = 0; k < 161; k++) {
                    world.generator.ground(world.homeX + x, world.homeZ + row[0] + k - 80, out);
                    ground[k] = out[0];
                    wet[k] = out[1] > out[0];
                    if (wet[k]) assertEquals(SEA, out[1], "at " + x + " " + (k - 80));
                }
                for (int k = 1; k < 160; k++) {
                    String at = "at " + x + " " + (k - 80);
                    if (wet[k]) {
                        assertTrue(wet[k - 1] || ground[k - 1] >= SEA, at);
                        assertTrue(wet[k + 1] || ground[k + 1] >= SEA, at);
                    } else if (!wet[k - 1] && k < 80) {
                        assertTrue(Math.abs(ground[k] - ground[k - 1]) <= 1, "from " + ground[k - 1] + " to " + ground[k] + ", " + at);
                        if (ground[k] != ground[k - 1]) fell++;
                    } else if (k > 80 + 46) assertEquals(SEA - 5, ground[k], 1, "behind the dike, " + at);
                }
            }
            assertTrue(fell > 200, "the ground should fall away from the quay: " + fell);
        }
    }

    /** A filtered network refuses the land cover for as long as it lasts: the ground is made without docks until the file comes. */
    @Test
    void whereTheLandCoverIsRefusedTheGroundIsMadeWithoutDocks() throws Exception {
        int[] row = {0};
        IntBinaryOperator cover = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA
                : x > 0 || Math.abs(z - row[0]) < 14 && x > -900 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = world((x, z) -> x > 0 ? -3 : 6, cover, true)) {
            row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
            var generator = world.generator;
            generator.enableHydrologyV4();
            AtomicBoolean refused = new AtomicBoolean(true);
            EarthDocks.World real = generator.dockWorld();
            var docks = EarthGenerator.class.getDeclaredField("docks");
            docks.setAccessible(true);
            docks.set(generator, new EarthDocks(new EarthDocks.World() {
                @Override public int cover(int x, int z) { return real.cover(x, z); }
                @Override public boolean sea(int sx, int sz) { return real.sea(sx, sz); }
                @Override public int level(int x, int z) { return real.level(x, z); }
                @Override public int ground(int x, int z) { return real.ground(x, z); }
                @Override public boolean beside(int x, int z) { return real.beside(x, z); }
                @Override public void known(int x0, int z0, int x1, int z1) { if (refused.get()) throw new RefusedDataException("refused"); }
            }));
            int x = world.homeX - 500, z = world.homeZ + row[0];
            int[] out = new int[2];
            long mark = generator.lackMark();
            generator.ground(x, z, out);
            assertTrue(out[1] > SEA, "the older rules place the water: " + out[1]);
            assertTrue(!generator.harbour(x, z));
            assertTrue(generator.lackedSince(mark) != null, "and the ground is known to lack the file");
            refused.set(false);
            generator.ground(x, z, out);
            assertEquals(SEA, out[1]);
            assertTrue(generator.harbour(x, z));
        }
    }

    /** What the land cover's absence said of a place, the cover itself and whether a shore is a beach, is forgotten once the file has come. */
    @Test
    void nothingReadFromARefusedMapIsKept(@TempDir Path save) throws Exception {
        IntBinaryOperator map = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 || Math.abs(z - 200) < 14 && x > -900 ? WorldCoverSource.WATER : x > -100 ? WorldCoverSource.BARE : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = world((x, z) -> x > 0 ? -3 : z > 100 ? 6 : 1.2, map, true)) {
            refused(world, (cover, arrive) -> {
                var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null, null, null,
                        save, false, CityEarthGenerator.Style.STREETS_V4);
                pin(city, true);
                city.enableHydrologyV4();
                int x = world.homeX - 50, z = world.homeZ;
                long mark = city.lackMark();
                assertEquals(WorldCoverSource.NO_DATA, whenThere(() -> city.cover(x, z, 1)));
                assertTrue(!whenThere(() -> city.mayHaveBare(x, z, 16)));
                assertTrue(city.lackedSince(mark) != null, "who asks hears that the file is lacking");
                int[] out = new int[2], there = new int[2];
                for (int at = -950; at < 60; at += 10) ground(city, world.homeX + at, z + 200, out);
                arrive.call();
                ground(city, x, z, out);
                assertEquals(WorldCoverSource.BARE, whenThere(() -> city.cover(x, z, 1)));
                assertTrue(whenThere(() -> city.mayHaveBare(x, z, 16)) && city.bare(x, z), "the beach is known once the file is there");
                // And the ground is what it is in a world that never lacked the file.
                world.generator.enableHydrologyV4();
                for (int across = 0; across <= 40; across += 10) for (int at = -950; at < 60; at += 10) {
                    ground(city, world.homeX + at, z + 180 + across, out);
                    ground(world.generator, world.homeX + at, z + 180 + across, there);
                    assertArrayEquals(there, out, "at " + at + " " + (180 + across));
                }
            });
        }
    }

    private interface Refused { void test(WorldCoverSource cover, java.util.concurrent.Callable<Void> arrive) throws Exception; }

    /** A world's land cover from a server that refuses it, until told that it does so no more. */
    private static void refused(SyntheticWorld world, Refused test) throws Exception { refused(world, null, "", test); }

    /** As above, but of two worlds' files side by side {@code next}'s alone are refused: those with {@code file} in their names. */
    private static void refused(SyntheticWorld world, SyntheticWorld next, String file, Refused test) throws Exception {
        AtomicBoolean refused = new AtomicBoolean(true);
        var gate = LocalServers.create();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            gate.createContext("/", exchange -> {
                try (exchange) {
                    boolean there = exchange.getRequestURI().getPath().contains(file);
                    if (there && refused.get()) { exchange.sendResponseHeaders(403, -1); return; }
                    var ask = java.net.http.HttpRequest.newBuilder((there && next != null ? next : world).coverBase.resolve(exchange.getRequestURI().getPath().substring(1)));
                    String range = exchange.getRequestHeaders().getFirst("Range");
                    if (range != null) ask.header("Range", range);
                    var answer = client.send(ask.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                    answer.headers().firstValue("Content-Range").ifPresent(value -> exchange.getResponseHeaders().set("Content-Range", value));
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length == 0 ? -1 : answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            gate.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            gate.start();
            var base = java.net.URI.create("http://127.0.0.1:" + gate.getAddress().getPort() + "/");
            try (WorldCoverSource cover = new WorldCoverSource(base, null, true, 64, 8, java.time.Duration.ofSeconds(10))) {
                test.test(cover, () -> {
                    refused.set(false);
                    var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                    forget.setAccessible(true);
                    forget.invoke(cover);
                    int before = cover.arrivalCounter().getAsInt();
                    for (int wait = 0; wait < 1000 && cover.arrivalCounter().getAsInt() == before; wait++) {
                        cover.askRefused();
                        Thread.sleep(10);
                    }
                    return null;
                });
            }
        } finally { gate.stop(0); }
    }

    /** A quay looks over 1300 blocks of water at a bank in the next file. While that is refused the water seems open, and the quay a beach. */
    @Test
    void whatLooksOpenForWantOfAFileIsNotedAndMadeAgain() throws Exception {
        double away = 0.0145;
        IntBinaryOperator harbour = (x, z) -> x >= 0 && Math.abs(z) < 700 ? WorldCoverSource.WATER : x < 0 && x > -36 && Math.abs(z) < 34 ? WorldCoverSource.BARE : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, 37.5, -75 - away, (x, z) -> x >= 0 && x < 1300 && Math.abs(z) < 700 ? -3 : 1.5, harbour);
             SyntheticWorld next = new SyntheticWorld(EarthShorelineTest.biomes, 37.5, -75 + away, (x, z) -> 1.5, (x, z) -> WorldCoverSource.BUILT_UP)) {
            // Each with a server of its own, or the second would find the file there.
            for (boolean floor : new boolean[] {false, true}) refused(world, next, "W075", (cover, arrive) -> lateQuay(late(world, cover, floor), world, arrive));
        }
    }

    /** A world like new ones, whose land cover may come late: with docks, and on the sea's floor or without it. */
    private static EarthGenerator late(SyntheticWorld world, WorldCoverSource cover, boolean floor) throws Exception {
        EarthGenerator late = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null);
        pin(late, true);
        late.enableHydrologyV4();
        if (floor) late.enableSeaFloor();
        return late;
    }

    private static void lateQuay(EarthGenerator late, SyntheticWorld world, java.util.concurrent.Callable<Void> arrive) throws Exception {
        int x = world.homeX - 4, z = world.homeZ;
        assertTrue(late.seaward(x, z, 2048) >= 3, "open while the far bank is refused");
        for (int ask = 0; ask < 2; ask++) {
            long mark = late.lackMark();
            assertTrue(sandyQuay(late, world) > 20, "it passes for a beach");
            assertTrue(late.lackedSince(mark) != null, "asked " + ask + " times before, it is known to lack the file");
            mark = late.lackMark();
            late.openWater(x, z);
            assertTrue(late.lackedSince(mark) != null);
        }
        arrive.call();
        // At once, before any column has found that the file is there.
        whenThere(() -> late.seaward(x, z, 2048));
        assertEquals(0, late.seaward(x, z, 2048), "shut in as soon as the file is there");
        whenThere(() -> sandyQuay(late, world));
        long mark = late.lackMark();
        assertEquals(0, sandyQuay(late, world), "a quay once the file is there");
        assertEquals(null, late.lackedSince(mark));
    }

    private static int sandyQuay(EarthGenerator earth, SyntheticWorld world) {
        int sand = 0;
        for (int dz = -24; dz < 24; dz++) if (earth.surface(world.homeX - 10, world.homeZ + dz, SEA + 1, DRY, 0).top().is(Blocks.SAND)) sand++;
        return sand;
    }

    /** Low dry land told as the sea while its map was refused is land to the very first that asks once the map is there, on the same thread. */
    @Test
    void lowLandIsNoSeaOnceTheMapIsThere() throws Exception {
        IntBinaryOperator map = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = world((x, z) -> x > 0 || x < -200 ? -3 : 3, map, true)) {
            world.generator.enableHydrologyV4();
            refused(world, (cover, arrive) -> {
                EarthGenerator late = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null);
                pin(late, true);
                late.enableHydrologyV4();
                int x = world.homeX - 700, z = world.homeZ;
                int[] out = new int[2], there = new int[2];
                ground(late, x, z, out);
                assertEquals(SEA, out[1], "nothing tells it from the sea yet");
                arrive.call();
                ground(late, x, z, out);
                ground(world.generator, x, z, there);
                assertEquals(DRY, there[1]);
                assertArrayEquals(there, out);
            });
        }
    }

    /** A survey of water begun while its map was refused, and done once it is there, is neither kept nor given to who asked since. */
    @Test
    void whatWasBegunWithoutTheMapIsNotKept() throws Exception {
        IntBinaryOperator map = (x, z) -> WorldCoverSource.BUILT_UP;
        try (SyntheticWorld world = world((x, z) -> 6, map, true)) {
            refused(world, (cover, arrive) -> {
                EarthGenerator late = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, cover, null, null);
                pin(late, true);
                late.enableHydrologyV4();
                // A cell with the edge of an elevation tile in its middle, whose second tile the server keeps back.
                int cx = Math.floorDiv(world.homeX, EarthGenerator.WATER_CELL), cz = Math.floorDiv(world.homeZ, EarthGenerator.WATER_CELL);
                while (tile(late, cx, cz, 0.25) == tile(late, cx, cz, 0.75)) cx++;
                String held = "12/" + tile(late, cx, cz, 0.75) + "/";
                CountDownLatch asked = new CountDownLatch(1), go = new CountDownLatch(1);
                world.terrariumGate = key -> {
                    if (!key.startsWith(held)) return true;
                    asked.countDown();
                    try { return go.await(20, TimeUnit.SECONDS); }
                    catch (InterruptedException stopped) { return false; }
                };
                var cell = EarthGenerator.class.getDeclaredMethod("survey", int.class, int.class);
                cell.setAccessible(true);
                int x = cx, z = cz;
                java.util.concurrent.Callable<Object> ask = () -> cell.invoke(late, x, z);
                ExecutorService workers = Executors.newFixedThreadPool(2);
                try {
                    Future<Object> early = workers.submit(ask);
                    assertTrue(asked.await(10, TimeUnit.SECONDS));
                    arrive.call();
                    late.freshCover();
                    Future<Object> since = workers.submit(ask);
                    Thread.sleep(200);
                    assertTrue(!early.isDone() && !since.isDone());
                    go.countDown();
                    assertTrue(sea(early.get(20, TimeUnit.SECONDS)), "it was begun without the map");
                    assertTrue(!sea(since.get(20, TimeUnit.SECONDS)), "who asked since is given no sea");
                    assertTrue(!sea(ask.call()), "nor is any kept");
                } finally { go.countDown(); workers.shutdownNow(); }
            });
        }
    }

    /** The column of elevation tiles, at the zoom water cells read, a part of the way across a cell. */
    private static int tile(EarthGenerator earth, int cx, int cz, double part) {
        GeoPoint at = earth.grid().tryGeographic((cx + part) * EarthGenerator.WATER_CELL, (cz + 0.5) * EarthGenerator.WATER_CELL);
        return (int) Math.floor((at.longitude() + 180) / 360 * (1 << 12));
    }

    /** Whether any of a survey's samples is taken for the open sea, having no land cover. */
    private static boolean sea(Object survey) throws Exception {
        var kind = survey.getClass().getDeclaredMethod("kind");
        kind.setAccessible(true);
        var open = EarthGenerator.class.getDeclaredField("OPEN");
        open.setAccessible(true);
        for (byte sample : (byte[]) kind.invoke(survey)) if (sample == open.getByte(null)) return true;
        return false;
    }

    /** What was begun before a cache was cleared is not kept in it. */
    @Test
    void cachesKeepNothingBegunBeforeTheyWereCleared() throws Exception {
        try (SyntheticWorld world = world((x, z) -> 6, (x, z) -> WorldCoverSource.BUILT_UP, true)) {
            var age = EarthGenerator.class.getDeclaredMethod("age");
            age.setAccessible(true);
            var keptAge = EarthGenerator.class.getDeclaredField("age");
            keptAge.setAccessible(true);
            var now = keptAge.get(world.generator).getClass().getDeclaredField("now");
            now.setAccessible(true);
            int made = (int) age.invoke(world.generator);
            world.generator.crests.put(1, true, made);
            now.setInt(keptAge.get(world.generator), made + 2);
            world.generator.crests.clear();
            world.generator.crests.put(1, true, made);
            world.generator.openSea.putOrReplace(1, true, made);
            assertEquals(null, world.generator.crests.get(1));
            assertEquals(null, world.generator.openSea.get(1));
            world.generator.crests.put(1, false, (int) age.invoke(world.generator));
            assertEquals(false, world.generator.crests.get(1));
        }
    }

    private static void ground(EarthGenerator earth, int x, int z, int[] out) throws InterruptedException {
        whenThere(() -> { earth.ground(x, z, out); return null; });
    }

    /** An answer that may have to wait for its data. */
    private static <T> T whenThere(java.util.function.Supplier<T> asked) throws InterruptedException {
        for (int wait = 0; ; wait++) try { return asked.get(); }
        catch (MissingTerrainException missing) {
            if (wait > 1000) throw missing;
            Thread.sleep(10);
        }
    }

    /** Along a town's quays, sand needs a beach on the map. */
    @Test
    void townShoresGetNoStripOfSand() throws Exception {
        DoubleBinaryOperator metres = (x, z) -> x > 0 ? -3 : 1.2;
        IntBinaryOperator wild = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        IntBinaryOperator town = (x, z) -> x < -30 ? WorldCoverSource.BUILT_UP : wild.applyAsInt(x, z);
        try (SyntheticWorld open = world(metres, wild, true); SyntheticWorld built = world(metres, town, true)) {
            int sand = 0;
            Square a = square(open, -128, -128, 256, 0), b = square(built, -128, -128, 256, 0);
            for (int k = 0; k < a.n * a.n; k++) {
                // The town's own ground, farther in, is made by other rules.
                if (a.x(k) - open.homeX < -20) continue;
                if (a.sand(k)) sand++;
                assertTrue(!b.sand(k), "sand by a quay at " + (b.x(k) - built.homeX));
            }
            assertTrue(sand > 300, "an open coast has its strip: " + sand);
        }
    }

    @Test
    void shoreOfALandlockedLakeStaysUnderTheSea() throws Exception {
        for (int depth : new int[] {-8, -3}) landlocked(depth);
    }

    /** A lake under the sea's level with a bare shore, in a basin with the sea 1500 blocks east of its middle. */
    private static void landlocked(int depth) throws Exception {
        DoubleBinaryOperator metres = (x, z) -> Math.hypot(x, z) < 1000 ? depth : x > 1500 ? -5 : 6;
        IntBinaryOperator cover = (x, z) -> x > 1500 ? x > 2500 ? WorldCoverSource.NO_DATA : WorldCoverSource.WATER
                : Math.hypot(x, z) < 500 ? WorldCoverSource.WATER : Math.hypot(x, z) < 1000 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        DoubleBinaryOperator shore = (x, z) -> Math.min(Math.hypot(x, z) - 540, 960 - Math.hypot(x, z));
        assertTrue(low(metres, cover, 512, -256, 512, 0, shore, depth) > 100_000);
        assertTrue(low(metres, cover, -1024, -1024, 2048, 4, shore, depth) > 5_000);
    }

    @Test
    void polderBehindADikeStaysLow() throws Exception {
        // A slanting coast: 40 blocks of beach, a grass dike 40 across, and a polder four metres under the sea, marsh first and then bare.
        DoubleBinaryOperator in = (x, z) -> (0.4 * z - x) / Math.hypot(1, 0.4);
        DoubleBinaryOperator metres = (x, z) -> { double d = in.applyAsDouble(x, z); return d < 0 ? -5 : d < 40 ? 1 : d < 80 ? 8 : -4; };
        IntBinaryOperator cover = (x, z) -> {
            double d = in.applyAsDouble(x, z);
            return d < -900 ? WorldCoverSource.NO_DATA : d < 0 ? WorldCoverSource.WATER : d < 40 ? WorldCoverSource.BARE
                    : d < 80 ? WorldCoverSource.GRASSLAND : d < 450 ? WorldCoverSource.WETLAND : WorldCoverSource.BARE;
        };
        DoubleBinaryOperator polder = (x, z) -> in.applyAsDouble(x, z) - 130;
        assertTrue(low(metres, cover, -512, -256, 512, 0, polder, -4) > 80_000);
        assertTrue(low(metres, cover, -1920, -1024, 2048, 3, polder, -4) > 30_000);
        assertTrue(low(metres, cover, -1920, -1024, 2048, 4, polder, -4) > 8_000);
    }

    /** Blocks across the drawn dikes, which stand end to end along one coast, and the length of each. */
    private static final int[] DIKES = {12, 16, 20, 25};
    private static final int DIKE_LENGTH = 512;

    /**
     * Asserts that shore v2 raises nothing of a bare polder four metres under the sea, from two blocks behind its dike on.
     * Sea, 40 blocks of beach and a grass dike lie east of it.
     *
     * @param water blocks of water at the dike's inner foot; its bank, which v1 raises to it too, is not counted
     */
    private static void staysLow(double lat, double slope, int water, int... levels) throws Exception {
        DoubleBinaryOperator in = (x, z) -> (slope * z - x) / Math.hypot(1, slope);
        java.util.function.DoubleToIntFunction dike = z -> DIKES[Math.clamp((int) Math.floor(z / DIKE_LENGTH) + 2, 0, 3)];
        DoubleBinaryOperator metres = (x, z) -> { double d = in.applyAsDouble(x, z); return d < 0 ? -5 : d < 40 ? 1 : d < 40 + dike.applyAsInt(z) ? 8 : -4; };
        IntBinaryOperator cover = (x, z) -> {
            double d = in.applyAsDouble(x, z);
            int inner = 40 + dike.applyAsInt(z);
            return d < -900 ? WorldCoverSource.NO_DATA : d < 0 ? WorldCoverSource.WATER : d < 40 ? WorldCoverSource.BARE : d < inner ? WorldCoverSource.GRASSLAND
                    : d < inner + water ? Math.abs(z) < 3000 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND : WorldCoverSource.BARE;
        };
        try (SyntheticWorld world = farNorth(lat, metres, cover)) {
            EarthGenerator earth = world.generator, v1 = new EarthGenerator(1234L, EarthShorelineTest.biomes, earth.settings(), world.tiles, world.cover, null, null);
            pin(earth, true);
            pin(v1, false);
            int[] out = new int[2];
            for (int band = 0; band < 4; band++) for (int level : levels) {
                int voxel = 1 << level, step = Math.max(2, voxel), all = 0, high = 0, middle = (band - 2) * DIKE_LENGTH + DIKE_LENGTH / 2;
                int half = level == 0 ? 64 : DIKE_LENGTH / 2, east = (int) (slope * middle) - 40 - water;
                for (int dz = middle - half + voxel / 2; dz < middle + half; dz += step) for (int dx = east - (level == 0 ? 160 : 1024) + voxel / 2; dx < east + half; dx += step) {
                    if (in.applyAsDouble(dx, dz) < 42 + DIKES[band] + (water > 0 ? water + 10 : 0)) continue;
                    // At its foot the survey blends the dike's height in.
                    double survey = earth.shoreElevation(voxel).metres(world.homeX + dx + 0.5, world.homeZ + dz + 0.5);
                    if (survey > -3) continue;
                    earth.farGround(level, world.homeX + dx, world.homeZ + dz, out);
                    all++;
                    if (out[0] <= SEA + survey + 1.5) continue;
                    // Not where v1 has it as high: beside water it raises a few columns too.
                    int now = out[0];
                    v1.farGround(level, world.homeX + dx, world.homeZ + dz, out);
                    if (now > out[0]) high++;
                }
                String at = DIKES[band] + " blocks of dike at " + lat + " north, slope " + slope + ", water " + water + ", voxel " + voxel;
                assertTrue(all >= 50, at + ": polder " + all);
                assertEquals(0, high, at + ": raised, of " + all);
            }
        }
    }

    @Test
    void narrowDikesKeepTheirPoldersLow() throws Exception {
        for (double lat : new double[] {31, 36.2, 52.5}) for (double slope : new double[] {0, 0.15, 0.4}) staysLow(lat, slope, 0, 0, 3, 4, 5, 6);
    }

    @Test
    void waterBehindADikeIsNoSea() throws Exception {
        // A canal, and a lake as wide as a bay.
        for (int water : new int[] {60, 900}) staysLow(52.5, 0.15, water, 0, 3, 4, 5, 6);
    }

    @Test
    void groundIsTheSameWhateverWasAskedBefore() throws Exception {
        // A lake that a channel joins to the sea so far off that v1's search finds it only from the lake's far end.
        DoubleBinaryOperator metres = (x, z) -> x < 200 ? -4 : x > 9500 ? -5 : -3;
        IntBinaryOperator cover = (x, z) -> x > 11000 ? WorldCoverSource.NO_DATA : x > 9500 || x > 200 && x < 8600 && Math.abs(z) < 1000 || x >= 8600 && Math.abs(z - 40) < 70 ? WorldCoverSource.WATER
                : x <= 200 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = world(metres, cover, true)) {
            EarthSettings settings = EarthSettings.at(36.2, -75.8);
            EarthGenerator warm = again(world, settings);
            EarthShoreV2 first = new EarthShoreV2(again(world, settings)), later = new EarthShoreV2(warm);
            double[] out = new double[1];
            for (int dx = 8000; dx > 0; dx -= 1024) { warm.joinsOpenSea(world.homeX + dx, world.homeZ - 96); later.lift(world.homeX + dx, world.homeZ - 96, -3, 1, 0, out); }
            for (int voxel = 64; voxel >= 1; voxel /= 2) for (int dx = -600; dx < 200; dx += 80) for (int dz = -200; dz <= 200; dz += 80) {
                double lift = first.lift(world.homeX + dx, world.homeZ + dz, -4, voxel, 0, out);
                assertEquals(lift, later.lift(world.homeX + dx, world.homeZ + dz, -4, voxel, 0, out), "voxel " + voxel + " at " + dx + " " + dz);
                assertEquals(-4, lift, "raised beside a lake, voxel " + voxel + " at " + dx + " " + dz);
            }
        }
    }

    @Test
    void theTidesWayIsWorkedOutOnceAndOnlyForLowGround() throws Exception {
        IntBinaryOperator bare = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld world = world((x, z) -> x > 0 ? -5 : -2, bare, true)) {
            EarthShoreV2 shore = new EarthShoreV2(world.generator);
            for (int dx = -2000; dx < 0; dx += 50) for (int voxel : new int[] {1, 16}) shore.lift(world.homeX + dx, world.homeZ, 2, voxel, 0, new double[1]);
            assertEquals(0, shore.tide().made.get(), "tiles for ground two metres over the sea");
            List<Future<Double>> asked = new ArrayList<>();
            java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(8);
            try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
                for (int t = 0; t < 8; t++) asked.add(pool.submit(() -> { start.await(); return shore.lift(world.homeX - 700, world.homeZ, -2, 1, 0, new double[1]); }));
                for (Future<Double> one : asked) assertEquals(1, one.get());
            }
            assertEquals(1, shore.tide().made.get());
        }
    }

    /** A drawn coast far from home, where a block is a fraction of a metre. */
    private static SyntheticWorld farNorth(double lat, DoubleBinaryOperator metres, IntBinaryOperator cover) throws Exception {
        return new SyntheticWorld(EarthShorelineTest.biomes, lat, 20.2, metres, cover);
    }

    /** Land cover or metres by the land cover's pixels: rows from the north pole, columns from 180 west. */
    private interface Drawn { double at(int row, int column); }
    private static final int PER = WorldCoverSource.PIXELS_PER_DEGREE;
    private static int row(double lat) { return (int) Math.floor((90 - lat) * PER); }
    private static int column(double lon) { return (int) Math.floor((lon + 180) * PER); }

    private static DoubleBinaryOperator onPixels(double lat, double lon, Drawn drawn) {
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(lat, lon).metresPerBlock());
        int homeX = (int) Math.floor(grid.blockX(new GeoPoint(lat, lon))), homeZ = (int) Math.floor(grid.blockZ(new GeoPoint(lat, lon)));
        return (x, z) -> {
            GeoPoint at = grid.geographic(homeX + x + 0.5, homeZ + z + 0.5);
            return drawn.at(row(at.latitude()), column(at.longitude()));
        };
    }

    @Test
    void tideRunsOnWhereOneChartSeesTheSeaAndTheNextDoesNot() throws Exception {
        // A sound 3 km wide with sand three metres under the sea along it. It is open to the ocean 160 km south of here,
        // where the drawn file ends, and shut by a causeway in the north. Four charts meet in the middle of it.
        double lat = 90 - 110 * 4096.0 / PER, lon = 586 * 4096.0 / PER - 180;
        int middle = column(lon + 1e-7), causeway = row(lat) - 1200;
        Drawn metres = (row, column) -> Math.abs(column - middle) > 400 ? 9 : row < causeway && row > causeway - 6 ? 5 : Math.abs(column - middle) < 256 ? -6 : -3;
        Drawn cover = (row, column) -> Math.abs(column - middle) > 400 ? WorldCoverSource.GRASSLAND : row < causeway && row > causeway - 6 ? WorldCoverSource.BUILT_UP
                : Math.abs(column - middle) < 256 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        DoubleBinaryOperator codes = onPixels(lat, lon, cover);
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, lat, lon, onPixels(lat, lon, metres), (x, z) -> (int) codes.applyAsDouble(x, z))) {
            EarthGenerator earth = world.generator;
            pin(earth, true);
            EarthTide tide = new EarthTide(earth, world.cover);
            int border = row(lat - 1e-7), reached = 0, dry = 0;
            // Every pixel against the next ones east and south: the tide slackens by a step of SLACK at most.
            for (int row = border - 400; row < border + 500; row++) for (int column = middle - 300; column < middle + 300; column++) {
                double here = tideAt(tide, row, column);
                if (here == 1) reached++; else if (here == 0) dry++;
                assertEquals(here, tideAt(tide, row, column + 1), 1.01 / EarthTide.SLACK, "row " + (row - border) + " column " + (column - middle) + " and the next east");
                assertEquals(here, tideAt(tide, row + 1, column), 1.01 / EarthTide.SLACK, "row " + (row - border) + " column " + (column - middle) + " and the next south");
            }
            assertTrue(reached > 60_000 && dry > 60_000, "the way should be found from one side of the border alone: " + reached + " reached, " + dry + " not");
            // The same in blocks, down the sand on both sides and along rows over both borders.
            int[] out = new int[2];
            for (int level : new int[] {0, 3, 5}) {
                int voxel = 1 << level, high = Integer.MIN_VALUE, low = Integer.MAX_VALUE;
                for (int dx : new int[] {-1750, 1750}) for (int dz = -4000 + voxel / 2, before = 0; dz < 1000; dz += voxel, before = out[0]) {
                    earth.farGround(level, world.homeX + dx, world.homeZ + dz, out);
                    if (dz > -4000 + voxel) assertTrue(Math.abs(out[0] - before) <= 1, "a wall of " + (out[0] - before) + " at " + dx + " " + dz + ", voxel " + voxel);
                    high = Math.max(high, out[0]);
                    low = Math.min(low, out[0]);
                }
                assertTrue(high >= SEA - 1 && low <= SEA - 3, "sand from " + low + " to " + high + ", voxel " + voxel);
            }
        }
    }

    private static double tideAt(EarthTide tide, int row, int column) { return tide.at(90 - (row + 0.5) / PER, (column + 0.5) / PER - 180); }

    private interface Gate { void pass(int row, int column); }

    /** A bay, as pixels from its north-west corner. */
    private static final double BAY_NORTH = 52.6, BAY_WEST = 19;
    private static final int BAY_TOP = row(BAY_NORTH) / 32 * 32, BAY_LEFT = column(BAY_WEST) / 32 * 32, BAY = 150 * 32;

    /**
     * A bay of 150 by 150 squares. Just south of it lies the ocean, behind a dike too thin for the coarse maps; the one way
     * out, if {@code open}, leaves by the far corner and runs down the east side. A search looks at all the bay before it
     * finds it. A lake with no way out lies west of it.
     */
    private static SyntheticWorld bay(boolean open) throws Exception { return bay(open, (row, column) -> { }); }

    /** The same, with {@code gate} told of each pixel before it is served. */
    private static SyntheticWorld bay(boolean open, Gate gate) throws Exception {
        DoubleBinaryOperator codes = onPixels(BAY_NORTH, BAY_WEST, (row, column) -> {
            gate.pass(row, column);
            int j = row - BAY_TOP, i = column - BAY_LEFT;
            if (j > BAY + 64) return WorldCoverSource.NO_DATA;
            if (j >= BAY + 2 && j < BAY + 5 && i < BAY + 40) return WorldCoverSource.GRASSLAND;
            boolean bay = i >= 0 && i < BAY && j >= 0, lake = i >= -2000 && i < -100 && j >= 0;
            boolean out = open && (i >= BAY && i < BAY + 320 && j >= 0 && j < 64 || i >= BAY + 256 && i < BAY + 320 && j >= 0);
            return bay || lake || out ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        });
        SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, BAY_NORTH, BAY_WEST, (x, z) -> -3, (x, z) -> (int) codes.applyAsDouble(x, z));
        pin(world.generator, true);
        return world;
    }

    @Test
    void aLongWayToTheSeaIsFoundFromEverywhere() throws Exception {
        try (SyntheticWorld world = bay(true)) {
            for (int[] at : new int[][] {{BAY - 40, 300}, {BAY - 40, BAY - 100}, {2000, 2000}, {100, BAY - 100}, {30, BAY + 200}})
                assertEquals(1, tideAt(new EarthTide(world.generator, world.cover), BAY_TOP + at[0], BAY_LEFT + at[1]), "asked first, at row " + at[0] + ", column " + at[1]);
            EarthTide tide = new EarthTide(world.generator, world.cover);
            for (int j = 20; j < BAY; j += 300) for (int i = 20; i < BAY; i += 300) assertEquals(1, tideAt(tide, BAY_TOP + j, BAY_LEFT + i), "row " + j + ", column " + i);
        }
    }

    @Test
    void tideIsTheSameWhicheverSearchEndsFirst() throws Exception {
        List<int[]> places = new ArrayList<>();
        for (int j = 40; j < BAY + 300; j += 700) for (int i = -1900; i < BAY + 400; i += 350) places.add(new int[] {j, i});
        for (boolean open : new boolean[] {true, false}) try (SyntheticWorld world = bay(open)) {
            double[] alone = new double[places.size()];
            EarthTide first = new EarthTide(world.generator, world.cover);
            for (int k = 0; k < alone.length; k++) alone[k] = tideAt(first, BAY_TOP + places.get(k)[0], BAY_LEFT + places.get(k)[1]);
            int inBay = 0, inLake = 0;
            for (int k = 0; k < alone.length; k++) {
                int[] at = places.get(k);
                // Clear of the ocean, whose tide runs over the thin dike's ends and no farther than its reach.
                if (at[0] > BAY - 300) continue;
                if (at[1] >= 0 && at[1] < BAY) { inBay++; assertEquals(open ? 1 : 0, alone[k], "bay, row " + at[0] + ", column " + at[1]); }
                if (at[1] < -300) { inLake++; assertEquals(0, alone[k], "lake, row " + at[0] + ", column " + at[1]); }
            }
            assertTrue(inBay > 50 && inLake > 20, inBay + " and " + inLake);
            for (int seed = 0; seed < 4; seed++) {
                EarthTide tide = new EarthTide(world.generator, world.cover);
                List<Integer> order = new ArrayList<>();
                for (int k = 0; k < alone.length; k++) order.add(k);
                Collections.shuffle(order, new Random(seed));
                List<Future<Void>> asked = new ArrayList<>();
                try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
                    for (int k : order) asked.add(pool.submit(() -> {
                        int[] at = places.get(k);
                        assertEquals(alone[k], tideAt(tide, BAY_TOP + at[0], BAY_LEFT + at[1]), "row " + at[0] + ", column " + at[1]);
                        return null;
                    }));
                    for (Future<Void> one : asked) one.get();
                }
            }
        }
    }

    @Test
    void aTileKeepsItsChartsWhenMemoryIsShort() throws Exception {
        // Open water where four charts meet.
        double lat = 90 - 110 * 4096.0 / PER, lon = 586 * 4096.0 / PER - 180;
        MemoryPressureTestBridge.reset();
        try (SyntheticWorld world = new SyntheticWorld(EarthShorelineTest.biomes, lat, lon, (x, z) -> -5, (x, z) -> Math.max(Math.abs(x), Math.abs(z)) < 16_000 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA)) {
            pin(world.generator, true);
            EarthTide tide = new EarthTide(world.generator, world.cover);
            MemoryPressureTestBridge.triggerHigh();
            assertEquals(2, MemoryPressure.scaled(8), "charts kept while memory is short");
            assertEquals(1, tideAt(tide, row(lat) + 2, column(lon) + 2));
            assertEquals(1, tide.made.get());
            assertEquals(4, tide.drawn.get(), "charts drawn for one tile that touches four");
        } finally {
            MemoryPressureTestBridge.reset();
        }
    }

    @Test
    void missingWaterFailsOnlyWhoeverSearchesIt() throws Exception {
        // Two tiles that lie in one chart alone: the search from the bay needs a part of the map that is held up and then fails, the ocean does not.
        int top = BAY_TOP + 3600, bottom = BAY_TOP + 4600;
        AtomicBoolean down = new AtomicBoolean();
        CountDownLatch searched = new CountDownLatch(1), waits = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (SyntheticWorld world = bay(true, (row, column) -> {
            if (!down.get() || row < top || row >= bottom || column < BAY_LEFT || column >= BAY_LEFT + BAY) return;
            searched.countDown();
            try { waits.await(8, TimeUnit.SECONDS); }
            catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            throw new IllegalStateException("host down");
        })) {
            int[] bay = {BAY_TOP + 2300, BAY_LEFT + 300}, ocean = {BAY_TOP + 5440, BAY_LEFT + 300};
            // The ocean's own part of the map comes in first, so that nothing but the search can hold it up.
            assertEquals(1, tideAt(new EarthTide(world.generator, world.cover), ocean[0], ocean[1]));
            EarthTide tide = new EarthTide(world.generator, world.cover);
            down.set(true);
            Future<Double> searches = pool.submit(() -> tideAt(tide, bay[0], bay[1]));
            assertTrue(searched.await(30, TimeUnit.SECONDS), "the search should come to the missing part");
            AtomicBoolean waited = new AtomicBoolean();
            Future<Double> other = pool.submit(() -> {
                DataWaits.watch(waiting -> { if (waiting) { waited.set(true); waits.countDown(); } });
                try { return tideAt(tide, ocean[0], ocean[1]); }
                finally { DataWaits.watch(null); }
            });
            assertEquals(1, other.get(60, TimeUnit.SECONDS), "the unmapped ocean");
            assertTrue(waited.get(), "it should have waited for the other's search");
            assertInstanceOf(MissingTerrainException.class, assertThrows(ExecutionException.class, () -> searches.get(60, TimeUnit.SECONDS)).getCause());
            // As long as it is missing, all who ask for the bay are told so, however many wait for each other.
            List<Future<Double>> asked = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                int column = bay[1] + i * EarthTide.TILE;
                asked.add(pool.submit(() -> tideAt(tide, bay[0], column)));
            }
            for (Future<Double> one : asked)
                assertInstanceOf(MissingTerrainException.class, assertThrows(ExecutionException.class, () -> one.get(60, TimeUnit.SECONDS)).getCause());
            down.set(false);
            for (int tries = 0; ; tries++) {
                try { assertEquals(1, tideAt(tide, bay[0], bay[1])); break; }
                catch (MissingTerrainException waiting) {
                    if (tries > 200) throw waiting;
                    Thread.sleep(100);
                }
            }
        } finally {
            waits.countDown();
            pool.shutdownNow();
        }
    }

    /**
     * The landing search asks on virtual threads, and the downloads they wait for run on virtual threads too. With all but
     * two of their carriers taken, as on a small server, it must still come to an end.
     */
    @Test
    void landingSearchEndsOnTwoCarriers() throws Exception {
        // An island of low sand; the unmapped ocean begins 16 km off, several files of the map away.
        DoubleBinaryOperator metres = (x, z) -> Math.hypot(x, z) < 300 ? 5 : Math.hypot(x, z) < 900 ? -2 : -20;
        IntBinaryOperator cover = (x, z) -> Math.hypot(x, z) < 900 ? WorldCoverSource.BARE : Math.max(Math.abs(x), Math.abs(z)) < 16_000 ? WorldCoverSource.WATER : WorldCoverSource.NO_DATA;
        int carriers = Integer.getInteger("jdk.virtualThreadScheduler.parallelism", Runtime.getRuntime().availableProcessors());
        java.util.concurrent.CountDownLatch over = new java.util.concurrent.CountDownLatch(1), taken = new java.util.concurrent.CountDownLatch(Math.max(0, carriers - 2));
        for (int i = 0; i < carriers - 2; i++) Thread.ofVirtual().start(() -> {
            // Parked inside a monitor, so it keeps its carrier.
            synchronized (new Object()) {
                taken.countDown();
                try { over.await(); }
                catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            }
        });
        ExecutorService caller = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
        try (SyntheticWorld world = world(metres, cover, true)) {
            assertTrue(taken.await(20, java.util.concurrent.TimeUnit.SECONDS), "carriers were not taken");
            java.lang.reflect.Method nearSea = io.earthplatform.minecraft.cubic.CubicEvents.class.getDeclaredMethod("nearSea", io.earthplatform.minecraft.cubic.gen.CubeGenerator.class, int[].class);
            nearSea.setAccessible(true);
            Future<Object> found = caller.submit(() -> nearSea.invoke(null, world.generator, new int[] {world.homeX, world.homeZ}));
            assertEquals(true, found.get(90, java.util.concurrent.TimeUnit.SECONDS), "the island has sea all round");
        } finally {
            over.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    void tideIsKnownToTheEdgeOfTheMap() throws Exception {
        try (SyntheticWorld world = world((x, z) -> -2, EarthShoreV2Test::sandy, true)) {
            EarthTide tide = new EarthTide(world.generator, world.cover);
            for (double lat : new double[] {85.045, -85.045}) assertEquals(1, tide.at(lat, 0), "at " + lat);
            // Round those places the tide asks for ground past the survey's edge, wherever there is sand.
            for (double past = 0; past < 0.03; past += 0.001) {
                assertEquals(past < 0.0062 ? -2 : GlobalElevation.OPEN_OCEAN_METRES, world.generator.tideMetres(85.045 + past, 0), 0.01, past + " past 85.045 north");
                assertEquals(-2, world.generator.tideMetres(-85.045 - past, 0), 0.01, past + " past 85.045 south");
            }
        }
    }

    @Test
    void grassBehindABeachEndsBeforeItsTilesDo() throws Exception {
        IntBinaryOperator bare = (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > coast(z) ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        try (SyntheticWorld world = farNorth(63.5, (x, z) -> x > coast(z) ? -3 : 7, bare)) {
            EarthGenerator earth = again(world, EarthSettings.at(0, 20.2));
            int[] home = earth.block(63.5, 20.2);
            double metres = earth.metresPerBlock(home[0], home[1]);
            assertTrue(metres < 0.6, "a block is " + metres);
            EarthShoreV2 shore = new EarthShoreV2(earth);
            int[] grass = new int[8], all = new int[8];
            for (int dz = -256; dz < 256; dz++) for (int dx = -768; dx < 256; dx++) {
                double in = coast(dz * metres) / metres - dx;
                if (in < 0) continue;
                int far = (int) Math.min(7, in / 64);
                all[far]++;
                if (shore.behind(WorldCoverSource.BARE, home[0] + dx, home[1] + dz, SEA + 7, 1, 800, 5) == WorldCoverSource.GRASSLAND) grass[far]++;
            }
            assertTrue(grass[2] > all[2] / 2, "dunes should be green: " + grass[2] + " of " + all[2]);
            assertEquals(0, grass[6] + grass[7], "grass past " + EarthShoreV2.LOOK + " blocks");
            assertTrue(grass[4] < all[4] && grass[5] < all[5] / 20, "it should thin out first: " + java.util.Arrays.toString(grass));
        }
    }

    @Test
    void tilesAgreeAlongTheirEdgesFarNorth() throws Exception {
        DoubleBinaryOperator hills = (x, z) -> x > coast(z) ? -3 : Math.min(1, (coast(z) - x) / 60) * (14 + 13 * Math.sin(x / 31) * Math.cos(z / 23));
        IntBinaryOperator cover = (x, z) -> { int code = sandy(x, z); return code == WorldCoverSource.GRASSLAND && Math.floorMod(x + 2 * z, 90) < 40 ? WorldCoverSource.WETLAND : code; };
        try (SyntheticWorld world = farNorth(77.5, hills, cover)) {
            EarthGenerator earth = again(world, EarthSettings.at(36.2, 20.2));
            EarthShoreV2 shore = new EarthShoreV2(earth);
            int[] home = earth.block(77.5, 20.2);
            assertTrue(earth.metresPerBlock(home[0], home[1]) < 0.3);
            int w = EarthShoreV2.TILE + 1, high = 0;
            for (int voxel : new int[] {1, 8, 32}) {
                int size = EarthShoreV2.TILE * (voxel == 1 ? 4 : voxel == 8 ? 16 : 32), kx = Math.floorDiv(home[0], size), kz = Math.floorDiv(home[1], size);
                short[] here = shore.compute(kx, kz, voxel), east = shore.compute(kx + 1, kz, voxel), west = shore.compute(kx - 1, kz, voxel),
                        south = shore.compute(kx, kz + 1, voxel), north = shore.compute(kx, kz - 1, voxel);
                for (int p = 0; p < EarthShoreV2.PLANES; p++) for (int i = 0; i < w; i++) {
                    int from = p * w * w, last = w - 1;
                    String at = "voxel " + voxel + ", plane " + p + ", point " + i;
                    if (east.length > 0) assertEquals(east[from + i * w], here[from + i * w + last], at);
                    if (west.length > 0) assertEquals(here[from + i * w], west[from + i * w + last], at);
                    if (south.length > 0) assertEquals(south[from + i], here[from + last * w + i], at);
                    if (north.length > 0) assertEquals(here[from + i], north[from + last * w + i], at);
                    if (p == EarthShoreV2.TALL && here[from + i * w] > 0) high++;
                }
            }
            assertTrue(high > 100, "ground on the edges " + high);
        }
    }

    @Test
    void wanderingPixelsStayOnTheirSideFarNorth() throws Exception {
        // A coast four pixels past the edge of a tile of the blurred water, as far as that tile looks: it is all land.
        double lat = 80.9, per = WorldCoverSource.PIXELS_PER_DEGREE;
        double edge = (Math.ceil((20.2 + 180) * per / 64) * 64 + 4) / per - 180;
        int[] at = new int[1];
        IntBinaryOperator cover = (x, z) -> x >= at[0] ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        try (SyntheticWorld world = farNorth(80, (x, z) -> x >= at[0] ? -4 : 4, cover)) {
            int[] there = world.generator.block(lat, edge);
            at[0] = there[0] - world.homeX;
            pin(world.generator, true);
            for (int dz = -400; dz < 400; dz++) for (int dx = -25; dx < 25; dx++) {
                if (Math.abs(dx) < 4) continue;
                assertEquals(dx > 0, world.generator.cover(world.homeX + at[0] + dx, there[1] + dz, 1) == WorldCoverSource.WATER, dx + " blocks from the coast, row " + dz);
            }
            // Farther than the noise takes them here, as nearer the pole: a pixel from over the coast, read well inside either side.
            EarthShoreV2 shore = new EarthShoreV2(world.generator);
            for (int side : new int[] {-1, 1}) {
                double lon = edge + side * 200 / per;
                int across = side < 0 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND, own = side < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER;
                double[] pixel = shore.contour(world.cover, 0, 0, lat, lon, 0, across);
                assertTrue(pixel != null && world.cover.code(pixel[0], pixel[1], 0) == own && Math.abs(pixel[1] - lon) < 1 / per, "side " + side);
                assertEquals(null, shore.contour(world.cover, 0, 0, lat, lon, 0, own));
            }
        }
    }

    /** Water that falls between the samples 64 blocks apart is no sea, and unmapped sea that does is found all the same. */
    @Test
    void tilesWithoutAShoreHoldNoSea() throws Exception {
        for (int kind : new int[] {WorldCoverSource.WATER, WorldCoverSource.NO_DATA}) {
            int[] at = new int[1];
            IntBinaryOperator cover = (x, z) -> x > 3000 ? WorldCoverSource.NO_DATA : x > 2000 ? WorldCoverSource.WATER
                    : x < -1000 || x > 600 ? WorldCoverSource.GRASSLAND : Math.abs(x - at[0]) < 11 ? kind : WorldCoverSource.BARE;
            try (SyntheticWorld world = new SyntheticWorld((x, z) -> x > 2000 ? -5 : Math.abs(x - at[0]) < 11 ? -2 : 1, cover)) {
                pin(world.generator, true);
                at[0] = Math.floorDiv(world.homeX, 64) * 64 - world.homeX;
                EarthGenerator earth = world.generator;
                double[] sample = new double[3], planes = new double[EarthShoreV2.PLANES];
                EarthShoreV2 shore = new EarthShoreV2(earth);
                int sea = 0;
                for (int dz = -300; dz <= 300; dz += 20) for (int dx = -300; dx <= 300; dx += 4) {
                    int x = world.homeX + dx, z = world.homeZ + dz;
                    if (!earth.sea(earth.shoreElevation(1), x + 0.5, z + 0.5, 1, sample, false)) continue;
                    sea++;
                    assertTrue(shore.at(x, z, 1, planes), "sea in a tile without a shore at " + dx + " " + dz);
                    assertTrue(shore.at(x + 200, z, 1, planes) && planes[EarthShoreV2.D] < 215, "its shore is lost at " + dx + " " + dz);
                }
                if (kind == WorldCoverSource.WATER) assertEquals(0, sea); else assertTrue(sea > 100, "sea " + sea);
            }
        }
    }

    @Test
    void missingElevationIsAskedForAgainAndNeverSea() throws Exception {
        AtomicBoolean down = new AtomicBoolean(true);
        DoubleBinaryOperator metres = (x, z) -> {
            if (down.get()) throw new IllegalStateException("host down");
            return stepped(x, z);
        };
        comesBack(metres, EarthShoreV2Test::sandy, down);
    }

    @Test
    void missingLandCoverIsAskedForAgainAndNeverSea() throws Exception {
        AtomicBoolean down = new AtomicBoolean(true);
        IntBinaryOperator cover = (x, z) -> {
            if (down.get()) throw new IllegalStateException("host down");
            return sandy(x, z);
        };
        comesBack(EarthShoreV2Test::stepped, cover, down);
    }

    /** A column on the beach fails while a host is down, and is the beach once it is up. */
    private static void comesBack(DoubleBinaryOperator metres, IntBinaryOperator cover, AtomicBoolean down) throws Exception {
        int[] out = new int[2], want = new int[2];
        try (SyntheticWorld broken = world(metres, cover, true); SyntheticWorld whole = world(EarthShoreV2Test::stepped, EarthShoreV2Test::sandy, true)) {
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
