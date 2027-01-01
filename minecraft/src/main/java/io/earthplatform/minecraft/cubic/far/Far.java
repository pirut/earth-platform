package io.earthplatform.minecraft.cubic.far;

import java.util.function.LongConsumer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Far terrain as a voxel pyramid, the way Voxy draws distance: level L holds 16^3-voxel sections
 * whose voxels are 2^L blocks, stacked in columns. Every level keeps a square of columns around
 * the player and the next finer level replaces its middle, so voxels grow with distance. With the
 * default detail each level reaches about 370 of its voxels from the player before the next
 * coarser one takes over, so a voxel never covers more than a few pixels, as Voxy aims for, and
 * the coarsest level (256-block voxels) reaches about 94 km of blocks, so a range like the Alaska
 * Range can stand on the horizon from 40 km away even where the map stretches each kilometre over
 * nearly two thousand blocks.
 *
 * <p>Each voxel column of a far column also carries a drop: how far its whole stack sits below the
 * voxel grid, so the top of its ground or water lands at the real height instead of a voxel
 * boundary, as Distant Horizons keeps exact heights. A water voxel's level property can still say
 * how full it is (level k above 0 fills the bottom (16 - k) / 16 of the voxel), for water that
 * stands lower than the column's top.
 */
public final class Far {
    public static final int MIN_LEVEL = 1, MAX_LEVEL = 8, SIZE = 16;
    /**
     * The finest level of all: voxels of one block, so a column is the blocks of a 16 by 16 block column as
     * the generator makes them, and edits fold in whole. The rings round the player stop at {@link #MIN_LEVEL},
     * where the game's own blocks take over; only a zoomed view asks for these (see {@code FarZoom}), so
     * through a spyglass or a zoom mod distant ground ends up block for block, at block textures, as it is.
     */
    public static final int FINEST_LEVEL = 0;
    /** The detail when nothing sets it: about 94 km. */
    public static final int DEFAULT_DETAIL = 11;
    /** Most detail the normal settings reach, in {@link #hole} columns: 24 is about 201 km. */
    public static final int NORMAL_DETAIL = 24;
    /**
     * Most detail at all, for the extreme distances past {@link #NORMAL_DETAIL}: 48 is about 397 km.
     * Past {@link #DEFAULT_DETAIL} only the coarsest level grows (see {@link #sharpness}).
     */
    public static final int MAX_DETAIL = 48;
    /** The {@link #outer()} of the default detail: the coarsest columns past it are those a farther distance adds. */
    public static final int DEFAULT_OUTER = 2 * DEFAULT_DETAIL + 1;
    /** Widest middle any sharpness gives a level, in its own columns. */
    public static final int MAX_HOLE = 48;
    /**
     * Widest middle level 1 gives level 0 ({@link #FINEST_LEVEL}) around the player, in level-1 columns:
     * 12 caps the 1x1x1 block ring at ~400 m (25 chunks) even on extreme sharpness, {@code -Dearthplatform.far.blockHole}.
     */
    public static final int MAX_BLOCK_HOLE = Math.clamp(Integer.getInteger("earthplatform.far.blockHole", 12), 6, 16);
    /**
     * The detail: how far the coarsest level reaches. It starts from
     * {@code -Dearthplatform.far.detail} (4 to 48, default 11; past 24 is the extreme range) and
     * changes while playing (see {@link #detail(int)}).
     */
    private static volatile int detail = Math.clamp(Integer.getInteger("earthplatform.far.detail", DEFAULT_DETAIL), 4, MAX_DETAIL);
    /** The sharpness last set (see {@link #sharpness}), kept so a new detail scales the same way. */
    private static volatile double scale = 1.0;
    /**
     * Half-width, in columns, of the middle of each level that the next finer level takes over:
     * how many voxels each level keeps before coarser ones take over, so how many pixels a voxel
     * covers on screen. It follows the detail up to {@link #DEFAULT_DETAIL} only, so a farther distance moves the
     * edge and nothing else; the sharpness setting scales it (see {@link #sharpness}), which leaves the reach as it is.
     */
    private static volatile int hole = Math.min(detail, DEFAULT_DETAIL);

    public static int detail() { return detail; }

    /** Half-width of the coarsest level's square, in its columns. */
    public static int outer() { return outer(detail); }

    private static int outer(int detail) { return 2 * detail + 1; }

    /** The widest {@link #outer} any detail gives. */
    public static final int MAX_OUTER = 2 * MAX_DETAIL + 1;

    public static int hole() { return hole; }

    /**
     * Sets the detail while playing: the coarsest level's square grows or shrinks at once and the
     * levels inside it follow as the sharpness last set scales them. Whoever keeps columns asks
     * {@link #outer} again as it goes (the client's renderer every plan and walk), so a change
     * shows as columns coming in or dropping away, as when the player moves.
     */
    public static synchronized void detail(int value) {
        detail = Math.clamp(value, 4, MAX_DETAIL);
        sharpness(scale);
    }

    /** The sharpness choices past this scale are the extreme ones (see {@link #sharpness}). */
    public static final double EXTREME_SCALE = 2.0;

    /**
     * Scales the detail by {@code scale}: below 1 coarser levels take over closer, for speed, above
     * 1 every finer level keeps more columns, so the land looks sharper further out. The normal
     * choices scale the detail, but no more of it than {@link #DEFAULT_DETAIL}: a distance past that only adds
     * rings to the coarsest level, which it keeps at least one of. They give at most {@link #NORMAL_DETAIL}. The
     * extreme ones, past {@link #EXTREME_SCALE}, scale the default detail at every distance; a level's square is
     * then cut to its parent's middle, and the coarsest level still keeps its outer ring (see {@link #hole(int)}).
     * The server's slack covers every value.
     */
    public static synchronized void sharpness(double scale) {
        Far.scale = scale;
        hole = hole(scale, detail);
    }

    /** The {@link #hole} a sharpness scale gives at a detail. */
    public static int hole(double scale, int detail) {
        return scale > EXTREME_SCALE
                ? Math.clamp(Math.round(DEFAULT_DETAIL * scale), NORMAL_DETAIL + 1, MAX_HOLE)
                : Math.clamp(Math.round(Math.min(detail, DEFAULT_DETAIL) * scale), 4, Math.min(outer(detail) - 1, NORMAL_DETAIL));
    }

    /**
     * How far a request may stray from the player, in columns of its level, before the server
     * ignores it; covers every detail and sharpness setting, including a level 7 square up to
     * 2 * {@link #MAX_OUTER} columns across. It was 51 before the extreme settings.
     */
    public static final int SLACK = 2 * Math.max(MAX_HOLE, MAX_OUTER) + 3;
    /** Drops are kept in 1/256ths of a block. */
    public static final int DROP_UNIT = 256;
    /** Levels whose voxels are small enough (16 blocks or less) to show what players built. */
    public static final int EDIT_LEVELS = 4;
    /** Most sections one column may hold. */
    public static final int MAX_SECTIONS = 64;
    /**
     * The levels a generator may make quick stand-ins for, from this one up: all of them, so the
     * whole far view stands seconds after arriving somewhere new, each ring at its own detail,
     * and sharpens in place as the real columns come. {@code -Dearthplatform.far.previewLevel=7}
     * keeps them to the two coarsest levels, the horizon, as they first were.
     */
    /** The two coarsest levels, whose stand-ins come first and whole, middles too: a backdrop for the whole view within a second. */
    public static final int BACKDROP_LEVEL = MAX_LEVEL - 1;
    public static final int PREVIEW_LEVEL = Math.clamp(Integer.getInteger("earthplatform.far.previewLevel", MIN_LEVEL), MIN_LEVEL, MAX_LEVEL);

    private Far() {}

    /**
     * A place worth more than the ground round it, as a statue or a sign on a hill: within {@code radius} blocks of it the far
     * terrain is {@code finer} levels finer than its distance alone makes it, down to {@link #MIN_LEVEL}. Every level more is
     * four times the columns there, so a sight is only as wide as the thing itself.
     */
    public record Sight(int x, int z, int radius, int finer) {
        /** The widest and the finest a sight may be. */
        public static final int MAX_RADIUS = 512, MAX_FINER = 3;
        public Sight {
            radius = Math.clamp(radius, 0, MAX_RADIUS);
            finer = Math.clamp(finer, 0, MAX_FINER);
        }
    }

    /** Distance to the nearest edge of the coarsest level's square, in blocks. */
    public static float reach() { return outer() * (float) width(MAX_LEVEL); }

    public static int voxel(int level) { return 1 << level; }
    public static int width(int level) { return SIZE << level; }
    /** Column (or section) coordinate holding a block coordinate. */
    public static int column(int block, int level) { return block >> (level + 4); }

    public static long key(int level, int x, int z) {
        return (long) level << 60 | (x & 0x3FFFFFFFL) << 30 | (z & 0x3FFFFFFFL);
    }
    public static int level(long key) { return (int) (key >>> 60); }
    public static int x(long key) { return (int) (key << 4 >> 34); }
    public static int z(long key) { return (int) (key << 34 >> 34); }
    public static boolean valid(long key) { int level = level(key); return level >= FINEST_LEVEL && level <= MAX_LEVEL; }

    /** Height of a still water block's surface within it, as the block renderer draws it. */
    public static final float WATER_SURFACE = 8.0F / 9.0F;

    /** A water voxel whose bottom {@code blocks} of {@code voxel} are under water, or null when too little is to show. */
    public static BlockState water(float blocks, int voxel) {
        int sixteenths = Math.min(16, Math.round(blocks * 16.0F / voxel));
        return sixteenths <= 0 ? null : Water.FILLED[sixteenths];
    }

    /** How much of a voxel's height a state fills: all of it, except for part-filled liquid voxels. */
    public static float fill(BlockState state) {
        if (!(state.getBlock() instanceof LiquidBlock)) return 1.0F;
        int level = state.getValue(LiquidBlock.LEVEL);
        return level == 0 || level > 15 ? 1.0F : (16 - level) / 16.0F;
    }

    private static final class Water {
        static final BlockState[] FILLED = new BlockState[17];
        static {
            for (int sixteenths = 1; sixteenths <= 16; sixteenths++) {
                FILLED[sixteenths] = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 16 - sixteenths & 15);
            }
        }
    }

    /** Every column kept around a block position, coarsest first, including the middles finer levels replace. */
    public static void around(int bx, int bz, LongConsumer out) { around(bx, bz, MIN_LEVEL, out); }

    /** The same down to level {@code finest} only, as for a player too high or fast for the finer ones to matter or keep up. */
    public static void around(int bx, int bz, int finest, LongConsumer out) { around(bx, bz, finest, Far.hole, out); }

    /** The same with the middles {@code hole} (see {@link #hole()}) leaves, read once by a caller that also asks {@link #kept}. */
    public static void around(int bx, int bz, int finest, int hole, LongConsumer out) { around(bx, bz, finest, hole, outer(), out); }

    /** The same with the coarsest level's half-width (see {@link #outer()}) read once by the caller too. */
    public static void around(int bx, int bz, int finest, int hole, int outer, LongConsumer out) {
        new Window(bx, bz, finest, hole, outer).forEach(out);
    }

    /** The exact square at each level of a single plan, including clipped outer rings.
     * Compute it once instead of walking in from the root for every zoom child. */
    public static final class Window {
        private final int finest;
        private final int[] edges = new int[4 * (MAX_LEVEL + 1)];

        public Window(int bx, int bz, int finest, int hole, int outer) {
            this.finest = finest;
            int minX = 0, minZ = 0, maxX = 0, maxZ = 0;
            for (int level = MAX_LEVEL; level >= finest; level--) {
                if (level == MAX_LEVEL) {
                    int px = column(bx, level), pz = column(bz, level);
                    minX = px - outer; maxX = px + outer; minZ = pz - outer; maxZ = pz + outer;
                } else {
                    // The children of the coarser level's middle, as far as the coarser level reaches.
                    int h = hole(level + 1, hole, outer), px = column(bx, level + 1), pz = column(bz, level + 1);
                    minX = 2 * Math.max(minX, px - h); maxX = 2 * Math.min(maxX, px + h) + 1;
                    minZ = 2 * Math.max(minZ, pz - h); maxZ = 2 * Math.min(maxZ, pz + h) + 1;
                }
                int at = level * 4;
                edges[at] = minX;
                edges[at + 1] = maxX;
                edges[at + 2] = minZ;
                edges[at + 3] = maxZ;
            }
        }

        public boolean contains(long key) {
            int level = level(key);
            if (level < finest || level > MAX_LEVEL) return false;
            int at = level * 4, x = x(key), z = z(key);
            return x >= edges[at] && x <= edges[at + 1] && z >= edges[at + 2] && z <= edges[at + 3];
        }

        public void forEach(LongConsumer out) {
            for (int level = MAX_LEVEL; level >= finest; level--) {
                int at = level * 4;
                for (int z = edges[at + 2]; z <= edges[at + 3]; z++)
                    for (int x = edges[at]; x <= edges[at + 1]; x++) out.accept(key(level, x, z));
            }
        }
    }

    /**
     * Whether {@link #around(int, int, int, int, LongConsumer)} gives a key: its level's square
     * worked out as that does, without going over the columns.
     */
    public static boolean kept(long key, int bx, int bz, int finest, int hole) { return kept(key, bx, bz, finest, hole, outer()); }

    public static boolean kept(long key, int bx, int bz, int finest, int hole, int outer) {
        int at = level(key);
        if (at < finest || at > MAX_LEVEL) return false;
        int minX = 0, minZ = 0, maxX = 0, maxZ = 0;
        for (int level = MAX_LEVEL; level >= at; level--) {
            if (level == MAX_LEVEL) {
                int px = column(bx, level), pz = column(bz, level);
                minX = px - outer; maxX = px + outer; minZ = pz - outer; maxZ = pz + outer;
            } else {
                int h = hole(level + 1, hole, outer), px = column(bx, level + 1), pz = column(bz, level + 1);
                minX = 2 * Math.max(minX, px - h); maxX = 2 * Math.min(maxX, px + h) + 1;
                minZ = 2 * Math.max(minZ, pz - h); maxZ = 2 * Math.min(maxZ, pz + h) + 1;
            }
        }
        int x = x(key), z = z(key);
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    /** The middle a level gives the next finer one, in its own columns. */
    public static int hole(int level) { return hole(level, Far.hole, outer()); }

    /**
     * The coarsest level always keeps its outer ring: with an extreme sharpness the finer levels
     * would otherwise cover it all, and while their many columns came in, the horizon and the
     * square's corners stood empty. Level 1 caps its middle at {@link #MAX_BLOCK_HOLE} so automatic
     * single-block ({@link #FINEST_LEVEL}) columns right outside near chunks stay bounded at every sharpness.
     */
    public static int hole(int level, int hole, int outer) {
        if (level == MAX_LEVEL) return Math.min(hole, outer - 1);
        if (level == MIN_LEVEL) return Math.min(hole, MAX_BLOCK_HOLE);
        return hole;
    }

    /**
     * The columns a distance past the default adds around a position: those in their level's square at {@code outer}
     * which that level's square at the default distance does not hold. The coarsest level's alone with the normal
     * sharpness choices; the extreme ones widen the level under it too. None at the default distance or less.
     */
    public static java.util.function.LongPredicate added(int bx, int bz, int finest, int hole, int outer) {
        if (outer <= DEFAULT_OUTER) return key -> false;
        Window all = new Window(bx, bz, finest, hole, outer), usual = new Window(bx, bz, finest, hole, DEFAULT_OUTER);
        return key -> all.contains(key) && !usual.contains(key);
    }

    /** True for the middle columns of a level around a position, which the next finer level draws instead. */
    public static boolean refined(int level, int x, int z, int bx, int bz) { return refined(level, x, z, bx, bz, MIN_LEVEL); }

    /** The same when level {@code finest} is the finest one drawn. */
    public static boolean refined(int level, int x, int z, int bx, int bz, int finest) {
        return refined(level, x, z, bx, bz, finest, hole, outer());
    }

    /** Tests the ordinary refinement square using the geometry captured by a planning worker. */
    public static boolean refined(int level, int x, int z, int bx, int bz, int finest, int radius, int outer) {
        int hole = hole(level, radius, outer);
        return level > finest && Math.abs(x - column(bx, level)) <= hole && Math.abs(z - column(bz, level)) <= hole;
    }

    /**
     * True when a column is within the far terrain's farthest reach of a position at all, at any
     * level: a zoomed view asks for finer columns where it looks than the player's own levels hold
     * there. The server asks this, and each player sets their own distance, so it allows the most.
     */
    public static boolean inReach(long key, int bx, int bz) {
        int shift = MAX_LEVEL - level(key);
        return Math.abs((x(key) >> shift) - column(bx, MAX_LEVEL)) <= MAX_OUTER + 1 && Math.abs((z(key) >> shift) - column(bz, MAX_LEVEL)) <= MAX_OUTER + 1;
    }

    /** True when a column is close enough to a position to be worth making for it. */
    public static boolean near(long key, int bx, int bz) {
        int level = level(key);
        return Math.abs(x(key) - column(bx, level)) <= SLACK && Math.abs(z(key) - column(bz, level)) <= SLACK;
    }
}
