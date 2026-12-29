package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.far.Far;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The streets-v4 skyline from measured building heights ({@link BuildingHeightMap}: one average for each cell of some
 * 90 m). Heights are metres above the ground, and a block is a metre tall everywhere; across the ground a block is a
 * metre only at the world's home latitude, so distances are worked out in degrees and metres.
 *
 * <p>A cell is not drawn as one flat plate. The land is cut into lots of {@value #LOT} blocks. Each cell has one tower, as
 * tall as the map says, at a spot of its own, and the lots round it are lower and uneven, so that a cell's lots
 * average its typical height. That typical height leans on the cells around it, because a cell with a tower in it
 * holds the tower's height while most of its buildings are as tall as their neighbours'. A coarse voxel holds many lots and
 * takes a power mean of them: one tower in a low quarter still shows, but does not lift the whole voxel to its height.
 * Everything depends on the place and the map alone, so any thread draws the same column in any order.
 *
 * <p>The numbers were fitted on New York, London and Edam against the mapped buildings (see {@code CitySkylineBench}).
 */
final class CitySkyline implements CityHeightSource {
    /** Change this with anything that changes what is drawn. */
    static final String STAMP = "wsf3d-v02-1";

    private static final int LOT_SHIFT = 5, LOT = 1 << LOT_SHIFT;
    /** How far a cell's typical height follows its own value, the rest being its neighbourhood's. */
    private static final double OWN = 0.6;
    /** A tower over its cell's typical height at least, where the map's value is no higher. */
    private static final double TALLEST = 1.3;
    /** Metres from a tower's middle that lots belong to it. */
    private static final double TOWER_RADIUS = 28;
    /** The least the other lots average, as a share of the typical height, and how far each strays from that. */
    private static final double LEAST = 0.5, SPREAD = 0.45;
    /** Cells looked at on each side for the neighbourhood. */
    private static final int AROUND = 2;
    /** Land cover says built up and the map holds nothing: yards, sheds and new small houses, not towers. */
    private static final double SMALL_TOWN = 4, SMALL_TOWN_SPREAD = 3;
    private static final int LOWEST = 3;
    /** How long a column waits for a sheet that is being read, from when it was first asked for. */
    private static final long PATIENCE_MILLIS = 250;
    private static final double METRES_PER_DEGREE = 111_195;

    private static final long SALT_LOT = 0x2545F4914F6CDD1DL, SALT_TOWER_X = 0x9E6C63D0876A9A35L, SALT_TOWER_Z = 0xD1B54A32D192ED03L;
    private static final double[] WEIGHT = new double[(2 * AROUND + 1) * (2 * AROUND + 1)];
    /** Logarithms of heights by tenths of a metre. */
    private static final float[] LOG = new float[8192];
    static {
        for (int z = -AROUND; z <= AROUND; z++) for (int x = -AROUND; x <= AROUND; x++)
            WEIGHT[(z + AROUND) * (2 * AROUND + 1) + x + AROUND] = Math.exp(-(x * x + z * z) / (double) (AROUND * AROUND));
        for (int i = 0; i < LOG.length; i++) LOG[i] = (float) Math.log(Math.max(2, i / 10.0));
    }

    private final GlobeProjection grid;
    private final BuildingHeightMap map;
    private final BooleanSupplier onTick;

    /** @param onTick whether the calling thread is the server's, which never waits */
    CitySkyline(GlobeProjection grid, BuildingHeightMap map, BooleanSupplier onTick) {
        this.grid = grid;
        this.map = map;
        this.onTick = onTick;
    }

    @Override public boolean loads() { return true; }
    @Override public String stamp() { return STAMP; }
    /** Only a column's own source has heights at hand. */
    @Override public int lift(int x, int z, int voxel, int inferred) { return inferred; }

    @Override public CityHeightSource column(int level, int cx, int cz, boolean wait) {
        int width = Far.SIZE << level;
        // The 18 by 18 cells a column samples, which reach one voxel past it, on nine by nine places.
        double west = (double) cx * width - (1 << level), north = (double) cz * width - (1 << level), side = width + (2 << level);
        List<double[]> places = new ArrayList<>(81);
        for (int j = 0; j <= 8; j++) for (int i = 0; i <= 8; i++) {
            GeoPoint p = grid.tryGeographic(west + side * i / 8, north + side * j / 8);
            if (p != null) places.add(new double[] {p.latitude(), p.longitude()});
        }
        if (places.isEmpty()) return INFERRED;
        BuildingHeightMap.Cells cells = map.cells(places, AROUND + 1, wait && !onTick.getAsBoolean() ? PATIENCE_MILLIS : 0);
        if (cells.whole()) return new Column(cells, level);
        cells.request();
        if (wait) throw new MissingTerrainException("Awaiting building heights at " + cx * width + ", " + cz * width);
        return INFERRED;
    }

    /** One map cell, worked out once for a column. */
    private static final class Cell {
        final int column, row;
        /** Whether the map has a height here; without one the rest is unset. */
        final boolean measured;
        double tower, others, towerEast, towerSouth, radius, cosine;
        Cell(int column, int row, boolean measured) {
            this.column = column;
            this.row = row;
            this.measured = measured;
        }
    }

    private final class Column implements CityHeightSource {
        private final BuildingHeightMap.Cells cells;
        private final Cell[] memo;
        /** Web Mercator's rows have one latitude each and its columns one longitude. */
        private final boolean straight = grid.isWebMercator();
        private final double metresEast, metresSouth;
        private double longitude, latitude, atX = Double.NaN, atZ = Double.NaN;

        Column(BuildingHeightMap.Cells cells, int level) {
            this.cells = cells;
            memo = new Cell[level >= 7 ? 4096 : level >= 5 ? 1024 : 256];
            metresEast = cells.cellWidth() * METRES_PER_DEGREE;
            metresSouth = cells.cellHeight() * METRES_PER_DEGREE;
        }

        @Override public boolean stands(int x, int z) {
            return at(x + 0.5, z + 0.5) && cells.decimetres(cells.column(longitude), cells.row(latitude)) >= 0;
        }

        @Override public int lift(int x, int z, int voxel, int inferred) {
            int lots = Math.max(1, voxel >> LOT_SHIFT);
            double lift;
            if (lots == 1) lift = lot(x >> LOT_SHIFT, z >> LOT_SHIFT, inferred);
            else {
                int west = x - (voxel >> 1) >> LOT_SHIFT, north = z - (voxel >> 1) >> LOT_SHIFT;
                // The fourth power keeps a lone tower in sight a long way off; at 64 blocks the third is enough.
                boolean near = lots == 2;
                double sum = 0;
                for (int j = 0; j < lots; j++) for (int i = 0; i < lots; i++) {
                    double h = lot(west + i, north + j, inferred), squared = h * h;
                    sum += near ? squared * h : squared * squared;
                }
                sum /= lots * lots;
                lift = near ? Math.cbrt(sum) : Math.sqrt(Math.sqrt(sum));
            }
            return Math.max(LOWEST, (int) Math.round(lift));
        }

        /** The roofs of one lot, in blocks over the ground. */
        private double lot(int gx, int gz, int inferred) {
            if (!at((gx + 0.5) * LOT, (gz + 0.5) * LOT)) return inferred;
            int column = cells.column(longitude), row = cells.row(latitude);
            double roll = hash01(gx, gz, SALT_LOT);
            Cell cell = cell(column, row);
            if (cell == null) return inferred;
            if (!cell.measured) return SMALL_TOWN + SMALL_TOWN_SPREAD * roll;
            double east = (cells.east(column, longitude) * METRES_PER_DEGREE - cell.towerEast) * cell.cosine;
            double south = cells.south(row, latitude) * METRES_PER_DEGREE - cell.towerSouth;
            if (east * east + south * south < cell.radius * cell.radius) return cell.tower;
            return cell.others * (1 - SPREAD + 2 * SPREAD * roll);
        }

        /**
         * Finds a place's latitude and longitude. {@link MercatorGrid} answers from a row it worked out before, a hair
         * apart from one thread to the next; a lot on the edge of a cell must fall on the same side for all of them.
         */
        private boolean at(double x, double z) {
            if (straight) {
                if (x != atX) longitude = GeoPoint.wrapLongitude((atX = x) / grid.worldWidthBlocks() * 360);
                if (z != atZ) latitude = Math.toDegrees(Math.atan(Math.sinh(-2 * Math.PI * (atZ = z) / grid.worldWidthBlocks())));
                return true;
            }
            GeoPoint p = grid.tryGeographic(x, z);
            if (p == null) return false;
            latitude = p.latitude();
            longitude = p.longitude();
            return true;
        }

        private Cell cell(int column, int row) {
            int slot = (column * 31 + row) * 0x9E3779B9 >>> 32 - Integer.numberOfTrailingZeros(memo.length);
            Cell known = memo[slot];
            if (known != null && known.column == column && known.row == row) return known;
            int own = cells.decimetres(column, row);
            if (own == BuildingHeightMap.UNREAD) return null;
            Cell cell = new Cell(column, row, own >= 0);
            if (cell.measured) {
                double sum = 0, weight = 0;
                for (int j = -AROUND; j <= AROUND; j++) for (int i = -AROUND; i <= AROUND; i++) {
                    int beside = i == 0 ? column : cells.beside(column, i), value = cells.decimetres(beside, row + j);
                    if (value < 0) continue;
                    double w = WEIGHT[(j + AROUND) * (2 * AROUND + 1) + i + AROUND];
                    sum += w * LOG[Math.min(value, LOG.length - 1)];
                    weight += w;
                }
                double value = Math.max(2, own / 10.0);
                double typical = Math.exp(OWN * LOG[Math.min(own, LOG.length - 1)] + (1 - OWN) * sum / weight);
                cell.tower = Math.max(TALLEST * typical, value);
                // From the row's own latitude, so that it does not matter which lot asked first.
                double ground = cell.cosine = Math.cos(Math.toRadians(cells.latitude(row)));
                // A lot far wider than a tower still has one: the tower then covers as much ground as the lot.
                double radius = cell.radius = Math.max(TOWER_RADIUS, 0.5642 * LOT * (straight ? grid.metresPerBlock() * ground : grid.metresPerBlock()));
                double share = Math.min(0.6, Math.PI * radius * radius / (metresEast * ground * metresSouth));
                cell.others = Math.max(LEAST * typical, (typical - share * cell.tower) / (1 - share));
                cell.towerEast = metresEast * (0.25 + 0.5 * hash01(column, row, SALT_TOWER_X));
                cell.towerSouth = metresSouth * (0.25 + 0.5 * hash01(column, row, SALT_TOWER_Z));
            }
            return memo[slot] = cell;
        }
    }

    private static double hash01(int a, int b, long salt) {
        long h = (a * 0x9E3779B97F4A7C15L) ^ (b * 0xBF58476D1CE4E5B9L) ^ salt;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return ((h ^ (h >>> 31)) >>> 11) * (1.0 / (1L << 53));
    }
}
