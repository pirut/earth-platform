package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import java.util.EnumSet;
import java.util.Set;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

/** Regression tests for Earth-only {@code earth.forest=v1} vegetation, edge, height, species and season rules. */
class EarthForestRulesTest {
    @Test void seasonRegimesFollowRealClimatologiesDeterministically() {
        var everwet = new EarthGenerator.Local(ClimateZone.RAINFOREST, 26.0, 27.5, 2600.0, ClimateSource.AF);
        var monsoon = new EarthGenerator.Local(ClimateZone.TROPICAL_DRY, 25.5, 29.0, 1250.0, ClimateSource.AW);
        var med = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 16.5, 24.5, 580.0, ClimateSource.CSA);
        var seasonal = new EarthGenerator.Local(ClimateZone.CONTINENTAL, 8.5, 20.5, 950.0, ClimateSource.DFB);
        var siberia = new EarthGenerator.Local(ClimateZone.SUBARCTIC, -4.0, 14.0, 380.0, ClimateSource.DWD);
        var maritimeBoreal = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 1.5, 11.5, 1100.0, ClimateSource.DFC);
        var arid = new EarthGenerator.Local(ClimateZone.HOT_DESERT, 27.0, 35.0, 120.0, ClimateSource.BWH);

        assertEquals(EarthForestRules.SeasonRegime.EVERWET, EarthForestRules.seasonRegime(everwet));
        assertEquals(EarthForestRules.SeasonRegime.MONSOON_DRY_WINTER, EarthForestRules.seasonRegime(monsoon));
        assertEquals(EarthForestRules.SeasonRegime.DRY_SUMMER, EarthForestRules.seasonRegime(med));
        assertEquals(EarthForestRules.SeasonRegime.TEMPERATE_SEASONAL, EarthForestRules.seasonRegime(seasonal));
        assertEquals(EarthForestRules.SeasonRegime.BOREAL_CONTINENTAL, EarthForestRules.seasonRegime(siberia));
        assertEquals(EarthForestRules.SeasonRegime.BOREAL_MARITIME, EarthForestRules.seasonRegime(maritimeBoreal));
        assertEquals(EarthForestRules.SeasonRegime.ARID, EarthForestRules.seasonRegime(arid));

        // Pure climatology determinism: repeated evaluations never drift.
        for (int i = 0; i < 5; i++) {
            assertEquals(EarthForestRules.SeasonRegime.TEMPERATE_SEASONAL, EarthForestRules.seasonRegime(seasonal));
            assertEquals(EarthForestRules.moistureIndex(950.0, 8.5, 0.6), EarthForestRules.moistureIndex(950.0, 8.5, 0.6));
        }
    }

    @Test void openFieldsAndMeadowsArePreservedAndForestEdgesFeatherGradually() {
        assertTrue(EarthForestRules.isPreservedOpenField(WorldCoverSource.CROPLAND));
        assertTrue(EarthForestRules.isPreservedOpenField(WorldCoverSource.GRASSLAND));
        assertFalse(EarthForestRules.isPreservedOpenField(WorldCoverSource.TREE_COVER));

        assertTrue(EarthForestRules.isOpenCover(WorldCoverSource.CROPLAND));
        assertTrue(EarthForestRules.isOpenCover(WorldCoverSource.GRASSLAND));
        assertFalse(EarthForestRules.isOpenCover(WorldCoverSource.TREE_COVER));
        assertFalse(EarthForestRules.isOpenCover(WorldCoverSource.MANGROVES));

        assertEquals(0.0, EarthForestRules.edgeExposure(0, 0.5));
        double e1 = EarthForestRules.edgeExposure(1, 0.0);
        double e2 = EarthForestRules.edgeExposure(2, 0.0);
        double e3 = EarthForestRules.edgeExposure(3, 0.0);
        double e4 = EarthForestRules.edgeExposure(4, 0.0);
        assertTrue(e1 > 0.0 && e1 < e2 && e2 < e3 && e3 < e4 && e4 <= 1.0);

        var biomes = SurfacePacketFixtures.biomes();
        var modded = ModdedBiomes.resolve(biomes, false);
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        BlockState podzol = Blocks.PODZOL.defaultBlockState();

        var local = new EarthGenerator.Local(ClimateZone.CONTINENTAL, 10.0, 20.5, 950.0, ClimateSource.DFB);
        var base = new Surface(modded.woodland, grass, dirt, 85, 0, 2, 90, 130, false);

        Surface interior = EarthForestRules.modulateForestSurface(
                base, local, 0.15, 0.0, 0.5, 0, 0.1, modded, grass, dirt, podzol);
        Surface margin = EarthForestRules.modulateForestSurface(
                base, local, 0.15, 0.0, 0.5, 2, 0.1, modded, grass, dirt, podzol);
        Surface tip = EarthForestRules.modulateForestSurface(
                base, local, 0.15, 0.0, 0.5, 4, 0.1, modded, grass, dirt, podzol);

        assertTrue(interior.trees() > margin.trees() && margin.trees() > tip.trees() && tip.trees() >= 1);
        assertTrue(margin.grass() > interior.grass());
        assertTrue(margin.flowers() > interior.flowers());
        assertTrue(margin.birch() > interior.birch());
        assertTrue(margin.spruce() + margin.birch() <= 10);
    }

    @Test void moistureAndSlopeModulateDensityUnderstoryAndConiferShareSmoothly() {
        var biomes = SurfacePacketFixtures.biomes();
        var modded = ModdedBiomes.resolve(biomes, false);
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        BlockState podzol = Blocks.PODZOL.defaultBlockState();

        var wetCool = new EarthGenerator.Local(ClimateZone.OCEANIC, 8.0, 14.5, 1900.0, ClimateSource.CFB);
        var dryMed = new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 17.5, 25.0, 420.0, ClimateSource.CSA);
        var base = new Surface(modded.woodland, grass, dirt, 80, 2, 2, 100, 130, false);

        Surface flat = EarthForestRules.modulateForestSurface(
                base, wetCool, 0.2, 0.5, 0.7, 0, 0.2, modded, grass, dirt, podzol);
        Surface midSlope = EarthForestRules.modulateForestSurface(
                base, wetCool, 0.75, 0.5, 0.7, 0, 0.2, modded, grass, dirt, podzol);
        Surface steepSlope = EarthForestRules.modulateForestSurface(
                base, wetCool, 1.2, 0.5, 0.7, 0, 0.2, modded, grass, dirt, podzol);

        assertTrue(flat.trees() > midSlope.trees() && midSlope.trees() > steepSlope.trees());
        assertTrue(midSlope.spruce() > flat.spruce());
        assertTrue(midSlope.spruce() + midSlope.birch() <= 10);
        assertTrue(flat.ferns());
        assertEquals(podzol, flat.top());

        Surface drySurface = EarthForestRules.modulateForestSurface(
                new Surface(modded.mediterraneanForest, grass, dirt, 70, 1, 0, 140, 170, true),
                dryMed, 0.6, 0.4, 0.1, 0, 0.7, modded, grass, dirt, podzol);
        assertTrue(drySurface.trees() < 70);
        assertFalse(drySurface.ferns());
        assertEquals(grass, drySurface.top());
    }

    @Test void wetForestFloorsKeepLiveTreeSubstratesAndPreserveLegacyBaseGround() {
        var modded = ModdedBiomes.resolve(SurfacePacketFixtures.biomes(), false);
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState();
        BlockState dirt = Blocks.DIRT.defaultBlockState();
        BlockState podzol = Blocks.PODZOL.defaultBlockState();
        var climates = new EarthGenerator.Local[]{
                new EarthGenerator.Local(ClimateZone.OCEANIC, 8.0, 14.5, 1900.0, ClimateSource.CFB),
                new EarthGenerator.Local(ClimateZone.SUBARCTIC, 1.5, 11.5, 1100.0, ClimateSource.DFC),
                new EarthGenerator.Local(ClimateZone.MEDITERRANEAN, 17.5, 25.0, 420.0, ClimateSource.CSA)
        };
        for (var local : climates) {
            for (double patch : new double[]{-0.8, -0.4, 0.0, 0.4, 0.8}) {
                for (double steep : new double[]{0.2, 0.6, 0.9}) {
                    var base = new Surface(modded.woodland, grass, dirt, 80, 2, 2, 100, 130, false);
                    Surface forest = EarthForestRules.modulateForestSurface(
                            base, local, steep, patch, 0.7, 0, 0.2, modded, grass, dirt, podzol);
                    assertTrue(forest.trees() > 0);
                    assertTrue(forest.top().is(Blocks.GRASS_BLOCK) || forest.top().is(Blocks.PODZOL),
                            "forest floors must remain eligible for shared tree placement: " + local + " " + forest.top());
                }
            }
        }
        // These substrates already occur in legacy forest rules. This change must not rewrite them.
        for (var block : new net.minecraft.world.level.block.Block[]{Blocks.MOSS_BLOCK, Blocks.COARSE_DIRT, Blocks.MUD}) {
            var base = new Surface(modded.woodland, block.defaultBlockState(), dirt, 80, 2, 2, 100, 130, false);
            Surface forest = EarthForestRules.modulateForestSurface(
                    base, climates[0], 0.2, 0.8, 0.7, 0, 0.2, modded, grass, dirt, podzol);
            assertEquals(base.top(), forest.top());
        }
    }

    @Test void canopyHeightVariationPreservesZeroAndNoDataAndTapersWithSlopeTreelineAndEdge() {
        var temperate = new EarthGenerator.Local(ClimateZone.OCEANIC, 11.0, 17.0, 1400.0, ClimateSource.CFB);
        var treeline = new EarthGenerator.Local(ClimateZone.SUBARCTIC, 1.0, 9.5, 900.0, ClimateSource.DFC);
        var wetJungle = new EarthGenerator.Local(ClimateZone.RAINFOREST, 26.0, 27.5, 2900.0, ClimateSource.AF);

        assertEquals(-1.0, EarthForestRules.modulateCanopyHeight(-1.0, temperate, 0.5, 2, 0.3));
        assertEquals(0.0, EarthForestRules.modulateCanopyHeight(0.0, temperate, 0.0, 0, 0.8));

        double base = EarthForestRules.modulateCanopyHeight(22.0, temperate, 0.1, 0, 0.0);
        double steep = EarthForestRules.modulateCanopyHeight(22.0, temperate, 1.2, 0, 0.0);
        double edge = EarthForestRules.modulateCanopyHeight(22.0, temperate, 0.1, 3, 0.0);
        double cold = EarthForestRules.modulateCanopyHeight(22.0, treeline, 0.1, 0, 0.0);
        double emergent = EarthForestRules.modulateCanopyHeight(28.0, wetJungle, 0.0, 0, 0.9);
        double lowPocket = EarthForestRules.modulateCanopyHeight(22.0, temperate, 0.1, 0, -0.9);

        assertTrue(steep < base && steep >= 4.0);
        assertTrue(edge < base && edge >= 4.0);
        assertTrue(cold < base && cold >= 4.0);
        assertTrue(emergent > 28.0);
        assertTrue(lowPocket < base && lowPocket >= 4.0);
    }

    @Test void regionalSpeciesV1RespectsClimateMoistureSlopeEdgeAndPalmSafety() {
        var biomes = SurfacePacketFixtures.biomes();
        var jungle = biomes.getHolderOrThrow(Biomes.JUNGLE);
        var forest = biomes.getHolderOrThrow(Biomes.FOREST);
        var birchForest = biomes.getHolderOrThrow(Biomes.BIRCH_FOREST);
        var savanna = biomes.getHolderOrThrow(Biomes.SAVANNA);
        var beach = biomes.getHolderOrThrow(Biomes.BEACH);
        var swamp = biomes.getHolderOrThrow(Biomes.SWAMP);

        // Cold coast and unknown climate never grow palms.
        for (int c = 0; c < 100; c++) {
            assertNotEquals(RegionalTrees.Species.PALM, EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.SUBPOLAR_OCEANIC, 3.0, 10.0, 1100.0, ClimateSource.CFC,
                    Ecoregions.NONE, Ecoregions.NO_REALM, true, true, true, 0.1, 1, beach, Tree.JUNGLE, c));
            assertNull(EarthForestRules.chooseRegionalTreeV1(
                    null, Double.NaN, Double.NaN, Double.NaN, ClimateSource.NO_DATA,
                    Ecoregions.NONE, Ecoregions.NO_REALM, true, true, true, 0.0, 0, beach, Tree.JUNGLE, c));
        }

        // Vanilla specialties stay null.
        assertNull(EarthForestRules.chooseRegionalTreeV1(
                ClimateZone.SUBTROPICAL, 19.0, 27.0, 1400.0, ClimateSource.CFA,
                Ecoregions.FLOODED_GRASSLAND, Ecoregions.NEARCTIC, false, false, true, 0.0, 0, swamp, Tree.OAK, 10));
        assertNull(EarthForestRules.chooseRegionalTreeV1(
                ClimateZone.CONTINENTAL, 11.0, 22.0, 1200.0, ClimateSource.CWA,
                Ecoregions.TEMPERATE_BROADLEAF, Ecoregions.PALEARCTIC, false, false, false, 0.1, 0,
                biomes.getHolderOrThrow(Biomes.CHERRY_GROVE), Tree.CHERRY, 10));

        // Seasonal dry tropics introduce FLAT_ACACIA & BROADLEAF_OAK alongside reduced RAINFOREST_CANOPY.
        Set<RegionalTrees.Species> seasonalDry = EnumSet.noneOf(RegionalTrees.Species.class);
        int dryCanopyCount = 0;
        int wetCanopyCount = 0;
        for (int c = 0; c < 100; c++) {
            var dry = EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.TROPICAL_DRY, 25.0, 29.0, 1150.0, ClimateSource.AW,
                    Ecoregions.TROPICAL_DRY, Ecoregions.NEOTROPIC, false, false, true, 0.1, 0, jungle, Tree.JUNGLE, c);
            if (dry != null) seasonalDry.add(dry);
            if (dry == RegionalTrees.Species.RAINFOREST_CANOPY) dryCanopyCount++;

            var wet = EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.RAINFOREST, 26.0, 27.5, 2500.0, ClimateSource.AF,
                    Ecoregions.TROPICAL_MOIST, Ecoregions.NEOTROPIC, false, false, true, 0.1, 0, jungle, Tree.JUNGLE, c);
            if (wet == RegionalTrees.Species.RAINFOREST_CANOPY) wetCanopyCount++;
        }
        assertTrue(seasonalDry.contains(RegionalTrees.Species.FLAT_ACACIA));
        assertTrue(seasonalDry.contains(RegionalTrees.Species.BROADLEAF_OAK));
        assertTrue(wetCanopyCount > dryCanopyCount);

        // Wetter wooded savanna mixes BROADLEAF_OAK; cold treeline reduces TALL_BIRCH.
        int wetSavannaOaks = 0;
        int coldTallBirch = 0;
        int mildTallBirch = 0;
        for (int c = 0; c < 100; c++) {
            var sav = EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.HOT_STEPPE, 24.0, 28.0, 1250.0, ClimateSource.AW,
                    Ecoregions.TROPICAL_GRASSLAND, Ecoregions.AFROTROPIC, false, false, false, 0.1, 0, savanna, Tree.ACACIA, c);
            if (sav == RegionalTrees.Species.BROADLEAF_OAK) wetSavannaOaks++;

            var coldB = EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.SUBARCTIC, 2.0, 10.5, 700.0, ClimateSource.DFC,
                    Ecoregions.BOREAL, Ecoregions.PALEARCTIC, false, false, false, 0.2, 0, birchForest, Tree.BIRCH, c);
            if (coldB == RegionalTrees.Species.TALL_BIRCH) coldTallBirch++;

            var mildB = EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.CONTINENTAL, 8.0, 18.0, 800.0, ClimateSource.DFB,
                    Ecoregions.TEMPERATE_BROADLEAF, Ecoregions.PALEARCTIC, false, false, false, 0.2, 0, birchForest, Tree.BIRCH, c);
            if (mildB == RegionalTrees.Species.TALL_BIRCH) mildTallBirch++;
        }
        assertTrue(wetSavannaOaks > 0);
        assertTrue(coldTallBirch < mildTallBirch);

        // Sunlit forest edge increases spreading BROADLEAF_OAK share over interior.
        int edgeOaks = 0;
        int interiorOaks = 0;
        for (int c = 0; c < 100; c++) {
            if (EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.CONTINENTAL, 10.0, 20.0, 900.0, ClimateSource.DFB,
                    Ecoregions.TEMPERATE_BROADLEAF, Ecoregions.NEARCTIC, false, false, false, 0.1, 3, forest, Tree.OAK, c)
                    == RegionalTrees.Species.BROADLEAF_OAK) edgeOaks++;
            if (EarthForestRules.chooseRegionalTreeV1(
                    ClimateZone.CONTINENTAL, 10.0, 20.0, 900.0, ClimateSource.DFB,
                    Ecoregions.TEMPERATE_BROADLEAF, Ecoregions.NEARCTIC, false, false, false, 0.1, 0, forest, Tree.OAK, c)
                    == RegionalTrees.Species.BROADLEAF_OAK) interiorOaks++;
        }
        assertTrue(edgeOaks > interiorOaks);
    }
}
