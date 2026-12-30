package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Offline drawings of mountain ground as a new world makes it, from above and slanted, with counts of its top blocks,
 * their mean colour near and far, a digest and the time a column takes. Every colour is the mean of the block's own top
 * texture under its biome's tint, as far terrain averages it; the light is a plain hillshade.
 *
 * <p>Off unless asked for: {@code EARTH_GROUND_BENCH=<cache dir> EARTH_GROUND_OUT=<dir> ./gradlew test --tests
 * '*MountainGroundBench'}, with optional {@code EARTH_GROUND_RELIEF} (the relief pin, default the new world's),
 * {@code EARTH_GROUND_ONLY} (a comma list of names below) and {@code EARTH_GROUND_SIDE} (far columns a side, default 48).
 */
class MountainGroundBench {
    private record Place(String name, double latitude, double longitude) {}

    private static final List<Place> PLACES = List.of(new Place("matterhorn", 45.9763, 7.6586), new Place("gorner", 45.955, 7.80),
            new Place("aletsch", 46.45, 8.05), new Place("vatnajokull", 64.0, -16.9), new Place("athabasca", 52.19, -117.25),
            new Place("halfdome", 37.7459, -119.5332), new Place("sierrafoothills", 37.35, -119.75),
            new Place("moab", 38.57, -109.55), new Place("sedona", 34.86, -111.79), new Place("uluru", -25.345, 131.03),
            new Place("sossusvlei", -24.73, 15.34), new Place("tuscany", 43.06, 11.60),
            new Place("kosciuszko", -36.456, 148.263), new Place("tatra", 49.23, 20.00), new Place("civetta", 46.38, 12.05), new Place("trecime", 46.61, 12.30), new Place("goillet", 45.929, 7.664), new Place("gokyo", 27.952, 86.694),
            new Place("melville", 68.812, -81.488),
            new Place("taymyra", 74.24, 99.60), new Place("pyasina", 73.844, 87.417));

    private final Map<BlockState, int[]> textures = new ConcurrentHashMap<>();
    private ZipFile jar;

    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_GROUND_BENCH", matches = ".+")
    void draw() throws Exception {
        Path out = Path.of(System.getenv("EARTH_GROUND_OUT"));
        Files.createDirectories(out);
        String relief = System.getenv("EARTH_GROUND_RELIEF"), only = System.getenv().getOrDefault("EARTH_GROUND_ONLY", "");
        int side = Integer.parseInt(System.getenv().getOrDefault("EARTH_GROUND_SIDE", "48"));
        var game = Class.forName("io.earthplatform.minecraft.cubic.BenchSupport").getDeclaredMethod("game", boolean.class);
        game.setAccessible(true);
        Object made = game.invoke(null, true);
        var registry = made.getClass().getDeclaredMethod("biomes");
        registry.setAccessible(true);
        @SuppressWarnings("unchecked") MappedRegistry<Biome> biomes = (MappedRegistry<Biome>) registry.invoke(made);
        var cache = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        cache.setAccessible(true);
        Object cacheBefore = cache.get(null);
        cache.set(null, Path.of(System.getenv("EARTH_GROUND_BENCH")));
        jar = new ZipFile(System.getProperty("earthplatform.test.minecraftJar").replace("-merged.jar", "-client-extra-aka-minecraft-resources.jar"));
        net.minecraft.world.level.GrassColor.init(map("grass"));
        net.minecraft.world.level.FoliageColor.init(map("foliage"));
        try {
            for (Place place : PLACES) {
                if (!only.isEmpty() && !Arrays.asList(only.split(",")).contains(place.name)) continue;
                Path world = Files.createTempDirectory("ground");
                CubicSettings.pinEarth(world, EarthSettings.at(place.latitude, place.longitude), "");
                if (relief != null) {
                    Path file = world.resolve("generator.properties");
                    Properties pins = new Properties();
                    try (var in = Files.newBufferedReader(file)) { pins.load(in); }
                    pins.setProperty("earth.relief", relief);
                    try (var to = Files.newBufferedWriter(file)) { pins.store(to, null); }
                }
                EarthGenerator earth = (EarthGenerator) CubicSettings.open(world, 1234L, biomes);
                try { report(earth, place, side, out); } finally { earth.detach(); }
            }
        } finally {
            jar.close();
            cache.set(null, cacheBefore);
        }
    }

    private void report(EarthGenerator earth, Place place, int side, Path out) throws Exception {
        int[] at = earth.block(place.latitude, place.longitude);
        long start = System.nanoTime();
        String warm = grid(earth, at, 2, side).digest;
        double first = (System.nanoTime() - start) / 1e6;
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "== %s %s, level 2 first pass %.0f ms%n", place.name, earth.farFingerprint(), first));
        for (int level : new int[] {0, 2, 4}) {
            // About the same ground at 2 and 4; level 0 its middle.
            int wide = level == 4 ? side / 4 * 2 : level == 0 ? Math.min(side, 40) : side;
            Grid grid = grid(earth, at, level, wide);
            if (level == 2) text.append(warm.equals(grid.digest) ? "  repeat same\n" : "  REPEAT DIFFERS\n");
            text.append(grid.text);
            ImageIO.write(grid.above(), "png", out.resolve(place.name + "-L" + level + "-above.png").toFile());
            if (level != 4) ImageIO.write(grid.slanted(), "png", out.resolve(place.name + "-L" + level + "-slanted.png").toFile());
        }
        // One thread over columns whose data is loaded, relief v2 and v3 in turn: what the rules themselves cost.
        boolean v3 = earth.reliefV3();
        FarColumn column = new FarColumn();
        double[] best = {Double.MAX_VALUE, Double.MAX_VALUE};
        for (int pass = 0; pass < 12; pass++) {
            if ((pass & 1) == 0) earth.enableReliefV2(); else earth.enableReliefV3();
            long t = System.nanoTime();
            for (int k = 0; k < 100; k++) earth.farColumnCompact(3, (at[0] >> 7) + k % 10 - 5, (at[1] >> 7) + k / 10 - 5, column);
            best[pass & 1] = Math.min(best[pass & 1], (System.nanoTime() - t) / 1e3 / 25600);
        }
        if (!v3) earth.enableReliefV2();
        text.append(String.format(Locale.ROOT, "  level 3, one thread, a column of blocks: v2 %.2f us, v3 %.2f us%n", best[0], best[1]));
        System.out.print(text);
        Files.writeString(out.resolve(place.name + ".txt"), text);
    }

    private Grid grid(EarthGenerator earth, int[] at, int level, int side) throws Exception {
        int shift = 4 + level, x0 = (at[0] >> shift) - side / 2, z0 = (at[1] >> shift) - side / 2, n = side * 16;
        Grid grid = new Grid(n, 1 << level, earth.settings().metresPerBlock());
        byte[][] digests = new byte[side * side][];
        IntStream.range(0, side * side).parallel().forEach(k -> {
            FarColumn column = new FarColumn();
            earth.farColumnCompact(level, x0 + k % side, z0 + k / side, column);
            FarSurfacePacket packet = column.packet;
            ByteBuffer bytes = ByteBuffer.allocate(256 * 8);
            for (int cell = 0; cell < 256; cell++) {
                int row;
                BlockState state;
                Biome biome;
                if (packet != null) {
                    row = packet.top(cell, s -> !s.isAir());
                    int run = packet.afterLastRun(cell) - 1;
                    while (run > packet.firstRun(cell) && packet.runState(run).isAir()) run--;
                    state = packet.runState(run);
                    biome = packet.biome(cell & 15, cell >> 4).value();
                } else {
                    int s = column.sections.size() - 1, y = 15;
                    state = Blocks.AIR.defaultBlockState();
                    biome = null;
                    row = 0;
                    for (; s >= 0 && state.isAir(); s--) {
                        var section = column.sections.get(s);
                        if (section == null) continue;
                        for (y = 15; y >= 0; y--) {
                            state = section.getBlockState(cell & 15, y, cell >> 4);
                            if (!state.isAir()) { row = s * 16 + y; biome = section.getNoiseBiome((cell & 15) >> 2, 0, cell >> 6).value(); break; }
                        }
                    }
                }
                int px = k % side * 16 + (cell & 15), pz = k / side * 16 + (cell >> 4);
                grid.height[pz * n + px] = (column.bottom * 16 + row) << level;
                grid.state[pz * n + px] = state;
                grid.colour[pz * n + px] = colour(state, biome);
                bytes.putInt((column.bottom * 16 + row) << level).putInt(Block.getId(state));
            }
            digests[k] = bytes.array();
        });
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (byte[] part : digests) digest.update(part);
        grid.digest = HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        Map<String, Integer> counts = new TreeMap<>();
        double[] sum = new double[3];
        int ground = 0;
        for (int i = 0; i < n * n; i++) {
            BlockState state = grid.state[i];
            counts.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath(), 1, Integer::sum);
            if (state.getBlock() instanceof LeavesBlock) continue;
            ground++;
            for (int c = 0; c < 3; c++) sum[c] += linear(grid.colour[i] >> 16 - 8 * c & 255);
        }
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "  L%d %s mean %d,%d,%d:", level, grid.digest,
                srgb(sum[0] / ground), srgb(sum[1] / ground), srgb(sum[2] / ground)));
        counts.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(14)
                .forEach(e -> text.append(String.format(Locale.ROOT, " %s %.1f%%", e.getKey(), 100.0 * e.getValue() / (n * n))));
        text.append('\n');
        // Where each kind of ground came from: its land cover and climate at an even spread of columns.
        if (level == 2) {
            Map<String, Map<String, Integer>> from = new TreeMap<>();
            for (int k = 0; k < 4000; k++) {
                int px = (int) (k * 7919L % n), pz = (int) (k * 104729L / 7 % n);
                String kind = BuiltInRegistries.BLOCK.getKey(grid.state[pz * n + px].getBlock()).getPath();
                String why = earth.diagnose((x0 << shift) + px * 4 + 2, (z0 << shift) + pz * 4 + 2);
                from.computeIfAbsent(kind, key -> new TreeMap<>()).merge(why.replaceAll("\\|.*", ""), 1, Integer::sum);
            }
            from.forEach((kind, why) -> {
                text.append("    ").append(kind).append(" <- ");
                why.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(3).forEach(e -> text.append(e.getKey()).append(" x").append(e.getValue()).append("; "));
                text.append('\n');
            });
        }
        grid.text = text.toString();
        return grid;
    }

    /** Heights and colours of a square of voxels, and the two views of it. */
    private static final class Grid {
        final int n, voxel;
        final double metres;
        final int[] height, colour;
        final BlockState[] state;
        String digest, text;

        Grid(int n, int voxel, double metres) {
            this.n = n; this.voxel = voxel; this.metres = metres;
            height = new int[n * n]; colour = new int[n * n]; state = new BlockState[n * n];
        }

        private int lit(int x, int z) {
            int e = height[z * n + Math.min(n - 1, x + 1)], w = height[z * n + Math.max(0, x - 1)];
            int s = height[Math.min(n - 1, z + 1) * n + x], up = height[Math.max(0, z - 1) * n + x];
            double gx = (e - w) / (2.0 * voxel), gz = (s - up) / (2.0 * voxel);
            // Sun from the north-west, 45 degrees up.
            double dot = (0.5 * gx + 0.5 * gz + 0.7071) / Math.sqrt(1 + gx * gx + gz * gz);
            double light = 0.45 + 0.65 * Math.max(0, dot);
            int rgb = colour[z * n + x], lit = 0;
            for (int c = 16; c >= 0; c -= 8) lit |= Math.min(255, srgb(Math.min(1, linear(rgb >> c & 255) * light * light * 1.4))) << c;
            return lit;
        }

        BufferedImage above() {
            BufferedImage image = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
            for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) image.setRGB(x, z, lit(x, z));
            return image;
        }

        /** Looking north and 35 degrees down, without perspective. */
        BufferedImage slanted() {
            int low = Arrays.stream(height).min().orElse(0), high = Arrays.stream(height).max().orElse(0);
            double sin = Math.sin(Math.toRadians(35)), cos = Math.cos(Math.toRadians(35));
            int tall = (int) (n * sin + (high - low) * cos / voxel) + 2;
            BufferedImage image = new BufferedImage(n, tall, BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < n; x++) {
                for (int y = 0; y < tall; y++) image.setRGB(x, y, 0xA8C4E0);
                int drawn = tall;
                for (int z = n - 1; z >= 0 && drawn > 0; z--) {
                    int y = (int) ((high - low) * cos / voxel + z * sin - (height[z * n + x] - low) * cos / voxel);
                    if (y >= drawn) continue;
                    // The near edge of the ground is where the drawing ends, not a wall.
                    if (z == n - 1) { drawn = Math.max(0, y); continue; }
                    int rgb = lit(x, z);
                    for (int k = Math.max(0, y); k < drawn; k++) image.setRGB(x, k, rgb);
                    drawn = Math.max(0, y);
                }
            }
            return image;
        }
    }

    private int colour(BlockState state, Biome biome) {
        int[] mean = textures.computeIfAbsent(state, this::texture);
        int tint = 0xFFFFFF;
        if (state.is(Blocks.GRASS_BLOCK)) tint = biome.getGrassColor(0, 0);
        else if (state.is(Blocks.SPRUCE_LEAVES)) tint = 0x619961;
        else if (state.is(Blocks.BIRCH_LEAVES)) tint = 0x80A755;
        else if (state.getBlock() instanceof LeavesBlock) tint = biome.getFoliageColor();
        else if (state.is(Blocks.WATER)) return biome.getWaterColor();
        return mean[0] * (tint >> 16 & 255) / 255 << 16 | mean[1] * (tint >> 8 & 255) / 255 << 8 | mean[2] * (tint & 255) / 255;
    }

    /** Mean of a block's top texture in linear light. */
    private int[] texture(BlockState state) {
        String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (name.equals("snow_block")) name = "snow";
        if (name.equals("smooth_sandstone")) name = "sandstone_top";
        for (String tried : new String[] {name + "_top", name}) {
            try {
                var entry = jar.getEntry("assets/minecraft/textures/block/" + tried + ".png");
                if (entry == null) continue;
                BufferedImage image;
                synchronized (jar) { try (InputStream in = jar.getInputStream(entry)) { image = ImageIO.read(in); } }
                double[] sum = new double[3];
                double weight = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int[] rgba = image.getColorModel().getComponents(image.getRaster().getDataElements(x, y, null), null, 0);
                    int argb = image.getRGB(x, y);
                    // Java brightens grey PNGs when it converts them; read their samples as they are.
                    if (rgba.length <= 2) argb = (rgba.length == 2 ? rgba[1] : 255) << 24 | rgba[0] * 0x10101;
                    double alpha = (argb >>> 24) / 255.0;
                    weight += alpha;
                    for (int c = 0; c < 3; c++) sum[c] += alpha * linear(argb >> 16 - 8 * c & 255);
                }
                return new int[] {srgb(sum[0] / weight), srgb(sum[1] / weight), srgb(sum[2] / weight)};
            } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        }
        return new int[] {255, 0, 255};
    }

    private int[] map(String name) throws java.io.IOException {
        try (InputStream in = jar.getInputStream(jar.getEntry("assets/minecraft/textures/colormap/" + name + ".png"))) {
            BufferedImage image = ImageIO.read(in);
            return image.getRGB(0, 0, 256, 256, null, 0, 256);
        }
    }

    private static double linear(int v) { double s = v / 255.0; return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); }
    private static int srgb(double v) { return (int) Math.round(255 * (v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055)); }
}
