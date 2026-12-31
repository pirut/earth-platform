package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;

/**
 * Forest v2's lowland rainforest canopy, from above a rough quilt of separate crowns: the ground is parted into cells of
 * about {@value #CELL} blocks, each with one point that holds one crown. A cell's crown is small, of the main canopy,
 * an emergent well above it, or missing, and has its own green; under the crowns stands a thin understorey. The same
 * cells answer for the trees up close and for the far crowns, so the two join.
 *
 * <p>A column says what it is of a cell in its surface's {@link Surface#stand}, which nothing else sets, and keeps the
 * forest's own ground plants.
 */
final class EarthRainforest {
    enum Crown { GAP, SMALL, CANOPY, EMERGENT }

    static final int CELL = 9;
    /** How far a cell's point keeps from its edges, so two points never touch. */
    private static final int INSET = 1;
    /** Set in a surface's mark between the cells' points, where only the understorey grows. */
    private static final int UNDER = 8;
    /** The most trees of the understorey's surface and of a gap's: enough for the floor to stay shaded. */
    private static final int UNDER_TREES = 54, GAP_TREES = 50;

    /** A cell's crown: its point's column, class and leaves. */
    record Cell(int x, int z, Crown crown, Tree leaves) {}

    private EarthRainforest() {}

    /** The cell a column belongs to: that of the nearest point of the nine round it. */
    static Cell at(long seed, int x, int z) {
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL), nx = 0, nz = 0, best = Integer.MAX_VALUE;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            long hash = hash(seed, cx + dx, cz + dz);
            int ax = point(cx + dx, hash >>> 32) - x, az = point(cz + dz, hash >>> 44) - z;
            if (ax * ax + az * az < best) {
                best = ax * ax + az * az;
                nx = cx + dx;
                nz = cz + dz;
            }
        }
        long hash = hash(seed, nx, nz);
        return new Cell(point(nx, hash >>> 32), point(nz, hash >>> 44), crown((int) Math.floorMod(hash, 100)),
                leaves((int) Math.floorMod(hash >>> 16, 100)));
    }

    /** Whether a column is a cell's point with a crown to hold, were it rainforest. */
    static boolean point(long seed, int x, int z) {
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        long hash = hash(seed, cx, cz);
        return x == point(cx, hash >>> 32) && z == point(cz, hash >>> 44) && crown((int) Math.floorMod(hash, 100)) != Crown.GAP;
    }

    private static long hash(long seed, int cx, int cz) {
        return it.unimi.dsi.fastutil.HashCommon.mix(
                it.unimi.dsi.fastutil.HashCommon.mix(seed ^ 0x43414E4FL) + ((long) cx << 32 | cz & 0xFFFFFFFFL));
    }

    private static int point(int cell, long roll) {
        return cell * CELL + INSET + (int) Math.floorMod(roll & 0xFFF, (long) (CELL - 2 * INSET));
    }

    static Crown crown(int roll) {
        return roll < 7 ? Crown.GAP : roll < 34 ? Crown.SMALL : roll < 92 ? Crown.CANOPY : Crown.EMERGENT;
    }

    /** Which green a crown is. Jungle, dark oak and mangrove leaves take the biome's bright tint; the rest are duller. */
    static Tree leaves(int roll) {
        return roll < 34 ? Tree.JUNGLE : roll < 56 ? Tree.SPRUCE : roll < 72 ? Tree.AZALEA : roll < 83 ? Tree.DARK_OAK
                : roll < 93 ? Tree.MANGROVE : Tree.BIRCH;
    }

    /**
     * A rainforest surface as one column of a cell has it.
     *
     * @param wide whether the surface is asked for a far voxel or a stand-in, which plant no understorey.
     * @param low  whether the place's measured canopy is too low for the taller crowns.
     */
    static Surface column(Surface surface, Cell cell, int x, int z, boolean wide, boolean low) {
        Crown crown = low && cell.crown != Crown.GAP ? Crown.SMALL : cell.crown;
        boolean whole = wide || x == cell.x && z == cell.z && crown != Crown.GAP;
        Tree kind;
        int trees;
        if (whole) {
            // A gap seen from afar is shadowed scrub, not bright grass between the crowns.
            kind = crown == Crown.GAP ? Tree.DARK_OAK : cell.leaves;
            trees = Math.max(11, surface.trees());
        } else {
            // A gap's scrub is azaleas, which take few of their attempts: thin, over a floor still shaded.
            kind = crown == Crown.GAP ? Tree.AZALEA : Tree.JUNGLE;
            trees = Math.min(surface.trees(), crown == Crown.GAP ? GAP_TREES : UNDER_TREES);
        }
        return new Surface(surface.biome(), surface.top(), surface.under(), trees, 0, 0, surface.grass(), surface.flowers(),
                surface.ferns(), kind, surface.scrub(), 1 + crown.ordinal() | (whole ? 0 : UNDER));
    }

    static boolean marked(Surface surface) { return surface.stand() != 0; }

    /** Whether a marked surface holds a crown, rather than the understorey between the points. */
    static boolean whole(Surface surface) { return surface.stand() != 0 && (surface.stand() & UNDER) == 0; }

    /** The crown a marked surface's column is to grow or show, or null for the understorey between the points. */
    static Crown part(Surface surface) { return whole(surface) ? Crown.values()[surface.stand() - 1] : null; }
}
