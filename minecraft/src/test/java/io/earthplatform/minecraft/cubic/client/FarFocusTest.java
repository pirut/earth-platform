package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FarFocusTest {
    @Test void completeEveryQuartetFromAnAlreadyHeldRootBeforeShowingTheLeaf() {
        long target = Far.key(0, -3, 501);
        FarFocus focus = FarFocus.from(LongArrayList.of(target));
        assertEquals(4 * Far.MAX_LEVEL + 1, focus.size());
        var pending = new LongArrayList();
        long background = Far.key(2, 900, 77);
        pending.add(background);
        for (int i = focus.size() - 1; i >= 1; i--) pending.add(focus.key(i));
        pending.add(target);
        focus.promote(pending);
        assertEquals(focus.size(), pending.size());
        assertEquals(background, pending.getLong(pending.size() - 1));
        assertFalse(pending.contains(focus.key(0)), "held root must not be requested");
        for (int i = 0; i < pending.size() - 1; i++)
            assertEquals(focus.key(i + 1), pending.getLong(i));
        for (int level = 0; level < Far.MAX_LEVEL; level++) {
            int x = -3 >> level, z = 501 >> level;
            long parent = Far.key(level + 1, x >> 1, z >> 1);
            for (int q = 0; q < 4; q++)
                assertTrue(focus.rank(parent) < focus.rank(Far.key(level, x & ~1 | q & 1, z & ~1 | q >> 1)));
        }
    }

    @Test void largePanRemainsBoundedAndDoesNotInventRequests() {
        var keys = new LongArrayList();
        for (int i = 0; i < 12000; i++) keys.add(Far.key(i % 8, 31 * i, -63 * i));
        FarFocus focus = FarFocus.from(keys);
        assertTrue(focus.size() <= FarFocus.LIMIT);
        var unique = new LongOpenHashSet(keys);
        focus.promote(keys);
        assertEquals(unique.size(), keys.size());
        assertEquals(unique, new LongOpenHashSet(keys));
    }

    @Test void lateFocusedPayloadOvertakesBackgroundWithoutSuppressingPreviews() {
        var queue = new FarDecodeQueue<Integer>();
        var focus = FarFocus.from(LongArrayList.of(Far.key(0, 0, 0)));
        for (int i = 0; i < 1000; i++) queue.offer(Far.key(0, i + 30, 0), i, false);
        queue.offer(0, 8000, true);
        queue.focus(focus);
        queue.offer(0, 9000, false);
        assertFalse(queue.offer(0, 12, true));
        queue.offer(Far.key(0, 1, 0), 1234, true);
        queue.offer(Long.MIN_VALUE, 9001, false);
        var started = new ArrayList<Integer>();
        queue.prepare(2, 10, () -> 0, started::add);
        assertEquals(List.of(9001, 1234, 9000), started);
        var installed = new ArrayList<Integer>();
        queue.drainReady(0, 8, 2, Integer.MAX_VALUE, () -> 0, job -> true, job -> { installed.add(job); return 1; });
        assertEquals(List.of(9001, 9000, 1234), installed);
        assertEquals(1000, queue.size());
    }

    @Test void clippedWindowMatchesOriginalKeptCalculationAcrossOriginsAndZoomLevels() {
        var random = new java.util.Random(408);
        for (int run = 0; run < 150; run++) {
            int bx = random.nextInt(1000000) - 500000, bz = random.nextInt(1000000) - 500000;
            int finest = run % 9, hole = run % 23, outer = 1 + run % 15;
            var window = new Far.Window(bx, bz, finest, hole, outer);
            var set = new LongOpenHashSet();
            window.forEach(set::add);
            for (int level = 0; level <= 8; level++) for (int i = 0; i < 100; i++) {
                long key = Far.key(level, Far.column(bx, level) + random.nextInt(81) - 40,
                        Far.column(bz, level) + random.nextInt(81) - 40);
                assertEquals(Far.kept(key, bx, bz, finest, hole, outer), window.contains(key));
                assertEquals(window.contains(key), set.contains(key));
            }
        }
    }
}
