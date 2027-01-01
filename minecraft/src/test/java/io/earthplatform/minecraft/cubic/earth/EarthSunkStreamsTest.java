package io.earthplatform.minecraft.cubic.earth;

import static io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.columns;
import static io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.wet;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateServer;
import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.MercatorGrid;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthFaintRiversTest.Line;
import io.earthplatform.minecraft.cubic.earth.EarthShorelineTest.SyntheticWorld;
import java.nio.file.Path;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@link SunkStreams} in the world: ground, water and far terrain where the elevation has a stream over lava. */
@Timeout(120)
class EarthSunkStreamsTest {
    /** Lava on the dry side of Hawaii; lava north of Askja; and the Hvítá below Gullfoss. */
    private static final double[] KONA = {19.929, -155.831}, ODADAHRAUN = {65.35, -16.95}, HVITA = {64.3195, -20.1285};

    @BeforeAll
    static void boot() throws Exception {
        if (EarthShorelineTest.biomes == null) EarthShorelineTest.bootRegistries();
    }

    private static SyntheticWorld land(double[] at, int cover, DoubleBinaryOperator metres) throws Exception {
        return new SyntheticWorld(EarthShorelineTest.biomes, new EarthSettings(at[0], at[1], 1 / Math.cos(Math.toRadians(at[0])), MercatorGrid.PROJECTION_ID), metres, (x, z) -> cover);
    }

    private static EarthGenerator generator(SyntheticWorld world, Line line, ClimateSource climate, int hydrology) {
        EarthGenerator generator = new EarthGenerator(1234L, EarthShorelineTest.biomes, world.generator.settings(), world.tiles, world.cover, climate, null, line.map);
        generator.data(null, true, false);
        if (hydrology == 4) generator.enableHydrologyV4(line.source); else generator.enableHydrologyV3();
        return generator;
    }

    /** Whether v4 leaves a world's stream; v3 always has it. */
    private static boolean stays(double[] at, int cover, DoubleBinaryOperator metres, ClimateSource climate) throws Exception {
        try (SyntheticWorld world = land(at, cover, metres); Line line = new Line(world, 0, true)) {
            int[] before = columns(world, generator(world, line, climate, 3), true), now = columns(world, generator(world, line, climate, 4), true);
            for (int level = 0; level <= 3; level++) assertTrue(wet(before, level) > 300, "v3 has it at level " + level + ": " + wet(before, level));
            if (wet(now, 0) == 0) {
                for (int level = 1; level <= 3; level++) assertEquals(0, wet(now, level), "level " + level);
                assertArrayEquals(now, columns(world, generator(world, line, climate, 4), false), "one thread or many");
                return false;
            }
            // v4 also brings the banks up to the water (EarthWaterBanksTest), which is not this rule's: by four blocks at most, and never down.
            for (int k = 0; k < before.length; k++) {
                if (k % 5 != 0) assertEquals(before[k], now[k], "all of the water or nothing, at " + k);
                else assertTrue(now[k] >= before[k] && now[k] <= before[k] + 4, "ground at " + k + ": " + before[k] + " to " + now[k]);
            }
            return true;
        }
    }

    @Test
    void aStreamOverBareLavaIsGroundNearAndFar(@TempDir Path folder) throws Exception {
        DoubleBinaryOperator flat = (x, z) -> 500, valley = (x, z) -> 500 + Math.min(40, Math.abs(z) / 4);
        try (ClimateServer warm = new ClimateServer(20); ClimateServer cold = new ClimateServer(0);
             ClimateSource kona = warm.source(folder.resolve("warm")); ClimateSource snow = cold.source(folder.resolve("cold"))) {
            assertEquals(false, stays(KONA, WorldCoverSource.BARE, flat, kona));
            assertEquals(true, stays(KONA, WorldCoverSource.GRASSLAND, flat, kona), "grass drinks from it");
            assertEquals(true, stays(KONA, WorldCoverSource.BARE, valley, kona), "water cut it a valley");
            assertEquals(true, stays(KONA, WorldCoverSource.BARE, flat, snow), "melting snow");
            assertEquals(true, stays(new double[] {36.2, -105.8}, WorldCoverSource.BARE, flat, kona), "no basalt");
        }
    }

    @Test
    void inIcelandTheMapOfItsRiversDecides() throws Exception {
        assertEquals(false, stays(ODADAHRAUN, WorldCoverSource.GRASSLAND, (x, z) -> 500, null));
        assertEquals(true, stays(HVITA, WorldCoverSource.BARE, (x, z) -> 500, null));
    }
}
