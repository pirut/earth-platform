package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthForestV2Test.Forest;
import io.earthplatform.minecraft.cubic.earth.EarthRegionalWoods.Country;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The trees forest v2 grows by country: the rules by themselves, and whole woods planted at real places. */
class EarthRegionalWoodsTest {
    @BeforeAll static void boot() throws Exception { EarthForestPlacementTest.boot(); }
    @AfterAll static void restoreTags() { EarthForestPlacementTest.restoreTags(); }

    private static final EarthGenerator.Local SUBTROPICAL = new EarthGenerator.Local(ClimateZone.SUBTROPICAL, 17, 23, 1200, ClimateSource.CFA);
    private static final EarthGenerator.Local COOL = new EarthGenerator.Local(ClimateZone.OCEANIC, 8, 14, 1500, ClimateSource.CFB);
    private static final EarthGenerator.Local MALLEE = new EarthGenerator.Local(ClimateZone.HOT_STEPPE, 17, 25, 320, ClimateSource.BSK);
    private static final EarthGenerator.Local MONSOON = new EarthGenerator.Local(ClimateZone.TROPICAL_DRY, 27, 30, 1400, ClimateSource.AW);

    private static Holder<Biome> biome(net.minecraft.resources.ResourceKey<Biome> key) { return EarthShorelineTest.biomes.getHolderOrThrow(key); }

    @Test void theBakedMapHasTheseNumbersAtThesePlaces() {
        Map<String, double[]> places = new LinkedHashMap<>();
        places.put("Ellenborough Falls", new double[]{-31.888, 152.455, 168});
        places.put("Dorrigo", new double[]{-30.36, 152.73, 168});
        places.put("Barrington Tops", new double[]{-32.05, 151.6, 168});
        places.put("Otways", new double[]{-38.65, 143.55, 168});
        places.put("Daylesford", new double[]{-37.4, 144.4, 176});
        places.put("Healesville", new double[]{-37.6, 145.6, 193});
        places.put("Freycinet", new double[]{-41.5, 148.0, 178});
        places.put("Queenstown", new double[]{-42.2, 145.7, 179});
        places.put("Tasmania's lakes", new double[]{-42.1, 146.6, 177});
        places.put("Kosciuszko", new double[]{-36.4, 148.35, 193});
        places.put("Pemberton", new double[]{-34.45, 116.05, 202});
        places.put("Hattah", new double[]{-34.75, 142.3, 203});
        places.put("Kakadu", new double[]{-12.9, 132.6, 181});
        places.put("Milford", new double[]{-44.67, 167.93, 169});
        places.put("Kaingaroa", new double[]{-38.4, 176.6, 171});
        places.put("Torres del Paine", new double[]{-51.1, -73.1, 561});
        places.put("Zakopane", new double[]{49.23, 20.0, 692});
        places.put("Mwinilunga", new double[]{-11.74, 24.43, 39});
        Map<String, Integer> wrong = new LinkedHashMap<>();
        places.forEach((name, p) -> {
            int found = Ecoregions.get().ecoregion(p[0], p[1]);
            if (found != (int) p[2]) wrong.put(name, found);
        });
        assertEquals(Map.of(), wrong);
    }

    @Test void theWettestOfTheAustralianEastIsRainforest() {
        assertEquals(Country.GONDWANA, EarthRegionalWoods.country(168, 1917), "Dorrigo");
        assertEquals(Country.WET_GUM, EarthRegionalWoods.country(168, 1126), "Ellenborough");
        assertEquals(Country.WET_GUM, EarthRegionalWoods.country(168, 1227), "Barrington");
        assertEquals(Country.GONDWANA, EarthRegionalWoods.country(179, 900), "western Tasmania whatever it reads");
        assertEquals(Country.NONE, EarthRegionalWoods.country(150, 3000), "Queensland's rainforest is as it was");
        assertEquals(Country.NONE, EarthRegionalWoods.country(0, 1000));
    }

    @Nullable private static Surface forest(Country country, EarthGenerator.Local local, int pick) {
        return EarthRegionalWoods.forest(country, local, 0, pick, false, ModdedBiomes.resolve(EarthShorelineTest.biomes, false), biome(Biomes.SAVANNA),
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), Blocks.PODZOL.defaultBlockState(), Blocks.MOSS_BLOCK.defaultBlockState());
    }

    private static EarthRegionalWoods.Site site(int eco, EarthGenerator.Local local, Holder<Biome> biome) {
        return new EarthRegionalWoods.Site(EarthRegionalWoods.country(eco, local.rain()), eco, Ecoregions.get().biome(eco), Ecoregions.get().realm(eco), local,
                false, false, true, 0.1, 0, biome);
    }

    /** What 100 x 100 even rolls of column and tree grow in an ecoregion's forest; null for vanilla's shapes, by kind. */
    private static Map<String, Integer> grown(int eco, EarthGenerator.Local local, int target) {
        Map<String, Integer> grown = new HashMap<>();
        for (int pick = 0; pick < 100; pick++) {
            Surface s = forest(EarthRegionalWoods.country(eco, local.rain()), local, pick);
            for (int chance = 0; chance < 100; chance++) {
                Tree kind = s.tree(chance % 10);
                Species species = EarthRegionalWoods.species(site(eco, local, s.biome()), kind, chance, target);
                grown.merge(species == null ? kind.name().toLowerCase() : species.name(), 1, Integer::sum);
            }
        }
        return grown;
    }

    @Test void wetForestIsEucalypt() {
        for (int eco : new int[]{168, 176, 178, 202}) {
            Map<String, Integer> grown = grown(eco, SUBTROPICAL, 25);
            assertEquals(Map.of("EUCALYPT", 8500, "oak", 1500), grown, "ecoregion " + eco);
            assertTrue(grown(eco, SUBTROPICAL, -1).get("EUCALYPT") >= 8000, "where no height is known");
            Surface s = forest(EarthRegionalWoods.country(eco, 1200), SUBTROPICAL, 0);
            assertTrue(s.trees() >= 60 && s.trees() <= 75 && s.ferns(), s.toString());
        }
    }

    @Test void newZealandHasNeitherEucalyptNorBirch() {
        for (int eco : new int[]{169, 170, 171, 172, 173, 174, 175, 180, 190, 194}) {
            Surface s = forest(EarthRegionalWoods.country(eco, 1500), COOL, 0);
            assertEquals(List.of(3, 0, Tree.DARK_OAK), List.of(s.spruce(), s.birch(), s.broadleaf()), "ecoregion " + eco);
            for (int target : new int[]{-1, 6, 20}) for (String kind : grown(eco, COOL, target).keySet())
                assertFalse(Set.of("EUCALYPT", "MALLEE", "birch", "oak", "SLENDER_BIRCH").contains(kind), eco + " grew " + kind);
        }
        for (int eco : new int[]{561, 563, 578}) for (String kind : grown(eco, COOL, 15).keySet())
            assertFalse(Set.of("EUCALYPT", "MALLEE", "birch").contains(kind), eco + " grew " + kind);
    }

    @Test void onlyTheKimberleyAndTheVictoriaPlainsHaveBoabs() {
        for (int eco = 168; eco <= 206; eco++) {
            boolean seen = false;
            for (EarthGenerator.Local local : List.of(MALLEE, MONSOON, SUBTROPICAL)) for (Tree kind : Tree.values()) for (int chance = 0; chance < 100; chance++)
                seen |= EarthRegionalWoods.species(site(eco, local, biome(Biomes.SAVANNA)), kind, chance, 20) == Species.BAOBAB;
            assertEquals(eco == 186 || eco == 189, seen, "ecoregion " + eco);
        }
    }

    @Test void dryCountryIsMostlyGumAndLowCountryMallee() {
        for (int eco : new int[]{182, 185, 192, 198, 199, 200, 201, 203, 204, 205, 206, 181, 183, 184, 186, 189}) {
            Map<String, Integer> tall = grown(eco, MALLEE, 16);
            assertEquals(6000, tall.get("EUCALYPT"), "ecoregion " + eco + " " + tall);
            Surface s = forest(EarthRegionalWoods.country(eco, 320), MALLEE, 0);
            assertTrue(s.trees() >= 25 && s.trees() <= 40, s.toString());
        }
        assertEquals(6000, grown(203, MALLEE, 6).get("MALLEE"));
        assertNull(grown(192, MALLEE, 6).get("EUCALYPT"), "nothing 14 blocks tall in a 6 m stand");
        Map<String, Integer> alpine = grown(193, COOL, 6);
        assertEquals(Map.of("MALLEE", 10000), alpine, "low snow gum");
        assertEquals(Map.of("EUCALYPT", 10000), grown(193, COOL, 14));
    }

    /** No stand grows a species much taller than the canopy map says, nor any gum where it reads bare. */
    @Test void theCanopyMapLimitsTheTallShapes() {
        for (int eco : new int[]{168, 181, 193, 203}) for (int target = 0; target < 34; target++) for (int chance = 0; chance < 100; chance++) {
            Species species = EarthRegionalWoods.species(site(eco, SUBTROPICAL, biome(Biomes.FOREST)), Tree.OAK, chance, target);
            if (species != null && target < 8) assertTrue(RegionalTrees.shortestShape(species) <= target * 1.25, species + " in a stand of " + target);
        }
    }

    @Test void everySpeciesHasTheLeavesOfTheKindThatChoseIt() {
        Map<Tree, Set<Species>> seen = new EnumMap<>(Tree.class);
        int[] koppen = {ClimateSource.AF, ClimateSource.AW, ClimateSource.BSK, ClimateSource.CSA, ClimateSource.CFA, ClimateSource.CFB, ClimateSource.CWA, ClimateSource.DFC, ClimateSource.ET};
        for (int eco : new int[]{0, 33, 36, 42, 150, 168, 172, 179, 181, 186, 193, 203, 561, 660, 689, 692})
            for (ClimateZone zone : ClimateZone.values()) for (int k : koppen) for (double rain : new double[]{200, 700, 1200, 2000}) for (int warm : new int[]{4, 12, 24}) {
                EarthGenerator.Local local = new EarthGenerator.Local(zone, warm, warm + 6, rain, k);
                for (boolean coastal : new boolean[]{false, true}) for (var key : List.of(Biomes.FOREST, Biomes.SAVANNA, Biomes.SWAMP)) for (Tree kind : Tree.values())
                    for (int chance = 0; chance < 100; chance += 3) for (int target : new int[]{7, 20}) {
                        var at = new EarthRegionalWoods.Site(EarthRegionalWoods.country(eco, rain), eco, Ecoregions.get().biome(eco), Ecoregions.get().realm(eco), local,
                                coastal, false, true, 0.1, 0, biome(key));
                        Species species = EarthRegionalWoods.species(at, kind, chance, target);
                        if (species != null) seen.computeIfAbsent(kind, t -> new HashSet<>()).add(species);
                    }
            }
        seen.forEach((kind, all) -> all.forEach(species -> assertTrue(RegionalTrees.grows(species, kind), kind + " grew " + species)));
        assertTrue(seen.get(Tree.OAK).containsAll(Set.of(Species.EUCALYPT, Species.MALLEE, Species.BROADLEAF_OAK)), seen.toString());
        assertTrue(seen.get(Tree.ACACIA).containsAll(Set.of(Species.FLAT_ACACIA, Species.BAOBAB)), seen.toString());
    }

    @Test void kindsAreCountedAsThePlanterCountsThem() throws Exception {
        var full = Class.forName("io.earthplatform.minecraft.cubic.gen.Trees").getDeclaredMethod("full", Tree.class);
        full.setAccessible(true);
        for (Tree kind : Tree.values()) if (kind != Tree.SEQUOIA) assertEquals(full.invoke(null, kind), EarthRegionalWoods.attempts(kind), kind.name());
    }

    /** Leaves and logs over the ground of the dry columns round home, by block. */
    private static Map<Block, Integer> planted(Forest at, EarthGenerator earth, int radius) {
        Map<Block, Integer> found = new HashMap<>();
        for (int cx = at.x - radius >> 4; cx <= at.x + radius >> 4; cx++) for (int cz = at.z - radius >> 4; cz <= at.z + radius >> 4; cz++) {
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (int i = 0; i < 256; i++) {
                int y = earth.surfaceY((cx << 4) + (i & 15), (cz << 4) + (i >> 4));
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
            for (int cy = low >> 4; cy <= high + 36 >> 4; cy++) {
                LevelChunkSection cube = earth.generate(cx, cy, cz);
                for (int b = 0; b < 4096; b++) {
                    BlockState state = cube.getBlockState(b & 15, b >> 8, b >> 4 & 15);
                    String name = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                    if (state.getBlock() instanceof LeavesBlock || name.endsWith("_log") || name.endsWith("_wood")) found.merge(state.getBlock(), 1, Integer::sum);
                }
            }
        }
        return found;
    }

    private static Set<Block> leaves(Map<Block, Integer> planted) {
        Set<Block> leaves = new HashSet<>(planted.keySet());
        leaves.removeIf(block -> !(block instanceof LeavesBlock));
        return leaves;
    }

    @Test void newSouthWalesGrowsGumsAndNothingElse() throws Exception {
        try (Forest at = new Forest(-31.888, 152.455, 15, 21, 1200, ClimateSource.CFA)) {
            var before = planted(at, at.generator(1, (cx, cz) -> 25), 48);
            assertFalse(before.containsKey(Blocks.STRIPPED_BIRCH_LOG));
            var gums = planted(at, at.generator(2, (cx, cz) -> 25), 48);
            assertEquals(Set.of(Blocks.OAK_LEAVES), leaves(gums), gums.toString());
            assertTrue(gums.get(Blocks.STRIPPED_BIRCH_LOG) > 300, gums.toString());
            var bare = planted(at, at.generator(2, (cx, cz) -> 0), 48);
            assertEquals(Map.of(), bare, "a clearing among gums is one too");
        }
    }

    @Test void fiordlandGrowsNoBirchEvenAmongVanillasOwnTrees() throws Exception {
        try (Forest at = new Forest(-44.8, 167.7, 8, 13, 4000, ClimateSource.CFB)) {
            var woods = planted(at, at.generator(2, (cx, cz) -> 20), 64);
            assertEquals(Set.of(Blocks.DARK_OAK_LEAVES, Blocks.SPRUCE_LEAVES), leaves(woods), woods.toString());
        }
    }

    @Test void kaingaroaStaysPine() throws Exception {
        try (Forest at = new Forest(-38.4, 176.6, 11, 17, 1400, ClimateSource.CFB)) {
            EarthGenerator v1 = at.generator(1, (cx, cz) -> 25), v2 = at.generator(2, (cx, cz) -> 25);
            v1.enableForestTypes();
            v2.enableForestTypes();
            int pines = 0, native_ = 0;
            for (int dx = -800; dx <= 800; dx += 40) for (int dz = -800; dz <= 800; dz += 40) {
                Surface before = at.surface(v1, at.x + dx, at.z + dz), after = at.surface(v2, at.x + dx, at.z + dz);
                assertEquals(before.spruce() >= 9, after.spruce() >= 9, before + " / " + after);
                if (after.spruce() >= 9) pines++;
                else native_++;
                assertEquals(after.spruce() >= 9 ? before.birch() : 0, after.birch());
            }
            assertTrue(pines > 200 && native_ > 200, pines + " columns of pine, " + native_ + " of native forest");
        }
    }

    @Test void dwarfPineGrowsOverTheTreeLineOfTheAlpsAndIsNotSeenFromAfar() throws Exception {
        EarthGenerator.Local belt = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 1, 9.5, 1400, ClimateSource.DFC);
        try (Forest alps = new Forest(47.0, 11.5, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes);
             Forest rockies = new Forest(40.4, -105.7, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes)) {
            assertTrue(EarthRegionalWoods.dwarfPines(Ecoregions.get().ecoregion(47.0, 11.5)));
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
            for (int voxel : new int[]{1, 2, 4, 8, 16}) {
                Surface s = earth.covered(WorldCoverSource.TREE_COVER, alps.x, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, voxel);
                assertEquals(voxel < 8, s.trees() > 0 && s.spruce() == 10, "voxel " + voxel + ": " + s);
                if (voxel == 8) assertEquals(0, s.trees());
            }
            var mats = planted(alps, earth, 48);
            assertTrue(alps.surface(earth, alps.x, alps.z).ferns(), "the fixture is the belt: " + alps.surface(earth, alps.x, alps.z));
            assertEquals(Set.of(Blocks.SPRUCE_LEAVES), leaves(mats), mats.toString());
            assertTrue(mats.get(Blocks.SPRUCE_LOG) > 30, mats.toString());
            // Two blocks high and no more: nothing stands three over the highest ground a mat here could root in.
            for (int dx = -40; dx <= 40; dx++) for (int dz = -40; dz <= 40; dz++) {
                int x = alps.x + dx, z = alps.z + dz, top = Integer.MIN_VALUE;
                for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) top = Math.max(top, earth.surfaceY(x + i, z + j));
                for (int y = top + 3; y <= top + 8; y++)
                    assertFalse(earth.generate(x >> 4, y >> 4, z >> 4).getBlockState(x & 15, y & 15, z & 15).getBlock() instanceof LeavesBlock, (y - top) + " over the ground");
            }
            assertEquals(Map.of(), planted(rockies, rockies.generator(2, (cx, cz) -> 2), 48), "Colorado's belt has no dwarf pine");
        }
    }

    @Test void miomboHasWideShortCrowns() throws Exception {
        try (Forest at = new Forest(-11.74, 24.43, 21, 24, 1300, ClimateSource.CWA)) {
            var before = planted(at, at.generator(1, (cx, cz) -> 12), 64);
            var woods = planted(at, at.generator(2, (cx, cz) -> 12), 64);
            assertNotEquals(before, woods);
            assertTrue(Set.of(Blocks.ACACIA_LEAVES, Blocks.OAK_LEAVES).containsAll(leaves(woods)), woods.toString());
            assertTrue(woods.get(Blocks.ACACIA_LEAVES) > woods.get(Blocks.OAK_LEAVES), woods.toString());
        }
    }

    /** The same column has the same kinds at every distance, so a gum near is a gum afar. */
    @Test void kindsDoNotChangeWithDistance() throws Exception {
        for (double[] p : new double[][]{{-34.75, 142.3, 17, 25, 320, ClimateSource.BSK}, {-12.9, 132.6, 27, 30, 1400, ClimateSource.AW}, {-11.74, 24.43, 21, 24, 1300, ClimateSource.CWA},
                {-30.36, 152.73, 15, 20, 1917, ClimateSource.CFB}})
            try (Forest at = new Forest(p[0], p[1], p[2], p[3], p[4], (int) p[5])) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 12);
                Set<Tree> kinds = new HashSet<>();
                for (int dx = -60; dx < 60; dx += 3) for (int dz = -60; dz < 60; dz += 3) {
                    int x = at.x + dx, z = at.z + dz, y = earth.surfaceY(x, z);
                    Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                    kinds.add(near.broadleaf());
                    for (int voxel : new int[]{2, 8}) assertEquals(near.broadleaf(), earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).broadleaf());
                }
                assertEquals(2, kinds.size(), p[0] + " " + kinds);
            }
    }
}
