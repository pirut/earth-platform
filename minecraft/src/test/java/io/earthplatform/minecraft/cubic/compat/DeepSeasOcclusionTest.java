package io.earthplatform.minecraft.cubic.compat;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.io.ByteArrayInputStream;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Deep Seas is not in the repository (all rights reserved), so stand-ins of ours answer for its two
 * methods. With its jar in {@code EARTH_COMPAT_JARS} the compile tests run its real patch as well.
 */
public class DeepSeasOcclusionTest {
    private static final String UNIFORMS = "uniform sampler2D SableCloseSampler;\nuniform sampler2D SableFarSampler;\n"
            + "uniform float SableWaterOcclusionEnabled;\n";
    private static final String WATER = "#version 150\nout vec4 c;\nvoid main() {\n    c = vec4(1.0);\n}\n";
    private static final String VERTEX = "#version 150\nvoid main() {\n    gl_Position = vec4(0.0);\n}\n";

    static int applied, bound;
    static List<Integer> forgotten = new ArrayList<>();
    static String scaleGiven;

    public enum Stage { VERTEX, GEOMETRY, FRAGMENT }

    public static final class Patch {
        public static String apply(String source, boolean atStart, String scale) {
            applied++;
            scaleGiven = scale;
            if (source.contains("SableWaterOcclusionEnabled")) return source;
            Matcher main = Pattern.compile("void\\s+main\\s*\\(\\s*\\)\\s*\\{").matcher(source);
            if (!main.find()) return source;
            String test = "\n    if (SableWaterOcclusionEnabled > 0.0 && gl_FragCoord.z > texelFetch(SableCloseSampler, ivec2(gl_FragCoord.xy), 0).r"
                    + " && gl_FragCoord.z < texelFetch(SableFarSampler, ivec2(gl_FragCoord.xy), 0).r) discard;";
            String body = source.substring(0, main.start()) + UNIFORMS + source.substring(main.start(), main.end()) + test;
            return body + source.substring(main.end());
        }
    }

    public static final class Bridge {
        public static void applyToProgram(int program, boolean translucent) { bound = program; }

        public static Set<Integer> reserveUnits(int program, Set<Integer> units) {
            forgotten.add(program);
            return units;
        }
    }

    /** A Deep Seas that cannot be told to forget a program. */
    public static final class BridgeWithoutReserve {
        public static void applyToProgram(int program, boolean translucent) { bound = program; }
    }

    public static final class ChangedPatch {
        public static String apply(String source) { return "changed"; }
    }

    public static final class ThrowingPatch {
        public static String apply(String source, boolean atStart, String scale) {
            applied++;
            throw new IllegalStateException("changed inside");
        }
    }

    public static final class ThrowingBridge {
        public static void applyToProgram(int program, boolean translucent) {
            bound++;
            throw new NoSuchFieldError("gone");
        }
    }

    @BeforeEach void reset() {
        applied = 0;
        bound = 0;
        scaleGiven = null;
        forgotten.clear();
    }

    private static DeepSeasOcclusion with(Class<?> patch, Class<?> bridge, String failure) {
        return new DeepSeasOcclusion(name -> {
            Class<?> found = name.equals(DeepSeasOcclusion.PATCH) ? patch : bridge;
            if (found == null) throw new ClassNotFoundException(name);
            return found;
        }, stages -> failure);
    }

    @Test void patchesOnlyTheTranslucentTerrain() {
        DeepSeasOcclusion occlusion = with(Patch.class, Bridge.class, null);
        Map<Stage, String> stages = new HashMap<>();
        stages.put(Stage.VERTEX, VERTEX);
        stages.put(Stage.GEOMETRY, null);
        stages.put(Stage.FRAGMENT, WATER);
        for (String other : List.of("terrain_solid", "terrain_translucent (far terrain)", "gbuffers_water (far terrain)", "moving_block"))
            assertSame(stages, occlusion.packTerrain(other, stages), other);
        assertEquals("#version 150\n", occlusion.coreFragment("rendertype_solid", VERTEX, "#version 150\n"));
        assertEquals(0, applied);

        Map<Stage, String> patched = occlusion.packTerrain("terrain_translucent", stages);
        assertNotSame(stages, patched);
        assertTrue(patched.get(Stage.FRAGMENT).contains("SableWaterOcclusionEnabled"));
        assertEquals(VERTEX, patched.get(Stage.VERTEX));
        assertEquals(WATER, stages.get(Stage.FRAGMENT), "Iris keeps the map it was given");
        assertNull(scaleGiven, "full scale");

        stages.put(Stage.VERTEX, "void main() { gl_Position = x; gl_Position.xy = gl_Position.xy * vec2 ( 0.75, 0.75 ); }");
        occlusion.packTerrain("terrain_translucent", stages);
        assertEquals("0.75", scaleGiven);

        for (String name : List.of("rendertype_translucent", "minecraft:rendertype_translucent"))
            assertTrue(occlusion.coreFragment(name, VERTEX, WATER).contains("SableWaterOcclusionEnabled"), name);
        assertTrue(occlusion.bind(this, 7, true));
        assertEquals(7, bound);
    }

    @Test void aProgramThatDoesNotCompileStaysAsItWas() {
        DeepSeasOcclusion occlusion = with(Patch.class, Bridge.class, "0:1: no");
        Map<Stage, String> stages = new HashMap<>(Map.of(Stage.VERTEX, VERTEX, Stage.FRAGMENT, WATER));
        assertSame(stages, occlusion.packTerrain("terrain_translucent", stages));
        assertEquals(WATER, stages.get(Stage.FRAGMENT));
        assertSame(WATER, occlusion.coreFragment("rendertype_translucent", VERTEX, WATER));
    }

    @Test void carriesOnWhenDeepSeasMethodsAreMissingChangedOrThrow() {
        for (DeepSeasOcclusion occlusion : List.of(with(null, Bridge.class, null), with(Patch.class, null, null),
                with(ChangedPatch.class, Bridge.class, null), with(Patch.class, Patch.class, null))) {
            assertSame(WATER, occlusion.coreFragment("rendertype_translucent", VERTEX, WATER));
            assertFalse(occlusion.bind(this, 1, true));
        }
        assertEquals(0, applied, "without both methods nothing is patched");

        DeepSeasOcclusion throwing = with(ThrowingPatch.class, Bridge.class, null);
        assertSame(WATER, throwing.coreFragment("rendertype_translucent", VERTEX, WATER));
        assertSame(WATER, throwing.coreFragment("rendertype_translucent", VERTEX, WATER));
        assertEquals(1, applied, "not asked again after it failed");
        assertFalse(throwing.bind(this, 1, true));

        DeepSeasOcclusion broken = with(Patch.class, ThrowingBridge.class, null);
        assertFalse(broken.bind(this, 1, true));
        assertFalse(broken.bind(this, 1, true));
        assertEquals(1, bound);
    }

    @Test void linksTheGameShaderWithItsVertexSource() {
        List<Map<String, String>> tried = new ArrayList<>();
        DeepSeasOcclusion occlusion = new DeepSeasOcclusion(name -> name.equals(DeepSeasOcclusion.PATCH) ? Patch.class : Bridge.class, stages -> {
            tried.add(stages);
            return "link: no";
        });
        assertSame(WATER, occlusion.coreFragment("rendertype_translucent", VERTEX, WATER));
        assertEquals(VERTEX, tried.get(0).get("VERTEX"));
        assertTrue(tried.get(0).get("FRAGMENT").contains("SableWaterOcclusionEnabled"));
        assertSame(WATER, occlusion.coreFragment("rendertype_translucent", null, WATER), "nothing to link it with");
        assertEquals(1, tried.size());
    }

    @Test void aTrialThatThrowsLeavesTheShaderAlone() {
        Classes found = name -> name.equals(DeepSeasOcclusion.PATCH) ? Patch.class : Bridge.class;
        DeepSeasOcclusion throwing = new DeepSeasOcclusion(found::find, stages -> { throw new IllegalStateException("no context"); });
        assertSame(WATER, throwing.coreFragment("rendertype_translucent", VERTEX, WATER));
        Map<Stage, String> stages = new HashMap<>(Map.of(Stage.VERTEX, VERTEX, Stage.FRAGMENT, WATER));
        assertSame(stages, throwing.packTerrain("terrain_translucent", stages));
        DeepSeasOcclusion fatal = new DeepSeasOcclusion(found::find, map -> { throw new OutOfMemoryError("test"); });
        assertThrows(OutOfMemoryError.class, () -> fatal.coreFragment("rendertype_translucent", VERTEX, WATER));
    }

    private interface Classes extends DeepSeasOcclusion.Classes {}

    @Test void forgetsAProgramTheGameBuiltBeforeBindingIt() {
        DeepSeasOcclusion occlusion = with(Patch.class, Bridge.class, null);
        Object shader = new Object(), rebuilt = new Object();
        for (int program : new int[] {5, 5, 9, 9, 5}) assertTrue(occlusion.bind(shader, program, false));
        assertTrue(occlusion.bind(rebuilt, 5, false));
        assertEquals(List.of(5, 9, 5, 5), forgotten, "once for each program a shader is newly bound as");
        forgotten.clear();
        assertTrue(occlusion.bind(new Object(), 12, true));
        assertEquals(List.of(), forgotten, "Deep Seas already sees to the programs Iris builds");

        DeepSeasOcclusion older = with(Patch.class, BridgeWithoutReserve.class, null);
        assertTrue(older.bind(shader, 3, false));
        assertEquals(3, bound);
    }

    @Test void findsTheScaleAShaderDrawsAt() {
        for (String line : List.of("gl_Position.xy *= 0.75;", "gl_Position.xy*=vec2(.75);", "gl_Position.xy *= vec2(0.75, 0.75);",
                "gl_Position.xy = gl_Position.xy * 0.75;", "gl_Position.xy = 0.75f * gl_Position.xy;",
                "gl_Position.xy = gl_Position.xy * vec2 ( 0.75 , 0.75 ) + vec2(-0.25) * gl_Position.w;",
                "gl_Position.xy = (gl_Position.xy * 7.5e-1) + jitter * gl_Position.w;", "gl_Position.xy = /* scaled */\n gl_Position.xy * 0.75;"))
            assertEquals("0.75", DeepSeasOcclusion.renderScale("void main() { gl_Position = p;\n " + line + " }"), line);
        for (String line : List.of("gl_Position.xy *= 1.0;", "gl_Position.xy *= 2.0;", "gl_Position.xy *= scale;",
                "gl_Position.xy *= vec2(0.75, 0.5);", "// gl_Position.xy *= 0.75;", "/* gl_Position.xy *= 0.75; */",
                "gl_Position.xy += 0.75;", "gl_Position.xy = gl_Position.xy * 0.75 * other;", "gl_Position.xy *= 0.75 * other;",
                "position.xy = position.xy * 0.75;", "gl_Position.z *= 0.75;"))
            assertNull(DeepSeasOcclusion.renderScale("void main() { gl_Position = p;\n " + line + "\n }"), line);
    }

    /** What Veil's mixin adds, which ours goes into, read from Veil's own jar (nested in Sable's). */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_COMPAT_JARS", matches = ".+")
    void veilRebuildsShadersTheWayTheMixinExpects() throws Exception {
        Map<String, byte[]> veil = new HashMap<>();
        try (var files = Files.list(Path.of(System.getenv("EARTH_COMPAT_JARS")))) {
            for (Path jar : files.filter(path -> path.toString().endsWith(".jar")).toList())
                try (InputStream in = Files.newInputStream(jar)) { veilClasses(in, veil, 0); }
        }
        Assumptions.assumeFalse(veil.isEmpty(), "no Veil in the folder");
        ClassNode ours = node("io/earthplatform/minecraft/cubic/mixin/compat/DeepSeasVeilShaderMixin");
        ClassNode theirs = node(veil.get("foundry/veil/mixin/shader_recompile/client/ShaderRecompileShaderInstanceMixin"));
        AnnotationNode mixin = annotation(ours.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
        AnnotationNode injector = ours.methods.stream().map(method -> annotation(method.visibleAnnotations,
                "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;")).filter(found -> found != null).findFirst().orElseThrow();
        String target = (String) ((List<?>) value(injector, "method")).get(0);
        assertEquals("veil$recompile(ZLjava/lang/String;I)V", target);
        assertTrue(theirs.methods.stream().anyMatch(method -> target.equals(method.name + method.desc)), "Veil's mixin adds it");
        ClassNode extension = node(veil.get("foundry/veil/ext/ShaderInstanceExtension"));
        assertTrue(extension.methods.stream().anyMatch(method -> target.equals(method.name + method.desc)));
        AnnotationNode theirMixin = annotation(theirs.invisibleAnnotations, "Lorg/spongepowered/asm/mixin/Mixin;");
        assertEquals(value(mixin, "value"), value(theirMixin, "value"), "both into ShaderInstance");
        Object theirPriority = value(theirMixin, "priority");
        assertTrue((Integer) value(mixin, "priority") > (theirPriority == null ? 1000 : (Integer) theirPriority), "ours goes in after");
    }

    private static void veilClasses(InputStream in, Map<String, byte[]> classes, int depth) throws Exception {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
            String name = entry.getName();
            if (name.startsWith("foundry/veil/") && name.endsWith(".class")) classes.put(name.substring(0, name.length() - 6), zip.readAllBytes());
            else if (name.endsWith(".jar") && depth < 2) veilClasses(new ByteArrayInputStream(zip.readAllBytes()), classes, depth + 1);
        }
    }

    private static AnnotationNode annotation(List<AnnotationNode> all, String descriptor) {
        if (all == null) return null;
        return all.stream().filter(found -> found.desc.equals(descriptor)).findFirst().orElse(null);
    }

    private static Object value(AnnotationNode annotation, String key) {
        for (int i = 0; annotation.values != null && i + 1 < annotation.values.size(); i += 2)
            if (key.equals(annotation.values.get(i))) return annotation.values.get(i + 1);
        return null;
    }

    private static ClassNode node(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    @Test void theMixinsAreRegisteredAndLeftOutWithoutDeepSeas() throws Exception {
        List<String> client = new ArrayList<>();
        try (var in = getClass().getClassLoader().getResourceAsStream("earthplatform.compat.mixins.json")) {
            for (JsonElement name : JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("client"))
                client.add(name.getAsString());
        }
        assertTrue(client.containsAll(List.of("DeepSeasCoreShaderMixin", "DeepSeasPackTerrainMixin", "DeepSeasVeilShaderMixin")));
        String pkg = "io.earthplatform.minecraft.cubic.mixin.compat.";
        OptionalMixins plugin = new OptionalMixins();
        assertFalse(plugin.shouldApplyMixin("com.mojang.blaze3d.shaders.Program", pkg + "DeepSeasCoreShaderMixin"));
        assertFalse(plugin.shouldApplyMixin("net.irisshaders.iris.pipeline.transform.TransformPatcher", pkg + "DeepSeasPackTerrainMixin"));
        assertFalse(plugin.shouldApplyMixin("net.minecraft.client.renderer.ShaderInstance", pkg + "DeepSeasVeilShaderMixin"));
        assertFalse(OptionalMixins.appliesOnFabric(pkg + "DeepSeasCoreShaderMixin"), "Deep Seas is NeoForge only");
        assertNull(DeepSeasOcclusion.game());
    }

    /**
     * The game's class is the client's, which these tests (a dedicated server) cannot load, so the
     * mixin is checked against its bytecode: the call it wraps is there once.
     */
    @Test void theGameShaderMixinFitsTheGame() throws Exception {
        ClassNode program = node("com/mojang/blaze3d/shaders/Program");
        assertNull(MixinTargetCheck.problem(node("io/earthplatform/minecraft/cubic/mixin/compat/DeepSeasCoreShaderMixin"), program, 1));
        int calls = 0;
        for (var method : program.methods) {
            if (!method.name.equals("compileShaderInternal")) continue;
            assertTrue(method.desc.startsWith("(Lcom/mojang/blaze3d/shaders/Program$Type;Ljava/lang/String;"), method.desc);
            for (var instruction : method.instructions)
                if (instruction instanceof MethodInsnNode call && call.owner.equals("com/mojang/blaze3d/platform/GlStateManager")
                        && call.name.equals("glShaderSource") && call.desc.equals("(ILjava/util/List;)V")) calls++;
        }
        assertEquals(1, calls);
    }

    @Test @EnabledIfEnvironmentVariable(named = "EARTH_GLSLANG", matches = ".+")
    void thePatchedGameWaterCompiles(@TempDir Path dir) throws Exception {
        String fog = resource("assets/minecraft/shaders/include/fog.glsl").replaceAll("(?m)^#version.*$", "");
        String vanilla = resource("assets/minecraft/shaders/core/rendertype_translucent.fsh")
                .replaceAll("(?m)^#moj_import.*fog\\.glsl.*$", Matcher.quoteReplacement(fog));
        for (var occlusion : patches())
            for (String version : List.of("150", "330 core", "410 core")) {
                String patched = occlusion.coreFragment("rendertype_translucent", VERTEX,
                        vanilla.replaceFirst("#version [^\r\n]*", "#version " + version));
                assertTrue(patched.contains("discard;") && patched.contains("SableFarSampler"), patched);
                compile(dir, patched);
            }
    }

    /** Photon asks for GLSL 4.0, so there is no lower version of it to try; Iris builds it at 4.1 on a Mac. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_GLSLANG", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "EARTH_PHOTON_ZIP", matches = ".+")
    void thePatchedPhotonWaterCompiles(@TempDir Path dir) throws Exception {
        String water;
        try (ZipFile zip = new ZipFile(System.getenv("EARTH_PHOTON_ZIP"))) {
            String program = zip.stream().map(entry -> entry.getName()).filter(name -> name.endsWith("shaders/world0/gbuffers_water.fsh"))
                    .findFirst().orElseThrow();
            water = include(zip, program.substring(0, program.indexOf("shaders/") + 7), program).replaceAll("\\\\\r?\n", " ");
        }
        // What Iris defines for every pack and Photon reads here.
        String defines = "\n#define MC_VERSION 12101\n#define MC_GL_VERSION 410\n#define MC_GLSL_VERSION 410\n#define IS_IRIS\n"
                + "#define MC_SHADOW_QUALITY 1.0\n#define MC_RENDER_QUALITY 1.0\n#define MC_HAND_DEPTH 0.125\n";
        Map<Stage, String> stages = new HashMap<>();
        for (var occlusion : patches())
            for (String version : List.of("400", "410")) {
                stages.put(Stage.FRAGMENT, water.replaceFirst("#version [^\r\n]*", "#version " + version + " compatibility" + defines));
                String patched = occlusion.packTerrain("terrain_translucent", stages).get(Stage.FRAGMENT);
                assertTrue(patched.contains("discard;") && patched.contains("SableFarSampler"), "not patched");
                compile(dir, patched);
            }
    }

    /** The real jar has the two methods in the shape they are called in. */
    @Test @EnabledIfEnvironmentVariable(named = "EARTH_COMPAT_JARS", matches = ".+")
    void theRealDeepSeasMethodsAreThere() throws Exception {
        List<DeepSeasOcclusion> all = patches();
        Assumptions.assumeTrue(all.size() == 2, "no Deep Seas jar in the folder");
        DeepSeasOcclusion real = all.get(1);
        String patched = real.coreFragment("rendertype_translucent", VERTEX, WATER);
        assertTrue(patched.contains("SableWaterOcclusionEnabled"), patched);
    }

    /** The stand-in, and Deep Seas' own patch when its jar is to hand. */
    private static List<DeepSeasOcclusion> patches() throws Exception {
        List<DeepSeasOcclusion> all = new ArrayList<>(List.of(with(Patch.class, Bridge.class, null)));
        String folder = System.getenv("EARTH_COMPAT_JARS");
        if (folder == null) return all;
        List<Path> jars;
        try (var files = Files.list(Path.of(folder))) {
            jars = files.filter(path -> path.toString().endsWith(".jar")).toList();
        }
        for (Path jar : jars) {
            try (JarFile opened = new JarFile(jar.toFile())) {
                if (opened.getEntry(DeepSeasOcclusion.PATCH.replace('.', '/') + ".class") == null) continue;
            }
            // Left open: the classes are used after this returns, and the test run ends soon after.
            var loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, DeepSeasOcclusionTest.class.getClassLoader());
            all.add(new DeepSeasOcclusion(name -> Class.forName(name, false, loader), stages -> null));
            break;
        }
        return all;
    }

    private static String include(ZipFile zip, String root, String path) throws Exception {
        StringBuilder out = new StringBuilder();
        try (InputStream in = zip.getInputStream(zip.getEntry(path))) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\r?\n")) {
                Matcher named = Pattern.compile("\\s*#include\\s+\"([^\"]+)\".*").matcher(line);
                if (!named.matches()) out.append(line);
                else {
                    String other = named.group(1);
                    out.append(include(zip, root, other.startsWith("/") ? root + other : path.substring(0, path.lastIndexOf('/') + 1) + other));
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    private static void compile(Path dir, String source) throws Exception {
        Path file = Files.writeString(dir.resolve("water.frag"), source);
        Path log = dir.resolve("glslang.log");
        Process process = new ProcessBuilder(System.getenv("EARTH_GLSLANG"), file.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "glslang did not finish");
        assertEquals(0, process.exitValue(), Files.readString(log));
    }

    private static String resource(String path) throws Exception {
        try (InputStream in = DeepSeasOcclusionTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static ClassNode node(String name) throws Exception {
        try (InputStream in = DeepSeasOcclusionTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            return node(in.readAllBytes());
        }
    }
}
