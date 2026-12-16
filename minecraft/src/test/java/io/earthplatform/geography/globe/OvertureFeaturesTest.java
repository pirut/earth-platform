package io.earthplatform.geography.globe;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OvertureFeaturesTest {
    private static final int[] OUTER = {200, 200, 400, 200, 400, 400, 200, 400};
    private static final int[] HOLE = {240, 240, 240, 300, 300, 300, 300, 240};
    private static final String OSM = source("OpenStreetMap", "ODbL-1.0");
    private static final String LIDAR = source("USGS Lidar", "LicenseRef-Public-Domain-US");

    @Test void distinguishesParentAndSpireWithoutPromotingPartHeight() throws IOException {
        var parent = tags("Tower-A");
        parent.put("building_id", "ignored");
        parent.put("height", 78.5f);
        parent.put("num_floors", 16);
        parent.put("has_parts", true);
        parent.put("class", "Cathedral");
        parent.put("subtype", "Religious");
        parent.put("facade_color", "#F3E2AB");
        parent.put("facade_material", "Stone");
        parent.put("roof_shape", "Gabled");
        parent.put("roof_color", "#ABC");
        parent.put("roof_material", "Copper");
        parent.put("roof_height", 8.45d);
        var spire = tags("Spire-B");
        spire.put("building_id", "Tower-A");
        spire.put("height", 134L);
        spire.put("min_height", new Message().number(48).delta(79));
        spire.put("has_parts", 1);

        var decoded = OvertureFeatures.read(tile(layer("building_part", 4096, spire, OUTER),
                layer("building", 4096, parent, OUTER)));
        assertEquals(2, decoded.size());
        assertEquals(79, decoded.getFirst().base());
        assertEquals(new BuildingDetails("Spire-B", "Tower-A", false, "", "", 134, 0,
                "", "", "", "", "", 0, List.of("OpenStreetMap")), decoded.getFirst().details());
        assertEquals(0, decoded.getLast().base());
        assertEquals(new BuildingDetails("Tower-A", "", true, "cathedral", "religious", 79, 16,
                "#f3e2ab", "stone", "gabled", "#abc", "copper", 8, List.of("OpenStreetMap")),
                decoded.getLast().details());
        spire.remove("building_id");
        assertTrue(OvertureFeatures.read(tile(layer("building_part", 4096, spire, OUTER))).isEmpty());
    }

    @Test void rescalesShellAndHoleWithOneDeltaCursor() throws IOException {
        var entry = OvertureFeatures.read(tile(layer("building", 8192, tags("A"), OUTER, HOLE))).getFirst();
        assertArrayEquals(new int[]{100, 100, 200, 100, 200, 200, 100, 200}, entry.rings().getFirst());
        assertArrayEquals(new int[]{120, 120, 120, 150, 150, 150, 150, 120}, entry.rings().getLast());
        assertEquals(0, entry.details().height());
        assertThrows(UnsupportedOperationException.class, entry.rings()::clear);
    }

    @Test void rejectsClippingInEitherAxisAndAnyRing() throws IOException {
        for (int edge : new int[]{-200, 0, 64, 4032, 4096, 4200}) {
            for (int i : new int[]{4, 5}) {
                var ring = OUTER.clone();
                ring[i] = edge;
                assertTrue(read(tags("A"), ring).isEmpty());
                var hole = HOLE.clone();
                hole[i] = edge;
                assertTrue(read(tags("A"), OUTER, hole).isEmpty());
            }
        }
        assertEquals(1, read(tags("A"), new int[]{65, 65, 4031, 65, 4031, 4031, 65, 4031}).size());
        assertTrue(read(tags("A"), OUTER, OUTER).isEmpty());
        assertTrue(read(tags("A"), HOLE).isEmpty());
        assertTrue(read(tags("A"), new int[]{200, 200, 210, 210, 220, 220}).isEmpty());
    }

    @Test void rejectsUndergroundAndInvalidMeasurements() throws IOException {
        for (var bad : List.<Map<String, Object>>of(
                Map.of("height", 0), Map.of("height", -1), Map.of("height", 901),
                Map.of("height", Double.NaN), Map.of("height", Float.POSITIVE_INFINITY),
                Map.of("height", Long.MAX_VALUE), Map.of("height", "tall"),
                Map.of("height", 7, "min_height", 6.9), Map.of("min_height", -0.1),
                Map.of("height", 12, "roof_height", 13), Map.of("num_floors", 1.7),
                Map.of("is_underground", true), Map.of("is_underground", 1))) {
            var feature = tags("A");
            feature.putAll(bad);
            assertTrue(read(feature, OUTER).isEmpty(), bad.toString());
        }
        var above = tags("Above");
        above.put("num_floors_underground", 2);
        above.put("is_underground", false);
        assertEquals(1, read(above, OUTER).size());
    }

    @Test void acceptsOnlyVerifiedPairsAndKeepsSortedDistinctProvenance() throws IOException {
        var feature = tags("A");
        feature.put("sources", "[" + LIDAR + "," + OSM + ","
                + source("Microsoft ML Buildings", "ODbL-1.0") + ","
                + source("Instituto Geográfico Nacional (España)", "CC-BY-4.0") + ","
                + "{\"property\":\"/height\",\"confidence\":9.9E-1,\"record_id\":null," + OSM.substring(1) + "]");
        var datasets = read(feature, OUTER).getFirst().details().datasets();
        assertEquals(List.of("Instituto Geográfico Nacional (España)", "Microsoft ML Buildings",
                "OpenStreetMap", "USGS Lidar"), datasets);
        assertThrows(UnsupportedOperationException.class, datasets::clear);
    }

    @Test void oneUnknownOrMalformedSourceVetoesOnlyItsFeature() throws IOException {
        var feature = tags("bad");
        feature.remove("sources");
        assertTrue(read(feature, OUTER).isEmpty());
        for (String bad : List.of("{}", "[]", "null", OSM, "[" + OSM, "[" + OSM + ",]",
                "[" + OSM + "] true", "[/*comment*/" + OSM + "]",
                "[{\"license\":\"ODbL-1.0\"}]", "[{\"dataset\":\"OpenStreetMap\"}]",
                "[{\"dataset\":\"Fake\"," + OSM.substring(1) + "]",
                "[{\"record_id\":\"a\nb\"," + OSM.substring(1) + "]",
                "[{\"record_id\":truE," + OSM.substring(1) + "]",
                "[{\"nested\":[" + OSM + "]," + OSM.substring(1) + "]",
                "[" + OSM + ",null]", "[" + OSM + "," + source("OpenStreetMap", "CC-BY-4.0") + "]",
                "[" + source("City of Vancouver", "LicenseRef-Proprietary") + "," + OSM + "]",
                "[" + OSM + "," + source("Google Open Buildings", "ODbL-1.0") + "]",
                "[" + (OSM + ",").repeat(32) + OSM + "]", "[" + OSM + "]" + " ".repeat(16384))) {
            feature.put("sources", bad);
            var decoded = OvertureFeatures.read(tile(layer("building", 4096, feature, OUTER),
                    layer("building", 4096, tags("good"), OUTER)));
            assertEquals(List.of("good"), decoded.stream().map(f -> f.details().id()).toList());
        }
    }

    @Test void rejectsOversizeOrTruncatedTilesWithoutPublishingAPrefix() throws IOException {
        var good = layer("building", 4096, tags("good"), OUTER);
        assertThrows(IOException.class, () -> OvertureFeatures.read(new byte[24 * 1024 * 1024 + 1]));
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(good, layer("building", 0, tags("A"), OUTER))));
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(good, new Message().number(18).number(999))));
        var repeated = new Message();
        for (int i = 0; i < 65; i++) repeated.field(18, new Message().number(0).number(0));
        var tooMany = layer("building", 4096, tags("bad"), OUTER).field(18, repeated);
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(good, tooMany)));
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(tooMany, good)));
        int[] tooLong = new int[8193 * 2];
        assertThrows(IOException.class, () -> read(tags("A"), tooLong));
        assertThrows(IOException.class, () -> read(tags("x".repeat(65537)), OUTER));
        assertTrue(read(tags("x".repeat(129)), OUTER).isEmpty());
    }

    @Test void boundsRepeatedDictionaryReferencesAndFeatureCountsAcrossLayers() {
        var good = layer("building", 4096, tags("good"), OUTER);
        var large = new Message().text(10, "building_part").text(26, "sources")
                .field(34, new Message().text(10, "x".repeat(65536)));
        var repeated = new Message().field(18, new Message().number(0).number(0));
        for (int i = 0; i < 512; i++) large.field(18, repeated);
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(good, large)));
        var numerous = new Message().text(10, "building");
        for (int i = 0; i < 65536; i++) numerous.field(18, new Message());
        assertThrows(IOException.class, () -> OvertureFeatures.read(tile(numerous, good)));
    }

    @Test void duplicateSourceTagCannotHideAnUnsupportedLicense() throws IOException {
        var bad = new Message().text(10, "building").text(26, "id").text(26, "sources")
                .field(34, new Message().text(10, "A")).field(34, new Message().text(10, "[" + OSM + "]"))
                .field(34, new Message().text(10, "[" + source("Unknown", "ODbL-1.0") + "]"));
        var polygon = new Message().number(9).delta(200).delta(200).number(18)
                .delta(100).delta(0).delta(0).delta(100).number(15);
        bad.field(18, new Message().field(18, new Message().number(0).number(0).number(1).number(2))
                .field(18, new Message().number(1).number(1)).number(24).number(3).field(34, polygon));
        assertTrue(OvertureFeatures.read(tile(bad)).isEmpty());
    }

    private static String source(String name, String license) {
        return "{\"dataset\":\"" + name + "\",\"license\":\"" + license + "\"}";
    }

    private static Map<String, Object> tags(String id) {
        var tags = new LinkedHashMap<String, Object>();
        tags.put("id", id);
        tags.put("sources", "[" + OSM + "]");
        return tags;
    }

    private static List<OvertureFeatures.Feature> read(Map<String, Object> tags, int[]... rings) throws IOException {
        return OvertureFeatures.read(tile(layer("building", 4096, tags, rings)));
    }

    private static byte[] tile(Message... layers) {
        var tile = new Message();
        for (var layer : layers) tile.field(26, layer);
        return tile.toByteArray();
    }

    /** Synthetic MVT only. The feature comes before its dictionary and extent. */
    private static Message layer(String name, int extent, Map<String, Object> tags, int[]... rings) {
        var pairs = new Message();
        for (int i = 0; i < tags.size(); i++) pairs.number(i).number(i);
        var polygon = new Message();
        int x = 0, y = 0;
        for (int[] ring : rings) {
            for (int i = 0; i < ring.length; i += 2) {
                if (i == 0) polygon.number(9);
                if (i == 2) polygon.number(((ring.length / 2 - 1) << 3) | 2);
                polygon.delta(ring[i] - x).delta(ring[i + 1] - y);
                x = ring[i];
                y = ring[i + 1];
            }
            polygon.number(15);
        }
        var feature = new Message().field(18, pairs).number(24).number(3).field(34, polygon);
        var layer = new Message().text(10, name).field(18, feature).number(40).number(extent).number(120).number(2);
        tags.forEach((key, value) -> layer.text(26, key).field(34, switch (value) {
            case Integer n -> new Message().number(32).number(n);
            case Long n -> new Message().number(40).number(n);
            case Float f -> new Message().number(21).fixed(Float.floatToIntBits(f), 4);
            case Double d -> new Message().number(25).fixed(Double.doubleToLongBits(d), 8);
            case Boolean b -> new Message().number(56).number(b ? 1 : 0);
            case Message m -> m;
            default -> new Message().text(10, value.toString());
        }));
        return layer;
    }

    private static final class Message extends ByteArrayOutputStream {
        Message number(long n) {
            while ((n & ~127L) != 0) {
                write(128 | (int) n & 127);
                n >>>= 7;
            }
            write((int) n);
            return this;
        }

        Message delta(int n) { return number((n << 1) ^ (n >> 31)); }

        Message fixed(long n, int bytes) {
            for (int i = 0; i < bytes; i++) write((int) (n >>> (i * 8)));
            return this;
        }

        Message field(int tag, Message m) {
            number(tag).number(m.size());
            writeBytes(m.toByteArray());
            return this;
        }

        Message text(int tag, String text) {
            byte[] bytes = text.getBytes(UTF_8);
            number(tag).number(bytes.length);
            writeBytes(bytes);
            return this;
        }
    }
}
