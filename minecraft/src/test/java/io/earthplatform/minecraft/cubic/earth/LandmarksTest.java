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
    /** The three with a middle that is solid from the ground up and tall enough for every level, and the rest. */
    private static final List<Landmark> FIRST = Landmark.ALL.subList(0, 3), REST = Landmark.ALL.subList(3, Landmark.ALL.size());
    private static Landmark named(String id) { return Landmark.ALL.stream().filter(mark -> mark.id().equals(id)).findFirst().orElseThrow(); }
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
        // Without its neighbours: letters and pyramids stand close.
        Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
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
        for (Landmark mark : FIRST) {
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
                    assertEquals(7.8, torch.distance(), .5 + block*.6, where);
                    assertTrue(off(torch.bearing(), 147 + 81) < 14*Math.max(1, block), where + ": " + torch);
                } else if (mark == CHRIST) {
                    assertEquals(SEA + 4 + 38, top, where);
                    // 30 m of him, on 8 m of pedestal, over the rock that the terraces stand on.
                    assertEquals(SEA + 5 + ChristTheRedeemerModel.FLOOR, low, where);
                    assertEquals(top-29, spots.stream().filter(s -> s.state.is(Blocks.SMOOTH_QUARTZ)).mapToInt(Spot::y).min().orElseThrow(), where);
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

    /** The blocks of a landmark in its own directions: to its right, and ahead. */
    private record Turned(double right, double ahead, int y, BlockState state) {}
    private static List<Turned> turned(GlobeProjection grid, Landmark mark) {
        double sin = Math.sin(Math.toRadians(mark.bearing())), cos = Math.cos(Math.toRadians(mark.bearing()));
        return spots(grid, mark).stream().map(s -> new Turned(s.east*cos - s.north*sin, s.east*sin + s.north*cos, s.y, s.state)).toList();
    }
    private static double wide(List<Turned> blocks, java.util.function.ToDoubleFunction<Turned> way) {
        return blocks.stream().mapToDouble(way).max().orElseThrow() - blocks.stream().mapToDouble(way).min().orElseThrow();
    }
    private static double mean(List<Turned> blocks, java.util.function.ToDoubleFunction<Turned> way) { return blocks.stream().mapToDouble(way).average().orElseThrow(); }

    @Test void theOthersHaveTheirPublishedSizesAndDirectionsToo() {
        for (Landmark mark : REST) for (GlobeProjection grid : List.of(new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock()),
                GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1))) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            double block = grid.groundMetresPerBlock(at[0], at[1]), near = 1.5 + block;
            String where = mark.id() + " in " + grid.id();
            List<Turned> all = turned(grid, mark);
            // Blocks over the ground, whose own highest one is at SEA + 4.
            int top = all.stream().mapToInt(Turned::y).max().orElseThrow() - SEA - 4;
            switch (mark.id()) {
                case "stonehenge" -> {
                    assertTrue(top == 6 || top == 7, where + ": " + top);
                    List<Turned> ring = all.stream().filter(b -> b.y == SEA + 4 + 5 && Math.hypot(b.right, b.ahead) > 12 && Math.hypot(b.right, b.ahead) < 40).toList();
                    assertTrue(ring.size() > 12, where + ": " + ring.size());
                    for (Turned b : ring) assertEquals(15.2, Math.hypot(b.right, b.ahead), near, where);
                    // The Heel Stone, 77 m out at 51 degrees.
                    List<Turned> heel = all.stream().filter(b -> Math.hypot(b.right, b.ahead) > 60).toList();
                    assertEquals(60.2, mean(heel, Turned::right), near, where);
                    assertEquals(48.7, mean(heel, Turned::ahead), near, where);
                }
                case "ahu-tongariki" -> {
                    assertEquals(13, top, 1, where);
                    // The topknot is on the second from the right as one looks at them, so from their own left.
                    assertEquals(-6*5.6, mean(all.stream().filter(b -> b.state.is(Blocks.RED_TERRACOTTA)).toList(), Turned::right), near, where);
                    // Fifteen that stand apart: chest high, along the row, every 5.6 m has one.
                    for (int i = -7; i <= 7; i++) {
                        int which = i;
                        assertTrue(all.stream().anyMatch(b -> b.y == SEA + 4 + 7 && Math.abs(b.right - which*5.6) < 1 + block), where + ": " + i);
                    }
                }
                case "mount-rushmore" -> {
                    // Its height 0 is level with the ground at its place, and the heads are lower.
                    assertEquals(-6, top, 1, where);
                    List<Turned> faces = all.stream().filter(b -> b.state.is(Blocks.SMOOTH_STONE) && b.y > SEA + 4 - 26).toList();
                    assertEquals(43.5 + 12, wide(faces, Turned::right), 4, where);
                }
                case "tokyo-tower" -> {
                    assertEquals(333, top, 1, where);
                    List<Turned> feet = all.stream().filter(b -> b.y == SEA + 4 + 4 && b.state.is(Blocks.ORANGE_CONCRETE)).toList();
                    for (Turned b : feet) assertTrue(Math.abs(Math.abs(b.right)-42.3) < 2 + near && Math.abs(Math.abs(b.ahead)-42.3) < 2 + near, where + ": " + b);
                    // 88 m from the middle of one pier to that of the next.
                    List<Turned> piers = all.stream().filter(b -> b.y == SEA + 4 + 1 && Math.min(Math.abs(b.right), Math.abs(b.ahead)) > 35).toList();
                    assertEquals(88, 2*mean(piers, b -> Math.abs(b.right)), 1 + block, where);
                    assertEquals(88, 2*mean(piers, b -> Math.abs(b.ahead)), 1 + block, where);
                    // Orange to the top of the main deck, whose walls are white, and seven equal bands from there.
                    for (Turned b : all) {
                        int high = b.y - SEA - 4;
                        double band = (high - .5 - 131)/((333 - 131)/7.0);
                        if (high <= 118) assertFalse(b.state.is(Blocks.WHITE_CONCRETE), where + ": " + b);
                        else if (high > 131 && (high < 218 || high > 230) && Math.abs(band - Math.rint(band)) > .05 && (b.state.is(Blocks.WHITE_CONCRETE) || b.state.is(Blocks.ORANGE_CONCRETE)))
                            assertEquals((int) band % 2 == 1, b.state.is(Blocks.WHITE_CONCRETE), where + ": " + b);
                    }
                    for (int i = 0; i < 4; i++) {
                        int x = i%2*2-1, z = i/2*2-1;
                        assertTrue(feet.stream().anyMatch(b -> b.right*x > 0 && b.ahead*z > 0), where + " has four legs");
                    }
                }
                case "pyramid-of-khufu" -> pyramid(all, 230.3, 230.3, 138.5, top, near, where);
                case "pyramid-of-khafre" -> {
                    pyramid(all.stream().filter(b -> !b.state.is(Blocks.SAND) && b.ahead > -109.5).toList(), 215.3, 215.3, 136.4, top, near, where);
                    List<Turned> casing = all.stream().filter(b -> b.state.is(Blocks.SMOOTH_QUARTZ)).toList();
                    assertTrue(casing.stream().allMatch(b -> b.y > SEA + 4 + 94), where);
                    assertTrue(all.stream().filter(b -> b.y > SEA + 4 + 105).allMatch(b -> b.state.is(Blocks.SMOOTH_QUARTZ)), where);
                }
                case "pyramid-of-menkaure" -> pyramid(all, 102.2, 104.6, 61, top, near, where);
                case "pyramid-g1a", "pyramid-g1b", "pyramid-g1c", "pyramid-g3a", "pyramid-g3b", "pyramid-g3c" -> {
                    double wide = mark.id().startsWith("pyramid-g1") ? mark.id().endsWith("a") ? 45 : 46 : mark.id().endsWith("a") ? 36 : mark.id().endsWith("b") ? 32 : 30;
                    assertEquals(wide, wide(all, Turned::right), 2*near, where);
                    assertEquals(wide, wide(all, Turned::ahead), 2*near, where);
                    // Lower than they were, which was 30 m and 21 to 23 m.
                    assertTrue(top >= 10 && top <= (mark.id().startsWith("pyramid-g1") ? 18 : 20), where + ": " + top);
                }
                default -> {
                    assertTrue(mark.id().startsWith("hollywood-sign-"), where);
                    assertEquals(16.7, top, 1, where);
                    List<Turned> letter = all.stream().filter(b -> b.state.is(Blocks.WHITE_CONCRETE)).toList();
                    assertEquals(13.7, letter.stream().mapToInt(Turned::y).max().orElseThrow() - letter.stream().mapToInt(Turned::y).min().orElseThrow() + 1, 1, where);
                    assertEquals(9, wide(letter, Turned::right) + block, 2.5 + block, where);
                    assertTrue(wide(letter, Turned::ahead) < 2 + 2*block, where);
                }
            }
        }
    }
    private static void pyramid(List<Turned> all, double wide, double deep, double high, int top, double near, String where) {
        assertEquals(high, top, 1, where);
        assertEquals(wide, wide(all, Turned::right), 2*near, where);
        assertEquals(deep, wide(all, Turned::ahead), 2*near, where);
        // Half as high it is half as wide, within a step.
        double half = wide(all.stream().filter(b -> b.y == SEA + 4 + (int) (high/2)).toList(), Turned::right);
        assertEquals(wide*.52, half, 4 + 2*near, where);
    }

    /** One block's column is asked for by itself, and a chunk at once. What lies outside the reach in the table is in neither, or only in one. */
    @Test void aBlockAndItsChunkAgreeOnWhereALandmarkIs() {
        for (Landmark mark : Landmark.ALL) {
            LandmarkModel model = mark.model().get();
            double furthest = 0;
            for (int c = 0; c < model.nx*model.nz; c++) if (!model.empty(c)) {
                double x = model.minX + (c%model.nx + .5)/LandmarkModel.FINE, z = model.minZ + (c/model.nx + .5)/LandmarkModel.FINE;
                furthest = Math.max(furthest, Math.hypot(Math.abs(x) + .25, Math.abs(z) + .25));
            }
            for (LandmarkModel.Line line : model.lines) furthest = Math.max(furthest, Math.max(Math.hypot(line.x0(), line.z0()), Math.hypot(line.x1(), line.z1())));
            assertTrue(furthest <= mark.reach(), mark.id() + " goes " + furthest + " m out, and is asked for to " + mark.reach());
            for (GlobeProjection grid : List.of(new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock()),
                    new MercatorGrid(1), GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1))) {
                double[] at = grid.toBlock(mark.latitude(), mark.longitude());
                if (grid.groundMetresPerBlock(at[0], at[1]) > Landmark.COARSEST_GROUND) continue;
                Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
                int reach = (int) (mark.reach()*1.5/grid.groundMetresPerBlock(at[0], at[1])) + 16, x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), found = 0;
                for (int cz = (z-reach)>>4; cz <= (z+reach)>>4; cz++) for (int cx = (x-reach)>>4; cx <= (x+reach)>>4; cx++) {
                    Landmarks.Stamp stamp = marks.stamp(cx*16, cz*16, 1, FLAT);
                    for (int i = 0; i < 256; i++) {
                        boolean there = stamp != null && stamp.cells[i] != null;
                        if (there) found++;
                        if (there != marks.fills(cx*16 + (i & 15), cz*16 + (i >> 4), FLAT)) fail(mark.id() + " in " + grid.id() + " at " + (cx*16 + (i & 15) - x) + ", " + (cz*16 + (i >> 4) - z) + ": the chunk has it is " + there);
                    }
                }
                assertTrue(found > 0, mark.id() + " in " + grid.id());
            }
        }
    }

    /** Nearer than the table says no tree takes root, close by or as the leaves of a far forest. Further out the forest is as it was. */
    @Test void noTreeStandsAgainstALandmark() throws Exception {
        for (Landmark mark : Landmark.ALL) assertTrue(mark.open() <= mark.reach(), mark.id());
        for (Landmark mark : List.of(CHRIST, named("stonehenge"))) try (Scene scene = new Scene(mark, (dx, dz) -> 30, WorldCoverSource.TREE_COVER)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int around = (int) (mark.open()/with.grid().groundMetresPerBlock(scene.x, scene.z)) + 1;
            int wooded = 0, open = 0;
            for (int dz = -100; dz <= 100; dz += 5) for (int dx = -100; dx <= 100; dx += 5) {
                int x = scene.x+dx, z = scene.z+dz, y = with.surfaceY(x, z);
                int kept = with.placementSurface(x, z, y, Integer.MIN_VALUE, 0).trees(), before = without.placementSurface(x, z, y, Integer.MIN_VALUE, 0).trees();
                double away = Math.hypot(dx, dz)*with.grid().groundMetresPerBlock(x, z);
                if (away < mark.open()-2) { assertEquals(0, kept, mark.id() + " " + dx + " " + dz); if (before > 0) open++; }
                // Where the Heel Stone itself is, nothing grows either.
                else if (away > mark.open()+2 && with.skyTopY(x, z) == y) { assertEquals(before, kept, mark.id() + " " + dx + " " + dz); if (before > 0) wooded++; }
            }
            assertTrue(open > 50 && wooded > 50, mark.id() + ": " + open + " places without trees now, " + wooded + " with");
            for (int level = 1; level <= 5; level++) for (boolean preview : new boolean[] {false, true}) {
                if (!preview && level < 3) continue;
                int voxel = 1 << level, leaves = 0;
                for (int z = scene.z-around; z <= scene.z+around; z += voxel) for (int x = scene.x-around; x <= scene.x+around; x += voxel) {
                    double dx = Math.floorDiv(x, voxel)*voxel + voxel*.5 - scene.x, dz = Math.floorDiv(z, voxel)*voxel + voxel*.5 - scene.z;
                    if (Math.hypot(dx, dz)*with.grid().groundMetresPerBlock(x, z) > mark.open()-2) continue;
                    Drawn now = Drawn.of(with, level, x, z, preview), then = Drawn.of(without, level, x, z, preview);
                    int cell = now.cell(x, z);
                    assertFalse(leafy(now, cell), mark.id() + " at level " + level + (preview ? ", quick" : "") + ": " + dx + " " + dz);
                    if (leafy(then, cell)) leaves++;
                }
                if (voxel*2 < mark.open()) assertTrue(leaves > 0, mark.id() + " at level " + level + (preview ? ", quick" : "") + " has no forest to begin with");
            }
        }
    }
    private static boolean leafy(Drawn drawn, int cell) { return drawn.at(cell, drawn.topRow(cell)).is(net.minecraft.tags.BlockTags.LEAVES) || drawn.at(cell, drawn.topRow(cell)).getBlock() instanceof net.minecraft.world.level.block.LeavesBlock; }

    /** From afar a statue is of its own colour up to its top, not of its shade, its trim or the rock under it. */
    @Test void farVoxelsHaveTheMainColourOfALandmark() throws Exception {
        for (Landmark mark : FIRST) for (int level = 1; level <= 6; level++) {
            int step = 1 << level, reach = mark == OPERA ? 120 : 24;
            MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
            Set<Block> allowed = mark == LIBERTY ? Set.of(Blocks.WAXED_OXIDIZED_COPPER, Blocks.GOLD_BLOCK) : mark == CHRIST ? Set.of(Blocks.SMOOTH_QUARTZ) : Set.of(Blocks.SMOOTH_QUARTZ, Blocks.WAXED_EXPOSED_COPPER);
            // Over the pedestal, or over the deck.
            int over = SEA + 4 + (mark == LIBERTY ? 48 : mark == CHRIST ? 9 : 14), seen = 0;
            for (int z = (int) at[1]-reach; z < at[1]+reach+step; z += step) for (int x = (int) at[0]-reach; x < at[0]+reach+step; x += step) {
                int width = 16*step;
                Landmarks.Stamp stamp = marks.distant(Math.floorDiv(x, width)*width, Math.floorDiv(z, width)*width, step, FLAT, FLAT);
                Landmarks.Column column = stamp == null ? null : stamp.cells[(Math.floorMod(z, width)/step)*16 + Math.floorMod(x, width)/step];
                if (column == null) continue;
                // Whole voxels over it, down from the top.
                for (int y = column.top; y-step+1 >= over && y >= column.low; y -= step) {
                    BlockState state = column.state(y, CitySampling.FAR);
                    if (state == null) continue;
                    seen++;
                    assertTrue(allowed.contains(state.getBlock()), mark.id() + " at level " + level + ", y " + y + ": " + state);
                }
                if (column.top == (mark == OPERA ? SEA+67 : SEA + 4 + (mark == LIBERTY ? 93 : 38))) {
                    seen++;
                    assertTrue(allowed.contains(column.state(column.top, CitySampling.FAR).getBlock()), mark.id() + " at level " + level + ", on top");
                }
            }
            assertTrue(seen > 0, mark.id() + " at level " + level);
        }
    }

    private static final CityEarthGenerator.Style STREETS = CityEarthGenerator.Style.STREETS_V4;

    /** What the map calls ruins: solid tombs in the desert, broken walls elsewhere, and an ordinary building in older styles and without landmarks. */
    @Test void ruinsAreLowAndHaveNoWindows() throws Exception {
        for (Landmark mark : List.of(named("pyramid-g3a"), CHRIST)) {
            boolean desert = mark != CHRIST;
            byte[] house = square(mark, 70, 12, 12, 0);
            try (Scene ruin = new Scene(mark, (dx, dz) -> 30, house, ruins(mark, 70)); Scene plain = new Scene(mark, (dx, dz) -> 30, house)) {
                for (var style : CityEarthGenerator.Style.values()) for (boolean landmarks : new boolean[] {false, true}) if (style != STREETS || !landmarks)
                    assertEquals(digests(plain.city(landmarks, style), plain.x+70, plain.z, 20, 80, 110, 4, 1), digests(ruin.city(landmarks, style), ruin.x+70, ruin.z, 20, 80, 110, 4, 1), style + ", landmarks " + landmarks);
                CityEarthGenerator city = ruin.city(true, STREETS);
                int stones = 0, bare = 0, high = 0;
                for (int dz = -11; dz <= 11; dz++) for (int dx = 59; dx <= 81; dx++) {
                    int x = ruin.x+dx, z = ruin.z+dz, ground = city.surfaceY(x, z), top = city.skyTopY(x, z);
                    high = Math.max(high, top-ground);
                    if (top > ground) stones++; else bare++;
                    for (int y = ground+1; y <= top; y++) {
                        BlockState state = cube(city, x, y, z);
                        assertTrue(desert ? state.is(Blocks.SANDSTONE) || state.is(Blocks.CUT_SANDSTONE) : state.is(Blocks.ANDESITE) || state.is(Blocks.COBBLESTONE), dx + " " + y + " " + dz + ": " + state);
                    }
                }
                assertTrue(high >= 3 && high <= 7, "" + high);
                if (desert) assertEquals(0, bare);
                else assertTrue(bare > 200 && stones > 30, stones + " of wall and " + bare + " of ground");
                assertTrue(plain.city(true, STREETS).skyTopY(plain.x+70, plain.z) >= plain.surface(STREETS, 70) + 5, "without the tag it is a house");
            }
        }
    }

    /** Broken walls and platforms go up and down with a hillside; a tomb is one block of stone, down to the lowest ground. */
    @Test void ruinsStandOnTheSlopeTheyAreOn() throws Exception {
        for (Landmark mark : List.of(named("pyramid-g3a"), CHRIST)) for (int half : new int[] {15, 30}) {
            boolean tomb = mark != CHRIST && half == 15;
            try (Scene scene = new Scene(mark, (dx, dz) -> 100 + dx*.3, square(mark, 70, half, 5, 0), ruins(mark, 70))) {
                CityEarthGenerator city = scene.city(true, STREETS);
                int west = 0, east = 0, bare = 0;
                for (int dz = -half; dz <= half; dz++) for (int dx = 70-half; dx <= 70+half; dx++) {
                    int x = scene.x+dx, z = scene.z+dz, ground = city.surfaceY(x, z), top = city.skyTopY(x, z);
                    if (top <= ground) { if (Math.abs(dz) < half-1 && Math.abs(dx-70) < half-1) bare++; continue; }
                    if (dx < 70) west++; else east++;
                    if (!tomb) assertTrue(top-ground <= 8, dx + " " + dz + ": " + (top-ground));
                    for (int y = ground+1; y <= top; y++) {
                        BlockState state = cube(city, x, y, z);
                        assertTrue(mark == CHRIST ? state.is(Blocks.ANDESITE) || state.is(Blocks.COBBLESTONE) : state.is(Blocks.SANDSTONE) || state.is(Blocks.CUT_SANDSTONE), dx + " " + y + " " + dz + ": " + state);
                    }
                }
                assertTrue(west > 30 && (tomb || east > 30), west + " blocks downhill, " + east + " uphill");
                if (half == 30) assertEquals(0, bare, "a platform is solid");
                else if (!tomb) assertTrue(bare > 400, "walls stand round open ground: " + bare);
            }
        }
    }

    /** A terrace round a court, as the Bayon's, is solid too, and nothing stands in the court. */
    @Test void aLargeRuinIsSolidRoundItsCourt() throws Exception {
        int[] court = outline(CHRIST, 70, 15), back = court.clone();
        for (int i = 0; i < 4; i++) { back[i*2] = court[6-i*2]; back[i*2+1] = court[7-i*2]; }
        try (Scene scene = new Scene(CHRIST, (dx, dz) -> 30, CityFixture.building(5, 0, new int[][] {outline(CHRIST, 70, 35), back}),
                ruins(CHRIST, 45))) {
            CityEarthGenerator city = scene.city(true, STREETS);
            for (int dz = -33; dz < 33; dz++) for (int dx = 37; dx < 103; dx++) {
                int in = Math.max(Math.abs(dz), Math.abs(dx-70)), up = city.skyTopY(scene.x+dx, scene.z+dz) - city.surfaceY(scene.x+dx, scene.z+dz);
                if (in > 17) assertTrue(up >= 2 && up <= 4, dx + " " + dz + ": " + up);
                else if (in < 13) assertEquals(0, up, dx + " " + dz);
            }
        }
    }

    /** Two outlines of one building count together, and only a ring inside another is a court. Far away all of it stands on the ground drawn there. */
    @Test void aRuinOfTwoPartsIsMeasuredWhole() throws Exception {
        try (Scene scene = new Scene(CHRIST, (dx, dz) -> 100 + dx*.3)) {
            CityEarthGenerator city = scene.city(true, STREETS);
            double x = scene.x + 100, z = scene.z;
            // The second lies in the angle of the first.
            double[] one = {x, z, x+60, z, x+60, z+20, x+20, z+20, x+20, z+60, x, z+60}, two = {x+24, z+24, x+60, z+24, x+60, z+60, x+24, z+60};
            CityBuilding both = ruin(city, one, two), hollow = ruin(city, new double[] {x, z, x+60, z, x+60, z+60, x, z+60}, two);
            for (double[] at : new double[][] {{10.5, 30.5}, {42.5, 42.5}}) {
                CityBuilding.Slice middle = both.column(x + at[0], z + at[1], 1);
                assertNotNull(middle, "a platform is solid");
                assertTrue(middle.roof() - middle.bottom() >= 6, "and not as low as one round a court");
            }
            assertNull(both.column(x + 22.5, z + 40.5, 1));
            assertNull(hollow.column(x + 42.5, z + 42.5, 1));
            assertEquals(4, hollow.height);
            int seen = 0;
            for (int voxel : new int[] {2, 4, 8}) for (double at = x + voxel*1.5 + .5; at < x + 58; at += voxel) {
                double px = Math.floor(at/voxel)*voxel + voxel/2 + .5, pz = Math.floor((z+8)/voxel)*voxel + voxel/2 + .5;
                CityBuilding.Slice far = both.sample(px, pz, voxel);
                assertNotNull(far);
                assertEquals(Math.max(city.drawnLand((int) Math.floor(px), (int) Math.floor(pz), voxel), city.water((int) Math.floor(px), (int) Math.floor(pz))), far.bottom());
                if (far.bottom() != city.land((int) Math.floor(px), (int) Math.floor(pz))) seen++;
            }
            assertTrue(seen > 0, "the ground drawn far away is not quite that close up");
        }
    }
    private static CityBuilding ruin(CityEarthGenerator city, double[]... rings) {
        return new CityBuilding(new io.earthplatform.geography.globe.CitySource.Building(7, List.of(rings), 5, 0, "", null, io.earthplatform.geography.globe.CityUse.RUINS), 1234L, city);
    }

    /** The belt of deserts holds Shanghai, Chengdu and Kyushu too, where it rains. */
    @Test void onlyDryPlacesAreDesert() throws Exception {
        try (Scene scene = new Scene(named("pyramid-g3a"), (dx, dz) -> 30)) {
            CityEarthGenerator city = scene.city(true, STREETS);
            double[][] places = {{29.9785, 31.1365, 1}, {25.72, 32.61, 1}, {31.23, 121.47, 0}, {30.66, 104.07, 0}, {32.8, 130.7, 0}};
            for (double[] p : places) {
                double[] at = scene.grid.toBlock(p[0], p[1]);
                assertEquals(p[2] == 1, city.dry((int) at[0], (int) at[1]), p[0] + " " + p[1]);
            }
        }
    }

    /** A point the map has for a ruin, some metres east of a landmark. */
    private static byte[] ruins(Landmark mark, double east) {
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        double px = ((at[0]+east)/grid.worldWidthBlocks() + .5)*16384, pz = (at[1]/grid.worldWidthBlocks() + .5)*16384;
        return CityFixture.layer("poi", 1, new String[] {"class", "castle", "subclass", "ruins"}, new int[] {(int) Math.round((px - Math.floor((at[0]/grid.worldWidthBlocks() + .5)*16384))*4096), (int) Math.round((pz - Math.floor(pz))*4096)});
    }

    /** Directions on the real compass, which do not come from the table. */
    @Test void theOthersFaceWhereTheyDoOnEarth() {
        for (GlobeProjection grid : List.of(new MercatorGrid(1), GlobeProjection.of(BteDymaxionProjection.PROJECTION_ID, 1))) {
            // From the middle of the row the topknot is to the southwest, and the ramp is on the side of the land, in the northwest.
            List<Spot> row = spots(grid, named("ahu-tongariki"));
            assertTrue(off(towards(row.stream().filter(s -> s.state.is(Blocks.RED_TERRACOTTA)).toList()), 214) < 4, grid.id());
            assertTrue(off(towards(row.stream().filter(s -> s.state.is(Blocks.ANDESITE)).toList()), 304) < 8, grid.id());
            // One leg nearly east, the next nearly south, as mapped.
            for (Spot foot : spots(grid, named("tokyo-tower"))) if (foot.y == SEA + 8 && foot.state.is(Blocks.ORANGE_CONCRETE))
                assertTrue(off(foot.bearing()*4 % 360, 78.5*4 % 360)/4 < 5, grid.id() + ": " + foot);
            // Khufu's old way in is east of the middle of the north side, the one people use lower down in the middle, and both are in the steps.
            List<Spot> khufu = spots(grid, named("pyramid-of-khufu")), ways = khufu.stream().filter(s -> s.state.is(Blocks.BROWN_TERRACOTTA)).toList();
            assertEquals(7.3, ways.stream().filter(s -> s.y > SEA + 4 + 12).mapToDouble(Spot::east).average().orElseThrow(), 1, grid.id());
            assertEquals(0, ways.stream().filter(s -> s.y < SEA + 4 + 12).mapToDouble(Spot::east).average().orElseThrow(), 1, grid.id());
            for (Spot way : ways) {
                assertTrue(way.north > 95, grid.id() + ": " + way);
                double face = khufu.stream().filter(s -> s.y == way.y && !s.state.is(Blocks.BROWN_TERRACOTTA) && Math.abs(s.east) < 20).mapToDouble(Spot::north).max().orElseThrow();
                assertTrue(way.north < face + 1, grid.id() + ": " + way + " is outside " + face);
            }
            // The heads look southeast, from in front of their ridge.
            assertTrue(off(towards(spots(grid, named("mount-rushmore")).stream().filter(s -> s.state.is(Blocks.SMOOTH_STONE) && s.y > SEA + 4 - 24).toList()), 87) < 15, grid.id());
            for (Landmark letter : Landmark.ALL) if (letter.id().startsWith("hollywood-sign-")) {
                List<Spot> white = spots(grid, letter).stream().filter(s -> s.state.is(Blocks.WHITE_CONCRETE)).toList();
                double wide = white.stream().mapToDouble(Spot::east).max().orElseThrow() - white.stream().mapToDouble(Spot::east).min().orElseThrow();
                double deep = white.stream().mapToDouble(Spot::north).max().orElseThrow() - white.stream().mapToDouble(Spot::north).min().orElseThrow();
                assertTrue(wide > 5.5 && deep < 4.5 && wide > 1.5*deep, letter.id() + " in " + grid.id() + ": " + wide + " by " + deep);
            }
        }
    }
    private static double towards(List<Spot> spots) {
        return new Spot(spots.stream().mapToDouble(Spot::east).average().orElseThrow(), spots.stream().mapToDouble(Spot::north).average().orElseThrow(), 0, null).bearing();
    }

    /** The nine letters spell it, from the west to the east, each on its own piece of ground. */
    @Test void theSignFollowsItsSlope() throws Exception {
        List<Landmark> sign = Landmark.ALL.stream().filter(mark -> mark.id().startsWith("hollywood-sign-")).toList();
        assertEquals(9, sign.size());
        try (Scene scene = new Scene(sign.get(4), (dx, dz) -> 300 + dx*.2 - dz*.5)) {
            CityEarthGenerator city = scene.city(true);
            double before = -1e9;
            Set<Integer> feet = new HashSet<>();
            for (Landmark letter : sign) {
                assertTrue(letter.longitude() > before);
                before = letter.longitude();
                double[] at = scene.grid.toBlock(letter.latitude(), letter.longitude());
                int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), ground = city.surfaceY(x, z), top = Integer.MIN_VALUE;
                feet.add(ground);
                Landmarks alone = new Landmarks(scene.grid, SEA, List.of(letter));
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    Landmarks.Stamp stamp = alone.stamp((x & ~15) + i*16, (z & ~15) + j*16, 1, (bx, bz) -> city.surfaceY(bx, bz));
                    if (stamp == null) continue;
                    top = Math.max(top, top(stamp));
                    // Posts reach the ground, wherever it is.
                    for (int c = 0; c < 256; c++) if (stamp.cells[c] != null && stamp.cells[c].grounded)
                        for (int y = city.surfaceY(stamp.x(c), stamp.z(c)); y <= stamp.cells[c].low; y++) assertFalse(cube(city, stamp.x(c), y, stamp.z(c)).isAir(), letter.id());
                }
                assertEquals(ground + 17, top, 1, letter.id());
            }
            assertTrue(feet.size() > 4, "not one level for all: " + feet);
        }
    }

    /** How coarse the voxels get in which one is still to be seen, on ground as flat as theirs. */
    @Test void theOthersAreAsHighAtEveryLevelThatShowsThem() throws Exception {
        for (var entry : Map.of("stonehenge", 3, "ahu-tongariki", 3, "hollywood-sign-6", 4, "tokyo-tower", 6, "pyramid-of-khufu", 6, "pyramid-of-khafre", 6, "pyramid-of-menkaure", 5).entrySet()) {
            Landmark mark = named(entry.getKey());
            try (Scene scene = new Scene(mark, (dx, dz) -> 5)) {
                CityEarthGenerator city = scene.city(true);
                int ground = city.surfaceY(scene.x, scene.z), high = Integer.MIN_VALUE, reach = 48;
                for (int z = scene.z-reach; z <= scene.z+reach; z++) for (int x = scene.x-reach; x <= scene.x+reach; x++) high = Math.max(high, city.skyTopY(x, z));
                assertEquals(ground + mark.model().get().top, high, 1, mark.id());
                for (int level = 0; level <= entry.getValue(); level++) for (boolean preview : new boolean[] {false, true}) {
                    double top = Double.NEGATIVE_INFINITY;
                    int voxel = 1 << level;
                    for (int z = scene.z-reach; z <= scene.z+reach+voxel*16; z += voxel*16) for (int x = scene.x-reach; x <= scene.x+reach+voxel*16; x += voxel*16) {
                        Drawn drawn = Drawn.of(city, level, x, z, preview);
                        for (int cell = 0; cell < 256; cell++) top = Math.max(top, drawn.top(cell));
                    }
                    // The last of a narrow tip can be too little of a voxel, and more so that of a pyramid.
                    assertEquals(high+1, top, level == 0 ? .01 : mark.id().startsWith("pyramid-") ? Math.max(2.01, .45*voxel) : 2.01, mark.id() + " at level " + level + (preview ? ", quick" : ""));
                }
            }
        }
    }

    /** Where one voxel is as wide as the whole tower, it still has the colours of its paint, not those of its decks and lifts. */
    @Test void tokyoTowerIsOrangeAndWhiteFromFarAway() {
        Landmark mark = named("tokyo-tower");
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
        for (int step : new int[] {32, 64}) {
            int width = 16*step, x = Math.floorDiv((int) Math.floor(at[0]), width)*width, z = Math.floorDiv((int) Math.floor(at[1]), width)*width;
            Landmarks.Column tall = null;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                Landmarks.Stamp stamp = marks.distant(x + i*width, z + j*width, step, FLAT, FLAT);
                if (stamp != null) for (Landmarks.Column column : stamp.cells) if (column != null && (tall == null || column.top > tall.top)) tall = column;
            }
            int orange = 0, white = 0;
            for (int y = SEA + 4 + step; y <= tall.top; y++) {
                BlockState state = tall.state(y, CitySampling.FAR);
                if (state.is(Blocks.ORANGE_CONCRETE)) orange++;
                else if (state.is(Blocks.WHITE_CONCRETE)) white++;
                else if (y > SEA + 4 + 2*step) fail(step + " m voxels show " + state + " at " + (y-SEA-4));
            }
            assertTrue(orange > white, step + " m voxels: " + orange + " m of orange and " + white + " m of white");
            if (step == 32) assertTrue(white > 0, step + " m voxels show no white at all");
        }
    }

    /** The heads stand out of a cliff that goes on behind them, over them and beside them. */
    @Test void aCliffKeepsWhatIsHigherThanItsHeads() throws Exception {
        Landmark mark = named("mount-rushmore");
        double sin = Math.sin(Math.toRadians(mark.bearing())), cos = Math.cos(Math.toRadians(mark.bearing()));
        // Up behind, and down in front, nearly as steep as the real one.
        try (Scene scene = new Scene(mark, (dx, dz) -> 300 - Math.max(-20, dx*sin - dz*cos)*1.5)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int heads = 0;
            for (int z = scene.z-60; z <= scene.z+60; z += 3) for (int x = scene.x-60; x <= scene.x+60; x += 3) {
                int ground = without.surfaceY(x, z);
                assertFalse(cube(with, x, ground, z).isAir(), "nothing is dug away");
                assertFalse(cube(with, x, ground-3, z).isAir(), "nor hollowed out");
                if (with.skyTopY(x, z) > ground+3) heads++;
            }
            assertTrue(heads > 40, heads + " columns stand out");
        }
    }

    /** The elevation data has a part of Khafre's pyramid beside where it is: that goes, and the others leave their ground alone. */
    @Test void onlyKhafresPyramidLevelsItsGround() throws Exception {
        for (String id : List.of("pyramid-of-khafre", "pyramid-of-khufu")) {
            Landmark mark = named(id);
            int south = id.endsWith("khafre") ? 125 : 130;
            try (Scene scene = new Scene(mark, (dx, dz) -> 60 + Math.max(0, 25 - Math.hypot(dx+40, dz-south)*.8))) {
                CityEarthGenerator city = scene.city(true);
                int x = scene.x-40, z = scene.z+south, bump = city.surfaceY(x, z);
                assertTrue(bump > SEA + 78, "the bump is there: " + bump);
                assertEquals(id.endsWith("khafre"), cube(city, x, bump, z).isAir(), id);
                assertEquals(id.endsWith("khafre"), cube(city, x, SEA + 70, z).isAir(), id);
                assertFalse(cube(city, x, SEA + 58, z).isAir(), id);
            }
        }
    }

    @Test void theMapsOwnShapesOfTheOthersMakeWayAndTheirNeighboursStay() throws Exception {
        // A tower the map stops at 130 m, and a house beside it; a box for a pyramid, and a queen's beside it. To the west, where the map tile goes on.
        for (var one : Map.of("tokyo-tower", -90, "pyramid-of-menkaure", -90, "pyramid-of-khufu", -150).entrySet()) {
            Landmark mark = named(one.getKey());
            int half = mark.id().startsWith("tokyo") ? 13 : mark.id().endsWith("khufu") ? 112 : 50, high = mark.id().startsWith("tokyo") ? 130 : mark.id().endsWith("khufu") ? 139 : 66;
            byte[] beside = square(mark, one.getValue(), 15, 20, 0);
            try (Scene bare = new Scene(mark, (dx, dz) -> 5, beside); Scene mapped = new Scene(mark, (dx, dz) -> 5, beside, square(mark, half, high, 0))) {
                int x = bare.x + one.getValue(), z = bare.z;
                assertTrue(bare.city(true).skyTopY(x, z) > bare.city(true).surfaceY(x, z) + 15, mark.id() + ": its neighbour stays");
                CityEarthGenerator a = bare.city(true), b = mapped.city(true);
                assertTrue(mapped.city(false).skyTopY(bare.x+half/2, z) > a.surfaceY(x, z) + high*.7, "the fixture has a block there: " + mark.id() + " " + mapped.city(false).skyTopY(bare.x+half/2, z));
                for (int j = -120; j <= 120; j += 4) for (int i = -120; i <= 120; i += 4) assertEquals(a.skyTopY(bare.x+i, z+j), b.skyTopY(bare.x+i, z+j), mark.id());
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
            if (FIRST.contains(mark)) assertEquals(fine, marks.fills(x, z, FLAT), mark.id());
            boolean any = false;
            int reach = (int) mark.reach();
            for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) any |= marks.fills(x+i, z+j, FLAT);
            assertEquals(fine, any, mark.id());
        }
    }

    /** Real ground from tiles, the map's own buildings from tiles, and a landmark or none in it. */
    private final class Scene implements AutoCloseable {
        final Landmark mark;
        final EarthShorelineTest.SyntheticWorld land;
        final MercatorGrid grid;
        final Path map;
        final int x, z;

        Scene(Landmark mark, DoubleBinaryOperator elevation, byte[]... layers) throws Exception { this(mark, elevation, WorldCoverSource.GRASSLAND, layers); }
        Scene(Landmark mark, DoubleBinaryOperator elevation, int cover, byte[]... layers) throws Exception {
            this.mark = mark;
            land = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, mark.latitude(), mark.longitude(), elevation, (dx, dz) -> cover);
            grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            x = (int) Math.floor(at[0]);
            z = (int) Math.floor(at[1]);
            map = Files.createTempDirectory(save, "map");
            int tx = tile(at[0]), tz = tile(at[1]);
            for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++) CityFixture.write(map, tx+i, tz+j, i == 0 && j == 0 ? CityFixture.join(layers) : new byte[0]);
        }
        private int tile(double block) { return (int) Math.floor((block/grid.worldWidthBlocks() + .5)*16384); }
        int surface(CityEarthGenerator.Style style, int dx) { return city(true, style).surfaceY(x+dx, z); }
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
        return CityFixture.building(height, base, new int[][] {outline(mark, east, metres)});
    }
    private static int[] outline(Landmark mark, double east, double metres) {
        MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        int[] out = new int[8];
        for (int i = 0; i < 4; i++) {
            double px = ((at[0] + east + (i == 0 || i == 3 ? -metres : metres))/grid.worldWidthBlocks() + .5)*16384;
            double pz = ((at[1] + (i < 2 ? -metres : metres))/grid.worldWidthBlocks() + .5)*16384;
            out[i*2] = (int) Math.round((px - Math.floor((at[0]/grid.worldWidthBlocks() + .5)*16384))*4096);
            out[i*2+1] = (int) Math.round((pz - Math.floor((at[1]/grid.worldWidthBlocks() + .5)*16384))*4096);
        }
        return out;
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
        for (Landmark mark : FIRST) try (Scene scene = mark == LIBERTY ? liberty() : new Scene(mark, (dx, dz) -> 5)) {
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
            // The low ones are not drawn in voxels this large.
            assertTrue(beside > 0 || REST.contains(mark) && mark.model().get().top < step, "something is beside it");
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
            Landmark mark = new Landmark(real.id(), real.latitude(), real.longitude(), real.bearing(), real.footing(), real == OPERA ? 155 : real.reach(), real.open(), real.model(), real.claim());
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
                Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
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
                assertTrue(!cells.isEmpty() || REST.contains(mark) && step > 8, mark.id() + " in voxels of " + step);
                int left = open.values().stream().mapToInt(Set::size).sum();
                assertEquals(0, left, mark.id() + " in voxels of " + step + " at " + metresPerBlock);
            }
    }
    /** From the finest to the coarsest ground that has landmarks, with homes at some latitudes among them. */
    private static double[] scales(Landmark mark) {
        // Solid ones have no thin parts to come apart, and take long.
        if (mark.id().startsWith("pyramid-")) return new double[] {EarthSettings.at(mark.latitude(), 0).metresPerBlock(), 1.9, 2.49/Math.cos(Math.toRadians(mark.latitude()))};
        double metre = 1/Math.cos(Math.toRadians(mark.latitude()));
        return DoubleStream.concat(DoubleStream.of(1, 1.9, EarthSettings.at(mark.latitude(), 0).metresPerBlock(), EarthSettings.at(60, 0).metresPerBlock(), EarthSettings.at(64, 0).metresPerBlock()),
                DoubleStream.of(.8, 1.2, 1.4, 1.6, 1.8, 2, 2.1, 2.2, 2.3, 2.4, 2.49).map(m -> m*metre)).filter(m -> m/metre <= Landmark.COARSEST_GROUND).toArray();
    }
    private static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }
}
