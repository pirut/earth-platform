package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CityPassageGradeTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    private static Road deck(int start, int end) {
        return new Road(start, 8.5, end, 8.5, "trunk", false, true, false, 1, 0, 0);
    }

    private static class Dry implements CityPlan.Terrain {
        final CityRoadProfiles profiles = new CityRoadProfiles(this);
        final Features features;

        Dry(Road... roads) { features = new Features(List.of(), List.of(roads)); }
        public int land(int x, int z) { return 64; }
        public int water(int x, int z) { return -100; }
        public double latitude(int x, int z) { throw new AssertionError(); }
        public double scale(int x, int z) { return 1; }
        public boolean urbanCities() { return true; }
        public boolean overtureCities() { return true; }
        public Features surroundings(int x, int z, int width) { return features; }
        int y(Road road, int x) { return profiles.profile(road, x, 8.5, features).y(); }
    }

    @Test void connectorRemovesOnlyTheTwoInnerAbutments() {
        Road left = deck(-96, -5), passage = deck(-5, 5), right = deck(5, 96), whole = deck(-96, 96);
        Dry split = new Dry(left, right), joined = new Dry(left, right, passage), continuous = new Dry(whole);
        assertEquals(64, split.y(left, -5));
        assertEquals(64, split.y(right, 5));
        assertEquals(70, joined.y(left, -5));
        assertEquals(70, joined.y(right, 5));
        assertEquals(64, joined.y(left, -96));
        assertEquals(64, joined.y(right, 96));
        for (int x = -96; x <= 96; x++)
            assertEquals(continuous.y(whole, x), joined.y(x < -5 ? left : x > 5 ? right : passage, x), "x=" + x);
    }
}
