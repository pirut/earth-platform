package io.earthplatform.minecraft.cubic.compat;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.minecraft.platform.Loader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the sea out of sealed hulls when Create: Deep Seas and Sodium are both installed. Deep Seas
 * then turns off Sable's test in the game's translucent terrain shader and puts its own into
 * Sodium's chunk shaders, which the cubes do not use: they are drawn with the game's shader, or
 * under a pack with the one Iris builds from the game's. This puts Deep Seas' test into those two,
 * by calling Deep Seas' own public methods; nothing of its code is here. Anything that goes wrong
 * leaves the shader as it was, so the sea shows inside hulls as it did before.
 */
public final class DeepSeasOcclusion {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    static final String PATCH = "com.maxenonyme.createsubmarine.submarine.compat.sodium.WaterOcclusionPatch";
    static final String BRIDGE = "com.maxenonyme.createsubmarine.submarine.compat.sodium.SodiumWaterOcclusionBridge";
    static final String SODIUM = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer";
    /** The uniform that switches the test on; a program without it was not patched. */
    public static final String ENABLED = "SableWaterOcclusionEnabled";
    /** Iris's name for the program that draws translucent terrain under a pack. */
    static final String PACK_PROGRAM = "terrain_translucent";
    /** The class Veil, which Sable brings, adds to the game's shaders; it rebuilds them after the game has. */
    static final String VEIL = "foundry.veil.ext.ShaderInstanceExtension";
    /** A GLSL float written out, and a vec2 of one or of two the same: what a scale can be written as. */
    private static final String NUMBER = "((?:\\d+\\.\\d*|\\.\\d+)(?:[eE]-?\\d+)?)[fF]?";
    private static final String FACTOR = "(?:" + NUMBER + "|vec2\\(" + NUMBER + "(?:,\\" + "2[fF]?)?\\))";
    /** The ways a statement, spaces gone, can shrink where its vertex lands: {@code xy *= f} and {@code xy = xy * f} or {@code f * xy}. */
    private static final List<Pattern> SHRINKS = List.of(
            Pattern.compile("gl_Position\\.xy\\*=" + FACTOR),
            Pattern.compile("gl_Position\\.xy=\\(?gl_Position\\.xy\\*" + FACTOR + "(?![\\w.*/]).*"),
            Pattern.compile("gl_Position\\.xy=\\(?" + FACTOR + "\\*gl_Position\\.xy(?![\\w.*/\\[]).*"));

    /** A class by name, without starting it. */
    public interface Classes {
        Class<?> find(String name) throws ClassNotFoundException;
    }

    private static final boolean PRESENT = Loader.INSTANCE.hasClass(PATCH) && Loader.INSTANCE.hasClass(SODIUM);
    private static final DeepSeasOcclusion GAME = new DeepSeasOcclusion(
            name -> Class.forName(name, false, DeepSeasOcclusion.class.getClassLoader()), DeepSeasOcclusion::compileFailure);

    private final Classes classes;
    private final Function<Map<String, String>, String> compiler;
    private MethodHandle apply, bind, reserve;
    /** The program each of the game's shaders was last bound as. */
    private final Map<Object, Integer> bound = new WeakHashMap<>();
    private boolean tried, gone;

    /** {@code compiler}: why these stages (by name, as Iris names them) do not compile and link, or null when they do. */
    public DeepSeasOcclusion(Classes classes, Function<Map<String, String>, String> compiler) {
        this.classes = classes;
        this.compiler = compiler;
    }

    /** The one the game uses, or null when Deep Seas or Sodium is missing. */
    public static DeepSeasOcclusion game() {
        return PRESENT ? GAME : null;
    }

    /** Whether {@code name} is the game's translucent terrain shader, which the cubes draw water with. */
    public static boolean terrain(String name) {
        return "rendertype_translucent".equals(name) || "minecraft:rendertype_translucent".equals(name);
    }

    /**
     * The fragment source to compile for the game's shader {@code name}: patched for the translucent
     * terrain when it then compiles and links with {@code vertex}, the source it is built with, else
     * as given.
     */
    public String coreFragment(String name, String vertex, String fragment) {
        if (!terrain(name) || vertex == null) return fragment;
        String patched = patch(fragment, null);
        if (patched.equals(fragment)) return fragment;
        String problem = trial(Map.of("VERTEX", vertex, "FRAGMENT", patched));
        if (problem == null) return patched;
        LOG.warn("Deep Seas' water occlusion does not compile into {}, so the sea may show inside ships' hulls: {}", name, problem);
        return fragment;
    }

    /**
     * The stages to build for Iris's program {@code name}: for translucent terrain a copy with the
     * test in the fragment shader, else {@code stages} itself. Never changes {@code stages}, which
     * Iris keeps.
     */
    public <K> Map<K, String> packTerrain(String name, Map<K, String> stages) {
        if (!PACK_PROGRAM.equals(name) || stages == null) return stages;
        K fragment = null;
        String scale = null;
        Map<String, String> named = new HashMap<>();
        for (Map.Entry<K, String> stage : stages.entrySet()) {
            if (stage.getValue() == null) continue;
            String kind = String.valueOf(stage.getKey());
            named.put(kind, stage.getValue());
            if (kind.equals("FRAGMENT")) fragment = stage.getKey();
            if (kind.equals("VERTEX")) scale = renderScale(stage.getValue());
        }
        if (fragment == null) return stages;
        String source = stages.get(fragment), patched = patch(source, scale);
        if (patched.equals(source)) return stages;
        named.put("FRAGMENT", patched);
        String problem = trial(named);
        if (problem != null) {
            LOG.warn("Deep Seas' water occlusion does not compile into this shader pack's water, so the sea may show inside ships' hulls: {}", problem);
            return stages;
        }
        Map<K, String> copy = new HashMap<>(stages);
        copy.put(fragment, patched);
        return copy;
    }

    /**
     * The scale below 1 this vertex shader draws at, written plainly, or null. Deep Seas needs it to
     * find its full-sized depths again.
     */
    static String renderScale(String vertex) {
        String code = vertex.replaceAll("(?s)/\\*.*?\\*/|//[^\n]*", " ").replaceAll("\\s+", "");
        for (String statement : code.split("[;{}]")) {
            for (Pattern shrink : SHRINKS) {
                Matcher found = shrink.matcher(statement);
                if (!found.matches()) continue;
                float scale = Float.parseFloat(found.group(1) != null ? found.group(1) : found.group(2));
                if (scale > 0 && scale < 1) return Float.toString(scale);
            }
        }
        return null;
    }

    /**
     * Hands the current program Deep Seas' depth textures; false when it could not. The program must
     * have {@link #ENABLED}. {@code shader} owns {@code program}; {@code pack}: Iris built it.
     */
    public boolean bind(Object shader, int program, boolean pack) {
        if (!resolve()) return false;
        try {
            // Deep Seas remembers where a program's uniforms are by its number, which drivers hand out again.
            // It forgets them as Iris builds a program, but not as the game or Veil builds one.
            if (!pack && reserve != null && !Integer.valueOf(program).equals(bound.put(shader, program))) {
                Set<?> units = (Set<?>) reserve.invokeExact(program, (Set<?>) Set.of());
            }
            bind.invokeExact(program, true);
            return true;
        } catch (Throwable failed) {
            give(failed);
            return false;
        }
    }

    private String trial(Map<String, String> stages) {
        try {
            return compiler.apply(stages);
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable unexpected) {
            return unexpected.toString();
        }
    }

    private String patch(String source, String scale) {
        if (!resolve()) return source;
        try {
            String patched = (String) apply.invokeExact(source, true, scale);
            return patched == null ? source : patched;
        } catch (Throwable failed) {
            give(failed);
            return source;
        }
    }

    /** Both methods or neither: a patched shader that is never handed its textures is no use. */
    private synchronized boolean resolve() {
        if (!tried) {
            tried = true;
            try {
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                apply = lookup.findStatic(classes.find(PATCH), "apply",
                        MethodType.methodType(String.class, String.class, boolean.class, String.class));
                bind = lookup.findStatic(classes.find(BRIDGE), "applyToProgram",
                        MethodType.methodType(void.class, int.class, boolean.class));
            } catch (Throwable changed) {
                give(changed);
            }
            if (!gone) {
                try {
                    reserve = MethodHandles.publicLookup().findStatic(classes.find(BRIDGE), "reserveUnits",
                            MethodType.methodType(Set.class, int.class, Set.class));
                } catch (ReflectiveOperationException absent) {
                    LOG.info("Create: Deep Seas cannot be told to look a program up again; a reload may bring the sea back into hulls until a restart");
                }
            }
        }
        return !gone;
    }

    private synchronized void give(Throwable problem) {
        if (problem instanceof VirtualMachineError fatal) throw fatal;
        if (!gone) LOG.warn("This version of Create: Deep Seas cannot share its water occlusion, so the sea may show inside ships' hulls", problem);
        gone = true;
    }

    /** Compiles, and links when there is more than one stage, as a trial the game does not keep. */
    private static String compileFailure(Map<String, String> stages) {
        if (!RenderSystem.isOnRenderThread()) return "not on the render thread";
        List<Integer> shaders = new ArrayList<>();
        int program = 0;
        try {
            for (Map.Entry<String, String> stage : stages.entrySet()) {
                int type = switch (stage.getKey()) {
                    case "VERTEX" -> GL20.GL_VERTEX_SHADER;
                    case "GEOMETRY" -> GL32.GL_GEOMETRY_SHADER;
                    case "TESS_CONTROL" -> GL40.GL_TESS_CONTROL_SHADER;
                    case "TESS_EVAL" -> GL40.GL_TESS_EVALUATION_SHADER;
                    case "FRAGMENT" -> GL20.GL_FRAGMENT_SHADER;
                    default -> 0;
                };
                if (type == 0) return "unknown shader stage " + stage.getKey();
                int shader = GlStateManager.glCreateShader(type);
                if (shader == 0) return "no shader could be made";
                shaders.add(shader);
                GlStateManager.glShaderSource(shader, List.of(stage.getValue()));
                GlStateManager.glCompileShader(shader);
                if (GlStateManager.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0)
                    return stage.getKey() + ": " + GlStateManager.glGetShaderInfoLog(shader, 1024);
            }
            if (shaders.size() > 1) {
                program = GlStateManager.glCreateProgram();
                if (program == 0) return "no program could be made";
                for (int shader : shaders) GlStateManager.glAttachShader(program, shader);
                GlStateManager.glLinkProgram(program);
                if (GlStateManager.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0)
                    return "link: " + GlStateManager.glGetProgramInfoLog(program, 1024);
            }
            return null;
        } finally {
            if (program != 0) GlStateManager.glDeleteProgram(program);
            for (int shader : shaders) GlStateManager.glDeleteShader(shader);
        }
    }
}
