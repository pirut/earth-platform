package io.earthplatform.minecraft.cubic;

import com.google.gson.Gson;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.server.MinecraftServer;

/** Run one of Earth's benchmark bodies after the dedicated loader has bootstrapped. */
public final class ServerBench {
    private ServerBench() {}

    public static void run(MinecraftServer server, Path output, String benchmark) {
        try {
            Files.createDirectories(output);
            var bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
            if (!bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation unavailable");
            bean.setThreadAllocatedMemoryEnabled(true);
            Files.writeString(output.resolve("bench.pid"), Long.toString(ProcessHandle.current().pid()));
            long before = bean.getTotalThreadAllocatedBytes();
            long start = System.nanoTime();
            switch (benchmark) {
                case "CubicBench" -> new CubicBench().bench();
                case "FirstVisitBench" -> new FirstVisitBench().visit();
                default -> throw new IllegalArgumentException("Unknown benchmark " + benchmark);
            }
            double seconds = (System.nanoTime() - start) / 1.0e9;
            long allocated = bean.getTotalThreadAllocatedBytes() - before;
            Files.writeString(output.resolve("benchmark.json"), new Gson().toJson(Map.of(
                    "benchmark", benchmark, "methodSeconds", seconds, "allocatedBytes", allocated,
                    "processors", Runtime.getRuntime().availableProcessors(), "maxHeap", Runtime.getRuntime().maxMemory())));
            Files.writeString(output.resolve("COMPLETE"), benchmark + "\n");
        } catch (Exception failure) {
            throw new IllegalStateException("Dedicated benchmark failed", failure);
        } finally {
            server.halt(false);
        }
    }
}
