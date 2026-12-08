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

    /**
     * The generated ground height of a column in this level: the y of the top solid block of the terrain as
     * generated (before any building), or {@link Integer#MIN_VALUE} when the level is not an Earth world or, on the
     * server thread, while that ground is not worked out yet (it never waits there). Off the server thread it may
     * wait for map data. Server levels only.
     */
    public static int groundY(Level level, int x, int z) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel server) || projection(level) == null) return Integer.MIN_VALUE;
        CubeWorld cubes = CubicLevel.of(level);
        if (!(cubes instanceof io.earthplatform.minecraft.cubic.ServerCubeWorld world)) return Integer.MIN_VALUE;
        var generator = world.generator();
        int y = server.getServer().isSameThread() ? generator.surfaceYIfKnown(x, z) : generator.surfaceY(x, z);
        return y == io.earthplatform.minecraft.cubic.gen.CubeGenerator.UNKNOWN_Y ? Integer.MIN_VALUE : y;
    }

    /**
     * Adds to Earth cubes as they are generated, so what a mod builds is part of the terrain the first time anyone
     * sees it. See {@link CubeDecorator}. Call once, during mod setup.
     */
    public static void decorateCubes(CubeDecorator decorator) {
        java.util.Objects.requireNonNull(decorator, "decorator");
        io.earthplatform.minecraft.cubic.gen.CubeDecorators.register(
                (level, x, y, z, section, blockEntities, ground) -> decorator.decorate(level, x, y, z, section, blockEntities, ground::surfaceY));
    }

    /**
     * Adds to one freshly generated Earth cube. Runs on the cube workers, once for every generated cube (never one
     * read from the save), before the cube is in the level: write into {@code section} at {@code (x & 15, y & 15,
     * z & 15)} and add block entity tags (absolute positions inside the cube) to {@code blockEntities}; never touch
     * the level. Must be fast, thread-safe and deterministic, since unedited cubes are made again rather than saved.
     * {@code groundY} answers a column's generated ground height (top solid block) and may wait for map data.
     */
    @FunctionalInterface
    public interface CubeDecorator {
        void decorate(net.minecraft.server.level.ServerLevel level, int cubeX, int cubeY, int cubeZ,
                      net.minecraft.world.level.chunk.LevelChunkSection section, java.util.List<net.minecraft.nbt.CompoundTag> blockEntities,
                      java.util.function.IntBinaryOperator groundY);
    }

    @Nullable private static GlobeProjection projection(Level level) {
        if (!(level instanceof CubicLevel)) return null;
        CubeWorld cubes = CubicLevel.of(level);
        return cubes == null ? null : cubes.earthProjection();
    }
}
