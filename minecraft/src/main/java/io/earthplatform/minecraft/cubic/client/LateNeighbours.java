package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.CubeKey;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
    /** By column: its cubes whose last mesh was made without some column's sky tops. At any height, for these may come long after. */
    private final Long2ObjectOpenHashMap<LongOpenHashSet> withoutTops = new Long2ObjectOpenHashMap<>();
    /** The tick from which a cube is meshed again. */
    private final Long2IntOpenHashMap due = new Long2IntOpenHashMap();

    /** A cube is being meshed from these. */
    void meshing(long key, @Nullable Object[] states, @Nullable int[][] tops) {
        long missing = 0;
        for (int c = 0; c < 27; c++) if (states[c] == null) missing |= 1L << c;
        for (int c = 0; c < 9; c++) if (tops[c] == null) missing |= 1L << TOPS + c;
        due.remove(key);
        without(key, missing);
    }

    private void without(long key, long missing) {
        long before = missing == 0 ? without.remove(key) : without.put(key, missing);
        boolean had = before >> TOPS != 0, has = missing >> TOPS != 0;
        if (had == has) return;
        long column = CubeKey.column(CubeKey.x(key), CubeKey.z(key));
        if (has) { withoutTops.computeIfAbsent(column, c -> new LongOpenHashSet()).add(key); return; }
        LongOpenHashSet cubes = withoutTops.get(column);
        cubes.remove(key);
        if (cubes.isEmpty()) withoutTops.remove(column);
    }

    void forget(long key) {
        without(key, 0);
        due.remove(key);
    }

    void clear() {
        without.clear();
        withoutTops.clear();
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

    /** A column's sky tops came for the first time. */
    void topsCame(int cubeX, int cubeZ, int now) {
        if (withoutTops.isEmpty()) return;
        for (int c = 0; c < 9; c++) {
            LongOpenHashSet cubes = withoutTops.get(CubeKey.column(cubeX - (c % 3 - 1), cubeZ - (c / 3 - 1)));
            if (cubes != null) for (LongIterator it = cubes.iterator(); it.hasNext(); ) late(it.nextLong(), TOPS + c, now);
        }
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
            without(key, 0);
            mesh.accept(key);
        }
    }
}
