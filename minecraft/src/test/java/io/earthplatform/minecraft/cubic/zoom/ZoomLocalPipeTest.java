package io.earthplatform.minecraft.cubic.zoom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.net.CubePayloads;
import io.earthplatform.minecraft.cubic.net.LocalPipe;
import io.earthplatform.minecraft.platform.Loader;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link ZoomLocalPipe}: FIFO plan/tile ordering, dimension isolation, and lifecycle teardown. */
class ZoomLocalPipeTest {
    @Test void deliversPlanAheadOfTilesInFifoOrderAndIsolatesDimensions() {
        Object cubicToken = ZoomLocalPipe.attach(Cubic.LEVEL);
        Object netherToken = ZoomLocalPipe.attach(Level.NETHER);
        try {
            boolean expectedLocal;
            try {
                expectedLocal = LocalPipe.ENABLED
                        && Loader.INSTANCE.isClient()
                        && !Loader.INSTANCE.isModLoaded("flashback")
                        && !Loader.INSTANCE.isModLoaded("replaymod");
            } catch (IllegalStateException noLoader) {
                expectedLocal = LocalPipe.ENABLED;
            }
            assertEquals(expectedLocal, ZoomLocalPipe.hasLocalClient(),
                    "hasLocalClient matches client/bypass eligibility while attached");
            CubePayloads.ZoomPlan plan = new CubePayloads.ZoomPlan(
                    1, 1, true, 100.0, 64.0, 200.0, 48, new long[] {CubeKey.column(6, 12)});
            ZoomTileData data = new ZoomTileData(6, 12, 4, 5, ZoomTileData.Status.READY, null, null, null, 1L, 0);

            assertTrue(ZoomLocalPipe.sendPlan(Cubic.LEVEL, plan));
            assertTrue(ZoomLocalPipe.sendTile(Cubic.LEVEL, 6, 12, 3L, CubePayloads.ZoomTile.STATUS_READY, data));
            assertTrue(ZoomLocalPipe.hasEvents(Cubic.LEVEL));
            assertEquals(2, ZoomLocalPipe.pendingCount(Cubic.LEVEL));
            assertFalse(ZoomLocalPipe.hasEvents(Level.NETHER), "other dimension stays isolated");

            ZoomLocalPipe.Event first = ZoomLocalPipe.poll(Cubic.LEVEL);
            ZoomLocalPipe.LocalPlan gotPlan = assertInstanceOf(ZoomLocalPipe.LocalPlan.class, first);
            assertSame(plan, gotPlan.plan());

            ZoomLocalPipe.Event second = ZoomLocalPipe.poll(Cubic.LEVEL);
            ZoomLocalPipe.LocalTile gotTile = assertInstanceOf(ZoomLocalPipe.LocalTile.class, second);
            assertEquals(6, gotTile.cx());
            assertEquals(12, gotTile.cz());
            assertEquals(3L, gotTile.revision());
            assertEquals(CubePayloads.ZoomTile.STATUS_READY, gotTile.status());
            assertSame(data, gotTile.data());

            assertNull(ZoomLocalPipe.poll(Cubic.LEVEL));
            assertEquals(0, ZoomLocalPipe.pendingCount(Cubic.LEVEL));
        } finally {
            ZoomLocalPipe.detach(Cubic.LEVEL, cubicToken);
            ZoomLocalPipe.detach(Level.NETHER, netherToken);
        }
        assertFalse(ZoomLocalPipe.hasLocalClient(), "detached channels report no local client");
    }

    @Test void detachAndClearDropQueuedEventsAndStaleTokenDoesNotRemoveNewChannel() {
        Object oldToken = ZoomLocalPipe.attach(Cubic.LEVEL);
        Object newToken = ZoomLocalPipe.attach(Cubic.LEVEL);
        try {
            CubePayloads.ZoomPlan plan = CubePayloads.ZoomPlan.empty(2, 1);
            assertTrue(ZoomLocalPipe.sendPlan(Cubic.LEVEL, plan));
            // Detaching the superseded token must NOT tear down the newer channel!
            ZoomLocalPipe.detach(Cubic.LEVEL, oldToken);
            assertEquals(1, ZoomLocalPipe.pendingCount(Cubic.LEVEL));

            ZoomLocalPipe.clear(Cubic.LEVEL);
            assertEquals(0, ZoomLocalPipe.pendingCount(Cubic.LEVEL));
            assertFalse(ZoomLocalPipe.hasEvents(Cubic.LEVEL));
        } finally {
            ZoomLocalPipe.detach(Cubic.LEVEL, newToken);
        }
        assertFalse(ZoomLocalPipe.sendPlan(Cubic.LEVEL, CubePayloads.ZoomPlan.empty(3, 1)),
                "detached dimension rejects sends cleanly");
    }
}
