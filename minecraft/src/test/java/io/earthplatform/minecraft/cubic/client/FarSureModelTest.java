package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Trips by chance, with slow and changing connections, a slow server, lost requests, building, snapshots, looking on from
 * afar through a zoom, stand-ins answered with the real column, and columns thrown away, held or as they come, around
 * the real {@link FarAsks}, {@link FarAgain}, {@link FarPlanColumns}, {@link FarUnsure} and {@link FarChecks}, with a server
 * that names what is still the same and one that does not know how to. The server is as small as
 * can be: it notes a column as the player's when sending it, sends what is built to who has it, and forgets what is far
 * every 200 ticks. Whatever happened, a while after the last of it every column in view is as it is on the server, and
 * the server sends what is built next.
 */
@Timeout(120)
class FarSureModelTest {
    /** Added to what a guess is: nothing real is like it. */
    private static final int GUESS = 1 << 20;
    private static final int RETRY = 200, FAR = 3_000_000, BESIDE = 3000, EDGE = 5700;
    private static final long[] KEYS = {Far.key(0, 20, 0), Far.key(1, 6, 0), Far.key(1, -7, 3), Far.key(3, 2, 2), Far.key(5, 1, 0), Far.key(7, 0, 0)};
    /** One more, in view only from beside the place: at the place it is held and left out of snapshots. */
    private static final long OTHER = Far.key(1, BESIDE / 32, 40);
    private static final long[] ALL = LongStream.concat(Arrays.stream(KEYS), LongStream.of(OTHER)).toArray();

    /** What the server sends: a column as it was then, or the player's new place if the key is none. */
    private record Down(int due, long key, int version, int place, CubePayloads.FarAsOf said, CubePayloads.FarSame same) {}
    private record Up(int due, long key, int place, boolean standIn, CubePayloads.FarCheck check) {}
    private record Queued(int due, long key, boolean standIn) {}

    private static final class World {
        final Random random;
        final boolean serverLeads;
        /** Whether the server names columns that are still the same, and what it last read; what changed when; and what was named. */
        final boolean knows;
        int heard, changes, named;
        final Long2IntOpenHashMap changedAt = new Long2IntOpenHashMap();
        final FarChecks checks;
        final Long2LongOpenHashMap pictures = new Long2LongOpenHashMap();
        /** Seldom goes anywhere, so that no request is remembered when it does. */
        final boolean rests;
        /** A snapshot is made every so many ticks, or by chance if 0. */
        final int snapshots;
        /** The first view is left before it came, and thrown away; then nobody looks for this long, until the next trip. */
        final int leavesFirst;
        /** Looks at the place from wherever it is. */
        boolean zoomed;
        /** Of what it looks at from afar it asks for stand-ins only. */
        boolean standInsOnly;
        /** What comes and is not wanted is thrown away until this tick, as after a jump. */
        int throwsAway;
        int tick;
        // The server.
        final Long2IntOpenHashMap built = new Long2IntOpenHashMap();
        /** What it notes as the player's; and of which of them it last sent a guess, to be followed by the real one. */
        final LongOpenHashSet sent = new LongOpenHashSet(), guessed = new LongOpenHashSet();
        final List<Queued> queue = new ArrayList<>();
        final ArrayDeque<Down> down = new ArrayDeque<>();
        final ArrayDeque<Up> up = new ArrayDeque<>();
        int serverAt, upTime = 2, downTime = 2, queueTime = 2, lastDown, lastUp;
        double loss;
        /** Nothing goes wrong any more. */
        boolean calm;
        // The client.
        int at;
        final Long2IntOpenHashMap has = new Long2IntOpenHashMap(), requested = new Long2IntOpenHashMap();
        final FarAsks asks = new FarAsks(), standInAsks = new FarAsks();
        /** The window of stand-ins asked for. */
        final Long2IntOpenHashMap standIns = new Long2IntOpenHashMap();
        final FarAgain again = new FarAgain();
        final IntArrayList stood = new IntArrayList();
        FarPlanColumns<Integer> changed = new FarPlanColumns<>();
        LongArrayList planned;
        int plannedAt;
        final Long2IntOpenHashMap lastAsked = new Long2IntOpenHashMap();
        int askedAgain, leaveAt, homeAt;
        // The planner.
        final Long2ObjectOpenHashMap<Integer> plannerColumns = new Long2ObjectOpenHashMap<>();
        final LongOpenHashSet plannerMeshed = new LongOpenHashSet();
        final FarPlanHeld held = new FarPlanHeld();

        World(long seed) {
            // Seeds next to each other begin with the same choices.
            random = new Random(seed * 0x9E3779B97F4A7C15L);
            serverLeads = random.nextBoolean();
            knows = (seed & 1) == 0;
            checks = new FarChecks(() -> knows, false);
            rests = random.nextBoolean();
            snapshots = random.nextInt(3) == 0 ? 300 + random.nextInt(900) : 0;
            leavesFirst = random.nextInt(4) == 0 ? 1300 + random.nextInt(400) : 0;
            has.defaultReturnValue(-1);
            lastAsked.defaultReturnValue(FarAsks.NONE);
        }

        void go(int place) {
            if (serverLeads) {
                serverAt = place;
                send(Far.key(9, 0, 0), 0, place);
            } else at = place;
        }

        void send(long key, int version, int place) {
            lastDown = Math.max(lastDown, tick + downTime);
            // Now and then it cannot say: of a guess, or of one whose ground is changing.
            boolean guess = !calm && !move(key) && random.nextInt(40) == 0;
            if (guess) {
                guessed.add(key);
                version += GUESS;
                queue.add(new Queued(tick + 1 + random.nextInt(400), ~key, false));
            } else guessed.remove(key);
            down.add(new Down(lastDown, key, version, place, knows ? new CubePayloads.FarAsOf(7, guess || random.nextInt(40) == 0 ? 0 : changes + 1, heard) : null, null));
        }

        void tell(long key, int place, boolean standIn) {
            lastUp = Math.max(lastUp, tick + upTime);
            up.add(new Up(lastUp, key, place, standIn, null));
        }

        void build(long key) { built.addTo(key, 1); changedAt.put(key, ++changes); if (sent.contains(key)) queue.add(new Queued(tick + 1 + random.nextInt(20), ~key, false)); }

        /** Not a column, but the player's new place. */
        static boolean move(long key) { return key == Far.key(9, 0, 0); }

        /** Whether the server sends it, near the player or where a zoomed view looks. */
        boolean serves(long key) { return Far.near(key, serverAt, 0) || Far.inReach(key, serverAt, 0); }

        void ask(long key, boolean standIn) {
            if (random.nextDouble() >= loss) tell(key, 0, standIn);
        }

        void server() {
            for (; !up.isEmpty() && up.peek().due <= tick; up.poll()) {
                if (up.peek().check != null) check(up.peek().check);
                else if (up.peek().key == -1) serverAt = up.peek().place;
                else {
                    long key = up.peek().key;
                    boolean standIn = up.peek().standIn;
                    // Of stand-ins only the real column sent in place of one matters here, wherever the player looks from.
                    if (standIn ? random.nextBoolean() : serves(key) && queue.stream().noneMatch(waits -> waits.key == key && !waits.standIn))
                        queue.add(new Queued(tick + 1 + random.nextInt(queueTime), key, standIn));
                }
            }
            var due = queue.stream().filter(next -> next.due <= tick).toList();
            queue.removeAll(due);
            for (Queued next : due) {
                boolean edit = next.key < 0;
                long key = edit ? ~next.key : next.key;
                if (edit ? !sent.contains(key) : next.standIn ? sent.contains(key) : !serves(key)) continue;
                sent.add(key);
                send(key, built.get(key), 0);
            }
            if (tick % 200 == 0) {
                sent.removeIf(key -> !Far.near(key, serverAt, 0));
                guessed.retainAll(sent);
            }
        }

        void check(CubePayloads.FarCheck check) {
            heard = check.serial();
            long[] same = new long[1];
            for (int i = 0; i < check.keys().length; i++) {
                long key = check.keys()[i];
                if (!serves(key)) continue;
                boolean waits = queue.stream().anyMatch(queued -> queued.key == key && !queued.standIn);
                if (!waits && !guessed.contains(key) && check.asOf()[i] > changedAt.get(key)) {
                    same[0] |= 1L << i;
                    sent.add(key);
                } else if (!waits) queue.add(new Queued(tick + 1 + random.nextInt(queueTime), key, false));
            }
            if (same[0] == 0) return;
            lastDown = Math.max(lastDown, tick + downTime);
            down.add(new Down(lastDown, 0, 0, 0, null, new CubePayloads.FarSame(check.serial(), same)));
        }

        void client() {
            for (; !down.isEmpty() && down.peek().due <= tick; down.poll()) {
                Down came = down.peek();
                if (came.same != null) {
                    checks.same(came.same, (key, asked) -> {
                        requested.remove(key);
                        again.answered(key);
                        named++;
                        if (has.get(key) < 0) changed.dropped(key);
                        else if (pictures.get(key) != 0) changed.answered(key, false, FarAsks.NONE, asks.last(key, tick), tick, asked);
                    });
                    continue;
                }
                if (came.key == Far.key(9, 0, 0)) {
                    at = came.place;
                    stoodAt();
                    continue;
                }
                requested.remove(came.key);
                standIns.remove(came.key);
                again.answered(came.key);
                if (tick < throwsAway && !wanted(came.key) && has.get(came.key) < 0) {
                    changed.dropped(came.key);
                    continue;
                }
                boolean fresh = has.put(came.key, came.version) < 0;
                pictures.put(came.key, FarChecks.picture(came.said));
                changed.answered(came.key, fresh, asks.firstOf(standInAsks, came.key, tick), asks.last(came.key, tick), tick, checks.since(came.said));
                changed.set(came.key, came.version, true);
            }
            if (!serverLeads) tell(-1, at, false);
            stoodAt();
            if (planned != null && tick >= plannedAt) {
                requested.long2IntEntrySet().removeIf(entry -> {
                    boolean late = tick - entry.getIntValue() > RETRY;
                    if (!late && wanted(entry.getLongKey())) return false;
                    again.letGo(entry.getLongKey(), late, tick);
                    return true;
                });
                again.plan(planned, key -> !asks.recent(key, RETRY, tick));
                planned = null;
            }
            LongArrayList keys = new LongArrayList();
            standIns.long2IntEntrySet().removeIf(entry -> tick - entry.getIntValue() > RETRY);
            for (long key : ALL) if (!calm && wanted(key) && has.get(key) < 0 && !standIns.containsKey(key) && random.nextInt(10) == 0) keys.add(key);
            standInAsks.asked(keys, tick);
            for (long key : keys) {
                standIns.put(key, tick);
                ask(key, true);
            }
            keys.clear();
            boolean heldOnes = false;
            if (!standInsOnly || !zoomed || Math.abs(at) < 1000) {
                // The missing ones, now and then once more though they are asked for already, as at a new plan.
                for (long key : ALL) if (wanted(key) && has.get(key) < 0 && (!requested.containsKey(key) || random.nextInt(40) == 0)) keys.add(key);
                if (keys.isEmpty() && again.waiting(512)) {
                    heldOnes = true;
                    again.next(512, 512, key -> requested.containsKey(key) || changed.hasAnswer(key), keys);
                    for (long key : keys) assertTrue(tick - lastAsked.get(key) >= RETRY, "asked for within ten seconds");
                    askedAgain += keys.size();
                }
            }
            asks.asked(keys, tick);
            for (long key : keys) {
                lastAsked.put(key, tick);
                requested.putIfAbsent(key, tick);
                if (!heldOnes) ask(key, false);
            }
            if (heldOnes && !keys.isEmpty()) {
                if (!(checks.ask(keys, pictures, tick) instanceof CubePayloads.FarCheck check)) for (long key : keys) ask(key, false);
                else if (random.nextDouble() >= loss) {
                    lastUp = Math.max(lastUp, tick + upTime);
                    up.add(new Up(lastUp, 0, 0, false, check));
                }
            }
            if (tick % 10 == 0 && planned == null) plan();
        }

        void stoodAt() {
            int end = stood.size();
            if (end == 0 || Math.abs((long) at - stood.getInt(end - 2)) >= 64) stood.addElements(end, new int[] {tick, at, 0});
        }

        boolean wanted(long key) { return key == OTHER ? Math.abs(at - BESIDE) < 1000 : zoomed || Math.abs(at) < 1000; }

        void plan() {
            stood.addElements(stood.size(), new int[] {tick, at, 0});
            int[] went = stood.toIntArray();
            stood.clear();
            if (!calm && random.nextInt(4000) == 0) {
                // A plan that failed, and all told anew.
                changed = new FarPlanColumns<>();
                changed.whole();
                for (long key : ALL) if (has.get(key) >= 0) changed.set(key, has.get(key), true);
            }
            changed.apply(plannerColumns, plannerMeshed, held, went, tick);
            sureOnesAreFollowed();
            changed = new FarPlanColumns<>();
            planned = new LongArrayList();
            plannedAt = tick + 1 + random.nextInt(4);
            for (long key : ALL)
                if (wanted(key) && plannerColumns.containsKey(key) && held.unsure.ask(key, random.nextBoolean(), at, 0, tick)) planned.add(key);
        }

        /** The server has every column taken as sure as the player's, unless it has moved the player since and that is still on its way. */
        void sureOnesAreFollowed() {
            // Standing far from one, the server may forget it any time.
            for (long key : ALL) if (plannerColumns.containsKey(key) && !FarUnsure.near(key, at, 0))
                assertTrue(held.unsure.marked().contains(key), "taken as sure from afar at tick " + tick + ", level " + Far.level(key));
            if (down.stream().anyMatch(coming -> coming.key == Far.key(9, 0, 0))) return;
            for (long key : ALL) if (plannerColumns.containsKey(key) && !held.unsure.marked().contains(key))
                assertTrue(sent.contains(key), "taken as sure at tick " + tick + ", level " + Far.level(key));
        }

        void snapshot() { for (long key : ALL) if (!wanted(key) && has.get(key) >= 0) changed.left(key, tick); }

        /** No room for those the view does not want. */
        void drop() {
            for (long key : ALL) if (!wanted(key) && has.get(key) >= 0 && random.nextBoolean()) {
                has.remove(key);
                changed.set(key, null, false);
            }
        }

        void step() {
            tick++;
            if (snapshots > 0 && tick % snapshots == 0) snapshot();
            server();
            client();
        }

        /** Something is built, and is on its way for as long as the player is gone; what is asked for next may be lost. */
        void tripWithSomethingOnItsWay() {
            for (long key : KEYS) if (random.nextBoolean()) build(key);
            leaveAt = tick + 1 + random.nextInt(40);
            homeAt = leaveAt + 1 + random.nextInt(250);
            if (random.nextBoolean()) { downTime = 300 + random.nextInt(300); loss = 0.8; }
        }

        /** All of it by chance: no answer takes over a minute from the request on, nor is anything half as long on its way. */
        void chance() {
            if (random.nextInt(300) == 0) {
                upTime = 1 + random.nextInt(random.nextBoolean() ? 5 : 300);
                downTime = 1 + random.nextInt(random.nextBoolean() ? 5 : 600);
                queueTime = 1 + random.nextInt(random.nextBoolean() ? 5 : 300);
                loss = random.nextInt(3) * 0.4;
            }
            if (tick < leavesFirst) {
                if (tick == 2) {
                    go(BESIDE);
                    throwsAway = 700;
                }
                if (tick == leavesFirst - 1) tripWithSomethingOnItsWay();
                step();
                return;
            }
            if (tick == leaveAt) go(FAR);
            else if (tick == homeAt) go(random.nextInt(200));
            else if (random.nextInt(rests ? 1800 : random.nextBoolean() ? 60 : 900) == 0) {
                go(switch (random.nextInt(5)) { case 0, 1 -> FAR; case 2 -> BESIDE; case 3 -> EDGE; default -> random.nextInt(200); });
            } else if (homeAt < tick && random.nextInt(rests ? 1800 : 600) == 0) tripWithSomethingOnItsWay();
            if (random.nextInt(800) == 0) drop();
            if (random.nextInt(100) == 0) build(KEYS[random.nextInt(KEYS.length)]);
            if (snapshots == 0 && random.nextInt(1500) == 0) snapshot();
            if (random.nextInt(400) == 0) throwsAway = tick + random.nextInt(400);
            if (random.nextInt(zoomed ? 300 : 1200) == 0) {
                zoomed = !zoomed;
                standInsOnly = random.nextBoolean();
            }
            step();
        }
    }

    @Test void whateverHappensNoColumnStaysOld() {
        long asked = 0, named = 0;
        long[] askedBy = new long[2];
        for (int seed = FIRST; seed < FIRST + SEEDS; seed++) {
            World world = new World(seed);
            for (int i = 0, most = 500 + world.random.nextInt(6000); i < most; i++) world.chance();
            world.calm = true;
            world.zoomed = false;
            world.throwsAway = 0;
            world.loss = 0;
            world.upTime = world.downTime = world.queueTime = 3;
            world.go(0);
            for (int i = 0; i < 4500; i++) world.step();
            check(world, seed, "as it is there");
            for (long key : KEYS) assertTrue(!world.held.unsure.marked().contains(key), "all sure, seed " + seed);
            int before = world.askedAgain;
            for (long key : KEYS) world.build(key);
            for (int i = 0; i < 1500; i++) world.step();
            check(world, seed, "and what is built next comes");
            assertEquals(before, world.askedAgain, "with nothing asked for, seed " + seed);
            asked += before;
            askedBy[seed & 1] += before;
            named += world.named;
        }
        System.out.println("asked where the server names what is the same " + askedBy[0] + ", where not " + askedBy[1] + "; named " + named);
        System.out.println(SEEDS + " worlds, " + asked + " held columns asked for again");
        // A few worlds, as when one is looked into, say nothing of the whole.
        if (SEEDS < 1000) return;
        assertTrue(named > SEEDS && askedBy[0] < askedBy[1]);
        assertTrue(asked > 10L * SEEDS);
    }

    private static final int SEEDS = Integer.getInteger("earthplatform.test.farSureSeeds", 4000), FIRST = Integer.getInteger("earthplatform.test.farSureFirst", 0);

    private static void check(World world, int seed, String what) {
        for (long key : KEYS) assertEquals(world.built.get(key), world.has.get(key), what + ", seed " + seed + ", level " + Far.level(key));
    }
}
