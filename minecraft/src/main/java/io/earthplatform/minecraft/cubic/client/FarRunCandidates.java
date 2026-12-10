package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.util.BitSet;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Run-level inspection helpers for {@link FarSurfacePacket}.
 *
 * <p>{@link FarColumnMesh} sweeps runs directly in O(runs) using vertical solid-floor bounds and
 * neighbor run cursors without allocating a voxel {@link BitSet}; {@link #make} remains as the
 * conservative voxel-candidate oracle verified by {@code FarSurfaceMeshOracleTest}.
 */
final class FarRunCandidates {
    private FarRunCandidates() {}

    static BitSet make(FarSurfacePacket packet) {
        int height = packet.height();
        BitSet candidates = new BitSet(height * 256);
        if (height <= 0) return candidates;
        candidates.set((height - 1) * 256, height * 256); // above the packet is air
        for (int cell = 0; cell < 256; cell++) {
            int x = cell & 15, z = cell >> 4;
            if (x == 0 || x == 15 || z == 0 || z == 15) mark(candidates, cell, 0, height, height);
            int from = 0;
            int after = packet.afterLastRun(cell);
            for (int run = packet.firstRun(cell); run < after; run++) {
                int to = packet.runEnd(run);
                BlockState state = packet.runState(run);
                boolean water = FarMesher.seeThrough(state);
                if (water) mark(candidates, cell, from, to, height);
                if (state.isAir() || water) {
                    mark(candidates, cell, from - 1, from, height);
                    mark(candidates, cell, to, to + 1, height);
                    if (x > 0) mark(candidates, cell - 1, from - 1, to + 1, height);
                    if (x < 15) mark(candidates, cell + 1, from - 1, to + 1, height);
                    if (z > 0) mark(candidates, cell - 16, from - 1, to + 1, height);
                    if (z < 15) mark(candidates, cell + 16, from - 1, to + 1, height);
                }
                from = to;
            }
        }
        return candidates;
    }

    private static void mark(BitSet candidates, int cell, int from, int to, int height) {
        int lo = Math.max(0, from), hi = Math.min(to, height);
        for (int row = lo; row < hi; row++) candidates.set((row << 8) | cell);
    }

    /** Highest non-air row in {@code cell} (or highest non-air, non-water row when {@code solid}), without lambda allocation. */
    static int top(FarSurfacePacket packet, int cell, boolean solid) {
        if (packet.editCount() != 0) {
            int x = cell & 15, z = cell >> 4;
            for (int row = packet.height() - 1; row >= 0; row--) {
                BlockState state = packet.block(x, row, z);
                if (!state.isAir() && !(solid && FarMesher.seeThrough(state))) return row;
            }
            return -1;
        }
        int first = packet.firstRun(cell);
        for (int r = packet.afterLastRun(cell) - 1; r >= first; r--) {
            BlockState state = packet.runState(r);
            if (!state.isAir() && !(solid && FarMesher.seeThrough(state))) return packet.runEnd(r) - 1;
        }
        return -1;
    }

    /** Highest non-air, non-water, non-foliage row in {@code cell}, without lambda allocation. */
    static int groundRow(FarSurfacePacket packet, int cell, byte[] foliageTable) {
        if (packet.editCount() != 0) {
            int x = cell & 15, z = cell >> 4;
            for (int row = packet.height() - 1; row >= 0; row--) {
                BlockState state = packet.block(x, row, z);
                if (!state.isAir() && !FarMesher.seeThrough(state) && !FarMesher.foliage(foliageTable, state)) return row;
            }
            return -1;
        }
        int first = packet.firstRun(cell);
        for (int r = packet.afterLastRun(cell) - 1; r >= first; r--) {
            BlockState state = packet.runState(r);
            if (!state.isAir() && !FarMesher.seeThrough(state) && !FarMesher.foliage(foliageTable, state)) return packet.runEnd(r) - 1;
        }
        return -1;
    }

    /** Direct run lookup for zero-edit packets without {@code edits.get(Integer)} boxing. */
    static BlockState stateAt(FarSurfacePacket packet, int cell, int row) {
        if (row < 0) return FarMesher.GROUND;
        if (row >= packet.height()) return FarMesher.AIR;
        if (packet.editCount() != 0) return packet.block(cell & 15, row, cell >> 4);
        int low = packet.firstRun(cell), high = packet.afterLastRun(cell);
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (packet.runEnd(mid) <= row) low = mid + 1; else high = mid;
        }
        return packet.runState(low);
    }
}
