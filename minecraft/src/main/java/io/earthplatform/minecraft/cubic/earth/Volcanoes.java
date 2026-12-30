package io.earthplatform.minecraft.cubic.earth;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.IntPredicate;
import javax.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where the world's volcanoes stand: some 3,800 places from Wikidata, from south to north, in the mod's resources. Made by
 * {@code minecraft/scripts/Volcanoes.java}, which says what is left out. Read once, and immutable.
 */
public final class Volcanoes {
    public static final String ATTRIBUTION = "Volcanoes: Wikidata (CC0 1.0)";
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform");
    /** Ground metres to a degree of latitude, on the sphere the maps use. */
    static final double DEGREE = Math.PI / 180 * 6_371_000;

    private static volatile Volcanoes instance;
    private static volatile boolean failed;
    private final double[] latitudes, longitudes;

    Volcanoes(double[] latitudes, double[] longitudes) { this.latitudes = latitudes; this.longitudes = longitudes; }

    /** The list, read once; null if it could not be read. */
    @Nullable public static Volcanoes get() {
        Volcanoes list = instance;
        if (list != null || failed) return list;
        synchronized (Volcanoes.class) {
            if (instance == null && !failed) {
                try {
                    instance = load();
                } catch (IOException | RuntimeException e) {
                    failed = true;
                    LOG.warn("Volcano list unavailable; lava follows the rock map alone", e);
                }
            }
            return instance;
        }
    }

    private static Volcanoes load() throws IOException {
        double[] lats = new double[8192], lons = new double[8192];
        int n = 0;
        try (InputStream in = Volcanoes.class.getResourceAsStream("/earthplatform/volcanoes.tsv")) {
            if (in == null) throw new IOException("missing /earthplatform/volcanoes.tsv");
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null; n++) {
                int tab = line.indexOf('\t');
                lats[n] = Double.parseDouble(line.substring(0, tab));
                lons[n] = Double.parseDouble(line.substring(tab + 1));
                if (n > 0 && lats[n] < lats[n - 1]) throw new IOException("volcanoes out of order at line " + (n + 1));
            }
        }
        return new Volcanoes(Arrays.copyOf(lats, n), Arrays.copyOf(lons, n));
    }

    int size() { return latitudes.length; }
    double latitude(int i) { return latitudes[i]; }
    double longitude(int i) { return longitudes[i]; }

    /** Whether any volcano within so many ground metres of a place, over the antimeridian too, passes a test. */
    boolean near(double latitude, double longitude, double metres, IntPredicate test) {
        double reach = metres / DEGREE, narrow = Math.cos(Math.toRadians(latitude));
        int i = Arrays.binarySearch(latitudes, latitude - reach);
        if (i < 0) i = -i - 1;
        else while (i > 0 && latitudes[i - 1] == latitudes[i]) i--;
        for (; i < latitudes.length && latitudes[i] <= latitude + reach; i++) {
            double east = Math.abs(longitude - longitudes[i]) % 360, dx = Math.min(east, 360 - east) * narrow, dy = latitude - latitudes[i];
            if (dx * dx + dy * dy < reach * reach && test.test(i)) return true;
        }
        return false;
    }
}
