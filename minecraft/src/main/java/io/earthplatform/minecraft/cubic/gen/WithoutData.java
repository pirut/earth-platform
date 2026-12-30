package io.earthplatform.minecraft.cubic.gen;

/**
 * A mark for a decision made without its data: a data host refuses or is away, so what was decided stands for now and
 * must not be kept, or one thread would go on answering from it while another has the data.
 *
 * <p>A generator calls {@link #mark} where it goes on without the data. A cache takes {@link #count} before it makes an
 * entry and keeps the entry only if nothing was {@link #markedSince}. It is a count per thread and not a flag, so nested
 * work has nothing to save or clear: every outer decision sees the marks made inside it. A thread that waits for
 * another's work sees no mark of it, so where that work was not kept the waiter marks itself.
 */
public final class WithoutData {
    private static final ThreadLocal<int[]> MARKS = ThreadLocal.withInitial(() -> new int[1]);

    private WithoutData() {}

    /** What this thread is deciding lacks data it should have had. */
    public static void mark() { MARKS.get()[0]++; }

    /** To give to {@link #markedSince} once a decision is made. */
    public static int count() { return MARKS.get()[0]; }

    /** Whether anything on this thread was decided without its data since {@link #count} gave this. */
    public static boolean markedSince(int count) { return MARKS.get()[0] != count; }
}
