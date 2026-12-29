package io.earthplatform.minecraft.cubic.earth;

import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The surface of glaciers, and the bare soil of summer-dry country, in worlds with relief v3. Materials only.
 *
 * <p>Everything is a function of the column and the ground round it, so it is the same in any order and across any
 * border. Marks never lie finer than a far voxel can show: their width grows with the voxel while the share of the
 * ground they cover stays, so far terrain has the mean colour of the ground it stands for and does not speckle.
 */
final class MountainGround {
    private MountainGround() {}

    /** Smooth noise, about -1 to 1. */
    @FunctionalInterface interface Noise { double at(double x, double z); }

    private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState(), PALE_ICE = Blocks.CALCITE.defaultBlockState(),
            GREY_ICE = Blocks.DIORITE.defaultBlockState(), PACKED_ICE = Blocks.PACKED_ICE.defaultBlockState(), BLUE_ICE = Blocks.BLUE_ICE.defaultBlockState(),
            GRAVEL = Blocks.GRAVEL.defaultBlockState(), ANDESITE = Blocks.ANDESITE.defaultBlockState(), TUFF = Blocks.TUFF.defaultBlockState(),
            BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState(),
            GRASS = Blocks.GRASS_BLOCK.defaultBlockState();

    /** Directions, over half a turn, in which streaks are drawn; ground between two of them blends both. */
    private static final int DIRECTIONS = 16;
    private static final double[] COS = new double[DIRECTIONS], SIN = new double[DIRECTIONS];
    static {
        for (int k = 0; k < DIRECTIONS; k++) { COS[k] = Math.cos(Math.PI * k / DIRECTIONS); SIN[k] = Math.sin(Math.PI * k / DIRECTIONS); }
    }

    /**
     * Noise drawn out along a line: soft streaks {@code width} blocks across and {@code length} long, wider for wide
     * voxels. Turning the coordinates to the line itself would tear the noise wherever the line bends, far from the
     * origin by whole blocks for a hair of a turn, so only fixed directions are used and the nearest two blended.
     */
    static double streak(Noise noise, double x, double z, double alongX, double alongZ, double width, double length, int voxel) {
        double wide = Math.max(width, 2.5 * voxel), far = Math.max(length, 2 * wide);
        double turn = Math.atan2(alongZ, alongX) / Math.PI * DIRECTIONS;
        int first = Mth.floor(turn);
        double part = turn - first, near = 1 - part;
        return (near * drawn(noise, x, z, Math.floorMod(first, DIRECTIONS), wide, far) + part * drawn(noise, x, z, Math.floorMod(first + 1, DIRECTIONS), wide, far))
                / Math.sqrt(near * near + part * part);
    }

    private static double drawn(Noise noise, double x, double z, int k, double wide, double far) {
        return noise.at((x * COS[k] + z * SIN[k]) / far + 37.7 * k, (z * COS[k] - x * SIN[k]) / wide - 19.3 * k);
    }

    /**
     * What lies on a glacier.
     *
     * @param flowX   the unit direction the ice flows, with {@code flowZ}: straight down the broad slope
     * @param slope   that slope, rise per run
     * @param melt    0 well above the snow line, where the snow lies all summer, to 1 well below it, where the ice is bare
     * @param edge    1 beside the ground the glacier lies in, to 0 out on the ice
     * @param dark    whether the rock round it is young lava
     */
    static BlockState glacier(Noise noise, int x, int z, double flowX, double flowZ, double slope, double melt, double edge, boolean dark, int voxel) {
        // Crevasses open across the flow, where the ice steepens over a break; few show through the snow above.
        double open = Mth.clamp((slope - 0.08) / 0.4, 0, 1), across = streak(noise, x + 911.3, z - 377.1, -flowZ, flowX, 5, 60, voxel);
        double crevasse = 1.3 - 0.75 * open + 0.5 * (1 - melt);
        if (across > crevasse) return across > crevasse + 0.25 ? BLUE_ICE : PACKED_ICE;
        if (melt <= 0) return SNOW;
        // The last snow lies in long bands along the contour, more of it the nearer the snow line.
        double drift = streak(noise, x - 5021.7, z + 1733.9, -flowZ, flowX, 26, 210, voxel);
        if ((melt - 0.5) * 2.8 < drift) return SNOW;
        // Rock falls on the ice from its sides, and is carried down it in long lines to the snout.
        double streak = streak(noise, x, z, flowX, flowZ, 24, 700, voxel);
        if (streak + 2.1 * edge > 1.05 - 0.25 * melt) {
            double kind = noise.at(x / Math.max(9.0, 2.5 * voxel) + 71.3, z / Math.max(9.0, 2.5 * voxel) - 33.1);
            return dark ? kind < 0 ? TUFF : BASALT : kind < -0.2 ? ANDESITE : kind < 0.45 ? GRAVEL : TUFF;
        }
        // Clean ice is pale with thin blue bands down the flow, dirtier ice grey. The bands are a few blocks across and a
        // twentieth of the ice: wide voxels leave them out, which its mean colour hardly shows, rather than speckle with them.
        double fine = voxel >= 8 ? 0 : streak(noise, x + 217.9, z + 88.4, flowX, flowZ, 6, 130, voxel);
        if (fine > 0.7) return PACKED_ICE;
        double tone = 0.6 * streak - 0.4 * fine + 0.5 * noise.at(x / 170.0 - 9.7, z / 170.0 + 3.1);
        return tone > 0.55 - 0.55 * melt - 0.5 * edge ? GREY_ICE : PALE_ICE;
    }

    /**
     * Bare soil under summer-dry grass and scrub, where coarse dirt alone lay in broad sheets that read bright orange
     * in the sun: part of it is under grass after all, and the rest is grit, stones and brown earth.
     *
     * @param granite whether the rock under it is granite, which weathers to pale grey grit
     * @param cool    whether it is mountain ground, stonier than the lowlands
     * @param grassy  whether some of it may be grass
     * @param grain   a value in [0, 1) fixed for the column
     */
    static BlockState soil(Noise noise, int x, int z, boolean granite, boolean cool, boolean grassy, double grain, int voxel) {
        double wide = Math.max(34, 2.5 * voxel), clump = Math.max(6, 2.5 * voxel);
        double bare = 0.8 * noise.at(x / wide - 41.9, z / wide + 7.3) + 0.25 * noise.at(x / clump + 5.1, z / clump + 19.7) + (grain - 0.5) * 0.5;
        if (grassy && bare < (cool ? -0.05 : 0.12)) return GRASS;
        double kind = 0.5 + 0.42 * noise.at(x / clump + 63.7, z / clump - 12.1) + (grain * 7919 % 1 - 0.5) * 0.3;
        if (granite) return kind < (cool ? 0.45 : 0.3) ? GRAVEL : kind < (cool ? 0.62 : 0.4) ? ANDESITE : COARSE_DIRT;
        return kind < (cool ? 0.45 : 0.3) ? GRAVEL : kind < (cool ? 0.6 : 0.5) ? TUFF : COARSE_DIRT;
    }
}
