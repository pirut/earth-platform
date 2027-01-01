package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Flying at ordinary speeds, the columns a level's edge takes in are asked for before it gets to them. */
class FarLeadTest {
    /** The levels of the recorded flight this is about: 21,745 columns drawn. */
    private static final int FINEST = 0, HOLE = 14, OUTER = 23, PLAN_TICKS = 10;

    /** The least ticks between a column first being asked for and it being drawn, over a flight, once the first lead has had its time. */
    private static int leastNotice(double speed, double dirX, double dirZ) {
        Long2IntOpenHashMap asked = new Long2IntOpenHashMap();
        int least = Integer.MAX_VALUE, entered = 0;
        for (int tick = 0; tick <= 400; tick += PLAN_TICKS) {
            int now = tick, bx = (int) Math.floor(3_189_825.5 + dirX * speed * tick / 20), bz = (int) Math.floor(-4_662_177.5 + dirZ * speed * tick / 20);
            Far.Window window = new Far.Window(bx, bz, FINEST, HOLE, OUTER);
            window.forEach(key -> asked.putIfAbsent(key, now));
            int[] lead = FarLead.at(bx, bz, dirX * speed, dirZ * speed);
            if (lead != null) Far.around(lead[0], lead[1], FINEST, HOLE, OUTER, key -> asked.putIfAbsent(key, now));
            if (tick < 20 * FarLead.SECONDS) continue;
            int[] notice = {Integer.MAX_VALUE, 0};
            window.forEach(key -> {
                int at = asked.get(key);
                if (at == 0) return;
                notice[0] = Math.min(notice[0], now - at);
                notice[1]++;
            });
            least = Math.min(least, notice[0]);
            entered += notice[1];
        }
        assertTrue(entered > 0, "the flight crossed no edge");
        return least;
    }

    @Test void everyColumnIsAskedForWellBeforeItIsDrawn() {
        for (double speed : new double[]{10.9, 21.8, 32.0, 60.0, 150.0}) {
            assertTrue(leastNotice(speed, 1, 0) >= 40, "east at " + speed + ": " + leastNotice(speed, 1, 0));
            assertTrue(leastNotice(speed, 0, -1) >= 40, "north at " + speed + ": " + leastNotice(speed, 0, -1));
        }
    }

    @Test void theLeadIsAskedForButNeverCountsAsSettledOrWantedNow() {
        // 33 blocks short of an edge: the lead crosses it, the player has not.
        int bx = 3_189_983, bz = -4_662_177;
        int[] lead = FarLead.at(bx, bz, 32, 0);
        assertNotNull(lead);
        var still = plan(bx, bz, null);
        var flying = plan(bx, bz, lead);
        for (int i = 0; i < 4; i++) assertEquals(still.counts[i], flying.counts[i]);
        assertTrue(still.counts[0] > 0);
        LongOpenHashSet ahead = new LongOpenHashSet(flying.plan);
        ahead.removeAll(new LongOpenHashSet(still.plan));
        assertFalse(ahead.isEmpty());
        Far.Window window = new Far.Window(bx, bz, FINEST, HOLE, OUTER), then = new Far.Window(lead[0], lead[1], FINEST, HOLE, OUTER);
        for (long key : ahead) assertTrue(!window.contains(key) && then.contains(key));
    }

    @Test void heldLeadPreviewsStillRequestTheirRealColumns() throws ReflectiveOperationException {
        int bx = 3_189_983, bz = -4_662_177;
        int[] lead = FarLead.at(bx, bz, 32, 0);
        assertNotNull(lead);
        Far.Window window = new Far.Window(bx, bz, FINEST, HOLE, OUTER);
        LongOpenHashSet ahead = new LongOpenHashSet();
        Far.around(lead[0], lead[1], FINEST, HOLE, OUTER, key -> {
            if (!window.contains(key) && Far.level(key) >= Far.PREVIEW_LEVEL) ahead.add(key);
        });
        assertFalse(ahead.isEmpty());
        long key = ahead.iterator().nextLong();
        var constructor = Class.forName(FarRenderer.class.getName() + "$Column").getDeclaredConstructor(
                long.class, int.class, LevelChunkSection[].class, char[].class, byte[].class, FarSurfacePacket.class, boolean.class);
        constructor.setAccessible(true);
        for (boolean previews : new boolean[]{false, true}) {
            var empty = plan(bx, bz, lead, key, null, previews);
            for (int state = 0; state < 3; state++) {
                // Absent, real, and preview columns at the same lead-only key.
                Object column = state == 0 ? null : constructor.newInstance(
                        key, 0, new LevelChunkSection[0], new char[256], null, null, state == 2);
                var flying = plan(bx, bz, lead, key, column, previews);
                var still = plan(bx, bz, null, key, column, previews);
                String context = "state=" + state + ", previews=" + previews;
                assertEquals(state == 0 || state == 2 && previews, flying.plan.contains(key), context);
                assertFalse(flying.previews.contains(key), context);
                assertTrue(flying.wanted.contains(key), context);
                assertFalse(flying.departed.contains(key), context);
                assertArrayEquals(empty.counts, flying.counts, context);
                for (int i = 0; i < 4; i++) assertEquals(still.counts[i], flying.counts[i], context);
            }
        }
    }

    // Column stays private; only the reflective fixture crosses its generic map boundary.
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static FarRenderer.PlanResult plan(int bx, int bz, int[] lead, long key, Object column, boolean previews) {
        Long2ObjectOpenHashMap columns = new Long2ObjectOpenHashMap();
        if (column != null) columns.put(key, column);
        LongOpenHashSet meshed = new LongOpenHashSet(), oldWanted = new LongOpenHashSet();
        meshed.add(key);
        oldWanted.add(key);
        return new FarRenderer.PlanSnapshot(bx, bz, lead, FINEST, HOLE, OUTER, 1, 0, null, Vec3.ZERO, 0, 0, FarZoom.Motion.STILL, 0, 0, null,
                columns, meshed, new LongOpenHashSet(), new LongOpenHashSet(), oldWanted,
                previews, new Long2IntOpenHashMap(), 20, new FarRenderer.PlanResult(), null, false, java.util.List.of()).compute().out();
    }

    private static FarRenderer.PlanResult plan(int bx, int bz, int[] lead) {
        return new FarRenderer.PlanSnapshot(bx, bz, lead, FINEST, HOLE, OUTER, 1, 0, null, Vec3.ZERO, 0, 0, FarZoom.Motion.STILL, 0, 0, null,
                new Long2ObjectOpenHashMap<>(), new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet(),
                new LongOpenHashSet(), false, new Long2IntOpenHashMap(), 20, new FarRenderer.PlanResult(), null, false, java.util.List.of()).compute().out();
    }
}
