package io.earthplatform.minecraft.cubic.client;

import javax.annotation.Nullable;

/**
 * Where far columns are asked for ahead of a player flying, from creative flight to the jet stream. A level's
 * edge only takes in a row of finer columns once the camera crosses into the next coarser column,
 * and asked for then, they came in one by one over the next seconds, each coarse column flashing
 * into its finer ones on its own; asked for ahead, the row is there when the edge gets to it and
 * fades in together (see {@link FarFade}).
 * <p>
 * This used to start at {@link FarRenderer#FAST_BLOCKS_PER_SECOND}. Below it every crossing, one each two seconds at
 * an elytra's 32 blocks a second, left up to a twelfth of the view unsettled for a second or so, with the server
 * idle in between.
 */
final class FarLead {
    /** Seconds of flight ahead: about as long as a column takes to be made, sent and meshed at the jet stream, and more than most take at slower speeds. */
    static final double SECONDS = 3.0;

    /**
     * The least speed asked ahead for, in blocks a second: above a sprint jump, below creative flight.
     * {@code -Dearthplatform.far.leadSpeed=200} waits for the fastest flight, as before, for comparing.
     */
    static final int LEAST_BLOCKS_PER_SECOND = Math.max(1, Integer.getInteger("earthplatform.far.leadSpeed", 8));

    private FarLead() {}

    /** Where the player will be {@link #SECONDS} on at a speed in blocks a second, or null when too slow for it to matter. */
    @Nullable static int[] at(int bx, int bz, double blocksPerSecondX, double blocksPerSecondZ) {
        if (Math.hypot(blocksPerSecondX, blocksPerSecondZ) < LEAST_BLOCKS_PER_SECOND) return null;
        return new int[] {bx + (int) Math.round(blocksPerSecondX * SECONDS), bz + (int) Math.round(blocksPerSecondZ * SECONDS)};
    }
}
