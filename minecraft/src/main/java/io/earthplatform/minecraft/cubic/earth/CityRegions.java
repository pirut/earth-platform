package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.play.EarthCountries;
import io.earthplatform.minecraft.cubic.play.EarthCountries.Country;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Fast, immutable regional lookup for Cities &amp; Roads, backed by the already-bundled EPC3 borders
 * from {@link EarthCountries#all()}. Queries use a 0.5-degree spatial grid with exact cell-local
 * even-odd ray-casting (preserving borders and holes without scanning whole polygons or all
 * countries), plus a bounded ~12 km nearest-coast fallback for offshore bridges and barrier islands.
 */
final class CityRegions {
    private static final int UNIT = 10_000;
    private static final int CELL_UNITS = 5_000; // 0.5 degree
    private static final int NX = 720;
    private static final int NY = 360;
    private static final int CELL_COUNT = NX * NY;
    private static final int LON_MIN = -180 * UNIT;
    private static final int LAT_MIN = -90 * UNIT;
    private static final int HALF_WORLD = 180 * UNIT;

    /** Maximum distance from a polygon edge for coastal/bridge fallback, in kilometers. */
    static final double COAST_KM = 12.0;
    private static final double COAST_KM_SQ = COAST_KM * COAST_KM;
    private static final double KM_PER_DEG = 111.19492664455873;

    /**
     * Canonical {@link Country#name()} values for left-hand traffic (LHT) countries and territories,
     * verified against all 258 entries in the bundled EPC3 dataset.
     *
     * <p>Sources:
     * <ul>
     *   <li>UNECE Vienna Convention on Road Traffic &amp; national traffic codes (UK Highway Code,
     *       Australian Road Rules / NTC, New Zealand Road Code, Japan Road Traffic Act, India Motor
     *       Vehicles Act, Singapore Road Traffic Act, Ireland Rules of the Road).</li>
     *   <li>Territory-specific rules: U.S. Virgin Islands Code Title 20 §495 (LHT); Samoa Road
     *       Traffic Amendment Act 2008 (switched to LHT Sept 2009; American Samoa remains RHT);
     *       Cyprus (all island units including TRNC, UN Buffer Zone, Akrotiri &amp; Dhekelia LHT);
     *       Gibraltar (RHT since 1929) and British Indian Ocean Territory / Diego Garcia (RHT).</li>
     *   <li>Cross-checked against World Standards / Lucas left- and right-hand traffic tables.</li>
     * </ul>
     */
    static final Set<String> LEFT_HAND_TRAFFIC = Set.of(
            // Europe & Mediterranean
            "United Kingdom",
            "Ireland",
            "Malta",
            "Cyprus",
            "Turkish Republic of Northern Cyprus",
            "United Nations Buffer Zone in Cyprus",
            "Akrotiri Sovereign Base Area",
            "Dhekelia Cantonment",
            "Isle of Man",
            "Jersey",
            "Guernsey",
            // Asia
            "India",
            "Pakistan",
            "Bangladesh",
            "Sri Lanka",
            "Nepal",
            "Bhutan",
            "Maldives",
            "Siachen Glacier",
            "Thailand",
            "Malaysia",
            "Singapore",
            "Brunei",
            "Indonesia",
            "East Timor",
            "Japan",
            "Hong Kong",
            "Macau",
            // Africa & Indian / South Atlantic Islands
            "South Africa",
            "Lesotho",
            "Eswatini",
            "Botswana",
            "Namibia",
            "Zimbabwe",
            "Zambia",
            "Malawi",
            "Mozambique",
            "Tanzania",
            "Kenya",
            "Uganda",
            "Mauritius",
            "Seychelles",
            "Saint Helena",
            // Oceania
            "Australia",
            "Australian Indian Ocean Territories",
            "Norfolk Island",
            "Coral Sea Islands",
            "Ashmore and Cartier Islands",
            "Heard Island and McDonald Islands",
            "New Zealand",
            "Cook Islands",
            "Niue",
            "Papua New Guinea",
            "Solomon Islands",
            "Fiji",
            "Tonga",
            "Samoa",
            "Tuvalu",
            "Kiribati",
            "Nauru",
            "Pitcairn Islands",
            // Americas, Caribbean & South Atlantic
            "Guyana",
            "Suriname",
            "Jamaica",
            "The Bahamas",
            "Barbados",
            "Trinidad and Tobago",
            "Antigua and Barbuda",
            "Dominica",
            "Grenada",
            "Saint Kitts and Nevis",
            "Saint Lucia",
            "Saint Vincent and the Grenadines",
            "Anguilla",
            "Bermuda",
            "British Virgin Islands",
            "Cayman Islands",
            "Montserrat",
            "Turks and Caicos Islands",
            "United States Virgin Islands",
            "Falkland Islands",
            "South Georgia and the South Sandwich Islands"
    );

    private static final class Holder {
        static final Index INDEX = Index.build(EarthCountries.all());
    }

    private CityRegions() {}

    /**
     * Canonical {@link Country#name()} at the given WGS84 coordinates, or {@code ""} if unknown
     * (open ocean or invalid coordinates).
     */
    static String at(double latitude, double longitude) {
        return Holder.INDEX.at(latitude, longitude);
    }

    /** Whether traffic keeps to the left in the given canonical country or territory name. */
    static boolean left(String country) {
        return country != null && !country.isEmpty() && LEFT_HAND_TRAFFIC.contains(country);
    }

    /** Package-private factory for unit-testing synthetic border geometries. */
    static Index index(List<Country> countries) {
        return Index.build(countries);
    }

    static final class Index {
        private final String[] names;
        private final short[] cornerCountry;
        private final int[] cellStart;
        private final short[] entryCountry;
        private final int[] entryEdge;
        private final int[] edgeCoords;

        private Index(String[] names, short[] cornerCountry, int[] cellStart,
                      short[] entryCountry, int[] entryEdge, int[] edgeCoords) {
            this.names = names;
            this.cornerCountry = cornerCountry;
            this.cellStart = cellStart;
            this.entryCountry = entryCountry;
            this.entryEdge = entryEdge;
            this.edgeCoords = edgeCoords;
        }

        String at(double latitude, double longitude) {
            if (names.length == 0 || !Double.isFinite(latitude) || !Double.isFinite(longitude)
                    || latitude < -90.0 || latitude > 90.0) {
                return "";
            }
            double lon = normalizeLongitude(longitude);
            double x = lon * UNIT;
            double y = latitude * UNIT;
            int cx = clamp((int) Math.floor((x - LON_MIN) / CELL_UNITS), 0, NX - 1);
            int cy = clamp((int) Math.floor((y - LAT_MIN) / CELL_UNITS), 0, NY - 1);
            int cid = cy * NX + cx;

            int start = cellStart[cid];
            int end = cellStart[cid + 1];
            int base = cornerCountry[cid];

            if (start == end) {
                if (base >= 0) return names[base];
            } else {
                int x0 = LON_MIN + cx * CELL_UNITS;
                int y0 = LAT_MIN + cy * CELL_UNITS;
                String exact = exactInCell(start, end, base, x0, y0, x, y);
                if (!exact.isEmpty()) return exact;
            }
            return nearestCoast(latitude, lon);
        }

        /**
         * Exact even-odd containment inside one cell using the two-segment L-path from the cell's
         * bottom-left corner {@code (x0, y0)} to {@code (x0, y)} to {@code (x, y)}. Because every
         * polygon edge crossing either segment must intersect the cell's bounding box, no edges
         * outside the cell can change the parity relative to {@code (x0, y0)}.
         */
        private String exactInCell(int start, int end, int base, int x0, int y0, double x, double y) {
            boolean baseChecked = base < 0;
            int k = start;
            while (k < end) {
                int country = entryCountry[k];
                if (!baseChecked && base < country) return names[base];
                boolean inside = country == base;
                if (inside) baseChecked = true;
                while (k < end && entryCountry[k] == country) {
                    int e = entryEdge[k++] << 2;
                    int ax = edgeCoords[e];
                    int ay = edgeCoords[e + 1];
                    int bx = edgeCoords[e + 2];
                    int by = edgeCoords[e + 3];
                    if ((ax > x0) != (bx > x0)) {
                        double iy = ay + (double) (by - ay) * (x0 - ax) / (bx - ax);
                        if (iy > y0 && iy <= y) inside = !inside;
                    }
                    if ((ay > y) != (by > y)) {
                        double ix = ax + (double) (bx - ax) * (y - ay) / (by - ay);
                        if (ix > x0 && ix <= x) inside = !inside;
                    }
                }
                if (inside) return names[country];
            }
            return !baseChecked ? names[base] : "";
        }

        private String nearestCoast(double lat, double lon) {
            double cosLat = Math.cos(Math.toRadians(lat));
            double kmPerDegLon = KM_PER_DEG * cosLat;
            double dLat = COAST_KM / KM_PER_DEG;
            double dLon = cosLat < 1e-4 ? 180.0 : Math.min(180.0, dLat / cosLat);

            int cy0 = clamp((int) Math.floor(((lat - dLat) * UNIT - LAT_MIN) / CELL_UNITS), 0, NY - 1);
            int cy1 = clamp((int) Math.floor(((lat + dLat) * UNIT - LAT_MIN) / CELL_UNITS), 0, NY - 1);
            int cxStart;
            int cxSpan;
            if (dLon >= 180.0) {
                cxStart = 0;
                cxSpan = NX;
            } else {
                int c0 = (int) Math.floor(((lon - dLon) * UNIT - LON_MIN) / CELL_UNITS);
                int c1 = (int) Math.floor(((lon + dLon) * UNIT - LON_MIN) / CELL_UNITS);
                cxStart = Math.floorMod(c0, NX);
                cxSpan = Math.min(NX, c1 - c0 + 1);
            }

            double bestDistSq = COAST_KM_SQ;
            int bestCountry = -1;
            for (int cy = cy0; cy <= cy1; cy++) {
                int rowOffset = cy * NX;
                for (int step = 0; step < cxSpan; step++) {
                    int cid = rowOffset + (cxStart + step) % NX;
                    int start = cellStart[cid];
                    int end = cellStart[cid + 1];
                    for (int k = start; k < end; k++) {
                        int e = entryEdge[k] << 2;
                        double dax = wrapDeltaLon(edgeCoords[e] / (double) UNIT - lon) * kmPerDegLon;
                        double day = (edgeCoords[e + 1] / (double) UNIT - lat) * KM_PER_DEG;
                        double dbx = wrapDeltaLon(edgeCoords[e + 2] / (double) UNIT - lon) * kmPerDegLon;
                        double dby = (edgeCoords[e + 3] / (double) UNIT - lat) * KM_PER_DEG;
                        double distSq = pointToSegmentDistSq(dax, day, dbx, dby);
                        if (distSq <= COAST_KM_SQ) {
                            int country = entryCountry[k];
                            if (distSq < bestDistSq || (distSq == bestDistSq && (bestCountry < 0 || country < bestCountry))) {
                                bestDistSq = distSq;
                                bestCountry = country;
                            }
                        }
                    }
                }
            }
            return bestCountry >= 0 ? names[bestCountry] : "";
        }

        static Index build(List<Country> countries) {
            int count = countries.size();
            if (count == 0) {
                short[] emptyCorners = new short[CELL_COUNT];
                Arrays.fill(emptyCorners, (short) -1);
                return new Index(new String[0], emptyCorners, new int[CELL_COUNT + 1],
                        new short[0], new int[0], new int[0]);
            }
            if (count > Short.MAX_VALUE) {
                throw new IllegalArgumentException("Too many regions for short index: " + count);
            }

            String[] names = new String[count];
            int maxEdges = 0;
            for (int ci = 0; ci < count; ci++) {
                Country country = countries.get(ci);
                names[ci] = country.name();
                for (int[] ring : country.rings()) {
                    if (ring.length >= 6) maxEdges += ring.length >>> 1;
                }
            }

            int[] edgeCoords = new int[maxEdges * 4];
            short[] edgeCountry = new short[maxEdges];
            int[] cellCounts = new int[CELL_COUNT];
            IntRowBuffer[] rowToggles = new IntRowBuffer[NY];
            int edgeCount = 0;

            for (int ci = 0; ci < count; ci++) {
                for (int[] ring : countries.get(ci).rings()) {
                    int n = ring.length;
                    if (n < 6) continue;
                    for (int i = 0; i < n; i += 2) {
                        int j = i + 2 < n ? i + 2 : 0;
                        int ax = ring[i], ay = ring[i + 1];
                        int bx = ring[j], by = ring[j + 1];
                        if (ax == bx && ay == by) continue;
                        // Skip antimeridian-spanning closing edges (e.g., Antarctica at -90 deg).
                        if (Math.abs(bx - ax) > HALF_WORLD) continue;

                        int base = edgeCount << 2;
                        edgeCoords[base] = ax;
                        edgeCoords[base + 1] = ay;
                        edgeCoords[base + 2] = bx;
                        edgeCoords[base + 3] = by;
                        edgeCountry[edgeCount++] = (short) ci;

                        // Record scanline toggles for bottom-left corners along each crossed row.
                        if (ay != by) {
                            int yLo = Math.min(ay, by);
                            int yHi = Math.max(ay, by);
                            int cy0 = Math.max(0, Math.floorDiv(yLo - LAT_MIN + CELL_UNITS - 1, CELL_UNITS));
                            int cy1 = Math.min(NY - 1, Math.floorDiv(yHi - 1 - LAT_MIN, CELL_UNITS));
                            for (int cy = cy0; cy <= cy1; cy++) {
                                int y = LAT_MIN + cy * CELL_UNITS;
                                if ((ay > y) != (by > y)) {
                                    double ix = ax + (double) (bx - ax) * (y - ay) / (by - ay);
                                    double val = ix - LON_MIN;
                                    if (val > 0.0) {
                                        int cx = (int) Math.floor(val / CELL_UNITS);
                                        if (cx * (double) CELL_UNITS == val) cx--;
                                        if (cx >= NX) cx = NX - 1;
                                        if (cx >= 0) {
                                            IntRowBuffer buf = rowToggles[cy];
                                            if (buf == null) rowToggles[cy] = buf = new IntRowBuffer();
                                            buf.add((cx << 16) | ci);
                                        }
                                    }
                                }
                            }
                        }

                        int cx0 = clamp(Math.floorDiv(Math.min(ax, bx) - LON_MIN, CELL_UNITS), 0, NX - 1);
                        int cx1 = clamp(Math.floorDiv(Math.max(ax, bx) - LON_MIN, CELL_UNITS), 0, NX - 1);
                        int cy0 = clamp(Math.floorDiv(Math.min(ay, by) - LAT_MIN, CELL_UNITS), 0, NY - 1);
                        int cy1 = clamp(Math.floorDiv(Math.max(ay, by) - LAT_MIN, CELL_UNITS), 0, NY - 1);
                        for (int cy = cy0; cy <= cy1; cy++) {
                            int rowOffset = cy * NX;
                            for (int cx = cx0; cx <= cx1; cx++) cellCounts[rowOffset + cx]++;
                        }
                    }
                }
            }

            if (edgeCount < maxEdges) edgeCoords = Arrays.copyOf(edgeCoords, edgeCount * 4);

            // Sweep each row from east to west to compute exact country at every cell's (x0, y0).
            short[] cornerCountry = new short[CELL_COUNT];
            Arrays.fill(cornerCountry, (short) -1);
            boolean[] active = new boolean[count];
            for (int cy = 0; cy < NY; cy++) {
                IntRowBuffer buf = rowToggles[cy];
                if (buf == null) continue;
                int len = buf.size;
                int[] data = buf.data;
                Arrays.sort(data, 0, len);
                Arrays.fill(active, false);
                int activeCount = 0;
                int activeXor = 0;
                int idx = len - 1;
                int rowOffset = cy * NX;
                for (int cx = NX - 1; cx >= 0; cx--) {
                    while (idx >= 0 && (data[idx] >>> 16) == cx) {
                        int ci = data[idx--] & 0xFFFF;
                        if (active[ci]) {
                            active[ci] = false;
                            activeCount--;
                        } else {
                            active[ci] = true;
                            activeCount++;
                        }
                        activeXor ^= ci;
                    }
                    if (activeCount == 1) {
                        cornerCountry[rowOffset + cx] = (short) activeXor;
                    } else if (activeCount > 1) {
                        for (int ci = 0; ci < count; ci++) {
                            if (active[ci]) {
                                cornerCountry[rowOffset + cx] = (short) ci;
                                break;
                            }
                        }
                    }
                }
            }

            // Build CSR cell-edge index; iterating edges in country order keeps each cell sorted.
            int[] cellStart = new int[CELL_COUNT + 1];
            int totalRefs = 0;
            for (int i = 0; i < CELL_COUNT; i++) {
                cellStart[i] = totalRefs;
                totalRefs += cellCounts[i];
            }
            cellStart[CELL_COUNT] = totalRefs;

            short[] entryCountry = new short[totalRefs];
            int[] entryEdge = new int[totalRefs];
            int[] cursor = Arrays.copyOf(cellStart, CELL_COUNT);
            for (int e = 0; e < edgeCount; e++) {
                int base = e << 2;
                int ax = edgeCoords[base], ay = edgeCoords[base + 1];
                int bx = edgeCoords[base + 2], by = edgeCoords[base + 3];
                short ci = edgeCountry[e];
                int cx0 = clamp(Math.floorDiv(Math.min(ax, bx) - LON_MIN, CELL_UNITS), 0, NX - 1);
                int cx1 = clamp(Math.floorDiv(Math.max(ax, bx) - LON_MIN, CELL_UNITS), 0, NX - 1);
                int cy0 = clamp(Math.floorDiv(Math.min(ay, by) - LAT_MIN, CELL_UNITS), 0, NY - 1);
                int cy1 = clamp(Math.floorDiv(Math.max(ay, by) - LAT_MIN, CELL_UNITS), 0, NY - 1);
                for (int cy = cy0; cy <= cy1; cy++) {
                    int rowOffset = cy * NX;
                    for (int cx = cx0; cx <= cx1; cx++) {
                        int dst = cursor[rowOffset + cx]++;
                        entryCountry[dst] = ci;
                        entryEdge[dst] = e;
                    }
                }
            }

            return new Index(names, cornerCountry, cellStart, entryCountry, entryEdge, edgeCoords);
        }

        private static final class IntRowBuffer {
            int[] data = new int[64];
            int size;

            void add(int value) {
                if (size == data.length) data = Arrays.copyOf(data, data.length << 1);
                data[size++] = value;
            }
        }
    }

    private static double normalizeLongitude(double longitude) {
        double wrapped = ((longitude + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return wrapped >= 180.0 ? -180.0 : wrapped;
    }

    private static double wrapDeltaLon(double dLon) {
        if (dLon > 180.0) return dLon - 360.0;
        if (dLon < -180.0) return dLon + 360.0;
        return dLon;
    }

    private static double pointToSegmentDistSq(double ax, double ay, double bx, double by) {
        double abx = bx - ax, aby = by - ay;
        double lenSq = abx * abx + aby * aby;
        if (lenSq <= 0.0) return ax * ax + ay * ay;
        double t = -(ax * abx + ay * aby) / lenSq;
        if (t <= 0.0) return ax * ax + ay * ay;
        if (t >= 1.0) return bx * bx + by * by;
        double px = ax + t * abx, py = ay + t * aby;
        return px * px + py * py;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
