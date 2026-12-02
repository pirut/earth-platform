package io.earthplatform.minecraft.cubic.play;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class EarthCreditsTest {
    private static EarthCredits bundled() throws Exception {
        try (InputStream in = EarthCreditsTest.class.getResourceAsStream("/assets/earthplatform/" + EarthCredits.PATH)) {
            assertNotNull(in, "credits.json is bundled");
            return EarthCredits.read(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test void theBundledCreditsNameTheDataAndThePeople() throws Exception {
        EarthCredits credits = bundled();
        assertTrue(credits.data().stream().anyMatch(s -> s.name().contains("WorldCover")), "ESA WorldCover is thanked");
        assertTrue(credits.data().stream().anyMatch(s -> s.name().contains("CHELSA")), "CHELSA is thanked");
        assertTrue(credits.software().stream().anyMatch(s -> s.name().contains("Voxy")), "Voxy and Distant Horizons are thanked");
        assertFalse(credits.issueReporters().isEmpty());
        assertFalse(credits.contributors().isEmpty());
        assertTrue(credits.data().stream().noneMatch(s -> s.thanks().isBlank() || s.thanks().contains("](")), "thank-you lines are plain text");
    }

    @Test void botsAndTheAuthorAreNotListedAsCommunity() throws Exception {
        EarthCredits credits = bundled();
        for (String name : credits.issueReporters()) assertFalse(name.endsWith("[bot]") || name.equalsIgnoreCase("pirut"), name);
        for (String name : credits.contributors()) assertFalse(name.endsWith("[bot]") || name.equalsIgnoreCase("pirut"), name);
    }

    @Test void missingOrOddFieldsReadAsEmpty() {
        EarthCredits credits = EarthCredits.read(new StringReader("{\"data\":[{\"name\":\"X\"},{\"thanks\":\"no name\"}],\"issueReporters\":[\"a\",\"\",3]}"));
        assertEquals(1, credits.data().size());
        assertEquals("", credits.data().get(0).thanks());
        assertEquals(2, credits.issueReporters().size());
        assertTrue(credits.contributors().isEmpty());
    }
}
