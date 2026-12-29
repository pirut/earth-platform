package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.opengl.GL11C.GL_NONE;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT1;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT2;

import com.google.common.collect.ImmutableSet;
import com.google.gson.JsonParser;
import io.earthplatform.minecraft.cubic.compat.OptionalMixins;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class FarVoxyCompatibilityTest {
    private static final String HEADER = "#version 330 core\n#define EARTH_INDEXED\n";
    // The one-output Photon shape, the two-output Complementary shape shared by both variants,
    // and MakeUp's two-output shape with the legacy built-in and implicit lightmap.
    private static final String PHOTON = """
            layout(location = 0) out vec4 color;
            void voxy_emitFragment(VoxyFragmentParameters p) {
                color = p.sampledColour;
            }
            """;
    private static final String COMPLEMENTARY = """
            layout(location = 0) out vec4 color;
            layout(location = 1) out vec4 material;
            void voxy_emitFragment(VoxyFragmentParameters p) {
                color = p.sampledColour;
                material = vec4(p.lightMap, 0.0, 1.0);
            }
            """;
    // Bliss's shape: the unsigned customId compared with a const int, which GLSL before 4.00 only takes with an extension.
    private static final String BLISS = """
            layout(location = 0) out vec4 color;
            const int GLOWING = 10001;
            void voxy_emitFragment(VoxyFragmentParameters parameters) {
                color = parameters.sampledColour;
                if (parameters.customId == GLOWING) color.rgb = vec3(1.0);
            }
            """;
    private static final String OLD_HEADER = """
            #version 150 core
            #extension GL_ARB_shader_bit_encoding : enable
            #extension GL_ARB_explicit_attrib_location : enable
            #define EARTH_INDEXED
            """;
    private static final String MAKEUP = """
            layout(location = 0) out vec4 color;
            layout(location = 1) out vec4 material;
            void voxy_emitFragment(VoxyFragmentParameters p) {
                color = texture2D(lightmap, p.lightMap);
                material = p.sampledColour;
            }
            """;

    @Test void suppliesTheGameLightmapAndUsesCoreTextureCalls() {
        for (String source : List.of(FarShaders.packFragment(HEADER, MAKEUP, true),
                FarShaders.packNearFragment(HEADER, MAKEUP, FarGpu.NO_FADE),
                FarShaders.packShadeFragment(HEADER, MAKEUP, FarGpu.NO_FADE))) {
            assertTrue(source.contains("uniform sampler2D earth_Lightmap;"));
            assertTrue(source.contains("#define lightmap earth_Lightmap"));
            assertTrue(source.contains("color = texture(lightmap, p.lightMap);"));
            assertFalse(source.contains("texture2D("));
        }
        String withPackSampler = FarShaders.packFragment(HEADER, "uniform sampler2D lightmap;\n" + MAKEUP, true);
        assertTrue(withPackSampler.contains("uniform sampler2D lightmap;"));
        assertFalse(withPackSampler.contains("#define lightmap"));
        assertFalse(FarShaders.packFragment(HEADER, PHOTON, true).contains("#define lightmap"));
    }

    @Test void preservesThePacksLightmapAndTextureFunction() {
        String varying = "in vec2 lightmap;\n" + MAKEUP.replace("texture2D(lightmap, p.lightMap)", "vec4(lightmap, 0.0, 1.0)");
        assertFalse(FarShaders.packFragment(HEADER, varying, true).contains("uniform sampler2D earth_Lightmap;"));

        String alias = "#define lightmap earth_PackSampler\nuniform sampler2D earth_PackSampler;\n" + MAKEUP;
        assertFalse(FarShaders.packFragment(HEADER, alias, true).contains("uniform sampler2D earth_Lightmap;"));

        String custom = "vec4 texture2D(vec2 uv) { return vec4(uv, 0.0, 1.0); }\n"
                + MAKEUP.replace("texture2D(lightmap, p.lightMap)", "texture2D(p.lightMap)");
        String generated = FarShaders.packFragment(HEADER, custom, true);
        assertTrue(generated.contains("vec4 texture2D(vec2 uv)"));
        assertTrue(generated.contains("color = texture2D(p.lightMap);"));
        assertFalse(generated.contains("uniform sampler2D earth_Lightmap;"));
    }

    @Test void routesOpaqueOutputsAroundFaceDepthInEachPass() {
        var photon = FarShaders.voxyDrawBuffers("{\"opaqueDrawBuffers\": [1], \"translucentDrawBuffers\": [13,16]}");
        var complementary = FarShaders.voxyDrawBuffers("{\"opaqueDrawBuffers\": [0, /* material */ 6]}");
        var makeup = FarShaders.voxyDrawBuffers("{\"opaqueDrawBuffers\": [1, 4]}");
        assertEquals(List.of(1), photon);
        assertEquals(List.of(0, 6), complementary);
        assertEquals(List.of(1, 4), makeup);
        assertEquals(List.of(), FarShaders.voxyDrawBuffers("{\"opaqueDrawBuffers\": [0, 0]}"));
        assertEquals(List.of(), FarShaders.voxyDrawBuffers("{\"opaqueDrawBuffers\": [0, -1]}"));
        assertEquals(List.of(), FarShaders.voxyDrawBuffers(null));

        int photonFace = FarShaders.faceDepthLocation(PHOTON);
        assertArrayEquals(new int[] { GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1 },
                FarLod.drawBuffers(photon.size(), photonFace, 8, true, true));
        int outputs = complementary.size();
        int face = FarShaders.faceDepthLocation(COMPLEMENTARY);
        assertArrayEquals(new int[] { GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT2, GL_COLOR_ATTACHMENT1 },
                FarLod.drawBuffers(outputs, face, 8, true, true));
        assertArrayEquals(new int[] { GL_NONE, GL_NONE, GL_COLOR_ATTACHMENT1 },
                FarLod.drawBuffers(outputs, face, 8, false, true));
        assertArrayEquals(new int[] { GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT2, GL_NONE },
                FarLod.drawBuffers(outputs, face, 8, true, false));
        assertArrayEquals(new int[] { GL_COLOR_ATTACHMENT0, GL_NONE, GL_COLOR_ATTACHMENT1 },
                FarLod.drawBuffers(1, face, 8, true, true));
    }

    /** Set EARTH_GLSLANG to the standalone validator's path to compile without an OpenGL context. */
    @Test
    @EnabledIfEnvironmentVariable(named = "EARTH_GLSLANG", matches = ".+")
    void linksAllVoxyFixtureLayouts(@TempDir Path dir) throws Exception {
        String glslang = System.getenv("EARTH_GLSLANG");
        Path vertex = dir.resolve("far.vert");
        Path fragment = dir.resolve("far.frag");
        Path output = dir.resolve("glslang.log");
        for (String header : List.of(HEADER, OLD_HEADER)) {
            Files.writeString(vertex, FarShaders.packVertex(header, null));
            for (String fixture : List.of(PHOTON, COMPLEMENTARY, MAKEUP, BLISS)) {
                for (String source : List.of(FarShaders.packFragment(header, fixture, true),
                        FarShaders.packNearFragment(header, fixture, FarGpu.NO_FADE),
                        FarShaders.packPrepassFragment(header, fixture, FarGpu.NO_FADE),
                        FarShaders.packShadeFragment(header, fixture, FarGpu.NO_FADE))) {
                    Files.writeString(fragment, source);
                    Process validator = new ProcessBuilder(glslang, "-l", vertex.toString(), fragment.toString())
                            .redirectErrorStream(true).redirectOutput(output.toFile()).start();
                    if (!validator.waitFor(15, TimeUnit.SECONDS)) {
                        validator.destroyForcibly();
                        throw new AssertionError("glslang did not finish");
                    }
                    assertEquals(0, validator.exitValue(),
                            "glslang failed for " + header.lines().findFirst().orElse("") + " and fixture:\n" + fixture + "\n" + Files.readString(output));
                }
            }
        }
    }

    @Test void allowsUnsignedComparisonsBeforeGlsl400() {
        String line = "#extension GL_ARB_gpu_shader5 : enable\n";
        for (String version : List.of("150", "330", "400", "410", "460")) {
            String header = "#version " + version + " core\n#define EARTH_INDEXED\n";
            for (String source : List.of(FarShaders.packFragment(header, PHOTON, true),
                    FarShaders.packNearFragment(header, PHOTON, FarGpu.NO_FADE),
                    FarShaders.packShadeFragment(header, PHOTON, FarGpu.NO_FADE))) {
                assertEquals(Integer.parseInt(version) < 400, source.contains(line), source);
            }
        }
    }

    @Test void expandsIrisRenderTargetsForVoxyPacks() {
        Set<Integer> iris18 = IntStream.range(0, 16).boxed().collect(ImmutableSet.toImmutableSet());
        Set<Integer> expanded = FarLod.expandRenderTargets(iris18);
        assertEquals(32, expanded.size());
        for (int i = 0; i < 32; i++) assertTrue(expanded.contains(i), "Missing colortex" + i);
        // Complementary r5.10 writes colortex18 and colortex19 in deferred1 when VOXY is defined.
        assertTrue(expanded.contains(18) && expanded.contains(19));

        Set<Integer> iris110 = IntStream.range(0, 32).boxed().collect(ImmutableSet.toImmutableSet());
        assertSame(iris110, FarLod.expandRenderTargets(iris110));
        Set<Integer> larger = IntStream.range(0, 40).boxed().collect(ImmutableSet.toImmutableSet());
        assertSame(larger, FarLod.expandRenderTargets(larger));
        assertNull(FarLod.expandRenderTargets(null));
    }

    @Test void registersRenderTargetsMixinAsOptionalClientMixin() throws Exception {
        try (var input = getClass().getClassLoader().getResourceAsStream("earthplatform.cubic.mixins.json")) {
            assertNotNull(input);
            var root = JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> common = new HashSet<>();
            root.getAsJsonArray("mixins").forEach(e -> common.add(e.getAsString()));
            Set<String> client = new HashSet<>();
            root.getAsJsonArray("client").forEach(e -> client.add(e.getAsString()));
            assertTrue(client.contains("CubicIrisRenderTargetsMixin"));
            assertFalse(common.contains("CubicIrisRenderTargetsMixin"));
        }
        OptionalMixins plugin = new OptionalMixins();
        assertFalse(plugin.shouldApplyMixin(
                "net.irisshaders.iris.shaderpack.properties.PackRenderTargetDirectives",
                "io.earthplatform.minecraft.cubic.mixin.CubicIrisRenderTargetsMixin"));
    }

    @Test void irisJarMatchesRenderTargetsMixinTarget() throws Exception {
        String jar = System.getenv("EARTH_INSTALLED_IRIS_JAR");
        assumeTrue(jar != null && Files.isRegularFile(Path.of(jar)));
        try (ZipFile zip = new ZipFile(jar)) {
            ZipEntry entry = zip.getEntry("net/irisshaders/iris/shaderpack/properties/PackRenderTargetDirectives.class");
            assertNotNull(entry, "PackRenderTargetDirectives missing from Iris jar");
            boolean[] found = new boolean[2]; // [0] = field, [1] = <clinit>
            try (var in = zip.getInputStream(entry)) {
                new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                        if ("BASELINE_SUPPORTED_RENDER_TARGETS".equals(name)
                                && "Ljava/util/Set;".equals(descriptor)
                                && (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL))
                                        == (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) {
                            found[0] = true;
                        }
                        return null;
                    }

                    @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                        if ("<clinit>".equals(name) && "()V".equals(descriptor)) found[1] = true;
                        return null;
                    }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            }
            assertTrue(found[0], "Expected public static final Set BASELINE_SUPPORTED_RENDER_TARGETS");
            assertTrue(found[1], "Expected <clinit> on PackRenderTargetDirectives");
        }
    }
}
