package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CityInfill;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.play.EarthCountries;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Houses for streets without any, in a world: only in streets-v4, clear of landmarks, and a town to everyone who asks. */
class CityTownTest {
    @TempDir Path save;
    @BeforeAll static void bootstrap() throws Exception { if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries(); }

    private CityEarthGenerator city(EarthShorelineTest.SyntheticWorld world, GeoPoint home, CityEarthGenerator.Style style) {
        return new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(home.latitude(), home.longitude()), world.tiles, world.cover, null, null, null, null, save, false, style, null, true);
    }
    private static StructureSitesTest.Drawn streets(CityEarthGenerator city, GeoPoint home) {
        var drawn = new StructureSitesTest.Drawn(city.grid(), home, 900);
        for (int i = -400; i <= 400; i += 50) drawn.street("minor", -400, i, 400, i);
        return drawn;
    }

    @Test void onlyStreetsV4BuildsThemAndItsVillagesKeepClear() throws Exception {
        GeoPoint home = new GeoPoint(30.0087, 31.1715);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator now = city(world, home, CityEarthGenerator.Style.STREETS_V4), before = city(world, home, CityEarthGenerator.Style.HORIZON_V3);
            var drawn = streets(now, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z;
            assertEquals(List.of(), before.nearby(x - 128, z - 128, 256).buildings());
            assertFalse(Files.exists(save.resolve("cities").resolve("infill-" + CityInfill.ID)), "older styles leave nothing in the save either");
            List<CitySource.Building> houses = now.nearby(x - 128, z - 128, 256).buildings();
            assertTrue(houses.size() > 60, houses.size() + "");
            assertTrue(houses.stream().allMatch(b -> b.height() >= 4 && b.base() == 0));
            assertTrue(now.farFingerprint().endsWith(",infill=" + CityInfill.ID + ",far=" + CityGrain.STAMP), now.farFingerprint());
            assertFalse(before.farFingerprint().contains("infill"));
            // They stand in the chunks, and the far levels draw the same ones.
            var b = houses.stream().max(java.util.Comparator.comparingInt(CitySource.Building::height)).orElseThrow();
            double[] ring = b.rings().getFirst();
            int mx = (int) ((ring[0] + ring[4]) / 2), mz = (int) ((ring[1] + ring[5]) / 2);
            assertTrue(now.skyTopY(mx, mz) >= now.surfaceY(mx, mz) + b.height() - 2, "no house at " + mx + ", " + mz);
            assertEquals(before.surfaceY(mx, mz), before.skyTopY(mx, mz));
            // No village in the middle of a town, though the map has no house of it.
            var ground = List.of(new net.minecraft.world.level.levelgen.structure.BoundingBox(x - 20, 70, z + 10, x - 10, 80, z + 20));
            for (CityEarthGenerator city : List.of(now, before)) {
                city.enableClearStructures();
                assertEquals(city == before, city.structureSites().test(ground));
            }
        }
    }

    @Test void theGroundOfALandmarkStaysOpen() throws Exception {
        Landmark tower = Landmark.ALL.stream().filter(m -> m.id().equals("tokyo-tower")).findFirst().orElseThrow();
        GeoPoint home = new GeoPoint(tower.latitude(), tower.longitude());
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(world, home, CityEarthGenerator.Style.STREETS_V4);
            var drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            Landmarks marks = new Landmarks(city.grid(), EarthGenerator.SEA, List.of(tower));
            List<CitySource.Building> houses = city.nearby((int) drawn.x - 250, (int) drawn.z - 250, 500).buildings();
            assertTrue(houses.size() > 60, houses.size() + "");
            double least = Double.MAX_VALUE;
            for (var b : houses) {
                var box = new java.awt.geom.Rectangle2D.Double(b.rings().getFirst()[0], b.rings().getFirst()[1], 0, 0);
                for (int i = 2; i < 8; i += 2) box.add(b.rings().getFirst()[i], b.rings().getFirst()[i + 1]);
                least = Math.min(least, marks.distance(box) * city.grid().groundMetresPerBlock(box.getCenterX(), box.getCenterY()));
            }
            assertTrue(least >= 29.5 && least < 60, "a house " + least + " m from the tower's ground");
        }
    }

    /** What is drawn of a town whose heights a server did not send is never kept: all of it is made again as if they had been there at once. */
    @Test void aTownWithoutItsHeightsIsMadeAgainOnceTheyCome() throws Exception {
        GeoPoint home = new GeoPoint(49.5, 10.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z, cx = x >> 4, cz = z >> 4;
            long mark = city.lackMark();
            double low = height(city, x, z);
            assertTrue(city.lackMark() > mark, "whoever asks for its houses lacks something");
            // Plans and streets from memory are for now too.
            city.skyTopY(x, z);
            mark = city.lackMark();
            city.skyTopY(x, z);
            var made = city.lackedSince(mark);
            assertTrue(made != null && made.getAsBoolean());
            new StructureSitesTest.Drawn(city.grid(), city.grid().tryGeographic(x + 20000, z), 600).street("minor", -50, 0, 50, 0).save(save);
            List<Path> surveys = surveys();
            mark = city.lackMark();
            city.skyTopY(x + 20000, z);
            assertNull(city.lackedSince(mark), "far from it nothing is lacking");
            List<Long> before = new ArrayList<>();
            for (int level = 0; level < 4; level++) for (boolean compact : new boolean[] {false, true}) {
                var column = far(city, level, x, z, compact);
                assertTrue(column.provisional, "to be stored with guessed houses at level " + level);
                assertFalse(city.farDataReady(level, x >> 4 + level, z >> 4 + level));
                before.add(digest(column));
            }
            List<Long> cubes = cubes(city, cx, cz);
            assertEquals(surveys, surveys(), "a guess in the save");
            server.up();
            for (long end = System.nanoTime() + 20_000_000_000L; !city.farDataReady(0, cx, cz); Thread.sleep(5)) assertTrue(System.nanoTime() < end, "the heights never came");
            assertFalse(made.getAsBoolean());
            Path other = save.resolve("other");
            streets(city, home).save(other);
            CityFixture.fillIn(other);
            CityEarthGenerator fresh = measured(world, home, other, map);
            assertTrue(height(city, x, z) > 1.5 * low, low + " to " + height(city, x, z));
            assertEquals(height(fresh, x, z), height(city, x, z));
            mark = city.lackMark();
            city.skyTopY(x, z);
            assertNull(city.lackedSince(mark));
            int k = 0;
            for (int level = 0; level < 4; level++) for (boolean compact : new boolean[] {false, true}) {
                assertTrue(city.farDataReady(level, x >> 4 + level, z >> 4 + level));
                var column = far(city, level, x, z, compact);
                assertFalse(column.provisional, "level " + level);
                assertEquals(digest(far(fresh, level, x, z, compact)), digest(column), "level " + level);
                assertNotEquals(before.get(k++), digest(column), "level " + level);
            }
            assertTrue(surveys().size() > surveys.size());
            assertEquals(cubes(fresh, cx, cz), cubes(city, cx, cz));
            assertNotEquals(cubes, cubes(city, cx, cz));
        }
    }

    private static CityInfill infill(CityEarthGenerator city) throws Exception {
        var infill = CityEarthGenerator.class.getDeclaredField("infill");
        infill.setAccessible(true);
        return (CityInfill) infill.get(city);
    }

    /** Each cube says that it lacks houses, whoever made before what it finds in the memories. */
    @Test void everyCubeOfATownLaidForNowSaysSo() throws Exception {
        GeoPoint home = new GeoPoint(49.5, 10.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z, cx = x >> 4, cz = z >> 4, low = city.surfaceY(x, z) >> 4;
            // First with cold memories, then with what the first made, then on a thread that has never lacked anything.
            for (int round = 0; round < 3; round++) {
                java.util.concurrent.Callable<Void> all = () -> {
                    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) {
                        for (int cy = low - 2; cy < low + 4; cy++) {
                            long mark = city.lackMark();
                            city.generate(cx + i, cy, cz + j, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
                            var lacked = city.lackedSince(mark);
                            assertTrue(lacked != null && lacked.getAsBoolean(), "cube " + i + ", " + (cy - low) + ", " + j);
                        }
                        long mark = city.lackMark();
                        city.extraColumnTop(cx + i, cz + j);
                        assertNotNull(city.lackedSince(mark));
                        mark = city.lackMark();
                        city.skyTopsColumn(cx + i, cz + j);
                        assertNotNull(city.lackedSince(mark));
                    }
                    return null;
                };
                if (round < 2) all.call();
                else try (var other = java.util.concurrent.Executors.newSingleThreadExecutor()) { other.submit(all).get(); }
            }
        }
    }

    /** What plans are made of lacks the same when it comes out of a memory. */
    @Test void whatIsKeptOfATownLaidForNowSaysSo() throws Exception {
        GeoPoint home = new GeoPoint(49.5, 10.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z, cx = x >> 4, cz = z >> 4;
            int west = x & ~127, north = z & ~127;
            var around = city.surroundings(west - 192, north - 192, 512);
            var road = around.roads().stream().filter(r -> r.kind().equals("minor") && Math.abs((r.x() + r.endX()) / 2 - x) < 200).findFirst().orElseThrow();
            var memories = new java.util.LinkedHashMap<String, Runnable>();
            memories.put("the shore's surroundings", () -> city.surroundings(west - 192, north - 192, 512));
            memories.put("the shore's town", () -> city.town(west, north, around));
            memories.put("the shore's evidence", () -> city.shoreEvidence(west, north, around));
            memories.put("the usual height", () -> city.typicalHeight(x, z));
            memories.put("how much is built on", () -> city.streets().coverage(x, z));
            memories.put("the doors", () -> city.streets().entrances(cx << 4, cz << 4, -1));
            memories.put("the ways under bridges", () -> city.streets().field(x, z, 16));
            memories.put("a street's profile", () -> city.streets().design(road, CityPlan.rank("minor")));
            for (var memory : memories.entrySet()) {
                memory.getValue().run();
                long mark = city.lackMark();
                memory.getValue().run();
                assertNotNull(city.lackedSince(mark), memory.getKey());
            }
        }
    }

    /** A street's profile goes by houses more than two squares away. Those of the next tile of the map can be there for now only. */
    @Test void aStreetsProfileSaysWhatTheNextTileLacks() throws Exception {
        // In the middle of a row of tiles, where the edge of one is 130 blocks from a street that looks 4 to 24 blocks past it.
        int ty = (int) ((.5 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(49.5) / 2)) / (2 * Math.PI)) * 16384), tx = (int) ((10.2 + 180) / 360 * 16384), edge;
        double latitude = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (ty + .5) / 16384))));
        var settings = EarthSettings.at(latitude, 10.5);
        var grid = io.earthplatform.geography.globe.GlobeProjection.of(settings.projection(), settings.metresPerBlock());
        do edge = (int) Math.floor(grid.toBlock(latitude, ++tx / 16384.0 * 360 - 180)[0]); while (Math.floorMod(edge, 64) < 6 || Math.floorMod(edge, 64) > 24);
        GeoPoint home = grid.tryGeographic(edge + 130, grid.toBlock(latitude, 10.5)[1]);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true); var later = server.map(save.resolve("later"), true)) {
            CityEarthGenerator first = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(first, home).save(save);
            CityFixture.fillIn(save);
            int x = edge + 130, z = (int) drawn.z;
            Path folder = save.resolve("cities").resolve("infill-" + CityInfill.ID), west = folder.resolve(tx - 1 + "/" + ty + ".bin.gz"), own = folder.resolve(tx + "/" + ty + ".bin.gz");
            for (long end = System.nanoTime() + 20_000_000_000L; !Files.exists(west) || !Files.exists(own); Thread.sleep(5)) {
                assertTrue(System.nanoTime() < end, "no surveys");
                first.nearby(x - 256, z - 128, 256);
            }
            // The same save, but the tile to the west has to be measured again, and nobody answers.
            Files.delete(west);
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, later);
            var info = new CitySource.RoadInfo(0, false, false, 0, 0, 0, "", "", "Germany", true);
            for (int far : new int[] {0, 320}) {
                var road = new CitySource.Road(x + far - 10, z, x + far + 10, z, "minor", false, false, false, 0, 0, 0, info);
                for (String ask : List.of("made", "from memory")) {
                    long mark = city.lackMark();
                    city.streets().design(road, CityPlan.rank("minor"));
                    assertEquals(far == 0, city.lackedSince(mark) != null, far + " blocks further, " + ask);
                }
            }
        }
    }

    /** Roots of trees in a far column look at their own cell only. A second list of them finds the map that the first one read. */
    @Test void rootsInATownLaidForNowSaySo() throws Exception {
        GeoPoint home = new GeoPoint(49.5, 10.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z, cx = x >> 4, cz = z >> 4;
            var begin = CityEarthGenerator.class.getDeclaredMethod("beginFarJob", int.class, int.class, int.class, boolean.class);
            var cell = CityEarthGenerator.class.getDeclaredMethod("placementCell", int.class, int.class);
            begin.setAccessible(true);
            cell.setAccessible(true);
            Object job = begin.invoke(city, 1, x >> 5, z >> 5, false);
            for (var cursor : java.util.Map.of("groundCursor", 324, "surfaceCursor", 256).entrySet()) {
                var field = job.getClass().getDeclaredField(cursor.getKey());
                field.setAccessible(true);
                field.setInt(job, cursor.getValue());
            }
            for (int i = 0; i < 3; i++) {
                long mark = city.lackMark();
                cell.invoke(city, (cx << 4) + 2 + 5 * i, (cz << 4) + 3);
                assertNotNull(city.lackedSince(mark), "root " + i);
            }
            // The houses are laid again between two roots: the second has the new ones, and not the first one's map.
            var input = job.getClass().getDeclaredField("treeInput");
            input.setAccessible(true);
            Object old = input.get(job);
            assertNotNull(old);
            CityFixture.move(infill(city));
            cell.invoke(city, (cx << 4) + 2, (cz << 4) + 3);
            assertNotSame(old, input.get(job));
        }
    }

    /** What is at hand of a town is given for the houses as they are now, also when they come just then. */
    @Test void noOldPlanIsGivenOnceTheHeightsAreThere() throws Exception {
        GeoPoint home = new GeoPoint(49.5, 10.5);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, home.latitude(), home.longitude(), (dx, dz) -> 30, (dx, dz) -> WorldCoverSource.BUILT_UP);
             var server = io.earthplatform.geography.globe.HeightMapFixture.town((x, y) -> 320); var map = server.map(save.resolve("cache"), true)) {
            server.down = true;
            CityEarthGenerator city = measured(world, home, save, map);
            StructureSitesTest.Drawn drawn = streets(city, home).save(save);
            CityFixture.fillIn(save);
            int x = (int) drawn.x, z = (int) drawn.z;
            var b = city.nearby(x - 128, z - 128, 256).buildings().stream().max(java.util.Comparator.comparingInt(CitySource.Building::height)).orElseThrow();
            double[] ring = b.rings().getFirst();
            int mx = (int) ((ring[0] + ring[4]) / 2), mz = (int) ((ring[1] + ring[5]) / 2), before = city.skyTopY(mx, mz);
            server.up();
            // Nobody asks this world, so it does not know of them yet.
            List<double[]> corners = List.of(new double[] {home.latitude() + .05, home.longitude() - .05}, new double[] {home.latitude() - .05, home.longitude() + .05});
            for (long end = System.nanoTime() + 20_000_000_000L; !map.laidOut() || !map.ready(map.needs(corners, 0)); Thread.sleep(5)) assertTrue(System.nanoTime() < end, "the heights never came");
            assertEquals(0, city.housesLaid());
            long mark = city.lackMark();
            int after = city.skyTopY(mx, mz);
            assertEquals(1, city.housesLaid());
            assertTrue(after > before + 10, before + " to " + after);
            assertNull(city.lackedSince(mark), "whole from the first time on");
            // And if they come while it is looked for, it is looked for once more, and only once.
            CityInfill infill = infill(city);
            List<Integer> asked = new ArrayList<>();
            int got = city.town(laid -> {
                asked.add(laid);
                CityFixture.move(infill);
                return laid;
            }, x, z, 16);
            assertEquals(2, asked.size());
            assertEquals(asked.getFirst() + 1, asked.getLast());
            assertEquals(asked.getLast(), got);
        }
    }

    private CityEarthGenerator measured(EarthShorelineTest.SyntheticWorld world, GeoPoint home, Path save, io.earthplatform.geography.globe.BuildingHeightMap map) throws Exception {
        CityEarthGenerator city = new CityEarthGenerator(1234, EarthShorelineTest.biomes, EarthSettings.at(home.latitude(), home.longitude()), world.tiles, world.cover, null, null, null, null, save, false,
                CityEarthGenerator.Style.STREETS_V4, map, true);
        CityFixture.hurry(infill(city));
        return city;
    }
    private List<Path> surveys() throws Exception {
        try (var files = Files.walk(save.resolve("cities").resolve("infill-" + CityInfill.ID))) { return files.filter(f -> f.toString().endsWith(".gz")).sorted().toList(); }
    }
    private static double height(CityEarthGenerator city, int x, int z) { return city.nearby(x - 128, z - 128, 256).buildings().stream().mapToInt(CitySource.Building::height).average().orElseThrow(); }
    private static io.earthplatform.minecraft.cubic.gen.FarColumn far(CityEarthGenerator city, int level, int x, int z, boolean compact) {
        var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
        if (compact) city.farColumnCompact(level, x >> 4 + level, z >> 4 + level, out);
        else city.farColumn(level, x >> 4 + level, z >> 4 + level, out);
        return out;
    }
    private static long digest(io.earthplatform.minecraft.cubic.gen.FarColumn column) {
        long hash = column.bottom * 31L + java.util.Arrays.hashCode(column.drops);
        for (var section : column.packet != null && column.sections.isEmpty() ? column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : column.sections) hash = hash * 31 + digest(section);
        return hash;
    }
    private static long digest(net.minecraft.world.level.chunk.LevelChunkSection section) {
        long hash = 7;
        for (int i = 0; i < 4096; i++) hash = hash * 1_000_003 + (section == null ? 0 : net.minecraft.world.level.block.Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        return hash;
    }
    private static List<Long> cubes(CityEarthGenerator city, int cx, int cz) {
        List<Long> out = new ArrayList<>();
        int low = city.surfaceY(cx << 4, cz << 4) >> 4;
        for (int i = 0; i < 2; i++) for (int j = 0; j < 2; j++) for (int cy = low; cy < low + 3; cy++)
            out.add(digest(city.generate(cx + i, cy, cz + j, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>())));
        return out;
    }

    /** Houses leave every street the width it is drawn with, whatever the map says of its size. */
    @Test void noStreetIsDrawnWiderThanTheHousesLeaveIt() {
        for (String country : List.of("United States of America", "United Kingdom", "Japan", "Australia", "Egypt"))
            for (String kind : List.of("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "path"))
                for (double width : new double[] {0, 3, 7, 16, 32}) for (int lanes : new int[] {0, 1, 2, 3, 4, 6, 8}) for (int speed : new int[] {0, 30, 60, 100}) for (boolean urban : new boolean[] {false, true}) for (double scale : new double[] {1, .87}) {
                    // Where the map says nothing, the houses themselves tell how wide a street is.
                    if (width == 0 && lanes == 0) continue;
                    var info = new CitySource.RoadInfo(0, false, false, lanes, width, speed, "", "", country, urban);
                    var road = new CitySource.Road(0, 0, 50, 0, kind, false, false, false, 0, 0, 0, info);
                    CityRoads drawn = CityRoads.design(road, CityPlan.rank(kind), scale);
                    assertTrue(drawn.extent * scale <= CityInfill.front(kind, width, lanes) + .01, country + " " + kind + " " + width + " m, " + lanes + " lanes: " + drawn.extent * scale + " m");
                }
    }

    @Test void theBordersKnowEveryCountryNamed() {
        Set<String> known = EarthCountries.all().stream().map(EarthCountries.Country::name).collect(Collectors.toSet()), named = new HashSet<>(CityInfill.countries());
        named.removeAll(known);
        assertEquals(Set.of(), named);
        assertTrue(new ArrayList<>(CityInfill.countries()).size() > 80);
    }
}
