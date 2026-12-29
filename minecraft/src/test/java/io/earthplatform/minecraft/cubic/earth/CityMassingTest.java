package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityMassingTest {
    private static final double X = -8911400, Y = 3087600;
    private static final double CELL = 4.0;

    private static CityHeights.Raster raster(int width, int height, short[] cells) {
        return new CityHeights.Raster(X, Y, CELL, width, height, cells);
    }

    private static void fill(short[] cells, int width, int c0, int r0, int c1, int r1, int decimetres) {
        for (int r = r0; r <= r1; r++) {
            for (int c = c0; c <= c1; c++) {
                cells[r * width + c] = (short) decimetres;
            }
        }
    }

    private static double[] rectangle(double x0, double y0, double x1, double y1) {
        return new double[]{x0, y0, x1, y0, x1, y1, x0, y1};
    }

    private static double[] rotatedRectangle(double cx, double cy, double halfW, double halfH, double degrees) {
        double rad = Math.toRadians(degrees);
        double ux = Math.cos(rad), uy = Math.sin(rad);
        double vx = -uy, vy = ux;
        return new double[]{
            cx - halfW * ux - halfH * vx, cy - halfW * uy - halfH * vy,
            cx + halfW * ux - halfH * vx, cy + halfW * uy - halfH * vy,
            cx + halfW * ux + halfH * vx, cy + halfW * uy + halfH * vy,
            cx - halfW * ux + halfH * vx, cy - halfW * uy + halfH * vy
        };
    }

    private static Building feature(GlobeProjection grid, long id, int height, int base, String colour,
                                    double[]... relativeMercatorRings) {
        List<double[]> projected = new ArrayList<>(relativeMercatorRings.length);
        for (double[] ring : relativeMercatorRings) {
            double[] blocks = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                var point = MercatorGrid.UNIT.geographic(X + ring[i], -(Y + ring[i + 1]));
                double[] block = grid.toBlock(point);
                blocks[i] = block[0];
                blocks[i + 1] = block[1];
            }
            projected.add(blocks);
        }
        return new Building(id, projected, height, base, colour);
    }

    private static Building featureAbsolute(GlobeProjection grid, long id, int height, int base, String colour,
                                            double minX, double minY, double maxX, double maxY) {
        return feature(grid, id, height, base, colour, rectangle(minX - X, minY - Y, maxX - X, maxY - Y));
    }

    private static Area toArea(List<double[]> rings) {
        Path2D.Double path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (double[] ring : rings) {
            path.moveTo(ring[0], ring[1]);
            for (int i = 2; i < ring.length; i += 2) path.lineTo(ring[i], ring[i + 1]);
            path.closePath();
        }
        return new Area(path);
    }

    private static double longestEdgeAngleDegrees(double[] ring) {
        double longest = -1.0, angle = 0.0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            double dx = ring[i] - ring[j], dy = ring[i + 1] - ring[j + 1];
            double len = Math.hypot(dx, dy);
            if (len > longest) {
                longest = len;
                angle = Math.toDegrees(Math.atan2(dy, dx));
            }
        }
        return angle;
    }

    @Test void twinTowersOnSharedPodiumSplitIntoBaseAndDistinctCrownsInBothProjections() {
        int w = 42, h = 26;
        short[] cells = new short[w * h];
        // Shared 22m podium across 148m x 84m lot, plus two distinct towers (~80m and ~56m).
        fill(cells, w, 2, 2, 38, 22, 220);
        fill(cells, w, 9, 5, 19, 15, 800);
        fill(cells, w, 25, 8, 34, 18, 560);
        var survey = raster(w, h, cells);

        for (GlobeProjection grid : List.of(new MercatorGrid(1), new MercatorGrid(1.12),
                new MercatorGrid(2), new BteDymaxionProjection())) {
            Building lot = feature(grid, 4242L, 86, 0, "salmon", rectangle(8, 8, 156, 92));
            List<Building> parts = CityMassing.parts(lot, grid, survey);
            assertEquals(3, parts.size(), grid.id());

            Building hotel = new Building(lot.id(), lot.rings(), lot.height(), lot.base(), lot.colour(), null, CityUse.LODGING);
            for (Building part : CityMassing.parts(hotel, grid, survey)) assertEquals(CityUse.LODGING, part.use(), "every part keeps the use");
            for (Building part : parts) assertEquals(CityUse.UNKNOWN, part.use());

            // Determinism check: identical call returns identical IDs and heights.
            List<Building> again = CityMassing.parts(lot, grid, survey);
            assertEquals(parts.size(), again.size());
            for (int i = 0; i < parts.size(); i++) {
                assertEquals(parts.get(i).id(), again.get(i).id(), grid.id());
                assertEquals(parts.get(i).height(), again.get(i).height(), grid.id());
                assertEquals(parts.get(i).base(), again.get(i).base(), grid.id());
            }

            Building podium = parts.getFirst();
            assertEquals(0, podium.base(), grid.id());
            assertTrue(podium.height() >= 20 && podium.height() <= 24, grid.id() + " podium=" + podium.height());
            assertNotEquals(5, podium.height(), grid.id());
            assertEquals(lot.rings(), podium.rings(), grid.id());

            Building primary = parts.get(1);
            Building secondary = parts.get(2);
            assertEquals(podium.height(), primary.base(), grid.id());
            assertEquals(podium.height(), secondary.base(), grid.id());
            // Never override explicit max height.
            assertEquals(86, primary.height(), grid.id());
            assertTrue(secondary.height() >= 52 && secondary.height() <= 60,
                    grid.id() + " secondary=" + secondary.height());

            Set<Long> ids = new HashSet<>();
            ids.add(lot.id());
            for (Building part : parts) {
                assertSame(lot, part.parent(), grid.id());
                assertEquals("salmon", part.colour(), grid.id());
                assertTrue(ids.add(part.id()), "child id must be distinct: " + part.id());
            }

            // Upper towers are disjoint and remain inside the original footprint.
            Area baseArea = toArea(lot.rings());
            Area a = toArea(primary.rings());
            Area b = toArea(secondary.rings());
            Area overlap = new Area(a);
            overlap.intersect(b);
            assertTrue(overlap.isEmpty(), grid.id() + " upper towers must not overlap");
            Area outsideA = new Area(a);
            outsideA.subtract(baseArea);
            assertTrue(outsideA.isEmpty(), grid.id() + " primary tower must stay inside footprint");
            Area outsideB = new Area(b);
            outsideB.subtract(baseArea);
            assertTrue(outsideB.isEmpty(), grid.id() + " secondary tower must stay inside footprint");
        }
    }

    @Test void rotatedFootprintProducesAlignedOrientedUpperTowers() {
        int w = 44, h = 44;
        short[] cells = new short[w * h];
        double cx = 88.0, cy = 88.0, deg = 30.0;
        double rad = Math.toRadians(deg);
        double ux = Math.cos(rad), uy = Math.sin(rad);
        double vx = -uy, vy = ux;
        for (int r = 0; r < h; r++) {
            double y = (r + 0.5) * CELL;
            for (int c = 0; c < w; c++) {
                double x = (c + 0.5) * CELL;
                double u = ux * (x - cx) + uy * (y - cy);
                double v = vx * (x - cx) + vy * (y - cy);
                if (Math.abs(u) <= 62 && Math.abs(v) <= 30) {
                    boolean westTower = u >= -48 && u <= -18 && Math.abs(v) <= 18;
                    boolean eastTower = u >= 18 && u <= 48 && Math.abs(v) <= 18;
                    cells[r * w + c] = (short) (westTower || eastTower ? 750 : 180);
                }
            }
        }
        var grid = MercatorGrid.UNIT;
        Building lot = feature(grid, 77L, 80, 0, "white", rotatedRectangle(cx, cy, 62, 30, deg));
        List<Building> parts = CityMassing.parts(lot, grid, raster(w, h, cells));
        assertEquals(3, parts.size());
        assertEquals(0, parts.get(0).base());
        assertEquals(18, parts.get(0).height());
        // Twin towers of matching surveyed height both preserve mapped max height.
        assertEquals(80, parts.get(1).height());
        assertEquals(80, parts.get(2).height());
        assertEquals(18, parts.get(1).base());
        assertEquals(18, parts.get(2).base());

        // Block coordinates flip Y (-my), so +30 deg in Mercator is -30 deg (mod 90) in block space.
        for (int i = 1; i <= 2; i++) {
            double angle = longestEdgeAngleDegrees(parts.get(i).rings().getFirst());
            double mod90 = ((angle + 30.0) % 90.0 + 90.0) % 90.0;
            double delta = Math.min(mod90, 90.0 - mod90);
            assertTrue(delta < 3.0, "expected upper tower aligned with rotated lot, delta=" + delta);
        }
    }

    @Test void singleHollowRoofTowerOnBroadPodiumMergesIntoOneCoherentCrown() {
        int w = 28, h = 24;
        short[] cells = new short[w * h];
        fill(cells, w, 2, 2, 25, 21, 160);
        // Hollow 9x9 tower perimeter at 86m with unknown (0) rooftop mechanical void inside.
        fill(cells, w, 10, 6, 18, 14, 860);
        fill(cells, w, 12, 8, 16, 12, 0);
        var grid = MercatorGrid.UNIT;
        Building lot = feature(grid, 99L, 90, 0, "beige", rectangle(8, 8, 104, 88));
        List<Building> parts = CityMassing.parts(lot, grid, raster(w, h, cells));
        assertEquals(2, parts.size());
        assertEquals(0, parts.get(0).base());
        assertEquals(16, parts.get(0).height());
        assertEquals(16, parts.get(1).base());
        assertEquals(90, parts.get(1).height());
    }

    @Test void threeTierMassingWithLargePrimaryTowerSeparatesPodiumAndSecondaryTower() {
        int w = 44, h = 24;
        short[] cells = new short[w * h];
        // ~40% podium at 18m, ~20% secondary tower at 50m, ~40% primary tower at 90m.
        fill(cells, w, 2, 2, 41, 21, 180);
        fill(cells, w, 4, 4, 19, 19, 900);
        fill(cells, w, 24, 6, 31, 15, 500);
        var grid = MercatorGrid.UNIT;
        Building lot = feature(grid, 303L, 92, 0, "#cccccc", rectangle(8, 8, 168, 88));
        List<Building> parts = CityMassing.parts(lot, grid, raster(w, h, cells));
        assertEquals(3, parts.size());
        assertEquals(18, parts.get(0).height());
        assertEquals(92, parts.get(1).height());
        assertEquals(50, parts.get(2).height());
        assertEquals(18, parts.get(1).base());
        assertEquals(18, parts.get(2).base());
    }

    @Test void uniformSlabSparseDataNoiseAndIneligibleFeaturesRemainUnchanged() {
        int w = 36, h = 24;
        var grid = MercatorGrid.UNIT;
        double[] lotRect = rectangle(8, 8, 136, 88);

        // Uniform tall slab: unchanged.
        short[] uniform = new short[w * h];
        Arrays.fill(uniform, (short) 720);
        assertTrue(CityMassing.parts(feature(grid, 1L, 76, 0, "", lotRect), grid, raster(w, h, uniform)).isEmpty());

        // Sparse survey (< 33% coverage): unchanged.
        short[] sparse = new short[w * h];
        fill(sparse, w, 5, 5, 8, 8, 800);
        fill(sparse, w, 20, 5, 23, 8, 180);
        assertTrue(CityMassing.parts(feature(grid, 2L, 84, 0, "", lotRect), grid, raster(w, h, sparse)).isEmpty());

        // Isolated high noise spikes on a low roof: unchanged.
        short[] noisy = new short[w * h];
        Arrays.fill(noisy, (short) 200);
        noisy[10 * w + 10] = 800;
        noisy[10 * w + 11] = 810;
        noisy[11 * w + 10] = 790;
        assertTrue(CityMassing.parts(feature(grid, 3L, 86, 0, "", lotRect), grid, raster(w, h, noisy)).isEmpty());

        // Survey predates building (mapped 86m, survey only 20m everywhere): unchanged.
        short[] predated = new short[w * h];
        Arrays.fill(predated, (short) 200);
        assertTrue(CityMassing.parts(feature(grid, 4L, 86, 0, "", lotRect), grid, raster(w, h, predated)).isEmpty());

        // Ineligible mapped heights (< 40m, nominal 5m) and raised parts (base > 0): unchanged.
        short[] twin = new short[w * h];
        fill(twin, w, 2, 2, 33, 21, 180);
        fill(twin, w, 6, 5, 14, 15, 760);
        fill(twin, w, 20, 5, 28, 15, 560);
        var twinSurvey = raster(w, h, twin);
        assertTrue(CityMassing.parts(feature(grid, 5L, 5, 0, "", lotRect), grid, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(feature(grid, 6L, 39, 0, "", lotRect), grid, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(feature(grid, 7L, 80, 10, "", lotRect), grid, twinSurvey).isEmpty());

        // Prior CityHeights.height behavior for nominal 5m remains intact.
        assertTrue(CityHeights.height(feature(grid, 5L, 5, 0, "", lotRect), grid, raster(w, h, uniform)) == 72);

        // Clipped, null, empty, and malformed inputs: unchanged.
        assertTrue(CityMassing.parts(feature(grid, 8L, 80, 0, "", rectangle(-20, 8, 136, 88)), grid, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(null, grid, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(feature(grid, 9L, 80, 0, "", lotRect), null, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(feature(grid, 10L, 80, 0, "", lotRect), grid, null).isEmpty());
        assertTrue(CityMassing.parts(new Building(11L, List.of(), 80, 0, ""), grid, twinSurvey).isEmpty());
        assertTrue(CityMassing.parts(new Building(12L, List.of(new double[]{Double.NaN, 0, 1, 1, 2, 2}), 80, 0, ""),
                grid, twinSurvey).isEmpty());
    }

    @Test void bundledSurveySplitsHarborTwinTowersAndLeavesUniformTowerUnchanged() {
        for (GlobeProjection grid : List.of(new MercatorGrid(1.12), new BteDymaxionProjection())) {
            // Twin-tower + podium window in the bundled 2019 3DEP survey (~150x70 projected m, mapped 86m).
            Building harborTwin = featureAbsolute(grid, 4722063712L, 86, 0, "#d8a898",
                    -8911172.876983136, 3086825.7328653466, -8911022.876983136, 3086895.7328653466);
            List<Building> parts = CityHeights.parts(harborTwin, grid);
            assertEquals(3, parts.size(), grid.id());
            assertEquals(0, parts.get(0).base(), grid.id());
            assertTrue(parts.get(0).height() >= 18 && parts.get(0).height() <= 28,
                    grid.id() + " podium=" + parts.get(0).height());
            assertEquals(86, parts.get(1).height(), grid.id());
            assertEquals(parts.get(0).height(), parts.get(1).base(), grid.id());
            assertTrue(parts.get(2).height() >= 50 && parts.get(2).height() <= 62,
                    grid.id() + " secondary=" + parts.get(2).height());
            assertEquals(parts.get(0).height(), parts.get(2).base(), grid.id());
            assertEquals("#d8a898", parts.get(0).colour(), grid.id());
            assertEquals("#d8a898", parts.get(1).colour(), grid.id());
            assertEquals("#d8a898", parts.get(2).colour(), grid.id());

            // Uniform tall slab in the bundled survey remains unchanged.
            Building uniformSlab = featureAbsolute(grid, 1001L, 60, 0, "",
                    -8911619.876983136, 3087898.7328653466, -8911579.876983136, 3088034.7328653466);
            assertTrue(CityHeights.parts(uniformSlab, grid).isEmpty(), grid.id() + " uniform slab should stay unchanged");

            // U/L-shaped tall courtyard block remains unchanged rather than swallowing its courtyard.
            Building courtyardBlock = featureAbsolute(grid, 1002L, 72, 0, "",
                    -8911871.876983136, 3086614.7328653466, -8911763.876983136, 3086726.7328653466);
            assertTrue(CityHeights.parts(courtyardBlock, grid).isEmpty(),
                    grid.id() + " L/U courtyard block should stay unchanged");
        }
    }
}
