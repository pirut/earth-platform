package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.registries.BuiltInRegistries;

/**
 * Opt-in: writes the ground and surface of real coasts as plain arrays, for pictures and measurements. It downloads
 * Earth data, so no test runs it. {@code java ... ShoreSurvey <folder> <size> <v1|v2> <level,level...> <name,lat,lon>...}
 * writes {@code <folder>/raw/<name>-<pin>-<level>.bin} for each place, level and pin, and prints the seconds each took.
 * {@code -Dshore.threads=1} gives seconds that compare; {@code -Dshore.repeat=3} makes each world that often.
 */
final class ShoreSurvey {
    private ShoreSurvey() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectories(root.resolve("raw"));
        int size = Integer.parseInt(args[1]);
        Field cache = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        cache.setAccessible(true);
        cache.set(null, root.resolve("cache"));
        EarthShorelineTest.bootRegistries();
        for (int again = 0; again < Integer.getInteger("shore.repeat", 1); again++) for (String pin : args[2].split(",")) {
            Path world = Files.createTempDirectory("shore-survey");
            CubicSettings.pinEarth(world, EarthSettings.at(EarthSettings.DEFAULT_LATITUDE, EarthSettings.DEFAULT_LONGITUDE), "");
            EarthGenerator earth = (EarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
            if (pin.equals("v2")) earth.enableShoreV2(); else earth.enableShoreV1();
            for (int k = 4; k < args.length; k++) for (String level : args[3].split(",")) {
                String[] place = args[k].split(",");
                write(earth, root.resolve("raw").resolve(place[0] + "-" + pin + "-" + level + ".bin"),
                        Double.parseDouble(place[1]), Double.parseDouble(place[2]), size, Integer.parseInt(level), place[0] + " " + pin);
            }
        }
        System.exit(0);
    }

    /** One square, {@code size} blocks across, sampled as cubes (level 0) or a far level sample it. */
    private static void write(EarthGenerator earth, Path out, double lat, double lon, int size, int level, String name) throws Exception {
        int[] centre = earth.block(lat, lon);
        int v = 1 << level, half = v >> 1, n = size / v, w = n + 2;
        int x0 = Math.floorDiv(centre[0] - size / 2, 256) * 256, z0 = Math.floorDiv(centre[1] - size / 2, 256) * 256;
        int[] height = new int[w * w], water = new int[w * w];
        long start = System.nanoTime();
        rows(w, j -> {
            int[] at = new int[2];
            for (int i = 0; i < w; i++) {
                earth.farGround(level, x0 + (i - 1) * v + half, z0 + (j - 1) * v + half, at);
                height[j * w + i] = at[0];
                water[j * w + i] = at[1];
            }
        });
        long middle = System.nanoTime();
        String[] top = new String[n * n], biome = new String[n * n];
        int[] cover = new int[n * n];
        rows(n, j -> {
            for (int i = 0; i < n; i++) {
                int k = (j + 1) * w + i + 1, x = x0 + i * v + half, z = z0 + j * v + half;
                int slope = (Math.abs(height[k + 1] - height[k - 1]) + Math.abs(height[k + w] - height[k - w])) / v;
                SurfaceGenerator.Surface s = level == 0 ? earth.surface(x, z, height[k], water[k], slope) : earth.farSurface(level, x, z, height[k], water[k], slope);
                top[j * n + i] = BuiltInRegistries.BLOCK.getKey(s.top().getBlock()).getPath();
                biome[j * n + i] = s.biome().unwrapKey().orElseThrow().location().getPath();
                cover[j * n + i] = earth.cover(x, z, v);
            }
        });
        long end = System.nanoTime();
        List<String> tops = new ArrayList<>(new TreeSet<>(List.of(top))), biomes = new ArrayList<>(new TreeSet<>(List.of(biome)));
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out)))) {
            o.writeInt(n); o.writeInt(x0); o.writeInt(z0);
            o.writeDouble(earth.metresPerBlock(x0 + size / 2.0, z0 + size / 2.0) * v);
            o.writeUTF(String.join(",", tops)); o.writeUTF(String.join(",", biomes));
            for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
                int k = (j + 1) * w + i + 1;
                o.writeShort(height[k]); o.writeShort(Math.max(-30000, water[k]));
                o.writeByte(tops.indexOf(top[j * n + i])); o.writeByte(biomes.indexOf(biome[j * n + i])); o.writeByte(cover[j * n + i]);
            }
        }
        System.out.printf("SHORE %s level %d ground %.1fs surface %.1fs%n", name, level, (middle - start) / 1e9, (end - middle) / 1e9);
    }

    private interface Row { void run(int j); }

    /** Runs rows on a pool, asking again for data that has not arrived. */
    private static void rows(int n, Row row) throws Exception {
        List<Future<?>> parts = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(Integer.getInteger("shore.threads", 6))) {
            for (int from = 0; from < n; from += 16) {
                int first = from;
                parts.add(pool.submit(() -> {
                    for (int j = first; j < Math.min(n, first + 16); j++) for (int tries = 0; ; tries++) {
                        try { row.run(j); break; }
                        catch (RuntimeException missing) {
                            if (tries > 60 || !String.valueOf(missing).contains("MissingTerrain")) throw missing;
                            Thread.sleep(3000);
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> part : parts) part.get();
        }
    }
}
