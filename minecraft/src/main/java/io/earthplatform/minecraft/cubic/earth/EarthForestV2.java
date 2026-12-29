package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What worlds pinned to {@code earth.forest=v2} add to {@link EarthForestRules}: clearings inside mapped forest where
 * the canopy height map shows open ground, and a tree line from summer warmth and measured height.
 *
 * <p>The land cover map calls ground forest from about a tenth tree cover, and v1 grows trees on all of it. It reads the
 * canopy map too, but as the tallest of nine readings 16 blocks apart, which is right for how tall a tree stands and
 * hides any clearing under about 50 blocks. Here the readings round the column alone decide whether trees stand at all.
 *
 * <p>Pure rules: the same column gives the same answer whoever asks, at every level that has a reading.
 */
final class EarthForestV2 {
    private EarthForestV2() {}

    /** Mean of the warmest quarter, in °C, under which no tree grows. Real tall trees reach down to about 7. */
    static final double TREE_LINE_WARMEST = 6;
    /** Mean of the warmest quarter up to which low growth on a mountain is dwarf shrub rather than young forest. */
    static final double DWARF_WARMEST = 11;
    /** Metres above the sea from which cool low growth is a mountain's, and the yearly mean of permafrost country, whose low larch is forest. */
    static final double DWARF_HEIGHT = 1000, DWARF_MEAN = -4;
    /** Canopy readings, in metres: under {@code BARE} nothing stands, under {@code OPEN} no trees do, from {@code FULL} it is forest. */
    static final double BARE = 1, OPEN = 3, FULL = 5;
    /** Steepness from which a low reading is as likely shade as open ground, as on Milford Sound's walls. */
    static final double SHADED_STEEP = 0.8;
    /** Tallest a tree aims to stand where the taiga reads under {@link #OPEN}, in metres. */
    static final double LOW_FOREST_HEIGHT = 4;

    /** Yearly mean, in °C, under which a dry-summer climate's forest is mountain conifers, as {@link EarthGenerator} grows it. */
    static final double CONIFER_MEAN = 12;

    /** What stands on ground the land cover maps as forest. */
    enum Stand {
        /** Trees, as thick as {@link EarthForestV2#density} says. */
        FOREST,
        /** Grass or open boreal ground with no trees. */
        CLEARING,
        /** The belt of dwarf pine and shrub over a mountain's last trees. */
        DWARF
    }

    /** Whether summers are too cool for any tree, whatever the maps say. */
    static boolean aboveTreeLine(EarthGenerator.Local local) { return local.warmest() < TREE_LINE_WARMEST; }

    /**
     * What stands on a column mapped as forest.
     *
     * @param reading the canopy round the column in metres, not the tallest near it; negative where unknown
     * @param metres  the ground's height above the sea
     */
    static Stand stand(double reading, double steep, double metres, EarthGenerator.Local local) {
        if (aboveTreeLine(local)) return Stand.CLEARING;
        if (reading < 0 || reading >= OPEN || steep > SHADED_STEEP) return Stand.FOREST;
        double under = clearsUnder(local);
        if (under > 0 && reading >= BARE && dwarfClimate(metres, local)) return Stand.DWARF;
        return reading < under ? Stand.CLEARING : Stand.FOREST;
    }

    /** How much of a forest's usual trees stand at a reading, 0.5 to 1. */
    static double density(double reading) {
        return reading < 0 || reading >= FULL ? 1 : reading <= OPEN ? 0.5 : 0.5 + 0.5 * (reading - OPEN) / (FULL - OPEN);
    }

    /**
     * The reading, in metres, under which a climate's mapped forest is a clearing. Forest that is thin or low by nature often
     * reads under {@link #OPEN} and is thinned there instead: larch and spruce in the cold, and savanna woodland, holm oak and
     * maquis where a dry season is long. Over 4 km squares that was 45% of the mapped forest in Yakutia, 42% in a Spanish
     * dehesa and 11 to 41% in the cerrado. Desert and steppe woods read bare even where they stand, so they never clear.
     */
    static double clearsUnder(EarthGenerator.Local local) {
        return switch (local.zone()) {
            case SUBARCTIC, SUBPOLAR_OCEANIC, TUNDRA, ICE, TROPICAL_DRY -> BARE;
            case HOT_DESERT, COLD_DESERT, HOT_STEPPE, COLD_STEPPE -> 0;
            // Dry-summer mountains, as the Cascades, carry dense conifers with real meadows between.
            case MEDITERRANEAN -> local.temperature() < CONIFER_MEAN ? OPEN : BARE;
            default -> OPEN;
        };
    }

    static boolean cold(ClimateZone zone) {
        return zone == ClimateZone.SUBARCTIC || zone == ClimateZone.SUBPOLAR_OCEANIC || zone == ClimateZone.TUNDRA || zone == ClimateZone.ICE;
    }

    /** Cool summers on a mountain, not the taiga's northern edge, where low larch and spruce are the real forest. */
    static boolean dwarfClimate(double metres, EarthGenerator.Local local) {
        return metres > DWARF_HEIGHT && local.temperature() > DWARF_MEAN && local.warmest() <= DWARF_WARMEST;
    }

    /** A forest's surface with its trees thinned; every tree stays possible, and nothing else changes. */
    static Surface thinned(Surface s, double density) {
        return density >= 1 || s.trees() <= 0 ? s : withTrees(s, Math.max(1, (int) Math.round(s.trees() * density)));
    }

    static Surface treeless(Surface s) { return s.trees() == 0 ? s : withTrees(s, 0); }

    private static Surface withTrees(Surface s, int trees) {
        return new Surface(s.biome(), s.top(), s.under(), trees, s.spruce(), s.birch(), s.grass(), s.flowers(), s.ferns(), s.broadleaf(), s.scrub());
    }

    /**
     * The dwarf belt's ground. <b>The low dwarf pine shape plugs in here</b>, as this surface's trees; until there is one,
     * the belt is grass and ferns.
     */
    static Surface dwarfBelt(ModdedBiomes modded, BlockState grass, BlockState dirt) {
        return new Surface(modded.firClearing, grass, dirt, 0, 0, 0, 320, 330, true);
    }

    /** How tall trees aim to stand, in metres, given the tallest reading near them and the one round them: low in thin taiga. */
    static double height(double tallest, double reading, double steep, EarthGenerator.Local local) {
        boolean low = reading >= 0 && reading < OPEN && steep <= SHADED_STEEP && cold(local.zone());
        return low ? Math.min(tallest, LOW_FOREST_HEIGHT) : tallest;
    }
}
