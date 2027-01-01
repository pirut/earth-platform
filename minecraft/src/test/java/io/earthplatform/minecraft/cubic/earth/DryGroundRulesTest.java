package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Where {@link DryGround} lays sand, how much of it and of which colour, without any terrain. */
class DryGroundRulesTest {
    @BeforeAll static void boot() throws Exception { EarthShorelineTest.bootRegistries(); }

    private final MountainGround.Noise noise = new SimplexNoise(new LegacyRandomSource(5))::getValue;

    @Test void sandGathersInHollowsAndOnNoSlope() {
        assertEquals(0, DryGround.gathered(3, 0));
        assertTrue(DryGround.gathered(8, 0) < DryGround.gathered(14, 0) && DryGround.gathered(14, 0) < DryGround.gathered(40, 0));
        // Never all of a hollow, and none where a slope begins to show its rock.
        assertTrue(DryGround.gathered(400, 0) < 0.7);
        for (double slope = DryGround.ROCKY; slope < 2; slope += 0.05) assertEquals(0, DryGround.gathered(40, slope));
    }

    @Test void limestonePlainsAreBrightButNotAllSand() {
        assertEquals(1, DryGround.sandy(false, 170, 0));
        assertTrue(DryGround.sandy(true, 170, 0) < 0.4);
        assertEquals(0, DryGround.sandy(false, 95, 0));
        // The Namib is darker than pale sand, and sand for all that.
        assertEquals(1, DryGround.sandy(false, 95, 0.55));
    }

    /** The ground of a plain as the generator lays it, without its terrain. */
    private BlockState floor(int kind, double light, double red, int x, int z, int voxel) {
        return DryGround.sand(noise, x, z, DryGround.sandy(kind == DryMaps.PALE, light, red), 0, voxel) ? DryGround.sandOf(noise, kind == DryMaps.RED, x, z, red, 0, voxel) : DryGround.stony(noise, kind, x, z, light, red, 0, voxel);
    }

    /** How bright the ground blocks look, 0 to 255: the mean of each one's texture. Their map colours are others, tuff's near black. */
    private static final java.util.Map<String, Integer> BRIGHT = java.util.Map.ofEntries(java.util.Map.entry("blackstone", 39), java.util.Map.entry("brown_terracotta", 57), java.util.Map.entry("smooth_basalt", 73),
            java.util.Map.entry("coarse_dirt", 93), java.util.Map.entry("orange_terracotta", 102), java.util.Map.entry("tuff", 108), java.util.Map.entry("terracotta", 108), java.util.Map.entry("dripstone_block", 114),
            java.util.Map.entry("packed_mud", 114), java.util.Map.entry("light_gray_terracotta", 114), java.util.Map.entry("granite", 115), java.util.Map.entry("red_sandstone", 115), java.util.Map.entry("red_sand", 121),
            java.util.Map.entry("stone", 126), java.util.Map.entry("gravel", 129), java.util.Map.entry("andesite", 136), java.util.Map.entry("white_terracotta", 186), java.util.Map.entry("diorite", 189),
            java.util.Map.entry("sand", 206), java.util.Map.entry("sandstone", 212), java.util.Map.entry("calcite", 224));

    static double bright(BlockState s) { return BRIGHT.get(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath()); }

    /** A desert floor is one quiet ground with drifts of another on it, and calmer with distance: two or three blocks mixed one by one flickered like an old television. */
    @Test void aPlainIsOneGroundWithDrifts() {
        double[][] floors = {{DryMaps.VOLCANIC, 125, 0.1}, {DryMaps.VOLCANIC, 98, 0.1}, {DryMaps.VOLCANIC, 112, 0.1}, {DryMaps.RED, 128, 0.25}, {DryMaps.RED, 110, 0.1}, {DryMaps.PALE, 130, 0}, {DryMaps.PALE, 130, 0.07}, {DryMaps.PALE, 143, 0}, {DryMaps.PALE, 155, 0}, {DryMaps.PALE, 175, 0}, {DryMaps.TAN, 135, 0.1}, {DryMaps.UNKNOWN, 90, 0.9}};
        for (double[] floor : floors) for (int voxel : new int[] {1, 2, 8, 32}) {
            int pairs = 0, differ = 0, windows = 0;
            double jump = 0, lead = 0;
            for (int w = 0; w < 200; w++) {
                int x0 = w % 20 * 1713 * 8, z0 = w / 20 * 1911 * 8;
                var seen = new java.util.HashMap<Block, Integer>();
                for (int k = 0; k < 256; k++) {
                    BlockState here = floor((int) floor[0], floor[1], floor[2], x0 + (k & 15) * voxel, z0 + (k >> 4) * voxel, voxel), next = floor((int) floor[0], floor[1], floor[2], x0 + (k & 15) * voxel + voxel, z0 + (k >> 4) * voxel, voxel);
                    seen.merge(here.getBlock(), 1, Integer::sum);
                    pairs++;
                    if (here != next) { differ++; jump += Math.abs(bright(here) - bright(next)); }
                }
                windows++;
                lead += seen.values().stream().mapToInt(n -> n).max().orElseThrow() / 256.0;
            }
            String where = "kind " + (int) floor[0] + " light " + floor[1] + " voxel " + voxel + ": ";
            assertTrue(lead / windows > 0.8, where + "leading " + lead / windows);
            assertTrue(differ < 0.07 * pairs, where + "differ " + differ / (double) pairs);
            assertTrue(jump / pairs < 2.5, where + "jump " + jump / pairs);
        }
    }

    /** The drifts are marks of their own size in their own place: a far level has the same ones until they are too small for it, and then none. */
    @Test void driftsStayInPlaceAndFadeFromAfar() {
        int near = 0, same = 0, far = 0;
        for (int k = 0; k < 40_000; k++) {
            int x = k % 200 * 2, z = k / 200 * 2;
            boolean drift = DryGround.drift(noise, x, z, 0, 1);
            if (drift) near++;
            if (drift == DryGround.drift(noise, x, z, 0, 2)) same++;
            if (DryGround.drift(noise, x * 16, z * 16, 0, 16)) far++;
        }
        assertTrue(near > 0.04 * 40_000 && near < 0.25 * 40_000, "drifts " + near);
        assertTrue(same > 0.95 * 40_000, "in place " + same);
        assertEquals(0, far);
    }

    /** Pale and dusty terracotta were purple together in the middle of the Atacama. A warm plain of lime is tan. */
    @Test void warmLimestonePlainsAreTan() {
        int tan = 0;
        for (int k = 0; k < 10_000; k++) if (DryGround.stony(noise, DryMaps.PALE, k % 100 * 97, k / 100 * 97, 128, 0.09, 0, 1).is(Blocks.PACKED_MUD)) tan++;
        assertTrue(tan > 7_000, "tan " + tan);
    }

    /** Riyadh stood on white terracotta over half of its ground. A bare limestone plain is tan gravel where it is dull and buff sandstone and sand where it is bright, and nowhere white or pinkish. */
    @Test void brightLimestonePlainsAreTanAndBuff() {
        var fits = java.util.Set.of(Blocks.PACKED_MUD, Blocks.DRIPSTONE_BLOCK, Blocks.GRAVEL, Blocks.SANDSTONE, Blocks.SAND);
        for (double light : new double[] {120, 145, 155, 175}) for (int voxel : new int[] {1, 8}) {
            int tan = 0, buff = 0;
            for (int k = 0; k < 10_000; k++) {
                int x = k % 100 * 297, z = k / 100 * 297;
                BlockState s = floor(DryMaps.PALE, light, 0, x, z, voxel), scrub = DryGround.scrub(noise, DryMaps.PALE, x, z, light, 0, 0, voxel);
                assertTrue(fits.contains(s.getBlock()), s + " at " + light);
                assertTrue(!scrub.is(Blocks.WHITE_TERRACOTTA) && !scrub.is(Blocks.SANDSTONE) && !scrub.is(Blocks.DIORITE), scrub + " at " + light);
                if (s.is(Blocks.PACKED_MUD)) tan++;
                if (s.is(Blocks.SANDSTONE) || s.is(Blocks.SAND)) buff++;
            }
            assertTrue(light < 130 ? tan > 7_000 : light < 150 || buff > 6_500, light + ": tan " + tan + ", buff " + buff);
        }
    }

    /** What a dead bush falls off is none of the scrub's ground, and the rest of it looks as the plain does. */
    @Test void bushesCanStandOnTheScrubsGround() {
        for (int kind : new int[] {DryMaps.PALE, DryMaps.TAN, DryMaps.VOLCANIC, DryMaps.PLUTONIC}) for (double light : new double[] {90, 110, 130}) {
            int holds = 0;
            for (int k = 0; k < 10_000; k++) {
                BlockState s = DryGround.scrub(noise, kind, k % 100 * 97, k / 100 * 97, light, 0.03, 0.03, 1);
                assertTrue(!s.is(Blocks.PACKED_MUD) && !s.is(Blocks.DRIPSTONE_BLOCK), s.toString());
                if (s.is(Blocks.LIGHT_GRAY_TERRACOTTA) || s.is(Blocks.COARSE_DIRT)) holds++;
            }
            assertTrue(kind == DryMaps.PALE || holds > 9_500, "kind " + kind + " light " + light + ": " + holds);
        }
    }

    private double share(Block block, boolean redRock, double red) {
        int of = 0;
        for (int k = 0; k < 10_000; k++) if (DryGround.sandOf(noise, redRock, k % 100 * 97, k / 100 * 97, red, 0, 1).is(block)) of++;
        return of / 10_000.0;
    }

    @Test void sandIsAsRedAsItsLand() {
        assertEquals(1, share(Blocks.SAND, false, 0.1));
        // Between red rocks it is mostly pinkish, and never pale and orange mixed.
        assertTrue(share(Blocks.WHITE_TERRACOTTA, true, 0.1) > 0.5, "pink " + share(Blocks.WHITE_TERRACOTTA, true, 0.1));
        assertEquals(0, share(Blocks.RED_SAND, true, 0.1));
        assertEquals(1, share(Blocks.RED_SAND, true, 0.58));
        double earth = 1 - share(Blocks.RED_SAND, false, 0.9);
        assertTrue(earth > 0.04 && earth < 0.25, "earth " + earth);
    }
}
