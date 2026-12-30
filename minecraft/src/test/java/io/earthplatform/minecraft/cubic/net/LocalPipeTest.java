package io.earthplatform.minecraft.cubic.net;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

class LocalPipeTest {
    private static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("earthplatform:local_pipe_test"));

    private static LocalPipe.FarColumn column(long key, int bottom) {
        return new LocalPipe.FarColumn(key, bottom, null, new short[0], null, false, 1);
    }

    @Test void aNewerWaitingColumnReplacesTheOlderAndKeepsItsPlace() {
        Object pipe = LocalPipe.attach(DIMENSION);
        try {
            LocalPipe.sendFar(DIMENSION, column(1, 0));
            LocalPipe.sendFar(DIMENSION, column(2, 0));
            LocalPipe.sendFar(DIMENSION, column(1, 16));
            assertTrue(LocalPipe.hasPendingFarReal(DIMENSION, 1));
            var first = LocalPipe.pollFarReal(DIMENSION);
            assertEquals(1, first.key());
            assertEquals(16, first.bottom(), "the newer edit");
            assertEquals(2, LocalPipe.pollFarReal(DIMENSION).key());
            assertNull(LocalPipe.pollFarReal(DIMENSION));
            assertFalse(LocalPipe.hasPendingFarReal(DIMENSION, 1));
        } finally {
            LocalPipe.detach(DIMENSION, pipe);
        }
    }
}
