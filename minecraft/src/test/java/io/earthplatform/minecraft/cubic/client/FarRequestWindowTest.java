package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FarRequestWindowTest {
    @Test void followsASecondOfWhatTheServerSendsBetweenItsBounds() {
        FarRequestWindow window = new FarRequestWindow(192, 4096);
        assertEquals(192, window.size(), "nothing received yet");
        // A slow server: 5 columns a tick is 100 a second, under the least.
        for (int tick = 0; tick < 40; tick++) { for (int i = 0; i < 5; i++) window.received(); window.tick(); }
        assertEquals(192, window.size());
        // A quick one: 100 a tick. A second of it is 2,000; the tick just begun holds none yet.
        for (int tick = 0; tick < 40; tick++) { for (int i = 0; i < 100; i++) window.received(); window.tick(); }
        assertEquals(1900, window.size());
        // Quicker than the most.
        for (int tick = 0; tick < 40; tick++) { for (int i = 0; i < 1000; i++) window.received(); window.tick(); }
        assertEquals(4096, window.size());
        // The server falls quiet: back to the least within a second.
        for (int tick = 0; tick < FarRequestWindow.TICKS; tick++) window.tick();
        assertEquals(192, window.size());
    }

    @Test void sortingAReusedPlanLeavesItsSpareCapacityAlone() {
        it.unimi.dsi.fastutil.longs.LongArrayList keys = new it.unimi.dsi.fastutil.longs.LongArrayList(100);
        for (int i = 56; i >= 0; i--) keys.add(i);
        keys.elements()[57] = -123;
        FarRenderer.sortByRank(keys, key -> key / 7);
        for (int i = 0; i < 57; i++) org.junit.jupiter.api.Assertions.assertEquals(i, keys.getLong(i));
        org.junit.jupiter.api.Assertions.assertEquals(-123, keys.elements()[57]);
    }
}
