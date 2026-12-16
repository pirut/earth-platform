package io.earthplatform.geography.globe;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Read release IDs only. Neither the STAC links nor the registry choose where we send requests. */
final class OvertureCatalog {
    private static final String ID = "[0-9]{4}-[0-9]{2}-[0-9]{2}\\.(?:0|[1-9][0-9]{0,8})";
    private static final Pattern RELEASE = Pattern.compile(ID);
    private static final Pattern CHILD = Pattern.compile("https://stac\\.overturemaps\\.org/(" + ID + ")/catalog\\.json");
    private static final Comparator<String> ORDER = Comparator.<String, String>comparing(id -> id.substring(0, 10))
            .thenComparingInt(id -> Integer.parseInt(id.substring(11))).reversed();

    private OvertureCatalog() {}

    static List<String> releases(byte[] catalog) throws IOException {
        var releases = new TreeSet<>(ORDER);
        try (var json = new JsonReader(new InputStreamReader(new ByteArrayInputStream(catalog),
                StandardCharsets.UTF_8.newDecoder()))) {
            boolean latest = false, links = false;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "latest" -> {
                        if (latest) throw new IOException("Duplicate STAC latest");
                        latest = true;
                        add(releases, string(json));
                    }
                    case "links" -> {
                        if (links) throw new IOException("Duplicate STAC links");
                        links = true;
                        json.beginArray();
                        while (json.hasNext()) child(json, releases);
                        json.endArray();
                    }
                    default -> json.skipValue();
                }
            }
            json.endObject();
            if (json.peek() != JsonToken.END_DOCUMENT || releases.isEmpty())
                throw new IOException("Unrecognized Overture catalog");
            return releases.stream().limit(3).toList();
        } catch (IllegalStateException | NumberFormatException | DateTimeException malformed) {
            throw new IOException("Invalid Overture catalog", malformed);
        }
    }

    private static void child(JsonReader json, TreeSet<String> releases) throws IOException {
        String rel = null, href = null;
        json.beginObject();
        while (json.hasNext()) {
            switch (json.nextName()) {
                case "rel" -> {
                    if (rel != null) throw new IOException("Duplicate STAC rel");
                    rel = string(json);
                }
                case "href" -> {
                    if (href != null) throw new IOException("Duplicate STAC href");
                    href = string(json);
                }
                default -> json.skipValue();
            }
        }
        json.endObject();
        if ("child".equals(rel) && href != null) {
            var match = CHILD.matcher(href);
            if (match.matches()) add(releases, match.group(1));
        }
    }

    private static String string(JsonReader json) throws IOException {
        if (json.peek() != JsonToken.STRING) throw new IOException("Expected STAC string");
        return json.nextString();
    }

    private static void add(TreeSet<String> releases, String id) throws IOException {
        if (!RELEASE.matcher(id).matches()) throw new IOException("Invalid Overture release ID");
        LocalDate.parse(id.substring(0, 10));
        releases.add(id);
    }
}
