package io.earthplatform.geography.globe;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Prints how level real lakes come out of {@link CopernicusFill}, from the live tiles. Not a test, and never run by
 * CI: {@code java ... LakeFillProof <folder> [lake ...]} keeps its downloads and pictures in the folder.
 * {@code -Dtimes=true} adds how long a tile takes, {@code -Dlidar=true} how much of a Canadian lake lidar covers.
 * {@code -Dfills=v3} or {@code v4} reads through that one alone, which on a fresh folder shows what it downloads.
 */
final class LakeFillProof {
    record Lake(String name, double latitude, double longitude, double kilometres) {}

    static final List<Lake> LAKES = List.of(
            new Lake("Bow", 51.67848, -116.46307, 3), new Lake("Moraine", 51.32241, -116.18658, 2),
            new Lake("Peyto", 51.7270, -116.5230, 3), new Lake("Louise", 51.4125, -116.2260, 2),
            new Lake("Bodom", 60.258, 24.670, 3), new Lake("Lohjanjarvi", 60.210, 23.930, 10),
            new Lake("Paijanne", 61.50, 25.45, 12), new Lake("Hiidenvesi", 60.370, 24.180, 7),
            new Lake("Tuusulanjarvi", 60.440, 25.055, 5), new Lake("Hallstatt", 47.5790, 13.6600, 5),
            new Lake("Konigssee", 47.5550, 12.9770, 5), new Lake("Wanaka", -44.55, 169.12, 12),
            new Lake("Tekapo", -43.90, 170.53, 12), new Lake("Tahoe", 39.09, -120.03, 14),
            new Lake("CraterLake", 42.94, -122.11, 6), new Lake("Geirangerfjord", 62.105, 7.09, 6),
            new Lake("PortageLake", 60.775, -148.83, 5),
            new Lake("DeadSea", 31.50, 35.48, 12), new Lake("Powell", 37.05, -111.25, 10),
            new Lake("Mead", 36.12, -114.75, 10), new Lake("MeadOverton", 36.40, -114.37, 10), new Lake("MeadGregg", 36.02, -114.12, 10),
            new Lake("Yellowknife", 62.50, -114.40, 10), new Lake("Kuopio", 62.90, 27.70, 10),
            new Lake("Williston", 56.05, -123.75, 12), new Lake("Nasser", 23.00, 32.65, 12),
            new Lake("Kariba", -17.00, 28.00, 12), new Lake("Diefenbaker", 51.05, -106.90, 12),
            new Lake("Ladoga", 61.45, 30.50, 12), new Lake("Itaipu", -25.00, -54.40, 12),
            new Lake("Kola", 67.60, 33.00, 12), new Lake("Inari", 69.00, 27.90, 12));

    /** Metres between the points a lake is read at, and the zoom of the tiles they are read from. */
    private static final double STEP = 35;
    private static final int ZOOM = 13;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Path cache = root.resolve("cache");
        List<String> only = Arrays.asList(args).subList(1, args.length);
        for (Lake lake : LAKES) {
            if (!only.isEmpty() && only.stream().noneMatch(lake.name::equalsIgnoreCase)) continue;
            try (CopernicusSource dem = new CopernicusSource(CopernicusSource.AWS_COPERNICUS, cache.resolve("cop"), true, 64, 4, Duration.ofSeconds(60));
                 WorldCoverSource cover = new WorldCoverSource(WorldCoverSource.AWS_WORLDCOVER, cache.resolve("cover"), true, 64, 4, Duration.ofSeconds(60))) {
                TerrariumTileSource[] made = new TerrariumTileSource[1];
                CopernicusFill.Tiles before = (z, x, y) -> made[0].cleaned(z, x, y);
                CopernicusFill.Ice ice = (lat, lon) -> cover.code(lat, lon, 3) == WorldCoverSource.SNOW_AND_ICE;
                CopernicusFill.Wooded wooded = (lat, lon) -> cover.code(lat, lon, 3) == WorldCoverSource.TREE_COVER;
                var v3 = new CopernicusFill(dem, before, ice, wooded, true, 512);
                var v4 = new CopernicusFill(dem, before, ice, wooded, (lat, lon) -> cover.code(lat, lon, 3) == WorldCoverSource.WATER, 512);
                try (TerrariumTileSource tiles = new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache.resolve("terrarium"), true, 512, 6, Duration.ofSeconds(60), List.of(), true)) {
                    made[0] = tiles;
                    show(root, lake, tiles, dem, cover, System.getProperty("fills", "").equals("v3") ? List.of(v3) : System.getProperty("fills", "").equals("v4") ? List.of(v4) : List.of(v3, v4));
                    if (Boolean.getBoolean("times")) times(lake, tiles, v3, () -> new CopernicusFill(dem, before, ice, wooded, true, 512));
                    if (Boolean.getBoolean("times")) times(lake, tiles, v4, () -> new CopernicusFill(dem, before, ice, wooded, (lat, lon) -> cover.code(lat, lon, 3) == WorldCoverSource.WATER, 512));
                    if (Boolean.getBoolean("lidar") && lake.longitude < -100 && lake.latitude > 49) hrdem(cache, lake);
                }
            }
        }
    }

    private static void show(Path root, Lake lake, TerrariumTileSource tiles, CopernicusSource dem, WorldCoverSource cover, List<CopernicusFill> fills) throws Exception {
        int half = (int) (lake.kilometres * 1000 / STEP), side = 2 * half + 1;
        double dLat = STEP / 111_195, dLon = dLat / Math.cos(Math.toRadians(lake.latitude));
        boolean[] water = new boolean[side * side], in = new boolean[side * side];
        for (int i = 0; i < water.length; i++)
            water[i] = cover.code(lake.latitude + (half - i / side) * dLat, lake.longitude + (i % side - half) * dLon, 0) == WorldCoverSource.WATER;
        int seed = -1, best = Integer.MAX_VALUE;
        for (int i = 0; i < water.length; i++) {
            int r = i / side - half, c = i % side - half;
            if (water[i] && r * r + c * c < best) { best = r * r + c * c; seed = i; }
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>(List.of(seed));
        in[seed] = true;
        while (!queue.isEmpty()) {
            int i = queue.poll(), r = i / side, c = i % side;
            for (int[] d : new int[][] {{0, 1}, {1, 0}, {0, -1}, {-1, 0}}) {
                int y = r + d[0], x = c + d[1];
                if (y < 0 || x < 0 || y >= side || x >= side || !water[y * side + x] || in[y * side + x]) continue;
                in[y * side + x] = true;
                queue.add(y * side + x);
            }
        }
        // The lake a step in from its mapped edge, where a pixel is not shore in one source and water in another.
        boolean[] open = new boolean[side * side];
        for (int r = 1; r < side - 1; r++) for (int c = 1; c < side - 1; c++) {
            boolean all = true;
            for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++) all &= in[(r + j) * side + c + k];
            open[r * side + c] = all;
        }
        float[] raw = new float[side * side], cop = new float[side * side];
        java.util.Map<Long, float[]> read = new java.util.HashMap<>();
        fillGrid(raw, lake, half, dLat, dLon, (z, x, y) -> tiles.cleaned(z, x, y), read);
        for (int i = 0; i < cop.length; i++) cop[i] = (float) dem.metres(lake.latitude + (half - i / side) * dLat, lake.longitude + (i % side - half) * dLon, 0);
        line(lake, "tiles", raw, in, open, side, "");
        line(lake, "copernicus", cop, in, open, side, "");
        float[] levels = new float[cop.length];
        int cells = 0;
        for (int i = 0; i < cop.length; i++) if (in[i]) levels[cells++] = cop[i];
        Arrays.sort(levels, 0, cells);
        float low = levels[cells / 2] - 15;
        picture(root, lake, "tiles", raw, in, side, low);
        picture(root, lake, "copernicus", cop, in, side, low);
        for (CopernicusFill fill : fills) {
            long loads = dem.stats().downloads() + cover.stats().downloads() + tiles.stats().downloads(), time = System.nanoTime();
            float[] out = new float[side * side];
            fillGrid(out, lake, half, dLat, dLon, (z, x, y) -> {
                float[] v = tiles.cleaned(z, x, y).clone();
                fill.apply(v, z, x, y);
                return v;
            }, new java.util.HashMap<>());
            float moved = 0, lakeCells = 0;
            for (int i = 0; i < out.length; i++) if (in[i]) { lakeCells++; if (Math.abs(out[i] - raw[i]) > 0.5) moved++; }
            line(lake, fill.id(), out, in, open, side, String.format(Locale.ROOT, " moved %.0f%% loads %d %.1fs crc %08x", 100 * moved / lakeCells,
                    dem.stats().downloads() + cover.stats().downloads() + tiles.stats().downloads() - loads, (System.nanoTime() - time) / 1e9, crc(out)));
            weights(lake, fill, in, side, half, dLat, dLon);
            shore(lake, fill.id(), out, cop, water, in, side);
            picture(root, lake, fill.id(), out, in, side, low);
        }
    }

    /** The middle of nine times a new fill takes over the tile in a lake's middle, its checks included, with all it reads in memory. */
    private static void times(Lake lake, TerrariumTileSource tiles, CopernicusFill kind, java.util.function.Supplier<CopernicusFill> fresh) {
        long size = 256L << ZOOM;
        int x = (int) ((long) ((lake.longitude + 180) / 360 * size) >> 8), y = (int) ((long) Mercator.row(Math.toRadians(lake.latitude), size) >> 8);
        long[] took = new long[9];
        for (int i = 0; i < took.length; i++) {
            float[] v = tiles.cleaned(ZOOM, x, y).clone();
            CopernicusFill fill = fresh.get();
            long start = System.nanoTime();
            fill.apply(v, ZOOM, x, y);
            took[i] = System.nanoTime() - start;
        }
        Arrays.sort(took);
        System.out.printf(Locale.ROOT, "%-15s %-14s one tile and its checks %.0f ms%n", lake.name, kind.id(), took[4] / 1e6);
    }

    /** How much of a Canadian lake's tile HRDEM's lidar covers, which is laid over the fill. */
    private static void hrdem(Path cache, Lake lake) throws Exception {
        long size = 256L << ZOOM;
        int x = (int) ((long) ((lake.longitude + 180) / 360 * size) >> 8), y = (int) ((long) Mercator.row(Math.toRadians(lake.latitude), size) >> 8);
        try (var lidar = new HrdemElevation(HrdemElevation.AWS_HRDEM, cache.resolve("hrdem"), true, 64, 4, Duration.ofSeconds(60), true)) {
            float[] v = new float[65536];
            Arrays.fill(v, -12345);
            lidar.refine(ZOOM, x, y, v);
            int covered = 0;
            for (float f : v) if (f != -12345) covered++;
            System.out.printf("%-15s HRDEM covers %.0f%% of its tile%n", lake.name, covered / 655.36);
        }
    }

    /** The land within 105, 210 and 420 m of the lake: how far the fill stands above Copernicus, middle and tenths. */
    private static void shore(Lake lake, String what, float[] v, float[] cop, boolean[] water, boolean[] in, int side) {
        StringBuilder text = new StringBuilder();
        int from = 0;
        for (int to : new int[] {3, 6, 12}) {
            float[] over = new float[v.length];
            int n = 0;
            for (int r = 12; r < side - 12; r++) for (int c = 12; c < side - 12; c++) {
                int i = r * side + c, nearest = 99;
                if (water[i]) continue;
                for (int j = -to; j <= to; j++) for (int k = -to; k <= to; k++) if (in[i + j * side + k]) nearest = Math.min(nearest, Math.max(Math.abs(j), Math.abs(k)));
                if (nearest > from && nearest <= to) over[n++] = v[i] - cop[i];
            }
            over = Arrays.copyOf(over, n);
            Arrays.sort(over);
            if (n > 0) text.append(String.format(Locale.ROOT, "  %d m: %.1f %.1f %.1f", to * 35, over[n / 10], over[n / 2], over[n * 9 / 10]));
            from = to;
        }
        System.out.printf("%-15s %-14s shore over copernicus%s%n", lake.name, what, text);
    }

    private static long crc(float[] values) {
        var bytes = java.nio.ByteBuffer.allocate(values.length * 4);
        bytes.asFloatBuffer().put(values);
        var crc = new java.util.zip.CRC32();
        crc.update(bytes.array());
        return crc.getValue();
    }

    /** The weight toward Copernicus and the datum the fill has over a lake: tenth, half and nine tenths of the way up. */
    private static void weights(Lake lake, CopernicusFill fill, boolean[] in, int side, int half, double dLat, double dLon) {
        double[] weight = new double[in.length], datum = new double[in.length];
        int n = 0;
        for (int i = 0; i < in.length; i += 3) {
            if (!in[i]) continue;
            double lat = lake.latitude + (half - i / side) * dLat, lon = lake.longitude + (i % side - half) * dLon;
            weight[n] = fill.weight(lat, lon);
            datum[n++] = fill.datum(lat, lon);
        }
        Arrays.sort(weight, 0, n);
        Arrays.sort(datum, 0, n);
        System.out.printf(Locale.ROOT, "%-15s %-14s weight %.2f %.2f %.2f datum %.1f %.1f %.1f%n", lake.name, fill.id(),
                weight[n / 10], weight[n / 2], weight[n * 9 / 10], datum[n / 10], datum[n / 2], datum[n * 9 / 10]);
    }

    private static void fillGrid(float[] out, Lake lake, int half, double dLat, double dLon, CopernicusFill.Tiles source, java.util.Map<Long, float[]> read) {
        int side = 2 * half + 1;
        long size = 256L << ZOOM;
        for (int i = 0; i < out.length; i++) {
            double lat = lake.latitude + (half - i / side) * dLat, lon = lake.longitude + (i % side - half) * dLon;
            long px = (long) ((lon + 180) / 360 * size), py = (long) Mercator.row(Math.toRadians(lat), size);
            float[] tile = read.computeIfAbsent((px >> 8) << 32 | py >> 8, k -> source.tile(ZOOM, (int) (k >> 32), (int) (long) k));
            out[i] = tile[(int) ((py & 255) << 8 | px & 255)];
        }
    }

    private static void line(Lake lake, String what, float[] v, boolean[] in, boolean[] open, int side, String more) {
        int cells = 0, pairs = 0, stepped = 0;
        float largest = 0;
        float[] kept = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            if (!open[i]) continue;
            kept[cells++] = v[i];
            for (int n : new int[] {i + 1, i + side}) {
                if (n >= v.length || !open[n]) continue;
                pairs++;
                float d = Math.abs(v[n] - v[i]);
                if (d >= 2) stepped++;
                largest = Math.max(largest, d);
            }
        }
        kept = Arrays.copyOf(kept, cells);
        Arrays.sort(kept);
        if (cells == 0) { System.out.println(lake.name + " no open water"); return; }
        System.out.printf(Locale.ROOT, "%-15s %-14s low %8.1f p5 %8.1f mid %8.1f p95 %8.1f high %8.1f stepped %5.1f%% largest %6.1f%s%n", lake.name, what,
                kept[0], kept[cells / 20], kept[cells / 2], kept[cells * 19 / 20], kept[cells - 1], 100.0 * stepped / Math.max(1, pairs), largest, more);
    }

    /** Hill-shaded heights, the lake tinted from blue, 15 m under its middle height in Copernicus, to red, 15 m over it. */
    private static void picture(Path root, Lake lake, String what, float[] v, boolean[] in, int side, float low) throws Exception {
        BufferedImage image = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        for (int r = 0; r < side; r++) for (int c = 0; c < side; c++) {
            int i = r * side + c;
            double dx = (v[r * side + Math.min(side - 1, c + 1)] - v[r * side + Math.max(0, c - 1)]) / (2 * STEP);
            double dy = (v[Math.min(side - 1, r + 1) * side + c] - v[Math.max(0, r - 1) * side + c]) / (2 * STEP);
            double shade = Math.max(0.15, Math.min(1, 0.65 * (1 + dx + dy) / Math.sqrt(1 + dx * dx + dy * dy)));
            double t = Math.max(0, Math.min(1, (v[i] - low) / 30));
            int red = in[i] ? (int) (255 * t) : 200, green = in[i] ? (int) (90 + 90 * (1 - Math.abs(2 * t - 1))) : 200, blue = in[i] ? (int) (255 * (1 - t)) : 190;
            image.setRGB(c, r, (int) (red * shade) << 16 | (int) (green * shade) << 8 | (int) (blue * shade));
        }
        ImageIO.write(image, "png", Files.createDirectories(root.resolve("pictures")).resolve(lake.name + "-" + what + ".png").toFile());
    }
}
