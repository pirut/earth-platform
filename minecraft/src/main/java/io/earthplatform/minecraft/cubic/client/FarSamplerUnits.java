package io.earthplatform.minecraft.cubic.client;

import java.nio.IntBuffer;
import java.util.BitSet;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.system.MemoryStack;

/**
 * The texture unit far terrain's block texture array is sampled from. OpenGL refuses every draw of a
 * program whose samplers of different types read one unit, and a shader pack's own {@code sampler2D}
 * (Complementary's {@code tex}) reads unit 0, where the array otherwise goes (mc-mods#218).
 */
final class FarSamplerUnits {
    private FarSamplerUnits() {}

    /** No unit is free for the array: it cannot be drawn with this program. */
    static final int NONE = -1;

    /**
     * {@code own} unless another sampler of the linked {@code program} reads that unit, else the highest
     * unit below the fragment stage's limit that none reads: a pack's samplers are given units from the
     * bottom up, so this takes none of theirs. With all of those read, the first free unit above them, up
     * to the combined limit of all stages; {@link #NONE} when that is full too. Every other sampler's unit
     * must have been set already.
     */
    static int arrayUnit(int program, int arrayLocation, int own) {
        BitSet taken = new BitSet();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer size = stack.mallocInt(1), type = stack.mallocInt(1);
            int uniforms = GL20C.glGetProgrami(program, GL20C.GL_ACTIVE_UNIFORMS);
            for (int i = 0; i < uniforms; i++) {
                String name = GL20C.glGetActiveUniform(program, i, size, type);
                if (!sampler(type.get(0))) continue;
                String base = name.endsWith("[0]") ? name.substring(0, name.length() - 3) : name;
                for (int element = 0; element < size.get(0); element++) {
                    int location = GL20C.glGetUniformLocation(program, size.get(0) > 1 ? base + "[" + element + "]" : name);
                    if (location >= 0 && location != arrayLocation) take(taken, GL20C.glGetUniformi(program, location));
                }
            }
        }
        return free(taken, own, GL11C.glGetInteger(GL20C.GL_MAX_TEXTURE_IMAGE_UNITS),
                GL11C.glGetInteger(GL20C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS));
    }

    /** Marks a sampler's unit as read; a negative value is no unit. */
    static void take(BitSet taken, int unit) {
        if (unit >= 0) taken.set(unit);
    }

    /** {@link #arrayUnit}'s choice, for the units already read and the fragment stage's and combined limits. */
    static int free(BitSet taken, int own, int fragmentUnits, int combinedUnits) {
        if (!taken.get(own)) return own;
        int highest = taken.previousClearBit(fragmentUnits - 1);
        if (highest >= 0) return highest;
        int above = taken.nextClearBit(fragmentUnits);
        return above < combinedUnits ? above : NONE;
    }

    /** Whether a uniform's GL type is a sampler: the 1.x to 3.x kinds, cube arrays and multisampled ones. */
    static boolean sampler(int type) {
        return type >= 0x8B5D && type <= 0x8B64 || type >= 0x8DC0 && type <= 0x8DC5 || type >= 0x8DC9 && type <= 0x8DD8
                || type >= 0x900C && type <= 0x900F || type >= 0x9108 && type <= 0x910D;
    }
}
