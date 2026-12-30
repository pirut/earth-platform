package io.earthplatform.minecraft.cubic.gen;

import com.sun.management.ThreadMXBean;
import io.earthplatform.minecraft.cubic.CubeCodec;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Run unchanged against both builds. Includes the terrain generator and payload encoding, without disk or network. */
@EnabledIfEnvironmentVariable(named = "EARTH_HORIZON_BENCH", matches = "1")
class FarHorizonBench {
    private static volatile Object sink;

    @Test void surfaceCost() throws Exception {
        var cliffs = new SurfacePacketFixtures.Country(0);
        var flat = new SurfacePacketFixtures.Country(5);
        var wall = new SurfacePacketFixtures.Country(6);
        // Three full warm-up passes, then five measured passes on disjoint positions.
        for (int pass = 0; pass < 8; pass++) {
            for (int level : new int[] {0, 1, 2, 3, 5, 8}) {
                measure("cliffs", cliffs, level, pass);
                if (level == 0) {
                    measure("flat", flat, level, pass);
                    measure("wall900", wall, level, pass);
                }
                if (level >= 5) measure("preview+final", cliffs, level, pass);
            }
        }
    }

    private static void measure(String scene, SurfaceGenerator generator, int level, int pass) throws Exception {
        var ids = SurfacePacketFixtures.biomes().asHolderIdMap();
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        bean.setThreadAllocatedMemoryEnabled(true);
        bean.setThreadCpuTimeEnabled(true);
        long thread = Thread.currentThread().threadId();
        int n = 128;
        long[] generation = new long[n], encoded = new long[n], allocated = new long[n];
        long bytes = 0, rows = 0, compact = 0;
        boolean promote = scene.equals("preview+final");
        for (int i = -32; i < n; i++) {
            int x = (i & 15) - 8, z = (i >> 4) - 4 + 12 * pass + (promote ? 100 : 0);
            long before = bean.getThreadAllocatedBytes(thread), start = bean.getCurrentThreadCpuTime();
            if (promote) {
                var preview = new FarColumn();
                generator.farPreview(level, x, z, preview);
                sink = preview;
            }
            FarColumn column = new FarColumn();
            generator.farColumnCompact(level, x, z, column);
            long made = bean.getCurrentThreadCpuTime();
            int size = 0;
            if (column.packet != null && column.sections.isEmpty()) {
                byte[] payload = column.packet.encode(ids);
                sink = payload;
                size = payload.length;
            } else {
                for (var section : column.sections) {
                    byte[] payload = section == null ? null : CubeCodec.sectionBytes(section);
                    sink = payload;
                    size += 4 + (payload == null ? 0 : payload.length);
                }
            }
            long end = bean.getCurrentThreadCpuTime();
            if (i < 0) continue;
            allocated[i] = bean.getThreadAllocatedBytes(thread) - before;
            generation[i] = made - start;
            encoded[i] = end - start;
            bytes += size;
            if (column.packet != null) compact++;
            rows += column.packet != null ? column.packet.height() : column.sections.size() * 16;
        }
        Arrays.sort(generation);
        Arrays.sort(encoded);
        Arrays.sort(allocated);
        System.out.printf(Locale.ROOT, "HORIZON %s L%d pass=%d n=%d compact=%d rows=%.1f gen_us=%.2f total_us=%.2f p95_us=%.2f alloc=%d payload=%.1f%n",
                scene, level, pass, n, compact, rows / (double)n, generation[n/2] / 1e3, encoded[n/2] / 1e3,
                encoded[121] / 1e3, allocated[n/2], bytes / (double)n);
    }
}
