package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Emits Earth-only V4 vertical building facades for distant horizon and preview columns after
 * {@code SurfaceGenerator} completes (since {@code SurfaceGenerator} forces subsurface rows to stone).
 *
 * <p>Rows are aligned to each cell's natural ground and drop offset; the top voxel always retains its
 * roof material (preserving subvoxel roofs at coarse LODs). Compact packets are rewritten in place
 * while preserving biomes and drops, falling back to dense sections if {@link FarSurfacePacket#MAX_RUNS}
 * is exceeded.
 */
final class CityHorizonFacade {
    private CityHorizonFacade() {}

    static void apply(int level, CityHorizon horizon, int[] naturalGround, FarColumn out,
                      IdMap<Holder<Biome>> biomeIds) {
        apply(level, horizon, naturalGround, out, biomeIds, FarSurfacePacket.MAX_RUNS);
    }

    static void apply(int level, CityHorizon horizon, int[] naturalGround, FarColumn out,
                      IdMap<Holder<Biome>> biomeIds, int maxRuns) {
        if (horizon == null || !horizon.hasRaisedBuildings() || naturalGround == null || out == null) return;
        int voxel = 1 << level;
        if (horizon.maxInteriorLift() <= voxel) return;
        if (out.packet != null && out.sections.isEmpty()) {
            if (applyCompact(level, horizon, naturalGround, out, maxRuns)) return;
            out.sections.addAll(out.packet.materialize(biomeIds));
            out.packet = null;
        }
        applyDense(level, horizon, naturalGround, out);
    }

    private static boolean applyCompact(int level, CityHorizon horizon, int[] naturalGround,
                                        FarColumn out, int maxRuns) {
        FarSurfacePacket source = out.packet;
        if (source == null || !out.sections.isEmpty()
                || source.level() != level || source.bottom() != out.bottom
                || source.revision() != 0 || source.editCount() != 0) return false;
        int runBudget = Math.min(maxRuns, FarSurfacePacket.MAX_RUNS);
        for (int i = 0; i < 256; i++) if (source.drop(i) != out.drops[i]) return false;

        int height = source.height();
        int voxel = 1 << level;
        int baseRow = out.bottom * 16;
        long baseY = (long) out.bottom << (level + 4);
        long voxelUnits = (long) voxel * Far.DROP_UNIT;

        List<List<FarSurfacePacket.Run>> columns = new ArrayList<>(256);
        int totalRuns = 0;
        boolean modified = false;

        for (int cell = 0; cell < 256; cell++) {
            int cx = cell & 15, cz = cell >> 4;
            int lift = horizon.cellLift(cx, cz);
            int styleId = lift > 0 ? horizon.cellStyle(cx, cz) : 0;
            int firstRow = 1, lastRow = 0;
            long dropUnits = 0L, groundTopUnits = 0L;

            if (lift > 0 && styleId > 0) {
                int natGround = naturalGround[(cz + 1) * 18 + (cx + 1)];
                int roofY = natGround + lift;
                int topRow = (roofY >> level) - baseRow;
                lastRow = Math.min(height - 1, topRow - 1);
                if (lastRow >= 0) {
                    dropUnits = Short.toUnsignedInt(out.drops[cell]);
                    groundTopUnits = (long) (natGround + 1) * Far.DROP_UNIT;
                    long minRow = Math.floorDiv(
                            groundTopUnits + dropUnits - baseY * Far.DROP_UNIT - voxelUnits,
                            voxelUnits) + 1L;
                    firstRow = (int) Math.max(0L, minRow);
                }
            }

            int startRun = source.firstRun(cell), endRun = source.afterLastRun(cell);
            if (firstRow > lastRow) {
                int runCount = endRun - startRun;
                if (totalRuns + runCount > runBudget) return false;
                List<FarSurfacePacket.Run> copied = new ArrayList<>(runCount);
                for (int run = startRun; run < endRun; run++) {
                    copied.add(new FarSurfacePacket.Run(source.runEnd(run), source.runState(run)));
                }
                totalRuns += runCount;
                columns.add(copied);
                continue;
            }

            Runs runs = new Runs();
            int row = 0, cursor = startRun;
            while (row < height) {
                while (cursor < endRun && source.runEnd(cursor) <= row) cursor++;
                BlockState state = source.runState(cursor);
                int runLimit = source.runEnd(cursor);
                if (row < firstRow) {
                    int next = Math.min(runLimit, firstRow);
                    runs.append(next, state);
                    row = next;
                } else if (row <= lastRow) {
                    BlockState nextState = state;
                    if (!state.isAir() && !state.is(Blocks.WATER)) {
                        long rowBotUnits = (baseY + (long) row * voxel) * Far.DROP_UNIT - dropUnits;
                        BlockState facade = CityHorizon.facadeBlock(styleId, lift, voxel, row, firstRow, lastRow,
                                rowBotUnits, voxelUnits, groundTopUnits);
                        if (facade != null && facade != state) {
                            nextState = facade;
                            modified = true;
                        }
                    }
                    runs.append(row + 1, nextState);
                    row++;
                } else {
                    runs.append(runLimit, state);
                    row = runLimit;
                }
                if (totalRuns + runs.size() > runBudget) return false;
            }
            totalRuns += runs.size();
            columns.add(runs.finish());
        }

        if (!modified) return true;

        Holder<Biome> initialBiome = source.biome(8, 8);
        List<Holder<Biome>> biomes = new ArrayList<>(16);
        for (int z = 0; z < 16; z += 4) for (int x = 0; x < 16; x += 4) {
            biomes.add(source.biome(x, z));
        }
        try {
            out.packet = new FarSurfacePacket(level, out.bottom, height, out.drops, initialBiome, biomes, columns);
            return true;
        } catch (IllegalArgumentException exceeded) {
            return false;
        }
    }

    private static void applyDense(int level, CityHorizon horizon, int[] naturalGround, FarColumn out) {
        int sections = out.sections.size();
        if (sections == 0) return;
        int height = sections * 16;
        int voxel = 1 << level;
        int baseRow = out.bottom * 16;
        long baseY = (long) out.bottom << (level + 4);
        long voxelUnits = (long) voxel * Far.DROP_UNIT;
        boolean[] changed = new boolean[sections];
        boolean anyChanged = false;

        for (int cell = 0; cell < 256; cell++) {
            int cx = cell & 15, cz = cell >> 4;
            int lift = horizon.cellLift(cx, cz);
            if (lift <= 0) continue;
            int styleId = horizon.cellStyle(cx, cz);
            if (styleId <= 0) continue;

            int natGround = naturalGround[(cz + 1) * 18 + (cx + 1)];
            int roofY = natGround + lift;
            int topRow = (roofY >> level) - baseRow;
            int lastRow = Math.min(height - 1, topRow - 1);
            if (lastRow < 0) continue;

            long dropUnits = Short.toUnsignedInt(out.drops[cell]);
            long groundTopUnits = (long) (natGround + 1) * Far.DROP_UNIT;
            long minRow = Math.floorDiv(
                    groundTopUnits + dropUnits - baseY * Far.DROP_UNIT - voxelUnits,
                    voxelUnits) + 1L;
            int firstRow = (int) Math.max(0L, minRow);
            if (firstRow > lastRow) continue;

            for (int row = firstRow; row <= lastRow; row++) {
                int sy = row >> 4;
                LevelChunkSection section = out.sections.get(sy);
                if (section == null) continue;
                BlockState state = section.getBlockState(cx, row & 15, cz);
                if (state.isAir() || state.is(Blocks.WATER)) continue;
                long rowBotUnits = (baseY + (long) row * voxel) * Far.DROP_UNIT - dropUnits;
                BlockState facade = CityHorizon.facadeBlock(styleId, lift, voxel, row, firstRow, lastRow,
                        rowBotUnits, voxelUnits, groundTopUnits);
                if (facade != null && facade != state) {
                    section.setBlockState(cx, row & 15, cz, facade, false);
                    changed[sy] = true;
                    anyChanged = true;
                }
            }
        }

        if (anyChanged) {
            out.packet = null;
            for (int sy = 0; sy < sections; sy++) {
                if (changed[sy]) out.sections.get(sy).recalcBlockCounts();
            }
        }
    }

    private static final class Runs {
        private final List<FarSurfacePacket.Run> values = new ArrayList<>();
        private int end;
        private BlockState state;

        void append(int nextEnd, BlockState nextState) {
            if (state != null && state != nextState) values.add(new FarSurfacePacket.Run(end, state));
            end = nextEnd;
            state = nextState;
        }

        int size() { return values.size() + 1; }

        List<FarSurfacePacket.Run> finish() {
            values.add(new FarSurfacePacket.Run(end, state));
            return values;
        }
    }
}
