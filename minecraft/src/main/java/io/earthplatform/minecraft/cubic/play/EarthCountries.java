package io.earthplatform.minecraft.cubic.play;

import io.earthplatform.minecraft.EarthPlatformMod;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import javax.annotation.Nullable;

/**
 * Country borders, from Natural Earth's 1:10,000,000 admin-0 countries (public domain), bundled
 * in the jar by {@code scripts/countries.py}: which country a point is in, and each country's
 * extent. The borders are drawn to a few hundred meters, a kilometer or so along some rivers; so
 * within a kilometer of a town center beside a border, the town's own country from GeoNames
 * (see {@link EarthTowns}) names the country (#310: Drobeta-Turnu Severin read as Serbia).
 */
public final class EarthCountries {
    /**
     * One country: its name, the name GeoNames gives it (empty where Natural Earth's unit has none), extent in degrees
     * and border rings in 1/10000 degree, longitude then latitude, with each ring's south and north in {@code spans}.
     */
    public record Country(String name, String geonames, double south, double west, double north, double east, List<int[]> rings, int[] spans) {
        boolean contains(double latitude, double longitude) {
            if (latitude < south || latitude > north || longitude < west || longitude > east) return false;
            double x = longitude * 10000, y = latitude * 10000;
            boolean inside = false;
            // Even-odd over every ring, so holes such as Lesotho inside South Africa stay out. A ring that does not
            // reach the point's latitude cannot cross the ray, so it is skipped whole (most of a country's islands).
            for (int r = 0; r < rings.size(); r++) {
                if (y < spans[2 * r] || y > spans[2 * r + 1]) continue;
                int[] ring = rings.get(r);
                for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
                    double xi = ring[i], yi = ring[i + 1], xj = ring[j], yj = ring[j + 1];
                    if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside;
                }
            }
            return inside;
        }
    }

    private static volatile List<Country> countries;

    private EarthCountries() {}

    public static List<Country> all() {
        List<Country> loaded = countries;
        if (loaded == null) {
            synchronized (EarthCountries.class) {
                if (countries == null) countries = load();
                loaded = countries;
            }
        }
        return loaded;
    }

    /** Each ring's south and north, in 1/10000 degree. */
    private static int[] spans(List<int[]> rings) {
        int[] spans = new int[rings.size() * 2];
        for (int r = 0; r < rings.size(); r++) {
            int[] ring = rings.get(r);
            int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
            for (int i = 1; i < ring.length; i += 2) { low = Math.min(low, ring[i]); high = Math.max(high, ring[i]); }
            spans[2 * r] = low;
            spans[2 * r + 1] = high;
        }
        return spans;
    }

    /** The country at a point, or null at sea or where the borders leave it out. */
    @Nullable public static Country at(double latitude, double longitude) {
        return at(latitude, longitude, (lat, lon) -> {
            EarthTowns.Town town = EarthTowns.nearest(lat, lon, TOWN_KM);
            return town == null ? null : town.region();
        });
    }

    /** Kilometers from a town center within which, beside a border, the town's own country counts. */
    static final double TOWN_KM = 1.0;

    /** Where the borders are checked around a point for another country nearby, in degrees of latitude: about 1.5 km. */
    private static final double NEAR = 0.0135;

    /** The town (its region: "State, Country" or "Country") within {@link #TOWN_KM} of a point, or null. */
    interface TownNear { @Nullable String region(double latitude, double longitude); }

    /**
     * The country at a point: the one whose borders hold it, except beside a border, where a town center within
     * {@link #TOWN_KM} names its own country when that is one of the countries there. Natural Earth draws borders
     * to a few hundred meters, but along some rivers a kilometer or more off, so a whole border town could read as
     * the neighbor; GeoNames gives each town's country exactly. Away from borders no town is looked up.
     */
    @Nullable static Country at(double latitude, double longitude, TownNear towns) {
        Country here = inside(latitude, longitude);
        double across = NEAR / Math.max(0.05, Math.cos(Math.toRadians(latitude)));
        Country other = null;
        for (int k = 0; k < 4 && other == null; k++) {
            Country there = inside(latitude + (k == 0 ? NEAR : k == 1 ? -NEAR : 0), longitude + (k == 2 ? across : k == 3 ? -across : 0));
            if (there != null && there != here) other = there;
        }
        if (other == null) return here;
        String region = towns.region(latitude, longitude);
        if (region == null) return here;
        if (here != null && named(here, region)) return here;
        return named(other, region) ? other : here;
    }

    /** Whether a town's region ("State, Country" or "Country") ends with a country's GeoNames name. */
    private static boolean named(Country country, String region) {
        String name = country.geonames();
        return !name.isEmpty() && (region.equals(name) || region.endsWith(", " + name));
    }

    @Nullable private static Country inside(double latitude, double longitude) {
        for (Country country : all()) if (country.contains(latitude, longitude)) return country;
        return null;
    }

    /** A country by name, ignoring case, spaces and punctuation; a name that starts it will do when only one does. */
    public static Optional<Country> find(String query) {
        String wanted = simple(query);
        if (wanted.isEmpty()) return Optional.empty();
        Country start = null;
        int starts = 0;
        for (Country country : all()) {
            String name = simple(country.name());
            if (name.equals(wanted)) return Optional.of(country);
            if (name.startsWith(wanted)) { start = country; starts++; }
        }
        return starts == 1 ? Optional.of(start) : Optional.empty();
    }

    private static String simple(String text) { return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}0-9]", ""); }

    private static List<Country> load() {
        try (InputStream in = EarthCountries.class.getResourceAsStream("/earthplatform/countries.bin")) {
            if (in == null) throw new IOException("countries.bin is missing from the jar");
            byte[] data = new GZIPInputStream(in).readAllBytes();
            int[] at = {4};
            if (data.length < 4 || data[0] != 'E' || data[1] != 'P' || data[2] != 'C' || data[3] < '1' || data[3] > '3') throw new IOException("not a country file");
            boolean geonames = data[3] >= '2';
            // EPC3 stores points in 1/1000 degree; they are kept in 1/10000 degree like the older files'.
            int unit = data[3] == '3' ? 10 : 1;
            int count = (int) varint(data, at);
            List<Country> list = new ArrayList<>(count);
            for (int c = 0; c < count; c++) {
                int length = (int) varint(data, at);
                String name = new String(data, at[0], length, StandardCharsets.UTF_8);
                at[0] += length;
                String geonamesName = "";
                if (geonames) {
                    int named = (int) varint(data, at);
                    geonamesName = new String(data, at[0], named, StandardCharsets.UTF_8);
                    at[0] += named;
                }
                int ringCount = (int) varint(data, at);
                List<int[]> rings = new ArrayList<>(ringCount);
                int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE, south = Integer.MAX_VALUE, north = Integer.MIN_VALUE;
                for (int r = 0; r < ringCount; r++) {
                    int points = (int) varint(data, at);
                    int[] ring = new int[points * 2];
                    long x = 0, y = 0;
                    for (int p = 0; p < points; p++) {
                        x += unzig(varint(data, at));
                        y += unzig(varint(data, at));
                        int px = (int) x * unit, py = (int) y * unit;
                        ring[2 * p] = px;
                        ring[2 * p + 1] = py;
                        west = Math.min(west, px); east = Math.max(east, px);
                        south = Math.min(south, py); north = Math.max(north, py);
                    }
                    rings.add(ring);
                }
                list.add(new Country(name, geonamesName, south / 10000.0, west / 10000.0, north / 10000.0, east / 10000.0, List.copyOf(rings), spans(rings)));
            }
            return List.copyOf(list);
        } catch (IOException | RuntimeException failure) {
            EarthPlatformMod.LOGGER.warn("Country borders could not be read: {}", failure.toString());
            return List.of();
        }
    }

    private static long varint(byte[] data, int[] at) {
        long value = 0;
        for (int shift = 0; ; shift += 7) {
            int b = data[at[0]++] & 0xFF;
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
    }

    private static long unzig(long n) { return (n >>> 1) ^ -(n & 1); }
}
