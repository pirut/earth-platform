package io.earthplatform.minecraft.cubic.earth;

import java.io.IOException;
import javax.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Relief v3's maps of dry country: what kind of rock its hills are, and how red and how bright its bare ground is from orbit. {@link EarthMaps}
 * gives one class of rock to a whole river basin, which calls the Canaries sandstone and Oman's ophiolite limestone, and its red ground takes
 * the dark pixels of lakes and coasts for red soil, as at Hoover Dam. Worlds pinned to those maps keep them, so these are files of their own.
 * {@code minecraft/scripts/DryGroundMaps.java} bakes them and says how each kind is told.
 */
final class DryMaps {
    /** What the hills are made of: limestone and other pale beds, tan beds, red beds, old volcanic rock, granite and its kin, gneiss and schist, young lava, and dunes that other maps take for rock. */
    static final int UNKNOWN = 0, PALE = 1, TAN = 2, RED = 3, VOLCANIC = 4, PLUTONIC = 5, METAMORPHIC = 6, LAVA = 7, DUNES = 8;

    static final String ATTRIBUTION = "Dry country's rock: Generalized Geology of the World, Geological Survey of Canada Open File 5529 (contains information licensed under the "
            + "Open Government Licence - Canada), Geologic Map of North America, USGS Data Series 424, both via Macrostrat (CC BY 4.0), and State Geologic Map Compilation, USGS Data Series 1052; "
            + "its tint and brightness: NASA Blue Marble and MODIS Water Mask, NASA GIBS";

    private static final Logger LOG = LoggerFactory.getLogger(DryMaps.class);

    private static final class Held { static final DryMaps MAPS = load(); }

    private final EarthMaps.Grid rock, tint, light;

    private DryMaps(EarthMaps.Grid rock, EarthMaps.Grid tint, EarthMaps.Grid light) { this.rock = rock; this.tint = tint; this.light = light; }

    /** The maps, read once from the mod's resources; null if they could not be read. */
    @Nullable static DryMaps get() { return Held.MAPS; }

    @Nullable private static DryMaps load() {
        try {
            return new DryMaps(EarthMaps.Grid.load("/earthplatform/bedrock.png"), EarthMaps.Grid.load("/earthplatform/drytint.png"), EarthMaps.Grid.load("/earthplatform/drylight.png"));
        } catch (IOException | RuntimeException e) {
            LOG.warn("Maps of dry country unavailable; its rock follows the coarser maps", e);
            return null;
        }
    }

    /** What the hills at a place are made of, or {@link #UNKNOWN} at sea, in green country and where no map knows. */
    int rock(double latitude, double longitude) { return rock.nearest(latitude, longitude); }

    /** How red the bare ground is, on {@link EarthMaps#red}'s scale, with water left out. */
    double red(double latitude, double longitude) { return tint.smooth(latitude, longitude) / 255.0; }

    /** How bright the ground is from orbit, 0 to 255: 35 to 80 for lava, 95 for varnished hills and gravel, 110 to 130 for stony plains, 150 and more for sand. */
    double light(double latitude, double longitude) { return light.smooth(latitude, longitude); }

    /** Whether a kind of rock is lava or ash, old or young. */
    static boolean volcanic(int rock) { return rock == VOLCANIC || rock == LAVA; }

    /** Whether a kind of rock lies in beds, as what little shows between dunes does. */
    static boolean bedded(int rock) { return rock == PALE || rock == TAN || rock == RED || rock == DUNES; }
}
