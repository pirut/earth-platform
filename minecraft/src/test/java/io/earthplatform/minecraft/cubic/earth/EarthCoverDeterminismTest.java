package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLongArray;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EarthCoverDeterminismTest {
    @TempDir Path save;

    @BeforeAll
    static void bootRegistries() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private EarthGenerator city(EarthShorelineTest.SyntheticWorld world, CityEarthGenerator.Style style) {
        return new CityEarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(),
                world.tiles, world.cover, null, null, null, null, save, false, style);
    }

    @SuppressWarnings("unchecked")
    private static RotatingCache<Long, AtomicLongArray> fullGrounds(EarthGenerator earth) throws Exception {
        Field field = SurfaceGenerator.class.getDeclaredField("grounds");
        field.setAccessible(true);
        return (RotatingCache<Long, AtomicLongArray>) field.get(earth);
    }

    private static void cacheGround(RotatingCache<Long, AtomicLongArray> cache, int x, int z, int water) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) (x >> 4) << 32 | (z >> 4) & 0xFFFFFFFFL);
        AtomicLongArray column = cache.get(key);
        if (column == null) {
            column = new AtomicLongArray(256);
            for (int i = 0; i < 256; i++) column.set(i, Long.MIN_VALUE);
            cache.put(key, column);
        }
        column.set((z & 15) << 4 | x & 15, (long) (EarthGenerator.SEA - 4) << 32 | water & 0xFFFFFFFFL);
    }

    @Test
    void v3PreviewShoreSurfaceNeverReadsOrWritesFullGround() throws Exception {
        for (boolean sea : new boolean[]{false, true}) {
            try (var world = new EarthShorelineTest.SyntheticWorld((dx, dz) -> 0.5,
                    (dx, dz) -> sea ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
                for (int level = 1; level <= 8; level++) {
                    EarthGenerator earth = city(world, CityEarthGenerator.Style.HORIZON_V3);
                    var cache = fullGrounds(earth);
                    int x = world.homeX, z = world.homeZ, voxel = 1 << level;
                    earth.previewing(level);
                    try {
                        assertEquals(sea, earth.nearSea(x, z, voxel));
                        var surface = earth.previewSurface(level, x, z, EarthGenerator.SEA + 1, SurfaceGenerator.DRY, 0);
                        assertEquals(0, cache.size(), "preview shore probes must not populate L0 ground at level " + level);
                        // Previously generated L0 ground deliberately disagrees with the preview's data.
                        for (int[] offset : new int[][]{{4, 0}, {-4, 0}, {0, 4}, {0, -4}})
                            cacheGround(cache, x + offset[0], z + offset[1], sea ? SurfaceGenerator.DRY : EarthGenerator.SEA);
                        int size = cache.size();
                        assertEquals(sea, earth.nearSea(x, z, voxel), "preview shore must ignore cached L0 water");
                        assertEquals(surface, earth.previewSurface(level, x, z, EarthGenerator.SEA + 1, SurfaceGenerator.DRY, 0));
                        assertEquals(size, cache.size(), "preview surface must leave the L0 cache alone");
                    } finally {
                        earth.previewing(0);
                    }
                }
            }
        }
    }

    @Test
    void v3PreviewSeaWithinUsesItsOwnCoverOverview() throws Exception {
        EarthSettings settings = EarthSettings.at(36.2, -75.8);
        MercatorGrid grid = new MercatorGrid(settings.metresPerBlock());
        int homeX = (int) Math.floor(grid.blockX(new GeoPoint(36.2, -75.8)));
        int homeZ = (int) Math.floor(grid.blockZ(new GeoPoint(36.2, -75.8)));
        GeoPoint first = grid.tryGeographic(homeX + 8.5, homeZ + 0.5);
        double pixels = WorldCoverSource.PIXELS_PER_DEGREE;
        double lon = (Math.floor((first.longitude() + 180) * pixels) + 0.5) / pixels - 180;
        double lat = 90 - (Math.floor((90 - first.latitude()) * pixels) + 0.5) / pixels;
        double waterX = grid.blockX(new GeoPoint(lat, lon)) - homeX;
        double waterZ = grid.blockZ(new GeoPoint(lat, lon)) - homeZ;
        try (var world = new EarthShorelineTest.SyntheticWorld((dx, dz) -> 0.5,
                (dx, dz) -> Math.abs(dx - waterX) < 4 && Math.abs(dz - waterZ) < 4
                        ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND)) {
            Method within = EarthGenerator.class.getDeclaredMethod("seaWithin", int.class, int.class, int.class, int.class);
            within.setAccessible(true);
            EarthGenerator earth = city(world, CityEarthGenerator.Style.HORIZON_V3);
            assertFalse((boolean) within.invoke(earth, homeX, homeZ, 8, 64), "the coarse overview must miss the fine water pixel");
            earth.previewing(4);
            try {
                assertTrue((boolean) within.invoke(earth, homeX, homeZ, 8, 16), "L4 preview must keep its fine water overview");
            } finally {
                earth.previewing(0);
            }
            earth.previewing(8);
            try {
                assertFalse((boolean) within.invoke(earth, homeX, homeZ, 8, 16), "L8 preview must use its own overview even for a narrower probe");
            } finally {
                earth.previewing(0);
            }
        }
    }

    @Test
    void v3StrayWaterIsIndependentOfPreviewFinalOrder() throws Exception {
        // The existing hydrology fixture rejects this small water patch on a 50% slope to BARE.
        try (var world = new EarthShorelineTest.SyntheticWorld(
                (dx, dz) -> 200.0 + dx * 0.5,
                (dx, dz) -> Math.abs(dx) <= 15 && Math.abs(dz) <= 15
                        ? WorldCoverSource.WATER : WorldCoverSource.BARE)) {
            for (int level = 1; level <= 3; level++) {
                int voxel = 1 << level;
                for (boolean previewFirst : new boolean[]{false, true}) {
                    EarthGenerator earth = city(world, CityEarthGenerator.Style.HORIZON_V3);
                    earth.enableHydrologyV2();
                    for (boolean preview : new boolean[]{previewFirst, !previewFirst, previewFirst}) {
                        earth.previewing(preview ? level : 0);
                        try {
                            assertEquals(preview ? WorldCoverSource.WATER : WorldCoverSource.BARE,
                                    earth.cover(world.homeX, world.homeZ, voxel),
                                    "level=" + level + ", previewFirst=" + previewFirst + ", preview=" + preview);
                            assertTrue(earth.isWorldCoverWater(world.homeX, world.homeZ, voxel),
                                    "the raw WorldCover probe must retain mapped water in both modes");
                        } finally {
                            earth.previewing(0);
                        }
                    }
                }
            }
        }
    }

    @Test
    void v3NonPowerCoverWidthsDoNotAliasFarVoxels() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((dx, dz) -> 8.0,
                (dx, dz) -> dx < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP)) {
            Method direct = EarthGenerator.class.getDeclaredMethod("coverAt", double.class, double.class, int.class);
            direct.setAccessible(true);
            EarthGenerator probe = city(world, CityEarthGenerator.Style.HORIZON_V3);
            boolean found = false;
            for (int dz = -64; dz <= 64 && !found; dz += 4) {
                for (int dx = -32; dx <= 32 && !found; dx++) {
                    int x = world.homeX + dx, z = world.homeZ + dz;
                    int fine = (int) direct.invoke(probe, (double) x, (double) z, 8);
                    int broad = (int) direct.invoke(probe, (double) x, (double) z, 56);
                    if (fine == broad) continue;
                    found = true;
                    for (boolean broadFirst : new boolean[]{false, true}) {
                        EarthGenerator earth = city(world, CityEarthGenerator.Style.HORIZON_V3);
                        for (boolean wide : new boolean[]{broadFirst, !broadFirst, broadFirst})
                            assertEquals(wide ? broad : fine, earth.cover(x, z, wide ? 56 : 8),
                                    "56-block surroundings probes and 8-block far voxels must retain their own overview/warp");
                    }
                }
            }
            assertTrue(found, "fixture must expose different cover at widths 8 and 56");
        }
    }

    @Test
    void v3PreviewGlacierEvidenceDoesNotReuseFinalOverview() throws Exception {
        EarthSettings settings = EarthSettings.at(36.2, -75.8);
        MercatorGrid grid = new MercatorGrid(settings.metresPerBlock());
        int homeX = (int) Math.floor(grid.blockX(new GeoPoint(36.2, -75.8)));
        int homeZ = (int) Math.floor(grid.blockZ(new GeoPoint(36.2, -75.8)));
        int gx = homeX >> 10, gz = homeZ >> 10;
        GeoPoint first = grid.tryGeographic(gx * 1024 + 512 + 2000.5, gz * 1024 + 512.5);
        // A single snow pixel at overview 2's centre is absent at overview 4's centres.
        double pixels = WorldCoverSource.PIXELS_PER_DEGREE;
        double lon = (Math.floor((first.longitude() + 180) * pixels / 4) * 4 + 2) / pixels - 180;
        double lat = 90 - (Math.floor((90 - first.latitude()) * pixels / 4) * 4 + 2) / pixels;
        double snowX = grid.blockX(new GeoPoint(lat, lon)) - homeX;
        double snowZ = grid.blockZ(new GeoPoint(lat, lon)) - homeZ;
        try (var world = new EarthShorelineTest.SyntheticWorld((dx, dz) -> 8.0,
                (dx, dz) -> Math.abs(dx - snowX) < 12 && Math.abs(dz - snowZ) < 12
                        ? WorldCoverSource.SNOW_AND_ICE : WorldCoverSource.BARE)) {
            Method glacier = EarthGenerator.class.getDeclaredMethod("glacierCell", int.class, int.class, int.class);
            glacier.setAccessible(true);
            // Horizon v3 cities, and relief v3 alone: its open lakes ask for glaciers too.
            for (boolean relief : new boolean[]{false, true}) for (boolean previewFirst : new boolean[]{false, true}) {
                EarthGenerator earth = relief ? new EarthGenerator(1234L, EarthShorelineTest.biomes, settings, world.tiles, world.cover, null, null)
                        : city(world, CityEarthGenerator.Style.HORIZON_V3);
                if (relief) earth.enableReliefV3();
                for (boolean preview : new boolean[]{previewFirst, !previewFirst, previewFirst}) {
                    earth.previewing(preview ? 8 : 0);
                    try {
                        assertEquals(!preview, glacier.invoke(earth, gx, gz, 1024),
                                "preview must read its 256-block overview, final its 64-block overview");
                    } finally {
                        earth.previewing(0);
                    }
                }
            }
        }
    }

    @Test
    void legacyCoverKeepsItsExistingSharedMemo() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(
                (dx, dz) -> 200.0 + dx * 0.5,
                (dx, dz) -> Math.abs(dx) <= 15 && Math.abs(dz) <= 15
                        ? WorldCoverSource.WATER : WorldCoverSource.BARE)) {
            EarthGenerator[] legacy = {world.generator, city(world, CityEarthGenerator.Style.V1),
                    city(world, CityEarthGenerator.Style.WATERFRONT_V2)};
            for (EarthGenerator earth : legacy) {
                assertEquals(WorldCoverSource.BARE, earth.cover(world.homeX, world.homeZ, 2));
                earth.previewing(1);
                try {
                    assertEquals(WorldCoverSource.BARE, earth.cover(world.homeX, world.homeZ, 2),
                            "off/v1/v2 must retain the original cover memo behavior");
                    assertTrue(earth.isWorldCoverWater(world.homeX, world.homeZ, 2));
                    assertFalse(earth.isWorldCoverWater(world.homeX + 80, world.homeZ, 2));
                } finally {
                    earth.previewing(0);
                }
            }
        }
    }
}
