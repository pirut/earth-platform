package io.earthplatform.minecraft;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Mixin reserves each config's package, so no config may claim one that holds ordinary classes. */
class MixinConfigTest {
    private static final Set<String> CONFIGS = Set.of("earthplatform.cubic.mixins.json", "earthplatform.forge.mixins.json", "earthplatform.axiom.mixins.json",
            "earthplatform.create.mixins.json");

    /** Forge 1.20.1 reads the configs from the jar manifest, which build.gradle fills from one list. */
    @Test void manifestRegistersEachConfigOnce() throws Exception {
        String project = System.getProperty("earthplatform.test.projectDirectory");
        assertNotNull(project, "Explicit test project directory is required");
        String build = Files.readString(Path.of(project, "build.gradle"));
        var list = Pattern.compile("(?m)^def mixinConfigs = \\[([^\\]]+)\\]\\s*$").matcher(build);
        assertTrue(list.find(), "build.gradle lists the mixin configs once");
        var matcher = Pattern.compile("'([^']+)'").matcher(list.group(1));
        var values = new ArrayList<String>();
        while (matcher.find()) values.add(matcher.group(1));
        assertFalse(Files.readString(Path.of(project, "src/main/templates/META-INF/mods.toml")).contains("[[mixins]]"),
                "Forge 1.20.1 ignores [[mixins]] in mods.toml");
        assertEquals(CONFIGS.size(), values.size());
        assertEquals(CONFIGS, Set.copyOf(values));
    }

    @Test void noConfigReservesApplicationPackages() throws Exception {
        var applicationClasses = List.of("io.earthplatform.minecraft.cubic.compat.CubicCompat",
                "io.earthplatform.minecraft.cubic.compat.axiom.AxiomCubes",
                "io.earthplatform.minecraft.cubic.compat.axiom.AxiomMixins",
                "io.earthplatform.minecraft.cubic.compat.create.CreateHeights",
                "io.earthplatform.minecraft.cubic.compat.create.CreateHeightMixins",
                "io.earthplatform.minecraft.EarthPlatformMod",
                "io.earthplatform.minecraft.forge.EarthPlatformForge");
        for (String name : CONFIGS) {
            try (var input = getClass().getClassLoader().getResourceAsStream(name)) {
                assertNotNull(input, name);
                String prefix = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8))
                        .getAsJsonObject().get("package").getAsString() + ".";
                for (String application : applicationClasses)
                    assertFalse(application.startsWith(prefix), name + " reserves application class " + application);
            }
        }
    }
}
