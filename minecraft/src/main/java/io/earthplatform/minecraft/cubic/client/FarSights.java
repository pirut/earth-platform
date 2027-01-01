package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * Draws the few places a world names ({@link Far.Sight}), such as a statue or a sign on a hill, in finer columns than the ground
 * round them. A level is chosen by distance alone, and at the distance people look at such a thing from its voxels are as large as
 * the thing's own strokes.
 *
 * <p>It asks for the children of a column as a zoomed view does (see {@link FarZoom}), so a column is still drawn until all four
 * of its children have come. Nothing but the columns a sight touches is split, and those beside them where the levels would
 * otherwise differ by more than one. A world without sights near does no more than measure how far off they are.
 */
final class FarSights {
    private FarSights() {}

    /**
     * Adds the columns to draw with their next finer level to {@code split}, and gives {@code ask} every child these need that the
     * levels round the player do not hold anyway.
     *
     * @param window whether the levels round the player hold a column, as {@link Far.Window#contains}
     */
    static void plan(List<Far.Sight> sights, int bx, int bz, int finest, int hole, int outer, LongPredicate window, LongOpenHashSet split, LongConsumer ask) {
        if (sights.isEmpty()) return;
        Plan plan = new Plan(bx, bz, finest, hole, outer, window, split, ask);
        for (Far.Sight sight : sights) if (plan.near(sight)) plan.add(sight);
        plan.balance();
    }

    private static final class Plan {
        final int bx, bz, finest, hole, outer;
        final LongPredicate window;
        final LongOpenHashSet split;
        final LongConsumer ask;
        /** What was split here, by level. */
        final LongArrayList[] own = new LongArrayList[Far.MAX_LEVEL + 1];

        Plan(int bx, int bz, int finest, int hole, int outer, LongPredicate window, LongOpenHashSet split, LongConsumer ask) {
            this.bx = bx;
            this.bz = bz;
            // Single blocks are for what is near and for zoomed views.
            this.finest = Math.max(finest, Far.MIN_LEVEL);
            this.hole = hole;
            this.outer = outer;
            this.window = window;
            this.split = split;
            this.ask = ask;
            for (int level = 0; level < own.length; level++) own[level] = new LongArrayList();
        }

        /** Whether the coarsest level reaches a sight at all. */
        boolean near(Far.Sight sight) {
            long reach = (outer + 1L) * Far.width(Far.MAX_LEVEL) + sight.radius();
            return Math.abs((long) sight.x() - bx) <= reach && Math.abs((long) sight.z() - bz) <= reach;
        }

        void add(Far.Sight sight) {
            int level = Far.MAX_LEVEL;
            for (int z = Far.column(sight.z() - sight.radius(), level); z <= Far.column(sight.z() + sight.radius(), level); z++)
                for (int x = Far.column(sight.x() - sight.radius(), level); x <= Far.column(sight.x() + sight.radius(), level); x++)
                    if (window.test(Far.key(level, x, z))) visit(sight, level, x, z);
        }

        private void visit(Far.Sight sight, int level, int x, int z) {
            if (level <= finest) return;
            if (!refined(level, x, z)) {
                if (!sharper(sight.finer(), level, x, z)) return;
                split(level, x, z);
            }
            for (int q = 0; q < 4; q++) {
                int cx = 2 * x + (q & 1), cz = 2 * z + (q >> 1), width = Far.width(level - 1);
                if ((cx + 1L) * width <= sight.x() - sight.radius() || (long) cx * width > sight.x() + sight.radius()
                        || (cz + 1L) * width <= sight.z() - sight.radius() || (long) cz * width > sight.z() + sight.radius()) continue;
                visit(sight, level - 1, cx, cz);
            }
        }

        private boolean refined(int level, int x, int z) { return Far.refined(level, x, z, bx, bz, finest, hole, outer); }

        /** Whether a column is as near as the next finer level would reach if every level reached so many times twice as far. */
        private boolean sharper(int finer, int level, int x, int z) {
            int reach = Far.hole(level, hole, outer) << finer;
            return Math.abs(x - Far.column(bx, level)) <= reach && Math.abs(z - Far.column(bz, level)) <= reach;
        }

        private void split(int level, int x, int z) {
            long key = Far.key(level, x, z);
            // A zoomed view may have split it already, and then has asked for its children.
            if (!split.add(key)) return;
            own[level].add(key);
            for (int q = 0; q < 4; q++) {
                long child = Far.key(level - 1, 2 * x + (q & 1), 2 * z + (q >> 1));
                if (!window.test(child)) ask.accept(child);
            }
        }

        /** Each column split here gets neighbours of its own level at least. */
        void balance() {
            for (int level = finest + 1; level < Far.MAX_LEVEL; level++) for (int i = 0; i < own[level].size(); i++) {
                long key = own[level].getLong(i);
                for (int side = 0; side < 4; side++)
                    hold(level, Far.x(key) + (side == 0 ? 1 : side == 1 ? -1 : 0), Far.z(key) + (side == 2 ? 1 : side == 3 ? -1 : 0));
            }
        }

        /** Makes sure of a column by splitting what lies over it, coarsest first. False past the edge of the far terrain. */
        private boolean hold(int level, int x, int z) {
            if (window.test(Far.key(level, x, z))) return true;
            if (level == Far.MAX_LEVEL) return false;
            int upX = x >> 1, upZ = z >> 1;
            if (split.contains(Far.key(level + 1, upX, upZ))) return true;
            if (!hold(level + 1, upX, upZ)) return false;
            split(level + 1, upX, upZ);
            return true;
        }
    }
}
