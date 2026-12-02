package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.EarthPlatformMod;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Function;
import javax.annotation.Nullable;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;

/**
 * A shader pack's Voxy fragment code ({@code voxy_opaque.glsl}), which tells Voxy how the pack
 * wants far terrain written into its buffers, and the temporal anti-aliasing jitter its
 * {@code voxy.json} asks for. Iris itself ignores both files; mixins have it load them with the
 * pack's settings applied, and keep them here per program set (one per dimension folder) for the
 * far terrain's shader. Only loaded with Iris.
 */
public final class FarPackPatch {
    /** Files Iris should read from each dimension folder along with its own. */
    public static final String[] FILES = {"voxy.json", "voxy_opaque.glsl"};
    private static final Map<ProgramSet, FarShaders.PackPatch> PATCHES = Collections.synchronizedMap(new WeakHashMap<>());

    private FarPackPatch() {}

    /** Called as Iris builds a program set: keeps the folder's preprocessed Voxy fragment code, if any. */
    public static void capture(ProgramSet programs, AbsolutePackPath directory, Function<AbsolutePackPath, String> sources) {
        try {
            String patch = sources.apply(directory.resolve("voxy_opaque.glsl"));
            if (patch == null || patch.isBlank()) return;
            String settings = sources.apply(directory.resolve("voxy.json"));
            String jitter = FarShaders.taaOffset(settings);
            PATCHES.put(programs, new FarShaders.PackPatch(patch, jitter, FarShaders.voxyUniforms(settings),
                    FarShaders.voxySamplers(settings), FarShaders.voxyDrawBuffers(settings)));
            EarthPlatformMod.LOGGER.info("Shader pack folder {} has Voxy fragment code ({} characters) for far terrain{}",
                    directory.getPathString(), patch.length(), jitter == null ? "" : ", with its TAA jitter");
        } catch (RuntimeException failure) {
            EarthPlatformMod.LOGGER.warn("Could not read the shader pack's Voxy fragment code in {}", directory.getPathString(), failure);
        }
    }

    /** The active pack's solid terrain program for the current dimension as far terrain code (see {@link FarTerrainPack}), or null. */
    @Nullable static FarShaders.PackPatch terrain() {
        ShaderPack pack = Iris.getCurrentPack().orElse(null);
        ProgramSet programs = pack == null ? null : pack.getProgramSet(Iris.getCurrentDimension());
        return programs == null ? null : FarTerrainPack.patch(programs);
    }

    /**
     * Called when a pack's Voxy code doesn't build for far terrain: from the next frame far terrain
     * is drawn as under a pack without it (with its solid terrain program), never in plain colours
     * written into targets the pack keeps its own encoded data in.
     */
    static void failed(FarShaders.PackPatch patch) {
        synchronized (PATCHES) {
            PATCHES.values().removeIf(held -> held == patch);
        }
    }

    /** The active pack's Voxy code for the current dimension, or what stands in for it, or null when it has none. */
    @Nullable static FarShaders.PackPatch current() {
        ShaderPack pack = Iris.getCurrentPack().orElse(null);
        if (pack == null) return null;
        ProgramSet programs = pack.getProgramSet(Iris.getCurrentDimension());
        if (programs == null) return null;
        FarShaders.PackPatch voxy = PATCHES.get(programs);
        if (voxy != null) return voxy;
        // A pack with a Distant Horizons terrain program and no Voxy code is drawn with that (see FarDhPack).
        if (FarLod.dhDefined()) {
            FarShaders.PackPatch dh = FarDhPack.patch(programs);
            if (dh != null) return dh;
        }
        // A pack with neither is drawn with its own solid terrain program into the already-bound G-buffer (see FarTerrainPack).
        return FarTerrainPack.patch(programs);
    }
}
