package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.file.Path;

/** The map of roads of a world that has one road in it, for tests of the ground made from it. */
public final class RoadFixture {
    /** How far past its edges a tile repeats the map, in its units. */
    private static final int ROOM = 64;
    private RoadFixture() {}

    /** As {@link #map}, with the sea everywhere on the map. */
    public static RoadMap atSea(Path world, Object[]... pieces) throws IOException { return map(world, new Object[][] {{"ocean", 0, 85.0, -540.0, -85.0, 540.0}}, pieces); }

    public static RoadMap map(Path world, Object[]... pieces) throws IOException { return map(world, new Object[0][], pieces); }

    /**
     * Straight pieces, each {@code brunnel}, class, and the latitude and longitude of both ends; the map tiles of the first and
     * all round them hold nothing else, but for waters: kind, number, and the latitude and longitude of the north-west corner and
     * the south-east one. Longitudes may run on past 180.
     */
    static RoadMap map(Path world, Object[][] waters, Object[]... pieces) throws IOException {
        double n = 1 << RoadMap.ZOOM;
        int x = (int) Math.floor(((double) pieces[0][3] + 180) / 360 * n), y = (int) Math.floor(RoadMap.row((double) pieces[0][2]) * n);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            byte[] all = new byte[0];
            for (Object[] water : waters) {
                double[] at = ends(water, x + i, y + j);
                int west = (int) Math.round(Math.max(at[0], -ROOM)), north = (int) Math.round(Math.max(at[1], -ROOM)),
                        east = (int) Math.round(Math.min(at[2], RoadMap.EXTENT + ROOM)), south = (int) Math.round(Math.min(at[3], RoadMap.EXTENT + ROOM));
                if (west < east && north < south) all = CityFixture.join(all, CityFixture.water((String) water[0], (int) water[1], west, north, east, north, east, south, west, south));
            }
            for (Object[] piece : pieces) {
                double[] at = clip(ends(piece, x + i, y + j));
                if (at != null) all = CityFixture.join(all, CityFixture.road((String) piece[0], (String) piece[1], (int) Math.round(at[0]), (int) Math.round(at[1]), (int) Math.round(at[2]), (int) Math.round(at[3])));
            }
            int column = Math.floorMod(x + i, 1 << RoadMap.ZOOM);
            CityFixture.writeRoads(world, column, y + j, all);
            CityFixture.writeHouses(world, column, y + j);
        }
        return new RoadMap(world, false);
    }

    /** Both places of a piece in a tile's units. */
    private static double[] ends(Object[] piece, int x, int y) {
        double n = 1 << RoadMap.ZOOM;
        double[] at = new double[4];
        for (int c = 0; c < 4; c += 2) {
            at[c] = (((double) piece[3 + c] + 180) / 360 * n - x) * RoadMap.EXTENT;
            at[c + 1] = (RoadMap.row((double) piece[2 + c]) * n - y) * RoadMap.EXTENT;
        }
        return at;
    }

    /** What a tile has of a line, as the real map's have: up to {@link #ROOM} past its edges. */
    private static double[] clip(double[] at) {
        double from = 0, to = 1;
        for (int c = 0; c < 2; c++) {
            double go = at[c + 2] - at[c];
            if (go == 0) {
                if (at[c] < -ROOM || at[c] > RoadMap.EXTENT + ROOM) return null;
                continue;
            }
            double a = (-ROOM - at[c]) / go, b = (RoadMap.EXTENT + ROOM - at[c]) / go;
            from = Math.max(from, Math.min(a, b));
            to = Math.min(to, Math.max(a, b));
        }
        return from >= to ? null : new double[] {at[0] + (at[2] - at[0]) * from, at[1] + (at[3] - at[1]) * from, at[0] + (at[2] - at[0]) * to, at[1] + (at[3] - at[1]) * to};
    }

    /** A map with nothing to be had, as in an outage. */
    public static RoadMap none(Path world) { return new RoadMap(world, false); }
}
