package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.junit.jupiter.api.Test;

class FarWaterShaderTest {
    private static final Pattern PATCH_MASK_BLOCK = Pattern.compile("#ifdef EARTH_PATCH_MASK\\R[\\s\\S]*?#endif\\R?");

    /** The game drops a listed uniform the program doesn't have and never sets one left out, so both must name the same ones. */
    @Test void shaderAndItsDefinitionNameTheSameUniforms() throws IOException {
        String json = read("earthplatform_water.json");
        String shaders = stripPatchMask(read("earthplatform_water.vsh")) + stripPatchMask(read("earthplatform_water.fsh"));
        assertEquals(names(Pattern.compile("uniform \\w+ (\\w+);"), shaders), names(Pattern.compile("\"name\": \"(\\w+)\""), json));
    }

    /** From low over the water all that sets far water off from the game's, the haze too, is held down by the rows of pixels there are for it ({@code FarWaterHorizonGlTest} draws it). */
    @Test void fromLowDownTheWholeFarLookIsHeldDown() throws IOException {
        String fsh = read("earthplatform_water.fsh");
        for (String held : new String[] {"float farWater = mix(ramp * ramp * (3.0 - 2.0 * ramp) * hold, 1.0, overBlocks);", "* startMask * lowAir;", "* 0.65 * lowAir);"}) assertTrue(fsh.contains(held), held);
    }

    /** Apart from the curve and the depth bias, it is the game's translucent shader, whose uniforms the game sets. */
    @Test void itTakesTheTranslucentShadersVertexFormat() throws IOException {
        String vertex = read("earthplatform_water.vsh");
        for (String input : new String[] {"in vec3 Position;", "in vec4 Color;", "in vec2 UV0;", "in ivec2 UV2;"}) assertTrue(vertex.contains(input), input);
    }

    /** With zoom cubes off the water shader compiles without patch mask code; with it on the define goes right after #version. */
    @Test void patchMaskCodeIsBehindDefineAndInjectedOnlyWhenEnabled() throws IOException {
        String vsh = read("earthplatform_water.vsh"), fsh = read("earthplatform_water.fsh"), json = read("earthplatform_water.json");
        assertFalse(stripPatchMask(vsh).contains("earthPosition"), "flag-off vsh has no patch output");
        assertFalse(stripPatchMask(fsh).contains("EarthPatch"), "flag-off fsh has no patch uniforms or discard");
        assertFalse(json.contains("EarthPatch"), "json stays identical to main");

        ResourceProvider backing = location -> {
            String name = location.getPath().substring(location.getPath().lastIndexOf('/') + 1);
            String content = name.endsWith(".vsh") ? vsh : name.endsWith(".fsh") ? fsh : json;
            return Optional.of(new Resource(null, () -> new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))));
        };
        ResourceLocation vshLoc = ResourceLocation.withDefaultNamespace("shaders/core/earthplatform_water.vsh");
        ResourceLocation fshLoc = ResourceLocation.withDefaultNamespace("shaders/core/earthplatform_water.fsh");
        ResourceLocation jsonLoc = ResourceLocation.withDefaultNamespace("shaders/core/earthplatform_water.json");

        String offVsh = readProvided(FarWaterShader.provider(backing, false), vshLoc);
        String offFsh = readProvided(FarWaterShader.provider(backing, false), fshLoc);
        assertEquals(vsh, offVsh, "flag off leaves vsh untouched");
        assertEquals(fsh, offFsh, "flag off leaves fsh untouched");

        String onVsh = readProvided(FarWaterShader.provider(backing, true), vshLoc);
        String onFsh = readProvided(FarWaterShader.provider(backing, true), fshLoc);
        String onJson = readProvided(FarWaterShader.provider(backing, true), jsonLoc);
        assertTrue(onVsh.startsWith("#version 150\n" + FarShaders.PATCH_MASK), "define right after #version");
        assertTrue(onFsh.startsWith("#version 150\n" + FarShaders.PATCH_MASK), "define right after #version");
        assertEquals(json, onJson, "json untouched");
    }

    /** Runtime water fragment shader uses scalar EarthDepthLinear instead of 24-bit matrix round-trip. */
    @Test void runtimeHeaderAndFragmentShaderUseScalarLinearDepth() throws IOException {
        String fsh = read("earthplatform_water.fsh");
        assertTrue(FarWaterShader.RUNTIME_FSH_HEADER.contains("uniform vec4 EarthDepthLinear;"));
        assertFalse(FarWaterShader.RUNTIME_FSH_HEADER.contains("EarthGameProjection"));
        assertFalse(FarWaterShader.RUNTIME_FSH_HEADER.contains("EarthFarInverse"));
        assertFalse(FarWaterShader.RUNTIME_FSH_HEADER.contains("EarthGameSteps"));
        assertTrue(fsh.contains("EarthDepthLinear.y"));
        assertTrue(fsh.contains("EarthDepthLinear.w"));
        assertFalse(fsh.contains("EarthGameProjection"));
        assertFalse(fsh.contains("EarthFarInverse"));
        assertFalse(fsh.contains("EarthGameSteps"));
        assertTrue(fsh.indexOf("float nearReach =") < fsh.indexOf("if (EarthPrecise != 0"), "nearReach declared before EarthPrecise block");
    }

    private static String stripPatchMask(String source) { return PATCH_MASK_BLOCK.matcher(source).replaceAll(""); }

    private static String readProvided(ResourceProvider provider, ResourceLocation location) throws IOException {
        try (InputStream in = provider.getResource(location).orElseThrow().open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Set<String> names(Pattern pattern, String text) {
        Set<String> names = new TreeSet<>();
        pattern.matcher(text).results().forEach(match -> names.add(match.group(1)));
        return names;
    }

    private static String read(String file) throws IOException {
        try (InputStream in = FarWaterShaderTest.class.getResourceAsStream("/assets/earthplatform/shaders/core/" + file)) {
            assertNotNull(in, file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
