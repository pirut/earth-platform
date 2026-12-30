package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.BuildingHeightMap;
import io.earthplatform.geography.globe.BuildingHeightSource;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.Downloads;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Measures the far skyline against mapped buildings, with real data and flat ground. Set {@code EARTH_SKYLINE_BENCH} to a
 * cache folder and {@code EARTH_SKYLINE_OUT} to a folder for the drawings; {@code EARTH_SKYLINE_ONLINE=1} fills the cache.
 *
 * <p>{@link CitySkyline}'s numbers were chosen on the first three cities; the others only check them.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_SKYLINE_BENCH", matches = ".+")
class CitySkylineBench {
    private record Place(String name, double latitude, double longitude) {}
    private static final List<Place> PLACES = List.of(
            new Place("NewYork", 40.7549, -73.9840), new Place("London", 51.5130, -0.0900), new Place("Edam", 52.5140, 5.0500),
            new Place("Chicago", 41.8820, -87.6320), new Place("Frankfurt", 50.1120, 8.6720), new Place("Singapore", 1.2840, 103.8510),
            new Place("Sydney", -33.8660, 151.2080), new Place("Delft", 52.0110, 4.3590), new Place("Toronto", 43.6490, -79.3810),
            new Place("JerseyCity", 40.7180, -74.0400), new Place("LowerManhattan", 40.7080, -74.0110));
    /** The side of a city's square in blocks, of one of its samples, and in samples. */
    private static final int SIDE = 4096, STEP = 4, SAMPLES = SIDE / STEP;
    /** Where each level is looked at from: the first three are the distances asked about, the rest where levels 7 and 8 lie. */
    private static final double[] DISTANCE = {3000, 6000, 12000, 24000, 48000};
    private static final double UNMEASURED = 8;

    private static final Path ROOT = Path.of(System.getenv().getOrDefault("EARTH_SKYLINE_BENCH", "."));
    private static final Path OUT = Path.of(System.getenv().getOrDefault("EARTH_SKYLINE_OUT", "."));
    private static final boolean ONLINE = "1".equals(System.getenv("EARTH_SKYLINE_ONLINE"));

    @BeforeAll static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    /** Flat ground, real land cover and real heights. */
    private static final class Ground implements AutoCloseable {
        final EarthShorelineTest.SyntheticWorld flat = new EarthShorelineTest.SyntheticWorld((x, z) -> 20, (x, z) -> WorldCoverSource.GRASSLAND);
        final WorldCoverSource cover = new WorldCoverSource(WorldCoverSource.AWS_WORLDCOVER, ROOT.resolve(WorldCoverSource.DATASET_ID),
                ONLINE, 128, 8, Duration.ofSeconds(60));
        final BuildingHeightMap heights = new BuildingHeightMap(BuildingHeightSource.wsf3d(ROOT, ONLINE), 128);
        Ground() throws Exception {}
        CityEarthGenerator city(Place place, BuildingHeightMap map) {
            return new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place.latitude, place.longitude), flat.tiles, cover,
                    null, null, null, null, ROOT.resolve("city-" + place.name), ONLINE, CityEarthGenerator.Style.STREETS_V4, map);
        }
        @Override public void close() throws Exception {
            heights.close();
            cover.close();
            flat.close();
        }
    }

    private interface Work<T> { T run() throws Exception; }
    private static <T> T patiently(Work<T> work) throws Exception {
        for (long end = System.nanoTime() + 600_000_000_000L; ; Thread.sleep(20)) {
            try { return work.run(); }
            catch (MissingTerrainException missing) { if (System.nanoTime() > end) throw missing; }
        }
    }

    /** How far cells of the far terrain are raised, column by column as the game makes them. */
    private static final class Skyline {
        final CityEarthGenerator city;
        final CityHeightSource heights;
        final Map<Long, int[]> columns = new HashMap<>();
        Skyline(CityEarthGenerator city, BuildingHeightMap map) {
            this.city = city;
            heights = map == null ? CityHeightSource.INFERRED : new CitySkyline(city.grid(), map, () -> false);
        }
        int lift(int level, int x, int z) throws Exception {
            int width = 16 << level, cx = Math.floorDiv(x, width), cz = Math.floorDiv(z, width);
            int[] column = columns.get(Far.key(level, cx, cz));
            if (column == null) columns.put(Far.key(level, cx, cz), column = patiently(() -> make(level, cx, cz)));
            return column[(Math.floorMod(z, width) >> level) * 16 + (Math.floorMod(x, width) >> level)];
        }
        private int[] make(int level, int cx, int cz) {
            CityHorizon horizon = new CityHorizon(city, level, cx, cz, heights).real();
            int v = 1 << level, half = v / 2;
            int[] out = new int[256], sample = new int[2];
            for (int i = 0; i < 256; i++) {
                sample[0] = 0;
                sample[1] = EarthGenerator.DRY;
                horizon.raise((cx * 16 + i % 16) * v + half, (cz * 16 + i / 16) * v + half, sample);
                out[i] = sample[0];
            }
            if (horizon.provisional()) throw new MissingTerrainException("Heights are on their way");
            return out;
        }
    }

    /** A finished far column with its heights in it. */
    private static FarColumn finished(CityEarthGenerator city, int level, int cx, int cz) throws Exception {
        return patiently(() -> {
            FarColumn out = new FarColumn();
            city.farColumn(level, cx, cz, out);
            if (out.provisional) throw new MissingTerrainException("Heights are on their way");
            return out;
        });
    }

    /** The mapped buildings of a square, every fourth block: height, or -1 where none stands. */
    private static final class Truth {
        final Place place;
        final CityEarthGenerator city;
        final int x0, z0;
        final float[] height = new float[SAMPLES * SAMPLES];
        final boolean[] measured = new boolean[SAMPLES * SAMPLES];

        Truth(Ground ground, Place place) throws Exception {
            this.place = place;
            city = ground.city(place, null);
            double[] centre = city.grid().toBlock(place.latitude, place.longitude);
            x0 = ((int) centre[0] & ~1023) - SIDE / 2 + 512;
            z0 = ((int) centre[1] & ~1023) - SIDE / 2 + 512;
            Arrays.fill(height, -1);
            CitySource source = new CitySource(ROOT.resolve("city-" + place.name), city.grid(), ONLINE);
            Map<Long, CitySource.Building> buildings = new HashMap<>();
            try (var threads = Executors.newFixedThreadPool(4)) {
                List<Future<CitySource.Features>> parts = new ArrayList<>();
                for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) {
                    int x = x0 + i * 512, z = z0 + j * 512;
                    parts.add(threads.submit(() -> patiently(() -> source.query(x, z, 512))));
                }
                for (var part : parts) for (var building : part.get().buildings()) buildings.put(building.id(), building);
            }
            buildings.values().forEach(this::draw);
        }

        private void draw(CitySource.Building b) {
            // The tiles give a building without a height five metres; two storeys and a roof are likelier.
            boolean known = !(b.height() == 5 && b.base() == 0);
            float h = known ? b.height() : (float) UNMEASURED;
            for (int j = 0; j < SAMPLES; j++) {
                double z = z0 + j * STEP + STEP / 2.0;
                List<Double> crossings = new ArrayList<>();
                for (double[] p : b.rings()) for (int i = 0, k = p.length - 2; i < p.length; k = i, i += 2)
                    if (p[i + 1] > z != p[k + 1] > z) crossings.add(p[i] + (z - p[i + 1]) * (p[k] - p[i]) / (p[k + 1] - p[i + 1]));
                Collections.sort(crossings);
                for (int k = 0; k + 1 < crossings.size(); k += 2) {
                    int i = Math.max(0, (int) Math.ceil((crossings.get(k) - x0 - STEP / 2.0) / STEP));
                    for (; i < SAMPLES && x0 + i * STEP + STEP / 2.0 <= crossings.get(k + 1); i++) if (h > height[j * SAMPLES + i]) {
                        height[j * SAMPLES + i] = h;
                        measured[j * SAMPLES + i] = known;
                    }
                }
            }
        }

        double shareMeasured() {
            int built = 0, known = 0;
            for (int i = 0; i < height.length; i++) if (height[i] >= 0) {
                built++;
                if (measured[i]) known++;
            }
            return known / (double) built;
        }

        /** A skyline of one level on the truth's samples. */
        float[] sampled(Skyline skyline, int level) throws Exception {
            float[] out = new float[height.length];
            for (int j = 0; j < SAMPLES; j++) for (int i = 0; i < SAMPLES; i++) out[j * SAMPLES + i] = skyline.lift(level, x0 + i * STEP, z0 + j * STEP);
            return out;
        }

        /**
         * The outline against the sky from a distance to the nearest side, in metres at that side, averaged over each
         * voxel's width: taller things nearer hide what is behind them.
         */
        static double[] outline(float[] heights, int bin, int side, double distance) {
            double[] out = new double[SAMPLES / bin];
            for (int a = 0; a < SAMPLES; a++) {
                double best = 0;
                for (int b = 0; b < SAMPLES; b++) {
                    int at = switch (side) {
                        case 0 -> (SAMPLES - 1 - b) * SAMPLES + a;
                        case 1 -> b * SAMPLES + a;
                        case 2 -> a * SAMPLES + b;
                        default -> a * SAMPLES + SAMPLES - 1 - b;
                    };
                    best = Math.max(best, heights[at] * distance / (distance + b * STEP));
                }
                out[a / bin] += best / bin;
            }
            return out;
        }

        /** Mean error of the outline from four sides, then of single raised cells mostly over buildings with a known height. */
        double[] errors(float[] drawn, int level) {
            int bin = (1 << level) / STEP;
            double outline = 0, cell = 0;
            int bins = 0, cells = 0;
            for (int side = 0; side < 4; side++) {
                double[] real = outline(height, bin, side, DISTANCE[level - 4]), ours = outline(drawn, bin, side, DISTANCE[level - 4]);
                for (int i = 0; i < real.length; i++, bins++) outline += Math.abs(real[i] - ours[i]);
            }
            for (int j = 0; j < SAMPLES; j += bin) for (int i = 0; i < SAMPLES; i += bin) {
                float lift = drawn[j * SAMPLES + i];
                double sum = 0;
                int built = 0, known = 0;
                for (int b = 0; b < bin; b++) for (int a = 0; a < bin; a++) {
                    int at = (j + b) * SAMPLES + i + a;
                    if (height[at] < 0) continue;
                    built++;
                    sum += height[at];
                    if (measured[at]) known++;
                }
                if (lift == 0 || built < bin * bin * 0.1 || known < built * 0.5) continue;
                cell += Math.abs(lift - sum / built);
                cells++;
            }
            return new double[] {outline / bins, cells == 0 ? Double.NaN : cell / cells};
        }
    }

    @Test void outlinesAgainstMappedBuildings() throws Exception {
        try (Ground ground = new Ground()) {
            System.out.println("| City | Known heights | " + String.join(" | ", "3 km, L4", "6 km, L5", "12 km, L6", "24 km, L7", "48 km, L8") + " |  (outline before > after; cell before > after, metres)");
            for (Place place : PLACES) {
                Truth truth = new Truth(ground, place);
                Skyline before = new Skyline(truth.city, null), after = new Skyline(truth.city, ground.heights);
                StringBuilder row = new StringBuilder(String.format("| %s | %.0f%% |", place.name, truth.shareMeasured() * 100));
                for (int level = 4; level <= 8; level++) {
                    double[] a = truth.errors(truth.sampled(before, level), level), b = truth.errors(truth.sampled(after, level), level);
                    row.append(String.format(" %.1f > %.1f; %.1f > %.1f |", a[0], b[0], a[1], b[1]));
                }
                System.out.println(row);
            }
        }
    }

    /** Roofs over flat ground in a finished far column, by cell; 0 for bare ground. */
    private static double[] roofs(FarColumn column, int level, double ground) {
        var sections = column.packet != null && column.sections.isEmpty()
                ? column.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()) : column.sections;
        double[] out = new double[256];
        for (int i = 0; i < 256; i++) {
            int top = -1;
            for (int s = sections.size() - 1; s >= 0 && top < 0; s--) {
                LevelChunkSection section = sections.get(s);
                if (section != null) for (int y = 15; y >= 0 && top < 0; y--) if (!section.getBlockState(i & 15, y, i >> 4).isAir()) top = s * 16 + y;
            }
            double height = (column.bottom * 16 + top + 1) * (double) (1 << level) - column.drops[i] / (double) Far.DROP_UNIT - ground;
            out[i] = height < 2.5 ? 0 : height;
        }
        return out;
    }

    /** Where mapped buildings (level 3) give way to the skyline (level 4): the same square made both ways. */
    @Test void theSeamWithTheNearCity() throws Exception {
        try (Ground ground = new Ground()) {
            System.out.println("| City | | Mean over the square | Mean of roofs | 99th percentile | Highest roof |");
            for (Place place : PLACES) {
                CityEarthGenerator after = ground.city(place, ground.heights), before = ground.city(place, null);
                double[] centre = after.grid().toBlock(place.latitude, place.longitude);
                int side = 2048, x0 = ((int) centre[0] & ~1023) - 512, z0 = ((int) centre[1] & ~1023) - 512;
                double flat = after.surfaceY((int) centre[0], (int) centre[1]);
                for (int which = 0; which < 3; which++) {
                    int level = which == 0 ? 3 : 4, width = 16 << level;
                    CityEarthGenerator city = which == 1 ? before : after;
                    List<Double> all = new ArrayList<>();
                    for (int z = z0; z < z0 + side; z += width) for (int x = x0; x < x0 + side; x += width) {
                        int cx = Math.floorDiv(x, width), cz = Math.floorDiv(z, width);
                        FarColumn made = finished(city, level, cx, cz);
                        for (double roof : roofs(made, level, flat)) all.add(roof);
                    }
                    Collections.sort(all);
                    System.out.printf("| %s | %s | %.1f | %.1f | %.0f | %.0f |%n", place.name, which == 0 ? "near city, level 3" : which == 1 ? "level 4 before" : "level 4 after",
                            all.stream().mapToDouble(d -> d).average().orElse(0), all.stream().mapToDouble(d -> d).filter(d -> d > 0).average().orElse(0), all.get(all.size() * 99 / 100), all.getLast());
                }
            }
        }
    }

    /**
     * From level 4 the far ground is read from the elevation tiles as they are, which outside the best surveyed countries
     * have roofs in them, and the skyline goes on top. How far that lifts it, on the elevation a new world reads: against
     * the bare ground the near city stands on, over built-up land.
     */
    @Test void theGroundUnderTheRoofs() throws Exception {
        var folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        folder.setAccessible(true);
        folder.set(null, ROOT);
        if (!ONLINE) System.setProperty("earthplatform.earth.offline", "true");
        var tiles = CubicSettings.tiles();
        var cover = CubicSettings.cover();
        var bare = new BareEarth(tiles, cover, ROOT.resolve("bench-bare-earth"));
        try (BuildingHeightMap heights = new BuildingHeightMap(BuildingHeightSource.wsf3d(ROOT, ONLINE), 128)) {
            for (Place place : List.of(new Place("Tokyo, Marunouchi", 35.6812, 139.7640), new Place("Tokyo, Shinjuku", 35.6900, 139.6950),
                    new Place("Paris", 48.8700, 2.3320), new Place("Paris, La Defense", 48.8910, 2.2410), new Place("Edam", 52.5140, 5.0500),
                    new Place("Sao Paulo", -23.5614, -46.6560))) {
                CityEarthGenerator city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place.latitude, place.longitude), tiles, cover,
                        null, null, null, bare, ROOT.resolve("city-" + place.name.replaceAll("[^A-Za-z]", "")), ONLINE, CityEarthGenerator.Style.STREETS_V4, heights);
                Skyline skyline = new Skyline(city, heights);
                double[] centre = city.grid().toBlock(place.latitude, place.longitude);
                int side = 4096, x0 = ((int) centre[0] & ~1023) - side / 2 + 512, z0 = ((int) centre[1] & ~1023) - side / 2 + 512;
                int[] near = new int[2], far = new int[2];
                for (int level = 4; level <= 6; level++) {
                    int v = 1 << level, l = level;
                    List<Double> under = new ArrayList<>(), over = new ArrayList<>();
                    for (int z = z0; z < z0 + side; z += 16 * v) for (int x = x0; x < x0 + side; x += 16 * v) {
                        int west = x, north = z;
                        double[] tops = roofs(finished(city, level, Math.floorDiv(x, 16 * v), Math.floorDiv(z, 16 * v)), level, 0);
                        for (int i = 0; i < 256; i++) {
                            int atX = west + i % 16 * v + v / 2, atZ = north + i / 16 * v + v / 2, lift = skyline.lift(level, atX, atZ);
                            if (lift <= 0) continue;
                            patiently(() -> { city.farGround(l, atX, atZ, far); city.farGround(3, atX, atZ, near); return 0; });
                            if (far[1] != EarthGenerator.DRY || near[1] != EarthGenerator.DRY) continue;
                            under.add((double) far[0] - near[0]);
                            over.add(tops[i] - 1 - near[0] - lift);
                        }
                    }
                    Collections.sort(under);
                    int n = under.size();
                    long voxelsOff = under.stream().filter(d -> Math.abs(d) > v).count();
                    System.out.printf("| %s | %d | %.1f | %.0f to %.0f | %.1f%% | %.1f |%n", place.name, level, under.stream().mapToDouble(d -> d).average().orElse(0),
                            under.get(n / 10), under.get(n * 9 / 10), 100.0 * voxelsOff / n, over.stream().mapToDouble(d -> d).average().orElse(0));
                }
                // The step where mapped buildings give way: roofs over the bare ground, on the middle two kilometres.
                for (int level = 3; level <= 4; level++) {
                    int v = 1 << level;
                    List<Double> all = new ArrayList<>();
                    for (int z = z0 + 1024; z < z0 + 3072; z += 16 * v) for (int x = x0 + 1024; x < x0 + 3072; x += 16 * v) {
                        double[] tops = roofs(finished(city, level, Math.floorDiv(x, 16 * v), Math.floorDiv(z, 16 * v)), level, 0);
                        for (int i = 0; i < 256; i++) {
                            int atX = x + i % 16 * v + v / 2, atZ = z + i / 16 * v + v / 2;
                            patiently(() -> { city.farGround(3, atX, atZ, near); return 0; });
                            if (near[1] == EarthGenerator.DRY && tops[i] - 1 - near[0] >= 2.5) all.add(tops[i] - 1 - near[0]);
                        }
                    }
                    Collections.sort(all);
                    System.out.printf("| %s | roofs over bare ground, level %d | mean %.1f | median %.1f | 99th %.0f |%n", place.name, level,
                            all.stream().mapToDouble(d -> d).average().orElse(0), all.get(all.size() / 2), all.get(all.size() * 99 / 100));
                }
            }
        } finally { folder.set(null, null); }
    }

    @Test void timeOfAFarColumn() throws Exception {
        try (Ground ground = new Ground()) {
            Place place = PLACES.getFirst();
            CityEarthGenerator before = ground.city(place, null), after = ground.city(place, ground.heights);
            double[] centre = after.grid().toBlock(place.latitude, place.longitude);
            for (int level = 4; level <= 8; level++) {
                int width = 16 << level, reach = level <= 5 ? 3 : 1, cx = Math.floorDiv((int) centre[0], width), cz = Math.floorDiv((int) centre[1], width);
                double[][] times = new double[2][];
                for (int which = 0; which < 2; which++) {
                    CityEarthGenerator city = which == 0 ? before : after;
                    int l = level;
                    List<Double> passes = new ArrayList<>();
                    for (int pass = 0; pass < 25; pass++) {
                        long began = System.nanoTime();
                        int made = 0;
                        for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++, made++) {
                            int x = cx + i, z = cz + j;
                            if (pass == 0) finished(city, l, x, z);
                            else city.farColumnCompact(l, x, z, new FarColumn());
                        }
                        if (pass >= 10) passes.add((System.nanoTime() - began) / 1e6 / made);
                    }
                    Collections.sort(passes);
                    times[which] = new double[] {passes.get(passes.size() / 2), passes.getFirst()};
                }
                System.out.printf("level %d: %.2f ms a column before, %.2f after (best %.2f, %.2f)%n", level, times[0][0], times[1][0], times[0][1], times[1][1]);
            }
        }
    }

    private static boolean provisional(CityEarthGenerator city, CityHeightSource heights, int level, int cx, int cz) {
        CityHorizon horizon = new CityHorizon(city, level, cx, cz, heights).real();
        int v = 1 << level;
        for (int i = 0; i < 256; i++) horizon.raise((cx * 16 + i % 16) * v + v / 2, (cz * 16 + i / 16) * v + v / 2, new int[] {0, EarthGenerator.DRY});
        return horizon.provisional();
    }

    /** Everything the far terrain round a place asks DLR for, from an empty cache. Land cover comes from the bench's cache. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_SKYLINE_ONLINE", matches = "1")
    void aFirstVisit() throws Exception {
        Path cache = Files.createTempDirectory(OUT, "first-visit");
        try (Ground ground = new Ground(); BuildingHeightMap map = new BuildingHeightMap(BuildingHeightSource.wsf3d(cache, true), 128)) {
            Place place = PLACES.getFirst();
            CityEarthGenerator city = ground.city(place, null);
            CityHeightSource heights = new CitySkyline(city.grid(), map, () -> false);
            double[] centre = city.grid().toBlock(place.latitude, place.longitude);
            Map<String, long[]> earlier = Downloads.totals();
            long began = System.nanoTime();
            for (int level = 4; level <= 8; level++) {
                int width = 16 << level, cx = Math.floorDiv((int) centre[0], width), cz = Math.floorDiv((int) centre[1], width), reach = 22, l = level;
                List<int[]> waiting = new ArrayList<>();
                for (int j = -reach; j <= reach; j++) for (int i = -reach; i <= reach; i++) {
                    int x = cx + i, z = cz + j;
                    if (!Far.inReach(Far.key(l, x, z), (int) centre[0], (int) centre[1])) continue;
                    if (patiently(() -> provisional(city, heights, l, x, z))) waiting.add(new int[] {x, z});
                }
                int first = waiting.size();
                for (; !waiting.isEmpty(); Thread.sleep(50)) waiting.removeIf(at -> heights.ready(l, at[0], at[1]));
                System.out.printf("level %d: %d columns came provisional first%n", level, first);
                System.out.printf("level %d ready after %.0f s: %s, %s%n", level, (System.nanoTime() - began) / 1e9, map.stats(), Downloads.since(earlier));
            }
        }
    }

    @Test void drawings() throws Exception {
        try (Ground ground = new Ground()) {
            List<Truth> newYork = new ArrayList<>();
            for (Place place : List.of(PLACES.get(0), PLACES.get(9), PLACES.get(10))) newYork.add(new Truth(ground, place));
            draw(ground, new Place("Harbour", 40.677, -74.027), 10, 62, "skyline-new-york-harbour.png",
                    "New York harbour (40.677, -74.027) looking north", "Mapped buildings, loaded only for Midtown, Lower Manhattan and Jersey City", newYork);
            draw(ground, new Place("Heads", -33.83, 151.29), 243, 50, "skyline-sydney-heads.png",
                    "Sydney Heads (-33.83, 151.29) looking to the city", "Mapped buildings, loaded only for the centre", List.of(new Truth(ground, PLACES.get(6))));
        }
    }

    private static final double NEAREST = 2800, FARTHEST = 30000, EYE = 150;

    private static int levelAt(double distance) { return distance < 5600 ? 4 : distance < 11200 ? 5 : distance < 22400 ? 6 : 7; }

    private static void draw(Ground ground, Place eye, double bearing, double degrees, String file, String title, String mapped, List<Truth> truths) throws Exception {
        int width = 1600, height = 300, band = 26;
        CityEarthGenerator city = ground.city(eye, null);
        double[] at = city.grid().toBlock(eye.latitude, eye.longitude);
        Skyline before = new Skyline(city, null), after = new Skyline(city, ground.heights);
        BufferedImage image = new BufferedImage(width, 3 * (height + band) + band, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        g.drawString(title + ". Offline drawing, not a screenshot: flat ground, eye " + (int) EYE + " m up, the nearest 2.8 km left out, heights stretched two times.", 8, 18);
        double focal = width / 2.0 / Math.tan(Math.toRadians(degrees / 2));
        for (int row = 0; row < 3; row++) {
            int top = band + row * (height + band);
            g.setColor(Color.WHITE);
            g.drawString(row == 0 ? "Before (and horizon-v3)" : row == 1 ? "After" : mapped, 8, top + 18);
            for (int px = 0; px < width; px++) {
                double angle = Math.toRadians(bearing) + Math.atan((px - width / 2.0) / focal), stretch = Math.cos(angle - Math.toRadians(bearing));
                int filled = height, horizon = (int) (height * 0.72);
                int[] pixels = new int[height];
                for (int y = 0; y < height; y++) pixels[y] = mix(0x7FA8D8, 0xD5E3F0, Math.min(1, y / (double) horizon));
                for (double d = NEAREST; d < FARTHEST && filled > 0; d += Math.max(4, d / 800)) {
                    int x = (int) Math.floor(at[0] + Math.sin(angle) * d), z = (int) Math.floor(at[1] - Math.cos(angle) * d), level = levelAt(d);
                    double lift = row == 2 ? mappedLift(truths, city, x, z) : (row == 0 ? before : after).lift(level, x, z);
                    int y = (int) Math.round(horizon - 2 * (lift - EYE) / (d * stretch) * focal);
                    if (y >= filled) continue;
                    int colour = lift > 0 ? mix(0x5D5A58, 0xA9A39B, noise(x >> 5, z >> 5)) : cover(ground, city, x, z, level) == WorldCoverSource.WATER ? 0x3E6A8C : 0x6F8A55;
                    colour = mix(colour, 0xC9D8E6, Math.min(0.75, d / 32000));
                    for (y = Math.max(0, y); filled > y; ) pixels[--filled] = colour;
                }
                for (int y = 0; y < height; y++) image.setRGB(px, top + band + y, pixels[y]);
            }
        }
        g.dispose();
        Files.createDirectories(OUT);
        javax.imageio.ImageIO.write(image, "png", OUT.resolve(file).toFile());
        System.out.println("Drew " + OUT.resolve(file));
    }

    private static int cover(Ground ground, CityEarthGenerator city, int x, int z, int level) {
        var place = city.grid().tryGeographic(x + 0.5, z + 0.5);
        return ground.cover.code(place.latitude(), place.longitude(), Math.min(level - 3, WorldCoverSource.MAX_OVERVIEW));
    }

    private static double mappedLift(List<Truth> truths, CityEarthGenerator city, int x, int z) {
        var place = city.grid().tryGeographic(x + 0.5, z + 0.5);
        double best = 0;
        for (Truth truth : truths) {
            double[] at = truth.city.grid().toBlock(place.latitude(), place.longitude());
            int i = Math.floorDiv((int) at[0] - truth.x0, STEP), j = Math.floorDiv((int) at[1] - truth.z0, STEP);
            if (i >= 0 && j >= 0 && i < SAMPLES && j < SAMPLES) best = Math.max(best, truth.height[j * SAMPLES + i]);
        }
        return best;
    }

    private static double noise(int x, int z) {
        long h = (x * 0x9E3779B97F4A7C15L ^ z * 0xBF58476D1CE4E5B9L) * 0x94D049BB133111EBL;
        return (h >>> 40 & 1023) / 1023.0;
    }

    private static int mix(int a, int b, double t) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) out |= (int) Math.round((a >> shift & 255) * (1 - t) + (b >> shift & 255) * t) << shift;
        return out;
    }
}
