package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import java.util.function.LongConsumer;
import javax.annotation.Nullable;

/**
 * Cubes meshed before all those round them had come. Their light took what was not there yet for what stands beside it
 * ({@link io.earthplatform.minecraft.cubic.CubeLight}), which is near the truth and not always it. A neighbor that shares a face
 * has them meshed again at once, as its faces meet theirs; for one across an edge or a corner, or for a column's sky
 * tops, they wait {@link #WAIT} ticks from the first that came late, so that several cost one mesh. Render thread only.
 */
final class LateNeighbours {
    static final int WAIT = 20;
    private static final int TOPS = 27;
    /** By cube: a bit for each of the 27 cubes, and above them each of the 9 columns' sky tops, its last mesh was made without. */
    private final Long2LongOpenHashMap without = new Long2LongOpenHashMap();
    /** The tick from which a cube is meshed again. */
    private final Long2IntOpenHashMap due = new Long2IntOpenHashMap();

    /** A cube is being meshed from these. */
    void meshing(long key, @Nullable Object[] states, @Nullable int[][] tops) {
        long missing = 0;
        for (int c = 0; c < 27; c++) if (states[c] == null) missing |= 1L << c;
        for (int c = 0; c < 9; c++) if (tops[c] == null) missing |= 1L << TOPS + c;
        due.remove(key);
        if (missing == 0) without.remove(key); else without.put(key, missing);
    }

    void forget(long key) {
        without.remove(key);
        due.remove(key);
    }

    void clear() {
        without.clear();
        due.clear();
    }

    /** A cube that was not there came. */
    void came(long key, int now) {
        if (without.isEmpty()) return;
        int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
        for (int c = 0; c < 27; c++) {
            int dx = c % 3 - 1, dy = c / 9 - 1, dz = c / 3 % 3 - 1;
            if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 1) late(CubeKey.pack(x - dx, y - dy, z - dz), c, now);
        }
    }

    /** A column's sky tops came for the first time; for the cubes round it from {@code low} to {@code high}. */
    void topsCame(int cubeX, int cubeZ, int low, int high, int now) {
        if (without.isEmpty()) return;
        for (int y = low; y <= high; y++) for (int c = 0; c < 9; c++) late(CubeKey.pack(cubeX - (c % 3 - 1), y, cubeZ - (c / 3 - 1)), TOPS + c, now);
    }

    private void late(long key, int bit, int now) {
        if ((without.get(key) >> bit & 1) != 0) due.putIfAbsent(key, now + WAIT);
    }

    /** Hands out the cubes whose wait is over. */
    void tick(int now, LongConsumer mesh) {
        if (due.isEmpty()) return;
        for (var it = due.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            if (entry.getIntValue() > now) continue;
            long key = entry.getLongKey();
            it.remove();
            without.remove(key);
            mesh.accept(key);
        }
    }
}
