package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.ImagerySource;
import io.earthplatform.geography.globe.LocalServers;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.earth.EarthForestV2Test.Forest;
import io.earthplatform.minecraft.cubic.earth.EarthRegionalWoods.Country;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleBinaryOperator;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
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
        places.put("Norseman", new double[]{-32.2, 121.78, 197});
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
        // As the CHELSA rain EarthGenerator reads there, noted by hand: a climate file is downloaded, not shipped, so no test can read it.
        for (double rain : new double[]{1192, 1226}) assertEquals(Country.WET_GUM, EarthRegionalWoods.country(168, rain), "the Otways");
        assertEquals(Country.WET_GUM, EarthRegionalWoods.country(168, 1067), "Gippsland's Strzelecki Ranges");
        assertEquals(Country.NONE, EarthRegionalWoods.country(150, 3000), "Queensland's rainforest is as it was");
        assertEquals(Country.NONE, EarthRegionalWoods.country(0, 1000));
    }

    @Nullable private static Surface forest(Country country, EarthGenerator.Local local, int pick) {
        return EarthRegionalWoods.forest(country, local, 0, pick, false, ModdedBiomes.resolve(EarthShorelineTest.biomes, false), biome(Biomes.SAVANNA), biome(Biomes.PLAINS),
                Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), Blocks.PODZOL.defaultBlockState(), Blocks.MOSS_BLOCK.defaultBlockState());
    }

    private static EarthRegionalWoods.Site site(int eco, EarthGenerator.Local local, Holder<Biome> biome) {
        return new EarthRegionalWoods.Site(EarthRegionalWoods.country(eco, local.rain()), eco, Ecoregions.get().biome(eco), Ecoregions.get().realm(eco), local,
                false, false, true, 0.1, 0, biome, false);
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
            assertEquals(Map.of("EUCALYPT", 8500, "oak", 600, "BROADLEAF_OAK", 900), grown, "ecoregion " + eco);
            assertTrue(grown(eco, SUBTROPICAL, -1).get("EUCALYPT") >= 8000, "where no height is known");
            Surface s = forest(EarthRegionalWoods.country(eco, 1200), SUBTROPICAL, 0);
            assertTrue(s.trees() >= 60 && s.trees() <= 75 && s.ferns(), s.toString());
        }
    }

    @Test void newZealandHasNeitherEucalyptNorBirch() {
        for (int eco : new int[]{169, 170, 171, 172, 173, 174, 175, 180, 190, 194}) {
            Surface s = forest(EarthRegionalWoods.country(eco, 1500), COOL, 0);
            assertEquals(List.of(3, 0, Tree.DARK_OAK), List.of(s.spruce(), s.birch(), s.broadleaf()), "ecoregion " + eco);
            // Nor any oak, whose vanilla dark one has a flat cap.
            for (int target : new int[]{-1, 0, 3, 6, 20, 33}) assertEquals(Map.of("SOUTHERN_BEECH", 7000, "PODOCARP", 3000), grown(eco, COOL, target), eco + " at " + target);
        }
        for (int eco : new int[]{561, 563, 578}) for (int target : new int[]{-1, 3, 15}) for (String kind : grown(eco, COOL, target).keySet())
            assertTrue(Set.of("SOUTHERN_BEECH", "LENGA", "PODOCARP").contains(kind), eco + " grew " + kind);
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
        for (int eco : new int[]{182, 185, 192, 197, 198, 199, 200, 201, 203, 204, 205, 206, 181, 183, 184, 186, 189}) {
            Map<String, Integer> tall = grown(eco, MALLEE, 16);
            assertEquals(6000, tall.get("EUCALYPT"), "ecoregion " + eco + " " + tall);
            Surface s = forest(EarthRegionalWoods.country(eco, 320), MALLEE, 0);
            assertTrue(s.trees() >= 25 && s.trees() <= 40, s.toString());
        }
        assertEquals(6000, grown(203, MALLEE, 6).get("MALLEE"));
        assertEquals(6000, grown(197, MALLEE, 6).get("MALLEE"), "Coolgardie where it is low");
        assertNull(grown(192, MALLEE, 6).get("EUCALYPT"), "nothing 14 blocks tall in a 6 m stand");
        Map<String, Integer> alpine = grown(193, COOL, 6);
        assertEquals(Map.of("SNOW_GUM", 10000), alpine);
        assertEquals(Map.of("SNOW_GUM", 10000), grown(193, COOL, 14));
        assertEquals(Map.of("EUCALYPT", 10000), grown(193, COOL, 25), "alpine ash on the warmer slopes");
        assertEquals(Map.of("SNOW_GUM", 10000), grown(193, new EarthGenerator.Local(ClimateZone.SUBARCTIC, 5, 12, 1600, ClimateSource.DFC), 25), "too high for ash");
    }

    @Test void onlyMalleeCountryIsMalleeWhereNoHeightIsKnown() {
        for (int eco : new int[]{177, 193}) assertEquals(Map.of("SNOW_GUM", 10000), grown(eco, COOL, -1), "ecoregion " + eco);
        for (int eco : new int[]{192, 197}) assertEquals(6000, grown(eco, MALLEE, -1).get("EUCALYPT"), "ecoregion " + eco);
        for (int eco : new int[]{198, 199, 201, 203}) assertEquals(6000, grown(eco, MALLEE, -1).get("MALLEE"), "ecoregion " + eco);
    }

    /** Vanilla's savanna never sees rain, which the monsoon north has 1,400 mm of. */
    @Test void rainyGumCountryHasABiomeWithRain() throws Exception {
        var wetter = new EarthGenerator.Local(ClimateZone.SUBTROPICAL, 17, 23, 700, ClimateSource.CFA);
        assertFalse(biome(Biomes.SAVANNA).value().hasPrecipitation());
        for (int pick : new int[]{0, 99}) {
            assertTrue(forest(Country.GUM_SAVANNA, MONSOON, pick).biome().value().hasPrecipitation());
            assertTrue(forest(Country.DRY_GUM, wetter, pick).biome().value().hasPrecipitation());
            assertTrue(forest(Country.MALLEE, MALLEE, pick).biome().is(Biomes.SAVANNA), "320 mm is dry country");
        }
        try (Forest woods = new Forest(-12.9, 132.6, 27, 30, 1400, ClimateSource.AW);
             Forest grass = new Forest(-12.9, 132.6, 27, 30, 1400, ClimateSource.AW, WorldCoverSource.GRASSLAND, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
            for (Forest at : List.of(woods, grass)) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 12);
                for (int d = -300; d <= 300; d += 30) assertTrue(at.surface(earth, at.x + d, at.z).biome().is(Biomes.PLAINS), "the glades have the woods' biome");
            }
        }
    }

    /** A biome mod's own savanna and dry land keep their places. */
    @Test void aBiomeModsSavannaStaysInGumCountry() {
        var savanna = biome(Biomes.SAVANNA);
        var plains = biome(Biomes.PLAINS);
        ModdedBiomes vanilla = ModdedBiomes.resolve(EarthShorelineTest.biomes, false);
        assertEquals(plains, EarthRegionalWoods.gumBiome(Country.GUM_SAVANNA, 1400, vanilla, savanna, plains));
        // Standing in for a mod: whatever is not vanilla's savanna is a mod's.
        assertEquals(vanilla.lushSavanna, EarthRegionalWoods.gumBiome(Country.GUM_SAVANNA, 1400, vanilla, biome(Biomes.DESERT), plains));
        assertEquals(vanilla.dryland, EarthRegionalWoods.gumBiome(Country.DRY_GUM, 320, vanilla, savanna, plains));
        assertNull(EarthRegionalWoods.gumBiome(Country.MIOMBO, 1300, vanilla, savanna, plains));
        assertNull(EarthRegionalWoods.gumBiome(Country.NONE, 300, vanilla, savanna, plains));
    }

    @Test void noBaobabInAHotDesert() {
        var sahara = new EarthGenerator.Local(ClimateZone.HOT_DESERT, 28, 34, 60, ClimateSource.BWH);
        var sahel = new EarthGenerator.Local(ClimateZone.HOT_STEPPE, 28, 32, 500, ClimateSource.BSH);
        for (EarthGenerator.Local local : List.of(sahara, sahel)) {
            boolean seen = false;
            for (int chance = 0; chance < 100; chance++) seen |= EarthRegionalWoods.species(new EarthRegionalWoods.Site(Country.NONE, 0, Ecoregions.NONE, Ecoregions.AFROTROPIC, local,
                    false, false, true, 0.1, 0, biome(Biomes.SAVANNA), false), Tree.ACACIA, chance, 20) == Species.BAOBAB;
            assertEquals(local == sahel, seen, local.toString());
        }
    }

    /** As many trees stand in a kind with fewer attempts, over 100 if it takes that, and never more than the planter looks for. */
    @Test void aNewKindKeepsAsManyTrees() {
        var seasonal = new EarthGenerator.Local(ClimateZone.TROPICAL_DRY, 26, 29, 1300, ClimateSource.AW);
        for (int trees : new int[]{5, 20, 45, 70, 85, 100}) for (int pick : new int[]{0, 60, 80}) {
            Surface jungle = new Surface(biome(Biomes.JUNGLE), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState(), trees, 0, 0, 100, 110, false, Tree.JUNGLE);
            Surface s = EarthRegionalWoods.mixed(jungle, Country.NONE, seasonal, Ecoregions.TROPICAL_DRY, true, pick, -1);
            assertEquals(pick == 0 ? Tree.JUNGLE : pick == 60 ? Tree.ACACIA : Tree.OAK, s.broadleaf());
            assertEquals(trees * 24, s.trees() * EarthRegionalWoods.attempts(s.broadleaf()), 9, trees + " / " + s);
            if (pick == 60 && trees == 70) assertEquals(187, s.trees());
            // Parkland's columns are only looked at under 738 of 65536, whatever stands there.
            Surface park = EarthRegionalWoods.mixed(jungle, Country.NONE, seasonal, Ecoregions.TROPICAL_DRY, true, pick, 738);
            if (pick > 0) assertTrue(park.trees() * 9 * 256 / 100 <= 738, park.toString());
        }
    }

    /** The trees that really stand in dense seasonal jungle, by their origins. */
    @Test void seasonalJungleIsAsThickAsInV1() throws Exception {
        try (Forest at = new Forest(12.0, 76.2, 25, 28, 1900, ClimateSource.AW)) {
            EarthGenerator v1 = at.generator(1, (cx, cz) -> -1), v2 = at.generator(2, (cx, cz) -> -1);
            Set<Tree> kinds = new HashSet<>();
            for (int d = -100; d < 100; d++) kinds.add(at.surface(v2, at.x + d, at.z).broadleaf());
            assertEquals(Set.of(Tree.JUNGLE, Tree.ACACIA, Tree.OAK), kinds);
            int before = origins(v1, at.x, at.z, 10).size(), now = origins(v2, at.x, at.z, 10).size();
            assertTrue(before > 3000, "" + before);
            assertEquals(before, now, before * 0.04);
        }
    }

    /** Where the trees round a place stand, whatever they are. */
    static Set<Long> origins(EarthGenerator earth, int x, int z, int chunks) throws Exception {
        var plants = SurfaceGenerator.class.getDeclaredField("vegetation");
        plants.setAccessible(true);
        Object vegetation = plants.get(earth);
        var field = vegetation.getClass().getDeclaredField("trees");
        field.setAccessible(true);
        Object trees = field.get(vegetation);
        var chunk = trees.getClass().getDeclaredMethod("chunk", int.class, int.class);
        chunk.setAccessible(true);
        Set<Long> found = new HashSet<>();
        for (int cx = (x >> 4) - chunks; cx <= (x >> 4) + chunks; cx++) for (int cz = (z >> 4) - chunks; cz <= (z >> 4) + chunks; cz++)
            for (Object tree : (Object[]) chunk.invoke(trees, cx, cz)) {
                long[] at = new long[2];
                for (int i = 0; i < 2; i++) {
                    var part = tree.getClass().getDeclaredMethod(i == 0 ? "x" : "z");
                    part.setAccessible(true);
                    at[i] = (int) part.invoke(tree);
                }
                found.add(at[0] << 32 | at[1] & 0xFFFFFFFFL);
            }
        return found;
    }

    /** A town whose gardens the city rules plant. */
    private static EarthGenerator town(Forest at, int version) {
        EarthGenerator earth = new EarthGenerator(1234L, at.biomes, EarthSettings.at(at.latitude, 9.3), at.world.tiles, at.world.cover, at.climate, null) {
            @Override protected boolean cities() { return true; }
        };
        earth.customTrees(true);
        earth.setCanopyReadings((cx, cz) -> 12);
        if (version == 1) earth.enableForestV1();
        else earth.enableForestV2();
        return earth;
    }

    /** Trees expected in a town's gardens by species, from the odds the planter uses. */
    private static Map<String, Integer> gardens(Forest at, EarthGenerator earth) {
        Map<String, Double> sum = new HashMap<>();
        for (int dx = -400; dx < 400; dx += 10) for (int dz = -400; dz < 400; dz += 10) {
            int x = at.x + dx, z = at.z + dz;
            Surface s = at.surface(earth, x, z);
            if (s.trees() <= 0) continue;
            for (int roll = 0; roll < 100; roll++) {
                Tree kind = s.tree(roll % 10);
                Species species = earth.regionalTree(x, z, earth.surfaceY(x, z), s, kind, (long) (roll * 37 % 100) << 36);
                sum.merge(species == null ? "vanilla" : species.name(), Math.min(738, s.trees() * EarthRegionalWoods.attempts(kind) * 256 / 100) / 65536.0, Double::sum);
            }
        }
        Map<String, Integer> found = new HashMap<>();
        sum.forEach((name, trees) -> found.put(name, (int) Math.round(trees)));
        return found;
    }

    private static Forest city(double latitude, double longitude, double mean, double warmest, double rain, int koppen) throws Exception {
        return new Forest(latitude, longitude, mean, warmest, rain, koppen, WorldCoverSource.BUILT_UP, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes);
    }

    @Test void desertTownsKeepTheirPalms() throws Exception {
        try (Forest dubai = city(25.2, 55.3, 28, 35, 90, ClimateSource.BWH)) {
            var before = gardens(dubai, town(dubai, 1));
            var now = gardens(dubai, town(dubai, 2));
            System.out.println("Gardens of dubai, v1 and v2: " + before + " / " + now);
            assertTrue(before.get("PALM") > 100, before.toString());
            assertTrue(now.getOrDefault("PALM", 0) > before.get("PALM") * 0.5, before + " / " + now);
        }
    }

    @Test void drySummerTownsKeepTheirCypressesAndStonePines() throws Exception {
        try (Forest rome = city(41.9, 12.5, 15.5, 24, 800, ClimateSource.CSA)) {
            var before = gardens(rome, town(rome, 1));
            var now = gardens(rome, town(rome, 2));
            System.out.println("Gardens of rome, v1 and v2: " + before + " / " + now);
            assertTrue(before.get("CYPRESS") > 100 && before.get("STONE_PINE") > 100, before.toString());
            for (String kind : List.of("CYPRESS", "STONE_PINE")) assertTrue(now.getOrDefault(kind, 0) > before.get(kind) * 0.45, before + " / " + now);
        }
    }

    @Test void savannaTownsKeepTheirFlatAcacias() throws Exception {
        try (Forest lubumbashi = city(-11.66, 27.48, 20.5, 23.5, 1230, ClimateSource.CWA)) {
            var before = gardens(lubumbashi, town(lubumbashi, 1));
            var now = gardens(lubumbashi, town(lubumbashi, 2));
            System.out.println("Gardens of lubumbashi, v1 and v2: " + before + " / " + now);
            assertTrue(before.get("FLAT_ACACIA") > 100, before.toString());
            assertTrue(now.getOrDefault("FLAT_ACACIA", 0) > before.get("FLAT_ACACIA") * 0.5, before + " / " + now);
        }
    }

    /** Asked for every tree planted, so it must not make a surface to answer: that is what the near memo holds. */
    @Test void mostCountriesAreKnownFromTheEcoregionAlone() throws Exception {
        for (int eco = 0; eco < 850; eco++) for (double rain : new double[]{100, 700, 1499, 1500, 4000})
            assertEquals(EarthRegionalWoods.country(eco, rain) == Country.NONE, EarthRegionalWoods.country(eco, 0) == Country.NONE, "ecoregion " + eco);
        for (double[] p : new double[][]{{-31.888, 152.455, 1}, {50.3, 9.3, 0}}) try (Forest at = new Forest(p[0], p[1], 12, 20, 1200, ClimateSource.CFB)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 25);
            assertEquals(p[2] == 1, earth.onlyNamedTrees(at.x, at.z));
            var field = EarthGenerator.class.getDeclaredField("columnMemo");
            field.setAccessible(true);
            Object memo = ((ThreadLocal<?>) field.get(earth)).get();
            var near = memo.getClass().getDeclaredField("nearX");
            near.setAccessible(true);
            assertEquals(Integer.MIN_VALUE, near.getInt(memo));
        }
    }

    /** From above, jungle's wide crowns hide most others, and a crown is only drawn on grass. */
    @Test void rainforestIsMostlyJungleFromAfar() throws Exception {
        try (Forest at = new Forest(-30.36, 152.73, 15, 20, 1917, ClimateSource.CFB)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 30);
            for (int voxel : new int[]{4, 8, 16}) {
                boolean preview = voxel == 4;
                if (preview) earth.previewing(2);
                try {
                    int jungle = 0, all = 0;
                    for (int dx = -800; dx < 800; dx += 16) for (int dz = -800; dz < 800; dz += 16) {
                        int x = at.x + dx, z = at.z + dz;
                        Surface s = earth.surface(x, z, EarthGenerator.SEA + (int) EarthForestPlacementTest.HEIGHT, Integer.MIN_VALUE, 0, voxel, null);
                        assertFalse(s.top().is(Blocks.MOSS_BLOCK), "no crown is drawn on moss, voxel " + voxel);
                        all++;
                        if (s.broadleaf() == Tree.JUNGLE) jungle++;
                    }
                    assertTrue(jungle > all * 0.9, jungle + " of " + all + " at voxel " + voxel);
                } finally {
                    if (preview) earth.previewing(0);
                }
            }
        }
    }

    /** Percent of the far columns round a place that show spruce needles from above, and the most their tops differ. */
    private static double[] needles(Forest at, EarthGenerator earth, int level) {
        int side = 16 << level, seen = 0, all = 0, rough = 0;
        for (int cx = at.x - 256 >> 4 + level; cx <= at.x + 255 >> 4 + level; cx++) for (int cz = at.z - 256 >> 4 + level; cz <= at.z + 255 >> 4 + level; cz++) {
            FarColumn far = new FarColumn();
            earth.farColumn(level, cx, cz, far);
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (int i = 0; i < 256; i++) for (int y = far.sections.size() * 16 - 1; y >= 0; y--) {
                LevelChunkSection section = far.sections.get(y >> 4);
                if (section == null) continue;
                BlockState state = section.getBlockState(i & 15, y & 15, i >> 4);
                if (state.isAir() || !(state.getBlock() instanceof LeavesBlock) && !state.isSolid()) continue;
                all++;
                if (state.is(Blocks.SPRUCE_LEAVES)) seen++;
                low = Math.min(low, y);
                high = Math.max(high, y);
                break;
            }
            rough = Math.max(rough, high - low);
        }
        assertTrue(all > 0, "blocks a side: " + side);
        return new double[]{100.0 * seen / all, rough};
    }

    /** The maps call most of the Alps' dwarf pine grass or bare ground, as in the Dolomites at 46.61 north, 12.30 east. */
    @Test void dwarfPineFollowsTheMountainWhereTheMapsCallItGrass() throws Exception {
        for (int code : new int[]{WorldCoverSource.GRASSLAND, WorldCoverSource.SHRUBLAND, WorldCoverSource.BARE, WorldCoverSource.TREE_COVER})
            try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, code, (dx, dz) -> 1800, EarthShorelineTest.biomes);
                 Forest rockies = new Forest(40.4, -105.7, 12, 20.5, 1400, ClimateSource.DFC, code, (dx, dz) -> 1800, EarthShorelineTest.biomes)) {
                EarthGenerator earth = alps.generator(2, (cx, cz) -> 0);
                var mats = planted(alps, earth, 128);
                assertTrue(mats.getOrDefault(Blocks.SPRUCE_LEAVES, 0) > 1500, "cover " + code + ": " + mats);
                assertEquals(Set.of(Blocks.SPRUCE_LEAVES), leaves(mats));
                if (code != WorldCoverSource.TREE_COVER) for (int voxel : new int[]{4, 8, 16}) {
                    int dark = 0, open = 0;
                    for (int dx = -400; dx < 400; dx += 16) for (int dz = -400; dz < 400; dz += 16) {
                        Surface s = earth.surface(alps.x + dx, alps.z + dz, EarthGenerator.SEA + 1800, Integer.MIN_VALUE, 0, voxel, null);
                        assertEquals(0, s.trees() * s.spruce() / 100, "nothing stands up from afar");
                        if (s.top().is(Blocks.SPRUCE_LEAVES)) dark++;
                        else open++;
                    }
                    assertTrue(dark > 50 && open > dark, "voxel " + voxel + ": " + dark + " dark, " + open + " open");
                }
                EarthGenerator colorado = rockies.generator(2, (cx, cz) -> 0);
                for (int d = -300; d < 300; d += 7) assertTrue(colorado.surface(rockies.x + d, rockies.z, EarthGenerator.SEA + 1800, Integer.MIN_VALUE, 0, 1, null).trees() <= 40, "Colorado has none");
            }
    }

    @Test void dwarfPineThinsUpwardsAndLeavesRockFacesAlone() {
        double last = 2;
        for (double warmest : new double[]{9.5, 8, 7.5, 7, 6.6, 6.4, 5}) {
            double now = EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.GRASSLAND, 2100, belt(warmest), 0.5);
            assertTrue(now < last || now == 0, warmest + ": " + now);
            last = now;
        }
        assertEquals(0, last);
        assertEquals(0, EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.GRASSLAND, 2100, belt(9), 1.2), "a rock face");
        assertEquals(0, EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.GRASSLAND, 1200, belt(12), 0.5), "warm enough for forest");
        assertEquals(0, EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.CROPLAND, 2100, belt(9), 0.5));
        assertTrue(EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.GRASSLAND, 2100, belt(9), 0.1) < EarthRegionalWoods.dwarfPineStrength(WorldCoverSource.GRASSLAND, 2100, belt(9), 0.5));
    }

    /** Whether a near surface is the dwarf pine belt. */
    private static boolean mats(Surface s) { return s.spruce() == 10 && s.trees() > 0 && s.grass() == 320 && s.flowers() == 330; }

    private static EarthGenerator.Local belt(double warmest) { return new EarthGenerator.Local(ClimateZone.SUBARCTIC, warmest - 8.5, warmest, 1400, ClimateSource.DFC); }

    /** Podzol is conifers' litter: v1 streaks open alpine meadow and New Zealand's grass with it, v2 does not. */
    @Test void openMeadowHasNoPodzol() throws Exception {
        record Place(double latitude, double longitude, double mean, double warmest, double rain, int koppen, int height, int code) {}
        for (Place p : List.of(new Place(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, 1400, WorldCoverSource.GRASSLAND),
                new Place(40.4, -105.7, 12, 20.5, 1400, ClimateSource.DFC, 1400, WorldCoverSource.GRASSLAND),
                new Place(-45.42, 167.72, 7, 12, 1500, ClimateSource.CFB, 30, WorldCoverSource.GRASSLAND),
                new Place(-45.42, 167.72, 7, 12, 1500, ClimateSource.CFB, 30, WorldCoverSource.SHRUBLAND)))
            try (Forest at = new Forest(p.latitude, p.longitude, p.mean, p.warmest, p.rain, p.koppen, p.code, (dx, dz) -> p.height, EarthShorelineTest.biomes)) {
                int before = 0, now = 0;
                EarthGenerator v1 = at.generator(1, (cx, cz) -> 0), v2 = at.generator(2, (cx, cz) -> 0);
                for (int dx = -300; dx < 300; dx += 5) for (int dz = -300; dz < 300; dz += 5) {
                    if (at.surface(v1, at.x + dx, at.z + dz).top().is(Blocks.PODZOL)) before++;
                    if (at.surface(v2, at.x + dx, at.z + dz).top().is(Blocks.PODZOL)) now++;
                }
                assertTrue(before > 200, p + " has it in v1: " + before + " " + at.surface(v1, at.x, at.z));
                assertEquals(0, now, p.toString());
            }
    }

    /** In the woods of the evergreen countries podzol lies in few wide patches: hardly a column of it stands alone. */
    @Test void podzolInGumForestLiesInWidePatches() throws Exception {
        try (Forest at = new Forest(-36.4, 148.35, 7, 13, 1500, ClimateSource.CFB)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 20);
            int podzol = 0, alone = 0, all = 0;
            for (int dx = -600; dx < 600; dx += 6) for (int dz = -600; dz < 600; dz += 6) {
                all++;
                if (!at.surface(earth, at.x + dx, at.z + dz).top().is(Blocks.PODZOL)) continue;
                podzol++;
                if (!at.surface(earth, at.x + dx + 1, at.z + dz).top().is(Blocks.PODZOL) || !at.surface(earth, at.x + dx, at.z + dz + 1).top().is(Blocks.PODZOL)) alone++;
            }
            System.out.println("Podzol in gum forest: " + podzol + " of " + all + ", " + alone + " at an edge");
            assertTrue(podzol > 0 && podzol < all * 0.12, podzol + " of " + all);
            assertTrue(alone < podzol * 0.25, alone + " of " + podzol + " at an edge");
        }
    }

    @Test void theDwarfPineBeltIsAsDarkFromAfar() throws Exception {
        try (Forest alps = new Forest(47.0, 11.5, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes)) {
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
            double[][] seen = new double[4][];
            for (int level = 0; level < 4; level++) seen[level] = needles(alps, earth, level);
            String shares = java.util.Arrays.deepToString(seen);
            System.out.println("Dwarf pine seen from above at voxels 1, 2, 4 and 8: " + shares);
            assertTrue(seen[0][0] > 25, shares);
            for (int level = 1; level < 4; level++) assertEquals(seen[0][0], seen[level][0], 8, shares);
            for (int level = 1; level < 4; level++) assertTrue(seen[level][1] <= 1, "no crown stands up: " + shares);
        }
    }

    /** No stand grows a species much taller than the canopy map says, nor any gum where it reads bare. */
    @Test void theCanopyMapLimitsTheTallShapes() {
        for (int eco : new int[]{168, 181, 193, 203}) for (int target = 0; target < 34; target++) for (int chance = 0; chance < 100; chance++) {
            Species species = EarthRegionalWoods.species(site(eco, SUBTROPICAL, biome(Biomes.FOREST)), Tree.BIRCH, chance, target);
            // The lowest gum there is stands where the map reads less than it, for vanilla has no gum.
            assertTrue(species == (eco == 193 ? Species.SNOW_GUM : Species.MALLEE) || species == Species.EUCALYPT && target >= (eco == 193 ? 18 : 11), species + " in a stand of " + target);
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
                                coastal, false, true, 0.1, 0, biome(key), false);
                        Species species = EarthRegionalWoods.species(at, kind, chance, target);
                        if (species != null) seen.computeIfAbsent(kind, t -> new HashSet<>()).add(species);
                    }
            }
        seen.forEach((kind, all) -> all.forEach(species -> assertTrue(RegionalTrees.grows(species, kind), kind + " grew " + species)));
        assertTrue(seen.get(Tree.OAK).containsAll(Set.of(Species.BROADLEAF_OAK)), seen.toString());
        assertTrue(seen.get(Tree.BIRCH).containsAll(Set.of(Species.EUCALYPT, Species.MALLEE)), seen.toString());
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

    @Test void newSouthWalesGrowsGumsAndNoBirch() throws Exception {
        try (Forest at = new Forest(-31.888, 152.455, 15, 21, 1200, ClimateSource.CFA)) {
            var before = planted(at, at.generator(1, (cx, cz) -> 25), 48);
            assertFalse(before.containsKey(Blocks.STRIPPED_BIRCH_LOG));
            var gums = planted(at, at.generator(2, (cx, cz) -> 25), 48);
            assertEquals(Set.of(Blocks.BIRCH_LEAVES, Blocks.OAK_LEAVES), leaves(gums), gums.toString());
            assertFalse(gums.containsKey(Blocks.BIRCH_LOG), "no birch: " + gums);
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
                if (after.spruce() >= 9) assertEquals(10, after.spruce());
                assertEquals(0, after.birch());
            }
            assertTrue(pines > 200 && native_ > 200, pines + " columns of pine, " + native_ + " of native forest");
            assertTrue(planted(at, v1, 160).containsKey(Blocks.BIRCH_LEAVES), "the fixture has v1's birch");
            assertEquals(Set.of(Blocks.DARK_OAK_LEAVES, Blocks.SPRUCE_LEAVES), leaves(planted(at, v2, 160)));
        }
    }

    @Test void dwarfPineGrowsOverTheTreeLineOfTheAlps() throws Exception {
        EarthGenerator.Local belt = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 1, 9.5, 1400, ClimateSource.DFC);
        try (Forest alps = new Forest(47.0, 11.5, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes);
             Forest rockies = new Forest(40.4, -105.7, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes)) {
            assertTrue(EarthRegionalWoods.dwarfPines(Ecoregions.get().ecoregion(47.0, 11.5)));
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
            Surface pine = earth.covered(WorldCoverSource.TREE_COVER, alps.x, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, 1);
            assertTrue(pine.trees() > 0 && pine.spruce() == 10, pine.toString());
            // Mats a block high are flat ground from 2-block voxels on, which theDwarfPineBeltIsAsDarkFromAfar compares.
            assertEquals(0, earth.covered(WorldCoverSource.TREE_COVER, alps.x, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, 2).trees());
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
        for (double[] p : new double[][]{{-11.74, 24.43, 21, 24, 1300, ClimateSource.CWA},
                {-30.36, 152.73, 15, 20, 1917, ClimateSource.CFB}})
            try (Forest at = new Forest(p[0], p[1], p[2], p[3], p[4], (int) p[5])) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 12);
                Set<Tree> kinds = new HashSet<>();
                for (int dx = -60; dx < 60; dx += 3) for (int dz = -60; dz < 60; dz += 3) {
                    int x = at.x + dx, z = at.z + dz, y = earth.surfaceY(x, z);
                    Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                    kinds.add(near.broadleaf());
                    // Rainforest has jungle's crowns over the others from 8 blocks on.
                    for (int voxel : p[0] == -30.36 ? new int[]{2, 4} : new int[]{2, 8}) assertEquals(near.broadleaf(), earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).broadleaf());
                }
                assertEquals(2, kinds.size(), p[0] + " " + kinds);
            }
    }

    /** How v2's open ground differs from v1's round a place: columns that v1 has brown or loose, and those of them v2 turned to grass. */
    private static int[] greened(Forest at, int code, int metres, EarthGenerator.Local local) {
        EarthGenerator v1 = lava(at.generator(1, (cx, cz) -> 0), code), v2 = lava(at.generator(2, (cx, cz) -> 0), code);
        int[] found = new int[2];
        for (int dx = -300; dx < 300; dx += 7) for (int dz = -300; dz < 300; dz += 7) {
            int x = at.x + dx, z = at.z + dz, roll = Math.floorMod(dx * 31 + dz * 17, 100);
            Surface before = v1.covered(code, x, z, EarthGenerator.SEA + metres, local, 0.1, roll, 0, 1);
            Surface now = v2.covered(code, x, z, EarthGenerator.SEA + metres, local, 0.1, roll, 0, 1);
            if (!before.top().is(Blocks.COARSE_DIRT) && !before.top().is(Blocks.PODZOL)) continue;
            // The rock map's lava ends near by: past it moss lies on soil, and may turn green.
            if (code == WorldCoverSource.MOSS_AND_LICHEN && !before.under().is(Blocks.SMOOTH_BASALT)) continue;
            found[0]++;
            if (now.top().is(Blocks.GRASS_BLOCK)) found[1]++;
            else assertEquals(before.under(), now.under());
        }
        return found;
    }

    /** Moss on the maps' young lava, for which the rock map is needed. */
    private static EarthGenerator lava(EarthGenerator earth, int code) {
        if (code == WorldCoverSource.MOSS_AND_LICHEN) earth.data(null, true, false);
        return earth;
    }

    /** Dust, cinder and the steppe's bare soil are meant; only an alpine meadow's and the evergreen countries' brown is not. */
    @Test void groundThatIsBareOnPurposeStaysBare() throws Exception {
        var steppe = new EarthGenerator.Local(ClimateZone.COLD_STEPPE, 7, 14, 250, ClimateSource.BSK);
        var wetter = new EarthGenerator.Local(ClimateZone.SUBPOLAR_OCEANIC, 5, 11, 700, ClimateSource.CFC);
        var high = new EarthGenerator.Local(ClimateZone.TUNDRA, 3, 7, 400, ClimateSource.ET);
        var volcano = new EarthGenerator.Local(ClimateZone.OCEANIC, 7, 12, 2500, ClimateSource.CFB);
        var alpine = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 3, 11.5, 1400, ClimateSource.DFC);
        var cold = new EarthGenerator.Local(ClimateZone.TUNDRA, 1.9, 7.7, 600, ClimateSource.ET);
        for (double[] p : new double[][]{{-47.0, -70.0}, {-47.15, -71.50}}) assertEquals(578, Ecoregions.get().ecoregion(p[0], p[1]));
        assertEquals(Ecoregions.MONTANE_GRASSLAND, Ecoregions.get().biome(Ecoregions.get().ecoregion(-19.0, -67.0)), "the puna");
        assertEquals(Ecoregions.MONTANE_GRASSLAND, Ecoregions.get().biome(Ecoregions.get().ecoregion(33.0, 88.0)), "Tibet");
        Map<String, Integer> wrong = new LinkedHashMap<>();
        record Place(String name, double latitude, double longitude, int code, int metres, EarthGenerator.Local local, boolean meadow) {}
        for (Place p : List.of(new Place("Patagonian steppe", -47.0, -70.0, WorldCoverSource.SHRUBLAND, 400, steppe, false),
                new Place("wetter Patagonian steppe", -47.0, -70.0, WorldCoverSource.SHRUBLAND, 400, wetter, false),
                new Place("high Patagonian steppe, scrub", -47.15, -71.50, WorldCoverSource.SHRUBLAND, 1200, cold, false),
                new Place("high Patagonian steppe, tundra climate", -47.15, -71.50, WorldCoverSource.SHRUBLAND, 1400, cold, false),
                new Place("puna", -19.0, -67.0, WorldCoverSource.GRASSLAND, 3900, high, false),
                new Place("Tibet", 33.0, 88.0, WorldCoverSource.GRASSLAND, 4800, high, false),
                new Place("cinder over lava by Puyehue", -40.70, -72.20, WorldCoverSource.MOSS_AND_LICHEN, 1200, volcano, false),
                new Place("cinder over lava in Iceland", 64.5, -18.0, WorldCoverSource.MOSS_AND_LICHEN, 1200, alpine, false),
                new Place("alpine meadow", 46.61, 12.30, WorldCoverSource.SHRUBLAND, 1400, alpine, true)))
            try (Forest at = new Forest(p.latitude, p.longitude, 5, 12, 700, ClimateSource.CFB)) {
                if (p.code == WorldCoverSource.MOSS_AND_LICHEN) {
                    int cinder = 0;
                    EarthGenerator v2 = lava(at.generator(2, (cx, cz) -> 0), p.code);
                    for (int d = -300; d < 300; d++) {
                        Surface s = v2.covered(p.code, at.x + d, at.z, EarthGenerator.SEA + p.metres, p.local, 0.1, Math.floorMod(d, 100), 0, 1);
                        if (s.under().is(Blocks.SMOOTH_BASALT)) cinder++;
                    }
                    assertTrue(cinder > 300, "the fixture is lava: " + cinder);
                }
                int[] found = greened(at, p.code, p.metres, p.local);
                System.out.println("Brown columns and those v2 greens, " + p.name + ": " + found[0] + " / " + found[1]);
                assertTrue(found[0] > 50, p.name + " has bare ground in v1: " + found[0]);
                if (found[1] != (p.meadow ? found[0] : 0)) wrong.put(p.name, found[1]);
            }
        assertEquals(Map.of(), wrong, "greened columns");
    }

    /** With custom trees off nothing has a gum's shape, so its birch leaves would be vanilla's birch. */
    @Test void withoutCustomTreesGumCountryHasNoBirchForest() throws Exception {
        for (double[] p : new double[][]{{-31.888, 152.455, 15, 21, 1200, ClimateSource.CFA}, {-36.4, 148.35, 7, 13, 1500, ClimateSource.CFB},
                {-34.75, 142.3, 17, 25, 320, ClimateSource.BSK}, {-12.9, 132.6, 27, 30, 1400, ClimateSource.AW}})
            for (int code : new int[]{WorldCoverSource.TREE_COVER, WorldCoverSource.BUILT_UP, WorldCoverSource.GRASSLAND, WorldCoverSource.SHRUBLAND})
                try (Forest at = new Forest(p[0], p[1], p[2], p[3], p[4], (int) p[5], code, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes)) {
                    for (boolean custom : new boolean[]{true, false}) {
                        EarthGenerator earth = code == WorldCoverSource.BUILT_UP ? town(at, 2) : at.generator(2, (cx, cz) -> 25);
                        earth.customTrees(custom);
                        int trees = 0, birch = 0;
                        for (int dx = -200; dx < 200; dx += 8) for (int dz = -200; dz < 200; dz += 8) {
                            Surface s = at.surface(earth, at.x + dx, at.z + dz);
                            if (s.trees() <= 0) continue;
                            trees++;
                            if (s.birch() > 0) birch++;
                        }
                        if (custom && code == WorldCoverSource.TREE_COVER) assertTrue(birch == trees && trees > 1000, "the gums are the birch tenths: " + birch + " of " + trees);
                        if (!custom) assertEquals(0, birch, "of " + trees + " at " + p[0] + ", cover " + code);
                        if (!custom && code == WorldCoverSource.TREE_COVER) {
                            assertTrue(trees > 1000);
                            assertFalse(leaves(planted(at, earth, 32)).contains(Blocks.BIRCH_LEAVES));
                        }
                    }
                }
    }

    /** A swamp in gum country is one of gums. */
    @Test void aSwampInGumCountryHasGums() throws Exception {
        try (Forest at = new Forest(-31.888, 152.455, 18, 24, 1300, ClimateSource.CFA, WorldCoverSource.TREE_COVER, (dx, dz) -> 20, EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 25);
            int swamp = 0;
            for (int dx = -300; dx < 300; dx += 10) for (int dz = -300; dz < 300; dz += 10) {
                Surface s = at.surface(earth, at.x + dx, at.z + dz);
                if (!s.biome().is(Biomes.SWAMP)) continue;
                swamp++;
                assertTrue(s.birch() >= 9, s.toString());
            }
            assertTrue(swamp > 100, "the fixture has swamp: " + swamp);
        }
    }

    /** The relief's rock is under the belt near by, so far mats must not lie over it. */
    @Test void farMatsLeaveTheReliefsRockBare() throws Exception {
        for (int relief = 2; relief <= 3; relief++) for (double rise : new double[]{0.2, 0.95})
            try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.GRASSLAND,
                    (dx, dz) -> Math.max(1300, Math.min(2300, 1800 + rise * dx)), EarthShorelineTest.biomes)) {
                EarthGenerator plain = alps.generator(2, (cx, cz) -> 0), earth = alps.generator(2, (cx, cz) -> 0);
                if (relief == 2) earth.enableReliefV2();
                else earth.enableReliefV3();
                int slope = (int) Math.round(rise * 2);
                for (int voxel : new int[]{4, 8}) {
                    int belt = 0, rock = 0, dark = 0, wrong = 0, faces = 0;
                    for (int dx = -160; dx < 160; dx += 5) for (int dz = -160; dz < 160; dz += 5) {
                        int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                        if (!mats(plain.surface(x, z, y, Integer.MIN_VALUE, slope, 1, null))) continue;
                        belt++;
                        // Relief v3 draws the rock of sheer faces anew: needles lie there only where the ground near by is soil.
                        Surface face = earth.surface(x, z, y, Integer.MIN_VALUE, MountainGround.SHEER, 1, null);
                        if (!face.top().is(Blocks.GRASS_BLOCK) && !face.top().is(Blocks.MOSS_BLOCK)) {
                            faces++;
                            assertFalse(earth.surface(x, z, y, Integer.MIN_VALUE, MountainGround.SHEER, voxel, null).top().is(Blocks.SPRUCE_LEAVES));
                        }
                        Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, slope, 1, null), far = earth.surface(x, z, y, Integer.MIN_VALUE, slope, voxel, null);
                        boolean grass = near.top().is(Blocks.GRASS_BLOCK) || near.top().is(Blocks.MOSS_BLOCK), mat = far.top().is(Blocks.SPRUCE_LEAVES);
                        if (!grass) rock++;
                        if (mat) dark++;
                        if (mat && !grass) wrong++;
                    }
                    System.out.println("Relief v" + relief + ", belt on a slope of " + rise + ", voxel " + voxel + ": " + belt + " columns, " + rock + " bare near by, " + dark + " dark afar, " + wrong + " dark over rock, " + faces + " bare when sheer");
                    assertTrue(belt > 300, "" + belt);
                    assertTrue(rise < 0.5 || faces > belt * 0.5, "bare faces: " + faces);
                    if (rise > 0.5) assertTrue(rock > belt * 0.5, "the fixture is steep: " + rock + " of " + belt);
                    else assertTrue(dark > belt * 0.3, dark + " of " + belt);
                    assertEquals(0, wrong, "voxel " + voxel);
                }
            }
    }

    /** Needles at 4-block voxels that stand on a ground voxel: a mat laid flat is the ground, with soil under it. */
    private static int standing(Forest at, EarthGenerator earth) {
        int found = 0;
        for (int cx = at.x - 128 >> 6; cx <= at.x + 127 >> 6; cx++) for (int cz = at.z - 128 >> 6; cz <= at.z + 127 >> 6; cz++) {
            FarColumn far = new FarColumn();
            earth.farColumn(2, cx, cz, far);
            for (int i = 0; i < 256; i++) for (int y = 1; y < far.sections.size() * 16; y++) {
                LevelChunkSection here = far.sections.get(y >> 4), below = far.sections.get(y - 1 >> 4);
                if (here == null || below == null || !here.getBlockState(i & 15, y & 15, i >> 4).is(Blocks.SPRUCE_LEAVES)) continue;
                BlockState under = below.getBlockState(i & 15, y - 1 & 15, i >> 4);
                if (under.is(Blocks.GRASS_BLOCK) || under.is(Blocks.SPRUCE_LEAVES)) found++;
            }
        }
        return found;
    }

    /** Imagery turns dry-looking grass into soil and leaves the trees: near by the pines stand on it, so afar the mats stay too. */
    @Test void dryLookingImageryKeepsTheMatsAfar() throws Exception {
        var colour = new java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var paint = colour.createGraphics();
        paint.setColor(new java.awt.Color(170, 130, 95));
        paint.fillRect(0, 0, 256, 256);
        paint.dispose();
        var jpg = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(colour, "jpg", jpg);
        byte[] tile = jpg.toByteArray();
        var server = LocalServers.create();
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, tile.length);
            try (var out = exchange.getResponseBody()) { out.write(tile); }
        });
        server.start();
        try (var source = new ImagerySource(java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), null, true, 64, 4, java.time.Duration.ofSeconds(5));
             Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.GRASSLAND, (dx, dz) -> 1800, EarthShorelineTest.biomes)) {
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 0);
            ImageryGround imagery = earth.imageryGround(source);
            int pines = 0, mats = 0, plain = 0;
            for (int dx = -256; dx < 256; dx += 4) for (int dz = -256; dz < 256; dz += 4) {
                int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, imagery);
                if (!mats(near) || near.top().is(Blocks.GRASS_BLOCK)) continue;
                pines++;
                boolean mat = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 4, imagery).top().is(Blocks.SPRUCE_LEAVES);
                if (mat) mats++;
                if (earth.surface(x, z, y, Integer.MIN_VALUE, 0, 4, null).top().is(Blocks.SPRUCE_LEAVES)) plain++;
            }
            System.out.println("Belt columns imagery dries near by: " + pines + ", mats afar there: " + mats + ", without imagery " + plain);
            assertTrue(pines > 300, "the fixture is dry: " + pines);
            assertTrue(plain > pines * 0.3, plain + " of " + pines);
            assertEquals(plain, mats);
        } finally {
            server.stop(0);
        }
    }

    /** Wherever the ground lies in its voxel, a mat is flat ground from 4-block voxels on, with no pine standing in it. */
    @Test void noDwarfPineStandsInFarVoxelsAtAnyHeight() throws Exception {
        for (int height = 1700; height < 1704; height++) {
            int metres = height;
            try (Forest alps = new Forest(47.0, 11.5, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> metres, EarthShorelineTest.biomes)) {
                EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
                double[] seen = needles(alps, earth, 2);
                System.out.println("Dwarf pine at voxel 4 with the ground at " + Math.floorMod(earth.surfaceY(alps.x, alps.z), 4) + " in it: " + seen[0] + "%, standing voxels " + standing(alps, earth));
                assertEquals(0, standing(alps, earth), "a pine stands up, ground at " + metres);
                assertEquals(needles(alps, earth, 0)[0], seen[0], 8, "as dark as near by, ground at " + metres);
            }
        }
    }

    /** The belt is painted once, with one noise, at every distance and in the quick stand-in: as many mats everywhere. */
    @Test void theBeltHasOneShareOfMatsAtEveryDistance() throws Exception {
        try (Forest alps = new Forest(47.0, 11.5, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.TREE_COVER, (dx, dz) -> 1700, EarthShorelineTest.biomes)) {
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
            for (int voxel : new int[]{4, 8}) {
                int[][] count = new int[2][2];
                for (int dx = -400; dx < 400; dx += 5) for (int dz = -400; dz < 400; dz += 5) {
                    int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                    Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                    // A fifth to two fifths of the thickest, and the thickest.
                    if (!mats(near) || near.trees() != 170 && (near.trees() < 34 || near.trees() > 68)) continue;
                    int thick = near.trees() == 170 ? 1 : 0;
                    count[thick][0]++;
                    if (earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).top().is(Blocks.SPRUCE_LEAVES)) count[thick][1]++;
                }
                double thin = 100.0 * count[0][1] / count[0][0], thick = 100.0 * count[1][1] / count[1][0];
                System.out.println("Mats at voxel " + voxel + " where the belt is thin and thick: " + thin + "% of " + count[0][0] + ", " + thick + "% of " + count[1][0]);
                assertEquals(20, thin, 4, "voxel " + voxel);
                assertEquals(53, thick, 4, "voxel " + voxel);
            }
            // Asked of a dwarf pine column first, the next column's cover must not take it for one too.
            EarthGenerator.Local belt = belt(9.5);
            Surface pine = null;
            for (int d = 0; d < 400 && pine == null; d++) {
                Surface s = earth.covered(WorldCoverSource.TREE_COVER, alps.x + d, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, 1);
                if (mats(s)) pine = s;
            }
            assertTrue(pine != null);
            int dark = 0;
            for (int d = 0; d < 400; d++) {
                earth.covered(WorldCoverSource.TREE_COVER, alps.x + d, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, 1);
                if (earth.covered(WorldCoverSource.SHRUBLAND, alps.x + d, alps.z, EarthGenerator.SEA + 1700, belt, 0.1, 50, 0, 1).grass() == 320) dark++;
            }
            assertTrue(dark > 100, "the mapped scrub has its own thickets after a dwarf pine column: " + dark);
        }
    }

    /** Relief v3's thin turf took the pines off mapped grass near by and left their mats painted afar. */
    @Test void thinTurfLeavesTheBeltAloneNearAndFar() throws Exception {
        try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.GRASSLAND, (dx, dz) -> 2060 + 0.2 * dx, EarthShorelineTest.biomes)) {
            EarthGenerator plain = alps.generator(2, (cx, cz) -> 0), earth = alps.generator(2, (cx, cz) -> 0);
            earth.enableReliefV3();
            for (int voxel : new int[]{4, 8}) {
                int belt = 0, lost = 0, dark = 0, stray = 0, brown = 0;
                for (int dx = -300; dx < 300; dx += 5) for (int dz = -300; dz < 300; dz += 5) {
                    int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                    boolean pines = mats(plain.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null));
                    Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                    boolean mat = earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).top().is(Blocks.SPRUCE_LEAVES);
                    if (pines) { belt++; if (!mats(near)) lost++; if (mat) dark++; } else { if (mat) stray++; if (near.top().is(Blocks.PODZOL)) brown++; }
                }
                System.out.println("Belt in thin turf, warmest quarter " + earth.local(alps.x, alps.z, earth.surfaceY(alps.x, alps.z)).warmest() + ", voxel " + voxel + ": " + belt + " columns, " + lost + " without pines near by, " + dark + " dark afar, " + stray + " dark outside it, " + brown + " of thin brown turf beside it");
                assertTrue(belt > 300 && brown > 300, belt + ", " + brown);
                assertTrue(dark > 0.1 * belt, dark + " of " + belt);
                assertEquals(0, lost);
                assertEquals(0, stray);
            }
        }
    }

    /** A town's parkland on a mangrove coast has more trees than other parkland; the first look must not leave them out. */
    @Test void mangroveParklandIsTheSameWhicheverIsAskedFirst() throws Exception {
        assertEquals(Ecoregions.MANGROVE, Ecoregions.get().biome(Ecoregions.get().ecoregion(21.9, 89.2)));
        try (Forest at = new Forest(21.9, 89.2, 26, 30, 1800, ClimateSource.AW,
                (dx, dz) -> Math.abs(dx) < 150 && Math.abs(dz) < 150 ? WorldCoverSource.BUILT_UP : WorldCoverSource.TREE_COVER, (dx, dz) -> 3.4, EarthShorelineTest.biomes)) {
            EarthGenerator trees = at.generator(2, (cx, cz) -> 12), columns = at.generator(2, (cx, cz) -> 12);
            Surface park = at.surface(trees, at.x, at.z);
            assertEquals(Tree.MANGROVE, park.broadleaf(), park.toString());
            var column = SurfaceGenerator.class.getDeclaredMethod("column", int.class, int.class);
            column.setAccessible(true);
            for (int cx = (at.x >> 4) - 6; cx <= (at.x >> 4) + 6; cx++) for (int cz = (at.z >> 4) - 6; cz <= (at.z >> 4) + 6; cz++) column.invoke(columns, cx, cz);
            Set<Long> first = origins(trees, at.x, at.z, 5), second = origins(columns, at.x, at.z, 5);
            System.out.println("Mangrove parkland, trees asked first and columns first: " + first.size() + " / " + second.size());
            assertTrue(second.size() > 200, "" + second.size());
            assertEquals(second, first);
        }
    }

    /** Leaves seen from above over the columns round home, in percent. */
    private static double crowns(Forest at, EarthGenerator earth, int radius) {
        int seen = 0, all = 0;
        for (int cx = at.x - radius >> 4; cx <= at.x + radius >> 4; cx++) for (int cz = at.z - radius >> 4; cz <= at.z + radius >> 4; cz++) {
            boolean[] leaf = new boolean[256];
            int ground = earth.surfaceY((cx << 4) + 8, (cz << 4) + 8);
            for (int cy = ground >> 4; cy <= ground + 36 >> 4; cy++) {
                LevelChunkSection cube = earth.generate(cx, cy, cz);
                for (int b = 0; b < 4096; b++) if (cube.getBlockState(b & 15, b >> 8, b >> 4 & 15).getBlock() instanceof LeavesBlock) leaf[b & 255] = true;
            }
            for (boolean l : leaf) { all++; if (l) seen++; }
        }
        return 100.0 * seen / all;
    }

    /** In Fiordland the canopy map reads bare over much that the land cover maps as trees: it is closed forest there all the same. */
    @Test void fiordlandsMappedForestIsClosedWhateverTheCanopyMapReads() throws Exception {
        for (int reading : new int[]{0, 2, 20}) try (Forest woods = new Forest(-45.42, 167.72, 9, 14, 1600, ClimateSource.CFB);
             Forest meadow = new Forest(-45.42, 167.72, 9, 14, 1600, ClimateSource.CFB, WorldCoverSource.GRASSLAND, (dx, dz) -> EarthForestPlacementTest.HEIGHT, EarthShorelineTest.biomes);
             Forest germany = temperate()) {
            EarthGenerator earth = woods.generator(2, (cx, cz) -> reading);
            earth.enableForestTypes();
            double closed = crowns(woods, earth, 64);
            System.out.println("Fiordland where the canopy map reads " + reading + " m: " + closed + "% under crowns");
            assertTrue(closed > 80, reading + " m: " + closed);
            var blocks = planted(woods, earth, 48);
            assertEquals(Set.of(Blocks.DARK_OAK_LEAVES, Blocks.SPRUCE_LEAVES), leaves(blocks), blocks.toString());
            assertTrue(crowns(meadow, meadow.generator(2, (cx, cz) -> reading), 64) < 10, "grass stays open");
            if (reading == 0) assertEquals(0, crowns(germany, germany.generator(2, (cx, cz) -> 0), 48), "elsewhere a clearing stays one");
            // From afar the woods stand on the same columns.
            for (int voxel : new int[]{2, 8}) for (int d = -400; d < 400; d += 13) {
                int x = woods.x + d, z = woods.z + 2 * d, y = earth.surfaceY(x, z);
                assertEquals(earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null).trees() > 60, earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).trees() > 60, "voxel " + voxel);
            }
        }
    }

    private static Forest temperate() throws Exception { return new Forest(50.3, 9.3, 10, 18, 2200, ClimateSource.CFB); }

    /** Dwarf pine holds on no face and only here and there on a sharp crest; the same column answers alike near and far. */
    @Test void dwarfPineLeavesFacesAndCrestsBare() throws Exception {
        assertEquals(1, EarthRegionalWoods.matGround(0.5, 0));
        assertEquals(0, EarthRegionalWoods.matGround(Math.tan(Math.toRadians(55)), 0));
        assertEquals(0.1, EarthRegionalWoods.matGround(0.3, 0.4), 1e-9);
        record Lie(String name, DoubleBinaryOperator height, int least, int most) {}
        for (Lie lie : List.of(new Lie("slope", (dx, dz) -> 1800 + 0.3 * dx, 12, 100), new Lie("face", (dx, dz) -> 1800 + 1.6 * Math.max(-200, Math.min(200, dx)), 0, 0),
                new Lie("crest", (dx, dz) -> 1900 - 0.9 * Math.min(200, Math.abs(dx)), 0, 15)))
            for (int code : new int[]{WorldCoverSource.GRASSLAND, WorldCoverSource.TREE_COVER})
                try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, code, lie.height, EarthShorelineTest.biomes)) {
                    EarthGenerator earth = alps.generator(2, (cx, cz) -> 2);
                    int[] share = new int[4];
                    int all = 0;
                    int reach = lie.name.equals("crest") ? 4 : 60, home = alps.world.homeX;
                    for (int dx = -reach; dx <= reach; dx += 2) for (int dz = -300; dz < 300; dz += 5) {
                        int x = home + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                        all++;
                        // Asked as level ground, so only the lie of the land over a couple of dozen blocks can refuse them.
                        Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                        share[0] += mats(near) ? near.trees() : 0;
                        for (int k = 1; k < 4; k++) if (earth.surface(x, z, y, Integer.MIN_VALUE, 0, 2 << k, null).top().is(Blocks.SPRUCE_LEAVES)) share[k]++;
                    }
                    double thick = 100.0 * share[0] / 170 / all;
                    System.out.println("Dwarf pine on a " + lie.name + ", cover " + code + ": " + thick + "% of its thickest, mats at voxels 4, 8, 16: " + 100 * share[1] / all + " " + 100 * share[2] / all + " " + 100 * share[3] / all);
                    assertTrue(thick >= lie.least && thick <= lie.most, lie.name + " " + code + ": " + thick);
                    // Voxels over 8 blocks do not read the canopy map, which is what opens mapped forest here.
                    for (int k = 1; k < (code == WorldCoverSource.TREE_COVER ? 3 : 4); k++) assertEquals(thick * 0.55, 100.0 * share[k] / all, 8, lie.name + " at voxel " + (2 << k));
                }
    }

    /** In layered rock country far mats lie where the pines near by keep their turf, and never over the beds of a steep side. */
    @Test void farMatsFollowTheStrata() throws Exception {
        try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.GRASSLAND, (dx, dz) -> 1800, EarthShorelineTest.biomes)) {
            EarthGenerator earth = alps.generator(2, (cx, cz) -> 0);
            // A dry basin among ranges of 3,000 m, as in SaltPanStrataTest, laid round the fixture.
            var field = EarthGenerator.class.getDeclaredField("strata");
            field.setAccessible(true);
            field.set(earth, new io.earthplatform.minecraft.cubic.gen.Strata(1, new io.earthplatform.minecraft.cubic.gen.Strata.Globe() {
                @Override public double metres(double x, double z) { return Math.abs(z - alps.z) > 8000 ? 3000 : -80; }
                @Override public double metresPerBlock(double z) { return 1; }
                @Override public boolean arid(double x, double z) { return true; }
            }, EarthShorelineTest.biomes.getHolderOrThrow(net.minecraft.world.level.biome.Biomes.BADLANDS)));
            int turf = 0, dark = 0, beds = 0, wrong = 0;
            double share = 0;
            for (int slope : new int[]{0, 4}) for (int dx = -240; dx < 240; dx += 6) for (int dz = -240; dz < 240; dz += 6) {
                int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, slope, 1, null);
                boolean mat = earth.surface(x, z, y, Integer.MIN_VALUE, slope, 4, null).top().is(Blocks.SPRUCE_LEAVES);
                // From afar the strata show their beds on gentler slopes than near by, whatever grows there.
                if (mats(near)) { if (slope > 0) continue; turf++; share += EarthRegionalWoods.matShare(near.trees() / 170.0) / 100.0; if (mat) dark++; }
                else if (!near.top().is(Blocks.GRASS_BLOCK)) { beds++; if (mat) wrong++; }
            }
            System.out.println("Layered country: " + turf + " belt columns, " + dark + " dark afar where the pines cover " + Math.round(share) + "; " + beds + " of bare beds, " + wrong + " dark");
            assertTrue(turf > 300 && beds > 300, turf + " " + beds);
            assertEquals(share, dark, share * 0.12, "as dark as near by");
            assertEquals(0, wrong);
        }
    }

    /** The Patagonian steppe keeps its bare soil at any height, but no conifer's litter lies on its mountains. */
    @Test void theHighSteppeHasBareSoilButNoPodzol() throws Exception {
        var cold = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 3, 10, 600, ClimateSource.DFC);
        try (Forest at = new Forest(-47.15, -71.50, 5, 12, 700, ClimateSource.CFB)) {
            int podzol = 0, before = 0;
            EarthGenerator v1 = at.generator(1, (cx, cz) -> 0), v2 = at.generator(2, (cx, cz) -> 0);
            for (int dx = -300; dx < 300; dx += 7) for (int dz = -300; dz < 300; dz += 7) {
                int x = at.x + dx, z = at.z + dz, roll = Math.floorMod(dx * 31 + dz * 17, 100);
                Surface old = v1.covered(WorldCoverSource.GRASSLAND, x, z, EarthGenerator.SEA + 1300, cold, 0.1, roll, 0, 1), now = v2.covered(WorldCoverSource.GRASSLAND, x, z, EarthGenerator.SEA + 1300, cold, 0.1, roll, 0, 1);
                if (old.top().is(Blocks.PODZOL)) { before++; assertEquals(Blocks.GRASS_BLOCK, now.top().getBlock()); }
                if (now.top().is(Blocks.PODZOL)) podzol++;
                if (old.top().is(Blocks.COARSE_DIRT)) assertEquals(Blocks.COARSE_DIRT, now.top().getBlock());
            }
            System.out.println("Podzol on the high steppe: " + before + " before, " + podzol + " now");
            assertTrue(before > 60, "the fixture has it in v1: " + before);
            assertEquals(0, podzol);
        }
    }

    /** Leaves on top of far columns round home, in percent. */
    private static double farCrowns(Forest at, EarthGenerator earth, int level) {
        int seen = 0, all = 0;
        for (int cx = at.x - 256 >> 4 + level; cx <= at.x + 255 >> 4 + level; cx++) for (int cz = at.z - 256 >> 4 + level; cz <= at.z + 255 >> 4 + level; cz++) {
            FarColumn far = new FarColumn();
            earth.farColumn(level, cx, cz, far);
            for (int i = 0; i < 256; i++) for (int y = far.sections.size() * 16 - 1; y >= 0; y--) {
                LevelChunkSection section = far.sections.get(y >> 4);
                BlockState state = section == null ? null : section.getBlockState(i & 15, y & 15, i >> 4);
                if (state == null || state.isAir()) continue;
                all++;
                if (state.getBlock() instanceof LeavesBlock) seen++;
                break;
            }
        }
        return 100.0 * seen / all;
    }

    /** Beech climbs to the tree line, whatever climate zone the mountain has by then, and stands there near and far alike. */
    @Test void newZealandsForestIsClosedUpToTheTreeLine() throws Exception {
        record Place(String name, double lat, double lon, double mean, double warmest, int koppen, int height) {}
        // The climate map gives its temperatures at 200 m.
        for (Place p : List.of(new Place("Craigieburn", -43.15, 171.71, 5.5, 10.4, ClimateSource.CFC, 1100), new Place("Kepler", -45.42, 167.60, 4.5, 9.3, ClimateSource.ET, 900),
                new Place("Lewis Pass", -42.38, 172.40, 6, 11, ClimateSource.DFC, 1000), new Place("just under the line", -45.42, 167.60, 1.5, 6.4, ClimateSource.ET, 1100),
                new Place("over the line", -45.42, 167.60, 0.5, 5.4, ClimateSource.ET, 1300)))
            for (double rise : new double[]{0, 0.5}) try (Forest at = new Forest(p.lat, p.lon, p.mean + (p.height - 200) * 0.0065, p.warmest + (p.height - 200) * 0.0065, 2500, p.koppen, WorldCoverSource.TREE_COVER,
                    (dx, dz) -> p.height - rise * Math.max(-40, Math.min(40, dz)), EarthShorelineTest.biomes)) {
                EarthGenerator earth = at.generator(2, (cx, cz) -> 0);
                boolean over = p.name.equals("over the line");
                if (rise == 0) assertEquals(p.warmest, earth.local(at.x, at.z, EarthGenerator.SEA + p.height).warmest(), 0.3, p + " is that cold");
                int wooded = 0, all = 0;
                for (int dx = -90; dx < 90; dx += 9) for (int dz = -90; dz < 90; dz += 9) {
                    int x = at.x + dx, z = at.z + dz, y = earth.surfaceY(x, z);
                    Surface near = earth.surface(x, z, y, Integer.MIN_VALUE, 0, 1, null);
                    all++;
                    if (near.trees() > 50 && earth.canopy(x, z) > 0) wooded++;
                    for (int voxel : new int[]{2, 4, 8}) {
                        assertEquals(near.trees() > 0, earth.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).trees() > 0, p + " voxel " + voxel);
                        // 0 here would quarter the far crowns.
                        if (near.trees() > 0) assertEquals(earth.canopy(x, z) > 0, earth.farCanopy(x, z, voxel) > 0, p + " rise " + rise + " voxel " + voxel);
                    }
                }
                double far = rise == 0 ? farCrowns(at, earth, 3) : Double.NaN;
                System.out.println(p.name + ", rise " + rise + ": " + wooded + " of " + all + " columns closed forest; at voxel 8 " + far + "% under crowns");
                assertEquals(over ? 0 : all, wooded, p + " rise " + rise);
                if (rise == 0) assertTrue(over ? far == 0 : far > 60, p + ": " + far);
            }
    }

    /** A clearfell in a pine plantation stays open, near and far, while the native woods beside it are closed. */
    @Test void kaingaroasClearfellsStayOpen() throws Exception {
        try (Forest at = new Forest(-38.4, 176.6, 11, 17, 1400, ClimateSource.CFB)) {
            EarthGenerator v1 = at.generator(1, (cx, cz) -> 0), v2 = at.generator(2, (cx, cz) -> 0);
            v1.enableForestTypes();
            v2.enableForestTypes();
            int pines = 0, others = 0;
            for (int dx = -800; dx <= 800; dx += 40) for (int dz = -800; dz <= 800; dz += 40) {
                int x = at.x + dx, z = at.z + dz, y = v2.surfaceY(x, z);
                boolean pine = at.surface(v1, x, z).spruce() >= 9;
                for (int voxel : new int[]{1, 2, 8}) {
                    int trees = v2.surface(x, z, y, Integer.MIN_VALUE, 0, voxel, null).trees();
                    assertTrue(pine ? trees == 0 : trees > 50, (pine ? "plantation" : "native") + " voxel " + voxel + ": " + trees);
                }
                assertEquals(!pine, v2.farCanopy(x, z, 8) > 0);
                if (pine) pines++; else others++;
            }
            System.out.println("Kaingaroa read as bare: " + pines + " columns of plantation open, " + others + " of native forest closed");
            assertTrue(pines > 200 && others > 200, pines + " " + others);
        }
    }

    /** Moss lies on turf only, never green in the relief's rock and scree. */
    @Test void noMossLiesInTheReliefsRock() throws Exception {
        for (double rise : new double[]{0.2, 0.85, 0.95})
            try (Forest alps = new Forest(46.61, 12.30, 12, 20.5, 1400, ClimateSource.DFC, WorldCoverSource.GRASSLAND,
                    (dx, dz) -> Math.max(1300, Math.min(2300, 1800 + rise * dx)), EarthShorelineTest.biomes)) {
                EarthGenerator plain = alps.generator(2, (cx, cz) -> 2), earth = alps.generator(2, (cx, cz) -> 2);
                earth.enableReliefV2();
                int before = 0, slope = (int) Math.round(rise * 2);
                // Columns of moss and of turf, and how many of them have rock on three sides.
                int[] moss = new int[2], turf = new int[2];
                for (int dx = -150; dx < 150; dx++) for (int dz = -60; dz < 60; dz++) {
                    int x = alps.x + dx, z = alps.z + dz, y = earth.surfaceY(x, z);
                    if (plain.surface(x, z, y, Integer.MIN_VALUE, slope, 1, null).top().is(Blocks.MOSS_BLOCK)) before++;
                    BlockState here = earth.surface(x, z, y, Integer.MIN_VALUE, slope, 1, null).top();
                    int[] kind = here.is(Blocks.MOSS_BLOCK) ? moss : here.is(Blocks.GRASS_BLOCK) ? turf : null;
                    if (kind == null) continue;
                    kind[0]++;
                    int rock = 0;
                    for (Direction d : Direction.Plane.HORIZONTAL) {
                        int nx = x + d.getStepX(), nz = z + d.getStepZ();
                        BlockState top = earth.surface(nx, nz, earth.surfaceY(nx, nz), Integer.MIN_VALUE, slope, 1, null).top();
                        if (!top.is(Blocks.GRASS_BLOCK) && !top.is(Blocks.MOSS_BLOCK) && !top.is(Blocks.PODZOL) && !top.is(Blocks.COARSE_DIRT)) rock++;
                    }
                    if (rock >= 3) kind[1]++;
                }
                System.out.println("Moss on a slope of " + rise + ": " + moss[0] + " columns of " + before + " without the relief, " + moss[1] + " with rock on three sides; turf " + turf[0] + ", " + turf[1]);
                assertTrue(before > 300, "the fixture has moss: " + before);
                if (rise < 0.5) assertTrue(moss[0] > before * 0.8, moss[0] + " of " + before);
                else assertTrue(moss[0] < before * 0.5, "the fixture has rock: " + moss[0] + " of " + before);
                assertTrue(moss[1] <= before * 0.02, moss[1] + " in rock");
            }
    }

    /** At 8-block voxels, too, the crowns take their closed forest from the height their ground is drawn at, on both sides of the tree line. */
    @Test void farCrownsAgreeWithTheirGroundAtTheTreeLine() throws Exception {
        // Bumps that the coarser tiles of far ground smooth away, on a slope that crosses the tree line at home.
        try (Forest at = new Forest(-45.42, 167.60, 1 + 900 * 0.0065, 6 + 900 * 0.0065, 2500, ClimateSource.ET, WorldCoverSource.TREE_COVER,
                (dx, dz) -> 1100 + 0.1 * dx + 25 * Math.sin(dx / 7.0) * Math.sin(dz / 6.0), EarthShorelineTest.biomes)) {
            EarthGenerator earth = at.generator(2, (cx, cz) -> 0);
            int under = 0, over = 0, apart = 0;
            int[] ground = new int[2];
            for (int dx = -300; dx < 300; dx += 8) for (int dz = -300; dz < 300; dz += 8) {
                int x = at.x + dx, z = at.z + dz;
                earth.farGround(3, x, z, ground);
                double warmest = earth.local(x, z, ground[0]).warmest();
                if (Math.abs(warmest - 6) > 0.25) continue;
                if (earth.local(x, z, earth.surfaceY(x, z)).warmest() < 6 != warmest < 6) apart++;
                boolean wooded = earth.surface(x, z, ground[0], Integer.MIN_VALUE, 0, 8, null).trees() > 0;
                assertEquals(warmest >= 6, wooded, "at " + warmest);
                assertEquals(wooded, earth.farCanopy(x, z, 8) > 0, "crowns at " + warmest);
                if (wooded) under++; else over++;
            }
            System.out.println("Far columns within a quarter degree of the tree line: " + under + " under it, " + over + " over it, " + apart + " on its other side near by");
            assertTrue(under > 100 && over > 100 && apart > 50, under + " " + over + " " + apart);
        }
    }
}
