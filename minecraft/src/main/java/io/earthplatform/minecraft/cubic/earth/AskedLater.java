package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.TerrainNotYetException;
import javax.annotation.Nullable;

/**
 * What the server thread is told in place of a wait for something a worker makes: to ask again in a moment; or, for a
 * while after a worker could not make it, only that it is missing, so that no edit waits on a map that is away.
 */
final class AskedLater {
    /** How long a failure counts, in nanoseconds. */
    static final long PAUSE = 5_000_000_000L;

    private AskedLater() {}

    /** @param failed when it last failed, by {@link System#nanoTime}, or null */
    static boolean failedLately(@Nullable Long failed) { return failed != null && System.nanoTime() - failed < PAUSE; }

    static MissingTerrainException lacking(@Nullable Long failed, String why) {
        return failedLately(failed) ? new MissingTerrainException(why) : new TerrainNotYetException(why);
    }
}
