package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * {@code earth.caveLavaDepth} (#345) is pinned only when it is not vanilla's depth, and a world that never pinned it
 * keeps vanilla's lava. Works on isolated {@link Properties}, so it never touches JVM properties.
 */
class CubicSettingsCaveLavaPinTest {
    @Test
    void absentOrBadPinKeepsVanillaLava() {
        assertEquals(118, SurfaceGenerator.DEFAULT_LAVA_DEPTH, "vanilla's lava top lies 118 blocks under its sea level");
        assertEquals(SurfaceGenerator.DEFAULT_LAVA_DEPTH, CubicSettings.caveLavaDepth(new Properties()), "worlds made before the setting keep their lava");
        Properties bad = new Properties();
        bad.setProperty("earth.caveLavaDepth", "deep");
        assertEquals(SurfaceGenerator.DEFAULT_LAVA_DEPTH, CubicSettings.caveLavaDepth(bad));
    }

    @Test
    void pinWritesNothingForTheDefaultAndClampsOthers() {
        Properties normal = new Properties();
        CubicSettings.pinCaveLavaDepth(normal, SurfaceGenerator.DEFAULT_LAVA_DEPTH);
        assertNull(normal.getProperty("earth.caveLavaDepth"), "a default world writes nothing, so its file is as it was");

        Properties deep = new Properties();
        CubicSettings.pinCaveLavaDepth(deep, 600);
        assertEquals("600", deep.getProperty("earth.caveLavaDepth"));
        assertEquals(600, CubicSettings.caveLavaDepth(deep), "a saved world reopens with the depth it was made with");

        Properties wild = new Properties();
        wild.setProperty("earth.caveLavaDepth", "1000000");
        assertEquals(SurfaceGenerator.MOST_LAVA_DEPTH, CubicSettings.caveLavaDepth(wild));
        wild.setProperty("earth.caveLavaDepth", "-5");
        assertEquals(SurfaceGenerator.LEAST_LAVA_DEPTH, CubicSettings.caveLavaDepth(wild));
    }
}
