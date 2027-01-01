package io.earthplatform.minecraft.cubic.earth;

import java.util.function.DoublePredicate;

/** Earth shore v1 physical rules. No world state, coordinate lists, clocks or new data sources. */
final class ShoreRules {
    private ShoreRules() {}

    enum Bed { SAND, GRAVEL, CLAY, MUD, ROCK, REEF }

    /** Refine a detected land edge to one sixteenth of its sampling interval; open rays do not win. */
    static double edgeDistance(double inner, double outer, DoublePredicate water) {
        if (water.test(outer)) return Double.POSITIVE_INFINITY;
        if (!water.test(inner)) return inner;
        for (int i = 0; i < 4; i++) {
            double middle = (inner + outer) * 0.5;
            if (water.test(middle)) inner = middle; else outer = middle;
        }
        return (inner + outer) * 0.5;
    }

    /** A one-block margin, then a 1:6 shelf. Bed texture cannot dig a deep hole at the bank. */
    static int lakeDepth(double distance, double noise, double cap, int maximum) {
        distance = Math.max(0, distance);
        double base = Math.min(1 + distance / 6, cap);
        double texture = Math.max(-1, Math.min(1, noise))
                * Math.min(2, Math.min(distance / 12, Math.max(0, base - 1) * 0.2));
        int limit = Math.max(1, Math.min(maximum, (int) Math.round(cap)));
        return Math.max(1, Math.min(limit, (int) Math.round(base + texture)));
    }

    /**
     * What lies on the floor of a harbour or an estuary in place of {@code bed}: wide fields of mud with a little gravel and clay, and the
     * sand that was there in places, most of them in the shallows, where the waves wash the mud away.
     *
     * @param mud 0 in clean water to 1
     * @param broad noise from -1 to 1 as wide as the fields
     * @param patch narrower noise
     * @param grain the finest, which frays their edges
     */
    static Bed silt(Bed bed, int depth, double mud, double broad, double patch, double grain) {
        if (0.75 * broad + 0.35 * patch + 0.2 * grain > 1.85 * mud - 1.2 - 0.1 * Math.max(0, 5 - depth)) return bed;
        return 0.8 * patch + 0.4 * grain > -0.65 ? Bed.MUD : grain > -0.35 ? Bed.GRAVEL : Bed.CLAY;
    }

    /** Habitat, not a claim of surveyed reef locations. Coral needs warm, shallow, gently sloping sea. */
    static Bed bed(boolean salt, int depth, double temperature, double slope, double patch) {
        if (slope > 1.2) return Bed.ROCK; // exposed falls and submerged cliffs
        if (temperature < 4 || slope > 0.45) return Bed.GRAVEL;
        if (salt) {
            if (temperature > 22 && depth >= 3 && depth <= 12 && slope < 0.25 && patch > 0.48) return Bed.REEF;
            if (depth <= 24) return Bed.SAND;
            return depth > 60 && patch > 0.1 ? Bed.CLAY : Bed.GRAVEL;
        }
        if (depth <= 2) return temperature > 20 && patch > -0.3 ? Bed.MUD : Bed.SAND;
        if (patch > 0.15) return Bed.MUD;
        return patch < -0.25 ? Bed.CLAY : Bed.GRAVEL;
    }
}
