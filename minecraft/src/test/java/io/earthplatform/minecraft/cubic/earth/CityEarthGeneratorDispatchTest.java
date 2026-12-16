package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.OvertureFixture;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises the public generation entry points, including their scoped sampling state. */
class CityEarthGeneratorDispatchTest {
    private static Registry<Biome> biomes;
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception {
        EarthShorelineTest.bootRegistries();
        biomes = EarthShorelineTest.biomes;
    }

    private CityEarthGenerator city(EarthShorelineTest.SyntheticWorld map, EarthSettings settings,
                                    CityEarthGenerator.Style style, boolean cover) {
        CityEarthGenerator city = new CityEarthGenerator(1234L, biomes, settings, map.tiles,
                cover ? map.cover : null, null, null, null, null, save, false, style);
        city.customTrees(true);
        return city;
    }

    @Test void allCoarseFinalLevelsAndEveryPreviewUseHorizonWithoutVectorTiles() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(map, settings, CityEarthGenerator.Style.HORIZON_V3, true);
            EarthGenerator base = map.generator;
            for (int level = 4; level <= 8; level++) {
                int cx = Math.floorDiv(map.homeX, 16 << level), cz = Math.floorDiv(map.homeZ, 16 << level);
                FarColumn dense = new FarColumn(), compact = new FarColumn(), natural = new FarColumn();
                city.farColumn(level, cx, cz, dense);
                city.farColumnCompact(level, cx, cz, compact);
                base.farColumnCompact(level, cx, cz, natural);
                assertEquivalent(dense, compact);
                assertTrue(highest(compact, level) > highest(natural, level), "urban skyline at final L" + level);
                assertBareProbe(city, base, level, map.homeX, map.homeZ, false);
                assertNull(jobs(city).get(), "final job leaked at L" + level);
            }
            for (int level = 0; level <= 8; level++) {
                int cx = Math.floorDiv(map.homeX, 16 << level), cz = Math.floorDiv(map.homeZ, 16 << level);
                FarColumn preview = new FarColumn(), natural = new FarColumn(), repeated = new FarColumn();
                city.farPreview(level, cx, cz, preview);
                base.farPreview(level, cx, cz, natural);
                city.farPreview(level, cx, cz, repeated);
                assertEquivalent(preview, repeated);
                assertTrue(highest(preview, level) > highest(natural, level), "urban skyline at preview L" + level);
                assertBareProbe(city, base, level, map.homeX, map.homeZ, true);
                assertNull(jobs(city).get(), "preview job leaked at L" + level);
            }
            assertFalse(Files.exists(save.resolve("cities")), "coarse and preview work must not request z14 tiles");
        }
    }

    @Test void overtureKeepsUrbanPreviewsAndCoarseFinalsWithoutMappedData() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            var v4 = city(map, settings, CityEarthGenerator.Style.URBAN_V4, true);
            var v5 = city(map, settings, CityEarthGenerator.Style.URBAN_V5, true);
            for (int level = 0; level <= 8; level++) {
                int cx = Math.floorDiv(map.homeX, 16 << level), cz = Math.floorDiv(map.homeZ, 16 << level);
                FarColumn before = new FarColumn(), after = new FarColumn();
                v4.farPreview(level, cx, cz, before);
                v5.farPreview(level, cx, cz, after);
                assertEquivalent(before, after);
                if (level < 4) continue;
                v4.farColumnCompact(level, cx, cz, before);
                v5.farColumnCompact(level, cx, cz, after);
                assertEquivalent(before, after);
            }
            assertFalse(Files.exists(save.resolve("cities")));
        }
    }

    @Test void legacyStylesKeepCoarseAndPreviewTerrainUnchanged() throws Exception {
        EarthSettings settings = EarthSettings.at(.2, .2);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            for (var style : List.of(CityEarthGenerator.Style.V1, CityEarthGenerator.Style.WATERFRONT_V2)) {
                CityEarthGenerator city = city(map, settings, style, true);
                CityEarthGenerator control = new CityEarthGenerator(1234L, biomes, settings, map.tiles,
                        map.cover, null, null, null, null, save, false,
                        style == CityEarthGenerator.Style.WATERFRONT_V2);
                control.customTrees(true);
                assertEquals(style == CityEarthGenerator.Style.WATERFRONT_V2, control.detailedCities());
                assertFalse(control.horizonCities());
                for (int level : new int[]{4, 8}) {
                    int cx = Math.floorDiv(map.homeX, 16 << level), cz = Math.floorDiv(map.homeZ, 16 << level);
                    FarColumn actual = new FarColumn(), expected = new FarColumn();
                    city.farColumnCompact(level, cx, cz, actual);
                    control.farColumnCompact(level, cx, cz, expected);
                    assertEquivalent(expected, actual);
                    assertLegacyPaving(actual, level);
                }
                for (int level : new int[]{0, 3, 8}) {
                    int cx = Math.floorDiv(map.homeX, 16 << level), cz = Math.floorDiv(map.homeZ, 16 << level);
                    FarColumn actual = new FarColumn(), expected = new FarColumn();
                    city.farPreview(level, cx, cz, actual);
                    control.farPreview(level, cx, cz, expected);
                    assertEquivalent(expected, actual);
                    if (level >= 3) assertLegacyPaving(actual, level);
                }
            }
            assertFalse(Files.exists(save.resolve("cities")));
        }
    }

    @Test void mappedV3KeepsCompactRunsEquivalentToDenseIncludingDropsAndBiomes() throws Exception {
        writeMappedBuilding(12);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, 0, 0,
                (x,z) -> 16, (x,z) -> WorldCoverSource.BUILT_UP)) {
            // Measured ground Y=78 and roof Y=90 fit in the existing filled section at L1 through L3,
            // so mixed source biomes do not require a new section.
            CityEarthGenerator city = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.HORIZON_V3, true);
            for (int level = 1; level <= 3; level++) {
                FarColumn dense = new FarColumn(), compact = new FarColumn();
                int c = 4 >> level;
                city.farColumnCompact(level, c, c, compact);
                city.farColumn(level, c, c, dense);
                assertNotNull(compact.packet, "mapped L" + level + " should retain runs");
                assertTrue(compact.sections.isEmpty());
                assertEquivalent(dense, compact);
                assertTrue(highest(compact, level) >= EarthGenerator.SEA + 20,
                        "the compact packet must contain the mapped roof at L" + level);
                for (int cell = 0; cell < 256; cell++)
                    assertEquals(Short.toUnsignedInt(compact.drops[cell]),
                            Short.toUnsignedInt(compact.packet.drop(cell)), "packet drop at cell " + cell);
                assertNull(jobs(city).get());
            }
        }
    }

    private byte[] writeMappedBuilding(int height) throws Exception {
        byte[] tile = CityFixture.building(height,
                new int[]{30,30, 190,30, 190,190, 30,190});
        CityFixture.write(save, 8192, 8192, tile);
        for (int dx = -1; dx <= 0; dx++) for (int dz = -1; dz <= 0; dz++)
            if (dx + dz < 0) CityFixture.write(save, 8192 + dx, 8192 + dz, new byte[0]);
        return tile;
    }

    @Test void v5OppositeChunkOrdersKeepTheSameRoofAtATileSeam() throws Exception {
        // The north tile shows an extra corner. Both views have the same bounds and ID,
        // so an ID-only cache loses the corner when the south chunk is visited first.
        byte[] north = CityFixture.building(12, new int[]{200,4120, 215,4104, 268,4130, 284,4160, 250,4160});
        byte[] south = CityFixture.building(12, new int[]{200,24, 215,8, 291,70, 278,86});
        for (int y : new int[]{8191, 8192}) {
            byte[] bytes = y == 8191 ? north : south;
            CityFixture.write(save, 8192, y, bytes);
            OvertureFixture.empty(save, 8192, y, bytes);
            CityFixture.write(save, 8191, y, new byte[0]);
        }
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, 0, 0,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            var forward = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.URBAN_V5, false);
            var reverse = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.URBAN_V5, false);
            int corner = forward.skyTopY(148, 15);
            assertTrue(corner > forward.land(148, 15));
            int roof = forward.skyTopY(148, 32);
            assertEquals(roof, reverse.skyTopY(148, 32));
            assertEquals(corner, reverse.skyTopY(148, 15));
        }
    }

    @Test void tallMappedV3FallsBackWhenNewSectionsCannotPreserveMixedBiomes() throws Exception {
        writeMappedBuilding(165);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, 0, 0,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.HORIZON_V3, false);
            for (int level = 1; level <= 3; level++) {
                FarColumn dense = new FarColumn(), compact = new FarColumn();
                int c = 4 >> level;
                city.farColumnCompact(level, c, c, compact);
                city.farColumn(level, c, c, dense);
                // At L2 this footprint crosses biome boundaries and the roof needs new sections.
                // Packets repeat horizontal biomes vertically; dense new sections use one fallback biome.
                if (level == 2) {
                    FarColumn bare = new FarColumn();
                    EarthGenerator terrain = new EarthGenerator(1234L, biomes, EarthSettings.at(0,0),
                            map.tiles, null, null, null);
                    terrain.customTrees(true);
                    terrain.farColumnCompact(level, c, c, bare);
                    assertNotNull(bare.packet);
                    var firstBiome = bare.packet.biome(0, 0);
                    boolean mixed = false;
                    for (int z = 0; z < 16; z += 4) for (int x = 0; x < 16; x += 4)
                        mixed |= bare.packet.biome(x, z) != firstBiome;
                    assertTrue(mixed, "fixture must exercise heterogeneous source biomes");
                    assertNull(compact.packet, "new sections with mixed biomes require the dense fallback");
                    assertFalse(compact.sections.isEmpty());
                    assertTrue(compact.bottom + compact.sections.size()
                            > bare.bottom + bare.packet.height() / 16, "tower must add sections");
                }
                assertEquivalent(dense, compact);
                assertTrue(highest(compact, level) >= EarthGenerator.SEA + 180);
                assertNull(jobs(city).get());
            }
            // The old boolean constructor still selects waterfront-v2, never v3.
            CityEarthGenerator previous = new CityEarthGenerator(1234L, biomes, EarthSettings.at(0,0), map.tiles,
                    null, null, null, null, null, save, false, true);
            assertTrue(previous.detailedCities());
            assertFalse(previous.horizonCities());
            FarColumn legacy = new FarColumn();
            previous.farColumnCompact(2, 1, 1, legacy);
            assertNull(legacy.packet, "waterfront-v2 retains the dense city overlay");
        }
    }

    @Test void mappedTreeCandidatesUseSingleCellsWithoutPublishingNearPlans() throws Exception {
        writeMappedBuilding(12);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.TREE_COVER)) {
            CityEarthGenerator city = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.HORIZON_V3, true);
            int x=80,z=80,ground=city.land(x,z),water=city.water(x,z);
            var original=city.surface(x,z,ground,water,0);
            assertTrue(original.trees() > 0,"fixture needs a natural tree candidate");
            long key=((long)(x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL);
            var cache=plans(city);
            for (int level=1; level<=3; level++) {
                Object job=begin(city,level,0,0,false);
                try {
                    completeSampling(job);
                    assertEquals(0,city.placementSurface(x,z,ground,water,0).trees());
                    assertEquals(0,cache.size(),"a tree decision must not warm the near cache");
                    Object inputs=field(job,"treeFeatures").get(job);
                    assertInstanceOf(Map.class,inputs);
                    assertEquals(1,((Map<?,?>)inputs).size());
                    Object shoreInput=field(job,"treeInput").get(job);
                    assertNotNull(shoreInput);
                    assertEquals(0,city.placementSurface(x+1,z,ground,water,0).trees());
                    assertSame(inputs,field(job,"treeFeatures").get(job));
                    assertEquals(1,((Map<?,?>)inputs).size(),"roots in one chunk share complete refined input");
                    assertSame(shoreInput,field(job,"treeInput").get(job),"same-chunk roots share shore context");
                    assertEquals(0,city.placementSurface(x+16,z,ground,water,0).trees());
                    Object nextInput=field(job,"treeInput").get(job);
                    assertNotNull(nextInput);
                    assertNotSame(shoreInput,nextInput,"moving chunks releases the previous shore context");
                    assertEquals(0,city.placementSurface(x,z,ground,water,0).trees());
                    assertNotSame(shoreInput,field(job,"treeInput").get(job),"large contexts are not retained per chunk");
                    assertNotSame(nextInput,field(job,"treeInput").get(job));
                    assertEquals(2,((Map<?,?>)inputs).size(),"small refined inputs can still be reused");
                    assertEquals(0,cache.size());

                    assertFalse(city.allowsLanding(x,z));
                    CityPlan canonical=cache.get(key);
                    assertNotNull(canonical,"landing must still build a complete near plan");
                    assertNotNull(canonical.cells[255],"the far tree must not publish a partial plan");
                    field(job,"treeFeatures").set(job,null);
                    field(job,"treeInput").set(job,null);
                    assertEquals(0,city.placementSurface(x,z,ground,water,0).trees());
                    assertNull(field(job,"treeFeatures").get(job),"cached canonical plans take precedence");
                    assertNull(field(job,"treeInput").get(job));
                } finally { jobs(city).remove(); cache.clear(); }
            }
        }
    }

    @Test void singleTreePathIsLimitedToCompletedMappedFinalJobs() throws Exception {
        byte[] tile = writeMappedBuilding(12);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.TREE_COVER)) {
            for (var style : CityEarthGenerator.Style.values()) {
                if (style == CityEarthGenerator.Style.URBAN_V5) OvertureFixture.empty(save, 8192, 8192, tile);
                CityEarthGenerator city=city(map,EarthSettings.at(0,0),style,true);
                int x=80,z=80,ground=city.land(x,z),water=city.water(x,z);
                assertTrue(city.surface(x,z,ground,water,0).trees() > 0);
                // No job, L0, coarse final, preview, nested probe, overlay, incomplete ground and surface.
                for (int mode=0; mode<8; mode++) {
                    Object job=mode == 0 ? null : begin(city,mode == 1 ? 0 : mode == 2 ? 4 : 2,0,0,mode == 3);
                    try {
                        if (job != null) {
                            completeSampling(job);
                            if (mode == 4) field(job,"depth").setInt(job,1);
                            if (mode == 5) field(job,"sampling").setBoolean(job,false);
                            if (mode == 6) field(job,"groundCursor").setInt(job,323);
                            if (mode == 7) field(job,"surfaceCursor").setInt(job,255);
                        }
                        assertEquals(0,city.placementSurface(x,z,ground,water,0).trees());
                        assertEquals(1,plans(city).size(),style+" mode "+mode+" needs the canonical path");
                        if (job != null) {
                            assertNull(field(job,"treeFeatures").get(job),style+" mode "+mode);
                            assertNull(field(job,"treeInput").get(job),style+" mode "+mode);
                        }
                    } finally { jobs(city).remove(); plans(city).clear(); }
                }
                // Even a completed eligible job must keep V1/V2 on their original path.
                if (!city.horizonCities()) {
                    Object job=begin(city,2,0,0,false);
                    try {
                        completeSampling(job);
                        assertEquals(0,city.placementSurface(x,z,ground,water,0).trees());
                        assertEquals(1,plans(city).size());
                        assertNull(field(job,"treeFeatures").get(job));
                        assertNull(field(job,"treeInput").get(job));
                    } finally { jobs(city).remove(); plans(city).clear(); }
                }
            }
        }
    }

    @Test void incompleteTreeInputsAreRetriedAndNeverPublishNearPlans() throws Exception {
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.TREE_COVER)) {
            CityEarthGenerator city=city(map,EarthSettings.at(0,0),CityEarthGenerator.Style.HORIZON_V3,true);
            int x=80,z=80,ground=city.land(x,z),water=city.water(x,z);
            assertTrue(city.surface(x,z,ground,water,0).trees() > 0);
            Object job=begin(city,2,0,0,false);
            try {
                completeSampling(job);
                assertThrows(MissingTerrainException.class,() -> city.placementSurface(x,z,ground,water,0));
                assertEquals(0,field(job,"depth").getInt(job));
                assertEquals(0,((Map<?,?>)field(job,"treeFeatures").get(job)).size());
                assertNull(field(job,"treeInput").get(job),"failed context must not be retained");
                assertEquals(0,plans(city).size());
                writeMappedBuilding(12);
                assertEquals(0,city.placementSurface(x,z,ground,water,0).trees(),"retry must use newly complete evidence");
                assertEquals(1,((Map<?,?>)field(job,"treeFeatures").get(job)).size());
                assertNotNull(field(job,"treeInput").get(job));
                assertEquals(0,plans(city).size());
            } finally { jobs(city).remove(); }
        }
    }

    @Test void v5TreeProbeUsesOnlyItsOwnInputAndLeavesTheFarSamplerAlone() throws Exception {
        try (var tiles = new TerrariumTileSource(save.toUri(), null, false, 16, 1, Duration.ofSeconds(1))) {
            var city = new CityEarthGenerator(42, biomes, EarthSettings.at(0, 0), tiles,
                    null, null, null, null, null, save, false, CityEarthGenerator.Style.URBAN_V5);
            var job = begin(city, 2, 0, 0, false);
            try {
                completeSampling(job);
                var empty = new CitySource.Features(List.of(), List.of());
                field(job, "treeFeatures").set(job, new java.util.HashMap<>(Map.of(0L, empty)));
                var probe = CityEarthGenerator.class.getDeclaredMethod("placementCell", int.class, int.class);
                probe.setAccessible(true);
                assertNull(probe.invoke(city, 0, 0));
                assertNotNull(field(job, "treeInput").get(job));
                assertEquals(0, plans(city).size());
                var cache = city.gradeInputs();
                assertEquals(0, ((RotatingCache<?, ?>)field(cache, "inputs").get(cache)).size());
                assertEquals(0, field(job, "depth").getInt(job));
                assertEquals(324, field(job, "groundCursor").getInt(job));
                assertEquals(256, field(job, "surfaceCursor").getInt(job));
            } finally { jobs(city).remove(); }
        }
    }

    private static void completeSampling(Object job) throws Exception {
        field(job,"groundCursor").setInt(job,324);
        field(job,"surfaceCursor").setInt(job,256);
    }

    @SuppressWarnings("unchecked")
    private static RotatingCache<Long,CityPlan> plans(CityEarthGenerator city) throws Exception {
        return (RotatingCache<Long,CityPlan>)field(city,"plans").get(city);
    }

    @Test void failedJobsRemoveStateAndNestedJobsRestoreTheirCaller() throws Exception {
        try (var missing = new TerrariumTileSource(URI.create("http://127.0.0.1:1/"), null, false,
                16, 1, Duration.ofSeconds(1))) {
            CityEarthGenerator city = new CityEarthGenerator(1234L, biomes, EarthSettings.at(0,0), missing,
                    null, null, null, null, null, save, false, CityEarthGenerator.Style.HORIZON_V3);
            for (int kind = 0; kind < 3; kind++) {
                final int mode = kind;
                assertThrows(MissingTerrainException.class, () -> {
                    if (mode == 0) city.farColumn(4, 0, 0, new FarColumn());
                    else if (mode == 1) city.farColumnCompact(4, 0, 0, new FarColumn());
                    else city.farPreview(4, 0, 0, new FarColumn());
                });
                assertNull(jobs(city).get(), "failure leaked job state for entry point " + kind);
            }
        }
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(map, EarthSettings.at(.2,.2), CityEarthGenerator.Style.HORIZON_V3, true);
            Object parent = begin(city, 3, 0, 0, false);
            try {
                city.farColumnCompact(4, Math.floorDiv(map.homeX, 256), Math.floorDiv(map.homeZ, 256), new FarColumn());
                assertSame(parent, jobs(city).get());
                assertEquals(0, field(parent, "groundCursor").getInt(parent));
            } finally { jobs(city).remove(); }
        }
    }

    @Test void latticeCacheIsLevelSpecificAndNestedOrOutOfOrderProbesStayBare() throws Exception {
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(map, EarthSettings.at(.2,.2), CityEarthGenerator.Style.HORIZON_V3, true);
            int level = 3, step = 1 << level;
            int cx = Math.floorDiv(map.homeX, 16 * step), cz = Math.floorDiv(map.homeZ, 16 * step);
            int west = cx * 16 * step - step + step / 2, north = cz * 16 * step - step + step / 2;
            Object job = begin(city, level, cx, cz, false);
            try {
                int[] sample = new int[2], expected = new int[2];
                city.farGround(level + 1, west, north, sample);
                city.farGround(level, west + step, north, sample);
                Field depth = field(job, "depth");
                depth.setInt(job, 1);
                city.farGround(level, west, north, sample);
                depth.setInt(job, 0);
                assertEquals(0, field(job, "groundCursor").getInt(job));
                for (int row = 0; row < 18; row++) for (int col = 0; col < 18; col++) {
                    int x = west + col * step, z = north + row * step;
                    city.farGround(level, x, z, sample);
                    map.generator.farGround(level, x, z, expected);
                    assertArrayEquals(expected, sample);
                }
                assertEquals(324, field(job, "groundCursor").getInt(job));
                CityPlan.Terrain shore = city.shoreTerrain(step);
                assertSame(job, field(shore, "job").get(shore));
                for (int row = 0; row < 18; row++) for (int col = 0; col < 18; col++) {
                    int x = west + col * step, z = north + row * step;
                    map.generator.farGround(level, x, z, expected);
                    assertEquals(expected[0], shore.land(x,z));
                    assertEquals(expected[1], shore.water(x,z));
                }
                assertNull(field(shore, "misses").get(shore), "lattice hits need no boxed miss cache");
                for (int[] point : new int[][]{{west + 1,north}, {west - step,north}, {west + 18 * step,north}}) {
                    map.generator.farGround(level, point[0], point[1], expected);
                    assertEquals(expected[0], shore.land(point[0],point[1]));
                    assertEquals(expected[1], shore.water(point[0],point[1]));
                }
                CityPlan.Terrain otherLevel = city.shoreTerrain(step / 2);
                assertNull(field(otherLevel, "job").get(otherLevel));
                map.generator.farGround(level - 1, west, north, expected);
                assertEquals(expected[0], otherLevel.land(west,north));
            } finally { jobs(city).remove(); }

            // Exercise the coarse raise guard directly: even a matching coordinate at depth 1 is a probe.
            int coarse = 4, x0 = Math.floorDiv(map.homeX, 256) * 256 - 8;
            int z0 = Math.floorDiv(map.homeZ, 256) * 256 - 8;
            Object coarseJob = begin(city, coarse, Math.floorDiv(map.homeX, 256), Math.floorDiv(map.homeZ, 256), false);
            try {
                Field depth = field(coarseJob, "depth");
                depth.setInt(coarseJob, 1);
                assertBareProbe(city, map.generator, coarse, x0, z0, false);
                depth.setInt(coarseJob, 0);
                assertBareProbe(city, map.generator, coarse + 1, x0, z0, false);
                assertBareProbe(city, map.generator, coarse, x0 + 16, z0, false);
                int[] raised = new int[2], bare = new int[2];
                city.farGround(coarse, x0, z0, raised);
                map.generator.farGround(coarse, x0, z0, bare);
                assertTrue(raised[0] > bare[0]);
                assertEquals(bare[1], raised[1]);
            } finally { jobs(city).remove(); }
        }
    }

    @Test void skylineBoundaryKeepsNaturalSurfacesAndClippedSlopes() throws Exception {
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, .2, .2,
                (x,z) -> z > 64 ? -4000 : 23,
                (x,z) -> z > 64 ? WorldCoverSource.WATER
                        : x < 0 ? WorldCoverSource.BUILT_UP : WorldCoverSource.TREE_COVER)) {
            EarthSettings settings = EarthSettings.at(.2,.2);
            CityEarthGenerator city = city(map, settings, CityEarthGenerator.Style.HORIZON_V3, true);
            // Match city-enabled biome rules without starting a skyline sampling job.
            CityEarthGenerator control = city(map, settings, CityEarthGenerator.Style.HORIZON_V3, true);
            int roofs = 0, naturalCells = 0, changedSlopes = 0, clippedBeds = 0;
            for (boolean preview : new boolean[]{false, true}) {
                for (int level = preview ? 0 : 4; level <= 8; level++) {
                    int step = 1 << level, width = 16 * step;
                    int cx = Math.floorDiv(map.homeX, width), cz = Math.floorDiv(map.homeZ, width);
                    int x0 = cx * width, z0 = cz * width;
                    Object job = begin(city, level, cx, cz, preview);
                    try {
                        int[] natural = new int[324], raised = new int[324], water = new int[324];
                        int[] actual = new int[2], expected = new int[2];
                        for (int row = 0; row < 18; row++) for (int col = 0; col < 18; col++) {
                            int x = x0 + (col - 1) * step + step / 2;
                            int z = z0 + (row - 1) * step + step / 2;
                            if (preview) {
                                city.previewGround(level, x, z, actual);
                                control.previewGround(level, x, z, expected);
                            } else {
                                city.farGround(level, x, z, actual);
                                control.farGround(level, x, z, expected);
                            }
                            int index = row * 18 + col;
                            int floor = expected[1] == EarthGenerator.DRY ? Integer.MIN_VALUE : expected[1] - width;
                            natural[index] = Math.max(expected[0], floor);
                            raised[index] = Math.max(actual[0], floor);
                            water[index] = expected[1];
                            assertEquals(expected[1], actual[1], "skyline must preserve water");
                            if (expected[0] < floor) clippedBeds++;
                        }
                        assertArrayEquals(natural, (int[]) field(job, "naturalGround").get(job));
                        Method naturalSlope = job.getClass().getDeclaredMethod("naturalSlope", int.class);
                        naturalSlope.setAccessible(true);
                        for (int row = 0; row < 16; row++) for (int col = 0; col < 16; col++) {
                            int index = (row + 1) * 18 + col + 1;
                            int x = x0 + col * step + step / 2, z = z0 + row * step + step / 2;
                            int slope = latticeSlope(natural, index, step);
                            int roofSlope = latticeSlope(raised, index, step);
                            assertEquals(slope, (int) naturalSlope.invoke(job, index));
                            var expectedSurface = preview
                                    ? control.previewSurface(level, x, z, natural[index], water[index], slope)
                                    : control.farSurface(level, x, z, natural[index], water[index], slope);
                            var actualSurface = preview
                                    ? city.previewSurface(level, x, z, raised[index], water[index], roofSlope)
                                    : city.farSurface(level, x, z, raised[index], water[index], roofSlope);
                            if (raised[index] == natural[index]) {
                                assertEquals(expectedSurface, actualSurface,
                                        "natural material, biome and vegetation at L" + level + " cell " + col + "," + row);
                                naturalCells++;
                                if (slope != roofSlope) changedSlopes++;
                            } else {
                                assertEquals(expectedSurface.biome(), actualSurface.biome(), "roof retains natural biome");
                                assertEquals(0, actualSurface.trees(), "roof suppresses canopy");
                                roofs++;
                            }
                        }
                    } finally { jobs(city).remove(); }
                }
            }
            assertTrue(roofs > 0, "fixture needs raised city cells");
            assertTrue(naturalCells > 0, "fixture needs undeveloped neighbours");
            assertTrue(changedSlopes > 0, "roof heights must perturb neighbouring slopes in the fixture");
            assertTrue(clippedBeds > 0, "fixture must exercise the engine's deep-bed clipping");
        }
    }

    private static int latticeSlope(int[] heights, int index, int step) {
        return (Math.abs(heights[index + 1] - heights[index - 1])
                + Math.abs(heights[index + 18] - heights[index - 18])) / step;
    }

    private static void assertLegacyPaving(FarColumn out, int level) {
        // Legacy city terrain is flat paving here; wilderness would draw a raised tree canopy.
        int ground = EarthGenerator.SEA + 23;
        assertEquals(ground, highest(out, level), 1.0 / Far.DROP_UNIT);
        var stack = sections(out);
        int row = Math.floorDiv(ground, 1 << level) - out.bottom * 16;
        var surface = stack.get(row >> 4);
        assertNotNull(surface);
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            var top = surface.getBlockState(x, row & 15, z);
            assertTrue(top.is(Blocks.ANDESITE) || top.is(Blocks.SMOOTH_SANDSTONE), "legacy paving");
            assertTrue(surface.getNoiseBiome(x >> 2, (row & 15) >> 2, z >> 2).is(Biomes.PLAINS));
        }
    }

    private static void assertBareProbe(CityEarthGenerator city, EarthGenerator base, int level,
                                        int x, int z, boolean preview) {
        int[] actual = new int[2], expected = new int[2];
        if (preview) {
            city.previewGround(level,x,z,actual);
            base.previewGround(level,x,z,expected);
        } else {
            city.farGround(level,x,z,actual);
            base.farGround(level,x,z,expected);
        }
        assertArrayEquals(expected, actual, "ordinary probes must retain the original ground/water pair");
    }

    @SuppressWarnings("unchecked")
    private static ThreadLocal<Object> jobs(CityEarthGenerator city) throws Exception {
        return (ThreadLocal<Object>) field(city, "farJob").get(city);
    }
    private static Object begin(CityEarthGenerator city, int level, int cx, int cz, boolean preview) throws Exception {
        Method begin = CityEarthGenerator.class.getDeclaredMethod("beginFarJob", int.class, int.class, int.class, boolean.class);
        begin.setAccessible(true);
        return begin.invoke(city, level, cx, cz, preview);
    }
    private static Field field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static List<LevelChunkSection> sections(FarColumn out) {
        return out.packet != null && out.sections.isEmpty()
                ? out.packet.materialize(biomes.asHolderIdMap()) : out.sections;
    }
    private static double highest(FarColumn out, int level) {
        var sections = out.sections;
        int step = 1 << level;
        double highest = Double.NEGATIVE_INFINITY;
        for (int cell = 0; cell < 256; cell++) {
            int row = -1;
            if (out.packet != null && out.sections.isEmpty()) row = out.packet.top(cell, state -> !state.isAir());
            else {
                for (int section = sections.size() - 1; section >= 0 && row < 0; section--) {
                    var dense = sections.get(section);
                    if (dense == null) continue;
                    for (int y = 15; y >= 0; y--) if (!dense.getBlockState(cell & 15,y,cell >> 4).isAir()) {
                        row = section * 16 + y;
                        break;
                    }
                }
            }
            if (row >= 0) highest = Math.max(highest, (out.bottom * 16 + row) * (double) step
                    + step - 1 - Short.toUnsignedInt(out.drops[cell]) / (double) Far.DROP_UNIT);
        }
        return highest;
    }
    private static void assertEquivalent(FarColumn a, FarColumn b) {
        assertEquals(a.bottom, b.bottom);
        assertArrayEquals(a.drops, b.drops);
        var left = sections(a);
        var right = sections(b);
        assertEquals(left.size(), right.size(), "section count");
        int count = left.size();
        for (int section = 0; section < count; section++) {
            var p = section < left.size() ? left.get(section) : null;
            var q = section < right.size() ? right.get(section) : null;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var stateP = p == null ? Blocks.AIR.defaultBlockState() : p.getBlockState(x,y,z);
                var stateQ = q == null ? Blocks.AIR.defaultBlockState() : q.getBlockState(x,y,z);
                assertEquals(stateP, stateQ);
            }
            if (p != null && !p.hasOnlyAir()) {
                assertNotNull(q, "nonempty section must retain its biomes");
                for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++)
                    assertEquals(p.getNoiseBiome(x,y,z), q.getNoiseBiome(x,y,z));
            }
        }
    }

    @Test void urbanFootprintBlocksRootsInBothTreePlacementPaths() throws Exception {
        writeMappedBuilding(12);
        try (var map = new EarthShorelineTest.SyntheticWorld(biomes, -.2, .2,
                (x,z) -> 23, (x,z) -> WorldCoverSource.TREE_COVER)) {
            var city = city(map, EarthSettings.at(0,0), CityEarthGenerator.Style.URBAN_V4, true);
            int x = 80, z = 80, ground = city.land(x,z), water = city.water(x,z);
            assertTrue(city.surface(x,z,ground,water,0).trees() > 0);
            Object job = begin(city, 2, 0, 0, false);
            try {
                completeSampling(job);
                assertEquals(0, city.placementSurface(x,z,ground,water,0).trees());
                assertEquals(0, plans(city).size());
            } finally { jobs(city).remove(); }
            assertEquals(0, city.placementSurface(x,z,ground,water,0).trees());
            int roof = city.skyTopY(x,z);
            assertTrue(roof > ground);
            for (int cy = (roof + 1) >> 4; cy <= (roof + 40) >> 4; cy++) {
                var section = city.generateZoom(x >> 4, cy, z >> 4);
                for (int y = Math.max(roof + 1, cy * 16); y <= Math.min(roof + 40, cy * 16 + 15); y++)
                    assertTrue(section.getBlockState(x & 15, y & 15, z & 15).isAir(), "above roof at " + y);
            }
        }
    }
}
