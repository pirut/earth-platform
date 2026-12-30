package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.CubeGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;


/** An Earth generator over made-up hills and forest, for benches in other packages (Chunks3 benches use its overworld). */
public final class TripEarth {
    private TripEarth() {}

    public interface Made extends AutoCloseable {
        CubeGenerator generator();
        /** The place its land cover is round. */
        int homeX();
        int homeZ();
        @Override void close();
    }

    public static Made hills() throws Exception {
        // The biomes the other packages' fixtures have, or what it makes could not be kept or sent there.
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.biomes = SurfacePacketFixtures.biomes();
        var world = new EarthShorelineTest.SyntheticWorld(SurfacePacketFixtures.biomes(), 36.2, -75.8, (lat, lon) -> 300 + 250 * Math.sin(lat * 900) * Math.cos(lon * 700), (x, y) -> 10);
        world.generator.customTrees(true);
        return new Made() {
            @Override public CubeGenerator generator() { return world.generator; }
            @Override public int homeX() { return world.homeX; }
            @Override public int homeZ() { return world.homeZ; }
            @Override public void close() { world.close(); }
        };
    }
}
