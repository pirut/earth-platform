package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.minecraft.cubic.earth.CityPlots.Ground;
import io.earthplatform.minecraft.cubic.earth.CityPlots.Tree;
import io.earthplatform.minecraft.cubic.earth.CityStreetsTest.Town;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.earthplatform.minecraft.cubic.earth.CityStreetsTest.*;
import static net.minecraft.world.level.block.Blocks.*;
import static org.junit.jupiter.api.Assertions.*;

/** The ground between houses: whose it is, what lies on it, and the trees a town has planted. */
class CityPlotsTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Four rows of houses of 10 by 10, 24 apart, the inner two along a street that runs east at z = 8.5. */
    private static Features suburb(String country) {
        List<Building> houses = new ArrayList<>();
        for (int i = -6; i < 14; i++) for (int z : new int[] {22, -16, 54, -48}) houses.add(house(houses.size() + 1, i * 24, z, 10, 10, 7));
        return new Features(houses, List.of(road(-160, 8.5, 360, 8.5, "minor", false, true, country)));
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
                assertTrue(high <= 2 * town.land(x, z) + 2 && high >= 2 * town.land(x, z) - 8, x + ", " + z + ": " + high + " on " + 2 * town.land(x, z));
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
        // No room between walls that stand three apart.
        List<Building> row = new ArrayList<>();
        for (int i = -10; i < 30; i++) for (int z : new int[] {26, 60}) row.add(house(row.size() + 1, i * 13, z, 10, 10, 7));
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
                assertTrue(plots.approached(house, x & ~15, z & ~15), "the chunk of " + x + ", " + z + " must know of it");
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

    @Test void gardensAreWhatTheCountryHas() {
        for (String country : List.of("Spain", "Japan", "Mexico")) for (int z = -5; z < 22; z++) for (int x = 0; x < 48; x++) {
            Ground ground = new Town(FLAT, country, suburb(country)).streets.plots.at(x, z, 1);
            assertTrue(ground == Ground.PAVED, country + " " + x + ", " + z + ": " + ground);
            if (x % 16 != 0) x += 15;
        }
        var desert = new Town(FLAT, "United States", suburb("United States"));
        desert.dry = true;
        int gravel = 0;
        var cells = desert.area(0, 0, 48, 48);
        for (int x = 0; x < 48; x++) for (int z = 0; z < 48; z++) {
            assertFalse(lawn(cells[x][z]), "no lawn in a desert at " + x + ", " + z);
            if (desert.streets.plots.at(x, z, 1) == Ground.GRAVEL && !desert.streets.plots.street(x, z) && desert.streets.plots.trees(x, z, 1).isEmpty()) {
                gravel++;
                assertTrue(cells[x][z] != null && cells[x][z].state(64, 1, CitySampling.NEAR).is(GRAVEL), x + ", " + z);
            }
        }
        assertTrue(gravel > 600, "" + gravel);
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
                assertTrue(far != Ground.STRIP && far != Ground.DRIVE, x + ", " + z);
                if (country.equals("Germany") && town.streets.plots.strip(x, z) && z > 32 && z < 54) assertEquals(Ground.LAWN, far, x + ", " + z);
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
}
