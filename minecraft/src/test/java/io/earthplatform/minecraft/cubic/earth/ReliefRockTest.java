package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ReliefRockTest {
    private static Holder<Biome> plains;

    @BeforeAll
    static void setup() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
    }

    private static Surface of(Block top) {
        return new Surface(plains, top.defaultBlockState(), Blocks.DIRT.defaultBlockState(), 0, 0, 0, 200, 210, false);
    }

    private static Surface open(Surface s, ReliefRock.Shape shape, double broad) {
        return ReliefRock.apply(s, WorldCoverSource.GRASSLAND, shape, EarthMaps.NO_ROCK, 700, 10, broad, 0, 100);
    }

    private static ReliefRock.Shape plane(double slope) { return ReliefRock.shape((east, south) -> 1000 + east * slope); }

    @Test void gentleGroundIsLeftAlone() {
        assertNull(plane(0.3));
        Surface grass = of(Blocks.GRASS_BLOCK);
        assertSame(grass, open(grass, plane(0.3), 1));
        assertSame(grass, open(grass, plane(0.4), 1), "no scree without a face above, no outcrop on a gentle slope");
    }

    @Test void realSlopeDecidesCliffsAndOutcrops() {
        assertEquals(1.2, plane(1.2).slope(), 1e-9);
        assertTrue(open(of(Blocks.GRASS_BLOCK), plane(1.2), 0).top().is(Blocks.STONE));
        Surface grass = of(Blocks.GRASS_BLOCK);
        assertSame(grass, open(grass, plane(0.6), 0), "an ordinary hill keeps most of its grass");
        assertTrue(open(grass, plane(0.7), 0.8).top().is(Blocks.STONE), "with outcrops in patches");
    }

    @Test void shortStepsSuchAsRoadCutsAreNotCliffs() {
        assertNull(ReliefRock.shape((east, south) -> Math.max(-6, Math.min(6, east))));
    }

    @Test void isolatedSurveyStepsBetweenGentleFlanksLeaveMaterialsAlone() {
        Surface grass = of(Blocks.GRASS_BLOCK);
        // Translate and rotate the step, including either sign, rather than special-casing a tile boundary.
        for (double angle : new double[] {0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4}) {
            double ux = Math.cos(angle), uz = Math.sin(angle);
            for (double rise : new double[] {-80, -24, 24, 80})
                for (int offset = -10; offset <= 10; offset += 2) {
                    final int edge = offset;
                    ReliefRock.Shape shape = ReliefRock.shape((east, south) -> {
                        double along = east * ux + south * uz;
                        return 500 + 0.3 * along + (along >= edge ? rise : 0);
                    });
                    assertNull(shape, "an isolated step must not turn gentle flanks into a slope");
                    assertSame(grass, open(grass, shape, 1));
                }
        }
    }

    @Test void inclinedPlanesKeepTheirSlopeInEveryDirection() {
        for (double angle : new double[] {0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4, Math.PI}) {
            double ux = Math.cos(angle), uz = Math.sin(angle);
            for (double slope : new double[] {0.4, 0.7, 1.2, 2}) {
                ReliefRock.Shape shape = ReliefRock.shape((east, south) -> 500 + slope * (east * ux + south * uz));
                assertEquals(slope, shape.slope(), 1e-9);
                assertEquals(slope, shape.above(), 1e-9);
            }
        }
    }

    @Test void sustainedSteepFlanksSurviveASurveyStep() {
        for (double rise : new double[] {-80, 80}) {
            ReliefRock.Shape shape = ReliefRock.shape((east, south) -> 500 + 1.2 * east + (east >= 0 ? rise : 0));
            assertTrue(shape.slope() >= 1.2 - 1e-9);
            assertTrue(open(of(Blocks.GRASS_BLOCK), shape, 0).top().is(Blocks.STONE));
        }
    }

    @Test void rejectedStepsNeedNoExtraHeightSamples() {
        int[] reads = {0};
        assertNull(ReliefRock.shape((east, south) -> {
            reads[0]++;
            return 500 + (east >= 0 ? 80 : 0);
        }));
        assertEquals(9, reads[0], "reuse the inner samples and reject before reading uphill and regional heights");
    }

    @Test void screeLiesBelowAFaceAndGulliesInHollows() {
        ReliefRock.Shape foot = ReliefRock.shape((east, south) -> east < 18 ? east * 0.5 : 9 + (east - 18) * 1.6);
        assertTrue(foot.above() > 0.95);
        assertTrue(open(of(Blocks.GRASS_BLOCK), foot, 0).top().is(Blocks.GRAVEL));
        ReliefRock.Shape gully = ReliefRock.shape((east, south) -> east * 0.65 + south * south / 100);
        assertTrue(open(of(Blocks.GRASS_BLOCK), gully, -0.5).top().is(Blocks.COARSE_DIRT));
    }

    @Test void v2RejectsIsolatedJoinsOnModerateSlopesWithoutChangingV1() {
        Surface grass = of(Blocks.GRASS_BLOCK);
        for (double slope : new double[] {0.4, 0.6}) {
            // The reported case: one 20 m join beyond the near sample creates v1 scree.
            ReliefRock.Heights joined = (east, south) -> 500 + slope * east + (east >= 40 ? 20 : 0);
            assertTrue(open(grass, ReliefRock.shape(joined), 0).top().is(Blocks.GRAVEL), "preserve v1 scree");
            assertSame(grass, open(grass, ReliefRock.shape(joined, true), 0));
            for (double angle : new double[] {0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4, Math.PI}) {
                double ux = Math.cos(angle), uz = Math.sin(angle);
                for (double rise : new double[] {-80, -20, 20, 80})
                    for (int offset = -64; offset <= 64; offset += 2) {
                        final int edge = offset;
                        ReliefRock.Shape shape = ReliefRock.shape((east, south) -> {
                            double along = east * ux + south * uz;
                            return 500 + slope * along + (along >= edge ? rise : 0);
                        }, true);
                        assertTrue(shape == null || shape.above() < 0.95, "one join cannot support both uphill intervals");
                        assertTrue(!open(grass, shape, 0).top().is(Blocks.GRAVEL), "one join cannot create a scree band");
                    }
            }
        }
    }

    @Test void v2DoesNotTurnEitherSideOfASurveyJoinIntoARibOrHollow() {
        Surface grass = of(Blocks.GRASS_BLOCK);
        for (double slope : new double[] {0.4, 0.6})
            for (double rise : new double[] {-24, 24})
                for (int edge : new int[] {-6, 6}) {
                    ReliefRock.Heights joined = (east, south) -> 500 + slope * east + (east >= edge ? rise : 0);
                    ReliefRock.Shape v1 = ReliefRock.shape(joined), v2 = ReliefRock.shape(joined, true);
                    assertEquals(Math.abs(rise) / 48, Math.abs(v1.hollow()), 1e-9, "v1 retains step curvature");
                    assertEquals(0, v2.hollow(), 1e-9, "v2 discards unsupported step curvature");
                    assertSame(grass, open(grass, v2, 0), "neither side of a join adds an outcrop or soil patch");
                    if (slope == 0.4 && rise == 24 && edge == -6)
                        assertTrue(open(grass, v1, 0).top().is(Blocks.STONE), "preserve the reported v1 outcrop");
                }
        ReliefRock.Shape gully = ReliefRock.shape((east, south) -> east * 0.65 + south * south / 100, true);
        assertTrue(gully.hollow() > 0.02, "real curvature survives on a sustained flank");
        assertTrue(open(grass, gully, -0.5).top().is(Blocks.COARSE_DIRT));
    }

    @Test void v2ShowsTheSameTopsAcrossSmallStepsAsOnTheUninterruptedPlane() {
        Surface grass = of(Blocks.GRASS_BLOCK);
        for (double angle : new double[] {0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4, Math.PI}) {
            double ux = Math.cos(angle), uz = Math.sin(angle);
            for (double slope : new double[] {0.4, 0.6, 0.7}) {
                ReliefRock.Shape plane = ReliefRock.shape((east, south) -> 500 + slope * (east * ux + south * uz), true);
                for (int height = 1; height <= 10; height++)
                    for (int rise : new int[] {-height, height})
                        for (int edge : new int[] {-6, 6}) {
                            ReliefRock.Shape joined = ReliefRock.shape((east, south) -> {
                                double along = east * ux + south * uz;
                                return 500 + slope * along + (along >= edge ? rise : 0);
                            }, true);
                            for (double broad : new double[] {-1, -0.4, -0.35, 0, 0.25})
                                assertEquals(open(grass, plane, broad).top(), open(grass, joined, broad).top(),
                                        "angle " + angle + " slope " + slope + " rise " + rise + " edge " + edge + " broad " + broad);
                        }
            }
        }
    }

    @Test void v2KeepsSustainedRibsAndGulliesAlongTheSampleAxes() {
        Surface grass = of(Blocks.GRASS_BLOCK);
        for (double angle : new double[] {0, Math.PI / 2, Math.PI, 3 * Math.PI / 2}) {
            double ux = Math.cos(angle), uz = Math.sin(angle);
            for (int bend : new int[] {-1, 1}) {
                ReliefRock.Shape shape = ReliefRock.shape((east, south) -> {
                    double along = east * ux + south * uz, across = south * ux - east * uz;
                    return 500 + 0.65 * along + bend * across * across / 100;
                }, true);
                assertEquals(0.65, shape.slope(), 1e-9);
                assertEquals(bend * 0.06, shape.hollow(), 1e-9);
                Block top = bend < 0 ? Blocks.STONE : Blocks.COARSE_DIRT;
                assertTrue(open(grass, shape, bend < 0 ? 0.3 : -0.5).top().is(top));
            }
        }
    }

    @Test void v2KeepsRealCliffsOutcropsAndTalusWithTheSameSampleBudget() {
        for (double angle : new double[] {0, Math.PI / 4, Math.PI / 2, 3 * Math.PI / 4, Math.PI}) {
            double ux = Math.cos(angle), uz = Math.sin(angle);
            for (double slope : new double[] {0.4, 0.6, 0.7, 1.2, 2}) {
                ReliefRock.Heights plane = (east, south) -> 500 + slope * (east * ux + south * uz);
                ReliefRock.Shape v1 = ReliefRock.shape(plane), v2 = ReliefRock.shape(plane, true);
                assertEquals(v1.slope(), v2.slope(), 1e-9);
                assertEquals(v1.above(), v2.above(), 1e-9);
                assertEquals(v1.hollow(), v2.hollow(), 1e-9);
                assertEquals(v1.range(), v2.range(), 1e-9);
            }
            ReliefRock.Shape cliff = ReliefRock.shape((east, south) -> 500 + 1.2 * (east * ux + south * uz), true);
            assertTrue(open(of(Blocks.GRASS_BLOCK), cliff, 0).top().is(Blocks.STONE));
            ReliefRock.Shape outcrop = ReliefRock.shape((east, south) -> 500 + 0.7 * (east * ux + south * uz), true);
            assertTrue(open(of(Blocks.GRASS_BLOCK), outcrop, 0.8).top().is(Blocks.STONE));
            int[] reads = {0};
            ReliefRock.Shape talus = ReliefRock.shape((east, south) -> {
                reads[0]++;
                double along = east * ux + south * uz;
                return 500 + (along < 12 ? along * 0.5 : 6 + (along - 12) * 1.6);
            }, true);
            assertEquals(15, reads[0], "v2 reuses v1's samples");
            assertTrue(open(of(Blocks.GRASS_BLOCK), talus, 0).top().is(Blocks.GRAVEL));
        }
        int[] reads = {0};
        assertNull(ReliefRock.shape((east, south) -> {
            reads[0]++;
            return 500 + (east >= 0 ? 80 : 0);
        }, true));
        assertEquals(9, reads[0], "v2 retains early rejection");
    }

    @Test void guardsSnowIceTownsFieldsAndForest() {
        ReliefRock.Shape steep = plane(1.2);
        for (Block block : new Block[] {Blocks.SNOW_BLOCK, Blocks.PACKED_ICE, Blocks.BLUE_ICE, Blocks.POWDER_SNOW, Blocks.CLAY, Blocks.TERRACOTTA}) {
            Surface s = of(block);
            assertSame(s, open(s, steep, 1));
        }
        Surface grass = of(Blocks.GRASS_BLOCK);
        for (int cover : new int[] {WorldCoverSource.BUILT_UP, WorldCoverSource.CROPLAND, WorldCoverSource.SNOW_AND_ICE,
                WorldCoverSource.WATER, WorldCoverSource.WETLAND, WorldCoverSource.MANGROVES, WorldCoverSource.NO_DATA})
            assertSame(grass, ReliefRock.apply(grass, cover, steep, EarthMaps.NO_ROCK, 700, 10, 1, 0, 100));
        assertSame(grass, ReliefRock.apply(grass, WorldCoverSource.TREE_COVER, steep, EarthMaps.NO_ROCK, 700, 10, 0, 0, 100));
    }

    @Test void rockFollowsLithologyAndDryBeds() {
        assertTrue(ReliefRock.rock(EarthMaps.ACID_PLUTONIC, false, 0.5, 0).is(Blocks.DIORITE));
        assertTrue(ReliefRock.rock(EarthMaps.BASIC_VOLCANIC, false, 0.5, 0).is(Blocks.SMOOTH_BASALT));
        boolean banded = false;
        for (int y = 0; y < 200; y += 4) {
            var bed = ReliefRock.rock(EarthMaps.SILICICLASTIC, true, 0, y);
            assertEquals(bed, ReliefRock.rock(EarthMaps.SILICICLASTIC, true, 0.9, y + 3), "a bed is level");
            banded |= bed.is(Blocks.SANDSTONE);
            assertTrue(!ReliefRock.rock(EarthMaps.SILICICLASTIC, false, 0, y).is(Blocks.SANDSTONE));
        }
        assertTrue(banded);
    }

    /** A whole generator on a synthetic flank: heights match off and on, and only materials differ. */
    @Test void reliefChangesMaterialsButNoHeight() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld(registry(), 40, -105,
                (dx, dz) -> 500 + 1.2 * Math.max(-300, Math.min(600, dx)), (dx, dz) -> WorldCoverSource.GRASSLAND)) {
            EarthGenerator earth = world.generator;
            int[] ground = new int[2];
            int[] painted = {0, 0};
            for (boolean v2 : new boolean[] {false, true}) for (int voxel : new int[] {1, 8})
                for (int dx = -96; dx <= 96; dx += 32) for (int dz = -96; dz <= 96; dz += 32) {
                    int x = world.homeX + dx, z = world.homeZ + dz;
                    earth.reliefV1 = false;
                    earth.reliefV2 = false;
                    world.ground(dx, dz, ground);
                    int y = ground[0], water = ground[1];
                    Surface off = earth.surface(x, z, y, water, 3, voxel, null);
                    earth.reliefV1 = !v2;
                    earth.reliefV2 = v2;
                    world.ground(dx, dz, ground);
                    assertEquals(y, ground[0]);
                    assertEquals(water, ground[1]);
                    Surface on = earth.surface(x, z, y, water, 3, voxel, null);
                    assertEquals(off.biome(), on.biome());
                    if (!off.top().equals(on.top())) painted[v2 ? 1 : 0]++;
                }
            assertTrue(painted[0] > 0, "v1 shows rock on a steep flank");
            assertTrue(painted[1] > 0, "v2 shows rock on a steep flank");
        }
    }

    private static Registry<Biome> registry() throws Exception {
        MappedRegistry<Biome> r = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        var registries = VanillaRegistries.createLookup();
        registries.lookupOrThrow(Registries.BIOME).listElements().forEach(h -> r.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        try (var in = ReliefRockTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/glacial_lake.json")) {
            var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in));
            Biome glacial = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registries), json).getOrThrow();
            r.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", "glacial_lake")),
                    glacial, RegistrationInfo.BUILT_IN);
        }
        return r.freeze();
    }
}
