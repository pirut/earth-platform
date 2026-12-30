package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.MissingTerrainException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The bridges in 3 km squares of real cities, on made-up hills: whether a piece's deck depends on what was asked first, steps
 * of more than a block along decks and where streets meet them, and room below. Set {@code EARTH_DECKS_BENCH} to a cache
 * folder, {@code EARTH_STREETS_ONLINE=1} to fill it and {@code EARTH_STREETS_PLACE} to one of the places.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_DECKS_BENCH", matches = ".+")
class CityDecksBench {
    private record Place(String name, double latitude, double longitude) {}
    private static final List<Place> PLACES = List.of(new Place("Sydney", -33.8690, 151.2000), new Place("Osaka", 34.6937, 135.5023), new Place("Venice", 45.4371, 12.3326),
            new Place("Paris", 48.8530, 2.3499), new Place("Shanghai", 31.2304, 121.4737), new Place("Bangkok", 13.7563, 100.5018),
            new Place("Amsterdam", 52.3728, 4.8936), new Place("New York", 40.7060, -73.9960));
    private static final int SIDE = 3000;

    private static double[] profile(CityStreets streets, Road r) {
        var bridge = streets.bridge(r);
        double length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z());
        double[] out = new double[12];
        out[0] = bridge.width;
        for (int i = 0; i <= 10; i++) out[i + 1] = bridge.at(r, r.x() + i / 10.0 * (r.endX() - r.x()), r.z() + i / 10.0 * (r.endZ() - r.z()));
        return length < .01 ? new double[12] : out;
    }

    private interface Work<T> { T run(); }
    private static <T> T patiently(Work<T> work) throws InterruptedException {
        for (long end = System.nanoTime() + 300_000_000_000L; ; Thread.sleep(20)) {
            try { return work.run(); }
            catch (MissingTerrainException missing) { if (System.nanoTime() > end) throw missing; }
        }
    }

    @Test void bridges() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        String only = System.getenv("EARTH_STREETS_PLACE");
        for (Place place : PLACES) if (only == null || only.equals(place.name)) measure(place);
    }

    private static void measure(Place place) throws Exception {
        EarthSettings settings = EarthSettings.at(place.latitude, place.longitude);
        GlobeProjection grid = GlobeProjection.of(settings.projection(), settings.metresPerBlock());
        var source = new CitySource(Path.of(System.getenv("EARTH_DECKS_BENCH")), grid, "1".equals(System.getenv("EARTH_STREETS_ONLINE")), CityRegions::at, true);
        double[] at = grid.toBlock(place.latitude, place.longitude);
        int x0 = ((int) Math.floor(at[0]) & ~63) - SIDE / 2 / 64 * 64, z0 = ((int) Math.floor(at[1]) & ~63) - SIDE / 2 / 64 * 64, n = SIDE / 64 + 1;
        java.util.function.Supplier<CityStreets> fresh = () -> new Hills(source, x0, z0).streets;
        Set<Road> found = new LinkedHashSet<>(), streets = new LinkedHashSet<>();
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            int x = x0 + i * 64, z = z0 + j * 64;
            for (Road r : patiently(() -> source.query(x, z, 64)).roads()) if (Math.hypot(r.endX() - r.x(), r.endZ() - r.z()) >= .01) (r.bridge() ? found : streets).add(r);
        }
        List<Road> pieces = found.stream().sorted(CityPlan.ROAD_ORDER).toList();
        CityStreets shared = fresh.get();
        long tiles = System.nanoTime();
        for (Road r : pieces) patiently(() -> profile(shared, r));
        tiles = System.nanoTime() - tiles;
        Hills terrain = new Hills(source, x0, z0);
        CityStreets forwards = terrain.streets;
        Map<Road, double[]> first = new HashMap<>();
        long start = System.nanoTime(), slowest = 0;
        for (Road r : pieces) {
            long one = System.nanoTime();
            first.put(r, patiently(() -> profile(forwards, r)));
            slowest = Math.max(slowest, System.nanoTime() - one);
        }
        double cold = (System.nanoTime() - start) / 1e6;
        Set<Road> differ = new HashSet<>();
        double most = 0;
        for (int turn = 0; turn < 5; turn++) {
            List<Road> order = new ArrayList<>(pieces);
            if (turn == 0) Collections.reverse(order);
            else if (turn < 4) Collections.shuffle(order, new Random(turn));
            CityStreets other = fresh.get();
            for (Road r : order) {
                if (turn == 4) other = fresh.get();
                CityStreets asked = other;
                double[] now = patiently(() -> profile(asked, r)), was = first.get(r);
                double off = 0;
                for (int i = 0; i < now.length; i++) off = Math.max(off, Math.abs(now[i] - was[i]));
                if (off < 1e-6) continue;
                differ.add(r);
                most = Math.max(most, off);
            }
        }
        // Steps along the decks, where pieces meet, and where a street ends at one.
        List<String> where = new ArrayList<>();
        int along = 0, joints = 0, meets = 0;
        Map<List<Long>, List<double[]>> ends = new HashMap<>();
        for (Road r : pieces) {
            var bridge = forwards.bridge(r);
            double length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z()), last = Double.NaN;
            for (double s = 0; s <= length; s++) {
                double here = bridge.at(r, r.x() + s / length * (r.endX() - r.x()), r.z() + s / length * (r.endZ() - r.z()));
                if (Math.abs(here - last) > 1.001) {
                    along++;
                    where.add(String.format(Locale.ROOT, "along %.0f %.0f: %s %.1f..%.1f, %.0f of %.0f", r.x() + s / length * (r.endX() - r.x()) - x0, r.z() + s / length * (r.endZ() - r.z()) - z0, r.kind(), last, here, s, length));
                }
                last = here;
            }
            for (int e = 0; e < 2; e++) {
                double x = e == 0 ? r.x() : r.endX(), z = e == 0 ? r.z() : r.endZ();
                ends.computeIfAbsent(List.of(Math.round(x * 64), Math.round(z * 64)), k -> new ArrayList<>()).add(new double[] {bridge.at(r, x, z), CityPlan.rank(r.kind()), x, z});
            }
        }
        for (var end : ends.values()) {
            double low = end.stream().mapToDouble(e -> e[0]).min().orElseThrow(), high = end.stream().mapToDouble(e -> e[0]).max().orElseThrow();
            if (high - low > 1) {
                joints++;
                where.add(String.format(Locale.ROOT, "joint %.0f %.0f: %.1f..%.1f", end.getFirst()[2] - x0, end.getFirst()[3] - z0, low, high));
            }
        }
        Set<List<Long>> met = new HashSet<>();
        for (Road r : streets) if (r.layer() >= 0) for (int e = 0; e < 2; e++) {
            double x = e == 0 ? r.x() : r.endX(), z = e == 0 ? r.z() : r.endZ();
            var key = List.of(Math.round(x * 64), Math.round(z * 64));
            var decks = ends.get(key);
            if (decks == null || met.contains(key)) continue;
            double ground = forwards.smooth(x, z);
            if (decks.stream().noneMatch(d -> Math.abs(d[0] - ground) > 1 && (CityPlan.rank(r.kind()) > 1 || d[1] == 1))) continue;
            met.add(key);
            meets++;
            where.add(String.format(Locale.ROOT, "street %.0f %.0f: %s", x - x0, z - z0, r.kind()));
        }
        List<double[]> banks = new ArrayList<>();
        for (Road r : pieces) for (int e = 0; e < 2; e++) if (forwards.bridge(r).ends(r, e == 0)) banks.add(new double[] {e == 0 ? r.x() : r.endX(), e == 0 ? r.z() : r.endZ()});
        // Room below, column by column, as it is built.
        Set<Long> chunks = new TreeSet<>();
        for (Road r : pieces) {
            double length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z());
            for (double s = 0; s <= length; s += 6) for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                int cx = (int) Math.floor(r.x() + s / length * (r.endX() - r.x())) + 12 * i >> 4, cz = (int) Math.floor(r.z() + s / length * (r.endZ() - r.z())) + 12 * j >> 4;
                if (cx * 16 >= x0 && cz * 16 >= z0 && cx * 16 < x0 + SIDE && cz * 16 < z0 + SIDE) chunks.add((long) cx << 32 | cz & 0xffffffffL);
            }
        }
        Set<Long> tight = new HashSet<>();
        int under = 0, beside = 0, away = 0;
        Map<Long, CityPlan> near = new HashMap<>();
        for (long key : chunks) {
            int cx = (int) (key >> 32), cz = (int) key;
            CityPlan plan = patiently(() -> CityPlan.build(cx * 16, cz * 16, 1, terrain, bare(source.query(cx * 16, cz * 16, 16)), f -> null));
            for (int i = 0; i < 256; i++) {
                CityPlan.Cell cell = plan.cells[i];
                if (!has(BRIDGE, cell) || !has(ROAD, cell)) continue;
                int air = CityStreetsTest.air(cell);
                if (air == 99) continue;
                // A pavement lies a slab higher, so it is counted by itself.
                Object street = ROAD.get(cell);
                if (number(street, "distance") > number(street, "radius")) {
                    if (air < 3) beside++;
                    continue;
                }
                under++;
                double middleX = cx * 16 + (i & 15) + .5, middleZ = cz * 16 + (i >> 4) + .5;
                if (air < 3 && banks.stream().noneMatch(b -> Math.hypot(b[0] - middleX, b[1] - middleZ) < 12)) {
                    away++;
                    where.add(String.format(Locale.ROOT, "away %.0f %.0f", middleX - x0 - .5, middleZ - z0 - .5));
                }
                if (air < 3) tight.add((long) (cx * 16 + (i & 15)) << 32 | cz * 16 + (i >> 4) & 0xffffffffL);
            }
            near.put(key, plan);
        }
        int columns = tight.size(), spots = 0;
        while (!tight.isEmpty()) {
            spots++;
            ArrayDeque<Long> open = new ArrayDeque<>(List.of(tight.iterator().next()));
            tight.remove(open.peek());
            if (where.size() < 4000) where.add("tight " + ((int) (open.peek() >> 32) - x0) + " " + ((int) (long) open.peek() - z0));
            while (!open.isEmpty()) {
                long k = open.poll();
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                    long other = (long) ((int) (k >> 32) + i) << 32 | (int) k + j & 0xffffffffL;
                    if (tight.remove(other)) open.add(other);
                }
            }
        }
        // The same deck from afar.
        int[] far = new int[4], off = new int[4];
        for (int level = 1; level <= 3; level++) {
            Set<Long> squares = new HashSet<>();
            for (long key : chunks) squares.add((long) ((int) (key >> 32) >> level) << 32 | (int) key >> level & 0xffffffffL);
            int step = 1 << level, l = level;
            for (long key : squares) {
                int cx = (int) (key >> 32), cz = (int) key;
                CityPlan plan = patiently(() -> CityPlan.build(cx * 16 * step, cz * 16 * step, step, terrain, bare(source.query(cx * 16 * step, cz * 16 * step, 16 * step)), f -> null));
                for (int i = 0; i < 256; i++) {
                    if (!has(BRIDGE, plan.cells[i])) continue;
                    int x = (cx * 16 + (i & 15)) * step + step / 2, z = (cz * 16 + (i >> 4)) * step + step / 2;
                    CityPlan close = near.get((long) (x >> 4) << 32 | z >> 4 & 0xffffffffL);
                    if (close == null || !has(BRIDGE, close.cells[(z & 15) * 16 + (x & 15)])) continue;
                    // From afar small bridges are left out, and then another one can be on top.
                    Road seen = road(BRIDGE.get(plan.cells[i])), own = road(BRIDGE.get(close.cells[(z & 15) * 16 + (x & 15)]));
                    if (seen.layer() != own.layer() || !seen.kind().equals(own.kind())) continue;
                    far[l]++;
                    if (Math.abs(close.cells[(z & 15) * 16 + (x & 15)].top() - plan.cells[i].top()) > 1) off[l]++;
                }
            }
        }
        System.out.printf(Locale.ROOT, "DECKS %-10s pieces %d, differ by order %d (by up to %.1f); steps along %d, at joints %d, at streets %d; under decks %d columns, tight %d in %d spots (%d not within 12 of an end), %d on pavements; far %s off %s; %.0f ms for all, slowest %.0f, first run %.0f%n",
                place.name, pieces.size(), differ.size(), most, along, joints, meets, under, columns, spots, away, beside, Arrays.toString(far), Arrays.toString(off), cold, slowest / 1e6, tiles / 1e6);
        if ("1".equals(System.getenv("EARTH_STREETS_VERBOSE"))) where.forEach(w -> System.out.println("   " + w));
    }

    private static final java.lang.reflect.Field BRIDGE = field("bridge"), ROAD = field("road");
    private static java.lang.reflect.Field field(String name) {
        try {
            var field = CityPlan.Cell.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) { throw new AssertionError(e); }
    }
    private static Road road(Object street) throws ReflectiveOperationException {
        var field = street.getClass().getDeclaredField("road");
        field.setAccessible(true);
        return (Road) field.get(street);
    }
    private static double number(Object street, String name) throws ReflectiveOperationException {
        var field = street.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getDouble(street);
    }
    private static boolean has(java.lang.reflect.Field field, CityPlan.Cell cell) throws IllegalAccessException { return cell != null && field.get(cell) != null; }

    private static Features bare(Features f) { return new Features(List.of(), f.roads(), f.waterfront()); }

    /** Gentle hills everywhere, so that no heights have to be fetched. */
    private static final class Hills implements CityPlan.Terrain {
        final CityStreets streets;
        private final int x0, z0;

        Hills(CitySource source, int x0, int z0) {
            this.x0 = x0;
            this.z0 = z0;
            CityStreets.Query query = (x, z, width) -> bare(source.query(x, z, width));
            streets = new CityStreets(this, query, query, f -> null);
        }
        @Override public int land(int x, int z) { return 64 + (int) Math.round(4 * Math.sin((x - x0) / 170.0) + 3 * Math.cos((z - z0) / 130.0)); }
        @Override public int water(int x, int z) { return -100; }
        @Override public double latitude(int x, int z) { return 48; }
        @Override public double scale(int x, int z) { return 1; }
        @Override public boolean horizonCities() { return true; }
        @Override public CityStreets streets() { return streets; }
        @Override public String country(int x, int z) { return "Italy"; }
        @Override public boolean detailedCities() { return false; }
        @Override public boolean pathless(int x, int z, int step) { return false; }
    }
}
