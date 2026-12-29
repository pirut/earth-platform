package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.ClimateSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees.Species;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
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
        /** Whether the woods are this class's own rather than the climate's. */
        boolean ownWoods() { return this != NONE && this != MIOMBO; }
    }

    /** Rain in a year, in mm, from which the eastern forests are Gondwana rainforest: Dorrigo has 1,917, Barrington 1,227. */
    static final double GONDWANA_RAIN = 1500;
    /** Height, in metres, a stand must aim for before a eucalypt fits it better than a mallee; the shortest is 14 blocks. */
    static final int GUM_STAND = 11;
    /** The two ecoregions where Australia's boab grows: the Kimberley and the Victoria Plains. */
    private static final int KIMBERLEY = 186, VICTORIA_PLAINS = 189;

    static Country country(int ecoregion, double rain) {
        return switch (ecoregion) {
            case 168 -> rain >= GONDWANA_RAIN ? Country.GONDWANA : Country.WET_GUM;
            case 176, 178, 202 -> Country.WET_GUM;
            case 179 -> Country.GONDWANA;
            case 177, 193 -> Country.SNOW_GUM;
            case 182, 185, 192, 200, 204, 205, 206 -> Country.DRY_GUM;
            case 198, 199, 201, 203 -> Country.MALLEE;
            case 181, 183, 184, KIMBERLEY, VICTORIA_PLAINS -> Country.GUM_SAVANNA;
            case 169, 170, 171, 172, 173, 174, 175, 180, 190, 194 -> Country.NEW_ZEALAND;
            case 563 -> Country.VALDIVIA;
            case 561, 578 -> Country.PATAGONIA;
            case 36, 39, 42 -> Country.MIOMBO;
            default -> Country.NONE;
        };
    }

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
                                    Holder<Biome> savanna, BlockState grass, BlockState dirt, BlockState podzol, BlockState moss) {
        double rain = local.rain();
        return switch (country) {
            case WET_GUM -> new Surface(modded.woodland, grass, dirt, (int) Math.round(Mth.clampedLerp(60, 75, (rain - 700) / 500)), 0, 0, 200, 215, true, Tree.OAK);
            case GONDWANA -> {
                BlockState top = patch > 0.45 && !far ? moss : patch < -0.45 ? podzol : grass;
                // Coachwood and booyong in the warm north, myrtle beech in the cool south, whose crowns are small and dark.
                boolean jungle = pick < (local.temperature() >= 12 ? 50 : 20);
                yield new Surface(modded.woodland, top, dirt, jungle ? 45 : 80, 0, 0, 260, 265, true, jungle ? Tree.JUNGLE : Tree.DARK_OAK);
            }
            case SNOW_GUM -> new Surface(modded.woodland, grass, dirt, 50, 0, 0, 280, 310, false, Tree.OAK);
            case DRY_GUM, MALLEE -> new Surface(savanna, grass, dirt, (int) Math.round(Mth.clampedLerp(29, 44, (rain - 300) / 400)), 0, 0, 260, 270, false,
                    pick < GUM_SHARE ? Tree.OAK : Tree.ACACIA);
            case GUM_SAVANNA -> new Surface(savanna, grass, dirt, 28, 0, 0, 400, 410, false, pick < GUM_SHARE ? Tree.OAK : Tree.ACACIA);
            case NEW_ZEALAND -> new Surface(modded.woodland, grass, dirt, 80, 3, 0, 180, 190, true, Tree.DARK_OAK);
            case VALDIVIA -> new Surface(modded.woodland, grass, dirt, 82, 1, 0, 160, 175, true, Tree.DARK_OAK);
            case PATAGONIA -> new Surface(modded.woodland, grass, dirt, 78, 0, 0, 140, 160, false, pick < 50 ? Tree.DARK_OAK : Tree.OAK);
            case NONE, MIOMBO -> null;
        };
    }

    /** Percent of dry woodland's and savanna's trees that are eucalypts; the rest are wattles. */
    private static final int GUM_SHARE = 60;

    /** The dwarf pine belt: mats of needles over about half the ground, thinner in patches, with grass between. Over 100 is more attempts than a forest has. */
    static Surface dwarfPineBelt(double patch, Holder<Biome> biome, BlockState grass, BlockState dirt) {
        return new Surface(biome, grass, dirt, patch > 0.5 ? 60 : 240, 10, 0, 320, 330, true);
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
     * @param woods whether the ground is mapped as forest, whose kinds {@link #forest} has already chosen in its countries
     */
    static Surface mixed(Surface s, Country country, EarthGenerator.Local local, int ecoBiome, boolean woods, int pick) {
        if (s.trees() <= 0 || s.top().is(BlockTags.SAND) || ModdedBiomes.isSand(s.top())) return s;
        if (country.ownWoods()) {
            if (woods) return s;
            // Scattered trees in fields, scrub and parkland: no birch in the south, and no spruce or azalea in Australia.
            boolean gum = country.gum() || country == Country.GONDWANA;
            boolean dry = country == Country.DRY_GUM || country == Country.MALLEE || country == Country.GUM_SAVANNA;
            if (!gum) return s.birch() == 0 ? s : kinds(s, s.broadleaf(), s.spruce(), 0);
            if (s.broadleaf() == Tree.MANGROVE) return s;
            return kinds(s, dry && pick >= GUM_SHARE ? Tree.ACACIA : Tree.OAK, 0, 0);
        }
        Tree kind = s.broadleaf();
        if (kind != Tree.OAK && kind != Tree.DARK_OAK && kind != Tree.JUNGLE && kind != Tree.ACACIA || ModdedBiomes.isWetland(s.biome())) return s;
        // Flat-topped trees with short, wide crowns are what miombo is known by, on its cool plateaus as in its warm valleys.
        if (country == Country.MIOMBO) return kinds(s, pick < 70 ? Tree.ACACIA : Tree.OAK, 0, 0);
        if (local.zone() == ClimateZone.HOT_DESERT) return kinds(s, pick < 70 ? Tree.JUNGLE : Tree.ACACIA, s.spruce(), s.birch());
        if (kind == Tree.JUNGLE && seasonalJungle(local, ecoBiome)) {
            return pick < 60 ? s : kinds(s, pick < 80 ? Tree.ACACIA : Tree.OAK, s.spruce(), s.birch());
        }
        if (kind == Tree.OAK || kind == Tree.DARK_OAK) {
            double pines = pines(local, ecoBiome);
            if (pines > 0) return kinds(s, kind, s.spruce() + (int) Math.round(pines * (10 - s.spruce() - s.birch())), s.birch());
        }
        if (kind == Tree.ACACIA || local.zone() == ClimateZone.HOT_STEPPE || ecoBiome == Ecoregions.TROPICAL_GRASSLAND && kind == Tree.OAK)
            return kinds(s, local.rain() >= MOIST_SAVANNA && pick < 30 ? Tree.OAK : Tree.ACACIA, s.spruce(), s.birch());
        return s;
    }

    private static Surface kinds(Surface s, Tree broadleaf, int spruce, int birch) {
        int trees = broadleaf == s.broadleaf() ? s.trees() : Math.min(100, Math.max(1, s.trees() * attempts(s.broadleaf()) / attempts(broadleaf)));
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
                boolean coastal, boolean sandy, boolean lowland, double steep, int openNeighbors, Holder<Biome> biome) {}

    /**
     * The regional species a tree grows as, or null for vanilla's shape of its kind. Every species has its kind's leaves.
     *
     * @param chance an even roll, 0 to 99
     * @param target how tall the stand aims to be, in metres; negative where unknown
     */
    @Nullable static Species species(Site at, Tree kind, int chance, int target) {
        Species species = picked(at, kind, chance, target);
        return species == null || !RegionalTrees.grows(species, kind) || EarthForestV2.tooTall(species, target) ? null : species;
    }

    @Nullable private static Species picked(Site at, Tree kind, int chance, int target) {
        Country country = at.country;
        if (at.sandy || ModdedBiomes.isWetland(at.biome)) return v1(at, kind, chance);
        if (country.gum() && kind == Tree.OAK) {
            if (country == Country.WET_GUM && chance >= 85) return null;
            boolean low = target < GUM_STAND;
            if (country == Country.SNOW_GUM || country == Country.MALLEE) return low ? Species.MALLEE : Species.EUCALYPT;
            return Species.EUCALYPT;
        }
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
