package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PhotonCompatTest {
    @Test void aMissingAnchorLeavesThePackAlone() {
        assertThrows(IllegalStateException.class, () -> PhotonCompat.replace("#define OTHER\n", "(?m)^#define SHADOW_COLOR$", "", 1));
    }

    @Test void windowsCrlfAnchorsMatchCleanly() {
        String crlfSettings = "#define SHADOW_COLOR\r\n#define CLOUD_SHADOWS\r\n";
        String edited = PhotonCompat.replace(crlfSettings, "(?m)^([ \\t]*)#define (SHADOW_COLOR|CLOUD_SHADOWS)[ \\t]*\\r?$", "$1//#define $2", 2);
        assertTrue(edited.contains("//#define SHADOW_COLOR") && edited.contains("//#define CLOUD_SHADOWS"));
        String crlfInclude = "#include \"/include/global.glsl\"\r\nvoid main() {\r\n}\r\n";
        String replaced = PhotonCompat.replace(crlfInclude, "(#include \"/include/global.glsl\"\\r?\\n)", "REPLACED\n", 1);
        assertTrue(replaced.startsWith("REPLACED\nvoid main() {"));
    }

    /** Photon 1.4 passes harmonics in matrices on every driver; 1.3b only on Intel's (its fallback file). */
    @Test void tellsHarmonicsInMatricesFromArrays() {
        assertTrue(PhotonCompat.harmonicsInMatrices("mat3 sh_coeff_order_2(vec3 direction) {}\nstruct sh3 {\n    mat3 f1;\n};\n"));
        assertFalse(PhotonCompat.harmonicsInMatrices("float[9] sh_coeff_order_2(vec3 direction) {}\nvec3 sh_evaluate(vec3[9] f, vec3 direction) {}\n"));
    }

    /** Iris takes an option only at a value from the pack's own list, on a real pack when EARTH_PHOTON_ZIP names one. */
    @Test void givesCloudOptionsValuesThePackOffers() throws Exception {
        String zip = System.getenv("EARTH_PHOTON_ZIP");
        assumeTrue(zip != null && Files.isRegularFile(Path.of(zip)));
        try (FileSystem pack = FileSystems.newFileSystem(URI.create("jar:" + Path.of(zip).toUri()), Map.of())) {
            String settings = Files.readString(pack.getPath("shaders/settings.glsl"));
            for (int height = 1; height <= 12_000; height += 50) {
                for (var option : PhotonClouds.earth(Map.of(), height).entrySet()) {
                    var line = Pattern.compile("(?m)^\\s*#define " + option.getKey() + " \\S+\\s*//\\s*\\[([^\\]]*)\\]").matcher(settings);
                    assertTrue(line.find(), "no option list for " + option.getKey());
                    assertTrue(List.of(line.group(1).trim().split("\\s+")).contains(option.getValue()),
                            option.getKey() + " " + option.getValue() + " at cloud height " + height);
                }
            }
        }
    }

    /** Runs the edits on a real Photon (v1.3b or v1.4) when EARTH_PHOTON_ZIP names one. */
    @Test void adaptsPhoton(@TempDir Path out) throws Exception {
        String zip = System.getenv("EARTH_PHOTON_ZIP");
        assumeTrue(zip != null && Files.isRegularFile(Path.of(zip)));
        try (FileSystem pack = FileSystems.newFileSystem(URI.create("jar:" + Path.of(zip).toUri()), Map.of())) {
            // The sky light pass alone shares 256 x 9 three-component vectors: more than llvmpipe's 32 KB.
            assertTrue(PhotonCompat.sharedMemory(pack.getPath("shaders")) > 32768);
            Path copy = out.resolve("shaders");
            PhotonCompat.build(pack.getPath("shaders"), copy);
            String settings = Files.readString(copy.resolve("settings.glsl"));
            assertTrue(settings.contains("//#define SHADOW_COLOR") && settings.contains("//#define CLOUD_SHADOWS"));
            String properties = Files.readString(copy.resolve("shaders.properties"));
            assertTrue(properties.contains("program.world0/deferred4_a.enabled = false"));
            assertTrue(properties.contains("program.world0/deferred4.enabled = SH_SKYLIGHT"));
            assertFalse(properties.matches("(?s).*profile\\.ultra[^\\n]*\\s(SHADOW_COLOR|COLORED_LIGHTS)\\s.*"));
            assertEquals(Files.readString(pack.getPath("shaders/world0/deferred4.fsh")), Files.readString(copy.resolve("world0/deferred5.fsh")));
            assertTrue(Files.readString(copy.resolve("world0/deferred4.fsh")).contains("earth_sky_sh.fsh"));
            String sky = Files.readString(copy.resolve("program/earth_sky_sh.fsh"));
            assertTrue(sky.contains("uniform sampler2D colortex4;"));
            assertFalse(sky.contains("image2D") || sky.contains("shared ") || sky.contains("local_size"));
            if (System.getenv("EARTH_PHOTON_OUT") != null) {
                try (var walk = Files.walk(copy)) {
                    for (Path file : walk.filter(Files::isRegularFile).toList()) {
                        Path target = Path.of(System.getenv("EARTH_PHOTON_OUT")).resolve(copy.relativize(file).toString());
                        Files.createDirectories(target.getParent());
                        Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }
}
