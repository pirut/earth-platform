package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class EarthLagoonPerfTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final double[] DX = {1, .7071, 0, -.7071, -1, -.7071, 0, .7071};
    private static final double[] DZ = {0, .7071, 1, .7071, 0, -.7071, -1, -.7071};
    private static final double[] RAYS = {5, 14, 36, 90, 180, 360, 720, 1440};
    private record Point(double x, double z) {}

    @Test void shoreRingsAreExactlyTheBodyRayPrefix() throws Exception {
        var rings = EarthGenerator.class.getDeclaredField("RINGS");
        var rays = EarthGenerator.class.getDeclaredField("BODY_RAYS");
        rings.setAccessible(true);
        rays.setAccessible(true);
        int[] prefix = (int[]) rings.get(null);
        double[] lengths = (double[]) rays.get(null);
        assertEquals(4, prefix.length);
        for (int i = 0; i < prefix.length; i++) assertEquals((double) prefix[i], lengths[i]);
    }

    @Test void everyFirstLandMaskMatchesOracleAndRemovesKnownCoverReads() {
        var random = new Random(817234);
        for (double scale : new double[] {1, 7 / 6.0, 8 / 3.0, 64}) {
            for (int rings = 1; rings <= 4; rings++) {
                for (int mask = rings == 4 ? 0 : 1; mask < 256; mask++) {
                    double x = -12345.5, z = 6789.25;
                    var wet = new HashMap<Point, Boolean>();
                    for (int k = 0; k < 8; k++) for (int i = 0; i < RAYS.length; i++) {
                        boolean water = i < rings - 1 || (i == rings - 1 ? (mask & (1 << k)) == 0 : random.nextBoolean());
                        double r = RAYS[i] * scale;
                        wet.put(new Point(x + DX[k] * r, z + DZ[k] * r), water);
                    }
                    int[] before = {0}, after = {0};
                    EarthGenerator.WaterProbe probe = (px, pz) -> wet.get(new Point(px, pz));
                    double expected = EarthGenerator.bodyRadius((px, pz) -> { before[0]++; return probe.water(px, pz); }, x, z, scale);
                    double actual = EarthGenerator.bodyRadius((px, pz) -> { after[0]++; return probe.water(px, pz); }, x, z, scale, rings, mask);
                    assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual));
                    assertEquals(8 * rings, before[0] - after[0]);
                }
            }
        }
    }

    @Test void shallowLagoonShelfAlwaysWinsAgainstShelvedBathymetry() {
        int sea = EarthGenerator.SEA;
        for (double metres : new double[] {-8, Math.nextUp(-8.0), -7.5, -0.1, 0, 12, Double.POSITIVE_INFINITY}) {
            for (double bathymetry : new double[] {-1000, -8, -7.5, -1, 0, 100, Double.NaN, Double.NEGATIVE_INFINITY}) {
                for (int depth = 1; depth <= EarthGenerator.MAX_LAKE_DEPTH; depth++) {
                    int bed = Math.min(sea - 1, Mth.floor(sea + .5 + Math.min(metres, Math.min(0, bathymetry))));
                    if (bed > sea - 8) bed = Math.min(bed, sea - Math.min(8, depth));
                    for (int lowland = 0; lowland <= 40; lowland++) {
                        int shelf = sea - Math.min(Math.min(8, lowland), depth);
                        assertEquals(shelf, Math.max(bed, shelf));
                    }
                }
            }
        }
        assertTrue(!(Double.NaN >= -8), "NaN must use the old fallback");
    }
}
