package io.earthplatform.minecraft.cubic.season;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.globe.ClimateSource;
import org.junit.jupiter.api.Test;

class ClimateModelTest {
    private static final double MID_JANUARY = 0.5 / 12.0;
    private static final double MID_JULY = 6.5 / 12.0;
    private static final double EPS = 1.0e-9;

    private static final ClimateSource.Climate OCEANIC =
            new ClimateSource.Climate(ClimateSource.CFB, 10.0, 16.0, 700.0);

    @Test
    void northernAndSouthernSeasonsAreOpposite() {
        assertEquals(20.5, ClimateModel.celsius(50, 0, null, MID_JULY), EPS);
        assertEquals(-3.5, ClimateModel.celsius(50, 0, null, MID_JANUARY), EPS);
        assertEquals(-3.5, ClimateModel.celsius(-50, 0, null, MID_JULY), EPS);
        assertEquals(20.5, ClimateModel.celsius(-50, 0, null, MID_JANUARY), EPS);
    }

    @Test
    void equatorHasNoSnowyWinter() {
        for (int day = 0; day < 365; day++) {
            double celsius = ClimateModel.celsius(0, 0, null, day / 365.0);
            assertTrue(celsius >= 25.0 - EPS && celsius <= 29.0 + EPS, "day " + day + ": " + celsius);
        }
    }

    @Test
    void mountainsAreColderByTheLapseRate() {
        assertEquals(1.0, ClimateModel.celsius(50, 3000, null, MID_JULY), EPS);
        assertEquals(-23.0, ClimateModel.celsius(50, 3000, null, MID_JANUARY), EPS);
    }

    @Test
    void chelsaMeanAlreadyIncludesElevation() {
        assertEquals(16.9, ClimateModel.celsius(50, 0, OCEANIC, MID_JULY), EPS);
        assertEquals(16.9, ClimateModel.celsius(50, 2000, OCEANIC, MID_JULY), EPS);
        assertEquals(3.1, ClimateModel.celsius(50, 0, OCEANIC, MID_JANUARY), EPS);
        assertEquals(23.0, ClimateModel.yearly(50, 2000, OCEANIC).seaLevelMeanC(), EPS);
    }

    @Test
    void flatChelsaClimateKeepsAMinimumSwing() {
        ClimateSource.Climate flat = new ClimateSource.Climate(ClimateSource.AF, 26.0, 26.2, 2500.0);
        assertEquals(1.5, ClimateModel.yearly(2, 0, flat).amplitudeC(), EPS);
    }

    @Test
    void withoutDataBadInputsStayInRange() {
        assertEquals(ClimateModel.celsius(90, 0, null, MID_JULY),
                ClimateModel.celsius(120, -400, null, MID_JULY), EPS);
        assertEquals(ClimateModel.celsius(50, 0, null, MID_JULY),
                ClimateModel.celsius(50, Double.NaN, null, MID_JULY), EPS);
        assertEquals(14.0, ClimateModel.yearly(80, 0, null).amplitudeC(), EPS);
    }

    @Test
    void yearFractionWraps() {
        assertEquals(ClimateModel.celsius(50, 0, null, MID_JULY),
                ClimateModel.celsius(50, 0, null, MID_JULY + 3), EPS);
        assertEquals(ClimateModel.celsius(50, 0, null, MID_JULY),
                ClimateModel.celsius(50, 0, null, MID_JULY - 3), EPS);
    }
}
