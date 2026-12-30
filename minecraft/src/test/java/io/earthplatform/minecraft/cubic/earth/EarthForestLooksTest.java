package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.CubicSettings;
import io.earthplatform.minecraft.cubic.earth.EarthForestV2Test.Forest;
import io.earthplatform.minecraft.cubic.earth.EarthRegionalWoods.Country;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.Undergrowth;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plants under forest v2's trees, and the snow under v1's last ones. */
class EarthForestLooksTest {
    private static final Set<Block> GARDEN = Set.of(Blocks.ROSE_BUSH, Blocks.LILAC, Blocks.PEONY, Blocks.POPPY, Blocks.CORNFLOWER, Blocks.SUNFLOWER,
            Blocks.RED_TULIP, Blocks.ORANGE_TULIP, Blocks.WHITE_TULIP, Blocks.PINK_TULIP);

    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void tags() { EarthForestPlacementTest.restoreTags(); }

    private static Forest alps(double warmest) throws Exception { return new Forest(46.61, 12.30, warmest - 8.5, warmest, 1400, ClimateSource.DFC); }
    private static boolean snowy(Surface s) { return s.biome().value().getBaseTemperature() < 0.15f; }
    private static Surface surface(Forest at, EarthGenerator earth, int voxel) {
        return earth.surface(at.x, at.z, earth.surfaceY(at.x, at.z), Integer.MIN_VALUE, 0, voxel, null);
    }

    /** Forest just over the tundra line lay under snow while the forest under it and the grass over it did not. */
    @Test void theLastTreesStandOnGreenGround() throws Exception {
        try (Forest above = alps(8.5); Forest below = alps(9.5)) {
            EarthGenerator old = above.generator(1, (cx, cz) -> 12), green = above.generator(1, (cx, cz) -> 12), under = below.generator(1, (cx, cz) -> 12);
            green.enableGreenTreeLine();
            under.enableGreenTreeLine();
            for (int voxel = 1; voxel <= 64; voxel *= 2) {
                assertTrue(surface(above, old, voxel).biome().is(Biomes.GROVE), "older worlds keep their snow at voxel " + voxel);
                Surface s = surface(above, green, voxel), lower = surface(below, under, voxel);
                assertFalse(snowy(s), "voxel " + voxel + ": " + s);
                assertFalse(snowy(lower));
                assertTrue(s.trees() > 0 && s.trees() < lower.trees(), "stunted woods: " + s.trees() + " under " + lower.trees());
            }
        }
    }

    /** A grain to each column set single stones among the grass of a mountain's lichen fields, like a chessboard. */
    @Test void gritOnLichenFieldsLiesInGroups() throws Exception {
        try (Forest field = new Forest(46.61, 12.30, 0, 8, 1400, ClimateSource.DFC, WorldCoverSource.MOSS_AND_LICHEN,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            for (int voxel = 1; voxel <= 32; voxel *= 2) {
                int[] older = grit(field, field.generator(1, (cx, cz) -> 12), voxel), newer = grit(field, field.generator(2, (cx, cz) -> 12), voxel);
                assertTrue(newer[0] > 500 && newer[0] < 2000, "grit " + newer[0] + " of 4096 at voxel " + voxel);
                assertTrue(older[1] * 4 > older[0], "a grain to each column: " + older[1] + " of " + older[0]);
                assertTrue(newer[1] * 100 <= newer[0] * 12, "ones and twos at voxel " + voxel + ": " + newer[1] + " of " + newer[0]);
            }
        }
    }

    /** Grit that each size of voxel rolled anew agreed near and far only by chance, and moved as detail loaded. */
    @Test void gritLiesAtTheSamePlacesNearAndFar() throws Exception {
        try (Forest field = new Forest(46.61, 12.30, 0, 8, 1400, ClimateSource.DFC, WorldCoverSource.MOSS_AND_LICHEN,
                (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            EarthGenerator earth = field.generator(2, (cx, cz) -> 12);
            for (int voxel = 2; voxel <= 4; voxel *= 2) {
                int near = 0, far = 0, same = 0, places = 0;
                for (int z = 0; z < 64; z++) for (int x = 0; x < 64; x++) {
                    int bx = field.x + x * 8, bz = field.z + z * 8;
                    boolean fine = isGrit(earth, bx, bz, 1), coarse = isGrit(earth, bx, bz, voxel);
                    near += fine ? 1 : 0;
                    far += coarse ? 1 : 0;
                    same += fine == coarse ? 1 : 0;
                    places++;
                }
                String found = " near " + near + ", far " + far + ", same " + same + " of " + places;
                assertTrue(near * 100 > places * 14 && near * 100 < places * 28, "about one column in five near by:" + found);
                assertTrue(far * 100 > places * 12 && far * 100 < places * 28, "and about as many at voxel " + voxel + ":" + found);
                assertTrue(same * 100 > places * 90, "at the same places at voxel " + voxel + ":" + found);
            }
        }
    }

    private static boolean isGrit(EarthGenerator earth, int x, int z, int voxel) {
        return earth.surface(x, z, earth.surfaceY(x, z), Integer.MIN_VALUE, 0, voxel, null).top().is(Blocks.GRAVEL);
    }

    /** Gravel in 64 by 64 voxels, and how much of it lies in groups of one or two clear of the edge. */
    private static int[] grit(Forest at, EarthGenerator earth, int voxel) {
        boolean[] grit = new boolean[64 * 64], seen = new boolean[64 * 64];
        for (int z = 0; z < 64; z++) for (int x = 0; x < 64; x++) {
            int bx = at.x + x * voxel, bz = at.z + z * voxel;
            grit[z * 64 + x] = earth.surface(bx, bz, earth.surfaceY(bx, bz), Integer.MIN_VALUE, 0, voxel, null).top().is(Blocks.GRAVEL);
        }
        int all = 0, few = 0;
        for (int start = 0; start < grit.length; start++) {
            if (!grit[start] || seen[start]) continue;
            var group = new java.util.ArrayList<>(java.util.List.of(start));
            seen[start] = true;
            boolean edge = false;
            for (int k = 0; k < group.size(); k++) {
                int x = group.get(k) % 64, z = group.get(k) / 64;
                edge |= x == 0 || z == 0 || x == 63 || z == 63;
                for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = x + d[0], nz = z + d[1], to = nz * 64 + nx;
                    if (nx < 0 || nz < 0 || nx >= 64 || nz >= 64 || seen[to] || !grit[to]) continue;
                    seen[to] = true;
                    group.add(to);
                }
            }
            all += group.size();
            if (group.size() < 3 && !edge) few += group.size();
        }
        return new int[] {all, few};
    }

    /** Trees near the tundra line have snow under them exactly where the grass beside them has, with either forest and without. */
    @Test void nearTundraWoodsHaveSnowWhereTheOpenGroundHas() throws Exception {
        // Latitude, yearly mean, warmest quarter, and whether that ground is white.
        double[][] places = {{58, -6, 8.5, 1}, {62, -3, 8.5, 1}, {68, -8, 8.5, 1}, {68, -12, 8.5, 1}, {46.6, -4, 1.8, 1},
                {46.6, -6, 8.5, 0}, {46.6, -9.5, 8.5, 0}, {46.6, 0, 8.5, 0}, {62, -1, 8.5, 0}};
        for (double[] p : places) try (Forest woods = new Forest(p[0], 12.30, p[1], p[2], 900, ClimateSource.DFC);
                Forest grass = new Forest(p[0], 12.30, p[1], p[2], 900, ClimateSource.DFC, WorldCoverSource.GRASSLAND, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            for (int version = 0; version <= 2; version++) for (int metres : version == 2 ? new int[] {2, 12} : new int[] {12}) {
                EarthGenerator earth = woods.generator(version, (cx, cz) -> metres), open = grass.generator(version, (cx, cz) -> metres);
                if (version < 2) { earth.enableGreenTreeLine(); open.enableGreenTreeLine(); }
                for (int voxel = 1; voxel <= 64; voxel *= 2) {
                    String at = "v" + version + ", " + metres + " m, voxel " + voxel + ", " + java.util.Arrays.toString(p);
                    Surface s = surface(woods, earth, voxel);
                    assertEquals(p[3] > 0, snowy(surface(grass, open, voxel)), "open ground, " + at);
                    assertEquals(p[3] > 0, snowy(s), at + ": " + s);
                    if (metres == 12 && !(version == 2 && p[2] < EarthForestV2.TREE_LINE_WARMEST)) assertTrue(s.trees() > 0, at + ": " + s);
                }
            }
        }
    }

    /**
     * From glaciers to warm taiga, the same at every distance. North of 55 degrees the open ground is white throughout, but the
     * taiga under the 9 degree line is green unless it is bitter: the open ground's rule there would end in a straight line
     * through closed forest along the parallel.
     */
    @Test void snowIsTheSameAtEveryDistanceFromGlacierToTaiga() throws Exception {
        for (double warmest : new double[] {1.8, 4, 5.8, 6.2, 8.8, 9.2, 11, 14}) for (double[] p : new double[][] {{62, -6}, {46.6, -6}}) {
            // Gently sloping, so that no mire lies here.
            java.util.function.DoubleBinaryOperator slope = (dx, dz) -> EarthForestPlacementTest.HEIGHT + dx * 0.02;
            try (Forest woods = new Forest(p[0], 12.30, p[1], warmest, 900, ClimateSource.DFC, WorldCoverSource.TREE_COVER, slope, EarthShorelineTest.biomes);
                    Forest grass = new Forest(p[0], 12.30, p[1], warmest, 900, ClimateSource.DFC, WorldCoverSource.GRASSLAND, slope, EarthShorelineTest.biomes)) {
                boolean white = p[0] > 55 || warmest < 2, whiteWoods = white && warmest < 9;
                for (int version = 1; version <= 2; version++) {
                    EarthGenerator earth = woods.generator(version, (cx, cz) -> 12), open = grass.generator(version, (cx, cz) -> 12);
                    if (version == 1) { earth.enableGreenTreeLine(); open.enableGreenTreeLine(); }
                    for (int voxel = 1; voxel <= 64; voxel *= 2) {
                        String at = "v" + version + ", " + p[0] + " degrees, warmest " + warmest + ", voxel " + voxel;
                        assertEquals(white, snowy(surface(grass, open, voxel)), "open ground, " + at);
                        assertEquals(whiteWoods, snowy(surface(woods, earth, voxel)), at);
                    }
                }
            }
        }
    }

    /** Old growth and giants the canopy map measures are known to 8 blocks a voxel only, so at the tree line they choose nothing. */
    @Test void measuredOldGrowthKeepsToTheTreeLine() throws Exception {
        // Conifer country near Juneau, white, and in the Rockies, green.
        for (double[] p : new double[][] {{58.3, -134.4, -6, 1}, {40.0, -105.7, 0, 0}})
            try (Forest at = new Forest(p[0], p[1], p[2], 8.5, 1400, ClimateSource.DFC);
                    var canopy = new io.earthplatform.geography.globe.CanopySource(java.net.URI.create("http://127.0.0.1:9/"), null, true, 16, 2, java.time.Duration.ofSeconds(1))) {
                for (int metres : new int[] {40, 90}) {
                    for (int version = 0; version <= 2; version++) {
                        EarthGenerator old = at.generator(version, (cx, cz) -> metres), earth = at.generator(version, (cx, cz) -> metres);
                        old.data(canopy, false, false);
                        earth.data(canopy, false, false);
                        if (version < 2) {
                            assertTrue(surface(at, old, 8).biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), "older worlds keep their old growth");
                            earth.enableGreenTreeLine();
                        }
                        for (int voxel = 1; voxel <= 64; voxel *= 2) {
                            Surface s = surface(at, earth, voxel);
                            String seen = "v" + version + ", " + metres + " m, voxel " + voxel + ", " + p[0] + ": " + s;
                            assertEquals(p[3] > 0, snowy(s), seen);
                            assertNotSame(io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree.SEQUOIA, s.broadleaf(), seen);
                            assertEquals(surface(at, earth, 16).biome(), s.biome(), seen);
                            if (version < 2) assertFalse(s.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), seen);
                        }
                    }
                }
            }
    }

    /** Under -10 °C all taiga is snowy, near the tundra line as well as below it. */
    @Test void bitterTaigaIsSnowyUpToItsLastTrees() throws Exception {
        for (double warmest : new double[] {8.5, 9.5}) try (Forest bitter = new Forest(46.6, 12.30, -12, warmest, 900, ClimateSource.DFC)) {
            for (int version = 1; version <= 2; version++) {
                EarthGenerator earth = bitter.generator(version, (cx, cz) -> 12);
                if (version == 1) earth.enableGreenTreeLine();
                for (int voxel = 1; voxel <= 64; voxel *= 2) assertTrue(snowy(surface(bitter, earth, voxel)), "v" + version + ", warmest " + warmest + ", voxel " + voxel);
            }
        }
    }

    /** Old growth stands with trunks two blocks wide, and none of those are stunted. */
    @Test void noGiantsStandAtTheTreeLine() throws Exception {
        try (Forest above = alps(8.6); Forest below = alps(9.6)) {
            EarthGenerator line = above.generator(1, (cx, cz) -> 12), under = below.generator(1, (cx, cz) -> 12);
            line.enableGreenTreeLine();
            int podzol = 0, old = 0;
            for (int dx = -600; dx < 600; dx += 40) for (int dz = -600; dz < 600; dz += 40) {
                Surface s = line.surface(above.x + dx, above.z + dz, line.surfaceY(above.x + dx, above.z + dz), Integer.MIN_VALUE, 0, 1, null);
                assertFalse(s.biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA), s.toString());
                if (s.top().is(Blocks.PODZOL)) podzol++;
                if (under.surface(below.x + dx, below.z + dz, under.surfaceY(below.x + dx, below.z + dz), Integer.MIN_VALUE, 0, 1, null).biome().is(Biomes.OLD_GROWTH_SPRUCE_TAIGA)) old++;
            }
            assertTrue(podzol > 0 && old > 0, podzol + " columns of duff at the line, " + old + " of old growth under it");
        }
    }

    @Test void onlyNewWorldsPinTheGreenTreeLine(@TempDir Path folder) throws Exception {
        CubicSettings.pinEarth(folder, EarthSettings.at(46.61, 12.30), "");
        Path file = folder.resolve("generator.properties");
        List<String> lines = Files.readAllLines(file);
        assertTrue(lines.contains("earth.treeLine=green"));
        assertTrue(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).greenTreeLine());
        Files.write(file, lines.stream().filter(line -> !line.startsWith("earth.treeLine")).toList());
        assertFalse(((EarthGenerator) CubicSettings.open(folder, 1, EarthShorelineTest.biomes)).greenTreeLine());
    }

    @Test void noForestHasGardenFlowers() {
        for (Undergrowth floor : List.of(Undergrowth.SOUTHERN_RAINFOREST, Undergrowth.LENGA, Undergrowth.SNOW_GUM, Undergrowth.WET_GUM, Undergrowth.DRY_GUM,
                Undergrowth.TROPICAL, Undergrowth.DRY_TROPICAL, Undergrowth.OLD_GROWTH, Undergrowth.BOREAL, Undergrowth.BROADLEAF, Undergrowth.MEDITERRANEAN, Undergrowth.OPEN_WOODS))
            for (BlockState flower : floor.flowers()) assertFalse(GARDEN.contains(flower.getBlock()), flower + " in " + floor);
        var biomes = EarthShorelineTest.biomes;
        assertSame(Undergrowth.BOREAL, floor(Ecoregions.BOREAL, Biomes.TAIGA));
        assertSame(Undergrowth.BOREAL, floor(Ecoregions.BOREAL, Biomes.BIRCH_FOREST));
        assertSame(Undergrowth.OLD_GROWTH, floor(Ecoregions.TEMPERATE_CONIFER, Biomes.OLD_GROWTH_SPRUCE_TAIGA));
        assertSame(Undergrowth.TROPICAL, floor(Ecoregions.TROPICAL_MOIST, Biomes.JUNGLE));
        assertSame(Undergrowth.DRY_TROPICAL, floor(Ecoregions.TROPICAL_DRY, Biomes.SPARSE_JUNGLE));
        assertSame(Undergrowth.BROADLEAF, floor(Ecoregions.TEMPERATE_BROADLEAF, Biomes.FOREST));
        // Pine flatwoods, and pinyon and juniper: trees over grass in a biome that is no forest.
        assertSame(Undergrowth.OPEN_WOODS, floor(Ecoregions.TEMPERATE_GRASSLAND, Biomes.PLAINS));
        assertSame(Undergrowth.OPEN_WOODS, floor(Ecoregions.NONE, Biomes.SAVANNA));
        for (int eco : new int[] {Ecoregions.TEMPERATE_BROADLEAF, Ecoregions.TROPICAL_MOIST, Ecoregions.TROPICAL_DRY})
            assertNull(floor(eco, Biomes.CHERRY_GROVE), "cherry groves keep their petals");
        assertNull(EarthRegionalWoods.undergrowth(Country.NEW_ZEALAND, Ecoregions.TEMPERATE_BROADLEAF, biomes.getHolderOrThrow(Biomes.SWAMP)));
    }

    private static Undergrowth floor(int eco, net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome> biome) {
        return EarthRegionalWoods.undergrowth(Country.NONE, eco, EarthShorelineTest.biomes.getHolderOrThrow(biome));
    }

    /** Open ground keeps its own flowers, and one ecoregion's woods follow its rain. */
    @Test void theFloorFollowsTheColumn() throws Exception {
        for (int rain : new int[] {1100, 2000}) try (Forest dorrigo = new Forest(-30.34, 152.71, 15, 21, rain, ClimateSource.CFB)) {
            EarthGenerator earth = dorrigo.generator(2, (cx, cz) -> 25);
            Surface woods = surface(dorrigo, earth, 1);
            assertSame(rain < EarthRegionalWoods.GONDWANA_RAIN ? Undergrowth.WET_GUM : Undergrowth.SOUTHERN_RAINFOREST, earth.undergrowth(woods, dorrigo.x, dorrigo.z));
            assertNull(earth.undergrowth(EarthForestV2.withTrees(woods, EarthRegionalWoods.SCATTERED), dorrigo.x, dorrigo.z));
            assertNull(dorrigo.generator(1, (cx, cz) -> 25).undergrowth(woods, dorrigo.x, dorrigo.z));
        }
    }

    /** A new player is not to land in dense beech forest, mossy as its floor is. */
    @Test void mossyForestCountsAsWooded() throws Exception {
        try (Forest at = fiordland((dx, dz) -> 600)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 20);
            int mossy = 0;
            for (int dx = -64; dx < 64; dx += 4) for (int dz = -64; dz < 64; dz += 4) {
                Surface s = earth.surface(at.x + dx, at.z + dz, earth.surfaceY(at.x + dx, at.z + dz), Integer.MIN_VALUE, 0, 1, null);
                if (!s.top().is(Blocks.MOSS_BLOCK)) continue;
                mossy++;
                assertTrue(earth.wooded(at.x + dx, at.z + dz), s.toString());
            }
            assertTrue(mossy > 0, "no moss here");
        }
    }

    private static Forest fiordland(java.util.function.DoubleBinaryOperator height) throws Exception {
        return new Forest(-45.42, 167.60, 6, 12, 3000, ClimateSource.CFB, WorldCoverSource.TREE_COVER, height, EarthShorelineTest.biomes);
    }

    /** Plants two blocks tall, whole and with a half missing, in 128 by 128 columns of cubes made from the bottom up or the top down. */
    private static int[] pairs(Forest at, EarthGenerator earth, boolean up) {
        int whole = 0, half = 0, low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        int x0 = (at.x >> 4) - 4, z0 = (at.z >> 4) - 4;
        for (int x = x0 << 4; x < x0 + 8 << 4; x++) for (int z = z0 << 4; z < z0 + 8 << 4; z++) {
            int y = earth.surfaceY(x, z);
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        int bottom = low >> 4, count = (high + 3 >> 4) - bottom + 1;
        for (int cx = x0; cx < x0 + 8; cx++) for (int cz = z0; cz < z0 + 8; cz++) {
            var cubes = new net.minecraft.world.level.chunk.LevelChunkSection[count];
            for (int k = 0; k < count; k++) { int i = up ? k : count - 1 - k; cubes[i] = earth.generate(cx, bottom + i, cz); }
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < count * 16 - 1; y++) {
                BlockState lower = cubes[y >> 4].getBlockState(x, y & 15, z), upper = cubes[y + 1 >> 4].getBlockState(x, y + 1 & 15, z);
                boolean stands = half(lower, DoubleBlockHalf.LOWER), hangs = half(upper, DoubleBlockHalf.UPPER);
                if (stands && hangs && lower.getBlock() == upper.getBlock()) whole++;
                else if (stands || hangs) half++;
            }
        }
        return new int[] {whole, half};
    }
    private static boolean half(BlockState state, DoubleBlockHalf half) {
        return state.getBlock() instanceof DoublePlantBlock && state.getValue(DoublePlantBlock.HALF) == half;
    }

    /** Trees placed after the plants took one half of a large fern and left the other, in its own cube or the next. */
    @Test void noTreeLeavesHalfAPlant() throws Exception {
        // A slope, so that the ground meets the top of a cube too.
        try (Forest at = fiordland((dx, dz) -> 600 + dx * 0.4)) {
            int[] old = pairs(at, at.generator(1, (cx, cz) -> -1), true);
            int[] up = pairs(at, at.generator(2, (cx, cz) -> -1), true), down = pairs(at, at.generator(2, (cx, cz) -> -1), false);
            System.out.println("two-block plants whole and halved: v1 " + old[0] + " " + old[1] + ", v2 " + up[0] + " " + up[1] + " and " + down[0] + " " + down[1]);
            assertTrue(old[1] > 0, "older worlds stay as they are");
            assertTrue(up[0] > 300, up[0] + " whole");
            assertEquals(0, up[1]);
            assertArrayEquals(up, down);
        }
    }

    /** Blocks in 96 by 96 columns of cubes. */
    private static Map<Block, Integer> blocks(Forest at, EarthGenerator earth) {
        Map<Block, Integer> count = new HashMap<>();
        for (int cx = (at.x >> 4) - 3; cx < (at.x >> 4) + 3; cx++) for (int cz = (at.z >> 4) - 3; cz < (at.z >> 4) + 3; cz++) {
            int ground = earth.surfaceY((cx << 4) + 8, (cz << 4) + 8) >> 4;
            for (int cy = ground - 1; cy <= ground + 2; cy++) {
                var section = earth.generate(cx, cy, cz);
                for (int i = 0; i < 4096; i++) count.merge(section.getBlockState(i & 15, i >> 8, i >> 4 & 15).getBlock(), 1, Integer::sum);
            }
        }
        return count;
    }
    private static int sum(Map<Block, Integer> count, Block... blocks) {
        int sum = 0;
        for (Block block : blocks) sum += count.getOrDefault(block, 0);
        return sum;
    }

    @Test void southernBeechForestHasFernsAndNoFlowers() throws Exception {
        try (Forest at = fiordland((dx, dz) -> 600)) {
            Map<Block, Integer> v1 = blocks(at, at.generator(1, (cx, cz) -> 20)), v2 = blocks(at, at.generator(2, (cx, cz) -> 20));
            assertTrue(sum(v1, GARDEN.toArray(Block[]::new)) > 0, "v1 keeps its flowers");
            assertEquals(0, sum(v2, GARDEN.toArray(Block[]::new)) + sum(v2, Blocks.DANDELION, Blocks.LILY_OF_THE_VALLEY, Blocks.PUMPKIN));
            assertTrue(sum(v2, Blocks.FERN, Blocks.LARGE_FERN) > 1.5 * sum(v2, Blocks.SHORT_GRASS, Blocks.TALL_GRASS), v2.toString());
            assertTrue(sum(v2, Blocks.LARGE_FERN) > 50 && sum(v2, Blocks.MOSS_CARPET) > 50 && sum(v2, Blocks.MOSS_BLOCK) > 100, v2.toString());
            // Red beeches' dark trunks and silver beeches' grey ones, and no birch.
            int grey = sum(v2, Blocks.ACACIA_WOOD), dark = sum(v2, Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_WOOD);
            assertTrue(grey > 0.2 * dark && dark > 0.2 * grey, grey + " grey, " + dark + " dark");
            assertEquals(0, sum(v2, Blocks.BIRCH_LOG, Blocks.BIRCH_WOOD));
        }
    }

    @Test void snowGumsStandInTussockWithoutBirchBark() throws Exception {
        try (Forest at = new Forest(-36.49, 148.30, 5, 11, 1500, ClimateSource.CFB, WorldCoverSource.TREE_COVER, (dx, dz) -> 100, EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 8);
            Map<Block, Integer> v2 = blocks(at, earth);
            assertEquals(0, sum(v2, GARDEN.toArray(Block[]::new)) + sum(v2, Blocks.LILY_OF_THE_VALLEY, Blocks.BIRCH_LOG, Blocks.BIRCH_WOOD, Blocks.FERN), v2.toString());
            int grass = sum(v2, Blocks.SHORT_GRASS, Blocks.TALL_GRASS), flowers = sum(v2, Blocks.OXEYE_DAISY, Blocks.AZURE_BLUET, Blocks.DANDELION);
            assertTrue(sum(v2, Blocks.TALL_GRASS) > 0.3 * grass, v2.toString());
            assertTrue(flowers > 0 && flowers < 0.1 * grass, flowers + " flowers in " + grass);
            assertTrue(sum(v2, Blocks.STRIPPED_BIRCH_LOG) > 0, "snow gums stand here");
        }
    }
}
