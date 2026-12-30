package io.earthplatform.minecraft.cubic.far;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/**
 * The far columns players hold that were made with a guess (see {@code FarColumn#provisional}): which to ask about
 * their data, and which to make again next. What each player was sent is the far server's to know, and it tells here
 * what came of each make. Server thread only.
 * <p>
 * A column is in the queue to ask about, or in the one to make; while it is being made it is in the first, waiting
 * long, so a job that is lost cannot strand it. It leaves once nobody holds it, or the real column has gone out.
 */
final class FarGuesses {
    /** What the far server knows of who holds a column. */
    interface Players {
        boolean holds(long key);
        /** Whether all who hold it have a newer make of the ground as it is still to be sent to them. */
        boolean awaited(long key);
        /** Where the players stand: x, z of each. */
        int[] places();
    }

    private static final class Guess {
        final long key;
        /** Times it came out the same since it last came out different; times running that it could not be made. */
        int tries, fails;
        /** The ticks before which it is not asked about, and not made again. */
        int askAt, notBefore;
        /** In the queue to ask about, or in the one to make. */
        boolean toAsk, ready, gone;
        double rank;
        Guess(long key) { this.key = key; }
    }

    /**
     * Most times a tick that data is asked after, and how often one column is; how long one made again waits before
     * another try, doubled each time to the longest; and after how many makes that changed nothing it is asked about no
     * more, so a generator that stays provisional costs nothing for ever.
     */
    static final int ASKED = 100, ASK_TICKS = 100, FIRST_WAIT = 200, LONGEST_WAIT = 6000, TRIES = 10;
    /** Most ready to be made and put in order; and most looked at a tick for room, the usual and the most. */
    private static final int READY = 4096, TRIM_LOOK = 1024, TRIM_MOST = 2048, SMALL_EXCESS = 4096;
    /** Most columns followed, well past what the sharpest view holds (some 37,000); past it the farthest are dropped. */
    int most = 1 << 17;

    private final Long2ObjectOpenHashMap<Guess> guesses = new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<Guess> asking = new ArrayDeque<>();
    /**
     * Those whose data is there: the ones made or failed least often first, then the nearest. Failures count, or near
     * keys that fail again and again would keep a farther one from ever having its turn.
     */
    private final TreeSet<Guess> ready = new TreeSet<>(Comparator.<Guess>comparingInt(g -> g.tries + g.fails)
            .thenComparingDouble(g -> g.rank).thenComparingLong(g -> g.key));
    private int tick, asks;
    /**
     * Put at the end of the queue to ask about when a few are too many; once it comes to the front, by either way of
     * going through the queue, all that was before it has been looked at. Null when none is out.
     */
    private Guess mark;
    /** Whether a mark has come round since there were last no more than {@link #most}. */
    private boolean rounded;

    int size() { return guesses.size(); }
    boolean follows(long key) { return guesses.containsKey(key); }
    int readyCount() { return ready.size(); }

    /** A player was sent this column with a guess. */
    void follow(long key) {
        Guess guess = guesses.get(key);
        if (guess == null) {
            guesses.put(key, guess = new Guess(key));
            queue(guess);
        } else if (guess.tries >= TRIES) {
            boolean wasReady = guess.ready && ready.remove(guess); // out while its place changes
            guess.tries = guess.askAt = guess.notBefore = 0; // sent anew: worth asking about again
            if (wasReady) ready.add(guess);
        }
    }

    /** The column went out real and nobody holds the guess, or nothing is to be followed for another reason. */
    void drop(long key) {
        Guess guess = guesses.get(key);
        if (guess == null) return;
        if (guess.ready) ready.remove(guess);
        forget(guess);
    }

    /**
     * It came out different from what was held: its tries start over, and any long wait is cut to the first one, not
     * to none, or a generator that never comes out the same twice would be made again without end.
     */
    void changed(long key) {
        Guess guess = guesses.get(key);
        if (guess == null) return;
        boolean wasReady = guess.ready && ready.remove(guess); // out while its place changes
        guess.tries = guess.fails = guess.askAt = 0;
        guess.notBefore = tick + FIRST_WAIT;
        if (wasReady) ready.add(guess);
    }

    /** It was made and came out as held. */
    void same(long key) {
        Guess guess = guesses.get(key);
        if (guess == null) return;
        boolean wasReady = guess.ready && ready.remove(guess);
        guess.fails = 0;
        guess.notBefore = tick + wait(++guess.tries);
        if (!wasReady) return;
        if (guess.tries < TRIES) ready.add(guess);
        else queue(guess); // given up on: asked about no more
    }

    /** It could not be made: not a try, and the longer it goes on the longer the wait. */
    void failed(long key) {
        Guess guess = guesses.get(key);
        if (guess == null) return;
        boolean wasReady = guess.ready && ready.remove(guess);
        guess.notBefore = tick + wait(++guess.fails);
        if (wasReady) ready.add(guess);
    }

    /** What was made tells nothing of the data (the ground changed, the column is real, the job was not taken). */
    void untried(long key) {
        Guess guess = guesses.get(key);
        if (guess != null) guess.notBefore = tick + FIRST_WAIT;
    }

    private static int wait(int times) { return Math.min(LONGEST_WAIT, FIRST_WAIT << Math.min(times - 1, 16)); }

    private void queue(Guess guess) {
        guess.ready = false;
        guess.toAsk = true;
        asking.add(guess);
    }

    private void forget(Guess guess) {
        guess.gone = true;
        guesses.remove(guess.key);
        if (guesses.size() <= most) { // there: the next few too many are searched for afresh
            mark = null;
            rounded = false;
        }
    }

    /** Starts a tick, and makes room if there are more than {@link #most}, a bounded number looked at. */
    void begin(int tick, Players players, LongConsumer dropped) {
        this.tick = tick;
        asks = ASKED;
        if (guesses.size() > most) trim(players, dropped);
        else {
            mark = null;
            rounded = false;
        }
    }

    /** Asks about the next few whose turn it is, and forgets those nobody holds. */
    void ask(Players players, LongPredicate dataReady) {
        int[] places = null;
        for (int left = Math.min(asking.size(), ASKED); left > 0 && asks > 0; left--) {
            Guess guess = asking.poll();
            if (guess.gone || came(guess)) continue;
            if (!players.holds(guess.key)) forget(guess);
            else if (guess.tries >= TRIES || tick < guess.askAt || tick < guess.notBefore || players.awaited(guess.key)) asking.add(guess);
            else {
                if (places == null) places = players.places();
                guess.rank = distance(guess.key, places);
                // With no room, only one that goes before the last there is worth asking about; that one makes way.
                if (ready.size() >= READY && ready.comparator().compare(guess, ready.last()) >= 0) {
                    asking.add(guess);
                    continue;
                }
                guess.askAt = tick + ASK_TICKS;
                asks--;
                if (!dataReady.test(guess.key)) asking.add(guess);
                else {
                    if (ready.size() >= READY) queue(ready.pollLast());
                    guess.toAsk = false;
                    guess.ready = true;
                    ready.add(guess);
                }
            }
        }
    }

    /** The column to make again now, its data asked after once more, or {@link FarSchedule#NONE}. */
    long next(Players players, LongPredicate dataReady) {
        for (Guess guess; asks > 0 && (guess = ready.pollFirst()) != null; ) {
            if (guess.gone) continue;
            if (!players.holds(guess.key)) {
                forget(guess);
                continue;
            }
            guess.askAt = tick + ASK_TICKS;
            queue(guess);
            if (tick < guess.notBefore || players.awaited(guess.key)) continue;
            asks--;
            if (!dataReady.test(guess.key)) continue;
            guess.notBefore = tick + LONGEST_WAIT; // until what came of it is told
            return guess.key;
        }
        return FarSchedule.NONE;
    }

    /** Whether a guess off the queue is a mark, and notes that the one out has come round. */
    private boolean came(Guess guess) {
        if (guess.key != FarSchedule.NONE) return false;
        if (guess == mark) {
            mark = null;
            rounded = true;
        }
        return true;
    }

    /** The players have moved: orders the ready ones by where they are now. */
    void rank(Players players) {
        if (ready.isEmpty()) return;
        int[] places = players.places();
        List<Guess> all = new ArrayList<>(ready);
        ready.clear();
        for (Guess guess : all) {
            guess.rank = distance(guess.key, places);
            ready.add(guess);
        }
    }

    /** The square of the distance from a column to the nearest of {@code places}. */
    static double distance(long key, int[] places) {
        double width = Far.width(Far.level(key)), x = (Far.x(key) + 0.5) * width, z = (Far.z(key) + 0.5) * width;
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < places.length; i += 2) {
            double dx = x - places[i], dz = z - places[i + 1];
            nearest = Math.min(nearest, dx * dx + dz * dz);
        }
        return nearest;
    }

    /**
     * Takes the next few off the queue to ask about, drops those nobody holds and then the farthest of the rest, at
     * most half of them, as many as there are too many; the others go back. Over a few ticks this comes to the cap.
     * While only {@link #SMALL_EXCESS} or fewer are too many, none that is held is dropped before the whole queue has
     * been looked through for those nobody holds.
     */
    private void trim(Players players, LongConsumer dropped) {
        boolean small = guesses.size() - most <= SMALL_EXCESS;
        if (small && !rounded && mark == null) asking.add(mark = new Guess(FarSchedule.NONE));
        int look = Math.min(asking.size(), small ? TRIM_MOST : Math.min(TRIM_MOST, Math.max(TRIM_LOOK, 4 * (guesses.size() - most))));
        int[] places = players.places();
        Guess[] seen = new Guess[look];
        double[] far = new double[look];
        int n = 0;
        for (int i = 0; i < look; i++) {
            Guess guess = asking.poll();
            if (guess.gone || came(guess)) continue;
            if (!players.holds(guess.key)) forget(guess);
            else {
                seen[n] = guess;
                far[n++] = distance(guess.key, places);
            }
        }
        boolean unheldOnly = small && !rounded;
        int drop = unheldOnly ? 0 : Math.max(0, Math.min(guesses.size() - most, n / 2));
        double from = Double.POSITIVE_INFINITY;
        if (drop > 0) {
            double[] sorted = Arrays.copyOf(far, n);
            Arrays.sort(sorted);
            from = sorted[n - drop];
        }
        for (int i = 0; i < n; i++) {
            if (drop > 0 && far[i] >= from) {
                drop--;
                forget(seen[i]);
                dropped.accept(seen[i].key);
            } else asking.add(seen[i]);
        }
    }
}
