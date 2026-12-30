package io.earthplatform.minecraft.cubic.earth;

import net.minecraft.util.Mth;

/**
 * Whether a column of fresh water lies under ice in relief v3. The answer hangs on the climate at the column's own place
 * and its water's level, and on nothing else.
 *
 * <p>The world shows one season, so water is frozen only if it still is for most of the summer. How cold the year is does
 * not tell that alone: the lakes above Zermatt lie at a mean of -2 °C and are open from June, as their summers reach 7 °C.
 * So a summer decides, and one after a harder winter must be warmer, for it has thicker ice to melt first.
 *
 * <p>The few lakes right on the line are breaking up: over some tenths of a degree their ice lies in floes with leads
 * between them, sheets with holes on the cold side and lone floes on the warm one. The climate runs so evenly that this
 * takes kilometres, and it hides that a lake's level may step by a metre.
 */
final class LakeIce {
    /** Yearly mean over which no water is frozen, as in relief v2. */
    static final double COLD_YEAR = -2;
    /** The warmest quarter's mean that opens a lake, and how much more each degree of a year's mean below zero asks for. */
    static final double SUMMER = 4, HARDER_WINTER = 0.12;
    /** Degrees either side of the line past which there are no floes, or nothing but ice. Half that holds nearly all of them. */
    static final double BREAKUP = 0.4;
    /** Blocks across a floe, and across the bites in its edge. */
    private static final double FLOE = 96, BITE = 31;

    /** Open water, a floe among open water, or ice from shore to shore. */
    enum State { OPEN, FLOE, ICE }

    private LakeIce() {}

    /** Degrees by which a climate at the water's surface is too warm for ice that lasts most of the summer; under 0 it is frozen. */
    static double margin(double year, double warmest) {
        return Math.max(year - COLD_YEAR, warmest - SUMMER + HARDER_WINTER * Math.min(0, year));
    }

    /**
     * What lies on a column, given its {@link #margin}.
     *
     * @param river whether it is a river, whose current carries floes off: it opens at the line, once
     */
    static State state(MountainGround.Noise noise, int x, int z, double margin, boolean river, int voxel) {
        if (river || Math.abs(margin) >= BREAKUP) return margin < 0 ? State.ICE : State.OPEN;
        boolean ice = floe(noise, x, z, margin, voxel);
        // The tip of a hill or hollow in the noise can be one lone block: that is no floe and no lead.
        boolean lone = floe(noise, x + voxel, z, margin, voxel) != ice && floe(noise, x - voxel, z, margin, voxel) != ice
                && floe(noise, x, z + voxel, margin, voxel) != ice && floe(noise, x, z - voxel, margin, voxel) != ice;
        return ice != lone ? State.FLOE : State.OPEN;
    }

    private static boolean floe(MountainGround.Noise noise, int x, int z, double margin, int voxel) {
        // Voxels up to 16 blocks show the same floes. Wider ones could not, and take as large a share of ice in wider patches.
        double floe = voxel <= 16 ? FLOE : MountainGround.FAR_MARK * voxel, broad = noise.at(x / floe + 57.3, z / floe - 12.9);
        if (voxel < 8) {
            // The smaller a floe, the more ragged. The two are as spread together as the broad one alone, so shares agree.
            double bite = 0.3 + 0.2 * margin / BREAKUP;
            broad = ((1 - bite) * broad + bite * noise.at(x / BITE - 71.1, z / BITE + 38.6)) / Math.sqrt((1 - bite) * (1 - bite) + bite * bite);
        }
        return margin + BREAKUP * Mth.clamp(broad, -1, 1) < 0;
    }
}
