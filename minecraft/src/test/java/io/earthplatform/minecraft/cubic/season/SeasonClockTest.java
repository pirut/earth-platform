package io.earthplatform.minecraft.cubic.season;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SeasonClockTest {
    private static final double EPS = 1e-9;

    @Test void withoutPmWeatherDayZeroIsTheMarchEquinox() {
        assertEquals(SeasonClock.MARCH_EQUINOX, SeasonClock.calendarFraction(0, 96, 0), EPS);
        assertEquals(0.0, SeasonClock.solarFraction(0, 96, 0), EPS);
        assertEquals(0.25, SeasonClock.solarFraction(24, 96, 0), EPS);
        assertEquals(0.75, SeasonClock.solarFraction(-24, 96, 0), EPS);
        assertEquals(0.5, SeasonClock.solarFraction(182.5 + 365, 365, 0), EPS);
    }

    @Test void withPmWeatherItsCalendarLeads() {
        assertEquals(4.0 / 12.0, SeasonClock.calendarFraction(0, 365, 8), EPS);
        assertEquals(5.0 / 12.0, SeasonClock.calendarFraction(8, 365, 8), EPS);
        assertEquals(0.0, SeasonClock.calendarFraction(64, 365, 8), EPS);
        assertEquals(4.0 / 12.0 - SeasonClock.MARCH_EQUINOX, SeasonClock.solarFraction(0, 365, 8), EPS);
    }

    @Test void zeroYearLengthHoldsTheEquinox() {
        assertEquals(SeasonClock.MARCH_EQUINOX, SeasonClock.calendarFraction(1000, 0, 0), EPS);
        assertEquals(0.0, SeasonClock.solarFraction(1000, 0, 0), EPS);
    }
}
