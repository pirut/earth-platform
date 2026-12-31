package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.RegionalTrees;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;

/**
 * The plants of small islands in the open ocean, for worlds pinned to {@code earth.islands}.
 *
 * <p>The climate zones name a mainland's plants: grass with a dry season is African savanna with acacias, and Easter
 * Island and Hawaii grew it. On these islands trees stand only where the land cover maps trees (or a town or a beach
 * has its own), and the woods are the island's, told by its RESOLVE ecoregion.
 *
 * <p>Pure rules: the same column gives the same answer whoever asks.
 */
final class EarthIslands {
    private EarthIslands() {}

    /** Whose plants a column has. */
    enum Flora {
        /** Not one of these islands: the mainland's rules. */
        NONE,
        /** Rapa Nui: grass, with planted gums and palms. */
        RAPA_NUI,
        /** Tropical islands: rainforest where it is wet, low dry woods where it is not. */
        TROPICAL,
        /** Hawaii, which is the same with a belt of low woods high on its volcanoes. */
        HAWAII,
        /** Réunion and Mauritius, with heath high up. */
        MASCARENE,
        /** Planted Japanese cedar and laurel woods. */
        AZORES,
        /** Laurel forest, planted pine and gum, tree heath on the tops. */
        MADEIRA,
        /** Canary pine above, laurel under it, open dry woods low down. */
        CANARY,
        /** Dry palo santo woods below, scalesia above. */
        GALAPAGOS,
        SOCOTRA,
        /** Saint Helena and Ascension: cloud forest on the peaks alone. */
        ATLANTIC,
        /** Cool windy islands with few trees, all planted. */
        COLD,
        /** Subantarctic islands where no tree grows. */
        TREELESS;

        /** Whether its planted trees are eucalypts. */
        boolean gums() { return this == RAPA_NUI || this == MADEIRA; }
    }

    /** Rain in a year, in mm, from which a tropical island's woods are rainforest. */
    static final double WET = 1500;

    /**
     * The plants of an ecoregion at a place. The Falklands share the Patagonian steppe's ecoregion and the eastern
     * Canaries Morocco's acacia country, so those two are told apart by where they are.
     */
    static Flora flora(int ecoregion, double latitude, double longitude) {
        return switch (ecoregion) {
            case 628 -> Flora.RAPA_NUI;
            case 623, 636, 639, 640, 641 -> Flora.HAWAII;
            // The Pacific's islands, then the Comoros, Seychelles, Cape Verde, Aldabra, Christmas, the Maldives, Cocos,
            // Trindade, Clipperton, Lord Howe, Norfolk, Juan Fernández and San Félix.
            case 618, 619, 620, 621, 622, 624, 625, 626, 627, 629, 630, 631, 632, 633, 634, 635, 637, 638,
                    4, 13, 31, 91, 142, 147, 227, 243, 455, 509, 560, 562, 568 -> Flora.TROPICAL;
            case 20 -> Flora.MASCARENE;
            case 645 -> Flora.AZORES;
            case 668 -> Flora.MADEIRA;
            case 787 -> Flora.CANARY;
            case 796 -> latitude > 27.5 && latitude < 29.6 && longitude > -18.3 && longitude < -13.2 ? Flora.CANARY : Flora.NONE;
            case 601 -> Flora.GALAPAGOS;
            case 105 -> Flora.SOCOTRA;
            case 37, 60 -> Flora.ATLANTIC;
            case 68, 129, 131, 729 -> Flora.COLD;
            case EarthRegionalWoods.PATAGONIAN_STEPPE ->
                    latitude < -50.9 && latitude > -52.5 && longitude > -61.5 && longitude < -57.5 ? Flora.COLD : Flora.NONE;
            case 67, 133, 196, 604 -> Flora.TREELESS;
            default -> Flora.NONE;
        };
    }

    /** The biomes the island woods take. */
    record Biomes(Holder<Biome> plains, Holder<Biome> forest, Holder<Biome> jungle, Holder<Biome> lushSavanna, ModdedBiomes modded) {}

    /**
     * A dry column's surface with the island's plants in place of the mainland's. The ground stays as it was made.
     *
     * @param code   the land cover at the column
     * @param height the ground over the sea, in blocks
     * @param needle the forest type map's needleleaf share, or -1 where it shows nothing
     * @param roll   an even roll of the column's own, 0 to 99
     */
    static Surface dress(Flora flora, Surface s, int code, double rain, double height, double needle, int roll, Biomes biomes) {
        if (code == WorldCoverSource.MANGROVES) return s;
        if (code == WorldCoverSource.TREE_COVER) {
            // A clearing, bare rock or wet ground keeps having no trees.
            if (s.trees() <= 0) return s;
            return wood(flora, s, rain, height, needle, roll, biomes);
        }
        if (code == WorldCoverSource.BUILT_UP) {
            // Gardens: a few palms, and gums where those are what is planted.
            if (s.trees() <= 0 || flora == Flora.TREELESS) return trees(s, 0);
            boolean palm = flora != Flora.COLD && roll < 30;
            return new Surface(s.biome(), s.top(), s.under(), Math.min(6, s.trees()), 0, flora.gums() ? 7 : 0, s.grass(), s.flowers(),
                    s.ferns(), palm ? Tree.JUNGLE : Tree.OAK, s.scrub());
        }
        // A sandy beach's palms are its own.
        if (flora != Flora.COLD && flora != Flora.TREELESS && s.trees() > 0 && s.broadleaf() == Tree.JUNGLE
                && (s.top().is(Blocks.SAND) || ModdedBiomes.isSand(s.top())))
            return s;
        // Everything else the map calls open: no trees. Shrubland keeps its bushes, dead ones where it is dry.
        boolean shrub = code == WorldCoverSource.SHRUBLAND;
        Holder<Biome> biome = s.biome();
        if (biome == biomes.lushSavanna() && rain >= 900) biome = biomes.plains();
        else if (shrub && rain < 900 && s.top().is(Blocks.COARSE_DIRT)) biome = biomes.modded().dryland;
        return new Surface(biome, s.top(), s.under(), 0, 0, 0, s.grass(), s.flowers(), s.ferns() || shrub && rain >= WET,
                s.broadleaf() == Tree.ACACIA ? Tree.OAK : s.broadleaf(), s.scrub() || shrub && rain < 900);
    }

    private static Surface trees(Surface s, int trees) {
        return new Surface(s.biome(), s.top(), s.under(), trees, 0, 0, s.grass(), s.flowers(), s.ferns(),
                s.broadleaf() == Tree.ACACIA ? Tree.OAK : s.broadleaf(), s.scrub());
    }

    private static Surface wood(Flora flora, Surface s, double rain, double height, double needle, int roll, Biomes biomes) {
        ModdedBiomes modded = biomes.modded();
        return switch (flora) {
            case RAPA_NUI -> wood(s, modded.woodland, open(s, 40), 0, 8, Tree.OAK, false);
            case HAWAII -> height >= 1900 ? wood(s, biomes.forest(), open(s, 30), 0, 0, Tree.OAK, false) : tropical(s, rain, roll, biomes);
            case TROPICAL -> tropical(s, rain, roll, biomes);
            case MASCARENE -> height >= 1500 ? wood(s, biomes.forest(), open(s, 40), 0, 0, Tree.OAK, false) : tropical(s, rain, roll, biomes);
            case AZORES -> wood(s, biomes.forest(), closed(s, 75), roll < share(needle, 40) ? 10 : 0, 0, Tree.DARK_OAK, true);
            case MADEIRA -> height >= 1300 ? wood(s, biomes.forest(), open(s, 40), 0, 0, Tree.AZALEA, false)
                    : roll < share(needle, 25) ? wood(s, modded.mediterraneanForest, open(s, 55), 10, 0, Tree.OAK, false)
                    : height < 600 && rain < 900 ? wood(s, modded.mediterraneanForest, open(s, 40), 0, 8, Tree.OAK, false)
                    : wood(s, biomes.forest(), closed(s, 80), 0, 0, Tree.DARK_OAK, true);
            // Canary pine from about 1,000 m and laurel from 500 m: the forest type map's 4 km squares put pine on Anaga's laurels.
            case CANARY -> height >= 1000 ? wood(s, modded.mediterraneanForest, open(s, 45), 10, 0, Tree.OAK, false)
                    : height >= 500 ? wood(s, biomes.forest(), closed(s, 70), 0, 0, Tree.DARK_OAK, true)
                    : wood(s, modded.mediterraneanForest, open(s, rain < 300 ? 12 : 25), 0, 0, roll % 3 == 0 ? Tree.JUNGLE : Tree.OAK, false);
            case GALAPAGOS -> height < 250 ? wood(s, biomes.forest(), open(s, 30), 0, 5, Tree.OAK, false)
                    : wood(s, biomes.jungle(), closed(s, 60), 0, 0, Tree.JUNGLE, true);
            case SOCOTRA -> wood(s, modded.dryland, open(s, 20), 0, 0, Tree.OAK, false);
            case ATLANTIC -> height >= 400 ? wood(s, biomes.jungle(), closed(s, 70), 0, 0, Tree.JUNGLE, true)
                    : wood(s, biomes.plains(), open(s, 20), 0, 0, Tree.OAK, false);
            case COLD -> wood(s, biomes.forest(), Math.min(30, s.trees()), 5, 0, Tree.OAK, false);
            case TREELESS -> trees(s, 0);
            case NONE -> s;
        };
    }

    private static Surface tropical(Surface s, double rain, int roll, Biomes biomes) {
        return rain >= WET ? wood(s, biomes.jungle(), closed(s, 95), 0, 0, roll < 85 ? Tree.JUNGLE : Tree.DARK_OAK, true)
                : wood(s, biomes.forest(), open(s, 45), 0, 0, Tree.OAK, false);
    }

    /**
     * A closed wood keeps the trees the readings and the forest rules gave the column; only savanna's scattered
     * acacias, which were never a wood's, take the wood's own number.
     */
    private static int closed(Surface s, int wood) { return s.broadleaf() == Tree.ACACIA ? wood : s.trees(); }

    /** An open wood has no more than its number. */
    private static int open(Surface s, int most) { return s.broadleaf() == Tree.ACACIA ? most : Math.min(most, s.trees()); }

    /** The needleleaf roll's bound in percent: the forest type map's share, or {@code unknown} where it shows nothing. */
    private static int share(double needle, int unknown) { return needle < 0 ? unknown : (int) Math.round(100 * needle); }

    private static Surface wood(Surface s, Holder<Biome> biome, int trees, int spruce, int birch, Tree broadleaf, boolean ferns) {
        return new Surface(biome, s.top(), s.under(), trees, spruce, birch, s.grass(), s.flowers(), ferns, broadleaf, s.scrub());
    }

    /**
     * The regional tree of a kind, or null for vanilla's shape. Only species with the kind's own leaves, so far crowns
     * and near trees agree; no acacia and no savanna shape.
     *
     * @param warm whether the climate lets palms grow
     */
    @Nullable static RegionalTrees.Species species(Flora flora, Tree kind, boolean sandy, boolean coastal, boolean lowland,
                                                   boolean warm, int chance) {
        return switch (kind) {
            case JUNGLE -> warm && (sandy || coastal && chance < 40 || lowland && chance < 10) ? RegionalTrees.Species.PALM
                    : chance < 45 ? RegionalTrees.Species.RAINFOREST_CANOPY : null;
            case BIRCH -> flora.gums() ? RegionalTrees.Species.EUCALYPT : null;
            case SPRUCE -> switch (flora) {
                case CANARY -> chance < 25 ? RegionalTrees.Species.STONE_PINE : RegionalTrees.Species.BOREAL_PINE;
                case MADEIRA -> RegionalTrees.Species.STONE_PINE;
                // Japanese cedar's narrow spire.
                case AZORES, COLD -> RegionalTrees.Species.CYPRESS;
                default -> null;
            };
            default -> null;
        };
    }
}
