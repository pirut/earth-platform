package io.earthplatform.minecraft.cubic.season;

import io.earthplatform.geography.globe.ClimateSource;
import javax.annotation.Nullable;

/**
 * The one climate formula of an Earth world: air temperature from latitude, elevation, CHELSA
 * climate and calendar fraction.
 *
 * <pre>T = mean + amplitude * seasonalWave(latitude, yearFraction, SUMMER)</pre>
 *
 * <p>A CHELSA {@code meanTemperature} is already carried to the height asked for, so elevation
 * lowers the temperature here only where there is no climate data.
 *
 * <p>Pure arithmetic: no world, disk or network access, safe on any thread. Keep it simple, a GLSL
 * copy has to match it.
 */
public final class ClimateModel {
    /** Month (0 = January 1) where the northern thermal wave rises through zero: peak mid-July. */
    public static final double SUMMER = 3.5;

    private ClimateModel() {}

    /** The yearly temperature figures of one place, in °C. */
    public record Yearly(double meanC, double seaLevelMeanC, double amplitudeC) {}

    /** {@code climate} is null where there is no CHELSA data; latitude alone then stands in for it. */
    public static Yearly yearly(
            double latitude,
            double elevationMetres,
            @Nullable ClimateSource.Climate climate
    ) {
        double absLat = Math.abs(clamp(latitude, -90.0, 90.0));
        double elev = Math.max(0.0, Double.isFinite(elevationMetres) ? elevationMetres : 0.0);
        if (climate != null) {
            double mean = climate.meanTemperature();
            return new Yearly(
                    mean,
                    mean + ClimateSource.LAPSE_RATE * elev,
                    Math.max(1.5, (climate.warmestQuarter() - mean) * 1.15));
        }
        double seaLevelMean = zonalSeaMean(latitude);
        return new Yearly(
                seaLevelMean - ClimateSource.LAPSE_RATE * elev,
                seaLevelMean,
                clamp(2.0 + 0.25 * Math.max(0.0, absLat - 10.0), 2.0, 14.0));
    }

    /**
     * Air temperature in °C.
     *
     * @param yearFraction calendar fraction from {@link SeasonClock}, 0 = January 1
     */
    public static double celsius(
            double latitude,
            double elevationMetres,
            @Nullable ClimateSource.Climate climate,
            double yearFraction
    ) {
        Yearly yearly = yearly(latitude, elevationMetres, climate);
        double year = ((yearFraction % 1.0) + 1.0) % 1.0;
        return yearly.meanC() + yearly.amplitudeC() * seasonalWave(latitude, year, SUMMER);
    }

    /** Yearly sine in [-1, 1], inverted south of the equator, rising through zero at {@code risingMonth}. */
    public static double seasonalWave(double latitude, double yearFraction, double risingMonth) {
        double hemisphere = latitude >= 0.0 ? 1.0 : -1.0;
        return hemisphere * Math.sin(2.0 * Math.PI * (yearFraction - risingMonth / 12.0));
    }

    /** Zonal mean sea level air temperature in °C. */
    public static double zonalSeaMean(double latitude) {
        double absLat = Math.abs(clamp(latitude, -90.0, 90.0));
        return 27.0 - 0.0074 * absLat * absLat;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
