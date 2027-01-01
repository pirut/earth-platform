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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A cube of a world with cities that the server thread must have now, with nothing of its plan made yet. */
class CityLoadNowTest {
    private static final double LATITUDE = 49.1, LONGITUDE = -0.25;
    @TempDir Path folder;

    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private static EarthShorelineTest.SyntheticWorld map() throws Exception {
        return new EarthShorelineTest.SyntheticWorld(EarthShorelineTest.biomes, LATITUDE, LONGITUDE, (dx, dz) -> 40, (dx, dz) -> 40);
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
