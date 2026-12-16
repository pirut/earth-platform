package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CityUrbanDataTest {
    private static final double UNIT = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);

    @Test void parserAddsOnlyV4CoverAndExposedWaterways() throws Exception {
        var mvt = new Mvt();
        var lines = mvt.layer("waterway");
        for (String kind : List.of("river", "stream", "canal"))
            lines.line(Map.of("class", kind), new int[]{200, 200, 500, 200});
        for (var tags : List.<Map<String, Object>>of(
                Map.of("brunnel", "tunnel"), Map.of("brunnel", "culvert"), Map.of("brunnel", "covered"),
                Map.of("tunnel", "yes"), Map.of("covered", "yes"), Map.of("culvert", 1),
                Map.of("intermittent", "yes"), Map.of("intermittent", 1), Map.of("layer", -1))) {
            var t = new LinkedHashMap<String, Object>(tags); t.put("class", "stream");
            lines.line(t, new int[]{200, 250, 500, 250});
        }
        mvt.layer("landcover").polygon(Map.of("class", "wood"), rect(100, 100, 300, 300))
                .polygon(Map.of("class", "forest"), rect(400, 100, 600, 300));
        mvt.layer("landuse").polygon(Map.of("class", "park"), rect(100, 400, 300, 600));
        mvt.layer("park").polygon(Map.of("class", "public_park"), rect(400, 400, 600, 600));
        byte[] bytes = mvt.build();
        var legacy = CityTile.read(bytes);
        assertEquals(1, legacy.areas.size());
        assertEquals(GRASS, legacy.areas.getFirst().flags());
        assertTrue(legacy.strokes.isEmpty());
        var urban = CityTile.read(bytes, true);
        assertEquals(4, urban.areas.size());
        assertEquals(3, urban.strokes.size());
        assertTrue(urban.strokes.stream().allMatch(s -> s.flags() == WATERWAY));
        assertEquals(WOOD, urban.areas.getFirst().flags());
        assertEquals(GRASS | PARK, urban.areas.get(2).flags());
    }

    @Test void fineCoarseAndNonMercatorRetainEveryBit(@TempDir Path world) throws Exception {
        byte[] bytes = new Mvt().layer("landcover")
                .polygon(Map.of("class", "wood"), rect(100, 100, 900, 900))
                .layer("landuse").polygon(Map.of("class", "park"), rect(100, 100, 900, 900))
                .layer("waterway").line(Map.of("class", "stream"), new int[]{100, 400, 900, 400})
                .layer("transportation").line(Map.of("class", "pier"), new int[]{100, 400, 900, 400})
                .build();
        CityFixture.write(world, 8192, 8192, bytes);
        int x = (int) (400 * UNIT), z = x;
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var fine = urban.query(x, z, 16, true).waterfront();
        var coarse = urban.query(x, z, 64, true).waterfront();
        var rotated = new CitySource(world, new Transposed(), false, null, true).query(z, x, 64, true).waterfront();
        assertEquals(WOOD | GRASS | PARK | WATERWAY | PIER, fine.flags(x, z));
        assertTrue(fine.has(x, z, WATERWAY));
        assertFalse(fine.has(x, z + 4, WATERWAY), "Waterways must not use the broad parking radius");
        for (int dz = -10; dz < 16; dz++) for (int dx = -10; dx < 16; dx++) {
            int expected = fine.flags(x + dx, z + dz);
            assertEquals(expected, coarse.flags(x + dx, z + dz));
            assertEquals(expected, rotated.flags(z + dz, x + dx));
            for (int flag : new int[]{WOOD, PARK, WATERWAY, PIER}) {
                assertEquals((expected & flag) != 0, fine.has(x + dx, z + dz, flag));
                if ((expected & flag) != 0) {
                    assertTrue(coarse.mayHave(x + dx, z + dz, x + dx + 1, z + dz + 1, flag));
                    assertTrue(rotated.mayHave(z + dz, x + dx, z + dz + 1, x + dx + 1, flag));
                }
            }
        }
        var v3 = new CitySource(world, MercatorGrid.UNIT, false, null).query(x, z, 16, true).waterfront();
        assertEquals(GRASS | PIER, v3.flags(x, z));
        assertFalse(v3.mayHave(WOOD | PARK | WATERWAY));
        assertSame(EMPTY, urban.query(x, z, 16).waterfront());
    }

    @Test void contextCrossesBinsAtEveryQueryStepWithoutChangingRoads(@TempDir Path world) throws Exception {
        byte[] bytes = new Mvt().layer("building")
                .polygon(Map.of("render_height", 12), rect(90, 180, 104, 200))
                .layer("transportation").line(Map.of("class", "minor"), new int[]{80, 190, 250, 190}).build();
        CityFixture.write(world, 8192, 8192, bytes);
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null);
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int step : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512}) {
            var old = legacy.query(64, 100, step);
            var now = urban.query(64, 100, step);
            assertTrue(old.buildings().isEmpty());
            assertEquals(1, now.buildings().size(), "12 block context across bin at step " + step);
            assertEquals(old.roads(), now.roads());
        }
    }

    @Test void contextAtClippedTileEdgeDoesNotFetchNeighbourOrRewriteSnapshot(@TempDir Path world) throws Exception {
        // The view and its existing road margin stay east of x=0. The halo-only building is clipped west.
        byte[] bytes = CityFixture.building(12, rect(-64, 180, 20, 210));
        CityFixture.write(world, 8192, 8192, bytes);
        Path saved = world.resolve("cities").resolve(CitySource.ID).resolve("8192/8192.mvt.gz");
        byte[] before = Files.readAllBytes(saved);
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int width : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512})
            assertEquals(1, source.query(20, 100, width).buildings().size());
        assertArrayEquals(before, Files.readAllBytes(saved));
        try (var files = Files.walk(world)) {
            assertEquals(1, files.filter(p -> p.toString().endsWith(".mvt.gz")).count());
        }
    }

    @Test void contextIncludesBothSidesOfAnExistingTileSeamAtEveryStep(@TempDir Path world) throws Exception {
        CityFixture.write(world, 8191, 8192, CityFixture.building(12, rect(4080, 180, 4092, 210)));
        CityFixture.write(world, 8192, 8192, CityFixture.building(12, rect(8, 180, 24, 210)));
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int width : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512})
            assertEquals(2, source.query(2, 100, width).buildings().size(), "Tile seam context at " + width);
        assertTrue(new CitySource(world, MercatorGrid.UNIT, false, null).query(2, 100, 1).buildings().isEmpty());
    }

    private static void savedTower(Path world, int y, int[] ring) throws Exception {
        byte[] bytes = new Mvt().layer("building").polygon(7, Map.of("render_height", 42), ring).build();
        CityFixture.write(world, 8192, y, bytes);
        OvertureFixture.empty(world, 8192, y, bytes);
    }

    @Test void v5UsesTheUncutTowerFromEitherCoreAndTheHaloInEitherOrder(@TempDir Path world) throws Exception {
        // The north tile cuts the two sloping walls at x=283.65 and 250.32, rounding outwards.
        savedTower(world, 8191, new int[]{200,4120, 215,4104, 284,4160, 250,4160});
        savedTower(world, 8192, new int[]{200,24, 215,8, 291,70, 278,86});
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var whole = legacy.query(130, 32, 16).buildings().getFirst();
        var union = legacy.query(130, 0, 16).buildings().getFirst();
        assertEquals(whole.id(), union.id());
        assertFalse(union.shape().complete(), "V4 retains the rounded cut");
        assertTrue(union.rings().getFirst().length > whole.rings().getFirst().length);
        for (int[] order : new int[][]{{56, 32, 0}, {0, 32, 56}}) {
            var source = new CitySource(world, MercatorGrid.UNIT, false, null, true, true);
            for (int z : order) {
                var lots = source.query(130, z, 16).buildings();
                assertEquals(1, lots.size());
                var tower = lots.getFirst();
                assertEquals(whole.id(), tower.id());
                assertEquals(whole.shape(), tower.shape());
                assertArrayEquals(whole.rings().getFirst(), tower.rings().getFirst());
            }
        }
    }

    @Test void v5KeepsRealExtensionsEvenWithinTheSameBounds(@TempDir Path world) throws Exception {
        savedTower(world, 8191, new int[]{200,4120, 215,4104, 268,4130, 284,4160, 250,4160});
        savedTower(world, 8192, new int[]{200,24, 215,8, 291,70, 278,86});
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true, true);
        var joined = source.query(130, 0, 16).buildings();
        assertEquals(1, joined.size());
        assertTrue(Arrays.stream(joined.getFirst().rings().getFirst()).anyMatch(x -> x == 268 * UNIT));

        Path split = world.resolve("split");
        savedTower(split, 8191, rect(200, 3976, 280, 4160));
        savedTower(split, 8192, rect(200, -64, 280, 120));
        var across = new CitySource(split, MercatorGrid.UNIT, false, null, true, true);
        for (int z : new int[]{-64, 48}) {
            var lots = across.query(130, z, 16).buildings();
            assertEquals(1, lots.size());
            double[] ring = lots.getFirst().rings().getFirst();
            assertTrue(Arrays.stream(ring).anyMatch(v -> v == -120 * UNIT));
            assertTrue(Arrays.stream(ring).anyMatch(v -> v == 120 * UNIT));
            assertTrue(lots.getFirst().shape().complete());
        }
    }

    @Test void v5HaloCannotRequireAMissingTile(@TempDir Path world) throws Exception {
        savedTower(world, 8192, rect(200, -64, 280, 20));
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true, true);
        var halo = source.query(130, 20, 16).buildings();
        assertEquals(1, halo.size());
        assertFalse(halo.getFirst().shape().complete());
    }

    @Test void groupedBuildingIdsChangeAcrossTilesButNotTheJoinedFootprint(@TempDir Path world) throws Exception {
        // Each tile groups two neighbouring buildings under one local feature ID.
        // Their shared wall must not count as overlap.
        for (int x = -1; x <= 0; x++) for (int z = -1; z <= 0; z++) {
            int left = x < 0 ? 3976 : -64, right = x < 0 ? 4160 : 120;
            int north = z < 0 ? 3976 : -64, south = z < 0 ? 4160 : 120;
            int wall = x < 0 ? 4096 : 0;
            var tile = new Mvt().layer("building").polygon(10 + 2 * x + z, Map.of("render_height", 12),
                    rect(left, north, wall, south), rect(wall, north, right, south)).build();
            CityFixture.write(world, 8192 + x, 8192 + z, tile);
        }
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null);
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var expected = legacy.query(-80, -80, 160).buildings();
        assertEquals(2, expected.size());
        for (int x : new int[]{-60, 52}) for (int z : new int[]{-60, 52}) {
            var buildings = urban.query(x, z, 8).buildings();
            assertEquals(1, buildings.size());
            var house = buildings.getFirst();
            assertEquals(legacy.query(x, z, 8).buildings().getFirst().id(), house.id());
            assertEquals(new CitySource.BuildingShape(0, false, true), house.shape());
        }
        var both = urban.query(-80, -80, 160).buildings();
        assertEquals(expected.stream().map(CitySource.Building::id).sorted().toList(),
                both.stream().map(CitySource.Building::id).sorted().toList());
    }

    @Test void industrialZoneOnEitherSideOfSeamKeepsOneWarehouse(@TempDir Path world) throws Exception {
        for (boolean zoneOnWhole : List.of(false, true)) {
            Path dir = world.resolve(zoneOnWhole ? "whole" : "cut");
            var west = new Mvt().layer("building").polygon(7, Map.of("render_height", 10),
                    rect(3956, 180, 4128, 260));
            var east = new Mvt().layer("building").polygon(9, Map.of("render_height", 10),
                    rect(-64, 180, 32, 260));
            // Only one tile has industrial land use. The grouped building IDs differ.
            (zoneOnWhole ? west : east).layer("landuse").polygon(Map.of("class", "industrial"),
                    rect(-64, 150, 4160, 300));
            CityFixture.write(dir, 8191, 8192, west.build());
            CityFixture.write(dir, 8192, 8192, east.build());
            var source = new CitySource(dir, MercatorGrid.UNIT, false, null, true);
            var lots = source.query(-8, 120, 16).buildings();
            assertEquals(1, lots.size(), dir.toString());
            var legacy = new CitySource(dir, MercatorGrid.UNIT, false, null);
            assertEquals(legacy.query(-8, 120, 16).buildings().getFirst().id(), lots.getFirst().id());
            assertEquals(new CitySource.BuildingShape(0, false, true), lots.getFirst().shape());
        }
    }

    @Test void mixedHaloJoinKeepsTheUnresolvedCutOnAnIdlessFragment(@TempDir Path world) throws Exception {
        CityFixture.write(world, 8191, 8191, new Mvt().layer("building").polygon(7, Map.of("render_height", 24),
                rect(3896, 3896, 4160, 3956)).build());
        CityFixture.write(world, 8192, 8191, CityFixture.building(24,
                new int[]{-64,3896, 200,3896, 200,4160, 140,4160, 140,3956, -64,3956}));
        // Only the halo sees the two northern fragments. The missing southern tile must stay unread.
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var halo = source.query(-4, -132, 8).buildings();
        assertEquals(1, halo.size());
        assertEquals(new CitySource.BuildingShape(0, false, false), halo.getFirst().shape());
    }

    @Test void visibleSeamLotStitchesWithoutDuplicatingHaloFragment(@TempDir Path world) throws Exception {
        for (int x = -1; x <= 0; x++) for (int z = -1; z <= 0; z++) {
            int left = x < 0 ? 4016 : -8, right = x < 0 ? 4104 : 80;
            int north = z < 0 ? 4016 : -8, south = z < 0 ? 4104 : 80;
            CityFixture.write(world, 8192 + x, 8192 + z, CityFixture.building(85,
                    rect(left, north, right, south)));
        }
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null, false);
        long expected = legacy.query(-36, -36, 72).buildings().getFirst().id();
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        // Query loads both southern tiles (road margin crosses x=0) while staying south of z=0.
        // The SW fragment ends at ~+4.78 (halo-only for x=10) while the SE fragment is visible.
        for (int[] box : new int[][]{{10, 20, 16}, {20, 10, 16}, {-26, 20, 16}, {10, -26, 16}}) {
            var list = urban.query(box[0], box[1], box[2]).buildings();
            assertEquals(1, list.size(), "No duplicated halo fragment at " + Arrays.toString(box));
            assertEquals(expected, list.getFirst().id());
        }
        // Repeat on a cold source to verify cache-independent deduplication when halo tile is visited first.
        var cold = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var fromCold = cold.query(10, 20, 16).buildings();
        assertEquals(1, fromCold.size());
        assertEquals(expected, fromCold.getFirst().id());
    }

    @Test void uShapedBuildingConnectedOutsideQueriedTilesDoesNotDuplicateHaloArm(@TempDir Path world) throws Exception {
        // West and east arms in z=8192 are connected only through the northern tiles z=8191.
        CityFixture.write(world, 8191, 8192, CityFixture.building(60, rect(4046, -8, 4088, 60)));
        CityFixture.write(world, 8191, 8191, CityFixture.building(60, rect(4046, 4046, 4104, 4104)));
        CityFixture.write(world, 8192, 8191, CityFixture.building(60, rect(-8, 4046, 70, 4104)));
        CityFixture.write(world, 8192, 8192, CityFixture.building(60, rect(28, -8, 70, 60)));
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        long fullId = urban.query(-40, -40, 96).buildings().getFirst().id();
        // Query at x=6, z=20, width=16: road margin crosses x=0 (loads 8191/8192 and 8192/8192)
        // while staying south of z=0 (8191/8191 and 8192/8191 are not queried).
        // West arm (~[-30, -4.8]) is halo-only; east arm (~[16.7, 41.8]) is visible.
        var cold = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var list = cold.query(6, 20, 16).buildings();
        assertEquals(1, list.size());
        assertEquals(fullId, list.getFirst().id());
    }

    @Test void haloOnlyClippedLotDoesNotFetchNeighbourOrContaminateStitchedCache(@TempDir Path world) throws Exception {
        // East fragment spans ~[-38.2, +29.9] in X and ~[107.5, 125.4] in Z; clipped west into 8191/8192.
        CityFixture.write(world, 8192, 8192, CityFixture.building(48, rect(-64, 180, 50, 210)));
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        // Halo-only query: x=38 stays well east of x=0 (road margin x-18=20) and >1 block east of +29.9.
        var haloCold = source.query(38, 100, 16).buildings();
        assertEquals(1, haloCold.size());
        long partialId = haloCold.getFirst().id();

        // Now supply the west neighbour tile and query the same source where the building is visible.
        CityFixture.write(world, 8191, 8192, CityFixture.building(48, rect(3950, 180, 4146, 210)));
        long expectedFullId = new CitySource(world, MercatorGrid.UNIT, false, null, false)
                .query(-30, 100, 72).buildings().getFirst().id();
        assertNotEquals(partialId, expectedFullId);
        // Visible query at x=22 stays inside 8192/8192 (road margin x-18=4 > 0) yet touches +29.9.
        var visible = source.query(22, 108, 16).buildings();
        assertEquals(1, visible.size());
        assertEquals(expectedFullId, visible.getFirst().id(), "Halo query must not contaminate stitched cache");
        // Re-running the halo-only query with a warm stitched cache stays deterministic.
        var haloWarm = source.query(38, 100, 16).buildings();
        assertEquals(1, haloWarm.size());
        assertEquals(partialId, haloWarm.getFirst().id());
    }

    @Test void visibleUrbanStitchRespectsTileEditionMatch(@TempDir Path world) throws Exception {
        CityFixture.write(world, 8192, 8192, CityFixture.building(48, rect(-64, 180, 50, 210)));
        writeWithEdition(world, 8191, 8192, "20260102_000000_pt",
                CityFixture.building(48, rect(3950, 180, 4146, 210)));
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null, false);
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var oldList = legacy.query(22, 108, 16).buildings();
        var newList = urban.query(22, 108, 16).buildings();
        assertEquals(1, oldList.size());
        assertEquals(1, newList.size());
        assertEquals(oldList.getFirst().id(), newList.getFirst().id());
    }

    private static final Map<String, Object> RUINS = Map.of("class", "castle", "subclass", "ruins");

    @Test void onlyV5MarksOneInteriorLotWithoutChangingGroupedIds(@TempDir Path world) throws Exception {
        var bytes = new Mvt().layer("poi").point(1, RUINS, 140, 140)
                .layer("building").polygon(7, Map.of(), rect(100, 100, 160, 160), rect(200, 100, 260, 160)).build();
        CityFixture.write(world, 8192, 8192, bytes);
        OvertureFixture.empty(world, 8192, 8192, bytes);
        var lots = new CitySource(world, MercatorGrid.UNIT, false, null, true, true).query(60, 60, 120).buildings();
        assertEquals(2, lots.size());
        assertEquals(CitySource.Use.RUINS, lots.getFirst().architecture().use());
        assertNull(lots.getLast().architecture());
        for (boolean urban : List.of(false, true)) {
            var old = new CitySource(world, MercatorGrid.UNIT, false, null, urban).query(60, 60, 120).buildings();
            assertEquals(old.stream().map(CitySource.Building::id).toList(), lots.stream().map(CitySource.Building::id).toList());
            assertTrue(old.stream().allMatch(b -> b.architecture() == null));
        }
    }

    @Test void ruinsFitLargeComplexesAndNarrowLots() throws Exception {
        for (int[] lot : List.of(rect(100, 100, 198, 294), rect(125, 193, 173, 201))) {
            var bytes = new Mvt().layer("building").polygon(Map.of(), lot)
                    .layer("poi").point(1, RUINS, 149, 197).build();
            var tile = CityTile.read(bytes, true, true);
            assertEquals(CitySource.Use.RUINS, tile.structures(6760).get(tile.buildings.getFirst()).use());
        }
        for (int[] lot : List.of(rect(100, 100, 300, 300), rect(125, 190, 145, 198),
                rect(125, 193, 173, 201))) {
            var bytes = new Mvt().layer("building").polygon(Map.of(), lot)
                    .layer("poi").point(1, RUINS, 135, 194).build();
            assertTrue(CityTile.read(bytes, true, true).structures(6760).isEmpty());
        }
    }

    @Test void separatelyLabelledRuinsMayShareASlantedWallOnly() throws Exception {
        int[] left = {100,100, 160,100, 140,160, 100,160};
        for (int shift : List.of(0, -1)) {
            int[] right = {160 + shift,100, 210,100, 210,160, 140 + shift,160};
            var bytes = new Mvt().layer("building").polygon(7, Map.of(), left, right)
                    .layer("poi").point(1, RUINS, 125, 130).point(2, RUINS, 180, 130).build();
            assertEquals(shift == 0 ? 2 : 0, CityTile.read(bytes, true, true).structures(8192).size());
            noRuins(new Mvt().layer("building").polygon(7, Map.of(), left, right)
                    .layer("poi").point(1, RUINS, 125, 130));
        }
    }

    @Test void ruinsNeedExplicitEvidenceAndAnUncontestedGroundLot() throws Exception {
        int[] lot = rect(100, 100, 160, 160);
        for (var tags : List.<Map<String, Object>>of(Map.of("class", "castle", "name", "Ruins"),
                Map.of("class", "monument"), Map.of("class", "attraction"),
                Map.of("class", "castle", "subclass", "castle"), Map.of("class", "shop", "subclass", "ruins"),
                Map.of("class", "castle", "subclass", "ruins", "level", 0),
                Map.of("class", "castle", "subclass", "ruins", "indoor", "yes"),
                Map.of("class", "castle", "subclass", "ruins", "layer", 1))) {
            noRuins(new Mvt().layer("building").polygon(Map.of(), lot).layer("poi").point(1, tags, 140, 140));
        }
        for (var buildings : List.of(
                new Mvt().layer("building").polygon(Map.of(), lot, new int[]{130,130, 130,150, 150,150, 150,130}),
                new Mvt().layer("building").polygon(Map.of(), lot, rect(120, 120, 190, 190)),
                new Mvt().layer("building").polygon(Map.of(), lot)
                        .polygon(Map.of("render_height", 9, "render_min_height", 5), rect(150, 150, 160, 160)),
                new Mvt().layer("building").polygon(Map.of(), lot).polygon(Map.of("hide_3d", 1), lot),
                new Mvt().layer("building").polygon(Map.of("render_height", 7), lot),
                new Mvt().layer("building").polygon(Map.of("render_min_height", 1), lot),
                new Mvt().layer("building").polygon(Map.of(), rect(64, 110, 160, 160)),
                new Mvt().layer("building").polygon(Map.of(), rect(139, 100, 180, 180)),
                new Mvt().layer("building").polygon(Map.of(), rect(100, 100, 400, 400)),
                new Mvt().layer("building").polygon(Map.of(), rect(200, 100, 260, 160)))) {
            noRuins(buildings.layer("poi").point(1, RUINS, 140, 140));
        }
        noRuins(new Mvt().layer("building").polygon(Map.of(), lot).layer("poi")
                .point(1, RUINS, 140, 140).point(2, Map.of("class", "shop"), 150, 150));
        noRuins(new Mvt().layer("building").polygon(7, Map.of(), lot).layer("poi")
                .point(1, RUINS, 140, 140).point(7, Map.of("class", "attraction", "subclass", "attraction",
                        "name:en", "Pyramid of Dawn"), 90, 90));
        noRuins(new Mvt().layer("building").polygon(7, Map.of(), lot).layer("poi")
                .point(1, RUINS, 140, 140).point(7, Map.of("class", "church"), 90, 90));
        noRuins(new Mvt().layer("building").polygon(7, Map.of(), lot, rect(200, 100, 260, 160)).layer("poi")
                .point(1, RUINS, 140, 140).point(7, Map.of("class", "church"), 240, 140));
    }

    private static void noRuins(Mvt.LayerBuilder poi) throws Exception {
        assertTrue(CityTile.read(poi.build(), true, true).structures(8192).values().stream()
                .noneMatch(p -> p.use() == CitySource.Use.RUINS));
    }

    @Test void matchedBuildingDetailsOverrideRuins(@TempDir Path world) throws Exception {
        var bytes = new Mvt().layer("building").polygon(7, Map.of(), rect(100, 100, 160, 160))
                .layer("poi").point(1, RUINS, 140, 140).build();
        CityFixture.write(world, 8192, 8192, bytes);
        var measured = new BuildingDetails("a", "", false, "house", "residential", 8, 2,
                "", "", "gabled", "", "", 2, List.of());
        var saves = new OvertureSnapshots(world, true,
                (x, y) -> new OvertureArchive.Tile("2026-01-01.0", OvertureArchive.Outcome.DATA, new byte[0]),
                (tile, data) -> Map.of(0, measured));
        saves.resolve(8192, 8192, "20260101_000000_pt", bytes, CityTile.read(bytes, true), () -> fail());
        var lot = new CitySource(world, MercatorGrid.UNIT, false, null, true, true).query(60, 60, 32).buildings().getFirst();
        assertNull(lot.architecture());
        assertEquals(measured, lot.details());
    }

    @Test void mergedBuildingIdCannotGiveTheWholeBlockOneUse() throws Exception {
        for (boolean first : List.of(true, false)) {
            var mvt = new Mvt();
            var poi = first ? mvt.layer("poi") : null;
            mvt.layer("building").polygon(7, Map.of("render_height", 10),
                    rect(100, 100, 180, 180), rect(200, 100, 280, 180), rect(300, 100, 380, 180));
            if (!first) poi = mvt.layer("poi");
            poi.point(7, Map.of("class", "place_of_worship", "subclass", "muslim"), 140, 140)
                    .point(9, Map.of("class", "library", "subclass", "library"), 240, 140);
            var tile = CityTile.read(mvt.build(), true);
            var parts = tile.structures(8192);
            assertEquals(2, parts.size());
            assertEquals(CitySource.Use.WORSHIP, parts.get(tile.buildings.get(0)).use());
            assertEquals(CitySource.Use.CIVIC, parts.get(tile.buildings.get(1)).use());
            assertFalse(parts.containsKey(tile.buildings.get(2)));
            assertSame(parts, tile.structures(8192));
            assertThrows(UnsupportedOperationException.class, parts::clear);
            assertTrue(CityTile.read(mvt.build(), false).structures(8192).isEmpty());
        }
    }

    @Test void oneExactIdTakesPriorityEvenIfItsLabelFallsInAnotherBuilding() throws Exception {
        var tile = CityTile.read(new Mvt().layer("building")
                .polygon(7, Map.of(), rect(100, 100, 180, 180))
                .polygon(8, Map.of(), rect(200, 100, 280, 180))
                .layer("poi").point(7, Map.of("class", "church"), 240, 140).build(), true);
        assertEquals(1, tile.structures(8192).size());
        assertEquals(CitySource.Use.WORSHIP, tile.structures(8192).get(tile.buildings.getFirst()).use());
    }

    @Test void pointNeedsOneCompleteGroundFloorAndRoomInsideItsWalls() throws Exception {
        int[] box = rect(100, 100, 180, 180);
        int[] court = {120, 120, 120, 160, 160, 160, 160, 120};
        for (var buildings : List.of(
                new Mvt().layer("building").polygon(Map.of(), box, court),
                new Mvt().layer("building").polygon(Map.of(), box, rect(130, 130, 190, 190)),
                new Mvt().layer("building").polygon(Map.of(), box)
                        .polygon(Map.of("render_min_height", 6, "render_height", 100), box),
                new Mvt().layer("building").polygon(Map.of("render_height", 60), box),
                new Mvt().layer("building").polygon(Map.of("render_min_height", 1), box),
                new Mvt().layer("building").polygon(Map.of(), rect(-64, 100, 180, 180)),
                new Mvt().layer("building").polygon(Map.of(), rect(130, 130, 150, 150)),
                new Mvt().layer("building").polygon(Map.of(), rect(139, 100, 210, 180)))) {
            var bytes = buildings.layer("poi").point(1, Map.of("class", "church"), 140, 140).build();
            assertTrue(CityTile.read(bytes, true).structures(8192).isEmpty());
        }
    }

    @Test void tenantsAndWeakClassesCannotIdentifyAHall() throws Exception {
        for (var tags : List.<Map<String, Object>>of(Map.of("class", "shop"), Map.of("class", "attraction"),
                Map.of("class", "library", "subclass", "books"), Map.of("class", "town_hall", "subclass", "community_centre"),
                Map.of("class", "church", "level", 0), Map.of("class", "library", "level", 1),
                Map.of("class", "church", "indoor", "yes"))) {
            var poi = new Mvt().layer("building").polygon(Map.of(), rect(100, 100, 180, 180))
                    .layer("poi").point(1, tags, 140, 140);
            assertTrue(CityTile.read(poi.build(), true).structures(8192).isEmpty(), tags.toString());
            poi.point(2, Map.of("class", "church"), 160, 160);
            assertTrue(CityTile.read(poi.build(), true).structures(8192).isEmpty(), tags.toString());
        }
        var exactShop = new Mvt().layer("building").polygon(1, Map.of(), rect(100, 100, 180, 180))
                .layer("poi").point(1, Map.of("class", "library", "subclass", "books"), 140, 140);
        assertTrue(CityTile.read(exactShop.build(), true).structures(8192).isEmpty());
    }

    @Test void levelZeroCanIdentifyAUniqueBuildingOrHiddenOutlineById() throws Exception {
        int[] hall = rect(100, 100, 180, 180);
        var bytes = new Mvt().layer("poi")
                .point(1, Map.of("class", "place_of_worship", "level", 0), 140, 140)
                .point(3, Map.of("class", "library", "level", "0"), 240, 140)
                .layer("building").polygon(1, Map.of("hide_3d", 1), hall)
                .polygon(2, Map.of("render_height", 14), hall)
                .polygon(3, Map.of(), rect(200, 100, 280, 180)).build();
        var tile = CityTile.read(bytes, true);
        assertEquals(1, tile.outlines.size());
        var parts = tile.structures(8192);
        assertEquals(CitySource.Use.WORSHIP, parts.get(tile.buildings.getFirst()).use());
        assertEquals(CitySource.Use.CIVIC, parts.get(tile.buildings.getLast()).use());
        assertTrue(CityTile.read(bytes, false).structures(8192).isEmpty());
    }

    @Test void floorLabelsStillRejectTenantsAndAmbiguousIds() throws Exception {
        int[] hall = rect(100, 100, 180, 180);
        for (var tags : List.<Map<String, Object>>of(Map.of("class", "church", "level", 1),
                Map.of("class", "church", "level", 0, "layer", 1),
                Map.of("class", "church", "level", 0, "indoor", "yes"),
                Map.of("class", "library", "level", 0, "subclass", "books"))) {
            var bytes = new Mvt().layer("building").polygon(1, Map.of(), hall)
                    .layer("poi").point(1, tags, 140, 140).build();
            assertTrue(CityTile.read(bytes, true).structures(8192).isEmpty(), tags.toString());
        }
        var merged = new Mvt().layer("building").polygon(1, Map.of(), hall, rect(200, 100, 280, 180))
                .layer("poi").point(1, Map.of("class", "church", "level", 0), 140, 140).build();
        assertTrue(CityTile.read(merged, true).structures(8192).isEmpty());
        var conflict = new Mvt().layer("building").polygon(1, Map.of(), hall)
                .layer("poi").point(1, Map.of("class", "church", "level", 0), 140, 140)
                .point(1, Map.of("class", "shop"), 140, 140).build();
        assertTrue(CityTile.read(conflict, true).structures(8192).isEmpty());
    }

    @Test void budgetExhaustionCannotLeaveAPartialMatch() throws Exception {
        var buildings = new Mvt().layer("building").polygon(Map.of(), rect(100, 100, 180, 180));
        // Exhaust the bin budget away from the label after its first apparent match.
        for (int i = 0; i < 600; i++) buildings.polygon(Map.of(), rect(200, 200, 4000, 4000));
        var bytes = buildings.layer("poi").point(1, Map.of("class", "church"), 140, 140).build();
        assertTrue(CityTile.read(bytes, true).structures(8192).isEmpty());
    }

    @Test void floorLabelsCannotDisplaceAnExactPyramidOrHiddenWorshipOutline() throws Exception {
        int[] hall = rect(100, 100, 180, 180);
        var bytes = new Mvt().layer("building")
                .polygon(1, Map.of("hide_3d", 1), hall)
                .polygon(2, Map.of("render_height", 14), hall)
                .polygon(3, Map.of("render_height", 20), rect(200, 100, 280, 180))
                .layer("poi").point(1, Map.of("class", "place_of_worship"), 140, 140)
                .point(4, Map.of("class", "shop"), 150, 150)
                .point(3, Map.of("class", "attraction", "subclass", "attraction", "level", 0,
                        "name", "Glass Pyramid"), 240, 140).build();
        var tile = CityTile.read(bytes, true);
        assertEquals(CitySource.Use.WORSHIP, tile.structures(8192).get(tile.buildings.getFirst()).use());
        assertTrue(tile.buildings.getLast().pyramid());
    }

    private static void writeWithEdition(Path world, int x, int y, String edition, byte[] bytes) throws Exception {
        Path dir = Files.createDirectories(world.resolve("cities").resolve(CitySource.ID).resolve(Integer.toString(x)));
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(dir.resolve(y + ".mvt.gz"))))) {
            out.writeUTF(edition);
            out.writeInt(bytes.length);
            out.write(bytes);
        }
    }

    private static int[] rect(int x0, int y0, int x1, int y1) {
        return new int[]{x0, y0, x1, y0, x1, y1, x0, y1};
    }

    /** Exercises the non-Mercator projection path with an exactly invertible rotated grid. */
    private static final class Transposed implements GlobeProjection {
        public String id() { return "test-transposed"; }
        public double metresPerBlock() { return 1; }
        public GeoPoint tryGeographic(double x, double z) { return MercatorGrid.UNIT.tryGeographic(z, x); }
        public double[] toBlock(double lat, double lon) {
            double[] p = MercatorGrid.UNIT.toBlock(lat, lon); return new double[]{p[1], p[0]};
        }
        public double groundMetresPerBlock(double x, double z) { return MercatorGrid.UNIT.groundMetresPerBlock(z, x); }
        public boolean wrapsEastWest() { return false; }
        public double worldWidthBlocks() { return MercatorGrid.UNIT.worldWidthBlocks(); }
        public double[] eastUnit(double x, double z) { return new double[]{0, 1}; }
    }
    /** Minimal MVT v2 encoder for synthetic unit-test tiles. */
    private static final class Mvt {
        private final List<LayerBuilder> layers = new ArrayList<>();

        LayerBuilder layer(String name) { return layer(name, CityTile.EXTENT); }

        LayerBuilder layer(String name, int extent) {
            LayerBuilder b = new LayerBuilder(this, name, extent);
            layers.add(b);
            return b;
        }

        byte[] build() {
            Msg tile = new Msg();
            for (LayerBuilder l : layers) tile.field(26, l.encode());
            return tile.toByteArray();
        }

        static final class LayerBuilder {
            final Mvt parent;
            final String name;
            final int extent;
            final Map<String, Integer> keys = new LinkedHashMap<>();
            final Map<Object, Integer> values = new LinkedHashMap<>();
            final List<Msg> features = new ArrayList<>();

            LayerBuilder(Mvt parent, String name, int extent) {
                this.parent = parent;
                this.name = name;
                this.extent = extent;
            }

            LayerBuilder layer(String next) { return parent.layer(next); }

            LayerBuilder point(int id, Map<String, Object> tags, int x, int y) {
                addFeature(id, 1, tags, new Msg().number(9).delta(x).delta(y));
                return this;
            }

            LayerBuilder polygon(Map<String, Object> tags, int[]... rings) {
                return polygon(0, tags, rings);
            }

            LayerBuilder polygon(int id, Map<String, Object> tags, int[]... rings) {
                Msg geom = new Msg();
                int x = 0, y = 0;
                for (int[] ring : rings) {
                    geom.number(9).delta(ring[0] - x).delta(ring[1] - y)
                            .number(((ring.length / 2 - 1) << 3) | 2);
                    x = ring[0];
                    y = ring[1];
                    for (int i = 2; i < ring.length; i += 2) {
                        geom.delta(ring[i] - x).delta(ring[i + 1] - y);
                        x = ring[i];
                        y = ring[i + 1];
                    }
                    geom.number(15);
                }
                addFeature(id, 3, tags, geom);
                return this;
            }

            LayerBuilder line(Map<String, Object> tags, int[]... lines) {
                Msg geom = new Msg();
                int x = 0, y = 0;
                for (int[] line : lines) {
                    geom.number(9).delta(line[0] - x).delta(line[1] - y)
                            .number(((line.length / 2 - 1) << 3) | 2);
                    x = line[0];
                    y = line[1];
                    for (int i = 2; i < line.length; i += 2) {
                        geom.delta(line[i] - x).delta(line[i + 1] - y);
                        x = line[i];
                        y = line[i + 1];
                    }
                }
                addFeature(0, 2, tags, geom);
                return this;
            }

            private void addFeature(int id, int type, Map<String, Object> tags, Msg geom) {
                Msg tagMsg = new Msg();
                for (var e : tags.entrySet()) {
                    int ki = keys.computeIfAbsent(e.getKey(), k -> keys.size());
                    int vi = values.computeIfAbsent(e.getValue(), v -> values.size());
                    tagMsg.number(ki).number(vi);
                }
                Msg feature = new Msg();
                if (id != 0) feature.number(8).number(id);
                features.add(feature.field(18, tagMsg).number(24).number(type).field(34, geom));
            }

            Msg encode() {
                Msg layer = new Msg().text(10, name);
                for (Msg f : features) layer.field(18, f);
                for (String k : keys.keySet()) layer.text(26, k);
                for (Object v : values.keySet()) {
                    Msg val = new Msg();
                    if (v instanceof String s) val.text(10, s);
                    else if (v instanceof Number n) val.number(40).number(n.intValue());
                    layer.field(34, val);
                }
                return layer.number(40).number(extent).number(120).number(2);
            }

            byte[] build() { return parent.build(); }
        }

        private static final class Msg extends ByteArrayOutputStream {
            Msg number(int n) {
                while ((n & ~127) != 0) {
                    write(128 | (n & 127));
                    n >>>= 7;
                }
                write(n);
                return this;
            }
            Msg delta(int d) { return number((d << 1) ^ (d >> 31)); }
            Msg field(int tag, byte[] bytes) {
                number(tag).number(bytes.length);
                writeBytes(bytes);
                return this;
            }
            Msg field(int tag, Msg m) { return field(tag, m.toByteArray()); }
            Msg text(int tag, String s) { return field(tag, s.getBytes(UTF_8)); }
        }
    }
}
