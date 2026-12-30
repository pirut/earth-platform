package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Far columns and stand-ins received and not yet read. A player in the same process is never held back (see
 * {@code Throttle}), so a zoom could bring a thousand stand-ins and dozens of columns in one tick, every one read on the
 * render thread as it came. They wait here, and each frame reads them while its share of time lasts (see
 * {@link FarInstallBudget}).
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
    /** One waiting, and whether its reading has begun. */
    private static final class Slot<T> {
        T payload;
        boolean begun;

        Slot(T payload) { this.payload = payload; }
    }

    /**
     * The jobs of one kind in the order they are installed, and apart from them those not begun. Going from the front
     * past every job already begun, each frame, took a quarter of the budget at 1,000 frames a second.
     */
    private static final class Lane<T> {
        final Long2ObjectLinkedOpenHashMap<Slot<T>> jobs = new Long2ObjectLinkedOpenHashMap<>();
        /** Exactly those of {@link #jobs} not begun, in the same order unless {@link #relist} is set. */
        final Long2ObjectLinkedOpenHashMap<Slot<T>> fresh = new Long2ObjectLinkedOpenHashMap<>();
        boolean relist;
        /** At least as many as stand ahead of a job begun: a begun one sent again, or moved to the front by the focus. */
        int ahead;

        int begun() { return jobs.size() - fresh.size(); }

        void put(long key, T payload) {
            Slot<T> there = jobs.get(key);
            if (there != null && !there.begun) {
                there.payload = payload;
                return;
            }
            Slot<T> slot = new Slot<>(payload);
            jobs.put(key, slot);
            fresh.put(key, slot);
            // It stands where the one begun stood.
            if (there != null) relist = true;
        }

        void remove(long key) {
            jobs.remove(key);
            fresh.remove(key);
        }

        boolean toFront(long key) {
            Slot<T> slot = jobs.getAndMoveToFirst(key);
            if (slot != null && !slot.begun) relist = true;
            return slot != null;
        }

        /** Puts {@link #fresh} back in order after jobs were moved or sent again. */
        void order() {
            if (!relist) return;
            relist = false;
            fresh.clear();
            ahead = 0;
            for (var entry : jobs.long2ObjectEntrySet()) {
                if (entry.getValue().begun) ahead = fresh.size();
                else fresh.put(entry.getLongKey(), entry.getValue());
            }
        }

        /** How many not begun are among the first {@code limit} jobs. */
        int within(int limit) {
            if (fresh.isEmpty() || limit >= jobs.size()) return fresh.size();
            int places = 0, found = 0;
            if (ahead > 0) for (var it = jobs.values().iterator(); it.hasNext() && places < limit && found < ahead; places++) if (!it.next().begun) found++;
            // From here on, the ones begun come first.
            int begunLeft = begun() - (places - found);
            return found + Math.clamp((long) limit - places - begunLeft, 0, fresh.size() - found);
        }

        /** Begins the next one; false if it was refused, and is still the next. */
        boolean begin(Predicate<T> start) {
            Slot<T> slot = fresh.get(fresh.firstLongKey());
            if (!start.test(slot.payload)) return false;
            fresh.removeFirst();
            slot.begun = true;
            if (ahead > 0) ahead--;
            return true;
        }

        void clear() {
            jobs.clear();
            fresh.clear();
            relist = false;
            ahead = 0;
        }
    }

    private final Lane<T> real = new Lane<>(), previews = new Lane<>();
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
            if (!real.toFront(key)) previews.toFront(key);
        }
    }
    /** Once {@link #prepare} has run, only jobs begun are looked at to be installed. */
    private boolean usedPrepare;
    private static final int DEFAULT_READY_SCAN = 64;

    /** Queues {@code payload} for {@code key}; false if it was left out, a stand-in for a key whose real column waits. */
    boolean offer(long key, T payload, boolean preview) {
        if (preview) {
            if (real.jobs.containsKey(key)) return false;
            previews.put(key, payload);
        } else {
            previews.remove(key);
            real.put(key, payload);
        }
        if (focus.size() != 0 && focus.rank(key) >= 0) reorder = true;
        peak = Math.max(peak, size());
        return true;
    }

    /** Whether anything for {@code key} waits, a real column or a stand-in. */
    boolean contains(long key) { return real.jobs.containsKey(key) || previews.jobs.containsKey(key); }

    /** Whether the real column for {@code key} waits: it is on its way, and asking for it again would only make it twice. */
    boolean waitingReal(long key) { return real.jobs.containsKey(key); }

    int size() { return real.jobs.size() + previews.jobs.size(); }

    /** How many wait in one lane, the stand-ins' or the real columns'. */
    int waiting(boolean preview) { return (preview ? previews : real).jobs.size(); }

    /** How many of a lane have begun, and how many are kept as not begun. */
    int begun(boolean preview) { return (preview ? previews : real).begun(); }
    int fresh(boolean preview) { return (preview ? previews : real).fresh.size(); }

    /** Picks what {@link #drop} lets go of. */
    interface Which { boolean test(long key, boolean preview); }

    /** Hears of one let go by {@link #drop}. */
    interface Dropped { void accept(long key, boolean preview); }

    /** Lets go of everything waiting that {@code which} picks, read already or not. */
    void drop(Which which, Dropped dropped) {
        drop(real, false, which, dropped);
        drop(previews, true, which, dropped);
    }

    private static <T> void drop(Lane<T> lane, boolean preview, Which which, Dropped dropped) {
        for (var it = lane.jobs.long2ObjectEntrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            long key = entry.getLongKey();
            if (!which.test(key, preview)) continue;
            it.remove();
            lane.fresh.remove(key);
            dropped.accept(key, preview);
        }
    }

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
        long share = previews.jobs.isEmpty() ? 0 : Math.clamp(standInNanos, 0, nanos);
        int n = drain(real, new CubeWorkBudget(start, nanos - share, Integer.MAX_VALUE), clock, read);
        if (previews.jobs.isEmpty()) return n;
        // The tick's own deadline: a real read that ran over leaves the stand-ins their one, and no more.
        return n + drain(previews, new CubeWorkBudget(start, nanos, Integer.MAX_VALUE), clock, read);
    }

    private static <T> int drain(Lane<T> lane, CubeWorkBudget budget, LongSupplier clock, Consumer<T> read) {
        int n = 0;
        for (var it = lane.jobs.long2ObjectEntrySet().iterator(); it.hasNext(); ) {
            if (!budget.take(clock.getAsLong())) break;
            var entry = it.next();
            long key = entry.getLongKey();
            T payload = entry.getValue().payload;
            it.remove();
            lane.fresh.remove(key);
            read.accept(payload);
            n++;
        }
        return n;
    }

    /**
     * Begins those not begun among the first {@code limit} jobs of each lane, in lane order; interleaved so a short
     * scheduling budget still feeds both workers. {@code start} is false for one that could not begin yet: its lane
     * stops there, and it is the first the next time.
     */
    void prepare(int limit, long deadline, LongSupplier clock, Predicate<T> start) {
        promote();
        real.order();
        previews.order();
        usedPrepare = true;
        int realLeft = real.within(limit), previewLeft = previews.within(limit);
        while ((realLeft > 0 || previewLeft > 0) && clock.getAsLong() < deadline) {
            if (previewLeft > 0 && (previewNext || realLeft == 0)) {
                previewLeft = previews.begin(start) ? previewLeft - 1 : 0;
                previewNext = false;
            } else {
                realLeft = real.begin(start) ? realLeft - 1 : 0;
                previewNext = previewLeft > 0;
            }
        }
    }

    private boolean previewNext;

    /**
     * Real columns installed while stand-ins waited and none of them was; at {@link #STAND_INS_TURN} the stand-ins go
     * first once. With columns that each take more than a frame has, the real ones took every frame.
     */
    private int realsSince;
    static final int STAND_INS_TURN = 3;
    /** Jobs begun that are looked at past the deadline for one to install, if none was, and jobs not begun passed over on the way. */
    static final int LATE_LOOKS = 64, LATE_SKIPS = 1024;
    /** Installed by this {@link #drainReady}. */
    private int gone;

    /**
     * Installs up to {@code most} jobs that are {@code ready} for {@code nanos} from {@code start}, {@code previewShare}
     * of it the stand-ins'. However little time there is, one goes if any of the first {@link #LATE_LOOKS} begun is ready.
     */
    void drainReady(long start, long nanos, long previewShare, int most, LongSupplier clock,
                   Predicate<T> ready, java.util.function.ToLongFunction<T> install) {
        long deadline = start + nanos;
        long reserve = previews.jobs.isEmpty() ? 0 : previewShare;
        gone = 0;
        boolean standInsWait = !previews.jobs.isEmpty();
        if (!standInsWait) realsSince = 0;
        if (realsSince >= STAND_INS_TURN) {
            long work = installReady(previews, most, start + reserve, reserve, clock, ready, install);
            // Back to the real ones first the next time, or on with the turn if no stand-in was ready.
            if (gone > 0) realsSince = 0;
            installReady(real, most, deadline, nanos - work, clock, ready, install);
            return;
        }
        long realWork = installReady(real, most, deadline - reserve, nanos - reserve, clock, ready, install);
        int reals = gone;
        // Account for the unpacking that used to run inside this budget. Moving it off-thread
        // must not flood the meshers and compete with the real zoom patch during a pan.
        installReady(previews, most, deadline, Math.max(reserve, nanos - realWork), clock, ready, install);
        realsSince = !standInsWait || gone > reals ? 0 : realsSince + reals;
    }

    private long installReady(Lane<T> lane, int most, long deadline, long credit, LongSupplier clock,
                              Predicate<T> ready, java.util.function.ToLongFunction<T> install) {
        int left = usedPrepare ? lane.begun() : DEFAULT_READY_SCAN, looks = 0, skips = 0;
        long spent = 0;
        for (var it = lane.jobs.long2ObjectEntrySet().iterator(); it.hasNext() && left > 0 && gone < most; ) {
            boolean late = spent >= credit || clock.getAsLong() - deadline >= 0;
            if (late && (gone > 0 || looks == LATE_LOOKS || skips == LATE_SKIPS)) break;
            var entry = it.next();
            Slot<T> slot = entry.getValue();
            if (usedPrepare && !slot.begun) {
                if (late) skips++;
                continue;
            }
            left--;
            if (late) looks++;
            if (!ready.test(slot.payload)) continue;
            long key = entry.getLongKey();
            it.remove();
            if (!slot.begun) lane.fresh.remove(key);
            gone++;
            spent += install.applyAsLong(slot.payload);
        }
        return spent;
    }

    void clear() {
        focus(FarFocus.EMPTY);
        real.clear();
        previews.clear();
        usedPrepare = false;
        previewNext = false;
        realsSince = 0;
    }
}
