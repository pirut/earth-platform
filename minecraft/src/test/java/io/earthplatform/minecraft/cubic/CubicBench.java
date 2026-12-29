package io.earthplatform.minecraft.cubic;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.CopernicusFill;
import io.earthplatform.geography.globe.CopernicusSource;
import io.earthplatform.geography.globe.Drainage;
import io.earthplatform.geography.globe.RemaElevation;
import io.earthplatform.geography.globe.RemaSource;
import io.earthplatform.geography.globe.RiverMap;
import io.earthplatform.geography.globe.SurfaceWaterSource;
import io.earthplatform.geography.globe.TerrariumTileSource;
import io.earthplatform.geography.globe.UsgsElevation;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthGenerator;
import io.earthplatform.minecraft.cubic.earth.EarthSettings;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Measures the cubic Earth world's server-side costs without a game: generating the cubes around a
 * player, making far-terrain columns at each level, and encoding cubes for saving and sending.
 * Prints timings and a fingerprint of everything generated, so a speed-up can be checked to leave
 * the world exactly as it was.
 *
 * <p>Off unless asked for: {@code EARTH_BENCH=<cache dir> ./gradlew test --tests '*CubicBench'}, with
 * optional {@code EARTH_BENCH_THREADS} (default 2, as the server's cube workers on four cores),
 * {@code EARTH_BENCH_FAR} (far columns timed per level, default 150), {@code EARTH_BENCH_LEVEL} (the finest far level timed, default 1) and {@code EARTH_BENCH_PLACE}
 * (a place name prefix), {@code EARTH_BENCH_AT} ({@code name,latitude,longitude} for a place of one's own) and
 * {@code EARTH_BENCH_BARE=1} (towns on bare-earth ground) and {@code EARTH_BENCH_STREAMS=0} (no streams from the elevation). The cache dir has the game's {@code earthplatform/cache} layout; the first
 * run downloads what it needs. {@code EARTH_BENCH_DETAIL=defaults} applies the current relief, shore
 * and forest switches to both synthetic generators; this is not a production world preset. Unset
 * keeps legacy synthetic generation. Alternatively, {@code EARTH_BENCH_WORLD=/absolute/path/to/generator.properties}
 * loads all saved Earth pins via {@link CubicSettings#open} from a temporary copy, offline, using
 * {@code EARTH_BENCH} as an isolated cache copy. A pinned city world also copies its sibling
 * {@code cities} directory, if present, without following links. It benchmarks the pinned home and cannot be combined
 * with synthetic world options (DETAIL, AT, PLACE, BARE, BARE_CACHE, STREAMS, 3DEP) or NEAR's background
 * prefetch. Both modes print near-cube p95. Results go to standard output.
 */
class CubicBench {
    private record Place(String name, double latitude, double longitude) {}

    private static final List<Place> PLACES = List.of(
            new Place("Yosemite Valley", 37.7240, -119.6365),
            new Place("Lake Tahoe", 38.9520, -120.1080),
            new Place("Amazon", -3.4653, -62.2159),
            new Place("Amazon tributaries", -3.3, -60.6),
            new Place("Tokyo", 35.6812, 139.7671),
            new Place("Mato Grosso", -11.8243, -55.5029));

    @org.junit.jupiter.api.io.TempDir Path temporary;

    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_BENCH", matches = ".+")
    void bench() throws Exception {
        String world = System.getenv("EARTH_BENCH_WORLD");
        if (System.getenv("EARTH_BENCH_AT") != null && System.getenv("EARTH_BENCH_PLACE") != null)
            throw new IllegalArgumentException("Choose EARTH_BENCH_AT or EARTH_BENCH_PLACE, not both");
        if (world == null) {
            run(null);
            return;
        }
        for (String option : List.of("DETAIL", "AT", "PLACE", "BARE", "BARE_CACHE", "STREAMS", "3DEP", "NEAR"))
            if (System.getenv("EARTH_BENCH_" + option) != null)
                throw new IllegalArgumentException("EARTH_BENCH_WORLD cannot be combined with EARTH_BENCH_" + option);
        Path pin = Path.of(world);
        Path cache = Path.of(System.getenv("EARTH_BENCH"));
        if (!pin.isAbsolute() || !Files.isRegularFile(pin) || !cache.isAbsolute() || !Files.isDirectory(cache))
            throw new IllegalArgumentException("WORLD must be an absolute properties file; BENCH must be an absolute isolated cache directory");
        Path copy = temporary.resolve("world");
        Files.createDirectory(copy);
        Files.copy(pin, copy.resolve("generator.properties"));
        Properties pins = new Properties();
        try (var input = Files.newInputStream(copy.resolve("generator.properties"))) {
            pins.load(input);
        }
        Path cities = pin.getParent().resolve("cities");
        if (!pins.getProperty("earth.cities", "").isEmpty() && Files.exists(cities, LinkOption.NOFOLLOW_LINKS)) {
            copyCities(cities, copy.resolve("cities"));
        }
        Path previousCache = CubicSettings.cacheFolderOverride;
        String previousOffline = System.getProperty("earthplatform.earth.offline");
        CubicSettings.resetForTests();
        CubicSettings.cacheFolderOverride = cache;
        System.setProperty("earthplatform.earth.offline", "true");
        try {
            System.out.printf(Locale.ROOT, "full pinned Earth world: %s (offline, seed 1234, pinned home; temporary properties copy)%n", pin);
            run(copy);
        } finally {
            CubicSettings.resetForTests();
            CubicSettings.cacheFolderOverride = previousCache;
            if (previousOffline == null) System.clearProperty("earthplatform.earth.offline");
            else System.setProperty("earthplatform.earth.offline", previousOffline);
        }
    }

    private static void copyCities(Path source, Path destination) throws IOException {
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("City cache must be a directory, not a link or file: " + source);
        }
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectory(destination.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                    throw new IOException("City cache contains a link or non-regular file: " + file);
                }
                Files.copy(file, destination.resolve(source.relativize(file)), LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void run(Path world) throws Exception {
        String detail = System.getenv("EARTH_BENCH_DETAIL");
        if (detail != null && !"defaults".equals(detail)) {
            throw new IllegalArgumentException("Unsupported EARTH_BENCH_DETAIL '" + detail + "'; expected defaults or unset");
        }
        String relief = detail == null ? "" : CubicSettings.reliefSetting();
        String shore = detail == null ? "" : CubicSettings.shoreSetting();
        String forest = detail == null ? "" : CubicSettings.forestSetting();
        if (detail != null) System.out.printf(Locale.ROOT,
                "synthetic detail defaults (three switches only, bootstrap + near/far): relief=%s, shore=%s, forest=%s%n",
                relief.isEmpty() ? "off" : relief, shore.isEmpty() ? "off" : shore, forest.isEmpty() ? "off" : forest);
        Path cache = Path.of(System.getenv("EARTH_BENCH"));
        int threads = Integer.parseInt(System.getenv().getOrDefault("EARTH_BENCH_THREADS", "2"));
        int farPerLevel = Integer.parseInt(System.getenv().getOrDefault("EARTH_BENCH_FAR", "150"));
        String only = System.getenv().getOrDefault("EARTH_BENCH_PLACE", "").toLowerCase(Locale.ROOT);
        boolean bare = "1".equals(System.getenv("EARTH_BENCH_BARE"));
        // EARTH_BENCH_BARE_CACHE=0 works out every bare-earth field afresh, as a first visit does.
        boolean bareCache = !"0".equals(System.getenv("EARTH_BENCH_BARE_CACHE"));
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HolderLookup.Provider lookup = VanillaRegistries.createLookup();
        MappedRegistry<Biome> biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.BIOME).listElements().forEach(holder ->
                biomes.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        // Vanilla's block and biome tags, as a world has them: trees ask for the soil they stand on (without these no
        // tree passed its footing and the far trees were never drawn), and the cover rules ask biomes' kinds.
        if (!"0".equals(System.getenv("EARTH_BENCH_TAGS"))) {
            String jar = System.getProperty("earthplatform.test.minecraftJar").replace("-merged.jar", "-client-extra-aka-minecraft-resources.jar");
            bindTags(jar, "block", net.minecraft.core.registries.BuiltInRegistries.BLOCK);
            bindTagsAfter = () -> { try { bindTags(jar, "worldgen/biome", biomes); } catch (java.io.IOException e) { throw new RuntimeException(e); } };
        }
        // The mod's own biomes, from its data pack.
        for (String name : List.of("glacial_lake")) {
            try (var in = CubicBench.class.getResourceAsStream("/data/earthplatform/worldgen/biome/" + name + ".json")) {
                var json = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in));
                Biome biome = Biome.DIRECT_CODEC.parse(net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, lookup), json).getOrThrow();
                biomes.register(net.minecraft.resources.ResourceKey.create(Registries.BIOME, net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("earthplatform", name)),
                        biome, RegistrationInfo.BUILT_IN);
            }
        }
        if (bindTagsAfter != null) bindTagsAfter.run();
        TerrariumTileSource tiles = null;
        WorldCoverSource cover = null;
        ClimateSource climate = null;
        BareEarth bareEarth = null;
        RiverMap rivers = null;
        if (world == null) {
            // Synthetic legacy source stack: the Copernicus fill, 3DEP, REMA and traced rivers too.
            CopernicusSource copernicus = new CopernicusSource(CopernicusSource.AWS_COPERNICUS, cache.resolve(CopernicusSource.DATASET_ID), true, 12, 8, Duration.ofSeconds(30));
            TerrariumTileSource[] source = new TerrariumTileSource[1];
            tiles = new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache.resolve(TerrariumTileSource.DATASET_ID),
                    true, CubicSettings.tilesKept(), 16, Duration.ofSeconds(20), List.of(new CopernicusFill(copernicus, (z, x, y) -> source[0].cleaned(z, x, y), 512),
                            new UsgsElevation(UsgsElevation.AWS_3DEP, cache.resolve(UsgsElevation.DATASET_ID), true, CubicSettings.blocksKept(), 6, Duration.ofSeconds(30), UsgsElevation.Reading.valueOf(System.getenv().getOrDefault("EARTH_BENCH_3DEP", "GRADED"))),
                            new RemaElevation(new RemaSource(RemaSource.AWS_REMA, cache.resolve(RemaSource.DATASET_ID), true, CubicSettings.blocksKept(), 6, Duration.ofSeconds(30)))));
            source[0] = tiles;
            cover = new WorldCoverSource(WorldCoverSource.AWS_WORLDCOVER, cache.resolve(WorldCoverSource.DATASET_ID), true, 48, 8, Duration.ofSeconds(30));
            climate = new ClimateSource(ClimateSource.CHELSA, cache.resolve(ClimateSource.DATASET_ID), true, 320, 8, Duration.ofSeconds(30));
            SurfaceWaterSource water = new SurfaceWaterSource(SurfaceWaterSource.JRC_GSW, cache.resolve(SurfaceWaterSource.DATASET_ID), true,
                    96, 4, Duration.ofSeconds(30));
            // EARTH_BENCH_STREAMS=0 leaves out the streams traced from the elevation's valleys, as worlds made before them.
            rivers = "0".equals(System.getenv("EARTH_BENCH_STREAMS")) ? new RiverMap(water, 256)
                    : new RiverMap(water, new Drainage(new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache.resolve(TerrariumTileSource.DATASET_ID), true, 64, 16, Duration.ofSeconds(20)),
                            new ClimateSource(ClimateSource.CHELSA, cache.resolve(ClimateSource.DATASET_ID), true, 32, 8, Duration.ofSeconds(30))::precipitation, 24), 256);
            bareEarth = bare ? new BareEarth(tiles, cover, bareCache ? cache.resolve(BareEarth.ID) : null) : null;
        }
        MessageDigest all = MessageDigest.getInstance("SHA-256");
        List<Place> places = world == null ? PLACES : List.of(new Place("pinned home", 0, 0));
        String at = System.getenv("EARTH_BENCH_AT");
        if (at != null) {
            String[] parts = at.split(",", -1);
            if (parts.length != 3 || parts[0].isBlank())
                throw new IllegalArgumentException("EARTH_BENCH_AT must be name,latitude,longitude");
            double latitude = Double.parseDouble(parts[1]), longitude = Double.parseDouble(parts[2]);
            if (!Double.isFinite(latitude) || Math.abs(latitude) > 90 || !Double.isFinite(longitude) || Math.abs(longitude) > 180)
                throw new IllegalArgumentException("EARTH_BENCH_AT coordinates out of range");
            places = List.of(new Place(parts[0], latitude, longitude));
        }
        for (Place place : places) {
            if (!only.isEmpty() && !place.name.toLowerCase(Locale.ROOT).startsWith(only)) continue;
            EarthSettings settings = EarthSettings.at(place.latitude, place.longitude);
            EarthGenerator warm = world == null ? new EarthGenerator(1234L, biomes, settings, tiles, cover, climate, null, rivers, bareEarth)
                    : openWorld(world, biomes);
            if (detail != null) applyDetail(warm, relief, shore, forest);
            int[] home = world == null ? warm.arrival() : warm.block(warm.settings().latitude(), warm.settings().longitude());
            var fetched = io.earthplatform.geography.globe.Downloads.totals();
            long t0 = System.nanoTime();
            // As /cubes goto does: the data about the landing, then the rest while the cubes are made.
            boolean near = System.getenv("EARTH_BENCH_NEAR") != null;
            if (near) warm.prepareNear(home[0], home[1]); else warm.prepare(home[0], home[1]);
            System.out.printf(Locale.ROOT, "%n== %s (block %d, %d)%nprepare (data fetch): %.0f ms, %s%n", place.name, home[0], home[1], ms(t0),
                    io.earthplatform.geography.globe.Downloads.since(fetched));
            fetched = io.earthplatform.geography.globe.Downloads.totals();
            // The rest of a /cubes goto's wait: the search for a landing spot, as for a famous place.
            var landing = CubicEvents.class.getDeclaredMethod("landing", io.earthplatform.minecraft.cubic.gen.CubeGenerator.class, int[].class, int.class, boolean.class);
            landing.setAccessible(true);
            t0 = System.nanoTime();
            int[] spot = (int[]) landing.invoke(null, warm, home, 2048, true);
            System.out.printf(Locale.ROOT, "landing spot (%d, %d): %.0f ms, %s%n", spot[0], spot[1], ms(t0), io.earthplatform.geography.globe.Downloads.since(fetched));
            if (near) {
                long landed = System.nanoTime();
                var before = io.earthplatform.geography.globe.Downloads.totals();
                Thread.ofVirtual().start(() -> {
                    warm.prepare(home[0], home[1]);
                    System.out.printf(Locale.ROOT, "far data: %.0f ms after landing, %s%n", ms(landed), io.earthplatform.geography.globe.Downloads.since(before));
                });
            }

            // Cubes around a player standing on the ground, as the server loads them.
            EarthGenerator gen = world == null ? new EarthGenerator(1234L, biomes, settings, tiles, cover, climate, null, rivers, bareEarth)
                    : openWorld(world, biomes);
            if (detail != null) applyDetail(gen, relief, shore, forest);
            int ground = gen.surfaceY(home[0], home[1]);
            int cx = home[0] >> 4, cy = (ground + 2) >> 4, cz = home[1] >> 4;
            CubeOffsets offsets = CubeOffsets.of(Cubic.MAX_HORIZONTAL_RADIUS, Cubic.VERTICAL_RADIUS);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<LevelChunkSection>> futures = new ArrayList<>();
            boolean cpuAvailable = CPU.isCurrentThreadCpuTimeSupported() && CPU.isThreadCpuTimeEnabled();
            long[] cpuTook = new long[offsets.size()];
            long[] took = new long[offsets.size()];
            long gc0 = gcMillis();
            t0 = System.nanoTime();
            for (int i = 0; i < offsets.size(); i++) {
                int x = cx + offsets.dx(i), y = cy + offsets.dy(i), z = cz + offsets.dz(i);
                int index = i;
                futures.add(pool.submit(() -> {
                    long start = System.nanoTime(), cpu0 = cpuAvailable ? CPU.getCurrentThreadCpuTime() : -1;
                    LevelChunkSection section = gen.generate(x, y, z);
                    took[index] = System.nanoTime() - start;
                    long cpu1 = cpuAvailable ? CPU.getCurrentThreadCpuTime() : -1;
                    cpuTook[index] = cpu0 >= 0 && cpu1 >= cpu0 ? cpu1 - cpu0 : -1;
                    return section;
                }));
            }
            List<LevelChunkSection> cubes = new ArrayList<>(futures.size());
            for (Future<LevelChunkSection> future : futures) cubes.add(future.get());
            double wall = ms(t0);
            long cubeCpu = 0;
            boolean cpuValid = cpuAvailable;
            for (long nanos : cpuTook) {
                if (nanos < 0) cpuValid = false;
                else cubeCpu += nanos;
            }
            if (System.getenv("EARTH_BENCH_DEPTH") != null) depths(gen, offsets, cx, cy, cz, cubes, took);
            System.out.printf(Locale.ROOT, "cubes: %d in %.0f ms on %d threads = %.0f cubes/s (%.3f ms per cube per thread, cpu %.3f ms), gc %d ms%n",
                    cubes.size(), wall, threads, cubes.size() / wall * 1000, wall * threads / cubes.size(), cpuValid ? cubeCpu / 1e6 / cubes.size() : Double.NaN, gcMillis() - gc0);
            if (took.length > 0) {
                long[] sorted = took.clone();
                java.util.Arrays.sort(sorted);
                int p95 = (int) Math.ceil(sorted.length * 0.95) - 1;
                System.out.printf(Locale.ROOT, "near individual cube p95: %.3f ms (%d cubes, nearest rank)%n",
                        sorted[p95] / 1e6, sorted.length);
                if (cpuValid) {
                    long[] cpuSorted = cpuTook.clone();
                    java.util.Arrays.sort(cpuSorted);
                    System.out.printf(Locale.ROOT, "near individual CPU p95: %.3f ms (%d cubes, nearest rank)%n",
                            cpuSorted[p95] / 1e6, cpuSorted.length);
                } else {
                    System.out.println("near individual CPU p95: unavailable");
                }
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long bytes = 0, nonEmpty = 0;
            for (LevelChunkSection section : cubes) {
                byte[] data = CubeCodec.sectionBytes(section);
                fingerprint(digest, section);
                bytes += data.length;
                if (!section.hasOnlyAir()) nonEmpty++;
            }
            byte[] cubeHash = digest.digest();
            all.update(cubeHash);
            System.out.printf(Locale.ROOT, "cube network bytes: %d total, %.0f per cube, %d not empty; fingerprint %s%n",
                    bytes, bytes / (double) cubes.size(), nonEmpty, HexFormat.of().formatHex(cubeHash, 0, 8));

            // Saving and loading: NBT encode, compress, decode.
            CubeCodec codec = new CubeCodec(biomes);
            t0 = System.nanoTime();
            List<CompoundTag> tags = new ArrayList<>();
            for (int i = 0; i < 1000 && i < cubes.size(); i++) tags.add(codec.write(new Cube(0, i, 0, cubes.get(i)), lookup));
            double write = ms(t0);
            t0 = System.nanoTime();
            for (CompoundTag tag : tags) codec.read(tag);
            double read = ms(t0);
            CompoundTag region = new CompoundTag();
            for (int i = 0; i < tags.size(); i++) region.put(Integer.toString(i), tags.get(i));
            java.io.ByteArrayOutputStream compressed = new java.io.ByteArrayOutputStream();
            t0 = System.nanoTime();
            NbtIo.writeCompressed(region, compressed);
            double deflate = ms(t0);
            System.out.printf(Locale.ROOT, "codec per cube: write %.3f ms, read %.3f ms, compress %.3f ms, %.0f bytes compressed%n",
                    write / tags.size(), read / tags.size(), deflate / tags.size(), compressed.size() / (double) tags.size());

            // Far columns, nearest first at each level, as a client asks for them. EARTH_BENCH_FAR_WORKERS=1 makes them
            // as the server does, more at once while they wait on downloads.
            io.earthplatform.minecraft.cubic.far.FarWorkers farWorkers = "1".equals(System.getenv("EARTH_BENCH_FAR_WORKERS"))
                    ? new io.earthplatform.minecraft.cubic.far.FarWorkers("bench far", threads, 4 * threads) : null;
            MessageDigest farDigest = MessageDigest.getInstance("SHA-256");
            double farTotal = 0;
            long farCount = 0;
            for (int level = Integer.parseInt(System.getenv().getOrDefault("EARTH_BENCH_LEVEL", "" + Far.MIN_LEVEL)); level <= Integer.parseInt(System.getenv().getOrDefault("EARTH_BENCH_LEVEL_MAX", "" + Far.MAX_LEVEL)); level++) {
                int lv = level;
                LongArrayList keys = new LongArrayList();
                Far.around(home[0], home[1], key -> { if (Far.level(key) == lv) keys.add(key); });
                int px = Far.column(home[0], level), pz = Far.column(home[1], level);
                keys.sort((a, b) -> Long.compare(distance(a, px, pz), distance(b, px, pz)));
                int n = Math.min(farPerLevel, keys.size());
                List<Future<FarColumn>> made = new ArrayList<>();
                java.util.concurrent.atomic.AtomicLong farCpu = new java.util.concurrent.atomic.AtomicLong();
                t0 = System.nanoTime();
                for (int i = 0; i < n; i++) {
                    long key = keys.getLong(i);
                    java.util.concurrent.Callable<FarColumn> job = () -> {
                        long cpu0 = CPU.getCurrentThreadCpuTime();
                        FarColumn column = new FarColumn();
                        if ("1".equals(System.getenv("EARTH_BENCH_COMPACT"))) gen.farColumnCompact(Far.level(key), Far.x(key), Far.z(key), column);
                        else gen.farColumn(Far.level(key), Far.x(key), Far.z(key), column);
                        farCpu.addAndGet(CPU.getCurrentThreadCpuTime() - cpu0);
                        return column;
                    };
                    if (farWorkers == null) made.add(pool.submit(job));
                    else {
                        java.util.concurrent.FutureTask<FarColumn> task = new java.util.concurrent.FutureTask<>(job);
                        farWorkers.execute(task);
                        made.add(task);
                    }
                }
                long farBytes = 0, sections = 0;
                MessageDigest levelDigest = MessageDigest.getInstance("SHA-256");
                for (Future<FarColumn> future : made) {
                    FarColumn column = future.get();
                    for (MessageDigest each : new MessageDigest[] {farDigest, levelDigest}) {
                        each.update(java.nio.ByteBuffer.allocate(4).putInt(column.bottom).array());
                        for (short drop : column.drops) each.update((byte) drop);
                        // Columns sent as runs alone: their runs, blocks and biomes too, so the fingerprint covers what a player sees.
                        if (column.packet != null && "1".equals(System.getenv("EARTH_BENCH_RUNS"))) packetPrint(each, column.packet);
                    }
                    for (LevelChunkSection section : column.sections) {
                        if (section != null) {
                            fingerprint(farDigest, section);
                            fingerprint(levelDigest, section);
                            farBytes += CubeCodec.sectionBytes(section).length;
                        }
                        sections++;
                    }
                }
                double levelWall = ms(t0);
                farTotal += levelWall / n * keys.size() * threads;
                if (farWorkers != null) System.out.printf(Locale.ROOT, "far level %d: %.1f s, %d at once at the end%n", level, levelWall / 1000, farWorkers.allowed());
                farCount += keys.size();
                System.out.printf(Locale.ROOT, "far level %d: %d of %d columns, %.2f ms per column per thread (cpu %.2f ms), %.1f sections and %.0f bytes per column; fingerprint %s%n",
                        level, n, keys.size(), levelWall * threads / n, farCpu.get() / 1e6 / n, sections / (double) n, farBytes / (double) n,
                        HexFormat.of().formatHex(levelDigest.digest(), 0, 8));
            }
            byte[] farHash = farDigest.digest();
            all.update(farHash);
            System.out.printf(Locale.ROOT, "far: about %.0f s of one thread for all %d columns; fingerprint %s%n",
                    farTotal / 1000, farCount, HexFormat.of().formatHex(farHash, 0, 8));
            pool.shutdown();
            if (farWorkers != null) farWorkers.shutdownNow();
            warm.detach();
            gen.detach();
        }
        if (world == null) System.out.printf(Locale.ROOT, "%nelevation %s%nland cover %s%nclimate %s%n",
                tiles.stats(), cover.stats(), climate.stats());
        else reportWorldSources();
        System.out.printf(Locale.ROOT, "fingerprint of everything: %s%n", HexFormat.of().formatHex(all.digest(), 0, 8));
    }

    private static EarthGenerator openWorld(Path world, net.minecraft.core.Registry<Biome> biomes) {
        var generator = CubicSettings.open(world, 1234L, biomes);
        if (!(generator instanceof EarthGenerator earth))
            throw new IllegalArgumentException("EARTH_BENCH_WORLD must pin an Earth generator");
        return earth;
    }

    /** Report nested sources too: offline failures can otherwise be swallowed by fallback generation. */
    private static void reportWorldSources() throws Exception {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object, Boolean>());
        List<String> failures = new ArrayList<>();
        for (var field : CubicSettings.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            reportSource(field.get(null), field.getName(), seen, failures);
        }
        var warned = TerrariumTileSource.class.getDeclaredField("WARNED");
        warned.setAccessible(true);
        if (!((java.util.Set<?>) warned.get(null)).isEmpty()) failures.add("elevation warnings: " + warned.get(null));
        if (!failures.isEmpty()) throw new IllegalStateException("Offline source failures: " + failures);
    }

    private static void reportSource(Object source, String name, java.util.Set<Object> seen, List<String> failures) throws Exception {
        if (source == null || !seen.add(source)) return;
        if (source instanceof java.util.Map<?, ?> map) {
            for (var entry : map.entrySet()) reportSource(entry.getValue(), name + "/" + entry.getKey(), seen, failures);
            return;
        }
        // Path is Iterable too; only recurse into actual collections to avoid infinite recursion.
        if (source instanceof java.util.Collection<?> items) {
            int i = 0;
            for (Object item : items) reportSource(item, name + "/" + i++, seen, failures);
            return;
        }
        if (source instanceof Object[] array) {
            for (int i = 0; i < array.length; i++) reportSource(array[i], name + "/" + i, seen, failures);
            return;
        }
        for (Class<?> type = source.getClass(); type != null
                && type.getPackageName().equals("io.earthplatform.geography.globe"); type = type.getSuperclass()) {
            for (var field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                Object value = field.get(source);
                String key = name + "/" + field.getName();
                if (value instanceof java.util.concurrent.atomic.AtomicLong counter) {
                    long count = counter.get();
                    System.out.printf(Locale.ROOT, "offline source %s=%d%n", key, count);
                    if (count != 0 && (field.getName().equals("failures") || field.getName().equals("downloads"))) failures.add(key + "=" + count);
                }
                if (field.getName().equals("allowNetwork") && Boolean.TRUE.equals(value)) failures.add(key + "=true");
                // Do not recurse into memory tiles, futures or JDK internals.
                if (value != null && !(value instanceof java.util.Map<?, ?>) && (field.getName().equals("layers") || value.getClass().getPackageName().equals("io.earthplatform.geography.globe")))
                    reportSource(value, key, seen, failures);
            }
        }
    }

    /** Blocks by registry id and biomes by name, so the print is the same in every run. */
    private static Biome standIn(Biome like) {
        return new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0).downfall(0.5f).specialEffects(like.getSpecialEffects())
                .mobSpawnSettings(like.getMobSettings()).generationSettings(like.getGenerationSettings()).build();
    }

    private static void fingerprint(MessageDigest digest, LevelChunkSection section) {
        byte[] ids = new byte[4096 * 2];
        for (int i = 0; i < 4096; i++) {
            int id = net.minecraft.world.level.block.Block.getId(section.getBlockState(i & 15, i >> 8, i >> 4 & 15));
            ids[2 * i] = (byte) id; ids[2 * i + 1] = (byte) (id >> 8);
        }
        digest.update(ids);
        for (int i = 0; i < 64; i++) {
            digest.update(section.getBiomes().get(i & 3, i >> 4, i >> 2 & 3).unwrapKey().orElseThrow().location().toString()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static void applyDetail(EarthGenerator gen, String relief, String shore, String forest) {
        if (EarthGenerator.RELIEF_V1.equals(relief)) gen.enableReliefV1();
        else if (EarthGenerator.RELIEF_V2.equals(relief)) gen.enableReliefV2();
        if (EarthGenerator.SHORE_V1.equals(shore)) gen.enableShoreV1();
        if (EarthGenerator.FOREST_V1.equals(forest)) gen.enableForestV1();
        else if (EarthGenerator.FOREST_V2.equals(forest)) gen.enableForestV2();
        else if (!forest.isEmpty()) throw new IllegalArgumentException("Unknown forest version '" + forest + "'");
    }

    private static Runnable bindTagsAfter;

    /** Binds vanilla's tags of one kind from the game jar onto a registry, following tags that name tags. */
    private static <T> void bindTags(String merged, String kind, net.minecraft.core.Registry<T> registry) throws java.io.IOException {
        java.util.Map<String, List<String>> raw = new java.util.TreeMap<>();
        try (var jar = new java.util.zip.ZipFile(merged)) {
            String root = "data/minecraft/tags/" + kind + "/";
            for (var entries = jar.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (!entry.getName().startsWith(root) || !entry.getName().endsWith(".json")) continue;
                List<String> values = new ArrayList<>();
                try (var in = new java.io.InputStreamReader(jar.getInputStream(entry))) {
                    for (var value : com.google.gson.JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("values"))
                        values.add(value.isJsonObject() ? value.getAsJsonObject().get("id").getAsString() : value.getAsString());
                }
                raw.put("minecraft:" + entry.getName().substring(root.length(), entry.getName().length() - 5), values);
            }
        }
        if (raw.isEmpty()) throw new java.io.IOException("no " + kind + " tags in " + merged);
        java.util.Map<net.minecraft.tags.TagKey<T>, List<net.minecraft.core.Holder<T>>> tags = new java.util.HashMap<>();
        for (String name : raw.keySet()) {
            List<net.minecraft.core.Holder<T>> members = new ArrayList<>();
            java.util.ArrayDeque<String> open = new java.util.ArrayDeque<>(List.of("#" + name));
            java.util.Set<String> seen = new java.util.HashSet<>();
            while (!open.isEmpty()) {
                String next = open.pop();
                if (!seen.add(next)) continue;
                if (next.startsWith("#")) open.addAll(raw.getOrDefault(next.substring(1), List.of()));
                else registry.getHolder(net.minecraft.resources.ResourceLocation.parse(next)).ifPresent(members::add);
            }
            tags.put(net.minecraft.tags.TagKey.create(registry.key(), net.minecraft.resources.ResourceLocation.parse(name)), members);
        }
        ((MappedRegistry<T>) registry).bindTags(tags);
    }

    private static void packetPrint(MessageDigest digest, io.earthplatform.minecraft.cubic.gen.FarSurfacePacket packet) {
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(8);
        for (int cell = 0; cell < 256; cell++) {
            for (int run = packet.firstRun(cell); run < packet.afterLastRun(cell); run++) {
                buffer.clear();
                buffer.putInt(packet.runEnd(run)).putInt(net.minecraft.world.level.block.Block.getId(packet.runState(run)));
                digest.update(buffer.array());
            }
            digest.update((byte) 0xff);
        }
        for (int i = 0; i < 16; i++) digest.update(packet.biome((i & 3) * 4, (i >> 2) * 4).unwrapKey().orElseThrow().location().toString()
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static long distance(long key, int px, int pz) {
        long dx = Far.x(key) - px, dz = Far.z(key) - pz;
        return dx * dx + dz * dz;
    }

    /**
     * EARTH_BENCH_DEPTH=1: how the cubes around a player standing on the ground split between air above the ground,
     * the ground itself and rock buried under it (below the lowest ground of its own and the four next columns), with
     * generation time, faces a client would mesh (between solid and open blocks) and sent bytes for each.
     */
    private static void depths(EarthGenerator gen, CubeOffsets offsets, int cx, int cy, int cz, List<LevelChunkSection> cubes, long[] took) {
        String[] names = {"above ground", "ground band", "buried"};
        long[] count = new long[3], nanos = new long[3], faces = new long[3], bytes = new long[3];
        long[] nearCount = new long[3];
        java.util.Map<Long, Integer> lowest = new java.util.HashMap<>(), highest = new java.util.HashMap<>();
        for (int i = 0; i < cubes.size(); i++) {
            int x = cx + offsets.dx(i), y = cy + offsets.dy(i), z = cz + offsets.dz(i);
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (int[] d : new int[][]{{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int bx = x + d[0], bz = z + d[1];
                long column = ((long) bx << 32) | (bz & 0xffffffffL);
                if (!lowest.containsKey(column)) {
                    int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
                    for (int u = 0; u < 16; u++) for (int v = 0; v < 16; v++) {
                        int g = gen.surfaceY((bx << 4) + u, (bz << 4) + v);
                        lo = Math.min(lo, g);
                        hi = Math.max(hi, gen.skyTopY((bx << 4) + u, (bz << 4) + v));
                    }
                    lowest.put(column, lo);
                    highest.put(column, hi);
                }
                low = Math.min(low, lowest.get(column));
                if (d[0] == 0 && d[1] == 0) high = highest.get(column);
            }
            int kind = (y << 4) > high ? 0 : (y << 4) + 15 < low - 16 ? 2 : 1;
            LevelChunkSection section = cubes.get(i);
            count[kind]++;
            nanos[kind] += took[i];
            bytes[kind] += CubeCodec.sectionBytes(section).length;
            faces[kind] += openFaces(section);
            int dx = offsets.dx(i), dy = offsets.dy(i), dz = offsets.dz(i);
            if (dx * dx + dz * dz <= 2 * 2 + 2 && Math.abs(dy) <= Cubic.VERTICAL_RADIUS) nearCount[kind]++;
        }
        long allNanos = nanos[0] + nanos[1] + nanos[2], allFaces = faces[0] + faces[1] + faces[2], all = count[0] + count[1] + count[2];
        for (int k = 0; k < 3; k++) {
            System.out.printf(Locale.ROOT, "  %-12s %5d cubes (%2.0f%%), generation %6.0f ms (%2.0f%%), %.2f ms each, open faces %8d (%2.0f%%), %8d bytes; within 2 cubes across: %d%n",
                    names[k], count[k], 100.0 * count[k] / all, nanos[k] / 1e6, 100.0 * nanos[k] / allNanos, nanos[k] / 1e6 / Math.max(1, count[k]),
                    faces[k], 100.0 * faces[k] / Math.max(1, allFaces), bytes[k], nearCount[k]);
        }
    }

    /** Faces between a solid block and an open one inside a cube: about what a client would mesh. */
    private static long openFaces(LevelChunkSection section) {
        if (section.hasOnlyAir()) return 0;
        boolean[] solid = new boolean[4096];
        for (int i = 0; i < 4096; i++) solid[i] = section.getBlockState(i & 15, i >> 8, i >> 4 & 15).canOcclude();
        long faces = 0;
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, z = i >> 4 & 15, y = i >> 8;
            if (x < 15 && solid[i] != solid[i + 1]) faces++;
            if (z < 15 && solid[i] != solid[i + 16]) faces++;
            if (y < 15 && solid[i] != solid[i + 256]) faces++;
        }
        return faces;
    }

    /** CPU time of the thread doing the work, which other processes on a shared machine leave alone. */
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();

    private static double ms(long start) { return (System.nanoTime() - start) / 1e6; }

    private static long gcMillis() {
        long total = 0;
        for (var bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) total += Math.max(0, bean.getCollectionTime());
        return total;
    }
}
