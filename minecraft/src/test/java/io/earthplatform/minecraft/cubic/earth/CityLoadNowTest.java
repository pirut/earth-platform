package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.TerrainNotYetException;
import io.earthplatform.geography.globe.CityFixture;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.TestTags;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A cube of a world with cities that the server thread must have now, with nothing of its plan made yet. */
class CityLoadNowTest {
    private static final double LATITUDE = 49.1, LONGITUDE = -0.25;
    @TempDir Path folder;

    private static Map<TagKey<Block>, List<Holder<Block>>> previousTags;

    @BeforeAll static void boot() throws Exception {
        EarthShorelineTest.bootRegistries();
        // Unit tests load no data packs, and without the dirt tag no tree can root.
        var blocks = BuiltInRegistries.BLOCK;
        previousTags = TestTags.held(blocks);
        var tags = new HashMap<>(previousTags);
        tags.put(BlockTags.DIRT, Stream.of(Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT).<Holder<Block>>map(blocks::wrapAsHolder).toList());
        tags.put(BlockTags.LEAVES, blocks.stream().filter(b -> b instanceof LeavesBlock).<Holder<Block>>map(blocks::wrapAsHolder).toList());
        blocks.bindTags(tags);
    }

    @AfterAll static void restoreTags() { if (previousTags != null) TestTags.restore(BuiltInRegistries.BLOCK, previousTags); }

    private static EarthShorelineTest.SyntheticWorld map() throws Exception { return map(WorldCoverSource.CROPLAND); }
    private static EarthShorelineTest.SyntheticWorld map(int cover) throws Exception {
        return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LATITUDE, LONGITUDE, (dx, dz) -> 40, (dx, dz) -> cover);
    }

    private static CityEarthGenerator city(EarthShorelineTest.SyntheticWorld map, Path save, CityEarthGenerator.Style style) {
        var city = new CityEarthGenerator(1234L, EarthShorelineTest.biomes, EarthSettings.at(LATITUDE, LONGITUDE), map.tiles, map.cover,
                null, null, null, null, save, false, style);
        city.customTrees(true);
        long id = 0;
        while (FieldRules.Region.BOCAGE.crop(id) != FieldRules.Crop.RIPE || FieldRules.Region.BOCAGE.bound(id) != FieldRules.Bound.NONE) id++;
        long ripe = id;
        city.enableFields((south, west, north, east) -> (latitude, longitude) -> new FieldShapes.Hit(ripe, "30UYV_0_0-35518", 40), true);
        return city;
    }

    /** As on the server's own thread, which ticks the generator's world. */
    private static <T> T onServer(CityEarthGenerator city, Callable<T> ask) throws Exception {
        var answer = new FutureTask<>(ask);
        Thread thread = new Thread(answer, "Server thread");
        thread.setDaemon(true);
        GameTestServer server = FakeGame.make(GameTestServer.class);
        FakeGame.set(MinecraftServer.class, "serverThread", server, thread);
        FakeGame.set(CityEarthGenerator.class, "server", city, server);
        thread.start();
        return answer.get(120, TimeUnit.SECONDS);
    }

    private static LevelChunkSection cube(CityEarthGenerator city, EarthShorelineTest.SyntheticWorld map) {
        int cy = EarthGenerator.SEA + 40 >> 4;
        return city.generate(map.homeX >> 4, cy, map.homeZ >> 4, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    private static boolean asksAgain(CityEarthGenerator city, Throwable failure) {
        for (; failure != null; failure = failure.getCause()) if (city.askAgain(failure)) return true;
        return false;
    }

    @Test void aCubeWithAColdPlanComesByAskingAgain() throws Exception {
        for (var style : new CityEarthGenerator.Style[] {CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.STREETS_V4}) {
            Path save = folder.resolve(style.pin());
            roads(save);
            try (var map = map()) {
                CityEarthGenerator city = city(map, save, style);
                int[] asked = new int[1];
                LevelChunkSection made = onServer(city, () -> {
                    for (; ; asked[0]++) try { return cube(city, map); }
                    catch (MissingTerrainException later) {
                        // Any other answer would end the load, and with it the edit that needs the cube.
                        assertTrue(asksAgain(city, later), style + ", try " + (asked[0] + 1) + ": " + later);
                        Thread.sleep(20);
                    }
                });
                assertNotNull(made);
                assertFalse(made.hasOnlyAir(), "the ground");
                assertTrue(asked[0] > 0, "nothing was ready at the first try");
                LevelChunkSection workers = cube(city(map, save, style), map);
                for (int i = 0; i < 4096; i++) assertEquals(workers.getBlockState(i & 15, i >> 8, i >> 4 & 15), made.getBlockState(i & 15, i >> 8, i >> 4 & 15), style + ", block " + i);
            }
        }
    }

    private static final int SIDE = 4, GROUND = EarthGenerator.SEA + 40 >> 4;

    private static LevelChunkSection cube(CityEarthGenerator city, int cx, int cy, int cz) {
        return city.generate(cx, cy, cz, new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    /** The cubes of a square of columns with the road through it, at the ground and over it; with {@code beside}, those round it. */
    private static Map<String, LevelChunkSection> cubes(EarthShorelineTest.SyntheticWorld map, boolean beside, Cubes from) throws Exception {
        Map<String, LevelChunkSection> made = new java.util.TreeMap<>();
        int x0 = (map.homeX >> 4) - SIDE / 2, z0 = (map.homeZ >> 4) - SIDE / 2;
        for (int cy = GROUND; cy <= GROUND + 1; cy++) for (int dz = -1; dz <= SIDE; dz++) for (int dx = -1; dx <= SIDE; dx++) {
            boolean outside = dx < 0 || dz < 0 || dx == SIDE || dz == SIDE;
            if (outside == beside) made.put(dx + " " + cy + " " + dz, from.at(x0 + dx, cy, z0 + dz));
        }
        return made;
    }
    private interface Cubes { LevelChunkSection at(int cx, int cy, int cz) throws Exception; }

    private static int different(Map<String, LevelChunkSection> a, Map<String, LevelChunkSection> b) {
        assertEquals(a.keySet(), b.keySet());
        int count = 0;
        for (var at : a.entrySet()) for (int i = 0; i < 4096; i++)
            if (at.getValue().getBlockState(i & 15, i >> 8, i >> 4 & 15) != b.get(at.getKey()).getBlockState(i & 15, i >> 8, i >> 4 & 15)) count++;
        return count;
    }
    private static long logs(Map<String, LevelChunkSection> made) {
        return made.values().stream().mapToLong(cube -> java.util.stream.IntStream.range(0, 4096)
                .filter(i -> cube.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock() instanceof RotatedPillarBlock).count()).sum();
    }

    private static LevelChunkSection asking(CityEarthGenerator city, int cx, int cy, int cz) throws Exception { return asking(city, () -> cube(city, cx, cy, cz)); }
    private static <T> T asking(CityEarthGenerator city, Callable<T> ask) throws Exception {
        for (int k = 0; ; k++) try { return ask.call(); }
        catch (MissingTerrainException later) {
            assertTrue(k < 1500 && asksAgain(city, later), "try " + (k + 1) + ": " + later);
            Thread.sleep(20);
        }
    }

    /** No tree stands on a road, whoever makes the cube, and what the server thread leaves behind for the workers is right too. */
    @Test void aWoodedRoadIsTheSameWhoeverMakesIt() throws Exception {
        for (var style : new CityEarthGenerator.Style[] {CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.STREETS_V4}) {
            Path save = folder.resolve("wood " + style.pin());
            roads(save);
            try (var map = map(WorldCoverSource.TREE_COVER)) {
                CityEarthGenerator first = city(map, save, style), second = city(map, save, style);
                var inside = cubes(map, false, (cx, cy, cz) -> cube(first, cx, cy, cz));
                var beside = cubes(map, true, (cx, cy, cz) -> cube(first, cx, cy, cz));
                assertTrue(logs(inside) > 100, "a wood: " + logs(inside));
                assertEquals(0, different(inside, cubes(map, false, (cx, cy, cz) -> cube(second, cx, cy, cz))), style + ", two workers");

                CityEarthGenerator cold = city(map, save, style);
                var server = onServer(cold, () -> cubes(map, false, (cx, cy, cz) -> asking(cold, cx, cy, cz)));
                assertEquals(0, different(inside, server), style + ", the server thread");
                assertEquals(0, different(beside, cubes(map, true, (cx, cy, cz) -> cube(cold, cx, cy, cz))), style + ", a worker beside them");

                // Here the server thread only asks how high the ground is, before anyone has a plan. It is told at once.
                CityEarthGenerator asked = city(map, save, style);
                onServer(asked, () -> cubes(map, false, (cx, cy, cz) -> { asking(asked, () -> asked.lowestGround(cx, cz)); return null; }));
                assertTrue(((Set<?>) value(asked, "awaited")).isEmpty() && ((Set<?>) value(asked, "requested")).isEmpty(), "no plan is asked for");
                // And makes a cube itself after that, which a worker then makes the others beside.
                int hx = map.homeX >> 4, hz = map.homeZ >> 4;
                var one = onServer(asked, () -> asking(asked, hx, GROUND, hz));
                assertEquals(0, different(Map.of("one", cube(first, hx, GROUND, hz)), Map.of("one", one)), style + ", after its own question");
                assertEquals(0, different(inside, cubes(map, false, (cx, cy, cz) -> cube(asked, cx, cy, cz))), style + ", a worker after its question");
            }
        }
    }

    /** One after another, the plans of the chunks that trees reach in from would use up the second a load has. */
    @Test void thePlansRoundACubeAreAskedForTogether() throws Exception {
        for (var style : new CityEarthGenerator.Style[] {CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.STREETS_V4}) {
            Path save = folder.resolve("round " + style.pin());
            roads(save);
            try (var map = map(WorldCoverSource.TREE_COVER)) {
                CityEarthGenerator city = city(map, save, style);
                int cx = map.homeX >> 4, cz = map.homeZ >> 4;
                onServer(city, () -> {
                    assertThrowsExactly(TerrainNotYetException.class, () -> cube(city, cx, GROUND, cz));
                    for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                        for (int k = 0; k < 3000 && planned(city, cx + dx, cz + dz) == null; k++) Thread.sleep(20);
                        assertNotNull(planned(city, cx + dx, cz + dz), style + ", beside " + dx + ", " + dz);
                    }
                    return cube(city, cx, GROUND, cz);
                });
            }
        }
    }

    /** Sixteen landings that wait for a slow map must not keep a cube from being made, and nobody is told to wait for nothing. */
    @Test void landingsAndCubesDoNotTakeEachOthersPlaces() throws Exception {
        Path save = folder.resolve("places");
        roads(save);
        try (var map = map()) {
            int cx = map.homeX >> 4, cz = map.homeZ >> 4;
            long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
            CityEarthGenerator city = city(map, save, CityEarthGenerator.Style.HORIZON_V3);
            Set<Long> landings = value(city, "requested");
            for (long k = 1; k <= CityEarthGenerator.MAX_LANDINGS; k++) landings.add(key + 1000 * k);
            onServer(city, () -> {
                var asked = new ArrayList<Runnable>();
                assertThrowsExactly(MissingTerrainException.class, () -> city.landingIfReady(map.homeX, map.homeZ, asked::add));
                assertTrue(asked.isEmpty(), "no place for another landing");
                return asking(city, cx, GROUND, cz);
            });

            CityEarthGenerator full = city(map, save, CityEarthGenerator.Style.HORIZON_V3);
            Set<Long> others = value(full, "awaited");
            for (long k = 1; k <= CityEarthGenerator.MAX_AWAITED; k++) others.add(key + 1000 * k);
            onServer(full, () -> assertThrowsExactly(MissingTerrainException.class, () -> cube(full, cx, GROUND, cz), "nobody was asked"));

            // A worker is making the plan already, for a cube of its own.
            CityEarthGenerator busy = city(map, save, CityEarthGenerator.Style.HORIZON_V3);
            Map<Long, Object> loading = value(busy, "loading");
            Set<Long> places = value(busy, "awaited");
            loading.put(key, new java.util.concurrent.CompletableFuture<>());
            onServer(busy, () -> {
                var asked = new ArrayList<Runnable>();
                assertThrowsExactly(MissingTerrainException.class, () -> busy.landingIfReady(map.homeX, map.homeZ, asked::add));
                assertThrowsExactly(TerrainNotYetException.class, () -> cube(busy, cx, GROUND, cz));
                assertTrue(asked.isEmpty() && !places.contains(key), "a second task for the same plan");
                return null;
            });
        }
    }

    @SuppressWarnings("unchecked") private static <T> T value(CityEarthGenerator city, String name) throws Exception {
        var field = CityEarthGenerator.class.getDeclaredField(name);
        field.setAccessible(true);
        return (T) field.get(city);
    }
    private static Object planned(CityEarthGenerator city, int cx, int cz) throws Exception {
        var method = CityEarthGenerator.class.getDeclaredMethod("planned", long.class);
        method.setAccessible(true);
        return method.invoke(city, ((long) cx << 32) ^ (cz & 0xffffffffL));
    }

    /** With the map of a city away, an edit there fails at once, and does not use up the second all edits share. */
    @Test void aPlanThatFailedIsNotWaitedForForAWhile() throws Exception {
        for (var style : new CityEarthGenerator.Style[] {CityEarthGenerator.Style.HORIZON_V3, CityEarthGenerator.Style.STREETS_V4}) try (var map = map()) {
            // No tile of the city's map is there, and none can be downloaded.
            CityEarthGenerator city = city(map, folder.resolve("away " + style.pin()), style);
            onServer(city, () -> {
                assertThrowsExactly(TerrainNotYetException.class, () -> cube(city, map), "a worker is asked first");
                MissingTerrainException told = null;
                for (int k = 0; k < 3000 && (told == null || asksAgain(city, told)); k++) {
                    Thread.sleep(20);
                    try { cube(city, map); } catch (MissingTerrainException later) { told = later; }
                }
                assertNotNull(told);
                assertFalse(asksAgain(city, told), "still told to ask again: " + told);
                assertThrowsExactly(MissingTerrainException.class, () -> cube(city, map));
                return null;
            });
        }
    }

    @Test void aFailureCountsForAWhileOnly() {
        long now = System.nanoTime();
        assertFalse(AskedLater.failedLately(null));
        assertTrue(AskedLater.failedLately(now));
        assertFalse(AskedLater.failedLately(now - AskedLater.PAUSE));
        assertThrowsExactly(MissingTerrainException.class, () -> { throw AskedLater.lacking(now, "away"); });
        assertThrowsExactly(TerrainNotYetException.class, () -> { throw AskedLater.lacking(now - AskedLater.PAUSE, "on its way"); });
    }

    /** A minor road from west to east through home, and nothing else for tiles around. */
    private static void roads(Path save) throws java.io.IOException {
        double across = (LONGITUDE + 180) / 360 * 16384;
        double down = (1 - Math.log(Math.tan(Math.toRadians(LATITUDE)) + 1 / Math.cos(Math.toRadians(LATITUDE))) / Math.PI) / 2 * 16384;
        int tx = (int) across, ty = (int) down, z = (int) ((down - ty) * 4096);
        for (int j = -2; j <= 2; j++) for (int i = -2; i <= 2; i++) {
            CityFixture.write(save, tx + i, ty + j, j == 0 ? CityFixture.road("", "minor", -64, z, 4160, z + 5) : new byte[0]);
        }
    }
}
