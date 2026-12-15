package io.earthplatform.geography.globe;

import static io.earthplatform.geography.globe.CityWaterfront.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CityWaterfrontTest {
    @Test void rasterFactoryValidatesBoundsAndCopiesImmutably() {
        assertTrue(EMPTY.isEmpty());
        assertEquals(0, EMPTY.flags(0, 0));
        assertEquals(0, EMPTY.flags(Integer.MIN_VALUE, Integer.MAX_VALUE));

        assertTrue(CityWaterfront.raster(10, 20, 0, new int[0]).isEmpty());
        assertTrue(CityWaterfront.raster(10, 20, 2, new int[4]).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> CityWaterfront.raster(0, 0, -1, new int[0]));
        assertThrows(IllegalArgumentException.class, () -> CityWaterfront.raster(0, 0, 2, null));
        assertThrows(IllegalArgumentException.class, () -> CityWaterfront.raster(0, 0, 2, new int[3]));

        int[] raw = {
                OCEAN, OCEAN | PIER, 0,
                SAND, GRASS | POOL, PITCH,
                0, LAKE, PARKING
        };
        CityWaterfront wf = CityWaterfront.raster(100, -50, 3, raw);
        assertFalse(wf.isEmpty());
        // Mutating the caller's array must not affect the mask.
        raw[0] = 0;
        raw[4] = 0;

        assertEquals(OCEAN, wf.flags(100, -50));
        assertEquals(OCEAN | PIER, wf.flags(101, -50));
        assertEquals(0, wf.flags(102, -50));
        assertEquals(SAND, wf.flags(100, -49));
        assertEquals(GRASS | POOL, wf.flags(101, -49));
        assertEquals(PITCH, wf.flags(102, -49));
        assertEquals(0, wf.flags(100, -48));
        assertEquals(LAKE, wf.flags(101, -48));
        assertEquals(PARKING, wf.flags(102, -48));

        // No halo: immediately outside [x, x + width) x [z, z + width) must return 0.
        assertEquals(0, wf.flags(99, -50));
        assertEquals(0, wf.flags(103, -50));
        assertEquals(0, wf.flags(100, -51));
        assertEquals(0, wf.flags(100, -47));
    }

    @Test void mayHavePiersHandlesEmptyAndBothRasterFormats() {
        assertFalse(EMPTY.mayHavePiers());
        assertFalse(CityWaterfront.raster(0, 0, 1, new int[]{OCEAN}).mayHavePiers());
        assertTrue(CityWaterfront.raster(0, 0, 1, new int[]{OCEAN | PIER}).mayHavePiers());
        assertFalse(CityWaterfront.raster(0, 0, 1, new int[]{256}).mayHavePiers());
        assertTrue(CityWaterfront.raster(0, 0, 1, new int[]{256 | PIER}).mayHavePiers());
    }

    @Test void mayHavePiersChecksCoarseCandidatesAndHalo(@TempDir Path world) throws Exception {
        byte[] tile = new Mvt()
                .layer("water").polygon(Map.of("class", "ocean"), rect(0, 0, 4096, 4096))
                .layer("transportation")
                    .polygon(Map.of("class", "pier"), rect(200, 200, 240, 240))
                    .line(Map.of("class", "pier"), new int[]{800, 800, 900, 800})
                .build();
        CityFixture.write(world, 8192, 8192, tile);
        var source = new CitySource(world, MercatorGrid.UNIT, false);
        double unit = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);
        int polygon = (int) Math.floor(220 * unit);
        int lineX = (int) Math.floor(850 * unit);
        int lineZ = (int) Math.floor(800 * unit);
        assertTrue(source.query(polygon, polygon, 32, true).waterfront().mayHavePiers());
        // The polygon is outside the query but inside its halo.
        assertTrue(source.query(polygon + 15, polygon, 32, true).waterfront().mayHavePiers());
        assertTrue(source.query(lineX, lineZ, 32, true).waterfront().mayHavePiers());
        assertFalse(source.query((int) (1400 * unit), (int) (1400 * unit), 32, true)
                .waterfront().mayHavePiers());
        assertTrue(source.query(polygon, polygon, 16, true).waterfront().mayHavePiers());
    }

    @Test void legacyThreeArgQueryAndTwoArgFeaturesPreserveV1(@TempDir Path world) throws Exception {
        var legacyFeatures = new CitySource.Features(List.of(), List.of());
        assertSame(EMPTY, legacyFeatures.waterfront());
        assertTrue(legacyFeatures.waterfront().isEmpty());

        byte[] tile = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(0, 0, 4096, 4096))
                .layer("transportation")
                    .polygon(Map.of("class", "pier"), rect(100, 100, 300, 300))
                    .line(Map.of("class", "pier"), new int[]{100, 400, 300, 400})
                    .line(Map.of("class", "service", "service", "parking_aisle"), new int[]{100, 500, 300, 500})
                .layer("landcover")
                    .polygon(Map.of("class", "grass"), rect(0, 0, 4096, 4096))
                .build();
        CityFixture.write(world, 8192, 8192, tile);

        var source = new CitySource(world, MercatorGrid.UNIT, false);
        var v1 = source.query(60, 260, 64);
        assertTrue(v1.waterfront().isEmpty());
        assertEquals(0, v1.waterfront().flags(80, 280));
        // Only the service parking_aisle road should appear in roads; piers must not become roads.
        assertEquals(1, v1.roads().size());
        assertEquals("service", v1.roads().getFirst().kind());

        var explicitFalse = source.query(60, 260, 64, false);
        assertTrue(explicitFalse.waterfront().isEmpty());
        assertEquals(v1.roads(), explicitFalse.roads());
    }

    @Test void parsesAllWaterfrontLayersHolesPiersAndHalo(@TempDir Path world) throws Exception {
        // In MercatorGrid.UNIT, tile (8192, 8192) starts at block (0, 0), ~0.597 blocks per MVT unit.
        byte[] tile = new Mvt()
                .layer("water")
                    // Ocean with an island hole (CCW) in [200..400, 200..400].
                    .polygon(Map.of("class", "ocean"),
                            rect(100, 100, 500, 500),
                            ccwRect(200, 200, 400, 400))
                    .polygon(Map.of("class", "lake", "intermittent", 0), rect(600, 100, 800, 300))
                    .polygon(Map.of("class", "pond", "intermittent", 1), rect(900, 100, 1100, 300))
                    .polygon(Map.of("class", "swimming_pool", "intermittent", 0), rect(600, 400, 700, 500))
                .layer("transportation")
                    .polygon(Map.of("class", "pier"), rect(120, 120, 180, 180))
                    .line(Map.of("class", "pier", "brunnel", "bridge", "layer", 1), new int[]{200, 150, 400, 150})
                    .line(Map.of("class", "pier", "brunnel", "tunnel"), new int[]{200, 180, 400, 180})
                    .line(Map.of("class", "service", "service", "parking_aisle"), new int[]{800, 600, 900, 600})
                .layer("landcover")
                    .polygon(Map.of("class", "grass", "subclass", "grass"), rect(220, 220, 380, 380))
                    .polygon(Map.of("class", "sand", "subclass", "beach"), rect(1000, 400, 1100, 500))
                .layer("landuse")
                    .polygon(Map.of("class", "park"), rect(1200, 400, 1300, 500))
                    .polygon(Map.of("class", "pitch"), rect(1400, 400, 1500, 500))
                    .polygon(Map.of("class", "parking"), rect(1600, 400, 1700, 500))
                .build();
        CityFixture.write(world, 8192, 8192, tile);

        var source = new CitySource(world, MercatorGrid.UNIT, false);
        double unit = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);

        // Ocean + pier polygon + bridge pier line + island hole with grass.
        int qx = (int) Math.floor(150 * unit);
        int qz = (int) Math.floor(150 * unit);
        CityWaterfront wf = source.query(qx, qz, 256, true).waterfront();
        assertFalse(wf.isEmpty());

        // Inside ocean AND pier polygon.
        int pierPolyX = (int) Math.floor(150 * unit);
        int pierPolyZ = (int) Math.floor(150 * unit);
        assertEquals(OCEAN | PIER, wf.flags(pierPolyX, pierPolyZ));

        // On bridge pier line over ocean.
        int pierLineX = (int) Math.floor(300 * unit);
        int pierLineZ = (int) Math.floor(150 * unit);
        assertEquals(OCEAN | PIER, wf.flags(pierLineX, pierLineZ));

        // Tunnel pier must be excluded (only ocean remains).
        int tunnelPierZ = (int) Math.floor(180 * unit);
        assertEquals(OCEAN, wf.flags(pierLineX, tunnelPierZ));

        // Inside island hole: OCEAN punched out, GRASS present.
        int islandX = (int) Math.floor(300 * unit);
        int islandZ = (int) Math.floor(300 * unit);
        assertEquals(GRASS, wf.flags(islandX, islandZ));

        // Check remaining feature classes in a coarse query spanning them.
        int bx = (int) Math.floor(580 * unit);
        int bz = (int) Math.floor(80 * unit);
        CityWaterfront land = source.query(bx, bz, 512, true).waterfront();
        assertEquals(LAKE, land.flags((int) Math.floor(700 * unit), (int) Math.floor(200 * unit)));
        // Intermittent pond is skipped.
        assertEquals(0, land.flags((int) Math.floor(1000 * unit), (int) Math.floor(200 * unit)));
        assertEquals(POOL, land.flags((int) Math.floor(650 * unit), (int) Math.floor(450 * unit)));
        assertEquals(PARKING, land.flags((int) Math.floor(850 * unit), (int) Math.floor(600 * unit)));
        assertEquals(SAND, land.flags((int) Math.floor(1050 * unit), (int) Math.floor(450 * unit)));
        assertEquals(GRASS, land.flags((int) Math.floor(1250 * unit), (int) Math.floor(450 * unit)));

        CityWaterfront more = source.query((int) Math.floor(1380 * unit), (int) Math.floor(380 * unit), 256, true).waterfront();
        assertEquals(PITCH, more.flags((int) Math.floor(1450 * unit), (int) Math.floor(450 * unit)));
        assertEquals(PARKING, more.flags((int) Math.floor(1650 * unit), (int) Math.floor(450 * unit)));

        // Halo check: fine 16x16 query strictly inside ocean must cover +/-12 and return 0 at +/-13.
        int hx = (int) Math.floor(220 * unit);
        int hz = (int) Math.floor(435 * unit);
        CityWaterfront fine = source.query(hx, hz, 16, true).waterfront();
        assertEquals(OCEAN, fine.flags(hx - 12, hz - 12));
        assertEquals(OCEAN, fine.flags(hx + 15 + 12, hz + 15 + 12));
        assertEquals(0, fine.flags(hx - 13, hz));
        assertEquals(0, fine.flags(hx + 16 + 12, hz));
        assertEquals(0, fine.flags(hx, hz - 13));
        assertEquals(0, fine.flags(hx, hz + 16 + 12));
    }

    @Test void halfOpenSeamsHaveNoGapsOrClippedBufferLeaks(@TempDir Path world) throws Exception {
        // Two adjacent tiles meeting at block x = 0:
        // - z in [200..600]: both tiles have ocean clipped tightly to [0..4096] (zero buffer) -> no gap at x = 0.
        // - z in [800..1200]: west tile has ocean extending into its +64 buffer [3800..4160], east tile has NONE
        //   -> no fake ocean stub leaks into east tile (x >= 0).
        // - z in [1400..1800] inside east tile: ocean and sand share a diagonal boundary -> every block gets exactly one.
        byte[] west = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(3800, 200, 4096, 600))
                    .polygon(Map.of("class", "ocean"), rect(3800, 800, 4160, 1200))
                .build();
        byte[] east = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(0, 200, 300, 600))
                    .polygon(Map.of("class", "ocean"), new int[]{100, 1400, 300, 1400, 100, 1800})
                .layer("landcover")
                    .polygon(Map.of("class", "sand"), new int[]{300, 1400, 300, 1800, 100, 1800})
                .build();
        CityFixture.write(world, 8191, 8192, west);
        CityFixture.write(world, 8192, 8192, east);

        var source = new CitySource(world, MercatorGrid.UNIT, false);
        double unit = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);

        // Zero-buffer seam: continuous OCEAN across x = 0 in both fine (16) and coarse (64) queries.
        int seamZ = (int) Math.floor(400 * unit);
        CityWaterfront fineSeam = source.query(-8, seamZ - 8, 16, true).waterfront();
        CityWaterfront coarseSeam = source.query(-32, seamZ - 32, 64, true).waterfront();
        for (int bx = -20; bx < 20; bx++) {
            assertEquals(OCEAN, fineSeam.flags(bx, seamZ), "fine seam gap at x=" + bx);
            assertEquals(OCEAN, coarseSeam.flags(bx, seamZ), "coarse seam gap at x=" + bx);
        }

        // Clipped buffer must not bleed into empty neighbour tile.
        int bleedZ = (int) Math.floor(1000 * unit);
        CityWaterfront fineBleed = source.query(-8, bleedZ - 8, 16, true).waterfront();
        CityWaterfront coarseBleed = source.query(-32, bleedZ - 32, 64, true).waterfront();
        for (int bx = -16; bx < 0; bx++) {
            assertEquals(OCEAN, fineBleed.flags(bx, bleedZ));
            assertEquals(OCEAN, coarseBleed.flags(bx, bleedZ));
        }
        for (int bx = 0; bx < 16; bx++) {
            assertEquals(0, fineBleed.flags(bx, bleedZ), "fake buffer edge leaked at x=" + bx);
            assertEquals(0, coarseBleed.flags(bx, bleedZ), "coarse buffer edge leaked at x=" + bx);
        }

        // Shared diagonal edge inside east tile: every interior block belongs to OCEAN or SAND, never both or neither.
        int diagX = (int) Math.floor(200 * unit) - 8;
        int diagZ = (int) Math.floor(1600 * unit) - 8;
        CityWaterfront fineDiag = source.query(diagX, diagZ, 16, true).waterfront();
        CityWaterfront coarseDiag = source.query(diagX - 16, diagZ - 16, 64, true).waterfront();
        int diagOcean = 0, diagSand = 0;
        for (int bz = diagZ; bz < diagZ + 16; bz++) {
            for (int bx = diagX; bx < diagX + 16; bx++) {
                int f = fineDiag.flags(bx, bz);
                assertTrue(f == OCEAN || f == SAND, "expected exact partition at (" + bx + "," + bz + "), got " + f);
                assertEquals(f, coarseDiag.flags(bx, bz), "fine/coarse mismatch at (" + bx + "," + bz + ")");
                if (f == OCEAN) diagOcean++;
                else diagSand++;
            }
        }
        assertTrue(diagOcean > 0 && diagSand > 0);
    }

    @Test void fineAndCoarseAgreeBitForBitAndNeverFetchExtraTiles(@TempDir Path world) throws Exception {
        // Only write (8192, 8192); leave neighbours missing so any extra download attempt fails offline.
        byte[] tile = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(400, 400, 1200, 1200), ccwRect(650, 650, 850, 850))
                .layer("transportation")
                    .line(Map.of("class", "pier"), new int[]{600, 750, 900, 750})
                .layer("landcover")
                    .polygon(Map.of("class", "grass"), rect(660, 660, 840, 840))
                .build();
        CityFixture.write(world, 8192, 8192, tile);

        var source = new CitySource(world, MercatorGrid.UNIT, false);
        double unit = MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * (double) CityTile.EXTENT);
        int x0 = (int) Math.floor(640 * unit);
        int z0 = (int) Math.floor(730 * unit);

        CityWaterfront fine = source.query(x0, z0, 16, true).waterfront();
        CityWaterfront coarse = source.query(x0 - 32, z0 - 32, 128, true).waterfront();
        assertFalse(fine.isEmpty());
        assertFalse(coarse.isEmpty());

        int hitsOcean = 0, hitsPier = 0, hitsGrass = 0;
        for (int bz = z0 - 12; bz < z0 + 16 + 12; bz++) {
            for (int bx = x0 - 12; bx < x0 + 16 + 12; bx++) {
                int f = fine.flags(bx, bz);
                int c = coarse.flags(bx, bz);
                assertEquals(f, c, "mismatch at (" + bx + "," + bz + ")");
                if ((f & OCEAN) != 0) hitsOcean++;
                if ((f & PIER) != 0) hitsPier++;
                if ((f & GRASS) != 0) hitsGrass++;
            }
        }
        assertTrue(hitsOcean > 0 && hitsPier > 0 && hitsGrass > 0);
    }

    @Test void dymaxionCutKeepsLocalOceanAndRejectsSpanningPier(@TempDir Path world) throws Exception {
        // Tile 31/7800 straddles a cut through the Pacific in the BTE Dymaxion net.
        byte[] tile = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(0, 0, 4096, 4096))
                .layer("transportation")
                     .polygon(Map.of("class", "pier"), rect(1000, 1000, 1200, 1200))
                    .line(Map.of("class", "pier"), new int[]{410, 2048, 3686, 2048})
                .build();
        CityFixture.write(world, 31, 7800, tile);

        var grid = new BteDymaxionProjection(1);
        double[] west = grid.toBlock(8.570157714682571, 31.1 * 360.0 / 16384.0 - 180.0);
        int wx = (int) Math.floor(west[0]);
        int wz = (int) Math.floor(west[1]);

        var source = new CitySource(world, grid, false);
        CityWaterfront wf = source.query(wx - 8, wz - 8, 16, true).waterfront();
        assertFalse(wf.isEmpty());
        assertTrue(wf.mayHavePiers());
        assertEquals(OCEAN, wf.flags(wx, wz));
        // The cut-spanning pier segment must be dropped rather than painted across the net.
        assertEquals(0, wf.flags(wx, wz) & PIER);
    }

    @Test void parserBoundsStayStrictOnNewLayers() throws Exception {
        byte[] valid = new Mvt()
                .layer("water")
                    .polygon(Map.of("class", "ocean"), rect(0, 0, 100, 100))
                .build();
        assertEquals(1, CityTile.read(valid).areas.size());

        // Truncated payload still throws.
        assertThrows(IOException.class, () -> CityTile.read(java.util.Arrays.copyOf(valid, valid.length - 1)));

        // Unsupported extent on water layer still throws.
        byte[] badExtent = new Mvt()
                .layer("water", 2048)
                    .polygon(Map.of("class", "ocean"), rect(0, 0, 100, 100))
                .build();
        assertThrows(IOException.class, () -> CityTile.read(badExtent));

        // Out-of-bounds coordinate (> 2 * EXTENT) still throws.
        byte[] badCoord = new Mvt()
                .layer("landcover")
                    .polygon(Map.of("class", "grass"), rect(0, 0, 9000, 100))
                .build();
        assertThrows(IOException.class, () -> CityTile.read(badCoord));
    }

    private static int[] rect(int x0, int y0, int x1, int y1) {
        return new int[]{x0, y0, x1, y0, x1, y1, x0, y1};
    }

    private static int[] ccwRect(int x0, int y0, int x1, int y1) {
        return new int[]{x0, y0, x0, y1, x1, y1, x1, y0};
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
