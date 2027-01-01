package io.earthplatform.minecraft.cubic.earth;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Measures the streets of real towns in the blocks that are generated: steps across and along, width, and what lies
 * between the carriageway and the fronts. Set {@code EARTH_STREETS_BENCH} to a cache folder and {@code EARTH_STREETS_OUT}
 * to a folder for the drawings; {@code EARTH_STREETS_ONLINE=1} fills the cache. {@code EARTH_STREETS_STYLE} picks the style.
 * The climate is the tests' own, the same everywhere.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_STREETS_BENCH", matches = ".+")
class CityStreetsBench {
    record Place(String name, double latitude, double longitude) {}
    static final List<Place> PLACES = List.of(new Place("Sydney", -33.8690, 151.2060), new Place("Rothenburg", 49.3775, 10.1790),
            new Place("Edam", 52.5125, 5.0490), new Place("Viaducts", -33.8737, 151.2027),
            new Place("New York", 40.6720, -73.9775));
    static final int SIDE = 320;
    static final Path ROOT = Path.of(System.getenv().getOrDefault("EARTH_STREETS_BENCH", "."));
    static final Path OUT = Path.of(System.getenv().getOrDefault("EARTH_STREETS_OUT", "."));
    private static final boolean ONLINE = "1".equals(System.getenv("EARTH_STREETS_ONLINE"));
    static final String TAG = System.getenv().getOrDefault("EARTH_STREETS_TAG", "after");
    private static final CityEarthGenerator.Style STYLE =
            CityEarthGenerator.Style.parse(System.getenv().getOrDefault("EARTH_STREETS_STYLE", "streets-v4"));

    @BeforeAll static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    static final class World implements AutoCloseable {
        final HttpServer chelsa;
        final ClimateSource climate;
        final java.lang.reflect.Field folder = CubicSettings.class.getDeclaredField("cacheFolderOverride");
        final BareEarth bare;
        final boolean real;
        World() throws Exception { this(9000, ClimateSource.CFB); }
        /** @param rain tenths of a millimetre a year, everywhere; under 0 the real climate */
        World(int rain, int koppen) throws Exception {
            real = rain < 0;
            chelsa = EarthForestPlacementTest.chelsa(2832, 2912, Math.max(0, rain), koppen);
            climate = real ? new ClimateSource(ClimateSource.CHELSA, ROOT.resolve("climate"), ONLINE, 64, 4, Duration.ofSeconds(30))
                    : new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10));
            folder.setAccessible(true);
            folder.set(null, ROOT);
            if (!ONLINE) System.setProperty("earthplatform.earth.offline", "true");
            bare = new BareEarth(CubicSettings.tiles(), CubicSettings.cover(), ROOT.resolve("bench-bare-earth"));
        }
        CityEarthGenerator city(Place place, CityEarthGenerator.Style style) {
            CityEarthGenerator made = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(place.latitude, place.longitude),
                    CubicSettings.tiles(), CubicSettings.cover(), climate, null, null, bare, ROOT.resolve("city-" + place.name), ONLINE, style);
            made.enableShoreV1();
            if (real) {
                made.enableForestV2();
                made.enableReliefV3();
            }
            return made;
        }
        @Override public void close() throws Exception {
            folder.set(null, null);
            climate.close();
            chelsa.stop(0);
        }
    }

    interface Work<T> { T run() throws Exception; }
    static <T> T patiently(Work<T> work) throws Exception {
        for (long end = System.nanoTime() + 900_000_000_000L; ; Thread.sleep(20)) {
            try { return work.run(); }
            catch (MissingTerrainException missing) { if (System.nanoTime() > end) throw missing; }
        }
    }

    /** The generated blocks of a square, and the height people walk at. */
    static final class Town {
        final CityEarthGenerator city;
        final int x0, z0;
        final Map<Long, LevelChunkSection[]> chunks = new HashMap<>();
        final int[] low = new int[SIDE / 16 * SIDE / 16];
        /** Walking height in half blocks, and what is walked on. */
        final int[] walk = new int[SIDE * SIDE];
        final BlockState[] on = new BlockState[SIDE * SIDE];
        final boolean[] built = new boolean[SIDE * SIDE];
        /** The walking height of the ground floor in the doorways, in half blocks. */
        final Map<Integer, Integer> doorways = new HashMap<>();

        Town(World world, Place place, CityEarthGenerator.Style style) throws Exception {
            city = world.city(place, style);
            if ("1".equals(System.getenv("EARTH_STREETS_WITHOUT"))) CityStyleFixtureTest.withoutStreets(city);
            double[] at = city.grid().toBlock(place.latitude, place.longitude);
            x0 = ((int) Math.floor(at[0]) & ~15) - SIDE / 2;
            z0 = ((int) Math.floor(at[1]) & ~15) - SIDE / 2;
            try (var threads = Executors.newFixedThreadPool(3)) {
                List<Future<LevelChunkSection[]>> made = new ArrayList<>();
                for (int j = 0; j < SIDE / 16; j++) for (int i = 0; i < SIDE / 16; i++) {
                    int cx = (x0 >> 4) + i, cz = (z0 >> 4) + j, k = j * SIDE / 16 + i;
                    made.add(threads.submit(() -> patiently(() -> {
                        int floor = Integer.MAX_VALUE;
                        for (int n = 0; n < 256; n++) floor = Math.min(floor, city.surfaceY((cx << 4) + (n & 15), (cz << 4) + (n >> 4)));
                        low[k] = (floor - 12) >> 4;
                        LevelChunkSection[] out = new LevelChunkSection[5];
                        for (int y = 0; y < out.length; y++) out[y] = city.generate(cx, low[k] + y, cz);
                        return out;
                    })));
                }
                var plan = CityEarthGenerator.class.getDeclaredMethod("plan", int.class, int.class);
                var parts = CityPlan.Cell.class.getDeclaredField("parts");
                plan.setAccessible(true);
                parts.setAccessible(true);
                for (int k = 0; k < made.size(); k++) {
                    int cx = k % (SIDE / 16), cz = k / (SIDE / 16);
                    chunks.put((long) k, made.get(k).get());
                    CityPlan layout = (CityPlan) plan.invoke(city, (x0 >> 4) + cx, (z0 >> 4) + cz);
                    for (int n = 0; n < 256; n++) if (layout.cells[n] != null && parts.get(layout.cells[n]) instanceof List<?> slices) {
                        int column = (cz * 16 + (n >> 4)) * SIDE + cx * 16 + (n & 15);
                        built[column] = true;
                        var last = (CityBuilding.Slice) slices.getLast();
                        if (last.entry() && last.edge() && last.building().bottom() == last.building().ground) doorways.put(column, 2 * last.building().ground + 2);
                    }
                }
            }
            for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
                int k = z * SIDE + x, y = city.surfaceY(x0 + x, z0 + z) + 9;
                while (!floor(block(x, y, z))) y--;
                on[k] = block(x, y, z);
                boolean half = on[k].getBlock() instanceof SlabBlock && on[k].getValue(SlabBlock.TYPE) == SlabType.BOTTOM;
                walk[k] = 2 * y + (half ? 1 : 2);
            }
        }
        BlockState block(int x, int y, int z) {
            int k = (z >> 4) * (SIDE / 16) + (x >> 4), s = (y >> 4) - low[k];
            if (s < 0) return Blocks.STONE.defaultBlockState();
            LevelChunkSection[] column = chunks.get((long) k);
            return s >= column.length ? Blocks.AIR.defaultBlockState() : column[s].getBlockState(x & 15, y & 15, z & 15);
        }
        static boolean floor(BlockState s) {
            Block b = s.getBlock();
            if (s.isAir() || b instanceof net.minecraft.world.level.block.LeavesBlock || b == Blocks.IRON_BARS || b == Blocks.POLISHED_DEEPSLATE
                    || b == Blocks.OCHRE_FROGLIGHT || b instanceof net.minecraft.world.level.block.RotatedPillarBlock && s.ignitedByLava()) return false;
            return !s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() || !s.getFluidState().isEmpty();
        }
        boolean inside(double x, double z) { return x >= x0 && z >= z0 && x < x0 + SIDE && z < z0 + SIDE; }
        int at(double x, double z) { return ((int) Math.floor(z) - z0) * SIDE + (int) Math.floor(x) - x0; }
    }

    private static final java.util.Set<Block> CARRIAGE = java.util.Set.of(Blocks.GRAY_CONCRETE, Blocks.WHITE_CONCRETE, Blocks.YELLOW_TERRACOTTA,
            Blocks.DEEPSLATE_TILE_SLAB, Blocks.DEEPSLATE_TILES, Blocks.TUFF_BRICKS, Blocks.TUFF_BRICK_SLAB, Blocks.BRICKS, Blocks.BRICK_SLAB,
            Blocks.SMOOTH_QUARTZ_SLAB, Blocks.CUT_SANDSTONE_SLAB);
    private static boolean setts(BlockState s) { return s.is(Blocks.TUFF_BRICKS) || s.is(Blocks.TUFF_BRICK_SLAB); }
    static boolean green(BlockState s) {
        Block b = s.getBlock();
        return b == Blocks.GRASS_BLOCK || b == Blocks.DIRT || b == Blocks.COARSE_DIRT || b == Blocks.PODZOL || b == Blocks.MOSS_BLOCK || b == Blocks.ROOTED_DIRT;
    }

    private static int rank(String kind) {
        return switch (kind) {
            case "motorway", "trunk" -> 0;
            case "primary" -> 6;
            case "secondary" -> 5;
            case "tertiary" -> 4;
            case "minor", "residential", "living_street", "unclassified" -> 3;
            default -> 0;
        };
    }

    /**
     * Metres of carriageway to expect where no lanes or width are mapped: a usual cross-section of the class, less what a
     * pavement of a metre and a half on each side takes from the space between the fronts, and at least one lane.
     */
    static double expected(int rank, boolean oneWay, double gap) {
        double usual = switch (rank) {
            case 6, 5 -> oneWay ? 9.5 : 13;
            case 4 -> oneWay ? 7 : 9.5;
            default -> oneWay ? 5 : 7;
        };
        return Math.max(3, Math.min(usual, gap - 3));
    }

    private static final class Tally {
        int samples, uneven, steps, range, run, full, half, turns, pavement, sides, fronts;
        double used, wanted, off;
        final Map<String, Integer> between = new TreeMap<>();
        int columns, green, rough, shared;
    }

    static void measure(Town town, String name) throws Exception {
        Tally all = new Tally();
        Map<Road, Road> roads = new HashMap<>();
        for (int z = 0; z < SIDE; z += 64) for (int x = 0; x < SIDE; x += 64)
            for (Road r : town.city.nearby(town.x0 + x, town.z0 + z, 64).roads()) roads.put(r, r);
        for (Road r : roads.keySet()) {
            int rank = rank(r.kind());
            if (rank == 0 || r.bridge() || r.dirt() || r.info().ramp() || r.info().expressway()) continue;
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), length = Math.hypot(dx, dz);
            dx /= length;
            dz /= length;
            int before = Integer.MIN_VALUE, trend = 0;
            for (double t = .5; t < length; t++) {
                double px = r.x() + t * dx, pz = r.z() + t * dz;
                if (!town.inside(px, pz)) { before = Integer.MIN_VALUE; continue; }
                int here = town.at(px, pz);
                if (town.built[here]) { before = Integer.MIN_VALUE; continue; }
                int step = before == Integer.MIN_VALUE ? 0 : town.walk[here] - before;
                before = town.walk[here];
                all.run++;
                if (Math.abs(step) >= 2) {
                    all.full++;
                    if ("1".equals(System.getenv("EARTH_STREETS_VERBOSE"))) System.out.println("step " + step + " at " + px + " " + pz + " " + r + " on " + town.on[here]);
                }
                else if (step != 0) all.half++;
                if (step != 0) {
                    if (trend != 0 && Integer.signum(step) != trend) all.turns++;
                    trend = Integer.signum(step);
                }
                // Sections stand clear of crossings.
                if ((int) t % 4 != 2 || crossed(roads.keySet(), r, px, pz)) continue;
                double[] front = new double[2];
                int[] edge = new int[2];
                int lowest = town.walk[here], highest = lowest;
                boolean whole = true;
                for (int side = 0; side < 2; side++) {
                    int sign = side == 0 ? 1 : -1, last = town.walk[here];
                    boolean on = CARRIAGE.contains(town.on[here].getBlock());
                    front[side] = Double.POSITIVE_INFINITY;
                    for (int d = 1; d <= 22; d++) {
                        double qx = px - sign * d * dz, qz = pz + sign * d * dx;
                        if (!town.inside(qx, qz)) { whole = false; break; }
                        int k = town.at(qx, qz);
                        if (town.built[k]) { front[side] = d; break; }
                        if (on && CARRIAGE.contains(town.on[k].getBlock())) {
                            if (Math.abs(town.walk[k] - last) >= 2) all.steps++;
                            last = town.walk[k];
                            // Where the paving has no edge, the middle seven blocks are the carriageway.
                            if (d <= 3 || !setts(town.on[here])) {
                                lowest = Math.min(lowest, last);
                                highest = Math.max(highest, last);
                            }
                            edge[side] = d;
                        } else on = false;
                    }
                }
                if (!whole) continue;
                all.samples++;
                if (highest - lowest >= 2) all.uneven++;
                all.range += highest - lowest;
                double scale = town.city.scale((int) px, (int) pz), gap = Math.min(22, front[0]) + Math.min(22, front[1]);
                double used = (edge[0] + edge[1] + 1) * scale, wanted = r.info().width() > 0 ? r.info().width()
                        : r.info().lanes() > 0 ? r.info().lanes() * 3.1 : expected(rank, r.oneWay(), gap * scale);
                // Setts from wall to wall have no carriageway to measure.
                if (setts(town.on[here]) && edge[0] + 1 >= front[0] && edge[1] + 1 >= front[1]) { all.shared++; continue; }
                all.used += used;
                all.wanted += wanted;
                all.off += Math.abs(used - wanted) / wanted;
                for (int side = 0; side < 2; side++) {
                    int sign = side == 0 ? 1 : -1;
                    all.sides++;
                    double qx = px - sign * (edge[side] + 1) * dz, qz = pz + sign * (edge[side] + 1) * dx;
                    if (front[side] > edge[side] + 1 && !green(town.on[town.at(qx, qz)])) all.pavement++;
                    if (front[side] > 18) continue;
                    all.fronts++;
                    int last = town.walk[town.at(px - sign * edge[side] * dz, pz + sign * edge[side] * dx)];
                    for (int d = edge[side] + 1; d < front[side]; d++) {
                        int k = town.at(px - sign * d * dz, pz + sign * d * dx);
                        BlockState s = town.on[k];
                        if (Math.abs(town.walk[k] - last) >= 2) all.rough++;
                        last = town.walk[k];
                        all.columns++;
                        if (green(s)) all.green++;
                        all.between.merge(s.getBlock().getDescriptionId().substring(16), 1, Integer::sum);
                    }
                }
            }
        }
        // A doorway is two blocks high and begins at the floor. Paving above the floor buries it by as much; two blocks of
        // air are needed outside too. Doorways are a few columns wide: each is counted at its own step, and as a doorway
        // by its best one.
        int doors = 0, reach = 0, flush = 0, buried = 0;
        for (var door : town.doorways.entrySet()) {
            int k = door.getKey(), x = k % SIDE, z = k / SIDE, floor = door.getValue(), best = 9;
            if (x == 0 || z == 0 || x == SIDE - 1 || z == SIDE - 1) continue;
            boolean outside = false, high = true;
            for (int d : new int[] {1, -1, SIDE, -SIDE}) {
                if (town.built[k + d]) continue;
                outside = true;
                // Under a bridge people walk on the street, not on the deck.
                int stand = town.walk[k + d];
                if (stand > floor + 6) for (int half = floor + 4; half > floor - 8; half--) {
                    BlockState s = town.block((k + d) % SIDE, half - 1 >> 1, (k + d) / SIDE);
                    if (!Town.floor(s) || (half & 1) == 0 && s.getBlock() instanceof SlabBlock) continue;
                    stand = half;
                    break;
                }
                int step = stand - floor, y = stand + 1 >> 1;
                if (step > 0) continue;
                high = false;
                if (free(town, (k + d) % SIDE, y, (k + d) / SIDE) && free(town, (k + d) % SIDE, y + 1, (k + d) / SIDE)) best = Math.min(best, -step);
            }
            if (!outside) continue;
            doors++;
            if (best <= 2) reach++;
            if (best <= 1) flush++;
            if (high) {
                buried++;
                if ("1".equals(System.getenv("EARTH_STREETS_VERBOSE"))) System.out.println("buried at " + (town.x0 + x) + " " + (town.z0 + z) + " floor " + floor + " ground " + 2 * town.city.land(town.x0 + x, town.z0 + z) + " outside "
                        + town.walk[k - 1] + " " + town.walk[k + 1] + " " + town.walk[k - SIDE] + " " + town.walk[k + SIDE] + " on " + town.on[k - 1] + town.on[k + 1] + town.on[k - SIDE] + town.on[k + SIDE]);
            }
        }
        crossings(town, roads.keySet(), name);
        var plan = CityEarthGenerator.class.getDeclaredMethod("plan", int.class, int.class);
        plan.setAccessible(true);
        decks((cx, cz) -> (CityPlan) plan.invoke(town.city, cx, cz), roads.keySet(), town.x0, town.z0, SIDE, name + " " + TAG);
        String mix = all.between.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6)
                .map(e -> e.getKey() + " " + Math.round(100.0 * e.getValue() / Math.max(1, all.columns)) + "%").reduce((a, b) -> a + ", " + b).orElse("");
        double n = Math.max(1, all.samples), run = Math.max(1, all.run);
        System.out.printf(Locale.ROOT, "| %s %s | %d sections | uneven across %.0f%% | rise across %.2f | full steps across per section %.2f |"
                        + " along per 100 blocks: full steps %.1f, half steps %.1f, turns %.1f | width %.1f of %.1f m, off by %.0f%%, wall to wall %.0f%% | edge paved %.0f%% |"
                        + " to the fronts: green %.0f%% of %d (%s) | full steps between carriageway and front %.2f a side | door columns reached with headroom %d, without a jump %d, buried %d, of %d |%n",
                name, TAG, all.samples, 100 * all.uneven / n, all.range / 2.0 / n, all.steps / n, 100 * all.full / run, 100 * all.half / run, 100 * all.turns / run,
                all.used / (n - all.shared), all.wanted / (n - all.shared), 100 * all.off / (n - all.shared), 100 * all.shared / n, 100.0 * all.pavement / Math.max(1, all.sides), 100.0 * all.green / Math.max(1, all.columns),
                all.columns, mix, all.rough / (double) Math.max(1, all.fronts), reach, flush, buried, doors);
    }

    /** Whether every home can be left by its front door and reached from a street, and whether anything stands in its rooms that isn't its own. */
    private static void homes(Town town, String name) throws Exception {
        int homes = 0, furnished = 0, without = 0, level = 0, down = 0, up = 0, reached = 0, cells = 0, foreign = 0;
        for (CityBuilding home : CityStyleFixtureTest.buildings(town.city)) {
            if (!home.home || home.minX < town.x0 + 1 || home.minZ < town.z0 + 1 || home.maxX > town.x0 + SIDE - 2 || home.maxZ > town.z0 + SIDE - 2) continue;
            homes++;
            var plan = home.rooms() == null ? null : home.rooms().plan;
            if (plan != null && plan.furnished()) {
                furnished++;
                for (int f = 0; f < plan.floors(); f++) for (int z = (int) home.minZ; z <= home.maxZ; z++) for (int x = (int) home.minX; x <= home.maxX; x++) {
                    if (plan.room(x, f, z) == null) continue;
                    var own = home.sample(x + .5, z + .5, 1);
                    for (int h = 1; h < home.storey; h++) {
                        int y = home.bottom() + f * home.storey + h;
                        BlockState now = town.block(x - town.x0, y, z - town.z0);
                        cells++;
                        if (own != null && own.state(y, 1, CitySampling.NEAR) == now) continue;
                        foreign++;
                        if ("1".equals(System.getenv("EARTH_STREETS_VERBOSE"))) System.out.println("in a room at " + x + " " + y + " " + z + ": " + now);
                    }
                }
            }
            CityHome.Porch porch = home.porch();
            if (!home.door().any()) { without++; continue; }
            switch (porch.way()) { case LEVEL -> level++; case DOWN -> down++; case UP -> up++; }
            if (walks(town, porch.x(0) - town.x0, home.bottom() + 1, porch.z(0) - town.z0)) reached++;
            else System.out.println("no way from the door at " + porch.x(0) + " " + (home.bottom() + 1) + " " + porch.z(0) + ", " + porch.way() + " " + porch.length());
        }
        System.out.printf(Locale.ROOT, "| %s %s homes | %d, %d furnished, %d without a front door | doors: %d level, %d with steps down, %d with steps up out of a cut, %d reach a street | %d blocks of rooms, %d not the home's own |%n",
                name, TAG, homes, furnished, without, level, down, up, reached, cells, foreign);
    }

    /** Whether people can walk from a block to a street or its pavement, or out of the square, a block up or down at a time. */
    private static boolean walks(Town town, int x0, int y0, int z0) {
        record At(int x, int y, int z) {}
        var seen = new java.util.HashSet<At>();
        var queue = new java.util.ArrayDeque<At>();
        for (int y = y0 - 1; y <= y0 + 1; y++) if (stands(town, x0, y, z0) && seen.add(new At(x0, y, z0))) queue.add(new At(x0, y, z0));
        while (!queue.isEmpty()) {
            At at = queue.remove();
            if (at.x < 1 || at.z < 1 || at.x > SIDE - 2 || at.z > SIDE - 2 || town.city.carriageway(town.x0 + at.x, town.z0 + at.z)) return true;
            for (int side = 0; side < 4; side++) for (int y = at.y - 1; y <= at.y + 1; y++) {
                At next = new At(at.x + (side == 0 ? 1 : side == 1 ? -1 : 0), y, at.z + (side == 2 ? 1 : side == 3 ? -1 : 0));
                if (Math.abs(next.x - x0) > 60 || Math.abs(next.z - z0) > 60 || !stands(town, next.x, y, next.z)
                        || y > at.y && !free(town, at.x, at.y + 2, at.z) || y < at.y && !free(town, next.x, y + 2, next.z)) continue;
                if (seen.add(next)) queue.add(next);
            }
        }
        // What stops them: a wall all round, or only steps too high. Those are counted by the height they lack.
        int steep = 0;
        for (At at : seen) for (int side = 0; side < 4; side++) {
            int x = at.x + (side == 0 ? 1 : side == 1 ? -1 : 0), z = at.z + (side == 2 ? 1 : side == 3 ? -1 : 0);
            if (!town.built[z * SIDE + x] && Math.abs((town.walk[z * SIDE + x] + 1 >> 1) - at.y) > 1) steep++;
        }
        System.out.println("shut in on " + seen.size() + " blocks, " + steep + " open sides too steep to climb");
        return false;
    }

    private static boolean stands(Town town, int x, int y, int z) { return free(town, x, y, z) && free(town, x, y + 1, z) && !free(town, x, y - 1, z); }

    static boolean free(Town town, int x, int y, int z) {
        return town.block(x, y, z).getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    /** The least air over the carriageway of each street that passes below a bridge. */
    private static void crossings(Town town, Iterable<Road> roads, String name) {
        List<Integer> clear = new ArrayList<>();
        for (Road bridge : roads) if (bridge.bridge()) for (Road low : roads) {
            if (low.bridge() || CityPlan.rank(low.kind()) < 2) continue;
            double bx = bridge.endX() - bridge.x(), bz = bridge.endZ() - bridge.z(), lx = low.endX() - low.x(), lz = low.endZ() - low.z();
            double det = bx * lz - bz * lx, s = ((low.x() - bridge.x()) * lz - (low.z() - bridge.z()) * lx) / det,
                    t = ((low.x() - bridge.x()) * bz - (low.z() - bridge.z()) * bx) / det, length = Math.hypot(lx, lz), whole = Math.hypot(bx, bz);
            if (!(t >= 0 && t <= 1 && s >= 0 && s <= 1) || bridge.before() + s * whole < 1 || bridge.after() + (1 - s) * whole < 1) continue;
            int least = 99;
            String where = "";
            double radius = Math.max(1, town.city.streets() == null ? 2 : town.city.streets().design(low, CityPlan.rank(low.kind())).radius - .5);
            for (double a = -12; a <= 12; a += .5) for (double d = -radius; d <= radius; d += .5) {
                double along = Math.clamp(t * length + a, 0, length), x = low.x() + along * lx / length - d * lz / length, z = low.z() + along * lz / length + d * lx / length;
                if (!town.inside(x, z)) continue;
                int cx = (int) Math.floor(x) - town.x0, cz = (int) Math.floor(z) - town.z0, y = (int) Math.round(town.city.streets() == null
                        ? town.city.land((int) Math.floor(x), (int) Math.floor(z)) : town.city.streets().field((int) x, (int) z, 1).at(x, z)) + 1, air = 0;
                while (!free(town, cx, y, cz) && y < 400) y++;
                while (air < 20 && free(town, cx, y + air, cz)) air++;
                if (air >= least) continue;
                least = air;
                where = (cx + town.x0) + " " + (y - 1) + " " + (cz + town.z0) + " under " + town.block(cx, y + air, cz);
            }
            if (least == 99) continue;
            clear.add(least);
            if (least < 3 && "1".equals(System.getenv("EARTH_STREETS_VERBOSE"))) System.out.printf("low %d at %s: %s over %s%n", least, where, bridge, low);
        }
        java.util.Collections.sort(clear);
        System.out.println("| " + name + " " + TAG + " | streets under bridges: " + clear.size() + ", least blocks of air over them " + clear + " |");
    }

    interface Plans { CityPlan at(int cx, int cz) throws Exception; }

    private static Object get(Object of, String name) throws ReflectiveOperationException {
        var field = of.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    /** Where streets meet the ends of bridges, and the room between a deck and a carriageway below it, from the layouts. */
    static void decks(Plans plans, Iterable<Road> roads, int x0, int z0, int side, String name) throws Exception {
        boolean verbose = "1".equals(System.getenv("EARTH_STREETS_VERBOSE"));
        CityPlan.Cell[] cells = new CityPlan.Cell[side * side];
        for (int cz = 0; cz < side / 16; cz++) for (int cx = 0; cx < side / 16; cx++) {
            CityPlan plan = plans.at((x0 >> 4) + cx, (z0 >> 4) + cz);
            for (int i = 0; i < 256; i++) cells[(cz * 16 + (i >> 4)) * side + cx * 16 + (i & 15)] = plan.cells[i];
        }
        Map<List<Double>, Road> ends = new HashMap<>();
        for (Road r : roads) if (r.bridge()) for (int e = 0; e < 2; e++)
            if ((e == 0 ? r.before() : r.after()) < .01) ends.put(e == 0 ? List.of(r.x(), r.z()) : List.of(r.endX(), r.endZ()), r);
        int met = 0, steps = 0, railed = 0, under = 0, tight = 0, away = 0;
        double most = 0;
        for (Road r : roads) if (!r.bridge() && r.layer() >= 0) for (int e = 0; e < 2; e++) {
            double x = e == 0 ? r.x() : r.endX(), z = e == 0 ? r.z() : r.endZ(), length = Math.hypot(r.endX() - r.x(), r.endZ() - r.z());
            if (length < 1 || !ends.containsKey(List.of(x, z))) continue;
            double dx = (r.endX() - r.x()) / length * (e == 0 ? 1 : -1), dz = (r.endZ() - r.z()) / length * (e == 0 ? 1 : -1);
            int deck = Integer.MIN_VALUE;
            boolean rail = false;
            // Out along the street, to the first column that is only its own.
            for (double t = 0; t <= length; t += .5) {
                int cx = (int) Math.floor(x + t * dx) - x0, cz = (int) Math.floor(z + t * dz) - z0;
                if (cx < 0 || cz < 0 || cx >= side || cz >= side) break;
                CityPlan.Cell cell = cells[cz * side + cx];
                if (cell == null || get(cell, "parts") != null || get(cell, "suspension") != null) break;
                Object bridge = get(cell, "bridge");
                if (bridge != null) {
                    deck = 2 * (int) get(cell, "deck");
                    var post = bridge.getClass().getDeclaredMethod("post");
                    post.setAccessible(true);
                    rail |= (boolean) post.invoke(bridge);
                    continue;
                }
                if (deck == Integer.MIN_VALUE || get(cell, "road") == null) break;
                double step = Math.abs(deck - 2 * (int) get(cell, "roadY") - ((boolean) get(cell, "roadSlab") ? 1 : 0)) / 2.0;
                met++;
                if (rail) railed++;
                if (step > 1) {
                    steps++;
                    if (verbose) System.out.printf(Locale.ROOT, "   step %.1f at %d %d: %s to %s%n", step, cx + x0, cz + z0, ends.get(List.of(x, z)).kind(), r.kind());
                }
                most = Math.max(most, step);
                break;
            }
        }
        for (int i = 0; i < cells.length; i++) {
            if (cells[i] == null || get(cells[i], "bridge") == null || get(cells[i], "road") == null) continue;
            Object street = get(cells[i], "road");
            if ((double) get(street, "distance") > (double) get(street, "radius")) continue;
            int air = (int) get(cells[i], "deck") - 2 - (int) get(cells[i], "roadY") - ((boolean) get(cells[i], "roadSlab") ? 1 : 0);
            under++;
            if (air >= 3) continue;
            tight++;
            double x = x0 + i % side + .5, z = z0 + i / side + .5;
            if (ends.keySet().stream().noneMatch(end -> Math.hypot(end.getFirst() - x, end.getLast() - z) < 15)) away++;
        }
        System.out.printf(Locale.ROOT, "| %s | streets that meet a bridge's end: %d, with a step over one block: %d, highest %.1f, with railings across: %d"
                + " | carriageway columns under a deck: %d, with less than 3 blocks of air: %d, of those over 15 blocks from a bridge's end: %d |%n", name, met, steps, most, railed, under, tight, away);
    }

    private static boolean crossed(Iterable<Road> roads, Road road, double x, double z) {
        for (Road r : roads) {
            if (r == road || rank(r.kind()) == 0) continue;
            double dx = r.endX() - r.x(), dz = r.endZ() - r.z(), len = dx * dx + dz * dz;
            double t = Math.clamp(((x - r.x()) * dx + (z - r.z()) * dz) / len, 0, 1);
            if (Math.hypot(x - r.x() - t * dx, z - r.z() - t * dz) > 9) continue;
            double cos = Math.abs(dx * (road.endX() - road.x()) + dz * (road.endZ() - road.z()))
                    / Math.sqrt(len) / Math.hypot(road.endX() - road.x(), road.endZ() - road.z());
            if (cos < .8) return true;
        }
        return false;
    }

    // Drawings ------------------------------------------------------------------------------------

    private static final Map<Block, Integer> COLOURS = Map.ofEntries(Map.entry(Blocks.GRAY_CONCRETE, 0x36393d), Map.entry(Blocks.DEEPSLATE_TILE_SLAB, 0x363637),
            Map.entry(Blocks.WHITE_CONCRETE, 0xcfd5d6), Map.entry(Blocks.SMOOTH_STONE, 0x9e9e9e), Map.entry(Blocks.SMOOTH_STONE_SLAB, 0x9e9e9e),
            Map.entry(Blocks.POLISHED_ANDESITE, 0x848784), Map.entry(Blocks.POLISHED_ANDESITE_SLAB, 0x848784), Map.entry(Blocks.ANDESITE, 0x888889),
            Map.entry(Blocks.STONE_BRICKS, 0x7a7a7a), Map.entry(Blocks.STONE_BRICK_SLAB, 0x7a7a7a), Map.entry(Blocks.COBBLESTONE, 0x7f7f7f),
            Map.entry(Blocks.COBBLESTONE_SLAB, 0x7f7f7f), Map.entry(Blocks.BRICKS, 0x966153), Map.entry(Blocks.BRICK_SLAB, 0x966153),
            Map.entry(Blocks.GRASS_BLOCK, 0x6fa04a), Map.entry(Blocks.WATER, 0x3f6fd0), Map.entry(Blocks.YELLOW_TERRACOTTA, 0xba8523));

    static int colour(BlockState s) {
        Integer known = COLOURS.get(s.getBlock());
        if (known != null) return known;
        return s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
    }

    private static Color shade(int rgb, double by) {
        return new Color((int) Math.min(255, (rgb >> 16 & 255) * by), (int) Math.min(255, (rgb >> 8 & 255) * by), (int) Math.min(255, (rgb & 255) * by));
    }

    private static final Map<String, BufferedImage> TEXTURES = new HashMap<>();
    /** The game's own texture of a block's face, tinted as in a temperate climate, or null. */
    private static BufferedImage texture(BlockState state, boolean top) {
        String name = state.getBlock().getDescriptionId().substring(16);
        return TEXTURES.computeIfAbsent(name + top, k -> {
            String base = state.getBlock() instanceof SlabBlock ? name.replace("tile_slab", "tiles").replace("brick_slab", "bricks").replace("_slab", "") : name;
            if (base.equals("smooth_quartz")) base = "quartz_block_bottom";
            for (String file : top ? new String[] {base + "_top", base, base.replace("_block", "")} : new String[] {base + "_side", base}) {
                try (var in = Blocks.class.getResourceAsStream("/assets/minecraft/textures/block/" + file + ".png")) {
                    if (in == null) continue;
                    BufferedImage read = javax.imageio.ImageIO.read(in);
                    // Read as numbers: Java brightens grey images on the way to RGB.
                    boolean grey = read.getColorModel().getNumColorComponents() == 1;
                    BufferedImage out = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
                    boolean tint = file.equals("grass_block_top") || file.equals("water_still");
                    for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                        int c = grey ? read.getRaster().getSample(x, y, 0) * 0x10101 * (read.getSampleModel().getSampleSize(0) == 4 ? 17 : 1) : read.getRGB(x, y);
                        out.setRGB(x, y, tint ? ((c >> 16 & 255) * (file.startsWith("w") ? 0x3f : 0x79) / 255) << 16
                                | ((c >> 8 & 255) * (file.startsWith("w") ? 0x76 : 0xc0) / 255) << 8 | (c & 255) * (file.startsWith("w") ? 0xe4 : 0x5a) / 255 : c);
                    }
                    return out;
                } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }
            return null;
        });
    }

    /** A face as a parallelogram: its corner, and the ways along and down the texture. */
    private static void face(Graphics2D g, BlockState s, boolean top, int x, int y, double ax, double ay, double bx, double by, double from, double to, float light) {
        BufferedImage texture = texture(s, top);
        int[] xs = {x, (int) (x + ax), (int) (x + ax + bx * (to - from)), (int) (x + bx * (to - from))};
        int[] ys = {y, (int) (y + ay), (int) (y + ay + by * (to - from)), (int) (y + by * (to - from))};
        g.setColor(shade(texture == null ? colour(s) : 0x808080, light));
        g.fillPolygon(xs, ys, 4);
        if (texture == null) return;
        var clip = g.getClip();
        g.clip(new Polygon(xs, ys, 4));
        g.drawImage(texture, new java.awt.geom.AffineTransform(ax / 16, ay / 16, bx / 16, by / 16, x - bx * from, y - by * from), null);
        g.setColor(new Color(0, 0, 0, 1 - light));
        g.fillPolygon(xs, ys, 4);
        g.setClip(clip);
    }

    /** Seen from the south-east and above in the game's textures, buildings cut off a storey up so the streets show. */
    static BufferedImage draw(Town town, int west, int north, int side) {
        int w = 10, h = 5, tall = 12, lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
        int[] tops = new int[side * side];
        for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
            int k = (north + z) * SIDE + west + x;
            tops[z * side + x] = town.walk[k];
            lowest = Math.min(lowest, town.walk[k]);
            if (!town.built[k]) highest = Math.max(highest, town.walk[k]);
        }
        for (int i = 0; i < tops.length; i++) tops[i] = Math.min(tops[i], highest + 6);
        BufferedImage image = new BufferedImage(2 * side * w, 2 * side * h + (highest - lowest + 8) * tall / 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setColor(new Color(0xdfe7ee));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        int base = (highest - lowest + 7) * tall / 2;
        for (int sum = 0; sum <= 2 * side - 2; sum++) for (int x = Math.max(0, sum - side + 1); x <= Math.min(sum, side - 1); x++) {
            int z = sum - x, k = (north + z) * SIDE + west + x, top = tops[z * side + x];
            int south = z + 1 < side ? tops[(z + 1) * side + x] : lowest - 1, east = x + 1 < side ? tops[z * side + x + 1] : lowest - 1;
            int cx = (x - z + side) * w, cy = base + (x + z) * h - (top - lowest) * tall / 2;
            for (int half = top; half > Math.min(south, east); half--) {
                BlockState s = half == town.walk[k] ? town.on[k] : town.block(west + x, (half - 1) >> 1, north + z);
                if (s.isAir()) s = Blocks.STONE.defaultBlockState();
                int at = cy + (top - half) * tall / 2;
                double from = (half & 1) == 0 ? 0 : .5;
                if (half > south) face(g, s, false, cx - w, at + h, w, h, 0, tall, from, from + .5, .8f);
                if (half > east) face(g, s, false, cx, at + 2 * h, w, -h, 0, tall, from, from + .5, .62f);
            }
            if (town.built[k]) face(g, Blocks.BIRCH_PLANKS.defaultBlockState(), true, cx, cy, w, h, -w, h, 0, 1, .9f);
            else face(g, town.on[k], true, cx, cy, w, h, -w, h, 0, 1, 1f);
        }
        g.dispose();
        return image;
    }

    @Test void streets() throws Exception {
        String only = System.getenv().getOrDefault("EARTH_STREETS_PLACE", "");
        try (World world = new World()) {
            for (Place place : PLACES) {
                if (!place.name.startsWith(only)) continue;
                Town town = new Town(world, place, STYLE);
                measure(town, place.name);
                homes(town, place.name);
                if (!place.name.equals("Viaducts") && !place.name.equals("New York")) javax.imageio.ImageIO.write(draw(town, 112, 112, 96), "png", OUT.resolve(place.name + "-" + TAG + ".png").toFile());
            }
        }
    }

    /** CPU time of the cubes at street level, and of the finest far columns, with and without the streets in turn, from cold plans but warm data. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_STREETS_TIME", matches = "1") void time() throws Exception {
        try (World world = new World()) {
            for (Place place : PLACES) {
                if (!place.name.startsWith(System.getenv().getOrDefault("EARTH_STREETS_PLACE", ""))) continue;
                double[][] cube = new double[2][9], far = new double[2][9];
                for (int pass = -2; pass < 9; pass++) for (int k = 0; k < 2; k++) {
                    int style = pass + k & 1;
                    double[] took = time(world, place, style == 1);
                    if (pass < 0) continue;
                    cube[style][pass] = took[0];
                    far[style][pass] = took[1];
                }
                for (double[][] each : new double[][][] {cube, far}) for (double[] times : each) Arrays.sort(times);
                System.out.printf(Locale.ROOT, "| %s | a cube %.3f to %.3f ms, %+.1f%% (best %+.1f%%) | a far column of levels 1 to 3 %.2f to %.2f ms, %+.1f%% (best %+.1f%%) |%n", place.name,
                        cube[0][4], cube[1][4], 100 * cube[1][4] / cube[0][4] - 100, 100 * cube[1][0] / cube[0][0] - 100,
                        far[0][4], far[1][4], 100 * far[1][4] / far[0][4] - 100, 100 * far[1][0] / far[0][0] - 100);
            }
        }
    }

    private static double[] time(World world, Place place, boolean streets) throws Exception {
        var cpu = ManagementFactory.getThreadMXBean();
        CityEarthGenerator city = world.city(place, CityEarthGenerator.Style.STREETS_V4);
        if (!streets) CityStyleFixtureTest.withoutStreets(city);
        double[] at = city.grid().toBlock(place.latitude, place.longitude), took = new double[2];
        int cx = (int) at[0] >> 4, cz = (int) at[1] >> 4, cy = city.surfaceY((int) at[0], (int) at[1]) >> 4, made = 0;
        patiently(() -> city.generate(cx + 40, cy, cz + 40));
        long began = cpu.getCurrentThreadCpuTime();
        for (int j = -6; j <= 6; j++) for (int i = -6; i <= 6; i++) for (int y = -1; y <= 3; y++, made++) {
            int x = cx + i, z = cz + j, level = cy + y;
            patiently(() -> city.generate(x, level, z));
        }
        took[0] = (cpu.getCurrentThreadCpuTime() - began) / 1e6 / made;
        CityEarthGenerator fresh = world.city(place, CityEarthGenerator.Style.STREETS_V4);
        if (!streets) CityStyleFixtureTest.withoutStreets(fresh);
        patiently(() -> { fresh.farColumnCompact(1, (cx >> 1) + 30, (cz >> 1) + 30, new FarColumn()); return 0; });
        began = cpu.getCurrentThreadCpuTime();
        made = 0;
        for (int level = 1; level <= 3; level++) for (int j = -3; j <= 3; j++) for (int i = -3; i <= 3; i++, made++) {
            int l = level, x = (cx >> l) + i, z = (cz >> l) + j;
            patiently(() -> { fresh.farColumnCompact(l, x, z, new FarColumn()); return 0; });
        }
        took[1] = (cpu.getCurrentThreadCpuTime() - began) / 1e6 / made;
        return took;
    }
}
