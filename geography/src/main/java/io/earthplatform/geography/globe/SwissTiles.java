package io.earthplatform.geography.globe;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Frozen edition per LV95 kilometre square, from geography/tools/swiss-tiles.py. */
final class SwissTiles {
    private record Row(int west, String years) {}
    private static final Map<Integer, Row> ROWS = load();

    private SwissTiles() {}

    static int year(int eastKm, int northKm) {
        Row row = ROWS.get(northKm);
        if (row == null) return 0;
        int index = eastKm - row.west;
        if (index < 0 || index >= row.years.length()) return 0;
        char edition = row.years.charAt(index);
        return edition == '.' ? 0 : 2019 + edition - 'A';
    }

    private static Map<Integer, Row> load() {
        String name = SwissAlti3dElevation.ID + ".txt";
        try (var raw = SwissTiles.class.getResourceAsStream(name)) {
            if (raw == null) throw new IOException("Missing " + name);
            var in = new BufferedReader(new InputStreamReader(raw, StandardCharsets.US_ASCII));
            Map<Integer, Row> rows = new HashMap<>();
            for (String line; (line = in.readLine()) != null;) {
                String[] fields = line.split(" ");
                if (fields.length != 3 || !fields[2].matches("[A-H.]+")) throw new IOException("Invalid row in " + name);
                Row row = new Row(Integer.parseInt(fields[1]), fields[2]);
                if (rows.put(Integer.parseInt(fields[0]), row) != null) throw new IOException("Repeated row in " + name);
            }
            return Map.copyOf(rows);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not read the swissALTI3D index", failure);
        }
    }
}
