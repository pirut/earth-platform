package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.Arrays;
import java.util.function.IntBinaryOperator;

/**
 * Forest v2's lowland rainforest canopy, from above a rough quilt of separate crowns: the ground is parted into cells of
 * about {@value #CELL} blocks, each with one point that holds one crown. A cell's crown is small, of the main canopy,
 * an emergent well above it, or missing, and has its own green; under the crowns stands a thin understorey. The same
 * cells answer for the trees up close and for the far crowns, so the two join.
 */
final class EarthRainforest {
    enum Crown { GAP, SMALL, CANOPY, EMERGENT }

    static final int CELL = 9;
    /** How far a cell's point keeps from its edges, so two points never touch. */
    private static final int INSET = 1;
    /** A surface's flower chance that says it is a rainforest cell's; its grass chance then says which part of one. */
    private static final int MARK = 337;
    /** A column between the cells' points: the understorey, and as the crowns' class marks, {@value #FIRST} on. */
    private static final int UNDER = 306, FIRST = 310;
    /** Tree attempts a chunk the understorey has, and a gap's scrub. */
    private static final int UNDER_ATTEMPTS = 1300, GAP_ATTEMPTS = 400;
    /** The most trees of a surface, so a point whose kind rarely plants still gets its crown. */
    private static final int FAR_TREES = 150;

    /** A cell's crown: its column, class and leaves. */
    record Cell(int x, int z, Crown crown, Tree leaves) {}

    private static final int CACHE = 1 << 10;

    private static final class Cache {
        long seed;
        final long[] keys = new long[CACHE];
        final Cell[] cells = new Cell[CACHE];
    }

    private static final ThreadLocal<Cache> CACHES = ThreadLocal.withInitial(Cache::new);

    private EarthRainforest() {}

    /**
     * The cell a column belongs to: that of the nearest point of the nine round it.
     *
     * @param roll a column's tree roll, in 65536ths: a cell's point is the inner column with the lowest, which the
     *             planter is surest to take.
     */
    static Cell at(long seed, int x, int z, IntBinaryOperator roll) {
        Cache cache = CACHES.get();
        if (cache.seed != seed) {
            cache.seed = seed;
            Arrays.fill(cache.cells, null);
        }
        int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
        Cell nearest = null;
        int best = Integer.MAX_VALUE;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            Cell cell = cell(cache, seed, cx + dx, cz + dz, roll);
            int off = (cell.x - x) * (cell.x - x) + (cell.z - z) * (cell.z - z);
            if (off < best) {
                best = off;
                nearest = cell;
            }
        }
        return nearest;
    }

    private static Cell cell(Cache cache, long seed, int cx, int cz, IntBinaryOperator roll) {
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        int slot = (cx & 31) << 5 | cz & 31;
        Cell cell = cache.cells[slot];
        if (cell != null && cache.keys[slot] == key) return cell;
        int px = 0, pz = 0, low = Integer.MAX_VALUE;
        for (int z = cz * CELL + INSET; z < (cz + 1) * CELL - INSET; z++)
            for (int x = cx * CELL + INSET; x < (cx + 1) * CELL - INSET; x++) {
                int at = roll.applyAsInt(x, z);
                if (at < low) {
                    low = at;
                    px = x;
                    pz = z;
                }
            }
        long hash = it.unimi.dsi.fastutil.HashCommon.mix(it.unimi.dsi.fastutil.HashCommon.mix(seed ^ 0x43414E4FL) + key);
        cell = new Cell(px, pz, crown((int) Math.floorMod(hash, 100)), leaves((int) Math.floorMod(hash >>> 24, 100)));
        cache.keys[slot] = key;
        cache.cells[slot] = cell;
        return cell;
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
     * @param wide  whether the surface is asked for a far voxel or a stand-in, which plant no understorey.
     * @param low   whether the place's measured canopy is too low for the taller crowns.
     * @param roll  the column's own tree roll, in 65536ths.
     */
    static Surface column(Surface surface, Cell cell, int x, int z, boolean wide, boolean low, int roll) {
        Crown crown = low && cell.crown != Crown.GAP ? Crown.SMALL : cell.crown;
        boolean point = x == cell.x && z == cell.z && crown != Crown.GAP;
        Tree kind;
        int trees, part;
        if (wide) {
            // A gap seen from afar is shadowed scrub, not bright grass between the crowns.
            kind = crown == Crown.GAP ? Tree.DARK_OAK : cell.leaves;
            trees = FAR_TREES;
            part = FIRST + crown.ordinal();
        } else if (point) {
            kind = cell.leaves;
            trees = roll * 100 / (256 * full(kind)) + 2;
            part = FIRST + crown.ordinal();
        } else {
            kind = Tree.JUNGLE;
            trees = (crown == Crown.GAP ? GAP_ATTEMPTS : UNDER_ATTEMPTS) / full(kind);
            part = UNDER;
        }
        return new Surface(surface.biome(), surface.top(), surface.under(), trees, 0, 0, part, MARK, surface.ferns(), kind, surface.scrub());
    }

    /** The planter's attempts per 100 trees of a kind, as {@code Trees.full}. */
    static int full(Tree kind) {
        return switch (kind) {
            case JUNGLE -> 24;
            case DARK_OAK, MANGROVE -> 12;
            case CHERRY -> 8;
            case AZALEA -> 6;
            default -> 9;
        };
    }

    static boolean marked(Surface surface) { return surface.flowers() == MARK && surface.grass() >= UNDER && surface.grass() < FIRST + 4; }

    /** The crown a marked surface's column is to grow or show, or null for the understorey between the points. */
    static Crown part(Surface surface) { return surface.grass() < FIRST ? null : Crown.values()[surface.grass() - FIRST]; }

    /** Blocks a far crown stands above its ground, as tall as the tree up close, varied by {@code roll} in 100. */
    static int height(Crown crown, int roll) {
        return switch (crown) {
            case GAP -> 3 + roll % 4;
            case SMALL -> 12 + roll % 5;
            case CANOPY -> 18 + roll % 7;
            case EMERGENT -> 28 + roll % 5;
        };
    }
}
