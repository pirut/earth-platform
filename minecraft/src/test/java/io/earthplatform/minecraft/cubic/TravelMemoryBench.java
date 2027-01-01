package io.earthplatform.minecraft.cubic;

import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.far.FarWorkers;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * What a travel over several places leaves in memory, and what the places cost to make. At each place it makes the cubes
 * about a landing and far columns of every coarser level, on as many threads as the game's; then it waits a while, collects
 * the whole heap and prints what is still in use, as G1 counts it. The fingerprints show whether a change left the world as
 * it was.
 *
 * <p>Off unless asked for: {@code EARTH_TRAVEL=<cache dir>}. {@code EARTH_TRAVEL_WARM=1} downloads what is needed, without
 * it the run is offline. {@code EARTH_TRAVEL_FAR} columns a level (120), {@code EARTH_TRAVEL_REST} seconds of quiet (17).
 * {@code EARTH_TRAVEL_CITY=1} goes round New York's harbour in a world with cities instead, always online. {@code EARTH_TRAVEL_PLACES=Tokyo:35.68:139.77,...}
 * goes to these places. {@code EARTH_TRAVEL_DUMP=<file>} writes this process's heap there at the end.
 */
class TravelMemoryBench {
    private record Place(String name, double latitude, double longitude) {}

    private static final List<Place> PLACES = List.of(new Place("Civetta", 46.38, 12.05), new Place("Fiordland", -44.67, 167.93),
            new Place("Amazon", -3.4653, -62.2159), new Place("Blue Mountains", -33.73, 150.31), new Place("Olympic", 47.80, -123.90));
    private static final List<Place> HARBOUR = List.of(new Place("Liberty Island", 40.6892, -74.0445), new Place("Battery Park", 40.7033, -74.0170),
            new Place("Brooklyn Bridge", 40.7061, -73.9969), new Place("Midtown", 40.7549, -73.9840));
    private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();

    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_TRAVEL", matches = ".+")
    void travel() throws Exception {
        boolean city = "1".equals(System.getenv("EARTH_TRAVEL_CITY"));
        List<Place> places = named(System.getenv("EARTH_TRAVEL_PLACES"), city ? HARBOUR : PLACES);
        // The map of a city belongs to its world, and this one is new.
        boolean warm = city || "1".equals(System.getenv("EARTH_TRAVEL_WARM"));
        int each = Integer.parseInt(System.getenv().getOrDefault("EARTH_TRAVEL_FAR", "120"));
        long rest = Long.parseLong(System.getenv().getOrDefault("EARTH_TRAVEL_REST", "17")) * 1000;
        Path previousCache = CubicSettings.cacheFolderOverride, folder = Files.createTempDirectory("earth-travel");
        String previousOffline = System.getProperty("earthplatform.earth.offline");
        CubicSettings.resetForTests();
        CubicSettings.cacheFolderOverride = Path.of(System.getenv("EARTH_TRAVEL")).toAbsolutePath();
        System.setProperty("earthplatform.earth.offline", Boolean.toString(!warm));
        Deque<Runnable> running = new ArrayDeque<>();
        try (BenchSources sources = new BenchSources(!warm)) {
            BenchSupport.Game game = BenchSupport.game(true);
            CubicSettings.pinEarth(folder, EarthSettings.at(places.get(0).latitude, places.get(0).longitude), "", city);
            EarthGenerator gen = (EarthGenerator) CubicSettings.open(folder, 1234L, game.biomes());
            running.push(gen::detach);
            int cores = Runtime.getRuntime().availableProcessors(), busy = BenchSupport.farBusy(cores), most = BenchSupport.farMost(busy);
            FarWorkers far = new FarWorkers("bench far", busy, most);
            running.push(far::shutdownNow);
            ExecutorService cubes = Executors.newFixedThreadPool(BenchSupport.cubeThreads(cores));
            running.push(cubes::shutdownNow);
            System.out.printf(Locale.ROOT, "TRAVEL %d cores, far %d to %d, heap %d MB; at the start %d MB%n", cores, busy, most,
                    Runtime.getRuntime().maxMemory() >> 20, collected());
            double total = 0;
            AtomicLong cpu = new AtomicLong();
            for (Place place : places) {
                long cpuBefore = cpu.get();
                int[] home = gen.block(place.latitude, place.longitude);
                long t0 = System.nanoTime();
                gen.prepare(home[0], home[1]);
                double prepared = (System.nanoTime() - t0) / 1e6;
                t0 = System.nanoTime();
                List<Future<byte[]>> near = new ArrayList<>();
                int cy = gen.surfaceY(home[0], home[1]) + 2 >> 4;
                for (int x = -5; x <= 5; x++) for (int z = -5; z <= 5; z++) for (int y = -3; y <= 3; y++) {
                    int cx = (home[0] >> 4) + x, cz = (home[1] >> 4) + z, up = cy + y;
                    near.add(cubes.submit(() -> {
                        long began = CPU.getCurrentThreadCpuTime();
                        byte[] cube = CubeCodec.sectionBytes(gen.generate(cx, up, cz));
                        cpu.addAndGet(CPU.getCurrentThreadCpuTime() - began);
                        return cube;
                    }));
                }
                MessageDigest digest = MessageDigest.getInstance("SHA-256"), farDigest = MessageDigest.getInstance("SHA-256");
                for (Future<byte[]> cube : near) digest.update(cube.get());
                double cubed = (System.nanoTime() - t0) / 1e6;
                t0 = System.nanoTime();
                List<Future<FarColumn>> columns = new ArrayList<>();
                LongArrayList made = new LongArrayList();
                for (int level = Far.MAX_LEVEL; level >= Far.MIN_LEVEL; level--) {
                    int lv = level, px = Far.column(home[0], level), pz = Far.column(home[1], level);
                    LongArrayList keys = new LongArrayList();
                    Far.around(home[0], home[1], key -> { if (Far.level(key) == lv) keys.add(key); });
                    keys.sort((a, b) -> {
                        int byDistance = Long.compare(distance(a, px, pz), distance(b, px, pz));
                        return byDistance != 0 ? byDistance : Long.compare(a, b);
                    });
                    for (int i = 0; i < Math.min(each, keys.size()); i++) {
                        long key = keys.getLong(i);
                        FutureTask<FarColumn> task = new FutureTask<>(() -> {
                            long began = CPU.getCurrentThreadCpuTime();
                            FarColumn column = new FarColumn();
                            gen.farColumnCompact(Far.level(key), Far.x(key), Far.z(key), column);
                            cpu.addAndGet(CPU.getCurrentThreadCpuTime() - began);
                            return column;
                        });
                        far.execute(task);
                        columns.add(task);
                        made.add(key);
                    }
                }
                long runs = 0;
                int guessed = 0;
                for (int i = 0; i < columns.size(); i++) {
                    FarColumn distantColumn = columns.get(i).get();
                    // Made with a guess for data on its way: as the game does, made again once that is there.
                    for (int again = 0; distantColumn.provisional && again < 100; again++) {
                        long key = made.getLong(i);
                        if (again > 0) Thread.sleep(100);
                        distantColumn = new FarColumn();
                        gen.farColumnCompact(Far.level(key), Far.x(key), Far.z(key), distantColumn);
                    }
                    if (distantColumn.provisional) guessed++;
                    if (distantColumn.packet != null) runs += distantColumn.packet.memoryBytes();
                    BenchSupport.fingerprint(farDigest, distantColumn, game.biomes().asHolderIdMap());
                }
                double distant = (System.nanoTime() - t0) / 1e6;
                int count = columns.size();
                near.clear();
                columns.clear();
                Thread.sleep(rest);
                total += cubed + distant;
                System.out.printf(Locale.ROOT, "TRAVEL %-14s prepare %6.0f ms, %d cubes %6.0f ms, %d far columns of %4d MB %6.0f ms, processor %6.0f ms; in use after it %5d MB; cubes %s, far %s, %d of them with a guess%n", place.name,
                        prepared, 11 * 11 * 7, cubed, count, runs >> 20, distant, (cpu.get() - cpuBefore) / 1e6, collected(), HexFormat.of().formatHex(digest.digest(), 0, 8), HexFormat.of().formatHex(farDigest.digest(), 0, 8), guessed);
            }
            System.out.printf(Locale.ROOT, "TRAVEL making all places %.0f ms, processor %.0f ms%n", total, cpu.get() / 1e6);
            String dump = System.getenv("EARTH_TRAVEL_DUMP");
            if (dump != null) ManagementFactory.getPlatformMBeanServer().invoke(new javax.management.ObjectName("com.sun.management:type=HotSpotDiagnostic"),
                    "dumpHeap", new Object[] {dump, true}, new String[] {"java.lang.String", "boolean"});
            sources.check();
        } finally {
            running.forEach(Runnable::run);
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = previousCache;
            if (previousOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", previousOffline);
            try (var files = Files.walk(folder)) { files.sorted(java.util.Comparator.reverseOrder()).forEach(file -> file.toFile().delete()); }
        }
    }

    private static List<Place> named(String list, List<Place> otherwise) {
        if (list == null) return otherwise;
        List<Place> places = new ArrayList<>();
        for (String entry : list.split(",")) {
            String[] part = entry.split(":");
            places.add(new Place(part[0], Double.parseDouble(part[1]), Double.parseDouble(part[2])));
        }
        return places;
    }

    private static long distance(long key, int px, int pz) {
        long dx = Far.x(key) - px, dz = Far.z(key) - pz;
        return dx * dx + dz * dz;
    }

    /** MB in use after the whole heap was collected, with the ends of memory regions a large array makes useless. */
    private static long collected() {
        System.gc();
        long used = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans())
            if (pool.getType() == java.lang.management.MemoryType.HEAP) used += pool.getUsage().getUsed();
        return used >> 20;
    }
}
