package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Properties;
import org.junit.jupiter.api.Test;

/** {@code earth.fields} (#342) is pinned only when it is on, and a world that never pinned it keeps its farmland as it was. */
class CubicSettingsFieldsPinTest {
    @Test void absentPropertyLeavesFieldsOffAndOnlyTrueTurnsThemOn() {
        assertFalse(CubicSettings.fields(new Properties()), "no pin means farmland as every world made before has it");
        Properties off = new Properties();
        off.setProperty("earth.fields", "false");
        assertFalse(CubicSettings.fields(off));
        Properties on = new Properties();
        on.setProperty("earth.fields", "true");
        assertTrue(CubicSettings.fields(on));
    }

    @Test void pinWritesNothingWhenOffAndTrueWhenOn() {
        Properties normal = new Properties();
        CubicSettings.pinFields(normal, false);
        assertNull(normal.getProperty("earth.fields"), "a default world writes nothing, so its file is as it was");
        Properties fields = new Properties();
        CubicSettings.pinFields(fields, true);
        assertEquals("true", fields.getProperty("earth.fields"));
        assertTrue(CubicSettings.fields(fields), "a saved world reopens with the choice it was made with");
    }
}
