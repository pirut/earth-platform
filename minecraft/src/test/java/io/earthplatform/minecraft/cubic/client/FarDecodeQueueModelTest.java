package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Random runs of the far decode queue beside a plain list for each lane that does the same the slow way. */
class FarDecodeQueueModelTest {
    private static final class Job {
        final long key;
        final boolean preview;
        int payload;
        boolean begun;

        Job(long key, int payload, boolean preview) { this.key = key; this.payload = payload; this.preview = preview; }
    }

    private Random random;
    private FarDecodeQueue<Integer> queue;
    /** The real columns, then the stand-ins, each in lane order. */
    private List<List<Job>> lanes;
    private LongArrayList focus;
    private boolean reorder, prepared;
    private int reals, payloads;
    private long clock;
    /** Every payload ever begun, to find one begun twice. */
    private Set<Integer> begunEver;
    private String where;

    private static Job find(List<Job> lane, long key) {
        for (Job job : lane) if (job.key == key) return job;
        return null;
    }

    private Job byPayload(int payload) {
        for (List<Job> lane : lanes) for (Job job : lane) if (job.payload == payload) return job;
        return fail(where + ": " + payload + " was replaced, dropped or installed before");
    }

    private void offer(long key, boolean preview) {
        int payload = payloads++;
        List<Job> real = lanes.get(0), lane = lanes.get(preview ? 1 : 0);
        boolean takes = !preview || find(real, key) == null;
        assertEquals(takes, queue.offer(key, payload, preview), where);
        if (!takes) return;
        if (!preview) lanes.get(1).removeIf(job -> job.key == key);
        Job there = find(lane, key), job = new Job(key, payload, preview);
        if (there == null) lane.add(job);
        else lane.set(lane.indexOf(there), job);
        if (focus.contains(key)) reorder = true;
    }

    private void prepare() {
        if (reorder) for (int i = focus.size() - 1; i >= 0; i--) for (List<Job> lane : lanes) {
            Job job = find(lane, focus.getLong(i));
            if (job == null) continue;
            lane.remove(job);
            lane.add(0, job);
            break;
        }
        reorder = false;
        prepared = true;
        int limit = random.nextInt(4) == 0 ? 1000 : 1 + random.nextInt(8);
        long time = random.nextInt(3) == 0 ? random.nextInt(10) : Long.MAX_VALUE;
        int[] slots = {random.nextInt(3) == 0 ? random.nextInt(4) : 1000, random.nextInt(3) == 0 ? random.nextInt(4) : 1000};
        boolean[] refused = new boolean[2];
        // Those not begun among the first places, in lane order.
        List<List<Job>> due = new ArrayList<>();
        for (List<Job> lane : lanes) due.add(new ArrayList<>(lane.subList(0, Math.min(limit, lane.size())).stream().filter(job -> !job.begun).toList()));
        clock = 0;
        queue.prepare(limit, time, () -> clock++, payload -> {
            Job job = byPayload(payload);
            int lane = job.preview ? 1 : 0;
            assertFalse(refused[lane], where + ": went on after one was refused");
            assertFalse(due.get(lane).isEmpty(), where + ": one past the first " + limit);
            assertSame(due.get(lane).remove(0), job, where + ": out of order");
            if (slots[lane]-- <= 0) return !(refused[lane] = true);
            assertTrue(begunEver.add(payload), where + ": begun twice");
            return job.begun = true;
        });
        if (time == Long.MAX_VALUE) for (int lane = 0; lane < 2; lane++) assertTrue(refused[lane] || due.get(lane).isEmpty(), where + ": left some");
    }

    private void drainReady() {
        Set<Integer> ready = new HashSet<>();
        int odds = 1 + random.nextInt(4);
        List<List<Job>> due = new ArrayList<>();
        boolean soon = false;
        for (List<Job> lane : lanes) {
            List<Job> these = new ArrayList<>();
            for (int i = 0, looked = 0; i < lane.size(); i++) {
                Job job = lane.get(i);
                if (prepared && !job.begun) continue;
                int place = looked++;
                if (!prepared && place >= 64 || random.nextInt(odds) != 0) continue;
                ready.add(job.payload);
                these.add(job);
                soon |= place < 64;
            }
            due.add(these);
        }
        int most = random.nextInt(3) == 0 ? 1 + random.nextInt(5) : Integer.MAX_VALUE;
        long nanos = random.nextBoolean() ? 1_000_000_000L : random.nextInt(60), cost = random.nextInt(20);
        boolean standInsWait = !lanes.get(1).isEmpty();
        if (!standInsWait) reals = 0;
        int first = reals >= FarDecodeQueue.STAND_INS_TURN ? 1 : 0;
        List<Job> installed = new ArrayList<>();
        Set<Integer> looked = new HashSet<>();
        clock = 0;
        queue.drainReady(0, nanos, nanos / 4, most, () -> clock++, payload -> {
            assertTrue(looked.add(payload), where + ": looked at twice");
            return ready.contains(payload);
        }, payload -> {
            Job job = byPayload(payload);
            List<Job> lane = due.get(job.preview ? 1 : 0);
            assertFalse(lane.isEmpty(), where + ": not ready");
            assertSame(lane.remove(0), job, where + ": out of order");
            lanes.get(job.preview ? 1 : 0).remove(job);
            installed.add(job);
            clock += cost;
            return cost;
        });
        assertTrue(installed.size() <= most, where);
        if (nanos > 1000 && most == Integer.MAX_VALUE) assertTrue(due.get(0).isEmpty() && due.get(1).isEmpty(), where + ": left some with time to spare");
        if (soon) assertFalse(installed.isEmpty(), where + ": one always goes");
        for (int i = 1; i < installed.size(); i++) assertFalse(installed.get(i - 1).preview == (first == 0) && installed.get(i).preview == (first == 1), where + ": the wrong lane first");
        long standIns = installed.stream().filter(job -> job.preview).count();
        if (standIns > 0 || !standInsWait) reals = 0;
        else if (first == 0) reals += installed.size();
    }

    private void drain() {
        long nanos = random.nextBoolean() ? Long.MAX_VALUE / 2 : random.nextInt(20);
        clock = 0;
        List<Integer> read = new ArrayList<>();
        int n = queue.drain(0, nanos, nanos / 4, () -> clock++, payload -> {
            Job job = byPayload(payload);
            List<Job> lane = lanes.get(job.preview ? 1 : 0);
            assertSame(lane.remove(0), job, where + ": out of order");
            read.add(payload);
        });
        assertEquals(read.size(), n, where);
        if (nanos > 1000) assertTrue(lanes.get(0).isEmpty() && lanes.get(1).isEmpty(), where);
    }

    private void drop() {
        long odd = random.nextInt(4);
        Set<Long> gone = new HashSet<>(), expected = new HashSet<>();
        for (List<Job> lane : lanes) lane.removeIf(job -> Far.x(job.key) % 4 == odd && expected.add(job.preview ? ~job.key : job.key));
        queue.drop((key, preview) -> Far.x(key) % 4 == odd, (key, preview) -> assertTrue(gone.add(preview ? ~key : key), where));
        assertEquals(expected, gone, where);
    }

    @Test void doesAsPlainListsDo() {
        for (int seed = 0; seed < 300; seed++) {
            random = new Random(seed);
            queue = new FarDecodeQueue<>();
            lanes = List.of(new ArrayList<>(), new ArrayList<>());
            focus = new LongArrayList();
            begunEver = new HashSet<>();
            reorder = prepared = false;
            reals = payloads = 0;
            int keys = 5 + random.nextInt(150);
            for (int step = 0; step < 600; step++) {
                where = "seed " + seed + " step " + step;
                int action = random.nextInt(100);
                if (action < 60) offer(Far.key(Far.MAX_LEVEL, random.nextInt(keys), 0), random.nextInt(3) == 0);
                else if (action < 75) prepare();
                else if (action < 88) drainReady();
                else if (action < 95) {
                    focus.clear();
                    for (int i = random.nextInt(6); i > 0; i--) {
                        long key = Far.key(Far.MAX_LEVEL, random.nextInt(keys), 0);
                        if (!focus.contains(key)) focus.add(key);
                    }
                    queue.focus(FarFocus.from(new LongArrayList(focus)));
                    reorder = !focus.isEmpty() && !(lanes.get(0).isEmpty() && lanes.get(1).isEmpty());
                } else if (action < 97) drop();
                else if (action < 98) drain();
                else if (random.nextInt(4) == 0) {
                    queue.clear();
                    for (List<Job> lane : lanes) lane.clear();
                    focus.clear();
                    reorder = prepared = false;
                    reals = 0;
                }
                for (int lane = 0; lane < 2; lane++) {
                    List<Job> jobs = lanes.get(lane);
                    int begun = (int) jobs.stream().filter(job -> job.begun).count();
                    assertEquals(jobs.size(), queue.waiting(lane == 1), where);
                    assertEquals(begun, queue.begun(lane == 1), where + " begun");
                    assertEquals(jobs.size() - begun, queue.fresh(lane == 1), where + " not begun");
                }
                long key = Far.key(Far.MAX_LEVEL, random.nextInt(keys), 0);
                assertEquals(find(lanes.get(0), key) != null, queue.waitingReal(key), where);
                assertEquals(find(lanes.get(0), key) != null || find(lanes.get(1), key) != null, queue.contains(key), where);
            }
            // Nothing lost: what is left comes out in order.
            where = "seed " + seed + " end";
            List<Integer> left = new ArrayList<>(), expected = new ArrayList<>();
            for (List<Job> lane : lanes) for (Job job : lane) expected.add(job.payload);
            queue.drain(0, Long.MAX_VALUE, 0, () -> 0, left::add);
            assertEquals(expected, left, where);
        }
    }
}
