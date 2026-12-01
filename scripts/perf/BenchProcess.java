import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;

/** A fresh JVM per benchmark; allocation includes bootstrap and all benchmark threads. */
public final class BenchProcess {
    public static void main(String[] args) {
        int code = 0;
        try { run(args); }
        catch (Throwable failure) { failure.printStackTrace(); code = 1; }
        // A JUnit/Gradle worker also exits after the test; loader background threads must not hang it.
        System.exit(code);
    }

    private static void run(String[] args) throws Throwable {
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) throw new IllegalStateException("No allocation counter");
        bean.setThreadAllocatedMemoryEnabled(true);
        long bytes = bean.getTotalThreadAllocatedBytes();
        if (bytes < 0) throw new IllegalStateException("No aggregate allocation counter");
        long start = System.nanoTime();
        boolean success = false;
        try {
            // The same transforming loader installed by NeoForge JUnitService.
            Class<?> wrapper = Class.forName("net.neoforged.fml.junit.LaunchWrapper");
            ClassLoader loader = (ClassLoader) wrapper.getMethod("getTransformingLoader").invoke(null);
            Thread.currentThread().setContextClassLoader(loader);
            Class<?> type = Class.forName("io.earthplatform.minecraft.cubic." + args[0], true, loader);
            var constructor = type.getDeclaredConstructor(); constructor.setAccessible(true);
            var method = type.getDeclaredMethod(args[0].equals("CubicBench") ? "bench" : "visit");
            method.setAccessible(true);
            method.invoke(constructor.newInstance());
            success = true;
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        } finally {
            Files.writeString(Path.of(args[1]), "{\"success\":" + success + ",\"elapsedSeconds\":"
                    + (System.nanoTime() - start) / 1e9 + ",\"allocatedBytes\":"
                    + (bean.getTotalThreadAllocatedBytes() - bytes) + "}\n");
        }
    }
}
