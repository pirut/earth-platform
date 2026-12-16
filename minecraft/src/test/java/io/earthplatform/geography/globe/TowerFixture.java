package io.earthplatform.geography.globe;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUrbanDataTest.Mvt;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Integer tile geometry. (u,v) points from the centre to a vertex of the core. */
public final class TowerFixture {
    private TowerFixture() {}

    static int[][] rings(int x, int z, int u, int v) {
        int[] core = {x+u,z+v, x-v,z+u, x-u,z-v, x+v,z-u};
        int[][] rings = new int[5][];
        rings[0] = core;
        for (int i = 0; i < 4; i++) {
            int j = i*2, k = (j+2)%8;
            rings[i+1] = new int[]{core[k], core[k+1], core[j], core[j+1],
                    core[j]+core[k]-x, core[j+1]+core[k+1]-z};
        }
        return rings;
    }

    static Map<String, Object> tags(String colour) {
        return Map.of("render_min_height", 12, "render_height", 212, "colour", colour);
    }

    static Mvt.LayerBuilder feature(int[][] rings) {
        return new Mvt().layer("building").polygon(1, tags("blue"), rings);
    }

    static CitySource source(CityTile tile, Map<Integer, BuildingDetails> details, double scale, boolean v5) {
        var grid = new MercatorGrid(MercatorGrid.UNIT.worldWidthBlocks() / (CityTiles.SIDE * CityTile.EXTENT * scale));
        return new CitySource((x, z) -> x == 8192 && z == 8192 ? new CityTiles.Snapshot("fixture", tile, details)
                : new CityTiles.Snapshot("fixture", new CityTile()), grid, true, null, true, v5);
    }

    public static List<Building> parts(int x, int z, int u, int v, double scale, String colour) throws IOException {
        var bytes = new Mvt().layer("building").polygon(1, tags(colour), rings(x,z,u,v)).build();
        var city = source(CityTile.read(bytes, true, true), Map.of(), scale, true);
        return city.query((int)(x*scale)-64, (int)(z*scale)-64, 128).buildings();
    }
}
