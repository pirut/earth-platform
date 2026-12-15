package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Road attributes, region lookup and urban context, built from hand-written vector tiles. */
class CityRoadDataTest {
    private static final int TILE = 8192;
    private static final double WORLD = 16384.0 * 4096;

    // ---- a tiny vector-tile writer with arbitrary tags -----------------------------------------

    private static final class Message extends ByteArrayOutputStream {
        Message number(long n) {
            while ((n & ~127L) != 0) {
                write((int) (128 | n & 127));
                n >>>= 7;
            }
            write((int) n);
            return this;
        }
        Message delta(int d) { return number((d << 1) ^ (d >> 31)); }
        Message field(int tag, byte[] bytes) {
            number(tag).number(bytes.length);
            writeBytes(bytes);
            return this;
        }
        Message field(int tag, Message m) { return field(tag, m.toByteArray()); }
        Message text(int tag, String s) { return field(tag, s.getBytes(StandardCharsets.UTF_8)); }
    }

    private static final class Layer {
        final String name;
        final List<String> keys = new ArrayList<>();
        final List<Object> values = new ArrayList<>();
        final List<byte[]> features = new ArrayList<>();

        Layer(String name) { this.name = name; }

        private int key(String k) {
            int i = keys.indexOf(k);
            if (i < 0) { keys.add(k); i = keys.size() - 1; }
            return i;
        }

        private int value(Object v) {
            int i = values.indexOf(v);
            if (i < 0) { values.add(v); i = values.size() - 1; }
            return i;
        }

        Layer line(Map<String, Object> tags, int... line) { return add(2, tags, line); }
        Layer polygon(Map<String, Object> tags, int... ring) { return add(3, tags, ring); }

        private Layer add(int type, Map<String, Object> tags, int[] path) {
            Message packed = new Message();
            for (var tag : tags.entrySet()) packed.number(key(tag.getKey())).number(value(tag.getValue()));
            Message geometry = new Message();
            geometry.number(9).delta(path[0]).delta(path[1]).number(((path.length / 2 - 1L) << 3) | 2);
            for (int i = 2; i < path.length; i += 2) geometry.delta(path[i] - path[i - 2]).delta(path[i + 1] - path[i - 1]);
            if (type == 3) geometry.number(15);
            features.add(new Message().field(18, packed).number(24).number(type).field(34, geometry).toByteArray());
            return this;
        }

        Message encode() {
            Message layer = new Message().text(10, name);
            for (byte[] f : features) layer.field(18, f);
            for (String k : keys) layer.text(26, k);
            for (Object v : values) {
                Message value = new Message();
                if (v instanceof String s) value.text(10, s);
                else if (v instanceof Double d) {
                    value.number(25);
                    long bits = Double.doubleToLongBits(d);
                    for (int i = 0; i < 8; i++) value.write((int) (bits >>> (8 * i)) & 255);
                } else value.number(32).number(((Number) v).longValue());
                layer.field(34, value);
            }
            return layer.number(40).number(4096).number(120).number(2);
        }
    }

    private static byte[] tile(Layer... layers) {
        Message tile = new Message();
        for (Layer layer : layers) tile.field(26, layer.encode());
        return tile.toByteArray();
    }

    private static Map<String, Object> tags(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static Layer roads() { return new Layer("transportation"); }

    private static CitySource.Road only(CitySource source, int x, int z, int width) {
        var roads = source.query(x, z, width).roads();
        assertEquals(1, roads.size());
        return roads.getFirst();
    }

    private static double[] geographic(double rawX, double rawY) {
        double wx = (TILE * 4096.0 + rawX) / WORLD - .5, wz = (TILE * 4096.0 + rawY) / WORLD - .5;
        return new double[]{Math.toDegrees(Math.atan(Math.sinh(-2 * Math.PI * wz))), wx * 360};
    }

    // ---- parsing -------------------------------------------------------------------------------

    @Test void tagsAreParsedDefensively() throws Exception {
        var layer = roads()
                .line(tags("class", "motorway", "oneway", -1, "ramp", 1, "expressway", 1, "lanes", "2;3",
                        "width", 7.5, "maxspeed", "30 mph", "subclass", "x"), 0, 0, 100, 0)
                .line(tags("class", "service", "oneway", "yes", "lanes", 4, "width", "12 ft", "maxspeed", "walk",
                        "service", "driveway"), 0, 10, 100, 10)
                .line(tags("class", "primary", "oneway", "reverse", "lanes", "lots", "width", "n/a",
                        "maxspeed", 80, "ramp", "no"), 0, 20, 100, 20)
                .line(tags("class", "tertiary"), 0, 30, 100, 30);
        var roads = CityTile.read(tile(layer)).roads;
        assertEquals(4, roads.size());
        var motorway = roads.get(0).tags();
        assertEquals(-1, motorway.direction());
        assertTrue(motorway.ramp());
        assertTrue(motorway.expressway());
        assertEquals(3, motorway.lanes());
        assertEquals(7.5, motorway.width(), 1e-9);
        assertEquals(48, motorway.speedKph());
        assertEquals("x", motorway.subclass());
        var service = roads.get(1).tags();
        assertEquals(1, service.direction());
        assertEquals(4, service.lanes());
        assertEquals(3.6576, service.width(), 1e-9);
        assertEquals(0, service.speedKph());
        assertEquals("driveway", service.service());
        var odd = roads.get(2).tags();
        assertEquals(-1, odd.direction());
        assertEquals(0, odd.lanes());
        assertEquals(0, odd.width());
        assertEquals(80, odd.speedKph());
        assertFalse(odd.ramp());
        assertEquals(CityTile.Tags.NONE, roads.get(3).tags());
    }

    // ---- legacy parity -------------------------------------------------------------------------

    @Test void legacyConstructorsKeepNullInfoAndEquality(@TempDir Path world) throws Exception {
        CityFixture.write(world, TILE, TILE, tile(roads().line(tags("class", "primary", "oneway", 1, "lanes", 4),
                200, 200, 300, 200)));
        var legacy = new CitySource(world, MercatorGrid.UNIT, false).query(100, 100, 100).roads();
        assertEquals(1, legacy.size());
        assertNull(legacy.getFirst().info());
        var road = legacy.getFirst();
        assertEquals(new CitySource.Road(road.x(), road.z(), road.endX(), road.endZ(), "primary", false,
                false, true, 0, 0, 0), road);
        assertEquals(new CitySource.Road(road.x(), road.z(), road.endX(), road.endZ(), "primary", false,
                false, true, 0, 0, 0).hashCode(), road.hashCode());
        // The v3 source keeps the legacy fields byte for byte, and only adds info.
        var rich = new CitySource(world, MercatorGrid.UNIT, false, (lat, lon) -> "").query(100, 100, 100).roads();
        assertEquals(1, rich.size());
        var r = rich.getFirst();
        assertNotNull(r.info());
        assertEquals(new CitySource.Road(r.x(), r.z(), r.endX(), r.endZ(), r.kind(), r.dirt(), r.bridge(),
                r.oneWay(), r.layer(), r.before(), r.after()), road);
    }

    // ---- attributes ----------------------------------------------------------------------------

    @Test void signedDirectionsAndOptionalTagsReachRoadInfo(@TempDir Path world) throws Exception {
        CityFixture.write(world, TILE, TILE, tile(roads()
                .line(tags("class", "primary", "oneway", 1, "lanes", "2", "width", "7", "maxspeed", "50"), 200, 200, 300, 200)
                .line(tags("class", "primary", "oneway", -1, "maxspeed", "30 mph"), 200, 800, 300, 800)
                .line(tags("class", "minor"), 200, 1400, 300, 1400)));
        var source = new CitySource(world, MercatorGrid.UNIT, false, (lat, lon) -> "Testland");
        var forward = only(source, 100, 100, 100).info();
        assertEquals(1, forward.direction());
        assertEquals(2, forward.lanes());
        assertEquals(7, forward.width(), 1e-9);
        assertEquals(50, forward.speedKph());
        assertEquals("Testland", forward.country());
        var reverse = only(source, 100, 460, 100).info();
        assertEquals(-1, reverse.direction());
        assertEquals(48, reverse.speedKph());
        assertEquals(0, reverse.lanes());
        assertEquals(0, reverse.width());
        var plain = only(source, 100, 800, 100).info();
        assertEquals(0, plain.direction());
        assertEquals(0, plain.speedKph());
        assertEquals("", plain.subclass());
        assertEquals("", plain.service());
        assertFalse(plain.urban());
        assertEquals(new CitySource.RoadInfo(0, false, false, 0, 0, 0, null, null, "Testland", false), plain);
    }

    @Test void rampsExpresswaysAndServiceRoads(@TempDir Path world) throws Exception {
        CityFixture.write(world, TILE, TILE, tile(roads()
                .line(tags("class", "motorway", "ramp", 1, "oneway", 1, "subclass", "link"), 200, 200, 300, 200)
                .line(tags("class", "trunk", "expressway", 1), 200, 800, 300, 800)
                .line(tags("class", "service", "service", "driveway", "subclass", "alley"), 200, 1400, 300, 1400)));
        var source = new CitySource(world, MercatorGrid.UNIT, false, (lat, lon) -> "Testland");
        var ramp = only(source, 100, 100, 100).info();
        assertTrue(ramp.ramp());
        assertFalse(ramp.expressway());
        assertEquals("link", ramp.subclass());
        var expressway = only(source, 100, 460, 100).info();
        assertTrue(expressway.expressway());
        assertFalse(expressway.ramp());
        var drive = only(source, 100, 800, 100).info();
        assertEquals("driveway", drive.service());
        assertEquals("alley", drive.subclass());
    }

    @Test void bridgeDistancesKeepInfoAndOverlappingCopiesMerge(@TempDir Path world) throws Exception {
        for (int dx : new int[]{0, 4096}) {
            CityFixture.write(world, TILE - dx / 4096, TILE, tile(roads()
                    .line(tags("class", "primary", "brunnel", "bridge", "lanes", 2, "oneway", 1), dx - 10, 200, dx + 48, 200)));
        }
        var source = new CitySource(world, MercatorGrid.UNIT, false, (lat, lon) -> "Testland");
        var roads = source.query(-5, 115, 16).roads();
        assertEquals(1, roads.size());
        assertEquals(0, roads.getFirst().before());
        assertEquals(0, roads.getFirst().after());
        assertEquals(2, roads.getFirst().info().lanes());
        assertEquals(1, roads.getFirst().info().direction());
        assertEquals(roads, source.query(20, 115, 4).roads());
    }

    // ---- region lookup -------------------------------------------------------------------------

    @Test void regionLookupGetsEachSegmentMidpointInGeographicDegrees(@TempDir Path world) throws Exception {
        CityFixture.write(world, TILE, TILE, tile(roads().line(tags("class", "primary"), 200, 200, 300, 200, 300, 300)));
        for (GlobeProjection projection : List.of(MercatorGrid.UNIT, new BteDymaxionProjection(1))) {
            List<double[]> calls = new ArrayList<>();
            var source = new CitySource(world, projection, false, (lat, lon) -> {
                calls.add(new double[]{lat, lon});
                return lat > 0 ? "North" : "South";
            });
            double[] centre = geographic(250, 250);
            double[] block = projection.toBlock(centre[0], centre[1]);
            var roads = source.query((int) block[0] - 40, (int) block[1] - 40, 80).roads();
            assertEquals(2, roads.size(), projection.id());
            assertEquals(2, calls.size(), projection.id());
            double[][] expected = {geographic(250, 200), geographic(300, 250)};
            assertArrayEquals(expected[0], calls.get(0), 1e-9, projection.id());
            assertArrayEquals(expected[1], calls.get(1), 1e-9, projection.id());
            assertEquals("South", roads.getFirst().info().country()); // tile row 8192 is just south of the equator
            // A repeat query comes from the index and does not look anything up again.
            source.query((int) block[0] - 40, (int) block[1] - 40, 80);
            assertEquals(2, calls.size());
        }
    }

    @Test void unknownAndMissingLookupsGiveEmptyCountry(@TempDir Path world) throws Exception {
        CityFixture.write(world, TILE, TILE, tile(roads().line(tags("class", "primary"), 200, 200, 300, 200)));
        for (CitySource.RegionLookup lookup : new CitySource.RegionLookup[]{null, (a, b) -> null, (a, b) -> ""}) {
            var info = only(new CitySource(world, MercatorGrid.UNIT, false, lookup), 100, 100, 100).info();
            assertEquals("", info.country());
        }
    }

    @Test void dymaxionCutSegmentIsNeverLookedUp(@TempDir Path world) throws Exception {
        CityFixture.write(world, 31, 7800, tile(roads().line(tags("class", "primary"), 410, 2048, 3686, 2048)));
        int[] calls = {0};
        var source = new CitySource(world, new BteDymaxionProjection(1), false, (a, b) -> { calls[0]++; return "X"; });
        var grid = new BteDymaxionProjection(1);
        double[] west = grid.toBlock(8.570157714682571, 31.1 * 360 / 16384 - 180);
        assertTrue(source.query((int) west[0] - 8, (int) west[1] - 8, 16).roads().isEmpty());
        assertEquals(0, calls[0]);
    }

    // ---- urban context -------------------------------------------------------------------------

    private static Layer buildings() { return new Layer("building"); }

    private static Layer square(Layer layer, int x, int y, int size) {
        return layer.polygon(tags("render_height", 12), x, y, x + size, y, x + size, y + size, x, y + size);
    }

    @Test void urbanMeansMappedBuildingsNearTheSegment(@TempDir Path world) throws Exception {
        Layer houses = buildings();
        for (int i = 0; i < 5; i++) square(houses, 220 + i * 12, 230, 8);
        Layer streets = roads()
                .line(tags("class", "residential"), 200, 200, 300, 200)
                .line(tags("class", "residential"), 3000, 3000, 3100, 3000);
        CityFixture.write(world, TILE, TILE, tile(houses, streets));
        var source = new CitySource(world, MercatorGrid.UNIT, false, (a, b) -> "Testland");
        assertTrue(only(source, 100, 100, 100).info().urban());
        assertFalse(only(source, 1770, 1770, 100).info().urban());
        // Only four buildings in range are needed, and three are not enough.
        Layer sparse = buildings();
        for (int i = 0; i < 3; i++) square(sparse, 220 + i * 12, 230, 8);
        CityFixture.write(world, TILE, TILE, tile(sparse, roads().line(tags("class", "residential"), 200, 200, 300, 200)));
        assertFalse(only(new CitySource(world, MercatorGrid.UNIT, false, (a, b) -> ""), 100, 100, 100).info().urban());
    }

    @Test void denseTileDoesOneLookupPerSegmentAndStaysFast(@TempDir Path world) throws Exception {
        Layer houses = buildings();
        for (int i = 0; i < 50; i++) for (int j = 0; j < 60; j++) square(houses, 40 + i * 70, 40 + j * 60, 20);
        int[] line = new int[2 * 1500];
        for (int i = 0; i < 1500; i++) {
            line[2 * i] = 20 + (i % 2) * 40 + i * 2;
            line[2 * i + 1] = 100 + (i % 7) * 500;
        }
        Layer streets = roads().line(tags("class", "residential"), line);
        CityFixture.write(world, TILE, TILE, tile(houses, streets));
        int[] calls = {0};
        var source = new CitySource(world, MercatorGrid.UNIT, false, (a, b) -> { calls[0]++; return "Testland"; });
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> source.query(60, 60, 400));
        assertEquals(1499, calls[0]);
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> source.query(700, 700, 400));
        assertEquals(1499, calls[0]);
    }
}
