package io.earthplatform.geography.globe;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** A theme credit alone does not establish the licence on an individual feature. */
final class OvertureSources {
    private static final Map<String, String> LICENSES = Map.of(
            "OpenStreetMap", "ODbL-1.0",
            "Microsoft ML Buildings", "ODbL-1.0",
            "USGS Lidar", "LicenseRef-Public-Domain-US",
            "Instituto Geográfico Nacional (España)", "CC-BY-4.0");

    private OvertureSources() {}

    /** Only flat source records are supported. A bad entry vetoes the whole feature, including its geometry. */
    static List<String> datasets(String json) {
        if (json.length() > 16384 || !validCharacters(json)) return List.of();
        var names = new ArrayList<String>();
        try (var in = new JsonReader(new StringReader(json))) {
            in.beginArray();
            while (in.hasNext()) {
                if (names.size() >= 32) return List.of();
                String dataset = null, license = null;
                var seen = new HashSet<String>();
                in.beginObject();
                while (in.hasNext()) {
                    String key = in.nextName();
                    if (key.length() > 64 || !seen.add(key) || seen.size() > 24) return List.of();
                    JsonToken token = in.peek();
                    if (key.equals("dataset") || key.equals("license")) {
                        if (token != JsonToken.STRING) return List.of();
                        if (key.equals("dataset")) dataset = in.nextString();
                        else license = in.nextString();
                    } else {
                        if (token == JsonToken.BEGIN_OBJECT || token == JsonToken.BEGIN_ARRAY) return List.of();
                        in.skipValue();
                    }
                }
                in.endObject();
                if (dataset == null || license == null || !license.equals(LICENSES.get(dataset))) return List.of();
                names.add(dataset);
            }
            in.endArray();
            return in.peek() == JsonToken.END_DOCUMENT ? names : List.of();
        } catch (IOException | IllegalStateException | NumberFormatException malformed) {
            return List.of();
        }
    }

    // Even non-lenient Gson 2.10 accepts raw controls in strings, backslash-apostrophe and mixed-case literals.
    private static boolean validCharacters(String json) {
        boolean quoted = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\uFFFD') return false;
            if (c == '"') quoted = !quoted;
            else if (quoted && c == '\\') {
                if (++i == json.length() || "\"\\/bfnrtu".indexOf(json.charAt(i)) < 0) return false;
            } else if (quoted) {
                if (c < ' ') return false;
            } else if (c >= 'A' && c <= 'Z' && !(c == 'E' && i > 0 && Character.isDigit(json.charAt(i - 1)))) {
                return false;
            }
        }
        return !quoted;
    }
}
