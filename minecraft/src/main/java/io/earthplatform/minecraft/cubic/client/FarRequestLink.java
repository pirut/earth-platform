package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * What the far renderer and the server tell each other about columns asked for that will not come: the client says
 * which it no longer wants ({@link CubePayloads.FarForget}), the server which it will not send now
 * ({@link CubePayloads.FarRefused}). Either side may not know these, and then all is as before: the server sends what
 * nobody wants any more, and the client asks again after ten seconds for what never came. That wait stays in any
 * case. Game thread only.
 */
final class FarRequestLink {
    /** Refusals kept until the renderer reads them; more than it can have asked for says nobody reads them. */
    private static final int MOST_REFUSED = 16384;

    private final BooleanSupplier serverForgets;
    private final Consumer<CubePayloads.FarForget> send;
    private final LongLinkedOpenHashSet refused = new LongLinkedOpenHashSet(), refusedStandIns = new LongLinkedOpenHashSet();
    /** Columns given up on and when: one of these may still come, sent before the server heard. */
    private final Long2IntOpenHashMap gaveUp = new Long2IntOpenHashMap();
    /** Columns that came after all and were kept without a mesh. */
    private final LongLinkedOpenHashSet unmeshed = new LongLinkedOpenHashSet();

    FarRequestLink(BooleanSupplier serverForgets, Consumer<CubePayloads.FarForget> send) {
        this.serverForgets = serverForgets;
        this.send = send;
    }

    /** The server said it will not send these now. */
    void refused(CubePayloads.FarRefused payload) {
        for (long key : payload.keys()) if (refused.size() < MOST_REFUSED) refused.add(key);
        for (long key : payload.standIns()) if (refusedStandIns.size() < MOST_REFUSED) refusedStandIns.add(key);
    }

    /**
     * Before asking for more: frees the places of what the server refused in {@code requested} and {@code standIns},
     * so the next plan asks again for what it still wants. A column that has come meanwhile keeps its place until read.
     */
    void readRefusals(Long2IntOpenHashMap requested, Long2IntOpenHashMap standIns, LongPredicate waitingReal) {
        readRefusals(requested, standIns, waitingReal, key -> {});
    }

    /** The same, telling {@code missed} of each column refused, which counts as unanswered (see {@link FarUnanswered}). */
    void readRefusals(Long2IntOpenHashMap requested, Long2IntOpenHashMap standIns, LongPredicate waitingReal, LongConsumer missed) {
        for (var it = refused.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (waitingReal.test(key)) continue;
            if (requested.containsKey(key)) missed.accept(key);
            requested.remove(key);
        }
        for (var it = refusedStandIns.iterator(); it.hasNext(); ) standIns.remove(it.nextLong());
        refused.clear();
        refusedStandIns.clear();
    }

    /**
     * When a new plan is taken over: lets go of the requests it has no use for and of those older than {@code retry}
     * ticks (see {@link FarRequests#letGo}), and tells the server of the former. Columns kept without a mesh (see
     * {@link #holdsBack}) that this plan wants again are given to {@code mesh}, for which nothing else would.
     */
    void planned(Long2IntOpenHashMap requested, Long2IntOpenHashMap standIns, LongPredicate unwanted, LongPredicate waitingReal,
                 LongPredicate held, int tick, int retry, LongConsumer mesh) {
        planned(requested, standIns, unwanted, waitingReal, held, tick, retry, mesh, key -> {});
    }

    /** The same, telling {@code missed} of each column still wanted that nothing came for in time. */
    void planned(Long2IntOpenHashMap requested, Long2IntOpenHashMap standIns, LongPredicate unwanted, LongPredicate waitingReal,
                 LongPredicate held, int tick, int retry, LongConsumer mesh, LongConsumer missed) {
        LongLinkedOpenHashSet gone = new LongLinkedOpenHashSet();
        for (var it = requested.long2IntEntrySet().fastIterator(); it.hasNext(); ) {
            var entry = it.next();
            long key = entry.getLongKey();
            boolean no = unwanted.test(key);
            if (!FarRequests.letGo(no, tick - entry.getIntValue() > retry, waitingReal.test(key))) continue;
            it.remove();
            if (no) gone.add(key);
            else missed.accept(key);
        }
        for (var it = standIns.keySet().iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (!unwanted.test(key)) continue;
            it.remove();
            gone.add(key);
        }
        gaveUp.long2IntEntrySet().removeIf(entry -> tick - entry.getIntValue() > retry || !unwanted.test(entry.getLongKey()));
        for (var it = gone.iterator(); it.hasNext(); ) gaveUp.put(it.nextLong(), tick);
        for (var it = unmeshed.iterator(); it.hasNext(); ) {
            long key = it.nextLong();
            if (!held.test(key)) it.remove();
            else if (!unwanted.test(key)) {
                it.remove();
                mesh.accept(key);
            }
        }
        if (gone.isEmpty() || !serverForgets.getAsBoolean()) return;
        LongArrayList keys = new LongArrayList(gone);
        for (int from = 0; from < keys.size(); from += CubePayloads.FarForget.MAX_KEYS)
            send.accept(new CubePayloads.FarForget(keys.subList(from, Math.min(keys.size(), from + CubePayloads.FarForget.MAX_KEYS)).toLongArray()));
    }

    /**
     * Whether a column that has just been read is one given up on: it is kept, in case the player turns back, but not
     * meshed until {@link #planned} finds it wanted again.
     */
    boolean holdsBack(long key) {
        if (!gaveUp.containsKey(key)) return false;
        unmeshed.add(key);
        return true;
    }

    /** Whether a column held is one of those: a neighbour coming does not have it meshed either. */
    boolean heldBack(long key) { return unmeshed.contains(key); }
}
