package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Earth-only forest rules for {@code earth.forest=v1}: regional species and canopy height variation,
 * moisture and slope modulation, natural sunlit forest edges that preserve open fields and meadows,
 * and deterministic season-aware vegetation regimes derived solely from real climate and land-cover
 * climatologies (CHELSA V2.1, CGLS forest types, RESOLVE ecoregions) with zero wall-clock or runtime
 * date nondeterminism.
 */
final class EarthForestRules {
    private EarthForestRules() {}

    /**
     * Stable climatological seasonality regimes inferred strictly from CHELSA V2.1 Köppen-Geiger
     * classes, annual mean temperature, warmest-quarter temperature, and annual precipitation.
     */
    enum SeasonRegime {
        EVERWET,
        DRY_SUMMER,
        MONSOON_DRY_WINTER,
        TEMPERATE_SEASONAL,
        BOREAL_CONTINENTAL,
        BOREAL_MARITIME,
        ARID
    }

    /** Estimated coldest-quarter mean temperature (°C) from annual mean and warmest quarter. */
    static double coldestQuarter(EarthGenerator.Local local) {
        return 2.0 * local.temperature() - local.warmest();
    }

    /** Annual thermal amplitude (°C) between warmest quarter and annual mean. */
    static double thermalSeasonality(EarthGenerator.Local local) {
        return Math.max(0.0, local.warmest() - local.temperature());
    }

    /** Whether a Köppen-Geiger class has a distinct dry summer (Mediterranean / dry-summer continental). */
    static boolean isDrySummer(int koppen) {
        return switch (koppen) {
            case ClimateSource.CSA, ClimateSource.CSB, ClimateSource.CSC,
                 ClimateSource.DSA, ClimateSource.DSB, ClimateSource.DSC, ClimateSource.DSD -> true;
            default -> false;
        };
    }

    /** Whether a Köppen-Geiger class has a distinct dry winter (monsoon / savanna / dry-winter temperate or boreal). */
    static boolean isDryWinter(int koppen) {
        return switch (koppen) {
            case ClimateSource.AW, ClimateSource.AS,
                 ClimateSource.CWA, ClimateSource.CWB, ClimateSource.CWC,
                 ClimateSource.DWA, ClimateSource.DWB, ClimateSource.DWC, ClimateSource.DWD -> true;
            default -> false;
        };
    }

    /**
     * Normalized moisture availability index in {@code [0, 1]} from annual precipitation (mm),
     * mean temperature (°C), and optional soil organic carbon ({@code [0, 1]}, or {@code < 0} when unavailable),
     * using a De Martonne-style aridity ratio.
     */
    static double moistureIndex(double rain, double temperature, double soilCarbon) {
        double safeRain = Double.isFinite(rain) ? Math.max(0.0, rain) : 800.0;
        double safeTemp = Double.isFinite(temperature) ? Math.max(0.0, temperature) : 10.0;
        double aridity = safeRain / (safeTemp + 10.0);
        double base = Mth.clamp((aridity - 10.0) / 55.0, 0.0, 1.0);
        if (soilCarbon >= 0.0 && Double.isFinite(soilCarbon)) {
            base = Mth.clamp(base + (Mth.clamp(soilCarbon, 0.0, 1.0) - 0.5) * 0.12, 0.0, 1.0);
        }
        return base;
    }

    /** Deterministic seasonality regime from real climatology data alone. */
    static SeasonRegime seasonRegime(EarthGenerator.Local local) {
        ClimateZone zone = local.zone();
        if (zone == ClimateZone.HOT_DESERT || zone == ClimateZone.COLD_DESERT
                || zone == ClimateZone.HOT_STEPPE || zone == ClimateZone.COLD_STEPPE) {
            return SeasonRegime.ARID;
        }
        int koppen = local.koppen();
        double swing = thermalSeasonality(local);
        double coldest = coldestQuarter(local);
        if (zone == ClimateZone.SUBARCTIC || zone == ClimateZone.SUBPOLAR_OCEANIC
                || zone == ClimateZone.TUNDRA || zone == ClimateZone.ICE) {
            return coldest <= -14.0 && swing >= 15.0 ? SeasonRegime.BOREAL_CONTINENTAL : SeasonRegime.BOREAL_MARITIME;
        }
        if (zone == ClimateZone.MEDITERRANEAN || isDrySummer(koppen)) {
            return SeasonRegime.DRY_SUMMER;
        }
        if (zone == ClimateZone.TROPICAL_DRY
                || (zone == ClimateZone.RAINFOREST && (isDryWinter(koppen) || (koppen == ClimateSource.AM && local.rain() < 1800.0)))
                || (zone == ClimateZone.SUBTROPICAL && isDryWinter(koppen) && local.temperature() >= 18.0)) {
            return SeasonRegime.MONSOON_DRY_WINTER;
        }
        if ((zone == ClimateZone.CONTINENTAL || zone == ClimateZone.OCEANIC || zone == ClimateZone.SUBTROPICAL)
                && swing >= 9.0 && coldest <= 4.0 && local.warmest() >= 14.0) {
            return SeasonRegime.TEMPERATE_SEASONAL;
        }
        return SeasonRegime.EVERWET;
    }

    /** Whether a WorldCover class is open land that forms a sunlit margin beside {@code TREE_COVER}. */
    static boolean isOpenCover(int code) {
        return code == WorldCoverSource.GRASSLAND
                || code == WorldCoverSource.CROPLAND
                || code == WorldCoverSource.SHRUBLAND
                || code == WorldCoverSource.BARE
                || code == WorldCoverSource.MOSS_AND_LICHEN
                || code == WorldCoverSource.SNOW_AND_ICE;
    }

    /** Whether a WorldCover class is an open field or meadow that forest rules must keep open. */
    static boolean isPreservedOpenField(int code) {
        return code == WorldCoverSource.CROPLAND || code == WorldCoverSource.GRASSLAND;
    }

    /**
     * Smooth sunlit forest-edge exposure in {@code [0, 1]} from the count of open cardinal neighbors
     * ({@code 0..4}) and ragged local patch noise ({@code -1..1}). Forest interiors ({@code openNeighbors == 0})
     * always return {@code 0}.
     */
    static double edgeExposure(int openNeighbors, double patch) {
        if (openNeighbors <= 0) return 0.0;
        double clamped = Math.min(4, openNeighbors) * 0.25;
        return Mth.clamp(clamped + Mth.clamp(patch, -1.0, 1.0) * 0.10, 0.12, 1.0);
    }

    /** Smooth slope density multiplier in {@code [0.45, 1.0]} for forested terrain. */
    static double slopeDensityFactor(double steep) {
        if (steep <= 0.45) return 1.0;
        double t = Mth.clamp((steep - 0.45) / 0.90, 0.0, 1.0);
        return 1.0 - 0.55 * t;
    }

    /**
     * Modulates a {@code TREE_COVER} surface with smooth moisture/slope response, natural forest-edge
     * feathering (without encroaching on fields or meadows), and stable climatological seasonality rules.
     */
    static Surface modulateForestSurface(
            Surface base,
            EarthGenerator.Local local,
            double steep,
            double patch,
            double soilCarbon,
            int openNeighbors,
            double evergreenBroadleaf,
            ModdedBiomes modded,
            BlockState grass,
            BlockState dirt,
            BlockState podzol) {
        double moisture = moistureIndex(local.rain(), local.temperature(), soilCarbon);
        double edge = edgeExposure(openNeighbors, patch);
        SeasonRegime regime = seasonRegime(local);

        double densityScale = slopeDensityFactor(steep) * (0.78 + 0.34 * moisture);
        if (edge > 0.0) {
            densityScale *= 1.0 - 0.62 * edge;
        }

        Holder<Biome> biome = base.biome();
        BlockState top = base.top();
        BlockState under = base.under();
        int spruce = base.spruce();
        int birch = base.birch();
        int grassChance = base.grass();
        int flowerChance = base.flowers();
        boolean ferns = base.ferns();
        Tree broadleaf = base.broadleaf();

        // New forest floors stay on grass or podzol: shared tree placement rejects
        // moss and coarse dirt. Existing base substrates retain their legacy behavior.
        // Seasonal climatology adjustments (never wall-clock dependent).
        boolean deciduousBroadleaf = evergreenBroadleaf < 0.0 || evergreenBroadleaf < 0.55;
        switch (regime) {
            case TEMPERATE_SEASONAL -> {
                if (deciduousBroadleaf && spruce <= 3 && broadleaf == Tree.OAK) {
                    if (local.warmest() < 22.0 && coldestQuarter(local) < 0.0 && biome == modded.woodland) {
                        biome = patch > 0.15 ? modded.mapleWoods : modded.seasonalForest;
                    }
                    if (birch < 4 && spruce + birch < 10) {
                        birch = Math.min(10 - spruce, birch + 1);
                    }
                    if (edge == 0.0 && top == grass && patch > 0.38 && steep < 0.8) {
                        top = podzol;
                    }
                }
            }
            case DRY_SUMMER -> {
                if (local.warmest() >= 21.0) {
                    densityScale *= 0.88;
                    if (moisture < 0.45) ferns = false;
                }
            }
            case MONSOON_DRY_WINTER -> {
                if (deciduousBroadleaf && local.rain() < 1600.0) {
                    densityScale *= 0.82;
                    grassChance = Math.min(500, grassChance + 60);
                    if (local.rain() < 1300.0) ferns = false;
                }
            }
            case BOREAL_CONTINENTAL -> {
                if (local.rain() < 550.0) {
                    densityScale *= 0.82;
                    grassChance = Math.min(420, grassChance + 40);
                    if (top == podzol && patch < 0.55) top = grass;
                }
            }
            case BOREAL_MARITIME -> {
                if (moisture > 0.72 && local.temperature() < 12.0) {
                    ferns = true;
                    if (top == grass && steep < 0.7) {
                        if (patch > 0.32) top = podzol;
                        else if (patch < -0.35) top = podzol;
                    }
                }
            }
            case EVERWET -> {
                if (moisture > 0.75 && local.temperature() < 16.0) {
                    ferns = true;
                    if (top == grass && steep < 0.65 && patch > 0.42) top = podzol;
                }
            }
            case ARID -> {
                densityScale *= 0.80;
                ferns = false;
            }
        }

        // Steep-slope duff and conifer preference on cool/temperate mountain flanks.
        if (steep > 0.65 && local.temperature() < 15.0 && broadleaf == Tree.OAK && spruce < 9) {
            int shift = Math.min(2, 10 - spruce);
            spruce += shift;
            if (spruce + birch > 10) birch = Math.max(0, 10 - spruce);
        }
        if (steep > 0.8) {
            top = patch > 0.35 ? podzol : grass;
            under = dirt;
            grassChance = grassChance * 2 / 3;
            flowerChance = flowerChance * 2 / 3;
        }

        // Sunlit forest-edge ecotone: richer meadow grass/flowers and temperate birch pioneers.
        if (edge > 0.0) {
            int bonusGrass = (int) Math.round(90.0 * edge);
            int bonusFlowers = (int) Math.round(120.0 * edge);
            grassChance = Math.min(520, grassChance + bonusGrass);
            flowerChance = Math.min(560, Math.max(grassChance, flowerChance + bonusFlowers));
            if (local.temperature() >= -2.0 && local.temperature() <= 16.0 && spruce + birch < 10) {
                int pioneer = edge >= 0.5 ? 2 : 1;
                birch = Math.min(10 - spruce, birch + pioneer);
            }
        }

        int trees = base.trees() <= 0 ? 0 : Mth.clamp((int) Math.round(base.trees() * densityScale), 1, 95);
        return new Surface(biome, top, under, trees, spruce, birch, grassChance, flowerChance, ferns, broadleaf, base.scrub());
    }

    /**
     * Modulates measured stand canopy height (metres) for natural skyline variation, steep-slope
     * stunting, treeline thermal tapering, moisture stress/emergence, and gradual edge step-down.
     * Preserves {@code < 0} (no-data) and {@code 0} (explicitly treeless) unchanged.
     */
    static double modulateCanopyHeight(
            double standMetres,
            @Nullable EarthGenerator.Local local,
            double steep,
            int openNeighbors,
            double variationNoise) {
        if (standMetres < 0.0) return -1.0;
        if (standMetres == 0.0) return 0.0;

        double clampedNoise = Mth.clamp(variationNoise, -1.0, 1.0);
        double scale = 1.0 + 0.16 * clampedNoise;

        // Steep mountain flanks stunt canopy height.
        if (steep > 0.45) {
            double steepT = Mth.clamp((steep - 0.45) / 0.90, 0.0, 1.0);
            scale *= 1.0 - 0.38 * steepT;
        }

        // Thermal treeline taper and moisture emergence/stress from CHELSA climate.
        if (local != null) {
            if (local.warmest() < 13.0) {
                double treeT = Mth.clamp((13.0 - local.warmest()) / 4.0, 0.0, 1.0);
                scale *= 1.0 - 0.52 * treeT;
            }
            double moisture = moistureIndex(local.rain(), local.temperature(), -1.0);
            if (moisture < 0.30) {
                scale *= 0.85 + 0.50 * moisture;
            } else if (moisture > 0.80 && clampedNoise > 0.35) {
                scale *= 1.0 + 0.14 * ((clampedNoise - 0.35) / 0.65);
            }
        }

        // Gradual step-down at sunlit forest edges so crowns feather into fields and meadows.
        if (openNeighbors > 0) {
            double edgeFrac = Math.min(4, openNeighbors) * 0.25;
            scale *= 1.0 - 0.32 * edgeFrac;
        }

        double floor = Math.min(4.0, standMetres);
        double ceiling = Math.max(standMetres * 1.18, floor);
        return Mth.clamp(standMetres * scale, floor, ceiling);
    }

    /**
     * Regional custom tree species selector for {@code earth.forest=v1}, extending baseline rules with
     * moisture, slope, thermal treeline, seasonality, and forest-edge context while preserving all
     * cold-coast palm guards and vanilla specialty trees.
     */
    @Nullable static RegionalTrees.Species chooseRegionalTreeV1(
            @Nullable ClimateZone zone,
            double temperature,
            double warmest,
            double rain,
            int koppen,
            int ecoBiome,
            int realm,
            boolean coastal,
            boolean sandy,
            boolean lowland,
            double steep,
            int openNeighbors,
            Holder<Biome> biome,
            Tree kind,
            int chance) {
        if (kind == Tree.MANGROVE || kind == Tree.CHERRY || kind == Tree.AZALEA) return null;
        if (ModdedBiomes.isWetland(biome)) return null;

        RegionalTrees.Species picked = pickRegionalTreeV1(
                zone, temperature, warmest, rain, koppen, ecoBiome, realm,
                coastal, sandy, lowland, steep, openNeighbors, biome, kind, chance);
        return picked == RegionalTrees.Species.PALM && !EarthGenerator.palmClimate(zone, temperature) ? null : picked;
    }

    @Nullable private static RegionalTrees.Species pickRegionalTreeV1(
            @Nullable ClimateZone zone,
            double temperature,
            double warmest,
            double rain,
            int koppen,
            int ecoBiome,
            int realm,
            boolean coastal,
            boolean sandy,
            boolean lowland,
            double steep,
            int openNeighbors,
            Holder<Biome> biome,
            Tree kind,
            int chance) {
        if (sandy || zone == ClimateZone.HOT_DESERT) {
            return EarthGenerator.chooseRegionalTree(zone, temperature, ecoBiome, realm, coastal, sandy, lowland, biome, kind, chance);
        }

        boolean drySummer = zone == ClimateZone.MEDITERRANEAN || ecoBiome == Ecoregions.MEDITERRANEAN || isDrySummer(koppen);
        boolean finiteRain = Double.isFinite(rain);
        boolean finiteWarmest = Double.isFinite(warmest);

        if (kind == Tree.JUNGLE) {
            boolean seasonalDry = zone == ClimateZone.TROPICAL_DRY
                    || (finiteRain && rain < 1400.0 && (isDryWinter(koppen) || ecoBiome == Ecoregions.TROPICAL_DRY));
            if (seasonalDry) {
                if (chance < 22) return RegionalTrees.Species.RAINFOREST_CANOPY;
                if (lowland && chance < 38) return RegionalTrees.Species.PALM;
                if (chance < 58) return RegionalTrees.Species.FLAT_ACACIA;
                return chance < 78 ? RegionalTrees.Species.BROADLEAF_OAK : null;
            }
            if (zone == ClimateZone.RAINFOREST && finiteRain && rain >= 2000.0 && biome.is(Biomes.JUNGLE)) {
                if (chance < 62) return RegionalTrees.Species.RAINFOREST_CANOPY;
                if (lowland && chance < 72) return RegionalTrees.Species.PALM;
                return null;
            }
        }

        if (drySummer && (Double.isNaN(temperature) || temperature >= 9.0)) {
            boolean aridMed = finiteRain && rain < 650.0;
            boolean moistMed = finiteRain && rain >= 800.0;
            if (kind == Tree.SPRUCE) {
                int stoneCutoff = aridMed ? 62 : moistMed ? 45 : 55;
                int cypressCutoff = aridMed ? 88 : moistMed ? 72 : 80;
                if (chance < stoneCutoff) return RegionalTrees.Species.STONE_PINE;
                return chance < cypressCutoff ? RegionalTrees.Species.CYPRESS : null;
            }
            if (kind == Tree.OAK || kind == Tree.DARK_OAK) {
                if (aridMed) {
                    if (chance < 36) return RegionalTrees.Species.CYPRESS;
                    if (chance < 66) return RegionalTrees.Species.STONE_PINE;
                    return chance < 84 ? RegionalTrees.Species.BROADLEAF_OAK : null;
                }
                if (moistMed) {
                    if (chance < 22) return RegionalTrees.Species.CYPRESS;
                    if (chance < 38) return RegionalTrees.Species.STONE_PINE;
                    return chance < 82 ? RegionalTrees.Species.BROADLEAF_OAK : null;
                }
            }
        }

        boolean savannaCountry = kind == Tree.ACACIA
                || zone == ClimateZone.HOT_STEPPE
                || (ecoBiome == Ecoregions.TROPICAL_GRASSLAND && kind == Tree.OAK);
        if (savannaCountry && kind != Tree.SPRUCE && kind != Tree.BIRCH) {
            boolean baobabRealm = realm == Ecoregions.AFROTROPIC || realm == Ecoregions.AUSTRALASIA
                    || (realm == Ecoregions.NO_REALM && biome.is(Biomes.SAVANNA));
            if (finiteRain && rain >= 1100.0) {
                if (baobabRealm && chance < 6) return RegionalTrees.Species.BAOBAB;
                if (chance < 48) return RegionalTrees.Species.FLAT_ACACIA;
                return chance < 78 ? RegionalTrees.Species.BROADLEAF_OAK : null;
            }
            if (baobabRealm && chance < 12) return RegionalTrees.Species.BAOBAB;
            return chance < 80 ? RegionalTrees.Species.FLAT_ACACIA : null;
        }

        if (kind == Tree.SPRUCE || kind == Tree.SEQUOIA) {
            boolean steepSlope = steep > 0.65;
            boolean continentalBoreal = Double.isFinite(temperature) && finiteWarmest
                    && (2.0 * temperature - warmest) <= -14.0 && (warmest - temperature) >= 15.0;
            if (steepSlope || continentalBoreal) {
                return chance < 78 ? RegionalTrees.Species.BOREAL_PINE : null;
            }
        }

        if (kind == Tree.BIRCH && finiteWarmest && warmest < 11.5) {
            // Cold subalpine / subpolar treeline birches stay mostly low and twisted rather than tall.
            return chance < 25 ? RegionalTrees.Species.TALL_BIRCH : null;
        }

        if (kind == Tree.OAK && openNeighbors >= 2) {
            // Sunlit forest margins develop broader spreading oak crowns.
            return chance < 72 ? RegionalTrees.Species.BROADLEAF_OAK : null;
        }

        return EarthGenerator.chooseRegionalTree(zone, temperature, ecoBiome, realm, coastal, sandy, lowland, biome, kind, chance);
    }
}
