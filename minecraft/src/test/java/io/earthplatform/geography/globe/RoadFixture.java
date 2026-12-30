package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.file.Path;

/** The map of roads of a world that has one road in it, for tests of the ground made from it. */
public final class RoadFixture {
    private RoadFixture() {}

    /** As {@link #map}, with the sea everywhere on the map. */
    public static RoadMap atSea(Path world, Object[]... pieces) throws IOException { return map(world, CityFixture.water("ocean", 0, -64, -64, 4160, -64, 4160, 4160, -64, 4160), pieces); }

    public static RoadMap map(Path world, Object[]... pieces) throws IOException { return map(world, new byte[0], pieces); }

    /** Straight pieces, each {@code brunnel}, class, and the latitude and longitude of both ends; the map tiles of the first and all round them hold nothing else. */
    private static RoadMap map(Path world, byte[] water, Object[]... pieces) throws IOException {
        double n = 1 << RoadMap.ZOOM;
        double[] home = {((double) pieces[0][3] + 180) / 360 * n, RoadMap.row((double) pieces[0][2]) * n};
        int x = (int) Math.floor(home[0]), y = (int) Math.floor(home[1]);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            byte[][] roads = new byte[pieces.length][];
            for (int k = 0; k < pieces.length; k++) {
                int[] at = new int[4];
                for (int c = 0; c < 4; c += 2) {
                    at[c] = (int) Math.round((((double) pieces[k][3 + c] + 180) / 360 * n - x - i) * RoadMap.EXTENT);
                    at[c + 1] = (int) Math.round((RoadMap.row((double) pieces[k][2 + c]) * n - y - j) * RoadMap.EXTENT);
                }
                roads[k] = CityFixture.road((String) pieces[k][0], (String) pieces[k][1], at[0], at[1], at[2], at[3]);
            }
            CityFixture.writeRoads(world, x + i, y + j, CityFixture.join(water, CityFixture.join(roads)));
        }
        return new RoadMap(world, false);
    }

    /** A map with nothing to be had, as in an outage. */
    public static RoadMap none(Path world) { return new RoadMap(world, false); }
}
