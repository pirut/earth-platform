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

    public static Made hills() throws Exception { return hills(false); }

    /** @param ownBiomes whether the fixtures take over its biomes, for a server and clients that are made after it */
    public static Made hills(boolean ownBiomes) throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
        // Its own biomes too, or what it makes could not be sent or kept by the other packages' servers and clients.
        if (ownBiomes) SurfacePacketFixtures.biomes(EarthShorelineTest.biomes);
        // Nothing is on disk here: players at ten places would fetch the same tiles over and over.
        if (ownBiomes) EarthShorelineTest.SyntheticWorld.tilesKept = 4096;
        var world = new EarthShorelineTest.SyntheticWorld((lat, lon) -> 300 + 250 * Math.sin(lat * 900) * Math.cos(lon * 700), (x, y) -> 10);
        EarthShorelineTest.SyntheticWorld.tilesKept = 128;
        world.generator.customTrees(true);
        return new Made() {
            @Override public CubeGenerator generator() { return world.generator; }
            @Override public int homeX() { return world.homeX; }
            @Override public int homeZ() { return world.homeZ; }
            @Override public void close() { world.close(); }
        };
    }
}
