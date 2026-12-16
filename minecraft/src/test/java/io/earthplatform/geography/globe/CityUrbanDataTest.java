package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.GeoPoint;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CityUrbanDataTest {
    private static final double UNIT = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);

    @Test void parserAddsOnlyV4CoverAndExposedWaterways() throws Exception {
        var mvt = new Mvt();
        var lines = mvt.layer("waterway");
        for (String kind : List.of("river", "stream", "canal"))
            lines.line(Map.of("class", kind), new int[]{200, 200, 500, 200});
        for (var tags : List.<Map<String, Object>>of(
                Map.of("brunnel", "tunnel"), Map.of("brunnel", "culvert"), Map.of("brunnel", "covered"),
                Map.of("tunnel", "yes"), Map.of("covered", "yes"), Map.of("culvert", 1),
                Map.of("intermittent", "yes"), Map.of("intermittent", 1), Map.of("layer", -1))) {
            var t = new LinkedHashMap<String, Object>(tags); t.put("class", "stream");
            lines.line(t, new int[]{200, 250, 500, 250});
        }
        mvt.layer("landcover").polygon(Map.of("class", "wood"), rect(100, 100, 300, 300))
                .polygon(Map.of("class", "forest"), rect(400, 100, 600, 300));
        mvt.layer("landuse").polygon(Map.of("class", "park"), rect(100, 400, 300, 600));
        mvt.layer("park").polygon(Map.of("class", "public_park"), rect(400, 400, 600, 600));
        byte[] bytes = mvt.build();
        var legacy = CityTile.read(bytes);
        assertEquals(1, legacy.areas.size());
        assertEquals(GRASS, legacy.areas.getFirst().flags());
        assertTrue(legacy.strokes.isEmpty());
        var urban = CityTile.read(bytes, true);
        assertEquals(4, urban.areas.size());
        assertEquals(3, urban.strokes.size());
        assertTrue(urban.strokes.stream().allMatch(s -> s.flags() == WATERWAY));
        assertEquals(WOOD, urban.areas.getFirst().flags());
        assertEquals(GRASS | PARK, urban.areas.get(2).flags());
    }

    @Test void fineCoarseAndNonMercatorRetainEveryBit(@TempDir Path world) throws Exception {
        byte[] bytes = new Mvt().layer("landcover")
                .polygon(Map.of("class", "wood"), rect(100, 100, 900, 900))
                .layer("landuse").polygon(Map.of("class", "park"), rect(100, 100, 900, 900))
                .layer("waterway").line(Map.of("class", "stream"), new int[]{100, 400, 900, 400})
                .layer("transportation").line(Map.of("class", "pier"), new int[]{100, 400, 900, 400})
                .build();
        CityFixture.write(world, 8192, 8192, bytes);
        int x = (int) (400 * UNIT), z = x;
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        var fine = urban.query(x, z, 16, true).waterfront();
        var coarse = urban.query(x, z, 64, true).waterfront();
        var rotated = new CitySource(world, new Transposed(), false, null, true).query(z, x, 64, true).waterfront();
        assertEquals(WOOD | GRASS | PARK | WATERWAY | PIER, fine.flags(x, z));
        assertTrue(fine.has(x, z, WATERWAY));
        assertFalse(fine.has(x, z + 4, WATERWAY), "Waterways must not use the broad parking radius");
        for (int dz = -10; dz < 16; dz++) for (int dx = -10; dx < 16; dx++) {
            int expected = fine.flags(x + dx, z + dz);
            assertEquals(expected, coarse.flags(x + dx, z + dz));
            assertEquals(expected, rotated.flags(z + dz, x + dx));
            for (int flag : new int[]{WOOD, PARK, WATERWAY, PIER}) {
                assertEquals((expected & flag) != 0, fine.has(x + dx, z + dz, flag));
                if ((expected & flag) != 0) {
                    assertTrue(coarse.mayHave(x + dx, z + dz, x + dx + 1, z + dz + 1, flag));
                    assertTrue(rotated.mayHave(z + dz, x + dx, z + dz + 1, x + dx + 1, flag));
                }
            }
        }
        var v3 = new CitySource(world, MercatorGrid.UNIT, false, null).query(x, z, 16, true).waterfront();
        assertEquals(GRASS | PIER, v3.flags(x, z));
        assertFalse(v3.mayHave(WOOD | PARK | WATERWAY));
        assertSame(EMPTY, urban.query(x, z, 16).waterfront());
    }

    @Test void contextCrossesBinsAtEveryQueryStepWithoutChangingRoads(@TempDir Path world) throws Exception {
        byte[] bytes = new Mvt().layer("building")
                .polygon(Map.of("render_height", 12), rect(90, 180, 104, 200))
                .layer("transportation").line(Map.of("class", "minor"), new int[]{80, 190, 250, 190}).build();
        CityFixture.write(world, 8192, 8192, bytes);
        var legacy = new CitySource(world, MercatorGrid.UNIT, false, null);
        var urban = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int step : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512}) {
            var old = legacy.query(64, 100, step);
            var now = urban.query(64, 100, step);
            assertTrue(old.buildings().isEmpty());
            assertEquals(1, now.buildings().size(), "12 block context across bin at step " + step);
            assertEquals(old.roads(), now.roads());
        }
    }

    @Test void contextAtClippedTileEdgeDoesNotFetchNeighbourOrRewriteSnapshot(@TempDir Path world) throws Exception {
        // The view and its existing road margin stay east of x=0. The halo-only building is clipped west.
        byte[] bytes = CityFixture.building(12, rect(-64, 180, 20, 210));
        CityFixture.write(world, 8192, 8192, bytes);
        Path saved = world.resolve("cities").resolve(CitySource.ID).resolve("8192/8192.mvt.gz");
        byte[] before = Files.readAllBytes(saved);
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int width : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512})
            assertEquals(1, source.query(20, 100, width).buildings().size());
        assertArrayEquals(before, Files.readAllBytes(saved));
        try (var files = Files.walk(world)) {
            assertEquals(1, files.filter(p -> p.toString().endsWith(".mvt.gz")).count());
        }
    }

    @Test void contextIncludesBothSidesOfAnExistingTileSeamAtEveryStep(@TempDir Path world) throws Exception {
        CityFixture.write(world, 8191, 8192, CityFixture.building(12, rect(4080, 180, 4092, 210)));
        CityFixture.write(world, 8192, 8192, CityFixture.building(12, rect(8, 180, 24, 210)));
        var source = new CitySource(world, MercatorGrid.UNIT, false, null, true);
        for (int width : new int[]{1, 2, 4, 8, 16, 32, 64, 128, 256, 512})
            assertEquals(2, source.query(2, 100, width).buildings().size(), "Tile seam context at " + width);
        assertTrue(new CitySource(world, MercatorGrid.UNIT, false, null).query(2, 100, 1).buildings().isEmpty());
    }

    private static int[] rect(int x0, int y0, int x1, int y1) {
        return new int[]{x0, y0, x1, y0, x1, y1, x0, y1};
    }

    /** Exercises the non-Mercator projection path with an exactly invertible rotated grid. */
    private static final class Transposed implements GlobeProjection {
        public String id() { return "test-transposed"; }
        public double metresPerBlock() { return 1; }
        public GeoPoint tryGeographic(double x, double z) { return MercatorGrid.UNIT.tryGeographic(z, x); }
        public double[] toBlock(double lat, double lon) {
            double[] p = MercatorGrid.UNIT.toBlock(lat, lon); return new double[]{p[1], p[0]};
        }
        public double groundMetresPerBlock(double x, double z) { return MercatorGrid.UNIT.groundMetresPerBlock(z, x); }
        public boolean wrapsEastWest() { return false; }
        public double worldWidthBlocks() { return MercatorGrid.UNIT.worldWidthBlocks(); }
        public double[] eastUnit(double x, double z) { return new double[]{0, 1}; }
    }
    /** Minimal MVT v2 encoder for synthetic unit-test tiles. */
    private static final class Mvt {
        private final List<LayerBuilder> layers = new ArrayList<>();

        LayerBuilder layer(String name) { return layer(name, CityTile.EXTENT); }

        LayerBuilder layer(String name, int extent) {
            LayerBuilder b = new LayerBuilder(this, name, extent);
            layers.add(b);
            return b;
        }

        byte[] build() {
            Msg tile = new Msg();
            for (LayerBuilder l : layers) tile.field(26, l.encode());
            return tile.toByteArray();
        }

        static final class LayerBuilder {
            final Mvt parent;
            final String name;
            final int extent;
            final Map<String, Integer> keys = new LinkedHashMap<>();
            final Map<Object, Integer> values = new LinkedHashMap<>();
            final List<Msg> features = new ArrayList<>();

            LayerBuilder(Mvt parent, String name, int extent) {
                this.parent = parent;
                this.name = name;
                this.extent = extent;
            }

            LayerBuilder layer(String next) { return parent.layer(next); }

            LayerBuilder polygon(Map<String, Object> tags, int[]... rings) {
                Msg geom = new Msg();
                int x = 0, y = 0;
                for (int[] ring : rings) {
                    geom.number(9).delta(ring[0] - x).delta(ring[1] - y)
                            .number(((ring.length / 2 - 1) << 3) | 2);
                    x = ring[0];
                    y = ring[1];
                    for (int i = 2; i < ring.length; i += 2) {
                        geom.delta(ring[i] - x).delta(ring[i + 1] - y);
                        x = ring[i];
                        y = ring[i + 1];
                    }
                    geom.number(15);
                }
                addFeature(3, tags, geom);
                return this;
            }

            LayerBuilder line(Map<String, Object> tags, int[]... lines) {
                Msg geom = new Msg();
                int x = 0, y = 0;
                for (int[] line : lines) {
                    geom.number(9).delta(line[0] - x).delta(line[1] - y)
                            .number(((line.length / 2 - 1) << 3) | 2);
                    x = line[0];
                    y = line[1];
                    for (int i = 2; i < line.length; i += 2) {
                        geom.delta(line[i] - x).delta(line[i + 1] - y);
                        x = line[i];
                        y = line[i + 1];
                    }
                }
                addFeature(2, tags, geom);
                return this;
            }

            private void addFeature(int type, Map<String, Object> tags, Msg geom) {
                Msg tagMsg = new Msg();
                for (var e : tags.entrySet()) {
                    int ki = keys.computeIfAbsent(e.getKey(), k -> keys.size());
                    int vi = values.computeIfAbsent(e.getValue(), v -> values.size());
                    tagMsg.number(ki).number(vi);
                }
                features.add(new Msg().field(18, tagMsg).number(24).number(type).field(34, geom));
            }

            Msg encode() {
                Msg layer = new Msg().text(10, name);
                for (Msg f : features) layer.field(18, f);
                for (String k : keys.keySet()) layer.text(26, k);
                for (Object v : values.keySet()) {
                    Msg val = new Msg();
                    if (v instanceof String s) val.text(10, s);
                    else if (v instanceof Number n) val.number(40).number(n.intValue());
                    layer.field(34, val);
                }
                return layer.number(40).number(extent).number(120).number(2);
            }

            byte[] build() { return parent.build(); }
        }

        private static final class Msg extends ByteArrayOutputStream {
            Msg number(int n) {
                while ((n & ~127) != 0) {
                    write(128 | (n & 127));
                    n >>>= 7;
                }
                write(n);
                return this;
            }
            Msg delta(int d) { return number((d << 1) ^ (d >> 31)); }
            Msg field(int tag, byte[] bytes) {
                number(tag).number(bytes.length);
                writeBytes(bytes);
                return this;
            }
            Msg field(int tag, Msg m) { return field(tag, m.toByteArray()); }
            Msg text(int tag, String s) { return field(tag, s.getBytes(UTF_8)); }
        }
    }
}
