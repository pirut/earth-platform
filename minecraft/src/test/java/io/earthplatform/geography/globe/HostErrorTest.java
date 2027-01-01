package io.earthplatform.geography.globe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.HostBackoff.Trouble;
import io.earthplatform.geography.globe.HostBackoff.Why;
import java.net.ConnectException;
import java.net.URI;
import org.junit.jupiter.api.Test;

/** What is told of a host that is down: one that answers with errors is no silent one, for the network is there. */
class HostErrorTest {
    /** Three files fail one after the other, over more than a second. */
    private static Trouble down(String host, boolean errors) throws Exception {
        URI base = URI.create("http://" + host + ".invalid/");
        try {
            for (int file = 0; file < 3; file++) {
                URI uri = base.resolve(file + ".tif");
                long begun = HostBackoff.clock();
                if (errors) {
                    HostBackoff.began(uri, 502);
                    HostBackoff.failed(uri, "Surface water", "HTTP 502");
                } else HostBackoff.failed(uri, "Surface water", new ConnectException("refused"), begun);
                Thread.sleep(HostBackoff.DOWN_STREAK_MS / 2 + 50);
            }
            assertTrue(HostBackoff.isDown(base));
            return assertThrows(MissingTerrainException.class, () -> HostBackoff.reachable(base.resolve("4.tif"), "Surface water")).trouble();
        } finally {
            HostBackoff.clear(base);
        }
    }

    @Test
    void aHostThatAnswersWithErrorsIsNotSilent() throws Exception {
        Trouble trouble = down("errors", true);
        assertEquals(Why.ERROR, trouble.why());
        assertEquals(502, trouble.status());
    }

    @Test
    void aHostThatDoesNotAnswerIsSilent() throws Exception {
        assertEquals(Why.SILENT, down("silent", false).why());
    }
}
