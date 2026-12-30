package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import io.earthplatform.minecraft.cubic.compat.DeepSeasOcclusion;
import io.earthplatform.minecraft.cubic.compat.SableCompat;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the sea out of sealed ship hulls. Sable hides water inside a ship's dry space (the regions
 * Create Aeronautics, Create: Deep Seas and Seaworthy mark) with a test it adds to the game's
 * translucent terrain shader, fed two depth textures it draws before the translucent layer. It hands
 * the shader those textures where the game draws its own chunks, which hold no water in a cubic
 * level: the cubes draw theirs with the same shader afterwards, so they ask Sable for the same.
 * With Create: Deep Seas and Sodium the test is Deep Seas' instead (see {@link DeepSeasOcclusion}).
 */
final class SableWaterOcclusion {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    private static MethodHandle renderer, setup;
    private static boolean tried;

    private SableWaterOcclusion() {}

    /**
     * Before the translucent shader is applied: lets Sable set its occlusion test up on it. Nothing
     * without Sable, nor where the test is Deep Seas': Sable would leave it switched on for everything
     * else the shader draws.
     */
    static void setup(ShaderInstance shader) {
        if (!SableCompat.LOADED || DeepSeasOcclusion.game() != null) return;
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

    /**
     * After the translucent shader is applied, with Create: Deep Seas and Sodium: hands it Deep Seas'
     * depth textures. Returns what {@link #release} needs, -1 when there is nothing to undo.
     */
    static int bind(ShaderInstance shader) {
        DeepSeasOcclusion occlusion = DeepSeasOcclusion.game();
        if (occlusion == null) return -1;
        // Asked of the program first: handed a program without the test, Deep Seas turns it off everywhere.
        int enabled = GL20.glGetUniformLocation(shader.getId(), DeepSeasOcclusion.ENABLED);
        if (enabled < 0) return -1;
        if (occlusion.bind(shader, shader.getId(), ShaderBlocks.packInUse())) return enabled;
        // It may have switched the test on, or left another texture unit active, before it failed.
        release(shader, enabled);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        return -1;
    }

    /**
     * While the shader is still applied: switches the test off, for whatever else draws with this
     * shader, in the value the game uploads on every apply and in the program itself.
     */
    static void release(ShaderInstance shader, int enabled) {
        if (enabled < 0) return;
        Uniform kept = shader.getUniform(DeepSeasOcclusion.ENABLED);
        if (kept != null) kept.set(0.0F);
        GL20.glUniform1f(enabled, 0.0F);
    }
}
