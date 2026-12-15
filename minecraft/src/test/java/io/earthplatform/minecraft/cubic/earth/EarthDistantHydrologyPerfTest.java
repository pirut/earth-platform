package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import java.net.URI;
import java.time.Duration;
import java.lang.reflect.Method;
import java.util.Random;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Exact shelf pruning and v3-only distant water-colour evidence. No external data sources. */
class EarthDistantHydrologyPerfTest {
    private static final double[] DX = {1, .7071, 0, -.7071, -1, -.7071, 0, .7071};
    private static final double[] DZ = {0, .7071, 1, .7071, 0, -.7071, -1, -.7071};
    private static final double[] RAYS = {5, 14, 36, 90, 180, 360, 720, 1440};
    private static Method depth;
    private static TerrariumTileSource tiles;

    @BeforeAll static void boot() throws Exception {
        EarthShorelineTest.bootRegistries();
        tiles = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), null, false, 16, 1, Duration.ofSeconds(1));
        depth = EarthGenerator.class.getDeclaredMethod("lakeDepth", int.class, int.class, int.class,
                double.class, boolean.class, int.class);
        depth.setAccessible(true);
    }

    @AfterAll static void closeTiles() { if (tiles != null) tiles.close(); }

    private static final class CountingEarth extends EarthGenerator {
        WaterProbe probe = (x, z) -> true;
        int reads, terrainReads;
        CountingEarth() {
            super(1234, EarthShorelineTest.biomes, EarthSettings.defaults(), tiles, null, null, null);
        }
        @Override protected void farGround(int level, int x, int z, int[] out) {
            terrainReads++;
            out[0] = SEA - 4;
            out[1] = SEA;
        }
        @Override int cover(double x, double z, int voxel) {
            reads++;
            return probe.water(x, z) ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
        }
    }

    @Test void boundedBodyCapMatchesFullRayOracleForEveryFirstLandMask() {
        Random random = new Random(4276031);
        for (double scale : new double[]{1, 7 / 6.0, 8 / 3.0, 64 / 6.0, 64})
            for (int rings = 1; rings <= 4; rings++)
                for (int mask = rings == 4 ? 0 : 1; mask < 256; mask++) {
                    final int known = rings, land = mask;
                    boolean[][] wet = new boolean[8][8];
                    for (int k = 0; k < 8; k++) for (int i = 0; i < 8; i++)
                        wet[k][i] = i < known - 1 || (i == known - 1 ? (land & 1 << k) == 0 : random.nextBoolean());
                    EarthGenerator.WaterProbe probe = (x, z) -> {
                        for (int k = 0; k < 8; k++) for (int i = 0; i < 8; i++)
                            if (x == DX[k] * (RAYS[i] * scale) && z == DZ[k] * (RAYS[i] * scale)) return wet[k][i];
                        throw new AssertionError("unexpected ray");
                    };
                    double radius = EarthGenerator.bodyRadius(probe, 0, 0, scale, rings, mask);
                    for (double cap : new double[]{2, 3.5, 8, 17.25, 40})
                        assertEquals(Double.doubleToLongBits(Math.min(cap, EarthGenerator.bodyDepthCap(radius))),
                                Double.doubleToLongBits(EarthGenerator.bodyDepthCap(probe, 0, 0, scale, rings, mask, cap)));
                }
    }

    @Test void coarseOpenWaterNeedsNoFurtherBodyProbes() {
        int[] reads = {0};
        assertEquals(40, EarthGenerator.bodyDepthCap((x, z) -> { reads[0]++; return true; },
                0, 0, 64 / 6.0, 4, 0, 40));
        assertEquals(0, reads[0], "the 32 extra body probes cannot lower this cap");
    }

    @Test void exactShelvesMatchUnprunedOracleAcrossBanksAndBothProfiles() throws Exception {
        CountingEarth earth = new CountingEarth();
        var field = EarthGenerator.class.getDeclaredField("patches");
        field.setAccessible(true);
        SimplexNoise noise = (SimplexNoise) field.get(earth);
        Random random = new Random(541238);
        try {
            for (int voxel : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512})
                for (int n = 0; n < 80; n++) {
                    int x = random.nextInt(100000) - 50000, z = random.nextInt(100000) - 50000;
                    double a = random.nextDouble() * Math.PI * 2;
                    double bank = random.nextDouble() * 2000 * Math.max(1, voxel / 6.0);
                    double radius = random.nextDouble() * 1800 * Math.max(1, voxel / 6.0);
                    earth.probe = n % 2 == 0 ? (px, pz) -> (px - x) * Math.cos(a) + (pz - z) * Math.sin(a) < bank
                            : (px, pz) -> Math.hypot(px - x, pz - z) < radius;
                    double cap = 2 + random.nextDouble() * 38;
                    for (boolean shallow : new boolean[]{false, true}) {
                        int expected = oracle(earth.probe, x, z, voxel, cap, shallow, noise.getValue(x / 23.0, z / 23.0));
                        for (int limit : new int[]{2, 3, 8, 40})
                            assertEquals(Math.min(limit, expected), (int) depth.invoke(earth, x, z, voxel, cap, shallow, limit),
                                    "voxel=" + voxel + " case=" + n + " shallow=" + shallow + " limit=" + limit);
                    }
                }
        } finally { earth.detach(); }
    }

    @Test void coarseShallowLagoonStopsAfterOneWetRing() throws Exception {
        CountingEarth earth = new CountingEarth();
        try {
            assertEquals(2, (int) depth.invoke(earth, -1024, 2048, 64, 40.0, false, 2));
            assertEquals(8, earth.reads, "the original open-water path read 64 cover samples");
        } finally { earth.detach(); }
    }

    /** Original unpruned shore and body algorithm, independent of optimized stop conditions. */
    private static int oracle(EarthGenerator.WaterProbe water, int x, int z, int voxel,
                              double cap, boolean shallow, double noise) {
        double scale = Math.max(1, voxel / 6.0), inner = 0, distance = -1;
        for (int i = 0; i < 4; i++) {
            double r = RAYS[i] * scale;
            int mask = 0;
            for (int k = 0; k < 8; k++) if (!water.water(x + DX[k] * r, z + DZ[k] * r)) mask |= 1 << k;
            if (mask != 0) {
                distance = inner + (r - inner) * (1 - Integer.bitCount(mask) / 8.0);
                if (shallow && voxel <= 8 && RAYS[i] <= 36) {
                    double nearest = r;
                    if (inner == 0 && !water.water(x, z)) nearest = inner;
                    else for (int k = 0; k < 8; k++) if ((mask & 1 << k) != 0) {
                        double low = inner, high = r;
                        for (int step = 0; step < 4; step++) {
                            double middle = (low + high) * .5;
                            if (water.water(x + DX[k] * middle, z + DZ[k] * middle)) low = middle; else high = middle;
                        }
                        nearest = Math.min(nearest, (low + high) * .5);
                    }
                    distance = nearest;
                }
                break;
            }
            inner = r;
        }
        if (distance < 0) distance = inner * 1.4;
        if (1.2 + distance / 6.0 > 4)
            cap = Math.min(cap, EarthGenerator.bodyDepthCap(EarthGenerator.bodyRadius(water, x, z, scale)));
        return shallow ? ShoreRules.lakeDepth(distance, noise, cap, 40) : EarthGenerator.cappedLakeDepth(distance, noise, cap);
    }

    @Test void citiesOffKeepsFullLagoonProbesAtCoarseLevels() throws Exception {
        CountingEarth earth = new CountingEarth();
        try {
            Method lagoon = EarthGenerator.class.getDeclaredMethod("lagoon", int.class, int.class, int.class, int.class);
            lagoon.setAccessible(true);
            assertEquals(true, lagoon.invoke(earth, 1024, -2048, EarthGenerator.SEA, 64));
            assertTrue(earth.terrainReads >= 10, "legacy sea and width rings must keep their full terrain probes");
        } finally { earth.detach(); }
    }

    @Test void projectionGapsSupplyNoCoarseWaterEvidence() throws Exception {
        Method water = EarthGenerator.class.getDeclaredMethod("horizonWater",
                io.earthplatform.geography.globe.GlobalElevation.class, int.class, int.class, int.class, double[].class);
        water.setAccessible(true);
        for (String projection : new String[]{"web-mercator-v1", "bte-dymaxion-v1"}) {
            EarthGenerator earth = new EarthGenerator(1234, EarthShorelineTest.biomes,
                    EarthSettings.at(20.5, 20.5, projection), tiles, null, null, null);
            try {
                // Null elevation and cover deliberately fail if the cut guard performs any source work.
                assertEquals(0, water.invoke(earth, null, Integer.MAX_VALUE, Integer.MAX_VALUE, 64, new double[3]));
            } finally { earth.detach(); }
        }
    }

    @Test void v3RejectsInlandWaterAndSmallCoastalPonds(@TempDir Path save) throws Exception {
        Method lagoon = EarthGenerator.class.getDeclaredMethod("lagoon", int.class, int.class, int.class, int.class);
        lagoon.setAccessible(true);
        for (boolean inland : new boolean[]{false, true}) {
            try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 20.5, 20.5,
                    (x, z) -> inland ? 200 : -4,
                    (x, z) -> inland || Math.hypot(x, z) < 60 ? WorldCoverSource.WATER
                            : x > 1000 ? WorldCoverSource.NO_DATA : WorldCoverSource.GRASSLAND)) {
                CityEarthGenerator city = new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(20.5, 20.5),
                        map.tiles, map.cover, null, null, null, null, save, false, CityEarthGenerator.Style.HORIZON_V3);
                try { assertEquals(false, lagoon.invoke(city, map.homeX, map.homeZ, EarthGenerator.SEA + 1, 64)); }
                finally { city.detach(); }
            }
        }
    }

    @Test void v3LagoonColourDoesNotFetchFinerElevationOrPolluteLegacyCache(@TempDir Path save) throws Exception {
        try (var map = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, 20.5, 20.5,
                (x, z) -> -4, (x, z) -> WorldCoverSource.WATER)) {
            CityEarthGenerator city = new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(20.5, 20.5),
                    map.tiles, map.cover, null, null, null, null, save, false, CityEarthGenerator.Style.HORIZON_V3);
            try {
                Method lagoon = EarthGenerator.class.getDeclaredMethod("lagoon", int.class, int.class, int.class, int.class);
                lagoon.setAccessible(true);
                assertEquals(true, lagoon.invoke(city, map.homeX, map.homeZ, EarthGenerator.SEA + 1, 64));
                var zoom = EarthGenerator.class.getDeclaredMethod("zoom", int.class);
                zoom.setAccessible(true);
                assertTrue(map.maxTerrariumZoom.get() <= (int) zoom.invoke(city, 6), "distant colour must not fetch near tiles");
                var cacheField = EarthGenerator.class.getDeclaredField("seaAround");
                cacheField.setAccessible(true);
                Object cache = cacheField.get(city);
                var get = cache.getClass().getMethod("get", Object.class);
                // The full path's central cell key must still be absent.
                long key = it.unimi.dsi.fastutil.HashCommon.mix(((long) (map.homeX >> 6) & 0xFFFFFFFL) << 28
                        | (long) (map.homeZ >> 6) & 0xFFFFFFFL);
                assertNull(get.invoke(cache, key));
                city.previewing(6);
                assertEquals(false, lagoon.invoke(city, map.homeX, map.homeZ, EarthGenerator.SEA + 1, 64));
                city.previewing(0);
            } finally { city.detach(); }
        }
    }
}
