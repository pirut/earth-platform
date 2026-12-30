package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import io.earthplatform.minecraft.cubic.gen.Undergrowth;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The right trees for the place, in worlds pinned to {@code earth.forest=v2}: eucalypts in Australia, southern beech and
 * podocarps in New Zealand, southern Chile and Patagonia, short wide crowns in Africa's miombo and dwarf pine over the tree
 * line of Europe's mountains, by RESOLVE ecoregion number.
 *
 * <p>Far terrain knows a tree only by its kind, so a kind only ever chooses species with its own leaves. Where a kind used
 * to grow species with other leaves, {@link #mixed} gives those trees the kind their leaves have, column by column.
 *
 * <p>Pure rules: the same column gives the same answer whoever asks.
 */
final class EarthRegionalWoods {
    private EarthRegionalWoods() {}

    enum Country {
        /** Everywhere the climate and the forest type map choose. */
        NONE,
        /** Tall wet eucalypt forest over ferns: the Australian east and south-west, Victoria and Tasmania. */
        WET_GUM,
        /** Gondwana rainforest: the wettest of the east coast, and Tasmania's west. */
        GONDWANA,
        /** Snow gums of the Australian Alps and Tasmania's highlands. */
        SNOW_GUM,
        /** Dry eucalypt and wattle woodland. */
        DRY_GUM,
        /** The same where many-stemmed mallee is the usual gum. */
        MALLEE,
        /** Eucalypts and wattles over tall grass in the monsoon north. */
        GUM_SAVANNA,
        /** New Zealand's southern beech and podocarp forest. */
        NEW_ZEALAND,
        /** Valdivian rainforest: evergreen southern beech with a few conifers. */
        VALDIVIA,
        /** Lenga and coihue, southern beeches of Patagonia. */
        PATAGONIA,
        /** Africa's miombo woodland. */
        MIOMBO;

        boolean gum() { return this == WET_GUM || this == SNOW_GUM || this == DRY_GUM || this == MALLEE || this == GUM_SAVANNA; }
        /** Whether its broadleaf trees are southern beeches. */
        boolean beech() { return this == NEW_ZEALAND || this == VALDIVIA || this == PATAGONIA; }
        /** Whether the woods are this class's own rather than the climate's. */
        boolean ownWoods() { return this != NONE && this != MIOMBO; }
    }

    /** Rain in a year, in mm, from which the eastern forests are Gondwana rainforest: Dorrigo has 1,917, Barrington 1,227. */
    static final double GONDWANA_RAIN = 1500;
    /** The one ecoregion whose rain parts Gondwana rainforest, as at Dorrigo, from the wet gums round it. */
    static final int RAIN_PARTED = 168;
    /** Height, in metres, a stand must aim for before a eucalypt fits it better than a mallee; the shortest is 14 blocks. */
    static final int GUM_STAND = 11;
    /** Height, in metres, under which the stands of snow gum country are snow gum; taller ones on warmer slopes are alpine ash. */
    static final int ASH_STAND = 18;
    /** Mean of the warmest quarter, in °C, from which alpine ash grows. */
    static final double ASH_WARMEST = 14;
    /** Fiordland, whose conifers on the forest type map are podocarps and not plantations. */
    static final int FIORDLAND = 169;
    /** Height, in metres, of evergreen rainforest that the land cover maps as trees and the canopy map reads as bare. */
    static final int RAINFOREST_STAND = 18;
    /** The two ecoregions where Australia's boab grows: the Kimberley and the Victoria Plains. */
    private static final int KIMBERLEY = 186, VICTORIA_PLAINS = 189;
    /** The Great Western Woodlands: tall salmon gum and gimlet, with mallee where they stand low. */
    private static final int COOLGARDIE = 197;
    /** Dry steppe with southern beech along its western edge: its bare soil is meant, at any height. */
    static final int PATAGONIAN_STEPPE = 578;

    static Country country(int ecoregion, double rain) {
        return switch (ecoregion) {
            case RAIN_PARTED -> rain >= GONDWANA_RAIN ? Country.GONDWANA : Country.WET_GUM;
            case 176, 178, 202 -> Country.WET_GUM;
            case 179 -> Country.GONDWANA;
            case 177, 193 -> Country.SNOW_GUM;
            case 182, 185, 192, COOLGARDIE, 200, 204, 205, 206 -> Country.DRY_GUM;
            case 198, 199, 201, 203 -> Country.MALLEE;
            case 181, 183, 184, KIMBERLEY, VICTORIA_PLAINS -> Country.GUM_SAVANNA;
            case 169, 170, 171, 172, 173, 174, 175, 180, 190, 194 -> Country.NEW_ZEALAND;
            case 563 -> Country.VALDIVIA;
            case 561, PATAGONIAN_STEPPE -> Country.PATAGONIA;
            case 36, 39, 42 -> Country.MIOMBO;
            default -> Country.NONE;
        };
    }

    /**
     * Whether ground mapped as trees is closed forest whatever the canopy map reads: New Zealand's beech and podocarp rainforest
     * has no natural meadows that the land cover calls trees, up to the tree line and in no climate zone under it.
     */
    static boolean closed(int ecoregion, EarthGenerator.Local local) { return country(ecoregion, 0) == Country.NEW_ZEALAND && !EarthForestV2.aboveTreeLine(local); }

    /** Whether dwarf mountain pine really grows over an ecoregion's tree line: the Alps, Carpathians, Dinarides, Rila and Pirin. */
    static boolean dwarfPines(int ecoregion) { return ecoregion == 689 || ecoregion == 692 || ecoregion == 660 || ecoregion == 678; }

    /**
     * A country's forest, or null where the climate chooses.
     *
     * @param patch the column's patch noise, about -1 to 1
     * @param pick  an even roll of the column's own, 0 to 99
     * @param far   whether the voxel is so wide that forests show as crowns, which only stand on grass
     */
    @Nullable static Surface forest(Country country, EarthGenerator.Local local, double patch, int pick, boolean far, ModdedBiomes modded,
                                    Holder<Biome> savanna, Holder<Biome> plains, BlockState grass, BlockState dirt, BlockState podzol, BlockState moss) {
        double rain = local.rain();
        return switch (country) {
            case WET_GUM -> new Surface(modded.woodland, grass, dirt, (int) Math.round(Mth.clampedLerp(60, 75, (rain - 700) / 500)), 0, pick < 50 ? 9 : 8, 200, 215, true, Tree.OAK);
            case GONDWANA -> {
                BlockState top = patch > 0.45 && !far ? moss : patch < -0.45 ? podzol : grass;
                // Coachwood and booyong in the warm north, myrtle beech in the cool south, whose crowns are small and dark.
                // From above, jungle's wide crowns hide the smaller ones between them, so far crowns are nearly all jungle's.
                boolean warm = local.temperature() >= 12;
                boolean jungle = pick < (far ? warm ? 95 : 78 : warm ? 50 : 20);
                yield new Surface(modded.woodland, top, dirt, jungle ? 45 : 80, 0, 0, 260, 265, true, jungle ? Tree.JUNGLE : Tree.DARK_OAK);
            }
            case SNOW_GUM -> new Surface(modded.woodland, grass, dirt, 50, 0, 10, 280, 310, false, Tree.OAK);
            case DRY_GUM, MALLEE -> new Surface(gumBiome(country, rain, modded, savanna, plains), grass, dirt, (int) Math.round(Mth.clampedLerp(29, 44, (rain - 300) / 400)), 0, GUMS, 260, 270, false, Tree.ACACIA);
            case GUM_SAVANNA -> new Surface(gumBiome(country, rain, modded, savanna, plains), grass, dirt, 28, 0, GUMS, 400, 410, false, Tree.ACACIA);
            // Moss in patches, as in Gondwana's: under these trees it is never dry.
            case NEW_ZEALAND -> new Surface(modded.woodland, patch > 0.4 && !far ? moss : grass, dirt, 80, 3, 0, 320, 325, true, Tree.DARK_OAK);
            case VALDIVIA -> new Surface(modded.woodland, patch > 0.4 && !far ? moss : grass, dirt, 82, 1, 0, 300, 305, true, Tree.DARK_OAK);
            case PATAGONIA -> new Surface(modded.woodland, grass, dirt, 78, 0, 0, 140, 160, false, pick < 50 ? Tree.DARK_OAK : Tree.OAK);
            case NONE, MIOMBO -> null;
        };
    }

    /** Rain in a year, in mm, from which gum country is no longer semi-arid, and it must be able to rain there. */
    private static final double RAINY = 500;

    /**
     * The biome of open gum country, or null for any other: vanilla's savanna never sees rain, so the monsoon north and the
     * wetter woodland are plains, the closest grass colour with rain, unless a biome mod has a savanna of its own.
     */
    @Nullable static Holder<Biome> gumBiome(Country country, double rain, ModdedBiomes modded, Holder<Biome> savanna, Holder<Biome> plains) {
        if (country != Country.GUM_SAVANNA && country != Country.DRY_GUM && country != Country.MALLEE) return null;
        if (country != Country.GUM_SAVANNA && rain < RAINY) return modded.dryland;
        return modded.lushSavanna != savanna ? modded.lushSavanna : plains;
    }

    /** Whether a country is green the year round, where the odd bare or brown column among the grass reads as a rash. */
    static boolean evergreenGround(Country country) {
        return switch (country) {
            case WET_GUM, GONDWANA, SNOW_GUM, NEW_ZEALAND, VALDIVIA, PATAGONIA -> true;
            default -> false;
        };
    }

    /** A pine plantation of the forest type map without the odd birch and oak the climate's woods have. */
    static Surface plantation(Surface s) {
        return new Surface(s.biome(), s.top(), s.under(), s.trees(), 10, 0, s.grass(), s.flowers(), s.ferns(), s.broadleaf(), s.scrub());
    }

    /**
     * How much dwarf pine open ground over the last trees carries, 0 to 1: most just over them, none two or three hundred
     * metres up, less on gentle grazed meadow and least among scree. The land cover and canopy maps hardly know the mats.
     *
     * @param steep rise per block; over 1 it is a rock face
     */
    static double dwarfPineStrength(int code, double metres, EarthGenerator.Local local, double steep) {
        double ground = switch (code) {
            case WorldCoverSource.SHRUBLAND -> 1;
            case WorldCoverSource.TREE_COVER, WorldCoverSource.GRASSLAND, WorldCoverSource.MOSS_AND_LICHEN -> steep < 0.2 ? 0.6 : 0.85;
            case WorldCoverSource.BARE -> 0.55;
            default -> 0;
        };
        if (ground == 0 || steep > 1 || !EarthForestV2.dwarfClimate(metres, local)) return 0;
        return ground * Mth.clamp((local.warmest() - 6.5) / 1.7, 0, 1) * Mth.clamp(EarthForestV2.DWARF_WARMEST - local.warmest(), 0, 1);
    }

    /** Voxel width in blocks from which far terrain cannot draw dwarf pine's mats, so the ground shows them. */
    static final int FLAT_MATS = RegionalTrees.FLAT_MATS;

    /** Percent of the dwarf pine belt that its mats cover, seen from above, where they stand {@code thick}, 0 to 1. */
    static int matShare(double thick) { return (int) Math.round(100 * (1 - Math.exp(-0.75 * thick))); }

    /** Rise per run from which dwarf pine thins, 33 degrees, and from which none holds, 50: the elevation map smooths faces, so 50 on it is about 55 of ground. */
    static final double MAT_SLOPE = 0.65, MAT_FACE = 1.2;

    /**
     * How much of its dwarf pine the lie of the ground lets stand, 0 to 1: none on a face, little on a crest the wind blows bare.
     *
     * @param slope rise per run over a couple of dozen blocks
     * @param crest how far the ground stands over that 24 m away on four sides, per metre of it
     */
    static double matGround(double slope, double crest) {
        return Mth.clamp((MAT_FACE - slope) / (MAT_FACE - MAT_SLOPE), 0, 1) * (1 - 0.9 * Mth.clamp((crest - 0.05) / 0.09, 0, 1));
    }

    /** Tree cover, in percent, up to which trees are scattered over open ground, which keeps its meadow flowers. */
    static final int SCATTERED = 12;

    /**
     * What grows under a forest's trees, or null where the biome's own plants do: neither roses nor lilacs nor tulips are a
     * wild forest's.
     *
     * @param ecoBiome the ecoregion's RESOLVE biome
     */
    @Nullable static Undergrowth undergrowth(Country country, int ecoBiome, Holder<Biome> biome) {
        // Marshes keep their orchids and cherry groves their petals.
        if (ModdedBiomes.isWetland(biome) || biome.is(Biomes.CHERRY_GROVE)) return null;
        return switch (country) {
            case NEW_ZEALAND, VALDIVIA, GONDWANA -> Undergrowth.SOUTHERN_RAINFOREST;
            case PATAGONIA -> Undergrowth.LENGA;
            case SNOW_GUM -> Undergrowth.SNOW_GUM;
            case WET_GUM -> Undergrowth.WET_GUM;
            case DRY_GUM, MALLEE, GUM_SAVANNA -> Undergrowth.DRY_GUM;
            case MIOMBO -> Undergrowth.DRY_TROPICAL;
            case NONE -> {
                boolean tropics = ecoBiome == Ecoregions.TROPICAL_DRY || ecoBiome == Ecoregions.TROPICAL_CONIFER || ecoBiome == Ecoregions.TROPICAL_GRASSLAND;
                if (tropics || biome.is(Biomes.SPARSE_JUNGLE)) yield Undergrowth.DRY_TROPICAL;
                if (ModdedBiomes.isJungle(biome) || ecoBiome == Ecoregions.TROPICAL_MOIST) yield Undergrowth.TROPICAL;
                if (ecoBiome == Ecoregions.MEDITERRANEAN) yield Undergrowth.MEDITERRANEAN;
                if (ModdedBiomes.isTaiga(biome)) yield ecoBiome == Ecoregions.TEMPERATE_CONIFER && ModdedBiomes.isOldGrowth(biome) ? Undergrowth.OLD_GROWTH : Undergrowth.BOREAL;
                if (ecoBiome == Ecoregions.BOREAL || ecoBiome == Ecoregions.TUNDRA) yield Undergrowth.BOREAL;
                yield ModdedBiomes.isForest(biome) ? Undergrowth.BROADLEAF : Undergrowth.OPEN_WOODS;
            }
        };
    }

    /** Tenths of dry woodland's and savanna's trees that are eucalypts; the rest are wattles. */
    private static final int GUMS = 6;

    /** The dwarf pine belt: creeping mats of needles, over half the ground at their thickest, with grass between and moss here and there. Over 100 is more attempts than a forest has. */
    static Surface dwarfPineBelt(double thick, Holder<Biome> biome, BlockState top, BlockState dirt) {
        return new Surface(biome, top, dirt, Math.max(4, (int) Math.round(170 * thick)), 10, 0, 320, 330, true);
    }

    /** A dry summer that grows cypress and stone pine, and the share of v1's oaks that were those: 0 where none were. */
    static double pines(EarthGenerator.Local local, int ecoBiome) {
        boolean mediterranean = local.zone() == ClimateZone.MEDITERRANEAN || ecoBiome == Ecoregions.MEDITERRANEAN;
        if (!mediterranean && !EarthForestRules.isDrySummer(local.koppen()) || local.temperature() < 9) return 0;
        return local.rain() < 650 ? 0.66 : local.rain() >= 800 ? 0.38 : mediterranean ? 0.55 : 0;
    }

    private static boolean seasonalJungle(EarthGenerator.Local local, int ecoBiome) {
        return local.zone() == ClimateZone.TROPICAL_DRY
                || local.rain() < 1400 && (EarthForestRules.isDryWinter(local.koppen()) || ecoBiome == Ecoregions.TROPICAL_DRY);
    }

    /** Rain in a year, in mm, from which savanna has broadleaf trees among its acacias. */
    private static final double MOIST_SAVANNA = 1100;

    /**
     * A surface whose tree kinds have the leaves of the species {@link #species} grows from them, in about the shares v1 has.
     * Kinds with more attempts in a chunk get as much less density, so as many trees stand.
     *
     * @param woods whether the kinds are those {@link #forest} has already chosen in its countries
     * @param most  the most the land cover's trees may roll, in 65536ths a column; -1 for no bound
     */
    static Surface mixed(Surface s, Country country, EarthGenerator.Local local, int ecoBiome, boolean woods, int pick, int most) {
        if (s.trees() <= 0 || s.top().is(BlockTags.SAND) || ModdedBiomes.isSand(s.top())) return s;
        if (country.ownWoods()) {
            if (woods) return s;
            // Scattered trees in fields, scrub and parkland: no birch in the south, and no spruce or azalea in Australia.
            // A gum has birch leaves, so in gum country the birch tenths are the gums.
            if (!country.gum() && country != Country.GONDWANA) return s.birch() == 0 ? s : kinds(s, s.broadleaf(), s.spruce(), 0, most);
            if (s.broadleaf() == Tree.MANGROVE) return s;
            boolean dry = country == Country.DRY_GUM || country == Country.MALLEE || country == Country.GUM_SAVANNA;
            return kinds(s, dry ? Tree.ACACIA : Tree.OAK, 0, dry ? GUMS : country.gum() ? 10 : 0, most);
        }
        Tree kind = s.broadleaf();
        if (kind != Tree.OAK && kind != Tree.DARK_OAK && kind != Tree.JUNGLE && kind != Tree.ACACIA || ModdedBiomes.isWetland(s.biome())) return s;
        // Flat-topped trees with short, wide crowns are what miombo is known by, on its cool plateaus as in its warm valleys.
        if (country == Country.MIOMBO) return kinds(s, pick < 70 ? Tree.ACACIA : Tree.OAK, 0, 0, most);
        if (local.zone() == ClimateZone.HOT_DESERT) return kinds(s, pick < 70 ? Tree.JUNGLE : Tree.ACACIA, s.spruce(), s.birch(), most);
        if (kind == Tree.JUNGLE && seasonalJungle(local, ecoBiome)) {
            return pick < 60 ? s : kinds(s, pick < 80 ? Tree.ACACIA : Tree.OAK, s.spruce(), s.birch(), most);
        }
        if (kind == Tree.OAK || kind == Tree.DARK_OAK) {
            double pines = pines(local, ecoBiome);
            if (pines > 0) return kinds(s, kind, s.spruce() + (int) Math.round(pines * (10 - s.spruce() - s.birch())), s.birch(), most);
        }
        if (kind == Tree.ACACIA || local.zone() == ClimateZone.HOT_STEPPE || ecoBiome == Ecoregions.TROPICAL_GRASSLAND && kind == Tree.OAK)
            return kinds(s, local.rain() >= MOIST_SAVANNA && pick < 30 ? Tree.OAK : Tree.ACACIA, s.spruce(), s.birch(), most);
        return s;
    }

    /** The tree layer looks at no column that rolls more, whatever its cover: 150% of the most attempts a kind has. */
    private static final int MOST_ROLLS = 150 * 24 * 256 / 100;

    private static Surface kinds(Surface s, Tree broadleaf, int spruce, int birch, int most) {
        int trees = s.trees();
        if (broadleaf != s.broadleaf()) {
            // May pass 100: three times the density of a kind with a third of the attempts is as many trees.
            int full = attempts(broadleaf), limit = (most < 0 ? MOST_ROLLS : most) * 100 / 256 / full;
            trees = Math.max(1, Math.min(limit, Math.round((float) trees * attempts(s.broadleaf()) / full)));
        }
        return new Surface(s.biome(), s.top(), s.under(), trees, spruce, birch, s.grass(), s.flowers(), s.ferns(), broadleaf, s.scrub());
    }

    /** Tree attempts in a chunk at full cover, as {@code Trees.full} has them. */
    static int attempts(Tree kind) {
        return switch (kind) {
            case JUNGLE -> 24;
            case DARK_OAK, MANGROVE -> 12;
            case CHERRY -> 8;
            case AZALEA -> 6;
            default -> 9;
        };
    }

    /** What a tree of a kind that {@link #mixed} has settled may ask about its column. */
    record Site(Country country, int ecoregion, int ecoBiome, int realm, @Nullable EarthGenerator.Local local,
                boolean coastal, boolean sandy, boolean lowland, double steep, int openNeighbors, Holder<Biome> biome, boolean plantation) {}

    /**
     * The regional species a tree grows as, or null for vanilla's shape of its kind. Every species has its kind's leaves.
     *
     * @param chance an even roll, 0 to 99
     * @param target how tall the stand aims to be, in metres; negative where unknown
     */
    @Nullable static Species species(Site at, Tree kind, int chance, int target) {
        Species species = picked(at, kind, chance, target);
        // Without a gum of its height the birch tenths would grow vanilla's birch: the lowest gum there is stands in.
        // Nor is any vanilla tree a southern beech or a podocarp, however low the stand.
        if (at.country.gum() && kind == Tree.BIRCH || at.country.beech() && species != null && RegionalTrees.grows(species, kind)) return species;
        return species == null || !RegionalTrees.grows(species, kind) || EarthForestV2.tooTall(species, target) ? null : species;
    }

    @Nullable private static Species picked(Site at, Tree kind, int chance, int target) {
        Country country = at.country;
        if (country.gum() && kind == Tree.BIRCH) {
            if (country == Country.SNOW_GUM && (target < ASH_STAND || at.local != null && at.local.warmest() < ASH_WARMEST)) return Species.SNOW_GUM;
            // Where no height is known mallee country is mallee, and the others are the taller gum.
            boolean low = target < GUM_STAND && (target >= 0 || country == Country.MALLEE);
            return low ? Species.MALLEE : Species.EUCALYPT;
        }
        if (country.beech()) {
            if (kind == Tree.DARK_OAK) return Species.SOUTHERN_BEECH;
            if (kind == Tree.OAK) return Species.LENGA;
            if (kind == Tree.SPRUCE && !at.plantation) return Species.PODOCARP;
        }
        if (at.sandy || ModdedBiomes.isWetland(at.biome)) return v1(at, kind, chance);
        EarthGenerator.Local local = at.local;
        return switch (kind) {
            case JUNGLE -> {
                if (country == Country.GONDWANA) yield chance < 65 ? Species.RAINFOREST_CANOPY : null;
                if (local == null) yield v1(at, kind, chance);
                if (local.zone() == ClimateZone.HOT_DESERT) yield v1(at, kind, 0);
                // The 40 in a hundred v1 made acacias and oaks have those kinds now.
                if (seasonalJungle(local, at.ecoBiome)) yield v1(at, kind, chance * 60 / 100 < 38 ? chance * 60 / 100 : 99);
                yield v1(at, kind, chance);
            }
            case ACACIA -> {
                boolean boab = at.ecoregion == KIMBERLEY || at.ecoregion == VICTORIA_PLAINS;
                boolean baobab = country != Country.MIOMBO && (at.realm == Ecoregions.AFROTROPIC || boab || at.realm == Ecoregions.NO_REALM && at.biome.is(Biomes.SAVANNA));
                baobab &= local == null || local.zone() != ClimateZone.HOT_DESERT;
                boolean moist = local != null && local.rain() >= MOIST_SAVANNA;
                if (baobab && chance < (moist && !boab ? 8 : 12)) yield Species.BAOBAB;
                yield chance < (moist ? 69 : 80) ? Species.FLAT_ACACIA : null;
            }
            case OAK, DARK_OAK -> chance < (kind == Tree.DARK_OAK ? 40 : at.openNeighbors >= 2 ? 72 : 60) ? Species.BROADLEAF_OAK : null;
            default -> v1(at, kind, chance);
        };
    }

    @Nullable private static Species v1(Site at, Tree kind, int chance) {
        EarthGenerator.Local local = at.local;
        return EarthForestRules.chooseRegionalTreeV1(
                local == null ? null : local.zone(),
                local == null ? Double.NaN : local.temperature(),
                local == null ? Double.NaN : local.warmest(),
                local == null ? Double.NaN : local.rain(),
                local == null ? ClimateSource.NO_DATA : local.koppen(),
                at.ecoBiome, at.realm, at.coastal, at.sandy, at.lowland, at.steep, at.openNeighbors, at.biome, kind, chance);
    }
}
