package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.geography.globe.MemoryPressure;
import java.lang.management.ManagementFactory;
import java.util.Locale;

/**
 * How much far terrain is kept that the view no longer wants, so that going back to a place shows it at once: a number
 * of bytes, graphics memory and Java's together, and not an age. It was a minute, however much room there was, so two
 * minutes away meant the whole view was sent and meshed again. What the view wants itself is never counted.
 */
final class FarKeepBudget {
    /** The most kept by default: about one more view at the default sharpness, some 17,000 columns. */
    static final long MOST = 448L << 20;
    /** The least kept unless told otherwise, about what lies just behind the player: with none, every turn and step back sent columns again. */
    static final long LEAST = 64L << 20;
    /** The share kept while Java's memory is short, as other caches (see {@link MemoryPressure#scaled}). */
    private static final int SHORT = 4;
    /**
     * Most columns kept however small they are: open sea weighs little, and each still takes a place in the tables the
     * planner goes over.
     */
    static final int COLUMNS = 24_000;
    /** Most columns held in all, wanted ones too, before fewer are kept: every GL has room for 65,536 column slots. */
    private static final int SLOTS = 60_000;
    /** Columns always kept, even where the view alone takes up those slots. */
    private static final int SPARE = 4000;

    private final long bytes;

    FarKeepBudget(long bytes) { this.bytes = bytes; }

    /** The budget for this machine, or what {@code -Dearthplatform.far.keepMb} says, 0 for nothing. */
    static FarKeepBudget here() {
        Integer set = Integer.getInteger("earthplatform.far.keepMb");
        if (set != null) return new FarKeepBudget((long) Math.clamp(set, 0, 8192) << 20);
        return new FarKeepBudget(standard(Runtime.getRuntime().maxMemory(), machineMemory(),
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac")));
    }

    /**
     * At most an eighth of what Java may use, as a third of a column is there, and a 32nd of the machine's memory, 0 for
     * not known. Half of that on a Mac, whose graphics memory is the same memory.
     */
    static long standard(long heap, long machine, boolean mac) {
        long most = Math.min(MOST, heap / 8);
        if (machine > 0) most = Math.min(most, machine / 32);
        return Math.max(LEAST, mac ? most / 2 : most);
    }

    /** The machine's memory in bytes, or 0 where Java does not say. By name: a build for one Java release cannot see the type. */
    private static long machineMemory() {
        try {
            Object system = ManagementFactory.getOperatingSystemMXBean();
            return (long) Class.forName("com.sun.management.OperatingSystemMXBean").getMethod("getTotalMemorySize").invoke(system);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unknown) {
            return 0;
        }
    }

    /** What may be kept now, in bytes. */
    long bytes() { return MemoryPressure.cachesSmall() ? bytes / SHORT : bytes; }

    /** How many columns may be kept beside a view of {@code wanted}. */
    static int columns(int wanted) { return Math.clamp(SLOTS - wanted, SPARE, COLUMNS); }

    /**
     * How many bytes too much is kept, 0 or less for none: {@code keptBytes} in {@code kept} columns, beside a view of
     * {@code wanted}. A column too many counts as one of the usual size.
     */
    long over(long keptBytes, int kept, int wanted) {
        return Math.max(keptBytes - bytes(), (long) (kept - columns(wanted)) * USUAL);
    }

    /** About what a column takes. */
    static final long USUAL = 16L << 10;
}
