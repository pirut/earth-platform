package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BteDymaxionProjection;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityHeightsTest {
    private static final double X = -8911400, Y = 3087600;

    private static short[] values(int decimetres) {
        short[] cells = new short[24*24];
        Arrays.fill(cells, (short) decimetres);
        return cells;
    }

    private static CityHeights.Raster raster(short[] cells) {
        return new CityHeights.Raster(X, Y, 4, 24, 24, cells);
    }

    private static double[] rectangle(double x, double y, double endX, double endY) {
        return new double[]{x,y,endX,y,endX,endY,x,endY};
    }

    private static Building feature(GlobeProjection grid, int height, int base, double[]... rings) {
        List<double[]> projected = new ArrayList<>();
        for (double[] ring : rings) {
            double[] blocks = new double[ring.length];
            for (int i = 0; i < ring.length; i += 2) {
                var point = MercatorGrid.UNIT.geographic(X+ring[i], -Y-ring[i+1]);
                double[] block = grid.toBlock(point);
                blocks[i] = block[0]; blocks[i+1] = block[1];
            }
            projected.add(blocks);
        }
        return new Building(1, projected, height, base, "");
    }

    @Test void measuresAboveGroundInEitherProjectionAndAtDifferentWorldScales() {
        var survey = raster(values(487));
        for (GlobeProjection grid : List.of(new MercatorGrid(1), new MercatorGrid(1.12),
                new MercatorGrid(3), new BteDymaxionProjection(), new BteDymaxionProjection(2))) {
            var feature = feature(grid, 5, 0, rectangle(1,1,95,95));
            assertEquals(49, CityHeights.height(feature, grid, survey), grid.id());
        }
    }

    @Test void courtyardAndNeighbouringTallCellsDoNotChangeTheRoof() {
        short[] cells = values(400);
        for (int row = 3; row < 21; row++) for (int col = 3; col < 21; col++) cells[row*24+col] = 900;
        // A narrow high stripe beyond the east wall is not part of the building.
        for (int row = 0; row < 24; row++) cells[row*24+23] = 1200;
        var grid = MercatorGrid.UNIT;
        var withHole = feature(grid, 5, 0, rectangle(1,1,91,95), rectangle(11,11,85,85));
        assertEquals(40, CityHeights.height(withHole, grid, raster(cells)));
        assertEquals(90, CityHeights.height(feature(grid, 5, 0, rectangle(1,1,91,95)), grid, raster(cells)));
    }

    @Test void narrowTowerKeepsEnoughInteriorSamplesAndIgnoresAnIsolatedSpike() {
        short[] cells = values(880);
        cells[12*24+1] = 2000;
        var grid = MercatorGrid.UNIT;
        assertEquals(88, CityHeights.height(feature(grid, 5, 0, rectangle(5,1,9,95)), grid, raster(cells)));
    }

    @Test void explicitMeasurementsAndRaisedPartsKeepTheirMappedHeights() {
        var grid = MercatorGrid.UNIT;
        for (int height : new int[]{4, 6, 36, 90})
            assertEquals(0, CityHeights.height(feature(grid, height, 0, rectangle(1,1,95,95)), grid));
        assertEquals(0, CityHeights.height(feature(grid, 5, 3, rectangle(1,1,95,95)), grid));
    }

    @Test void unknownSparseClippedAndMalformedFootprintsReturnZero() {
        var grid = MercatorGrid.UNIT;
        var ordinary = feature(grid, 5, 0, rectangle(1,1,95,95));
        assertEquals(0, CityHeights.height(ordinary, grid, raster(values(0))));
        short[] sparse = values(0);
        sparse[12*24+12] = sparse[12*24+13] = sparse[13*24+12] = 400;
        assertEquals(0, CityHeights.height(ordinary, grid, raster(sparse)));
        assertEquals(0, CityHeights.height(feature(grid, 5, 0, rectangle(-10,1,95,95)), grid, raster(values(400))));
        assertEquals(0, CityHeights.height(new Building(1,List.of(new double[]{Double.NaN,0,1,1,2,2}),5,0,""), grid, raster(values(400))));
        assertEquals(0, CityHeights.height(new Building(1,List.of(new double[]{0,0,1}),5,0,""), grid, raster(values(400))));
        assertEquals(0, CityHeights.height(new Building(1,List.of(new double[4098]),5,0,""), grid, raster(values(400))));
        assertEquals(0, CityHeights.height(new Building(1,List.of(),5,0,""), grid));
        assertEquals(0, CityHeights.height(null, grid));
    }

    @Test void rasterDefensivelyCopiesItsSamples() {
        short[] cells = values(400);
        var survey = raster(cells);
        Arrays.fill(cells, (short) 900);
        assertEquals(40, CityHeights.height(feature(MercatorGrid.UNIT, 5, 0, rectangle(1,1,95,95)), MercatorGrid.UNIT, survey));
    }

    private static byte[] packed(int width, int height, int value, boolean trailing) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(0x43485631);
            out.writeDouble(X); out.writeDouble(Y); out.writeDouble(4);
            out.writeInt(width); out.writeInt(height);
            out.writeShort(value);
            if (trailing) out.writeByte(1);
        }
        return bytes.toByteArray();
    }

    @Test void packReaderRejectsTruncationOversizedDimensionsAndInvalidValues() throws IOException {
        assertNotNull(CityHeights.read(new ByteArrayInputStream(packed(1,1,400,false))));
        assertThrows(IOException.class, () -> CityHeights.read(new ByteArrayInputStream(packed(24,24,400,false))));
        assertThrows(IOException.class, () -> CityHeights.read(new ByteArrayInputStream(packed(2000,2000,400,false))));
        assertThrows(IOException.class, () -> CityHeights.read(new ByteArrayInputStream(packed(1,1,4000,false))));
        assertThrows(IOException.class, () -> CityHeights.read(new ByteArrayInputStream(packed(1,1,400,true))));
    }

    @Test void outsideBundledCoverageReturnsUnknown() {
        assertEquals(0, CityHeights.height(feature(MercatorGrid.UNIT, 5, 0,
                rectangle(100000,100000,100100,100100)), MercatorGrid.UNIT));
    }

    @Test void bundledSurveyRetainsMeasuredRoofsInBothProjections() {
        // Windows chosen from connected class-6 survey cells, without map geometry.
        double[][] windows = {
                {-8911871.876983136, 3086614.7328653466, -8911763.876983136, 3086726.7328653466},
                {-8911619.876983136, 3087898.7328653466, -8911579.876983136, 3088034.7328653466},
                {-8911847.876983136, 3086842.7328653466, -8911763.876983136, 3086890.7328653466}
        };
        int[] expected = {68, 55, 67};
        for (GlobeProjection grid : List.of(new MercatorGrid(1.12), new BteDymaxionProjection())) {
            for (int i = 0; i < windows.length; i++) {
                double[] box = windows[i];
                Building roof = feature(grid, 5, 0, rectangle(box[0]-X,box[1]-Y,box[2]-X,box[3]-Y));
                assertEquals(expected[i], CityHeights.height(roof, grid), grid.id() + " window " + i);
            }
        }
    }
}
