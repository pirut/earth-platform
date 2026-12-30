package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Away for two minutes and back, and a long flight, at the default sharpness (see {@link FarTrip}): {@code
 * EARTH_FRAME_BENCH=1}, with some 3 GB of heap. The same file runs on a build from before columns were kept by
 * memory. The server's columns are made in no time and never leave this process, so coming back without what was kept
 * is as fast here as it can be; and there is no GL, so what uploads cost is not in it, and times are until the land is
 * held and meshed, ready to draw: no frame is drawn.
 */
class FarTripBench {
    private static final long TICK = 50_000_000L;
    private static final int AWAY = 3_000_000;

    /** The sample columns, made before the trip begins: an Earth column takes too long to make for the first ticks to wait on. */
    private static FarTrip.Samples warmed(io.earthplatform.minecraft.cubic.gen.CubeGenerator from) {
        var samples = new FarTrip.Samples(from);
        long bytes = 0;
        for (int level = io.earthplatform.minecraft.cubic.far.Far.MIN_LEVEL; level <= io.earthplatform.minecraft.cubic.far.Far.MAX_LEVEL; level++)
            for (int kind = 0; kind < 4; kind++) {
                var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                samples.farColumnCompact(level, kind, 0, column);
                int took = FarContent.bytes(column.sections.isEmpty() ? null : column.sections.toArray(net.minecraft.world.level.chunk.LevelChunkSection[]::new), column.packet);
                bytes += took;
                System.out.printf(Locale.ROOT, "TRIP sample level=%d kind=%d packet=%b java=%d bytes%n", level, kind, column.packet != null, took);
            }
        return samples;
    }

    @Test void bench(@TempDir Path world) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue("1".equals(System.getenv("EARTH_FRAME_BENCH")));
        var game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        var thread = FarRendererFixture.renderThread(Thread.currentThread());
        try (var earth = io.earthplatform.minecraft.cubic.earth.TripEarth.hills();
                FarTrip trip = new FarTrip(world, warmed(earth.generator()), 256L << 20, false)) {
            var pace = (FarFramePace) trip.get("pace");
            for (int i = 0; i < 100; i++) pace.frame(1_000_000_000L / 60);
            if (trip.has("keep")) trip.set("keep", new FarKeepBudget(FarKeepBudget.standard(4L << 30, 16L << 30, false)));
            for (int round = 1; round <= 3; round++) {
                trip.go(0, round * AWAY);
                trip.settle(3000);
                trip.go(AWAY, round * AWAY);
                trip.settle(3000);
                trip.ticks(2400);
                report("away", round, trip);
                back(round, trip);
            }
            // What is left of a view after two minutes where there is less room than it takes: a Mac's, and half of that.
            if (trip.has("keep")) for (int mib : new int[] {224, 112}) {
                int place = 10 + mib;
                trip.set("keep", new FarKeepBudget((long) mib << 20));
                trip.go(0, place * AWAY / 10);
                trip.settle(3000);
                trip.go(AWAY, place * AWAY / 10);
                trip.settle(3000);
                trip.ticks(2400);
                var view = FarTrip.view(0, place * AWAY / 10);
                System.out.printf(Locale.ROOT, "TRIP budget=%d MiB view=%d held=%d, at their own level=%d (%d%%)%n", mib, view.size(), trip.drawn(view),
                        trip.drawable(view, 0, place * AWAY / 10), 100 * trip.drawable(view, 0, place * AWAY / 10) / view.size());
                trip.set("keep", new FarKeepBudget(FarKeepBudget.standard(4L << 30, 16L << 30, false)));
            }
            blocks(trip);
            long most = 0, bytes = 0;
            trip.mostColumns = 0;
            for (int tick = 0; tick < 1500; tick++) {
                // 400 blocks a second, 25 seconds of ticks a second.
                trip.go(trip.bx + 20, trip.bz);
                trip.tick(1, 5_000_000);
                if (tick % 10 == 0) most = Math.max(most, bytes = held(trip));
            }
            System.out.printf(Locale.ROOT, "TRIP flight blocks=%d most held=%d columns, %.0f MB, %s%n", 1500 * 20, trip.mostColumns, most / 1e6, blocks(trip));
        } finally {
            FarRendererFixture.game(game);
            FarRendererFixture.renderThread(thread);
        }
    }

    /** Bytes of meshes, and of Java's memory, held: about, and counted here, as an older build does not. */
    private static long held(FarTrip trip) {
        long bytes = 0;
        for (var column : trip.columns.values()) bytes += column.bytes + 1200 + (column.packet == null ? 0 : 1800 + 8L * column.packet.runCount());
        return bytes;
    }

    /** How long the render thread was held at a time since this was last asked: other programs stop it too, so the longest alone says little. */
    private static String blocks(FarTrip trip) {
        double[] calls = trip.calls.toDoubleArray();
        java.util.Arrays.sort(calls);
        String line = String.format(Locale.ROOT, "calls=%d p99=%.2f p99.9=%.2f ms, longest %.2f (%s), %.2f with Java collecting", calls.length,
                calls[calls.length * 99 / 100], calls[(int) (calls.length * 999L / 1000)], trip.longest, trip.longestWhat, trip.longestCollecting);
        trip.calls.clear();
        trip.longest = trip.longestCollecting = 0;
        return line;
    }

    private static void report(String what, int round, FarTrip trip) {
        System.out.printf(Locale.ROOT, "TRIP round=%d %s held=%d columns, %.0f MB, %s%n", round, what, trip.columns.size(), held(trip) / 1e6, blocks(trip));
    }

    private static void back(int round, FarTrip trip) throws Exception {
        LongArrayList view = FarTrip.view(0, round * AWAY);
        int meshes = trip.meshes;
        trip.asked.clear();
        long begun = System.nanoTime();
        trip.go(0, round * AWAY);
        StringBuilder shares = new StringBuilder();
        int[] wanted = {50, 90, 99, 100};
        int next = 0;
        for (int tick = 0; tick < 2000; tick++) {
            trip.tick(3, TICK);
            int drawn = trip.drawn(view);
            while (next < 4 && drawn * 100L >= (long) wanted[next] * view.size())
                shares.append(String.format(Locale.ROOT, " %d%% ready=%.2fs/%d frames", wanted[next++], (System.nanoTime() - begun) / 1e9, 3 * (tick + 1)));
            if (next == 4 && trip.settled() && tick > 40) break;
        }
        System.out.printf(Locale.ROOT, "TRIP round=%d back view=%d%s meshed=%d asked=%d all quiet=%.2fs%n", round, view.size(), shares, trip.meshes - meshes, trip.asked.size(), (System.nanoTime() - begun) / 1e9);
        report("back", round, trip);
    }
}
