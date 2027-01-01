package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.MemoryPressureTestBridge;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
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
import java.util.function.UnaryOperator;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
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
                    // Its height 0 is level with the ground at its place. The heads are lower, and the rock they are cut from goes on over them.
                    List<Turned> faces = all.stream().filter(b -> b.state.is(Blocks.POLISHED_DIORITE) && b.y > SEA + 4 - 24).toList();
                    assertEquals(-8, faces.stream().mapToInt(Turned::y).max().orElseThrow() - SEA - 4, 2, where);
                    assertTrue(top > 0 && top < 6, where + ": " + top);
                    assertEquals(44 + 12, wide(faces, Turned::right), 4, where);
                    // None of the carved part is higher than the rock right behind it, and none hangs out over nothing.
                    Map<Long, Turned> tops = new HashMap<>();
                    for (Turned b : all) tops.merge(key((int) Math.round(b.right), (int) Math.round(b.ahead)), b, (p, q) -> p.y > q.y ? p : q);
                    for (int right = -36; right <= 14; right += 5) {
                        int head = Integer.MIN_VALUE, behind = Integer.MIN_VALUE;
                        for (int ahead = -10; ahead < 40; ahead++) {
                            Turned b = tops.get(key(right, ahead));
                            if (b == null) continue;
                            // Smooth stone is in both.
                            if (b.state.is(Blocks.POLISHED_DIORITE) || b.state.is(Blocks.POLISHED_ANDESITE)) head = Math.max(head, b.y);
                            else if (ahead < 22) behind = Math.max(behind, b.y);
                        }
                        assertTrue(behind > head, where + ", " + right + " to the right: the head is at " + head + ", the rock at " + behind);
                    }
                }
                case "great-sphinx" -> {
                    assertEquals(20, top, 1, where);
                    // 73 m from its rump to its toes, which are just west of its place, 19 m wide, and square to the compass.
                    List<Turned> stone = all.stream().filter(b -> b.y > SEA + 4 && b.right < 0 && Math.abs(b.ahead) < 12).toList();
                    assertEquals(73.5, wide(stone, Turned::right) + block, 2.5 + block, where);
                    assertEquals(19, wide(stone, Turned::ahead) + block, 2.5 + block, where);
                    // It looks east: the head is over the front, and its eyes are on that side of it.
                    List<Turned> head = stone.stream().filter(b -> b.y > SEA + 4 + 15).toList(), eyes = head.stream().filter(b -> b.state.is(Blocks.OAK_PLANKS)).toList();
                    assertEquals(-30, mean(head, Turned::right), 2 + near, where);
                    assertTrue(!eyes.isEmpty() && mean(eyes, Turned::right) > mean(head, Turned::right) + 2, where);
                    assertEquals(0, mean(eyes, Turned::ahead), near, where);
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
                    List<Turned> letter = all.stream().filter(b -> b.state.is(Blocks.SNOW_BLOCK)).toList();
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
                else if (away > mark.open()*(1 + Landmarks.WANDER) + 2 && with.skyTopY(x, z) == y) { assertEquals(before, kept, mark.id() + " " + dx + " " + dz); if (before > 0) wooded++; }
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

    /** Grounds that are looked after have short turf and no wild plants, with their trees on it, and end at water in gray stone. Past them all is as it was. */
    @Test void theGroundsOfALandmarkAreMown() throws Exception {
        for (Landmark mark : List.of(LIBERTY, named("stonehenge"))) try (Scene scene = new Scene(mark, (dx, dz) -> 30, WorldCoverSource.GRASSLAND)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int step = (int) mark.kept()/25, mown = 0, wild = 0, plants = 0;
            for (int dz = -step*40; dz <= step*40; dz += step) for (int dx = -step*40; dx <= step*40; dx += step) {
                int x = scene.x+dx, z = scene.z+dz, y = without.surfaceY(x, z);
                double away = Math.hypot(dx, dz)*with.grid().groundMetresPerBlock(x, z);
                if (Math.abs(away - mark.kept()) < 2) continue;
                boolean kept = away < mark.kept();
                Surface now = with.placementSurface(x, z, y, Integer.MIN_VALUE, 0), then = without.placementSurface(x, z, y, Integer.MIN_VALUE, 0);
                String where = mark.id() + " " + dx + " " + dz;
                assertEquals(kept, with.walled(x, z), where);
                assertFalse(without.walled(x, z), where);
                assertEquals(kept ? 0 : then.grass(), now.grass(), where);
                if (kept) assertTrue(now.flowers() <= 0, where); else assertEquals(then.flowers(), now.flowers(), where);
                if (kept) assertFalse(with.pumpkins(x, z), where);
                else assertEquals(without.pumpkins(x, z), with.pumpkins(x, z), where);
                assertSame(then.top(), now.top(), where);
                if (away > mark.open()*(1 + Landmarks.WANDER) + 2) assertEquals(then.trees(), now.trees(), where);
                if (then.grass() > 0) { if (kept) mown++; else wild++; }
                if (kept && with.skyTopY(x, z) == y && !cube(without, x, y+1, z).isAir()) {
                    plants++;
                    assertTrue(now.trees() > 0 || cube(with, x, y+1, z).isAir(), where);
                }
            }
            assertTrue(mown > 200 && wild > 200 && plants > 50, mark.id() + ": " + mown + " mown, " + wild + " wild, " + plants + " plants gone");
        }
        // All of the island, and nothing of the shore across from it.
        MercatorGrid grid = home(LIBERTY);
        Landmarks marks = new Landmarks(grid, SEA);
        for (double[] at : new double[][] {{40.6909, -74.0470, 1}, {40.68835, -74.04395, 1}, {40.6933, -74.0505, 0}, {40.6995, -74.0395, 0}}) {
            double[] p = grid.toBlock(at[0], at[1]);
            assertEquals(at[2] == 1, marks.grounds((int) p[0], (int) p[1]), at[0] + " " + at[1]);
        }
    }

    /** Woods have mushrooms in their shade, also where no grass grows. A lawn has none, and keeps its trees. */
    @Test void noMushroomsGrowOnALawn() throws Exception {
        try (Scene scene = new Scene(LIBERTY, (dx, dz) -> 30, WorldCoverSource.TREE_COVER)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int then = 0, trees = 0;
            // Away from the statue, where nothing but the lawn can keep them from growing.
            for (int cz = (scene.z >> 4) - 12; cz <= (scene.z >> 4) + 12; cz++) for (int cx = (scene.x >> 4) + 8; cx <= (scene.x >> 4) + 13; cx++) {
                int x = (cx << 4) + 8, z = (cz << 4) + 8, y = without.surfaceY(x, z);
                if (Math.hypot(x-scene.x, z-scene.z)*with.grid().groundMetresPerBlock(x, z) > LIBERTY.kept() - 20) continue;
                if (with.placementSurface(x, z, y, Integer.MIN_VALUE, 0).trees() > 0) trees++;
                for (int cy = y >> 4; cy <= (y >> 4) + 1; cy++) {
                    assertEquals(0, mushrooms(with.generateZoom(cx, cy, cz)), cx + " " + cy + " " + cz);
                    then += mushrooms(without.generateZoom(cx, cy, cz));
                }
            }
            assertTrue(then > 20 && trees > 50, then + " mushrooms without it, trees in " + trees + " chunks with it");
        }
    }
    private static int mushrooms(LevelChunkSection section) {
        int out = 0;
        for (int i = 0; i < 4096; i++) { BlockState state = section.getBlockState(i & 15, i >> 8, i >> 4 & 15); if (state.is(Blocks.RED_MUSHROOM) || state.is(Blocks.BROWN_MUSHROOM)) out++; }
        return out;
    }

    /** Grass round the moai as far as one can see, though they themselves are asked for no further than 90 m; and no bamboo at the foot of a tower. */
    @Test void aClearingCanGoOnPastTheLandmark() throws Exception {
        for (String id : List.of("ahu-tongariki", "tokyo-tower")) {
            Landmark mark = named(id);
            try (Scene scene = new Scene(mark, (dx, dz) -> 30, WorldCoverSource.TREE_COVER)) {
                CityEarthGenerator with = scene.city(true), without = scene.city(false);
                int wooded = 0, beyond = 0, step = (int) mark.open()/8;
                for (int dz = -step*13; dz <= step*13; dz += step) for (int dx = -step*13; dx <= step*13; dx += step) {
                    int x = scene.x+dx, z = scene.z+dz, y = with.surfaceY(x, z);
                    var now = with.placementSurface(x, z, y, Integer.MIN_VALUE, 0);
                    var then = without.placementSurface(x, z, y, Integer.MIN_VALUE, 0);
                    double away = Math.hypot(dx, dz)*with.grid().groundMetresPerBlock(x, z);
                    if (away < mark.open()-2) {
                        assertEquals(0, now.trees(), id + " " + dx + " " + dz);
                        assertFalse(now.biome().is(net.minecraft.world.level.biome.Biomes.BAMBOO_JUNGLE), id + " " + dx + " " + dz);
                        if (then.trees() > 0 && away > mark.reach()) wooded++;
                    } else if (away > mark.open()*(1 + Landmarks.WANDER) + 2) {
                        assertEquals(then.trees(), now.trees(), id + " " + dx + " " + dz);
                        assertEquals(then.biome(), now.biome(), id + " " + dx + " " + dz);
                        if (now.trees() > 0) beyond++;
                    }
                }
                if (mark.open() > mark.reach()) assertTrue(wooded > 20, id + ": " + wooded);
                assertTrue(beyond > 20, id + ": " + beyond);
                // From afar too, in a column that has nothing of the landmark itself.
                if (mark.open() > 300) for (int level = 3; level <= 4; level++) {
                    int x = scene.x + 260, z = scene.z + 130;
                    Drawn now = Drawn.of(with, level, x, z, false), then = Drawn.of(without, level, x, z, false);
                    assertFalse(leafy(now, now.cell(x, z)), id + " at level " + level);
                    int leaves = 0;
                    for (int cell = 0; cell < 256; cell++) if (leafy(then, cell)) leaves++;
                    assertTrue(leaves > 0, id + " at level " + level + " has no forest to begin with");
                }
            }
        }
    }
    /** Bamboo is not a tree but a plant of its biome, so it has to go too, also where no tree grows with it, and with the podzol it stands on. */
    @Test void bambooIsClearedAtEveryLevel() throws Exception {
        var bamboo = EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.BAMBOO_JUNGLE);
        Landmark mark = named("ahu-tongariki");
        for (int trees : new int[] {0, 25}) try (Scene scene = new Scene(mark, (dx, dz) -> 30)) {
            UnaryOperator<Surface> grown = s -> new Surface(bamboo, Blocks.PODZOL.defaultBlockState(), Blocks.DIRT.defaultBlockState(), trees, 0, 0, 160, 170, true);
            CityEarthGenerator with = scene.city(true, grown), without = scene.city(false, grown);
            // In the clearing, but further out than the landmark is asked for itself, and then beyond it.
            for (int away : new int[] {290, 700}) {
                boolean clear = away < mark.open();
                int x = scene.x + away*8/9, z = scene.z + away*4/9, y = with.surfaceY(x, z);
                Surface near = with.placementSurface(x, z, y, Integer.MIN_VALUE, 0), before = without.placementSurface(x, z, y, Integer.MIN_VALUE, 0);
                assertTrue(before.biome().is(net.minecraft.world.level.biome.Biomes.BAMBOO_JUNGLE) && before.top().is(Blocks.PODZOL) && before.trees() == trees);
                if (!clear) assertEquals(before, near);
                else assertTrue(near.trees() == 0 && near.top().is(Blocks.GRASS_BLOCK) && near.biome().is(net.minecraft.world.level.biome.Biomes.SPARSE_JUNGLE), near.toString());
                for (int level = 0; level <= 5; level++) for (boolean preview : new boolean[] {false, true}) {
                    String where = trees + " trees, " + away + " m away at level " + level + (preview ? ", quick" : "");
                    Drawn drawn = Drawn.of(with, level, x, z, preview), then = Drawn.of(without, level, x, z, preview);
                    int cell = drawn.cell(x, z);
                    assertTrue(then.biome(cell).is(net.minecraft.world.level.biome.Biomes.BAMBOO_JUNGLE), where);
                    if (!clear) {
                        // The rest of a coarse column can reach into the clearing.
                        assertEquals(then.biome(cell), drawn.biome(cell), where);
                        assertSame(then.at(cell, then.topRow(cell)), drawn.at(cell, drawn.topRow(cell)), where);
                        continue;
                    }
                    assertTrue(drawn.biome(cell).is(net.minecraft.world.level.biome.Biomes.SPARSE_JUNGLE), where + ": " + drawn.biome(cell));
                    assertTrue(drawn.at(cell, drawn.topRow(cell)).is(Blocks.GRASS_BLOCK), where + ": " + drawn.at(cell, drawn.topRow(cell)));
                }
            }
        }
    }

    /** A clearing is no circle, and has the same edge for a block and for a voxel of any size, also round one whose place is found on the ground. */
    @Test void theEdgeOfAClearingWandersTheSameNearAndFar() {
        for (Landmark mark : List.of(LIBERTY, CHRIST, named("stonehenge"), named("mount-rushmore"), named("ahu-tongariki"), named("tokyo-tower"))) {
            MercatorGrid grid = home(mark);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            // The summit is 70 blocks off.
            int px = (int) Math.floor(at[0]) + (mark == CHRIST ? 70 : 0), pz = (int) Math.floor(at[1]);
            Landmarks.Ground land = (x, z) -> SEA + 200 - (int) (Math.hypot(x-px, z-pz)*.4);
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
            double metre = grid.groundMetresPerBlock(at[0], at[1]), least = 99, most = 0, sum = 0;
            for (int turn = 0; turn < 360; turn += 2) {
                double away = 0;
                while (marks.open(px + (int) Math.round(Math.cos(Math.toRadians(turn))*away), pz + (int) Math.round(Math.sin(Math.toRadians(turn))*away), land)) away += .5;
                double out = away*metre/mark.open();
                least = Math.min(least, out);
                most = Math.max(most, out);
                sum += out/180;
            }
            double blur = 2/mark.open();
            assertTrue(least > 1-blur && most < 1 + Landmarks.WANDER + blur, mark.id() + ": from " + least + " to " + most);
            assertTrue(most-least > .1 && sum > 1.08 && sum < 1.22, mark.id() + ": from " + least + " to " + most + ", mostly " + sum);
            int reach = (int) (mark.open()*1.4/metre), by = Math.max(1, reach/90), edge = 0;
            for (int step : new int[] {2, 8, 32}) {
                Map<Long, Landmarks.Stamp> stamps = new HashMap<>();
                for (int z = pz-reach; z <= pz+reach; z += by) for (int x = px-reach; x <= px+reach; x += by) {
                    Landmarks.Stamp stamp = stamps.computeIfAbsent(key(Math.floorDiv(x, 16*step), Math.floorDiv(z, 16*step)),
                            k -> marks.distant((int) (k >> 32)*16*step, (int) (long) k*16*step, step, land, land));
                    boolean open = marks.open(x, z, land);
                    assertEquals(open, stamp != null && stamp.open(x, z), mark.id() + " in voxels of " + step + " at " + (x-px) + " " + (z-pz));
                    if (open != marks.open(x+1, z, land)) edge++;
                }
            }
            assertTrue(edge > 20);
        }
    }

    /**
     * The game's own thread can ask for a place before any worker does, and may not wait for downloads. What it gets is kept, so it is the same,
     * or, where nobody knows yet where a landmark stands, only for itself and until then.
     */
    @Test void aClearingIsTheSameWhoeverAsksFirst() throws Exception {
        for (Landmark mark : List.of(named("stonehenge"), CHRIST)) try (Scene scene = new Scene(mark, (dx, dz) -> 30, WorldCoverSource.TREE_COVER); var workers = Executors.newFixedThreadPool(4)) {
            CityEarthGenerator tickFirst = scene.city(true), workersFirst = scene.city(true);
            tickedHere(tickFirst);
            tickedHere(workersFirst);
            int reach = (int) mark.open() + 16, early = 0;
            for (int cz = (scene.z-reach)>>4; cz <= (scene.z+reach)>>4; cz++) for (int cx = (scene.x-reach)>>4; cx <= (scene.x+reach)>>4; cx++) tickFirst.lowestGround(cx, cz);
            for (int dz = -reach; dz <= reach; dz += 5) for (int dx = -reach; dx <= reach; dx += 5) if (Math.hypot(dx, dz) < mark.open()*.9 && tickFirst.wooded(scene.x+dx, scene.z+dz)) early++;
            // On a summit nobody has looked for yet the tick has to do with the forest.
            assertTrue(mark == CHRIST ? early > 20 : early == 0, mark.id() + ": " + early);
            Map<String, String> one = clearing(tickFirst, scene, reach, workers), two = clearing(workersFirst, scene, reach, workers);
            assertEquals(two, one, mark.id());
            assertTrue(two.containsValue("0") && two.containsValue("forest"), "there is a clearing in a forest");
            // From now on the tick has what the others have.
            for (CityEarthGenerator city : List.of(tickFirst, workersFirst)) {
                for (int cz = (scene.z-reach)>>4; cz <= (scene.z+reach)>>4; cz++) for (int cx = (scene.x-reach)>>4; cx <= (scene.x+reach)>>4; cx++) city.lowestGround(cx, cz);
                for (int dz = -reach; dz <= reach; dz += 5) for (int dx = -reach; dx <= reach; dx += 5) {
                    int x = scene.x+dx, z = scene.z+dz;
                    assertEquals(two.get("trees " + dx + " " + dz), city.placementSurface(x, z, city.surfaceY(x, z), Integer.MIN_VALUE, 0).trees() > 0 ? "forest" : "0", mark.id() + " " + dx + " " + dz);
                    if (Math.hypot(dx, dz)*scene.grid.groundMetresPerBlock(x, z) < mark.open()-2) assertFalse(city.wooded(x, z), mark.id() + " " + dx + " " + dz);
                }
            }
        }
    }
    /** What workers make there: the blocks with the trees, and where these root. */
    private static Map<String, String> clearing(CityEarthGenerator city, Scene scene, int reach, java.util.concurrent.ExecutorService workers) throws Exception {
        Map<String, String> out = Collections.synchronizedMap(new TreeMap<>());
        List<Future<?>> all = new ArrayList<>();
        int ground = city.surfaceY(scene.x, scene.z) >> 4;
        for (int cz = (scene.z-reach)>>4; cz <= (scene.z+reach)>>4; cz++) for (int cx = (scene.x-reach)>>4; cx <= (scene.x+reach)>>4; cx++) for (int cy = ground; cy <= ground+1; cy++) {
            int px = cx, py = cy, pz = cz;
            all.add(workers.submit(() -> out.put("cube " + px + " " + py + " " + pz, blocks(List.of(city.generate(px, py, pz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()))))));
        }
        for (int dz = -reach; dz <= reach; dz += 5) for (int dx = -reach; dx <= reach; dx += 5) {
            int x = scene.x+dx, z = scene.z+dz;
            String where = "trees " + dx + " " + dz;
            all.add(workers.submit(() -> out.put(where, city.placementSurface(x, z, city.surfaceY(x, z), Integer.MIN_VALUE, 0).trees() > 0 ? "forest" : "0")));
        }
        for (Future<?> one : all) one.get();
        return out;
    }
    /** Takes this thread for the one that ticks a generator's world. */
    private static void tickedHere(CityEarthGenerator city) throws Exception {
        var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Object server = ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(net.minecraft.gametest.framework.GameTestServer.class);
        var thread = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
        thread.setAccessible(true);
        thread.set(server, Thread.currentThread());
        var field = CityEarthGenerator.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(city, server);
    }

    /** The shapes of landmarks can be worked out again, so they go when memory runs short, and come back the same. */
    @Test void theirShapesMakeRoomWhenMemoryIsShort() throws Exception {
        MemoryPressureTestBridge.reset();
        try (Scene scene = liberty()) {
            CityEarthGenerator city = scene.city(true);
            var field = CityEarthGenerator.class.getDeclaredField("landmarks");
            field.setAccessible(true);
            Landmarks marks = (Landmarks) field.get(city);
            Drawn before = Drawn.of(city, 2, scene.x, scene.z, false);
            assertTrue(marks.kept() > 0);
            MemoryPressureTestBridge.triggerHigh();
            MemoryPressureTestBridge.awaitShrinks();
            assertEquals(0, marks.kept());
            assertEquals(blocks(before.sections), blocks(Drawn.of(city, 2, scene.x, scene.z, false).sections));
            assertTrue(marks.kept() > 0);
        } finally { MemoryPressureTestBridge.reset(); }
    }
    private static boolean leafy(Drawn drawn, int cell) { return drawn.at(cell, drawn.topRow(cell)).is(net.minecraft.tags.BlockTags.LEAVES) || drawn.at(cell, drawn.topRow(cell)).getBlock() instanceof net.minecraft.world.level.block.LeavesBlock; }

    /** From afar a statue is of its own colour up to its top, not of its shade, its trim or the rock under it. */
    @Test void farVoxelsHaveTheMainColourOfALandmark() throws Exception {
        for (Landmark mark : FIRST) for (int level = 1; level <= 6; level++) {
            int step = 1 << level, reach = mark == OPERA ? 120 : 24;
            MercatorGrid grid = new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock());
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
            Set<Block> allowed = mark == LIBERTY ? Set.of(Blocks.WAXED_OXIDIZED_COPPER, Blocks.GOLD_BLOCK) : mark == CHRIST ? Set.of(Blocks.SMOOTH_QUARTZ) : Set.of(Blocks.SMOOTH_QUARTZ, Blocks.SOUL_SOIL);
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
            List<Spot> khufu = spots(grid, named("pyramid-of-khufu")), gable = khufu.stream().filter(s -> s.state.is(Blocks.SMOOTH_SANDSTONE)).toList();
            assertEquals(7.3, gable.stream().mapToDouble(Spot::east).average().orElseThrow(), 1, grid.id());
            for (Spot stone : gable) assertTrue(stone.north > 95 && stone.y > SEA + 4 + 15, grid.id() + ": " + stone);
            // How far back the stone begins at a height, behind the steps on both sides of it.
            for (double[] way : new double[][] {{7, 17, 4}, {0, 8, 3}}) {
                double in = khufu.stream().filter(s -> s.y == SEA + 4 + (int) way[1] && Math.abs(s.east-way[0]) < .8).mapToDouble(Spot::north).max().orElseThrow();
                double face = khufu.stream().filter(s -> s.y == SEA + 4 + (int) way[1] && s.east > 20 && s.east < 40).mapToDouble(Spot::north).max().orElseThrow();
                assertTrue(in < face - way[2] && in > face - 14, grid.id() + ": " + in + " behind " + face);
            }
            // The heads look 118 degrees, from 28 m before their ridge. Three of the four are on their own left of its middle, 11 m on average.
            assertTrue(off(towards(spots(grid, named("mount-rushmore")).stream().filter(s -> s.state.is(Blocks.POLISHED_DIORITE) && s.y > SEA + 4 - 24).toList()), 97) < 8, grid.id());
            for (Landmark letter : Landmark.ALL) if (letter.id().startsWith("hollywood-sign-")) {
                List<Spot> white = spots(grid, letter).stream().filter(s -> s.state.is(Blocks.SNOW_BLOCK)).toList();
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
        for (var entry : Map.of("stonehenge", 3, "ahu-tongariki", 3, "hollywood-sign-6", 4, "tokyo-tower", 6, "great-sphinx", 4, "pyramid-of-khufu", 6, "pyramid-of-khafre", 6, "pyramid-of-menkaure", 5).entrySet()) {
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
        final EarthSettings settings;
        final MercatorGrid grid;
        final Path map;
        final int x, z;

        Scene(Landmark mark, DoubleBinaryOperator elevation, byte[]... layers) throws Exception { this(mark, elevation, WorldCoverSource.GRASSLAND, layers); }
        Scene(Landmark mark, DoubleBinaryOperator elevation, int cover, byte[]... layers) throws Exception { this(mark, 1, elevation, cover, layers); }
        /** With blocks of so many metres there, as in a world whose home is far away. */
        Scene(Landmark mark, double metres, DoubleBinaryOperator elevation, int cover, byte[]... layers) throws Exception {
            this.mark = mark;
            settings = new EarthSettings(mark.latitude(), mark.longitude(), home(mark).metresPerBlock()*metres);
            land = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, settings, elevation, (dx, dz) -> cover);
            grid = new MercatorGrid(settings.metresPerBlock());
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
        /** With other ground cover than the data has, near and far. */
        CityEarthGenerator city(boolean landmarks, UnaryOperator<Surface> cover) { return city(landmarks, CityEarthGenerator.Style.HORIZON_V3, cover); }
        CityEarthGenerator city(boolean landmarks, CityEarthGenerator.Style style) { return city(landmarks, style, UnaryOperator.identity()); }
        private CityEarthGenerator city(boolean landmarks, CityEarthGenerator.Style style, UnaryOperator<Surface> cover) {
            CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, settings, land.tiles, land.cover,
                    null, null, null, null, map, false, style, null, landmarks) {
                @Override Surface surface(int x, int z, int y, int water, int slope, int voxel, ImageryGround imagery) { return cover.apply(super.surface(x, z, y, water, slope, voxel, imagery)); }
            };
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
        net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome(int cell) {
            int row = topRow(cell);
            return sections.get(row >> 4).getNoiseBiome((cell & 15) >> 2, (row & 15) >> 2, cell >> 6);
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

    /**
     * Every block of near cubes and every voxel of far columns round a place. The quick stand-ins are drawn before all others and in between
     * too, as in the game, but only looked at after them: until anything has found out where a landmark stands they go by a guess, and are
     * drawn again later in any case. What they leave behind must not change the rest.
     *
     * @param order of the shuffle, or 0 for the far columns before the near ones, the coarsest first
     */
    private static Map<String, String> digests(CityEarthGenerator city, int x, int z, int reach, int low, int high, int threads, long order) throws Exception {
        List<Runnable> work = new ArrayList<>(), quick = new ArrayList<>();
        Map<String, String> out = Collections.synchronizedMap(new TreeMap<>());
        for (int cz = (z-reach)>>4; cz <= (z+reach)>>4; cz++) for (int cx = (x-reach)>>4; cx <= (x+reach)>>4; cx++) for (int cy = low>>4; cy <= high>>4; cy++) {
            int px = cx, py = cy, pz = cz;
            work.add(() -> out.put("near " + px + " " + py + " " + pz, blocks(List.of(city.generate(px, py, pz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>())))));
        }
        for (int level = 0; level <= 8; level++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) for (boolean preview : new boolean[] {false, true}) {
            int l = level, px = x + (i*16 << level), pz = z + (j*16 << level);
            (preview ? quick : work).add(() -> {
                Drawn drawn = Drawn.of(city, l, px, pz, preview);
                out.put((preview ? "quick " : "far ") + l + " " + Math.floorDiv(px, 16 << l) + " " + Math.floorDiv(pz, 16 << l),
                        drawn.column.bottom + java.util.Arrays.toString(drawn.column.drops) + blocks(drawn.sections));
            });
        }
        List<Runnable> between = new ArrayList<>(work);
        between.addAll(quick);
        // What a quick one puts there is replaced by the last round.
        for (List<Runnable> all : List.of(new ArrayList<>(quick), between, quick)) try (var pool = Executors.newFixedThreadPool(threads)) {
            if (order > 0) Collections.shuffle(all, new Random(order));
            else Collections.reverse(all);
            List<Future<?>> running = new ArrayList<>();
            for (Runnable one : all) running.add(pool.submit(one));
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
        for (Landmark mark : List.of(LIBERTY, CHRIST, named("stonehenge"), named("ahu-tongariki"), named("hollywood-sign-6"), named("great-sphinx"))) try (Scene scene = mark == LIBERTY ? liberty() : new Scene(mark, hill())) {
            var one = digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 1, 1);
            assertEquals(one, digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 6, 2));
            assertEquals(one, digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 6, 3));
            assertEquals(one, digests(scene.city(true), scene.x, scene.z, 40, 60, 170, 1, 0));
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
                assertEquals(style.atLeast(CityEarthGenerator.Style.HORIZON_V3), with.farFingerprint().contains(",landmarks=v1.3"));
                assertEquals(without.farFingerprint(), with.farFingerprint().replace(",landmarks=v1.3", ""));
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
            Landmark mark = new Landmark(real.id(), real.latitude(), real.longitude(), real.bearing(), real.footing(), real == OPERA ? 155 : real.reach(), real.open(), real.kept(), real.seen(), real.finer(), real.model(), real.claim());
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

    /** A landmark, or several, at one size of voxels: by cell, its columns. */
    private static Map<Long, Landmarks.Column> cells(GlobeProjection grid, int step, Landmark... all) {
        Map<Long, Landmarks.Column> out = new HashMap<>();
        for (Landmark mark : all) {
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
            int width = 16*step, reach = (int) (mark.reach()*1.5) + width;
            for (int cz = Math.floorDiv((int) at[1]-reach, width); cz <= Math.floorDiv((int) at[1]+reach, width); cz++) for (int cx = Math.floorDiv((int) at[0]-reach, width); cx <= Math.floorDiv((int) at[0]+reach, width); cx++) {
                Landmarks.Stamp stamp = marks.stamp(cx*width, cz*width, step, FLAT);
                if (stamp != null) for (int i = 0; i < 256; i++) if (stamp.cells[i] != null) out.put(key(cx*16 + (i & 15), cz*16 + (i >> 4)), stamp.cells[i]);
            }
        }
        return out;
    }
    private static MercatorGrid home(Landmark mark) { return new MercatorGrid(EarthSettings.at(mark.latitude(), mark.longitude()).metresPerBlock()); }
    /** In how many pieces cells are, that hang together by their sides. */
    private static List<Set<Long>> pieces(Set<Long> cells) {
        List<Set<Long>> out = new ArrayList<>();
        Set<Long> left = new HashSet<>(cells);
        while (!left.isEmpty()) {
            Set<Long> piece = new HashSet<>();
            List<Long> from = new ArrayList<>(List.of(left.iterator().next()));
            while (!from.isEmpty()) {
                long cell = from.removeLast();
                if (!left.remove(cell)) continue;
                piece.add(cell);
                int x = (int) (cell >> 32), z = (int) cell;
                from.addAll(List.of(key(x+1, z), key(x-1, z), key(x, z+1), key(x, z-1)));
            }
            out.add(piece);
        }
        return out;
    }
    /** The state a voxel shows whose middle is some blocks over the ground of {@link #FLAT}, counted down from the column's own top. */
    @javax.annotation.Nullable private static BlockState shown(Landmarks.Column column, int step, double up) {
        int row = (int) Math.floor((column.top + 1 - SEA - 5 - up)/step), y = column.top - row*step;
        return row < 0 || column.under(y) ? null : column.state(y, CitySampling.FAR);
    }

    /**
     * From afar each letter of the sign is written with a pen one voxel wide: whole, white, no wider than it is, and apart from the next
     * one. In voxels of 4 m there is no room for that and for the holes one knows them by. There the holes stay. Nothing else is to be
     * seen of it there, as its posts would be a gray edge as wide as its strokes: the letters go down to the slope.
     */
    @Test void theSignStaysNineWhiteLettersFromAfar() {
        List<Landmark> sign = Landmark.ALL.stream().filter(mark -> mark.id().startsWith("hollywood-sign-")).toList();
        MercatorGrid grid = home(sign.getFirst());
        for (int step : new int[] {2, 4, 8, 16}) {
            Set<Long> all = new HashSet<>();
            for (Landmark letter : sign) {
                String where = letter.id() + " in voxels of " + step;
                Map<Long, Landmarks.Column> cells = cells(grid, step, letter);
                all.addAll(cells.keySet());
                double sin = Math.sin(Math.toRadians(letter.bearing())), cos = Math.cos(Math.toRadians(letter.bearing())), least = 1e9, most = -1e9;
                double[] at = grid.toBlock(letter.latitude(), letter.longitude());
                Set<Integer> white = new HashSet<>();
                for (var entry : cells.entrySet()) {
                    double dx = ((int) (entry.getKey() >> 32) + .5)*step - at[0], dz = ((int) (long) entry.getKey() + .5)*step - at[1], right = dx*cos + dz*sin;
                    least = Math.min(least, right);
                    most = Math.max(most, right);
                    for (int up = 0; up < 16; up++) {
                        BlockState state = shown(entry.getValue(), step, up);
                        if (state == null) continue;
                        if (step > 2 || up > 4 + step) assertTrue(state.is(Blocks.WHITE_WOOL), where + " at " + up + ": " + state);
                        if (state.is(Blocks.WHITE_WOOL)) white.add(up);
                    }
                }
                // Over all of its height, whatever its place among the voxels.
                for (int up = step == 2 ? 5 : step/2; up < 16; up++) assertTrue(white.contains(up), where + " has nothing at " + up + ": " + white);
                // The middles of its outermost voxels are within it, so no more than half a voxel is outside.
                double wide = letter.model().get().parts.getFirst().half()*2;
                assertTrue(most - least <= wide + step*(step == 4 ? .5 : .3), where + " is " + (most-least+step) + " m wide and should be " + wide);
                if (step == 2) assertTrue(most - least >= wide - 4, where + " is only " + (most-least+step) + " m wide");
            }
            // One seldom has a side in common with the next, though they are but 3 m apart. The Y and the L before it, only 1 m, do in voxels
            // of 2 m, by the foot of the one and an arm of the other high above it.
            int apart = pieces(all).size();
            System.out.println("The sign in voxels of " + step + ": " + apart + " pieces");
            assertEquals(switch (step) { case 2 -> 8; case 4 -> 7; case 8 -> 6; default -> 3; }, apart, "pieces in voxels of " + step);
        }
        // One can still look through both sides of an H, and through an O.
        for (int which : new int[] {0, 1, 6, 7}) {
            Landmark letter = sign.get(which);
            double[] at = grid.toBlock(letter.latitude(), letter.longitude());
            Landmarks.Column middle = null;
            for (var entry : cells(grid, 2, letter).entrySet())
                if (Math.abs(((int) (entry.getKey() >> 32) + .5)*2 - at[0]) <= 1 && Math.abs(((int) (long) entry.getKey() + .5)*2 - at[1]) <= 2 && shown(entry.getValue(), 2, which == 0 ? 10 : 15) != null) middle = entry.getValue();
            assertNotNull(middle, letter.id());
            assertNull(shown(middle, 2, which == 0 ? 6 : 10), letter.id());
        }
        // However they fall on the voxels.
        for (double by = .85; by < 1.03; by += .003) for (int which : new int[] {0, 1, 6, 7, 8}) {
            // From one side to the other at a height where only its uprights are.
            Landmark letter = sign.get(which);
            Set<Integer> across = new HashSet<>();
            for (var entry : cells(new MercatorGrid(grid.metresPerBlock()*by), 4, letter).entrySet()) if (shown(entry.getValue(), 4, which == 0 ? 14 : 10) != null) across.add((int) (entry.getKey() >> 32));
            int least = across.stream().min(Integer::compare).orElseThrow(), most = across.stream().max(Integer::compare).orElseThrow();
            assertTrue(most - least == 2 && across.size() == 2, letter.id() + " by " + by + " has no hole in voxels of 4: " + across);
        }
    }

    /** An O is a ring and a D is closed at both ends, wherever they fall on the voxels, as long as there is room for a hole: no way leads from outside to it. */
    @Test void theRoundLettersAreClosedFromAfar() {
        List<Landmark> sign = Landmark.ALL.stream().filter(mark -> mark.id().startsWith("hollywood-sign-")).toList();
        MercatorGrid grid = home(sign.getFirst());
        for (int step : new int[] {2, 4}) for (double by = .8; by < (step == 4 ? 1.03 : 1.2); by += .004) for (int which : new int[] {1, 6, 7, 8}) {
            Landmark letter = sign.get(which);
            Map<Integer, boolean[]> front = new java.util.TreeMap<>();
            for (var entry : cells(new MercatorGrid(grid.metresPerBlock()*by), step, letter).entrySet()) {
                boolean[] white = front.computeIfAbsent((int) (entry.getKey() >> 32), x -> new boolean[30]);
                for (int up = 0; up < 30; up++) {
                    BlockState state = shown(entry.getValue(), step, up);
                    white[up] |= state != null && state.is(Blocks.WHITE_WOOL);
                }
            }
            List<Integer> across = new ArrayList<>(front.keySet());
            int wide = across.getLast() - across.getFirst() + 1;
            boolean[][] seen = new boolean[wide+2][30];
            java.util.ArrayDeque<int[]> next = new java.util.ArrayDeque<>(List.of(new int[] {0, 0}));
            while (!next.isEmpty()) {
                int[] at = next.poll();
                if (at[0] < 0 || at[1] < 0 || at[0] >= wide+2 || at[1] >= 30 || seen[at[0]][at[1]]) continue;
                boolean[] white = front.get(across.getFirst() + at[0] - 1);
                if (white != null && white[at[1]]) continue;
                seen[at[0]][at[1]] = true;
                for (int[] by1 : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) next.add(new int[] {at[0]+by1[0], at[1]+by1[1]});
            }
            int within = 0;
            for (int x = 1; x <= wide; x++) if (!seen[x][10] && !(front.get(across.getFirst() + x - 1) instanceof boolean[] white && white[10])) within++;
            assertTrue(within > 0, letter.id() + " by " + by + " is open in voxels of " + step);
        }
    }

    /** Stones and statues that stand in a row stay so many things from afar, and do not close up into a wall. */
    @Test void whatStandsInARowStaysApart() {
        for (Landmark mark : List.of(named("stonehenge"), named("ahu-tongariki"))) for (int step : new int[] {2, 4, 8}) for (double by : new double[] {1, .93, 1.07}) {
            boolean moai = mark.id().startsWith("ahu");
            MercatorGrid grid = new MercatorGrid(home(mark).metresPerBlock()*by);
            Set<Long> high = new HashSet<>();
            // Over the platform, or over the stones that lie.
            Map<Long, Landmarks.Column> cells = cells(grid, step, mark);
            for (var entry : cells.entrySet()) if (entry.getValue().top >= SEA + 4 + (moai ? 8 : 3)) high.add(entry.getKey());
            // Those there is no room for are gone. They leave no stumps where their stone happens to fill much of a voxel, and none is so
            // low that the far view would take it for the ground.
            if (!moai && step > 2) for (Landmarks.Column stone : cells.values()) assertTrue(stone.top >= SEA + 4 + step*3/4, "a stump in voxels of " + step + " by " + by + ": " + (stone.top-SEA-4));
            List<Set<Long>> pieces = pieces(high);
            int largest = pieces.stream().mapToInt(Set::size).max().orElseThrow();
            String where = mark.id() + " in voxels of " + step + " by " + by + ": " + pieces.size() + " pieces, the largest of " + largest;
            System.out.println(where);
            assertTrue(pieces.size() >= (moai ? step == 2 ? 10 : step == 4 ? 7 : 4 : step == 2 ? 8 : step == 4 ? 7 : 3), where);
            if (step > 2) assertTrue(largest <= 2, where);
        }
    }

    /** The far view takes some blocks for ground and evens them out into the grass beside them. What stands up is of others. */
    @Test void thinPartsKeepTheirColourOnTheGrass() throws Exception {
        var before = io.earthplatform.minecraft.cubic.client.FarCoverShown.bindGround();
        try { thinPartsKeepTheirColour(); }
        finally { io.earthplatform.minecraft.cubic.TestTags.restore(net.minecraft.core.registries.BuiltInRegistries.BLOCK, before); }
    }
    private void thinPartsKeepTheirColour() throws Exception {
        for (String id : List.of("stonehenge", "ahu-tongariki", "hollywood-sign-3", "hollywood-sign-6")) {
            Landmark mark = named(id);
            Set<Block> own = new HashSet<>();
            for (LandmarkModel.Matter matter : mark.model().get().matters) if (matter.thin() > 0) own.add(matter.far().getBlock());
            try (Scene scene = new Scene(mark, (dx, dz) -> 30)) {
                CityEarthGenerator city = scene.city(true);
                for (int level = 1; level <= 3; level++) {
                    int width = 16 << level, seen = 0;
                    for (int cz = Math.floorDiv(scene.z-50, width); cz <= Math.floorDiv(scene.z+50, width); cz++) for (int cx = Math.floorDiv(scene.x-50, width); cx <= Math.floorDiv(scene.x+50, width); cx++) {
                        Drawn drawn = Drawn.of(city, level, cx*width, cz*width, false);
                        int[] rows = new int[256];
                        BlockState[] cover = io.earthplatform.minecraft.cubic.client.FarCoverShown.of(level, drawn.sections, drawn.column.drops, rows);
                        for (int cell = 0; cell < 256; cell++) {
                            BlockState top = drawn.at(cell, drawn.topRow(cell));
                            // Stones that lie are no higher than the grass is uneven.
                            if (!own.contains(top.getBlock()) || drawn.top(cell) < city.surfaceY(cx*width + ((cell & 15) << level), cz*width + ((cell >> 4) << level)) + 3) continue;
                            seen++;
                            BlockState shown = cover == null || cover[cell] == null || rows[cell] != drawn.topRow(cell) ? top : cover[cell];
                            // Two stones side by side may take each other's colour.
                            assertTrue(own.contains(shown.getBlock()), id + " at level " + level + ": " + top + " looks like " + shown);
                        }
                    }
                    assertTrue(seen > 2, id + " at level " + level + ": " + seen);
                }
            }
        }
    }

    /** The same for all that is built, standing or not: grass grows over a terrace that the far view takes for rock. */
    @Test void nothingBuiltIsOfAGroundBlockFromAfar() {
        // The rock and the sand that some of them stand on or are cut from are ground. So are the pyramids, which are as they always were.
        // Round the podium in Sydney there is no grass, only its own paving.
        Map<String, Set<Block>> ground = Map.of("sydney-opera-house", Set.of(Blocks.WHITE_TERRACOTTA), "christ-the-redeemer", Set.of(Blocks.STONE), "mount-rushmore", Set.of(Blocks.ANDESITE), "great-sphinx", Set.of(Blocks.SANDSTONE, Blocks.SAND));
        var before = io.earthplatform.minecraft.cubic.client.FarCoverShown.bindGround();
        try {
            for (Landmark mark : Landmark.ALL) if (!mark.id().startsWith("pyramid")) {
                Set<Block> found = new HashSet<>();
                for (LandmarkModel.Matter matter : mark.model().get().matters) if (io.earthplatform.minecraft.cubic.client.FarCoverShown.ground(matter.far())) found.add(matter.far().getBlock());
                assertEquals(ground.getOrDefault(mark.id(), Set.of()), found, mark.id());
            }
            for (LandmarkModel.Matter matter : Turbines.model(100, 0).matters) assertFalse(io.earthplatform.minecraft.cubic.client.FarCoverShown.ground(matter.far()));
        } finally { io.earthplatform.minecraft.cubic.TestTags.restore(net.minecraft.core.registries.BuiltInRegistries.BLOCK, before); }
    }

    /** Home at the scale of the place itself, and further north or south, where a block is more of its ground. */
    private static final double[] METRES = {1, 1.15, 1.25, 1.33, 1.4};
    private static MercatorGrid ground(Landmark mark, double metres) { return new MercatorGrid(home(mark).metresPerBlock()*metres); }

    /** Nothing jumps when level 1 gives way to blocks: what one has the other has too, within a voxel. */
    @Test void levelOneHasTheShapeOfTheBlocks() {
        List<Landmark> drawn = Landmark.ALL.stream().filter(mark -> !mark.model().get().lines.isEmpty()).toList();
        assertTrue(drawn.size() >= 15, "" + drawn.size());
        drawn.parallelStream().forEach(mark -> { for (double metres : METRES) {
            String id = mark.id() + " at " + metres + " m a block";
            MercatorGrid grid = ground(mark, metres);
            Set<List<Integer>> near = new HashSet<>(), far = new HashSet<>();
            for (var entry : cells(grid, 1, mark).entrySet()) for (int y = entry.getValue().low; y <= entry.getValue().top; y++)
                if (entry.getValue().state(y, CitySampling.NEAR) != null) near.add(List.of((int) (entry.getKey() >> 32), y, (int) (long) entry.getKey()));
            for (var entry : cells(grid, 2, mark).entrySet()) for (int y = entry.getValue().low; y <= entry.getValue().top; y++) {
                Landmarks.Column c = entry.getValue();
                if (shown(c, 2, y - SEA - 4.5) != null) for (int k = 0; k < 4; k++) far.add(List.of((int) (entry.getKey() >> 32)*2 + (k & 1), y, (int) (long) entry.getKey()*2 + (k >> 1)));
            }
            // Up to a voxel is a block or two there. Where blocks are a metre none of a voxel's is off by more than one, elsewhere not all of them.
            double lost = away(near, far), extra = metres == 1 ? away(far, near) : alone(far, near);
            System.out.printf("%s: %.1f %% of its blocks are more than one from a voxel of level 1, %.1f %% of those from a block%n", id, lost*100, extra*100);
            boolean stones = mark.id().equals("stonehenge");
            // Of the stones, some that lie are left out for those that stand. All else is there; moved by two voxels it would be 4 % or more.
            // In larger voxels there is room for fewer of them.
            assertTrue(lost < (stones ? metres == 1 ? .12 : .36 : .015), id + " loses " + lost);
            assertTrue(extra < (stones ? .03 : .01), id + " grows " + extra);
        } });
    }

    /** Where a block is more than a metre of ground, letters a metre and a half thick still have all their strokes, and no stone that stands is missing. */
    @Test void noStrokeOrStoneIsLostInLargerBlocks() {
        Landmark henge = named("stonehenge"), moai = named("ahu-tongariki");
        // Closest together just over a metre, where a block first misses half of a stroke.
        DoubleStream.concat(IntStream.range(1, 50).mapToDouble(i -> 1 + i/100.), IntStream.rangeClosed(0, 20).mapToDouble(i -> 1 + i/2000.)).parallel().forEach(metres -> {
            for (Landmark letter : sign()) assertTrue(spells(letter, ground(letter, metres)), letter.id() + " at " + metres + " m a block");
            assertEquals(List.of(), missing(henge, ground(henge, metres)), "stones at " + metres + " m a block");
        });
        // With home at one letter the others are a hair more or less than a metre a block.
        for (Landmark home : Stream.concat(sign().stream(), Stream.of(henge, moai)).toList()) {
            for (Landmark letter : sign()) assertTrue(spells(letter, home(home)), letter.id() + " with home at " + home.id());
            assertEquals(List.of(), missing(henge, home(home)), "stones with home at " + home.id());
        }
    }
    /** In blocks of a metre what is a metre and a half thick is measured, as it was before there were strokes; in any that are larger it is drawn in strokes. */
    @Test void strokesStartJustOverAMetre() {
        for (Landmark mark : Stream.concat(sign().stream(), Stream.of(named("stonehenge"))).toList()) {
            List<LandmarkModel.Line> fine = mark.model().get().lines.stream().filter(line -> line.finest() == LandmarkModel.Line.PAST_A_METRE).toList();
            assertFalse(fine.isEmpty(), mark.id());
            for (Landmark home : mark.id().equals("stonehenge") ? List.of(mark) : sign()) {
                double[] at = home(home).toBlock(mark.latitude(), mark.longitude());
                double metres = home(home).groundMetresPerBlock(at[0], at[1]);
                for (LandmarkModel.Line line : fine) assertFalse(line.in(metres), mark.id() + " with home at " + home.id() + ", at " + metres);
            }
            for (LandmarkModel.Line line : fine) assertTrue(line.in(1.00001), mark.id());
            // Those of a W give way to some without slopes, with nothing between the two. Its posts do not count.
            LandmarkModel model = mark.model().get();
            List<LandmarkModel.Line> own = model.lines.stream().filter(line -> !model.matters.get(line.matter()-1).near().is(Blocks.SMOOTH_STONE)).toList();
            for (double metres = 1.00001; metres < Landmark.COARSEST_GROUND; metres += .01) {
                double block = metres;
                assertTrue(own.stream().anyMatch(line -> line.in(block)), mark.id() + " at " + block + " m a block");
            }
        }
    }
    private static List<Landmark> sign() { return Landmark.ALL.stream().filter(mark -> mark.id().startsWith("hollywood-sign-")).toList(); }
    /** The uprights of Stonehenge that have nothing so high within a block of their middle. */
    private static List<String> missing(Landmark henge, MercatorGrid grid) {
        double[] at = grid.toBlock(henge.latitude(), henge.longitude());
        double metres = grid.groundMetresPerBlock(at[0], at[1]);
        Set<Long> high = new HashSet<>();
        for (var entry : cells(grid, 1, henge).entrySet()) if (entry.getValue().top >= SEA + 4 + 4) high.add(entry.getKey());
        Set<String> stones = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (LandmarkModel.Line line : henge.model().get().lines) if (line.x0() == line.x1() && line.z0() == line.z1() && line.y1() > 3.5 && stones.add(line.x0() + " " + line.z0())) {
            double x = Math.floor(at[0]) + .5 + line.x0()/metres, z = Math.floor(at[1]) + .5 - line.z0()/metres;
            boolean there = false;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) there |= high.contains(key((int) Math.floor(x)+i, (int) Math.floor(z)+j));
            if (!there) out.add(line.x0() + " " + line.z0());
        }
        assertEquals(25, stones.size());
        return out;
    }
    /** Whether every stroke of a letter is white from end to end, seen from the front, in blocks. */
    private static boolean spells(Landmark letter, MercatorGrid grid) {
        double[] at = grid.toBlock(letter.latitude(), letter.longitude());
        double metre = 1/grid.groundMetresPerBlock(at[0], at[1]), turn = Math.toRadians(letter.bearing()), cos = Math.cos(turn), sin = Math.sin(turn);
        Map<Long, Landmarks.Column> cells = cells(grid, 1, letter);
        LandmarkModel model = letter.model().get();
        for (LandmarkModel.Line line : model.lines) if (line.finest() == LandmarkModel.Line.PAST_A_METRE && model.matters.get(line.matter()-1).near().is(Blocks.SNOW_BLOCK)) for (double t = 0; t <= 1; t += .05) {
            double right = (line.x0() + t*(line.x1()-line.x0()))*metre, x = at[0] + right*cos, z = at[1] + right*sin;
            int y = SEA + 5 + (int) Math.floor(line.y0() + t*(line.y1()-line.y0()));
            boolean white = false;
            for (int dy = -1; dy <= 1; dy++) for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                Landmarks.Column c = cells.get(key((int) Math.floor(x)+i, (int) Math.floor(z)+j));
                if (c == null || c.over(y+dy) || c.under(y+dy)) continue;
                BlockState state = c.state(y+dy, CitySampling.NEAR);
                white |= state != null && state.is(Blocks.SNOW_BLOCK);
            }
            if (!white) return false;
        }
        return true;
    }
    /** The share of voxels of two blocks that have no place of others in them or right beside them. */
    private static double alone(Set<List<Integer>> far, Set<List<Integer>> near) {
        Map<List<Integer>, Boolean> voxels = new HashMap<>();
        for (List<Integer> p : far) voxels.merge(List.of(p.get(0) >> 1, p.get(1), p.get(2) >> 1), away(Set.of(p), near) > 0, Boolean::logicalAnd);
        return voxels.values().stream().filter(v -> v).count()/(double) voxels.size();
    }
    /** The share of places that are more than one block from every place of others. */
    private static double away(Set<List<Integer>> places, Set<List<Integer>> others) {
        int away = 0;
        for (List<Integer> p : places) {
            boolean found = others.contains(p);
            for (int i = 0; i < 27 && !found; i++) found = others.contains(List.of(p.get(0) + i%3 - 1, p.get(1) + i/3%3 - 1, p.get(2) + i/9 - 1));
            if (!found) away++;
        }
        return away/(double) places.size();
    }

    /** One can look through the legs of the tower from afar, and its seven bands take turns however large the voxels are. */
    @Test void tokyoTowerStaysALatticeInSevenBands() {
        Landmark mark = named("tokyo-tower");
        for (int step : new int[] {2, 4, 8, 16, 32}) {
            Map<Long, Landmarks.Column> cells = cells(home(mark), step, mark);
            if (step <= 16) {
                int filled = 0;
                for (Landmarks.Column c : cells.values()) if (shown(c, step, 60) != null) filled++;
                // Between the legs the tower is 48 m wide there.
                double share = filled*(double) step*step/(48*48);
                System.out.printf("Tokyo Tower in voxels of %d: %.0f %% of its square is filled at 60 m%n", step, share*100);
                assertTrue(share > .01 && share < (step < 8 ? .35 : step == 8 ? .5 : .8), "in voxels of " + step + ": " + share);
            }
        }
        for (int step : new int[] {2, 4, 8, 16, 32, 64}) {
            Map<Long, Landmarks.Column> cells = cells(home(mark), step, mark);
            Landmarks.Column mast = cells.values().stream().max(java.util.Comparator.comparingInt(c -> c.top)).orElseThrow();
            List<Block> bands = new ArrayList<>();
            int rows = 0;
            for (double up = 333 - step*.5; up > 131 + step*.5 + 2; up -= step) {
                // Its upper deck is white all over.
                if (up > 215 && up < 233 && step < 16) continue;
                Map<Block, Integer> paint = new HashMap<>();
                for (Landmarks.Column c : cells.values()) {
                    BlockState state = c == mast || mast.top - c.top >= step ? shown(c, step, up) : null;
                    if (state != null && (state.is(Blocks.ORANGE_CONCRETE) || state.is(Blocks.WHITE_CONCRETE))) paint.merge(state.getBlock(), 1, Integer::sum);
                }
                Block most = paint.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
                if (most == null) continue;
                rows++;
                if (bands.isEmpty() || bands.getLast() != most) bands.add(most);
            }
            String where = bands.size() + " bands in " + rows + " rows of " + step;
            System.out.println("Tokyo Tower: " + where);
            // One of them is 28.9 m. Rows that are nearly as high, or higher, are of one band each and take turns.
            assertEquals(step > 28.9*.75 ? rows : 7, bands.size(), where);
            for (int i = 0; i < bands.size(); i++) assertSame(i%2 == 0 ? Blocks.ORANGE_CONCRETE : Blocks.WHITE_CONCRETE, bands.get(i), where);
        }
    }

    /** What stands and is lower than a voxel is drawn most of one high, so that it is not taken for the ground, and not at all below half of one. */
    @Test void whatIsLowIsRaisedOrLeftOut() {
        for (int[] want : new int[][] {{5, 8, 7}, {4, 8, 7}, {3, 8, 0}, {3, 4, 4}, {2, 4, 4}, {1, 4, 0}, {7, 8, 7}, {12, 8, 12}}) {
            Landmark post = new Landmark("post", 0, 0, 0, Landmark.Footing.GROUND, 10, 0, 0, 0, 0, () -> {
                LandmarkModel.Builder b = new LandmarkModel.Builder(-2, 2, 0, 16, -2, 2);
                int stone = b.matter(LandmarkModel.Matter.thin(Blocks.STONE_BRICKS, Blocks.STONE_BRICKS, 1, 1));
                return b.box(-.5, .5, 0, want[0], -.5, .5, stone).part(1).line(0, .1, 0, 0, want[0]-.1, 0, stone, 2, 64).build();
            }, (x, z) -> true);
            Map<Long, Landmarks.Column> cells = cells(new MercatorGrid(1), want[1], post);
            String where = want[0] + " m in voxels of " + want[1];
            assertEquals(want[2] == 0 ? 0 : 1, cells.size(), where);
            for (Landmarks.Column c : cells.values()) assertEquals(SEA + 4 + want[2], c.top, where);
        }
    }

    /** In voxels of 2 m, too coarse for a face, a moai is as thick from its foot to its crown and has no bites out of it. */
    @Test void theMoaiAreWholeFromAfar() {
        Landmark mark = named("ahu-tongariki");
        for (double by : new double[] {1, .93, 1.07}) for (Landmarks.Column c : cells(new MercatorGrid(home(mark).metresPerBlock()*by), 2, mark).values()) {
            if (c.top < SEA + 4 + 8) continue;
            for (double up = c.top - SEA - 5; up > 4; up -= 2) assertNotNull(shown(c, 2, up), "a gap at " + up + " in one " + (c.top-SEA-4) + " high");
        }
    }

    /** Fifteen, near and in voxels of two blocks, wherever in the world home is. */
    @Test void theMoaiStandApartAtEveryScale() {
        Landmark mark = named("ahu-tongariki");
        // Home on the equator makes them .89 there, and on the other projection they are always .96. At 1000 home is right there.
        IntStream.rangeClosed(890, 1500).parallel().forEach(thousandths -> { for (int step : new int[] {1, 2}) {
            List<Set<Long>> each = pieces(cells(ground(mark, thousandths/1000.), step, mark).entrySet().stream().filter(e -> e.getValue().top >= SEA + 4 + 8).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
            assertEquals(15, each.size(), "moai at " + thousandths/1000. + " m a block in voxels of " + step);
        } });
    }

    /**
     * A block is most of a metre there, and each moai is carved from single ones, turned as one: a brow over two deep eyes, a nose down
     * the middle, a chin that stands out over the chest, ears, and a body wider than the head with an arm at each side.
     */
    @Test void theMoaiHaveFacesAndArms() {
        Landmark mark = named("ahu-tongariki");
        for (GlobeProjection grid : List.of(ground(mark, .8), home(mark), new MercatorGrid(1), ground(mark, 1.2), ground(mark, 1.27), ground(mark, 1.33))) {
            Map<Long, Landmarks.Column> cells = cells(grid, 1, mark);
            List<Set<Long>> each = pieces(cells.entrySet().stream().filter(e -> e.getValue().top >= SEA + 4 + 9).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
            assertEquals(15, each.size(), "they stand apart");
            Set<Integer> heights = new HashSet<>();
            Set<String> looks = new HashSet<>();
            int topknots = 0;
            for (Set<Long> one : each) {
                assertEquals(9, one.size());
                int mx = one.stream().mapToInt(c -> (int) (c >> 32)).min().orElseThrow() + 1, mz = one.stream().mapToInt(c -> (int) (long) c).min().orElseThrow() + 1, top = one.stream().mapToInt(c -> cells.get(c).top).max().orElseThrow();
                // They look inland, which is nearer to west than to any other of four ways.
                java.util.function.Function<int[], BlockState> at = p -> {
                    Landmarks.Column c = cells.get(key(mx - p[2], mz + p[0]));
                    return c == null || c.over(p[1]) || c.under(p[1]) ? null : c.state(p[1], CitySampling.NEAR);
                };
                boolean topknot = at.apply(new int[] {0, top, 0}).is(Blocks.RED_TERRACOTTA);
                if (topknot) topknots++;
                int crown = topknot ? top-2 : top, brow = crown-1;
                heights.add(crown);
                for (int side = -1; side <= 1; side += 2) {
                    BlockState eye = at.apply(new int[] {side, brow, 0}), over = at.apply(new int[] {side, brow, 1});
                    assertTrue(eye.is(Blocks.TUFF_BRICK_STAIRS), "an eye, one tone darker than the stone: " + eye);
                    assertSame(Direction.EAST, eye.getValue(StairBlock.FACING), "hollow in front");
                    assertTrue(over.is(Blocks.TUFF_SLAB) && over.getValue(SlabBlock.TYPE) == SlabType.TOP, "the brow stands out over it: " + over);
                    assertNull(at.apply(new int[] {side, brow-1, 1}), "the cheek lies back beside the nose");
                }
                BlockState nose = at.apply(new int[] {0, brow-1, 1});
                assertTrue(nose.is(Blocks.TUFF) || nose.is(Blocks.TUFF_STAIRS), "the nose: " + nose);
                int chin = brow-1;
                while (at.apply(new int[] {1, chin, 1}) == null || !at.apply(new int[] {1, chin, 1}).is(Blocks.TUFF_STAIRS)) chin--;
                assertTrue(chin > SEA + 4 + 5 && brow-chin >= 2, "a face at least three high");
                assertNull(at.apply(new int[] {0, chin-1, 1}), "nothing under the chin");
                for (int side = -2; side <= 2; side += 4) {
                    assertTrue(at.apply(new int[] {side, chin-1, 0}).is(Blocks.TUFF_WALL), "an arm up to the shoulder");
                    assertNull(at.apply(new int[] {side, chin, 0}), "the head is less wide than the body");
                }
                StringBuilder look = new StringBuilder();
                for (int y = brow; y > chin; y--) for (int ahead = -1; ahead <= 1; ahead++) for (int side = -1; side <= 1; side++) look.append(at.apply(new int[] {side, y, ahead})).append(' ');
                looks.add(look.toString());
            }
            assertEquals(1, topknots);
            assertTrue(heights.size() >= 4, "of different heights: " + heights);
            assertTrue(looks.size() >= 10, "no two of a kind next to each other: " + looks.size());
        }
        // Elsewhere there are too few blocks or too many for that, and voxels are never stairs.
        for (var cells : List.of(cells(ground(mark, .6), 1, mark), cells(ground(mark, 1.45), 1, mark), cells(home(mark), 2, mark), cells(home(mark), 4, mark)))
            for (Landmarks.Column c : cells.values()) for (int y = c.low; y <= c.top; y++) if (!c.under(y)) {
                BlockState near = c.state(y, CitySampling.NEAR), far = c.state(y, CitySampling.FAR);
                assertFalse(near != null && (near.is(Blocks.TUFF_STAIRS) || near.is(Blocks.TUFF_WALL)) || far != null && far.is(Blocks.TUFF_STAIRS));
            }
    }

    /** A round head and not three slabs: a face under a crown that is narrower than it, hair behind, and a beard that is cut back to the neck. */
    @Test void christHasAHead() {
        for (double metres : new double[] {.8, 1, 1.2, 1.33}) {
            Map<Long, Landmarks.Column> cells = cells(ground(CHRIST, metres), 1, CHRIST);
            int top = cells.values().stream().mapToInt(c -> c.top).max().orElseThrow();
            // By layers, down from the crown. He looks a little north of east, so the foremost are those furthest east.
            List<Map<Long, BlockState>> layers = new ArrayList<>();
            for (int y = top; y > top-5; y--) {
                Map<Long, BlockState> layer = new HashMap<>();
                for (var entry : cells.entrySet()) if (!entry.getValue().over(y) && !entry.getValue().under(y)) {
                    BlockState state = entry.getValue().state(y, CitySampling.NEAR);
                    if (state != null) layer.put(entry.getKey(), state);
                }
                layers.add(layer);
            }
            String at = metres + " m a block: " + layers.stream().map(Map::size).toList();
            assertTrue(layers.get(0).size() < layers.get(1).size() && layers.get(4).size() < layers.get(3).size(), at);
            int front = layers.get(2).keySet().stream().mapToInt(c -> (int) (c >> 32)).max().orElseThrow(), z = (int) layers.get(2).keySet().stream().mapToInt(c -> (int) (long) c).average().orElseThrow();
            for (int row : new int[] {1, 2}) assertTrue(layers.get(row).get(key(front, z)).is(Blocks.SMOOTH_QUARTZ), at + ", his face");
            assertTrue(layers.get(3).get(key(front, z)).is(Blocks.POLISHED_DIORITE_STAIRS), at + ", his beard");
            assertTrue(layers.get(2).get(key(front-2, z)).is(Blocks.POLISHED_DIORITE), at + ", his hair");
            assertNull(layers.get(4).get(key(front, z)), at + ", nothing under the beard");
            assertTrue(layers.get(0).values().stream().allMatch(state -> state.is(Blocks.POLISHED_DIORITE) || state.is(Blocks.POLISHED_DIORITE_STAIRS)), at + ", his crown");
        }
    }

    /** The Sphinx looks east out of a wide face, with narrow eyes and mouth, under a striped cloth that gets wider down to the shoulders. */
    @Test void theSphinxHasAFaceAndAHeaddress() {
        Landmark mark = named("great-sphinx");
        for (double metres : new double[] {.9, 1, 1.15, 1.3}) {
            MercatorGrid grid = ground(mark, metres);
            Map<Long, Landmarks.Column> cells = cells(grid, 1, mark);
            // Eyes: dark behind, and only the upper half of a block open before it.
            List<int[]> eyes = new ArrayList<>(), mouth = new ArrayList<>();
            for (var entry : cells.entrySet()) for (int y = SEA + 4 + 12; y <= entry.getValue().top; y++) {
                BlockState state = entry.getValue().state(y, CitySampling.NEAR);
                if (state == null) continue;
                int x = (int) (entry.getKey() >> 32), z = (int) (long) entry.getKey();
                Landmarks.Column before = cells.get(key(x+1, z));
                BlockState front = before == null || before.over(y) || before.under(y) ? null : before.state(y, CitySampling.NEAR);
                if (front == null || !front.is(Blocks.SMOOTH_SANDSTONE_SLAB)) continue;
                assertSame(SlabType.BOTTOM, front.getValue(SlabBlock.TYPE));
                if (state.is(Blocks.OAK_PLANKS)) eyes.add(new int[] {x, y, z});
                else mouth.add(new int[] {x, y, z});
            }
            String at = metres + " m a block";
            assertEquals(4, eyes.size(), at);
            assertEquals(3, mouth.size(), at);
            int eye = eyes.getFirst()[1], x = eyes.getFirst()[0];
            assertTrue(eyes.stream().allMatch(e -> e[1] == eye && e[0] == x) && mouth.stream().allMatch(e -> e[1] == eye-2 && e[0] == x), at);
            int middle = mouth.stream().mapToInt(e -> e[2]).sum()/3;
            assertEquals(4*middle, eyes.stream().mapToInt(e -> e[2]).sum(), at + ": one eye on each side");
            // The cloth, from the forehead down: never narrower, alike on both sides, and wider than the face by its foot.
            int last = 0;
            Set<Block> stripes = new HashSet<>();
            for (int y = eye+3; y >= eye-3; y--) {
                int[] out = new int[2];
                for (int side = 0; side < 2; side++) for (int k = 1; k < 10; k++) {
                    Landmarks.Column c = cells.get(key(x-3, middle + (side == 0 ? -k : k)));
                    if (c == null || c.over(y) || c.under(y) || c.state(y, CitySampling.NEAR) == null) break;
                    out[side] = k;
                    if (side == 0) stripes.add(c.state(y, CitySampling.NEAR).getBlock());
                }
                assertEquals(out[0], out[1], at + ", " + (y-eye) + " over the eyes");
                assertTrue(out[0] >= last, at + ": the cloth is narrower " + (y-eye) + " over the eyes than above");
                last = out[0];
            }
            assertEquals(6, last, at);
            assertTrue(stripes.contains(Blocks.SANDSTONE) && stripes.contains(Blocks.BIRCH_PLANKS) && stripes.contains(Blocks.BIRCH_STAIRS), at + ": " + stripes);
        }
    }

    /**
     * Four heads and not one pale rock, in the voxels they are seen in from the valley and beyond: between each and the next there is a
     * gap of plain rock at 2, 4 and 8 m. In voxels of 2 m each has the shadow of its eyes; in larger ones that would be half a face, and
     * nothing on it is darker than the rock.
     */
    @Test void rushmoresHeadsStayFourFromAfar() {
        Landmark mark = named("mount-rushmore");
        double sin = Math.sin(Math.toRadians(mark.bearing())), cos = Math.cos(Math.toRadians(mark.bearing()));
        for (double metres : new double[] {1, 1.15}) for (int step : new int[] {2, 4, 8}) {
            MercatorGrid grid = ground(mark, metres);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            // What is foremost at each place across the cliff, row by row.
            Map<Integer, Map<Integer, Object[]>> rows = new HashMap<>();
            for (var entry : cells(grid, step, mark).entrySet()) {
                Landmarks.Column c = entry.getValue();
                double dx = ((int) (entry.getKey() >> 32) + .5)*step - at[0], dz = ((int) (long) entry.getKey() + .5)*step - at[1];
                double right = dx*cos + dz*sin, out = dx*sin - dz*cos;
                for (int y = c.top; y > c.top-60 && !c.under(y); y -= step) {
                    BlockState state = c.state(y, CitySampling.FAR);
                    if (state == null) continue;
                    rows.computeIfAbsent(Math.floorDiv(y, step), none -> new HashMap<>()).merge((int) Math.floor(right/step), new Object[] {out, state}, (p, q) -> (double) p[0] > (double) q[0] ? p : q);
                }
            }
            int heads = 0;
            Set<Integer> eyes = new HashSet<>();
            for (var row : rows.values()) {
                int runs = 0;
                boolean in = false;
                for (int right = -80/step; right <= 60/step; right++) {
                    Object[] front = row.get(right);
                    boolean pale = front != null && (((BlockState) front[1]).is(Blocks.POLISHED_DIORITE) || ((BlockState) front[1]).is(Blocks.SMOOTH_STONE)), gap = front != null && ((BlockState) front[1]).is(Blocks.COBBLESTONE);
                    if (front != null && ((BlockState) front[1]).is(Blocks.POLISHED_ANDESITE)) eyes.add(right);
                    if (front != null) assertFalse(((BlockState) front[1]).is(Blocks.DEEPSLATE) || ((BlockState) front[1]).is(Blocks.TUFF), "a dark mark in voxels of " + step);
                    if (pale && !in) runs++;
                    if (pale) in = true;
                    else if (gap) in = false;
                }
                heads = Math.max(heads, runs);
            }
            // They are 15 m apart: voxels of 9 m have room for the gaps of three of them.
            assertTrue(heads == 4 || heads == 3 && step*metres > 9, heads + " heads in voxels of " + step + " at " + metres + " m a block");
            if (step == 2) assertTrue(eyes.size() >= 6, "eyes at " + eyes);
            else assertEquals(Set.of(), eyes);
        }
    }

    /** What the far view is told to draw finer: every landmark but the pyramids, which are large and plain, and only as wide as it is. */
    @Test void theFarViewIsToldWhereTheyAre() throws Exception {
        for (double metres : new double[] {1, 1.3}) for (Landmark mark : Landmark.ALL) {
            MercatorGrid grid = ground(mark, metres);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
            List<io.earthplatform.minecraft.cubic.far.Far.Sight> sights = marks.sights();
            assertEquals(mark.id().startsWith("pyramid"), sights.isEmpty(), mark.id());
            if (sights.isEmpty()) continue;
            // The same places again past the edge of the world.
            for (var again : sights) assertEquals(0, Math.abs(Math.IEEEremainder(again.x() - at[0], grid.worldWidthBlocks())), 1, mark.id());
            assertEquals(sights.size(), sights.stream().distinct().count(), mark.id());
            java.util.function.Supplier<io.earthplatform.minecraft.cubic.far.Far.Sight> home = () -> marks.sights().stream().min(java.util.Comparator.comparingDouble(s -> Math.abs(s.x() - at[0]))).orElseThrow();
            var sight = home.get();
            // Nobody has looked for a summit yet: it may be anywhere near.
            assertEquals(Math.floor(at[0]), sight.x(), mark.id());
            assertEquals(Math.floor(at[1]), sight.z(), mark.id());
            assertTrue(sight.radius() <= (mark == CHRIST ? 200 : 101), mark.id() + ": " + sight.radius());
            // A letter is 14 m high with strokes of about 3, and is looked at from 2.6 km: those need voxels of 2 m, not of 8.
            assertEquals(mark.id().startsWith("hollywood") ? 2 : 1, sight.finer(), mark.id());
            if (mark != CHRIST) continue;
            // Once it is found, that place alone.
            Landmarks.Ground hill = (x, z) -> 100 - (int) Math.hypot(x - at[0] - 60, z - at[1] + 40)/4;
            marks.stamp((int) at[0] & ~15, (int) at[1] & ~15, 1, hill);
            sight = home.get();
            assertEquals(at[0] + 60, sight.x(), 4);
            assertEquals(at[1] - 40, sight.z(), 4);
            assertTrue(sight.radius() <= 22, "20 m: " + sight.radius());
        }
        Landmark sign = named("hollywood-sign-1");
        try (Scene scene = new Scene(sign, (dx, dz) -> 60)) {
            assertTrue(scene.city(false).sights().isEmpty(), "a world without landmarks has none");
            assertTrue(scene.city(true).sights().size() >= 9);
        }
    }

    /** The Sphinx lies in a hollow with a level floor, however the plateau rises behind it, and the ground round that stays. */
    @Test void theSphinxLiesInItsHollow() throws Exception {
        Landmark mark = named("great-sphinx");
        try (Scene scene = new Scene(mark, (dx, dz) -> 60 + Math.max(0, -dx)*.12)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            int floor = with.surfaceY(scene.x, scene.z);
            // Behind its rump and beside its flank, then out on the plateau.
            for (int[] at : new int[][] {{-80, 3}, {-50, 14}, {-40, -14}}) {
                int x = scene.x+at[0], z = scene.z+at[1];
                assertTrue(without.surfaceY(x, z) > floor + 3, "the plateau is higher there");
                assertTrue(cube(with, x, floor+1, z).isAir() && cube(with, x, without.surfaceY(x, z), z).isAir(), at[0] + " " + at[1]);
                assertFalse(cube(with, x, floor, z).isAir(), at[0] + " " + at[1]);
            }
            for (int[] at : new int[][] {{-90, 3}, {-50, 27}, {-60, -30}}) {
                int x = scene.x+at[0], z = scene.z+at[1], y = without.surfaceY(x, z);
                assertSame(cube(without, x, y, z), cube(with, x, y, z), at[0] + " " + at[1]);
                assertTrue(cube(with, x, y+4, z).isAir());
            }
        }
    }

    /** The temple beside the Sphinx stands on its slope, whichever way that falls: no wall hangs over it, and none is dug into it. */
    @Test void theTempleBesideTheSphinxStandsOnItsSlope() throws Exception {
        Landmark mark = named("great-sphinx");
        for (double[] slope : new double[][] {{.25, 0}, {-.25, 0}, {0, .3}, {0, -.06}, {0, -.3}, {.15, .15}, {0, 0}}) for (double metres : new double[] {1, 1.34}) try (Scene scene = new Scene(mark, metres, (dx, dz) -> 60 + dx*slope[0] + dz*slope[1], WorldCoverSource.GRASSLAND)) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            Landmarks alone = new Landmarks(scene.grid, SEA, List.of(mark));
            int walls = 0, seen = 0;
            boolean corner = false;
            for (int z = scene.z-52; z <= scene.z-10; z++) for (int x = scene.x-8; x <= scene.x+26; x++) {
                Landmarks.Column wall = alone.stamp(x & ~15, z & ~15, 1, (bx, bz) -> with.surfaceY(bx, bz)).cells[(z & 15)*16 + (x & 15)];
                if (wall == null || !wall.state(wall.top, CitySampling.NEAR).is(Blocks.CUT_SANDSTONE)) continue;
                walls++;
                corner |= x == scene.x+6 && z == scene.z-14;
                int ground = without.surfaceY(x, z);
                String where = slope[0] + ", " + slope[1] + ", " + metres + " m a block, at " + (x-scene.x) + " " + (z-scene.z);
                for (int y = ground; y <= wall.top; y++) assertFalse(cube(with, x, y, z).isAir(), where + " hangs over " + y);
                if (wall.top > ground) seen++;
                // Ground that lies higher stays as it was, over the wall and beside it.
                else for (int y = wall.top; y <= ground; y++) assertSame(cube(without, x, y, z), cube(with, x, y, z), where + " is dug in at " + y);
            }
            assertTrue(walls > 300/metres/metres, "" + walls);
            // The corner next to the hollow.
            assertEquals(metres == 1.34, corner);
            // Where it rises by that much to the north all of them are covered.
            assertTrue(slope[1] == -.3 ? seen == 0 : seen > walls/4, slope[0] + ", " + slope[1] + ": " + seen + " of " + walls + " walls are to be seen");
        }
    }
    /** In no size of block does it cut into the ground, not in the corner beside the hollow either, which does. */
    @Test void noWallOfTheTempleBesideTheSphinxCutsAtAnyScale() {
        Landmark mark = named("great-sphinx");
        IntStream.rangeClosed(866, 1500).parallel().forEach(thousandths -> {
            MercatorGrid grid = ground(mark, thousandths/1000.);
            double[] at = grid.toBlock(mark.latitude(), mark.longitude());
            int walls = 0;
            for (var entry : cells(grid, 1, mark).entrySet()) {
                Landmarks.Column wall = entry.getValue();
                // The statue is patched with the same stone, but lies south of it.
                if (((int) (long) entry.getKey() - at[1])*thousandths/1000 > -15 || !wall.state(wall.top, CitySampling.NEAR).is(Blocks.CUT_SANDSTONE)) continue;
                walls++;
                assertFalse(wall.cuts, () -> thousandths/1000. + " m a block, at " + ((entry.getKey() >> 32) - (long) Math.floor(at[0])) + " " + ((int) (long) entry.getKey() - (long) Math.floor(at[1])));
            }
            assertTrue(walls > 150, "" + walls);
        });
    }

    /** The rubble below the four heads lies on the slope and runs out into it. It cuts nothing away, and ends in no wall. */
    @Test void rushmoresRubbleRunsOutIntoTheSlope() {
        Landmark mark = named("mount-rushmore");
        MercatorGrid grid = home(mark);
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        double sin = Math.sin(Math.toRadians(mark.bearing())), cos = Math.cos(Math.toRadians(mark.bearing()));
        Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
        int loose = 0;
        for (double x = -56; x <= 34; x++) for (double z = 40; z <= 66; z++) {
            int bx = (int) Math.floor(at[0] + x*cos + z*sin), bz = (int) Math.floor(at[1] + x*sin - z*cos);
            Landmarks.Column c = marks.stamp(bx & ~15, bz & ~15, 1, FLAT).cells[(bz & 15)*16 + (bx & 15)];
            if (c == null || !c.yard()) continue;
            loose++;
            // A slope as steep as the model's, 12 m under it: at the edge nothing is left of those 12.
            int low = c.top - 12;
            Landmarks.Column on = c.on(low);
            if (on != null) assertTrue(on.top <= c.top && on.top > low, "at " + x + " " + z);
            if (z > 60 && on != null) assertTrue(on.top - low <= 2, on.top - low + " high at its edge at " + x);
            assertNull(c.on(c.top + 5), "it covers no higher ground");
        }
        assertTrue(loose > 1000, "" + loose);
    }

    /** What is dug away before Khafre's pyramid runs out into the plateau without an edge, and the ways of the map go on over it. */
    @Test void khafresCourtFadesIntoThePlateau() {
        Landmark mark = named("pyramid-of-khafre");
        MercatorGrid grid = home(mark);
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        int x = (int) Math.floor(at[0]), z = (int) Math.floor(at[1]), ground = SEA + 4 + 10, cut = 0;
        Landmarks marks = new Landmarks(grid, SEA, List.of(mark));
        Map<Long, Integer> heights = new HashMap<>();
        for (int dz = 100; dz <= 180; dz++) for (int dx = -115; dx <= 90; dx++) {
            Landmarks.Column c = marks.stamp(x+dx & ~15, z+dz & ~15, 1, FLAT).cells[(z+dz & 15)*16 + (x+dx & 15)];
            if (c != null) c = c.on(ground);
            // Not the pyramid, nor the ruin before it.
            if (c != null && !c.yard()) continue;
            heights.put(key(dx, dz), c == null ? ground : c.top);
            if (c != null && c.top < ground-5) cut++;
            if (c != null) assertTrue(c.paved(Blocks.DIRT_PATH.defaultBlockState()).state(c.top, CitySampling.NEAR).is(Blocks.DIRT_PATH) && c.state(c.top, CitySampling.NEAR).is(Blocks.SAND));
        }
        assertTrue(cut > 2000, "the plateau is dug away: " + cut);
        for (var entry : heights.entrySet()) for (long next : new long[] {entry.getKey() + (1L << 32), key((int) (entry.getKey() >> 32), (int) (long) entry.getKey() + 1)}) {
            Integer beside = heights.get(next);
            if (beside != null) assertTrue(Math.abs(beside - entry.getValue()) <= 2, (entry.getKey() >> 32) + " " + (int) (long) entry.getKey() + ": from " + entry.getValue() + " to " + beside);
        }
    }

    /** The same with a real way of the map across the court: it goes down into it and comes out again, in its own paving. */
    @Test void aWayOfTheMapCrossesKhafresCourt() throws Exception {
        Landmark mark = named("pyramid-of-khafre");
        try (Scene scene = new Scene(mark, (dx, dz) -> 60 + Math.clamp(dz-85, 0, 40)*.25, way(mark, "path", -160, 128, 160, 128))) {
            CityEarthGenerator with = scene.city(true), without = scene.city(false);
            Landmarks alone = new Landmarks(scene.grid, SEA, List.of(mark));
            int dug = 0, sand = 0;
            for (int dx = -90; dx <= 70; dx++) for (int dz : new int[] {128, 140}) {
                int x = scene.x+dx, z = scene.z+dz, ground = without.surfaceY(x, z);
                Landmarks.Column c = alone.stamp(x & ~15, z & ~15, 1, (bx, bz) -> with.surfaceY(bx, bz)).cells[(z & 15)*16 + (x & 15)];
                if (c == null || !c.yard() || (c = c.on(ground)) == null || c.top >= ground) continue;
                BlockState there = cube(with, x, c.top, z);
                assertTrue(cube(with, x, c.top+1, z).isAir(), dx + " " + dz);
                if (dz == 128) { assertSame(cube(without, x, ground, z), there, "the way at " + dx); assertFalse(there.is(Blocks.SAND)); dug++; }
                else { assertTrue(there.is(Blocks.SAND), dx + ": " + there); sand++; }
            }
            assertTrue(dug > 50 && sand > 50, dug + " blocks of the way are dug in, beside " + sand + " of sand");
        }
    }
    /** A way on the map between two places, in blocks from a landmark's coordinates. */
    private static byte[] way(Landmark mark, String kind, int dx, int dz, int endX, int endZ) {
        MercatorGrid grid = home(mark);
        double[] at = grid.toBlock(mark.latitude(), mark.longitude());
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            double tile = (at[i & 1]/grid.worldWidthBlocks() + .5)*16384;
            out[i] = (int) Math.round((tile - Math.floor(tile) + new int[] {dx, dz, endX, endZ}[i]/grid.worldWidthBlocks()*16384)*4096);
        }
        return CityFixture.road("", kind, out[0], out[1], out[2], out[3]);
    }

    /** At every size, each voxel of a landmark shares a side with others that lead down to its foot. */
    @Test void noPartFloats() {
        Landmark.ALL.parallelStream().forEach(mark -> {
            for (double metresPerBlock : scales(mark)) for (int step = 1; step <= 64; step *= 2) {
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
                // The first three are seen in all of them, the others at least in those of 8 blocks up to 11 m.
                assertTrue(!cells.isEmpty() || REST.contains(mark) && (step > 8 || step*metresPerBlock*Math.cos(Math.toRadians(mark.latitude())) > 11), mark.id() + " in voxels of " + step + " at " + metresPerBlock);
                int left = open.values().stream().mapToInt(Set::size).sum();
                assertEquals(0, left, mark.id() + " in voxels of " + step + " at " + metresPerBlock);
            }
        });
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
