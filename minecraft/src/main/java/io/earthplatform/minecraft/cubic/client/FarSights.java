package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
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
    /**
     * The most columns all sights together may ask for, as the list comes from the server and what is asked for is never let go.
     * As many as the server queues for one player past the levels round them. The landmarks of the Earth ask for 196 at the most.
     */
    static final int MAX_COLUMNS = 4096;

    private FarSights() {}

    /**
     * Adds the columns drawn with their next finer level to {@code split}, and gives {@code ask} every child these need that the
     * levels round the player do not hold anyway: four of a column or none, and {@link #MAX_COLUMNS} at the most. Sights are taken
     * one at a time with all they need, the nearest first, and one that does not fit is left out.
     *
     * <p>Splits already in {@code split}, such as those of a zoomed view, are kept and never undone, also where a sight that is
     * left out needs them too. Their children are not asked for again, nor counted.
     *
     * <p>{@code split} also has the columns on the way down to a sight whose children the levels do hold. Those the walk splits
     * anyway from where the plan was made, but a step further on perhaps no more, and the next plan is up to ten ticks off.
     *
     * @param window whether the levels round the player hold a column, as {@link Far.Window#contains}
     */
    static void plan(List<Far.Sight> sights, int bx, int bz, int finest, int hole, int outer, LongPredicate window, LongOpenHashSet split, LongConsumer ask) {
        if (sights.isEmpty()) return;
        Plan plan = new Plan(bx, bz, finest, hole, outer, window, split, ask);
        List<Far.Sight> near = new ArrayList<>();
        for (Far.Sight sight : sights) if (sight.finer() > 0 && plan.near(sight)) near.add(sight);
        // By all a sight has, so that the order they came in does not matter.
        near.sort(Comparator.comparingLong(plan::away).thenComparingInt(Far.Sight::x).thenComparingInt(Far.Sight::z)
                .thenComparingInt(Far.Sight::radius).thenComparingInt(Far.Sight::finer));
        Far.Sight last = null;
        for (Far.Sight sight : near) {
            if (!sight.equals(last)) plan.take(sight);
            last = sight;
        }
    }

    private static final class Plan {
        final int bx, bz, finest, hole, outer;
        final LongPredicate window;
        final LongOpenHashSet split;
        final LongConsumer ask;
        /** What the sight being taken put into {@link #split}, and the part of it, by level, whose children are to be asked for. */
        final LongArrayList added = new LongArrayList();
        final LongArrayList[] own = new LongArrayList[Far.MAX_LEVEL + 1];
        /** How many columns can still be split with their children asked for. */
        int room = MAX_COLUMNS / 4;
        /** The square of the sight being taken, and by how many levels it is finer. */
        long lowX, lowZ, highX, highZ;
        int finer;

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

        /** How far off a sight's middle is, along the axis it is further off on, as levels go. */
        long away(Far.Sight sight) { return Math.max(Math.abs((long) sight.x() - bx), Math.abs((long) sight.z() - bz)); }

        /** Whether the coarsest level reaches a sight at all. */
        boolean near(Far.Sight sight) { return away(sight) <= (outer + 1L) * Far.width(Far.MAX_LEVEL) + sight.radius(); }

        /** Splits what a sight needs, with what has to be split beside it, or nothing where that would be too much. */
        void take(Far.Sight sight) {
            lowX = (long) sight.x() - sight.radius();
            lowZ = (long) sight.z() - sight.radius();
            highX = (long) sight.x() + sight.radius();
            highZ = (long) sight.z() + sight.radius();
            finer = sight.finer();
            int before = room, level = Far.MAX_LEVEL, width = Far.width(level);
            for (long z = Math.floorDiv(lowZ, width); z <= Math.floorDiv(highZ, width); z++)
                for (long x = Math.floorDiv(lowX, width); x <= Math.floorDiv(highX, width); x++)
                    if (window.test(Far.key(level, (int) x, (int) z))) visit(level, (int) x, (int) z);
            balance();
            if (room < 0) {
                room = before;
                for (int i = 0; i < added.size(); i++) split.remove(added.getLong(i));
            } else for (LongArrayList keys : own) for (int i = 0; i < keys.size(); i++) {
                long key = keys.getLong(i);
                for (int q = 0; q < 4; q++) ask.accept(child(key, q));
            }
            added.clear();
            for (LongArrayList keys : own) keys.clear();
        }

        private void visit(int level, int x, int z) {
            if (level <= finest || room < 0) return;
            if (!held(level, x, z) && !sharper(level, x, z)) return;
            split(level, x, z);
            long width = Far.width(level - 1);
            for (int q = 0; q < 4; q++) {
                int cx = 2 * x + (q & 1), cz = 2 * z + (q >> 1);
                if ((cx + 1) * width <= lowX || cx * width > highX || (cz + 1) * width <= lowZ || cz * width > highZ) continue;
                visit(level - 1, cx, cz);
            }
        }

        private static long child(long key, int q) { return Far.key(Far.level(key) - 1, 2 * Far.x(key) + (q & 1), 2 * Far.z(key) + (q >> 1)); }

        /**
         * Whether the levels round the player hold a column's children, which they do for all four or none. {@link Far#refined} does
         * not say so of one a sight brought in: where the coarsest level keeps a ring of its own, past that ring's inner edge the
         * next ones are still within their own middles, but nobody asked for what is under them.
         */
        private boolean held(int level, int x, int z) { return window.test(Far.key(level - 1, 2 * x, 2 * z)); }

        /** Whether a column is as near as the next finer level would reach if every level reached so many times twice as far. */
        private boolean sharper(int level, int x, int z) {
            int reach = Far.hole(level, hole, outer) << finer;
            return Math.abs(x - Far.column(bx, level)) <= reach && Math.abs(z - Far.column(bz, level)) <= reach;
        }

        private void split(int level, int x, int z) {
            long key = Far.key(level, x, z);
            if (!split.add(key)) return;
            added.add(key);
            if (held(level, x, z)) return;
            own[level].add(key);
            room--;
        }

        /** Each column split here gets neighbours of its own level at least. */
        private void balance() {
            for (int level = finest + 1; level < Far.MAX_LEVEL; level++) for (int i = 0; i < own[level].size() && room >= 0; i++) {
                long key = own[level].getLong(i);
                for (int side = 0; side < 4; side++)
                    reach(level, Far.x(key) + (side == 0 ? 1 : side == 1 ? -1 : 0), Far.z(key) + (side == 2 ? 1 : side == 3 ? -1 : 0));
            }
        }

        /** Makes sure of a column by splitting what lies over it, coarsest first. False past the edge of the far terrain. */
        private boolean reach(int level, int x, int z) {
            if (level == Far.MAX_LEVEL) return window.test(Far.key(level, x, z));
            int upX = x >> 1, upZ = z >> 1;
            if (split.contains(Far.key(level + 1, upX, upZ))) return true;
            if (!reach(level + 1, upX, upZ)) return false;
            split(level + 1, upX, upZ);
            return true;
        }
    }
}
