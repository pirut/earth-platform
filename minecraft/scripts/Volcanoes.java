import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * Bakes the list of the world's volcanoes that ships in the jar for Volcanoes.java.
 *
 * <p>Output: {@code src/main/resources/earthplatform/volcanoes.tsv}, one volcano a line, latitude and longitude in
 * degrees to three places (about 100 m), from south to north.
 *
 * <p>Input: Wikidata (https://www.wikidata.org, CC0 1.0), asked over its public query service while this runs and never
 * while the game does: every item that is a volcano or a kind of volcano by any statement not marked wrong, or that has
 * a number in the Smithsonian's Global Volcanism Program (property P1886), and its place on Earth. Left out are mud, sand and
 * asphalt volcanoes, submarine ones and seamounts, volcanic necks, plugs and pipes, items dated only to before the
 * Pliocene, and those that are no more than a small cone or vent on the side of a mountain. Two mistakes in the data are
 * put right by hand: see {@link #WRONG} and {@link #MOVED}.
 *
 * <p>Run it from the {@code minecraft} folder with Java 21: {@code java scripts/Volcanoes.java [report.tsv]}. The report
 * holds each item's number, name, place, kinds and whether it was kept. Wikidata changes from day to day, so a new run
 * gives a slightly different list, and with it a few other summits in worlds with relief v3.
 */
public class Volcanoes {
    private static final URI SERVICE = URI.create("https://query.wikidata.org/sparql");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final int BATCH = 400;

    /** Kinds that rule an item out whatever else it is. */
    private static final Set<String> NEVER = Set.of("Q193457", "Q2791919", // mud volcano, mud volcanoes in Azerbaijan
            "Q842928", "Q737155", // sand, asphalt
            "Q674775", "Q7630766", "Q503269", "Q47781032", "Q1377943", // submarine, subaqueous, seamount, group of seamounts, ocean bank
            "Q478788", "Q526644", "Q682471", "Q723802"); // on other worlds
    /** Words in the name of a kind that rule an item out: what is left of a volcano when its cone is gone. */
    private static final List<String> ROOTS = List.of("volcanic plug", "volcanic neck", "volcanic pipe", "laccolith", "batholith", "impact crater");
    /** Kinds that are a small cone or vent: kept only with another kind of volcano or a Smithsonian number. */
    private static final Set<String> SMALL = Set.of("Q1142381", "Q1806785", "Q2143039", "Q6151660", "Q100365971", "Q11566951", "Q28231909", "Q56351568", "Q48770619", "Q123469891");
    /** Ages of which one is enough to keep a dated item: Pliocene, Zanclean, Piacenzian, Quaternary, Pleistocene and its parts, Holocene. */
    private static final Set<String> YOUNG = Set.of("Q76259", "Q146094", "Q212646", "Q26185", "Q25546", "Q498831", "Q492596", "Q25445");

    /** Items that are called volcanoes but are not: Dillon Cone in New Zealand is greywacke. */
    private static final Set<String> WRONG = Set.of("Q24998665");
    /** Items placed too far from their summit, with the summit's place in the elevation data: Makian is listed some three kilometres off. */
    private static final Map<String, String> MOVED = Map.of("Q587915", "0.317,127.393");

    public static void main(String[] args) throws Exception {
        Set<String> types = first(ask("SELECT ?c WHERE { ?c wdt:P279* wd:Q8072 }"));
        Set<String> numbered = first(ask("SELECT DISTINCT ?v WHERE { ?v wdt:P1886 ?id }"));
        TreeSet<String> items = new TreeSet<>(numbered);
        items.addAll(first(ask("SELECT DISTINCT ?v WHERE { VALUES ?c { " + refs(types) + " } ?v p:P31 ?s . ?s ps:P31 ?c ; wikibase:rank ?r . FILTER(?r != wikibase:DeprecatedRank) }")));
        Map<String, List<String>> places = new TreeMap<>(), kinds = new HashMap<>(), ages = new HashMap<>(), names = new HashMap<>();
        List<String> all = new ArrayList<>(items);
        for (int from = 0; from < all.size(); from += BATCH) {
            String some = "VALUES ?v { " + refs(all.subList(from, Math.min(all.size(), from + BATCH))) + " } ";
            gather(places, ask("SELECT ?v ?lat ?lon WHERE { " + some + "?v p:P625 ?s . ?s a wikibase:BestRank ; psv:P625 ?q . ?q wikibase:geoLatitude ?lat ; wikibase:geoLongitude ?lon ; wikibase:geoGlobe wd:Q2 }"));
            gather(kinds, ask("SELECT DISTINCT ?v ?k WHERE { " + some + "?v p:P31 ?s . ?s ps:P31 ?k ; wikibase:rank ?r . FILTER(?r != wikibase:DeprecatedRank) }"));
            gather(ages, ask("SELECT DISTINCT ?v ?a WHERE { " + some + "?v wdt:P2348 ?a }"));
            gather(names, ask("SELECT ?v ?l WHERE { " + some + "?v rdfs:label ?l FILTER(LANG(?l) = 'en') }"));
        }
        TreeSet<String> used = new TreeSet<>();
        kinds.values().forEach(used::addAll);
        Map<String, List<String>> called = new HashMap<>();
        List<String> usedList = new ArrayList<>(used);
        for (int from = 0; from < usedList.size(); from += BATCH)
            gather(called, ask("SELECT ?v ?l WHERE { VALUES ?v { " + refs(usedList.subList(from, Math.min(usedList.size(), from + BATCH))) + " } ?v rdfs:label ?l FILTER(LANG(?l) = 'en') }"));

        TreeSet<int[]> kept = new TreeSet<>(Comparator.<int[]>comparingInt(p -> p[0]).thenComparingInt(p -> p[1]));
        List<String> report = new ArrayList<>();
        Map<String, Integer> why = new TreeMap<>();
        for (var place : places.entrySet()) {
            String item = place.getKey();
            List<String> is = kinds.getOrDefault(item, List.of()), aged = ages.getOrDefault(item, List.of());
            String reason = "kept";
            if (WRONG.contains(item)) reason = "no volcano";
            else if (is.stream().anyMatch(NEVER::contains)) reason = "mud, submarine or other";
            else if (is.stream().anyMatch(k -> ROOTS.contains(called.getOrDefault(k, List.of("")).getFirst().toLowerCase(Locale.ROOT)))) reason = "root";
            else if (!numbered.contains(item) && is.stream().filter(types::contains).allMatch(SMALL::contains)) reason = "small";
            else if (!numbered.contains(item) && !aged.isEmpty() && aged.stream().noneMatch(YOUNG::contains)) reason = "old";
            why.merge(reason, 1, Integer::sum);
            for (String at : MOVED.containsKey(item) ? List.of(MOVED.get(item)) : place.getValue()) {
                String[] p = at.split(",");
                double lat = Double.parseDouble(p[0]), lon = Double.parseDouble(p[1]);
                report.add(item + "\t" + names.getOrDefault(item, List.of("")).getFirst() + "\t" + lat + "\t" + lon + "\t"
                        + String.join(", ", is.stream().map(k -> called.getOrDefault(k, List.of(k)).getFirst()).toList()) + "\t" + reason);
                if (reason.equals("kept")) kept.add(new int[] {(int) Math.round(lat * 1000), Math.floorMod((int) Math.round(lon * 1000) + 180_000, 360_000) - 180_000});
            }
        }
        System.out.println(items.size() + " items, " + places.size() + " with a place on Earth: " + why + "; " + kept.size() + " places written");
        if (kept.size() < 2000) throw new IOException("too few volcanoes: the query service gave a short answer");
        StringBuilder out = new StringBuilder();
        for (int[] p : kept) out.append(String.format(Locale.ROOT, "%.3f\t%.3f\n", p[0] / 1000.0, p[1] / 1000.0));
        Files.writeString(Path.of("src/main/resources/earthplatform/volcanoes.tsv"), out);
        if (args.length > 0) Files.write(Path.of(args[0]), report);
    }

    private static String refs(Collection<String> items) { return "wd:" + String.join(" wd:", items); }

    private static Set<String> first(List<String> rows) {
        Set<String> out = new TreeSet<>();
        for (String row : rows) out.add(row.split(",", 2)[0]);
        return out;
    }

    private static void gather(Map<String, List<String>> into, List<String> rows) {
        for (String row : rows) {
            String[] cells = row.split(",", 2);
            into.computeIfAbsent(cells[0], k -> new ArrayList<>()).add(cells[1].replace("\"", "").trim());
        }
    }

    /** The rows of an answer, without its heading and with items as their bare numbers. */
    private static List<String> ask(String query) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(SERVICE).timeout(Duration.ofSeconds(70)).header("Accept", "text/csv").header("User-Agent", "earth-platform-volcanoes/1.0")
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("query=" + URLEncoder.encode(query, StandardCharsets.UTF_8))).build();
        for (int attempt = 0; ; attempt++) {
            HttpResponse<String> answer = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (answer.statusCode() == 200) {
                List<String> rows = answer.body().replace("http://www.wikidata.org/entity/", "").lines().skip(1).filter(row -> !row.isBlank()).toList();
                Thread.sleep(200);
                return rows;
            }
            if (attempt == 4) throw new IOException("Wikidata answered " + answer.statusCode() + " to " + query.substring(0, Math.min(200, query.length())));
            Thread.sleep(answer.headers().firstValueAsLong("Retry-After").orElse(5) * 1000);
        }
    }
}
