package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/** What giving up on a pack's far terrain code, for want of a texture unit, leaves for the retry. */
class FarNoArrayUnitTest {
    private static Field field(String name) throws Exception {
        Field field = FarGpu.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Test void theRetrySeesNoChangeOfDepthAndKeepsToPlainColours() throws Throwable {
        Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        Object gpu = ((sun.misc.Unsafe) unsafe.get(null)).allocateInstance(FarGpu.class);
        for (String name : new String[] {"pack", "packNear", "packGround", "packNearGround", "prepass", "shading",
                "packFailed", "packNearFailed", "packGroundFailed", "packNearGroundFailed", "phasedFailed"}) {
            Field programs = field(name);
            programs.set(gpu, Array.newInstance(programs.getType().getComponentType(), 3));
        }
        // As while the pack's code is drawn with, in far terrain's own depth. With no pack here, that depth is off once it is let go.
        field("packOwnDepth").setBoolean(gpu, true);
        field("packPatched").setBoolean(gpu, true);
        MethodHandle give = MethodHandles.privateLookupIn(FarGpu.class, MethodHandles.lookup())
                .findVirtual(FarGpu.class, "noArrayUnit", MethodType.methodType(void.class));
        give.invoke((FarGpu) gpu);
        assertFalse(field("packPatched").getBoolean(gpu));
        assertEquals(FarLod.active(), field("packOwnDepth").getBoolean(gpu), "the depth the retry compares against");
    }
}
