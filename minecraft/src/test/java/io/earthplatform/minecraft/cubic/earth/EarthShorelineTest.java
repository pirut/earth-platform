package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * End-to-end shoreline, barrier-inlet, coastal-pond, polder and below-sea-basin checks against
 * {@link EarthGenerator} using synthetic local Terrarium and WorldCover servers.
 */
class EarthShorelineTest {
    private static final double HOME_LAT = 36.2, HOME_LON = -75.8;
    private static final int BLOCK_SIZE = 1024;
    private static final int BLOCK_BYTES = BLOCK_SIZE * BLOCK_SIZE;
    private static final int HEADER_OFFSET = 65536;

    static Registry<Biome> biomes;

    @BeforeAll
    static void bootRegistries() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.BIOME).listElements().forEach(holder ->
                registry.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        for (String name : List.of("glacial_lake")) {
            try (var in = EarthShorelineTest.class.getResourceAsStream("/data/earthplatform/worldgen/biome/" + name + ".json")) {
                var json = JsonParser.parseReader(new InputStreamReader(in));
                Biome biome = Biome.DIRECT_CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, lookup), json).getOrThrow();
                registry.register(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("earthplatform", name)),
                        biome, RegistrationInfo.BUILT_IN);
            }
        }
        biomes = registry;
    }

    @Test
    void narrowBarrierInletConnectsSoundToSeaAndClampsLowShore() throws Exception {
        // Place a 128-block inlet offset from 256-block SEA_CELL centres so the old 256-block search
        // would miss it, while the 64-block coverWater connectivity traces right through it.
        // The sound and low beach sit at -0.75 m (non-zero, like NAVD88-offset 3DEP, so sample[2] == 0).
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 600) return -10.0;
                    if (dx >= 300) return -3.0;
                    if (dx >= 200) return Math.abs(dz - 32) < 64 ? -0.75 : 2.0;
                    if (dx >= 100) return -0.75;
                    if (dx >= -800) return -0.75;
                    return 4.0;
                },
                (dx, dz) -> {
                    if (dx >= 600) return WorldCoverSource.NO_DATA;
                    if (dx >= 300) return WorldCoverSource.WATER;
                    if (dx >= 100) return Math.abs(dz - 32) < 64 ? WorldCoverSource.WATER : WorldCoverSource.GRASSLAND;
                    if (dx >= -800) return WorldCoverSource.WATER;
                    return WorldCoverSource.GRASSLAND;
                })) {
            int[] out = new int[2];
            world.ground(-300, 200, out);
            assertEquals(EarthGenerator.SEA, out[1], "sound behind narrow barrier inlet should sit at sea level");

            world.ground(-400, -300, out);
            assertEquals(EarthGenerator.SEA, out[1], "sound away from inlet axis should still sit at sea level");

            // Low dry shore (-0.75 m, GRASSLAND) right beside the sound clamps flush to SEA rather than dipping below it.
            world.ground(120, 200, out);
            assertEquals(EarthGenerator.DRY, out[1], "low barrier flat should stay dry land");
            assertEquals(EarthGenerator.SEA, out[0], "low coastal shore with shallow negative datum offset should clamp to SEA");
        }
    }

    @Test
    void freshwaterLakeBehindDryBeachStaysAboveSeaLevel() throws Exception {
        // Case 1: A continuous 100-block dry beach separates open ocean from an elevated (+10 m, above TIDAL=6)
        // coastal lake sharing the same 256-block SEA_CELL; split-cell sea/openSea state must not cross the beach.
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 300) return -10.0;
                    if (dx >= 150) return -2.0;
                    if (dx >= 50) return 11.0;
                    if (dx >= -250 && Math.abs(dz) <= 200) return 10.0;
                    return 12.0;
                },
                (dx, dz) -> {
                    if (dx >= 300) return WorldCoverSource.NO_DATA;
                    if (dx >= 150) return WorldCoverSource.WATER;
                    if (dx >= 50) return WorldCoverSource.GRASSLAND;
                    if (dx >= -250 && Math.abs(dz) <= 200) return WorldCoverSource.WATER;
                    return WorldCoverSource.GRASSLAND;
                })) {
            int[] out = new int[2];
            world.ground(200, 0, out);
            assertEquals(EarthGenerator.SEA, out[1], "ocean side should be sea");

            world.ground(-100, 0, out);
            assertTrue(out[1] >= EarthGenerator.SEA + 9,
                    "elevated coastal lake behind dry beach should stay above sea level, got waterY=" + out[1]);

            world.ground(20, 0, out);
            assertTrue(out[1] >= EarthGenerator.SEA + 9,
                    "lake shore inside a split coastal cell must not inherit ocean level, got waterY=" + out[1]);
        }

        // Case 2: A low (+2 m) freshwater lake behind a 300-block dry barrier (outside TIDAL_REACH=256)
        // exercises surface <= SEA + 2 && joinsOpenSea(x, z) directly without crossing dry land.
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 500) return -10.0;
                    if (dx >= 350) return -2.0;
                    if (dx >= 50) return 4.0;
                    if (dx >= -300 && Math.abs(dz) <= 200) return 2.0;
                    return 4.0;
                },
                (dx, dz) -> {
                    if (dx >= 500) return WorldCoverSource.NO_DATA;
                    if (dx >= 350) return WorldCoverSource.WATER;
                    if (dx >= 50) return WorldCoverSource.GRASSLAND;
                    if (dx >= -300 && Math.abs(dz) <= 200) return WorldCoverSource.WATER;
                    return WorldCoverSource.GRASSLAND;
                })) {
            int[] out = new int[2];
            world.ground(400, 0, out);
            assertEquals(EarthGenerator.SEA, out[1], "ocean side should be sea");

            world.ground(-120, 0, out);
            assertEquals(EarthGenerator.SEA + 2, out[1],
                    "low freshwater lake behind continuous barrier must not join open sea");
        }
    }

    @Test
    void closedCoastalPondAtSeaLevelDoesNotDropBelowSea() throws Exception {
        // A closed coastal pond at 0 m sits inside the same water cell as deep (-15 m) ocean bathymetry.
        // Without the lakeSurface fix, cell bathymetry dragged the pond down to SEA - 2.
        try (SyntheticWorld world = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 160) return -15.0;
                    if (dx >= -80 && dx < -20 && Math.abs(dz) < 40) return 0.0;
                    return 0.2;
                },
                (dx, dz) -> {
                    if (dx >= 400) return WorldCoverSource.NO_DATA;
                    if (dx >= 160) return WorldCoverSource.WATER;
                    if (dx >= -80 && dx < -20 && Math.abs(dz) < 40) return WorldCoverSource.WATER;
                    return WorldCoverSource.GRASSLAND;
                })) {
            int[] out = new int[2];
            world.ground(-50, 0, out);
            assertEquals(EarthGenerator.SEA, out[1],
                    "closed coastal pond surrounded by 0.2 m land should not sink below SEA");
        }
    }

    @Test
    void deepPolderAndInlandBelowSeaBasinStayBelowSeaLevel() throws Exception {
        // Deep reclaimed polder (-5 m) behind a coastal dike stays dry below sea level.
        try (SyntheticWorld polder = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 400) return -10.0;
                    if (dx >= 150) return -2.0;
                    if (dx >= 50) return 3.0;
                    return -5.0;
                },
                (dx, dz) -> {
                    if (dx >= 400) return WorldCoverSource.NO_DATA;
                    if (dx >= 150) return WorldCoverSource.WATER;
                    if (dx >= 50) return WorldCoverSource.GRASSLAND;
                    return WorldCoverSource.CROPLAND;
                })) {
            int[] out = new int[2];
            polder.ground(-100, 0, out);
            assertEquals(EarthGenerator.DRY, out[1], "deep polder should remain dry");
            assertTrue(out[0] <= EarthGenerator.SEA - 4,
                    "deep polder (-5 m) must stay below sea level, got groundY=" + out[0]);
        }

        // Deep inland below-sea basin (Dead Sea analogue, -400 m) keeps its true level far below SEA.
        try (SyntheticWorld basin = new SyntheticWorld(
                (dx, dz) -> (Math.abs(dx) < 200 && Math.abs(dz) < 200) ? -400.0 : -390.0,
                (dx, dz) -> (Math.abs(dx) < 200 && Math.abs(dz) < 200) ? WorldCoverSource.WATER : WorldCoverSource.BARE)) {
            int[] out = new int[2];
            basin.ground(0, 0, out);
            assertTrue(out[1] != EarthGenerator.DRY && out[1] < EarthGenerator.SEA - 100,
                    "inland below-sea basin should keep its deep water surface, got waterY=" + out[1]);
        }
    }

    /**
     * Florida Keys / shallow archipelago LOD regressions:
     * 1. Coarse LODs (L7/L8, zoom <= BATHYMETRY_ZOOM where sample[2] is always 0) must keep true bay depth
     *    instead of forcing lagoonBed() (2 blocks deep) across open coastal bays.
     * 2. A small coastal island beside deep bathymetry at L7/L8 must clamp to SEA rather than dropping into
     *    a below-sea dry crater.
     * 3. previewGround() treats submerged intertidal mangroves (metres < -1) as sea and clamps shallow
     *    mangrove flats (-1..0 m) to SEA without affecting inland polders.
     */
    @Test
    void coarseCoastalLodsPreserveBayDepthAndPreventDryCraters() throws Exception {
        try (SyntheticWorld keys = new SyntheticWorld(
                (dx, dz) -> {
                    if (dx >= 1500) return -25.0; // open ocean
                    if (dx >= 200) return -6.0;   // Florida Bay-like 6 m shelf
                    if (dx >= -200 && Math.abs(dz) <= 200) return -18.0; // narrow island blurred with deep strait at coarse zoom
                    if (dx >= -600) return -2.5;  // submerged mangrove flat
                    return -0.5;                  // intertidal mangrove rim
                },
                (dx, dz) -> {
                    if (dx >= 1500) return WorldCoverSource.NO_DATA;
                    if (dx >= 200) return WorldCoverSource.WATER;
                    if (dx >= -200 && Math.abs(dz) <= 200) return WorldCoverSource.GRASSLAND;
                    return WorldCoverSource.MANGROVES;
                })) {
            int[] out = new int[2];
            // 1. L7 coastal bay (-6 m, WATER) must preserve ~6 m depth rather than collapsing to 2 blocks (SEA - 2).
            keys.generator.farGround(7, keys.homeX + 800, keys.homeZ, out);
            assertEquals(EarthGenerator.SEA, out[1], "L7 coastal bay must stay at sea level");
            assertTrue(out[0] <= EarthGenerator.SEA - 5,
                    "L7 coastal bay (-6 m) must keep true bathymetry depth, not 2-block lagoon clamp; got bed=" + out[0]);

            // 2. L7 narrow coastal island blurred to -18 m beside sea must clamp to SEA instead of a dry crater.
            keys.generator.farGround(7, keys.homeX, keys.homeZ, out);
            assertEquals(EarthGenerator.DRY, out[1], "coastal island stays dry land");
            assertEquals(EarthGenerator.SEA, out[0], "coastal island blurred below sea at L7 must clamp to SEA");

            // 3. previewGround: submerged mangroves (-2.5 m) become sea; intertidal mangroves (-0.5 m) clamp to SEA.
            keys.generator.previewing(7);
            try {
                keys.generator.previewGround(7, keys.homeX - 400, keys.homeZ, out);
                assertEquals(EarthGenerator.SEA, out[1], "submerged mangroves (-2.5 m) in previewGround must be sea");
                keys.generator.previewGround(7, keys.homeX - 800, keys.homeZ, out);
                assertEquals(EarthGenerator.DRY, out[1], "intertidal mangroves (-0.5 m) stay dry shore");
                assertEquals(EarthGenerator.SEA, out[0], "intertidal mangroves (-0.5 m) clamp flush to SEA in previewGround");
            } finally {
                keys.generator.previewing(0);
            }
        }
    }

    /**
     * Local HTTP fixture serving synthetic Terrarium PNGs and a multi-overview WorldCover TIFF
     * defined directly in relative block coordinates {@code (dx, dz)} around {@link #HOME_LAT}, {@link #HOME_LON}.
     */
    static final class SyntheticWorld implements AutoCloseable {
        /** Elevation tiles kept in memory by the worlds made from now on. */
        static int tilesKept = 128;
        private final HttpServer server;
        final TerrariumTileSource tiles;
        final WorldCoverSource cover;
        final EarthGenerator generator;
        private final io.earthplatform.geography.globe.GlobeProjection grid;
        final int homeX, homeZ;
        private final int squareSouth, squareWest;
        private final String squareName;
        private final DoubleBinaryOperator elevationAt;
        private final IntBinaryOperator coverAt;
        final java.util.concurrent.atomic.AtomicInteger terrariumRequests = new java.util.concurrent.atomic.AtomicInteger();
        /** Zoom of the deepest elevation tile requested; coarse previews must stay at preview-level zooms. */
        final java.util.concurrent.atomic.AtomicInteger maxTerrariumZoom = new java.util.concurrent.atomic.AtomicInteger();
        /** Every elevation tile asked for, as zoom/x/y, and how often. */
        final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> terrariumAsked = new ConcurrentHashMap<>();
        /** Told of each elevation tile asked for (zoom/x/y) before it is served, and may hold it up; false refuses it. */
        volatile java.util.function.Predicate<String> terrariumGate = key -> true;
        final URI terrariumBase, coverBase;
        /** Every elevation tile asked for so far, by zoom, column and row. */
        final ConcurrentHashMap<String, byte[]> pngCache = new ConcurrentHashMap<>();
        private final byte[] tiffHeader;
        private final int[][] blockMeta; // [globalId] -> {overview, tileRow, tileCol}

        SyntheticWorld(DoubleBinaryOperator elevationAt, IntBinaryOperator coverAt) throws IOException {
            this(biomes, HOME_LAT, HOME_LON, elevationAt, coverAt);
        }

        SyntheticWorld(Registry<Biome> biomeRegistry, double lat, double lon, DoubleBinaryOperator elevationAt, IntBinaryOperator coverAt) throws IOException {
            this(biomeRegistry, EarthSettings.at(lat, lon), elevationAt, coverAt);
        }

        SyntheticWorld(Registry<Biome> biomeRegistry, EarthSettings settings, DoubleBinaryOperator elevationAt, IntBinaryOperator coverAt) throws IOException {
            double lat = settings.latitude(), lon = settings.longitude();
            this.elevationAt = elevationAt;
            this.coverAt = coverAt;
            this.grid = io.earthplatform.geography.globe.GlobeProjection.of(settings.projection(), settings.metresPerBlock());
            GeoPoint home = new GeoPoint(lat, lon);
            double[] at = grid.toBlock(home);
            this.homeX = (int) Math.floor(at[0]);
            this.homeZ = (int) Math.floor(at[1]);
            this.squareSouth = Math.floorDiv((int) Math.floor(lat), WorldCoverSource.SQUARE) * WorldCoverSource.SQUARE;
            this.squareWest = Math.floorDiv((int) Math.floor(lon), WorldCoverSource.SQUARE) * WorldCoverSource.SQUARE;
            this.squareName = String.format(java.util.Locale.ROOT, "ESA_WorldCover_10m_2021_v200_%c%02d%c%03d_Map.tif",
                    squareSouth >= 0 ? 'N' : 'S', Math.abs(squareSouth),
                    squareWest >= 0 ? 'E' : 'W', Math.abs(squareWest));

            TiffLayout layout = buildWorldCoverHeader();
            this.tiffHeader = layout.header;
            this.blockMeta = layout.blockMeta;

            this.server = LocalServers.create();
            // Not virtual threads: the server writes inside monitors, and would hold the carriers a test counts on.
            server.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            server.createContext("/terrarium/", this::serveTerrarium);
            server.createContext("/worldcover/", this::serveWorldCover);
            server.start();

            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            this.terrariumBase = base.resolve("terrarium/");
            this.tiles = new TerrariumTileSource(terrariumBase, null, true, tilesKept, 8, Duration.ofSeconds(10), List.of());
            this.coverBase = base.resolve("worldcover/");
            this.cover = new WorldCoverSource(coverBase, null, true, 64, 8, Duration.ofSeconds(10));
            this.generator = new EarthGenerator(1234L, biomeRegistry, settings, tiles, cover, null, null);
        }

        void ground(int dx, int dz, int[] out) {
            generator.ground(homeX + dx, homeZ + dz, out);
        }

        private void serveTerrarium(HttpExchange exchange) throws IOException {
            terrariumRequests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            try { maxTerrariumZoom.accumulateAndGet(Integer.parseInt(path.substring("/terrarium/".length()).split("/")[0]), Math::max); }
            catch (RuntimeException ignored) { }
            String key = path.substring("/terrarium/".length());
            String tile = key.replace(".png", "");
            terrariumAsked.computeIfAbsent(tile, k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
            if (!terrariumGate.test(tile)) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            byte[] png = pngCache.computeIfAbsent(key, this::renderTerrariumTile);
            exchange.getResponseHeaders().set("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, png.length);
            exchange.getResponseBody().write(png);
            exchange.close();
        }

        private byte[] renderTerrariumTile(String key) {
            String[] parts = key.replace(".png", "").split("/");
            int z = Integer.parseInt(parts[0]);
            int tx = Integer.parseInt(parts[1]);
            int ty = Integer.parseInt(parts[2]);
            double pixels = 256.0 * (1 << z);
            double[] bx = new double[256];
            double[] bz = new double[256];
            for (int i = 0; i < 256; i++) {
                double u = (tx * 256.0 + i + 0.5) / pixels;
                double v = (ty * 256.0 + i + 0.5) / pixels;
                double lon = u * 360.0 - 180.0;
                double lat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * v))));
                bx[i] = grid.toBlock(0, lon)[0] - homeX;
                bz[i] = grid.toBlock(lat, 0)[1] - homeZ;
            }
            BufferedImage image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
            for (int py = 0; py < 256; py++) {
                double dz = bz[py], v = (ty * 256.0 + py + 0.5) / pixels;
                for (int px = 0; px < 256; px++) {
                    double m;
                    // Only Mercator's rows and columns stay straight: elsewhere each pixel is placed on its own.
                    if (grid.isWebMercator()) m = elevationAt.applyAsDouble(bx[px], dz);
                    else {
                        double[] at = grid.toBlock(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1.0 - 2.0 * v)))),
                                (tx * 256.0 + px + 0.5) / pixels * 360.0 - 180.0);
                        m = elevationAt.applyAsDouble(at[0] - homeX, at[1] - homeZ);
                    }
                    int raw = Math.max(0, Math.min(0xFFFFFF, (int) Math.round((m + 32768.0) * 256.0)));
                    image.setRGB(px, py, raw);
                }
            }
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(2048);
                ImageIO.write(image, "png", out);
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Blocks rendered and sent at once; the whole suite shares one heap. */
        private final java.util.concurrent.Semaphore coverAtOnce = new java.util.concurrent.Semaphore(3);

        private void serveWorldCover(HttpExchange exchange) throws IOException {
            coverAtOnce.acquireUninterruptibly();
            try { serveCover(exchange); }
            finally { coverAtOnce.release(); }
        }

        private void serveCover(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            // A world whose square ends at the date line has the square across it too.
            boolean across = squareWest == 177 && path.endsWith("/" + squareName.replace("E177", "W180"));
            if (!across && !path.endsWith("/" + squareName)) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            String range = exchange.getRequestHeaders().getFirst("Range");
            long start = 0, end = tiffHeader.length - 1L;
            if (range != null && range.startsWith("bytes=")) {
                String[] bounds = range.substring("bytes=".length()).split("-");
                start = Long.parseLong(bounds[0]);
                end = Long.parseLong(bounds[1]);
            }
            int length = start == 0 ? (int) Math.min(HEADER_OFFSET, end - start + 1) : BLOCK_BYTES;
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + (start + length - 1) + "/" + (HEADER_OFFSET + (long) blockMeta.length * BLOCK_BYTES));
            exchange.sendResponseHeaders(206, length);
            // Blocks a few rows at a time: a whole one is a megabyte, and many are asked for at once.
            if (start == 0) exchange.getResponseBody().write(Arrays.copyOf(tiffHeader, length));
            else writeWorldCoverBlock(blockMeta[(int) ((start - HEADER_OFFSET) / BLOCK_BYTES)], across ? -180 : squareWest, exchange.getResponseBody());
            exchange.close();
        }

        private void writeWorldCoverBlock(int[] meta, int west, java.io.OutputStream out) throws IOException {
            int overview = meta[0], tileRow = meta[1], tileCol = meta[2];
            int step = 1 << overview;
            double[] dx = new double[BLOCK_SIZE];
            double[] dz = new double[BLOCK_SIZE];
            for (int i = 0; i < BLOCK_SIZE; i++) {
                double fx = (tileCol * BLOCK_SIZE + i + 0.5) * step;
                double fy = (tileRow * BLOCK_SIZE + i + 0.5) * step;
                double lon = west + fx / WorldCoverSource.PIXELS_PER_DEGREE;
                double lat = (squareSouth + WorldCoverSource.SQUARE) - fy / WorldCoverSource.PIXELS_PER_DEGREE;
                dx[i] = grid.toBlock(0, lon)[0] - homeX;
                dz[i] = grid.toBlock(lat, 0)[1] - homeZ;
            }
            byte[] rows = new byte[16 * BLOCK_SIZE];
            for (int py = 0; py < BLOCK_SIZE; py++) {
                int rdz = (int) Math.round(dz[py]);
                int rowBase = py % 16 * BLOCK_SIZE;
                for (int px = 0; px < BLOCK_SIZE; px++) {
                    if (grid.isWebMercator()) {
                        rows[rowBase + px] = (byte) coverAt.applyAsInt((int) Math.round(dx[px]), rdz);
                        continue;
                    }
                    double[] at = grid.toBlock((squareSouth + WorldCoverSource.SQUARE) - (tileRow * BLOCK_SIZE + py + 0.5) * step / WorldCoverSource.PIXELS_PER_DEGREE,
                            west + (tileCol * BLOCK_SIZE + px + 0.5) * step / WorldCoverSource.PIXELS_PER_DEGREE);
                    rows[rowBase + px] = (byte) coverAt.applyAsInt((int) Math.round(at[0] - homeX), (int) Math.round(at[1] - homeZ));
                }
                if (py % 16 == 15) out.write(rows);
            }
        }

        @Override
        public void close() {
            tiles.close();
            cover.close();
            server.stop(0);
        }
    }

    private record TiffLayout(byte[] header, int[][] blockMeta) {}

    /** Builds a classic little-endian uncompressed tiled TIFF header with overviews 0..6. */
    private static TiffLayout buildWorldCoverHeader() {
        int full = WorldCoverSource.SQUARE * WorldCoverSource.PIXELS_PER_DEGREE;
        int levels = WorldCoverSource.MAX_OVERVIEW + 1;
        int[] widths = new int[levels];
        int[] tilesAcross = new int[levels];
        int totalBlocks = 0;
        for (int ov = 0; ov < levels; ov++) {
            widths[ov] = full >> ov;
            tilesAcross[ov] = Math.ceilDiv(widths[ov], BLOCK_SIZE);
            totalBlocks += tilesAcross[ov] * tilesAcross[ov];
        }
        int[][] blockMeta = new int[totalBlocks][3];

        // 8-byte TIFF header + 7 IFDs (each 2 + 10*12 + 4 = 126 bytes) + offset/count arrays.
        ByteBuffer buf = ByteBuffer.allocate(HEADER_OFFSET).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);

        int[] ifdPos = new int[levels];
        int cursor = 8;
        for (int ov = 0; ov < levels; ov++) {
            ifdPos[ov] = cursor;
            cursor += 2 + 10 * 12 + 4;
        }

        int blockId = 0;
        for (int ov = 0; ov < levels; ov++) {
            int across = tilesAcross[ov];
            int count = across * across;
            int offsetsPos = cursor;
            int countsPos = offsetsPos + count * 4;
            cursor = countsPos + count * 4;

            for (int r = 0; r < across; r++) {
                for (int c = 0; c < across; c++) {
                    int idx = r * across + c;
                    blockMeta[blockId][0] = ov;
                    blockMeta[blockId][1] = r;
                    blockMeta[blockId][2] = c;
                    long virtualOffset = HEADER_OFFSET + (long) blockId * BLOCK_BYTES;
                    buf.putInt(offsetsPos + idx * 4, (int) virtualOffset);
                    buf.putInt(countsPos + idx * 4, BLOCK_BYTES);
                    blockId++;
                }
            }

            int p = ifdPos[ov];
            buf.putShort(p, (short) 10);
            p += 2;
            p = putTag(buf, p, 256, 4, 1, widths[ov]);        // ImageWidth
            p = putTag(buf, p, 257, 4, 1, widths[ov]);        // ImageLength
            p = putTag(buf, p, 258, 3, 1, 8);                 // BitsPerSample
            p = putTag(buf, p, 259, 3, 1, 1);                 // Compression = none
            p = putTag(buf, p, 277, 3, 1, 1);                 // SamplesPerPixel
            p = putTag(buf, p, 317, 3, 1, 1);                 // Predictor = none
            p = putTag(buf, p, 322, 4, 1, BLOCK_SIZE);        // TileWidth
            p = putTag(buf, p, 323, 4, 1, BLOCK_SIZE);        // TileLength
            p = putTag(buf, p, 324, 4, count, count == 1 ? buf.getInt(offsetsPos) : offsetsPos); // TileOffsets
            p = putTag(buf, p, 325, 4, count, count == 1 ? buf.getInt(countsPos) : countsPos);   // TileByteCounts
            buf.putInt(p, ov + 1 < levels ? ifdPos[ov + 1] : 0);
        }
        return new TiffLayout(Arrays.copyOf(buf.array(), cursor), blockMeta);
    }

    private static int putTag(ByteBuffer buf, int at, int tag, int type, int count, int valueOrOffset) {
        buf.putShort(at, (short) tag);
        buf.putShort(at + 2, (short) type);
        buf.putInt(at + 4, count);
        buf.putInt(at + 8, valueOrOffset);
        return at + 12;
    }
}
