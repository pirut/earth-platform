package io.earthplatform.minecraft.cubic.play;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

/**
 * What the Credits screen shows: the open data and software Earth Platform is built on, everyone
 * who reported an issue on GitHub, and everyone whose code was merged. Read from
 * {@code assets/earthplatform/credits/credits.json}, which {@code scripts/update_credits.py} makes
 * from CREDITS.md and the GitHub issue tracker (the release build refreshes it before compiling).
 */
public record EarthCredits(List<Source> data, List<Source> software, List<String> issueReporters, List<String> contributors) {
    public static final String PATH = "credits/credits.json";

    /** One thanked source: a CREDITS.md heading and its thank-you line. */
    public record Source(String name, String thanks) {}

    public static final EarthCredits EMPTY = new EarthCredits(List.of(), List.of(), List.of(), List.of());

    public static EarthCredits read(Reader reader) {
        JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
        return new EarthCredits(sources(root, "data"), sources(root, "software"), names(root, "issueReporters"), names(root, "contributors"));
    }

    private static List<Source> sources(JsonObject root, String key) {
        List<Source> out = new ArrayList<>();
        if (root.get(key) instanceof JsonArray array) {
            for (JsonElement element : array) {
                if (!(element instanceof JsonObject entry) || !entry.has("name")) continue;
                out.add(new Source(entry.get("name").getAsString(), entry.has("thanks") ? entry.get("thanks").getAsString() : ""));
            }
        }
        return List.copyOf(out);
    }

    private static List<String> names(JsonObject root, String key) {
        List<String> out = new ArrayList<>();
        if (root.get(key) instanceof JsonArray array) {
            for (JsonElement element : array) {
                if (element.isJsonPrimitive() && !element.getAsString().isBlank()) out.add(element.getAsString());
            }
        }
        return List.copyOf(out);
    }
}
