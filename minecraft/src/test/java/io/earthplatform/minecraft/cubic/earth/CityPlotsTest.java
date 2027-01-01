package io.earthplatform.minecraft.cubic.earth;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityWaterfront;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.HeightMapFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.CityPlots.Ground;
import io.earthplatform.minecraft.cubic.earth.CityPlots.Tree;
import io.earthplatform.minecraft.cubic.earth.CityStreetsTest.Town;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.earthplatform.minecraft.cubic.earth.CityStreetsTest.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

/** The ground between houses: whose it is, what lies on it, and the trees a town has planted. */
class CityPlotsTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** Four rows of houses of 10 by 10, 24 apart, the inner two along a street that runs east at z = 8.5. */
    private static Features suburb(String country) {
        List<Building> houses = new ArrayList<>();
        for (int i = -6; i < 14; i++) for (int z : new int[] {22, -16, 54, -48}) houses.add(house(houses.size() + 1, i * 24, z, 10, 10, 7));
        return new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "minor", false, true, country)));
    }

    private static CityWaterfront area(int x0, int z0, int x1, int z1, int flag) {
        int[] flags = new int[400 * 400];
        for (int z = z0; z < z1; z++) for (int x = x0; x < x1; x++) flags[(z + 200) * 400 + x + 200] = flag;
        return CityWaterfront.raster(-200, -200, 400, flags);
    }

    private static boolean built(Town town, int x, int z) {
        return town.features.buildings().stream().map(b -> b.rings().getFirst()).anyMatch(p -> x >= p[0] && x < p[4] && z >= p[1] && z < p[5]);
    }

    private static List<String> all(Town town, List<int[]> squares) {
        var out = Collections.synchronizedList(new ArrayList<String>());
        squares.parallelStream().forEach(q -> {
            StringBuilder s = new StringBuilder(q[0] + "," + q[1]);
            for (int step = 1; step <= 4; step *= 2) for (int z = q[1]; z < q[1] + 16; z += step) for (int x = q[0]; x < q[0] + 16; x += step)
                s.append(town.streets.plots.at(x, z, step).ordinal());
            out.add(s.append(town.streets.plots.trees(q[0], q[1], 16)).toString());
        });
        return out.stream().sorted().toList();
    }

    @Test void aPlotIsTheSameInEveryOrderAndThread() {
        List<int[]> squares = new ArrayList<>();
        for (int z = -48; z < 80; z += 16) for (int x = -80; x < 144; x += 16) squares.add(new int[] {x, z});
        var whole = all(new Town(FLAT, "Germany", suburb("Germany")), squares);
        assertTrue(whole.stream().anyMatch(s -> s.contains("Tree[")), "there must be trees to compare");
        Random random = new Random(5);
        for (int round = 0; round < 3; round++) {
            Collections.shuffle(squares, random);
            assertEquals(whole, all(new Town(FLAT, "Germany", suburb("Germany")), squares));
        }
        // Each one asked for first, of a town nobody has looked at, its houses in another order.
        var turned = new ArrayList<>(suburb("Germany").buildings());
        Collections.reverse(turned);
        List<String> single = new ArrayList<>();
        for (int[] square : squares) single.addAll(all(new Town(FLAT, "Germany", new Features(turned, suburb("Germany").roads())), List.of(square)));
        assertEquals(whole, single.stream().sorted().toList());
        // Columns as near to one house as to the next, which look different.
        List<Building> pair = new ArrayList<>();
        for (int i = -6; i < 14; i++) for (int z : new int[] {22, -16, 54, -48}) pair.add(house(pair.size() + 1, i * 24, z, 11, i % 2 == 0 ? 10 : 14, 7));
        var even = new Town(FLAT, "Germany", new Features(pair, suburb("Germany").roads()));
        List<Building> odd = new ArrayList<>(pair);
        Collections.reverse(odd);
        assertEquals(all(even, squares), all(new Town(FLAT, "Germany", new Features(odd, suburb("Germany").roads())), squares));
    }

    /** Houses that are laid again, as where the map has none and their heights come late, have their plots made anew. */
    @Test void plotsGoByTheHousesAsTheyWereLaidLast() {
        List<int[]> squares = new ArrayList<>();
        for (int z = -48; z < 80; z += 16) for (int x = -80; x < 144; x += 16) squares.add(new int[] {x, z});
        Features before = suburb("Germany");
        // The same houses further from the street, and one in five gone.
        List<Building> moved = new ArrayList<>();
        for (Building b : before.buildings()) if (b.id() % 5 != 0) {
            double[] p = b.rings().getFirst();
            int off = p[1] > 8 ? 5 : -5;
            moved.add(new Building(b.id(), List.of(new double[] {p[0], p[1] + off, p[2], p[3] + off, p[4], p[5] + off, p[6], p[7] + off}), 9, 0, ""));
        }
        Features after = new Features(moved, before.roads());
        var town = new Town(FLAT, "Germany", before);
        var fresh = new Town(FLAT, "Germany", after);
        town.homes = fresh.homes = true;
        var old = all(town, squares);
        List<String> ways = ways(town, before);
        town.map = fresh::local;
        town.laid++;
        var anew = all(fresh, squares);
        assertNotEquals(old, anew);
        assertEquals(anew, all(town, squares));
        assertNotEquals(ways, ways(fresh, after));
        assertEquals(ways(fresh, after), ways(town, after));
    }

    private static List<String> ways(Town town, Features features) {
        var plots = town.streets.plots;
        return features.buildings().stream().map(b -> plots.yard(b) + java.util.Arrays.toString(plots.path(b, town.streets.building(b)))).toList();
    }

    /** Whoever is given something kept of a plot learns of all the houses that had a say in it. */
    @Test void whatIsKeptOfAPlotSaysFromHowFarItsHousesCome() {
        var features = suburb("Germany");
        Building house = features.buildings().get(4 * 6);
        for (String what : List.of("whose ground it is", "a yard", "the trees", "the way to a door")) {
            var town = new Town(FLAT, "Germany", features);
            town.homes = true;
            keptSaysWhatItIsMadeOf(town, what, streets -> {
                switch (what) {
                    case "whose ground it is" -> assertTrue(streets.plots.any(0, 0, 16) && streets.plots.at(4, 20, 1) != Ground.WILD);
                    case "a yard" -> assertTrue(streets.plots.yard(house).settled());
                    case "the trees" -> assertFalse(streets.plots.trees(0, 0, 64).isEmpty());
                    default -> assertTrue(streets.plots.path(house, home(town, house)).length > 0);
                }
            });
        }
    }

    private final java.util.Map<Town, CityBuilding> homes = new java.util.HashMap<>();
    /** Made once, as the game does. */
    private CityBuilding home(Town town, Building house) { return homes.computeIfAbsent(town, t -> t.streets.building(house)); }

    @Test void stoneRunsRoundEveryHouse() {
        var farm = new Features(List.of(house(1, 20, 24, 14, 10, 7)), List.of(road(-160, 8.5, 360, 8.5, "minor", false, false, "Germany")));
        for (Town town : List.of(new Town(FLAT, "Germany", suburb("Germany")), new Town(FLAT, "Germany", farm),
                new Town((x, z) -> 64 + Math.floorDiv(x + z, 7), "Germany", suburb("Germany")))) {
            var cells = town.area(-2, 16, 64, 24);
            int walls = 0;
            for (int x = -1; x < 61; x++) for (int z = 17; z < 39; z++) {
                if (built(town, x, z) || !built(town, x + 1, z) && !built(town, x - 1, z) && !built(town, x, z + 1) && !built(town, x, z - 1)) continue;
                walls++;
                assertNotNull(paving(cells[x + 2][z - 16]), "along the wall at " + x + ", " + z);
                // It lies on the land, which a house is never below at its uphill side.
                int high = halves(cells[x + 2][z - 16]);
                // Beside a lawn exactly so, but for the bank of the street and the way up to a door.
                int off = Math.abs(high - 2 * town.land(x, z));
                assertTrue(off == 0 || off <= 4 && (z < 20 || town.streets.doorway(x + .5, z + .5, 8)), x + ", " + z + ": " + high + " on " + 2 * town.land(x, z));
            }
            assertTrue(walls >= 40, "" + walls);
        }
    }

    @Test void aHouseWithRoomBesideItHasADriveToTheStreet() {
        var town = new Town(FLAT, "Germany", suburb("Germany"));
        int drives = 0;
        for (Building house : town.features.buildings()) {
            double[] ring = house.rings().getFirst();
            if (ring[1] != 22 || ring[0] < -72 || ring[0] > 200) continue;
            var yard = town.streets.plots.yard(house);
            assertEquals(Ground.LAWN, yard.ahead());
            assertEquals(Ground.LAWN, yard.behind());
            assertTrue(yard.nz() == -1 && yard.nx() == 0, "it faces the street");
            List<Integer> over = IntStream.range((int) ring[0] - 12, (int) ring[0] + 24).filter(x -> yard.at(x + .5, 20.5) == Ground.DRIVE && town.streets.plots.at(x, 20, 1) == Ground.DRIVE).boxed().toList();
            assertTrue(over.size() == 2 || over.size() == 3, "a drive " + over.size() + " wide");
            drives++;
            for (int x : over) for (int z = 21; !town.streets.plots.street(x, z); z--)
                assertNotNull(paving(town.cell(x, z)), "the drive at " + x + ", " + z);
        }
        assertEquals(12, drives);
        // No room between walls that stand five apart.
        List<Building> row = new ArrayList<>();
        for (int i = -10; i < 30; i++) for (int z : new int[] {26, 60}) row.add(house(row.size() + 1, i * 15, z, 10, 10, 7));
        var tight = new Town(FLAT, "Germany", new Features(row, suburb("Germany").roads()));
        assertEquals(Ground.LAWN, tight.streets.plots.yard(row.get(30)).ahead());
        for (int x = 0; x < 128; x++) for (int z = 16; z < 40; z++) assertNotEquals(Ground.DRIVE, tight.streets.plots.at(x, z, 1), x + ", " + z);
    }

    @Test void aPathGoesRoundOneCornerButThroughNoWall() {
        var features = new Features(suburb("Germany").buildings(), List.of(road(-160, 12.5, 360, 12.5, "minor", false, true, "Germany")));
        var plots = new Town(FLAT, "Germany", features).streets.plots;
        // The second house faces south, the way its street lies.
        Building house = features.buildings().stream().filter(b -> b.rings().getFirst()[0] == 48 && b.rings().getFirst()[1] == -16).findFirst().orElseThrow();
        var yard = plots.yard(house);
        assertEquals(1, yard.nz());
        for (int[] door : new int[][] {{52, -6, 0, 1}, {58, -10, 1, 0}, {47, -10, -1, 0}}) {
            int[] path = plots.path(yard, door[0], door[1], door[2], door[3]);
            assertTrue(path.length >= 8, "door " + door[0]);
            int x = door[0], z = door[1];
            for (int k = 0; k < path.length; k += 2) {
                assertEquals(1, Math.abs(path[k] - x) + Math.abs(path[k + 1] - z));
                x = path[k];
                z = path[k + 1];
                assertFalse(plots.street(x, z) || x >= 48 && x < 58 && z < -6);
                assertTrue(plots.approached(house, x & ~15, z & ~15, 16), "the chunk of " + x + ", " + z + " must know of it");
            }
            assertTrue(plots.street(x, z + 1), "up to the street");
        }
        assertEquals(0, plots.path(yard, 52, -17, 0, -1).length, "none from a back door");
        // A shed right across the front.
        var shut = new ArrayList<>(features.buildings());
        shut.add(house(999, 40, -2, 30, 2, 3));
        var closed = new Town(FLAT, "Germany", new Features(shut, features.roads())).streets.plots;
        assertEquals(0, closed.path(closed.yard(house), 52, -6, 0, 1).length);
    }

    @Test void aPathIsWholeAtTheEdgeOfAChunkAlsoWhereTheStreetIsAslant() {
        var plots = new Town(FLAT, "Germany", suburb("Germany")).streets.plots;
        double s = Math.sqrt(.5);
        Building house = house(5000, 8, 0, 10, 10, 7);
        // As far as a path can go: straight on, and round a corner.
        for (int sx = -1; sx <= 1; sx += 2) for (int sz = -1; sz <= 1; sz += 2) for (double depth : new double[] {8, 24}) {
            var town = new Town(FLAT, "Germany", new Features(List.of(house), List.of()));
            double cx = 13, cz = 5, far = depth + 7.07 + 4;
            double px = cx + sx * s * far, pz = cz + sz * s * far;
            var aslant = new Town(FLAT, "Germany", new Features(List.of(house), List.of(road(px - 200 * sz * s, pz + 200 * sx * s, px + 200 * sz * s, pz - 200 * sx * s, "minor", false, true, "Germany"))));
            plots = aslant.streets.plots;
            var yard = plots.yard(house);
            if (!yard.path()) continue;
            for (int[] out : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int x = out[0] == 0 ? 13 : out[0] > 0 ? 18 + CityHome.REACH - 1 : 8 - CityHome.REACH, z = out[1] == 0 ? 5 : out[1] > 0 ? 10 + CityHome.REACH - 1 : -CityHome.REACH;
                int[] path = plots.path(yard, x, z, out[0], out[1]);
                for (int k = 0; k < path.length; k += 2) {
                    assertTrue(plots.approached(house, path[k] & ~15, path[k + 1] & ~15, 16), path[k] + ", " + path[k + 1] + " " + yard);
                    assertTrue(path[k] >= 8 - CityPlots.MOST && path[k] <= 18 + CityPlots.MOST && path[k + 1] >= -CityPlots.MOST && path[k + 1] <= 10 + CityPlots.MOST);
                }
            }
        }
        // The case that was found.
        var deep = new CityPlots.Yard(true, Ground.LAWN, Ground.LAWN, s, s, 20, 24, 0, 5, 10, 1, 0);
        var town = new Town(FLAT, "Germany", new Features(List.of(house), List.of()));
        town.streets.plots.keep(house, deep);
        assertTrue(town.streets.plots.approached(house, 48, 0, 16));
        assertFalse(town.streets.plots.approached(house, 96, 0, 16));
        assertFalse(town.streets.plots.approached(house, -64, 0, 16));
    }

    @Test void noPathCrossesWhatTheMapHas() {
        var features = suburb("Germany");
        var open = new Town(FLAT, "Germany", features);
        open.homes = true;
        Building house = features.buildings().stream().filter(b -> b.rings().getFirst()[0] == 48 && b.rings().getFirst()[1] == 22).findFirst().orElseThrow();
        int[] path = open.streets.plots.path(house, open.building(house, 0));
        assertTrue(path.length > 0);
        for (int flag : new int[] {CityWaterfront.SAND, CityWaterfront.GRASS, CityWaterfront.PITCH, CityWaterfront.POOL}) {
            var town = new Town(FLAT, "Germany", new Features(features.buildings(), features.roads(), area(path[0] - 1, path[1] - 1, path[0] + 2, path[1] + 1, flag)));
            town.homes = true;
            assertEquals(0, town.streets.plots.path(house, town.building(house, 0)).length);
        }
    }

    @Test void gardensAreWhatTheCountryHas() {
        for (String country : List.of("Spain", "Japan", "Mexico")) for (int z = -5; z < 22; z++) for (int x = 0; x < 48; x++) {
            Ground ground = new Town(FLAT, country, suburb(country)).streets.plots.at(x, z, 1);
            assertTrue(ground == Ground.PAVED, country + " " + x + ", " + z + ": " + ground);
            if (x % 16 != 0) x += 15;
        }
        var desert = new Town(FLAT, "United States", suburb("United States"));
        desert.dry = true;
        int yards = 0, lawns = 0, bushes = 0;
        Set<net.minecraft.world.level.block.Block> tops = new HashSet<>();
        var cells = desert.area(0, 0, 192, 80);
        for (int x = 0; x < 192; x++) for (int z = 0; z < 80; z++) {
            Ground ground = desert.streets.plots.at(x, z, 1);
            if (desert.streets.plots.street(x, z) || !desert.streets.plots.trees(x, z, 1).isEmpty()) continue;
            if (ground == Ground.LAWN) {
                lawns++;
                assertTrue(lawn(cells[x][z]), x + ", " + z);
            }
            assertNotEquals(Ground.GRAVEL, ground);
            if (ground != Ground.DESERT) continue;
            yards++;
            var cell = cells[x][z];
            BlockState top = cell.state(64, 1, CitySampling.NEAR), plant = cell.state(65, 1, CitySampling.NEAR);
            if (top.is(SMOOTH_STONE)) continue; // the path to a door
            tops.add(top.getBlock());
            assertFalse(top.is(GRAVEL) || lawn(cell), x + ", " + z);
            assertFalse(cell.state(64, 2, CitySampling.FAR).isAir());
            assertTrue(cell.state(65, 2, CitySampling.FAR).isAir(), "no plant from afar");
            if (!top.is(SAND)) assertTrue(plant.isAir() || plant.is(ACACIA_LEAVES), x + ", " + z + ": " + plant);
            else assertTrue(plant.is(DEAD_BUSH) || plant.is(CACTUS), "sand is for plants alone");
            if (plant.isAir()) continue;
            bushes++;
            assertFalse(cell.open(), "nobody lands on a cactus");
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) for (int y = 65; y < 68 && plant.is(CACTUS); y++) {
                int px = x + d[0], pz = z + d[1];
                if (px >= 0 && pz >= 0 && px < 192 && pz < 80 && cells[px][pz] != null) assertTrue(cells[px][pz].state(y, 1, CitySampling.NEAR).isAir(), "a cactus needs air round it");
            }
        }
        assertTrue(yards > 5000 && lawns > yards / 20 && lawns < yards / 2 && bushes > yards / 200, yards + " " + lawns + " " + bushes);
        assertTrue(tops.size() >= 3 && Set.of(SAND, WHITE_TERRACOTTA, PACKED_MUD, SMOOTH_SANDSTONE).containsAll(tops), "" + tops);
        // A farm's land is as it was but for the strip along its walls and the way in.
        var farm = new Town(FLAT, "Germany", new Features(List.of(house(1, 20, 24, 14, 10, 7)), suburb("Germany").roads()));
        int wild = 0;
        for (int x = 0; x < 64; x++) for (int z = 20; z < 50; z++) {
            Ground ground = farm.streets.plots.at(x, z, 1);
            assertTrue(ground == Ground.WILD || ground == Ground.STRIP || ground == Ground.GRAVEL, x + ", " + z + ": " + ground);
            if (ground == Ground.WILD) wild++;
        }
        assertTrue(wild > 1500, "" + wild);
    }

    @Test void aGardenGoesOnWhereAChunkHasNothingElse() {
        List<Building> houses = new ArrayList<>();
        for (int i = -6; i < 14; i++) for (int z : new int[] {16, 58, -50}) houses.add(house(houses.size() + 1, i * 24, z, 10, 10, 7));
        var town = new Town(FLAT, "Germany", new Features(houses, List.of(road(-160, -12.5, 360, -12.5, "minor", false, true, "Germany"))));
        assertTrue(town.local(16, 32, 16).buildings().isEmpty() && town.local(16, 32, 16).roads().isEmpty());
        for (int x = 16; x < 32; x++) for (int z = 32; z < 48; z++) assertTrue(lawn(town.cell(x, z)) || pit(town.cell(x, z)) || !town.streets.plots.trees(x, z, 1).isEmpty(), x + ", " + z);
    }

    @Test void plotsCutSmallPiecesOfGarden() {
        int pieces = 0;
        for (int apart = 14; apart <= 18; apart++) pieces += flecks(apart);
        assertTrue(pieces > 5, "" + pieces);
    }

    /** Whole pieces of lawn between houses that stand close together, none too small. */
    private static int flecks(int apart) {
        List<Building> houses = new ArrayList<>();
        Random random = new Random(3);
        for (int i = -6; i < 16; i++) for (int j = -4; j < 10; j++) houses.add(house(houses.size() + 1, i * apart + random.nextInt(4), 20 + j * apart + random.nextInt(4), 9 + random.nextInt(4), 9 + random.nextInt(4), 7));
        var features = new Features(houses, suburb("United Kingdom").roads());
        var plots = new Town(FLAT, "United Kingdom", features).streets.plots;
        int wide = 224;
        boolean[] green = new boolean[wide * wide], seen = new boolean[wide * wide];
        // From the far end, so that the squares are asked in another order than elsewhere.
        for (int k = wide * wide - 1; k >= 0; k--) green[k] = !plots.street(k % wide - 32, k / wide - 32) && plots.at(k % wide - 32, k / wide - 32, 1) == Ground.LAWN;
        int pieces = 0;
        for (int k = 0; k < green.length; k++) {
            if (!green[k] || seen[k]) continue;
            var queue = new java.util.ArrayDeque<>(List.of(k));
            seen[k] = true;
            int size = 0;
            boolean cut = false;
            while (!queue.isEmpty()) {
                int at = queue.remove(), x = at % wide, z = at / wide;
                size++;
                cut |= x == 0 || z == 0 || x == wide - 1 || z == wide - 1;
                for (int n : new int[] {x < wide - 1 ? at + 1 : at, x > 0 ? at - 1 : at, z < wide - 1 ? at + wide : at, z > 0 ? at - wide : at}) if (green[n] && !seen[n]) { seen[n] = true; queue.add(n); }
            }
            if (cut) continue;
            pieces++;
            assertTrue(size >= 48, "a fleck of " + size + " at " + (k % wide - 32) + ", " + (k / wide - 32));
        }
        for (int z = -32; z < 192; z += 7) for (int x = -32; x < 192; x += 7)
            assertEquals(plots.at(x, z, 1), new Town(FLAT, "United Kingdom", features).streets.plots.at(x, z, 1), "whoever asks first: " + x + ", " + z);
        return pieces;
    }

    /** Where the land cover has the ground of a town, a village still has grass round its houses, and a warehouse hasn't. */
    /** A made-up town of 256 by 256: houses this way and that, streets, and footpaths between the gardens. */
    private static Features jumble(int seed, int spread, double from, double to) {
        var random = new java.util.Random(seed);
        List<Building> houses = new ArrayList<>();
        List<Road> roads = new ArrayList<>();
        // Houses stand square to the axes here, so the streets may lean only a little.
        double turn = (seed & 1) * Math.PI / 2 + (random.nextDouble() - .5) * .3, dx = Math.cos(turn), dz = Math.sin(turn);
        for (int k = -6; k <= 6; k++) {
            double away = k * spread;
            roads.add(road(-away * dz - 400 * dx, away * dx - 400 * dz, -away * dz + 400 * dx, away * dx + 400 * dz, (k & 1) == 0 ? "residential" : "path", false, true, "Germany"));
        }
        for (int i = -12; i <= 12; i++) for (int k = -6; k <= 6; k += 2) for (int side = -1; side <= 1; side += 2) {
            double along = i * (16 + seed % 9) + random.nextInt(5), off = k * spread + side * spread * (from + random.nextDouble() * (to - from));
            int x = (int) (along * dx - off * dz), z = (int) (along * dz + off * dx), wide = 7 + random.nextInt(5), deep = 7 + random.nextInt(5);
            if (random.nextInt(8) > 0) houses.add(house(houses.size() + 1 + seed * 10000, x, z, wide, deep, 7));
        }
        return new Features(houses, roads);
    }

    @Test void farViewsAndNearOnesAgreeWhicheverComesFirst() {
        int small = 0, lawn = 0;
        for (int seed = 0; seed < 24; seed++) {
            var features = jumble(seed, 34 + seed % 5 * 6, .3, 1.7);
            List<String> first = new ArrayList<>(), last = new ArrayList<>();
            for (boolean far : new boolean[] {true, false}) {
                var plots = new Town(FLAT, "Germany", features).streets.plots;
                List<String> out = far ? first : last;
                int[] levels = far ? new int[] {4, 3, 2, 1, 0} : new int[] {0, 1, 2, 3, 4};
                for (int level : levels) {
                    int step = 1 << level;
                    StringBuilder line = new StringBuilder("level " + level + ": ");
                    for (int z = -128 + (step >> 1); z < 128; z += step) for (int x = -128 + (step >> 1); x < 128; x += step) {
                        Ground ground = plots.at(x, z, step);
                        if (level == 0 && !plots.street(x, z)) { if (ground == Ground.LAWN) lawn++; else if (ground == Ground.STRIP && !plots.strip(x, z)) small++; }
                        line.append(ground.ordinal());
                    }
                    out.add(line.toString());
                }
            }
            Collections.reverse(last);
            assertEquals(last, first, "town " + seed);
        }
        assertTrue(small > 1000 && lawn > 10000, small + " " + lawn);
    }

    @Test void noTreeStandsInTheWayToAnyDoorAndAllSquaresAgree() {
        int trees = 0, ways = 0;
        for (int seed = 0; seed < 24; seed++) {
            var town = new Town(FLAT, "Germany", jumble(seed, 50 + seed % 4 * 8, .35, .65));
            town.homes = true;
            town.leafy = 1;
            Set<Long> firm = new HashSet<>();
            for (Building house : town.features.buildings()) {
                CityBuilding home = town.streets.building(house);
                if (!home.home || home.porch().length() == 0 || !town.streets.plots.yard(house).path()) continue;
                int[] path = town.streets.plots.path(house, home);
                if (path.length > 0) ways++;
                for (int k = 0; k < path.length; k += 2) firm.add((long) path[k] << 32 | path[k + 1] & 0xffffffffL);
            }
            List<Tree> all = town.streets.plots.trees(-128, -128, 256);
            for (Tree tree : all) {
                trees++;
                if (!town.streets.plots.street(tree.x(), tree.z())) for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++)
                    assertFalse(firm.contains((long) tree.x() + dx << 32 | tree.z() + dz & 0xffffffffL), seed + ": " + tree + " in the way to a door");
                for (Tree other : all) assertTrue(other == tree || Math.max(Math.abs(other.x() - tree.x()), Math.abs(other.z() - tree.z())) >= 6, seed + ": " + tree + " and " + other);
            }
        }
        assertTrue(trees > 500 && ways > 500, trees + " " + ways);
    }

    @Test void treesAndPavingStayUnderTheBladesOfATurbine() {
        var model = Turbines.model(100, 0);
        var with = avenue(1);
        with.marks = new Landmarks(new io.earthplatform.geography.globe.MercatorGrid(1), EarthGenerator.SEA,
                List.of(new Landmark("turbine", -19 / 111319.0, 0, 0, Landmark.Footing.MAST, 100, 0, 0, 0, 0, () -> model, (x, z) -> false)));
        var without = avenue(1);
        List<Tree> trees = without.streets.plots.trees(-64, -64, 128);
        int under = 0, trunks = 0;
        for (Tree tree : trees) {
            var stamp = with.landmarks(tree.x() & ~15, tree.z() & ~15, 1);
            var mark = stamp == null ? null : stamp.cells[(tree.z() & 15) * 16 + (tree.x() & 15)];
            if (mark != null && !mark.airy) continue;
            if (mark != null) trunks++;
            assertTrue(with.streets.plots.trees(-64, -64, 128).contains(tree), tree + " is gone");
        }
        for (int level = 0; level <= 2; level++) {
            int step = 1 << level, width = 16 * step;
            for (int cz = -64 / width; cz < 64 / width; cz++) for (int cx = -64 / width; cx < 64 / width; cx++) {
                var stamp = with.landmarks(cx * width, cz * width, step);
                if (stamp == null) continue;
                CityPlan a = with.plan(cx, cz, level), b = without.plan(cx, cz, level);
                for (int i = 0; i < 256; i++) {
                    if (stamp.cells[i] == null || !stamp.cells[i].airy || b.cells[i] == null) continue;
                    assertEquals(b.cells[i].skin(step), a.cells[i].skin(step), level + ": " + i);
                    for (int y = 56; y < 88; y += step) assertEquals(shownAt(b.cells[i], y, step), shownAt(a.cells[i], y, step), level + ": " + i + " at " + y);
                    if (shownAt(b.cells[i], 72 / step * step, step) != null) under++;
                    assertNotNull(a.cells[i].state(a.cells[i].sampled(Math.floorDiv(a.cells[i].top(), step) * step, step), step, CitySampling.FAR), "the blade itself");
                }
            }
        }
        assertTrue(under > 3 && trunks > 0, under + " " + trunks);
    }

    private static BlockState shownAt(CityPlan.Cell cell, int y, int step) {
        BlockState state = cell.state(cell.sampled(y, step), step, CitySampling.FAR);
        // Above what is there a cell with a blade over it says so, and another one leaves it to the air.
        return state == null || state.isAir() ? null : state;
    }

    @Test void dryYardsOfANeighbourhoodLookAlike() {
        var town = new Town(FLAT, "United States", jumble(3, 48, .3, 1.7));
        town.dry = true;
        int same = 0, pairs = 0;
        Set<net.minecraft.world.level.block.Block> all = new HashSet<>();
        for (int z = -128; z < 128; z += 4) for (int x = -128; x < 120; x += 4) {
            var a = town.streets.plots.desert(x, z)[0].getBlock();
            var b = town.streets.plots.desert(x + 8, z)[0].getBlock();
            all.add(a);
            pairs++;
            if (a == b) same++;
        }
        assertTrue(same > .65 * pairs, same + " of " + pairs);
        assertTrue(all.size() > 1, "a few differ");
    }

    @Test void tracksShowOnDevelopedGround(@TempDir Path save) throws Exception {
        var town = new Town(FLAT, "Germany", new Features(List.of(), List.of()));
        town.tracks = List.of(new double[] {-100, 8.5, 100, 8.5}, new double[] {-100, 13.5, 100, 13.5});
        for (int z : new int[] {8, 13}) {
            assertEquals(SPRUCE_PLANKS, town.cell(5, z).state(64, 1, CitySampling.NEAR).getBlock());
            for (int side = -1; side <= 1; side += 2) assertEquals(POLISHED_DEEPSLATE, town.cell(5, z + side).state(64, 1, CitySampling.NEAR).getBlock());
        }
        assertNull(town.cell(5, 5));
        // At level 1 as a line, and not further off.
        assertTrue(java.util.Arrays.stream(town.plan(0, 0, 1).cells).filter(c -> c != null && c.state(64, 2, CitySampling.FAR).is(POLISHED_DEEPSLATE)).count() >= 16);
        for (var cell : town.plan(0, 0, 2).cells) assertNull(cell);
        // From the map, for streets-v4 alone. What runs in a tunnel or over a bridge isn't there.
        CityFixture.write(save, 8192, 8192, CityFixture.join(CityFixture.road("", "rail", 40, 60, 200, 60), CityFixture.road("tunnel", "rail", 40, 90, 200, 90), CityFixture.road("bridge", "rail", 40, 120, 200, 120)));
        for (int[] other : new int[][] {{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(world, world.cover, save);
            double[] line = city.tracks(0, 0, 400).getFirst();
            assertEquals(1, city.tracks(0, 0, 400).size());
            int x = (int) (line[0] + line[2]) / 2, z = (int) Math.floor(line[1]);
            assertEquals(line[1], line[3], .01);
            assertEquals(0, city.tracks(x, z + 20, 16).size());
            assertTrue(city.tracks(x, z, 16).size() == 1);
            CityPlan plan = CityPlan.build(x & ~15, z & ~15, 1, city, city.nearby(x & ~15, z & ~15, 16), null);
            assertNotNull(plan.cells[(z & 15) * 16 + (x & 15)], "a track where there is no street or house");
        }
    }

    /** Two tiles cut and round a track differently where they overlap. A small area and a large one see the same copies. */
    @Test void aTrackOverTheEdgeOfATileIsTheSameNearAndFar(@TempDir Path save) throws Exception {
        CityFixture.write(save, 8191, 8192, CityFixture.road("", "rail", 3896, 54, 4160, 144));
        CityFixture.write(save, 8192, 8192, CityFixture.road("", "rail", -64, 101, 200, 191));
        for (int[] other : new int[][] {{8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(world, world.cover, save);
            int shown = 0;
            for (int z = 0; z < 128; z++) for (int x = -64; x < 128; x++) {
                boolean[] on = new boolean[3];
                for (int level = 0; level < 3; level++) {
                    int width = 16 << level;
                    for (double[] track : city.tracks(Math.floorDiv(x, width) * width, Math.floorDiv(z, width) * width, width))
                        on[level] |= CityStreets.away(track, x + .5, z + .5) < CityStreets.TRACK;
                }
                assertTrue(on[0] == on[1] && on[1] == on[2], x + ", " + z + ": " + java.util.Arrays.toString(on));
                if (on[0]) shown++;
            }
            assertTrue(shown > 100, "" + shown);
        }
    }

    @Test void noPathToADoorCrossesATrack() {
        int ways = 0, cut = 0;
        for (int shift = 0; shift < 24; shift += 3) {
            List<Building> houses = new ArrayList<>();
            for (int i = -6; i < 14; i++) houses.add(house(houses.size() + 1, i * 24 + shift, 30, 10, 10, 7));
            var features = new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "minor", false, true, "Germany")));
            Town free = new Town(FLAT, "Germany", features), railway = new Town(FLAT, "Germany", features);
            free.homes = railway.homes = true;
            // One that runs between the houses and the street, as far as x = 60.
            railway.tracks = List.of(new double[] {-200, 21.5, 60, 21.5});
            for (Building house : houses) {
                int[] open = free.streets.plots.path(house, free.streets.building(house)), path = railway.streets.plots.path(house, railway.streets.building(house));
                boolean over = false;
                for (int k = 0; k < open.length; k += 2) over |= CityStreets.away(railway.tracks.getFirst(), open[k] + .5, open[k + 1] + .5) < CityStreets.TRACK;
                if (over) cut++;
                else if (open.length > 0) ways++;
                assertArrayEquals(over ? new int[0] : open, path, "house " + house.id());
            }
            for (int x = -64; x < 48; x++) assertEquals(SPRUCE_PLANKS, railway.cell(x, 21).state(64, 1, CitySampling.NEAR).getBlock(), x + "");
        }
        assertTrue(ways > 20 && cut > 20, ways + " " + cut);
    }

    @Test void noTreeStandsBesideTheLowestStepOnASlope() {
        int near = 0;
        for (int front = 13; front < 21; front++) for (int shift = 0; shift < 16; shift++) for (int slope = -6; slope <= 6; slope++) for (int apart : new int[] {10, 18, 24}) {
            List<Building> houses = new ArrayList<>();
            for (int i = -12; i < 13; i++) for (int row = 0; row < 2; row++) houses.add(house(i + 13 + 50 * row + 100 * front + 10000 * shift, i * apart + shift, row == 0 ? front : 8 - front, 8, 9, 7));
            int across = slope, rise = shift & 3;
            var town = new Town((x, z) -> 80 + Math.floorDiv(x * across, 6) + Math.clamp((z - 9) * rise / 4, 0, 12), "Germany", new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "tertiary", false, true, "Germany"))));
            town.homes = true;
            town.leafy = 1;
            List<Tree> trees = town.streets.plots.trees(-64, -64, 128);
            for (Building house : houses) {
                CityHome.Porch porch = town.streets.building(house).porch();
                for (int k = 0; k < porch.length(); k++) for (Tree tree : trees) {
                    int away = Math.max(Math.abs(porch.x(k) - tree.x()), Math.abs(porch.z(k) - tree.z()));
                    assertTrue(away > 1, tree + " beside step " + k + " of house " + house.id() + ", front " + front + ", slope " + slope);
                    if (away < 4 && porch.length() > 1) near++;
                }
            }
        }
        assertTrue(near > 5, "" + near);
    }

    /** A port without a house: its ground and its tracks come with the land cover, near and far. */
    @Test void aRefusedLandCoverIsWaitedForWhereNoHouseStands(@TempDir Path save) throws Exception {
        CityFixture.write(save, 8192, 8192, CityFixture.road("", "rail", 40, 60, 400, 60));
        for (int[] other : new int[][] {{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        boolean[] refused = {true};
        HttpServer server = LocalServers.create();
        server.setExecutor(Executors.newFixedThreadPool(8, Thread.ofPlatform().daemon().factory()));
        server.start();
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> WorldCoverSource.BUILT_UP)) {
            server.createContext("/", exchange -> answer(exchange, world.coverBase, refused[0]));
            CityEarthGenerator whole = city(world, world.cover, save);
            double[] line = whole.tracks(0, 0, 400).getFirst();
            int x = (int) (line[0] + line[2]) / 2, z = (int) Math.floor(line[1]), cx = x >> 4, cz = z >> 4;
            try (WorldCoverSource cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
                CityEarthGenerator late = city(world, cover, save);
                long mark = late.lackMark();
                assertFalse(late.inBuiltUp(x, z, 1));
                assertNotNull(late.lackedSince(mark), "how much is built up lacks it");
                // Far from the track, where no street's plan asks.
                mark = late.lackMark();
                tops(late, cx, cz + 40);
                assertNotNull(late.lackedSince(mark), "open ground lacks it");
                mark = late.lackMark();
                var before = tops(late, cx, cz);
                assertNotNull(late.lackedSince(mark), "the plan lacks the land cover");
                assertFalse(before.contains(POLISHED_DEEPSLATE));
                for (int level = 1; level <= 3; level++) for (int off = 0; off <= 12; off += 12) {
                    var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                    late.farColumnCompact(level, (cx >> level) + off, cz >> level, out);
                    assertTrue(out.provisional, "level " + level + ", " + off);
                    assertFalse(late.farDataReady(level, (cx >> level) + off, cz >> level));
                }
                // Farther out a town is drawn by the land cover alone, and it is noted there as well.
                for (int level = 4; level <= 6; level++) {
                    mark = late.lackMark();
                    assertEquals(0, districts(late, level, cx >> level, cz >> level, true).size());
                    assertNotNull(late.lackedSince(mark), "level " + level);
                    mark = late.lackMark();
                    districts(late, level, cx >> level, cz >> level, false);
                    assertNull(late.lackedSince(mark), "a quick stand-in waits for nothing");
                    var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                    late.farColumnCompact(level, cx >> level, cz >> level, out);
                    assertTrue(out.provisional, "level " + level);
                    assertFalse(late.farDataReady(level, cx >> level, cz >> level));
                }
                refused[0] = false;
                var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                forget.setAccessible(true);
                forget.invoke(cover);
                for (int wait = 0; wait < 1000 && Double.isNaN(late.leafy(x, z)); wait++) Thread.sleep(10);
                for (int level = 4; level <= 6; level++) {
                    mark = late.lackMark();
                    var there = districts(late, level, cx >> level, cz >> level, true);
                    for (int wait = 0; wait < 1000 && there.isEmpty(); wait++) {
                        Thread.sleep(10);
                        mark = late.lackMark();
                        there = districts(late, level, cx >> level, cz >> level, true);
                    }
                    assertNull(late.lackedSince(mark), "level " + level);
                    assertTrue(there.size() > 200, "level " + level + ": " + there.size());
                    assertEquals(districts(whole, level, cx >> level, cz >> level, true), there);
                    assertTrue(late.farDataReady(level, cx >> level, cz >> level));
                }
                mark = late.lackMark();
                assertTrue(late.inBuiltUp(x, z, 1));
                assertEquals(tops(whole, cx, cz + 40), tops(late, cx, cz + 40));
                var after = tops(late, cx, cz);
                assertNull(late.lackedSince(mark));
                assertEquals(tops(whole, cx, cz), after);
                assertTrue(after.contains(POLISHED_DEEPSLATE) && after.contains(SPRUCE_PLANKS) && after.contains(LIGHT_GRAY_CONCRETE), "" + after);
                for (int level = 1; level <= 3; level++) for (int off = 0; off <= 12; off += 12) {
                    assertTrue(late.farDataReady(level, (cx >> level) + off, cz >> level));
                    var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                    late.farColumnCompact(level, (cx >> level) + off, cz >> level, out);
                    assertFalse(out.provisional, "level " + level + ", " + off);
                }
            }
        } finally { server.stop(0); }
    }

    /** What a far column shows where it is town, by its cells. */
    private static java.util.Map<Integer, BlockState> districts(CityEarthGenerator city, int level, int cx, int cz, boolean finished) {
        var horizon = new CityHorizon(city, level, cx, cz).roofs(city, 1234);
        if (finished) horizon.real();
        var land = new io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface(EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS), PODZOL.defaultBlockState(), DIRT.defaultBlockState(), 0, 0, 0, 0, 0, false);
        java.util.Map<Integer, BlockState> out = new java.util.HashMap<>();
        for (int i = 0; i < 18 * 18; i++) {
            int x = (cx * 16 + i % 18 - 1 << level) + (1 << level - 1), z = (cz * 16 + i / 18 - 1 << level) + (1 << level - 1);
            int[] sample = {70, io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY};
            horizon.raise(x, z, sample);
            BlockState top = horizon.surface(x, z, sample[0], sample[1], 0, land).top();
            if (!top.is(PODZOL)) out.put(i, top);
        }
        return out;
    }

    /** A column that lacked its land cover alone is made again when that comes, whatever has become of the server of the heights. */
    @Test void aColumnWithoutLandCoverWaitsForNoHeights(@TempDir Path save) throws Exception {
        boolean[] refused = {true};
        HttpServer server = LocalServers.create();
        server.setExecutor(Executors.newFixedThreadPool(8, Thread.ofPlatform().daemon().factory()));
        server.start();
        // Open country in the west, and a town east of home, which lies at 22 km.
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> x < 0 ? WorldCoverSource.GRASSLAND : WorldCoverSource.BUILT_UP);
             var houses = HeightMapFixture.town((x, y) -> 80); var map = houses.map(save.resolve("heights"), true);
             var cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
            houses.down = true;
            server.createContext("/", exchange -> answer(exchange, world.coverBase, refused[0]));
            CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(-.2, .2), world.tiles, cover, null, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4, map);
            city.enableShoreV1();
            for (int level = 4; level <= 8; level++) for (int x : new int[] {0, 40_000}) {
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                city.farColumnCompact(level, x >> level + 4, 0, out);
                assertTrue(out.provisional, "level " + level + " at " + x);
                assertFalse(city.farDataReady(level, x >> level + 4, 0), "level " + level + " at " + x);
            }
            refused[0] = false;
            var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
            forget.setAccessible(true);
            forget.invoke(cover);
            for (int level = 4; level <= 8; level++) for (int x : new int[] {0, 40_000}) {
                for (int wait = 0; wait < 1000 && !city.farDataReady(level, x >> level + 4, 0); wait++) Thread.sleep(10);
                assertTrue(city.farDataReady(level, x >> level + 4, 0), "the land cover is there, level " + level + " at " + x);
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                city.farColumnCompact(level, x >> level + 4, 0, out);
                // Only now does a town know that it lacks heights, and waits for them.
                assertEquals(x > 0, out.provisional, "level " + level + " at " + x);
                assertEquals(x == 0, city.farDataReady(level, x >> level + 4, 0), "level " + level + " at " + x);
            }
        } finally { server.stop(0); }
    }

    /** San Gorgonio Pass: what the map calls built up along a freeway is the desert round it, and a desert town is still paved. */
    @Test void theSidesOfAFreewayAreTheDesertItCrosses(@TempDir Path save) throws Exception {
        for (int x = 8199; x <= 8204; x++) for (int z = 8199; z <= 8203; z++) CityFixture.write(save, x, z, new byte[0]);
        for (boolean dry : new boolean[] {true, false}) {
            HttpServer chelsa = EarthForestPlacementTest.chelsa(2941, 3027, dry ? 3050 : 9000, dry ? ClimateSource.BWH : ClimateSource.CFB);
            try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16,
                         (x, z) -> Math.abs(z) < 50 || x > 1000 ? WorldCoverSource.BUILT_UP : WorldCoverSource.SHRUBLAND);
                 var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
                var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(-.2, .2), world.tiles, world.cover, climate, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4);
                city.enableShoreV1();
                int x = world.homeX, z = world.homeZ;
                var side = tops(city, x >> 4, z >> 4);
                var town = tops(city, x + 2000 >> 4, z >> 4);
                for (int voxel = 1; voxel <= 16; voxel *= 2) {
                    assertEquals(!dry, city.townPaved(x, z, voxel), dry + " " + voxel);
                    assertTrue(city.townPaved(x + 2000, z, voxel), dry + " " + voxel);
                }
                assertEquals(java.util.Set.of(dry ? GRAVEL : LIGHT_GRAY_CONCRETE), new java.util.HashSet<>(town));
                if (dry) {
                    assertTrue(side.stream().filter(b -> b == SAND || b == COARSE_DIRT || b == CACTUS || b == DEAD_BUSH).count() > 200, "" + side);
                    assertTrue(!side.contains(GRAVEL) && !side.contains(LIGHT_GRAY_CONCRETE) && !side.contains(GRASS_BLOCK), "" + side);
                } else assertEquals(java.util.Set.of(LIGHT_GRAY_CONCRETE), new java.util.HashSet<>(side));
            } finally { chelsa.stop(0); }
        }
    }

    /** The highest block of each column of a chunk that isn't air. */
    private static List<net.minecraft.world.level.block.Block> tops(CityEarthGenerator city, int cx, int cz) {
        var out = new net.minecraft.world.level.block.Block[256];
        for (int cy = 3; cy < 7; cy++) {
            var made = city.generateZoom(cx, cy, cz);
            for (int i = 0; made != null && i < 4096; i++) {
                BlockState state = made.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                if (!state.isAir()) out[i & 255] = state.getBlock();
            }
        }
        return java.util.Arrays.asList(out);
    }

    private static void answer(com.sun.net.httpserver.HttpExchange exchange, URI base, boolean refused) throws java.io.IOException {
        if (refused) exchange.sendResponseHeaders(403, -1);
        else {
            var from = (HttpURLConnection) base.resolve(exchange.getRequestURI().getPath().substring(1)).toURL().openConnection();
            from.setRequestProperty("Range", exchange.getRequestHeaders().getFirst("Range"));
            int code = from.getResponseCode();
            byte[] body = code == 206 ? from.getInputStream().readAllBytes() : new byte[0];
            if (code == 206) exchange.getResponseHeaders().set("Content-Range", from.getHeaderField("Content-Range"));
            exchange.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
        }
        exchange.close();
    }

    @Test void aVillageStaysGreenWhereTheLandIsPaved() {
        for (boolean dry : new boolean[] {false, true}) for (int level = 0; level <= 3; level++) {
            var town = new Town(FLAT, "Germany", new Features(List.of(house(1, 20, 24, 14, 10, 7), house(2, 200, 200, 60, 40, 9)), suburb("Germany").roads()));
            town.paved = true;
            town.dry = dry;
            int step = 1 << level, half = step >> 1;
            for (int[] at : new int[][] {{24, 46}, {230, 190}}) {
                CityPlan plan = town.plan(Math.floorDiv(at[0], 16 * step), Math.floorDiv(at[1], 16 * step), level);
                var cell = plan.cells[Math.floorDiv(Math.floorMod(at[1], 16 * step), step) * 16 + Math.floorDiv(Math.floorMod(at[0], 16 * step), step)];
                BlockState top = cell == null || cell.keepsVegetation() ? null : cell.state(64, step, level == 0 ? CitySampling.NEAR : CitySampling.FAR);
                if (at[0] == 24) assertTrue(top != null && (dry ? !top.is(GRASS_BLOCK) : top.is(GRASS_BLOCK)), dry + " " + step + ": " + top);
                else assertNull(top, "the yard of a warehouse is as the land");
            }
        }
    }

    @Test void aTerraceCloseToTheStreetHasNoLawnInFront() {
        for (int front : new int[] {23, 31}) {
            List<Building> row = new ArrayList<>();
            for (int i = -14; i < 30; i++) for (int z : new int[] {front, front + 50}) row.add(house(row.size() + 1, i * 7, z, 7, 9, 7));
            var plots = new Town(FLAT, "United Kingdom", new Features(row, suburb("United Kingdom").roads())).streets.plots;
            var yard = plots.yard(row.get(40));
            assertEquals(front == 23 ? Ground.PAVED : Ground.LAWN, yard.ahead(), yard.toString());
            assertEquals(Ground.LAWN, yard.behind());
        }
    }

    @Test void gapsOfFourBlocksArePavedWhicheverWayTheyRun() {
        // Two streets side by side with at most four blocks between their pavements, or far more, straight and aslant.
        for (double[] way : new double[][] {{1, 0}, {.8, .6}, {Math.sqrt(.5), Math.sqrt(.5)}}) for (double apart : new double[] {12, 14, 26}) {
            double dx = way[0], dz = way[1], cx = 40, cz = 40;
            List<Road> roads = new ArrayList<>();
            for (int k = -1; k <= 1; k += 2) roads.add(road(cx - 200 * dx - k * apart / 2 * dz, cz - 200 * dz + k * apart / 2 * dx, cx + 200 * dx - k * apart / 2 * dz, cz + 200 * dz + k * apart / 2 * dx,
                    "minor", false, true, "Germany"));
            List<Building> houses = new ArrayList<>();
            for (int i = -6; i < 7; i++) for (int j = 0; j < 4; j++) {
                double along = i * 24, off = j < 2 ? -apart / 2 - 20 - j * 24 : apart / 2 + 20 + (j - 2) * 24;
                houses.add(house(houses.size() + 1, (int) (cx + along * dx - off * dz) - 4, (int) (cz + along * dz + off * dx) - 4, 8, 8, 7));
            }
            var plots = new Town(FLAT, "Germany", new Features(houses, roads)).streets.plots;
            int paved = 0, green = 0;
            for (double t = -30; t < 30; t++) for (double off = -apart / 2; off <= apart / 2; off++) {
                int x = (int) Math.floor(cx + t * dx - off * dz), z = (int) Math.floor(cz + t * dz + off * dx);
                if (plots.street(x, z)) continue;
                if (plots.at(x, z, 1) == Ground.LAWN) green++;
                else paved++;
            }
            String name = dx + " " + apart + ": " + paved + " paved, " + green + " green";
            if (apart < 20) assertEquals(0, green, name);
            else assertTrue(green > 300 && paved < green / 10, name);
        }
    }

    @Test void pavementsOfACentreAreOneSurface() {
        List<Road> roads = new ArrayList<>();
        for (int i = -3; i < 6; i++) {
            roads.add(road(i * 52, -200, i * 52, 300, "minor", false, true, "France"));
            roads.add(road(-200, i * 52, 300, i * 52, "minor", false, true, "France"));
        }
        var town = new Town(FLAT, "France", new Features(centre(18), roads));
        town.leafy = .6;
        var cells = town.area(0, 0, 104, 104);
        int pits = 0;
        for (int x = 0; x < 104; x++) for (int z = 0; z < 104; z++) {
            if (built(town, x, z)) continue;
            if (pit(cells[x][z])) pits++;
            else assertNotNull(paving(cells[x][z]), "from front to front at " + x + ", " + z);
            assertFalse(lawn(cells[x][z]), x + ", " + z);
        }
        assertTrue(pits < 104, "a tree now and then: " + pits);
    }

    // Trees ---------------------------------------------------------------------------------------

    private static Town avenue(double leafy) {
        List<Road> roads = new ArrayList<>(List.of(road(-160, 8.5, 360, 8.5, "primary", false, true, "France"), road(100.5, 8.5, 100.5, 300, "minor", false, true, "France")));
        List<Building> houses = new ArrayList<>();
        for (int i = -5; i < 10; i++) for (int z : new int[] {28, -40, 64, -76}) if (i != 2 || z < 0) houses.add(house(houses.size() + 1, i * 40 + 2, z, 38, 28, 15));
        var town = new Town(FLAT, "France", new Features(houses, roads));
        town.leafy = leafy;
        return town;
    }

    @Test void streetTreesStandInAPitOnThePavement() {
        var town = avenue(.6);
        var plots = town.streets.plots;
        List<Tree> trees = plots.trees(-64, -4, 256).stream().filter(t -> t.z() < 20).toList();
        assertTrue(trees.size() >= 8, "" + trees.size());
        for (Tree tree : trees) {
            String name = "tree at " + tree.x() + ", " + tree.z();
            double from = Math.abs(tree.z() + .5 - 8.5);
            CityRoads design = town.streets.design(town.features.roads().getFirst(), CityPlan.rank("primary"));
            assertTrue(from > design.radius && from <= design.radius + design.verge, name + " is beside the carriageway");
            assertTrue(tree.z() < 8 || Math.abs(tree.x() - 100) > 8, name + " stands clear of the corner");
            for (Tree other : trees) if (other != tree) assertTrue(Math.max(Math.abs(other.x() - tree.x()), Math.abs(other.z() - tree.z())) >= 6, name);
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) assertFalse(built(town, tree.x() + dx, tree.z() + dz), name + " has room for its leaves");
            // One block of earth, paving round it, a trunk, and leaves one can walk below.
            CityPlan.Cell pit = town.cell(tree.x(), tree.z());
            assertTrue(pit(pit), name);
            assertFalse(pit.open(), name + " is no place to stand");
            // Behind it a garden may begin.
            int kerb = tree.z() > 8 ? -1 : 1;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, kerb}}) assertNotNull(paving(town.cell(tree.x() + d[0], tree.z() + d[1])), name);
            for (int y = tree.ground() + 1; y <= tree.ground() + tree.height(); y++) assertTrue(pit.state(y, 1, CitySampling.NEAR).getBlock() instanceof RotatedPillarBlock, name + " " + y);
            Set<List<Integer>> crown = new HashSet<>();
            for (int dz = -3; dz <= 3; dz++) for (int dx = -3; dx <= 3; dx++) {
                CityPlan.Cell cell = town.cell(tree.x() + dx, tree.z() + dz);
                for (int y = tree.ground() + 1; y < tree.top() + 3; y++) {
                    BlockState state = cell == null ? null : cell.state(y, 1, CitySampling.NEAR);
                    if (state == null || !(state.getBlock() instanceof LeavesBlock)) continue;
                    assertTrue(y > tree.ground() + 3, name + " has leaves in the way");
                    assertTrue(state.getValue(LeavesBlock.PERSISTENT), name);
                    crown.add(List.of(dx, y, dz));
                }
            }
            // Whole, though chunks are made one by one.
            assertTrue(crown.size() > 40, name + ": " + crown.size() + " leaves");
        }
        assertTrue(trees.stream().anyMatch(t -> (t.x() & 15) < 2 || (t.x() & 15) > 13 || (t.z() & 15) < 2 || (t.z() & 15) > 13), "one across the edge of a chunk");
        // As many as the country round it has trees for.
        int few = avenue(0).streets.plots.trees(-64, -4, 256).size(), many = avenue(.6).streets.plots.trees(-64, -4, 256).size();
        assertTrue(few < many, few + " " + many);
    }

    @Test void leavesAreThereForWhoeverAsks() {
        int edges = 0;
        for (int at = 48; at < 64; at++) {
            List<Building> houses = new ArrayList<>();
            for (int j = -5; j < 8; j++) for (int x : new int[] {at - 48, at + 20}) houses.add(house(houses.size() + 1, x, j * 40, 28, 38, 15));
            var town = new Town(FLAT, "France", new Features(houses, List.of(road(at + .5, -200, at + .5, 300, "primary", false, true, "France"))));
            town.leafy = .6;
            for (Tree tree : town.streets.plots.trees(0, -64, 192)) {
                if ((tree.x() & 63) >= 62 || (tree.x() & 63) < 2) edges++;
                for (int d = -2; d <= 2; d++) {
                    assertTrue(town.streets.plots.trees(tree.x() + d, tree.z(), 1).contains(tree), tree + " from " + d);
                    assertTrue(town.streets.plots.trees(tree.x(), tree.z() + d, 1).contains(tree), tree + " from " + d);
                }
            }
        }
        assertTrue(edges > 4, edges + " trees at the edge of a square");
    }

    @Test void noTreeStandsWhereAHouseComesForward() {
        var avenue = avenue(.9);
        List<Building> houses = new ArrayList<>(avenue.features.buildings());
        for (int i = -10; i < 20; i++) houses.add(house(houses.size() + 1, i * 20, 18, 7, 10, 15));
        var town = new Town(FLAT, "France", new Features(houses, avenue.features.roads()));
        town.leafy = .9;
        int trees = 0;
        for (Tree tree : town.streets.plots.trees(-96, 10, 256)) {
            trees++;
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) assertFalse(built(town, tree.x() + dx, tree.z() + dz), tree + " in a wall");
        }
        assertTrue(trees > 0);
    }

    @Test void treesKeepClearOfDoorsAndKerbs() {
        int trees = 0;
        for (int shift = 0; shift < 40; shift += 3) {
            List<Building> houses = new ArrayList<>();
            for (int i = -5; i < 10; i++) for (int z : new int[] {19, -38}) houses.add(house(houses.size() + 1, i * 40 + shift, z, 38, 36, 15));
            var town = new Town(FLAT, "France", new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "primary", false, true, "France"))));
            town.leafy = .9;
            for (Tree tree : town.streets.plots.trees(-64, -4, 192)) {
                trees++;
                assertFalse(town.streets.doorway(tree.x() + .5, tree.z() + .5, 4), tree + " in front of a door");
            }
            // Aslant a block can be half in the carriageway.
            double dx = Math.cos(shift / 50.0), dz = Math.sin(shift / 50.0);
            Road slant = road(-200 * dx, -200 * dz, 200 * dx, 200 * dz, "primary", false, true, "France");
            var open = new Town(FLAT, "France", new Features(List.of(house(1, 20, -60, 20, 20, 15), house(2, -60, 60, 20, 20, 15)), List.of(slant)));
            open.leafy = .9;
            CityRoads design = open.streets.design(slant, CityPlan.rank("primary"));
            for (Tree tree : open.streets.plots.trees(-128, -128, 256)) {
                double from = Math.abs((tree.x() + .5) * dz - (tree.z() + .5) * dx);
                if (from > design.radius + design.verge + 2) continue;
                assertTrue(from > design.radius + .29 && from <= design.radius + design.verge + .01, tree + ": " + from + " of " + design.radius);
            }
        }
        assertTrue(trees > 20, "" + trees);
    }

    @Test void gardenTreesStandOnTheLawn() {
        List<Road> roads = new ArrayList<>(suburb("Germany").roads());
        for (int z : new int[] {37, 42, 47}) roads.add(road(-160, z + .5, 360, z + .5, z == 42 ? "service" : "path", false, true, "Germany"));
        var town = new Town(FLAT, "Germany", new Features(suburb("Germany").buildings(), roads));
        town.leafy = 1;
        assertEquals(SMOOTH_STONE, base(paving(town.cell(0, 37))), "a path between houses is of stone");
        int trees = 0;
        for (Tree tree : town.streets.plots.trees(-64, -64, 256)) {
            if (Math.abs(tree.z() - 8) < 11) continue;
            trees++;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) assertTrue(!town.streets.plots.street(tree.x() + dx, tree.z() + dz)
                    && town.streets.plots.at(tree.x() + dx, tree.z() + dz, 1) == Ground.LAWN, tree + " " + dx + ", " + dz);
        }
        assertTrue(trees > 5, "" + trees);
    }

    @Test void noTreeGrowsIntoAStoreyOverThePavement() {
        var avenue = avenue(.9);
        List<Building> houses = new ArrayList<>(avenue.features.buildings());
        for (int i = -3; i < 6; i++) houses.add(new Building(900 + i, List.of(new double[] {i * 40 + 2, 11, i * 40 + 40, 11, i * 40 + 40, 28, i * 40 + 2, 28}), 15, 4, ""));
        var town = new Town(FLAT, "France", new Features(houses, avenue.features.roads()));
        town.leafy = .9;
        var cells = town.area(-64, 10, 192, 18);
        for (int x = -64; x < 128; x++) for (int z = 11; z < 28; z++) for (int y = 64; y < 90; y++) {
            BlockState state = Math.floorMod(x, 40) < 2 || cells[x + 64][z - 10] == null ? null : cells[x + 64][z - 10].state(y, 1, CitySampling.NEAR);
            if (state != null) assertFalse(state.getBlock() instanceof LeavesBlock || state.is(OAK_LOG), "a tree in a room");
        }
        assertTrue(avenue.streets.plots.trees(-64, 10, 192).stream().anyMatch(t -> t.z() < 20), "there would be one");
        assertEquals(List.of(), town.streets.plots.trees(-64, 10, 192).stream().filter(t -> t.z() < 28 && Math.floorMod(t.x(), 40) > 3 && Math.floorMod(t.x(), 40) < 39).toList(), "nor is one cut off at the storey");
    }

    @Test void treesMakeRoomForWaysAndForWhatTheMapHas() {
        int ways = 0, trees = 0;
        for (int shift = 0; shift < 24; shift += 3) {
            List<Building> houses = new ArrayList<>();
            for (int i = -6; i < 14; i++) for (int z : new int[] {24 + (i & 3), -18, 64, -58}) houses.add(house(houses.size() + 1, i * 24 + shift, z, 10, 10, 7));
            var features = new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "minor", false, true, "Germany"), road(-160, 50.5, 360, 50.5, "minor", false, true, "Germany")),
                    area(60, -60, 90, 90, CityWaterfront.PITCH));
            var town = new Town(FLAT, "Germany", features);
            town.homes = true;
            town.leafy = 1;
            Set<Long> firm = new HashSet<>();
            for (Building house : houses) {
                CityBuilding home = town.streets.building(house);
                CityHome.Porch porch = home.porch();
                for (int k = 0; k < porch.length(); k++) firm.add((long) porch.x(k) << 32 | porch.z(k) & 0xffffffffL);
                int[] path = town.streets.plots.path(house, home);
                if (path.length > 0) ways++;
                for (int k = 0; k < path.length; k += 2) firm.add((long) path[k] << 32 | path[k + 1] & 0xffffffffL);
            }
            for (Tree tree : town.streets.plots.trees(-64, -64, 256)) {
                trees++;
                boolean garden = !town.streets.plots.street(tree.x(), tree.z());
                for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
                    int x = tree.x() + dx, z = tree.z() + dz;
                    assertFalse(x >= 60 && x < 90 && z >= -60 && z < 90, tree + " over a pitch");
                    if (garden && Math.max(Math.abs(dx), Math.abs(dz)) < 2) assertFalse(firm.contains((long) x << 32 | z & 0xffffffffL), tree + " in the way to a door");
                }
            }
        }
        assertTrue(ways > 100 && trees > 200, ways + " " + trees);
    }

    @Test void streetTreesKeepOffTheStepsOfHouses() {
        int near = 0;
        for (int front = 14; front < 24; front++) for (int shift = 0; shift < 8; shift++) {
            List<Building> houses = new ArrayList<>();
            for (int i = -12; i < 28; i++) houses.add(house(i + 13, i * 8 + shift, front, 8, 10, 10));
            var town = new Town(FLAT, "Germany", new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "tertiary", false, true, "Germany"))));
            town.homes = true;
            town.leafy = 1;
            List<Tree> trees = town.streets.plots.trees(-64, -64, 256);
            for (Building house : houses) {
                CityHome.Porch porch = town.streets.building(house).porch();
                for (int k = 0; k < porch.length(); k++) for (Tree tree : trees) {
                    int away = Math.max(Math.abs(porch.x(k) - tree.x()), Math.abs(porch.z(k) - tree.z()));
                    assertTrue(away > 1, tree + " on the steps of a house");
                    if (away < 6) near++;
                }
            }
        }
        assertTrue(near > 5, "" + near);
    }

    @Test void aLampHasItsPlaceBeforeATree() {
        int lamps = 0, trees = 0;
        for (int degrees = 0; degrees < 180; degrees += 15) for (String kind : new String[] {"primary", "secondary", "tertiary"}) {
            double dx = Math.cos(Math.toRadians(degrees)), dz = Math.sin(Math.toRadians(degrees));
            Road slant = road(-600 * dx, -600 * dz, 600 * dx, 600 * dz, kind, false, true, "France");
            var town = new Town(FLAT, "France", new Features(List.of(house(1, 20, -60, 20, 20, 15), house(2, -60, 60, 20, 20, 15), house(3, (int) (200 * dx) + 30, (int) (200 * dz) + 30, 5, 30, 9)), List.of(slant)));
            town.leafy = 1;
            for (Tree tree : town.streets.plots.trees(-320, -320, 640)) {
                trees++;
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    var cell = town.cell(tree.x() + i, tree.z() + j);
                    assertFalse(cell != null && cell.state(tree.ground() + 4, 1, CitySampling.NEAR) != null && cell.state(tree.ground() + 4, 1, CitySampling.NEAR).is(OCHRE_FROGLIGHT), degrees + " " + kind + " " + tree);
                }
            }
            for (var column : town.area(-64, -64, 128, 128)) for (var cell : column) if (cell != null && cell.state(68, 1, CitySampling.NEAR) != null && cell.state(68, 1, CitySampling.NEAR).is(OCHRE_FROGLIGHT)) lamps++;
        }
        assertTrue(lamps > 20 && trees > 50, lamps + " " + trees);
    }

    @Test void treesStandOnThePavingAsItIsLaid() {
        int trees = 0;
        for (IntBinaryOperator land : List.<IntBinaryOperator>of((x, z) -> 64 + Math.floorDiv(z, 4), (x, z) -> 64 + Math.floorDiv(x, 5), (x, z) -> 64 + Math.floorDiv(x - z, 6))) {
            var flat = avenue(1);
            var town = new Town(land, "France", flat.features);
            town.leafy = 1;
            for (Tree tree : town.streets.plots.trees(-96, -96, 256)) {
                trees++;
                var cell = town.cell(tree.x(), tree.z());
                assertEquals(COARSE_DIRT, cell.state(tree.ground(), 1, CitySampling.NEAR).getBlock(), tree + " has its pit at its foot");
                for (int y = tree.ground() + 1; y <= tree.ground() + tree.height(); y++) assertEquals(tree.log(), cell.state(y, 1, CitySampling.NEAR), tree + " " + y);
            }
        }
        assertTrue(trees > 20, "" + trees);
        // A street goes down to pass under a bridge. Its pavements go with it, and have no trees there.
        int away = 0, low = 0;
        for (int shift = 0; shift < 16; shift += 4) {
            var town = new Town((x, z) -> Math.min(69, 64 + Math.max(0, Math.abs(z - 8) - 3)), "Italy", new Features(List.of(house(1, 90, 30, 12, 12, 9), house(2, -60, 30, 12, 12, 9), house(3, 90, -30, 12, 12, 9)),
                    List.of(road(24.5 + shift, -60, 24.5 + shift, 77, "minor", true, true, "Italy"), road(-160, 8.5, 190, 8.5, "primary", false, true, "Italy"))));
            town.leafy = 1;
            Road street = town.features.roads().getLast();
            var field = town.streets.field(-128, -64, 256);
            for (int x = -40; x < 100; x++) if (Math.abs(x - 24 - shift) > 10 && field.dip(street, x, 8.5) < 0) low++;
            for (Tree tree : town.streets.plots.trees(-128, -32, 256)) {
                assertFalse(field.dip(street, tree.x() + .5, 8.5) < 0, tree + " beside a street that goes down");
                away++;
            }
        }
        assertTrue(away > 3 && low > 30, away + " " + low);
    }

    @Test void twoSquaresAgreeOnEveryTree() {
        int close = 0, trees = 0;
        for (int shift = 0; shift < 40; shift++) {
            List<Building> houses = new ArrayList<>();
            // Rows of houses back to back, with their gardens where two squares meet.
            List<Road> roads = new ArrayList<>();
            for (int j = -2; j < 4; j++) {
                roads.add(road(j * 64 + 32.5, -200, j * 64 + 32.5, 400, "minor", false, true, "Germany"));
                for (int i = -8; i < 20; i++) for (int x : new int[] {j * 64 + 45, j * 64 + 11}) houses.add(house(houses.size() + 1 + shift * 1000, x, i * 16 + shift % 7, 9, 8, 7));
            }
            var town = new Town(FLAT, "Germany", new Features(houses, roads));
            town.leaves = x -> Math.floorDiv(x, 64) % 2 == 0 ? .08 : .95;
            List<Tree> all = town.streets.plots.trees(-64, -64, 256);
            trees += all.size();
            for (Tree a : all) for (Tree b : all) if (a != b && Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z())) < 6) close++;
        }
        assertTrue(trees > 300, "" + trees);
        assertEquals(0, close);
    }

    @Test void treesAreThoseOfTheClimate() {
        for (ClimateZone zone : ClimateZone.values()) assertNotNull(CityEarthGenerator.wood(zone), zone.name());
        assertEquals(CityPlots.Wood.JUNGLE, CityEarthGenerator.wood(ClimateZone.of(io.earthplatform.geography.globe.ClimateSource.AF, 26, 27)));
        // La Paz and Quito, then Longyearbyen.
        assertEquals(CityPlots.Wood.OAK, CityEarthGenerator.wood(ClimateZone.of(io.earthplatform.geography.globe.ClimateSource.CWB, 8, 9.5)));
        assertEquals(CityPlots.Wood.OAK, CityEarthGenerator.wood(ClimateZone.of(io.earthplatform.geography.globe.ClimateSource.AF, 14, 15)));
        assertEquals(CityPlots.Wood.NONE, CityEarthGenerator.wood(ClimateZone.of(io.earthplatform.geography.globe.ClimateSource.ET, -6, 4)));
        for (var wood : CityPlots.Wood.values()) {
            var town = avenue(.6);
            town.wood = wood;
            var trees = town.streets.plots.trees(-64, -4, 256);
            assertEquals(wood == CityPlots.Wood.NONE, trees.isEmpty());
            for (Tree tree : trees) assertTrue(tree.log().is(wood.log) && tree.leaves().is(wood.leaves));
        }
    }

    /** What a far level shows under a crown is what it would show there without the tree. */
    @Test void pavingStaysUnderATreeFromAfar() throws Exception {
        for (int land = 64; land < 68; land++) {
            int height = land, seen = 0;
            var avenue = avenue(.9);
            var town = new Town((x, z) -> height, "France", avenue.features);
            town.leafy = .9;
            var bare = new Town((x, z) -> height, "France", avenue.features);
            bare.wood = CityPlots.Wood.NONE;
            for (int level = 1; level <= 2; level++) for (int cz = -1; cz <= 1; cz++) for (int cx = -1; cx <= 1; cx++) {
                int step = 1 << level, x0 = cx * 16 * step, z0 = cz * 16 * step;
                CityPlan with = town.plan(cx, cz, level), without = bare.plan(cx, cz, level);
                for (boolean packed : new boolean[] {true, false}) {
                    BlockState[][] a = CityFarOverlayTest.shown(level, with, height, packed), b = CityFarOverlayTest.shown(level, without, height, packed);
                    for (Tree tree : town.streets.plots.trees(x0, z0, 16 * step)) for (int i = 0; i < 256; i++) {
                        int x = x0 + (i & 15) * step + step / 2, z = z0 + (i >> 4) * step + step / 2;
                        if (Math.abs(x - tree.x()) > 2 || Math.abs(z - tree.z()) > 2 || tree.bottom(x, z) > tree.crown(x, z)) continue;
                        seen++;
                        // The voxels up to the ground, the one with the paving's surface in it last.
                        for (int row = 0; row <= height >> level; row++) assertEquals(b[i][row], a[i][row], (packed ? "packed " : "dense ") + step + " at " + x + ", " + z + " row " + row);
                        assertFalse(a[i][height >> level].isAir());
                        assertTrue(java.util.Arrays.stream(a[i]).anyMatch(s -> s.getBlock() instanceof LeavesBlock || s.is(OAK_LOG)), "and the tree shows");
                    }
                }
            }
            assertTrue(seen > 50, "" + seen);
        }
    }

    @Test void noTreeStandsInAnother() {
        // Gardens back to back, and a street along them.
        List<Building> houses = new ArrayList<>();
        for (int i = -6; i < 24; i++) for (int z = -3; z < 5; z++) houses.add(house(houses.size() + 1, i * 16, z * 32 + (z % 2 == 0 ? 3 : 0), 9, 9, 7));
        var town = new Town(FLAT, "Germany", new Features(houses, suburb("Germany").roads()));
        town.leafy = 1;
        List<Tree> trees = town.streets.plots.trees(-64, -64, 256);
        assertTrue(trees.size() > 20, "" + trees.size());
        for (Tree a : trees) for (Tree b : trees) if (a != b) assertTrue(Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z())) >= 6, a + " " + b);
    }

    @Test void narrowStreetsHaveNoTrees() {
        List<Building> houses = new ArrayList<>();
        for (int i = -5; i < 10; i++) for (int z : new int[] {12, -25, 46}) houses.add(house(houses.size() + 1, i * 20, z, 20, 30, 12));
        var town = new Town(FLAT, "France", new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "minor", false, true, "France"))));
        town.leafy = 1;
        assertEquals(List.of(), town.streets.plots.trees(-64, 0, 128).stream().filter(t -> t.z() < 16 && t.z() > -2).toList());
    }

    @Test void treesAreThereFromAfarAsWell() {
        var town = avenue(.6);
        for (Tree tree : town.streets.plots.trees(-32, -4, 128)) for (int level = 1; level <= 3; level++) {
            int step = 1 << level;
            // A far column is what its middle has, which can be just past a corner of the crown.
            if (step == 4 && Math.floorMod(tree.x(), 4) == 0 && Math.floorMod(tree.z(), 4) == 0) continue;
            CityPlan plan = town.plan(Math.floorDiv(tree.x(), 16 * step), Math.floorDiv(tree.z(), 16 * step), level);
            var cell = plan == null ? null : plan.cells[Math.floorDiv(Math.floorMod(tree.z(), 16 * step), step) * 16 + Math.floorDiv(Math.floorMod(tree.x(), 16 * step), step)];
            boolean there = cell != null && cell.top() > tree.ground() + 2;
            assertEquals(step <= 4, there, "tree at " + tree.x() + ", " + tree.z() + " in steps of " + step);
        }
    }

    @Test void farGroundIsThatOfTheNearOne() {
        for (String country : List.of("Germany", "Spain")) {
            var town = new Town(FLAT, country, suburb(country));
            int seen = 0;
            for (int level = 1; level <= 2; level++) for (int cz = 0; cz < 2; cz++) for (int cx = 0; cx < 3; cx++) {
                int step = 1 << level;
                CityPlan plan = town.plan(cx, cz, level);
                for (int i = 0; i < 256; i++) {
                    int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2;
                    Ground near = town.streets.plots.at(x, z, 1);
                    if (built(town, x, z) || town.streets.plots.street(x, z) || near == Ground.WILD || near == Ground.STRIP || town.streets.plots.strip(x, z) || near == Ground.DRIVE) continue;
                    assertEquals(near, town.streets.plots.at(x, z, step), country + " " + x + ", " + z);
                    if (plan.cells[i] == null || !town.streets.plots.trees(x - 2, z - 2, 5).isEmpty()) continue;
                    seen++;
                    assertEquals(near == Ground.LAWN, lawn(plan.cells[i]), country + " " + x + ", " + z + " in steps of " + step);
                }
            }
            // What is narrower than a far column isn't drawn in one.
            for (int z = -5; z < 60; z++) for (int x = 0; x < 96; x++) {
                Ground far = town.streets.plots.at(x, z, 4);
                assertTrue(far != Ground.DRIVE, x + ", " + z);
                if (country.equals("Germany") && far != Ground.STRIP && town.streets.plots.strip(x, z) && z > 32 && z < 54) assertEquals(Ground.LAWN, far, x + ", " + z);
            }
            assertTrue(seen > 300, "" + seen);
        }
    }

    @Test void treesComeBackOnceTheMapOfThemIsThere() {
        var town = avenue(Double.NaN);
        var without = town.streets.plots.trees(-64, -4, 256);
        town.leafy = .9;
        var with = town.streets.plots.trees(-64, -4, 256);
        assertEquals(avenue(.9).streets.plots.trees(-64, -4, 256), with);
        assertNotEquals(without, with);
    }

    /** Where a server refuses the land cover the trees are those of an average place for now, and the right ones once it comes. */
    @Test void plansMadeWithoutTheLandCoverAreMadeAnewWhenItComes(@TempDir Path save) throws Exception {
        List<byte[]> layers = new ArrayList<>();
        for (int i = 0; i < 12; i++) for (int z : new int[] {44, 90, 136, 182}) layers.add(CityFixture.building(7, new int[] {20 + i * 22, z, 30 + i * 22, z, 30 + i * 22, z + 10, 20 + i * 22, z + 10}));
        for (int z : new int[] {26, 118, 210}) layers.add(CityFixture.road("", "residential", 0, z, 300, z));
        layers.add(CityFixture.layer("landuse", 3, new String[] {"class", "residential"}, new int[] {0, 0, 300, 0, 300, 300, 0, 300}));
        CityFixture.write(save, 8192, 8192, CityFixture.join(layers.toArray(byte[][]::new)));
        for (int[] other : new int[][] {{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        boolean[] refused = {true};
        HttpServer server = LocalServers.create();
        server.setExecutor(Executors.newFixedThreadPool(8, Thread.ofPlatform().daemon().factory()));
        server.start();
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> WorldCoverSource.BUILT_UP)) {
            server.createContext("/", exchange -> answer(exchange, world.coverBase, refused[0]));
            CityEarthGenerator whole = city(world, world.cover, save);
            try (WorldCoverSource cover = new WorldCoverSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(5))) {
                CityEarthGenerator late = city(world, cover, save);
                assertTrue(Double.isNaN(late.leafy(100, 100)));
                assertEquals(0, whole.leafy(100, 100));
                long mark = late.lackMark();
                var before = surface(late);
                assertNotNull(late.lackedSince(mark), "what is made from it lacks it too");
                mark = late.lackMark();
                assertEquals(before, surface(late));
                assertNotNull(late.lackedSince(mark), "also when the plans are there already");
                assertNotEquals(surface(whole), before);
                for (Tree tree : whole.streets().plots.trees(34, 18, 220)) if (tree.z() < 48) {
                    assertFalse(whole.allowsLanding(tree.x(), tree.z()), "nobody lands in a trunk");
                    assertEquals(tree.ground(), whole.footing(tree.x(), tree.z()) >> 1, "but a door looks for its way as if it weren't there");
                }
                assertTrue(before.stream().anyMatch(tree -> tree.contains(":")), "cubes with trees");
                refused[0] = false;
                var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                forget.setAccessible(true);
                forget.invoke(cover);
                for (int wait = 0; wait < 1000 && Double.isNaN(late.leafy(100, 100)); wait++) Thread.sleep(10);
                assertEquals(0, late.leafy(100, 100));
                mark = late.lackMark();
                var after = surface(late);
                assertNull(late.lackedSince(mark), "nothing is missing any more");
                assertEquals(surface(whole), after);
            }
            // A plan another thread made, whose data came before this one woke up, does for now but for nothing that is kept.
            var loading = CityEarthGenerator.class.getDeclaredField("loading");
            loading.setAccessible(true);
            @SuppressWarnings("unchecked") var flights = (java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.CompletableFuture<EarthGenerator.Shared<CityPlan>>>) loading.get(whole);
            long far = (40L << 32) ^ 40;
            flights.put(far, java.util.concurrent.CompletableFuture.completedFuture(new EarthGenerator.Shared<>(CityPlan.EMPTY, List.of(() -> false))));
            long mark = whole.lackMark();
            assertTrue(whole.allowsLanding(40 * 16, 40 * 16));
            var lacked = whole.lackedSince(mark);
            assertNotNull(lacked, "who waited lacks it too");
            assertFalse(lacked.getAsBoolean(), "and for good");
            flights.clear();
            // What only the trees lacked is noted for a far column too.
            boolean[] missing = {true};
            java.util.function.BooleanSupplier still = () -> missing[0];
            for (int kind = 0; kind < 2; kind++) {
                missing[0] = true;
                var half = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), world.tiles, world.cover, null, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4) {
                    @Override public double leafy(int x, int z) {
                        if (!missing[0]) return 0;
                        lacks(still);
                        return Double.NaN;
                    }
                };
                var out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                if (kind == 0) half.farColumn(1, 3, 1, out);
                else half.farColumnCompact(1, 3, 1, out);
                assertTrue(out.provisional, "a far column with guessed trees is not kept");
                assertFalse(half.farDataReady(1, 3, 1));
                missing[0] = false;
                assertTrue(half.farDataReady(1, 3, 1), "and is made again once it can be");
                out = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                half.farColumn(1, 3, 1, out);
                assertFalse(out.provisional);
            }
        } finally { server.stop(0); }
    }

    /** Ports, rail yards, car parks and towns whose houses aren't mapped are paved, near and far alike. Patches of a village aren't. */
    @Test void developedGroundWithoutHousesIsPaved(@TempDir Path save) throws Exception {
        // A port of 400 by 400, a car park of 120 by 120, a row of small yards, and a field of bare earth out of town.
        IntBinaryOperator cover = (x, z) -> Math.abs(x) < 200 && Math.abs(z) < 200 || Math.abs(x - 800) < 60 && Math.abs(z) < 60 || z > 600 && z < 1000 && Math.floorMod(x, 90) < 30 && Math.floorMod(z, 90) < 30
                ? WorldCoverSource.BUILT_UP : x < -600 && x > -700 ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, cover)) {
            CityEarthGenerator city = city(world, world.cover, save);
            int[] paved = new int[4], port = new int[4], lot = new int[4], yards = new int[4], bare = new int[4];
            for (int level = 0; level <= 3; level++) {
                for (int j = -180; j <= 180; j += 24) for (int i = -180; i <= 180; i += 24) {
                    port[level]++;
                    if (top(city, level, world.homeX + i, world.homeZ + j).is(LIGHT_GRAY_CONCRETE)) paved[level]++;
                }
                for (int j = -24; j <= 24; j += 8) for (int i = -24; i <= 24; i += 8) if (top(city, level, world.homeX + 800 + i, world.homeZ + j).is(LIGHT_GRAY_CONCRETE)) lot[level]++;
                for (int j = 615; j < 1000; j += 90) for (int i = -435; i < 450; i += 90) {
                    int x = Math.floorDiv(i, 90) * 90 + 15, z = Math.floorDiv(j, 90) * 90 + 15;
                    BlockState top = top(city, level, world.homeX + x, world.homeZ + z);
                    assertFalse(top.is(LIGHT_GRAY_CONCRETE) || top.is(SMOOTH_STONE), level + ": " + x + ", " + z);
                    assertFalse(city.townPaved(world.homeX + x, world.homeZ + z, 1 << level));
                    if (top.is(GRASS_BLOCK)) yards[level]++;
                }
                if (top(city, level, world.homeX - 650, world.homeZ).is(LIGHT_GRAY_CONCRETE)) bare[level]++;
                // The quarter at the corner of a town has little of it round it.
                assertTrue(paved[level] >= .9 * port[level], level + ": " + paved[level] + " of " + port[level]);
                assertEquals(49, lot[level], "the car park at level " + level);
                assertTrue(yards[level] >= 40, level + ": " + yards[level]);
                assertEquals(0, bare[level]);
                assertTrue(city.townPaved(world.homeX, world.homeZ, 1 << level));
            }
            // Older styles have what they had.
            var old = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), world.tiles, world.cover, null, null, null, null, save, false, CityEarthGenerator.Style.HORIZON_V3);
            assertFalse(old.townPaved(world.homeX, world.homeZ, 1));
            assertTrue(top(old, 3, world.homeX, world.homeZ).is(ANDESITE));
        }
    }

    private static BlockState top(CityEarthGenerator city, int level, int x, int z) {
        int[] ground = new int[2];
        city.farGround(level, x, z, ground);
        return (level == 0 ? city.surface(x, z, ground[0], ground[1], 0) : city.farSurface(level, x, z, ground[0], ground[1], 0)).top();
    }

    /** The map's parks and beaches reach the plots, which the plain list of houses and streets doesn't have. */
    @Test void plotsSeeTheParksOfTheMap(@TempDir Path save) throws Exception {
        CityFixture.write(save, 8192, 8192, CityFixture.layer("landcover", 3, new String[] {"class", "grass"}, new int[] {0, 0, 300, 0, 300, 300, 0, 300}));
        for (int[] other : new int[][] {{8191, 8192}, {8192, 8191}, {8191, 8191}}) CityFixture.write(save, other[0], other[1], new byte[0]);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 16, (x, z) -> WorldCoverSource.BUILT_UP)) {
            CityEarthGenerator city = city(world, world.cover, save);
            assertFalse(CityStreets.open(city.mapped(60, 60, 20), 64, 64));
        }
    }

    private static CityEarthGenerator city(EarthShorelineTest.SyntheticWorld world, WorldCoverSource cover, Path save) {
        var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), world.tiles, cover, null, null, null, null, save, false, CityEarthGenerator.Style.STREETS_V4);
        city.customTrees(true);
        city.enableShoreV1();
        return city;
    }

    /** Where the planted trees of a town stand, by what people find underfoot, and what a cube with some of them is made of. */
    private static List<String> surface(CityEarthGenerator city) {
        List<String> out = new ArrayList<>();
        for (int z = 16; z < 48; z++) for (int x = 32; x < 272; x++) if (!city.allowsLanding(x, z)) out.add(x + "," + z);
        for (int cx = 1; cx < 17; cx++) for (int cz = 1; cz < 3; cz++) for (int cy = 4; cy < 7; cy++) {
            var blocks = city.generateZoom(cx, cy, cz);
            int leaves = 0;
            for (int i = 0; blocks != null && i < 4096; i++) if (blocks.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock() instanceof LeavesBlock) leaves++;
            if (leaves > 0) out.add(cx + "," + cy + "," + cz + ": " + leaves);
        }
        return out;
    }
}
