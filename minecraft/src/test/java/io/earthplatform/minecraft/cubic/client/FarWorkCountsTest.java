package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class FarWorkCountsTest {
    @Test void countsByFrameAndStartsAgainOnceRead() {
        var work = new FarWorkCounts();
        for (int i = 0; i < 5; i++) work.installed();
        work.freed(7);
        work.meshed();
        work.frame();
        work.installed();
        work.freed(2);
        work.frame();
        var counts = work.take();
        assertEquals(2, counts.frames());
        assertEquals(6, counts.installed());
        assertEquals(5, counts.mostInstalled());
        assertEquals(9, counts.freed());
        assertEquals(7, counts.mostFreed());
        assertEquals(1, counts.meshed());
        assertEquals(1, counts.mostMeshed());
        assertEquals(new FarWorkCounts.Counts(0, 0, 0, 0, 0, 0, 0, 0, 0), work.take());
    }

    @Test void saysHowOftenAColumnIsMeshedWhileLoading() {
        var work = new FarWorkCounts();
        for (int nth = 1; nth <= 3; nth++) work.meshing(nth, true);
        work.meshing(1, true);
        work.meshing(4, false);
        var counts = work.take();
        assertEquals(4, counts.loadingMeshes());
        assertEquals(2, counts.loadingFirst());
        assertEquals(2.0, counts.meshesPerColumn());
        assertEquals(0, work.take().meshesPerColumn());
    }
}
