package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** Counts how often far columns are meshed: {@code EARTH_FRAME_BENCH=1}. */
class FarMeshCountBench {
    /**
     * How often a column is meshed while a view loads: the renderer's own rules for what an arrival has meshed again,
     * with columns coming in the order they are asked for, and stand-in meshers that take {@code DONE} ticks for each of
     * at most 512 at once, first meshes first. What finishes where in a real game differs, so this is an estimate.
     */
    @SuppressWarnings("unchecked") @Test void meshesPerColumn() throws Throwable {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("EARTH_FRAME_BENCH")));
        var before = FarRendererFixture.game(FarRendererFixture.emptyGame());
        final int DONE = 2;
        try {
            var gen = new SurfacePacketFixtures.Country(0);
            FarColumn[] samples = new FarColumn[Far.MAX_LEVEL + 1];
            LongArrayList keys = new LongArrayList();
            Far.around(3000, -2000, Far.MIN_LEVEL, Far.hole(), Far.outer(), keys::add);
            for (long key : keys) if (samples[Far.level(key)] == null) {
                FarColumn column = new FarColumn();
                gen.farColumnCompact(Far.level(key), Far.x(key), Far.z(key), column);
                if (column.packet != null) samples[Far.level(key)] = column;
            }
            keys.sort((a, b) -> Long.compare(FarRenderer.priority(a, 3000, -2000, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer(), (level, x, z, bx, bz) -> false),
                    FarRenderer.priority(b, 3000, -2000, 0, 1, Far.MIN_LEVEL, Far.hole(), Far.outer(), (level, x, z, bx, bz) -> false)));
            for (int perTick : new int[] {50, 225, 1000}) {
                FarRenderer renderer = FarRendererFixture.renderer();
                Object pipe = LocalPipe.attach(FarRendererFixture.DIMENSION);
                var columns = (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<FarRenderer.Column>) FarRendererFixture.get(renderer, "columns");
                var due = (java.util.Set<FarRenderer.Column>) FarRendererFixture.get(renderer, "dueColumns");
                var places = (FarPlaces<FarRenderer.Column>) FarRendererFixture.get(renderer, "places");
                var building = new java.util.ArrayDeque<java.util.Map.Entry<Integer, FarRenderer.Column>>();
                var counts = new FarWorkCounts();
                int sent = 0, tick = 1;
                for (; sent < keys.size() || !due.isEmpty() || !building.isEmpty(); tick++) {
                    FarRendererFixture.set(FarRenderer.class, renderer, "ticks", tick);
                    int until = Math.min(keys.size(), sent + perTick);
                    for (; sent < until; sent++) {
                        long key = keys.getLong(sent);
                        FarColumn sample = samples[Far.level(key)];
                        LocalPipe.sendFar(FarRendererFixture.DIMENSION, new LocalPipe.FarColumn(key, sample.packet.bottom(), null, sample.drops, sample.packet, false, 1));
                    }
                    while (columns.size() < sent) { renderer.install(); Thread.sleep(0, 200_000); }
                    while (!building.isEmpty() && building.peek().getKey() <= tick) {
                        var column = building.poll().getValue();
                        column.building = false;
                        column.meshed = true;
                        places.meshed(column);
                        if (column.stale && column.due < 0) { column.due = tick + 3; due.add(column); }
                    }
                    int now = tick;
                    var ready = due.stream().filter(column -> column.due <= now)
                            .sorted(java.util.Comparator.comparing((FarRenderer.Column column) -> !column.building).thenComparing(column -> column.meshed)).toList();
                    for (var column : ready) {
                        if (!column.building && building.size() >= 512) break;
                        column.due = -1;
                        due.remove(column);
                        if (column.building) { column.stale = true; continue; }
                        column.building = true;
                        column.stale = false;
                        counts.meshing(++column.meshings, true);
                        building.add(java.util.Map.entry(tick + DONE, column));
                    }
                }
                var found = counts.take();
                System.out.printf(Locale.ROOT, "FRAMEWORK meshes-per-column arriving=%d/tick columns=%d meshes=%d each=%.2f ticks=%d%n",
                        perTick, found.loadingFirst(), found.loadingMeshes(), found.meshesPerColumn(), tick);
                LocalPipe.detach(FarRendererFixture.DIMENSION, pipe);
            }
        } finally { FarRendererFixture.game(before); }
    }
}
