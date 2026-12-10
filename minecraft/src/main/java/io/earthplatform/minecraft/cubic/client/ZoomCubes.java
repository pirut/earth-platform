package io.earthplatform.minecraft.cubic.client;

import javax.annotation.Nullable;

/**
 * Whether real-cube zoom patches are enabled on this client. Default ON; pass
 * {@code -Dearthplatform.zoom.cubes=false} to stay on far LOD terrain.
 */
public final class ZoomCubes {
    private ZoomCubes() {}

    /** Default ON; false only when explicitly disabled via {@code -Dearthplatform.zoom.cubes=false}. */
    public static final boolean ENABLED = isEnabled(System.getProperty("earthplatform.zoom.cubes"));

    static boolean isEnabled(@Nullable String raw) {
        return raw == null || !"false".equalsIgnoreCase(raw.trim());
    }
}
