package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A travel's data comes before the horizon's stand-ins, which are set off only for a trip still on. */
class TravelOrderTest {
    @Test void theLandingsDataComesBeforeTheStandIns() {
        List<String> order = new ArrayList<>();
        assertTrue(CubicEvents.nearThenStandIns(() -> order.add("near"), () -> true, () -> order.add("stand-ins")));
        assertEquals(List.of("near", "stand-ins"), order);
    }

    @Test void aFetchThatThrowsIsToldAndSetsOffNoStandIns() {
        List<String> order = new ArrayList<>();
        var failure = new IllegalStateException("no network");
        var told = assertThrows(IllegalStateException.class, () -> CubicEvents.nearThenStandIns(() -> { throw failure; }, () -> true, () -> order.add("stand-ins")));
        assertSame(failure, told);
        assertEquals(List.of(), order, "the trip is over");
    }

    @Test void standInsThatFailDoNotStopTheTrip() {
        assertTrue(CubicEvents.nearThenStandIns(() -> {}, () -> true, () -> { throw new IllegalStateException("no stand-ins"); }));
    }

    @Test void aPlayerWhoLeavesWhileTheirTripFetchesSetsOffNothingAndCanTravelAgain() throws Exception {
        UUID player = new UUID(1, 2);
        String[] reasons = {Trips.whyCalledOff(true, false, "earth", "earth"), Trips.whyCalledOff(false, true, "earth", "earth"),
                Trips.whyCalledOff(false, false, "earth", "nether")};
        for (String reason : reasons) {
            Trips trips = new Trips();
            List<String> set = Collections.synchronizedList(new ArrayList<>()), told = new ArrayList<>();
            var why = new java.util.concurrent.atomic.AtomicReference<String>();
            CountDownLatch fetching = new CountDownLatch(1), gone = new CountDownLatch(1);
            long a = trips.begin(player, why::get, told::add);
            var first = CompletableFuture.supplyAsync(() -> CubicEvents.nearThenStandIns(() -> {
                fetching.countDown();
                try { assertTrue(gone.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
            }, () -> trips.current(player, a), () -> set.add("A")));
            assertTrue(fetching.await(10, TimeUnit.SECONDS));
            trips.check();
            assertTrue(trips.current(player, a), "nothing happened yet");
            why.set(reason);
            trips.check();
            trips.check();
            gone.countDown();
            assertFalse(first.get(10, TimeUnit.SECONDS), "A goes no further");
            assertFalse(trips.pending(player));
            assertEquals(List.of(), set);
            assertEquals(List.of(reason), told, "told once");

            long b = trips.begin(player, () -> null, told::add);
            trips.check();
            assertTrue(CubicEvents.nearThenStandIns(() -> {}, () -> trips.current(player, b), () -> set.add("B")));
            assertEquals(List.of("B"), set);
            trips.end(player, b);
            trips.check();
            assertEquals(List.of(reason), told, "a trip that landed is not called off");
        }
    }

    @Test void aTripReplacedWhileItFetchesSetsOffNoStandIns() throws Exception {
        UUID player = new UUID(1, 2);
        Trips trips = new Trips();
        List<String> set = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch fetching = new CountDownLatch(1), replaced = new CountDownLatch(1);
        long a = trips.begin(player);
        var first = CompletableFuture.supplyAsync(() -> CubicEvents.nearThenStandIns(() -> {
            fetching.countDown();
            try { assertTrue(replaced.await(10, TimeUnit.SECONDS)); }
            catch (InterruptedException stopped) { throw new IllegalStateException(stopped); }
        }, () -> trips.current(player, a), () -> set.add("A")));
        assertTrue(fetching.await(10, TimeUnit.SECONDS));
        long b = trips.begin(player);
        replaced.countDown();
        assertFalse(first.get(10, TimeUnit.SECONDS), "A goes no further");
        assertTrue(CubicEvents.nearThenStandIns(() -> {}, () -> trips.current(player, b), () -> set.add("B")));
        assertEquals(List.of("B"), set);
        // Nor does one still fetching when the world closes, which calls every trip off.
        assertFalse(CubicEvents.nearThenStandIns(trips::clear, () -> trips.current(player, b), () -> set.add("closed")));
        assertEquals(List.of("B"), set);
    }
}
