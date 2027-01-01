package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.RoadMap;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.geography.globe.LocalServers;
import com.sun.net.httpserver.HttpServer;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The ground of a world without roads, as the generator makes it: near cubes, far levels and what is missing. */
class EarthRoadlessTest {
    private static final EarthSettings SETTINGS = EarthSettings.at(36.2, -75.8);
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** A river 300 blocks wide from north to south through a plain, and a road from west to east on a bank 7 m high; its bridge has a railway's to each side, one deck in the land cover. */
    static EarthShorelineTest.SyntheticWorld river() throws Exception {
        return new EarthShorelineTest.SyntheticWorld(
                (x, z) -> {
                    double land = Math.abs(x) < 150 && Math.abs(z) < 700 ? 12 : 14;
                    return Math.max(land, Math.min(21, 21 - (Math.abs(z) - 10) / 2));
                },
                (x, z) -> Math.abs(x) >= 150 || Math.abs(z) >= 700 ? WorldCoverSource.GRASSLAND : Math.abs(z) < 44 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER);
    }

    static Object[] piece(EarthShorelineTest.SyntheticWorld world, String brunnel, String kind, int x, int endX, int z) {
        MercatorGrid grid = new MercatorGrid(SETTINGS.metresPerBlock());
        GeoPoint a = grid.geographic(world.homeX + x, world.homeZ + z + 0.5), b = grid.geographic(world.homeX + endX, world.homeZ + z + 0.5);
        return new Object[] {brunnel, kind, a.latitude(), a.longitude(), b.latitude(), b.longitude()};
    }

    static EarthGenerator earth(EarthShorelineTest.SyntheticWorld world, RoadMap roads) {
        return new EarthGenerator(1234L, EarthShorelineTest.biomes, SETTINGS, world.tiles, world.cover, null, null, null, null, roads);
    }

    @Test void theRiverRunsThroughAndTheBankIsGoneNearAndFar() throws Exception {
        try (var world = river()) {
            RoadMap map = RoadFixture.map(folder, piece(world, "", "motorway", -1500, -170, 0), piece(world, "", "motorway", 170, 1500, 0),
                    piece(world, "bridge", "motorway", -170, 170, 0), piece(world, "bridge", "rail", -170, 170, -33), piece(world, "bridge", "rail", -170, 170, 33));
            EarthGenerator plain = earth(world, null), roadless = earth(world, map);
            int[] was = new int[2], is = new int[2], beside = new int[2];
            for (int x = -120; x <= 120; x += 30) {
                roadless.ground(world.homeX + x, world.homeZ + 90, beside);
                assertNotEquals(DRY, beside[1], "the river itself");
                for (int z = -40; z <= 40; z += 5) {
                    roadless.ground(world.homeX + x, world.homeZ + z, is);
                    assertEquals(beside[1], is[1], "the water's level under the bridge at " + x + ", " + z);
                    assertTrue(is[0] < is[1], "with a bed under it");
                }
                plain.ground(world.homeX + x, world.homeZ, was);
                assertEquals(DRY, was[1], "the decks dam it without the map");
            }
            for (int x : new int[] {-900, -500, 450, 800}) {
                plain.ground(world.homeX + x, world.homeZ, was);
                roadless.ground(world.homeX + x, world.homeZ, is);
                roadless.ground(world.homeX + x, world.homeZ + 150, beside);
                assertTrue(was[0] >= beside[0] + 5, "the bank at " + x + " without the map: " + was[0] + " over " + beside[0]);
                assertEquals(beside[0], is[0], 1, "the plain at " + x);
                assertEquals(DRY, is[1]);
            }
            // The river's level is measured as in a world without the map: taking a bridge away moves no water.
            for (int z = -660; z <= 660; z += 60) for (int x = -140; x <= 140; x += 40) {
                plain.ground(world.homeX + x, world.homeZ + z, was);
                roadless.ground(world.homeX + x, world.homeZ + z, is);
                if (was[1] != DRY) assertEquals(was[1], is[1], "the level at " + x + ", " + z);
            }
            for (int level = 1; level <= 4; level++) for (int x = -96; x <= 96; x += 32) {
                roadless.farGround(level, world.homeX + x, world.homeZ, is);
                roadless.ground(world.homeX, world.homeZ + 90, beside);
                assertEquals(beside[1], is[1], 1 << level - 1, "far level " + level + " at " + x);
            }
            assertEquals(plain.farFingerprint() + (plain.farFingerprint().isEmpty() ? "" : ",") + "roads=roadless-v1", roadless.farFingerprint());
            assertTrue(roadless.credits().contains("OpenStreetMap"));
            assertFalse(plain.credits().contains("OpenStreetMap"));
        }
    }

    /** The NASA Causeway's like: fill 70 blocks wide and 3 m high, half of it the road's, over a lagoon at the sea's level, with a bridge in its middle. */
    @Test void aCausewayIsWaterAsDeepAsBesideItNearAndFar() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(x) > 1200 ? 6 : Math.abs(z) < 35 && Math.abs(x) > 60 ? 3 : 0,
                (x, z) -> Math.abs(x) > 1200 ? WorldCoverSource.GRASSLAND : Math.abs(z) < 20 ? WorldCoverSource.BUILT_UP
                        : Math.abs(z) < 35 && Math.abs(x) > 60 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            RoadMap map = RoadFixture.atSea(folder, piece(world, "", "motorway", -1600, -60, 0), piece(world, "bridge", "motorway", -60, 60, 0), piece(world, "", "motorway", 60, 1600, 0));
            EarthGenerator plain = earth(world, null), roadless = earth(world, map);
            int[] was = new int[2], is = new int[2], beside = new int[2];
            int columns = 0, shallower = 0;
            for (int x = -900; x <= 900; x += 60) {
                for (int z = -40; z <= 40; z += 8) {
                    roadless.ground(world.homeX + x, world.homeZ + z, is);
                    assertEquals(EarthGenerator.SEA, is[1], "water at " + x + ", " + z);
                    roadless.ground(world.homeX + x, world.homeZ + z + 200, beside);
                    columns++;
                    shallower += is[0] - beside[0];
                }
                if (Math.abs(x) < 120) continue;
                plain.ground(world.homeX + x, world.homeZ, was);
                assertEquals(DRY, was[1], "fill without the map at " + x);
                for (int level = 1; level <= 5; level++) {
                    roadless.farGround(level, world.homeX + x, world.homeZ, is);
                    assertEquals(EarthGenerator.SEA, is[1], "far level " + level + " at " + x);
                }
            }
            // Some of its rim is mapped as water, and has a bed of its own, as at any shore.
            assertEquals(0, shallower / (double) columns, 1, "as deep as the sea beside it");
            roadless.ground(world.homeX + 1400, world.homeZ, is);
            assertEquals(DRY, is[1], "the shore stays");
        }
    }

    /** Such a causeway over a bay twelve metres deep, in a world pinned to the sea's floor: that floor knows no shore where the causeway was, and keeps none along its edge. */
    @Test void aCausewayLeavesNoShallowsOnTheSeasFloor() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(x) > 1200 ? 6 : Math.abs(z) < 35 && Math.abs(x) > 60 ? 3 : -12,
                (x, z) -> Math.abs(z) > 900 ? WorldCoverSource.NO_DATA : Math.abs(x) > 1200 ? WorldCoverSource.GRASSLAND : Math.abs(z) < 20 ? WorldCoverSource.BUILT_UP
                        : Math.abs(z) < 35 && Math.abs(x) > 60 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            RoadMap map = RoadFixture.atSea(folder, piece(world, "", "motorway", -1600, -60, 0), piece(world, "bridge", "motorway", -60, 60, 0), piece(world, "", "motorway", 60, 1600, 0));
            EarthGenerator roadless = earth(world, map);
            roadless.enableHydrologyV2();
            roadless.enableShoreV1();
            roadless.enableSeaFloor();
            int[] at = new int[2];
            for (int level = 0; level <= 3; level++) {
                // Row by row along it: the depth from its edge out, and in the open bay.
                StringBuilder rows = new StringBuilder();
                double open = 0, least = 99;
                for (int z = 480; z >= 0; z -= 8) {
                    double sum = 0;
                    int columns = 0;
                    for (int x = -600; x <= 600; x += 40) for (int side = -1; side <= 1; side += 2) {
                        roadless.farGround(level, world.homeX + x, world.homeZ + side * z, at);
                        assertEquals(EarthGenerator.SEA, at[1], "water at level " + level + ", " + x + ", " + side * z);
                        sum += at[1] - at[0];
                        columns++;
                    }
                    if (z == 480) open = sum / columns;
                    least = Math.min(least, sum / columns);
                    rows.append(String.format(" %d:%.1f", z, sum / columns));
                }
                assertEquals(open, least, 1, "shallowest row against the open bay, level " + level + rows);
            }
        }
    }

    /** One view of the two widest levels reaches over more than a thousand tiles of that map, and none of them is asked for. */
    @Test void theHorizonAsksForNoRoads() throws Exception {
        for (int level : new int[] {8, 7, 6, 3}) try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> x < 0 ? 6 : -12, (x, z) -> x < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            // A map none of whose tiles can be had says so as soon as one is asked for.
            RoadMap map = RoadFixture.none(folder.resolve("" + level));
            EarthGenerator roadless = earth(world, map);
            roadless.enableHydrologyV4();
            roadless.enableShoreV1();
            roadless.enableSeaFloor();
            int[] at = new int[2];
            for (int x = -4000; x <= 8000; x += 500) for (int z = -2000; z <= 2000; z += 500) roadless.farGround(level, world.homeX + x, world.homeZ + z, at);
            assertEquals(level < 7, map.lacksAny(), "level " + level + " asked for a tile of the roads");
        }
    }

    /**
     * The Broadway Bridge's like, in Portland: once the deck is gone nothing of it shows, near or far. The water has the level of the
     * water beside it, and the bed its depth. The bed was two blocks deeper than the river's, and along the deck's edge single stones
     * stood up to the surface, a dark line from bank to bank.
     */
    @Test void aRiverHasNoLineWhereItsBridgeWas() throws Exception {
        for (int kind = 0; kind < 4; kind++) {
            double height = kind % 2 == 0 ? 2 : 12;
            boolean smooth = kind >= 2;
            try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(x) < 150 && Math.abs(z) < 700 ? height : height + 3 + Math.min(30, Math.max(Math.abs(x) - 150, 0) / 6),
                    (x, z) -> Math.abs(x) >= 150 || Math.abs(z) >= 700 ? WorldCoverSource.GRASSLAND : Math.abs(z - x * 0.4) < 14 ? WorldCoverSource.BUILT_UP : WorldCoverSource.WATER)) {
                MercatorGrid grid = new MercatorGrid(SETTINGS.metresPerBlock());
                GeoPoint west = grid.geographic(world.homeX - 170, world.homeZ - 68 + 0.5), east = grid.geographic(world.homeX + 170, world.homeZ + 68 + 0.5);
                EarthGenerator roadless = earth(world, RoadFixture.map(folder.resolve("" + kind), new Object[] {"bridge", "motorway", west.latitude(), west.longitude(), east.latitude(), east.longitude()}));
                if (smooth) roadless.enableShoreV2();
                else roadless.enableShoreV1();
                roadless.enableHydrologyV2();
                int[] at = new int[2];
                for (int level = 0; level <= 3; level++) {
                    int step = Math.max(2, 1 << level), surface = 0, columns = 0, wide = 0;
                    double under = 0, beside = 0;
                    for (int x = -96; x <= 96; x += step) for (int across = -96; across <= 96; across += step) {
                        int z = across + (int) (x * 0.4);
                        roadless.farGround(level, world.homeX + x, world.homeZ + z, at);
                        String where = "level " + level + " at " + x + ", " + z + ", river at " + height + " m, shore v" + (smooth ? 2 : 1);
                        if (columns + wide == 0) surface = at[1];
                        assertEquals(surface, at[1], "the water's level, " + where);
                        assertTrue(at[1] - at[0] >= 3, "a bed " + (at[1] - at[0]) + " under the surface, " + where);
                        if (Math.abs(across) < 12) {
                            columns++;
                            under += at[0];
                        } else if (Math.abs(across) > 30) {
                            wide++;
                            beside += at[0];
                        }
                    }
                    assertEquals(beside / wide, under / columns, 0.75, "the bed under the deck and beside it, level " + level + ", river at " + height + " m, shore v" + (smooth ? 2 : 1));
                }
            }
        }
    }

    /** A harbour's canal under a street: with the bridge gone the water under it has the dock's level, and so has the canal behind, near and far. */
    @Test void aDockGoesOnUnderABridgeThatIsGone() throws Exception {
        // Between the samples the sea is told on, so that only the way by water tells of it.
        int[] row = {0};
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> x > 0 ? -3 : (Math.abs(z - row[0]) < 14 && x > -3000 ? 5 : 6) + Math.max(0, -450 - x) / 300,
                (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 || Math.abs(z - row[0]) < 14 && x > -3000 && Math.abs(x + 450) >= 14 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP)) {
            row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
            MercatorGrid grid = new MercatorGrid(SETTINGS.metresPerBlock());
            GeoPoint north = grid.geographic(world.homeX - 450, world.homeZ + row[0] - 40), south = grid.geographic(world.homeX - 450, world.homeZ + row[0] + 40);
            EarthGenerator roadless = earth(world, RoadFixture.map(folder, new Object[] {"bridge", "motorway", north.latitude(), north.longitude(), south.latitude(), south.longitude()})), plain = earth(world, null);
            for (EarthGenerator earth : new EarthGenerator[] {roadless, plain}) {
                earth.enableHydrologyV2();
                earth.enableHydrologyV4();
                earth.enableShoreV2();
            }
            int[] at = new int[2];
            plain.ground(world.homeX - 700, world.homeZ + row[0], at);
            assertTrue(at[1] > EarthGenerator.SEA, "with the bridge there the canal behind it has its own level: " + at[1]);
            for (int level = 0; level <= 3; level++) for (int x = -700; x < 0; x += 5) for (int z = -4; z <= 4; z += 4) {
                roadless.farGround(level, world.homeX + x, world.homeZ + row[0] + z, at);
                assertEquals(EarthGenerator.SEA, at[1], "the water's level at " + x + ", " + z + ", level " + level);
                assertTrue(at[0] < at[1], "and a bed under it");
            }
        }
    }

    /** A basin that only a bridge parts from the harbour is a lake with a level of its own while the bridge stands; with it gone no wall of water stands there. */
    @Test void aBasinBehindABridgeThatIsGoneIsTheHarbours() throws Exception {
        int[] row = {0};
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> x > 0 ? -3 : Math.abs(z - row[0]) < 14 && x > -900 ? 4 : 6,
                (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 || Math.abs(z - row[0]) < 14 && x > -900 && Math.abs(x + 450) >= 14 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP)) {
            row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
            MercatorGrid grid = new MercatorGrid(SETTINGS.metresPerBlock());
            GeoPoint north = grid.geographic(world.homeX - 450, world.homeZ + row[0] - 40), south = grid.geographic(world.homeX - 450, world.homeZ + row[0] + 40);
            EarthGenerator roadless = earth(world, RoadFixture.map(folder, new Object[] {"bridge", "motorway", north.latitude(), north.longitude(), south.latitude(), south.longitude()})), plain = earth(world, null);
            for (EarthGenerator earth : new EarthGenerator[] {roadless, plain}) {
                earth.enableHydrologyV2();
                earth.enableHydrologyV4();
                earth.enableShoreV2();
            }
            int[] at = new int[2];
            plain.ground(world.homeX - 700, world.homeZ + row[0], at);
            int own = at[1];
            assertTrue(own > EarthGenerator.SEA && plain.dockWorld().level(world.homeX - 700, world.homeZ + row[0]) > EarthDocks.HELD / 2, "a lake with its own level: " + own);
            for (int level = 0; level <= 3; level++) for (int x = -800; x < 0; x += 5) for (int z = -4; z <= 4; z += 4) {
                roadless.farGround(level, world.homeX + x, world.homeZ + row[0] + z, at);
                assertEquals(EarthGenerator.SEA, at[1], "the water's level at " + x + ", " + z + ", level " + level);
            }
        }
    }

    /**
     * A basin 4 m over the sea behind 128 blocks of town or 45 of it, and no bridge between; the
     * one that is gone crossed a canal beside it. The basin keeps its level, to the block that of the world with its bridges.
     */
    @Test void aLakeBehindATownKeepsItsLevelWhereverABridgeIsGone() throws Exception {
        for (int land : new int[] {128, 45}) {
            int[] row = {0};
            try (var world = new EarthShorelineTest.SyntheticWorld(
                    (x, z) -> x > 0 ? -3 : x < -land && x > -900 && z > row[0] + 60 && z < row[0] + 400 || Math.abs(z - row[0]) < 14 && x > -900 ? 4 : 6,
                    (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 || x < -land && x > -900 && z > row[0] + 60 && z < row[0] + 400
                            || Math.abs(z - row[0]) < 14 && x > -900 && Math.abs(x + 450) >= 14 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP)) {
                row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
                MercatorGrid grid = new MercatorGrid(SETTINGS.metresPerBlock());
                GeoPoint north = grid.geographic(world.homeX - 450, world.homeZ + row[0] - 40), south = grid.geographic(world.homeX - 450, world.homeZ + row[0] + 40);
                EarthGenerator roadless = earth(world, RoadFixture.map(folder.resolve("" + land), new Object[] {"bridge", "motorway", north.latitude(), north.longitude(), south.latitude(), south.longitude()})), plain = earth(world, null);
                for (EarthGenerator earth : new EarthGenerator[] {roadless, plain}) {
                    earth.enableHydrologyV2();
                    earth.enableHydrologyV4();
                    earth.enableShoreV2();
                }
                int[] was = new int[2], is = new int[2];
                roadless.ground(world.homeX - 700, world.homeZ + row[0], is);
                assertEquals(EarthGenerator.SEA, is[1], "the bridge is gone, and the canal behind it the harbour's");
                for (int level = 0; level <= 3; level++) for (int x = -860; x < -land - 12; x += 9) for (int z = 90; z < 375; z += 23) {
                    plain.farGround(level, world.homeX + x, world.homeZ + row[0] + z, was);
                    roadless.farGround(level, world.homeX + x, world.homeZ + row[0] + z, is);
                    assertEquals(EarthGenerator.SEA + 4, was[1], land + ": a lake with its own level at " + x + ", " + z + ", level " + level);
                    assertEquals(was[1], is[1], land + " blocks of land, the water's level at " + x + ", " + z + ", level " + level);
                }
            }
        }
    }

    /** Worlds older than the lakes' levels have none to read, with shore v2 and the roads off as without. */
    @Test void docksAskNoLakeLevelsOfAnOlderHydrology() throws Exception {
        // Between the samples the sea is told on, so that the canal is asked for its level.
        int[] row = {0};
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> x > 0 ? -3 : Math.abs(z - row[0]) < 14 && x > -900 ? 4 : 6,
                (x, z) -> x > 1500 ? WorldCoverSource.NO_DATA : x > 0 || Math.abs(z - row[0]) < 14 && x > -900 ? WorldCoverSource.WATER : WorldCoverSource.BUILT_UP)) {
            row[0] = -Math.floorMod(world.homeZ, EarthDocks.SAMPLE);
            EarthGenerator roadless = earth(world, RoadFixture.map(folder, piece(world, "bridge", "motorway", -2000, -1900, 0)));
            roadless.enableHydrologyV3();
            roadless.enableShoreV2();
            assertTrue(roadless.dockWorld().level(world.homeX - 600, world.homeZ + row[0]) < EarthDocks.HELD / 2, "no lake has a level of its own");
            int[] at = new int[2];
            for (int level = 0; level <= 3; level++) for (int x = -600; x < -20; x += 20) {
                roadless.farGround(level, world.homeX + x, world.homeZ + row[0], at);
                assertEquals(EarthGenerator.SEA, at[1], "the harbour's water at " + x + ", level " + level);
            }
        }
    }

    /** Nahant's like: a natural strip between two seas, whose road lies on a bank of its own and meets no bridge. Whatever becomes of the bank, nothing floods. */
    @Test void aStripThatStaysIsNowhereWaterNorUnderIt() throws Exception {
        try (var world = new EarthShorelineTest.SyntheticWorld((x, z) -> Math.abs(x) > 1200 ? 6 : Math.abs(z) >= 60 ? 0 : Math.max(1.5, Math.min(5, 5 - (Math.abs(z) - 8) / 2.0)),
                (x, z) -> Math.abs(x) > 1200 || Math.abs(z) < 60 ? Math.abs(z) < 8 ? WorldCoverSource.BUILT_UP : WorldCoverSource.GRASSLAND : WorldCoverSource.WATER)) {
            EarthGenerator plain = earth(world, null), roadless = earth(world, RoadFixture.atSea(folder, piece(world, "", "motorway", -1600, 1600, 0)));
            int[] was = new int[2], is = new int[2];
            for (int x = -900; x <= 900; x += 45) for (int z = -72; z <= 72; z += 4) {
                String at = x + ", " + z;
                plain.ground(world.homeX + x, world.homeZ + z, was);
                roadless.ground(world.homeX + x, world.homeZ + z, is);
                assertEquals(was[1], is[1], "water at " + at);
                if (is[1] == DRY && Math.abs(z) < 56) assertTrue(is[0] >= EarthGenerator.SEA, "ground at " + at + ": " + is[0]);
                if (Math.abs(z) < 40) assertEquals(DRY, is[1], "land at " + at);
                if (Math.abs(z) < 24) for (int level = 1; level <= 4; level++) {
                    roadless.farGround(level, world.homeX + x, world.homeZ + z, is);
                    assertEquals(DRY, is[1], "far level " + level + " at " + at);
                }
            }
        }
    }

    @Test void withoutARoadOnTheMapEverythingIsAsItWas() throws Exception {
        try (var world = river()) {
            // A road that lies far off, so that the map is there and holds none here.
            GeoPoint far = new MercatorGrid(SETTINGS.metresPerBlock()).geographic(world.homeX + 12000, world.homeZ + 12000);
            EarthGenerator plain = earth(world, null);
            RoadMap map = RoadFixture.map(folder, new Object[] {"tunnel", "motorway", 36.2, -75.8, far.latitude(), far.longitude()});
            EarthGenerator roadless = earth(world, map);
            int[] was = new int[2], is = new int[2];
            for (int z = -90; z <= 90; z += 10) for (int x = -240; x <= 240; x += 20) {
                plain.ground(world.homeX + x, world.homeZ + z, was);
                roadless.ground(world.homeX + x, world.homeZ + z, is);
                assertArrayEquals(was, is, x + ", " + z);
                for (int level = 1; level <= 5; level += 2) {
                    plain.farGround(level, world.homeX + x, world.homeZ + z, was);
                    roadless.farGround(level, world.homeX + x, world.homeZ + z, is);
                    assertArrayEquals(was, is, "level " + level + ", " + x + ", " + z);
                }
            }
            assertFalse(map.lacksAny());
        }
    }

    @Test void farColumnsMadeWithoutTheMapAreNotForKeeps() throws Exception {
        try (var world = river()) {
            EarthGenerator lacking = earth(world, RoadFixture.none(folder.resolve("none")));
            EarthGenerator whole = earth(world, RoadFixture.map(folder.resolve("map"), piece(world, "bridge", "motorway", -170, 170, 0)));
            // By the bank, away from the river: a river found dry without the file stays so for the session, with the map or without it.
                int level = 2, x = Math.floorDiv(world.homeX + 500, Far.width(level)), z = Math.floorDiv(world.homeZ, Far.width(level));
            for (int k = 0; k < 2; k++) {
                FarColumn out = new FarColumn();
                if (k == 0) lacking.farColumn(level, x, z, out);
                else lacking.farColumnCompact(level, x, z, out);
                assertTrue(out.provisional);
                out = new FarColumn();
                if (k == 0) whole.farColumn(level, x, z, out);
                else whole.farColumnCompact(level, x, z, out);
                assertFalse(out.provisional);
            }
        }
    }

    /** Levels too coarse for any road or bridge have nothing to wait for, whatever the map lacks. */
    @Test void coarseLevelsDoNotWaitForTheMap() throws Exception {
        try (var world = river()) {
            EarthGenerator lacking = earth(world, RoadFixture.none(folder.resolve("none")));
            for (int level : new int[] {2, 5, 6, 7, 8}) {
                FarColumn out = new FarColumn();
                lacking.farColumn(level, Math.floorDiv(world.homeX, Far.width(level)), Math.floorDiv(world.homeZ, Far.width(level)), out);
                assertEquals(level <= 6, out.provisional, "level " + level);
            }
        }
    }

    /**
     * Where a server refuses the land cover nothing can be judged: the bridges and the bank stay for now, near and far, what is made so is
     * noted like all else that lacks a refused file, and once the file comes all of it is as it would have been.
     */
    @Test void whatWasMadeWithoutTheLandCoverIsMadeAnewWhenItComes() throws Exception {
        boolean[] refused = {true};
        HttpServer server = LocalServers.create();
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8, Thread.ofPlatform().daemon().factory()));
        server.start();
        try (var world = river()) {
            server.createContext("/", exchange -> {
                if (refused[0]) exchange.sendResponseHeaders(403, -1);
                else {
                    var from = (java.net.HttpURLConnection) world.coverBase.resolve(exchange.getRequestURI().getPath().substring(1)).toURL().openConnection();
                    from.setRequestProperty("Range", exchange.getRequestHeaders().getFirst("Range"));
                    int code = from.getResponseCode();
                    byte[] body = code == 206 ? from.getInputStream().readAllBytes() : new byte[0];
                    if (code == 206) exchange.getResponseHeaders().set("Content-Range", from.getHeaderField("Content-Range"));
                    exchange.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            RoadMap map = RoadFixture.map(folder, piece(world, "", "motorway", -1500, -170, 0), piece(world, "", "motorway", 170, 1500, 0), piece(world, "bridge", "motorway", -170, 170, 0),
                    piece(world, "bridge", "rail", -170, 170, -33), piece(world, "bridge", "rail", -170, 170, 33));
            EarthGenerator whole = earth(world, map);
            try (WorldCoverSource cover = new WorldCoverSource(java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, java.time.Duration.ofSeconds(5))) {
                EarthGenerator late = new EarthGenerator(1234L, EarthShorelineTest.biomes, SETTINGS, world.tiles, cover, null, null, null, null, map);
                int[] was = new int[2], is = new int[2];
                // By the bank, away from the river: a river found dry without the file stays so for the session, with the map or without it.
                int level = 2, x = Math.floorDiv(world.homeX + 500, Far.width(level)), z = Math.floorDiv(world.homeZ, Far.width(level));
                long begun = System.nanoTime();
                late.ground(world.homeX + 500, world.homeZ, is);
                whole.ground(world.homeX + 500, world.homeZ, was);
                assertTrue(is[0] >= was[0] + 5, "the bank is there: " + is[0] + " over " + was[0]);
                FarColumn far = new FarColumn();
                late.farColumn(level, x, z, far);
                assertTrue(far.provisional);
                assertFalse(late.farDataReady(level, x, z));
                assertTrue(System.nanoTime() - begun < 30_000_000_000L, "nothing waits for it");
                java.lang.reflect.Field tests = EarthGenerator.class.getDeclaredField("coverLacked");
                tests.setAccessible(true);
                assertEquals(1, ((java.util.Map<?, ?>) tests.get(late)).size(), "one test for all that lacked it");
                refused[0] = false;
                var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                forget.setAccessible(true);
                forget.invoke(cover);
                for (int wait = 0; wait < 1000 && !late.farDataReady(level, x, z); wait++) Thread.sleep(10);
                assertTrue(late.farDataReady(level, x, z));
                far = new FarColumn();
                late.farColumn(level, x, z, far);
                assertFalse(far.provisional);
                for (int east : new int[] {-900, 500, 560, 800}) for (int south : new int[] {-30, 0, 20, 90}) {
                    late.ground(world.homeX + east, world.homeZ + south, is);
                    whole.ground(world.homeX + east, world.homeZ + south, was);
                    assertArrayEquals(was, is, east + ", " + south);
                    late.farGround(level, world.homeX + east, world.homeZ + south, is);
                    whole.farGround(level, world.homeX + east, world.homeZ + south, was);
                    assertArrayEquals(was, is, "far at " + east + ", " + south);
                }
            }
        } finally { server.stop(0); }
    }
}
