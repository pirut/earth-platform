package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.TerrainNotYetException;
import io.earthplatform.geography.globe.BareEarth;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.RoadFixture;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleBinaryOperator;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What stands where a big city stood in a world without cities, on synthetic ground laid at real places. */
class WildTownTest {
    private static final double[] CAIRO = {30.05, 31.24}, LAGOS = {6.52, 3.37}, RIYADH = {24.68, 46.72}, EVERGLADES = {25.75, -80.75},
            SUNDARBANS = {21.95, 89.5}, TIGNES = {45.3, 6.58}, STEPPE = {49.8, 73.1};
    private static final int TOWN = WorldCoverSource.BUILT_UP, BARE = WorldCoverSource.BARE, CROP = WorldCoverSource.CROPLAND, GRASS = WorldCoverSource.GRASSLAND,
            SHRUB = WorldCoverSource.SHRUBLAND, MANGROVES = WorldCoverSource.MANGROVES;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    /** The ground as it was, as it is in a world without cities, and as it is where no map of roads says so. */
    interface Use { void run(EarthGenerator old, EarthGenerator wild, EarthGenerator v3, int x, int z) throws Exception; }

    private void worlds(double[] at, int koppen, double mean, double warmest, int rain, DoubleBinaryOperator heights, IntBinaryOperator cover, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + mean) * 10), (int) Math.round((273.15 + warmest) * 10), rain * 10, koppen);
        var roads = RoadFixture.map(folder, new Object[] {"", "motorway", at[0] + 0.03, at[1], at[0] + 0.03, at[1] + 0.001});
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, at[0], at[1], heights, cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var made = new EarthGenerator[3];
            for (int k = 0; k < 3; k++) {
                made[k] = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(at[0], at[1]), world.tiles, world.cover, climate, null, null,
                        new BareEarth(world.tiles, world.cover, null), k == 1 ? roads : null);
                made[k].enableForestV2();
                if (k == 0) made[k].enableReliefV2(); else made[k].enableReliefV3();
            }
            use.run(made[0], made[1], made[2], world.homeX, world.homeZ);
        } finally { chelsa.stop(0); }
    }

    private static BlockState top(EarthGenerator earth, int level, int x, int z) {
        int[] at = new int[2];
        earth.farGround(level, x, z, at);
        Surface made = level == 0 ? earth.surface(x, z, at[0], at[1], 0) : earth.farSurface(level, x, z, at[0], at[1], 0);
        return at[1] == DRY ? made.top() : Blocks.BEDROCK.defaultBlockState();
    }

    /** The share of a square's columns with one of these on top, in percent; the square's middle and half its side. */
    private static double share(EarthGenerator earth, int level, int x, int z, int half, Block... blocks) {
        int found = 0, all = 0, step = Math.max(half / 24, 1 << level);
        for (int j = -half; j < half; j += step) for (int i = -half; i < half; i += step) {
            BlockState top = top(earth, level, (x + i) >> level << level, (z + j) >> level << level);
            all++;
            for (Block block : blocks) if (top.is(block)) { found++; break; }
        }
        return 100.0 * found / all;
    }

    /** A river plain 20 m up with fields west of a city full of bare lots, whose east end stands on the desert 60 m over it. */
    private void cairo(Use use) throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> x < 1600 ? 20 : Math.min(80, 20 + (x - 1600) * 0.3),
                (x, z) -> x < -1700 ? Math.floorMod(z, 500) < 250 ? CROP : GRASS : x > 2900 ? BARE : Math.floorMod(x, 190) < 60 && Math.floorMod(z, 230) < 60 ? BARE : TOWN, use);
    }

    @Test void aDesertRiversCityGoesBackToItsGreenPlainAndSandAtTheEdge() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x - 600, z, 600, Blocks.MUD, Blocks.WATER) > 3, "older worlds keep the marsh they have");
            for (int level : new int[] {0, 3, 4, 5, 6}) {
                assertEquals(0, share(wild, level, x, z, 1400, Blocks.MUD, Blocks.WATER, Blocks.CALCITE, Blocks.DIORITE), "marsh or salt at level " + level);
                assertTrue(share(wild, level, x, z, 1200, Blocks.GRASS_BLOCK) > 97, "green plain at level " + level);
                assertTrue(share(wild, level, x + 2450, z, 250, Blocks.SAND, Blocks.RED_SAND) > 90, "sand over the valley at level " + level);
            }
        });
    }

    @Test void groveAndOpenGrassBothStandOnThePlain() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            int thick = 0, open = 0;
            int[] at = new int[2];
            for (int j = -600; j < 600; j += 40) for (int i = -600; i < 600; i += 40) {
                wild.farGround(0, x + i, z + j, at);
                int trees = wild.surface(x + i, z + j, at[0], at[1], 0).trees();
                if (trees >= 10) thick++; else if (trees <= 1) open++;
                assertTrue(trees * 24 * 256 / 100 <= wild.maxTreeRoll(x + i, z + j, at[0], at[1]) || wild.maxTreeRoll(x + i, z + j, at[0], at[1]) < 0,
                        "the bound the trees are planted by");
            }
            assertTrue(thick > 40 && open > 400, thick + " in groves, " + open + " open");
        });
    }

    @Test void noCityStoodOnASaltPanButARealOneStays() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : BARE, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x, z, 600, Blocks.CALCITE, Blocks.DIORITE) > 90, "the fault");
            for (int level : new int[] {0, 3}) assertEquals(0, share(wild, level, x, z, 800, Blocks.CALCITE, Blocks.DIORITE), "level " + level);
            assertTrue(share(wild, 0, x + 2500, z, 300, Blocks.CALCITE, Blocks.DIORITE) > 90, "the pan beside it");
        });
    }

    @Test void noSawgrassInTheDesertButMappedMarshAndTheEvergladesStay() throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> 20, (x, z) -> x < 0 ? GRASS : WorldCoverSource.WETLAND, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x - 800, z, 600, Blocks.MUD, Blocks.WATER) > 10, "the fault");
            assertEquals(0, share(v3, 0, x - 800, z, 600, Blocks.MUD, Blocks.WATER), "on mapped grass");
            assertTrue(share(v3, 0, x + 800, z, 600, Blocks.MUD, Blocks.WATER) > 10, "on mapped marsh");
        });
        worlds(EVERGLADES, ClimateSource.AW, 24, 28, 1400, (x, z) -> 12, (x, z) -> GRASS, (old, wild, v3, x, z) ->
                assertEquals(share(old, 0, x, z, 800, Blocks.MUD, Blocks.WATER), share(v3, 0, x, z, 800, Blocks.MUD, Blocks.WATER), "the Everglades"));
    }

    @Test void mangrovesStandAtTheWaterNotAllOverALowCity() throws Exception {
        worlds(LAGOS, ClimateSource.AW, 27, 29, 1500, (x, z) -> 3, (x, z) -> Math.abs(x) < 1500 ? TOWN : Math.abs(x) < 4000 ? WorldCoverSource.MANGROVES : WorldCoverSource.TREE_COVER, (old, wild, v3, x, z) -> {
            assertTrue(share(old, 0, x, z, 800, Blocks.MUD) > 50, "the fault");
            assertEquals(0, share(wild, 0, x, z, 800, Blocks.MUD));
        });
    }

    /** As {@link #cairo}, with blocks of flats 36 m high on it that the survey read as ground; streets and lots lie between. */
    private void roofs(Use use) throws Exception {
        worlds(CAIRO, ClimateSource.BWH, 22, 28, 20, (x, z) -> (x < 1600 ? 20 : Math.min(80, 20 + (x - 1600) * 0.3))
                        + (x > -1700 && x < 2900 && Math.floorMod((int) Math.floor(x), 120) < 75 && Math.floorMod((int) Math.floor(z), 120) < 75 ? 36 : 0),
                (x, z) -> x < -1700 ? Math.floorMod(z, 500) < 250 ? CROP : GRASS : x > 2900 ? BARE : TOWN, use);
    }

    @Test void roofsInTheHeightsDoNotTurnThePlainToSandFromAfar() throws Exception {
        roofs((old, wild, v3, x, z) -> {
            for (int level : new int[] {0, 3, 4, 5, 6, 7, 8}) {
                double green = share(wild, level, x - 200, z, 1000, Blocks.GRASS_BLOCK);
                assertTrue(green > 97, "green plain at level " + level + ": " + green);
            }
        });
    }

    @Test void mangrovesAloneRoundATownDoNotMakeItMud() throws Exception {
        worlds(SUNDARBANS, ClimateSource.AM, 27, 29, 2400, (x, z) -> 3, (x, z) -> Math.abs(x) < 1500 && Math.abs(z) < 1500 ? TOWN : MANGROVES, (old, wild, v3, x, z) -> {
            for (int level : new int[] {0, 4, 6}) assertEquals(0, share(wild, level, x, z, 1000, Blocks.MUD), "level " + level);
            assertTrue(share(wild, 0, x + 3000, z, 300, Blocks.MUD) > 50, "the mangroves themselves stay");
        });
    }

    @Test void fieldsFarOffDoNotMakeADesertCityGreen() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : x > 7500 ? CROP : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x, z, 900, Blocks.GRASS_BLOCK)));
    }

    @Test void aTownFarUnderTheFieldsIsNoFloodPlain() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> x < -1000 ? 660 : Math.max(600, 660 - (x + 1000) * 0.2), (x, z) -> x < -1000 ? CROP : x < 1400 ? TOWN : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x + 900, z, 300, Blocks.GRASS_BLOCK)));
    }

    @Test void bareLotsInAWetTropicalCityAreNoDesert() throws Exception {
        worlds(LAGOS, ClimateSource.AW, 27, 29, 1500, (x, z) -> 30, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : x > 2500 ? GRASS : BARE,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x, z, 900, Blocks.SAND, Blocks.RED_SAND)));
    }

    /** What the trees are planted by where a column is not made yet may never be under what the column then has. */
    private static int mostOver(EarthGenerator earth, int x, int z, int half, int step) throws Exception {
        var full = Class.forName("io.earthplatform.minecraft.cubic.gen.Trees").getDeclaredMethod("full", SurfaceGenerator.Tree.class);
        full.setAccessible(true);
        int over = Integer.MIN_VALUE;
        int[] at = new int[2];
        for (int j = -half; j < half; j += step) for (int i = -half; i < half; i += step) {
            earth.farGround(0, x + i, z + j, at);
            int bound = earth.maxTreeRoll(x + i, z + j, at[0], at[1]);
            if (bound < 0) continue;
            Surface made = earth.surface(x + i, z + j, at[0], at[1], 0);
            for (int roll = 0; roll < 10; roll++) over = Math.max(over, made.trees() * (int) full.invoke(null, made.tree(roll)) * 256 / 100 - bound);
        }
        return over;
    }

    @Test void theTreeBoundHoldsInAnAlpineTownAndAmongScrub() throws Exception {
        worlds(TIGNES, ClimateSource.DFC, 12, 20.5, 1400, (x, z) -> 1800, (x, z) -> Math.abs(x) < 1000 && Math.abs(z) < 1000 ? TOWN : GRASS,
                (old, wild, v3, x, z) -> assertTrue(mostOver(wild, x, z, 800, 20) <= 0, "in the belt of dwarf pines: " + mostOver(wild, x, z, 800, 20)));
        worlds(STEPPE, ClimateSource.BSK, 3, 20, 300, (x, z) -> 500, (x, z) -> {
            double far = Math.hypot(x, z), turn = Math.toDegrees(Math.atan2(z, x));
            return far < 210 ? TOWN : far > 600 ? GRASS : turn > 20 && turn < 160 ? SHRUB : turn > -110 && turn < -20 ? BARE : TOWN;
        }, (old, wild, v3, x, z) -> assertTrue(mostOver(wild, x, z, 100, 2) <= 0, "in scrub with grass beyond: " + mostOver(wild, x, z, 100, 2)));
    }

    private static Object field(EarthGenerator earth, String name) throws Exception {
        var field = EarthGenerator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(earth);
    }

    @Test void theCellsGoWithTheOtherCachesAndEachPreviewHasItsOwn() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            @SuppressWarnings("unchecked") var cells = (EarthGenerator.HydroCache<Object>) field(wild, "wildCells");
            int[] counts = new int[5];
            for (int level = 1; level <= 4; level++) {
                wild.previewing(level);
                try { top(wild, level, x, z); } finally { wild.previewing(0); }
                counts[level] = cells.size();
                assertTrue(counts[level] > counts[level - 1], "a stand-in of level " + level + " reads heights of its own zoom");
            }
            top(wild, 0, x, z);
            // What forget() does as a land cover file that was refused arrives.
            var asOf = EarthGenerator.class.getDeclaredField("cachesAsOf");
            asOf.setAccessible(true);
            asOf.setInt(wild, asOf.getInt(wild) - 1);
            var forget = EarthGenerator.class.getDeclaredMethod("forget");
            forget.setAccessible(true);
            forget.invoke(wild);
            assertEquals(0, cells.size(), "after a land cover file arrived");
            for (int k = 0; k < 100_000; k++) cells.put(k, "more than it keeps at hand");
            int kept = cells.size();
            wild.shedCaches();
            assertTrue(cells.size() < kept, "when memory is short");
        });
    }

    @Test void theServerThreadNeverWaitsForTheLandRoundATown() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            // All else the column needs is at hand.
            int[] at = new int[2];
            wild.farGround(0, x, z, at);
            top(wild, 0, x - 2600, z);
            var told = new int[1];
            var green = new boolean[1];
            var failed = new Throwable[1];
            Thread server = new Thread(() -> {
                try {
                    for (int k = 0; k < 600; k++) try {
                        green[0] = top(wild, 0, x, z).is(Blocks.GRASS_BLOCK);
                        return;
                    } catch (MissingTerrainException later) {
                        if (later.getMessage().contains("wild land")) {
                            told[0]++;
                            assertTrue(wild.askAgain(later), "an edit tries again: " + later);
                        }
                        Thread.sleep(50);
                    }
                } catch (Throwable t) { failed[0] = t; }
            }, "Server thread");
            server.start();
            server.join(60_000);
            assertEquals(null, failed[0]);
            assertTrue(told[0] > 0, "told to ask again");
            assertTrue(green[0], "and answered as any other thread");
        });
    }

    /** Flat desert, a town all over it, and fields so far to one side that each cell of the town has one point on them. */
    @Test void fieldsToOneSideDoNotMakeADesertTownAFarm() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> x > 7000 ? CROP : TOWN, (old, wild, v3, x, z) -> {
            for (int level : new int[] {0, 3, 5}) assertTrue(share(wild, level, x, z, 500, Blocks.SAND, Blocks.RED_SAND) > 97, "sand at level " + level);
        });
    }

    /** Each cell has one point on fields and one on scrub: too few fields for a farm, and the scrub is what is left. */
    @Test void whereFieldsAreTooFewATownIsWhatElseLiesRoundIt() throws Exception {
        List<List<BlockState>> made = new ArrayList<>();
        for (boolean fields : new boolean[] {true, false})
            worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> 600, (x, z) -> x > 7000 && fields ? CROP : x < -7000 ? SHRUB : TOWN, (old, wild, v3, x, z) -> {
                assertTrue(mostOver(wild, x, z, 200, 10) <= 0, "the bound the trees are planted by");
                made.add(tops(wild, x, z));
            });
        assertEquals(made.get(1), made.get(0), "as without the fields");
    }

    @Test void aTownALittleOverItsFieldsKeepsThem() throws Exception {
        worlds(RIYADH, ClimateSource.BWH, 26, 35, 90, (x, z) -> x < -700 ? 600 : 615, (x, z) -> x < -700 ? CROP : TOWN,
                (old, wild, v3, x, z) -> assertEquals(0, share(wild, 0, x, z, 300, Blocks.SAND, Blocks.RED_SAND)));
    }

    interface Late { void run(EarthGenerator fromTheStart, java.util.function.Supplier<EarthGenerator> late, Callable<Void> arrive, int x, int z) throws Exception; }

    /**
     * A flat desert town two kilometres west of where one land cover file ends and the next, all fields, begins. The server refuses
     * that one until told to give it.
     */
    private void besideARefusedFile(boolean sea, Late use) throws Exception {
        besideARefusedFile(24.68, 48, 600, (x, z) -> x < 0 ? TOWN : CROP, sea, use);
    }

    /** How many requests for land cover the last such world sent. */
    private final AtomicInteger coverAsked = new AtomicInteger();

    /** @param edge the meridian the refused file begins at; the map is by blocks east of it, and the world's home lies two hundredths of a degree west */
    private void besideARefusedFile(double lat, int edge, double height, IntBinaryOperator map, boolean sea, Late use) throws Exception {
        double lon = edge - 0.02, next = edge + 0.02;
        DoubleBinaryOperator flat = (x, z) -> height;
        var grid = io.earthplatform.geography.globe.GlobeProjection.of(EarthSettings.at(lat, lon).projection(), EarthSettings.at(lat, lon).metresPerBlock());
        int home = (int) Math.floor(grid.toBlock(lat, lon)[0]), border = (int) Math.round(grid.toBlock(lat, edge)[0]), other = (int) Math.floor(grid.toBlock(lat, next)[0]);
        String file = String.format("%c%03d", edge < 0 ? 'W' : 'E', Math.abs(edge));
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + 26) * 10), (int) Math.round((273.15 + 35) * 10), 900, ClimateSource.BWH);
        var roads = RoadFixture.map(folder, new Object[] {"", "motorway", lat + 0.03, lon, lat + 0.03, lon + 0.001});
        var refused = new AtomicBoolean(true);
        var gate = LocalServers.create();
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, lat, lon, flat, (x, z) -> map.applyAsInt(x + home - border, z));
             var fields = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, lat, next, flat, (x, z) -> map.applyAsInt(x + other - border, z));
             var client = java.net.http.HttpClient.newHttpClient();
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            gate.createContext("/", exchange -> {
                try (exchange) {
                    String path = exchange.getRequestURI().getPath();
                    boolean open = path.startsWith("/open/"), beyond = path.contains(file);
                    coverAsked.incrementAndGet();
                    if (beyond && !open && refused.get()) { exchange.sendResponseHeaders(403, -1); return; }
                    var ask = java.net.http.HttpRequest.newBuilder((beyond ? fields : world).coverBase.resolve(path.substring(path.indexOf('/', 1) + 1)));
                    String range = exchange.getRequestHeaders().getFirst("Range");
                    if (range != null) ask.header("Range", range);
                    var answer = client.send(ask.build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                    answer.headers().firstValue("Content-Range").ifPresent(value -> exchange.getResponseHeaders().set("Content-Range", value));
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length == 0 ? -1 : answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            gate.setExecutor(Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory()));
            gate.start();
            String base = "http://127.0.0.1:" + gate.getAddress().getPort();
            try (var open = new WorldCoverSource(URI.create(base + "/open/"), null, true, 64, 8, Duration.ofSeconds(10));
                 var shut = new WorldCoverSource(URI.create(base + "/shut/"), null, true, 64, 8, Duration.ofSeconds(10))) {
                java.util.function.Function<WorldCoverSource, EarthGenerator> make = cover -> {
                    var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(lat, lon), world.tiles, cover, climate, null, null,
                            new BareEarth(world.tiles, cover, null), roads);
                    earth.enableForestV2();
                    if (sea) earth.enableHydrologyV4();
                    earth.enableReliefV3();
                    if (sea) { earth.enableShoreV2(); earth.enableSeaFloor(); }
                    return earth;
                };
                use.run(make.apply(open), () -> make.apply(shut), () -> {
                    refused.set(false);
                    var forget = WorldCoverSource.class.getDeclaredMethod("forgetRefusals");
                    forget.setAccessible(true);
                    forget.invoke(shut);
                    int before = shut.arrivalCounter().getAsInt();
                    for (int wait = 0; wait < 1000 && shut.arrivalCounter().getAsInt() == before; wait++) {
                        shut.askRefused();
                        Thread.sleep(10);
                    }
                    assertTrue(shut.arrivalCounter().getAsInt() != before, "the file came");
                    return null;
                }, world.homeX, world.homeZ);
            }
        } finally { gate.stop(0); chelsa.stop(0); }
    }

    /** The blocks of a chunk column from two cubes under its ground to one over it. */
    private static List<BlockState> chunk(EarthGenerator earth, int cx, int cz) {
        int ground = earth.surfaceY(cx << 4, cz << 4) >> 4;
        List<BlockState> blocks = new ArrayList<>();
        for (int cy = ground - 2; cy <= ground + 1; cy++) {
            var cube = earth.generate(cx, cy, cz);
            for (int k = 0; k < 4096; k++) blocks.add(cube.getBlockState(k & 15, k >> 8, k >> 4 & 15));
        }
        return blocks;
    }

    private static int count(List<BlockState> blocks, Block of) { return (int) blocks.stream().filter(is -> is.is(of)).count(); }

    private static List<BlockState> tops(EarthGenerator earth, int x, int z) {
        List<BlockState> tops = new ArrayList<>();
        for (int level : new int[] {0, 3, 5}) for (int j = -500; j < 500; j += 64) for (int i = -500; i < 500; i += 64)
            tops.add(top(earth, level, (x + i) >> level << level, (z + j) >> level << level));
        return tops;
    }

    @Test void aTownsGroundIsMadeAnewWhenARefusedCoverFileComes() throws Exception {
        for (boolean sea : new boolean[] {false, true}) besideARefusedFile(sea, (start, late, arrive, x, z) -> {
            EarthGenerator earth = late.get();
            var green = tops(start, x, z);
            assertEquals(green.size(), count(green, Blocks.GRASS_BLOCK), "the fields beyond make it a flood plain");
            var chunk = chunk(start, x >> 4, z >> 4);
            assertEquals(0, count(tops(earth, x, z), Blocks.GRASS_BLOCK), "nothing tells of the fields yet");
            assertEquals(0, count(chunk(earth, x >> 4, z >> 4), Blocks.GRASS_BLOCK));
            arrive.call();
            assertEquals(green, tops(earth, x, z), "as from the start");
            assertEquals(chunk, chunk(earth, x >> 4, z >> 4), "as from the start");
        });
    }

    /** What the server thread gets, asking again each time it is told to, as the game does. */
    private static <T> T onServerThread(Callable<T> ask) throws Exception {
        var answer = new FutureTask<T>(() -> {
            for (int k = 0; ; k++) try { return ask.call(); } catch (MissingTerrainException later) {
                if (k == 1500) throw later;
                Thread.sleep(10);
            }
        });
        Thread server = new Thread(answer, "Server thread");
        server.setDaemon(true);
        server.start();
        return answer.get(60, TimeUnit.SECONDS);
    }

    @Test void theServerThreadMakesAWholeChunkWhileACoverFileIsRefusedAndAnewWhenItComes() throws Exception {
        besideARefusedFile(true, (start, late, arrive, x, z) -> {
            EarthGenerator server = late.get(), worker = late.get();
            int cx = x >> 4, cz = z >> 4;
            var without = onServerThread(() -> chunk(server, cx, cz));
            assertEquals(chunk(worker, cx, cz), without, "as any other thread makes it");
            assertEquals(0, count(without, Blocks.GRASS_BLOCK));
            arrive.call();
            assertEquals(chunk(start, cx, cz), onServerThread(() -> chunk(server, cx, cz)), "as from the start");
        });
    }

    private static Object cell(EarthGenerator earth, long key, java.util.function.Supplier<Object> make) throws Exception {
        var method = java.util.Arrays.stream(EarthGenerator.class.getDeclaredMethods()).filter(m -> m.getName().equals("townCell")).findFirst().orElseThrow();
        method.setAccessible(true);
        try { return method.invoke(earth, field(earth, "marshCells"), field(earth, "marshCellsInFlight"), key, 5L, make); }
        catch (java.lang.reflect.InvocationTargetException failed) {
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            throw failed;
        }
    }

    /** With what a cell is made of away, the loads of a second do not start a thread each that fails as well. */
    @Test void aCellThatFailedIsNotAskedForAgainForAWhile() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            var tried = new AtomicInteger();
            java.util.function.Supplier<Object> make = () -> { tried.incrementAndGet(); throw new MissingTerrainException("away"); };
            var told = new FutureTask<List<Class<?>>>(() -> {
                List<Class<?>> answers = new ArrayList<>();
                for (int k = 0; k < 40; k++) {
                    try { cell(wild, 78, make); } catch (MissingTerrainException missing) { answers.add(missing.getClass()); }
                    // Long enough for a thread to have tried and failed.
                    Thread.sleep(25);
                }
                return answers;
            });
            new Thread(told, "Server thread").start();
            var answers = told.get(30, TimeUnit.SECONDS);
            assertEquals(40, answers.size());
            assertEquals(io.earthplatform.geography.TerrainNotYetException.class, answers.getFirst());
            assertEquals(MissingTerrainException.class, answers.getLast());
            assertEquals(1, tried.get(), "threads started");
        });
    }

    private static long lacked(EarthGenerator earth) throws Exception {
        var method = EarthGenerator.class.getDeclaredMethod("lackMark");
        method.setAccessible(true);
        return (long) method.invoke(earth);
    }

    /** One thread makes a cell without a refused file, another waits for it: what either makes of it lacks the file. */
    @Test void whoeverTakesACellLacksWhatItLacks() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            var refused = new AtomicBoolean(true);
            java.util.function.BooleanSupplier good = refused::get;
            var made = new AtomicInteger();
            CountDownLatch begun = new CountDownLatch(1), go = new CountDownLatch(1);
            java.util.function.Supplier<Object> make = () -> {
                made.incrementAndGet();
                begun.countDown();
                try { assertTrue(go.await(20, TimeUnit.SECONDS)); } catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
                if (refused.get()) wild.lacks(good);
                return refused.get() ? "without" : "with";
            };
            Callable<Object[]> ask = () -> {
                long mark = lacked(wild);
                Object cell = cell(wild, 77, make);
                return new Object[] {cell, lacked(wild) != mark};
            };
            var first = new FutureTask<>(ask);
            var second = new FutureTask<>(ask);
            new Thread(first).start();
            assertTrue(begun.await(20, TimeUnit.SECONDS));
            Thread waiting = new Thread(second);
            waiting.start();
            for (int k = 0; k < 1000 && waiting.getState() != Thread.State.WAITING; k++) Thread.sleep(10);
            assertEquals(Thread.State.WAITING, waiting.getState());
            go.countDown();
            for (var asked : List.of(first, second)) {
                assertEquals("without", asked.get(20, TimeUnit.SECONDS)[0]);
                assertEquals(true, asked.get()[1], "the lack is noted by " + (asked == first ? "the one that made it" : "the one that waited"));
            }
            assertEquals(true, ask.call()[1], "and by who finds it later");
            assertEquals(1, made.get(), "made once while the file stays refused");
            // The server thread needs many at once, and comes back to all of them each time it is told to ask again.
            assertEquals(12, onServerThread(() -> {
                int have = 0;
                for (long key = 100; key < 112; key++) if ("without".equals(cell(wild, key, make))) have++;
                return have;
            }));
            refused.set(false);
            var after = ask.call();
            assertEquals("with", after[0]);
            assertEquals(false, after[1]);
        });
    }

    /** A worker in the midst of a column waits for the heights kilometres off; the server thread, asking for the same column, does not. */
    @Test void theServerThreadDoesNotWaitForAWorkersColumn() throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + 26) * 10), (int) Math.round((273.15 + 35) * 10), 900, ClimateSource.BWH);
        var roads = RoadFixture.map(folder, new Object[] {"", "motorway", RIYADH[0] + 0.03, RIYADH[1], RIYADH[0] + 0.03, RIYADH[1] + 0.001});
        CountDownLatch far = new CountDownLatch(1), go = new CountDownLatch(1);
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, RIYADH[0], RIYADH[1], (x, z) -> 600, (x, z) -> Math.hypot(x, z) < 1500 ? TOWN : CROP);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(RIYADH[0], RIYADH[1]), world.tiles, world.cover, climate, null, null,
                    new BareEarth(world.tiles, world.cover, null), roads);
            earth.enableForestV2();
            earth.enableReliefV3();
            world.terrariumGate = tile -> {
                if (!tile.startsWith("9/")) return true;
                far.countDown();
                try { return go.await(40, TimeUnit.SECONDS); } catch (InterruptedException stopped) { return false; }
            };
            int cx = world.homeX >> 4, cz = world.homeZ >> 4;
            var worker = new FutureTask<>(() -> chunk(earth, cx, cz));
            new Thread(worker).start();
            try {
                assertTrue(far.await(30, TimeUnit.SECONDS), "the worker reads the far heights");
                var told = new FutureTask<>(() -> {
                    try { chunk(earth, cx, cz); return false; } catch (TerrainNotYetException later) { return true; }
                });
                Thread server = new Thread(told, "Server thread");
                server.setDaemon(true);
                server.start();
                assertTrue(told.get(10, TimeUnit.SECONDS), "told to ask again");
            } finally { go.countDown(); }
            assertEquals(worker.get(60, TimeUnit.SECONDS), onServerThread(() -> chunk(earth, cx, cz)));
        } finally { chelsa.stop(0); }
    }

    /** A desert world with cities, or without, whose elevation tiles the server holds back until told to send those of a zoom's name. */
    private void slowly(boolean cities, IntBinaryOperator cover, java.util.function.Predicate<String> gate, Use use) throws Exception {
        HttpServer chelsa = EarthForestPlacementTest.chelsa((int) Math.round((273.15 + 26) * 10), (int) Math.round((273.15 + 35) * 10), 900, ClimateSource.BWH);
        var roads = RoadFixture.map(folder, new Object[] {"", "motorway", RIYADH[0] + 0.03, RIYADH[1], RIYADH[0] + 0.03, RIYADH[1] + 0.001});
        try (var world = new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, RIYADH[0], RIYADH[1], (x, z) -> 600, cover);
             var climate = new ClimateSource(URI.create("http://127.0.0.1:" + chelsa.getAddress().getPort() + "/"), null, true, 64, 2, Duration.ofSeconds(10))) {
            var earth = new EarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(RIYADH[0], RIYADH[1]), world.tiles, world.cover, climate, null, null,
                    new BareEarth(world.tiles, world.cover, null), cities ? null : roads);
            earth.enableForestV2();
            earth.enableReliefV3();
            world.terrariumGate = gate;
            use.run(null, earth, null, world.homeX, world.homeZ);
        } finally { chelsa.stop(0); }
    }

    private static boolean await(CountDownLatch latch) {
        try { return latch.await(40, TimeUnit.SECONDS); } catch (InterruptedException stopped) { return false; }
    }

    /** Starts a server thread that asks once for a cube, and returns once it waits for the column another makes. */
    private static FutureTask<Object> joinOnce(EarthGenerator earth, int cx, int cy, int cz) throws Exception {
        var asked = new FutureTask<Object>(() -> {
            try { return earth.generate(cx, cy, cz); } catch (MissingTerrainException later) { return later.getMessage(); }
        });
        Thread server = new Thread(asked, "Server thread");
        server.setDaemon(true);
        server.start();
        for (int k = 0; k < 2000 && !asked.isDone(); k++) {
            var stack = List.of(server.getStackTrace());
            int join = -1;
            for (int f = 0; f < stack.size(); f++) if (stack.get(f).getClassName().endsWith("RotatingCache") && stack.get(f).getMethodName().equals("join")) join = f;
            if (join >= 0 && stack.subList(join, Math.min(stack.size(), join + 5)).stream().anyMatch(f -> f.getClassName().endsWith("SurfaceGenerator") && f.getMethodName().equals("column"))) break;
            Thread.sleep(5);
        }
        return asked;
    }

    /** Blocks are put into a cube that is asked for once: where another thread is just making a plain column, it is waited for. */
    @Test void theServerThreadWaitsForAPlainColumnInTheMaking() throws Exception {
        for (boolean cities : new boolean[] {true, false}) {
            CountDownLatch begun = new CountDownLatch(1), go = new CountDownLatch(1);
            slowly(cities, (x, z) -> BARE, tile -> { begun.countDown(); return await(go); }, (old, earth, v3, x, z) -> {
                int cx = x >> 4, cz = z >> 4, cy = EarthGenerator.SEA + 600 >> 4;
                var worker = new FutureTask<>(() -> earth.generate(cx, cy, cz));
                new Thread(worker).start();
                FutureTask<Object> server;
                try {
                    assertTrue(await(begun));
                    server = joinOnce(earth, cx, cy, cz);
                    Thread.sleep(100);
                    assertTrue(!server.isDone(), "it waits");
                } finally { go.countDown(); }
                assertTrue(server.get(60, TimeUnit.SECONDS) instanceof net.minecraft.world.level.chunk.LevelChunkSection, "and is not told to ask again: " + server.get());
                worker.get(60, TimeUnit.SECONDS);
            });
        }
    }

    /** The worker comes to the cell only after the server thread has begun to wait for its column. */
    @Test void theServerThreadStopsWaitingWhereAColumnComesToATownsCell() throws Exception {
        CountDownLatch begun = new CountDownLatch(1), near = new CountDownLatch(1), go = new CountDownLatch(1);
        slowly(false, (x, z) -> Math.hypot(x, z) < 1500 ? TOWN : CROP, tile -> { begun.countDown(); return await(tile.startsWith("9/") ? go : near); }, (old, earth, v3, x, z) -> {
            int cx = x >> 4, cz = z >> 4, cy = EarthGenerator.SEA + 600 >> 4;
            var worker = new FutureTask<>(() -> earth.generate(cx, cy, cz));
            new Thread(worker).start();
            try {
                assertTrue(await(begun));
                var server = joinOnce(earth, cx, cy, cz);
                assertTrue(!server.isDone(), "it waits");
                near.countDown();
                assertTrue(server.get(20, TimeUnit.SECONDS) instanceof String, "told to ask again");
                assertTrue(!worker.isDone());
            } finally { near.countDown(); go.countDown(); }
            worker.get(60, TimeUnit.SECONDS);
            assertTrue(((Map<?, ?>) field(earth, "townsHeld")).isEmpty());
        });
    }

    /** Marsh in single pixels along a file's edge: with the next file refused, its land reads as water and the waterline takes them away. */
    @Test void marshAtTheEdgeOfARefusedFileIsThereOnceTheFileComes() throws Exception {
        double lat = 25.6;
        int meridian = -81;
        besideARefusedFile(lat, meridian, 12, (x, z) -> x < -60 || x >= 0 ? GRASS : x >= -10 && Math.floorMod(z, 30) < 10 ? WorldCoverSource.WETLAND : WorldCoverSource.WATER, true, (start, late, arrive, x, z) -> {
            EarthGenerator earth = late.get();
            int edge = (int) Math.round(start.grid().toBlock(lat, meridian)[0]);
            var there = onTop(start, edge, z);
            var without = onTop(earth, edge, z);
            assertTrue(!there.equals(without), "the next file tells");
            arrive.call();
            assertEquals(there, onTop(earth, edge, z), "as from the start");
        });
    }

    /** What lies on top of some chunks a hundred blocks west of a file's edge, and how often, for each chunk. */
    private static List<Map<String, Long>> onTop(EarthGenerator earth, int edge, int z) {
        List<Map<String, Long>> found = new ArrayList<>();
        for (int cz = (z >> 4) - 6; cz < (z >> 4) + 6; cz += 2) for (int cx = (edge - 130) >> 4; cx <= (edge - 90) >> 4; cx++) {
            Map<String, Long> tops = new java.util.TreeMap<>();
            var chunk = chunk(earth, cx, cz);
            for (int k = 0; k < 256; k++) {
                int at = chunk.size() - 256 + k;
                while (at >= 256 && chunk.get(at).isAir()) at -= 256;
                tops.merge(at + " " + chunk.get(at), 1L, Long::sum);
            }
            found.add(tops);
        }
        return found;
    }

    /** Where the map truly has nothing, a town's cell fetches no more than the pixel it read. */
    @Test void askingWhetherAFileWasRefusedFetchesNothing() throws Exception {
        besideARefusedFile(24.68, 48, 600, (x, z) -> x < -1000 ? TOWN : WorldCoverSource.NO_DATA, false, (start, late, arrive, x, z) -> {
            var type = Class.forName(EarthGenerator.class.getName() + "$TownCover").getDeclaredConstructor(EarthGenerator.class);
            type.setAccessible(true);
            var at = type.getDeclaringClass().getDeclaredMethod("at", double.class, double.class, int.class);
            at.setAccessible(true);
            for (int voxel : new int[] {1, 16, 64}) {
                assertEquals(WorldCoverSource.NO_DATA, start.cover(x + 1500, z, voxel));
                int before = coverAsked.get();
                assertEquals(WorldCoverSource.NO_DATA, at.invoke(type.newInstance(start), x + 1500.0, (double) z, voxel));
                assertEquals(before, coverAsked.get(), "at " + voxel + " blocks a voxel");
            }
        });
    }

    /** With no data on both sides of a file's edge, on one only for a refusal, the waterline still turns on what the refused file holds. */
    @Test void noDataBesideARefusedFileLacksThatFile() throws Exception {
        double lat = 24.68;
        int meridian = 48;
        besideARefusedFile(lat, meridian, 600, (x, z) -> x < 0 ? WorldCoverSource.NO_DATA : GRASS, true, (start, late, arrive, x, z) -> {
            EarthGenerator earth = late.get();
            var type = Class.forName(EarthGenerator.class.getName() + "$TownCover").getDeclaredConstructor(EarthGenerator.class);
            type.setAccessible(true);
            var at = type.getDeclaringClass().getDeclaredMethod("at", double.class, double.class, int.class);
            at.setAccessible(true);
            int edge = (int) Math.round(start.grid().toBlock(lat, meridian)[0]), moved = 0;
            for (int j = 0; j < 400; j += 5) for (int i = -12; i < 0; i++) {
                int px = edge + i, pz = z + j;
                if (start.warpedCoverPoint(px, pz, 1).longitude() >= meridian || start.cover(px, pz, 1) != GRASS) continue;
                moved++;
                long before = lacked(earth);
                assertEquals(WorldCoverSource.NO_DATA, at.invoke(type.newInstance(earth), (double) px, (double) pz, 1));
                assertTrue(lacked(earth) != before, "the refused file is missed at " + i + ", " + j);
            }
            assertTrue(moved > 5, "the waterline runs past the file's edge: " + moved);
        });
    }

    /** The filled-in classes meet along one line, and the plain is calm: no column stands alone among four others of another ground. */
    @Test void theFilledInGroundHasNoSingleSpecks() throws Exception {
        cairo((old, wild, v3, x, z) -> {
            assertTrue(alone(wild, x + 1500, z) <= 2, "along the desert's edge: " + alone(wild, x + 1500, z));
            assertEquals(0, alone(wild, x - 1100, z), "on the plain");
        });
    }

    /** How many columns of a strip 300 blocks by 60 have none beside them with the same of grass, mud, pool and sand on top. */
    private static int alone(EarthGenerator earth, int x, int z) {
        var ground = new Block[302][62];
        for (int i = 0; i < 302; i++) for (int j = 0; j < 62; j++) {
            Block top = top(earth, 0, x + i, z + j).getBlock();
            ground[i][j] = top == Blocks.RED_SAND ? Blocks.SAND : top;
        }
        int alone = 0;
        for (int i = 1; i <= 300; i++) for (int j = 1; j <= 60; j++) {
            Block is = ground[i][j];
            if (is != ground[i - 1][j] && is != ground[i + 1][j] && is != ground[i][j - 1] && is != ground[i][j + 1]) alone++;
        }
        return alone;
    }
}
