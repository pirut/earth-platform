package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.minecraft.cubic.far.Far;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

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
    /** Map cells read past the places a column covers. */
    private static final int MARGIN = AROUND + 1;
    /** Land cover says built up and the map holds nothing: yards, sheds and new small houses, not towers. */
    private static final double SMALL_TOWN = 4, SMALL_TOWN_SPREAD = 3;
    private static final int LOWEST = 3;
    /** How long a column waits for a sheet saved on disk, from when it was first asked for. */
    private static final long PATIENCE_MILLIS = 250;
    private static final double METRES_PER_DEGREE = 111_195;

    /** The inferred skyline in a finished column, until the measured one can be had. */
    private static final CityHeightSource FOR_NOW = new CityHeightSource() {
        @Override public int lift(int x, int z, int voxel, int inferred) { return inferred; }
        @Override public boolean provisional() { return true; }
    };

    private static final long SALT_LOT = 0x2545F4914F6CDD1DL, SALT_TOWER_X = 0x9E6C63D0876A9A35L, SALT_TOWER_Z = 0xD1B54A32D192ED03L;
    /** The map row of lots past the edge of the world. */
    private static final int NOWHERE = Integer.MIN_VALUE;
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
    /** The sheets that columns asked about by {@link #ready} still wait for. */
    private final Map<Long, long[]> waiting = new ConcurrentHashMap<>();
    private static final int MOST_WAITING = 1 << 15;

    /** @param onTick whether the calling thread is the server's, which never waits */
    CitySkyline(GlobeProjection grid, BuildingHeightMap map, BooleanSupplier onTick) {
        this.grid = grid;
        this.map = map;
        this.onTick = onTick;
    }

    @Override public String stamp() { return STAMP; }
    /** Only a column's own source has heights at hand. */
    @Override public int lift(int x, int z, int voxel, int inferred) { return inferred; }

    /**
     * Whether a world's columns are too wide at a level to read the map for, by its scale alone: past some 19 projected
     * metres to a block at level 8. A lot there spans many cells, so its height would be a random one of them, and a
     * column would need more of the map than memory keeps. Those keep the inferred skyline.
     */
    static boolean tooCoarse(GlobeProjection grid, int level) {
        return (((long) Far.SIZE << level) + 2 * past(level)) * grid.metresPerBlock() / METRES_PER_DEGREE
                > (grid instanceof MercatorGrid ? BuildingHeightMap.WIDEST_DEGREES : WIDEST_TURNED);
    }

    /**
     * The same limit where the axes are not the map's, in degrees of latitude: a column may lie askew, and spans up to
     * six times the longitude at 80 degrees. Some 3.6 metres to a block at level 8, so that a level is measured or not
     * in every city alike.
     */
    private static final double WIDEST_TURNED = 0.15;

    /** Blocks that the lots a column reads can reach past it: one voxel, or half of one and half a lot. */
    private static int past(int level) { return Math.max(1 << level, LOT); }

    /**
     * A column's heights in the map as far as memory has them, or null where the column never uses any: too coarse, off
     * the map, or so near a pole that it spans too many degrees. Which of those it is never depends on what is loaded.
     */
    private BuildingHeightMap.Cells cells(int level, int cx, int cz, long patienceMillis) {
        List<double[]> places = places(level, cx, cz);
        if (places == null) return null;
        BuildingHeightMap.Cells cells = map.cells(places, MARGIN, patienceMillis);
        return cells.tooMany() ? null : cells;
    }

    private List<double[]> places(int level, int cx, int cz) {
        if (tooCoarse(grid, level)) return null;
        int width = Far.SIZE << level, past = past(level);
        double west = (double) cx * width - past, north = (double) cz * width - past, side = width + 2 * past;
        if (grid instanceof MercatorGrid mercator) {
            // Its axes are the map's, so two corners say it all.
            double edge = mercator.worldWidthBlocks() / 2, top = mercator.latitude(Math.max(north, -edge)), bottom = mercator.latitude(Math.min(north + side, edge));
            if (north >= edge || north + side <= -edge || Double.isNaN(top) || Double.isNaN(bottom)) return null;
            return List.of(new double[] {top, mercator.longitude(west)}, new double[] {bottom, mercator.longitude(west + side)});
        }
        List<double[]> places = new ArrayList<>(81);
        for (int j = 0; j <= 8; j++) for (int i = 0; i <= 8; i++) {
            GeoPoint p = grid.tryGeographic(west + side * i / 8, north + side * j / 8);
            if (p != null) places.add(new double[] {p.latitude(), p.longitude()});
        }
        return places.isEmpty() ? null : places;
    }

    @Override public CityHeightSource column(int level, int cx, int cz, boolean real) {
        long patience = real && !onTick.getAsBoolean() ? PATIENCE_MILLIS : 0;
        BuildingHeightMap.Cells cells = cells(level, cx, cz, patience);
        if (cells == null) return INFERRED;
        if (cells.whole()) return new Column(cells, level, cx, cz);
        // With patience they were asked for already.
        if (patience == 0) cells.request();
        return real ? FOR_NOW : INFERRED;
    }

    @Override public boolean ready(int level, int cx, int cz) {
        if (tooCoarse(grid, level)) return true;
        if (!map.laidOut()) return false;
        // Asked over and over for the same waiting columns, so where each lies on the map is worked out once.
        long column = Far.key(level, cx, cz);
        long[] sheets = waiting.get(column);
        if (sheets == null) {
            List<double[]> places = places(level, cx, cz);
            sheets = places == null ? null : map.needs(places, MARGIN);
            if (sheets == null) return true;
            if (waiting.size() >= MOST_WAITING) waiting.clear();
            waiting.put(column, sheets);
        }
        if (!map.ready(sheets)) return false;
        waiting.remove(column);
        return true;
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
        private final MercatorGrid mercator = grid instanceof MercatorGrid m ? m : null;
        private final double metresEast, metresSouth;
        private double longitude, latitude;
        private boolean tower;
        /** How many of the lots asked for since the last cell lie in their tower. */
        private int towers;
        /** In Web Mercator, for each column and row of lots from the first: the map cell its middle lies in, and how far in, in metres. */
        private final int firstX, firstZ;
        private int[] columns = {}, rows = {};
        private double[] easts, souths;
        private final int[] around = new int[WEIGHT.length];

        Column(BuildingHeightMap.Cells cells, int level, int cx, int cz) {
            this.cells = cells;
            memo = new Cell[level >= 7 ? 4096 : level >= 5 ? 1024 : 256];
            metresEast = cells.cellWidth() * METRES_PER_DEGREE;
            metresSouth = cells.cellHeight() * METRES_PER_DEGREE;
            int width = Far.SIZE << level, voxel = 1 << level;
            firstX = cx * width - voxel >> LOT_SHIFT;
            firstZ = cz * width - voxel >> LOT_SHIFT;
            if (mercator == null) return;
            columns = new int[((cx + 1) * width + voxel >> LOT_SHIFT) - firstX + 1];
            rows = new int[((cz + 1) * width + voxel >> LOT_SHIFT) - firstZ + 1];
            easts = new double[columns.length];
            souths = new double[rows.length];
            for (int i = 0; i < columns.length; i++) {
                double at = mercator.longitude((firstX + i + 0.5) * LOT);
                easts[i] = cells.east(columns[i] = cells.column(at), at) * METRES_PER_DEGREE;
            }
            for (int i = 0; i < rows.length; i++) {
                double at = mercator.latitude((firstZ + i + 0.5) * LOT);
                if (Double.isNaN(at)) rows[i] = NOWHERE;
                else souths[i] = cells.south(rows[i] = cells.row(at), at) * METRES_PER_DEGREE;
            }
        }

        @Override public boolean stands(int x, int z) {
            return at(x + 0.5, z + 0.5) && cells.decimetres(cells.column(longitude), cells.row(latitude)) >= 0;
        }

        @Override public int lift(int x, int z, int voxel, int inferred) { return lift(x, z, voxel, () -> inferred); }

        @Override public int lift(int x, int z, int voxel, IntSupplier inferred) {
            int lots = Math.max(1, voxel >> LOT_SHIFT);
            double lift;
            towers = 0;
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
            tower = 2 * towers >= lots * lots;
            return Math.max(LOWEST, (int) Math.round(lift));
        }

        @Override public boolean tower() { return tower; }

        /** The roofs of one lot, in blocks over the ground. */
        private double lot(int gx, int gz, IntSupplier inferred) {
            int column, row, i = gx - firstX, j = gz - firstZ;
            double east, south;
            if (i >= 0 && i < columns.length && j >= 0 && j < rows.length) {
                column = columns[i];
                row = rows[j];
                if (row == NOWHERE) return inferred.getAsInt();
                east = easts[i];
                south = souths[j];
            } else {
                if (!at((gx + 0.5) * LOT, (gz + 0.5) * LOT)) return inferred.getAsInt();
                column = cells.column(longitude);
                row = cells.row(latitude);
                east = cells.east(column, longitude) * METRES_PER_DEGREE;
                south = cells.south(row, latitude) * METRES_PER_DEGREE;
            }
            Cell cell = cell(column, row);
            if (cell == null) return inferred.getAsInt();
            if (cell.measured) {
                east = (east - cell.towerEast) * cell.cosine;
                south -= cell.towerSouth;
                if (east * east + south * south < cell.radius * cell.radius) {
                    towers++;
                    return cell.tower;
                }
            }
            double roll = hash01(gx, gz, SALT_LOT);
            return cell.measured ? cell.others * (1 - SPREAD + 2 * SPREAD * roll) : SMALL_TOWN + SMALL_TOWN_SPREAD * roll;
        }

        /** Finds a place's latitude and longitude, or says that it has none. */
        private boolean at(double x, double z) {
            if (mercator != null) {
                longitude = mercator.longitude(x);
                latitude = mercator.latitude(z);
                return !Double.isNaN(latitude);
            }
            GeoPoint p = grid.tryGeographic(x, z);
            if (p == null) return false;
            latitude = p.latitude();
            longitude = p.longitude();
            return true;
        }

        /** A cell, or null if it or a neighbour is not in memory. A column is only made when all are. */
        private Cell cell(int column, int row) {
            int slot = (column * 31 + row) * 0x9E3779B9 >>> 32 - Integer.numberOfTrailingZeros(memo.length);
            Cell known = memo[slot];
            if (known != null && known.column == column && known.row == row) return known;
            cells.around(column, row, AROUND, around);
            int own = around[around.length / 2];
            for (int value : around) if (value == BuildingHeightMap.UNREAD) return null;
            Cell cell = new Cell(column, row, own >= 0);
            if (cell.measured) {
                double sum = 0, weight = 0;
                for (int i = 0; i < around.length; i++) {
                    if (around[i] < 0) continue;
                    sum += WEIGHT[i] * LOG[Math.min(around[i], LOG.length - 1)];
                    weight += WEIGHT[i];
                }
                double value = Math.max(2, own / 10.0);
                double typical = Math.exp(OWN * LOG[Math.min(own, LOG.length - 1)] + (1 - OWN) * sum / weight);
                cell.tower = Math.max(TALLEST * typical, value);
                // From the row's own latitude, so that it does not matter which lot asked first.
                double ground = cell.cosine = Math.cos(Math.toRadians(cells.latitude(row)));
                // A lot far wider than a tower still has one: the tower then covers as much ground as the lot.
                double radius = cell.radius = Math.max(TOWER_RADIUS, 0.5642 * LOT * (mercator != null ? grid.metresPerBlock() * ground : grid.metresPerBlock()));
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
