package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.play.EarthConfig;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import net.irisshaders.iris.Iris;
import net.minecraft.client.Minecraft;

/**
 * Photon's clouds at the Earth's cloud height. Photon sizes its sky for vanilla terrain: one block
 * is ten metres of cloud ({@code CLOUDS_SCALE} 10), so its cumulus deck at 1200 m sits about 120
 * blocks over sea level, on the lowlands and below every hill of a world at real height. In the
 * Earth the pack is loaded with its own options set to one metre a block and the cumulus base at
 * {@link EarthConfig#CLOUD_HEIGHT}, where the vanilla-style deck floats too. The altocumulus deck moves
 * up with it, and the cumulus is kept from growing with its height. Nothing in the pack is edited and
 * the player's saved options are left as they were. A player who set the scale or the cumulus base
 * keeps the pack's own clouds; any other cloud option they set is kept. Other worlds and other packs
 * are untouched; Iris reloads the pack when the player
 * moves between the Earth and another world.
 */
final class PhotonClouds {
    private static final String SCALE = "CLOUDS_SCALE", ALTITUDE = "CLOUDS_CUMULUS_ALTITUDE";
    private static final String THICKNESS = "CLOUDS_CUMULUS_THICKNESS", HIGH_ALTITUDE = "CLOUDS_ALTOCUMULUS_ALTITUDE",
            HIGH_THICKNESS = "CLOUDS_ALTOCUMULUS_THICKNESS", HIGH_COVERAGE = "CLOUDS_ALTOCUMULUS_COVERAGE";
    /** Whether the loaded pack was given the Earth's clouds. */
    private static boolean applied;
    /** The clouds the last reload was asked for, so a reload that can't change them is not repeated. */
    private static Boolean tried;
    /** The player's own values of the options, as their saved settings hold them (null: none saved). */
    private static final Map<String, String> saved = new HashMap<>();

    private PhotonClouds() {}

    private static boolean wanted() {
        var level = Minecraft.getInstance().level;
        return level != null && cloudHeight(level.dimension()) > 0;
    }

    /** The Earth's cloud height in a cubic world, or 0 for none or any other dimension. */
    private static int cloudHeight(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> key) {
        return Cubic.isCubic(key) ? EarthConfig.CLOUD_HEIGHT.get() : 0;
    }

    /** Iris's option changes for a pack it is about to load, with the Earth's clouds added in the Earth. */
    static Map<String, String> options(Map<String, String> changed) {
        var level = Minecraft.getInstance().level;
        return options(changed, level == null ? 0 : cloudHeight(level.dimension()));
    }

    /** The same for a cloud height (0: none), remembering the player's own values for {@link #toSave}. */
    static Map<String, String> options(Map<String, String> changed, int cloudHeight) {
        saved.clear();
        for (String key : new String[] {SCALE, ALTITUDE, THICKNESS, HIGH_ALTITUDE, HIGH_THICKNESS, HIGH_COVERAGE}) {
            saved.put(key, changed.get(key));
        }
        Map<String, String> earth = earth(changed, cloudHeight);
        applied = earth != changed;
        return earth;
    }

    /**
     * The player's options with the Earth's clouds added, or {@code changed} itself when there is no
     * cloud height or the player set the scale or the cumulus base. Photon makes a deck's thickness a
     * share of its altitude, so the cumulus share shrinks to keep the 1,200 m the pack gives it.
     */
    static Map<String, String> earth(Map<String, String> changed, int cloudHeight) {
        if (cloudHeight <= 0 || changed.get(SCALE) != null || changed.get(ALTITUDE) != null) return changed;
        Map<String, String> earth = new HashMap<>(changed);
        earth.put(SCALE, "1.0");
        String base = altitude(cloudHeight);
        earth.put(ALTITUDE, base);
        float metres = Float.parseFloat(base);
        earth.putIfAbsent(THICKNESS, String.format(Locale.ROOT, "%.2f", Math.min(2.0F, 1200.0F / metres)));
        // Above the cumulus: at 5,000 m, or the pack's own 2,000 m over the base where that is higher.
        earth.putIfAbsent(HIGH_ALTITUDE, altitude(Math.max(5000, (int) metres + 2000)));
        earth.putIfAbsent(HIGH_THICKNESS, "0.10");
        earth.putIfAbsent(HIGH_COVERAGE, "0.75");
        return earth;
    }

    /** Photon's cumulus heights run in 100 m steps from 400 to 10,000 m. */
    static String altitude(int metres) {
        int stepped = Math.max(400, Math.min(10_000, Math.round(metres / 100.0F) * 100));
        return stepped + ".0";
    }

    /** The options Iris saves after a load, with the player's own cloud options put back. */
    static Properties toSave(Properties properties) {
        if (!applied) return properties;
        for (var entry : saved.entrySet()) {
            if (entry.getValue() == null) properties.remove(entry.getKey());
            else properties.setProperty(entry.getKey(), entry.getValue());
        }
        return properties;
    }

    /** Each client tick: reloads the pack when the world it was loaded for needs other clouds. */
    static void tick() {
        var pack = Iris.getCurrentPack();
        boolean photon = pack.isPresent() && pack.get().getShaderPackOptions().getOptionSet().getStringOptions().containsKey(SCALE);
        if (!photon || Minecraft.getInstance().level == null) return;
        boolean want = wanted() && saved.get(SCALE) == null && saved.get(ALTITUDE) == null;
        if (want == applied) { tried = null; return; }
        if (Boolean.valueOf(want).equals(tried)) return;
        tried = want;
        try {
            Iris.reload();
        } catch (Exception failure) {
            EarthPlatformMod.LOGGER.warn("Could not reload the shader pack for the Earth's clouds", failure);
        }
    }
}
