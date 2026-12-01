package io.earthplatform.minecraft.cubic.play;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.play.BuildCheck.Build;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

/** The build check: only the very same build joins, and each refusal says both builds and what to do. */
class BuildCheckTest {
    private static final String INSTALL = "\n\nInstall the same Earth Platform build as the server to join.";

    @Test void onlyTheVerySameBuildJoins() {
        assertTrue(BuildCheck.matches("0.1.0-beta.88", "0.1.0-beta.88"));
        assertFalse(BuildCheck.matches("0.1.0-beta.88", "0.1.0-beta.87"), "an older client joined");
        assertFalse(BuildCheck.matches("0.1.0-beta.88", "0.1.0-beta.89"), "a newer client joined");
        assertFalse(BuildCheck.matches("0.1.0-beta.88", "0.1.0-BETA.88"));
        assertFalse(BuildCheck.matches("0.1.0-beta.88", ""));
        assertFalse(BuildCheck.matches("0.1.0-beta.88", null));
    }

    @Test void aRefusalNamesBothBuilds() {
        assertEquals("This server runs Earth Platform 0.1.0-beta.88, and you have Earth Platform 0.1.0-beta.87." + INSTALL,
                BuildCheck.refuse("Steve", "0.1.0-beta.88", "0.1.0-beta.87").getString());
        assertEquals("This server runs Earth Platform 0.1.0-beta.88, and you have an Earth Platform build older than 68." + INSTALL,
                BuildCheck.refuse("Steve", "0.1.0-beta.88", null).getString());
        assertEquals("This server runs Earth Platform 0.1.0-beta.88, and you have an older Earth Platform build or none." + INSTALL,
                BuildCheck.refuseAbsent("Steve", "0.1.0-beta.88").getString());
    }

    @Test void aClientLeavesOnlyAnEarthServerThatNeverSentItsBuild() {
        Object connection = new Object(), earlier = new Object();

        BuildCheck.heard(connection);
        assertNull(BuildCheck.tooOld(connection, true, "0.1.0-beta.88"), "left a server that sent its build");

        Component tooOld = BuildCheck.tooOld(connection, true, "0.1.0-beta.88");
        assertNotNull(tooOld, "what was heard on one join counted for the next");
        assertEquals("This server runs an older Earth Platform build than yours (0.1.0-beta.88)." + INSTALL, tooOld.getString());

        BuildCheck.heard(earlier);
        assertNotNull(BuildCheck.tooOld(connection, true, "0.1.0-beta.88"), "a build heard on another connection counted");

        BuildCheck.heard(null);
        assertNull(BuildCheck.tooOld(connection, false, "0.1.0-beta.88"), "left a server without Earth Platform");
    }

    /** NeoForge and Fabric register this codec as it is, so these bytes are what both put on the wire. */
    @Test void theBuildTravelsAsOneString() {
        assertEquals("earthplatform:build", Build.TYPE.id().toString());
        assertEquals("earthplatform:build_check", BuildCheck.TASK.id());

        ByteBuf buf = Unpooled.buffer();
        Build.CODEC.encode(buf, new Build("0.1.0-beta.88"));
        byte[] text = "0.1.0-beta.88".getBytes(StandardCharsets.UTF_8);
        byte[] expected = new byte[text.length + 1];
        expected[0] = (byte) text.length;
        System.arraycopy(text, 0, expected, 1, text.length);
        byte[] sent = new byte[buf.readableBytes()];
        buf.getBytes(0, sent);
        assertArrayEquals(expected, sent);
        assertEquals(new Build("0.1.0-beta.88"), Build.CODEC.decode(buf));
    }
}
