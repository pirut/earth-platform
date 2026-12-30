package io.earthplatform.minecraft.cubic;

import io.earthplatform.geography.globe.Downloads;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.far.FarServer;
import io.earthplatform.minecraft.cubic.far.FarWorkers;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.IdMap;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * A first visit to a place as a game makes it, without a game: a travel's data fetch and landing
 * search, the cubes about the landing that the arrival waits for, then the cubes around the player
 * and the far columns a client asks for, on workers like the server's, while the far levels' data
 * comes in behind them. Prints when the player lands, when the cubes are all made and how much of
 * the far terrain is made second by second, what was downloaded, and fingerprints of everything
 * made, so a change can be checked to leave the world as it was. Run it with an empty cache folder
 * for a first visit, and again with the same folder for a later one.
 *
 * <p>The arrival is simulated: the milestone is the moment the 27 cubes about the landing are generated, with no
 * game, client, lighting, meshing or network behind it. The world is pinned and opened by {@link CubicSettings},
 * so its data sources are the ones a new world gets today; the worker counts are the game's. A run that does not
 * finish, or that had data missing or failing to download, fails.
 *
 * <p>Off unless asked for: {@code EARTH_VISIT=<cache dir> ./gradlew test --tests '*FirstVisitBench' -i} (or the
 * {@code visit} case of {@code scripts/perf/bench.py}), with
 * optional {@code EARTH_VISIT_AT} ({@code name,latitude,longitude}, Mount Shasta by default), {@code EARTH_VISIT_HOME}
 * ({@code latitude,longitude} of a new world's home, the place itself by default),
 * {@code EARTH_VISIT_OFFLINE=1} (read the cache alone), {@code EARTH_VISIT_SECONDS} (how long
 * to wait for the far terrain, 600 by default), {@code EARTH_VISIT_CORES} (size the workers as the game would on a
 * machine with that many cores), {@code EARTH_VISIT_FAR_MOST} (most far columns made at once, as
 * {@code -Dearthplatform.far.mostThreads}) and {@code EARTH_VISIT_STAND_INS=false} (no quick stand-ins for the
 * two coarsest levels, for comparing), {@code EARTH_VISIT_SEARCH} (how far the landing is searched for, 2048 as a
 * famous place's; 256 is a plain latitude and longitude's) and {@code EARTH_VISIT_WARMUP} with {@code EARTH_VISIT_REST}
 * (another place fetched first, and seconds of quiet after it, so the visit is timed in a process that has run a while).
 */
class FirstVisitBench {
    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_VISIT", matches = ".+")
    void visit() throws Exception {
        run(System.getenv());
    }

    /** The visit, with its settings read from {@code env} as {@link #visit} reads the environment. */
    void run(Map<String, String> env) throws Exception {
        Path cache = Path.of(env.get("EARTH_VISIT")).toAbsolutePath();
        boolean offline = "1".equals(env.get("EARTH_VISIT_OFFLINE"));
        Path previousCache = CubicSettings.cacheFolderOverride;
        String previousOffline = System.getProperty("earthplatform.earth.offline");
        Path temporary = Files.createTempDirectory("earth-visit");
        CubicSettings.resetForTests();
        CubicSettings.cacheFolderOverride = cache;
        System.setProperty("earthplatform.earth.offline", Boolean.toString(offline));
        // What a visit starts, so that one that fails early leaves nothing running over a closed world.
        Deque<Runnable> running = new ArrayDeque<>();
        try (BenchSources sources = new BenchSources(offline)) {
            try {
                visit(env, sources, temporary, offline, running);
            } catch (Exception failure) {
                // Missing data is the usual cause, and the failure itself seldom says so plainly.
                try { sources.check(); }
                catch (IllegalStateException data) {
                    data.addSuppressed(failure);
                    throw data;
                }
                throw failure;
            }
        } finally {
            running.forEach(Runnable::run);
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = previousCache;
            if (previousOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", previousOffline);
            try (var files = Files.walk(temporary)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
            }
        }
    }

    private void visit(Map<String, String> env, BenchSources sources, Path temporary, boolean offline, Deque<Runnable> running) throws Exception {
        Path cache = CubicSettings.cacheFolderOverride;
        String[] at = env.getOrDefault("EARTH_VISIT_AT", "Mount Shasta,41.4092,-122.1949").split(",");
        String name = at[0];
        double latitude = Double.parseDouble(at[1]), longitude = Double.parseDouble(at[2]);
        String[] home = env.getOrDefault("EARTH_VISIT_HOME", at[1] + "," + at[2]).split(",");
        int seconds = Integer.parseInt(env.getOrDefault("EARTH_VISIT_SECONDS", "600"));
        int cores = Integer.parseInt(env.getOrDefault("EARTH_VISIT_CORES", "" + Runtime.getRuntime().availableProcessors()));
        // As ServerCubeWorld and FarServer size theirs.
        int cubeThreads = BenchSupport.cubeThreads(cores);
        int farBusy = BenchSupport.farBusy(cores);
        int farMost = Integer.parseInt(env.getOrDefault("EARTH_VISIT_FAR_MOST", "" + BenchSupport.farMost(farBusy)));
        boolean packets = BenchSupport.surfacePackets();

        BenchSupport.Game game = BenchSupport.game(true);
        IdMap<Holder<Biome>> biomeIds = game.biomes().asHolderIdMap();

        // The world as the game pins and opens it, with a new world's data.
        Path world = temporary.resolve("world");
        CubicSettings.pinEarth(world, EarthSettings.at(Double.parseDouble(home[0]), Double.parseDouble(home[1])), "", false);
        Properties pins = new Properties();
        try (var input = Files.newInputStream(world.resolve("generator.properties"))) { pins.load(input); }
        if (!(CubicSettings.open(world, 1234L, game.biomes()) instanceof EarthGenerator earth))
            throw new IllegalArgumentException("A new world must have an Earth generator");

        System.out.printf(Locale.ROOT, "%n== First visit to %s (%.4f, %.4f), %s, %s; %d cores, %.1f GB max heap: %d cube workers, far %d to %d, %d stand-in workers, far columns as %s%n",
                name, latitude, longitude, cache, offline ? "offline" : "online", cores, Runtime.getRuntime().maxMemory() / 1e9, cubeThreads, farBusy, farMost,
                BenchSupport.previewThreads(cores, farBusy), packets ? "compact runs" : "sections");
        System.out.println("world pins: " + new java.util.TreeMap<>(pins));

        // EARTH_VISIT_STRESS=n fetches the near data of n new places in a row instead of a visit, along one latitude
        // (EARTH_VISIT_STRESS_LAT, from EARTH_VISIT_STRESS_LON eastward) so the climate rows are fetched once. It is
        // how a fault in the many downloads at once shows: run it with a small young generation (-Xmn48m) and count
        // the runs that end. See UsgsElevation's read for the Java crash it found.
        if (env.get("EARTH_VISIT_STRESS") != null) {
            int n = Integer.parseInt(env.get("EARTH_VISIT_STRESS"));
            double lat = Double.parseDouble(env.getOrDefault("EARTH_VISIT_STRESS_LAT", "39.5")), lon0 = Double.parseDouble(env.getOrDefault("EARTH_VISIT_STRESS_LON", "-121.0"));
            for (int i = 0; i < n; i++) {
                int[] there = earth.block(lat, lon0 + i * 0.6);
                long w0 = System.nanoTime();
                earth.prepareNear(there[0], there[1]);
                System.out.printf(Locale.ROOT, "STRESS %d at %.1f: %.1f s%n", i, lon0 + i * 0.6, seconds(w0));
            }
            sources.check();
            return;
        }
        // EARTH_VISIT_WARMUP=name,latitude,longitude fetches another place's near data first, so the visit is timed as
        // a travel in a game that has been running is, not with the first downloads of a new Java process; and
        // EARTH_VISIT_REST seconds of quiet after it lets the connections it opened close, as they have for a player
        // who travels after standing a while.
        String warmUp = env.get("EARTH_VISIT_WARMUP");
        if (warmUp != null) {
            String[] place = warmUp.split(",");
            int[] there = earth.block(Double.parseDouble(place[1]), Double.parseDouble(place[2]));
            long w0 = System.nanoTime();
            earth.prepareNear(there[0], there[1]);
            System.out.printf(Locale.ROOT, "warm-up at %s: %.1f s%n", place[0], seconds(w0));
            Thread.sleep(1000L * Integer.parseInt(env.getOrDefault("EARTH_VISIT_REST", "0")));
        }
        Tick tick = new Tick();
        long t0 = System.nanoTime();
        Map<String, long[]> before = Downloads.totals();
        // The stand-ins' data is asked for once the landing's is in.
        boolean previews = earth.farPreviews(Far.MAX_LEVEL) && !"false".equals(env.get("EARTH_VISIT_STAND_INS"));
        double[] previewData = {-1};
        String[] previewDataText = {""};
        AtomicReference<Throwable> broke = new AtomicReference<>();
        Thread.UncaughtExceptionHandler record = (thread, failure) -> broke.compareAndSet(null, failure);
        Thread previewPrepare = Thread.ofPlatform().daemon().name("visit stand-in data").uncaughtExceptionHandler(record).unstarted(() -> {
            if (!previews) return;
            // As the game's travel: the backdrop's alone while the traveller waits; the finer levels' when the client asks.
            int[] at0 = earth.block(latitude, longitude);
            earth.preparePreview(at0[0], at0[1], Far.BACKDROP_LEVEL);
            previewData[0] = seconds(t0);
        });
        running.push(() -> stop(previewPrepare));
        // A famous place's travel, as the spawn picker's: the data about the landing, then the search for it.
        int[] centre = earth.block(latitude, longitude);
        // EARTH_VISIT_SEARCH=256 is a plain latitude and longitude's travel (/cubes goto), whose search stays close by.
        int search = Integer.parseInt(env.getOrDefault("EARTH_VISIT_SEARCH", "2048"));
        CubicEvents.nearThenStandIns(() -> earth.prepareNear(centre[0], centre[1], true), () -> true, previewPrepare::start);
        double prepared = seconds(t0);
        String nearData = Downloads.since(before);
        var landing = CubicEvents.class.getDeclaredMethod("landing", io.earthplatform.minecraft.cubic.gen.CubeGenerator.class, int[].class, int.class, boolean.class);
        landing.setAccessible(true);
        Map<String, long[]> beforeLanding = Downloads.totals();
        int[] spot = (int[]) landing.invoke(null, earth, centre, search, search > 256);
        double landed = seconds(t0);
        String landingData = Downloads.since(beforeLanding);
        tick.start();
        running.push(tick::halt);
        // The far levels' data comes in behind, on the game's IO pool.
        double[] farData = {-1};
        Map<String, long[]> beforeFar = Downloads.totals();
        String[] farDataText = {""};
        Thread prepare = Thread.ofPlatform().daemon().name("visit far data").uncaughtExceptionHandler(record).start(() -> {
            earth.prepareFar(centre[0], centre[1]);
            farData[0] = seconds(t0);
            farDataText[0] = Downloads.since(beforeFar);
        });
        running.push(() -> stop(prepare));

        // The cubes about the landing, which the traveller waits for (readyAround), then all the cubes around them.
        ExecutorService cubeWorkers = Executors.newFixedThreadPool(cubeThreads, runnable -> { Thread t = new Thread(runnable, "visit cube worker"); t.setDaemon(true); return t; });
        running.push(() -> stop(cubeWorkers));
        int ground = Math.max(earth.surfaceY(spot[0], spot[1]), earth.waterY(spot[0], spot[1]));
        int cx = spot[0] >> 4, cy = ground >> 4, cz = spot[1] >> 4;
        Map<Long, Made> cubes = new ConcurrentHashMap<>();
        List<Future<?>> arrival = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            int x = cx + dx, y = cy + dy, z = cz + dz;
            arrival.add(cubeWorkers.submit(() -> cubes.put(CubeKey.pack(x, y, z), generate(earth, x, y, z))));
        }
        for (Future<?> cube : arrival) cube.get();
        double arrived = seconds(t0);
        System.out.printf(Locale.ROOT, "data about the landing %.1f s (%s)%nlanding search done at %.1f s (%s)%nsimulated arrival (27 cubes generated, no game) at %.1f s%n",
                prepared, nearData, landed, landingData, arrived);

        // The player stands at the landing looking north. Cubes: buried ones beyond three columns are left, as the server leaves them.
        double yaw = 180, lookX = ViewOrder.lookX(yaw), lookZ = ViewOrder.lookZ(yaw);
        int h = Cubic.MAX_HORIZONTAL_RADIUS, v = Cubic.VERTICAL_RADIUS;
        CubeOffsets offsets = CubeOffsets.of(h, v, ViewOrder.sector(yaw));
        AtomicInteger nearPending = new AtomicInteger();
        double[] nearDone = {-1};
        Thread near = Thread.ofPlatform().daemon().name("visit near").start(() -> {
            try {
                // Lowest ground of every cube column, worked out on the workers as the server does.
                Map<Long, Integer> lows = new ConcurrentHashMap<>();
                List<Future<?>> lowJobs = new ArrayList<>();
                for (int dz = -h - 1; dz <= h + 1; dz++) for (int dx = -h - 1; dx <= h + 1; dx++) {
                    int x = cx + dx, z = cz + dz;
                    lowJobs.add(cubeWorkers.submit(() -> lows.put(CubeKey.column(x, z), earth.lowestGround(x, z))));
                }
                for (Future<?> job : lowJobs) job.get();
                List<Future<?>> jobs = new ArrayList<>();
                for (int i = 0; i < offsets.size(); i++) {
                    int dx = offsets.dx(i), dz = offsets.dz(i), x = cx + dx, y = cy + offsets.dy(i), z = cz + dz;
                    if (cubes.containsKey(CubeKey.pack(x, y, z))) continue;
                    if (dx * dx + dz * dz > 3 * 3 + 3) {
                        int low = lows.get(CubeKey.column(x, z));
                        for (int[] side : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) low = Math.min(low, lows.get(CubeKey.column(x + side[0], z + side[1])));
                        if ((y << 4) + 15 < low - 16) continue;
                    }
                    nearPending.incrementAndGet();
                    jobs.add(cubeWorkers.submit(() -> {
                        try { cubes.put(CubeKey.pack(x, y, z), generate(earth, x, y, z)); }
                        finally { nearPending.decrementAndGet(); }
                    }));
                }
                for (Future<?> job : jobs) job.get();
                nearDone[0] = seconds(t0);
            } catch (Exception failure) {
                broke.compareAndSet(null, failure);
            }
        });
        running.push(() -> stop(near));

        // Far columns, asked for as a client asks: in its order, at most 192 at once, the plan made again every half second.
        FarWorkers farWorkers = new FarWorkers("visit far", farBusy, farMost);
        var farThreads = FarWorkers.class.getDeclaredField("threads");
        farThreads.setAccessible(true);
        ExecutorService farPool = (ExecutorService) farThreads.get(farWorkers);
        running.push(() -> stop(farPool));
        int bx = spot[0], bz = spot[1];
        LongOpenHashSet all = new LongOpenHashSet(), wanted = new LongOpenHashSet(), inView = new LongOpenHashSet();
        Far.around(bx, bz, Far.MIN_LEVEL, key -> {
            all.add(key);
            if (!Far.refined(Far.level(key), Far.x(key), Far.z(key), bx, bz)) {
                wanted.add(key);
                if (inView(key, bx, bz, lookX, lookZ)) inView.add(key);
            }
        });
        AtomicInteger failures = new AtomicInteger();
        // Quick stand-ins for every level, asked for at once as a client does: in view first, on the server's own threads, the real columns waiting for them.
        Map<Long, FarColumn> standIns = new ConcurrentHashMap<>();
        double[] standInsInView = {-1}, standInsAll = {-1};
        java.util.concurrent.atomic.AtomicLong standInNanos = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicLongArray standInLevelNanos = new java.util.concurrent.atomic.AtomicLongArray(Far.MAX_LEVEL + 1);
        java.util.concurrent.atomic.AtomicIntegerArray standInLevelCount = new java.util.concurrent.atomic.AtomicIntegerArray(Far.MAX_LEVEL + 1);
        double[] standInLevelDone = new double[Far.MAX_LEVEL + 1];
        AtomicInteger standInsLeft = new AtomicInteger(), standInsAtWork = new AtomicInteger();
        ExecutorService previewWorkers = Executors.newFixedThreadPool(BenchSupport.previewThreads(cores, farBusy), runnable -> { Thread t = new Thread(runnable, "visit stand-ins"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); return t; });
        running.push(() -> stop(previewWorkers));
        int standInsAsked = 0;
        Thread allLevels = null;
        if (previews) {
            LongArrayList ask = new LongArrayList();
            for (long key : all) if (Far.level(key) >= Far.PREVIEW_LEVEL) ask.add(key);
            Long2LongOpenHashMap order = new Long2LongOpenHashMap();
            for (long key : ask) order.put(key, (wanted.contains(key) ? 0 : 2L << 40) + (inView.contains(key) ? 0 : 1L << 40) + priority(key, bx, bz, lookX, lookZ, Map.of()));
            ask.unstableSort((a, b) -> Long.compare(order.get(a), order.get(b)));
            int viewCount = 0;
            for (long key : ask) if (inView.contains(key)) viewCount++;
            AtomicInteger viewLeft = new AtomicInteger(viewCount), left = standInsLeft;
            left.set(ask.size());
            standInsAsked = ask.size();
            System.out.printf(Locale.ROOT, "stand-ins: %d asked for at %.1f s, %d of them drawn and in view%n", ask.size(), seconds(t0), viewCount);
            // The server fetches every level's stand-in data at once when a client first asks (FarServer.requestPreviews).
            allLevels = Thread.ofPlatform().daemon().name("visit stand-in data, all levels").uncaughtExceptionHandler(record).start(() -> earth.preparePreview(bx, bz));
            Thread started = allLevels;
            running.push(() -> stop(started));
            for (long key : ask) previewWorkers.execute(() -> {
                long start = System.nanoTime();
                FarColumn column = new FarColumn();
                io.earthplatform.geography.globe.DataWaits.watch(waiting -> standInsAtWork.addAndGet(waiting ? -1 : 1));
                standInsAtWork.incrementAndGet();
                try {
                    earth.farPreview(Far.level(key), Far.x(key), Far.z(key), column);
                    encode(column, biomeIds);
                    standIns.put(key, column);
                } catch (Exception failure) {
                    failures.incrementAndGet();
                    broke.compareAndSet(null, failure);
                }
                standInsAtWork.decrementAndGet();
                io.earthplatform.geography.globe.DataWaits.watch(null);
                standInNanos.addAndGet(System.nanoTime() - start);
                standInLevelNanos.addAndGet(Far.level(key), System.nanoTime() - start);
                standInLevelCount.incrementAndGet(Far.level(key));
                synchronized (standInLevelDone) { standInLevelDone[Far.level(key)] = seconds(t0); }
                if (inView.contains(key) && viewLeft.decrementAndGet() == 0) standInsInView[0] = seconds(t0);
                if (left.decrementAndGet() == 0) { standInsAll[0] = seconds(t0); previewDataText[0] = Downloads.since(before); }
            });
        }
        Map<Long, FarColumn> columns = new ConcurrentHashMap<>();
        LongOpenHashSet asked = new LongOpenHashSet();
        AtomicInteger inFlight = new AtomicInteger();
        long[] levelNanos = new long[Far.MAX_LEVEL + 1];
        int[] levelCount = new int[Far.MAX_LEVEL + 1];
        double[] wantedAt = new double[101], inViewAt = new double[101];
        double[] shownAt = new double[101];
        java.util.Arrays.fill(shownAt, -1);
        java.util.Arrays.fill(wantedAt, -1);
        java.util.Arrays.fill(inViewAt, -1);
        int nextPrint = 0;
        System.out.printf(Locale.ROOT, "far: %d columns kept, %d drawn at their own level, %d of them in view%n", all.size(), wanted.size(), inView.size());
        LongArrayList plan = new LongArrayList();
        int planned = 0;
        long lastPlan = 0;
        while (true) {
            long now = System.nanoTime();
            farWorkers.hold(nearPending.get() > 0);
            farWorkers.giveWay(standInsAtWork.get());
            if (now - lastPlan > 500_000_000L || planned >= plan.size()) {
                lastPlan = now;
                plan.clear();
                Long2LongOpenHashMap order = new Long2LongOpenHashMap();
                for (long key : all) if (!columns.containsKey(key) && !asked.contains(key)) {
                    plan.add(key);
                    order.put(key, priority(key, bx, bz, lookX, lookZ, columns));
                }
                plan.unstableSort((a, b) -> Long.compare(order.get(a), order.get(b)));
                planned = 0;
            }
            while (planned < plan.size() && inFlight.get() < 192) {
                long key = plan.getLong(planned++);
                if (columns.containsKey(key) || !asked.add(key)) continue;
                inFlight.incrementAndGet();
                farWorkers.execute(() -> {
                    long start = System.nanoTime();
                    try {
                        FarColumn column = new FarColumn();
                        if (packets) earth.farColumnCompact(Far.level(key), Far.x(key), Far.z(key), column);
                        else earth.farColumn(Far.level(key), Far.x(key), Far.z(key), column);
                        encode(column, biomeIds);
                        columns.put(key, column);
                        synchronized (levelNanos) { levelNanos[Far.level(key)] += System.nanoTime() - start; levelCount[Far.level(key)]++; }
                    } catch (Exception failure) {
                        failures.incrementAndGet();
                        broke.compareAndSet(null, failure);
                    } finally {
                        inFlight.decrementAndGet();
                    }
                });
            }
            int doneWanted = 0, doneInView = 0;
            for (long key : wanted) if (columns.containsKey(key)) { doneWanted++; if (inView.contains(key)) doneInView++; }
            double t = seconds(t0);
            int share = (int) (100L * doneWanted / wanted.size()), viewShare = (int) (100L * doneInView / Math.max(1, inView.size()));
            for (int p = 0; p <= share; p++) if (wantedAt[p] < 0) wantedAt[p] = t;
            for (int p = 0; p <= viewShare; p++) if (inViewAt[p] < 0) inViewAt[p] = t;
            int shown = 0;
            for (long key : inView) if (columns.containsKey(key) || standIns.containsKey(key)) shown++;
            int shownShare = (int) (100L * shown / Math.max(1, inView.size()));
            for (int p = 0; p <= shownShare; p++) if (shownAt[p] < 0) shownAt[p] = t;
            if (t >= nextPrint) {
                System.out.printf(Locale.ROOT, "t=%4.0f s: far %5d of %d made, %3d%% of the drawn ones (%3d%% in view), %d working; near %s; %s%n", t, columns.size(), all.size(),
                        share, viewShare, inFlight.get(), nearDone[0] >= 0 ? "done" : nearPending.get() + " waiting", Downloads.since(before).replaceAll(":.*", ""));
                nextPrint += t < 60 ? 5 : 15;
            }
            if (columns.size() >= all.size() && inFlight.get() == 0 || t > seconds || broke.get() != null) break;
            Thread.sleep(50);
        }
        // As the wait ended: columns still in flight may finish during the joins below, too late to be in farDone.
        int working = inFlight.get(), madeInTime = columns.size();
        double farDone = seconds(t0);
        tick.stop();
        // Whatever still runs has the rest of the time allowed, and at least a minute.
        long deadline = System.nanoTime() + Math.max(60, seconds - (long) farDone) * 1_000_000_000L;
        previewWorkers.shutdown();
        if (broke.get() == null) {
            near.join(remaining(deadline));
            prepare.join(remaining(deadline));
            previewPrepare.join(remaining(deadline));
            if (allLevels != null) allLevels.join(remaining(deadline));
            previewWorkers.awaitTermination(remaining(deadline), TimeUnit.MILLISECONDS);
        }
        List<String> incomplete = new ArrayList<>();
        if (madeInTime < all.size() || working > 0) incomplete.add("far columns " + madeInTime + " of " + all.size() + ", " + working + " still being made");
        if (nearDone[0] < 0) incomplete.add("near cubes not all made");
        if (farData[0] < 0) incomplete.add("far data not fetched");
        if (standIns.size() < standInsAsked) incomplete.add("stand-ins " + standIns.size() + " of " + standInsAsked);
        if (previewPrepare.isAlive()) incomplete.add("stand-in data about the landing still being fetched");
        if (allLevels != null && allLevels.isAlive()) incomplete.add("stand-in data for all levels still being fetched");
        if (broke.get() != null || !incomplete.isEmpty()) {
            if (broke.get() != null) throw new IllegalStateException("The visit failed: " + broke.get(), broke.get());
            sources.check();
            throw new IllegalStateException("INCOMPLETE after " + Math.round(seconds(t0)) + " s, so this run does not count (EARTH_VISIT_SECONDS is "
                    + seconds + "): " + incomplete);
        }
        sources.check();

        System.out.printf(Locale.ROOT, "%n-- %s summary (simulated, no game)%narrived %.1f s (data %.1f s, landing search %.1f s); cubes all made %.1f s; far data fetched %.1f s; far all made %.1f s (%d failures)%n",
                name, arrived, prepared, landed - prepared, nearDone[0], farData[0], farDone, failures.get());
        for (int p : new int[] {25, 50, 75, 90, 95, 99, 100})
            System.out.printf(Locale.ROOT, "far drawn %3d%%: %6.1f s, in view %6.1f s%n", p, wantedAt[p], inViewAt[p]);
        System.out.printf(Locale.ROOT, "in view with a column or a stand-in: 50%% %.1f s, 90%% %.1f s, 99%% %.1f s, 100%% %.1f s%n", shownAt[50], shownAt[90], shownAt[99], shownAt[100]);
        for (int level = Far.MIN_LEVEL; level <= Far.MAX_LEVEL; level++)
            System.out.printf(Locale.ROOT, "level %d: %5d columns, %.1f ms each (wall, waits included)%n", level, levelCount[level], levelNanos[level] / 1e6 / Math.max(1, levelCount[level]));
        if (previews) System.out.printf(Locale.ROOT, "stand-ins: data fetched %.1f s; the ones in view all made %.1f s, all %d made %.1f s, %.1f ms each; downloads by then: %s%n",
                previewData[0], standInsInView[0], standIns.size(), standInsAll[0], standInNanos.get() / 1e6 / Math.max(1, standIns.size()), previewDataText[0]);
        if (previews) for (int level = Far.PREVIEW_LEVEL; level <= Far.MAX_LEVEL; level++)
            System.out.printf(Locale.ROOT, "stand-ins level %d: %5d made, %.2f ms each, the last at %.1f s%n", level, standInLevelCount.get(level),
                    standInLevelNanos.get(level) / 1e6 / Math.max(1, standInLevelCount.get(level)), standInLevelDone[level]);
        System.out.println(tick);
        System.out.println("far data: " + farDataText[0]);
        System.out.println("all downloads: " + Downloads.since(before));

        // Fingerprints, in key order, so they compare between runs whatever order the workers made things in.
        MessageDigest cubeDigest = MessageDigest.getInstance("SHA-256");
        LongArrayList cubeKeys = new LongArrayList(cubes.keySet());
        cubeKeys.sort(Long::compare);
        for (long key : cubeKeys) {
            Made made = cubes.get(key);
            cubeDigest.update(java.nio.ByteBuffer.allocate(8).putLong(key).array());
            BenchSupport.fingerprint(cubeDigest, made.section());
            BenchSupport.fingerprint(cubeDigest, made.blockEntities(), made.entities(), made.ticks());
        }
        System.out.printf(Locale.ROOT, "cubes: %d, fingerprint %s%n", cubeKeys.size(), HexFormat.of().formatHex(cubeDigest.digest(), 0, 8));
        System.out.println("far fingerprints:" + prints(columns, biomeIds));
        if (previews) System.out.println("stand-in fingerprints:" + prints(standIns, biomeIds));
        if (previews) System.out.println("stand-ins against the columns that replace them: " + compare(standIns, columns, biomeIds));
        System.out.printf(Locale.ROOT, "elevation %s%nland cover %s%nclimate %s%n", CubicSettings.tiles(pins.getProperty("earth.elevation")).stats(),
                CubicSettings.cover().stats(), CubicSettings.climate().stats());
        earth.detach();
    }

    private record Made(LevelChunkSection section, List<CompoundTag> blockEntities, List<CompoundTag> entities, List<CubeCodec.PendingTick<?>> ticks) {}

    /** A cube as the server's workers make one ({@code ServerCubeWorld.generateCube}), without other mods' decorators. */
    private static Made generate(EarthGenerator earth, int x, int y, int z) {
        List<CompoundTag> blockEntities = new ArrayList<>(), entities = new ArrayList<>();
        List<CubeCodec.PendingTick<net.minecraft.world.level.block.Block>> blocks = new ArrayList<>();
        List<CubeCodec.PendingTick<net.minecraft.world.level.material.Fluid>> fluids = new ArrayList<>();
        LevelChunkSection section = earth.generate(x, y, z, blockEntities, entities, blocks, fluids);
        List<CubeCodec.PendingTick<?>> ticks = new ArrayList<>(blocks);
        ticks.addAll(fluids);
        return new Made(section, blockEntities, entities, ticks);
    }

    /** The encoding the server does to keep and send a far column: the runs alone, or its sections. */
    private static void encode(FarColumn column, IdMap<Holder<Biome>> biomeIds) throws java.io.IOException {
        if (column.sections.isEmpty() && column.packet != null) column.packet.encode(biomeIds);
        else for (LevelChunkSection section : column.sections) if (section != null) CubeCodec.sectionBytes(section);
    }

    /** One fingerprint a level, in key order, so they compare between runs whatever order the workers made things in. */
    private static String prints(Map<Long, FarColumn> columns, IdMap<Holder<Biome>> biomeIds) throws java.security.NoSuchAlgorithmException, java.io.IOException {
        StringBuilder prints = new StringBuilder();
        for (int level = Far.MIN_LEVEL; level <= Far.MAX_LEVEL; level++) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            LongArrayList keys = new LongArrayList();
            for (long key : columns.keySet()) if (Far.level(key) == level) keys.add(key);
            if (keys.isEmpty()) continue;
            keys.sort(Long::compare);
            for (long key : keys) {
                digest.update(java.nio.ByteBuffer.allocate(8).putLong(key).array());
                BenchSupport.fingerprint(digest, columns.get(key), biomeIds);
            }
            prints.append(String.format(Locale.ROOT, " L%d %s", level, HexFormat.of().formatHex(digest.digest(), 0, 6)));
        }
        return prints.toString();
    }

    private static void stop(Thread thread) {
        thread.interrupt();
        try { thread.join(10_000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static void stop(ExecutorService workers) {
        workers.shutdownNow();
        try { workers.awaitTermination(30, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static long remaining(long deadline) { return Math.max(1, (deadline - System.nanoTime()) / 1_000_000); }

    private static double seconds(long start) { return (System.nanoTime() - start) / 1e9; }

    /** How far the stand-ins' tops lie from the real columns' and how many of their top voxels are the same block, by level. */
    private static String compare(Map<Long, FarColumn> standIns, Map<Long, FarColumn> columns, IdMap<Holder<Biome>> biomeIds) {
        for (Map<Long, FarColumn> made : List.of(standIns, columns))
            for (FarColumn column : made.values())
                if (column.sections.isEmpty() && column.packet != null) column.sections.addAll(column.packet.materialize(biomeIds));
        StringBuilder text = new StringBuilder();
        for (int level = Far.PREVIEW_LEVEL; level <= Far.MAX_LEVEL; level++) {
            long cells = 0, sameBlock = 0, within1 = 0;
            double sum = 0, worst = 0;
            Map<String, Integer> pairs = new java.util.HashMap<>();
            for (var entry : standIns.entrySet()) {
                FarColumn real = columns.get(entry.getKey());
                if (Far.level(entry.getKey()) != level || real == null) continue;
                for (int cell = 0; cell < 256; cell++) {
                    double a = top(entry.getValue(), cell, level), b = top(real, cell, level);
                    if (Double.isNaN(a) || Double.isNaN(b)) continue;
                    cells++;
                    double off = Math.abs(a - b);
                    sum += off;
                    worst = Math.max(worst, off);
                    if (off <= (1 << level)) within1++;
                    if (topBlock(entry.getValue(), cell) == topBlock(real, cell)) sameBlock++;
                    else pairs.merge(name(topBlock(entry.getValue(), cell)) + ">" + name(topBlock(real, cell)), 1, Integer::sum);
                }
            }
            text.append(String.format(Locale.ROOT, "%sL%d tops %.1f blocks apart on average (worst %.0f, %.1f%% within one voxel), top block the same in %.1f%% of %d",
                    level == Far.PREVIEW_LEVEL ? "" : "; ", level, sum / Math.max(1, cells), worst, 100.0 * within1 / Math.max(1, cells), 100.0 * sameBlock / Math.max(1, cells), cells));
            long all = cells;
            pairs.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(8)
                    .forEach(pair -> text.append(String.format(Locale.ROOT, " [%s %.1f%%]", pair.getKey(), 100.0 * pair.getValue() / Math.max(1, all))));
        }
        return text.toString();
    }

    private static String name(net.minecraft.world.level.block.state.BlockState state) {
        return state == null ? "none" : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    private static int topVoxel(FarColumn column, int cell) {
        for (int s = column.sections.size() - 1; s >= 0; s--) {
            LevelChunkSection section = column.sections.get(s);
            if (section == null) continue;
            for (int y = 15; y >= 0; y--) if (!section.getBlockState(cell & 15, y, cell >> 4).isAir()) return s * 16 + y;
        }
        return -1;
    }

    private static double top(FarColumn column, int cell, int level) {
        int voxel = topVoxel(column, cell);
        return voxel < 0 ? Double.NaN : ((long) column.bottom * 16 + voxel + 1) * (1 << level) - Short.toUnsignedInt(column.drops[cell]) / (double) Far.DROP_UNIT;
    }

    private static net.minecraft.world.level.block.state.BlockState topBlock(FarColumn column, int cell) {
        int voxel = topVoxel(column, cell);
        return voxel < 0 ? null : column.sections.get(voxel >> 4).getBlockState(cell & 15, voxel & 15, cell >> 4);
    }

    /**
     * A stand-in for the server's tick, at its priority: every 50 ms the same few milliseconds of
     * work, timed, from the landing until the far terrain is made, to show how much the workers
     * crowd the processor: how late each one starts and how much longer than on an idle machine it takes.
     */
    private static final class Tick {
        private final LongArrayList late = new LongArrayList(), took = new LongArrayList();
        private final long idle;
        private volatile boolean running = true;
        private Thread thread;
        private long sink;

        Tick() {
            long[] times = new long[21];
            for (int i = 0; i < times.length; i++) times[i] = work();
            java.util.Arrays.sort(times);
            idle = times[times.length / 2];
        }

        private long work() {
            long start = System.nanoTime(), hash = sink;
            for (int i = 0; i < 2_000_000; i++) hash = hash * 31 + (i ^ hash >>> 7);
            sink = hash;
            return System.nanoTime() - start;
        }

        void start() {
            thread = Thread.ofPlatform().daemon().name("visit tick").start(() -> {
                long next = System.nanoTime();
                while (running) {
                    next += 50_000_000L;
                    long wait = next - System.nanoTime();
                    if (wait > 0) java.util.concurrent.locks.LockSupport.parkNanos(wait);
                    long started = System.nanoTime();
                    late.add(Math.max(0, started - next));
                    took.add(work());
                    if (System.nanoTime() - next > 50_000_000L) next = System.nanoTime();
                }
            });
        }

        void stop() throws InterruptedException { running = false; thread.join(); }

        /** Stops it without waiting, for a visit that failed before {@link #stop}. */
        void halt() { running = false; }

        @Override public String toString() {
            return String.format(Locale.ROOT, "tick stand-in (%d ticks): starts late p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, most %.1f ms; %.1f ms of work took p50 %.1f ms, p95 %.1f ms, p99 %.1f ms, most %.1f ms",
                    late.size(), at(late, 50), at(late, 95), at(late, 99), at(late, 100), idle / 1e6, at(took, 50), at(took, 95), at(took, 99), at(took, 100));
        }

        private static double at(LongArrayList values, int percent) {
            if (values.isEmpty()) return 0;
            long[] sorted = values.toLongArray();
            java.util.Arrays.sort(sorted);
            return sorted[Math.min(sorted.length - 1, sorted.length * percent / 100)] / 1e6;
        }
    }

    private static boolean inView(long key, int bx, int bz, double lookX, double lookZ) {
        int width = Far.width(Far.level(key));
        double cx = (Far.x(key) + 0.5) * width - bx, cz = (Far.z(key) + 0.5) * width - bz, length = Math.sqrt(cx * cx + cz * cz);
        return length < width || cx * lookX + cz * lookZ >= 0.5 * length;
    }

    /** As FarRenderer.priority orders a client's requests. */
    private static long priority(long key, int bx, int bz, double lookX, double lookZ, Map<Long, FarColumn> held) {
        int level = Far.level(key), width = Far.width(level);
        long x0 = (long) Far.x(key) * width, z0 = (long) Far.z(key) * width;
        long dx = Math.max(0, Math.max(x0 - bx, bx - (x0 + width))), dz = Math.max(0, Math.max(z0 - bz, bz - (z0 + width)));
        double behind = ViewOrder.later(x0 + width / 2.0 - bx, z0 + width / 2.0 - bz, lookX, lookZ, width);
        double later = level == 7 ? 1.5 : level == 8 ? 2.0 : 1.0;
        long order = (long) (Math.max(dx, dz) * 100 * behind * later) / width * 8 + level;
        int x = Far.x(key), z = Far.z(key);
        if (!Far.refined(level, x, z, bx, bz)) return order;
        int rings = Math.max(Math.abs(x - Far.column(bx, level)), Math.abs(z - Far.column(bz, level)));
        if (rings >= Far.hole(level) - 1) return order;
        return level <= 6 && !childrenReady(level, x, z, bx, bz, held) ? order : order + (1L << 32);
    }

    private static boolean childrenReady(int level, int x, int z, int bx, int bz, Map<Long, FarColumn> held) {
        for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
            int kx = 2 * x + dx, kz = 2 * z + dz;
            if (held.containsKey(Far.key(level - 1, kx, kz))) continue;
            if (!(Far.refined(level - 1, kx, kz, bx, bz) && childrenReady(level - 1, kx, kz, bx, bz, held))) return false;
        }
        return true;
    }
}
