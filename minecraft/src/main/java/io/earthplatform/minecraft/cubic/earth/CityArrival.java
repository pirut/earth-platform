package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;

/** What a streets-v4 world fetches ahead for a player about to arrive. <b>City tile prefetching plugs in here.</b> */
final class CityArrival {
    private CityArrival() {}

    /**
     * Called on a worker before the terrain about the landing is fetched, never on the server thread. Must neither
     * wait for downloads nor throw: a missing tile is still asked for, and retried, by the cubes that need it.
     */
    static void prefetch(CitySource source, int x, int z) {}
}
