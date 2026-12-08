package io.earthplatform.api;

import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import javax.annotation.Nullable;
import net.minecraft.world.level.Level;

/**
 * Real places in Earth worlds, for other mods: turns a latitude and longitude into block coordinates and back, using
 * the same projection as {@code /earth where} and the {@code earthplatform:reached_place} criterion. See
 * {@code docs/API.md}.
 *
 * <p>A world is scaled to be true to size at the latitude it started at, so the same place is at different blocks in
 * different worlds: ask this class for every world rather than storing block positions. Everything here is cheap and
 * safe to call on the server or client thread. Every method answers "not an Earth world" (null, or false) for any
 * other level, including the Nether and End and other mods' cubic worlds.
 *
 * <p>This class, its methods and their meaning are stable: they only gain methods. Call them only when Earth Platform
 * is loaded ({@code ModList.get().isLoaded("earthplatform")}), or look them up by reflection.
 */
public final class EarthPlaces {
    private EarthPlaces() {}

    /** Whether this level is an Earth world. */
    public static boolean isEarth(Level level) {
        return projection(level) != null;
    }

    /**
     * The block {@code {x, z}} of a latitude and longitude (degrees) in this level, or null when the level is not an
     * Earth world or the place is outside the map (Web Mercator stops near ±85° latitude). The values are continuous;
     * floor them for a block position.
     */
    @Nullable public static double[] toBlock(Level level, double latitude, double longitude) {
        GlobeProjection projection = projection(level);
        if (projection == null || !Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90 || latitude > 90) return null;
        double lon = Math.IEEEremainder(longitude, 360);
        try {
            double[] xz = projection.toBlock(latitude, lon);
            return xz != null && xz.length == 2 && Double.isFinite(xz[0]) && Double.isFinite(xz[1]) ? xz.clone() : null;
        } catch (IllegalArgumentException outsideTheMap) {
            return null;
        }
    }

    /**
     * The {@code {latitude, longitude}} in degrees of a block position in this level, or null when the level is not
     * an Earth world or the position is off the map.
     */
    @Nullable public static double[] toLatLon(Level level, double x, double z) {
        GlobeProjection projection = projection(level);
        if (projection == null || !Double.isFinite(x) || !Double.isFinite(z)) return null;
        GeoPoint point = projection.tryGeographic(x, z);
        return point == null ? null : new double[]{point.latitude(), point.longitude()};
    }

    /** The block height of sea level in Earth worlds. A block of height is a real metre: elevation is {@code y - seaLevel}. */
    public static int seaLevel(Level level) {
        return EarthGenerator.SEA;
    }

    /** Real metres one block spans east-west at this position, or 0 when the level is not an Earth world. */
    public static double metresPerBlock(Level level, double x, double z) {
        GlobeProjection projection = projection(level);
        return projection == null ? 0 : projection.groundMetresPerBlock(x, z);
    }

    @Nullable private static GlobeProjection projection(Level level) {
        if (!(level instanceof CubicLevel)) return null;
        CubeWorld cubes = CubicLevel.of(level);
        return cubes == null ? null : cubes.earthProjection();
    }
}
