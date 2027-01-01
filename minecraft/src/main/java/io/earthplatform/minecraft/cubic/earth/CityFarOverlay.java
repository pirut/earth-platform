package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Earth city stamps over immutable terrain runs, without allocating block sections. */
final class CityFarOverlay {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final int ROWS = Far.MAX_SECTIONS * 16;

    private CityFarOverlay() {}

    /** Failure leaves the entire column untouched so the dense overlay can take over. */
    static boolean apply(int level, CityPlan layout, FarColumn out) {
        FarSurfacePacket source = out.packet;
        if (level < 1 || level > 3 || source == null || !out.sections.isEmpty()
                || source.level() != level || source.bottom() != out.bottom
                || source.revision() != 0 || source.editCount() != 0) return false;
        for (int i = 0; i < 256; i++) if (source.drop(i) != out.drops[i]) return false;
        if (layout == CityPlan.EMPTY) return true;
        if (layout.lowest > layout.highest || layout.clearance < 0) return false;

        // materialize() discards entirely air sections. Track those holes before clipping,
        // both for air-state normalization and the biome of newly allocated sections.
        boolean[] occupied = new boolean[source.height() / 16];
        boolean any = false;
        for (int cell = 0; cell < 256; cell++) {
            int start = 0;
            for (int run = source.firstRun(cell); run < source.afterLastRun(cell); run++) {
                int end = source.runEnd(run);
                if (!source.runState(run).isAir()) {
                    any = true;
                    for (int sy = start >> 4; sy <= (end - 1) >> 4; sy++) occupied[sy] = true;
                }
                start = end;
            }
        }
        // An all-air input needs the generator's registry-specific plains fallback.
        if (!any) return false;
        List<Holder<Biome>> biomes = new ArrayList<>(16);
        Holder<Biome> first = source.biome(0, 0);
        boolean uniformBiome = true;
        for (int z = 0; z < 16; z += 4) for (int x = 0; x < 16; x += 4) {
            Holder<Biome> biome = source.biome(x, z);
            biomes.add(biome);
            uniformBiome &= biome == first;
        }

        int bottom = Math.max(out.bottom, (layout.highest >> (level + 4)) - Far.MAX_SECTIONS + 1);
        long skipped = ((long) bottom - out.bottom) * 16;
        long worldBase = (long) bottom << (level + 4);
        // Keep exactly the dense path's int-coordinate sampling contract.
        if (worldBase < Integer.MIN_VALUE || worldBase > Integer.MAX_VALUE
                || worldBase + ((long) ROWS << level) > Integer.MAX_VALUE
                || (long) layout.highest + layout.clearance > Integer.MAX_VALUE
                || (long) layout.lowest - worldBase < Integer.MIN_VALUE
                || (long) layout.highest + layout.clearance - worldBase > Integer.MAX_VALUE) return false;
        int base = (int) worldBase, step = 1 << level;
        int height = (int) Math.max(0, source.height() - skipped);
        int last = Math.min(ROWS - 1, (layout.highest + layout.clearance - base) >> level);
        int low = Math.max(0, (layout.lowest - base) >> level);
        short[] drops = out.drops.clone();
        List<List<FarSurfacePacket.Run>> columns = new ArrayList<>(256);
        int count = 0;
        for (int cell = 0; cell < 256; cell++) {
            CityPlan.Cell city = layout.cells[cell];
            int high = city == null ? -1 : (int) (((long) city.top() - base) >> level);
            int skin = city == null ? Integer.MIN_VALUE : city.skin();
            int end = city == null || high < 0 ? 0 : Math.min(last, high + (layout.clearance >> level)) + 1;
            if (city != null && high >= 0) {
                int water = city.mappedWater();
                if (water != Integer.MIN_VALUE)
                    drops[cell] = (short) Math.round((step - Math.floorMod(water, step) - Far.WATER_SURFACE) * Far.DROP_UNIT);
                else if (!city.overWater() && skin != Integer.MIN_VALUE)
                    drops[cell] = (short) ((step - 1 - Math.floorMod(skin, step)) * Far.DROP_UNIT);
            }
            int skinRow = skin == Integer.MIN_VALUE ? -1 : (int) (((long) skin - base) >> level);
            Runs runs = new Runs();
            int row = 0, cursor = source.firstRun(cell), limit = source.afterLastRun(cell);
            while (row < ROWS) {
                long original = row + skipped;
                while (cursor < limit && source.runEnd(cursor) <= original) cursor++;
                BlockState state = cursor < limit ? source.runState(cursor) : AIR;
                int next = cursor < limit ? (int) Math.min(ROWS, source.runEnd(cursor) - skipped) : ROWS;
                // A discarded all-air section has canonical air, including cave/void air.
                if (state.isAir() && state != AIR) {
                    int originalSection = (int) (original >> 4);
                    if (!occupied[originalSection]) state = AIR;
                    next = Math.min(next, row + 16 - (row & 15));
                }
                if (row >= low && row < end) {
                    int y = row == high ? city.top() : row == skinRow ? skin : base + row * step + (step >> 1);
                    BlockState replacement = city.state(y, step, CitySampling.FAR);
                    if (replacement != null) {
                        state = replacement;
                        if (!state.isAir()) {
                            long sy = (row >> 4) + (skipped >> 4);
                            if (!uniformBiome && (sy >= occupied.length || !occupied[(int) sy])) return false;
                            height = Math.max(height, (row | 15) + 1);
                        }
                    }
                    next = row + 1;
                } else if (row < low && end > low) {
                    next = Math.min(next, low);
                }
                runs.append(next, state);
                if (count + runs.size() > FarSurfacePacket.MAX_RUNS) return false;
                row = next;
            }
            count += runs.size();
            columns.add(runs.finish());
        }
        if (height == 0) return false;
        // The provisional air tail lets columns be built independently of later roof writes.
        for (var runs : columns) {
            while (runs.size() > 1 && runs.get(runs.size() - 2).end() >= height) runs.removeLast();
            var tail = runs.getLast();
            runs.set(runs.size() - 1, new FarSurfacePacket.Run(height, tail.state()));
        }
        // materialize() drops all-air sections. If clearing the last solid left cave/void
        // air behind, that exact dense voxel state cannot survive a packet round trip.
        boolean[] solidSections = new boolean[height / 16];
        boolean[] specialAirSections = new boolean[height / 16];
        for (var runs : columns) {
            int start = 0;
            for (var run : runs) {
                if (!run.state().isAir() || run.state() != AIR) {
                    boolean[] marked = run.state().isAir() ? specialAirSections : solidSections;
                    for (int sy = start >> 4; sy <= (run.end() - 1) >> 4; sy++) marked[sy] = true;
                }
                start = run.end();
            }
        }
        for (int sy = 0; sy < solidSections.length; sy++)
            if (specialAirSections[sy] && !solidSections[sy]) return false;
        FarSurfacePacket result;
        try {
            result = new FarSurfacePacket(level, bottom, height, drops, first, biomes, columns);
        } catch (IllegalArgumentException unsupported) {
            return false;
        }
        out.bottom = bottom;
        System.arraycopy(drops, 0, out.drops, 0, 256);
        out.packet = result;
        depths(level, layout, out, (cell, row) ->
                row < result.height() && result.block(cell & 15, row, cell >> 4).getBlock() == Blocks.WATER);
        return true;
    }

    /** Whether a voxel, by its column and its row from the far column's bottom, is water. */
    @FunctionalInterface interface Water { boolean at(int cell, int row); }

    /**
     * Sets how deep the water of a far column is (see {@link FarColumn#depths}) once a city stands on it. The city dredges its
     * harbours and fills its banks, and the terrain's depths are not its own.
     */
    static void depths(int level, CityPlan layout, FarColumn out, Water wet) {
        if (level == 0) return;
        byte[] depths = out.depths == null ? new byte[256] : out.depths;
        int step = 1 << level, base = out.bottom << (level + 4);
        boolean any = false;
        for (int cell = 0; cell < 256; cell++) {
            CityPlan.Cell city = layout.cells[cell];
            if (city != null && city.top() >= base) {
                int water = city.mappedWater(), poured = 0;
                if (water != Integer.MIN_VALUE) {
                    // What pours in from beside stands over it, in whole voxels.
                    int depth = water < base ? 0 : water - city.mappedBed();
                    for (int row = ((water - base) >> level) + 1; depth > 0 && wet.at(cell, row); row++) poured += step;
                    depths[cell] = (byte) Math.clamp(depth + poured, 0, 255);
                } else if (!city.overWater()) depths[cell] = 0;
                if (poured > 0 && out.poured == null) out.poured = new int[256];
                if (out.poured != null && (depths[cell] == 0 || water != Integer.MIN_VALUE)) out.poured[cell] = poured;
            }
            any |= depths[cell] != 0;
        }
        out.depths = any ? depths : null;
    }

    /** Keep the pending span mutable; flat facades allocate one Run per span, not per voxel. */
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
