package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A travel's data comes before the horizon's stand-ins, which are set off however that went. */
class TravelOrderTest {
    @Test void theLandingsDataComesBeforeTheStandIns() {
        List<String> order = new ArrayList<>();
        CubicEvents.nearThenStandIns(() -> order.add("near"), () -> order.add("stand-ins"));
        assertEquals(List.of("near", "stand-ins"), order);
    }

    @Test void theStandInsAreSetOffWhenTheLandingsDataFailsAndTheFailureIsStillTold() {
        List<String> order = new ArrayList<>();
        var failure = new IllegalStateException("no network");
        var told = assertThrows(IllegalStateException.class, () -> CubicEvents.nearThenStandIns(() -> { throw failure; }, () -> order.add("stand-ins")));
        assertEquals(failure, told);
        assertEquals(List.of("stand-ins"), order);
    }
}
