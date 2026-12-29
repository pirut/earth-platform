package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.GlobalElevation;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Answer;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Water;
import io.earthplatform.minecraft.cubic.earth.LakeLevels.Why;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import net.minecraft.util.Mth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Today's lake surfaces beside {@link LakeLevels}' at real places, from the world's own height
 * tiles and land cover: how far the surface ranges and steps, and how it meets its banks.
 *
 * <p>Off unless asked for: {@code EARTH_LAKE_SURVEY=<cache dir> EARTH_LAKE_OUT=<dir>
 * ./gradlew test --tests '*LakeLevelsSurvey'}, with optional {@code EARTH_LAKE_PLACES} (places by
 * name, comma separated) and {@code EARTH_LAKE_SIZE} (blocks square, default 768). It downloads
 * what the cache lacks, a few requests at a time.
 */
class LakeLevelsSurvey {
    private record Place(String name, double latitude, double longitude) {}

    /** The two reported places, a big lake, and five small ones in five countries, picked before any was measured. */
    private static final List<Place> PLACES = List.of(
            new Place("inkerman", 44.6042, 33.6107), new Place("merimbula", -36.895, 149.885), new Place("lohjanjarvi", 60.2100, 23.9300),
            new Place("grasmere", 54.4500, -3.0190), new Place("walden", 42.4390, -71.3420), new Place("bled", 46.3636, 14.0938),
            new Place("shirakaba", 36.1030, 138.2360), new Place("guatavita", 4.9774, -73.7750));

    private static final int SEA = EarthGenerator.SEA, DRY = SurfaceGenerator.DRY;

    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_LAKE_SURVEY", matches = ".+")
    void compare() throws Exception {
        Path out = Path.of(System.getenv("EARTH_LAKE_OUT"));
        Files.createDirectories(out);
        int size = Integer.parseInt(System.getenv().getOrDefault("EARTH_LAKE_SIZE", "768"));
        String only = System.getenv().getOrDefault("EARTH_LAKE_PLACES", "");
        System.setProperty("earthplatform.earth.transfers", "few");
        Field cache = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        cache.setAccessible(true);
        Object before = cache.get(null);
        cache.set(null, Path.of(System.getenv("EARTH_LAKE_SURVEY")).toAbsolutePath());
        try {
            if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
            StringBuilder report = new StringBuilder();
            for (Place place : PLACES) {
                if (!only.isEmpty() && !List.of(only.split(",")).contains(place.name)) continue;
                for (boolean home : new boolean[] {false, true}) {
                    String text = survey(place, home, size, out);
                    System.out.print(text);
                    report.append(text);
                }
            }
            Files.writeString(out.resolve("survey-" + (only.isEmpty() ? "all" : only.replace(',', '-')) + ".txt"), report);
        } finally { cache.set(null, before); }
    }

    /**
     * One place in the world players start with, or in one whose home is the place itself. The two
     * lay their blocks, and with them today's water samples, differently over the same lake.
     */
    private static String survey(Place place, boolean home, int size, Path out) throws Exception {
        Path world = Files.createTempDirectory("lake-levels-");
        // The pins of a world made now.
        Properties pins = new Properties();
        Method fresh = CubicSettings.class.getDeclaredMethod("earth", Properties.class, EarthSettings.class, String.class);
        fresh.setAccessible(true);
        fresh.invoke(null, pins, home ? new EarthSettings(place.latitude, place.longitude, 1, EarthSettings.defaults().projection()) : EarthSettings.defaults(), "");
        pins.remove("earth.cities");
        try (var writer = Files.newBufferedWriter(world.resolve("generator.properties"))) { pins.store(writer, null); }
        EarthGenerator generator = (EarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
        try {
            Method zoom = EarthGenerator.class.getDeclaredMethod("zoom", int.class);
            Method elevation = EarthGenerator.class.getDeclaredMethod("elevation", int.class, int.class);
            zoom.setAccessible(true);
            elevation.setAccessible(true);
            GlobalElevation dem = (GlobalElevation) elevation.invoke(generator, zoom.invoke(generator, 1), 1);
            AtomicLong waterReads = new AtomicLong(), groundReads = new AtomicLong();
            LakeLevels.WaterMap map = (x, z) -> {
                waterReads.incrementAndGet();
                if (!generator.isWorldCoverWater(x, z, 1)) return Water.NONE;
                return generator.seaWaterAt(x, z, 1) ? Water.SEA : Water.LAKE;
            };
            LakeLevels.Ground ground = (x, z) -> { groundReads.incrementAndGet(); return dem.metres(x + 0.5, z + 0.5); };

            int[] middle = generator.block(place.latitude, place.longitude);
            int x0 = middle[0] - size / 2, z0 = middle[1] - size / 2;
            int[] today = new int[size * size], bank = new int[size * size], level = new int[size * size];
            boolean[] lake = new boolean[size * size];
            Answer[] answers = new Answer[size * size];
            LakeLevels first = new LakeLevels(map, ground);
            IntStream.range(0, size).parallel().forEach(j -> {
                int[] at = new int[2];
                for (int i = 0; i < size; i++) {
                    int k = j * size + i, x = x0 + i, z = z0 + j;
                    generator.ground(x, z, at);
                    today[k] = at[1];
                    bank[k] = Mth.floor(SEA + 0.5 + dem.metres(x + 0.5, z + 0.5));
                    // Water today's rules take as land, a shadow or a stray speck, never comes to a lake's level.
                    lake[k] = at[1] != DRY && generator.isWorldCoverWater(x, z, 1);
                    if (!lake[k]) continue;
                    answers[k] = first.at(x, z);
                    level[k] = answers[k].level() ? Mth.floor(SEA + 0.5 + answers[k].surface()) : today[k];
                }
            });

            StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "%n== %s, %s, %.4f, %.4f, %d blocks square%n", place.name,
                    home ? "a world with its home there" : "the default world", place.latitude, place.longitude, size));
            Map<Why, Integer> whys = new EnumMap<>(Why.class);
            Map<Answer, Integer> bodies = new java.util.HashMap<>();
            for (int k = 0; k < lake.length; k++) if (lake[k]) { whys.merge(answers[k].why(), 1, Integer::sum); bodies.merge(answers[k], 1, Integer::sum); }
            text.append("  water columns by answer: ").append(whys).append('\n');
            bodies.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6)
                    .forEach(e -> text.append(String.format(Locale.ROOT, "    %7d columns %s%n", e.getValue(), e.getKey())));
            // The largest water joined within the window is the place's lake, whatever is said of each part of it; the rest are counted with all.
            boolean[] mine = largest(lake, size);
            Map<Answer, Integer> said = new java.util.HashMap<>();
            for (int k = 0; k < lake.length; k++) if (mine[k]) said.merge(answers[k], 1, Integer::sum);
            text.append("  main lake, columns by answer:\n");
            said.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6)
                    .forEach(e -> text.append(String.format(Locale.ROOT, "    %7d columns %s%n", e.getValue(), e.getKey())));
            text.append("  main lake, survey under it: ").append(range(bank, mine)).append('\n');
            text.append("  main lake  today: ").append(measure(today, bank, lake, mine, size)).append('\n');
            text.append("  main lake  level: ").append(measure(level, bank, lake, mine, size)).append('\n');
            text.append("  all water  today: ").append(measure(today, bank, lake, lake, size)).append('\n');
            text.append("  all water  level: ").append(measure(level, bank, lake, lake, size)).append('\n');

            // Far terrain has its own columns, from coarser tiles: the same rule today, but not the same surface.
            for (int far : new int[] {3, 4, 5, 6}) {
                int step = 1 << far;
                List<Integer> wet = new java.util.ArrayList<>();
                for (int j = 0; j < size; j += step) for (int i = 0; i < size; i += step) {
                    if (!mine[j * size + i]) continue;
                    int[] at = new int[2];
                    generator.farGround(far, x0 + i, z0 + j, at);
                    if (at[1] != DRY) wet.add(at[1]);
                }
                wet.sort(null);
                if (!wet.isEmpty()) text.append(String.format(Locale.ROOT, "  main lake  today, far level %d: y %d to %d, middle 90%% %d to %d%n", far,
                        wet.getFirst(), wet.getLast(), wet.get(wet.size() / 20), wet.get(wet.size() - 1 - wet.size() / 20)));
            }

            // Cost, with the tiles themselves already in memory.
            Answer most = said.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            int ask = -1;
            for (int k = 0; k < mine.length; k++) if (mine[k] && answers[k].equals(most)) { ask = k; break; }
            if (ask >= 0) {
                int ax = x0 + ask % size, az = z0 + ask / size;
                double coldMs = Double.MAX_VALUE;
                long water = 0, read = 0;
                LakeLevels levels = null;
                for (int run = 0; run < 5; run++) {
                    levels = new LakeLevels(map, ground);
                    waterReads.set(0);
                    groundReads.set(0);
                    long start = System.nanoTime();
                    levels.at(ax, az);
                    coldMs = Math.min(coldMs, (System.nanoTime() - start) / 1e6);
                    water = waterReads.get();
                    read = groundReads.get();
                }
                int asks = 2_000_000;
                int[] all = IntStream.range(0, mine.length).filter(k -> mine[k]).toArray();
                double sum = 0;
                for (int k : all) levels.at(x0 + k % size, z0 + k / size);
                long start = System.nanoTime();
                for (int n = 0; n < asks; n++) { int k = all[n % all.length]; sum += levels.at(x0 + k % size, z0 + k / size).metres(); }
                double warm = (System.nanoTime() - start) / (double) asks;
                text.append(String.format(Locale.ROOT, "  cost: first ask %.1f ms, %d cover and %d ground reads, %d entries kept; again %.0f ns a column%s%n",
                        coldMs, water, read, levels.cached(), warm, sum == 0.5 ? " " : ""));
            }
            picture(place, today, level, bank, lake, answers, mine, size, out.resolve(place.name + (home ? "-home" : "") + ".png"));
            return text.toString();
        } finally {
            generator.detach();
            Files.deleteIfExists(world.resolve("generator.properties"));
            Files.deleteIfExists(world);
        }
    }

    /** The most memory the caches come to hold: ponds without end, each in a tile and with an answer of its own. */
    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_LAKE_SURVEY", matches = ".+")
    void memory() {
        LakeLevels levels = new LakeLevels((x, z) -> Math.floorMod(x, 64) < 40 && Math.floorMod(z, 64) < 40 ? Water.LAKE : Water.NONE, (x, z) -> 5);
        long before = heap();
        int most = 0;
        for (int k = 0; k < 200_000; k++) {
            levels.at(k * 64 + 20, 20);
            most = Math.max(most, levels.cached());
        }
        long after = heap();
        System.out.printf(Locale.ROOT, "%n== the largest cache: %d entries, %.1f MB%n", most, (after - before) / 1e6);
        levels.shed();
    }

    private static long heap() {
        for (int k = 0; k < 3; k++) System.gc();
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private static String range(int[] height, boolean[] in) {
        int[] held = IntStream.range(0, height.length).filter(k -> in[k]).map(k -> height[k]).sorted().toArray();
        return held.length == 0 ? "none" : String.format(Locale.ROOT, "%d to %d, middle 90%% %d to %d", held[0], held[held.length - 1],
                held[held.length / 20], held[held.length - 1 - held.length / 20]);
    }

    /** The columns of the largest water joined side by side. */
    private static boolean[] largest(boolean[] lake, int size) {
        boolean[] seen = new boolean[lake.length], best = new boolean[lake.length];
        int[] queue = new int[lake.length];
        int most = 0;
        for (int start = 0; start < lake.length; start++) {
            if (!lake[start] || seen[start]) continue;
            int tail = 0;
            seen[start] = true;
            queue[tail++] = start;
            for (int head = 0; head < tail; head++) {
                int k = queue[head], i = k % size, j = k / size;
                for (int d = 0; d < 4; d++) {
                    int ni = i + (d == 0 ? 1 : d == 1 ? -1 : 0), nj = j + (d == 2 ? 1 : d == 3 ? -1 : 0), n = nj * size + ni;
                    if (ni < 0 || nj < 0 || ni >= size || nj >= size || !lake[n] || seen[n]) continue;
                    seen[n] = true;
                    queue[tail++] = n;
                }
            }
            if (tail <= most) continue;
            most = tail;
            Arrays.fill(best, false);
            for (int k = 0; k < tail; k++) best[queue[k]] = true;
        }
        return best;
    }

    /** The lowest and highest surface; steps between side by side columns; and the surveyed ground beside the water, before any rule shapes it. */
    private static String measure(int[] surface, int[] ground, boolean[] water, boolean[] in, int size) {
        long pairs = 0, steps = 0, shore = 0, over = 0, wayOver = 0;
        int[] rise = new int[4 * size * size];
        for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
            int k = j * size + i;
            if (!in[k]) continue;
            for (int d = 0; d < 4; d++) {
                int ni = i + (d == 0 ? 1 : d == 1 ? -1 : 0), nj = j + (d == 2 ? 1 : d == 3 ? -1 : 0), n = nj * size + ni;
                if (ni < 0 || nj < 0 || ni >= size || nj >= size) continue;
                if (water[n]) {
                    if (!in[n] || d == 1 || d == 3) continue;
                    pairs++;
                    if (surface[n] != surface[k]) steps++;
                } else {
                    int above = ground[n] - surface[k];
                    rise[(int) shore++] = above;
                    if (above < 0) over++;
                    if (above < -4) wayOver++;
                }
            }
        }
        if (pairs == 0) return "none";
        rise = Arrays.copyOf(rise, (int) shore);
        Arrays.sort(rise);
        int[] held = IntStream.range(0, surface.length).filter(k -> in[k]).map(k -> surface[k]).sorted().toArray();
        String banks = shore == 0 ? "no shore in the window" : String.format(Locale.ROOT,
                "bank over water 5%% %d, half %d, 95%% %d; water over its bank on %.1f%% of the shore, by over 4 on %.1f%%",
                rise[rise.length / 20], rise[rise.length / 2], rise[rise.length - 1 - rise.length / 20], 100.0 * over / shore, 100.0 * wayOver / shore);
        return String.format(Locale.ROOT, "y %d to %d, steps between %.2f%% of neighbours, %s", held[0], held[held.length - 1], 100.0 * steps / pairs, banks);
    }

    /** Before and after from above, water coloured by its height with each step drawn, over a cut through the middle of the lake. */
    private static void picture(Place place, int[] today, int[] level, int[] ground, boolean[] lake, Answer[] answers, boolean[] mine, int size, Path file) throws Exception {
        int panel = 480, gap = 20, top = 44, cut = 220, width = 2 * panel + 3 * gap;
        BufferedImage image = new BufferedImage(width, top + panel + gap + 24 + cut + gap, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE, row = size / 2, most = -1;
        int[] held = IntStream.range(0, today.length).filter(k -> mine[k]).map(k -> today[k]).sorted().toArray();
        if (held.length > 0) { low = held[held.length / 100]; high = held[held.length - 1 - held.length / 100]; }
        for (int j = 0; j < size; j++) {
            int count = 0;
            for (int i = 0; i < size; i++) if (mine[j * size + i]) count++;
            if (count > most) { most = count; row = j; }
        }
        for (int p = 0; p < 2; p++) {
            int[] surface = p == 0 ? today : level;
            int left = gap + p * (panel + gap);
            for (int py = 0; py < panel; py++) for (int px = 0; px < panel; px++) {
                int i = px * size / panel, j = py * size / panel, k = j * size + i, rgb;
                if (lake[k]) {
                    float share = high <= low ? 0.5f : Math.clamp((surface[k] - low) / (float) (high - low), 0f, 1f);
                    rgb = Color.HSBtoRGB(0.62f - 0.14f * share, 0.95f - 0.6f * share, 0.45f + 0.5f * share);
                    int e = (py + 1) * size / panel * size + i, s = j * size + (px + 1) * size / panel;
                    if (px + 1 < panel && lake[s] && surface[s] != surface[k] || py + 1 < panel && lake[e] && surface[e] != surface[k]) rgb = 0xD02020;
                } else {
                    int shade = i > 0 && j > 0 ? Math.clamp(205 + 14 * (ground[k] - ground[k - 1 - size]), 120, 245) : 205;
                    rgb = new Color(shade, shade, shade - 10).getRGB();
                }
                image.setRGB(left + px, top + py, rgb);
            }
            g.setColor(new Color(0xE08000));
            int line = top + row * panel / size;
            g.drawLine(left - 6, line, left - 1, line);
            g.drawLine(left + panel, line, left + panel + 5, line);
            g.setColor(Color.BLACK);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
            g.drawString(p == 0 ? "Today's rule" : "One level a lake (this finder)", left, 34);
        }
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        g.drawString(place.name + ": worked out from the world's own tiles, not a game screenshot. Red: the water steps. " + size + " blocks across.", gap, 14);
        int x0 = gap, y0 = top + panel + gap + 24, w = width - 2 * gap;
        int bottom = Integer.MAX_VALUE, peak = Integer.MIN_VALUE;
        for (int i = 0; i < size; i++) {
            int k = row * size + i;
            if (!lake[k]) continue;
            bottom = Math.min(bottom, Math.min(today[k], level[k]));
            peak = Math.max(peak, Math.max(today[k], level[k]));
        }
        bottom -= 6;
        peak += 14;
        g.drawString("Cut along the marked line, y " + bottom + " to " + peak + ". Brown: surveyed ground. Red: water today. Blue: this finder's.", gap, y0 - 8);
        g.setClip(x0, y0, w, cut);
        g.setColor(new Color(0xF4F4F0));
        g.fillRect(x0, y0, w, cut);
        double scale = cut / (double) (peak - bottom);
        for (int px = 0; px < w; px++) {
            int k = row * size + px * size / w;
            int floor = y0 + cut - (int) Math.round((ground[k] - bottom) * scale);
            g.setColor(new Color(0xB59A78));
            g.drawLine(x0 + px, Math.max(y0, floor), x0 + px, y0 + cut);
            if (!lake[k]) continue;
            int was = y0 + cut - (int) Math.round((today[k] - bottom) * scale), is = y0 + cut - (int) Math.round((level[k] - bottom) * scale);
            g.setColor(new Color(0xD02020));
            g.fillRect(x0 + px, was - 1, 1, 3);
            g.setColor(new Color(0x1040C0));
            g.fillRect(x0 + px, is - 1, 1, 3);
        }
        g.dispose();
        ImageIO.write(image, "png", file.toFile());
    }
}
