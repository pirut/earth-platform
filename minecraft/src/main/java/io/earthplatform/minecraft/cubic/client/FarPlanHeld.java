package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * What the planner knows of the held columns besides themselves, as of the last batch of changes it was given (see
 * {@link FarPlanColumns}): the render thread goes on changing the columns while a plan is made. Its thread only.
 */
final class FarPlanHeld {
    final FarUnsure unsure = new FarUnsure();
    /** The bytes each takes, graphics memory and Java's. */
    final Long2IntOpenHashMap bytes = new Long2IntOpenHashMap();
    /** Those laid by (see {@link FarKept}). */
    final LongOpenHashSet kept = new LongOpenHashSet();
}
