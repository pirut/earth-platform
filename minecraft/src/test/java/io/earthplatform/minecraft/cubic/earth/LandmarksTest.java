package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleBinaryOperator;
import java.util.stream.DoubleStream;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LandmarksTest {
    private static final int SEA = EarthGenerator.SEA;
    private static final Landmark LIBERTY = Landmark.ALL.get(0), CHRIST = Landmark.ALL.get(1), OPERA = Landmark.ALL.get(2);
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception {
        CityStyleFixtureTest.bootstrap();
    }

    /** A block of a landmark on flat ground, in metres north and east of its coordinates and over sea level. */
    private record Spot(double east, double north, int y, BlockState state) {
        double bearing() { return Math.floorMod(Math.round(Math.toDegrees(Math.atan2(east, north))*10), 3600)/10.0; }
        double distance() { return Math.hypot(east, north); }
    }

    private static final Landmarks.Ground FLAT = (x, z) -> SEA + 4;

    /** Where the blocks of a landmark are on the globe, by the projection's own way back. */
    private static List<Spot> spots(GlobeProjection grid, Landmark mark) {
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        int reach = (int) (mark.reach()/grid.groundMetresPerBlock(at[0], at[1])) + 200, x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
        Landmarks marks = new Landmarks(grid, SEA);
        List<Spot> out = new ArrayList<>();
        for (int cz = (z-reach)>>4; cz <= (z+reach)>>4; cz++) for (int cx = (x-reach)>>4; cx <= (x+reach)>>4; cx++) {
            Landmarks.Stamp stamp = marks.stamp(cx*16, cz*16, 1, FLAT);
            if (stamp == null) continue;
            for (int i = 0; i < 256; i++) if (stamp.cells[i] != null) {
                GeoPoint point = grid.tryGeographic(cx*16 + (i & 15) + .5, cz*16 + (i >> 4) + .5);
                double metre = Math.PI*6_378_137/180;
                double east = (point.longitude()-mark.longitude())*metre*Math.cos(Math.toRadians(mark.latitude())), north = (point.latitude()-mark.latitude())*metre;
                for (int y = stamp.cells[i].low; y <= stamp.cells[i].top; y++) {
                    BlockState state = stamp.cells[i].state(y, CitySampling.NEAR);
                    if (state != null) out.add(new Spot(east, north, y, state));
                }
            }
        }
        return out;
    }

    private static double off(double a, double b) { return Math.abs((a-b+540)%360 - 180); }

    @Test void standsInRealSizeAndTurnedByTheCompassInEveryProjectionAndScale() {
        for (Landmark mark : Landmark.ALL) {
            List<GlobeProjection> grids = List.of(new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock()),
                    new MercatorGrid(1), new MercatorGrid(1.9), GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1));
            for (GlobeProjection grid : grids) {
                List<Spot> spots = spots(grid, mark);
                double[] at = grid.toBlock(mark.latitude(), mark.longitude());
                double block = grid.groundMetresPerBlock(at[0], at[1]);
                String where = mark.id() + " in " + grid.id() + " at " + block + " m a block";
                int low = spots.stream().mapToInt(Spot::y).min().orElseThrow(), top = spots.stream().mapToInt(Spot::y).max().orElseThrow();
                // Directions of far points, but no nearer than a block can say.
                if (mark == LIBERTY) {
                    assertEquals(SEA + 4 + 93, top, where);
                    assertEquals(93, top-low+1, where);
                    List<Spot> flame = spots.stream().filter(s -> s.state.is(Blocks.GOLD_BLOCK)).toList();
                    double east = flame.stream().mapToDouble(Spot::east).average().orElseThrow(), north = flame.stream().mapToDouble(Spot::north).average().orElseThrow();
                    Spot torch = new Spot(east, north, 0, null);
                    // In the right hand: to the right of a statue that looks at 147 degrees, and a little ahead.
                    assertEquals(6.3, torch.distance(), .5 + block*.6, where);
                    assertTrue(off(torch.bearing(), 147 + 81) < 14*Math.max(1, block), where + ": " + torch);
                } else if (mark == CHRIST) {
                    assertEquals(SEA + 4 + 38, top, where);
                    assertEquals(38, top-low+1, where);
                    List<Spot> hands = spots.stream().filter(s -> s.y > top-9 && s.distance() > 11).toList();
                    for (Spot hand : hands) assertTrue(Math.min(off(hand.bearing(), 171), off(hand.bearing(), 351)) < 5 + 3*block, where + ": " + hand);
                    double right = hands.stream().filter(h -> off(h.bearing(), 171) < 90).mapToDouble(Spot::distance).max().orElseThrow();
                    double left = hands.stream().filter(h -> off(h.bearing(), 351) < 90).mapToDouble(Spot::distance).max().orElseThrow();
                    assertEquals(28, right+left+block, 2*block, where);
                } else {
                    assertEquals(SEA + 67, top, where);
                    Spot peak = spots.stream().filter(s -> s.y == top).findFirst().orElseThrow();
                    assertEquals(-28, peak.east, 1.5 + block, where);
                    assertEquals(10, peak.north, 1.5 + block, where);
                    // Over the paving and the wall of the quay.
                    List<Spot> house = spots.stream().filter(s -> s.y >= SEA+8).toList();
                    double length = house.stream().mapToDouble(Spot::north).max().orElseThrow() - house.stream().mapToDouble(Spot::north).min().orElseThrow();
                    assertEquals(181, length + block, 2 + 2*block, where);
                }
            }
        }
    }

    @Test void aMercatorWorldHasThemAgainAsOftenAsMinecraftHasRoom() {
        for (double home : new double[] {0, 60, 70}) for (Landmark mark : Landmark.ALL) {
            MercatorGrid grid = new MercatorGrid(EarthSettings.at(home, 0).metresPerBlock());
            Landmarks marks = new Landmarks(grid, SEA);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            if (grid.groundMetresPerBlock(at[0], at[1]) > Landmark.COARSEST_GROUND) continue;
            int copies = 0;
            for (int k = -6; k <= 6; k++) {
                double x = at[0] + k*grid.worldWidthBlocks();
                boolean room = Math.abs(x) <= 30_000_000;
                assertEquals(room, marks.near((int) Math.floor(x), (int) Math.floor(at[1]), 16), mark.id() + " from " + home + ", copy " + k);
                assertFalse(marks.near((int) Math.floor(x) + 4000, (int) Math.floor(at[1]), 16));
                if (room) copies++;
            }
            assertTrue(copies >= (home == 70 ? 3 : 1), copies + " copies");
        }
        // The second one to the east of a home at 70 degrees.
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(70, 0).metresPerBlock());
        assertTrue(new Landmarks(grid, SEA).near(24_593_790, (int) Math.floor(grid.toBlock(LIBERTY.latitude(), LIBERTY.longitude())[1]), 16));
    }

    @Test void groundTooCoarseForALandmarkHasNone() {
        for (Landmark mark : Landmark.ALL) for (boolean fine : new boolean[] {true, false}) {
            MercatorGrid grid = new MercatorGrid((fine ? 2.49 : 2.51)/Math.cos(Math.toRadians(mark.latitude())));
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            assertEquals(fine ? 2.49 : 2.51, grid.groundMetresPerBlock(at[0], at[1]), .005);
            Landmarks marks = new Landmarks(grid, SEA);
            int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
            assertEquals(fine, marks.near(x, z, 16), mark.id());
            assertEquals(fine, marks.distant(Math.floorDiv(x, 256)*256, Math.floorDiv(z, 256)*256, 16, FLAT, FLAT) != null, mark.id());
            assertEquals(fine, marks.fills(x, z, FLAT), mark.id());
        }
    }

    /** Real ground from tiles, the map's own buildings from tiles, and a landmark or none in it. */
    private final class Scene implements AutoCloseable {
        final Landmark mark;
        final EarthShorelineTest.SyntheticWorld land;
        final MercatorGrid grid;
        final Path map;
        final int x, z;

        Scene(Landmark mark, DoubleBinaryOperator elevation, byte[]... layers) throws Exception {
            this.mark = mark;
            land = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, mark.latitude(), mark.longitude(), elevation, (dx, dz) -> WorldCoverSource.GRASSLAND);
            grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            x = (int) Math.floor(at[0]);
            z = (int) Math.floor(at[1]);
            map = Files.createTempDirectory(save, "map");
            int tx = tile(at[0]), tz = tile(at[1]);
            for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) CityFixture.write(map, tx+i, tz+j, i == 0 && j == 0 ? CityFixture.join(layers) : new byte[0]);
        }
        private int tile(double block) { return (int) Math.floor((block/grid.worldWidthBlocks() + .5)*16384); }
        CityEarthGenerator city(boolean landmarks) { return city(landmarks, CityEarthGenerator.Style.HORIZON_V3); }
        CityEarthGenerator city(boolean landmarks, CityEarthGenerator.Style style) {
            CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(mark.latitude(), mark.longitude()), land.tiles, land.cover,
                    null, null, null, null, map, false, style, null, landmarks);
            city.customTrees(true);
            city.enableShoreV1();
            return city;
        }
        @Override public void close() throws Exception { land.close(); }
    }

    /** A square building on the map round a landmark's coordinates. */
    private static byte[] square(Landmark mark, double metres, int height, int base) { return square(mark, 0, metres, height, base); }
    private static byte[] square(Landmark mark, double east, double metres, int height, int base) {
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        int[] out = new int[8];
        for (int i = 0; i < 4; i++) {
            double px = ((at[0] + east + (i == 0 || i == 3 ? -metres : metres))/grid.worldWidthBlocks() + .5)*16384;
            double pz = ((at[1] + (i < 2 ? -metres : metres))/grid.worldWidthBlocks() + .5)*16384;
            out[i*2] = (int) Math.round((px - Math.floor((at[0]/grid.worldWidthBlocks() + .5)*16384))*4096);
            out[i*2+1] = (int) Math.round((pz - Math.floor((at[1]/grid.worldWidthBlocks() + .5)*16384))*4096);
        }
        return CityFixture.building(height, base, new int[][] {out});
    }

    /** What the map has on Liberty Island: a fort, and a pedestal in parts. */
    private Scene liberty() throws Exception { return liberty(47); }
    private Scene liberty(int roof) throws Exception {
        return new Scene(LIBERTY, (dx, dz) -> 5, square(LIBERTY, 45, 10, 0), square(LIBERTY, 14, 18, 0), square(LIBERTY, 8, roof, 18));
    }

    /** One column of what is drawn, from the ground up, with the height its cell is lowered by. */
    private record Drawn(FarColumn column, int level, List<LevelChunkSection> sections) {
        static Drawn of(CityEarthGenerator city, int level, int x, int z, boolean preview) {
            FarColumn out = new FarColumn();
            int width = 16 << level;
            if (preview) city.farPreview(level, Math.floorDiv(x, width), Math.floorDiv(z, width), out);
            else city.farColumnCompact(level, Math.floorDiv(x, width), Math.floorDiv(z, width), out);
            return new Drawn(out, level, out.packet != null && out.sections.isEmpty()
                    ? out.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : out.sections);
        }
        int cell(int x, int z) { return (Math.floorMod(z, 16 << level) >> level)*16 + (Math.floorMod(x, 16 << level) >> level); }
        BlockState at(int cell, int row) {
            LevelChunkSection section = row >> 4 < sections.size() ? sections.get(row >> 4) : null;
            return section == null ? Blocks.AIR.defaultBlockState() : section.getBlockState(cell & 15, row & 15, cell >> 4);
        }
        int topRow(int cell) {
            int row = sections.size()*16 - 1;
            while (row >= 0 && at(cell, row).isAir()) row--;
            return row;
        }
        /** The height of the upper side of the highest voxel, as the engine draws it. */
        double top(int cell) { return ((double) column.bottom*16 + topRow(cell) + 1)*(1 << level) - column.drops[cell]/(double) Far.DROP_UNIT; }
        /** Empty voxels between the highest one and a height. */
        int gaps(int cell, int height) {
            int gaps = 0;
            for (int row = topRow(cell); row >= Math.max(0, (height >> level) - column.bottom*16); row--) if (at(cell, row).isAir()) gaps++;
            return gaps;
        }
    }

    @Test void theSameLandmarkStandsNearAndAtEveryFarLevel() throws Exception {
        for (Landmark mark : Landmark.ALL) try (Scene scene = mark == LIBERTY ? liberty() : new Scene(mark, (dx, dz) -> 5)) {
            CityEarthGenerator city = scene.city(true);
            int reach = mark == OPERA ? 130 : 60, high = Integer.MIN_VALUE, atX = 0, atZ = 0;
            for (int z = scene.z-reach; z <= scene.z+reach; z++) for (int x = scene.x-reach; x <= scene.x+reach; x++)
                if (city.skyTopY(x, z) > high) { high = city.skyTopY(x, z); atX = x; atZ = z; }
            int ground = city.surfaceY(scene.x, scene.z);
            assertEquals(mark == LIBERTY ? ground+93 : mark == CHRIST ? ground+38 : SEA+67, high, mark.id());
            // The cubes themselves, not just the plan.
            assertFalse(cube(city, atX, high, atZ).isAir());
            assertTrue(cube(city, atX, high+1, atZ).isAir());
            for (int level = 0; level <= 6; level++) for (boolean preview : new boolean[] {false, true}) {
                String where = mark.id() + " at level " + level + (preview ? ", quick" : "");
                double top = Double.NEGATIVE_INFINITY;
                int voxel = 1 << level;
                for (int z = scene.z-reach; z <= scene.z+reach+voxel*16; z += voxel*16) for (int x = scene.x-reach; x <= scene.x+reach+voxel*16; x += voxel*16) {
                    Drawn drawn = Drawn.of(city, level, x, z, preview);
                    for (int cell = 0; cell < 256; cell++) top = Math.max(top, drawn.top(cell));
                }
                assertEquals(high+1, top, .01, where);
                // In its middle there is no gap down to the ground: it does not float.
                Drawn drawn = Drawn.of(city, level, scene.x, scene.z, preview);
                assertEquals(0, drawn.gaps(drawn.cell(scene.x, scene.z), ground), where);
            }
        }
    }

    private static BlockState cube(CityEarthGenerator city, int x, int y, int z) {
        return city.generateZoom(x >> 4, y >> 4, z >> 4).getBlockState(x & 15, y & 15, z & 15);
    }

    /** Every block of near cubes and every voxel of far columns round a place. */
    private static Map<String, String> digests(CityEarthGenerator city, int x, int z, int reach, int low, int high, int threads, long order) throws Exception {
        List<Runnable> work = new ArrayList<>();
        Map<String, String> out = Collections.synchronizedMap(new TreeMap<>());
        for (int cz = (z-reach)>>4; cz <= (z+reach)>>4; cz++) for (int cx = (x-reach)>>4; cx <= (x+reach)>>4; cx++) for (int cy = low>>4; cy <= high>>4; cy++) {
            int px = cx, py = cy, pz = cz;
            work.add(() -> out.put("near " + px + " " + py + " " + pz, blocks(List.of(city.generate(px, py, pz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>())))));
        }
        for (int level = 0; level <= 8; level++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (boolean preview : new boolean[] {false, true}) {
            int l = level, px = x + (i*16 << level), pz = z + (j*16 << level);
            work.add(() -> {
                Drawn drawn = Drawn.of(city, l, px, pz, preview);
                out.put((preview ? "quick " : "far ") + l + " " + Math.floorDiv(px, 16 << l) + " " + Math.floorDiv(pz, 16 << l),
                        drawn.column.bottom + java.util.Arrays.toString(drawn.column.drops) + blocks(drawn.sections));
            });
        }
        Collections.shuffle(work, new Random(order));
        try (var pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> running = new ArrayList<>();
            for (Runnable one : work) running.add(pool.submit(one));
            for (Future<?> one : running) one.get();
        }
        return out;
    }

    private static String blocks(List<LevelChunkSection> sections) {
        long hash = 7;
        for (LevelChunkSection section : sections) for (int i = 0; i < 4096; i++)
            hash = hash*0x100000001B3L + (section == null ? 0 : Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15)));
        return Long.toHexString(hash);
    }

    @Test void itComesOutTheSameFromAnyThreadInAnyOrder() throws Exception {
        for (Landmark mark : List.of(LIBERTY, CHRIST)) try (Scene scene = mark == LIBERTY ? liberty() : new Scene(mark, hill())) {
            var one = digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 1, 1);
            assertEquals(one, digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 6, 2));
            assertEquals(one, digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 6, 3));
        }
    }

    /** A hill whose top is 90 m west and 30 m north of the landmark's coordinates. */
    private static DoubleBinaryOperator hill() { return (dx, dz) -> 80 - Math.hypot(dx+90, dz+30)*.3; }

    @Test void christStandsOnTheHighestGroundNearHim() throws Exception {
        try (Scene scene = new Scene(CHRIST, hill())) {
            CityEarthGenerator city = scene.city(true);
            int high = Integer.MIN_VALUE, atX = 0, atZ = 0, ground = Integer.MIN_VALUE;
            for (int z = scene.z-150; z <= scene.z+150; z++) for (int x = scene.x-150; x <= scene.x+150; x++) {
                ground = Math.max(ground, city.surfaceY(x, z));
                if (city.skyTopY(x, z) > high) { high = city.skyTopY(x, z); atX = x; atZ = z; }
            }
            assertEquals(ground+38, high);
            // The ground is a little uneven, so the very highest block need not be the middle of the hill.
            assertEquals(-90, atX-scene.x, 20);
            assertEquals(-30, atZ-scene.z, 20);
            // The terrace goes down to the slope on every side.
            for (int z = atZ-12; z <= atZ+12; z++) for (int x = atX-12; x <= atX+12; x++) {
                Landmarks.Column mark = city.landmarks(x & ~15, z & ~15, 1).cells[(z & 15)*16 + (x & 15)];
                if (mark == null || !mark.grounded) continue;
                for (int y = city.surfaceY(x, z); y <= mark.low; y++) assertFalse(cube(city, x, y, z).isAir(), x + " " + y + " " + z);
            }
        }
    }

    @Test void theMapsFortAndPedestalMakeWayHoweverHighTheyAre() throws Exception {
        try (Scene bare = new Scene(LIBERTY, (dx, dz) -> 5)) {
            var alone = digests(bare.city(true), bare.x, bare.z, 70, 60, 170, 4, 1);
            for (int roof : new int[] {40, 47, 59}) try (Scene mapped = liberty(roof)) {
                assertEquals(mapped.city(false).surfaceY(mapped.x, mapped.z) + roof, mapped.city(false).skyTopY(mapped.x, mapped.z), "the fixture's pedestal");
                assertEquals(alone, digests(mapped.city(true), mapped.x, mapped.z, 70, 60, 170, 4, 1), "roof at " + roof);
            }
        }
    }

    @Test void theIslandsOtherBuildingsStay() throws Exception {
        try (Scene scene = new Scene(LIBERTY, (dx, dz) -> 5, square(LIBERTY, 14, 18, 0), square(LIBERTY, 62, 5, 9, 0))) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int x = scene.x + 62, ground = with.surfaceY(x, scene.z);
            assertTrue(without.skyTopY(x, scene.z) >= ground+9, "the fixture has a house there");
            assertEquals(without.skyTopY(x, scene.z), with.skyTopY(x, scene.z));
            for (int y = ground; y <= ground+12; y++) assertSame(cube(without, x, y, scene.z), cube(with, x, y, scene.z));
        }
    }

    @Test void theFortsWallsGoDownToGroundThatFallsAway() throws Exception {
        try (Scene scene = new Scene(LIBERTY, (dx, dz) -> 20 - Math.max(0, Math.hypot(dx, dz)-15)*.25)) {
            CityEarthGenerator city = scene.city(true);
            int ground = city.surfaceY(scene.x, scene.z), down = 0;
            for (int z = scene.z-55; z <= scene.z+55; z++) for (int x = scene.x-55; x <= scene.x+55; x++) {
                Landmarks.Column mark = city.landmarks(x & ~15, z & ~15, 1).cells[(z & 15)*16 + (x & 15)];
                if (mark == null || !mark.grounded) continue;
                assertEquals(ground+1, mark.low);
                down = Math.max(down, ground - city.surfaceY(x, z));
                for (int y = city.surfaceY(x, z); y <= mark.low; y++) assertFalse(cube(city, x, y, z).isAir(), x + " " + y + " " + z);
            }
            assertTrue(down >= 5, "the fixture falls " + down);
        }
    }

    @Test void noWayInLeadsThroughALandmark() throws Exception {
        for (Landmark mark : List.of(LIBERTY, OPERA)) try (Scene scene = new Scene(mark, (dx, dz) -> 5)) {
            CityEarthGenerator with = scene.city(true, CityEarthGenerator.Style.STREETS_V4), without = scene.city(false, CityEarthGenerator.Style.STREETS_V4);
            int inside = 0, outside = 0;
            for (int z = scene.z-160; z <= scene.z+160; z += 5) for (int x = scene.x-160; x <= scene.x+160; x += 5) {
                Landmarks.Stamp stamp = with.landmarks(x & ~15, z & ~15, 1);
                boolean filled = stamp != null && stamp.fills(x & 15, z & 15);
                assertEquals(filled ? CityPlan.NO_FOOTING : without.footing(x, z), with.footing(x, z));
                if (filled) inside++; else if (with.footing(x, z) != CityPlan.NO_FOOTING) outside++;
            }
            assertTrue(inside > 50 && outside > 50, inside + " in " + mark.id() + ", " + outside + " beside it");
        }
    }

    /** Rivers take a download, so a stand-in goes without them. */
    @Test void aStandInReadsNoRivers() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        var server = LocalServers.create();
        server.createContext("/", exchange -> {
            asked.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try (var water = new SurfaceWaterSource(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 4, 1, Duration.ofSeconds(5))) {
            RiverMap rivers = new RiverMap(water, new Drainage((zoom, tx, ty) -> {
                asked.incrementAndGet();
                throw new MissingTerrainException("no rivers here");
            }, (lat, lon) -> 1000.0, 4), 8, true);
            for (Landmark mark : Landmark.ALL) try (Scene scene = new Scene(mark, hill())) {
                CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(mark.latitude(), mark.longitude()), scene.land.tiles,
                        scene.land.cover, null, null, rivers, null, scene.map, false, CityEarthGenerator.Style.HORIZON_V3, null, true);
                // At level 0 the engine itself makes no difference between a stand-in and the real thing.
                for (int level = 1; level <= 6; level++) {
                    Drawn drawn = Drawn.of(city, level, scene.x, scene.z, true);
                    assertTrue(drawn.top(drawn.cell(scene.x, scene.z)) > SEA+1);
                    assertEquals(0, asked.get(), mark.id() + " at level " + level);
                }
            }
        } finally { server.stop(0); }
    }

    @Test void theOperaHouseTakesThePlaceOfTheMapsBlock() throws Exception {
        // The outline, and one of its many small pieces.
        try (Scene bare = new Scene(OPERA, (dx, dz) -> 3); Scene mapped = new Scene(OPERA, (dx, dz) -> 3, square(OPERA, 70, 19, 0), square(OPERA, 6, 5, 0))) {
            assertTrue(mapped.city(false).skyTopY(mapped.x+60, mapped.z+60) > mapped.city(false).surfaceY(mapped.x+60, mapped.z+60) + 10, "the fixture has a block there");
            assertEquals(digests(bare.city(true), bare.x, bare.z, 100, 60, 130, 4, 1), digests(mapped.city(true), mapped.x, mapped.z, 100, 60, 130, 4, 1));
        }
    }

    @Test void whatLinesThePodiumBelongsToTheOperaHouse() {
        // The arcade on its west side, whose middle is just off the podium, and a pier by the quay.
        assertTrue(OPERA.claim().takes(-66, -34));
        assertFalse(OPERA.claim().takes(-118, -132));
    }

    @Test void noMadeUpDistrictStandsOnTheQuayOfALandmark() {
        MercatorGrid grid = new MercatorGrid(1);
        Landmarks marks = new Landmarks(grid, SEA);
        for (Landmark mark : Landmark.ALL) for (int step : new int[] {16, 32, 64}) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks.Stamp stamp = marks.stamp(Math.floorDiv((int) at[0], step*16)*step*16, Math.floorDiv((int) at[1], step*16)*step*16, step, FLAT);
            int beside = 0;
            for (int j = 0; j < 16; j++) for (int i = 0; i < 16; i++) {
                boolean next = false;
                for (int dj = -1; dj <= 1; dj++) for (int di = -1; di <= 1; di++) next |= stamp.fills(i+di, j+dj);
                boolean quay = mark == OPERA && step <= 32;
                assertEquals(quay ? next : stamp.fills(i, j), stamp.clears(i, j), mark.id() + " at " + step + ": " + i + ", " + j);
                if (next && !stamp.fills(i, j)) beside++;
            }
            assertTrue(beside > 0, "something is beside it");
        }
    }

    @Test void nothingChangesAwayFromLandmarks() throws Exception {
        CityStyleFixtureTest.writeTown(save);
        try (var land = CityStyleFixtureTest.land()) {
            for (var style : CityEarthGenerator.Style.values()) {
                CityEarthGenerator without = CityStyleFixtureTest.city(land, save, style);
                CityEarthGenerator with = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(0, 0), land.tiles, land.cover,
                        null, null, null, null, save, false, style, null, true);
                with.customTrees(true);
                with.enableShoreV1();
                assertEquals(style.atLeast(CityEarthGenerator.Style.HORIZON_V3), with.farFingerprint().contains(",landmarks=v1"));
                assertEquals(without.farFingerprint(), with.farFingerprint().replace(",landmarks=v1", ""));
                assertEquals(digests(without, 60, 60, 70, 60, 170, 2, 1), digests(with, 60, 60, 70, 60, 170, 2, 1));
            }
        }
    }

    @Test void aWorldWithoutTheChoiceHasNoLandmark() throws Exception {
        for (Landmark mark : List.of(LIBERTY, CHRIST)) try (Scene scene = mark == LIBERTY ? liberty() : new Scene(mark, (dx, dz) -> 5)) {
            CityEarthGenerator city = scene.city(false);
            assertNull(city.landmarks(scene.x & ~15, scene.z & ~15, 1));
            assertFalse(city.farFingerprint().contains("landmark"));
            // Older styles have none even if asked, as no world was ever made that way.
            assertEquals(digests(scene.city(false, CityEarthGenerator.Style.WATERFRONT_V2), scene.x, scene.z, 20, 60, 130, 2, 1),
                    digests(scene.city(true, CityEarthGenerator.Style.WATERFRONT_V2), scene.x, scene.z, 20, 60, 130, 2, 1));
        }
    }

    @Test void aCoarseColumnNeverWaitsForGroundItCannotGet() {
        for (long now : new long[] {-5_000_000_000_000L, 0, 77}) {
            MercatorGrid grid = new MercatorGrid(1);
            double[] at = grid.toBlock(CHRIST.latitude(), CHRIST.longitude());
            int x = Math.floorDiv((int) at[0], 512)*512, z = Math.floorDiv((int) at[1], 512)*512;
            Landmarks marks = new Landmarks(grid, SEA);
            long[] time = {now};
            marks.clock = () -> time[0];
            boolean[] there = {false};
            int[] asked = {0}, work = {0};
            Landmarks.Ground late = (bx, bz) -> {
                asked[0]++;
                if (!there[0]) throw new MissingTerrainException("not yet");
                return SEA + 700;
            };
            Executor workers = job -> { work[0]++; job.run(); };
            // A quick stand-in does not even ask. A finished column does, and is marked to be made again.
            for (Landmarks.Ground ground : new Landmarks.Ground[] {null, late}) {
                Landmarks.Stamp guess = marks.distant(x, z, 32, ground, (bx, bz) -> SEA + 640);
                assertTrue(guess.guessed);
                assertEquals(SEA + 640 + 38, top(guess));
                assertEquals(ground == null, marks.ready(x, z, 32, late, workers), "not at once after it failed");
            }
            assertEquals(1, asked[0]);
            // Not before its time, and then on a worker and not by making the column again.
            time[0] += 29_000_000_000L;
            assertFalse(marks.ready(x, z, 32, late, workers));
            assertEquals(0, work[0]);
            time[0] += 2_000_000_000L;
            assertFalse(marks.ready(x, z, 32, late, workers));
            assertFalse(marks.ready(x, z, 32, late, workers));
            assertEquals(1, work[0]);
            assertEquals(2, asked[0]);
            there[0] = true;
            time[0] += 31_000_000_000L;
            assertTrue(marks.ready(x, z, 32, late, workers));
            Landmarks.Stamp real = marks.distant(x, z, 32, late, (bx, bz) -> SEA + 640);
            assertFalse(real.guessed);
            assertEquals(SEA + 700 + 38, top(real));
            // What is known is used by quick ones too.
            assertEquals(SEA + 700 + 38, top(marks.distant(x, z, 32, null, (bx, bz) -> SEA + 640)));
        }
    }

    @Test void theColumnsAtItsEdgeWaitForItToo() {
        MercatorGrid grid = new MercatorGrid(1);
        // As far as the models go and hardly farther, so that the last column to see one is the last to have some of it.
        for (Landmark real : Landmark.ALL) for (int step : new int[] {2, 16, 32, 64}) {
            Landmark mark = new Landmark(real.id(), real.latitude(), real.longitude(), real.bearing(), real.footing(), real == OPERA ? 155 : real.reach(), real.model(), real.claim());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark)), known = new Landmarks(grid, SEA, List.of(mark));
            Landmarks.Ground none = (x, z) -> { throw new MissingTerrainException("not yet"); };
            int width = 16*step, reach = 600/width + 2, cx = Math.floorDiv((int) at[0], width), cz = Math.floorDiv((int) at[1], width);
            Set<Long> filled = new HashSet<>();
            for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                Landmarks.Stamp stamp = known.distant((cx+i)*width, (cz+j)*width, step, FLAT, FLAT);
                if (stamp != null) for (int k = 0; k < 256; k++) if (stamp.cells[k] != null) filled.add(key((cx+i)*16 + (k & 15), (cz+j)*16 + (k >> 4)));
            }
            int empty = 0;
            for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                Landmarks.Stamp stamp = marks.distant((cx+i)*width, (cz+j)*width, step, none, FLAT);
                assertEquals(stamp == null || !stamp.guessed, marks.ready((cx+i)*width, (cz+j)*width, step, none, Runnable::run), mark.id() + " at " + step + ": " + i + ", " + j);
                if (stamp != null) continue;
                empty++;
                // The horizon asks about cells round its column, and for a quay about those round them.
                int more = real == OPERA && step <= 32 ? 2 : 1;
                for (int dj = -more; dj < 16+more; dj++) for (int di = -more; di < 16+more; di++)
                    assertFalse(filled.contains(key((cx+i)*16 + di, (cz+j)*16 + dj)), mark.id() + " at " + step + " is cut off");
            }
            assertTrue(empty > 0);
        }
    }

    @Test void manyThreadsLookForTheSummitOnce() throws Exception {
        MercatorGrid grid = new MercatorGrid(1);
        double[] at = grid.toBlock(CHRIST.latitude(), CHRIST.longitude());
        int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]);
        AtomicInteger asked = new AtomicInteger();
        Landmarks.Ground hill = (bx, bz) -> { asked.incrementAndGet(); Thread.yield(); return SEA + 300 - (int) (Math.hypot(bx-x-40, bz-z+20)*.4); };
        new Landmarks(grid, SEA).stamp(x & ~15, z & ~15, 1, hill);
        int once = asked.getAndSet(0);
        assertTrue(once > 400, once + " places");
        Landmarks marks = new Landmarks(grid, SEA);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < 64; i++) running.add(pool.submit(() -> marks.stamp(x & ~15, z & ~15, 1, hill)));
            for (Future<?> one : running) one.get();
        }
        assertEquals(once, asked.get());
        // A guess is not worked out again for each column either.
        asked.set(0);
        Landmarks fresh = new Landmarks(grid, SEA);
        int far = Math.floorDiv(x, 256)*256, deep = Math.floorDiv(z, 256)*256;
        fresh.distant(far, deep, 16, null, hill);
        int first = asked.get();
        for (int i = 0; i < 5; i++) fresh.distant(far, deep, 16, null, hill);
        assertEquals(first, asked.get());
    }

    @Test void manyFarColumnsTakeOneFailureAndNearOnesAskForThemselves() throws Exception {
        MercatorGrid grid = new MercatorGrid(1);
        double[] at = grid.toBlock(CHRIST.latitude(), CHRIST.longitude());
        int x = Math.floorDiv((int) at[0], 256)*256, z = Math.floorDiv((int) at[1], 256)*256;
        for (boolean broken : new boolean[] {false, true}) {
            Landmarks marks = new Landmarks(grid, SEA);
            long[] time = {-77};
            marks.clock = () -> time[0];
            AtomicInteger asked = new AtomicInteger(), work = new AtomicInteger();
            CountDownLatch all = new CountDownLatch(12);
            Landmarks.Ground slow = (bx, bz) -> {
                asked.incrementAndGet();
                try { all.await(); Thread.sleep(50); }
                catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
                throw new MissingTerrainException("not yet");
            };
            try (var pool = Executors.newFixedThreadPool(12)) {
                List<Future<Landmarks.Stamp>> running = new ArrayList<>();
                for (int i = 0; i < 12; i++) running.add(pool.submit(() -> { all.countDown(); return marks.distant(x, z, 16, slow, FLAT); }));
                for (var one : running) assertTrue(one.get().guessed);
            }
            assertEquals(1, asked.get());
            for (int i = 0; i < 9; i++) assertTrue(marks.distant(x, z, 16, slow, FLAT).guessed);
            assertEquals(1, asked.get(), "columns that come later");
            for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> marks.stamp((int) at[0] & ~15, (int) at[1] & ~15, 1, slow));
            assertEquals(4, asked.get(), "chunks near by");
            // The pause holds after any failure on a worker.
            time[0] += 31_000_000_000L;
            Landmarks.Ground bad = (bx, bz) -> { asked.incrementAndGet(); throw broken ? new IllegalStateException("broken") : new MissingTerrainException("not yet"); };
            Executor workers = job -> {
                work.incrementAndGet();
                try { job.run(); } catch (IllegalStateException lost) { /* as a pool does */ }
            };
            for (int i = 0; i < 5; i++) assertFalse(marks.ready(x, z, 16, bad, workers));
            assertEquals(1, work.get());
            assertEquals(5, asked.get());
            time[0] += 31_000_000_000L;
            assertTrue(marks.ready(x, z, 16, FLAT, workers));
            assertFalse(marks.distant(x, z, 16, slow, FLAT).guessed);
        }
    }

    @Test void theTickNeverLooksForAPlace() {
        MercatorGrid grid = new MercatorGrid(1);
        double[] at = grid.toBlock(CHRIST.latitude(), CHRIST.longitude());
        int x = Math.floorDiv((int) at[0], 256)*256, z = Math.floorDiv((int) at[1], 256)*256, nearX = (int) at[0] & ~15, nearZ = (int) at[1] & ~15;
        Landmarks marks = new Landmarks(grid, SEA);
        Landmarks.Ground tick = new Landmarks.Ground() {
            @Override public int land(int bx, int bz) { throw new AssertionError("asked on the tick"); }
            @Override public boolean hurried() { return true; }
        };
        assertThrows(MissingTerrainException.class, () -> marks.stamp(nearX, nearZ, 1, tick));
        assertTrue(marks.distant(x, z, 16, tick, FLAT).guessed);
        // A worker does it, at once.
        assertTrue(marks.ready(x, z, 16, FLAT, Runnable::run));
        assertFalse(marks.distant(x, z, 16, tick, FLAT).guessed);
        assertNotNull(marks.stamp(nearX, nearZ, 1, tick));
    }

    @Test void aPlaceMadeWhileSomethingWasLackingIsNotKept() {
        MercatorGrid grid = new MercatorGrid(1);
        double[] at = grid.toBlock(LIBERTY.latitude(), LIBERTY.longitude());
        int x = (int) Math.floor(at[0]) & ~15, z = (int) Math.floor(at[1]) & ~15;
        Landmarks marks = new Landmarks(grid, SEA);
        int[] height = {SEA + 3};
        boolean[] lacking = {true};
        Landmarks.Ground ground = new Landmarks.Ground() {
            @Override public int land(int bx, int bz) { return height[0]; }
            @Override public boolean lacked(long mark) { return lacking[0]; }
        };
        // A chunk near by would be saved with it, so it waits. A far column drawn from such ground is only a guess.
        assertThrows(MissingTerrainException.class, () -> marks.stamp(x, z, 1, ground));
        assertThrows(MissingTerrainException.class, () -> marks.fills(x+8, z+8, ground));
        int far = Math.floorDiv(x, 256)*256, deep = Math.floorDiv(z, 256)*256;
        Landmarks.Stamp guess = marks.distant(far, deep, 16, ground, ground);
        assertTrue(guess.guessed);
        height[0] += 5;
        assertEquals(top(guess)+5, top(marks.distant(far, deep, 16, ground, ground)));
        lacking[0] = false;
        int real = top(marks.stamp(x, z, 1, ground));
        height[0] += 7;
        assertEquals(real, top(marks.stamp(x, z, 1, ground)));
        assertFalse(marks.distant(far, deep, 16, ground, ground).guessed);
    }

    private static int top(Landmarks.Stamp stamp) {
        int top = Integer.MIN_VALUE;
        for (Landmarks.Column cell : stamp.cells) if (cell != null) top = Math.max(top, cell.top);
        return top;
    }

    /** At every size, each voxel of a landmark shares a side with others that lead down to its foot. */
    @Test void noPartFloats() {
        for (Landmark mark : Landmark.ALL) for (double metresPerBlock : scales(mark))
            for (int step = 1; step <= 64; step *= 2) {
                MercatorGrid grid = new MercatorGrid(metresPerBlock);
                double[] at = grid.toBlock(mark.latitude(), mark.longitude());
                Landmarks marks = new Landmarks(grid, SEA);
                int width = 16*step, reach = (int) (mark.reach()*2) + 200;
                Map<Long, Landmarks.Column> cells = new HashMap<>();
                for (int cz = Math.floorDiv((int) at[1]-reach, width); cz <= Math.floorDiv((int) at[1]+reach, width); cz++)
                    for (int cx = Math.floorDiv((int) at[0]-reach, width); cx <= Math.floorDiv((int) at[0]+reach, width); cx++) {
                        Landmarks.Stamp stamp = marks.stamp(cx*width, cz*width, step, FLAT);
                        if (stamp != null) for (int i = 0; i < 256; i++) if (stamp.cells[i] != null) cells.put(key(cx*16 + (i & 15), cz*16 + (i >> 4)), stamp.cells[i]);
                    }
                // Each voxel as its cell and its lower side.
                Map<Long, Set<Integer>> open = new HashMap<>();
                List<long[]> found = new ArrayList<>();
                for (var entry : cells.entrySet()) {
                    Landmarks.Column c = entry.getValue();
                    Set<Integer> voxels = new HashSet<>();
                    for (int y = c.top+1-step, row = Math.floorDiv(c.top, step)*step; y >= c.low; y -= step, row -= step)
                        if (c.state(row, CitySampling.FAR) != null) voxels.add(y);
                    if (c.grounded) { voxels.remove(c.low); found.add(new long[] {entry.getKey(), c.low}); }
                    open.put(entry.getKey(), voxels);
                }
                while (!found.isEmpty()) {
                    long[] from = found.removeLast();
                    int x = (int) (from[0] >> 32), z = (int) from[0];
                    for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i == 0 || j == 0) {
                        Set<Integer> beside = open.get(key(x+i, z+j));
                        if (beside == null) continue;
                        for (int y : List.copyOf(beside)) if (Math.abs(y-from[1]) < (i == 0 && j == 0 ? step+1 : step)) {
                            beside.remove(y);
                            found.add(new long[] {key(x+i, z+j), y});
                        }
                    }
                }
                assertFalse(cells.isEmpty());
                int left = open.values().stream().mapToInt(Set::size).sum();
                assertEquals(0, left, mark.id() + " in voxels of " + step + " at " + metresPerBlock);
            }
    }
    /** From the finest to the coarsest ground that has landmarks, with homes at some latitudes among them. */
    private static double[] scales(Landmark mark) {
        double metre = 1/Math.cos(Math.toRadians(mark.latitude()));
        return DoubleStream.concat(DoubleStream.of(1, 1.9, EarthSettings.at(mark.latitude(), 0).metresPerBlock(), EarthSettings.at(60, 0).metresPerBlock(), EarthSettings.at(64, 0).metresPerBlock()),
                DoubleStream.of(.8, 1.2, 1.4, 1.6, 1.8, 2, 2.1, 2.2, 2.3, 2.4, 2.49).map(m -> m*metre)).filter(m -> m/metre <= Landmark.COARSEST_GROUND).toArray();
    }
    private static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }
}
