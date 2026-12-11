package io.earthplatform.minecraft.cubic.client;

import static io.earthplatform.minecraft.cubic.client.FarMesher.DIRECTIONS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.UNIT;

import com.mojang.blaze3d.vertex.BufferBuilder;
import io.earthplatform.minecraft.cubic.client.FarMesher.WaterLook;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Collects a column's up and down faces per voxel row and merges each row's matching faces
 * into rectangles, so flat ground and lakes cost a few faces instead of one per voxel.
 * {@link FarColumnMesh} keeps two (pooled per mesher thread): one for opaque faces, packed
 * for {@link FarGpu}, and one for flat-colored water. All row grids and key tables are stored
 * in reusable primitive arrays so steady-state meshing performs zero boxing and zero per-column
 * allocations.
 */
final class FarFaceMerger {
    private static final int INITIAL_ROWS = 128;
    private static final int INITIAL_GRIDS = 16;
    private static final int INITIAL_KEYS = 64;
    private static final int INITIAL_TABLE = 128;

    /** Per direction (down, up), maps (vy + 1) -> grid slot in {@link #grids}, or -1 if untouched. */
    private final int[][] rowSlot = {newRowSlots(), newRowSlots()};
    /** Per direction, list of touched (vy + 1) row keys in this column. */
    private final int[][] touchedRows = {new int[32], new int[32]};
    private final int[] touchedCount = new int[2];

    /** Contiguous pool of 16 x 16 merge-id grids (256 ints per slot, 0 = empty). */
    private int[] grids = new int[INITIAL_GRIDS * 256];
    /** Bitmask of z rows (bits 0..15) containing at least one face in each active grid slot. */
    private int[] rowZMask = new int[INITIAL_GRIDS];
    private int poolUsed;

    /** Open-addressing hash table mapping (look, height) -> 1-based merge id (0 = empty). */
    private int[] table = new int[INITIAL_TABLE];
    private int[] touchedTableSlots = new int[INITIAL_KEYS];
    private long[] lookById = new long[INITIAL_KEYS];
    private int[] heightById = new int[INITIAL_KEYS];
    @Nullable private BlockState[] stateById;
    private int keyCount;
    private boolean dirty;

    /** 1-entry MRU caches for flat surfaces where consecutive voxels share row and look. */
    private int lastDir = -1, lastRowKey = -1, lastSlot = -1;
    private long lastLook;
    private int lastHeight, lastOpaqueId;
    @Nullable private BlockState lastWaterState;
    private int lastWaterArgb, lastWaterHeight, lastWaterId;

    private static int[] newRowSlots() {
        int[] slots = new int[INITIAL_ROWS];
        Arrays.fill(slots, -1);
        return slots;
    }

    void add(Direction direction, int x, int vy, int z, int height, Object look) {
        if (look instanceof Long packed) {
            addOpaque(direction, x, vy, z, height, packed);
        } else {
            WaterLook water = (WaterLook) look;
            addWater(direction, x, vy, z, height, water.state(), water.argb());
        }
    }

    void addOpaque(Direction direction, int x, int vy, int z, int height, long look) {
        dirty = true;
        int y16 = Math.floorDiv(height + 8, 16);
        int slot = acquireSlot(direction.get3DDataValue(), vy);
        int id;
        if (lastOpaqueId != 0 && look == lastLook && y16 == lastHeight) {
            id = lastOpaqueId;
        } else {
            id = internOpaque(look, y16);
            lastLook = look;
            lastHeight = y16;
            lastOpaqueId = id;
        }
        grids[(slot << 8) | (z << 4) | x] = id;
        rowZMask[slot] |= 1 << z;
    }

    void addWater(Direction direction, int x, int vy, int z, int height, BlockState state, int argb) {
        dirty = true;
        int slot = acquireSlot(direction.get3DDataValue(), vy);
        int id;
        if (lastWaterId != 0 && state == lastWaterState && argb == lastWaterArgb && height == lastWaterHeight) {
            id = lastWaterId;
        } else {
            id = internWater(state, argb, height);
            lastWaterState = state;
            lastWaterArgb = argb;
            lastWaterHeight = height;
            lastWaterId = id;
        }
        grids[(slot << 8) | (z << 4) | x] = id;
        rowZMask[slot] |= 1 << z;
    }

    private int acquireSlot(int d, int vy) {
        int rowKey = vy + 1;
        if (d == lastDir && rowKey == lastRowKey) return lastSlot;
        int[] slots = rowSlot[d];
        if (rowKey >= slots.length) {
            int oldLen = slots.length;
            int newLen = Math.max(oldLen * 2, rowKey + 16);
            slots = Arrays.copyOf(slots, newLen);
            Arrays.fill(slots, oldLen, newLen, -1);
            rowSlot[d] = slots;
        }
        int slot = slots[rowKey];
        if (slot < 0) {
            slot = poolUsed++;
            if (slot >= rowZMask.length) {
                int newCap = Math.max(rowZMask.length * 2, slot + 1);
                grids = Arrays.copyOf(grids, newCap * 256);
                rowZMask = Arrays.copyOf(rowZMask, newCap);
            }
            slots[rowKey] = slot;
            int[] touched = touchedRows[d];
            int count = touchedCount[d];
            if (count == touched.length) touched = touchedRows[d] = Arrays.copyOf(touched, count * 2);
            touched[count] = rowKey;
            touchedCount[d] = count + 1;
        }
        lastDir = d;
        lastRowKey = rowKey;
        lastSlot = slot;
        return slot;
    }

    private int internOpaque(long look, int height) {
        if ((keyCount + 1) * 2 >= table.length) growTable();
        int mask = table.length - 1;
        int slot = mix(look, height) & mask;
        while (true) {
            int id = table[slot];
            if (id == 0) {
                id = ++keyCount;
                if (id > lookById.length) growValues();
                lookById[id - 1] = look;
                heightById[id - 1] = height;
                table[slot] = id;
                touchedTableSlots[id - 1] = slot;
                return id;
            }
            if (lookById[id - 1] == look && heightById[id - 1] == height) return id;
            slot = (slot + 1) & mask;
        }
    }

    private int internWater(BlockState state, int argb, int height) {
        if (stateById == null) stateById = new BlockState[lookById.length];
        if ((keyCount + 1) * 2 >= table.length) growTable();
        long hashKey = ((long) System.identityHashCode(state) << 32) | (argb & 0xFFFFFFFFL);
        int mask = table.length - 1;
        int slot = mix(hashKey, height) & mask;
        while (true) {
            int id = table[slot];
            if (id == 0) {
                id = ++keyCount;
                if (id > lookById.length) growValues();
                stateById[id - 1] = state;
                lookById[id - 1] = hashKey;
                heightById[id - 1] = height;
                table[slot] = id;
                touchedTableSlots[id - 1] = slot;
                return id;
            }
            if (stateById[id - 1] == state && (int) lookById[id - 1] == argb && heightById[id - 1] == height) return id;
            slot = (slot + 1) & mask;
        }
    }

    private void growValues() {
        int newLen = lookById.length * 2;
        lookById = Arrays.copyOf(lookById, newLen);
        heightById = Arrays.copyOf(heightById, newLen);
        touchedTableSlots = Arrays.copyOf(touchedTableSlots, newLen);
        if (stateById != null) stateById = Arrays.copyOf(stateById, newLen);
    }

    private void growTable() {
        int newLen = table.length * 2;
        int[] next = new int[newLen];
        int mask = newLen - 1;
        for (int i = 0; i < keyCount; i++) {
            int slot = mix(lookById[i], heightById[i]) & mask;
            while (next[slot] != 0) slot = (slot + 1) & mask;
            next[slot] = i + 1;
            touchedTableSlots[i] = slot;
        }
        table = next;
    }

    private static int mix(long look, int height) {
        long h = look ^ ((long) height * 0x9E3779B97F4A7C15L);
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        return (int) h;
    }

    private static void insertionSort(int[] values, int count) {
        for (int i = 1; i < count; i++) {
            int v = values[i];
            int j = i - 1;
            if (values[j] <= v) continue;
            do {
                values[j + 1] = values[j];
                j--;
            } while (j >= 0 && values[j] > v);
            values[j + 1] = v;
        }
    }

    /** Greedy rectangles: each run along x grows along z while the next rows match, emitting in ascending row order. */
    void emitQuads(FarColumnMesh builder, IntArrayList[] groups) {
        if (!dirty) return;
        for (int d = 0; d < 2; d++) {
            int count = touchedCount[d];
            if (count == 0) continue;
            Direction dir = DIRECTIONS[d];
            IntArrayList out = groups[d];
            int[] slots = rowSlot[d];
            int[] touched = touchedRows[d];
            if (count > 1) insertionSort(touched, count);
            for (int i = 0; i < count; i++) {
                int rowKey = touched[i];
                int slot = slots[rowKey];
                slots[rowKey] = -1;
                int base = slot << 8;
                int zMask = rowZMask[slot];
                rowZMask[slot] = 0;
                for (int rem = zMask; rem != 0; rem &= rem - 1) {
                    int z = Integer.numberOfTrailingZeros(rem);
                    int rowBase = base | (z << 4);
                    for (int x = 0; x < 16; x++) {
                        int id = grids[rowBase + x];
                        if (id == 0) continue;
                        int width = 1;
                        while (x + width < 16 && grids[rowBase + x + width] == id) width++;
                        int depth = 1;
                        rows:
                        while (z + depth < 16) {
                            int nextBase = base | ((z + depth) << 4) | x;
                            for (int k = 0; k < width; k++) if (grids[nextBase + k] != id) break rows;
                            depth++;
                        }
                        for (int t = 0; t < depth; t++) {
                            int clearBase = base | ((z + t) << 4) | x;
                            for (int k = 0; k < width; k++) grids[clearBase + k] = 0;
                        }
                        int idx = id - 1;
                        builder.pack16(out, x, z, dir, width, heightById[idx], depth - 1, lookById[idx]);
                        x += width - 1;
                    }
                }
            }
            touchedCount[d] = 0;
        }
        clearKeysOnly();
    }

    void emitWater(FarColumnMesh builder) {
        if (!dirty) return;
        float unit = 1.0F / UNIT;
        int v = builder.v;
        for (int d = 0; d < 2; d++) {
            int count = touchedCount[d];
            if (count == 0) continue;
            Direction dir = DIRECTIONS[d];
            int[] slots = rowSlot[d];
            int[] touched = touchedRows[d];
            if (count > 1) insertionSort(touched, count);
            for (int i = 0; i < count; i++) {
                int rowKey = touched[i];
                int slot = slots[rowKey];
                slots[rowKey] = -1;
                int base = slot << 8;
                int zMask = rowZMask[slot];
                rowZMask[slot] = 0;
                for (int rem = zMask; rem != 0; rem &= rem - 1) {
                    int z = Integer.numberOfTrailingZeros(rem);
                    int rowBase = base | (z << 4);
                    for (int x = 0; x < 16; x++) {
                        int id = grids[rowBase + x];
                        if (id == 0) continue;
                        int width = 1;
                        while (x + width < 16 && grids[rowBase + x + width] == id) width++;
                        int depth = 1;
                        rows:
                        while (z + depth < 16) {
                            int nextBase = base | ((z + depth) << 4) | x;
                            for (int k = 0; k < width; k++) if (grids[nextBase + k] != id) break rows;
                            depth++;
                        }
                        for (int t = 0; t < depth; t++) {
                            int clearBase = base | ((z + t) << 4) | x;
                            for (int k = 0; k < width; k++) grids[clearBase + k] = 0;
                        }
                        int idx = id - 1;
                        BlockState state = stateById[idx];
                        int argb = (int) lookById[idx];
                        BufferBuilder out = builder.water();
                        ShaderBlocks.begin(out, builder.job.shaderIds(), state, true, x, 0, z);
                        // Only flat-coloured water merges; textured levels draw each water face on its own.
                        builder.face(out, state, argb, dir, x * v, heightById[idx] * unit, z * v, width * v, 0, depth * v,
                                LightTexture.FULL_SKY, false);
                        ShaderBlocks.end(out, builder.job.shaderIds());
                        x += width - 1;
                    }
                }
            }
            touchedCount[d] = 0;
        }
        clearKeysOnly();
    }

    private void clearKeysOnly() {
        for (int i = 0; i < keyCount; i++) table[touchedTableSlots[i]] = 0;
        if (stateById != null) Arrays.fill(stateById, 0, keyCount, null);
        keyCount = 0;
        poolUsed = 0;
        lastDir = -1;
        lastRowKey = -1;
        lastSlot = -1;
        lastOpaqueId = 0;
        lastWaterId = 0;
        lastWaterState = null;
        dirty = false;
    }

    /** Resets any untouched/abandoned state (O(1) no-op after a normal emit). */
    void reset() {
        if (!dirty) return;
        for (int d = 0; d < 2; d++) {
            int[] slots = rowSlot[d];
            int[] touched = touchedRows[d];
            int count = touchedCount[d];
            for (int i = 0; i < count; i++) slots[touched[i]] = -1;
            touchedCount[d] = 0;
        }
        if (poolUsed > 0) {
            Arrays.fill(grids, 0, poolUsed * 256, 0);
            Arrays.fill(rowZMask, 0, poolUsed, 0);
        }
        clearKeysOnly();
    }
}
