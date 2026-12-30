package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * How soon a new view is sent to a player who turns round or teleports while the last one is still coming, over
 * made-up surface terrain (see {@link FarViewOrderSim}). Run with {@code EARTH_VIEW_ORDER_BENCH=1}; it prints
 * a table, and appends it to {@code EARTH_VIEW_ORDER_OUT} if that names a file.
 */
@EnabledIfEnvironmentVariable(named = "EARTH_VIEW_ORDER_BENCH", matches = "1")
class FarViewOrderBench {
    /** The made-up surface terrain, offering stand-ins. */
    private static final class Land extends SurfacePacketFixtures.Country {
        Land() { super(0); }
        @Override public boolean farPreviews(int level) { return level >= Far.PREVIEW_LEVEL; }
        @Override public void farPreview(int level, int columnX, int columnZ, io.earthplatform.minecraft.cubic.gen.FarColumn out) {
            farColumnCompact(level, columnX, columnZ, out);
        }
    }

    /** Ticks between shares of bytes (0 in process), and real columns and stand-ins the server makes a tick (0 for all asked for). */
    private static final int[][] SETTINGS = {{1, 200, 800}, {1, 50, 200}, {4, 200, 800}, {4, 50, 200}, {0, 0, 0}};

    @Test void bench(@TempDir Path worlds) throws Exception {
        StringBuilder out = new StringBuilder(made());
        out.append(String.format("%-9s %-10s %5s %-7s | %5s %4s %4s %4s | %5s %4s %4s %4s | %8s | %8s %8s | %7s %7s %6s %8s%n", "change", "rate", "made", "client",
                "land", "50%", "90%", "99%", "real", "50%", "90%", "99%", "unwanted", "standins", "unwanted", "refused", "retried", "KB/col", "KB/stand"));
        boolean[] halves = System.getenv("EARTH_VIEW_ORDER_SERVER_ONLY") != null ? new boolean[] {false} : new boolean[] {false, true};
        for (int[] setting : SETTINGS) for (boolean teleport : new boolean[] {false, true}) for (boolean linked : halves) {
            int every = setting[0];
            Path world = Files.createTempDirectory(worlds, "world");
            var pace = new FarViewOrderSim.Pace(new Land(), setting[1], setting[2]);
            try (var sim = new FarViewOrderSim(pace, world, every, linked)) {
                // Five seconds of the first view at the full rate, or as much of it at a quarter.
                int load = every == 0 ? 3 : 100 * every;
                for (int i = 0; i < load; i++) sim.tick();
                int unwanted = sim.unwanted, standIns = sim.standInsSent, unwantedStandIns = sim.unwantedStandIns, refused = sim.refused, expired = sim.expired, start = sim.ticks;
                if (teleport) sim.teleport(300_000, -200_000);
                else sim.look(0, -1);
                // The first land in each place, which may be a stand-in, and the real column.
                Arrival land = new Arrival(sim.drawnInView(), sim.shown), real = new Arrival(sim.drawnInView(), sim.sentAt.keySet());
                while ((!land.done() || !real.done()) && sim.ticks - start < 3000 * Math.max(1, every)) {
                    sim.tick();
                    land.look(sim.ticks - start);
                    real.look(sim.ticks - start);
                }
                out.append(String.format("%-9s %-10s %5s %-7s | %s | %s | %8d | %8d %8d | %7d %7d %6.1f %8.1f%n", teleport ? "teleport" : "turn",
                        every == 0 ? "in process" : 256 / every + " KB/t", setting[1] == 0 ? "all" : setting[1], linked ? "new" : "today's", land, real, sim.unwanted - unwanted,
                        sim.standInsSent - standIns, sim.unwantedStandIns - unwantedStandIns, sim.refused - refused, sim.expired - expired,
                        sim.columnBytes / 1024.0 / Math.max(1, sim.columnsSent), sim.standInBytes / 1024.0 / Math.max(1, sim.standInsSent)));
            }
        }
        System.out.print(out);
        String file = System.getenv("EARTH_VIEW_ORDER_OUT");
        if (file != null) Files.writeString(Path.of(file), out, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
    }

    /** What one thread takes to make a real column and a stand-in here, for judging {@link #SETTINGS}. */
    private static String made() {
        var generator = new Land();
        double[] millis = new double[2];
        for (int kind = 0; kind < 2; kind++) for (int round = 0; round < 2; round++) {
            long start = System.nanoTime();
            for (int i = 0; i < 300; i++) {
                int level = Far.PREVIEW_LEVEL + i % (Far.MAX_LEVEL - Far.PREVIEW_LEVEL + 1);
                var column = new io.earthplatform.minecraft.cubic.gen.FarColumn();
                if (kind == 0) generator.farColumnCompact(level, 40 * round + i % 20, 100 + i / 20, column);
                else generator.farPreview(level, 40 * round + i % 20, 200 + i / 20, column);
            }
            millis[kind] = (System.nanoTime() - start) / 300e6;
        }
        return String.format("one thread makes a real column in %.2f ms and a stand-in in %.2f ms%n", millis[0], millis[1]);
    }

    /** How many ticks it took until half, nine tenths and all but a hundredth of what was missing had been sent. */
    private static final class Arrival {
        private static final double[] SHARES = {0.5, 0.9, 0.99};
        private final LongOpenHashSet missing;
        private final LongSet sent;
        private final int all;
        private final int[] at = {-1, -1, -1};

        Arrival(LongOpenHashSet view, LongSet sent) {
            this.sent = sent;
            missing = view;
            missing.removeAll(sent);
            all = missing.size();
        }
        void look(int ticks) {
            missing.removeIf(sent::contains);
            for (int i = 0; i < 3; i++) if (at[i] < 0 && all - missing.size() >= SHARES[i] * all) at[i] = ticks;
        }
        boolean done() { return at[2] >= 0; }
        @Override public String toString() { return String.format("%5d %4d %4d %4d", all, at[0], at[1], at[2]); }
    }
}
