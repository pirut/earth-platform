package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which of the map's tall thin buildings are wind turbines, and what is drawn in their place. The heights, widths and distances
 * are those of real ones in the map's tiles, read on 2026-12-31.
 */
class TurbinesTest {
    @TempDir Path save;

    @BeforeAll static void bootstrap() throws Exception { CityStyleFixtureTest.bootstrap(); }

    /** One tile's grid on the equator, where the fixtures are. */
    private static final double UNIT = 40075017.0/16384/4096;
    private static final int MIDDLE = 8192;

    /** Buildings by metres from the northwest corner of the middle tile, sorted into the tiles they reach. */
    private static final class Town {
        private final Map<Long, List<byte[]>> tiles = new HashMap<>();
        Town round(double x, double z, int height, double wide, int corners) {
            int[] ring = new int[corners*2];
            for (int i = 0; i < corners; i++) {
                double turn = 2*Math.PI*(i+.5)/corners;
                ring[i*2] = (int) Math.round((x + wide/2*Math.cos(turn))/UNIT);
                ring[i*2+1] = (int) Math.round((z + wide/2*Math.sin(turn))/UNIT);
            }
            return add(height, ring);
        }
        Town house(double x, double z) {
            int a = (int) Math.round(x/UNIT), b = (int) Math.round(z/UNIT);
            return add(8, a, b, a+16, b, a+16, b+14, a, b+14);
        }
        Town village(double x, double z, int count) {
            for (int i = 0; i < count; i++) house(x + 60*Math.cos(i*2.4) + i, z + 60*Math.sin(i*2.4));
            return this;
        }
        private Town add(int height, int... ring) {
            for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
                int[] own = ring.clone();
                boolean in = false;
                for (int k = 0; k < own.length; k += 2) {
                    own[k] -= i*4096;
                    own[k+1] -= j*4096;
                    in |= own[k] > -64 && own[k] < 4160 && own[k+1] > -64 && own[k+1] < 4160;
                }
                if (in) tiles.computeIfAbsent((long) i << 32 | j & 0xffffffffL, k -> new ArrayList<>()).add(CityFixture.building(height, own));
            }
            return this;
        }
        Path write(Path save) throws Exception {
            for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++)
                CityFixture.write(save, MIDDLE+i, MIDDLE+j, CityFixture.join(tiles.getOrDefault((long) i << 32 | j & 0xffffffffL, List.of()).toArray(byte[][]::new)));
            return save;
        }
        /** How many of all that are drawn as turbines. */
        int turbines(Path root) throws Exception {
            var source = new CitySource(write(Files.createTempDirectory(root, "town")), new MercatorGrid(1), false);
            var found = new java.util.HashSet<Long>();
            for (int z = -2400; z < 2900; z += 400) for (int x = -2400; x < 2900; x += 400)
                for (var t : source.turbines(x, z, 128, 200)) found.add(t.id());
            return found.size();
        }
    }

    @Test void windFarmsAreKnownByTheirShapeAndTheirOwnKind() throws Exception {
        // By Delfzijl in Groningen, the row on the N33 at Meeden, the Beemster, Antwerp's harbour and Lorraine.
        assertEquals(3, new Town().round(600, 600, 213, 4.8, 8).round(600, 1155, 213, 5, 8).round(610, 1755, 213, 5.2, 8).village(690, 600, 4).turbines(save));
        assertEquals(2, new Town().round(600, 600, 198, 4.4, 8).round(780, 1035, 198, 4.4, 8).turbines(save));
        assertEquals(4, new Town().round(600, 600, 56, 3.6, 6).round(600, 840, 56, 3.6, 8).round(840, 600, 56, 3.6, 8).round(840, 840, 56, 3.6, 8).house(615, 600).turbines(save));
        assertEquals(2, new Town().round(600, 600, 100, 4.1, 8).round(1000, 900, 100, 6.9, 10).turbines(save));
        assertEquals(2, new Town().round(600, 600, 145, 7.5, 12).round(1600, 1250, 145, 7.3, 12).turbines(save));
        // And with a tile's edge between them, or another tile's whole width beside them.
        assertEquals(2, new Town().round(-300, 600, 145, 7.5, 12).round(300, 600, 145, 7.3, 12).turbines(save));
        assertEquals(2, new Town().round(2, 2, 145, 7.5, 12).round(-700, -700, 145, 7.3, 12).turbines(save));
    }

    @Test void chimneysMastsAndLighthousesStayAsTheyAre() throws Exception {
        // Three chimneys of one height at Zollverein in Essen, 273 to 595 m apart, with 16 to 31 buildings about each.
        assertEquals(0, new Town().round(600, 600, 98, 5.3, 8).round(780, 805, 98, 7.1, 8).round(200, 580, 98, 7.1, 8)
                .village(600, 600, 16).village(780, 805, 31).village(200, 580, 16).turbines(save));
        // One of another height near by: Knapsack has 100, 110 and 120 m. Alone: at Zelzate, with four buildings.
        assertEquals(0, new Town().round(600, 600, 100, 5.3, 8).round(900, 600, 110, 7.5, 10).round(600, 900, 120, 7.2, 11).turbines(save));
        assertEquals(0, new Town().round(600, 600, 102, 7.5, 9).village(600, 600, 4).turbines(save));
        // Two chimneys of one power station stand closer together than any two turbines.
        assertEquals(0, new Town().round(600, 600, 150, 8, 12).round(690, 600, 150, 8, 12).turbines(save));
        // Masts alone in open land: De Lange Neel, the Wieringermeer and Hoogersmilde. Nothing but the lack of a second one tells them from a turbine.
        for (int[] mast : new int[][] {{123, 64}, {208, 55}, {303, 110}}) assertEquals(0, new Town().round(600, 600, mast[0], mast[1]/10.0, 8).house(640, 640).turbines(save));
        // Lattice masts have four corners, also where there are several.
        assertEquals(0, new Town().round(600, 600, 127, 8, 4).round(980, 600, 127, 8, 4).turbines(save));
        // Lighthouses: Westhoofd, Eierland, Arngast, and two alike on one shore.
        for (int[] light : new int[][] {{52, 90}, {53, 80}, {37, 60}}) assertEquals(0, new Town().round(600, 600, light[0], light[1]/10.0, 12).turbines(save));
        assertEquals(0, new Town().round(600, 600, 68, 7.1, 12).round(1100, 600, 68, 7.1, 12).turbines(save));
        // A water tower, a silo.
        assertEquals(0, new Town().round(600, 600, 50, 14, 16).round(1100, 600, 50, 14, 16).turbines(save));
        // The three radio towers at Hario in Japan, in open land 300 m from each other.
        assertEquals(0, new Town().round(600, 600, 136, 11.6, 8).round(773, 352, 136, 11.6, 8).round(473, 328, 136, 11.6, 8).house(640, 640).turbines(save));
        // Magnitogorsk: three chimneys of its power station, and a row of thin ones with four to nine buildings about each.
        assertEquals(0, new Town().round(600, 600, 150, 12.6, 16).round(428, 588, 150, 12.8, 13).round(526, 560, 150, 12.8, 16).turbines(save));
        // The thin ones have five, four, six, eight and five about them. If five were let through, three of them would be turbines.
        Town row = new Town().round(600, 600, 50, 3.9, 8).round(513, 578, 50, 3.9, 8).round(497, 484, 50, 4, 8).round(514, 417, 50, 4, 8).round(576, 338, 50, 3.9, 8);
        for (int[] at : new int[][] {{367, 422}, {394, 359}, {398, 435}, {427, 396}, {450, 328}, {454, 253}, {523, 666}, {567, 738}, {573, 224}, {580, 660}, {587, 428}, {659, 616}})
            row.house(at[0]-5, at[1]-4);
        assertEquals(0, row.turbines(save));
        // So one at Delfzijl, with five small buildings in its yard, stays a pole.
        assertEquals(0, new Town().round(600, 600, 100, 5, 8).round(1100, 600, 100, 5, 8).village(600, 600, 5).turbines(save));
    }

    /** A thin round pole of 100 m in the grid of one tile, {@code metre} metres to a unit. */
    private static byte[] pole(double x, double y, double metre) {
        int[] ring = new int[16];
        for (int i = 0; i < 8; i++) {
            ring[i*2] = (int) Math.round(x + 2.5/metre*Math.cos(Math.PI*(i+.5)/4));
            ring[i*2+1] = (int) Math.round(y + 2.5/metre*Math.sin(Math.PI*(i+.5)/4));
        }
        return CityFixture.building(100, ring);
    }
    private static double metre(int ty) { return UNIT/Math.cosh(Math.PI*(1 - 2*(ty+.5)/16384)); }
    private static int row(double latitude) {
        return (int) ((.5 - Math.log(Math.tan(Math.PI/4 + Math.toRadians(latitude)/2))/(2*Math.PI))*16384);
    }
    /** Writes the tiles about one, empty but for those given by how far they are from it, in columns and rows. */
    private static CitySource source(Path save, int tx, int ty, Map<List<Integer>, byte[]> full) throws Exception {
        for (int j = -4; j <= 4; j++) for (int i = -4; i <= 4; i++)
            CityFixture.write(save, Math.floorMod(tx+i, 16384), ty+j, CityFixture.join(full.containsKey(List.of(i, j)) ? new byte[][] {full.get(List.of(i, j))} : new byte[0][]));
        return new CitySource(save, new MercatorGrid(1), false);
    }
    /** What a source has round a place in a tile's grid. */
    private static int at(CitySource source, double tx, double ty, double x, double y) {
        double world = new MercatorGrid(1).worldWidthBlocks();
        return source.turbines((int) (((tx + x/4096)/16384 - .5)*world) - 8, (int) (((ty + y/4096)/16384 - .5)*world) - 8, 16, 20).size();
    }

    @Test void farNorthThereIsAWholeTileBetweenTwoOfAFarm() throws Exception {
        // By Tromso a tile is 837 m wide.
        int ty = row(70), tx = 9000;
        double metre = metre(ty);
        for (int[] to : new int[][] {{2, 0}, {0, 2}, {-2, 0}, {0, -2}}) {
            var source = source(Files.createTempDirectory(save, "north"), tx, ty, Map.of(List.of(0, 0), pole(2000, 2000, metre), List.of(to[0], to[1]),
                    pole(to[0] == 0 ? 2000 : to[0] < 0 ? 3200 : 800, to[1] == 0 ? 2000 : to[1] < 0 ? 3200 : 800, metre)));
            assertEquals(1, at(source, tx, ty, 2000, 2000), to[0] + " " + to[1]);
            assertEquals(1, at(source, tx+to[0], ty+to[1], to[0] == 0 ? 2000 : to[0] < 0 ? 3200 : 800, to[1] == 0 ? 2000 : to[1] < 0 ? 3200 : 800));
        }
    }

    @Test void twoOfAFarmAreAsFarFromEachOtherEitherWay() throws Exception {
        // 1,500 m to the south at 65 degrees, give or take a metre. A metre is more units at one than at the other.
        int ty = row(65), tx = 9000, yes = 0, no = 0;
        double metre = metre(ty);
        for (int off = -6; off <= 6; off++) {
            double y = 1000 + 1500/metre + off - 4096;
            int down = 1;
            while (y >= 4096) { y -= 4096; down++; }
            var source = source(Files.createTempDirectory(save, "far"), tx, ty, Map.of(List.of(0, 0), pole(2000, 1000, metre), List.of(0, down), pole(2000, y, metre)));
            int one = at(source, tx, ty, 2000, 1000), other = at(source, tx, ty+down, 2000, y);
            assertEquals(one, other, "at " + off);
            if (one == 0) no++; else yes++;
        }
        assertTrue(yes > 0 && no > 0, yes + " " + no);
    }

    @Test void theWorldGoesOnPastTheLastMeridian() throws Exception {
        double metre = metre(MIDDLE), world = new MercatorGrid(1).worldWidthBlocks();
        var source = source(save, 16383, MIDDLE, Map.of(List.of(0, 0), pole(3900, 600, metre), List.of(1, 0), pole(600, 600, metre)));
        // Each where it is, and by the other edge of the map, where the same place comes again.
        for (double around : new double[] {0, 16384, -16384}) {
            assertEquals(1, at(source, 16383+around, MIDDLE, 3900, 600), "west of it " + around);
            assertEquals(1, at(source, around, MIDDLE, 600, 600), "east of it " + around);
        }
        // Both by one square over the line.
        assertEquals(2, source.turbines((int) (world/2) - 200, (int) (600*metre) - 100, 600, 0).size());
    }

    private static void loseTheWestern(Path save) throws Exception { lose(save, MIDDLE-1, MIDDLE); }

    /** Deletes the file of one tile. Its column is the name of its folder: the path to the world has digits too, and any. */
    private static void lose(Path save, int tx, int ty) throws Exception {
        try (var files = Files.walk(save)) {
            List<Path> lost = files.filter(Files::isRegularFile).filter(f -> {
                Path file = save.relativize(f);
                return file.getNameCount() > 1 && file.getName(file.getNameCount()-2).toString().equals(tx + "") && file.getFileName().toString().startsWith(ty + ".");
            }).toList();
            assertEquals(1, lost.size());
            Files.delete(lost.getFirst());
        }
    }

    @Test void aMissingTileHoldsUpOnlyWhatItCouldChange() throws Exception {
        double metre = metre(MIDDLE);
        // The next one of the farm is in the same tile. That to the west, which is as near, can't be had.
        byte[] two = CityFixture.join(pole(300, 2000, metre), pole(1500, 2000, metre));
        var source = source(save, MIDDLE, MIDDLE, Map.of(List.of(0, 0), two));
        loseTheWestern(save);
        assertEquals(1, at(source, MIDDLE, MIDDLE, 300, 2000));
        // Or it is in the tile to the south, which is further off than the missing one.
        Path south = Files.createTempDirectory(save, "south");
        source = source(south, MIDDLE, MIDDLE, Map.of(List.of(0, 0), pole(300, 3600, metre), List.of(0, 1), pole(300, 500, metre)));
        loseTheWestern(south);
        assertEquals(1, at(source, MIDDLE, MIDDLE, 300, 3600));
        // Alone as far as anyone knows: that has to wait.
        Path other = Files.createTempDirectory(save, "one");
        source = source(other, MIDDLE, MIDDLE, Map.of(List.of(0, 0), pole(300, 2000, metre)));
        loseTheWestern(other);
        CitySource waits = source;
        assertThrows(io.earthplatform.geography.MissingTerrainException.class, () -> at(waits, MIDDLE, MIDDLE, 300, 2000));
        // And once it is there, so is the answer.
        CityFixture.write(other, MIDDLE-1, MIDDLE, pole(3000, 2000, metre));
        assertEquals(1, at(waits, MIDDLE, MIDDLE, 300, 2000));
        // A yard that is too full stays so, whatever is in the missing tile.
        Path full = Files.createTempDirectory(save, "full");
        byte[][] houses = new byte[6][];
        for (int i = 0; i < 5; i++) houses[i] = CityFixture.building(8, new int[] {200, 1900+i*40, 216, 1900+i*40, 216, 1914+i*40, 200, 1914+i*40});
        houses[5] = two;
        source = source(full, MIDDLE, MIDDLE, Map.of(List.of(0, 0), CityFixture.join(houses)));
        loseTheWestern(full);
        assertEquals(0, at(source, MIDDLE, MIDDLE, 300, 2000));
    }

    @Test void aMissingTileJustOutOfReachHoldsNothingUp() throws Exception {
        // By 65 degrees north one metre is more units at the top of a tile than at its bottom, where this one stands.
        int y = 3900, tx = 9000, found = 0;
        for (int ty = row(65); ty < row(65)+400 && found < 3; ty++) {
            double metre = 40075017/Math.cosh(Math.PI*(1 - 2*(ty + y/4096.0)/16384))/16384/4096, above = 40075017/Math.cosh(Math.PI*(1 - 2*(ty + y/8192.0)/16384))/16384/4096;
            int x = (int) Math.ceil(150.002/metre);
            if (x*metre > 150.03 || x*above > 150) continue;
            found++;
            Path root = Files.createTempDirectory(save, "edge");
            var source = source(root, tx, ty, Map.of(List.of(0, 0), CityFixture.join(pole(x, y, metre), pole(x + 400/metre, y, metre))));
            assertEquals(1, at(source, tx, ty, x, y));
            lose(root, tx-1, ty);
            assertEquals(1, at(new CitySource(root, new MercatorGrid(1), false), tx, ty, x, y), "at " + x*metre + " m");
        }
        assertEquals(3, found);
    }

    @Test void nobodyStandsInATowerAndAnybodyUnderTheBlades() throws Exception {
        nobodyStandsInATower(CityStyleFixtureTest.land());
    }

    @Test void nobodyStandsInATowerOnASlope() throws Exception {
        // Two blocks down and more from one side of the tower to the other.
        nobodyStandsInATower(new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, -.2, .2, (x, z) -> 300 + (x + 22264)*2,
                (x, z) -> io.earthplatform.geography.globe.WorldCoverSource.BUILT_UP));
    }

    private void nobodyStandsInATower(EarthShorelineTest.SyntheticWorld on) throws Exception {
        farm();
        try (var land = on) {
            CityEarthGenerator with = city(land, save, true), without = city(land, save, false);
            for (int[] foot : new int[][] {{3, 402}, {403, 402}, {403, 1}}) {
                int inside = 0;
                for (int z = foot[1]-45; z <= foot[1]+45; z++) for (int x = foot[0]-6; x <= foot[0]+6; x++) {
                    boolean tower = false;
                    // The house further off can have white walls too.
                    for (int y = with.surfaceY(x, z)+1, k = 0; k < 2 && Math.abs(z-foot[1]) <= 6; k++, y++) tower |= with.generate(x >> 4, y >> 4, z >> 4, new ArrayList<>(),
                            new ArrayList<>(), new ArrayList<>(), new ArrayList<>()).getBlockState(x & 15, y & 15, z & 15).is(Blocks.WHITE_CONCRETE);
                    if (tower) inside++;
                    assertEquals(tower ? CityPlan.NO_FOOTING : without.footing(x, z), with.footing(x, z), (x-foot[0]) + " " + (z-foot[1]));
                }
                assertTrue(inside >= 4 && inside <= 25, "tower of " + inside);
            }
        }
    }

    // ---- what is drawn: a farm with one on the corner of four tiles, and one whose blades reach over a road

    private static final int HIGH = 120;

    private Path farm() throws Exception {
        Town town = new Town().round(3, 402, HIGH, 4.5, 8).round(403, 402, HIGH, 4.5, 8).round(403, 1.5, HIGH, 4.5, 8).house(425, 415);
        town.write(save);
        CityFixture.write(save, MIDDLE, MIDDLE, CityFixture.join(CityFixture.join(town.tiles.get(0L).toArray(byte[][]::new)),
                CityFixture.road("", "primary", 500, 720, 900, 720)));
        return save;
    }

    private static CityEarthGenerator city(EarthShorelineTest.SyntheticWorld land, Path save, boolean turbines) throws Exception {
        CityEarthGenerator city = CityStyleFixtureTest.city(land, save, CityEarthGenerator.Style.STREETS_V4);
        if (!turbines) {
            var field = CityEarthGenerator.class.getDeclaredField("turbines");
            field.setAccessible(true);
            field.set(city, null);
        }
        return city;
    }

    private static BlockState[] blocks(CityEarthGenerator city, int cx, int cz, int low, int high) {
        BlockState[] out = new BlockState[(high-low)*4096];
        for (int cy = low; cy < high; cy++) {
            LevelChunkSection section = city.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            for (int i = 0; i < 4096; i++) out[(cy-low)*4096 + i] = section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
        }
        return out;
    }

    @Test void aTurbineHasATowerAHeadAndThreeBladesAndNothingUnderThemChanges() throws Exception {
        farm();
        try (var land = CityStyleFixtureTest.land()) {
            CityEarthGenerator with = city(land, save, true), without = city(land, save, false);
            for (int[] foot : new int[][] {{3, 402}, {403, 402}, {403, 1}}) {
                int ground = with.surfaceY(foot[0], foot[1]), low = ground-8 >> 4, high = (ground+HIGH+8 >> 4) + 1, top = 0, nearest = 99, furthest = 0, white = 0;
                int[] widths = new int[HIGH+1];
                for (int cz = foot[1]-48 >> 4; cz <= foot[1]+48 >> 4; cz++) for (int cx = foot[0]-16 >> 4; cx <= foot[0]+16 >> 4; cx++) {
                    BlockState[] a = blocks(with, cx, cz, low, high), b = blocks(without, cx, cz, low, high);
                    for (int i = 0; i < a.length; i++) {
                        int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4 & 15), y = (low << 4) + (i >> 8), up = y-ground;
                        double off = Math.max(Math.abs(x-foot[0]), Math.abs(z-foot[1]));
                        if (a[i] == b[i]) continue;
                        if (a[i].isAir()) {
                            assertTrue(off <= 4, () -> "only the pole goes: " + x + " " + y + " " + z);
                            continue;
                        }
                        if (off <= 4 && (y <= with.surfaceY(x, z) || a[i].canBeReplaced())) continue; // the ground that the pole stood in, and its grass
                        assertSame(Blocks.WHITE_CONCRETE, a[i].getBlock(), "was " + b[i] + " at " + (x-foot[0]) + " " + up + " " + (z-foot[1]));
                        assertFalse(a[i].isRandomlyTicking() || a[i].ignitedByLava() || a[i].hasBlockEntity());
                        white++;
                        top = Math.max(top, up);
                        assertTrue(up <= HIGH, "never higher than the map says");
                        if (off <= 3) widths[up]++;
                        else {
                            assertTrue(up >= HIGH/3, "blades keep well off the ground");
                            furthest = Math.max(furthest, Math.abs(z-foot[1]));
                            nearest = Math.min(nearest, up);
                        }
                    }
                }
                assertTrue(top > HIGH*.8, "top " + top);
                assertTrue(furthest >= 30 && furthest <= 41, "blades " + furthest);
                assertTrue(nearest <= HIGH*.55, "one blade at least goes down: " + nearest);
                assertTrue(widths[2] > widths[70] && widths[70] > 0, "it tapers");
                assertTrue(white < 1500, "slim: " + white);
            }
        }
    }

    @Test void itIsTheSameInAnyOrderAndFromAnyThread() throws Exception {
        farm();
        try (var land = CityStyleFixtureTest.land()) {
            CityEarthGenerator first = city(land, save, true), second = city(land, save, true);
            List<int[]> chunks = new ArrayList<>();
            for (int cz = -4; cz <= 28; cz++) for (int cx : new int[] {-1, 0, 24, 25}) if (cz <= 3 || cz >= 21) chunks.add(new int[] {cx, cz});
            int low = first.surfaceY(3, 402) >> 4, high = low + (HIGH >> 4) + 2;
            Map<List<Integer>, BlockState[]> all = new HashMap<>();
            for (int[] c : chunks) all.put(List.of(c[0], c[1]), blocks(first, c[0], c[1], low, high));
            Collections.shuffle(chunks, new Random(5));
            try (var pool = Executors.newFixedThreadPool(4)) {
                List<Future<?>> running = new ArrayList<>();
                for (int[] c : chunks) running.add(pool.submit(() -> assertArrayEquals(all.get(List.of(c[0], c[1])), blocks(second, c[0], c[1], low, high))));
                for (Future<?> f : running) f.get();
            }
            assertTrue(all.values().stream().flatMap(java.util.Arrays::stream).anyMatch(s -> s.is(Blocks.WHITE_CONCRETE)));
        }
    }

    /** All that is not air at a level round a place, by its lowest corner. */
    private static Map<List<Integer>, Voxel> distant(CityEarthGenerator city, int level, int x, int z, boolean compact) {
        int wide = 16 << level;
        Map<List<Integer>, Voxel> out = new HashMap<>();
        for (int cz = Math.floorDiv(z-64, wide); cz <= Math.floorDiv(z+64, wide); cz++) for (int cx = Math.floorDiv(x-16, wide); cx <= Math.floorDiv(x+16, wide); cx++) {
            FarColumn column = new FarColumn();
            if (compact) city.farColumnCompact(level, cx, cz, column); else city.farColumn(level, cx, cz, column);
            if (column.packet != null) column.sections.addAll(column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()));
            for (int s = 0; s < column.sections.size(); s++) if (column.sections.get(s) != null) for (int i = 0; i < 4096; i++) {
                BlockState state = column.sections.get(s).getBlockState(i & 15, i >> 8, i >> 4 & 15);
                if (!state.isAir()) out.put(List.of((cx*16 + (i & 15)) << level, ((column.bottom+s)*16 + (i >> 8)) << level, (cz*16 + (i >> 4 & 15)) << level),
                        new Voxel(state, column.drops[i & 255]));
            }
        }
        return out;
    }
    private record Voxel(BlockState state, short drop) {}

    @Test void farLevelsHaveTheSameTurbineAndTheSameGround() throws Exception {
        farm();
        try (var land = CityStyleFixtureTest.land()) {
            CityEarthGenerator with = city(land, save, true), without = city(land, save, false);
            int[] foot = {403, 402};
            // Its blocks near by.
            int ground = with.surfaceY(foot[0], foot[1]), low = ground >> 4;
            List<int[]> near = new ArrayList<>();
            for (int cz = foot[1]-48 >> 4; cz <= foot[1]+48 >> 4; cz++) for (int cx = foot[0]-8 >> 4; cx <= foot[0]+8 >> 4; cx++) {
                BlockState[] a = blocks(with, cx, cz, low, low+10);
                for (int i = 0; i < a.length; i++) if (a[i].is(Blocks.WHITE_CONCRETE) && (low << 4) + (i >> 8) > ground+20)
                    near.add(new int[] {(cx << 4) + (i & 15), (low << 4) + (i >> 8), (cz << 4) + (i >> 4 & 15)});
            }
            for (int level = 1; level <= 3; level++) for (boolean compact : new boolean[] {false, true}) {
                int step = 1 << level, voxels = 0;
                var a = distant(with, level, foot[0], foot[1], compact);
                var b = distant(without, level, foot[0], foot[1], compact);
                List<int[]> white = new ArrayList<>();
                for (var entry : a.entrySet()) {
                    int x = entry.getKey().get(0), y = entry.getKey().get(1), z = entry.getKey().get(2);
                    if (entry.getValue().state.is(Blocks.WHITE_CONCRETE)) { white.add(new int[] {x, y, z}); continue; }
                    boolean foots = Math.abs(x+step/2 - foot[0]) <= 4+step && Math.abs(z+step/2 - foot[1]) <= 4+step;
                    if (!foots) assertEquals(b.get(entry.getKey()), entry.getValue(), "level " + level + " ground at " + entry.getKey());
                }
                for (var key : b.keySet()) if (Math.abs(key.get(0)+step/2 - foot[0]) > 4+step || Math.abs(key.get(2)+step/2 - foot[1]) > 4+step)
                    assertTrue(a.containsKey(key), "level " + level + " lost " + key);
                for (int[] v : white) {
                    voxels++;
                    assertTrue(near.stream().anyMatch(n -> close(n, v, step)) || v[1] < ground+24, () -> "nothing of it is there: " + v[0] + " " + v[1] + " " + v[2]);
                }
                for (int[] n : near) assertTrue(white.stream().anyMatch(v -> close(n, v, step)), "level of " + step + " m lost a part at " + n[0] + " " + n[1] + " " + n[2]);
                assertTrue(voxels > 0);
            }
        }
    }
    private static boolean close(int[] n, int[] v, int step) {
        for (int i = 0; i < 3; i++) if (n[i] < v[i]-step || n[i] >= v[i]+2*step) return false;
        return true;
    }

    @Test void olderStylesKeepThePole() throws Exception {
        farm();
        try (var land = CityStyleFixtureTest.land()) {
            CityEarthGenerator old = CityStyleFixtureTest.city(land, save, CityEarthGenerator.Style.HORIZON_V3);
            assertNull(old.landmarks(400, 400, 1));
            assertFalse(old.farFingerprint().contains("turbines"));
            CityEarthGenerator now = city(land, save, true);
            assertNotNull(now.landmarks(400, 400, 1));
            assertTrue(now.farFingerprint().contains("turbines=v1"));
        }
    }

    @Test void theModelIsNeverHigherThanTheMapSaysAndStaysWithinItsReach() {
        for (int height : new int[] {45, 56, 100, 145, 213, 260}) for (int pose = 0; pose < Turbines.POSES; pose++) {
            LandmarkModel model = Turbines.model(height, pose);
            assertTrue(model.top <= height + .5 && model.top > height*.8, height + " " + pose + " " + model.top);
            assertTrue(Math.max(model.maxX(), -model.minX) <= height/3.0 + 2.5);
            assertTrue(Math.hypot(model.maxX(), Math.max(model.maxZ(), -model.minZ)) + 1 < 100);
        }
    }

    @Test void bladesAreStraightAtEveryHeightAndLevel() {
        for (int height = 45; height <= 260; height += 5) for (int pose = 0; pose < Turbines.POSES; pose++) for (int step = 1; step <= 8; step *= 2) {
            LandmarkModel model = Turbines.model(height, pose);
            Landmarks marks = new Landmarks(new MercatorGrid(1), EarthGenerator.SEA,
                    List.of(new Landmark("turbine", 0, 0, 270, Landmark.Footing.MAST, 100, 0, 0, 0, 0, () -> model, (x, z) -> false)));
            int width = 16*step, ground = EarthGenerator.SEA;
            double blade = height/3.0, hub = height-blade;
            boolean[] tips = new boolean[3];
            for (int cz = Math.floorDiv(-96, width); cz <= 96/width; cz++) for (int cx = Math.floorDiv(-16, width); cx <= 16/width; cx++) {
                Landmarks.Stamp stamp = marks.stamp(cx*width, cz*width, step, (x, z) -> ground);
                if (stamp != null) for (int i = 0; i < 256; i++) {
                    Landmarks.Column c = stamp.cells[i];
                    if (c == null) continue;
                    double z = cz*width + ((i >> 4) + .5)*step - .5;
                    for (int y = Math.floorDiv(ground, step)*step; y < ground + height + 8; y += step) {
                        if (c.over(y) || c.under(y) || c.state(y, CitySampling.NEAR) == null) continue;
                        // North is to the right of what faces west.
                        double up = c.shown(y) - ground - 1 + (step == 1 ? .5 : 0), least = Math.hypot(z, up-hub) - height*.04 - 2;
                        for (int k = 0; k < 3; k++) {
                            double turn = Math.toRadians(120*k + 120.0*pose/Turbines.POSES), tx = -Math.sin(turn)*blade, ty = Math.cos(turn)*blade;
                            double t = Math.clamp((z*tx + (up-hub)*ty)/(blade*blade), 0, 1), off = Math.hypot(z-t*tx, up-hub-t*ty);
                            least = Math.min(least, off - height*.0085);
                            tips[k] |= Math.hypot(z-tx, up-hub-ty) < 1.5*step + 1;
                        }
                        if (!c.grounded) assertTrue(least <= 1.1*step + .8, height + " m, pose " + pose + ", voxels of " + step + ": " + z + " " + up + " is off by " + least);
                    }
                }
            }
            assertTrue(tips[0] && tips[1] && tips[2], height + " m, pose " + pose + ", voxels of " + step + ": a tip is gone");
        }
    }

    @Test void itIsMadeOfWhatStaysAsItIs() {
        for (LandmarkModel.Matter matter : Turbines.model(120, 0).matters)
            assertTrue(matter.near().isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) && !matter.near().isRandomlyTicking());
    }
}
