package io.earthplatform.minecraft.cubic.play.client;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import io.earthplatform.geography.globe.MapPixels;
import io.earthplatform.geography.globe.SatelliteMapSource;
import io.earthplatform.minecraft.platform.Loader;
import java.util.Arrays;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

/**
 * What the globe picker shows: NASA's Blue Marble for the whole planet, and close up, Web Mercator tiles drawn from
 * the same elevation and land cover the world is built from, shaded so mountains and valleys stand out. Detail tiles
 * download in bounded background workers. An independent client Satellite control adds real EOX 2016 imagery and
 * OpenFreeMap streets/footprints; those data use a separate shared client cache outside world saves.
 */
final class GlobeImagery {
    /** Coarsest and finest detail tile zoom; the Blue Marble alone is sharper than anything coarser. */
    static final int MIN_DETAIL = 3, TERRAIN_DETAIL = 13, MAX_DETAIL = SatelliteMapSource.MAX_ZOOM;
    /** Land cover colours the tiles from this zoom on, fully from {@link #COVER_FULL}. */
    private static final int COVER_FROM = 7, COVER_FULL = 10;
    private static final int MAX_TILES = 192, WORKERS = 4;
    private static final ResourceLocation BASE = ResourceLocation.fromNamespaceAndPath("earthplatform", "textures/globe/blue_marble.jpg");
    private static volatile SoftReference<Base> base = new SoftReference<>(null);

    record Base(int[] argb, int width, int height) {}

    private final Base world;
    Base world() { return world; }
    private GlobeTileQueue<TerrainProfile.Tile> tiles;
    private SatelliteMapSource satellite;
    private boolean satelliteEnabled;

    GlobeImagery() {
        world = loadBase();
        tiles = queue(null);
    }

    boolean satellite() { return satelliteEnabled; }
    int maxDetail() { return satelliteEnabled ? MAX_DETAIL : TERRAIN_DETAIL; }

    /** A client-only choice. No Earth setting, saved world pin, or generator flag is changed. */
    void satellite(boolean enabled) {
        if (enabled == satelliteEnabled) return;
        tiles.close();
        if (satellite != null) satellite.close();
        satelliteEnabled = enabled;
        satellite = enabled ? new SatelliteMapSource(Loader.INSTANCE.gameDir().resolve("earthplatform").resolve("cache")
                .resolve(SatelliteMapSource.CACHE), !Boolean.getBoolean("earthplatform.earth.offline")) : null;
        tiles = queue(satellite);
    }

    private GlobeTileQueue<TerrainProfile.Tile> queue(SatelliteMapSource layer) {
        return new GlobeTileQueue<>(WORKERS, MAX_TILES, key -> build((int) (key >>> 58),
                (int) (key >>> 29 & 0x1FFFFFFF), (int) (key & 0x1FFFFFFF), layer));
    }

    // Decode the bundled JPEG while the player browses the setup screen. This
    // touches no remote tiles and shares the same decode with a fast click.
    static void warmBase() {
        if (base.get() == null && !io.earthplatform.geography.globe.MemoryPressure.tight())
            net.minecraft.Util.ioPool().execute(GlobeImagery::loadBase);
    }

    private static synchronized Base loadBase() {
        Base loaded = base.get();
        if (loaded != null) return loaded;
        try (InputStream in = Minecraft.getInstance().getResourceManager().open(BASE)) {
            BufferedImage image = ImageIO.read(in);
            loaded = new Base(image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()), image.getWidth(), image.getHeight());
        } catch (IOException | RuntimeException failure) {
            // Without the picture the globe is still usable: plain blue, with land drawn as detail loads.
            loaded = new Base(new int[]{0xFF1C3F78}, 1, 1);
        }
        base = new SoftReference<>(loaded);
        return loaded;
    }

    /** The Blue Marble colour at a point, blended between its four nearest pixels. */
    int base(double lat, double lon) {
        Base b = world;
        double u = (lon + 180) / 360 * b.width - 0.5, v = (90 - lat) / 180 * b.height - 0.5;
        int x0 = (int) Math.floor(u), y0 = (int) Math.floor(v);
        double fx = u - x0, fy = v - y0;
        int y1 = Math.min(b.height - 1, Math.max(0, y0 + 1));
        y0 = Math.min(b.height - 1, Math.max(0, y0));
        int x1 = Math.floorMod(x0 + 1, b.width);
        x0 = Math.floorMod(x0, b.width);
        int a = b.argb[y0 * b.width + x0], c = b.argb[y0 * b.width + x1], d = b.argb[y1 * b.width + x0], e = b.argb[y1 * b.width + x1];
        return mix(mix(a, c, fx), mix(d, e, fx), fy);
    }

    /** A loaded detail tile, or null; memory only, never waits for data. */
    int[] tile(int zoom, int x, int y) {
        TerrainProfile.Tile tile = tiles.get(key(zoom,x,y));
        return tile == null ? null : tile.colour();
    }

    TerrainProfile profile(double lat, double lon, double toLat, double toLon) {
        var elevations = tiles.snapshot();
        return TerrainProfile.trace(lat, lon, toLat, toLon, elevations::get);
    }

    void want(Iterable<Long> keys) { tiles.want(keys); }
    int pending() { return tiles.pending(); }
    boolean unreachable() { return tiles.unreachable(); }
    boolean takeChanged() { return tiles.takeChanged(); }

    void close() {
        tiles.close();
        if (satellite != null) satellite.close();
    }

    /** One 256-pixel Web Mercator tile: Blue Marble, then land cover up close, lit by the ground's slope. */
    private GlobeTileQueue.Result<TerrainProfile.Tile> build(int zoom, int x, int y, SatelliteMapSource layer) {
        boolean degraded = false;
        int[] photograph = null;
        if (layer != null) {
            try { photograph = layer.imagery(zoom,x,y); }
            catch (IOException | RuntimeException unavailable) { degraded = true; }
        }
        // Relief remains at its real source resolution; imagery and vectors may overzoom further.
        int shift = Math.max(0,zoom-TERRAIN_DETAIL);
        float[] metres;
        try { metres = MapPixels.enlarge(CubicSettings.tiles().tile(zoom-shift,x>>shift,y>>shift),x,y,shift); }
        catch (RuntimeException unavailable) {
            if (layer == null) throw unavailable;
            metres = new float[65536];
            Arrays.fill(metres,Float.NaN);
            degraded = true;
        }
        double n = 1 << zoom;
        double cover = Math.min(1, Math.max(0, (zoom - COVER_FROM + 1) / (double) (COVER_FULL - COVER_FROM + 1)));
        // Land cover read at about the tile's own pixel size.
        double degreesPerPixel = 360 / (256 * n);
        int overview = Math.max(0, Math.min(WorldCoverSource.MAX_OVERVIEW, (int) Math.round(Math.log(degreesPerPixel * WorldCoverSource.PIXELS_PER_DEGREE) / Math.log(2))));
        WorldCoverSource land = null;
        if (photograph == null && cover > 0) {
            try { land = CubicSettings.cover(); }
            catch (RuntimeException unavailable) { degraded = true; }
        }
        // Mountains are exaggerated when far away, or a whole range would look flat.
        double exaggeration = zoom < 6 ? 3 : zoom < 9 ? 2 : 1.4;
        int[] out = new int[256 * 256];
        for (int row = 0; row < 256; row++) {
            double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * (y + (row + 0.5) / 256) / n))));
            double metresPerPixel = 40_075_016.686 * Math.cos(Math.toRadians(lat)) / (256 * n);
            for (int col = 0; col < 256; col++) {
                double lon = (x + (col + 0.5) / 256) / n * 360 - 180;
                int i = row * 256 + col;
                float h = metres[i];
                int colour = photograph == null ? base(lat, lon) : photograph[i];
                int code = WorldCoverSource.NO_DATA;
                if (land != null && (!Float.isFinite(h) || h > -50)) {
                    try {
                        code = land.code(lat, lon, overview);
                    } catch (RuntimeException missing) {
                        land = null;
                        degraded = true;
                    }
                }
                boolean water = code == WorldCoverSource.WATER || (code == WorldCoverSource.NO_DATA && h <= 0);
                if (code != WorldCoverSource.NO_DATA) colour = mix(colour, coverColour(code), cover * 0.85);
                if (photograph == null && !water && Float.isFinite(h)) {
                    double east = (metres[row * 256 + Math.min(255, col + 1)] - metres[row * 256 + Math.max(0, col - 1)]) / (2 * metresPerPixel);
                    double north = (metres[Math.max(0, row - 1) * 256 + col] - metres[Math.min(255, row + 1) * 256 + col]) / (2 * metresPerPixel);
                    colour = shade(colour, east * exaggeration, north * exaggeration);
                }
                out[i] = colour;
            }
        }
        if (layer != null) {
            try { layer.streets(out,zoom,x,y); }
            catch (IOException | RuntimeException unavailable) { degraded = true; }
        }
        // Satellite RGB and streets are composed first. The spare byte must still hold elevation.
        return new GlobeTileQueue.Result<>(TerrainProfile.Tile.encode(out, metres),degraded);
    }

    /** Lights a colour by the ground's slope, from the north-west; flat ground keeps its colour. */
    private static int shade(int colour, double east, double north) {
        double nx = -east, ny = -north, nz = 1, length = Math.sqrt(nx * nx + ny * ny + 1);
        double lx = -0.6, ly = 0.6, lz = 0.53;
        double light = (nx * lx + ny * ly + nz * lz) / length / lz;
        return scale(colour, Math.max(0.35, Math.min(1.45, light)));
    }

    /** Natural colours for ESA WorldCover classes, near what they look like from orbit. */
    static int coverColour(int code) {
        return switch (code) {
            case WorldCoverSource.TREE_COVER -> 0xFF2F4A23;
            case WorldCoverSource.SHRUBLAND -> 0xFF6E6A3E;
            case WorldCoverSource.GRASSLAND -> 0xFF7F8F4C;
            case WorldCoverSource.CROPLAND -> 0xFF8E9A5A;
            // Urban ground has a natural stone/tan tint even when generation uses wilderness.
            case WorldCoverSource.BUILT_UP -> 0xFF999486;
            case WorldCoverSource.BARE -> 0xFFC2AE88;
            case WorldCoverSource.SNOW_AND_ICE -> 0xFFF0F3F7;
            case WorldCoverSource.WATER -> 0xFF1E3D66;
            case WorldCoverSource.WETLAND -> 0xFF4C6A48;
            case WorldCoverSource.MANGROVES -> 0xFF2A5236;
            case WorldCoverSource.MOSS_AND_LICHEN -> 0xFF8C8A68;
            default -> 0xFF808080;
        };
    }

    static long key(int zoom, int x, int y) { return (long) zoom << 58 | (long) x << 29 | y; }

    static int mix(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    static int scale(int colour, double factor) {
        int r = Math.min(255, (int) (((colour >> 16) & 0xFF) * factor));
        int g = Math.min(255, (int) (((colour >> 8) & 0xFF) * factor));
        int b = Math.min(255, (int) ((colour & 0xFF) * factor));
        return 0xFF000000 | r << 16 | g << 8 | b;
    }
}
