package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.compat.SableCompat;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.renderer.ShaderInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the sea out of sealed ship hulls. Sable hides water inside a ship's dry space (the regions
 * Create Aeronautics, Create: Deep Seas and Seaworthy mark) with a test it adds to the game's
 * translucent terrain shader, fed two depth textures it draws before the translucent layer. It hands
 * the shader those textures where the game draws its own chunks, which hold no water in a cubic
 * level: the cubes draw theirs with the same shader afterwards, so they ask Sable for the same.
 */
final class SableWaterOcclusion {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    private static MethodHandle renderer, setup;
    private static boolean tried;

    private SableWaterOcclusion() {}

    /** Before the translucent shader is applied: lets Sable set its occlusion test up on it. Nothing without Sable. */
    static void setup(ShaderInstance shader) {
        if (!SableCompat.LOADED) return;
        if (!tried) {
            tried = true;
            try {
                Class<?> client = Class.forName("dev.ryanhcode.sable.SableClient");
                Class<?> occlusion = Class.forName("dev.ryanhcode.sable.render.water_occlusion.WaterOcclusionRenderer");
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                renderer = lookup.findStaticGetter(client, "WATER_OCCLUSION_RENDERER", occlusion);
                setup = lookup.findVirtual(occlusion, "setupTranslucentShader", MethodType.methodType(void.class, ShaderInstance.class));
            } catch (Throwable changed) {
                LOG.warn("This version of Sable has no water occlusion to share, so the sea may show inside ships' hulls: {}", changed.toString());
            }
        }
        if (setup == null) return;
        try {
            Object instance = renderer.invoke();
            if (instance != null) setup.invoke(instance, shader);
        } catch (Throwable failed) {
            setup = null;
            LOG.warn("Sable's water occlusion failed, so the sea may show inside ships' hulls", failed);
        }
    }
}
