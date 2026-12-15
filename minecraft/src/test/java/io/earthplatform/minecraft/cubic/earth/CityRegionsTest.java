package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.play.EarthCountries;
import io.earthplatform.minecraft.cubic.play.EarthCountries.Country;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CityRegionsTest {
    private static int[] rect(double south, double west, double north, double east) {
        int s = (int) Math.round(south * 10_000);
        int w = (int) Math.round(west * 10_000);
        int n = (int) Math.round(north * 10_000);
        int e = (int) Math.round(east * 10_000);
        return new int[]{w, s, e, s, e, n, w, n};
    }

    private static Country synthetic(String name, List<int[]> rings) {
        int south = Integer.MAX_VALUE, north = Integer.MIN_VALUE;
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE;
        int[] spans = new int[rings.size() * 2];
        for (int r = 0; r < rings.size(); r++) {
            int[] ring = rings.get(r);
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (int i = 0; i < ring.length; i += 2) {
                west = Math.min(west, ring[i]);
                east = Math.max(east, ring[i]);
                south = Math.min(south, ring[i + 1]);
                north = Math.max(north, ring[i + 1]);
                low = Math.min(low, ring[i + 1]);
                high = Math.max(high, ring[i + 1]);
            }
            spans[2 * r] = low;
            spans[2 * r + 1] = high;
        }
        return new Country(name, "", south / 10_000.0, west / 10_000.0,
                north / 10_000.0, east / 10_000.0, rings, spans);
    }

    @Test void everyLeftHandTrafficEntryMatchesBundledEpc3Name() {
        Set<String> canonical = EarthCountries.all().stream()
                .map(Country::name)
                .collect(Collectors.toSet());
        assertFalse(canonical.isEmpty(), "bundled EPC3 countries.bin must load");
        for (String name : CityRegions.LEFT_HAND_TRAFFIC) {
            assertTrue(canonical.contains(name), "LHT entry not found in EPC3: " + name);
        }
    }

    @Test void mixedSideBorderHongKongAndShenzhen() {
        String hkBorder = CityRegions.at(22.5140, 114.0660); // Lok Ma Chau, Hong Kong
        String hkCentral = CityRegions.at(22.2819, 114.1589); // Central waterfront (coast fallback)
        String shenzhenFutian = CityRegions.at(22.5431, 114.0579);
        String shenzhenLuohu = CityRegions.at(22.5480, 114.1200);

        assertEquals("Hong Kong", hkBorder);
        assertEquals("Hong Kong", hkCentral);
        assertEquals("People's Republic of China", shenzhenFutian);
        assertEquals("People's Republic of China", shenzhenLuohu);

        assertTrue(CityRegions.left(hkBorder));
        assertTrue(CityRegions.left(hkCentral));
        assertFalse(CityRegions.left(shenzhenFutian));
        assertFalse(CityRegions.left(shenzhenLuohu));
    }

    @Test void sameSideBorderWindsorAndDetroit() {
        String detroit = CityRegions.at(42.3314, -83.0458);
        String windsor = CityRegions.at(42.3149, -83.0364);

        assertEquals("United States of America", detroit);
        assertEquals("Canada", windsor);
        assertFalse(CityRegions.left(detroit));
        assertFalse(CityRegions.left(windsor));
    }

    @Test void leftHandTrafficRegionsAcrossContinents() {
        assertEquals("Singapore", CityRegions.at(1.2834, 103.8607));
        assertTrue(CityRegions.left("Singapore"));

        assertEquals("India", CityRegions.at(28.6139, 77.2090));
        assertTrue(CityRegions.left("India"));

        assertEquals("Australia", CityRegions.at(-33.8688, 151.2093));
        assertTrue(CityRegions.left("Australia"));

        assertEquals("United Kingdom", CityRegions.at(51.5074, -0.1278));
        assertTrue(CityRegions.left("United Kingdom"));

        assertEquals("Ireland", CityRegions.at(53.3498, -6.2603));
        assertTrue(CityRegions.left("Ireland"));

        assertEquals("Cyprus", CityRegions.at(34.7071, 33.0226));
        assertTrue(CityRegions.left("Cyprus"));
        assertEquals("Turkish Republic of Northern Cyprus", CityRegions.at(35.3364, 33.3182));
        assertTrue(CityRegions.left("Turkish Republic of Northern Cyprus"));

        assertEquals("Malta", CityRegions.at(35.8989, 14.5146));
        assertTrue(CityRegions.left("Malta"));

        assertEquals("Japan", CityRegions.at(35.6762, 139.6503));
        assertTrue(CityRegions.left("Japan"));
    }

    @Test void rightHandTrafficRegionsAndTerritoryExceptions() {
        assertEquals("France", CityRegions.at(48.8566, 2.3522));
        assertFalse(CityRegions.left("France"));

        assertEquals("Germany", CityRegions.at(52.5200, 13.4050));
        assertFalse(CityRegions.left("Germany"));

        // Territory exceptions: USVI drives left, Puerto Rico drives right; Samoa left, American Samoa right.
        assertEquals("United States Virgin Islands", CityRegions.at(18.3381, -64.8941));
        assertTrue(CityRegions.left("United States Virgin Islands"));
        assertFalse(CityRegions.left("Puerto Rico"));

        assertTrue(CityRegions.left("Samoa"));
        assertFalse(CityRegions.left("American Samoa"));

        // British territories that drive on the right vs Crown Dependencies / Caribbean that drive on the left.
        assertFalse(CityRegions.left("Gibraltar"));
        assertFalse(CityRegions.left("British Indian Ocean Territory"));
        assertTrue(CityRegions.left("Isle of Man"));
        assertTrue(CityRegions.left("Bermuda"));
        assertTrue(CityRegions.left("Cayman Islands"));
        assertTrue(CityRegions.left("Guyana"));
        assertTrue(CityRegions.left("Suriname"));
        assertTrue(CityRegions.left("Macau"));
        assertTrue(CityRegions.left("East Timor"));
    }

    @Test void usCoastsBarrierIslandsAndGoldenGateBridge() {
        // West Palm Beach mainland, Palm Beach barrier island, offshore within ~12 km, and open ocean beyond.
        assertEquals("United States of America", CityRegions.at(26.7153, -80.0534));
        assertEquals("United States of America", CityRegions.at(26.7056, -80.0364));
        assertEquals("United States of America", CityRegions.at(26.7153, -79.9950));
        assertEquals("", CityRegions.at(26.7153, -79.7800));

        // Golden Gate: SF side, Marin side, and mid-span over the strait (~0.5 km from EPC3 coast).
        assertEquals("United States of America", CityRegions.at(37.8078, -122.4750));
        assertEquals("United States of America", CityRegions.at(37.8324, -122.4795));
        assertEquals("United States of America", CityRegions.at(37.8199, -122.4783));
        assertFalse(CityRegions.left(CityRegions.at(37.8199, -122.4783)));
    }

    @Test void openOceanAndInvalidCoordinatesReturnEmpty() {
        assertEquals("", CityRegions.at(0.0, -140.0));
        assertEquals("", CityRegions.at(30.0, -40.0));
        assertEquals("", CityRegions.at(Double.NaN, 0.0));
        assertEquals("", CityRegions.at(0.0, Double.POSITIVE_INFINITY));
        assertEquals("", CityRegions.at(95.0, 0.0));
        assertEquals("", CityRegions.at(-95.0, 0.0));

        assertFalse(CityRegions.left(""));
        assertFalse(CityRegions.left(null));
        assertFalse(CityRegions.left("Unknown Place"));
    }

    @Test void realAndSyntheticHolesAreExcluded() {
        // Real enclave/hole: Lesotho inside South Africa.
        assertEquals("Lesotho", CityRegions.at(-29.3167, 27.4833));
        assertEquals("South Africa", CityRegions.at(-29.0852, 26.1596));
        assertTrue(CityRegions.left("Lesotho"));
        assertTrue(CityRegions.left("South Africa"));

        // Synthetic outer ring with a large empty hole (>12 km from inner shoreline).
        Country donut = synthetic("Donutland", List.of(
                rect(0.0, 0.0, 2.0, 2.0),
                rect(0.5, 0.5, 1.5, 1.5)
        ));
        CityRegions.Index idx = CityRegions.index(List.of(donut));
        assertEquals("Donutland", idx.at(0.25, 0.25));
        assertEquals("Donutland", idx.at(1.75, 1.75));
        // Center of the empty hole is ~55 km from the inner shore -> must stay empty.
        assertEquals("", idx.at(1.0, 1.0));
        // Just inside the hole (~5.5 km from inner shore) -> coast fallback resolves to Donutland.
        assertEquals("Donutland", idx.at(0.55, 1.0));
    }

    @Test void antimeridianLookupAndCoastFallbackWrapAcross180() {
        // Real-world Fiji at +/-180 and offshore just west of 180 near Taveuni.
        assertEquals("Fiji", CityRegions.at(-16.82, -179.96));
        assertEquals("Fiji", CityRegions.at(-16.82, 180.0));
        assertEquals("Fiji", CityRegions.at(-16.82, -180.0));
        assertEquals("Fiji", CityRegions.at(-16.82, 179.96));
        assertEquals("Fiji", CityRegions.at(-16.82, 540.0));
        assertTrue(CityRegions.left("Fiji"));

        // Synthetic island on the west side of the antimeridian (+179.5..+180.0), queried from -179.95 (~5.5 km east).
        Country island = synthetic("Dateline Isle", List.of(rect(0.0, 179.5, 0.5, 180.0)));
        CityRegions.Index idx = CityRegions.index(List.of(island));
        assertEquals("Dateline Isle", idx.at(0.25, 179.75));
        assertEquals("Dateline Isle", idx.at(0.25, -179.95)); // ~5.5 km across 180 deg
        assertEquals("", idx.at(0.25, -179.80));             // ~22 km across 180 deg -> beyond 12 km
    }

    @Test void coastFallbackRespects12KmBound() {
        Country coast = synthetic("Coastland", List.of(rect(0.0, 0.0, 1.0, 1.0)));
        CityRegions.Index idx = CityRegions.index(List.of(coast));
        // 0.09 deg east of lon=1.0 at equator is ~10.0 km (inside 12 km bound).
        assertEquals("Coastland", idx.at(0.5, 1.09));
        // 0.13 deg east of lon=1.0 at equator is ~14.5 km (outside 12 km bound).
        assertEquals("", idx.at(0.5, 1.13));
    }
}
