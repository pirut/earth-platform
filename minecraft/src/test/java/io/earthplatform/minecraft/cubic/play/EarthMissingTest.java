package io.earthplatform.minecraft.cubic.play;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import io.earthplatform.geography.globe.HostBackoff;
import io.earthplatform.geography.globe.HostBackoff.Lacking;
import io.earthplatform.geography.globe.HostBackoff.Why;
import io.earthplatform.geography.globe.GlobeForTests;
import io.netty.buffer.Unpooled;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class EarthMissingTest {
    private static final URI HOST = URI.create("https://climate.test/");
    private static final UUID ONE = new UUID(0, 1), TWO = new UUID(0, 2);

    @AfterEach void clear() { GlobeForTests.clear(HOST); }

    private static Lacking lacking(Why why, int status, long seconds) { return new Lacking("Climate", HOST.getAuthority(), why, status, seconds); }

    private static List<String> texts(List<Component> lines) { return lines.stream().map(Component::getString).toList(); }

    @Test void theLineNamesTheDataTheHostAndWhy() {
        assertEquals("Climate data is not coming: climate.test refuses it (403). Trying again.",
                EarthMissing.Payload.of(lacking(Why.REFUSED, 403, 15), true).line().getString());
        assertEquals("Climate data is not coming: climate.test answers with an error (500). Trying again.",
                EarthMissing.Payload.of(lacking(Why.ERROR, 500, 15), true).line().getString());
        assertEquals("Climate data is not coming: climate.test does not answer. Trying again.",
                EarthMissing.Payload.of(lacking(Why.SILENT, 0, 15), true).line().getString());
        assertEquals("Climate data is not coming: no connection to climate.test or any other data server. Trying again.",
                EarthMissing.Payload.of(lacking(Why.SILENT, 0, 15), false).line().getString());
        assertEquals("A firewall may be blocking it, or a newer version of Earth Platform may know a new address.",
                EarthMissing.Payload.of(lacking(Why.REFUSED, 403, 15), true).hint().getString());
    }

    @Test void everyTextIsInTheLanguageFileWithTheSameEnglish() throws Exception {
        try (var in = getClass().getResourceAsStream("/assets/earthplatform/lang/en_us.json")) {
            var english = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Why why : Why.values()) for (boolean network : new boolean[]{true, false}) {
                var payload = EarthMissing.Payload.of(lacking(why, 500, 60), network);
                for (Component text : List.of(payload.line(), payload.hint())) same(english, text);
            }
            for (String what : List.of("Climate", "Land cover", "Elevation tiles", "Surface water", "Copernicus elevation", "Mapterhorn elevation", "Canopy height", "Cities", "Field shapes"))
                same(english, EarthMissing.data(what));
            var notices = new EarthMissing.Notices();
            notices.sample(List.of(lacking(Why.REFUSED, 403, 60)), one -> true, HostBackoff.clock());
            same(english, notices.chat(ONE).getFirst());
            GlobeForTests.delivers(HOST);
            notices.sample(List.of(), one -> true, HostBackoff.clock());
            same(english, notices.chat(ONE).getFirst());
        }
    }

    private static void same(com.google.gson.JsonObject english, Component text) {
        var contents = (TranslatableContents) text.getContents();
        assertTrue(english.has(contents.getKey()), contents.getKey());
        assertEquals(english.get(contents.getKey()).getAsString(), contents.getFallback());
    }

    @Test void aPlayerIsToldOnceForAHostAndOnceWhenItIsBack() {
        var notices = new EarthMissing.Notices();
        notices.sample(List.of(lacking(Why.REFUSED, 403, 15)), one -> true, HostBackoff.clock());
        assertEquals(List.of(), notices.chat(ONE), "in play only after a while");
        for (int i = 30; i < 90; i++) notices.sample(List.of(lacking(Why.REFUSED, 403, i)), one -> true, HostBackoff.clock());
        assertEquals(List.of("Some land cannot load. Climate data is not coming: climate.test refuses it (403). Trying again. "
                + "A firewall may be blocking it, or a newer version of Earth Platform may know a new address."), texts(notices.chat(ONE)));
        assertEquals(List.of(), notices.chat(ONE));

        // No longer asked for, but nothing came from the host either: it is not back.
        notices.sample(List.of(), one -> true, HostBackoff.clock());
        assertEquals(List.of(), notices.chat(ONE));

        GlobeForTests.delivers(HOST);
        notices.sample(List.of(), one -> true, HostBackoff.clock());
        assertEquals(List.of("Climate data is coming again. Missing land fills in now."), texts(notices.chat(ONE)));
        assertEquals(List.of(), notices.chat(ONE));
        assertEquals(List.of(), notices.chat(TWO), "who was not told it was missing is not told it is back");

        notices.sample(List.of(lacking(Why.REFUSED, 403, 60)), one -> true, HostBackoff.clock());
        assertEquals(List.of(), notices.chat(ONE), "at most once in a session");
    }

    @Test void aDedicatedServerWithNobodyOnItLogsItOnceInEnglish() {
        var notices = new EarthMissing.Notices();
        var first = notices.sample(List.of(lacking(Why.REFUSED, 403, 15)), one -> true, HostBackoff.clock());
        assertEquals(List.of(new EarthMissing.Notices.Line(false, "Climate data is not coming: climate.test refuses it (403). Trying again. "
                + "Land that needs it waits. A firewall may be blocking it, or a newer version of Earth Platform may know a new address.")), first);
        for (int i = 16; i < 90; i++) assertEquals(List.of(), notices.sample(List.of(lacking(Why.REFUSED, 403, i)), one -> true, HostBackoff.clock()));
        GlobeForTests.delivers(HOST);
        assertEquals(List.of(new EarthMissing.Notices.Line(true, "Climate data is coming again. Missing land fills in now.")),
                notices.sample(List.of(), one -> true, HostBackoff.clock()));
        assertEquals(List.of(), notices.sample(List.of(), one -> true, HostBackoff.clock()));
    }

    @Test void theStatusHasNothingToSayWhileNothingIsMissing() {
        var status = new EarthStatus();
        assertFalse(status.missing().any());
        status.missing(List.of(lacking(Why.REFUSED, 403, 15)));
        assertEquals(EarthMissing.Payload.of(lacking(Why.REFUSED, 403, 15), true), status.missing());
        status.missing(List.of());
        assertFalse(status.missing().any());
    }

    @Test void thePayloadComesThroughTheNetworkAsItWas() {
        for (var payload : Set.of(EarthMissing.Payload.NONE, EarthMissing.Payload.of(lacking(Why.ERROR, 502, 15), false))) {
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            EarthMissing.Payload.CODEC.encode(buffer, payload);
            assertEquals(payload, EarthMissing.Payload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        }
    }
}
