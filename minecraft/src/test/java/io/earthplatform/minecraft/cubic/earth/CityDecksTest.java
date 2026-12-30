package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CitySource.RoadInfo;
import io.earthplatform.minecraft.cubic.earth.CityStreetsTest.Town;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The bridges of streets-v4 in networks like those of the map's tiles: one height and one width for a place, whatever is asked first. */
class CityDecksTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final IntBinaryOperator HILLS = (x, z) -> 64 + (int) Math.round(4 * Math.sin(x / 70.0) + 3 * Math.cos(z / 50.0));

    private static RoadInfo info(double width, boolean ramp) { return new RoadInfo(0, ramp, false, 0, width, 0, "", "", "Italy", true); }

    private static Road bridge(double x, double z, double endX, double endZ, int layer, double before, double after, double width) {
        return new Road(x, z, endX, endZ, "minor", false, true, false, layer, before, after, info(width, false));
    }

    private static Road street(double x, double z, double endX, double endZ, String kind, double width) {
        return new Road(x, z, endX, endZ, kind, false, false, false, 0, 0, 0, info(width, false));
    }

    private static Town town(IntBinaryOperator land, List<Road> roads) { return new Town(land, "Italy", new Features(List.of(), roads)); }

    /** A way of the map, as it was drawn there. */
    private record Way(double[][] at, String kind, boolean bridge, boolean oneWay, int layer, RoadInfo info) {}

    /** Ways cut into tiles like the map's: with an overlap, its cut ends rounded, and the same point the same in every tile. */
    private static final class Tiles {
        private static final int SIDE = 300, OVERLAP = 38;
        final Map<Long, List<Road>> tiles = new HashMap<>();

        Tiles(List<Way> ways) {
            for (Way way : ways) {
                double west = Double.MAX_VALUE, east = -west, north = west, south = -west;
                for (double[] p : way.at) {
                    west = Math.min(west, p[0]);
                    east = Math.max(east, p[0]);
                    north = Math.min(north, p[1]);
                    south = Math.max(south, p[1]);
                }
                for (int i = index(west - OVERLAP); i <= index(east + OVERLAP); i++) for (int j = index(north - OVERLAP); j <= index(south + OVERLAP); j++) cut(way, i, j);
            }
        }

        static int index(double x) { return (int) Math.floor(x / SIDE); }

        private void cut(Way way, int i, int j) {
            List<double[]> line = new ArrayList<>();
            for (int k = 1; k < way.at.length; k++) {
                double[] a = way.at[k - 1], b = way.at[k];
                double[] t = {0, 1};
                boolean in = side(a[0], b[0], i, t) && side(a[1], b[1], j, t) && t[1] > t[0];
                if (!in) {
                    add(line, way, i, j);
                    line.clear();
                    continue;
                }
                if (line.isEmpty()) line.add(point(a, b, t[0]));
                line.add(point(a, b, t[1]));
                if (t[1] < 1) {
                    add(line, way, i, j);
                    line.clear();
                }
            }
            add(line, way, i, j);
        }

        private static boolean side(double a, double b, int tile, double[] t) {
            double low = tile * SIDE - OVERLAP, high = (tile + 1) * SIDE + OVERLAP;
            if (a == b) return a >= low && a <= high;
            double first = (low - a) / (b - a), second = (high - a) / (b - a);
            t[0] = Math.max(t[0], Math.min(first, second));
            t[1] = Math.min(t[1], Math.max(first, second));
            return true;
        }

        /** With whether a tile cut it there. */
        private static double[] point(double[] a, double[] b, double t) {
            if (t == 0) return new double[] {a[0], a[1], 0};
            if (t == 1) return new double[] {b[0], b[1], 0};
            return new double[] {Math.round((a[0] + t * (b[0] - a[0])) / .6) * .6, Math.round((a[1] + t * (b[1] - a[1])) / .6) * .6, 1};
        }

        private void add(List<double[]> line, Way way, int i, int j) {
            if (line.size() < 2) return;
            double before = line.getFirst()[2] * 100, after = line.getLast()[2] * 100;
            for (int k = 1; k < line.size(); k++) after += length(line, k);
            for (int k = 1; k < line.size(); k++) {
                double[] a = line.get(k - 1), b = line.get(k);
                double length = length(line, k);
                after -= length;
                if (length > 0) tiles.computeIfAbsent((long) i << 32 | j & 0xffffffffL, t -> new ArrayList<>()).add(new Road(a[0], a[1], b[0], b[1], way.kind, false, way.bridge,
                        way.oneWay, way.layer, way.bridge ? Math.min(100, before) : 0, way.bridge ? Math.clamp(after, 0, 100) : 0, way.info));
                before += length;
            }
        }

        private static double length(List<double[]> line, int k) { return Math.hypot(line.get(k)[0] - line.get(k - 1)[0], line.get(k)[1] - line.get(k - 1)[1]); }

        /** As the game reads it: the tiles around the square, and equal pieces once. */
        Features query(int x, int z, int width) {
            Map<Road, Road> found = new LinkedHashMap<>();
            for (int i = index(x - 18); i <= index(x + width + 18); i++) for (int j = index(z - 18); j <= index(z + width + 18); j++)
                for (Road r : tiles.getOrDefault((long) i << 32 | j & 0xffffffffL, List.of())) {
                    if (Math.max(r.x(), r.endX()) < x - 18 || Math.min(r.x(), r.endX()) > x + width + 18 || Math.max(r.z(), r.endZ()) < z - 18 || Math.min(r.z(), r.endZ()) > z + width + 18) continue;
                    found.merge(new Road(r.x(), r.z(), r.endX(), r.endZ(), r.kind(), r.dirt(), r.bridge(), r.oneWay(), r.layer(), 0, 0), r, (a, b) ->
                            new Road(a.x(), a.z(), a.endX(), a.endZ(), a.kind(), a.dirt(), a.bridge(), a.oneWay(), a.layer(), Math.min(a.before(), b.before()), Math.min(a.after(), b.after()), a.info()));
                }
            return new Features(List.of(), List.copyOf(found.values()), io.earthplatform.geography.globe.CityWaterfront.EMPTY);
        }

        List<Road> bridges() { return tiles.values().stream().flatMap(List::stream).filter(Road::bridge).distinct().sorted(CityPlan.ROAD_ORDER).toList(); }

        CityStreets streets() {
            Town town = town(HILLS, List.of());
            return new CityStreets(town, this::query, this::query, f -> null);
        }
    }

    private static Way way(double[][] at, int layer, double width) { return new Way(at, "minor", true, false, layer, info(width, false)); }

    private static double round(double x) { return Math.round(x / .6) * .6; }

    /** Points along a random way that turns up to this much at each. */
    private static double[][] wander(Random random, double x, double z, double heading, int n, double turn, double least, double most) {
        double[][] out = new double[n + 1][];
        out[0] = new double[] {round(x), round(z)};
        for (int i = 1; i <= n; i++) {
            double step = least + random.nextDouble() * (most - least);
            out[i] = new double[] {round(x += step * Math.cos(heading)), round(z += step * Math.sin(heading))};
            heading += (random.nextDouble() - .5) * 2 * turn;
        }
        return out;
    }

    /** Bends, long lines over tile borders, forks, rings, decks above each other, split carriageways and lines that are there twice. */
    private static List<Way> network(int seed) {
        Random random = new Random(seed);
        List<Way> ways = new ArrayList<>();
        double heading = random.nextDouble() * 7;
        double[][] main = wander(random, 0, 0, heading, 2 + random.nextInt(5), .5, 20, 500);
        double[] tags = {0, 0, 7, 14};
        int cut = 1 + random.nextInt(main.length - 1);
        ways.add(way(Arrays.copyOfRange(main, 0, cut + 1), 1 + random.nextInt(2), tags[random.nextInt(4)]));
        if (cut < main.length - 1) ways.add(way(Arrays.copyOfRange(main, cut, main.length), 1 + random.nextInt(3), tags[random.nextInt(4)]));
        double[] end = main[main.length - 1], fork = main[random.nextInt(main.length)];
        if (random.nextBoolean()) ways.add(new Way(new double[][] {main[0], {round(-60 * Math.cos(heading)), round(-60 * Math.sin(heading))}}, "minor", false, false, 0, info(9, false)));
        // A fork, and a ramp that ends on a line between two of its points.
        ways.add(way(wander(random, fork[0], fork[1], random.nextDouble() * 7, 1 + random.nextInt(3), .6, 8, 300), 1 + random.nextInt(2), tags[random.nextInt(4)]));
        double[] a = main[0], b = main[1];
        double t = .2 + .6 * random.nextDouble();
        ways.add(new Way(wander(random, a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), random.nextDouble() * 7, 2, .3, 15, 200), "minor", true, true, 1, info(0, true)));
        switch (seed % 5) {
            case 0 -> { // A ring that touches the main bridge or not.
                int n = 3 + random.nextInt(8);
                double radius = 30 + random.nextInt(300), x = end[0] + (random.nextBoolean() ? 0 : 90), z = end[1];
                double[][] ring = new double[n + 1][];
                for (int i = 0; i <= n; i++) ring[i] = new double[] {round(x + radius * (1 - Math.cos(2 * Math.PI * (i % n) / n))), round(z + radius * Math.sin(2 * Math.PI * (i % n) / n))};
                ways.add(way(ring, 1, tags[random.nextInt(4)]));
            }
            case 1 -> // One deck above the other, along the same points.
                ways.add(way(main, 3 + random.nextInt(2), tags[random.nextInt(4)]));
            case 2 -> { // Two carriageways that part and meet again.
                double[][] other = wander(random, end[0], end[1], heading, 2, .2, 40, 400);
                double[] middle = other[1], far = other[2];
                for (int side = -1; side <= 1; side += 2) ways.add(way(new double[][] {end, {round(middle[0] - side * 10 * Math.sin(heading)), round(middle[1] + side * 10 * Math.cos(heading))}, far}, 1, side < 0 ? 7 : 14));
            }
            case 3 -> { // The same line twice, once with more points, and once as another kind.
                double[] middle = {round((a[0] + b[0]) / 2), round((a[1] + b[1]) / 2)};
                ways.add(way(new double[][] {a, middle, b}, ways.getFirst().layer, 0));
                ways.add(new Way(main, "secondary", true, false, ways.getFirst().layer, info(0, false)));
            }
            default -> { // A tangle that crosses it at any angle.
                for (int i = 0; i < 5; i++) ways.add(way(wander(random, 600 * random.nextDouble() - 300, 600 * random.nextDouble() - 300, random.nextDouble() * 7, 3, .8, 20, 300), 1 + random.nextInt(4), tags[random.nextInt(4)]));
            }
        }
        for (int i = 0; i < 4; i++) ways.add(new Way(wander(random, 800 * random.nextDouble() - 400, 800 * random.nextDouble() - 400, random.nextDouble() * 7, 3, .4, 50, 400),
                random.nextBoolean() ? "primary" : "service", false, false, 0, info(tags[random.nextInt(4)], false)));
        return ways;
    }

    /** Width and heights of the deck at some columns of a piece. */
    private static double[] profile(CityDecks.Bridge bridge, Road r) {
        double length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z()), dx = (r.endX() - r.x()) / length, dz = (r.endZ() - r.z()) / length;
        double[] out = new double[34];
        out[0] = bridge.width;
        for (int i = 0; i < 33; i++) {
            double t = (i / 3) / 10.0 * length, off = 3 * (i % 3 - 1);
            out[i + 1] = bridge.at(r, r.x() + t * dx - off * dz, r.z() + t * dz + off * dx);
        }
        return out;
    }

    private static Map<Road, double[]> profiles(CityStreets streets, List<Road> pieces) {
        Map<Road, double[]> out = new HashMap<>();
        for (Road r : pieces) out.put(r, profile(streets.bridge(r), r));
        return out;
    }

    private static void same(String where, List<Road> pieces, Map<Road, double[]> first, Map<Road, double[]> second) {
        for (Road r : pieces) assertArrayEquals(first.get(r), second.get(r), 1e-9, () -> where + ": " + r);
    }

    @Test void everyPieceFirstGivesTheSameBridges() {
        for (int seed = 0; seed < 250; seed++) {
            Tiles tiles = new Tiles(network(seed));
            List<Road> pieces = tiles.bridges();
            Map<Road, double[]> alone = new HashMap<>();
            for (Road r : pieces) alone.putAll(profiles(tiles.streets(), List.of(r)));
            List<Road> order = new ArrayList<>(pieces);
            same(seed + " forwards", pieces, alone, profiles(tiles.streets(), order));
            Collections.reverse(order);
            same(seed + " backwards", pieces, alone, profiles(tiles.streets(), order));
            for (int i = 0; i < 3; i++) {
                Collections.shuffle(order, new Random(seed * 31 + i));
                same(seed + " shuffled", pieces, alone, profiles(tiles.streets(), order));
            }
        }
    }

    /** Copies of one line from two tiles have one height and one width where both are. */
    @Test void copiesFromTwoTilesAreAtOneHeight() {
        for (int seed = 0; seed < 250; seed++) {
            Tiles tiles = new Tiles(network(seed));
            List<Road> pieces = tiles.bridges();
            for (Road r : pieces) for (Road other : pieces) {
                if (r.layer() != other.layer() || !r.kind().equals(other.kind()) || r.oneWay() != other.oneWay() || r == other || r.x() != other.x() || r.z() != other.z()) continue;
                double length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z()), run = Math.hypot(other.endX() - other.x(), other.endZ() - other.z());
                // Which end is cut is known by its flag; only copies of the very same line have the same direction.
                if (((r.endX() - r.x()) * (other.endX() - other.x()) + (r.endZ() - r.z()) * (other.endZ() - other.z())) / length / run < 1 - 1e-5 || Math.min(length, run) < 60) continue;
                double x = r.x() + (r.endX() - r.x()) * 30 / length, z = r.z() + (r.endZ() - r.z()) * 30 / length;
                var first = tiles.streets().bridge(r);
                var second = tiles.streets().bridge(other);
                assertEquals(first.width, second.width, seed + ": " + r + " and " + other);
                assertEquals(first.at(r, x, z), second.at(other, x, z), 1e-9, seed + ": " + r + " and " + other);
            }
        }
    }

    @Test void threadsAndASmallCacheMakeNoDifference() throws Exception {
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int seed = 0; seed < 60; seed++) {
                Tiles tiles = new Tiles(network(seed));
                List<Road> pieces = tiles.bridges();
                var expected = profiles(tiles.streets(), pieces);
                CityStreets shared = tiles.streets();
                List<Callable<Map<Road, double[]>>> tasks = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    List<Road> order = new ArrayList<>(pieces);
                    Collections.shuffle(order, new Random(seed * 7 + i));
                    tasks.add(() -> profiles(shared, order));
                }
                for (var done : pool.invokeAll(tasks)) same(seed + " threads", pieces, expected, done.get());
                var small = new CityDecks(shared, tiles::query, 32);
                for (int turn = 0; turn < 2; turn++) for (Road r : pieces) assertArrayEquals(expected.get(r), profile(small.of(r), r), 1e-9, "small cache, " + seed);
            }
        }
    }

    @Test void lineCutByATileIsWholeFromEitherSide() {
        List<Road> roads = List.of(street(-80, 2, 0, 2, "minor", 0), bridge(0, 2, 150, 32, 1, 0, 100, 0), bridge(150, 32, 338, 32, 1, 100, 100, 0),
                bridge(262, 32, 450, 32, 1, 100, 100, 0), bridge(450, 32, 600, 62, 1, 100, 0, 0), street(600, 62, 680, 62, "minor", 0));
        for (int first = 1; first < 5; first++) {
            Town town = town(CityStreetsTest.FLAT, roads);
            town.streets.bridge(roads.get(first)).at(roads.get(first), 300, 32);
            for (int piece = 1; piece < 5; piece++) assertSame(town.streets.bridge(roads.get(first)), town.streets.bridge(roads.get(piece)));
            assertEquals(69, town.streets.bridge(roads.get(1)).at(roads.get(1), 150, 32), .01);
            assertEquals(69, town.streets.bridge(roads.get(2)).at(roads.get(2), 150, 32), .01);
            assertEquals(69, town.streets.bridge(roads.get(4)).at(roads.get(4), 450, 32), .01);
        }
    }

    @Test void twoBridgesWithTheSameEndsKeepTheirOwnWidth() {
        List<Road> roads = List.of(street(-80, 0, 0, 0, "minor", 0), street(100, 0, 180, 0, "minor", 0), bridge(0, 0, 50, 10, 1, 0, 50, 7), bridge(50, 10, 100, 0, 1, 50, 0, 7),
                bridge(0, 0, 50, -10, 1, 0, 50, 14), bridge(50, -10, 100, 0, 1, 50, 0, 14));
        for (int first = 2; first < 6; first++) {
            Town town = town((x, z) -> z < 0 ? 58 : 64, roads);
            town.streets.bridge(roads.get(first));
            for (int i = 2; i < 6; i++) assertEquals(i < 4 ? 7 : 14, town.streets.bridge(roads.get(i)).width, .01);
        }
    }

    @Test void decksAlongTheSamePointsStayAboveEachOther() {
        List<Road> roads = new ArrayList<>(List.of(street(-80, 0, 0, 0, "minor", 0), street(300, 0, 380, 0, "minor", 0)));
        for (int layer = 1; layer <= 2; layer++) for (int i = 0; i < 3; i++) roads.add(bridge(i * 100, 0, i * 100 + 100, 0, layer, i * 100, 200 - i * 100, 0));
        Town town = town(CityStreetsTest.FLAT, roads);
        for (int i = 2; i < 8; i++) assertSame(town.streets.bridge(roads.get(i < 5 ? 2 : 5)), town.streets.bridge(roads.get(i)));
        assertNotSame(town.streets.bridge(roads.get(2)), town.streets.bridge(roads.get(5)));
        for (int x = 60; x <= 240; x += 20) {
            Road low = roads.get(2 + Math.min(2, x / 100)), high = roads.get(5 + Math.min(2, x / 100));
            assertEquals(69, town.streets.bridge(low).at(low, x, 0), .01);
            assertTrue(town.streets.bridge(high).at(high, x, 0) >= 74, "at " + x);
        }
    }

    @Test void ringIsWholeFromAClippedCopy() {
        double[][] at = {{0, 0}, {400, 0}, {400, 200}, {0, 200}, {0, 0}};
        List<Road> roads = new ArrayList<>();
        for (int i = 0; i < 4; i++) roads.add(bridge(at[i][0], at[i][1], at[i + 1][0], at[i + 1][1], 1, 100, 100, 0));
        roads.add(bridge(0, 0, 338, 0, 1, 100, 100, 0));
        roads.add(bridge(262, 0, 400, 0, 1, 100, 100, 0));
        for (Road first : roads) {
            Town town = town((x, z) -> x < 60 || x > 180 && x < 300 ? 64 : 74, roads);
            var ring = town.streets.bridge(first);
            for (Road r : roads) assertSame(ring, town.streets.bridge(r));
            assertEquals(69, ring.at(roads.get(0), 20, 0), .5);
            assertEquals(79, ring.at(roads.get(0), 120, 0), .5);
            assertEquals(79, ring.at(roads.get(0), 390, 0), .5);
        }
    }

    @Test void clearWhereverTheCarriagewaysOverlapAndNowhereElse() {
        for (double angle : new double[] {40 / 400.0, .2, .04}) {
            List<Road> roads = List.of(street(-80, .5, 0, .5, "minor", 7), bridge(0, .5, 220, .5, 1, 0, 0, 7), street(220, .5, 300, .5, "minor", 7),
                    street(110 - 200, .5 - 200 * angle, 110 + 200, .5 + 200 * angle, "minor", 14));
            Town town = town(CityStreetsTest.FLAT, roads);
            var cells = town.area(0, -16, 220, 32);
            int under = 0;
            for (int x = 6; x < 214; x++) for (int z = -3; z < 4; z++) {
                double off = Math.abs(z - (x + .5 - 110) * angle) / Math.hypot(1, angle);
                if (off > 7 || Math.abs(z) > 3.5) continue;
                under++;
                assertTrue(CityStreetsTest.air(cells[x][z + 16]) >= 3, angle + ": " + CityStreetsTest.air(cells[x][z + 16]) + " at " + x + ", " + z);
            }
            assertTrue(under > 300, "" + under);
            for (int x = 1; x < 219; x++) assertTrue(Math.abs(cells[x][16].top() - cells[x - 1][16].top()) <= 1, angle + ": step at " + x);
        }
        // A street of 7 blocks beside a bridge of 7, on ground three blocks higher: edge to edge it has no say, two blocks nearer it has.
        for (int apart : new int[] {9, 6, 0}) {
            List<Road> roads = List.of(street(-80, .5, 0, .5, "minor", 7), bridge(0, .5, 220, .5, 1, 0, 0, 7), street(220, .5, 300, .5, "minor", 7), street(40, .5 + apart, 180, .5 + apart, "service", 7));
            Town town = town(CityStreetsTest.FLAT, roads);
            town = new Town((x, z) -> x > 60 && x < 160 ? 67 : 64, "Italy", new Features(List.of(), roads));
            double deck = town.streets.bridge(roads.get(1)).at(roads.get(1), 110, .5);
            if (apart == 9) assertEquals(69, deck, .01);
            else assertTrue(deck >= 72, apart + ": " + deck);
        }
    }

    @Test void rampOnAVeryLongBridgeIsNotAStreetBelowIt() {
        List<Road> roads = new ArrayList<>();
        int n = CityDecks.LONGEST / 100 + 10;
        for (int i = 0; i < n; i++) roads.add(bridge(i * 100, 0, i * 100 + 100, 0, 2, Math.min(100, i * 100), Math.min(100, (n - 1 - i) * 100), 7));
        // It leaves the bridge at 2000 and keeps close to it, partly below the next pieces.
        roads.add(bridge(2000, 0, 2100, 4, 1, 0, 100, 7));
        roads.add(bridge(2100, 4, 2200, 30, 1, 100, 0, 7));
        Town town = town(CityStreetsTest.FLAT, roads);
        for (int x = 1500; x < 2600; x++) {
            Road r = roads.get(x / 100);
            double here = town.streets.bridge(r).at(r, x, 0);
            assertEquals(74, here, .01, "at " + x);
        }
        Road ramp = roads.get(n), main = roads.get(20);
        assertEquals(town.streets.bridge(main).at(main, 2000, 0), town.streets.bridge(ramp).at(ramp, 2000, 0), .01);
    }

    @Test void streetThatEndsWhereBridgesStartIsLevelWithThem() {
        for (String kind : new String[] {"minor", "service", "path"}) {
            String deck = kind.equals("path") ? "path" : "minor";
            List<Road> roads = new ArrayList<>(List.of(street(-80, 0, 0, 0, kind, 0)));
            for (int side = -1; side <= 1; side += 2) roads.add(new Road(0, 0, 60, side * 25, deck, false, true, false, 1, 0, 0, info(0, false)));
            Town town = town(CityStreetsTest.FLAT, roads);
            for (int i = 1; i <= 2; i++) assertEquals(64, town.streets.bridge(roads.get(i)).at(roads.get(i), 0, 0), .01, kind);
        }
        // Without a street all that start there are at one height, the highest one's.
        List<Road> roads = List.of(bridge(0, 0, 60, 25, 1, 0, 0, 0), bridge(0, 0, 60, -25, 2, 0, 0, 0));
        Town town = town(CityStreetsTest.FLAT, roads);
        for (Road r : roads) assertEquals(74, town.streets.bridge(r).at(r, 0, 0), .01);
    }

    @Test void shortRampMeetsTheDeckItJoins() {
        for (int length : new int[] {12, 28, 60}) {
            List<Road> roads = List.of(street(-80, 0, 0, 0, "minor", 7), bridge(0, 0, 100, 0, 2, 0, 100, 7), bridge(100, 0, 200, 0, 2, 100, 0, 7), street(200, 0, 280, 0, "minor", 7),
                    bridge(100, 0, 100, length, 2, 0, 0, 7), street(100, length, 100, length + 80, "minor", 7));
            Town town = town(CityStreetsTest.FLAT, roads);
            assertEquals(74, town.streets.bridge(roads.get(1)).at(roads.get(1), 100, 0), .01);
            assertEquals(74, town.streets.bridge(roads.get(4)).at(roads.get(4), 100, 0), .01, length + " long");
            assertEquals(64, town.streets.bridge(roads.get(4)).at(roads.get(4), 100, length), .01, length + " long");
        }
    }

    @Test void motorwaysTrunksAndRampsKeepTheirWidthOverABridge() {
        for (int kind = 0; kind < 3; kind++) {
            List<Road> roads = new ArrayList<>();
            for (double[] part : new double[][] {{-80, 20, 0}, {20, 60, 1}, {60, 100, 1}, {100, 200, 0}})
                roads.add(new Road(part[0], 32, part[1], 32, kind == 0 ? "motorway" : kind == 1 ? "trunk" : "primary", false, part[2] > 0, true, (int) part[2], 0, 0,
                        new RoadInfo(1, kind == 2, false, 0, part[2] > 0 ? 0 : 14, 0, "", "", "Italy", true)));
            Town town = town(CityStreetsTest.FLAT, roads);
            for (int x : new int[] {10, 40, 80}) assertEquals(14, IntStream.range(0, 64).filter(z -> CityStreetsTest.carriage(town.cell(x, z))).count(), 1, kind + " at " + x);
        }
    }

    @Test void deckOverAStreetRightAtItsEndClimbsAtMostABlockABlock() {
        // The street crosses at 4 blocks from the bank, which is too close to climb over all of it.
        List<Road> roads = List.of(street(-80, .5, 0, .5, "minor", 7), bridge(0, .5, 80, .5, 1, 0, 0, 7), street(80, .5, 160, .5, "minor", 7), street(4, -60, 4, 60, "minor", 7));
        Town town = town(CityStreetsTest.FLAT, roads);
        var deck = town.streets.bridge(roads.get(1));
        assertEquals(64, deck.at(roads.get(1), 0, .5), .01);
        assertEquals(69, deck.at(roads.get(1), 6, .5), .01);
        for (int x = 1; x < 80; x++) assertTrue(Math.abs(deck.at(roads.get(1), x, .5) - deck.at(roads.get(1), x - 1, .5)) <= 1.001, "step at " + x);
    }

    @Test void rampOnARampOnADeckOverOthersMeetsEach() {
        // Every deck crosses one that crosses another, so the last ones are only right after the first ones are.
        List<Road> roads = new ArrayList<>();
        for (int i = 0; i < 7; i++) roads.add(bridge(i * 60, -200 + (i % 2) * 10, i * 60 + 150, 200, i + 1, 0, 0, 7));
        roads.add(bridge(-200, 0, 700, 0, 8, 100, 100, 7));
        roads.add(bridge(700, 0, 1000, 0, 8, 100, 100, 7));
        for (int i = 0; i < 4; i++) roads.add(bridge(700 + 20 * i, 60 * i, 720 + 20 * i, 60 * i + 60, 8, 0, 0, 7));
        roads.add(bridge(720, 60, 900, 100, 8, 0, 0, 7));
        roads.add(bridge(900, 100, 900, 200, 8, 0, 0, 7));
        roads.add(bridge(900, 100, 1000, 40, 7, 0, 0, 7));
        Town town = town(HILLS, roads);
        Map<List<Double>, Double> joints = new HashMap<>();
        for (Road r : roads) for (int e = 0; e < 2; e++) {
            double x = e == 0 ? r.x() : r.endX(), z = e == 0 ? r.z() : r.endZ(), here = town.streets.bridge(r).at(r, x, z);
            Double other = joints.putIfAbsent(List.of(x, z), here);
            if (other != null) assertEquals(other, here, .01, "at " + x + ", " + z);
        }
    }

    private static double[] ends(List<Road> roads, Road piece) {
        Road line = new CityDecks(town(CityStreetsTest.FLAT, roads).streets, town(CityStreetsTest.FLAT, roads)::local).line(piece);
        return new double[] {line.x(), line.z(), line.endX(), line.endZ()};
    }

    @Test void linesKeepTheirRealEnds() {
        // A cut that is rounded to just past the end of the line doesn't move it.
        List<Road> cut = List.of(bridge(0, 0, 200, 0, 1, 0, 0, 0), bridge(100, 0, 200.4, 0, 1, 100, 100, 0));
        for (Road r : cut) assertArrayEquals(new double[] {0, 0, 200, 0}, ends(cut, r));
        // Far from the banks two lines part at a narrow angle: the short one isn't a part of the long one.
        List<Road> fork = List.of(bridge(0, 0, 200, 0, 1, 0, 100, 0), bridge(200, 0, 400, 0, 1, 100, 100, 0), bridge(200, 0, 214, .8, 1, 100, 100, 0), bridge(214, .8, 300, 30, 1, 100, 100, 0));
        assertArrayEquals(new double[] {200, 0, 214, .8}, ends(fork, fork.get(2)));
        assertArrayEquals(new double[] {200, 0, 400, 0}, ends(fork, fork.get(1)));
    }

    @Test void twoKindsOnOneLineAreOneBridge() {
        List<Road> roads = List.of(bridge(0, 0, 100, 0, 1, 0, 0, 0), new Road(100, 0, 0, 0, "secondary", false, true, false, 1, 0, 0, info(12, false)), bridge(0, 0, 100, 0, 2, 0, 0, 0));
        Town town = town(CityStreetsTest.FLAT, roads);
        assertSame(town.streets.bridge(roads.get(0)), town.streets.bridge(roads.get(1)));
        assertEquals(12, town.streets.bridge(roads.get(0)).width, .01);
        assertNotSame(town.streets.bridge(roads.get(0)), town.streets.bridge(roads.get(2)));
    }

    @Test void decksThatMeetAtOnePointStayInTheirLayer() {
        // Straight on is the other deck, a little to the side the own one.
        List<Road> roads = List.of(bridge(-100, 0, 0, 0, 1, 0, 100, 0), bridge(0, 0, 100, 9, 1, 100, 0, 0), bridge(-100, 9, 0, 0, 2, 0, 100, 0), bridge(0, 0, 100, 0, 2, 100, 0, 0));
        Town town = town(CityStreetsTest.FLAT, roads);
        assertSame(town.streets.bridge(roads.get(0)), town.streets.bridge(roads.get(1)));
        assertSame(town.streets.bridge(roads.get(2)), town.streets.bridge(roads.get(3)));
    }
}
