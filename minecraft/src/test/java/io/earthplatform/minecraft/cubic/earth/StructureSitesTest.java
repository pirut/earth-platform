package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.VanillaData;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Where Minecraft's own buildings may stand among real ones: by the map alone, in metres, and only once the map is there. */
class StructureSitesTest {
    private static VanillaData data;
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception {
        EarthShorelineTest.bootRegistries();
        data = VanillaData.get();
    }
    @AfterAll static void giveBack() { VanillaData.giveBack(); }

    private static final List<GlobeProjection> GRIDS = List.of(new MercatorGrid(1), new MercatorGrid(1.9), new MercatorGrid(6),
            GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1));
    /** Nothing but fields, far from every landmark. */
    private static final GeoPoint FIELDS = new GeoPoint(51.05, -1.30);

    /** A map drawn by hand in metres east and south of a place, saved as the tiles a world would have. */
    static final class Drawn {
        final GlobeProjection grid;
        final double x, z, block;
        private final Map<Long, List<byte[]>> tiles = new TreeMap<>();

        /** @param metres how far round the place the map is known. Outside of that it is missing */
        Drawn(GlobeProjection grid, GeoPoint home, double metres) {
            this.grid = grid;
            double[] at = grid.toBlock(home);
            x = Math.floor(at[0]);
            z = Math.floor(at[1]);
            block = grid.groundMetresPerBlock(x, z);
            for (double south = -metres; south <= metres; south += 200) for (double east = -metres; east <= metres; east += 200) {
                double[] unit = unit(east, south);
                tiles.computeIfAbsent(key(unit[0], unit[1]), k -> new ArrayList<>());
            }
        }
        /** In units of a tile, counted from the corner of the map. */
        private double[] unit(double east, double south) {
            GeoPoint p = grid.tryGeographic(x + east/block, z + south/block);
            return new double[]{(p.longitude() + 180)/360*16384*4096,
                    (.5 - Math.log(Math.tan(Math.PI/4 + Math.toRadians(p.latitude())/2))/(2*Math.PI))*16384*4096};
        }
        private static long key(double u, double v) { return (long) Math.floor(u/4096) << 32 | (long) Math.floor(v/4096); }

        Drawn house(double east, double south, double width, double depth) {
            double[][] corners = {unit(east, south), unit(east + width, south), unit(east + width, south + depth), unit(east, south + depth)};
            return add(corners, (path) -> CityFixture.building(6, path));
        }
        /** Cut off a little past the edges of each tile it touches, as real ones are. For grids that turn nothing. */
        Drawn cut(double east, double south, double width, double depth) {
            double[] from = unit(east, south), to = unit(east + width, south + depth);
            for (int v = (int) Math.floor(from[1]/4096); v <= Math.floor(to[1]/4096); v++) for (int u = (int) Math.floor(from[0]/4096); u <= Math.floor(to[0]/4096); u++) {
                int west = within(from[0] - u*4096.0), end = within(to[0] - u*4096.0), north = within(from[1] - v*4096.0), low = within(to[1] - v*4096.0);
                tiles.computeIfAbsent((long) u << 32 | v, k -> new ArrayList<>()).add(CityFixture.building(6, new int[]{west, north, end, north, end, low, west, low}));
            }
            return this;
        }
        private static int within(double unit) { return (int) Math.round(Math.clamp(unit, -64, 4096 + 64)); }
        /** Metres to the edge of the place's tile, eastwards. */
        double edge() {
            double edge = 0;
            while (key(unit(edge, 0)[0], 0) == key(unit(0, 0)[0], 0)) edge++;
            return edge;
        }
        Drawn street(String kind, double east, double south, double toEast, double toSouth) {
            return add(new double[][]{unit(east, south), unit(toEast, toSouth)}, p -> CityFixture.road("", kind, p[0], p[1], p[2], p[3]));
        }
        /** Whole in every tile it touches, as the overlap of real ones has it. */
        private Drawn add(double[][] points, java.util.function.Function<int[], byte[]> draw) {
            Set<Long> in = new HashSet<>();
            for (int i = 0; i < points.length; i++) for (double t = 0; t <= 1; t += 1/64.0) {
                double[] a = points[i], b = points[(i+1)%points.length];
                in.add(key(a[0] + (b[0]-a[0])*t, a[1] + (b[1]-a[1])*t));
            }
            for (long tile : in) {
                int[] path = new int[points.length*2];
                for (int i = 0; i < points.length; i++) {
                    path[2*i] = (int) Math.round(points[i][0] - (tile >> 32)*4096.0);
                    path[2*i+1] = (int) Math.round(points[i][1] - (int) tile*4096.0);
                }
                tiles.computeIfAbsent(tile, k -> new ArrayList<>()).add(draw.apply(path));
            }
            return this;
        }
        Drawn save(Path world) throws Exception {
            for (var tile : tiles.entrySet())
                CityFixture.write(world, (int) (tile.getKey() >> 32), (int) (long) tile.getKey(), CityFixture.join(tile.getValue().toArray(byte[][]::new)));
            return this;
        }
        /** A piece on some ground, in metres from the place. */
        BoundingBox piece(double east, double south, double width, double depth) {
            int x0 = (int) Math.round(x + east/block), z0 = (int) Math.round(z + south/block);
            return new BoundingBox(x0, 70, z0, x0 + Math.max(1, (int) Math.round(width/block)) - 1, 80, z0 + Math.max(1, (int) Math.round(depth/block)) - 1);
        }
    }

    private static CitySource map(Path world, GlobeProjection grid) { return new CitySource(world, grid, false, CityRegions::at); }
    private static StructureSites sites(Path world, GlobeProjection grid) { return sites(world, grid, () -> false); }
    private static StructureSites sites(Path world, GlobeProjection grid, BooleanSupplier onTick) {
        return new StructureSites(map(world, grid), new Landmarks(grid, EarthGenerator.SEA), grid, onTick);
    }

    private static GlobeProjection grid(EarthSettings settings) { return GlobeProjection.of(settings.projection(), settings.metresPerBlock()); }

    /** The distance is from what a landmark covers, in metres, and nothing has to be known of the map to refuse. */
    @Test void landmarksKeepTheirDistanceInMetresAndNeedNoMap() {
        for (Landmark mark : Landmark.ALL) for (GlobeProjection grid : GRIDS) {
            StructureSites sites = new StructureSites(map(save.resolve("nothing"), grid), new Landmarks(grid, EarthGenerator.SEA, List.of(mark)), grid, () -> false);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            double block = grid.groundMetresPerBlock(at[0], at[1]);
            double reach = mark.reach() + (mark.footing() == Landmark.Footing.SUMMIT ? Landmark.SUMMIT_REACH : 0);
            // Round, so as far at a corner as at a side.
            double corner = Math.sqrt(.5);
            for (double[] way : new double[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {corner, corner}, {corner, -corner}, {-corner, corner}, {-corner, -corner}}) for (int off : new int[]{-1, 1}) {
                double metres = (reach + StructureSites.LANDMARK)*(1 + .02*off) + 4*block*off;
                int x = (int) Math.round(at[0] + way[0]*metres/block), z = (int) Math.round(at[1] + way[1]*metres/block);
                List<BoundingBox> ground = List.of(new BoundingBox(x, 70, z, x, 75, z));
                String where = mark.id() + " in " + grid.id() + " at " + block + " m a block, " + metres + " m " + way[0] + "," + way[1];
                // At a scale that draws no landmarks there is nothing to keep clear of.
                if (off < 0 && block <= Landmark.COARSEST_GROUND) assertFalse(sites.test(ground), where);
                else assertThrows(MissingTerrainException.class, () -> sites.test(ground), where);
            }
        }
    }

    /** The rule goes by one circle round each landmark. Whatever is built of it has to be in there, now and when a new one is drawn. */
    @Test void everyBlockOfEveryLandmarkIsWithinTheGroundTheRuleKnows() {
        assertTrue(Landmark.ALL.stream().anyMatch(m -> m.id().equals("great-sphinx")));
        for (Landmark mark : Landmark.ALL) for (GlobeProjection grid : GRIDS) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            double block = grid.groundMetresPerBlock(at[0], at[1]);
            if (block > Landmark.COARSEST_GROUND) continue;
            Landmarks marks = new Landmarks(grid, EarthGenerator.SEA, List.of(mark));
            int reach = (int) ((mark.reach() + Landmark.SUMMIT_REACH + 60)/block), x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), blocks = 0;
            for (int cz = z-reach >> 4; cz <= z+reach >> 4; cz++) for (int cx = x-reach >> 4; cx <= x+reach >> 4; cx++) {
                // Higher to one side, so that one on a summit goes as far off as it can.
                Landmarks.Stamp stamp = marks.stamp(cx << 4, cz << 4, 1, (gx, gz) -> 100 + Math.floorDiv(gx - x, 8));
                if (stamp != null) for (int i = 0; i < 256; i++) if (stamp.cells[i] != null) {
                    assertEquals(0, marks.distance(new Rectangle2D.Double((cx << 4) + (i & 15), (cz << 4) + (i >> 4), 1, 1)), mark.id() + " in " + grid.id() + " at " + block);
                    blocks++;
                }
            }
            assertTrue(blocks > 0, mark.id());
        }
    }

    @Test void oneBuildingKeepsItsNeighboursOffInMetres() throws Exception {
        for (GlobeProjection grid : GRIDS) {
            Path world = save.resolve("house-" + GRIDS.indexOf(grid));
            Drawn drawn = new Drawn(grid, FIELDS, 900).house(0, 0, 20, 14).save(world);
            StructureSites sites = sites(world, grid);
            double slack = 2 + 1.5*drawn.block, near = StructureSites.BESIDE - slack, far = StructureSites.BESIDE + slack;
            for (double d : new double[]{near, far}) {
                String where = drawn.block + " m a block, " + d + " m";
                assertEquals(d == far, sites.test(List.of(drawn.piece(20 + d, 0, 12, 12))), "east, " + where);
                assertEquals(d == far, sites.test(List.of(drawn.piece(-d - 12, 0, 12, 12))), "west, " + where);
                assertEquals(d == far, sites.test(List.of(drawn.piece(0, 14 + d, 12, 12))), "south, " + where);
                assertEquals(d == far, sites.test(List.of(drawn.piece(0, -d - 12, 12, 12))), "north, " + where);
            }
            // On it, in it and round it.
            assertFalse(sites.test(List.of(drawn.piece(4, 4, 6, 6))));
            assertFalse(sites.test(List.of(drawn.piece(-20, -20, 80, 80))));
            // By its nearest piece, and each piece counts for itself: ground between two far ones is free.
            assertFalse(sites.test(List.of(drawn.piece(400, 0, 12, 12), drawn.piece(20 + near, 0, 12, 12))));
            assertTrue(sites.test(List.of(drawn.piece(300, 0, 12, 12), drawn.piece(-300, 0, 12, 12))));
        }
    }

    /** A lone barn does not empty the country round it, but a hamlet is a place of its own. */
    @Test void aHamletKeepsMoreGroundClearThanABarn() throws Exception {
        GlobeProjection grid = GRIDS.getFirst();
        for (int houses = 1; houses <= StructureSites.HAMLET + 1; houses++) {
            Path world = save.resolve("hamlet-" + houses);
            Drawn drawn = new Drawn(grid, FIELDS, 900);
            for (int i = 0; i < houses; i++) drawn.house(0, i*15, 10, 10);
            drawn.save(world);
            StructureSites sites = sites(world, grid);
            assertEquals(houses < StructureSites.HAMLET, sites.test(List.of(drawn.piece(10 + StructureSites.BESIDE + 10, 0, 12, 12))), houses + " houses");
            assertTrue(sites.test(List.of(drawn.piece(10 + StructureSites.BUILT_UP + 5, 0, 12, 12))), houses + " houses out of reach");
        }
    }

    @Test void nothingStandsOnAStreetOrItsEdge() throws Exception {
        for (GlobeProjection grid : GRIDS) for (String kind : List.of("motorway", "primary", "minor", "service", "track", "path")) {
            Path world = save.resolve("street-" + GRIDS.indexOf(grid) + kind);
            Drawn drawn = new Drawn(grid, FIELDS, 900).street(kind, -300, 0, 300, 0).save(world);
            StructureSites sites = sites(world, grid);
            CitySource.Road road = map(world, grid).on(new Rectangle2D.Double(drawn.x - 5, drawn.z - 5, 10, 10), 0, true).roads().getFirst();
            double edge = StructureSites.halfWidth(road, drawn.block)*drawn.block, slack = 1 + 1.5*drawn.block;
            assertTrue(edge > 0);
            String where = kind + " at " + drawn.block + " m a block";
            assertFalse(sites.test(List.of(drawn.piece(0, -6, 12, 12))), where);
            assertFalse(sites.test(List.of(drawn.piece(0, Math.max(0, edge - slack), 12, 12))), where + ", its edge");
            assertTrue(sites.test(List.of(drawn.piece(0, edge + slack, 12, 12))), where + ", beside it");
            // Between two pieces a street may pass.
            assertTrue(sites.test(List.of(drawn.piece(0, edge + slack, 12, 12), drawn.piece(0, -edge - slack - 12, 12, 12))), where + ", between");
        }
    }

    @Test void emptyCountryIsFree() throws Exception {
        for (GlobeProjection grid : GRIDS) {
            Path world = save.resolve("empty-" + GRIDS.indexOf(grid));
            Drawn drawn = new Drawn(grid, FIELDS, 900).save(world);
            StructureSites sites = sites(world, grid);
            for (int i = -400; i <= 400; i += 100) assertTrue(sites.test(List.of(drawn.piece(i, -i, 12, 12))));
            assertTrue(sites.test(List.of()));
        }
    }

    /** A house beyond the edge of the tile a structure is in is in the next tile alone. */
    @Test void housesInTheNextTileCount() throws Exception {
        for (GlobeProjection grid : GRIDS) for (int[] way : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            Path world = save.resolve("edge-" + GRIDS.indexOf(grid) + way[0] + way[1]);
            Drawn drawn = new Drawn(grid, FIELDS, 3000);
            double edge = 0;
            while (Drawn.key(drawn.unit(edge*way[0], edge*way[1])[0], drawn.unit(edge*way[0], edge*way[1])[1]) == Drawn.key(drawn.unit(0, 0)[0], drawn.unit(0, 0)[1])) edge++;
            drawn.house((edge + 18)*way[0] - 5, (edge + 18)*way[1] - 5, 10, 10).save(world);
            BoundingBox piece = drawn.piece((edge - 20)*way[0] - 5, (edge - 20)*way[1] - 5, 10, 10);
            assertFalse(sites(world, grid).test(List.of(piece)), grid.id() + " " + way[0] + "," + way[1]);
            assertTrue(sites(world, grid).test(List.of(drawn.piece((edge - 100)*way[0] - 5, (edge - 100)*way[1] - 5, 10, 10))));
        }
    }

    /** Two tiles have a half each of a house on their edge. It is one house. */
    @Test void aHouseCutByATilesEdgeCountsOnce() throws Exception {
        for (GlobeProjection grid : GRIDS.subList(0, 3)) for (int houses : new int[]{StructureSites.HAMLET - 2, StructureSites.HAMLET - 1}) {
            Path world = save.resolve("cut-" + GRIDS.indexOf(grid) + houses);
            Drawn drawn = new Drawn(grid, FIELDS, 3000);
            double edge = drawn.edge();
            drawn.cut(edge - 40, 0, 80, 10);
            for (int i = 0; i < houses; i++) drawn.house(edge - 85, 80 + 15*i, 10, 10);
            drawn.save(world);
            BoundingBox piece = drawn.piece(edge - 6, 80, 12, 12);
            Rectangle2D floor = StructureSites.floor(piece);
            boolean[] tick = {false};
            CitySource map = map(world, grid);
            StructureSites sites = new StructureSites(map, null, grid, () -> tick[0]);
            assertEquals(houses + 2, map.on(floor, StructureSites.BUILT_UP/drawn.block, true).buildings().size(), "both halves");
            tick[0] = true;
            assertThrows(MissingTerrainException.class, () -> sites.test(List.of(piece)), "the server's thread joins nothing");
            tick[0] = false;
            assertEquals(houses + 1 < StructureSites.HAMLET, sites.test(List.of(piece)), houses + " houses and a cut one at " + drawn.block + " m a block");
            assertEquals(houses + 1, map.wholeOn(floor, StructureSites.BUILT_UP/drawn.block, true).size());
            tick[0] = true;
            assertEquals(houses + 1 < StructureSites.HAMLET, sites.test(List.of(piece)), "and then it is known");
        }
    }

    /** Streets matter only where a structure could stand on one. A town's worth of them is not gone through for each. */
    @Test void onlyStreetsAsNearAsOneIsWideAreRead() throws Exception {
        GlobeProjection grid = GRIDS.getFirst();
        Path world = save.resolve("verge");
        Drawn drawn = new Drawn(grid, FIELDS, 900).street("minor", -300, 100, 300, 100).house(0, 105, 10, 10).save(world);
        CitySource map = map(world, grid);
        CitySource.Features near = map.on(StructureSites.floor(drawn.piece(0, 0, 12, 12)), 150/drawn.block, true);
        assertEquals(List.of(1, 0), List.of(near.buildings().size(), near.roads().size()));
        near = map.on(StructureSites.floor(drawn.piece(0, 90 - 12, 12, 12)), 150/drawn.block, true);
        assertEquals(List.of(1, 1), List.of(near.buildings().size(), near.roads().size()));
    }

    /** The map ends short of the poles and blocks go on, each worth less and less ground. Nothing is mapped there, so nothing is in the way. */
    @Test void beyondTheMapsNorthernAndSouthernEdgeEverythingIsFree() {
        for (GlobeProjection grid : List.of(grid(EarthSettings.at(78, 0)), grid(EarthSettings.at(-78, 0)), new MercatorGrid(1), GRIDS.getLast())) {
            double edge = grid.worldWidthBlocks()/2;
            StructureSites sites = sites(save.resolve("nothing"), grid);
            Set<Integer> beyond = new HashSet<>(List.of(-16_000_000, 16_000_000, -29_000_000, 29_000_000, (int) edge + 300, (int) -edge - 300));
            for (int z : beyond) if (Math.abs(z) > edge + 200 && grid.isWebMercator()) for (int x : new int[]{0, 5_000_000, -29_000_000})
                assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> assertTrue(sites.test(List.of(new BoundingBox(x, 70, z, x + 40, 80, z + 40))), z + ""));
            // Up to the edge there is a map, so it has to come first.
            if (grid.isWebMercator()) for (int z : new int[]{(int) edge - 60, (int) -edge + 20})
                assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> assertThrows(MissingTerrainException.class, () -> sites.test(List.of(new BoundingBox(0, 70, z, 40, 80, z + 40))), z + ""));
        }
        CitySource map = map(save.resolve("nothing"), new MercatorGrid(1));
        // What reaches over the edge is asked about up to it, however far it goes on.
        double edge = new MercatorGrid(1).worldWidthBlocks()/2;
        for (double from : new double[]{edge - 100, -edge - 1e8 + 100}) assertTimeoutPreemptively(java.time.Duration.ofSeconds(20),
                () -> assertThrows(MissingTerrainException.class, () -> map.on(new Rectangle2D.Double(0, from, 40, 1e8), 0, true)));
        for (double wrong : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> {
            assertTrue(map.on(new Rectangle2D.Double(0, wrong, 40, 40), 150, true).buildings().isEmpty());
            assertTrue(map.on(new Rectangle2D.Double(wrong, 0, 40, 40), 150, true).buildings().isEmpty());
            if (!(wrong < 0)) assertTrue(map.on(new Rectangle2D.Double(0, 0, 40, 40), wrong, true).buildings().isEmpty());
        });
    }

    /** The same answers in any order, from many threads, over the edges of tiles, and from a map that forgets. */
    @Test void ordersThreadsAndTileEdgesDoNotMatter() throws Exception {
        for (GlobeProjection grid : List.of(GRIDS.get(0), GRIDS.get(3))) {
            Path world = save.resolve("order-" + GRIDS.indexOf(grid));
            Drawn drawn = new Drawn(grid, FIELDS, 4000);
            Random random = new Random(7);
            for (int i = 0; i < 260; i++) drawn.house(random.nextInt(6000) - 3000, random.nextInt(6000) - 3000, 8 + random.nextInt(30), 8 + random.nextInt(30));
            for (int i = 0; i < 12; i++) {
                double east = random.nextInt(6000) - 3000, south = random.nextInt(6000) - 3000;
                drawn.street("minor", east, south, east + random.nextInt(1600) - 800, south + random.nextInt(1600) - 800);
            }
            drawn.save(world);
            List<List<BoundingBox>> asked = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                double east = random.nextInt(5000) - 2500, south = random.nextInt(5000) - 2500;
                asked.add(List.of(drawn.piece(east, south, 12, 12), drawn.piece(east + 40, south + 20, 16, 12)));
            }
            // Each alone in a world just opened, but for the time it takes: every tenth.
            Map<Integer, Boolean> alone = new HashMap<>();
            for (int i = 0; i < asked.size(); i += 10) alone.put(i, sites(world, grid).test(asked.get(i)));
            StructureSites sites = sites(world, grid);
            List<Boolean> first = asked.stream().map(sites::test).toList();
            alone.forEach((i, free) -> assertEquals(free, first.get(i)));
            assertTrue(Collections.frequency(first, true) > 40 && Collections.frequency(first, false) > 40, first.toString());
            StructureSites again = sites(world, grid);
            var workers = Executors.newFixedThreadPool(8);
            try {
                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < asked.size(); i++) order.add(i);
                Collections.shuffle(order, random);
                Map<Integer, Future<Boolean>> answers = new HashMap<>();
                for (int i : order) answers.put(i, workers.submit(() -> again.test(asked.get(i))));
                for (int i : order) assertEquals(first.get(i), answers.get(i).get(), "place " + i);
            } finally { workers.shutdownNow(); }
        }
    }

    /** No tile, no answer: not even a guess. And the server's thread never reads one, not even from the disk. */
    @Test void aMapThatIsNotThereYetIsNoAnswer() throws Exception {
        GlobeProjection grid = GRIDS.getFirst();
        Drawn free = new Drawn(grid, FIELDS, 900), taken = new Drawn(grid, FIELDS, 900).house(0, 0, 20, 14);
        List<BoundingBox> ground = List.of(free.piece(24, 0, 12, 12));
        for (Drawn drawn : List.of(free, taken)) {
            Path world = save.resolve(drawn == free ? "late-free" : "late-taken");
            boolean[] tick = {false};
            StructureSites sites = sites(world, grid, () -> tick[0]);
            for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> sites.test(ground));
            drawn.save(world);
            tick[0] = true;
            for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> sites.test(ground), "read on the server's thread");
            tick[0] = false;
            assertEquals(drawn == free, sites.test(ground));
            tick[0] = true;
            assertEquals(drawn == free, sites.test(ground), "and then it is in memory");
        }
    }

    /** A flat country with real landmarks in it, an empty map round them and vanilla's own structures. */
    static final class Country implements AutoCloseable {
        final EarthShorelineTest.SyntheticWorld world;
        final CityEarthGenerator city;
        final VanillaData.Placed structures;

        Country(GeoPoint home, int cover, boolean clear, CityEarthGenerator.Style style, Path folder) throws Exception {
            this(home, (dx, dz) -> 60, (dx, dz) -> cover, clear, style, folder);
        }
        Country(GeoPoint home, java.util.function.DoubleBinaryOperator height, java.util.function.IntBinaryOperator cover, boolean clear, CityEarthGenerator.Style style, Path folder) throws Exception {
            VanillaData data = VanillaData.get();
            world = new EarthShorelineTest.SyntheticWorld(data.registries.registryOrThrow(Registries.BIOME), home.latitude(), home.longitude(), height, cover);
            city = new CityEarthGenerator(1234, data.registries.registryOrThrow(Registries.BIOME), EarthSettings.at(home.latitude(), home.longitude()),
                    world.tiles, world.cover, null, null, null, null, folder, false, style, null, true);
            if (clear) city.enableClearStructures();
            structures = data.place(city, 1234);
        }
        /** Every village that starts within some blocks of a place, by its chunk. */
        Map<ChunkPos, StructureStart> villages(int x, int z, int reach) {
            Map<ChunkPos, StructureStart> out = new HashMap<>();
            for (int cz = z-reach >> 4; cz <= z+reach >> 4; cz++) for (int cx = x-reach >> 4; cx <= x+reach >> 4; cx++)
                for (StructureStart start : structures.startsAt(cx, cz, this::village))
                    if (start.getChunkPos().equals(new ChunkPos(cx, cz))) out.put(start.getChunkPos(), start);
            return out;
        }
        private boolean village(Structure structure) {
            var all = data.registries.registryOrThrow(Registries.STRUCTURE);
            return all.wrapAsHolder(structure).is(StructureTags.VILLAGE);
        }
        @Override public void close() { world.close(); }
    }

    private static double metres(StructureStart start, double x, double z, double block) {
        return start.getPieces().stream().mapToDouble(p -> {
            BoundingBox b = p.getBoundingBox();
            return Math.hypot(Math.max(0, Math.max(b.minX()-x, x-b.maxX()-1)), Math.max(0, Math.max(b.minZ()-z, z-b.maxZ()-1)));
        }).min().orElseThrow()*block;
    }

    /** What players saw: vanilla villages beside Khafre's pyramid and beside Stonehenge. */
    @Test void noVillageStandsByThePyramidsOrStonehengeAndOthersStayAsTheyWere() throws Exception {
        Landmark khafre = Landmark.ALL.stream().filter(m -> m.id().equals("pyramid-of-khafre")).findFirst().orElseThrow();
        Landmark henge = Landmark.ALL.stream().filter(m -> m.id().equals("stonehenge")).findFirst().orElseThrow();
        for (Landmark mark : List.of(khafre, henge)) {
            GeoPoint home = new GeoPoint(mark.latitude(), mark.longitude());
            Path folder = save.resolve(mark.id());
            int cover = mark == khafre ? WorldCoverSource.BARE : WorldCoverSource.GRASSLAND;
            try (Country before = new Country(home, cover, false, CityEarthGenerator.Style.HORIZON_V3, folder)) {
                new Drawn(before.city.grid(), home, 4000).save(folder);
                try (Country after = new Country(home, cover, true, CityEarthGenerator.Style.HORIZON_V3, folder);
                     Country old = new Country(home, cover, true, CityEarthGenerator.Style.WATERFRONT_V2, folder)) {
                    double[] at = before.city.grid().toBlock(home);
                    double block = before.city.grid().groundMetresPerBlock(at[0], at[1]);
                    int x = (int) at[0], z = (int) at[1], reach = (int) (1500/block);
                    var was = before.villages(x, z, reach);
                    var is = after.villages(x, z, reach);
                    assertEquals(was.keySet(), old.villages(x, z, reach).keySet(), "a style from before the rule");
                    long beside = was.values().stream().filter(s -> metres(s, x, z, block) < mark.reach() + StructureSites.LANDMARK - 5).count();
                    assertTrue(beside > 0, mark.id() + " had villages beside it: " + was.keySet());
                    assertTrue(is.values().stream().noneMatch(s -> metres(s, x, z, block) < mark.reach() + StructureSites.LANDMARK - 5), mark.id());
                    assertFalse(is.isEmpty(), "villages in the empty country round it");
                    is.forEach((chunk, start) -> {
                        assertTrue(was.containsKey(chunk));
                        assertEquals(was.get(chunk).getBoundingBox(), start.getBoundingBox());
                        assertEquals(was.get(chunk).getPieces().size(), start.getPieces().size());
                    });
                    // The command finds the nearest that is there.
                    BlockPos found = after.structures.locate(after::village, x, z, 100);
                    assertNotNull(found);
                    assertFalse(after.structures.startsAt(found.getX() >> 4, found.getZ() >> 4, after::village).isEmpty());
                    double way = Math.hypot(found.getX()-x, found.getZ()-z);
                    assertTrue(is.keySet().stream().allMatch(c -> Math.hypot(c.getMinBlockX()-x, c.getMinBlockZ()-z) >= way - 32), "nearer than " + found);
                }
            }
        }
    }

    /** A hamlet drawn where a village would have stood takes its place, and nothing else goes. */
    @Test void aMappedHamletTakesAVillagesPlaceAndNoOther() throws Exception {
        Path empty = save.resolve("empty"), mapped = save.resolve("mapped");
        try (Country before = new Country(FIELDS, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, empty);
             Country after = new Country(FIELDS, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, mapped)) {
            GlobeProjection grid = before.city.grid();
            Drawn drawn = new Drawn(grid, FIELDS, 4000).save(empty);
            int x = (int) drawn.x, z = (int) drawn.z;
            var was = before.villages(x, z, 1000);
            assertTrue(was.size() > 4, was.keySet().toString());
            StructureStart taken = was.values().iterator().next();
            BoundingBox box = taken.getPieces().getFirst().getBoundingBox();
            for (int i = 0; i < 4; i++) drawn.house((box.minX() - x)*drawn.block + 14*i, (box.minZ() - z)*drawn.block, 10, 10);
            drawn.save(mapped);
            var is = after.villages(x, z, 1000);
            was.remove(taken.getChunkPos());
            assertEquals(was.keySet(), is.keySet());
            assertNull(after.structures.startOf(taken.getStructure(), taken.getChunkPos().x, taken.getChunkPos().z));
            assertFalse(after.structures.clears(box.getCenter().getX(), box.getCenter().getZ()), "its trees and ground stay");
            assertTrue(before.structures.clears(box.getCenter().getX(), box.getCenter().getZ()));
        }
    }

    /** A treasure map from a chest is drawn once, so the chest under the beach is there whatever stands on the beach. */
    @Test void treasureUnderABeachFullOfHousesIsNotAskedAbout() throws Exception {
        java.util.function.DoubleBinaryOperator height = (dx, dz) -> dx > 0 ? -6 : 2;
        java.util.function.IntBinaryOperator cover = (dx, dz) -> dx > 0 ? WorldCoverSource.WATER : WorldCoverSource.BARE;
        Path empty = save.resolve("beach"), town = save.resolve("beach-town");
        Structure treasure = data.registries.registryOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.BURIED_TREASURE);
        try (Country before = new Country(FIELDS, height, cover, false, CityEarthGenerator.Style.HORIZON_V3, empty);
             Country after = new Country(FIELDS, height, cover, true, CityEarthGenerator.Style.HORIZON_V3, town);
             Country late = new Country(FIELDS, height, cover, true, CityEarthGenerator.Style.HORIZON_V3, save.resolve("beach-unmapped"))) {
            Drawn houses = new Drawn(before.city.grid(), FIELDS, 4500);
            int x = (int) houses.x, z = (int) houses.z;
            Map<ChunkPos, StructureStart> chests = new HashMap<>();
            for (int cz = z - 4000 >> 4; cz < z + 4000 >> 4; cz++) for (int cx = x - 200 >> 4; cx <= x + 40 >> 4; cx++) {
                StructureStart start = before.structures.startOf(treasure, cx, cz);
                if (start != null) chests.put(new ChunkPos(cx, cz), start);
            }
            assertTrue(chests.size() > 2, chests.size() + " chests");
            for (ChunkPos at : chests.keySet()) houses.house((at.getMiddleBlockX() - x)*houses.block - 10, (at.getMiddleBlockZ() - z)*houses.block - 10, 20, 20);
            houses.save(town);
            StructureSites sites = sites(town, after.city.grid());
            chests.forEach((at, chest) -> {
                assertFalse(sites.test(List.of(chest.getPieces().getFirst().getBoundingBox())), "a house right over it");
                for (Country country : List.of(after, late)) {
                    assertNotNull(country.structures.startOf(treasure, at.x, at.z), at.toString());
                    var found = country.city.search(s -> s == treasure, at.getMiddleBlockX(), at.getMiddleBlockZ(), 50);
                    assertEquals(at, new ChunkPos(found.at()));
                    assertTrue(found.complete());
                    // As a loot table asks, on the server thread.
                    country.structures.serverThread(() -> true);
                    assertEquals(at, new ChunkPos(country.city.locate(s -> s == treasure, at.getMiddleBlockX(), at.getMiddleBlockZ(), 50)));
                    country.structures.serverThread(() -> false);
                }
            });
        }
    }

    /** What is wholly under the ground or of the sea is as it was, right under a landmark too. */
    @Test void whatIsUnderTheGroundStays() throws Exception {
        Landmark henge = Landmark.ALL.stream().filter(m -> m.id().equals("stonehenge")).findFirst().orElseThrow();
        GeoPoint home = new GeoPoint(henge.latitude(), henge.longitude());
        Path nothing = save.resolve("under");
        try (Country before = new Country(home, WorldCoverSource.GRASSLAND, false, CityEarthGenerator.Style.HORIZON_V3, nothing);
             Country after = new Country(home, WorldCoverSource.GRASSLAND, true, CityEarthGenerator.Style.HORIZON_V3, nothing)) {
            new Drawn(before.city.grid(), home, 2000).save(nothing);
            double[] at = before.city.grid().toBlock(home);
            var all = data.registries.registryOrThrow(Registries.STRUCTURE);
            Structure mine = all.getOrThrow(BuiltinStructures.MINESHAFT), trials = all.getOrThrow(BuiltinStructures.TRIAL_CHAMBERS);
            int found = 0;
            for (int cz = ((int) at[1] >> 4) - 40; cz < ((int) at[1] >> 4) + 40; cz++) for (int cx = ((int) at[0] >> 4) - 40; cx < ((int) at[0] >> 4) + 40; cx++)
                for (Structure deep : List.of(mine, trials)) {
                    StructureStart was = before.structures.startOf(deep, cx, cz), is = after.structures.startOf(deep, cx, cz);
                    assertEquals(was == null, is == null);
                    if (was == null) continue;
                    assertEquals(was.getBoundingBox(), is.getBoundingBox());
                    found++;
                }
            assertTrue(found > 3, found + " mines and chambers");
        }
    }
}
