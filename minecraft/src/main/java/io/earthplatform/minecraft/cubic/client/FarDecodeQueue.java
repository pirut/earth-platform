package io.earthplatform.minecraft.cubic.client;

import java.util.Iterator;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Far columns and stand-ins received and not yet read. A player in the same process is never held back (see
 * {@code Throttle}), so a zoom could bring a thousand stand-ins and dozens of columns in one tick, every one read on the
 * render thread as it came. They wait here, and a tick reads them while its share of time lasts (see
 * {@link CubeWorkBudget}; the first always goes).
 *
 * <p>Real columns and stand-ins wait in two lanes, each in the order they came, and the real lane is read first: a real
 * column holds one of the few requests the client keeps open (see {@code FarRenderer#request}), and behind a thousand
 * stand-ins it held it for seconds. Stand-ins waiting still get a share of every tick, at least one of them, so a long
 * fill of real columns never leaves the zoomed view bare where only a stand-in has come. Nothing is dropped. One sent
 * again before it was read takes the place of the one waiting, where that one stood; a real column takes its stand-in
 * out of the stand-in lane, and a stand-in never takes the place of a real column. A real column waiting here still counts as asked for, so the plan does not ask for
 * it again; a stand-in waiting does not (see {@link #waitingReal}). Render thread only.
 */
final class FarDecodeQueue<T> {
    private final Long2ObjectLinkedOpenHashMap<T> real = new Long2ObjectLinkedOpenHashMap<>(), previews = new Long2ObjectLinkedOpenHashMap<>();
    private int peak;
    private FarFocus focus = FarFocus.EMPTY;
    private boolean reorder;

    void focus(FarFocus next) {
        focus = next;
        reorder = next.size() != 0 && size() != 0;
    }

    // Only touch the bounded focus prefix, regardless of how many old arrivals
    // are waiting. The two lanes retain independent time budgets.
    private void promote() {
        if (!reorder) return;
        reorder = false;
        for (int i = focus.size() - 1; i >= 0; i--) {
            long key = focus.key(i);
            if (real.getAndMoveToFirst(key) == null) previews.getAndMoveToFirst(key);
        }
    }
    /** Number of leading jobs in each lane visited by {@link #prepare} and eligible for out-of-order ready draining. */
    private int preparedReal, preparedPreviews;
    private boolean usedPrepare;
    private static final int DEFAULT_READY_SCAN = 64;

    /** Queues {@code payload} for {@code key}; false if it was left out, a stand-in for a key whose real column waits. */
    boolean offer(long key, T payload, boolean preview) {
        if (preview) {
            if (real.containsKey(key)) return false;
            previews.put(key, payload);
        } else {
            if (previews.remove(key) != null && preparedPreviews > previews.size()) {
                preparedPreviews = previews.size();
            }
            real.put(key, payload);
        }
        if (focus.size() != 0 && focus.rank(key) >= 0) reorder = true;
        peak = Math.max(peak, size());
        return true;
    }

    /** Whether anything for {@code key} waits, a real column or a stand-in. */
    boolean contains(long key) { return real.containsKey(key) || previews.containsKey(key); }

    /** Whether the real column for {@code key} waits: it is on its way, and asking for it again would only make it twice. */
    boolean waitingReal(long key) { return real.containsKey(key); }

    int size() { return real.size() + previews.size(); }

    /** The most that waited at once since the last call. */
    int takePeak() {
        int most = peak;
        peak = size();
        return most;
    }

    /**
     * Reads the waiting ones for {@code nanos} from {@code start} (both on {@code clock}), each lane in order: the real
     * columns first, until {@code standInNanos} before the deadline while stand-ins wait, then the stand-ins until the
     * deadline. The first of each lane always goes (see {@link CubeWorkBudget}), so a tick reads at least one stand-in
     * whenever any wait, even past the deadline; every stand-in after it starts before the deadline. Returns how many
     * were read.
     */
    int drain(long start, long nanos, long standInNanos, LongSupplier clock, Consumer<T> read) {
        long share = previews.isEmpty() ? 0 : Math.clamp(standInNanos, 0, nanos);
        int n = drain(real, new CubeWorkBudget(start, nanos - share, Integer.MAX_VALUE), clock, read);
        preparedReal = Math.max(0, preparedReal - n);
        if (previews.isEmpty()) return n;
        // The tick's own deadline: a real read that ran over leaves the stand-ins their one, and no more.
        int p = drain(previews, new CubeWorkBudget(start, nanos, Integer.MAX_VALUE), clock, read);
        preparedPreviews = Math.max(0, preparedPreviews - p);
        return n + p;
    }

    private static <T> int drain(Long2ObjectLinkedOpenHashMap<T> lane, CubeWorkBudget budget, LongSupplier clock, Consumer<T> read) {
        int n = 0;
        for (Iterator<T> it = lane.values().iterator(); it.hasNext(); ) {
            if (!budget.take(clock.getAsLong())) break;
            T payload = it.next();
            it.remove();
            read.accept(payload);
            n++;
        }
        return n;
    }

    /** Submit in lane order, interleaved so a short scheduling budget still feeds both workers. */
    void prepare(int limit, long deadline, LongSupplier clock, Consumer<T> prepare) {
        promote();
        usedPrepare = true;
        var realJobs = real.values().iterator();
        var previewJobs = previews.values().iterator();
        int realLeft = limit, previewLeft = limit;
        int visitedReal = 0, visitedPreviews = 0;
        while (clock.getAsLong() < deadline) {
            boolean hasReal = realLeft > 0 && realJobs.hasNext();
            boolean hasPreview = previewLeft > 0 && previewJobs.hasNext();
            if (!hasReal && !hasPreview) break;
            if (hasPreview && (previewNext || !hasReal)) {
                prepare.accept(previewJobs.next());
                previewLeft--;
                visitedPreviews++;
                previewNext = false;
            } else {
                prepare.accept(realJobs.next());
                realLeft--;
                visitedReal++;
                previewNext = hasPreview;
            }
        }
        if (visitedReal > preparedReal) preparedReal = visitedReal;
        if (visitedPreviews > preparedPreviews) preparedPreviews = visitedPreviews;
    }

    private boolean previewNext;

    void drainReady(long start, long nanos, long previewShare, LongSupplier clock,
                   java.util.function.Predicate<T> ready, java.util.function.ToLongFunction<T> install) {
        long deadline = start + nanos;
        long reserve = previews.isEmpty() ? 0 : previewShare;
        long realWork = installReady(real, false, deadline - reserve, nanos - reserve, clock, ready, install);
        // Account for the unpacking that used to run inside this budget. Moving it off-thread
        // must not flood the meshers and compete with the real zoom patch during a pan.
        installReady(previews, true, deadline, Math.max(reserve, nanos - realWork), clock, ready, install);
    }

    private long installReady(Long2ObjectLinkedOpenHashMap<T> lane, boolean preview, long deadline, long credit, LongSupplier clock,
                              java.util.function.Predicate<T> ready, java.util.function.ToLongFunction<T> install) {
        int scanLimit = usedPrepare ? (preview ? preparedPreviews : preparedReal) : DEFAULT_READY_SCAN;
        long spent = 0;
        int scanned = 0, installed = 0;
        for (var it = lane.values().iterator(); it.hasNext() && scanned < scanLimit && spent < credit && clock.getAsLong() - deadline < 0;) {
            T job = it.next();
            scanned++;
            if (!ready.test(job)) continue;
            it.remove();
            installed++;
            spent += install.applyAsLong(job);
        }
        if (usedPrepare && installed > 0) {
            if (preview) preparedPreviews = Math.max(0, preparedPreviews - installed);
            else preparedReal = Math.max(0, preparedReal - installed);
        }
        return spent;
    }

    void clear() {
        focus(FarFocus.EMPTY);
        real.clear();
        previews.clear();
        preparedReal = 0;
        preparedPreviews = 0;
        usedPrepare = false;
        previewNext = false;
    }
}
