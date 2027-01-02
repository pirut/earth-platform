package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.CityInfill;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.function.DoubleBinaryOperator;
import javax.annotation.Nullable;

/** What a world knows of a town whose houses nobody has mapped: land cover, the map of building heights, and its landmarks. */
record CityTown(WorldCoverSource cover, @Nullable BuildingHeightMap skyline, @Nullable Landmarks landmarks, GlobeProjection grid) implements CityInfill.Town {
    /** How long a sheet of heights that is on disk is waited for. One that has to be fetched is asked for again with the tile. */
    private static final long PATIENCE_MILLIS = 2000;
    /** Metres round what a landmark covers that stay open. */
    private static final double CLEAR = 30;

    @Override public boolean builtUp(double latitude, double longitude) { return cover.certainCode(latitude, longitude, 0) == WorldCoverSource.BUILT_UP; }

    private static List<double[]> corners(double south, double west, double north, double east) { return List.of(new double[] {north, west}, new double[] {south, east}); }

    @Override public DoubleBinaryOperator heights(double south, double west, double north, double east) {
        if (skyline == null) return null;
        // Houses stand on these, so they don't wait behind the ground of an arrival as the far skyline does.
        BuildingHeightMap.Cells cells = skyline.cells(corners(south, west, north, east), 0, PATIENCE_MILLIS, true);
        if (cells.tooMany()) return null;
        if (!cells.whole()) throw new MissingTerrainException("Building heights are on their way");
        return (latitude, longitude) -> {
            int tenths = cells.decimetres(cells.column(longitude), cells.row(latitude));
            return tenths < 0 ? Double.NaN : tenths / 10.0;
        };
    }

    @Override public boolean ready(double south, double west, double north, double east) {
        if (skyline == null) return true;
        if (!skyline.laidOut()) return false;
        long[] needs = skyline.needs(corners(south, west, north, east), 0);
        return needs == null || skyline.ready(needs);
    }

    @Override public int arrivals() { return cover.arrivalCounter().getAsInt(); }
    @Override public void askRefused() { cover.askRefused(); }

    @Override public boolean kept(double latitude, double longitude, double metres) {
        double[] at = landmarks == null ? null : grid.toBlock(latitude, longitude);
        return at != null && landmarks.distance(new Rectangle2D.Double(at[0], at[1], 0, 0)) * grid.groundMetresPerBlock(at[0], at[1]) <= CLEAR + metres;
    }
}
