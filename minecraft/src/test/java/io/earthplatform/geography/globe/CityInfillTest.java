package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.RefusedDataException;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
        int asked, arrivals;
        @Override public boolean builtUp(double latitude, double longitude) {
            asked++;
            if (refused) throw new RefusedDataException("land cover was refused", null);
            return built;
        }
        @Override public DoubleBinaryOperator heights(double south, double west, double north, double east) {
            if (!sent) throw new MissingTerrainException("on its way");
            return (latitude, longitude) -> high;
        }
        @Override public boolean kept(double latitude, double longitude, double metres) { return kept; }
        @Override public int arrivals() { return arrivals; }
        @Override public boolean ready(double south, double west, double north, double east) { return sent; }
    }

    /** Streets every 120 units one way and 400 the other, as the small blocks of Giza lie. */
    private static List<byte[]> streets(int from, int to) {
        List<byte[]> layers = new ArrayList<>();
        for (int i = from; i <= to; i += 120) layers.add(CityFixture.road("", "minor", -64, i, 4160, i));
        for (int i = 200; i < 4096; i += 400) layers.add(CityFixture.road("", "tertiary", i, from, i, to));
        return layers;
    }
    private record Tile(byte[] bytes, CityTile read) {}
    private static Tile tile(List<byte[]> layers) throws Exception {
        byte[] bytes = CityFixture.join(layers.toArray(byte[][]::new));
        return new Tile(bytes, CityTile.read(bytes, true, true));
    }
    private static List<CityTile.Building> of(CityInfill infill, int tx, int ty, Tile tile) { return infill.of(tx, ty, tile.read, () -> tile.bytes).houses(); }
    private Path survey(int tx, int ty) { return save.resolve("cities").resolve("infill-" + CityInfill.ID).resolve(Integer.toString(tx)).resolve(ty + ".bin.gz"); }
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
        Tile tile = tile(layers);
        for (String country : List.of("Egypt", "Vietnam", "Kenya", "Germany", "People's Republic of China")) {
            List<CityTile.Building> houses = of(infill(new Place(), country), TX, TY, tile);
            assertTrue(houses.size() > 500, country + ": " + houses.size());
            for (var house : houses) {
                Path2D path = path(house);
                Rectangle2D box = path.getBounds2D();
                assertTrue(box.getMinX() >= 0 && box.getMinY() >= 0 && box.getMaxX() <= 4096 && box.getMaxY() <= 4096, "over the edge of the tile");
                assertFalse(path.intersects(1003, 1003, 594, 494), "in the cemetery");
                for (var mapped : tile.read.buildings) if (path(mapped).getBounds2D().intersects(box)) assertTrue(overlap(path, path(mapped)) < 3, "on a mapped house");
                for (var road : tile.read.roads) assertFalse(near(path, road.line(), 5), country + ": on a street");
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
        assertEquals(List.of(), of(infill(new Place(), "Egypt"), TX, TY, tile(layers)));
        // Half a town on the map keeps that half and gets the other.
        for (int z = 20; z < 2000; z += 120) for (int x = 20; x < 4060; x += 60) {
            bare.add(CityFixture.building(9, new int[] {x, z, x + 24, z, x + 24, z + 30, x, z + 30}));
            bare.add(CityFixture.building(9, new int[] {x, z + 50, x + 24, z + 50, x + 24, z + 80, x, z + 80}));
        }
        List<CityTile.Building> houses = of(infill(new Place(), "Egypt"), TX, TY, tile(bare));
        assertTrue(houses.size() > 300, houses.size() + "");
        assertTrue(houses.stream().allMatch(b -> path(b).getBounds2D().getMinY() > 1900));
    }

    @Test void openCountryAndAScatteredVillageStayOpen() throws Exception {
        Tile tile = tile(streets(0, 4096));
        Place fields = new Place();
        fields.built = false;
        assertEquals(List.of(), of(infill(fields, "Egypt"), TX, TY, tile));
        // One pixel in six: farms with yards.
        CityInfill.Town farms = new Place() {
            @Override public boolean builtUp(double latitude, double longitude) { return (Math.floorMod((int) (longitude * 9000), 5) == 0) && Math.floorMod((int) (latitude * 9000), 2) == 0; }
        };
        assertEquals(List.of(), of(infill(farms, "Egypt"), TX + 1, TY, tile));
        // Built up, but the height map knows of no building there: a quarry, a yard of containers.
        Place yard = new Place();
        yard.high = Double.NaN;
        assertEquals(List.of(), of(infill(yard, "Egypt"), TX + 2, TY, tile));
        Place landmark = new Place();
        landmark.kept = true;
        assertEquals(List.of(), of(infill(landmark, "Egypt"), TX + 3, TY, tile));
        assertEquals(List.of(), of(infill(new Place(), "Egypt"), TX + 4, TY, tile(List.of(CityFixture.road("bridge", "minor", 0, 500, 4096, 500), CityFixture.road("", "motorway", 0, 900, 4096, 900)))));
    }

    /** A street is the same again from any thread, in any order, and when all it was made from is gone. */
    @Test void theSameHousesEveryTimeAndFromTheSaveAlone() throws Exception {
        Tile tile = tile(streets(0, 4096));
        List<String> first = text(of(infill(new Place(), "Egypt"), TX, TY, tile));
        Place gone = new Place() {
            @Override public boolean builtUp(double latitude, double longitude) { throw new AssertionError("read again"); }
        };
        gone.sent = false;
        assertEquals(first, text(of(infill(gone, "Egypt"), TX, TY, tile)));
        List<byte[]> turned = streets(0, 4096);
        java.util.Collections.reverse(turned);
        assertEquals(new HashSet<>(first), new HashSet<>(text(of(infill(gone, "Egypt"), TX, TY, tile(turned)))), "whatever order the map has its streets in");
        CityInfill shared = infill(gone, "Egypt");
        var workers = Executors.newFixedThreadPool(4);
        try {
            List<java.util.concurrent.Callable<List<String>>> work = java.util.Collections.nCopies(6, () -> text(of(shared, TX, TY, tile)));
            for (var done : workers.invokeAll(work)) assertEquals(first, done.get());
        } finally { workers.shutdownNow(); }
        assertNotEquals(first, text(of(infill(new Place(), "Egypt"), TX + 1, TY, tile)), "another tile with the same streets has houses of its own");
    }

    /** One server must not keep a town from being built, but what is built without it is only for now, here and for everyone else. */
    @Test void withoutHeightsATownIsLaidForNowAndAgainOnceTheyCame() throws Exception {
        Tile tile = tile(streets(0, 4096));
        Place late = new Place();
        late.sent = false;
        late.high = 40;
        CityInfill infill = infill(late, "Egypt");
        List<Integer> told = new ArrayList<>();
        infill.told(told::add);
        for (int i = 0; i < 3; i++) assertThrows(MissingTerrainException.class, () -> of(infill, TX, TY, tile));
        CityFixture.hurry(infill);
        CityInfill.Filled now = infill.of(TX, TY, tile.read, () -> tile.bytes);
        assertTrue(now.houses().size() > 500);
        assertNotNull(now.lack());
        assertFalse(Files.exists(survey(TX, TY)), "a guess in the save");
        // Whoever uses it is told, and so is whoever kept something of a place near it, until the heights are there.
        assertTrue(infill.stands(now.lack()));
        assertEquals(List.of(0), told);
        GeoPointOf middle = new GeoPointOf(TX, TY);
        assertTrue(infill.lacking(0, middle.latitude, middle.longitude, 100));
        assertFalse(infill.lacking(0, middle.latitude, middle.longitude + 3 * 360.0 / CityTiles.SIDE, 100), "far from it nothing is lacking");
        assertTrue(infill.lacking(0, middle.latitude, middle.longitude + 3 * 360.0 / CityTiles.SIDE, 6000), "unless it reaches as far");
        infill.ask();
        assertTrue(infill.stands(now.lack()));
        assertSame(now.lack(), infill.of(TX, TY, tile.read, () -> tile.bytes).lack(), "as good as before when it has left the memory");
        late.sent = true;
        infill.ask();
        assertFalse(infill.stands(now.lack()));
        assertEquals(1, infill.arrivals().getAsInt());
        assertEquals(1, infill.laid());
        assertTrue(infill.lacking(0, middle.latitude, middle.longitude, 100), "what was kept before is to be made again");
        assertFalse(infill.lacking(1, middle.latitude, middle.longitude, 100));
        CityInfill.Filled whole = infill.of(TX, TY, tile.read, () -> tile.bytes);
        assertNull(whole.lack());
        assertTrue(mean(whole.houses()) > 1.8 * mean(now.houses()), mean(now.houses()) + " to " + mean(whole.houses()));
        // And from then on for good.
        late.high = 10;
        assertEquals(text(whole.houses()), text(of(infill(late, "Egypt"), TX, TY, tile)));
    }
    private record GeoPointOf(double latitude, double longitude) {
        GeoPointOf(int tx, int ty) { this(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (ty + .5) / CityTiles.SIDE)))), (tx + .5) / CityTiles.SIDE * 360 - 180); }
    }
    private static double mean(List<CityTile.Building> houses) { return houses.stream().mapToInt(CityTile.Building::height).average().orElse(0); }

    /** Refused land cover, as behind a filter: streets, and only the houses that are mapped. Open country looks the same but is an answer. */
    @Test void refusedLandCoverIsNoOpenCountry() throws Exception {
        Tile tile = tile(streets(0, 4096));
        Place filtered = new Place();
        filtered.refused = true;
        CityInfill infill = infill(filtered, "Egypt");
        assertThrows(RefusedDataException.class, () -> of(infill, TX, TY, tile));
        CityFixture.hurry(infill);
        CityInfill.Filled now = infill.of(TX, TY, tile.read, () -> tile.bytes);
        assertEquals(List.of(), now.houses());
        assertNotNull(now.lack());
        assertFalse(Files.exists(survey(TX, TY)));
        infill.ask();
        assertTrue(infill.stands(now.lack()));
        filtered.refused = false;
        filtered.arrivals++;
        infill.ask();
        assertFalse(infill.stands(now.lack()));
        assertTrue(of(infill, TX, TY, tile).size() > 500);
        Place country = new Place();
        country.built = false;
        CityInfill.Filled open = infill(country, "Egypt").of(TX + 1, TY, tile.read, () -> tile.bytes);
        assertEquals(List.of(), open.houses());
        assertNull(open.lack());
        assertTrue(Files.exists(survey(TX + 1, TY)));
    }

    /** A place no height map covers has no heights for anyone to send: that is the whole answer, and is kept. */
    @Test void aPlaceWithoutAnyHeightMapIsComplete() throws Exception {
        Tile tile = tile(streets(0, 4096));
        Place outside = new Place() {
            @Override public DoubleBinaryOperator heights(double south, double west, double north, double east) { return null; }
        };
        CityInfill.Filled done = infill(outside, "Egypt").of(TX, TY, tile.read, () -> tile.bytes);
        assertNull(done.lack());
        assertTrue(done.houses().size() > 500 && Files.exists(survey(TX, TY)));
    }

    /** The world asks for a tile whose houses were laid for now again once it can have them, and tells each thread that uses it until then. */
    @Test void aSourceLaysItsTileAgain() throws Exception {
        CityFixture.write(save, TX, TY, CityFixture.join(streets(0, 4096).toArray(byte[][]::new)));
        CityFixture.fillIn(save);
        MercatorGrid grid = new MercatorGrid(1);
        double units = grid.worldWidthBlocks() / CityTiles.SIDE;
        int x = (int) ((TX + .5) * units - grid.worldWidthBlocks() / 2), z = (int) ((TY + .5) * units - grid.worldWidthBlocks() / 2);
        Place late = new Place();
        late.sent = false;
        late.high = 40;
        CityInfill infill = infill(late, "Egypt");
        CityFixture.hurry(infill);
        List<Integer> told = new ArrayList<>();
        infill.told(told::add);
        CitySource source = new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", true, true, infill);
        double before = source.query(x, z, 256).buildings().stream().mapToInt(CitySource.Building::height).average().orElseThrow();
        assertTrue(told.size() >= 1);
        told.clear();
        source.buildings(x, z, 16);
        assertTrue(told.size() >= 1 && told.stream().allMatch(asOf -> asOf == 0), "a tile from memory is for now as well");
        late.sent = true;
        infill.ask();
        told.clear();
        double after = source.query(x, z, 256).buildings().stream().mapToInt(CitySource.Building::height).average().orElseThrow();
        assertEquals(List.of(), told);
        assertTrue(after > 1.8 * before, before + " to " + after);
    }

    /** Nobody but who takes the tile may be there to ask for what it lacks. */
    @Test void whoeverTakesATileLaidForNowAsksForTheRest() throws Exception {
        CityFixture.write(save, TX, TY, CityFixture.join(streets(0, 4096).toArray(byte[][]::new)));
        CityFixture.fillIn(save);
        MercatorGrid grid = new MercatorGrid(1);
        double units = grid.worldWidthBlocks() / CityTiles.SIDE;
        int x = (int) ((TX + .5) * units - grid.worldWidthBlocks() / 2), z = (int) ((TY + .5) * units - grid.worldWidthBlocks() / 2);
        for (boolean waits : new boolean[] {true, false}) {
            Place late = new Place();
            late.sent = false;
            late.high = 40;
            CityInfill infill = new CityInfill(save.resolve("waits " + waits), late, (latitude, longitude) -> "Egypt");
            CityFixture.hurry(infill);
            CitySource source = new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", true, true, infill);
            double before = source.buildings(x, z, 256).stream().mapToInt(CitySource.Building::height).average().orElseThrow();
            late.sent = true;
            // Who cannot wait is told that it is not there, and has it asked for again.
            if (!waits) assertThrows(MissingTerrainException.class, () -> source.on(new Rectangle2D.Double(x, z, 16, 16), 0, false));
            assertEquals(waits ? 0 : 1, infill.laid());
            double after = source.buildings(x, z, 256).stream().mapToInt(CitySource.Building::height).average().orElseThrow();
            assertEquals(1, infill.laid());
            assertTrue(after > 1.8 * before, before + " to " + after);
        }
    }

    /** A region can lack its data for days. It is all made again when that comes, and not each time a tile more is laid. */
    @Test void manyTilesLaidForNowDoNotPushEachOtherOut() throws Exception {
        Tile tile = tile(streets(2000, 2100));
        Place filtered = new Place();
        filtered.refused = true;
        CityInfill infill = infill(filtered, "Egypt");
        CityFixture.hurry(infill);
        for (int round = 0; round < 3; round++) for (int i = 0; i < 700; i++) assertNotNull(infill.of(i, TY, tile.read, () -> tile.bytes).lack());
        assertEquals(0, infill.laid(), "all of them made again, and again");
        // Past any number that is in use, the older half goes at once.
        infill.most = 700;
        List<CityInfill.Lack> lacks = new ArrayList<>();
        for (int i = 0; i < 1400; i++) lacks.add(infill.of(i, TY, tile.read, () -> tile.bytes).lack());
        assertTrue(infill.laid() >= 2 && infill.laid() <= 4, infill.laid() + " times");
        assertTrue(infill.stands(lacks.getLast()) && infill.stands(lacks.get(1100)));
        assertFalse(infill.stands(lacks.getFirst()), "what is forgotten must not pass for whole");
        filtered.arrivals++;
        int laid = infill.laid();
        infill.ask();
        assertEquals(laid + 1, infill.laid());
        assertTrue(infill.whole(laid + 1));
    }

    /** With more tiles than are looked at in one go each has its turn. */
    @Test void everyTileIsLookedAtInTheEnd() throws Exception {
        Tile tile = tile(streets(2000, 2100));
        int[] good = {-1};
        Place late = new Place() {
            @Override public boolean ready(double south, double west, double north, double east) { return (int) Math.floor(((west + east) / 2 + 180) / 360 * CityTiles.SIDE) == good[0]; }
        };
        late.sent = false;
        CityInfill infill = infill(late, "Egypt");
        CityFixture.hurry(infill);
        infill.looks = 3;
        List<CityInfill.Lack> lacks = new ArrayList<>();
        for (int i = 0; i < 10; i++) lacks.add(infill.of(i, TY, tile.read, () -> tile.bytes).lack());
        for (int i : new int[] {9, 0, 5}) {
            good[0] = i;
            for (int k = 0; k < 4; k++) infill.ask();
            assertFalse(infill.stands(lacks.get(i)), "tile " + i);
        }
        assertEquals(3, infill.laid());
    }

    /** The streets between two works: what is built on those is no house of theirs. A town that has its houses on the map gets none. */
    @Test void aWorksIsNoReasonToLeaveTheStreetBesideItEmpty() throws Exception {
        List<byte[]> layers = new ArrayList<>();
        layers.add(CityFixture.layer("transportation", 2, new String[] {"class", "minor"}, new int[] {0, 2048, 4096, 2048}));
        for (int[] ground : new int[][] {{0, 1700, 4096, 1980}, {0, 2116, 4096, 2396}})
            layers.add(CityFixture.layer("landuse", 3, new String[] {"class", "industrial"}, new int[] {ground[0], ground[1], ground[2], ground[1], ground[2], ground[3], ground[0], ground[3]}));
        List<int[]> sheds = new ArrayList<>();
        for (int y : new int[] {1710, 2126}) for (int x = 10; x < 4000; x += 300) sheds.add(new int[] {x, y, x + 280, y, x + 280, y + 260, x, y + 260});
        byte[] built = CityFixture.building(9, sheds.toArray(int[][]::new));
        // Built up as far as the works go.
        double south = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (TY + 2396 / 4096.) / CityTiles.SIDE)))), north = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (TY + 1700 / 4096.) / CityTiles.SIDE))));
        Place place = new Place() {
            @Override public boolean builtUp(double latitude, double longitude) { return latitude >= south && latitude <= north; }
        };
        List<byte[]> town = new ArrayList<>(layers.subList(0, 1));
        town.add(built);
        assertEquals(List.of(), of(infill(place, "Egypt"), TX, TY, tile(town)), "a street with its houses on the map");
        layers.add(built);
        List<CityTile.Building> houses = of(infill(place, "Egypt"), TX, TY, tile(layers));
        assertTrue(houses.size() > 100, houses.size() + "");
        for (var house : houses) assertTrue(path(house).getBounds2D().getMinY() >= 1978 && path(house).getBounds2D().getMaxY() <= 2118, "a house on the works");
    }

    /** Only what was found damaged is replaced: a survey that came while this one was made stays. */
    @Test void aSurveyThatCameMeanwhileIsNotReplaced() throws Exception {
        Tile tile = tile(streets(0, 4096));
        List<String> theirs = text(of(infill(new Place(), "Egypt"), TX, TY, tile));
        byte[] first = Files.readAllBytes(survey(TX, TY));
        Files.delete(survey(TX, TY));
        Place low = new Place();
        low.high = 6;
        CityInfill mine = infill(low, "Egypt");
        mine.saving = () -> {
            try { Files.write(survey(TX, TY), first); }
            catch (java.io.IOException full) { throw new java.io.UncheckedIOException(full); }
        };
        assertEquals(theirs, text(of(mine, TX, TY, tile)));
        assertArrayEquals(first, Files.readAllBytes(survey(TX, TY)));
        // What came can be damaged too. It was not read, so it is not replaced: that is for the next time.
        Files.delete(survey(TX, TY));
        mine.saving = () -> {
            try { Files.write(survey(TX, TY), new byte[] {1, 2, 3}); }
            catch (java.io.IOException full) { throw new java.io.UncheckedIOException(full); }
        };
        assertThrows(MissingTerrainException.class, () -> of(mine, TX, TY, tile));
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(survey(TX, TY)));
        mine.saving = () -> {};
        assertNotEquals(theirs, text(of(mine, TX, TY, tile)));
        assertEquals(text(of(mine, TX, TY, tile)), text(of(infill(new Place(), "Egypt"), TX, TY, tile)));
    }

    /** Two that read the sources at once: whoever is first lays the houses, for the other too. */
    @Test void theFirstSurveySavedIsEveryonesSurvey() throws Exception {
        Tile tile = tile(streets(0, 4096));
        List<List<String>> first = new ArrayList<>();
        Place slow = new Place() {
            @Override public DoubleBinaryOperator heights(double south, double west, double north, double east) {
                Place quick = new Place();
                quick.high = 30;
                if (first.isEmpty()) first.add(text(of(infill(quick, "Egypt"), TX, TY, tile)));
                return super.heights(south, west, north, east);
            }
        };
        slow.high = 6;
        List<String> second = text(of(infill(slow, "Egypt"), TX, TY, tile));
        assertEquals(first.getFirst(), second);
        assertEquals(second, text(of(infill(slow, "Egypt"), TX, TY, tile)));
        try (var files = Files.list(survey(TX, TY).getParent())) { assertEquals(List.of(survey(TX, TY)), files.toList(), "nothing half written stays"); }
        assertTrue(Files.readString(save.resolve("cities").resolve("infill-" + CityInfill.ID).resolve("NOTICE.txt")).contains("WorldCover"));
    }

    @Test void aDamagedSurveyIsMadeAgainAndOneThatCannotBeReadIsNot() throws Exception {
        Tile tile = tile(streets(0, 4096));
        List<String> houses = text(of(infill(new Place(), "Egypt"), TX, TY, tile));
        byte[] good = Files.readAllBytes(survey(TX, TY));
        byte[] checksum = good.clone(), longer = Arrays.copyOf(good, good.length);
        checksum[good.length - 6] ^= 1;
        try (var out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(survey(TX, TY)))) {
            out.write(new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(good)).readAllBytes());
            out.write(7);
        }
        longer = Files.readAllBytes(survey(TX, TY));
        Map<String, byte[]> bad = new HashMap<>(Map.of("cut off", Arrays.copyOf(good, good.length / 2), "without its checksum", Arrays.copyOf(good, good.length - 8),
                "with another checksum", checksum, "with more than belongs there", longer, "empty", new byte[0]));
        for (var damaged : bad.entrySet()) {
            Files.write(survey(TX, TY), damaged.getValue());
            Place again = new Place();
            assertEquals(houses, text(of(infill(again, "Egypt"), TX, TY, tile)), damaged.getKey());
            assertTrue(again.asked > 0, damaged.getKey() + " was taken for a good one");
            Place third = new Place();
            of(infill(third, "Egypt"), TX, TY, tile);
            assertEquals(0, third.asked, "not mended: " + damaged.getKey());
        }
        // While its sources do not answer the damaged file stays where it is.
        Files.write(survey(TX, TY), bad.get("cut off"));
        Place silent = new Place();
        silent.sent = false;
        CityInfill waiting = infill(silent, "Egypt");
        CityFixture.hurry(waiting);
        assertNotNull(waiting.of(TX, TY, tile.read, () -> tile.bytes).lack());
        assertArrayEquals(bad.get("cut off"), Files.readAllBytes(survey(TX, TY)));
        // What is there and cannot be read, as a file another program holds, is waited for and never written over.
        Files.delete(survey(TX, TY));
        Files.createDirectory(survey(TX, TY));
        Place held = new Place();
        assertThrows(MissingTerrainException.class, () -> of(infill(held, "Egypt"), TX, TY, tile));
        assertEquals(0, held.asked);
        assertTrue(Files.isDirectory(survey(TX, TY)));
    }

    @Test void aTileIsTheSameOneFromBothSidesOfTheDateLine() throws Exception {
        Tile tile = tile(streets(0, 4096));
        CityInfill infill = infill(new Place(), "Egypt");
        List<String> west = text(of(infill, CityTiles.SIDE - 1, TY, tile));
        assertEquals(west, text(of(infill, -1, TY, tile)));
        Place none = new Place();
        assertEquals(west, text(of(infill(none, "Egypt"), 2 * CityTiles.SIDE - 1, TY, tile)));
        assertEquals(0, none.asked);
        try (var files = Files.list(survey(0, 0).getParent().getParent())) { assertEquals(2, files.count(), "one folder and the notice"); }
    }

    @Test void housesAreAsHighAndAsWideAsTheyAreThere() throws Exception {
        Tile tile = tile(streets(0, 4096));
        double[] middle = new double[3];
        for (int i = 0; i < 3; i++) {
            Place place = new Place();
            place.high = new double[] {4, 12, 25}[i];
            middle[i] = of(infill(place, "Egypt"), TX + i, TY, tile).stream().mapToInt(CityTile.Building::height).average().orElseThrow();
        }
        assertTrue(middle[0] < 6 && middle[1] > 11 && middle[1] < 19 && middle[2] > 22, Arrays.toString(middle));
        double[] wide = new double[2];
        for (int i = 0; i < 2; i++) wide[i] = of(infill(new Place(), List.of("Egypt", "Vietnam").get(i)), TX + 5 + i, TY, tile).stream().mapToDouble(b -> size(new Area(path(b)))).average().orElseThrow();
        assertTrue(wide[1] < .7 * wide[0], Arrays.toString(wide));
    }

    /** Whatever the map draws as an area of its own where people walk, drive, play, land or dig stays open. */
    @Test void squaresAndOtherOpenGroundStayOpen() throws Exception {
        int[] ring = {1000, 1000, 1600, 1000, 1600, 1500, 1000, 1500};
        List<String[]> kinds = new ArrayList<>();
        for (String kind : List.of("path", "pedestrian", "bridge", "pier", "parking", "service", "minor")) kinds.add(new String[] {"transportation", kind});
        for (String kind : List.of("garages", "library", "school", "industrial", "village_green", "meadow", "beach")) kinds.add(new String[] {"landuse", kind});
        for (String kind : List.of("grass", "sand", "wood", "farmland", "wetland", "rock")) kinds.add(new String[] {"landcover", kind});
        for (String kind : List.of("runway", "apron", "helipad")) kinds.add(new String[] {"aeroway", kind});
        for (String kind : List.of("historic", "national_park")) kinds.add(new String[] {"park", kind});
        kinds.add(new String[] {"water", "lake"});
        int n = 0;
        Place place = new Place();
        for (String[] kind : kinds) {
            List<byte[]> layers = streets(0, 4096);
            layers.add(CityFixture.layer(kind[0], 3, new String[] {"class", kind[1]}, ring));
            List<CityTile.Building> houses = of(infill(place, "Egypt"), TX, TY, tile(layers));
            assertTrue(houses.size() > 500);
            for (var house : houses) assertFalse(path(house).intersects(1003, 1003, 594, 494), "a house on " + String.join(" ", kind));
            n++;
        }
        assertEquals(26, n);
        // A whole quarter is no square.
        for (String[] kind : List.of(new String[] {"landuse", "residential"}, new String[] {"landuse", "neighbourhood"}, new String[] {"park", "protected_area"})) {
            List<byte[]> layers = streets(0, 4096);
            layers.add(CityFixture.layer(kind[0], 3, new String[] {"class", kind[1]}, ring));
            assertTrue(of(infill(place, "Egypt"), TX, TY, tile(layers)).stream().anyMatch(b -> path(b).intersects(1003, 1003, 594, 494)), String.join(" ", kind));
        }
        double metre = 40075017 * Math.cos(Math.toRadians(new GeoPointOf(TX, TY).latitude)) / CityTiles.SIDE / 4096;
        for (Object[] lane : List.of(new Object[] {"runway", 30.}, new Object[] {"taxiway", 12.})) {
            List<byte[]> layers = streets(0, 4096);
            int[] line = {0, 2510, 4096, 2530};
            layers.add(CityFixture.layer("aeroway", 2, new String[] {"class", (String) lane[0]}, line));
            for (var house : of(infill(place, "Egypt"), TX, TY, tile(layers))) assertFalse(near(path(house), line, (double) lane[1] / metre - 4), "on a " + lane[0]);
        }
    }

    /** A road that the map gives a width or lanes is as wide as that. */
    @Test void housesStandBesideAWideRoadAndNotOnIt() throws Exception {
        double metre = 40075017 * Math.cos(Math.toRadians(new GeoPointOf(TX, TY).latitude)) / CityTiles.SIDE / 4096;
        Place place = new Place();
        for (Object[] road : List.of(new Object[] {"width", "16", 8.}, new Object[] {"lanes", "6", 10.98}, new Object[] {"width", "40", 20.}, new Object[] {"width", "3", 0.})) {
            List<byte[]> layers = new ArrayList<>();
            List<int[]> lines = new ArrayList<>();
            for (int i = 100; i < 4096; i += 300) {
                int[] line = {-64, i, 4160, i};
                lines.add(line);
                layers.add(CityFixture.layer("transportation", 2, new String[] {"class", "minor", (String) road[0], (String) road[1]}, line));
            }
            Tile tile = tile(layers);
            List<CityTile.Building> houses = of(infill(place, "Egypt"), TX, TY, tile);
            assertTrue(houses.size() > 300, houses.size() + " along roads with " + road[0] + " " + road[1]);
            double half = Math.max((double) road[2] + 2, 4.8) / metre;
            double least = Double.MAX_VALUE;
            for (var house : houses) for (int[] line : lines) least = Math.min(least, away(path(house), line));
            // An outline lies on whole units.
            assertTrue(least >= half - 1, road[0] + " " + road[1] + ": a house " + least * metre + " m from the middle");
            assertTrue(least <= half + 2, "and no further than that: " + least * metre);
        }
    }
    private static double away(Path2D path, int[] line) {
        double least = Double.MAX_VALUE;
        double[] at = new double[6];
        for (var it = path.getPathIterator(null); !it.isDone(); it.next())
            if (it.currentSegment(at) != java.awt.geom.PathIterator.SEG_CLOSE) least = Math.min(least, Line2D.ptSegDist(line[0], line[1], line[2], line[3], at[0], at[1]));
        return least;
    }

    /** Not a corner of a house, either. */
    @Test void aLandmarksGroundIsTakenToItsEdge() throws Exception {
        GeoPointOf middle = new GeoPointOf(TX, TY);
        double metre = 40075017 * Math.cos(Math.toRadians(middle.latitude)) / CityTiles.SIDE / 4096, metres = 60;
        Place place = new Place() {
            @Override public boolean kept(double latitude, double longitude, double reach) {
                double east = (longitude - middle.longitude) / 360 * CityTiles.SIDE * 4096 * metre, north = (latitude - middle.latitude) * 111320;
                return Math.hypot(east, north) <= metres + reach;
            }
        };
        List<CityTile.Building> houses = of(infill(place, "Egypt"), TX, TY, tile(streets(0, 4096)));
        assertTrue(houses.size() > 500);
        double least = Double.MAX_VALUE;
        for (var house : houses) {
            int[] r = house.rings().getFirst();
            for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2) least = Math.min(least, Line2D.ptSegDist(r[j], r[j + 1], r[i], r[i + 1], 2048, 2048) * metre);
        }
        assertTrue(least >= metres - 1, "a house " + least + " m from the middle of a ring of " + metres);
        assertTrue(least < metres + 25, "the rest of the block has its houses: " + least);
    }

    /** The open side of a street along a campus lacks no house, so it says nothing about how well the town is mapped. */
    @Test void aCampusDoesNotMakeAMappedTownLookUnmapped() throws Exception {
        List<byte[]> layers = new ArrayList<>();
        for (int i = 60; i <= 4096; i += 120) layers.add(CityFixture.road("", "minor", -64, i, 4160, i));
        // Every second block is mapped on a good half of its ground, and the blocks between are rail yards and schools.
        for (int i = 60; i < 4000; i += 240) {
            layers.add(CityFixture.layer("landuse", 3, new String[] {"class", i % 480 == 60 ? "railway" : "school"}, new int[] {0, i + 130, 4096, i + 130, 4096, i + 230, 0, i + 230}));
            for (int x = 20; x < 4060; x += 84) layers.add(CityFixture.building(9, new int[] {x, i + 20, x + 24, i + 20, x + 24, i + 100, x, i + 100}));
        }
        assertEquals(0, of(infill(new Place(), "Egypt"), TX, TY, tile(layers)).size());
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

    /** What the map says of a place is for the buildings it maps. Of a house that it does not have, nobody knows more than that people live there. */
    @Test void aHouseStaysAHomeWhateverTheMapHasThere() throws Exception {
        List<byte[]> layers = streets(0, 4096);
        layers.add(CityFixture.layer("landuse", 3, new String[] {"class", "commercial"}, new int[] {2000, 2000, 2600, 2000, 2600, 2240, 2000, 2240}));
        // One mapped building right in the middle of it, and points everywhere: most of the houses have several.
        layers.add(CityFixture.building(12, new int[] {2130, 2070, 2160, 2070, 2160, 2100, 2130, 2100}));
        String[] kinds = {"hospital", "school", "shop", "clinic", "restaurant", "place_of_worship", "ruins"};
        for (int k = 0; k < kinds.length; k++) {
            List<int[]> points = new ArrayList<>();
            for (int z = 2000; z < 2600; z += 12) for (int x = 2000 + 12 * ((z / 12 + k) % kinds.length); x < 2600; x += 12 * kinds.length)
                if (x < 2120 || x > 2170 || z < 2060 || z > 2110) points.add(new int[] {x, z});
            layers.add(CityFixture.layer("poi", 1, new String[] {"class", kinds[k], "subclass", kinds[k]}, points.toArray(int[][]::new)));
        }
        layers.add(CityFixture.layer("poi", 1, new String[] {"class", "clothing_store", "subclass", "clothes"}, new int[] {2145, 2085}));
        CityFixture.write(save, TX, TY, CityFixture.join(layers.toArray(byte[][]::new)));
        CityFixture.fillIn(save);
        MercatorGrid grid = new MercatorGrid(1);
        double units = grid.worldWidthBlocks() / CityTiles.SIDE, x = (TX + .5) * units - grid.worldWidthBlocks() / 2, z = (TY + .5) * units - grid.worldWidthBlocks() / 2;
        // A second time from what the save has.
        for (int i = 0; i < 2; i++) {
            var all = new CitySource(save, grid, false, (latitude, longitude) -> "Egypt", true, true, infill(new Place(), "Egypt")).query((int) x & ~15, (int) z & ~15, 256).buildings();
            var mapped = all.stream().filter(b -> b.height() == 12).toList();
            assertEquals(1, mapped.size());
            assertEquals(CityUse.RETAIL, mapped.getFirst().use());
            assertEquals(CityKind.CLOTHES, mapped.getFirst().kind());
            assertTrue(all.size() > 40, all.size() + "");
            for (var b : all) if (b != mapped.getFirst()) {
                assertEquals(CityUse.HOME, b.use());
                assertEquals(CityKind.NONE, b.kind());
            }
        }
    }
}
