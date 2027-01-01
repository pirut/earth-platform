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
 * The plants of small islands in the open ocean, for worlds pinned to {@code earth.islandPlants}.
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
            // Clipperton, Lord Howe, Norfolk, Juan Fernández and San Félix.
            // São Tomé, Príncipe and Annobón, Europa, Noronha and Revillagigedo among them.
            case 618, 619, 620, 621, 622, 624, 625, 626, 627, 629, 630, 631, 632, 633, 634, 635, 637, 638,
                    4, 13, 27, 31, 91, 96, 142, 147, 227, 455, 462, 509, 533, 560, 562, 568 -> Flora.TROPICAL;
            // The map tags Lubang in the Philippines so too.
            case 243 -> longitude < 100 ? Flora.TROPICAL : Flora.NONE;
            case 20 -> Flora.MASCARENE;
            case 645 -> Flora.AZORES;
            case 668 -> Flora.MADEIRA;
            case 787 -> Flora.CANARY;
            // East of 13.3° W the same ecoregion is the African mainland's.
            case 796 -> latitude > 27.6 && latitude < 29.6 && longitude > -18.3 && longitude < -13.3 ? Flora.CANARY : Flora.NONE;
            case 0 -> unmapped(latitude, longitude);
            case 601 -> Flora.GALAPAGOS;
            case 105 -> Flora.SOCOTRA;
            case 37, 60 -> Flora.ATLANTIC;
            case 68, 729 -> Flora.COLD;
            case EarthRegionalWoods.PATAGONIAN_STEPPE ->
                    latitude < -50.9 && latitude > -52.5 && longitude > -61.5 && longitude < -57.5 ? Flora.COLD : Flora.NONE;
            case 67, 129, 131, 133, 196, 604 -> Flora.TREELESS;
            default -> Flora.NONE;
        };
    }

    /**
     * The plants of the islands the ecoregion map puts several kilometres aside or leaves out: Kiritimati, Tabuaeran,
     * Teraina, Nauru, Banaba, Palmyra, Fakaofo, Nukuoro, Tromelin and Trindade, and the Galápagos' Darwin and Wolf.
     */
    private static Flora unmapped(double latitude, double longitude) {
        if (within(latitude, longitude, 1.64, 1.70, -92.03, -91.98) || within(latitude, longitude, 1.36, 1.40, -91.84, -91.79))
            return Flora.GALAPAGOS;
        boolean tropical = within(latitude, longitude, 1.65, 2.05, -157.6, -157.15) || within(latitude, longitude, 3.78, 3.95, -159.45, -159.25)
                || within(latitude, longitude, 4.65, 4.74, -160.44, -160.33) || within(latitude, longitude, -0.58, -0.48, 166.88, 166.98)
                || within(latitude, longitude, -0.90, -0.82, 169.50, 169.57) || within(latitude, longitude, 5.85, 5.91, -162.14, -162.00)
                || within(latitude, longitude, -9.45, -9.33, -171.30, -171.18) || within(latitude, longitude, 3.80, 3.90, 154.90, 155.00)
                || within(latitude, longitude, -15.91, -15.87, 54.50, 54.54) || within(latitude, longitude, -20.55, -20.46, -29.37, -29.27);
        return tropical ? Flora.TROPICAL : Flora.NONE;
    }

    private static boolean within(double latitude, double longitude, double south, double north, double west, double east) {
        return latitude >= south && latitude <= north && longitude >= west && longitude <= east;
    }

    /** The biomes the island woods take. */
    record Biomes(Holder<Biome> plains, Holder<Biome> forest, Holder<Biome> jungle, Holder<Biome> savanna, Holder<Biome> windsweptSavanna,
                  ModdedBiomes modded) {}

    /** Metres over the sea above which an island's volcanoes carry heath and no wood. */
    static int treeLine(Flora flora) {
        return switch (flora) {
            case HAWAII -> 2900;
            case MASCARENE -> 2500;
            case CANARY -> 2100;
            case TROPICAL, MADEIRA -> 1900;
            case AZORES -> 1500;
            default -> Integer.MAX_VALUE;
        };
    }

    /** The most trees an island's parkland has: of the jungle kind's attempts, as many as parkland's bound lets through. */
    private static final int PARKLAND_TREES = 12;

    /** The most trees wet Hawaii's shrubland keeps: low ohia woods stand where the map sees shrubs on young lava. */
    private static final int SCATTERED = 25;

    /**
     * A dry column's surface with the island's plants in place of the mainland's. The ground stays as it was made.
     *
     * @param code    the land cover the column's ground was made for
     * @param gardens whether built-up land is a town with gardens of its own, as where there are cities
     * @param warm    whether the climate lets palms grow
     * @param height  the ground over the sea, in blocks
     * @param needle  the forest type map's needleleaf share, or -1 where it shows nothing
     * @param roll    an even roll of the column's own, 0 to 99
     */
    static Surface dress(Flora flora, Surface s, int code, boolean gardens, boolean warm, double rain, double height, double needle,
                         int roll, Biomes biomes) {
        // A marsh beside mapped mangroves may be made mangrove swamp too.
        if (code == WorldCoverSource.MANGROVES || s.broadleaf() == Tree.MANGROVE) return s;
        // Vanilla's savanna villages would bring the acacias back.
        if (s.biome() == biomes.savanna() || s.biome() == biomes.windsweptSavanna())
            s = new Surface(biomes.plains(), s.top(), s.under(), s.trees(), s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(),
                    s.broadleaf(), s.scrub());
        // A sandy beach's palms are its own, whatever the map sees there.
        if (flora != Flora.COLD && flora != Flora.TREELESS && s.trees() > 0 && s.broadleaf() == Tree.JUNGLE
                && (s.top().is(Blocks.SAND) || ModdedBiomes.isSand(s.top())))
            return s;
        if (code == WorldCoverSource.TREE_COVER) {
            // A clearing, bare rock or wet ground keeps having no trees.
            if (s.trees() <= 0) return s;
            return wood(flora, s, warm, rain, height, needle, roll, biomes);
        }
        // A town in the woods where there are no cities: thinner woods, under the bound its trees are listed by.
        if (code == EarthGenerator.PARKLAND || code == EarthGenerator.DRY_PARKLAND) {
            if (s.trees() <= 0) return s;
            Surface made = wood(flora, s, warm, rain, height, needle, roll, biomes);
            return new Surface(made.biome(), made.top(), made.under(), Math.min(PARKLAND_TREES, made.trees()), made.spruce(), made.birch(),
                    made.grass(), made.flowers(), made.ferns(), made.broadleaf(), made.scrub());
        }
        if (code == WorldCoverSource.BUILT_UP && gardens) {
            // Gardens: a few palms, and gums where those are what is planted.
            if (s.trees() <= 0 || flora == Flora.TREELESS || height >= treeLine(flora)) return trees(s, 0);
            boolean palm = warm && flora != Flora.COLD && roll < 30;
            return new Surface(s.biome(), s.top(), s.under(), Math.min(6, s.trees()), 0, flora.gums() ? 7 : 0, s.grass(), s.flowers(),
                    s.ferns(), palm ? Tree.JUNGLE : Tree.OAK, s.scrub());
        }
        // Everything else the map calls open: no trees. Shrubland keeps its bushes, dead ones where it is dry.
        boolean shrub = code == WorldCoverSource.SHRUBLAND;
        Holder<Biome> biome = s.biome();
        // A mod's dry biomes may take the savanna's place, never the savanna itself.
        if (biome == biomes.modded().lushSavanna && rain >= 900) biome = biomes.plains();
        else if (shrub && rain < 900 && s.top().is(Blocks.COARSE_DIRT) && biomes.modded().dryland != biomes.savanna())
            biome = biomes.modded().dryland;
        boolean scattered = shrub && flora == Flora.HAWAII && rain >= WET && height < treeLine(flora);
        return new Surface(biome, s.top(), s.under(), scattered ? Math.min(SCATTERED, s.trees()) : 0, 0, 0, s.grass(), s.flowers(),
                s.ferns() || shrub && rain >= WET, s.broadleaf() == Tree.ACACIA || scattered ? Tree.OAK : s.broadleaf(),
                s.scrub() || shrub && rain < 900);
    }

    private static Surface trees(Surface s, int trees) {
        return new Surface(s.biome(), s.top(), s.under(), trees, 0, 0, s.grass(), s.flowers(), s.ferns(),
                s.broadleaf() == Tree.ACACIA ? Tree.OAK : s.broadleaf(), s.scrub());
    }

    /**
     * The island's wood on a column the map calls forest. It has as many trees as the canopy readings and the forest
     * rules gave the column, or fewer where the wood is open.
     */
    private static Surface wood(Flora flora, Surface s, boolean warm, double rain, double height, double needle, int roll, Biomes biomes) {
        ModdedBiomes modded = biomes.modded();
        if (height >= treeLine(flora))
            return new Surface(biomes.plains(), s.top(), s.under(), 0, 0, 0, s.grass(), s.flowers(), false, Tree.OAK, true);
        Holder<Biome> dry = modded.dryland == biomes.savanna() ? biomes.plains() : modded.dryland;
        return switch (flora) {
            case RAPA_NUI -> wood(s, modded.woodland, open(s, 40), 0, 8, Tree.OAK, false);
            case HAWAII -> height >= 1900 ? wood(s, biomes.forest(), open(s, 30), 0, 0, Tree.OAK, false) : tropical(s, rain, roll, biomes);
            // Above the lowland jungle a belt of low mist woods.
            case TROPICAL -> height >= 1200 ? wood(s, biomes.forest(), open(s, 60), 0, 0, Tree.OAK, true) : tropical(s, rain, roll, biomes);
            case MASCARENE -> height >= 1500 ? wood(s, biomes.forest(), open(s, 40), 0, 0, Tree.OAK, false) : tropical(s, rain, roll, biomes);
            case AZORES -> wood(s, biomes.forest(), s.trees(), roll < share(needle, 40) ? 10 : 0, 0, Tree.DARK_OAK, true);
            case MADEIRA -> height >= 1300 ? wood(s, biomes.forest(), open(s, 40), 0, 0, Tree.AZALEA, false)
                    : roll < share(needle, 25) ? wood(s, modded.mediterraneanForest, open(s, 55), 10, 0, Tree.OAK, false)
                    : height < 600 && rain < 900 ? wood(s, modded.mediterraneanForest, open(s, 40), 0, 8, Tree.OAK, false)
                    : wood(s, biomes.forest(), s.trees(), 0, 0, Tree.DARK_OAK, true);
            // Canary pine from about 1,000 m and laurel from 500 m: the forest type map's 4 km squares put pine on Anaga's laurels.
            case CANARY -> height >= 1000 ? wood(s, modded.mediterraneanForest, open(s, 45), 10, 0, Tree.OAK, false)
                    : height >= 500 ? wood(s, biomes.forest(), s.trees(), 0, 0, Tree.DARK_OAK, true)
                    // A palm takes nearly three of another tree's attempts to stand, so one column in ten is plenty.
                    : wood(s, modded.mediterraneanForest, open(s, rain < 300 ? 12 : 25), 0, 0, warm && roll % 10 == 0 ? Tree.JUNGLE : Tree.OAK, false);
            case GALAPAGOS -> height < 250 ? wood(s, biomes.forest(), open(s, 30), 0, 5, Tree.OAK, false)
                    : wood(s, biomes.jungle(), s.trees(), 0, 0, Tree.JUNGLE, true);
            case SOCOTRA -> wood(s, dry, open(s, 20), 0, 0, Tree.OAK, false);
            case ATLANTIC -> height >= 400 ? wood(s, biomes.jungle(), s.trees(), 0, 0, Tree.JUNGLE, true)
                    : wood(s, biomes.plains(), open(s, 20), 0, 0, Tree.OAK, false);
            // The few trees there are were planted, pines and spruces.
            case COLD -> wood(s, biomes.forest(), open(s, 8), 7, 0, Tree.OAK, false);
            case TREELESS -> trees(s, 0);
            case NONE -> s;
        };
    }

    private static Surface tropical(Surface s, double rain, int roll, Biomes biomes) {
        return rain >= WET ? wood(s, biomes.jungle(), s.trees(), 0, 0, roll < 85 ? Tree.JUNGLE : Tree.DARK_OAK, true)
                : wood(s, biomes.forest(), open(s, 45), 0, 0, Tree.OAK, false);
    }

    /** An open wood has no more than its number. */
    private static int open(Surface s, int most) { return Math.min(most, s.trees()); }

    /** The needleleaf roll's bound in percent: the forest type map's share, or {@code unknown} where it shows nothing. */
    private static int share(double needle, int unknown) { return needle < 0 ? unknown : (int) Math.round(100 * needle); }

    private static Surface wood(Surface s, Holder<Biome> biome, int trees, int spruce, int birch, Tree broadleaf, boolean ferns) {
        return new Surface(biome, s.top(), s.under(), trees, spruce, birch, s.grass(), s.flowers(), ferns, broadleaf, s.scrub());
    }

    /**
     * The regional tree of a kind, or null for vanilla's shape. Only species with the kind's own leaves, so far crowns
     * and near trees agree; no acacia and no savanna shape.
     *
     * @param warm   whether the climate lets palms grow
     * @param jungle whether the column is jungle; elsewhere the jungle kind is a palm, never a rainforest giant
     */
    @Nullable static RegionalTrees.Species species(Flora flora, Tree kind, boolean jungle, boolean sandy, boolean coastal, boolean lowland,
                                                   boolean warm, int chance) {
        return switch (kind) {
            case JUNGLE -> warm && (!jungle || sandy || coastal && chance < 40 || lowland && chance < 10) ? RegionalTrees.Species.PALM
                    : jungle && chance < 45 ? RegionalTrees.Species.RAINFOREST_CANOPY : null;
            case BIRCH -> flora.gums() ? RegionalTrees.Species.EUCALYPT : null;
            case SPRUCE -> switch (flora) {
                case CANARY -> chance < 25 ? RegionalTrees.Species.STONE_PINE : RegionalTrees.Species.BOREAL_PINE;
                case MADEIRA -> RegionalTrees.Species.STONE_PINE;
                // Japanese cedar's narrow spire.
                case AZORES -> RegionalTrees.Species.CYPRESS;
                // Planted pines among vanilla's spruces.
                case COLD -> chance < 40 ? RegionalTrees.Species.BOREAL_PINE : null;
                default -> null;
            };
            default -> null;
        };
    }
}
