package io.earthplatform.minecraft.cubic.season;

/**
 * The one seasonal calendar of an Earth world. A calendar fraction is in {@code [0, 1)} with
 * 0 = January 1; a solar fraction is counted from the March equinox.
 *
 * <p>Without PM Weather, world day 0 is the March equinox and the year is the configured length.
 * With PM Weather, its calendar leads: day 0 is May 1 and the year is twelve of its months.
 * Pure arithmetic, safe on any thread.
 */
public final class SeasonClock {
    /** March 20 as a calendar fraction. */
    public static final double MARCH_EQUINOX = 79.0 / 365.0;
    /** Months PM Weather's calendar has already passed on world day 0. */
    private static final int PM_WEATHER_START_MONTHS = 4;

    private SeasonClock() {}

    /** {@code -Dearthplatform.season.unifiedClock=false} lets the sun keep its own calendar beside PM Weather's. */
    public static boolean unified() {
        return !"false".equals(System.getProperty("earthplatform.season.unifiedClock"));
    }

    /**
     * Calendar fraction after {@code totalDays} world days.
     *
     * @param yearDays      configured year length; 0 or less holds the March equinox
     * @param pmMonthLength PM Weather's days a month, or 0 without it
     */
    public static double calendarFraction(double totalDays, int yearDays, int pmMonthLength) {
        if (!Double.isFinite(totalDays)) return MARCH_EQUINOX;
        if (pmMonthLength > 0) {
            double month = pmMonthLength;
            return frac((totalDays + PM_WEATHER_START_MONTHS * month) / (12.0 * month));
        }
        if (yearDays <= 0) return MARCH_EQUINOX;
        return frac(totalDays / yearDays + MARCH_EQUINOX);
    }

    /** Fraction of a year since the March equinox, for the sun's declination. */
    public static double solarFraction(double totalDays, int yearDays, int pmMonthLength) {
        return frac(calendarFraction(totalDays, yearDays, pmMonthLength) - MARCH_EQUINOX);
    }

    private static double frac(double value) {
        return value - Math.floor(value);
    }
}
