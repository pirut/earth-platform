package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

/**
 * Verifies FarZoom's screen-space visibility raycaster, solid occlusion, silhouette graze, foreground dead-band fix,
 * safe area, 4-direction pan lead, lateral parallax lead, edge hysteresis, and 1-step quadtree neighbor continuity.
 */
class FarZoomRayOcclusionTest {
    private static final double WIDE = 16.0 / 9.0;
    private static final double SPREAD = Math.tan(Math.toRadians(35.0)) * Math.hypot(WIDE, 1.0);
    private static final double ZOOM = 10.0;
    private static final double TAN_HALF_V = Math.tan(Math.toRadians(35.0)) / ZOOM;
    private static final double TAN_HALF_H = TAN_HALF_V * WIDE;
    private static final double TH_H = 0.15;
    private static final double TH_V = 0.085;

    @FunctionalInterface
    private interface HeightFn {
        double height(int bx, int bz);
    }

    private static FarZoom.Held terrain(HeightFn fn) {
        Long2ObjectOpenHashMap<FarZoom.Box> cache = new Long2ObjectOpenHashMap<>();
        return (level, cx, cz) -> {
            long key = Far.key(level, cx, cz);
            FarZoom.Box existing = cache.get(key);
            if (existing != null) return existing;
            int width = Far.width(level), voxel = Far.voxel(level);
            int x0 = cx * width, z0 = cz * width;
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (int vz = 0; vz < 16; vz++) {
                int bz = z0 + vz * voxel + voxel / 2;
                for (int vx = 0; vx < 16; vx++) {
                    int bx = x0 + vx * voxel + voxel / 2;
                    double h = fn.height(bx, bz);
                    if (h > Double.NEGATIVE_INFINITY) {
                        if (h < low) low = h;
                        if (h > high) high = h;
                    }
                }
            }
            double finalLow = low <= high ? low : -64.0;
            double finalHigh = low <= high ? high : -64.0;
            FarZoom.Box box = new FarZoom.Box() {
                @Override public double lowY() { return finalLow; }
                @Override public double highY() { return finalHigh; }
                @Override public double voxel() { return voxel; }
                @Override public double topAt(int bx, int bz) { return fn.height(bx, bz); }
            };
            cache.put(key, box);
            return box;
        };
    }

    /** Builds a {@link FarZoom.Held} backed by an analytical heightfield {@code topY(bx, bz)}. */
    private static FarZoom.Held heightfield(double baseLow, double maxHigh, BiFunction<Integer, Integer, Double> topY) {
        return (level, cx, cz) -> {
            int width = Far.width(level);
            int x0 = cx * width, z0 = cz * width;
            // Sample corners, center, and midpoints to bound lowY/highY accurately even for small features.
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            int step = Math.max(8, width / 8);
            for (int dz = 0; dz < width; dz += step) {
                for (int dx = 0; dx < width; dx += step) {
                    double h = topY.apply(x0 + dx, z0 + dz);
                    if (Double.isFinite(h)) {
                        if (h < low) low = h;
                        if (h > high) high = h;
                    }
                }
            }
            double finalLow = Double.isFinite(low) ? Math.min(low, baseLow) : baseLow;
            double finalHigh = Double.isFinite(high) ? Math.max(high, low) : maxHigh;
            return new FarZoom.Box() {
                @Override public double lowY() { return finalLow; }
                @Override public double highY() { return finalHigh; }
                @Override public double voxel() { return Far.voxel(level); }
                @Override public double topAt(int bx, int bz) { return topY.apply(bx, bz); }
            };
        };
    }

    @Test void anIsolatedPillarGetsACompleteTransitionEvenAcrossRootBoundaries() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 0;
            pillarPlans();
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    private static void pillarPlans() {
        FarZoom.Held world = heightfield(0, 220, (x, z) ->
                z >= 960 && z < 992 && x >= 0 && x < 32 ? 220.0 : Double.NEGATIVE_INFINITY);
        FarZoom view = FarZoom.at(10, SPREAD, WIDE, false, 0, 0, 200, 0, 200, 0, 0, null);
        for (int budget : new int[]{67, 12000}) {
            LongOpenHashSet split = new LongOpenHashSet();
            var asked = view.plan(null, 0, 200, 0, 0, 0, 0, 0, 2, world, k -> false,
                    budget, split, null, FarZoom.Motion.STILL, TH_H, TH_V, null);
            assertTrue(asked.size() <= budget);
            assertEquals(4 * split.size(), asked.size());
            LongOpenHashSet seen = new LongOpenHashSet();
            for (long k : asked) {
                assertTrue(seen.add(k));
                if (Far.level(k) + 1 < Far.MAX_LEVEL)
                    assertTrue(seen.contains(Far.key(Far.level(k) + 1, Far.x(k) >> 1, Far.z(k) >> 1)));
            }
            if (budget < 12000) continue;
            assertTrue(split.contains(Far.key(1, 0, Far.column(976, 1))));
            for (long key : split) {
                int l = Far.level(key), x = Far.x(key), z = Far.z(key);
                if (l == Far.MAX_LEVEL) continue;
                for (int offset : new int[]{-1, 1}) {
                    assertTrue(split.contains(Far.key(l + 1, (x + offset) >> 1, z >> 1)));
                    assertTrue(split.contains(Far.key(l + 1, x >> 1, (z + offset) >> 1)));
                }
            }
        }
    }

    private static void addAncestorChain(LongOpenHashSet set, int startLevel, int cx, int cz) {
        for (int level = startLevel, x = cx, z = cz; level <= Far.MAX_LEVEL; level++, x >>= 1, z >>= 1) {
            set.add(Far.key(level, x, z));
        }
    }

    @Test void foregroundAndUnoccludedBackgroundBothSharpenWhileOccludedValleyIsSkipped() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 192.0;
            // Foreground ridge at z=[256, 320) cresting at eye height y=120, deep occluded valley z=[320, 1800) at y=30,
            // and unoccluded background mountain z=[1800, 2400) rising to y=260.
            FarZoom.Held held = terrain((bx, bz) -> {
                if (bz >= 256 && bz < 320 && Math.abs(bx) < 400) return 120.0;
                if (bz >= 1800 && bz < 2400 && Math.abs(bx) < 800) return 260.0;
                return 30.0;
            });
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 120, 0, 90, 0.0F, 0.0F, null);
            assertNotNull(view);
            LongOpenHashSet split = new LongOpenHashSet();
            LongArrayList asked = view.plan(null, 0, 120, 0, 0.0F, 0.0F, 0, 0, 3, held, key -> false,
                    FarZoom.MAX_COLUMNS, split, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);

            assertEquals(12000, FarZoom.MAX_COLUMNS);
            assertFalse(asked.isEmpty());
            // Foreground ridge (z=256..288 -> L1 cz=8) sharpens to L0.
            assertTrue(split.contains(Far.key(1, 0, Far.column(272, 1))),
                    "foreground ridge right in front of background mountain must sharpen to L0");
            // Unoccluded background mountain (z=1800..1832 -> L1 cz=56) ALSO sharpens to L0 simultaneously.
            assertTrue(split.contains(Far.key(1, 0, Far.column(1824, 1))),
                    "unoccluded background mountain behind foreground ridge must sharpen to L0");
            // Deep valley hidden behind the foreground ridge (z=1000 -> L1 cz=31) is occluded and skipped.
            assertFalse(split.contains(Far.key(1, 0, Far.column(1000, 1))),
                    "occluded valley behind foreground ridge must not waste L0 splits");
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    @Test void noForegroundDeadBandRightOutsideNearChunks() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 192.0;
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 100, 0, 40, 0.0F, 0.0F, null);
            assertNotNull(view);
            FarZoom.Box ground = new FarZoom.Box() {
                @Override public double lowY() { return 90; }
                @Override public double highY() { return 110; }
                @Override public double voxel() { return 2; }
            };
            // L1 column cz=6 (z=192..224, center 208) and cz=7 (z=224..256, center 240) sit right outside nearBlocks=192.
            assertTrue(view.refined(1, 0, 6, ground), "L1 column right outside nearBlocks=192 must split to L0");
            assertTrue(view.refined(1, 0, 7, ground), "L1 column at 224..256 must not suffer foreground dead-band");
            // L1 column cz=4 (z=128..160, center 144, far edge 160 < 184) lies wholly inside near chunks -> stays excluded.
            assertFalse(view.refined(1, 0, 4, ground), "L1 column wholly inside near chunks stays excluded");

            // End-to-end plan also splits foreground cliff at z=208..240 right outside nearBlocks=192 to L0.
            FarZoom.Held held = terrain((bx, bz) -> (bz >= 208 && bz < 240 && Math.abs(bx) < 200) ? 105.0 : 20.0);
            LongOpenHashSet split = new LongOpenHashSet();
            view.plan(null, 0, 100, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, split, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(split.contains(Far.key(1, 0, Far.column(224, 1))),
                    "ray-planned foreground terrain at 224m outside nearBlocks=192 must split to L0");
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    @Test void safeAreaAndAllFourPanLeadDirectionsPreSharpenLeadingEdgeOnly() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 0.0;
            // Horizontal probes at z=[960, 1024), eye at (0, 200, 0), yaw=0 (+Z), pitch=0:
            // At z=992: core half-width = 123.5m, 1.40x safe area = 172.9m, 2.05x pan-led = 253.2m.
            // Safe-area pillar at x=[144, 176) (u~+1.29, inside 1.40x).
            // Leading/trailing horizontal pillars at x=[-240, -208) (u~-1.81) and x=[+208, +240) (u~+1.81).
            FarZoom.Held horizTerrain = terrain((bx, bz) -> {
                if (bz >= 960 && bz < 1024) {
                    if (bx >= 144 && bx < 176) return 220.0;
                    if (bx >= -240 && bx < -208) return 220.0;
                    if (bx >= 208 && bx < 240) return 220.0;
                }
                return Double.NEGATIVE_INFINITY;
            });
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 200, 0, 200, 0.0F, 0.0F, null);
            assertNotNull(view);

            long safeCol = Far.key(1, Far.column(160, 1), Far.column(992, 1));
            long negUCol = Far.key(1, Far.column(-224, 1), Far.column(992, 1));
            long posUCol = Far.key(1, Far.column(224, 1), Far.column(992, 1));

            LongOpenHashSet stillSplit = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, horizTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, stillSplit, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(stillSplit.contains(safeCol), "base 1.40x safe area sharpens outside core [-1..+1]");
            assertFalse(stillSplit.contains(negUCol), "outside 1.40x safe area is not sharpened while still");
            assertFalse(stillSplit.contains(posUCol), "outside 1.40x safe area is not sharpened while still");

            // +yawRate turns clockwise toward -X (-right = -u).
            LongOpenHashSet yawPosSplit = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, horizTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, yawPosSplit, null, new FarZoom.Motion(0, 0, 0, +40.0F, 0.0F), TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(yawPosSplit.contains(negUCol), "+yawRate must pre-sharpen leading -u (-X) edge");
            assertFalse(yawPosSplit.contains(posUCol), "+yawRate must NOT expand trailing +u (+X) edge");

            // -yawRate turns counter-clockwise toward +X (+right = +u).
            LongOpenHashSet yawNegSplit = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, horizTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, yawNegSplit, null, new FarZoom.Motion(0, 0, 0, -40.0F, 0.0F), TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(yawNegSplit.contains(posUCol), "-yawRate must pre-sharpen leading +u (+X) edge");
            assertFalse(yawNegSplit.contains(negUCol), "-yawRate must NOT expand trailing -u (-X) edge");

            // At z=800, foreground wall covering x in [0, 96) with top=282 blocks all still rays (v <= +1.45) aimed at [32, 64) at z=1200.
            // Behind it at z=1200, tall cliff rises to y=350 (v = (350-200)/(1200*0.07002) = +1.785 -> ONLY hit when pitchRate < 0 expands +v!).
            // And for -v: at z=992, x in [-64, -32), terrace top=76 -> ray at v=-1.40 is at y=200 - 1.40*69.5 = 102.7 (well above 76+6!),
            // whereas ray at v=-1.95 is at y=200 - 1.95*69.5 = 64.5 <= 76 - 2 (solid hit when pitchRate > 0 expands -v!).
            FarZoom.Held vertTerrain = terrain((bx, bz) -> {
                if (bx >= -64 && bx < -32 && bz >= 960 && bz < 1024) return 76.0;
                if (bx >= 0 && bx < 96 && bz >= 784 && bz < 816) return 282.0;
                if (bx >= 32 && bx < 64 && bz >= 1184 && bz < 1248) return 350.0;
                return Double.NEGATIVE_INFINITY;
            });
            long lowCol = Far.key(1, Far.column(-48, 1), Far.column(992, 1));
            long highCol = Far.key(1, Far.column(48, 1), Far.column(1216, 1));

            LongOpenHashSet vStill = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, vertTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, vStill, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertFalse(vStill.contains(lowCol), "terrace below -1.40x is not hit while still");
            assertFalse(vStill.contains(highCol), "peak above +1.45x behind wall is not hit while still");

            // +pitchRate looks DOWN -> expands -v -> hits lowCol, not highCol!
            LongOpenHashSet pitchDown = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, vertTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, pitchDown, null, new FarZoom.Motion(0, 0, 0, 0.0F, +30.0F), TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(pitchDown.contains(lowCol), "+pitchRate (looking down) must pre-sharpen leading -v (down) edge");
            assertFalse(pitchDown.contains(highCol), "+pitchRate must NOT expand trailing +v (up) edge");

            // -pitchRate looks UP -> expands +v -> hits highCol, not lowCol!
            LongOpenHashSet pitchUp = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, vertTerrain, key -> false,
                    FarZoom.MAX_COLUMNS, pitchUp, null, new FarZoom.Motion(0, 0, 0, 0.0F, -30.0F), TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(pitchUp.contains(highCol), "-pitchRate (looking up) must pre-sharpen leading +v (up) edge");
            assertFalse(pitchUp.contains(lowCol), "-pitchRate must NOT expand trailing -v (down) edge");
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    @Test void lateralEyeParallaxLeadPreSharpensTerrainDisoccludingBehindWall() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 0.0;
            // Foreground tall wall at z=[240, 272), x <= +28 blocks sight from (0, 120, 0) to target pillar at x=[0, 32), z=[576, 640).
            // Strafing toward +X (+120 blocks/s -> leadEyeX = +42) peeks past x=+28 and hits the target pillar!
            FarZoom.Held held = terrain((bx, bz) -> {
                if (bz >= 240 && bz < 272 && bx <= 28 && bx >= -400) return 260.0;
                if (bz >= 576 && bz < 640 && bx >= 0 && bx < 32) return 140.0;
                return Double.NEGATIVE_INFINITY;
            });
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 120, 0, 120, 0.0F, 0.0F, null);
            assertNotNull(view);
            long targetCol = Far.key(1, Far.column(16, 1), Far.column(608, 1));

            LongOpenHashSet stillSplit = new LongOpenHashSet();
            view.plan(null, 0, 120, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, stillSplit, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertFalse(stillSplit.contains(targetCol), "occluded pillar behind wall is not sharpened while stationary");

            LongOpenHashSet movingSplit = new LongOpenHashSet();
            view.plan(null, 0, 120, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, movingSplit, null, new FarZoom.Motion(120.0, 0.0, 0.0, 0.0F, 0.0F), TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(movingSplit.contains(targetCol), "lateral parallax lead must pre-sharpen disoccluding terrain");
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    @Test void edgeHysteresisRetainsBetweenSafeAreaAnd165xUnlessHiddenOrPast() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 0.0;
            // One visible column straight ahead so rayMode activates, plus two edge columns at z=[960, 992):
            // At z=992: 1.40x safe area = 172.9m, 1.65x hysteresis = 203.8m.
            // nearEdge at x=[192, 224) (strictly past 1.40x, intersects 1.65x) and farOutside at x=[288, 320) (past 1.65x).
            FarZoom.Held held = terrain((bx, bz) -> {
                if (bz >= 960 && bz < 992 && bx >= -32 && bx < 32) return 220.0;
                if (bz >= 960 && bz < 992 && bx >= 192 && bx < 224) return 220.0;
                if (bz >= 960 && bz < 992 && bx >= 288 && bx < 320) return 220.0;
                return Double.NEGATIVE_INFINITY;
            });
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 200, 0, 200, 0.0F, 0.0F, null);
            assertNotNull(view);
            int nearCx = Far.column(200, 1), farCx = Far.column(300, 1), cz = Far.column(976, 1);
            long nearEdge = Far.key(1, nearCx, cz);
            long farOutside = Far.key(1, farCx, cz);

            // Without previousSplit, neither edge column is split.
            LongOpenHashSet fresh = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, fresh, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertFalse(fresh.contains(nearEdge));
            assertFalse(fresh.contains(farOutside));

            // With previousSplit containing both branches: nearEdge is retained, farOutside is dropped.
            LongOpenHashSet previous = new LongOpenHashSet();
            addAncestorChain(previous, 1, nearCx, cz);
            addAncestorChain(previous, 1, farCx, cz);
            LongOpenHashSet retained = new LongOpenHashSet();
            view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, retained, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, previous);
            assertTrue(retained.contains(nearEdge), "previousSplit inside 1.65x hysteresis frustum must be retained");
            assertFalse(retained.contains(farOutside), "previousSplit past 1.65x frustum must be dropped");

            // When horizon hides nearEdge behind a nearer tall ridge (within the 256..512 band), hysteresis drops it cleanly.
            FarZoom.Horizon occluding = view.horizon();
            occluding.add(64.0, 300.0, 200.0, 500.0, 2.0);
            occluding.finish();
            assertTrue(occluding.hidden(208.0, 976.0, 16.0, 224.0), "occluder must hide nearEdge in Horizon");
            LongOpenHashSet hiddenRetained = new LongOpenHashSet();
            view.plan(occluding, 0, 200, 0, 0.0F, 0.0F, 0, 0, 2, held, key -> false,
                    FarZoom.MAX_COLUMNS, hiddenRetained, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, previous);
            assertFalse(hiddenRetained.contains(nearEdge), "hysteresis must drop columns hidden by horizon");
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }

    @Test void neighborContinuityPreventsTwoLevelCliffsAndEmptySkyFallsBackCleanly() {
        int prevFinest = FarZoom.finest;
        double prevNear = FarZoom.nearBlocks;
        try {
            FarZoom.finest = Far.FINEST_LEVEL;
            FarZoom.nearBlocks = 0.0;
            // Narrow single pillar at z=[960, 992), x=[0, 32) surrounded by void -> sharpens to L0 and forces 1-step neighbor ramp.
            FarZoom.Held held = terrain((bx, bz) -> (bz >= 960 && bz < 992 && bx >= 0 && bx < 32) ? 220.0 : Double.NEGATIVE_INFINITY);
            FarZoom view = FarZoom.at(ZOOM, SPREAD, WIDE, false, 0.0F, 0, 200, 0, 200, 0.0F, 0.0F, null);
            assertNotNull(view);
            int outer = 2;
            LongOpenHashSet split = new LongOpenHashSet();
            LongArrayList asked = view.plan(null, 0, 200, 0, 0.0F, 0.0F, 0, 0, outer, held, key -> false,
                    FarZoom.MAX_COLUMNS, split, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertTrue(asked.size() <= FarZoom.MAX_COLUMNS);
            assertTrue(split.contains(Far.key(1, 0, Far.column(976, 1))));

            // Verify 1-step quadtree neighbor invariant: for every split column at level L, every cardinal neighbor at L
            // inside the outer square has its parent at L+1 in split (no L-1 meeting L+1 cliff!).
            for (var it = split.iterator(); it.hasNext(); ) {
                long key = it.nextLong();
                int level = Far.level(key);
                if (level >= Far.MAX_LEVEL) continue;
                int cx = Far.x(key), cz = Far.z(key);
                for (int dir = 0; dir < 4; dir++) {
                    int nx = cx + (dir == 0 ? -1 : dir == 1 ? 1 : 0);
                    int nz = cz + (dir == 2 ? -1 : dir == 3 ? 1 : 0);
                    int px = nx >> 1, pz = nz >> 1, pLevel = level + 1;
                    int shift = Far.MAX_LEVEL - pLevel;
                    if (Math.abs(px >> shift) > outer || Math.abs(pz >> shift) > outer) continue;
                    assertTrue(split.contains(Far.key(pLevel, px, pz)),
                            "neighbor (" + level + "," + nx + "," + nz + ") of split (" + level + "," + cx + "," + cz + ") must have split parent");
                }
            }

            // Empty sky (no ray hits) falls back cleanly without throwing.
            FarZoom.Held emptySky = terrain((bx, bz) -> Double.NEGATIVE_INFINITY);
            LongOpenHashSet skySplit = new LongOpenHashSet();
            LongArrayList skyAsked = view.plan(null, 0, 200, 0, 0.0F, -45.0F, 0, 0, 1, emptySky, key -> false,
                    FarZoom.MAX_COLUMNS, skySplit, null, FarZoom.Motion.STILL, TAN_HALF_H, TAN_HALF_V, null);
            assertNotNull(skyAsked);
        } finally {
            FarZoom.finest = prevFinest;
            FarZoom.nearBlocks = prevNear;
        }
    }
}
