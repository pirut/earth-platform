package io.earthplatform.minecraft.cubic.earth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The optional farm fields (#342): their layout and what they grow, without data or a level. */
class FarmFieldsTest {
    private static final long SEED = 1234L;

    @Test void fieldsAreConvexPatchesOfAboutTheirSizeAndEveryColumnIsInOne() {
        Map<Long, Integer> sizes = new HashMap<>();
        int origin = 7_100_000;
        for (int z = origin; z < origin + 1600; z++) for (int x = -origin; x < -origin + 1600; x++)
            sizes.merge(EarthGenerator.parcel(SEED, x + 0.5, z + 0.5).id(), 1, Integer::sum);
        int cells = (1600 / EarthGenerator.FIELD) * (1600 / EarthGenerator.FIELD), border = 4 * (1600 / EarthGenerator.FIELD) + 4;
        assertTrue(sizes.size() >= cells * 0.9 && sizes.size() <= cells + border, "one field to a grid cell, and pieces of those on the border: " + sizes.size());
        double mean = EarthGenerator.FIELD * EarthGenerator.FIELD;
        // Fields wholly inside the square, away from its border, are neither slivers nor giants.
        long inner = sizes.values().stream().filter(n -> n > 2000).count();
        assertTrue(inner > sizes.size() * 0.8, "few slivers: " + inner + " of " + sizes.size());
        assertTrue(sizes.values().stream().allMatch(n -> n < 4 * mean), "no field more than four cells' worth");
    }

    @Test void theEdgeDistanceIsZeroWhereTheFieldChangesAndTheEdgeIsTheSameFromBothSides() {
        int crossings = 0, corners = 0;
        for (int x = 0; x < 5000; x++) {
            EarthGenerator.Parcel a = EarthGenerator.parcel(SEED, x + 0.5, 300.5), b = EarthGenerator.parcel(SEED, x + 1.5, 300.5);
            assertTrue(a.edge() >= -1e-9, "a column is never past its own field's edge");
            if (a.id() == b.id()) continue;
            crossings++;
            assertTrue(a.edge() < 1.0 && b.edge() < 1.0, "both columns beside a change of field lie within a block of the edge");
            // Near a corner, where three fields meet, a column's nearest edge may be the third field's.
            if (a.edgeId() != b.edgeId()) corners++;
        }
        assertTrue(corners < crossings / 10, "the hedge or track between two fields is the same from either side, but at corners: " + corners + " of " + crossings);
        assertTrue(crossings > 5000 / EarthGenerator.FIELD / 2, "a line across the fields crosses about one edge to a field");
    }

    @Test void theSameSeedLaysTheSameFieldsAndAnotherOtherFields() {
        EarthGenerator.Parcel a = EarthGenerator.parcel(SEED, 1000.5, 2000.5), b = EarthGenerator.parcel(SEED, 1000.5, 2000.5);
        assertEquals(a, b);
        int differ = 0;
        for (int k = 0; k < 50; k++)
            if (EarthGenerator.parcel(SEED, k * 97.5, k * 31.5).px() != EarthGenerator.parcel(SEED + 1, k * 97.5, k * 31.5).px()) differ++;
        assertTrue(differ > 40);
    }

    private static Map<EarthGenerator.Crop, Double> shares(double rain, double t, boolean irrigated) {
        Map<EarthGenerator.Crop, Double> shares = new EnumMap<>(EarthGenerator.Crop.class);
        for (EarthGenerator.Crop crop : EarthGenerator.Crop.values()) shares.put(crop, 0.0);
        for (int k = 0; k < 1000; k++) shares.merge(EarthGenerator.crop((k + 0.5) / 1000, rain, t, irrigated), 0.001, Double::sum);
        return shares;
    }

    @Test void drierFarmlandLiesMoreBareAndRiceCountryNone() {
        Map<EarthGenerator.Crop, Double> mancha = shares(400, 14, false), beauce = shares(650, 11, false),
                ukraine = shares(480, 9, false), wet = shares(1100, 10, false), rice = shares(2000, 26, false), nile = shares(20, 22, true);
        double bareMancha = mancha.get(EarthGenerator.Crop.PLOUGHED) + mancha.get(EarthGenerator.Crop.STUBBLE);
        double bareBeauce = beauce.get(EarthGenerator.Crop.PLOUGHED) + beauce.get(EarthGenerator.Crop.STUBBLE);
        double bareWet = wet.get(EarthGenerator.Crop.PLOUGHED) + wet.get(EarthGenerator.Crop.STUBBLE);
        assertTrue(bareMancha > bareBeauce && bareBeauce > bareWet, bareMancha + " " + bareBeauce + " " + bareWet);
        assertTrue(bareMancha <= 0.66, "even the driest dry-farmed land has a third of its fields growing");
        assertTrue(ukraine.get(EarthGenerator.Crop.ROWS) > 0.1 && ukraine.get(EarthGenerator.Crop.GREEN) > 0.1);
        assertEquals(0.0, rice.get(EarthGenerator.Crop.PLOUGHED) + rice.get(EarthGenerator.Crop.STUBBLE), 1e-9, "paddies are green");
        assertEquals(0.2, nile.get(EarthGenerator.Crop.PLOUGHED) + nile.get(EarthGenerator.Crop.STUBBLE), 0.01, "watered desert farms are mostly green");
    }

    @Test void hedgesGrowOnlyWhereItIsWetEnough() {
        int wet = 0, dry = 0, cold = 0;
        for (int k = 0; k < 1000; k++) {
            double roll = (k + 0.5) / 1000;
            if (EarthGenerator.edge(roll, 900, 11) == EarthGenerator.Edge.HEDGE) wet++;
            if (EarthGenerator.edge(roll, 350, 15) == EarthGenerator.Edge.HEDGE) dry++;
            if (EarthGenerator.edge(roll, 900, 0) == EarthGenerator.Edge.HEDGE) cold++;
        }
        assertTrue(wet > 200, "bocage country: " + wet);
        assertEquals(0, dry, "no hedges on dry plains");
        assertEquals(0, cold, "no hedges where it is too cold for them");
    }
}
