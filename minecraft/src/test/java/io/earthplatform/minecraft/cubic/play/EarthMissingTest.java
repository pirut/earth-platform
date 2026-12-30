package io.earthplatform.minecraft.cubic.play;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.GlobeForTests;
import io.earthplatform.geography.globe.GroundWaits;
import io.earthplatform.geography.globe.GroundWaits.Lacking;
import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.HostBackoff.Why;
import io.earthplatform.geography.globe.LocalServers;
import io.netty.buffer.Unpooled;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class EarthMissingTest {
    private static final URI CLIMATE = URI.create("https://climate.test/"), COVER = URI.create("https://cover.test/"), TILES = URI.create("https://tiles.test/");
    private static final UUID ONE = new UUID(0, 1), TWO = new UUID(0, 2);
    private static final String REFUSED = "Climate data is not coming: climate.test refuses it (403). Trying again.",
            HINT = " A firewall may be blocking it, or a newer version of Earth Platform may know a new address.",
            CHAT = "Some land cannot load. " + REFUSED + HINT, BACK = "Climate data is coming again. Missing land fills in now.",
            OFFLINE = "No connection to any of the map servers. Trying again. Check the internet connection. A firewall may also be blocking it.";

    /** Simulated time: seconds pass at once. */
    private final AtomicLong now = new AtomicLong(HostBackoff.clock());
    private GroundWaits world = GlobeForTests.world(now::get);
    private final EarthMissing.Notices notices = new EarthMissing.Notices();
    private final List<EarthMissing.Notices.Line> log = new ArrayList<>();

    @AfterEach void clear() {
        GroundWaits.begin();
        for (URI host : List.of(CLIMATE, COVER, TILES)) GlobeForTests.clear(host);
    }

    private static Lacking lacking(Why why, int status) { return new Lacking("Climate", CLIMATE.getAuthority(), why, status, 0); }

    private MissingTerrainException failure(String what, URI host, Why why, int status) {
        return new MissingTerrainException("missing", new HostBackoff.Trouble(what, host.resolve("a"), why, status, now.get()));
    }

    private void refused() { world.needed("cube", failure("Climate", CLIMATE, Why.REFUSED, 403), () -> true); }

    private void delivers() { GlobeForTests.delivers(CLIMATE.resolve("a")); }

    /** Plays seconds of the game; returns what a player on the Earth is told in them. */
    private List<String> play(int seconds, UUID player) {
        List<String> told = new ArrayList<>();
        for (int i = 0; i < seconds; i++) {
            now.addAndGet(1_000_000_000L);
            log.addAll(notices.sample(world.lacking(), world, now.get()));
            for (Component line : notices.chat(player, now.get())) told.add(line.getString());
        }
        return told;
    }

    @Test void theLineNamesTheDataTheHostAndWhy() {
        assertEquals(REFUSED, EarthMissing.Payload.of(lacking(Why.REFUSED, 403)).line().getString());
        for (int status : new int[]{404, 410}) assertEquals("Climate data is not coming: climate.test no longer has the file (" + status + "). Trying again.",
                EarthMissing.Payload.of(lacking(Why.GONE, status)).line().getString());
        assertEquals("Climate data is not coming: climate.test answers with an error (500). Trying again.",
                EarthMissing.Payload.of(lacking(Why.ERROR, 500)).line().getString());
        assertEquals("Climate data is not coming: climate.test does not answer. Trying again.",
                EarthMissing.Payload.of(lacking(Why.SILENT, 0)).line().getString());
    }

    @Test void everyTextIsInTheLanguageFileWithTheSameEnglish() throws Exception {
        try (var in = getClass().getResourceAsStream("/assets/earthplatform/lang/en_us.json")) {
            var english = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Why why : Why.values()) {
                var payload = EarthMissing.Payload.of(lacking(why, 500));
                for (Component text : List.of(payload.line(), payload.hint())) same(english, text);
            }
            for (String what : List.of("Climate", "Land cover", "Elevation tiles", "Surface water", "Copernicus elevation", "Mapterhorn elevation", "Canopy height", "Cities", "Field shapes"))
                same(english, EarthMissing.data(what));
            for (var one : List.of(lacking(Why.REFUSED, 403), new Lacking("", "", Why.SILENT, 0, 0))) {
                var payload = EarthMissing.Payload.of(one);
                assertTrue(payload.any());
                same(english, payload.line());
                same(english, payload.hint());
                same(english, EarthMissing.Notices.back(payload));
            }
            refused();
            play(29, TWO);
            now.addAndGet(1_000_000_000L);
            notices.sample(world.lacking(), world, now.get());
            same(english, notices.chat(ONE, now.get()).getFirst());
        }
    }

    private static void same(com.google.gson.JsonObject english, Component text) {
        var contents = (TranslatableContents) text.getContents();
        assertTrue(english.has(contents.getKey()), contents.getKey());
        assertEquals(english.get(contents.getKey()).getAsString(), contents.getFallback());
    }

    @Test void aPlayerAndTheLogAreToldOnceAndOnceWhenItIsBack() {
        refused();
        assertEquals(List.of(), play(29, ONE), "in play only after a while");
        assertEquals(List.of(CHAT), play(900, ONE));
        delivers();
        assertEquals(List.of(BACK), play(900, ONE));
        assertEquals(List.of(), play(1, TWO), "who was not told it was missing is not told it is back");
        assertEquals(List.of(new EarthMissing.Notices.Line(false, REFUSED + " Land that needs it waits." + HINT), new EarthMissing.Notices.Line(true, BACK)), log);
    }

    @Test void aShortBlipDoesNotUseUpTheLineOfALongOutage() {
        refused();
        assertEquals(List.of(), play(16, ONE));
        delivers();
        assertEquals(List.of(), play(60, ONE));
        refused();
        assertEquals(List.of(CHAT), play(120, ONE));
        assertEquals(1, log.size());
        // The next one soon after is told once ten minutes have passed since, if it still goes on.
        delivers();
        assertEquals(List.of(BACK), play(30, ONE));
        refused();
        assertEquals(List.of(), play(400, ONE));
        assertEquals(List.of(CHAT), play(200, ONE));
    }

    @Test void aHostThatLacksAgainAtOnceIsNotCalledBack() {
        refused();
        assertEquals(List.of(CHAT), play(40, ONE));
        for (int i = 0; i < 5; i++) {
            delivers();
            assertEquals(List.of(), play(5, ONE));
            refused();
            assertEquals(List.of(), play(5, ONE));
        }
    }

    @Test void aNeedThatEndedWithoutTheFileIsToldToNobodyWhoJoinsLaterNorCalledBack() {
        refused();
        assertEquals(List.of(CHAT), play(60, ONE));
        world.done("cube");
        assertEquals(List.of(), play(60, ONE));
        assertEquals(List.of(), play(60, TWO));
        delivers();
        assertEquals(List.of(), play(60, ONE));
        assertEquals(List.of(), play(60, TWO));
        assertEquals(1, log.size());
    }

    @Test void aPlayerWhoJoinsWhileItLacksIsTold() {
        refused();
        play(60, ONE);
        assertEquals(List.of(CHAT), play(1, TWO));
    }

    @Test void aStuckWorldSaysNothingInTheNextOne() {
        refused();
        play(60, ONE);
        var left = world;
        world = GlobeForTests.world(now::get);
        var next = new EarthMissing.Notices();
        left.needed("late", failure("Climate", CLIMATE, Why.REFUSED, 403), () -> true);
        for (int i = 0; i < 60; i++) {
            now.addAndGet(1_000_000_000L);
            assertEquals(List.of(), next.sample(world.lacking(), world, now.get()));
            assertEquals(List.of(), next.chat(ONE, now.get()));
        }
    }

    // Whether there is a network -----------------------------------------------------------------------

    private void silent() {
        world.needed(1, failure("Elevation tiles", TILES, Why.SILENT, 0), () -> true);
        world.needed(2, failure("Climate", CLIMATE, Why.SILENT, 0), () -> true);
        world.needed(3, failure("Land cover", COVER, Why.SILENT, 0), () -> true);
    }

    /** Plays seconds with a pause for the checks, which run in real time. */
    private List<String> play(EarthStatus status, int seconds) throws Exception {
        List<String> screen = new ArrayList<>();
        for (int i = 0; i < seconds; i++) {
            now.addAndGet(1_000_000_000L);
            status.missing(world, false, now.get());
            String line = status.missing().any() ? status.missing().line().getString() : "";
            if (screen.isEmpty() || !screen.getLast().equals(line)) screen.add(line);
            Thread.sleep(15);
        }
        return screen;
    }

    private static List<String> texts(List<Component> lines) { return lines.stream().map(Component::getString).toList(); }

    private static URI nobody() throws Exception {
        try (var free = new java.net.ServerSocket(0)) { return URI.create("http://127.0.0.1:" + free.getLocalPort() + "/"); }
    }

    @Test void threeSilentHostsAreOneMessageWithoutAName() throws Exception {
        // One of the servers comes back later: until then it drops what it is asked.
        var answers = new java.util.concurrent.atomic.AtomicBoolean();
        HttpServer line = LocalServers.create();
        line.createContext("/", exchange -> { if (answers.get()) exchange.sendResponseHeaders(200, -1); exchange.close(); });
        line.start();
        try {
        var status = new EarthStatus(List.of(nobody(), nobody(), URI.create("http://127.0.0.1:" + line.getAddress().getPort() + "/")));
        now.addAndGet(60_000_000_000L);
        world = GlobeForTests.world(now::get);
        silent();
        assertEquals(List.of("", "No connection to any of the map servers. Trying again."), play(status, 40));
        assertEquals(List.of("Some land cannot load. " + OFFLINE), texts(status.chat(ONE, now.get())));
        assertEquals(List.of(), texts(status.chat(ONE, now.get())));
        // Back: the hosts that did not answer meanwhile are not blamed one by one at once, and when a file came it is said.
        answers.set(true);
        assertEquals(List.of("No connection to any of the map servers. Trying again.", ""), play(status, 30));
        assertEquals(List.of(), texts(status.chat(ONE, now.get())));
        delivers();
        play(status, 12);
        assertEquals(List.of("The connection is back. Missing land fills in now."), texts(status.chat(ONE, now.get())));
        } finally { line.stop(0); }
    }

    @Test void aHostHeardJustBeforeAFailedCheckMeansThereIsANetwork() throws Exception {
        // The clocks of the test and of the hosts are one here, so that "just before" is that.
        now.set(HostBackoff.clock());
        world = GlobeForTests.world(now::get);
        GlobeForTests.heard(COVER);
        now.addAndGet(1_000_000_000L);
        silent();
        var status = new EarthStatus(List.of(nobody()));
        status.missing(world, true, now.get());
        for (int i = 0; i < 40; i++) {
            Thread.sleep(25);
            status.missing(world, false, now.get());
            assertFalse(status.missing().any());
            assertFalse(status.unreachable());
        }
        assertEquals(List.of("", "No connection to any of the map servers. Trying again."), play(status, 60), "once nothing was heard for a while");
    }

    private static final String SILENT = "Elevation data is not coming: tiles.test does not answer. Trying again.";

    /** Plays seconds with a host that ground waits for in vain: what the chat says in them. {@code each} is what it does do every second. */
    private List<String> silentFor(EarthStatus status, int seconds, Runnable each) {
        List<String> told = new ArrayList<>();
        for (int i = 0; i < seconds; i++) {
            now.addAndGet(1_000_000_000L);
            each.run();
            status.missing(world, false, now.get());
            told.addAll(texts(status.chat(ONE, now.get())));
        }
        return told;
    }

    /** A world of ten minutes ago, so that the line counts as heard in all of it. */
    private EarthStatus silentTilesTenMinutesAgo() {
        now.addAndGet(-600_000_000_000L);
        world = GlobeForTests.world(now::get);
        world.needed(1, failure("Elevation tiles", TILES, Why.SILENT, 0), () -> true);
        GlobeForTests.heard(COVER);
        return new EarthStatus(List.of());
    }

    @Test void aHostThatAnswersOnlyChecksIsNamed() {
        var status = silentTilesTenMinutesAgo();
        assertEquals(List.of(), silentFor(status, 29, () -> GlobeForTests.answered(TILES)));
        var told = silentFor(status, 5, () -> GlobeForTests.answered(TILES));
        assertEquals(1, told.size());
        assertTrue(told.getFirst().startsWith("Some land cannot load. " + SILENT), told.getFirst());
    }

    @Test void aSlowHostWhoseFilesAreStillAcceptedIsNotNamed() {
        var status = silentTilesTenMinutesAgo();
        assertEquals(List.of(), silentFor(status, 200, () -> { if (now.get() / 1_000_000_000L % 10 == 0) GlobeForTests.delivers(TILES.resolve("b")); }));
        assertEquals(1, silentFor(status, 40, () -> {}).size(), "once no more come");
    }

    @Test void aTimeoutDoesNotHideAnOpenRefusal() {
        now.addAndGet(-900_000_000_000L);
        world = GlobeForTests.world(now::get);
        refused();
        now.addAndGet(600_000_000_000L);
        world.needed("other", new MissingTerrainException("missing", new HostBackoff.Trouble("Climate", CLIMATE.resolve("c"), Why.SILENT, 0, now.get())), () -> true);
        GlobeForTests.delivers(CLIMATE.resolve("b"));
        GlobeForTests.heard(COVER);
        var told = world.lacking().getFirst();
        assertEquals(Why.REFUSED, told.why());
        assertEquals(600, told.seconds(now.get()));
        var status = new EarthStatus(List.of());
        status.missing(world, false, now.get());
        assertEquals(REFUSED, status.missing().line().getString());
        // Once only silence is left, that is what is said, since the last file.
        world.done("cube");
        assertEquals(Why.SILENT, world.lacking().getFirst().why());
        status.missing(world, false, now.get());
        assertFalse(status.missing().any());
    }

    @Test void aSilentElevationHostWhileOthersAnswerIsNamedAlone() throws Exception {
        HttpServer other = LocalServers.create();
        other.createContext("/", exchange -> { exchange.sendResponseHeaders(403, -1); exchange.close(); });
        other.start();
        try {
            var status = new EarthStatus(List.of(nobody(), URI.create("http://127.0.0.1:" + other.getAddress().getPort() + "/")));
            now.addAndGet(60_000_000_000L);
            world = GlobeForTests.world(now::get);
            world.needed(1, failure("Elevation tiles", TILES, Why.SILENT, 0), () -> true);
            assertEquals(List.of("", "Elevation data is not coming: tiles.test does not answer. Trying again."), play(status, 120));
            assertFalse(status.unreachable());
        } finally { other.stop(0); }
    }

    @Test void theArrivalScreenNamesAHostAfterFifteenSeconds() {
        var status = new EarthStatus(List.of());
        assertFalse(status.missing().any());
        refused();
        now.addAndGet(14_000_000_000L);
        status.missing(world, false, now.get());
        assertFalse(status.missing().any());
        now.addAndGet(1_000_000_000L);
        status.missing(world, false, now.get());
        assertEquals(REFUSED, status.missing().line().getString());
        delivers();
        status.missing(world, false, now.get());
        assertFalse(status.missing().any());
    }

    @Test void thePayloadComesThroughTheNetworkAsItWas() {
        for (var payload : List.of(EarthMissing.Payload.NONE, EarthMissing.Payload.of(lacking(Why.ERROR, 502)), EarthMissing.Payload.of(new Lacking("", "", Why.SILENT, 0, 0)))) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            EarthMissing.Payload.CODEC.encode(buffer, payload);
            assertEquals(payload, EarthMissing.Payload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        }
    }
}
