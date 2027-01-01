package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Houses beside streets that have none on the map, by hand-drawn tiles in the units of a tile, some half a metre here. */
class CityInfillTest {
    private static final int TX = 9610, TY = 6759;
    @TempDir Path save;

    /** A town that is built up everywhere and 15 m high, unless it is told otherwise. */
    private static class Place implements CityInfill.Town {
        double high = 15;
        boolean built = true, sent = true, refused, kept;
        int asked;
        @Override public boolean builtUp(double latitude, double longitude) {
            asked++;
            if (refused) throw new RefusedDataException("land cover was refused", null);
            return built;
        }
        @Override public DoubleBinaryOperator heights(double south, double west, double north, double east) {
            if (!sent) throw new MissingTerrainException("on its way");
            return (latitude, longitude) -> high;
        }
        @Override public boolean kept(double latitude, double longitude) { return kept; }
    }

    /** Streets every 120 units one way and 400 the other, as the small blocks of Giza lie. */
    private static List<byte[]> streets(int from, int to) {
        List<byte[]> layers = new ArrayList<>();
        for (int i = from; i <= to; i += 120) layers.add(CityFixture.road("", "minor", -64, i, 4160, i));
        for (int i = 200; i < 4096; i += 400) layers.add(CityFixture.road("", "tertiary", i, from, i, to));
        return layers;
    }
    private static CityTile tile(List<byte[]> layers) throws Exception { return CityTile.read(CityFixture.join(layers.toArray(byte[][]::new)), true, true); }
    private CityInfill infill(CityInfill.Town town, String country) { return new CityInfill(save, town, (latitude, longitude) -> country); }

    private static Path2D path(CityTile.Building b) {
        Path2D.Double path = new Path2D.Double();
        int[] r = b.rings().getFirst();
        path.moveTo(r[0], r[1]);
        for (int i = 2; i < r.length; i += 2) path.lineTo(r[i], r[i + 1]);
        path.closePath();
        return path;
    }
    private static double size(Area area) {
        double sum = 0;
        double[] at = new double[6];
        double x = 0, y = 0, sx = 0, sy = 0;
        for (var it = area.getPathIterator(null); !it.isDone(); it.next()) {
            int kind = it.currentSegment(at);
            if (kind == java.awt.geom.PathIterator.SEG_CLOSE) { at[0] = sx; at[1] = sy; }
            if (kind == java.awt.geom.PathIterator.SEG_MOVETO) { sx = at[0]; sy = at[1]; } else sum += x * at[1] - at[0] * y;
            x = at[0];
            y = at[1];
        }
        return Math.abs(sum) / 2;
    }
    private static List<String> text(List<CityTile.Building> houses) { return houses.stream().map(b -> b.height() + Arrays.toString(b.rings().getFirst())).toList(); }

    @Test void bareStreetsOfATownGetHousesThatStandOnNothingElse() throws Exception {
        List<byte[]> layers = streets(0, 4096);
        // A park, a railway and two mapped houses, one of them right on a street's side.
        layers.add(CityFixture.layer("landuse", 3, new String[] {"class", "cemetery"}, new int[] {1000, 1000, 1600, 1000, 1600, 1500, 1000, 1500}));
        layers.add(CityFixture.layer("transportation", 2, new String[] {"class", "rail"}, new int[] {0, 2500, 4096, 2900}));
        layers.add(CityFixture.building(12, new int[] {2230, 2050, 2270, 2050, 2270, 2090, 2230, 2090}));
        layers.add(CityFixture.building(12, new int[] {3000, 3260, 3030, 3260, 3030, 3290, 3000, 3290}));
        CityTile tile = tile(layers);
        for (String country : List.of("Egypt", "Vietnam", "Kenya", "Germany", "People's Republic of China")) {
            List<CityTile.Building> houses = infill(new Place(), country).of(TX, TY, tile);
            assertTrue(houses.size() > 500, country + ": " + houses.size());
            for (var house : houses) {
                Path2D path = path(house);
                Rectangle2D box = path.getBounds2D();
                assertTrue(box.getMinX() >= 0 && box.getMinY() >= 0 && box.getMaxX() <= 4096 && box.getMaxY() <= 4096, "over the edge of the tile");
                assertFalse(path.intersects(1003, 1003, 594, 494), "in the cemetery");
                for (var mapped : tile.buildings) if (path(mapped).getBounds2D().intersects(box)) assertTrue(overlap(path, path(mapped)) < 3, "on a mapped house");
                for (var road : tile.roads) assertFalse(near(path, road.line(), 5), country + ": on a street");
                assertFalse(near(path, new int[] {0, 2500, 4096, 2900}, 8), "on the railway");
                int height = house.height();
                assertTrue(height >= 4 && height <= 100 && height != 5, "5 would say that it is unknown");
                int[] r = house.rings().getFirst();
                long turn = 0;
                for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) turn += (long) r[j] * r[i + 1] - (long) r[i] * r[j + 1];
                assertTrue(turn > 0, "an outline that runs the wrong way is a courtyard");
            }
            // Wall to wall is a matter of half a metre, one unit, along the wall.
            List<Path2D> paths = houses.stream().map(CityInfillTest::path).toList();
            List<Rectangle2D> boxes = paths.stream().map(Path2D::getBounds2D).toList();
            for (int i = 0; i < paths.size(); i++) for (int k = i + 1; k < paths.size(); k++) if (boxes.get(i).intersects(boxes.get(k))) {
                Area both = new Area(paths.get(i));
                both.intersect(new Area(paths.get(k)));
                if (!both.isEmpty()) assertTrue(size(both) < 2 * Math.hypot(both.getBounds2D().getWidth(), both.getBounds2D().getHeight()) + 2, country + ": two houses on one plot, " + size(both));
            }
            if (country.equals("Egypt")) assertEquals(16, houses.stream().mapToInt(CityTile.Building::height).sorted().skip(houses.size() / 2).findFirst().orElseThrow(), 4);
        }
    }
    private static double overlap(Path2D a, Path2D b) {
        Area both = new Area(a);
        both.intersect(new Area(b));
        return size(both);
    }
    private static boolean near(Path2D path, int[] line, double by) {
        double[] at = new double[6];
        for (var it = path.getPathIterator(null); !it.isDone(); it.next())
            if (it.currentSegment(at) != java.awt.geom.PathIterator.SEG_CLOSE) for (int i = 2; i < line.length; i += 2)
                if (Line2D.ptSegDist(line[i - 2], line[i - 1], line[i], line[i + 1], at[0], at[1]) < by) return true;
        return false;
    }

    /** Where most houses are on the map, what is open is open. */
    @Test void aMappedTownStaysAsItIsMapped() throws Exception {
        List<byte[]> layers = streets(0, 4096), bare = streets(0, 4096);
        for (int z = 20; z < 4000; z += 120) for (int x = 20; x < 4060; x += 60) if ((x / 60 + z / 120) % 5 != 0) {
            layers.add(CityFixture.building(9, new int[] {x, z, x + 24, z, x + 24, z + 30, x, z + 30}));
            layers.add(CityFixture.building(9, new int[] {x, z + 50, x + 24, z + 50, x + 24, z + 80, x, z + 80}));
        }
        assertEquals(List.of(), infill(new Place(), "Egypt").of(TX, TY, tile(layers)));
        // Half a town on the map keeps that half and gets the other.
        for (int z = 20; z < 2000; z += 120) for (int x = 20; x < 4060; x += 60) {
            bare.add(CityFixture.building(9, new int[] {x, z, x + 24, z, x + 24, z + 30, x, z + 30}));
            bare.add(CityFixture.building(9, new int[] {x, z + 50, x + 24, z + 50, x + 24, z + 80, x, z + 80}));
        }
        List<CityTile.Building> houses = infill(new Place(), "Egypt").of(TX, TY, tile(bare));
        assertTrue(houses.size() > 300, houses.size() + "");
        assertTrue(houses.stream().allMatch(b -> path(b).getBounds2D().getMinY() > 1900));
    }

    @Test void openCountryAndAScatteredVillageStayOpen() throws Exception {
        CityTile tile = tile(streets(0, 4096));
        Place fields = new Place();
        fields.built = false;
        assertEquals(List.of(), infill(fields, "Egypt").of(TX, TY, tile));
        // One pixel in six: farms with yards.
        CityInfill.Town farms = new Place() {
            @Override public boolean builtUp(double latitude, double longitude) { return (Math.floorMod((int) (longitude * 9000), 5) == 0) && Math.floorMod((int) (latitude * 9000), 2) == 0; }
        };
        assertEquals(List.of(), infill(farms, "Egypt").of(TX + 1, TY, tile));
        // Built up, but the height map knows of no building there: a quarry, a yard of containers.
        Place yard = new Place();
        yard.high = Double.NaN;
        assertEquals(List.of(), infill(yard, "Egypt").of(TX + 2, TY, tile));
        Place landmark = new Place();
        landmark.kept = true;
        assertEquals(List.of(), infill(landmark, "Egypt").of(TX + 3, TY, tile));
        assertEquals(List.of(), infill(new Place(), "Egypt").of(TX + 4, TY, tile(List.of(CityFixture.road("bridge", "minor", 0, 500, 4096, 500), CityFixture.road("", "motorway", 0, 900, 4096, 900)))));
    }

    /** A street is the same again from any thread, in any order, and when all it was made from is gone. */
    @Test void theSameHousesEveryTimeAndFromTheSaveAlone() throws Exception {
        CityTile tile = tile(streets(0, 4096));
        List<String> first = text(infill(new Place(), "Egypt").of(TX, TY, tile));
        Place gone = new Place() {
            @Override public boolean builtUp(double latitude, double longitude) { throw new AssertionError("read again"); }
        };
        gone.sent = false;
        assertEquals(first, text(infill(gone, "Egypt").of(TX, TY, tile)));
        List<byte[]> turned = streets(0, 4096);
        java.util.Collections.reverse(turned);
        assertEquals(new HashSet<>(first), new HashSet<>(text(infill(gone, "Egypt").of(TX, TY, tile(turned)))), "whatever order the map has its streets in");
        CityInfill shared = infill(gone, "Egypt");
        var workers = Executors.newFixedThreadPool(4);
        try {
            List<java.util.concurrent.Callable<List<String>>> work = java.util.Collections.nCopies(6, () -> text(shared.of(TX, TY, tile)));
            for (var done : workers.invokeAll(work)) assertEquals(first, done.get());
        } finally { workers.shutdownNow(); }
        assertNotEquals(first, text(infill(new Place(), "Egypt").of(TX + 1, TY, tile)), "another tile with the same streets has houses of its own");
    }

    /** One server must not keep a town from being built, and a town that is built must not change when it answers after all. */
    @Test void heightsAreWaitedForAWhileAndThenDoneWithoutForGood() throws Exception {
        CityTile tile = tile(streets(0, 4096));
        Place late = new Place();
        late.sent = false;
        CityInfill infill = infill(late, "Egypt");
        for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> infill.of(TX, TY, tile));
        infill.patience = 0;
        List<String> without = text(infill.of(TX, TY, tile));
        assertTrue(without.size() > 500);
        late.sent = true;
        late.high = 40;
        assertEquals(without, text(infill.of(TX, TY, tile)));
        assertEquals(without, text(infill(late, "Egypt").of(TX, TY, tile)));
        // Refused land cover, as behind a filter: streets, and only the houses that are mapped.
        Place filtered = new Place();
        filtered.refused = true;
        CityInfill other = infill(filtered, "Egypt");
        assertThrows(RefusedDataException.class, () -> other.of(TX + 1, TY, tile));
        other.patience = 0;
        assertEquals(List.of(), other.of(TX + 1, TY, tile));
        filtered.refused = false;
        assertEquals(List.of(), other.of(TX + 1, TY, tile));
    }

    @Test void housesAreAsHighAndAsWideAsTheyAreThere() throws Exception {
        CityTile tile = tile(streets(0, 4096));
        double[] middle = new double[3];
        for (int i = 0; i < 3; i++) {
            Place place = new Place();
            place.high = new double[] {4, 12, 25}[i];
            middle[i] = infill(place, "Egypt").of(TX + i, TY, tile).stream().mapToInt(CityTile.Building::height).average().orElseThrow();
        }
        assertTrue(middle[0] < 6 && middle[1] > 11 && middle[1] < 19 && middle[2] > 22, Arrays.toString(middle));
        double[] wide = new double[2];
        for (int i = 0; i < 2; i++) wide[i] = infill(new Place(), List.of("Egypt", "Vietnam").get(i)).of(TX + 5 + i, TY, tile).stream().mapToDouble(b -> size(new Area(path(b)))).average().orElseThrow();
        assertTrue(wide[1] < .7 * wide[0], Arrays.toString(wide));
    }

    /** Through the source, as chunks ask for them: every chunk that a house reaches into gets the whole of it, and a source without infill none. */
    @Test void everyChunkGetsTheSameHouseAndOnlyASourceThatAsksForThem() throws Exception {
        CityFixture.write(save, TX, TY, CityFixture.join(streets(0, 4096).toArray(byte[][]::new)));
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) if (i != 0 || j != 0) CityFixture.write(save, TX + i, TY + j, CityFixture.road("", "minor", 0, 2000, 4096, 2000));
        CityFixture.fillIn(save);
        MercatorGrid grid = new MercatorGrid(1);
        double units = grid.worldWidthBlocks() / CityTiles.SIDE, x = (TX + .5) * units - grid.worldWidthBlocks() / 2, z = (TY + .5) * units - grid.worldWidthBlocks() / 2;
        CitySource source = new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", true, true, infill(new Place(), "Egypt"));
        int x0 = (int) x & ~15, z0 = (int) z & ~15;
        var all = source.query(x0, z0, 256).buildings();
        assertTrue(all.size() > 40, all.size() + "");
        Set<Long> seen = new HashSet<>();
        for (int j = 240; j >= 0; j -= 16) for (int i = 0; i < 256; i += 16) for (var b : source.query(x0 + i, z0 + j, 16).buildings()) {
            seen.add(b.id());
            var same = all.stream().filter(o -> o.id() == b.id()).findFirst().orElseThrow();
            assertArrayEquals(same.rings().getFirst(), b.rings().getFirst());
            assertEquals(same.height(), b.height());
        }
        assertEquals(all.size(), seen.size());
        assertTrue(source.query(x0, z0, 256).roads().stream().anyMatch(r -> r.info().urban()), "streets know that houses stand there");
        assertEquals(List.of(), new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", true, true).query(x0, z0, 256).buildings());
        assertEquals(List.of(), new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", false, false, infill(new Place(), "Egypt")).query(x0, z0, 256).buildings(), "older styles");
    }
}
