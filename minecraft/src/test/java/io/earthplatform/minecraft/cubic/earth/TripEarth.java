package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.CubeGenerator;


/** An Earth generator over made-up hills and forest, for benches in other packages (Chunks3 benches use its overworld). */
public final class TripEarth {
    private TripEarth() {}

    public interface Made extends AutoCloseable {
        CubeGenerator generator();
        @Override void close();
    }

    public static Made hills() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        var world = new EarthShorelineTest.SyntheticWorld((lat, lon) -> 300 + 250 * Math.sin(lat * 900) * Math.cos(lon * 700), (x, y) -> 10);
        world.generator.customTrees(true);
        return new Made() {
            @Override public CubeGenerator generator() { return world.generator; }
            @Override public void close() { world.close(); }
        };
    }
}
