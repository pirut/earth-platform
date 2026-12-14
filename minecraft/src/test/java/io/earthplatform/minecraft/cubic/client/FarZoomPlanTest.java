package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a zoomed view asks for (see {@link FarZoom#plan}): open, flat ground at Y 64 with every column held, the
 * camera 36 blocks over it looking at a spot straight ahead, on a 16:9 screen with the game's 70 degree view; the
 * default far detail (11) and sharpness (Fast), and a render distance of 12 chunks. Flat open ground seen low is the
 * most a view can hold: all of it out to the horizon lies within a degree of the spot.
 */
class FarZoomPlanTest {
    private static final double SPREAD = Math.tan(Math.toRadians(35)) * Math.hypot(16 / 9.0, 1), WIDE = 16 / 9.0;
    private static final double EYE = 36;

    private record Flat(double voxel) implements FarZoom.Box {
        @Override public double lowY() { return 64; }
        @Override public double highY() { return 65; }
    }

    private record Planned(FarZoom view, LongArrayList asked, LongOpenHashSet split) {}

    @BeforeEach void blocks() {
        FarZoom.finest = Far.FINEST_LEVEL;
        FarZoom.nearBlocks = 12 * 16;
    }

    @AfterEach void reset() { FarZoom.finest = Far.MIN_LEVEL; }

    private static Planned plan(double zoom, double distance) {
        float pitch = (float) Math.toDegrees(Math.atan(EYE / distance));
        FarZoom view = FarZoom.at(zoom, SPREAD, WIDE, false, 0, 0, 64 + EYE, 0, EYE, 0, pitch, null);
        LongOpenHashSet split = new LongOpenHashSet();
        int outer = Far.outer(), hole = Far.hole();
        LongArrayList asked = view.plan(null, 0, 64 + EYE, 0, 0, pitch, 0, 0, outer, (level, x, z) -> new Flat(Far.voxel(level)),
                key -> Far.kept(key, 0, 0, Far.MIN_LEVEL, hole, outer), FarZoom.MAX_COLUMNS, split);
        return new Planned(view, asked, split);
    }

    /** The level the zoomed view draws the ground at the spot with. */
    private static int reached(Planned planned, double distance) {
        for (int level = Far.MAX_LEVEL; level > Far.FINEST_LEVEL; level--) {
            int x = Far.column(0, level), z = Far.column((int) distance, level);
            if (!Far.refined(level, x, z, 0, 0) && !planned.split.contains(Far.key(level, x, z))) return level;
        }
        return Far.FINEST_LEVEL;
    }

    @Test void theSpotLookedAtComesDownToItsBlocks() {
        StringBuilder table = new StringBuilder();
        for (double zoom : new double[] {4, 10, 30, 80}) for (double distance : new double[] {1000, 8000, 50000}) {
            Planned planned = plan(zoom, distance);
            int level = reached(planned, distance);
            // How many pixels one of its voxels spans through the zoom on a 1080p screen.
            double pixels = Far.voxel(level) / distance * zoom * 540 / Math.tan(Math.toRadians(35));
            // How far down the requests the spot's own column comes, and how many of each level are asked before it.
            long spot = Far.key(level, Far.column(0, level), Far.column((int) distance, level));
            int at = planned.asked.indexOf(spot);
            int[] before = new int[Far.MAX_LEVEL + 1];
            for (int i = 0; i < Math.max(0, at); i++) before[Far.level(planned.asked.getLong(i))]++;
            table.append(String.format(Locale.ROOT, "ZOOM_REACH %3.0fx at %5.0f m: level %d, %3d-block voxels (%.1f px), %d columns; the spot's is request %d, after %s%n",
                    zoom, distance, level, Far.voxel(level), pixels, planned.asked.size(), at, java.util.Arrays.toString(before)));
        }
        System.out.print(table);
        assertEquals(0, reached(plan(10, 1000), 1000), table::toString);
        assertEquals(0, reached(plan(10, 8000), 8000), table::toString);
        assertEquals(0, reached(plan(30, 8000), 8000), table::toString);
        assertTrue(reached(plan(10, 50000), 50000) <= 3, table::toString);
        assertEquals(0, reached(plan(80, 50000), 50000), table::toString);
    }

    @Test void bothSidesOfTheCrosshairBoundaryArriveInTheFirstBurst() {
        for (int sign : new int[]{-1, 1}) {
            float pitch = (float) Math.toDegrees(Math.atan(EYE / 8000));
            float yaw = sign == 1 ? 0 : 180;
            FarZoom view = FarZoom.at(80, SPREAD, WIDE, false, 0, 0, 100, 0, EYE, yaw, pitch, null);
            int outer = Far.outer(), hole = Far.hole();
            var asked = view.plan(null, 0, 100, 0, yaw, pitch, 0, 0, outer,
                    (l, x, z) -> l == Far.MAX_LEVEL ? new Flat(Far.voxel(l)) : null,
                    k -> Far.kept(k, 0, 0, Far.MIN_LEVEL, hole, outer), 192, new LongOpenHashSet());
            assertTrue(asked.size() <= 192);
            assertEquals(asked.size(), new LongOpenHashSet(asked).size());
            for (int x : new int[]{-1, 0}) for (int z : new int[]{7777, 7999, 8000}) {
                long key = Far.key(0, Far.column(x, 0), Far.column(z * sign, 0));
                assertTrue(asked.contains(key), "missing x=" + x + " z=" + z * sign);
            }
        }
    }

    /**
     * Eye at Y 74 over flat ground whose top is Y 65, looking slightly down at a spot 2 km off: the view's culling
     * rounds the camera to Y 64, under the ground, and a trace from there met the ground 16 blocks out.
     */
    @Test void theSpotIsWhereTheLookMeetsTheGroundFromTheEyeItself() {
        double eye = 74, distance = 2000;
        float pitch = (float) Math.toDegrees(Math.atan((eye - 65) / distance));
        FarZoom view = FarZoom.at(10, SPREAD, WIDE, false, 0, 0, eye, 0, eye - 65, 0, pitch, null);
        assertEquals(64, view.y, "the view's own camera is rounded under the ground");
        double ly = -Math.sin(Math.toRadians(pitch)), lz = Math.cos(Math.toRadians(pitch));
        double target = FarZoom.target((level, x, z) -> new Flat(Far.voxel(level)), Far.outer(), 0, eye, 0, 0, ly, lz);
        assertEquals(distance, target, distance * 0.05, "met where the look comes down to the ground");
    }

    /** Turning a fiftieth of a degree, as a hand on the mouse does holding still, splits the same columns, so the far terrain is not walked again. */
    @Test void aTinyPanSplitsTheSameColumns() {
        double eye = 64 + EYE, distance = 1000;
        float pitch = (float) Math.toDegrees(Math.atan(EYE / distance));
        FarZoom view = FarZoom.at(10, SPREAD, WIDE, false, 0, 0, eye, 0, EYE, 0, pitch, null);
        int outer = Far.outer(), hole = Far.hole();
        LongOpenHashSet[] splits = {new LongOpenHashSet(), new LongOpenHashSet()};
        float[] yaws = {0, 0.02F};
        for (int i = 0; i < 2; i++)
            view.plan(null, 0, eye, 0, yaws[i], pitch, 0, 0, outer, (level, x, z) -> new Flat(Far.voxel(level)),
                    key -> Far.kept(key, 0, 0, Far.MIN_LEVEL, hole, outer), FarZoom.MAX_COLUMNS, splits[i]);
        assertEquals(splits[0], splits[1]);
    }

    /** A ridge in a column beside the ray, higher than the ray, does not stop it: the ground under the ray counts. */
    @Test void aRidgeBesideTheRayDoesNotStopIt() {
        FarZoom.Box ridged = new FarZoom.Box() {
            @Override public double lowY() { return 64; }
            @Override public double highY() { return 200; }
            @Override public double voxel() { return 1; }
            @Override public double topAt(int x, int z) { return x > 4 ? 200 : 65; }
        };
        double eye = 74, distance = 2000;
        float pitch = (float) Math.toDegrees(Math.atan((eye - 65) / distance));
        double ly = -Math.sin(Math.toRadians(pitch)), lz = Math.cos(Math.toRadians(pitch));
        double target = FarZoom.target((level, x, z) -> ridged, Far.outer(), 0, eye, 0, 0, ly, lz);
        assertEquals(distance, target, distance * 0.05);
    }

    @Test void itStaysWithinItsBudgetAndAsksForEachColumnAfterTheOneItSplits() {
        for (double zoom : new double[] {10, 80}) {
            Planned planned = plan(zoom, 8000);
            assertTrue(planned.asked.size() <= FarZoom.MAX_COLUMNS);
            LongOpenHashSet before = new LongOpenHashSet();
            int outer = Far.outer(), hole = Far.hole();
            for (long key : planned.asked) {
                long parent = Far.key(Far.level(key) + 1, Far.x(key) >> 1, Far.z(key) >> 1);
                assertTrue(planned.split.contains(parent), "asked only under a column the view splits");
                assertTrue(Far.kept(parent, 0, 0, Far.MIN_LEVEL, hole, outer) || before.contains(parent), "a column comes after the one it splits");
                before.add(key);
            }
        }
    }

    @Test void blockColumnsOnlyPastTheGamesOwnBlocks() {
        Planned planned = plan(10, 1000);
        for (long key : planned.asked) {
            if (Far.level(key) != Far.FINEST_LEVEL) continue;
            double cx = (Far.x(key) + 0.5) * Far.width(0), cz = (Far.z(key) + 0.5) * Far.width(0);
            assertTrue(Math.hypot(cx, cz) > FarZoom.nearBlocks, "no block-sized far column under the game's own blocks");
        }
    }

    @Test void withoutBlockColumnsItStopsAtLevelOne() {
        FarZoom.finest = Far.MIN_LEVEL;
        Planned planned = plan(10, 1000);
        for (long key : planned.asked) assertTrue(Far.level(key) >= Far.MIN_LEVEL);
        assertEquals(Far.MIN_LEVEL, reached(planned, 1000));
    }

    @Test void coldViewRequestsBothSightlinePathsInTheFirst64Slots() {
        var window = new Far.Window(0, 0, Far.MIN_LEVEL, Far.hole(), Far.outer());
        for (int distance : new int[] {8000, 50000}) for (float yaw : new float[] {0, 180, 12.321F}) {
            float pitch = (float) Math.toDegrees(Math.atan(EYE / Math.abs(distance)));
            FarZoom view = FarZoom.at(80, SPREAD, WIDE, false, 0, 0, 100, 0, EYE, yaw, pitch, null);
            var aim = new LongArrayList();
            var seen = view.plan(null, 0, 100, 0, yaw, pitch, 0, 0, Far.outer(),
                    (l, x, z) -> l == Far.MAX_LEVEL ? new Flat(Far.voxel(l)) : null,
                    window::contains, 12000, new LongOpenHashSet(), null,
                    FarZoom.Motion.STILL, view.tanHalfH(), view.tanHalfV(), null, aim);
            var pending = seen.clone();
            window.forEach(key -> { if (Far.level(key) < Far.MAX_LEVEL) pending.add(key); });
            var before = new LongOpenHashSet(pending);
            FarFocus.from(seen, aim).promote(pending);
            assertEquals(before, new LongOpenHashSet(pending));
            // At a grazing angle, rounding a height by a single block shifts the
            // hit hundreds of metres. Include both the top and bottom of that block.
            for (double d : new double[] {distance, distance * (EYE - 1) / EYE}) {
                int x = (int) Math.floor(-d * Math.sin(Math.toRadians(yaw)) + 1e-8);
                int z = (int) Math.floor(d * Math.cos(Math.toRadians(yaw)) + 1e-8);
                for (int l = 0; l < Far.MAX_LEVEL; l++) for (int q = 0; q < 4; q++) {
                    long key = Far.key(l, (Far.column(x, l) & ~1) + (q & 1), (Far.column(z, l) & ~1) + (q >> 1));
                    int i = pending.indexOf(key);
                    assertTrue(i >= 0 && i < 64, "distance " + distance + ", level " + l + ", position " + i);
                }
            }
        }
    }
}
