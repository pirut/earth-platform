package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Opt-in: writes what harbours are made of once the city is laid, for pictures and counts. It downloads Earth and map data,
 * so no test runs it. {@code -Dshore.backwards=true} asks from the last row to the first. {@code java ... HarbourSurvey <folder> <size> <city style|original|none> <v1|v2> <level,level...> <name,lat,lon>...}
 * writes {@code <folder>/raw/<name>-<style>-<pin>-<level>.bin} from finished cubes (level 0) or far columns.
 */
final class HarbourSurvey {
    private static final int LOW = 32, HIGH = 80;
    private static final Map<String, Integer> NAMES = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT = new AtomicInteger();

    private HarbourSurvey() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        Files.createDirectories(root.resolve("raw"));
        Files.createDirectories(root.resolve("cities"));
        int size = Integer.parseInt(args[1]);
        Field cache = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        cache.setAccessible(true);
        cache.set(null, root.resolve("cache"));
        EarthShorelineTest.bootRegistries();
        boolean cities = !args[2].equals("none");
        boolean today = args[2].equals("horizon-v3") || args[2].equals("streets-v4");
        if (today) System.setProperty("earthplatform.earth.cityStyle", args[2]);
        for (String pin : args[3].split(",")) {
            Path world = Files.createTempDirectory("harbour-survey");
            Files.createSymbolicLink(world.resolve("cities"), root.resolve("cities"));
            CubicSettings.pinEarth(world, EarthSettings.at(EarthSettings.DEFAULT_LATITUDE, EarthSettings.DEFAULT_LONGITUDE), "", cities);
            // New worlds never get the older styles, so their pin is written as an old world's file has it.
            if (cities && !today) {
                Path file = world.resolve("generator.properties");
                String style = args[2].equals("original") ? "" : "earth.cityStyle=" + args[2];
                Files.write(file, Files.readAllLines(file).stream().map(line -> line.startsWith("earth.cityStyle=") ? style : line).toList());
            }
            EarthGenerator earth = (EarthGenerator) CubicSettings.open(world, 1234L, EarthShorelineTest.biomes);
            if (pin.equals("v2")) earth.enableShoreV2(); else earth.enableShoreV1();
            CitySource map = cities ? new CitySource(world, earth.grid(), true) : null;
            for (int k = 5; k < args.length; k++) for (String level : args[4].split(",")) {
                String[] place = args[k].split(",");
                write(earth, map, root.resolve("raw").resolve(place[0] + "-" + args[2] + "-" + pin + "-" + level + ".bin"),
                        Double.parseDouble(place[1]), Double.parseDouble(place[2]), size, Integer.parseInt(level), place[0] + " " + pin);
            }
        }
        System.exit(0);
    }

    private static void write(EarthGenerator earth, CitySource map, Path out, double lat, double lon, int size, int level, String name) throws Exception {
        int[] centre = earth.block(lat, lon);
        int v = 1 << level, chunk = 16 * v, chunks = size / chunk, n = chunks * 16;
        int cx0 = Math.floorDiv(centre[0] - size / 2, 256) * 256 / chunk, cz0 = Math.floorDiv(centre[1] - size / 2, 256) * 256 / chunk;
        short[][] numbers = new short[6][n * n];
        int[][] marks = new int[3][n * n];
        long start = System.nanoTime();
        rows(chunks, j -> {
            for (int i = 0; i < chunks; i++) {
                int cx = cx0 + i, cz = cz0 + j;
                LevelChunkSection[] cubes = new LevelChunkSection[(HIGH - LOW) / 16];
                FarColumn far = null;
                if (level == 0) for (int c = 0; c < cubes.length; c++) cubes[c] = earth.generate(cx, LOW / 16 + c, cz);
                else {
                    far = new FarColumn();
                    earth.farColumn(level, cx, cz, far);
                    if (far.sections.isEmpty() && far.packet != null) far.sections.addAll(far.packet.materialize(EarthShorelineTest.biomes.asHolderIdMap()));
                }
                var flags = map == null ? null : map.query(cx * chunk, cz * chunk, chunk, true).waterfront();
                int[] at = new int[2];
                for (int q = 0; q < 256; q++) {
                    int k = (j * 16 + (q >> 4)) * n + i * 16 + (q & 15), x = cx * chunk + (q & 15) * v + v / 2, z = cz * chunk + (q >> 4) * v + v / 2;
                    int top = Short.MIN_VALUE, water = Short.MIN_VALUE, bed = Short.MIN_VALUE;
                    BlockState first = Blocks.AIR.defaultBlockState(), floor = first;
                    for (int y = HIGH - v; y >= LOW; y -= v) {
                        BlockState s;
                        if (far == null) s = cubes[(y - LOW) >> 4].getBlockState(q & 15, y & 15, q >> 4);
                        else {
                            int row = (y >> level) - far.bottom * 16;
                            LevelChunkSection cube = row < 0 || row >> 4 >= far.sections.size() ? null : far.sections.get(row >> 4);
                            s = cube == null ? Blocks.AIR.defaultBlockState() : cube.getBlockState(q & 15, row & 15, q >> 4);
                        }
                        if (s.isAir()) continue;
                        if (top == Short.MIN_VALUE) { top = y + v - 1; first = s; }
                        boolean wet = !s.getFluidState().isEmpty();
                        if (wet && water == Short.MIN_VALUE) water = y + v - 1;
                        if (!wet && s.blocksMotion() && (water != Short.MIN_VALUE || first == s)) {
                            bed = y + v - 1;
                            floor = s;
                            if (water != Short.MIN_VALUE || y < 58) break;
                        }
                    }
                    earth.farGround(level, x, z, at);
                    numbers[0][k] = (short) top; numbers[1][k] = (short) water; numbers[2][k] = (short) bed;
                    numbers[3][k] = (short) at[0]; numbers[4][k] = (short) Math.max(-30000, at[1]);
                    numbers[5][k] = (short) (far == null ? 0 : far.drops[q]);
                    marks[0][k] = name(first) | name(floor) << 16;
                    marks[1][k] = earth.cover(x, z, v);
                    marks[2][k] = flags == null ? 0 : flags.flags(x, z);
                }
            }
        });
        double seconds = (System.nanoTime() - start) / 1e9;
        String[] names = new String[NEXT.get()];
        NAMES.forEach((block, id) -> { if (id < names.length) names[id] = block; });
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out)))) {
            o.writeInt(n); o.writeInt(cx0 * chunk); o.writeInt(cz0 * chunk);
            o.writeUTF(String.join(",", names));
            for (short[] part : numbers) for (short a : part) o.writeShort(a);
            for (int[] part : marks) for (int a : part) o.writeInt(a);
        }
        System.out.printf("HARBOUR %s level %d %.1fs, %.1f us a column%n", name, level, seconds, seconds * 1e6 / n / n);
    }

    private static synchronized int name(BlockState state) {
        return NAMES.computeIfAbsent(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath(), k -> NEXT.getAndIncrement());
    }

    private interface Row { void run(int j); }

    /** Runs rows on a pool, asking again for data that has not arrived. */
    private static void rows(int n, Row row) throws Exception {
        List<Future<?>> parts = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(Integer.getInteger("shore.threads", 4))) {
            for (int from = 0; from < n; from++) {
                int j = Boolean.getBoolean("shore.backwards") ? n - 1 - from : from;
                parts.add(pool.submit(() -> {
                    for (int tries = 0; ; tries++) {
                        try { row.run(j); return null; }
                        catch (RuntimeException missing) {
                            if (tries > 60 || !String.valueOf(missing).contains("MissingTerrain")) throw missing;
                            Thread.sleep(3000);
                        }
                    }
                }));
            }
            for (Future<?> part : parts) part.get();
        }
    }
}
