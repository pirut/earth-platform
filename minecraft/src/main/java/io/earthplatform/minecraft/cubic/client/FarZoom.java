package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.PriorityQueue;
import javax.annotation.Nullable;

/**
 * Where far terrain sharpens for a zoomed view (a spyglass, a zoom mod, a narrow field of view). The
 * levels are rings around the player, chosen by distance alone, so zoomed in on a mountain 8 km off
 * its coarse level 4 and 5 voxels filled the screen, ten times as big as they looked unzoomed,
 * seams and all. Zoomed, a column in the view splits into its finer level out to the zoom times as
 * far as the player's own rings reach (see {@link #refined}): through the zoom every level then
 * looks the size it does unzoomed, and meets the next at the same small seam, all across the view.
 * Only the columns in the zoomed view count (see {@link #inView}); unzoomed nothing changes.
 *
 * <p>An earlier try gave the ground the look met a second middle of its own, as a player standing
 * there would have. Its rings cut across the view wherever the ground came nearer or went farther
 * than that one spot, so levels four apart met in plain sight, with tall walls between them.
 *
 * <p>Everything here is rounded (the zoom to half steps of two, the camera to {@link #CAMERA}
 * blocks, the look to a quarter of the view), so the walk, which depends on it, is walked again only
 * when it changes that much, not every frame of a zoom mod's smooth zoom or a slow pan; the cone is
 * that much wider than the view to cover it.
 *
 * <p>Two things draw the view somewhere other than where the player looks, and each widens it while it
 * holds. While the player walks, the game's view bobbing tips the view up to {@link #BOB_PITCH} and
 * rolls it up to {@link #BOB_ROLL} (see {@link #bobs}); at a narrow view that is a share of the screen,
 * so while it can, the view is wider by as much, and still it is not followed step by step. Under the
 * Earth's curve (see {@link EarthView}) ground is drawn lower than it lies, so a column counts as far
 * down as it can be drawn, as the renderer culls it.
 */
final class FarZoom {
    /** The least zoom that sharpens: a sprinting or dynamic field of view zooms out, so this is well clear of them. */
    static final double MIN = 1.6;
    /**
     * The most zoom it counts, and the narrowest view whose cone it follows: enough for a zoom mod's
     * narrowest view (Zume's is a 1 degree field of view, about 80 times). At 32, the most it once
     * counted, such a view asked for the ground in a 32x view's cone, two and a half times as wide
     * each way as what it shows: looking from Mount Rainier at the Goat Rocks 56 km off, 7,428
     * columns where its own wants 4,012, and the view took twice as long to sharpen. Where the
     * columns pass {@link #MAX_COLUMNS}, less of the zoom counts, as before.
     */
    static final double MAX = 128.0;
    /** The most columns asked for a zoomed view at once, on top of the player's own; {@code -Dearthplatform.far.zoomColumns} sets fewer or more. */
    static final int MAX_COLUMNS = Math.max(1, Integer.getInteger("earthplatform.far.zoomColumns", 12000));
    /**
     * The most zoom counted, in half steps of two (see {@link #steps}): all of {@link #MAX} unless
     * {@code -Dearthplatform.far.zoomSteps} sets fewer. The view's cone follows the view's own zoom,
     * which is rounded down to a half step of two and capped at {@link #MAX}, not what this counts.
     */
    static final int MAX_STEPS = Math.clamp(Integer.getInteger("earthplatform.far.zoomSteps", 14), 1, 14);
    /** Blocks the camera's position is rounded to. */
    private static final int CAMERA = 32;
    /**
     * The most the game's view bobbing tips the view up or down and rolls it, in radians: its pitch is
     * at most {@code 5 * bob} degrees and its roll at most {@code 3 * bob}, and the walking bob a
     * player has (see {@code Player#aiStep}) is at most 0.1.
     */
    private static final double BOB_PITCH = Math.toRadians(0.5), BOB_ROLL = Math.toRadians(0.3);
    /**
     * The least walking bob that counts: it dies away by a factor of 0.6 each tick after a player stops
     * and is never quite zero, but at this its pitch (a fortieth of a degree) is inside what the look's
     * rounding leaves spare, even at the narrowest view.
     */
    private static final float BOB_MIN = 0.005F;
    /**
     * The ticks the view keeps counting as bobbing after the bob last was above {@link #BOB_MIN}, about a
     * second. A jump's bob dies away within six ticks and comes back on landing, which would change the
     * view, and walk it again, twice a jump; a longer hold only widens the view.
     */
    static final int BOB_HOLD = 20;
    /**
     * How much sharper a zoomed view draws far terrain than the same ground looks unzoomed: each level's middle
     * reaches this many times further than the zoom alone would take it. At 1 a zoomed view only kept each voxel
     * the size it looks unzoomed, four or five pixels across on a 1080p screen at the default sharpness, so zooming
     * in never showed the ground as it is; at 2 a voxel is about two pixels across, so a block is a pixel or more
     * only where it is drawn as one: through a spyglass (10 times), single blocks out to 7 km. {@code -Dearthplatform.far.zoomSharpness} sets it (1 to 8); the column budget
     * ({@link #MAX_COLUMNS}) still caps what a view asks for, counting less of the zoom where it would pass it.
     */
    static final double SHARPER = Math.clamp(Double.parseDouble(System.getProperty("earthplatform.far.zoomSharpness", "2.5")), 1, 8);
    /**
     * The finest level a zoomed view splits columns into: {@link Far#FINEST_LEVEL}, single blocks, where the
     * server makes them, else {@link Far#MIN_LEVEL}. Render thread.
     */
    static volatile int finest = Far.MIN_LEVEL;
    /**
     * Blocks round the camera that the game's own blocks fill: block-sized far columns start past them, as
     * the finer level there would only be drawn under the blocks themselves. Set by the renderer each plan.
     */
    static volatile double nearBlocks;
    /** The factor the Earth's curve is rounded up by, so that it is not walked again as the camera goes north or south. */
    private static final double CURVE_STEP = 1.25;

    /** The zoom, rounded down to a power of the square root of two. */
    final double zoom;
    /** The camera's block position and height over the ground, rounded to {@link #CAMERA} blocks. */
    final int x, y, z, height;
    /**
     * The look's yaw and pitch in steps of {@link #step} radians, the view's spread in hundredths,
     * and its width over its height in hundredths, or 0 where only the cone round its corners counts.
     */
    private final int yaw, pitch, spreadSteps, zoomSteps, aspectSteps;
    /** The view's own zoom in half steps of two, which the cone follows; {@link #zoomSteps} may count less of it (see {@link #limited}). */
    private final int viewSteps;
    /** Whether the game's view bobbing can be turning the view (see {@link #bobHold}). */
    private final boolean bobbing;
    /** The drop per square block the view is culled for (see {@link EarthView#drop}), rounded up, or 0 on flat ground. */
    private final float curvature;
    /** The look, and the cosine of the cone's half angle. */
    private final double dx, dy, dz, cone;
    /**
     * The four sides of the view, as the normals of the planes through the camera they lie in,
     * pointing out of the view, each widened by the rounding of the look; none where
     * {@link #aspectSteps} is 0 or the view is wider than a half turn.
     */
    private final double[][] sides;

    private FarZoom(int zoomSteps, int x, int y, int z, int height, int yaw, int pitch, int spreadSteps, int viewSteps, int aspectSteps,
            boolean bobbing, float curvature) {
        this.zoomSteps = zoomSteps;
        this.viewSteps = viewSteps;
        this.bobbing = bobbing;
        this.curvature = curvature;
        this.zoom = Math.pow(2, zoomSteps / 2.0);
        this.x = x;
        this.y = y;
        this.z = z;
        this.height = height;
        this.yaw = yaw;
        this.pitch = pitch;
        this.spreadSteps = spreadSteps;
        double half = Math.atan(spreadSteps / 100.0 / Math.pow(2, viewSteps / 2.0)), step = step(half);
        double yawRadians = yaw * step, pitchRadians = pitch * step;
        dx = -Math.sin(yawRadians) * Math.cos(pitchRadians);
        dy = -Math.sin(pitchRadians);
        dz = Math.cos(yawRadians) * Math.cos(pitchRadians);
        cone = Math.cos(Math.min(Math.PI / 2, half + step + (bobbing ? BOB_PITCH : 0)));
        this.aspectSteps = aspectSteps;
        sides = aspectSteps > 0 ? sides(Math.tan(half), aspectSteps / 100.0, step, bobbing, yawRadians, pitchRadians) : new double[0][];
    }

    /**
     * The sides of a view whose corners are {@code corner} (a tangent) from its middle and whose width
     * is {@code aspect} times its height, looking along yaw and pitch: each side's angle from the middle
     * widened by {@code step}, as the look may be that far off. While {@code bobbing}, the view may
     * also be tipped by {@link #BOB_PITCH} either way (the game only ever tips it down, which this does
     * not lean on) and rolled by {@link #BOB_ROLL}: the roll swings each side by that much of how far off
     * the middle the view's corner is across it, the tip's share of which the vertical sides also count.
     */
    private static double[][] sides(double corner, double aspect, double step, boolean bobbing, double yaw, double pitch) {
        double up = corner / Math.sqrt(1 + aspect * aspect), across = up * aspect;
        double wide = Math.atan(across) + step, high = Math.atan(up) + step;
        if (bobbing) {
            double w = wide, h = high;
            wide = w + BOB_ROLL * (h + BOB_PITCH);
            high = h + BOB_PITCH + BOB_ROLL * w;
        }
        if (wide >= Math.PI / 2 || high >= Math.PI / 2) return new double[0][];
        double[] forward = {-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)};
        // The view's right and its up, at right angles to the look and to each other.
        double[] right = {Math.cos(yaw), 0, Math.sin(yaw)};
        double[] top = {right[1] * forward[2] - right[2] * forward[1], right[2] * forward[0] - right[0] * forward[2], right[0] * forward[1] - right[1] * forward[0]};
        double tanWide = Math.tan(wide), tanHigh = Math.tan(high);
        double[][] sides = new double[4][3];
        for (int i = 0; i < 3; i++) {
            sides[0][i] = right[i] - tanWide * forward[i];
            sides[1][i] = -right[i] - tanWide * forward[i];
            sides[2][i] = top[i] - tanHigh * forward[i];
            sides[3][i] = -top[i] - tanHigh * forward[i];
        }
        return sides;
    }

    /** The step the look is rounded to: a quarter of the view's half angle. */
    private static double step(double half) { return half / 4; }

    /** The zoom counted, in half steps of two: each one more about doubles the columns the view wants. */
    int steps() { return zoomSteps; }

    /** The same view counting at most {@code steps} of its zoom (see {@link #steps}). */
    FarZoom limited(int steps) {
        return steps >= zoomSteps ? this : new FarZoom(steps, x, y, z, height, yaw, pitch, spreadSteps, viewSteps, aspectSteps, bobbing, curvature);
    }

    /**
     * Whether the game's view bobbing can be turning the view right now: the option is on and the
     * player's walking bob, this tick's or last's (the view lerps between them), is more than
     * {@link #BOB_MIN}, a twentieth of its most. The view counts as bobbing for a while longer (see {@link #bobHold}).
     */
    static boolean bobs(boolean option, float bob, float previousBob) { return option && Math.max(bob, previousBob) > BOB_MIN; }

    /**
     * The ticks left that the view counts as bobbing, after a tick with this bob and {@code hold} left
     * before it: {@link #BOB_HOLD} while the bob is above the least that counts (see {@link #bobs}),
     * one fewer each quiet tick, and 0 whenever the option is off. The view bobs while this is above 0.
     */
    static int bobHold(boolean option, float bob, float previousBob, int hold) {
        return bobs(option, bob, previousBob) ? BOB_HOLD : option ? Math.max(0, hold - 1) : 0;
    }

    /**
     * The zoomed view, or null unzoomed. {@code zoom} is how much narrower the view is than the game's
     * field of view, {@code spread} the tangent of the angle from the look to the view's corners at
     * that field of view; {@code yaw} and {@code pitch} in degrees as the game has them. The previous
     * one comes back while nothing has changed past its rounding.
     *
     * <p>{@code aspect} is how many times as wide as high the view is, and a column then counts only
     * where it can show inside the view's four sides, not anywhere in the cone round its corners,
     * which on a wide screen took in about twice the ground above and below the view; 0 counts the
     * cone alone. {@code bobbing} is whether the game's view bobbing can be turning the view (see
     * {@link #bobHold}), and {@code curvature} the drop per square block the view is culled for, or 0
     * on flat ground (see {@link EarthView#drop}).
     */
    @Nullable static FarZoom at(double zoom, double spread, double aspect, boolean bobbing, float curvature, double x, double y, double z,
            double height, float yaw, float pitch, @Nullable FarZoom previous) {
        if (!(zoom >= MIN)) return null;
        int zoomSteps = (int) Math.floor(2 * Math.log(Math.min(zoom, MAX)) / Math.log(2));
        int spreadSteps = (int) Math.ceil(spread * 100);
        double step = step(Math.atan(spreadSteps / 100.0 / Math.pow(2, zoomSteps / 2.0)));
        FarZoom zoomed = new FarZoom(Math.min(zoomSteps, MAX_STEPS), round(x), round(y), round(z), round(Math.max(0, height)),
                (int) Math.round(Math.toRadians(yaw) / step), (int) Math.round(Math.toRadians(pitch) / step), spreadSteps, zoomSteps,
                aspect > 0 ? Math.max(1, (int) Math.floor(aspect * 100)) : 0, bobbing, curve(curvature));
        return zoomed.equals(previous) ? previous : zoomed;
    }

    private static int round(double blocks) { return (int) Math.round(blocks / CAMERA) * CAMERA; }

    /** The Earth's curve, rounded up to a power of {@link #CURVE_STEP}: a little more drop than there is, never less. */
    private static float curve(float curvature) {
        return curvature > 0 ? (float) Math.pow(CURVE_STEP, Math.ceil(Math.log(curvature) / Math.log(CURVE_STEP))) : 0;
    }

    /**
     * True for a column the zoomed view draws its next finer level in: up to the zoom times as far from
     * the camera as a level's middle reaches round the player (see {@link Far#refined}), and in the view.
     * {@code column} is the column there when held, whose height bounds where it can show; for one not
     * held, only how far off it is counts.
     */
    boolean refined(int level, int cx, int cz, @Nullable Box column) { return refined(level, cx, cz, column, null); }

    /** As {@link #refined(int, int, int, Box)}, and false too for a column the ground nearer the camera hides from it. */
    boolean refined(int level, int cx, int cz, @Nullable Box column, @Nullable Horizon horizon) {
        if (level <= finest) return false;
        int width = Far.width(level);
        // To the column's middle: round the player, a column whose middle is a hole's width off is the
        // last one its level splits, so unzoomed this splits none the player's own levels do not.
        // A column held is as far above or below as its own ground, not the ground under the camera:
        // up high, a mountain top near the camera is near however deep the valley under it. Under the
        // Earth's curve ground above the camera is drawn as low as it can drop, so it is that near;
        // ground below only moves farther.
        double ox = (cx + 0.5) * width - x, oz = (cz + 0.5) * width - z;
        double vertical = column == null ? height : Math.max(0, Math.max(column.lowY() - drop(cx, cz, width) - y, y - column.highY()));
        double flat = Math.sqrt(ox * ox + oz * oz);
        if (Math.max(flat, vertical) > Far.hole(level) * width * zoom * SHARPER) return false;
        // 3D near-reach exclusion: single blocks only outside BOTH horizontal nearBlocks AND vertical near cubes.
        boolean nearHoriz = flat + width * 0.5 < nearBlocks - 8.0;
        boolean nearVert = vertical - CAMERA < Cubic.VERTICAL_RADIUS * 16.0;
        if (level - 1 < Far.MIN_LEVEL && nearHoriz && nearVert) return false;
        if (column == null) return true;
        return inView(cx, cz, width, column.lowY(), column.highY())
                && (horizon == null || !horizon.hidden((cx + 0.5) * width, (cz + 0.5) * width, width / 2.0, column.highY() + 2 * column.voxel()));
    }

    /** A horizon for this view, to be filled with the ground the columns held show (see {@link Horizon}). */
    Horizon horizon() { return new Horizon(); }

    /** Whether a column centered at block {@code cx}, {@code cz} and {@code width} wide can lie in the zoomed view's directions at all, seen from above. */
    boolean across(double cx, double cz, double width) {
        double ox = cx - x, oz = cz - z, distance = Math.sqrt(ox * ox + oz * oz), radius = width * 0.75 + CAMERA;
        if (distance <= radius) return true;
        double flat = Math.sqrt(dx * dx + dz * dz), half = Math.acos(cone);
        // Looking steeply down or up, the cone spans every direction round.
        if (flat <= Math.sin(half)) return true;
        double spread = Math.asin(Math.sin(half) / flat) + Math.asin(radius / distance);
        double along = (ox * dx + oz * dz) / (distance * flat);
        return Math.acos(Math.max(-1, Math.min(1, along))) <= spread;
    }

    /**
     * The ground nearer the camera, as the steepest it rises in each direction round within each
     * distance, so a zoomed view need not sharpen the columns behind a hill: through a zoom the far
     * side of a near ridge is most of what would otherwise be asked for, out to the whole far distance.
     * Every guess here leans toward seeing: the ground counts only as high as the lowest it is in a
     * column, less a couple of that column's voxels, and only in directions it fully covers; a column
     * counts as high as its highest ground, plus as much, in every direction it may reach; and the
     * camera counts as above where it is rounded to.
     */
    final class Horizon {
        /** Directions round, and distances, in powers of two blocks. */
        private static final int BINS = 4096, BANDS = 26;
        private static final double BIN = 2 * Math.PI / BINS;
        /** The steepest ground at each band and direction, from all of it ending nearer than the band begins once {@link #finish}ed. */
        private final float[] steepest = new float[BANDS * BINS];
        private final double eye = y + CAMERA, slack = CAMERA * 0.75;

        private Horizon() { java.util.Arrays.fill(steepest, Float.NEGATIVE_INFINITY); }

        /** Takes in ground no lower than {@code low} across the square {@code width} wide centered at block {@code cx}, {@code cz}, made of voxels {@code voxel} blocks high. */
        void add(double cx, double cz, double width, double low, double voxel) {
            double ox = cx - x, oz = cz - z, distance = Math.sqrt(ox * ox + oz * oz), radius = width / 2;
            double near = distance - radius - slack, far = distance + radius + slack;
            if (near <= 2 * CAMERA) return;
            double ground = low - 2 * voxel - eye, steep = ground / (ground > 0 ? far : near);
            // The circle inside the square, less what the camera's rounding may turn it by.
            double spread = Math.asin(radius / distance) - Math.asin(Math.min(1, slack / distance));
            if (spread <= 0) return;
            double angle = Math.atan2(oz, ox);
            int from = (int) Math.ceil((angle - spread) / BIN), to = (int) Math.floor((angle + spread) / BIN) - 1;
            int band = Math.min(BANDS - 1, 64 - Long.numberOfLeadingZeros((long) Math.ceil(far)));
            for (int bin = from; bin <= to; bin++) {
                int at = band * BINS + Math.floorMod(bin, BINS);
                if (steep > steepest[at]) steepest[at] = (float) steep;
            }
        }

        /** Carries the ground of each band out to all those farther. */
        void finish() {
            for (int band = 1; band < BANDS; band++) for (int bin = 0; bin < BINS; bin++) {
                int at = band * BINS + bin;
                steepest[at] = Math.max(steepest[at], steepest[at - BINS]);
            }
        }

        /** Whether the ground nearer hides all of the square {@code width} wide centered at block {@code cx}, {@code cz}, up to height {@code high}. */
        boolean hidden(double cx, double cz, double width, double high) {
            double ox = cx - x, oz = cz - z, distance = Math.sqrt(ox * ox + oz * oz), radius = width * Math.sqrt(0.5);
            double near = distance - radius - slack, far = distance + radius + slack;
            if (near <= 2 * CAMERA) return false;
            double top = high - eye, steep = top / (top > 0 ? near : far);
            double spread = Math.asin(Math.min(1, (radius + slack) / distance));
            if (spread >= Math.PI / 2) return false;
            double angle = Math.atan2(oz, ox);
            // The band the column begins in holds only ground ending nearer than that band begins.
            int band = Math.min(BANDS - 1, 63 - Long.numberOfLeadingZeros((long) near));
            for (int bin = (int) Math.floor((angle - spread) / BIN), to = (int) Math.floor((angle + spread) / BIN); bin <= to; bin++) {
                if (!(steepest[band * BINS + Math.floorMod(bin, BINS)] > steep)) return false;
            }
            return true;
        }
    }

    /**
     * How far below where it lies the ground of a column can be drawn under the Earth's curve, as far
     * as its farthest corner drops, as the renderer culls it (see FarRenderer#view); 0 on flat ground.
     */
    double drop(int cx, int cz, int width) {
        return EarthView.drop((double) cx * width, (double) (cx + 1) * width, (double) cz * width, (double) (cz + 1) * width, x, z, CAMERA, curvature);
    }

    /** Whether a column's box, between block heights {@code bottom} and {@code top}, can show in the zoomed view. */
    private boolean inView(int cx, int cz, int width, double bottom, double top) {
        // The box reaches down as far as the curve can draw it below where it lies.
        bottom -= drop(cx, cz, width);
        double ox = (cx + 0.5) * width - x, oy = (bottom + top) / 2 - y, oz = (cz + 0.5) * width - z;
        double half = (top - bottom) / 2, radius = Math.sqrt(0.5 * width * width + half * half);
        double distance = Math.sqrt(ox * ox + oy * oy + oz * oz);
        // The camera is rounded, so a column this near may hold it.
        if (distance <= radius + CAMERA) return true;
        double along = (ox * dx + oy * dy + oz * dz) / distance;
        // Within the cone, widened by the angle the column's own size takes up.
        double wider = Math.asin(Math.min(1, (radius + CAMERA) / distance));
        if (Math.acos(Math.max(-1, Math.min(1, along))) > Math.acos(cone) + wider) return false;
        // Inside the four sides, the box grown by how far the camera may be from where it is rounded to.
        double across = width / 2.0 + CAMERA, up = half + CAMERA;
        for (double[] side : sides) {
            if (ox * side[0] + oy * side[1] + oz * side[2] > across * (Math.abs(side[0]) + Math.abs(side[2])) + up * Math.abs(side[1])) return false;
        }
        return true;
    }

    /** How near the middle of the view a column is, as the cosine of its angle from the look: higher is nearer. */
    double central(long key) {
        int level = Far.level(key), width = Far.width(level);
        double ox = (Far.x(key) + 0.5) * width - x, oz = (Far.z(key) + 0.5) * width - z, oy = -height;
        double distance = Math.sqrt(ox * ox + oy * oy + oz * oz);
        return distance == 0 ? 1 : (ox * dx + oy * dy + oz * dz) / distance;
    }

    /** The lowest and highest ground in a column, in blocks, for {@link #refined}. */
    interface Box {
        double lowY();
        double highY();
        /** The height of the voxels the heights were read from, in blocks. */
        double voxel();
        /** The heights of the quarter ({@code dz * 2 + dx}) a finer column covers, for that column until it is held. */
        default Box quarter(int quarter) { return this; }
        /**
         * The top of the ground (or what stands on it) at block {@code x}, {@code z} in the column, or minus infinity
         * where nothing stands there; the column's highest where it is not known finer.
         */
        default double topAt(int x, int z) { return highY(); }
    }

    /** The held column at a level's column x, z as a box, or null where none is held. */
    interface Held { @Nullable Box at(int level, int x, int z); }

    /** Whether the player's own levels keep a column already, so the zoomed view need not ask for it. */
    interface Kept { boolean kept(long key); }

    /**
     * A zoom patch's ring (see {@link ZoomPatch#ring}): columns {@link #near} it come down to the finest level before
     * anything else, so no coarse voxels meet its real blocks, and a column whose finest children the patch draws in
     * full ({@link #covered}) is not split into them.
     */
    interface Ring {
        boolean near(int level, int x, int z);
        boolean covered(int level, int x, int z);
    }

    /** Live camera linear velocity (blocks/s) and angular turn rates (deg/s) for dynamic safe-area lead. */
    record Motion(double velX, double velY, double velZ, float yawRate, float pitchRate) {
        static final Motion STILL = new Motion(0.0, 0.0, 0.0, 0.0F, 0.0F);
    }

    /** Base safe-area multiplier around the core [-1..+1] viewport, pan lead horizon, parallax lead, and edge hysteresis. */
    private static final double SAFE_BASE = 1.40;
    private static final double PAN_LEAD_SECONDS = 0.35;
    private static final double PAN_LEAD_MAX = 0.65;
    private static final double PARALLAX_SPEED_MIN = 4.0;
    private static final double PARALLAX_LEAD_MAX = 48.0;
    private static final double PARALLAX_EDGE = 1.15;
    private static final double HYSTERESIS_FACTOR = 1.65;
    private static final int GRID_U_OUTER = 3, GRID_U_CORE = 19; // 3 + 19 + 3 = 25 horizontal rays
    private static final int GRID_V_OUTER = 2, GRID_V_CORE = 13; // 2 + 13 + 2 = 17 vertical rays
    private static final int PARALLAX_U = 7, PARALLAX_V = 5;

    /** How much coarser the voxels may look at the edge of the view than at its middle once the budget runs out (see {@link #plan}). */
    private static final double EDGE = 4;
    /**
     * The spot the player zooms in on: within this share of the view's half angle (to its corners) of the look, and
     * from two thirds to one and a half times as far as where the look meets the ground. Its columns count
     * {@link #FOCUS_WEIGHT} times as big, so they come down to their sharpest before the rest of the view.
     */
    private static final double FOCUS = Double.parseDouble(System.getProperty("earthplatform.far.zoomFocus", "0.55")), FOCUS_WEIGHT = 3.0, FOCUS_DEPTH = 1.5;

    /**
     * The columns this view asks for past those the player's own levels keep, at most {@code budget} of them,
     * in the order to ask for them; and in {@code split} each column the view draws as its four finer ones,
     * which the walk then splits (and no other).
     */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split) {
        return plan(horizon, eyeX, eyeY, eyeZ, yaw, pitch, topX, topZ, outer, held, kept, budget, split, null);
    }

    /** As above, with a zoom patch's {@code ring} coming first and kept at the finest level (see {@link Ring}). */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split, @Nullable Ring ring) {
        double corner = spreadSteps / 100.0 / Math.pow(2, viewSteps / 2.0);
        double aspect = aspectSteps > 0 ? aspectSteps / 100.0 : 16.0 / 9.0;
        double tanHalfV = corner / Math.sqrt(1.0 + aspect * aspect);
        double tanHalfH = tanHalfV * aspect;
        return plan(horizon, eyeX, eyeY, eyeZ, yaw, pitch, topX, topZ, outer, held, kept, budget, split, ring,
                Motion.STILL, tanHalfH, tanHalfV, null);
    }

    /**
     * Plans zoomed column refinements using screen-space visibility raycasting, solid occlusion, silhouette graze,
     * movement/panning safe areas, edge hysteresis over {@code previousSplit}, and 1-step quadtree neighbor continuity.
     */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split, @Nullable Ring ring,
            @Nullable Motion liveMotion, double tanHalfH, double tanHalfV, @Nullable LongOpenHashSet previousSplit) {
        record Node(long key, Box box, double size) {}
        Motion motion = liveMotion != null ? liveMotion : Motion.STILL;
        if (!(tanHalfH > 1e-6) || !Double.isFinite(tanHalfH) || !(tanHalfV > 1e-6) || !Double.isFinite(tanHalfV)) {
            double corner = spreadSteps / 100.0 / Math.pow(2, viewSteps / 2.0);
            double aspect = aspectSteps > 0 ? aspectSteps / 100.0 : 16.0 / 9.0;
            tanHalfV = corner / Math.sqrt(1.0 + aspect * aspect);
            tanHalfH = tanHalfV * aspect;
        }
        // Exact camera basis from unrounded (yaw, pitch):
        // forward = {-sin(yaw)*cos(pitch), -sin(pitch), cos(yaw)*cos(pitch)}
        // right   = {cos(yaw), 0, sin(yaw)}             -> d(forward)/d(yaw)   = -cos(pitch)*right (+yawRate shifts toward -u)
        // up      = forward x right                     -> d(forward)/d(pitch) = -up               (+pitchRate looks down, toward -v)
        double yawRad = Math.toRadians(yaw), pitchRad = Math.toRadians(pitch);
        double sinY = Math.sin(yawRad), cosY = Math.cos(yawRad);
        double sinP = Math.sin(pitchRad), cosP = Math.cos(pitchRad);
        double fx = -sinY * cosP, fy = -sinP, fz = cosY * cosP;
        double rx = cosY, ry = 0.0, rz = sinY;
        double ux = -sinY * sinP, uy = cosP, uz = cosY * sinP;

        // Safe area: ±1.40 base (+ bob margin when bobbing) asymmetrically led by angular pan velocity.
        double baseU = SAFE_BASE + (bobbing ? Math.min(0.8, (BOB_ROLL * (Math.atan(tanHalfV) + BOB_PITCH)) / tanHalfH) : 0.0);
        double baseV = SAFE_BASE + (bobbing ? Math.min(1.2, (BOB_PITCH + BOB_ROLL * Math.atan(tanHalfH)) / tanHalfV) : 0.0);
        double panU = Math.clamp(-cosP * Math.toRadians(motion.yawRate()) * PAN_LEAD_SECONDS / tanHalfH, -PAN_LEAD_MAX, PAN_LEAD_MAX);
        double panV = Math.clamp(-Math.toRadians(motion.pitchRate()) * PAN_LEAD_SECONDS / tanHalfV, -PAN_LEAD_MAX, PAN_LEAD_MAX);
        double uMin = -baseU + Math.min(0.0, panU);
        double uMax = baseU + Math.max(0.0, panU);
        double vMin = -baseV + Math.min(0.0, panV);
        double vMax = baseV + Math.max(0.0, panV);

        // Cast 25 x 17 primary visibility rays across [uMin..uMax] x [vMin..vMax].
        Long2FloatOpenHashMap visEdge = new Long2FloatOpenHashMap(1024);
        Long2FloatOpenHashMap visDist = new Long2FloatOpenHashMap(1024);
        visEdge.defaultReturnValue(Float.POSITIVE_INFINITY);
        visDist.defaultReturnValue(Float.POSITIVE_INFINITY);
        double reach = (outer + 0.5) * Far.width(Far.MAX_LEVEL);
        double[] us = axisSamples(uMin, uMax, GRID_U_OUTER, GRID_U_CORE);
        double[] vs = axisSamples(vMin, vMax, GRID_V_OUTER, GRID_V_CORE);
        double[] uSteps = axisSteps(us);
        double[] vSteps = axisSteps(vs);
        for (int vi = 0; vi < vs.length; vi++) {
            double v = vs[vi], stepV = vSteps[vi] * tanHalfV;
            double vTan = v * tanHalfV;
            for (int ui = 0; ui < us.length; ui++) {
                double u = us[ui], stepU = uSteps[ui] * tanHalfH;
                double uTan = u * tanHalfH;
                double rdx = fx + uTan * rx + vTan * ux;
                double rdy = fy + uTan * ry + vTan * uy;
                double rdz = fz + uTan * rz + vTan * uz;
                double invLen = 1.0 / Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                double rayAngularStep = Math.max(stepU, stepV);
                double edge = Math.max(Math.abs(u), Math.abs(v));
                castRay(held, reach, eyeX, eyeY, eyeZ, eyeX, eyeY, eyeZ,
                        rdx * invLen, rdy * invLen, rdz * invLen, rayAngularStep, edge, visEdge, visDist);
            }
        }

        // Dynamic eye parallax lead: when moving > 4 blocks/s, cast a sparse 7 x 5 ray set from eyeLead
        // to pre-sharpen terrain disoccluding around foreground obstacles.
        double speed = Math.sqrt(motion.velX() * motion.velX() + motion.velY() * motion.velY() + motion.velZ() * motion.velZ());
        if (speed > PARALLAX_SPEED_MIN) {
            double leadDist = Math.min(speed * PAN_LEAD_SECONDS, PARALLAX_LEAD_MAX);
            double scale = leadDist / speed;
            double leadEyeX = eyeX + motion.velX() * scale;
            double leadEyeY = eyeY + motion.velY() * scale;
            double leadEyeZ = eyeZ + motion.velZ() * scale;
            double pStepU = (2.0 * PARALLAX_EDGE / (PARALLAX_U - 1)) * tanHalfH;
            double pStepV = (2.0 * PARALLAX_EDGE / (PARALLAX_V - 1)) * tanHalfV;
            double pAngularStep = Math.max(pStepU, pStepV);
            for (int vi = 0; vi < PARALLAX_V; vi++) {
                double v = -PARALLAX_EDGE + 2.0 * PARALLAX_EDGE * vi / (PARALLAX_V - 1);
                double vTan = v * tanHalfV;
                for (int ui = 0; ui < PARALLAX_U; ui++) {
                    double u = -PARALLAX_EDGE + 2.0 * PARALLAX_EDGE * ui / (PARALLAX_U - 1);
                    double uTan = u * tanHalfH;
                    double rdx = fx + uTan * rx + vTan * ux;
                    double rdy = fy + uTan * ry + vTan * uy;
                    double rdz = fz + uTan * rz + vTan * uz;
                    double invLen = 1.0 / Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                    double edge = Math.max(1.05, Math.max(Math.abs(u), Math.abs(v)));
                    castRay(held, reach, eyeX, eyeY, eyeZ, leadEyeX, leadEyeY, leadEyeZ,
                            rdx * invLen, rdy * invLen, rdz * invLen, pAngularStep, edge, visEdge, visDist);
                }
            }
        }

        boolean rayMode = !visEdge.isEmpty();
        double hystTanH = Math.max(HYSTERESIS_FACTOR, baseU + 0.25) * tanHalfH;
        double hystTanV = Math.max(HYSTERESIS_FACTOR, baseV + 0.25) * tanHalfV;
        double[][] hystPlanes = rayMode && previousSplit != null && !previousSplit.isEmpty()
                ? frustumPlanes(fx, fy, fz, rx, ry, rz, ux, uy, uz, hystTanH, hystTanV) : null;

        PriorityQueue<Node> queue = new PriorityQueue<>((a, b) -> Double.compare(b.size, a.size));
        java.util.function.BiFunction<Long, Box, Node> node;
        if (rayMode) {
            node = (key, box) -> {
                int level = Far.level(key), width = Far.width(level), cx = Far.x(key), cz = Far.z(key);
                double ox = (cx + 0.5) * width - eyeX, oy = (box.lowY() + box.highY()) * 0.5 - eyeY, oz = (cz + 0.5) * width - eyeZ;
                double fallbackDist = Math.max(width, Math.sqrt(ox * ox + oy * oy + oz * oz));
                if (ring != null && ring.near(level, cx, cz)) return new Node(key, box, Double.MAX_VALUE / (2.0 + fallbackDist));
                float minEdge = Float.POSITIVE_INFINITY, minDist = Float.POSITIVE_INFINITY;
                if (level > Far.FINEST_LEVEL) {
                    for (int q = 0; q < 4; q++) {
                        long childKey = Far.key(level - 1, 2 * cx + (q & 1), 2 * cz + (q >> 1));
                        float ce = visEdge.get(childKey);
                        if (ce < Float.POSITIVE_INFINITY) {
                            if (ce < minEdge) minEdge = ce;
                            float cd = visDist.get(childKey);
                            if (cd < minDist) minDist = cd;
                        }
                    }
                }
                if (minEdge < Float.POSITIVE_INFINITY) {
                    double dist = Math.max(width, minDist < Float.POSITIVE_INFINITY ? minDist : fallbackDist);
                    double weight = minEdge <= 1.0F ? 1.0 + 0.35 * (1.0 - minEdge) : 0.55;
                    return new Node(key, box, Far.voxel(level) / dist * zoom * weight);
                }
                // Hysteresis-retained column from previousSplit: lower weight so active core/safe-area columns win.
                return new Node(key, box, Far.voxel(level) / fallbackDist * zoom * 0.35);
            };
        } else {
            double half = Math.acos(cone), step = Math.toDegrees(half * FOCUS * LOOK_STEP);
            double hit = target(held, outer, eyeX, eyeY, eyeZ, fx, fy, fz);
            double target = hit > 0 ? Math.pow(2, Math.round(4 * Math.log(hit) / Math.log(2)) / 4.0) : 0;
            double yr = Math.toRadians(Math.round(yaw / step) * step), pr = Math.toRadians(Math.round(pitch / step) * step);
            double lx = -Math.sin(yr) * Math.cos(pr), ly = -Math.sin(pr), lz = Math.cos(yr) * Math.cos(pr);
            double ex = Math.round(eyeX / EYE_STEP) * EYE_STEP, ey = Math.round(eyeY / EYE_STEP) * EYE_STEP, ez = Math.round(eyeZ / EYE_STEP) * EYE_STEP;
            node = (key, box) -> {
                int level = Far.level(key), width = Far.width(level);
                double ox = (Far.x(key) + 0.5) * width - ex, oy = (box.lowY() + box.highY()) / 2 - ey, oz = (Far.z(key) + 0.5) * width - ez;
                double distance = Math.max(width, Math.sqrt(ox * ox + oy * oy + oz * oz));
                double off = Math.acos(Math.max(-1, Math.min(1, (ox * lx + oy * ly + oz * lz) / distance)));
                double from = Math.max(0, off - Math.asin(Math.min(1, width * 0.75 / distance))) / half;
                boolean focus = from < FOCUS && (target <= 0 || distance + width >= target / FOCUS_DEPTH && distance - width <= target * FOCUS_DEPTH);
                if (ring != null && ring.near(level, Far.x(key), Far.z(key))) return new Node(key, box, Double.MAX_VALUE / (2 + distance));
                if (focus) {
                    double near = from / FOCUS;
                    return new Node(key, box, Far.voxel(level) / (target > 0 ? Math.max(width, target) : distance) * zoom * FOCUS_WEIGHT / (1 + 3 * near * near));
                }
                return new Node(key, box, Far.voxel(level) / distance * zoom / (1 + (EDGE - 1) * Math.min(1, from * from)));
            };
        }

        for (int cz = topZ - outer; cz <= topZ + outer; cz++) for (int cx = topX - outer; cx <= topX + outer; cx++) {
            long topKey = Far.key(Far.MAX_LEVEL, cx, cz);
            if (rayMode && !hasVisibleChild(visEdge, Far.MAX_LEVEL, cx, cz)
                    && !(previousSplit != null && previousSplit.contains(topKey))
                    && !(ring != null && ring.near(Far.MAX_LEVEL, cx, cz))) continue;
            Box box = held.at(Far.MAX_LEVEL, cx, cz);
            if (box != null) queue.add(node.apply(topKey, box));
        }

        LongArrayList asked = new LongArrayList();
        long[] kids = new long[4];
        while (!queue.isEmpty()) {
            Node at = queue.poll();
            int level = Far.level(at.key), cx = Far.x(at.key), cz = Far.z(at.key);
            if (ring != null && ring.near(level, cx, cz)) {
                if (!ringed(level, cx, cz, at.box, ring)) continue;
            } else if (rayMode) {
                boolean vis = hasVisibleChild(visEdge, level, cx, cz);
                boolean hyst = !vis && hystPlanes != null && previousSplit.contains(at.key)
                        && canRetainHysteresis(level, cx, cz, at.box, horizon, eyeX, eyeY, eyeZ, fx, fy, fz, hystPlanes);
                if (!vis && !hyst) continue;
                if (vis && !canSplitVisible(level, cx, cz, at.box, eyeX, eyeY, eyeZ)) continue;
            } else {
                if (!refined(level, cx, cz, at.box, horizon)) continue;
            }
            int count = 0;
            for (int q = 0; q < 4; q++) {
                kids[q] = Far.key(level - 1, 2 * cx + (q & 1), 2 * cz + (q >> 1));
                if (!kept.kept(kids[q])) count++;
            }
            // A column is split whole or not at all: its parent stands in for it until all four come.
            if (asked.size() + count > budget) continue;
            split.add(at.key);
            for (int q = 0; q < 4; q++) {
                if (!kept.kept(kids[q])) asked.add(kids[q]);
                if (level - 1 <= finest) continue;
                int kcx = 2 * cx + (q & 1), kcz = 2 * cz + (q >> 1);
                if (rayMode && !hasVisibleChild(visEdge, level - 1, kcx, kcz)
                        && !(hystPlanes != null && previousSplit.contains(kids[q]))
                        && !(ring != null && ring.near(level - 1, kcx, kcz))) continue;
                Box box = held.at(level - 1, kcx, kcz);
                queue.add(node.apply(kids[q], box != null ? box : at.box.quarter(q)));
            }
        }

        if (rayMode && asked.size() < budget) {
            enforceNeighborContinuity(topX, topZ, outer, held, kept, budget, split, asked);
        }
        return asked;
    }

    /** Generates normalized screen coordinates concentrated on core [-1..+1] plus outer safe-area perimeter [min..-1) and (+1..max]. */
    private static double[] axisSamples(double min, double max, int outerCount, int coreCount) {
        double[] out = new double[outerCount * 2 + coreCount];
        int idx = 0;
        for (int i = 0; i < outerCount; i++) {
            out[idx++] = min + (-1.0 - min) * i / outerCount;
        }
        for (int i = 0; i < coreCount; i++) {
            out[idx++] = -1.0 + 2.0 * i / (coreCount - 1);
        }
        for (int i = 1; i <= outerCount; i++) {
            out[idx++] = 1.0 + (max - 1.0) * i / outerCount;
        }
        return out;
    }

    /** Local max adjacent spacing for each sample so ray footprints leave zero gaps across core or safe area. */
    private static double[] axisSteps(double[] samples) {
        double[] steps = new double[samples.length];
        for (int i = 0; i < samples.length; i++) {
            double left = i > 0 ? samples[i] - samples[i - 1] : samples[1] - samples[0];
            double right = i + 1 < samples.length ? samples[i + 1] - samples[i] : samples[i] - samples[i - 1];
            steps[i] = Math.max(left, right);
        }
        return steps;
    }

    private static double[][] frustumPlanes(double fx, double fy, double fz, double rx, double ry, double rz,
            double ux, double uy, double uz, double tanH, double tanV) {
        return new double[][] {
                {rx - tanH * fx, ry - tanH * fy, rz - tanH * fz},
                {-rx - tanH * fx, -ry - tanH * fy, -rz - tanH * fz},
                {ux - tanV * fx, uy - tanV * fy, uz - tanV * fz},
                {-ux - tanV * fx, -uy - tanV * fy, -uz - tanV * fz}
        };
    }

    private static boolean hasVisibleChild(Long2FloatOpenHashMap visEdge, int level, int cx, int cz) {
        if (level <= Far.FINEST_LEVEL) return false;
        int childLevel = level - 1, baseX = 2 * cx, baseZ = 2 * cz;
        return visEdge.containsKey(Far.key(childLevel, baseX, baseZ))
                || visEdge.containsKey(Far.key(childLevel, baseX + 1, baseZ))
                || visEdge.containsKey(Far.key(childLevel, baseX, baseZ + 1))
                || visEdge.containsKey(Far.key(childLevel, baseX + 1, baseZ + 1));
    }

    @Nullable private static Box findColumn(Held held, int bx, int bz) {
        for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
            Box box = held.at(level, Far.column(bx, level), Far.column(bz, level));
            if (box != null) return box;
        }
        return null;
    }

    private void castRay(Held held, double reach, double eyeX, double eyeY, double eyeZ,
            double rayOx, double rayOy, double rayOz, double rdx, double rdy, double rdz,
            double rayAngularStep, double edge, Long2FloatOpenHashMap visEdge, Long2FloatOpenHashMap visDist) {
        double t = Math.max(16.0, nearBlocks * 0.4);
        int cachedMinX = 1, cachedMaxX = 0, cachedMinZ = 1, cachedMaxZ = 0;
        Box cachedBox = null;
        double prevDt = 4.0;
        double lastGrazeT = -1e9;
        while (t < reach) {
            double px = rayOx + rdx * t, py = rayOy + rdy * t, pz = rayOz + rdz * t;
            int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
            if (bx < cachedMinX || bx >= cachedMaxX || bz < cachedMinZ || bz >= cachedMaxZ) {
                cachedBox = null;
                for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
                    int cx = Far.column(bx, level), cz = Far.column(bz, level);
                    Box box = held.at(level, cx, cz);
                    if (box != null) {
                        cachedBox = box;
                        int cacheW = level == Far.FINEST_LEVEL ? Far.width(Far.FINEST_LEVEL) : Far.width(level - 1);
                        cachedMinX = Math.floorDiv(bx, cacheW) * cacheW;
                        cachedMaxX = cachedMinX + cacheW;
                        cachedMinZ = Math.floorDiv(bz, cacheW) * cacheW;
                        cachedMaxZ = cachedMinZ + cacheW;
                        break;
                    }
                }
                if (cachedBox == null) {
                    prevDt = Math.clamp(t / 64.0, 16.0, 512.0);
                    t += prevDt;
                    continue;
                }
            }
            double drop = curvature > 0 ? EarthView.drop(px - eyeX, pz - eyeZ, curvature) : 0.0;
            double highScreenY = cachedBox.highY() - drop;
            double dt = Math.clamp(Math.max(cachedBox.voxel() * 0.5, t / 128.0), 4.0, 256.0);
            double grazeTol = Math.max(4.0, cachedBox.voxel() * 1.5);
            if (py <= highScreenY + 32.0) dt = Math.min(dt, 8.0);
            if (py <= highScreenY + Math.max(32.0, grazeTol)) {
                double top = cachedBox.topAt(bx, bz);
                if (top > Double.NEGATIVE_INFINITY) {
                    double surfaceY = top - drop;
                    double solidTol = Math.max(2.0, cachedBox.voxel() * 0.5);
                    if (py <= surfaceY - solidTol) {
                        // Solid occlusion hit: refine steep cliff front face when a coarse air step crossed into it, then stop ray.
                        double hitT = t, hx = px, hy = py, hz = pz;
                        if (prevDt > 16.0) {
                            double lo = t - prevDt, hi = t;
                            for (int b = 0; b < 3; b++) {
                                double mid = 0.5 * (lo + hi);
                                double mx = rayOx + rdx * mid, my = rayOy + rdy * mid, mz = rayOz + rdz * mid;
                                int mbx = (int) Math.floor(mx), mbz = (int) Math.floor(mz);
                                Box mb = findColumn(held, mbx, mbz);
                                if (mb != null) {
                                    double mDrop = curvature > 0 ? EarthView.drop(mx - eyeX, mz - eyeZ, curvature) : 0.0;
                                    double mTop = mb.topAt(mbx, mbz);
                                    if (mTop > Double.NEGATIVE_INFINITY && my <= (mTop - mDrop) - Math.max(2.0, mb.voxel() * 0.5)) {
                                        hi = mid;
                                        continue;
                                    }
                                }
                                lo = mid;
                            }
                            hitT = hi;
                            hx = rayOx + rdx * hitT; hy = rayOy + rdy * hitT; hz = rayOz + rdz * hitT;
                        }
                        double dist = Math.hypot(Math.hypot(hx - eyeX, hz - eyeZ), hy - eyeY);
                        double radius = Math.clamp(Math.max(hitT, dist) * rayAngularStep * 1.45, 16.0, 2048.0);
                        markHit(hx, hy, hz, eyeX, eyeY, eyeZ, dist, radius, edge, visEdge, visDist);
                        return;
                    }
                    if (py <= surfaceY + grazeTol) {
                        // Silhouette graze: mark ridge crest visible AND continue marching to background terrain behind it.
                        double dist = Math.hypot(Math.hypot(px - eyeX, pz - eyeZ), py - eyeY);
                        double radius = Math.clamp(Math.max(t, dist) * rayAngularStep * 1.45, 16.0, 2048.0);
                        if (t - lastGrazeT >= Math.max(8.0, radius * 0.4)) {
                            markHit(px, py, pz, eyeX, eyeY, eyeZ, dist, radius, edge, visEdge, visDist);
                            lastGrazeT = t;
                        }
                    }
                }
            }
            prevDt = dt;
            t += dt;
        }
    }

    private void markHit(double hx, double hy, double hz, double eyeX, double eyeY, double eyeZ,
            double dist, double radius, double edge, Long2FloatOpenHashMap visEdge, Long2FloatOpenHashMap visDist) {
        double flat = Math.hypot(hx - eyeX, hz - eyeZ);
        double vert = Math.abs(hy - eyeY);
        double reachDist = Math.max(flat, vert);
        int minAllowed = finest;
        if (minAllowed < Far.MIN_LEVEL) {
            int w1 = Far.width(Far.MIN_LEVEL);
            if (flat + w1 * 0.5 < nearBlocks - 8.0 && vert < Cubic.VERTICAL_RADIUS * 16.0) minAllowed = Far.MIN_LEVEL;
        }
        int targetLvl = Far.MAX_LEVEL;
        for (int lvl = minAllowed; lvl < Far.MAX_LEVEL; lvl++) {
            if (reachDist <= Far.hole(lvl + 1) * Far.width(lvl + 1) * zoom * SHARPER) {
                targetLvl = lvl;
                break;
            }
        }
        int centerCx = Far.column((int) Math.floor(hx), targetLvl);
        int centerCz = Far.column((int) Math.floor(hz), targetLvl);
        int minCx = Math.max(centerCx - 2, Far.column((int) Math.floor(hx - radius), targetLvl));
        int maxCx = Math.min(centerCx + 2, Far.column((int) Math.floor(hx + radius), targetLvl));
        int minCz = Math.max(centerCz - 2, Far.column((int) Math.floor(hz - radius), targetLvl));
        int maxCz = Math.min(centerCz + 2, Far.column((int) Math.floor(hz + radius), targetLvl));
        float fEdge = (float) edge;
        float fDist = (float) dist;
        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                int startLvl = targetLvl, sx = cx, sz = cz;
                if (startLvl < Far.MIN_LEVEL) {
                    int p1x = sx >> 1, p1z = sz >> 1, w1 = Far.width(Far.MIN_LEVEL);
                    double pFlat = Math.hypot((p1x + 0.5) * w1 - eyeX, (p1z + 0.5) * w1 - eyeZ);
                    if (pFlat + w1 * 0.5 < nearBlocks - 8.0 && vert < Cubic.VERTICAL_RADIUS * 16.0) {
                        startLvl = Far.MIN_LEVEL;
                        sx = p1x;
                        sz = p1z;
                    }
                }
                for (int lvl = startLvl, ax = sx, az = sz; lvl <= Far.MAX_LEVEL; lvl++, ax >>= 1, az >>= 1) {
                    long key = Far.key(lvl, ax, az);
                    boolean changed = false;
                    if (fEdge < visEdge.get(key)) {
                        visEdge.put(key, fEdge);
                        changed = true;
                    }
                    if (fDist < visDist.get(key)) {
                        visDist.put(key, fDist);
                        changed = true;
                    }
                    if (!changed) break;
                }
            }
        }
    }

    private boolean canSplitVisible(int level, int cx, int cz, Box column, double eyeX, double eyeY, double eyeZ) {
        if (level <= finest) return false;
        if (level - 1 < Far.MIN_LEVEL) {
            int width = Far.width(level);
            double ox = (cx + 0.5) * width - eyeX, oz = (cz + 0.5) * width - eyeZ;
            double vertical = Math.max(0.0, Math.max(column.lowY() - drop(cx, cz, width) - eyeY, eyeY - column.highY()));
            boolean nearHoriz = Math.hypot(ox, oz) + width * 0.5 < nearBlocks - 8.0;
            boolean nearVert = vertical < Cubic.VERTICAL_RADIUS * 16.0;
            if (nearHoriz && nearVert) return false;
        }
        return true;
    }

    private boolean canRetainHysteresis(int level, int cx, int cz, Box column, @Nullable Horizon horizon,
            double eyeX, double eyeY, double eyeZ, double fx, double fy, double fz, double[][] hystPlanes) {
        if (level <= finest) return false;
        int width = Far.width(level);
        double drop = drop(cx, cz, width);
        double ox = (cx + 0.5) * width - eyeX, oz = (cz + 0.5) * width - eyeZ;
        double flat = Math.hypot(ox, oz);
        double vertical = Math.max(0.0, Math.max(column.lowY() - drop - eyeY, eyeY - column.highY()));
        if (Math.max(flat, vertical) > Far.hole(level) * width * zoom * SHARPER) return false;
        if (level - 1 < Far.MIN_LEVEL) {
            boolean nearHoriz = flat + width * 0.5 < nearBlocks - 8.0;
            boolean nearVert = vertical < Cubic.VERTICAL_RADIUS * 16.0;
            if (nearHoriz && nearVert) return false;
        }
        if (horizon != null && horizon.hidden((cx + 0.5) * width, (cz + 0.5) * width, width / 2.0, column.highY() + 2 * column.voxel())) {
            return false;
        }
        double bottom = column.lowY() - drop, top = column.highY();
        double oy = 0.5 * (bottom + top) - eyeY;
        double across = width * 0.5, up = Math.max(0.0, 0.5 * (top - bottom));
        if (ox * fx + oy * fy + oz * fz + across * (Math.abs(fx) + Math.abs(fz)) + up * Math.abs(fy) <= 0.0) return false;
        for (double[] plane : hystPlanes) {
            if (ox * plane[0] + oy * plane[1] + oz * plane[2] > across * (Math.abs(plane[0]) + Math.abs(plane[2])) + up * Math.abs(plane[1])) {
                return false;
            }
        }
        return true;
    }

    /** Prevents 2-level LOD cliffs between adjacent visible columns by ensuring cardinal neighbors' parents split within budget. */
    private static void enforceNeighborContinuity(int topX, int topZ, int outer, Held held, Kept kept, int budget,
            LongOpenHashSet split, LongArrayList asked) {
        LongArrayList levelSplits = new LongArrayList();
        long[] chain = new long[Far.MAX_LEVEL + 1];
        for (int level = finest + 1; level < Far.MAX_LEVEL && asked.size() < budget; level++) {
            levelSplits.clear();
            for (var it = split.iterator(); it.hasNext(); ) {
                long key = it.nextLong();
                if (Far.level(key) == level) levelSplits.add(key);
            }
            for (int i = 0; i < levelSplits.size() && asked.size() < budget; i++) {
                long key = levelSplits.getLong(i);
                int cx = Far.x(key), cz = Far.z(key);
                for (int dir = 0; dir < 4 && asked.size() < budget; dir++) {
                    int nx = cx + (dir == 0 ? -1 : dir == 1 ? 1 : 0);
                    int nz = cz + (dir == 2 ? -1 : dir == 3 ? 1 : 0);
                    long nKey = Far.key(level, nx, nz);
                    if (kept.kept(nKey) || split.contains(nKey)) continue;
                    int px = nx >> 1, pz = nz >> 1, pLevel = level + 1;
                    long pKey = Far.key(pLevel, px, pz);
                    if (split.contains(pKey)) continue;
                    int topShift = Far.MAX_LEVEL - pLevel;
                    if (Math.abs((px >> topShift) - topX) > outer || Math.abs((pz >> topShift) - topZ) > outer) continue;
                    int chainLen = 0, ax = px, az = pz;
                    boolean valid = true;
                    for (int al = pLevel; al <= Far.MAX_LEVEL; al++, ax >>= 1, az >>= 1) {
                        long aKey = Far.key(al, ax, az);
                        if (split.contains(aKey)) break;
                        if (al == Far.MAX_LEVEL && held.at(Far.MAX_LEVEL, ax, az) == null) { valid = false; break; }
                        chain[chainLen++] = aKey;
                        if (kept.kept(aKey)) break;
                    }
                    if (!valid || chainLen == 0) continue;
                    int needed = 0;
                    for (int c = 0; c < chainLen; c++) {
                        long aKey = chain[c];
                        int al = Far.level(aKey), acx = Far.x(aKey), acz = Far.z(aKey);
                        for (int q = 0; q < 4; q++) {
                            if (!kept.kept(Far.key(al - 1, 2 * acx + (q & 1), 2 * acz + (q >> 1)))) needed++;
                        }
                    }
                    if (asked.size() + needed > budget) continue;
                    for (int c = chainLen - 1; c >= 0; c--) {
                        long aKey = chain[c];
                        split.add(aKey);
                        int al = Far.level(aKey), acx = Far.x(aKey), acz = Far.z(aKey);
                        for (int q = 0; q < 4; q++) {
                            long childKey = Far.key(al - 1, 2 * acx + (q & 1), 2 * acz + (q >> 1));
                            if (!kept.kept(childKey)) asked.add(childKey);
                        }
                    }
                }
            }
        }
    }

    /**
     * Whether a column in a zoom patch's ring is split: down to the finest level the server makes, not inside 3D near
     * blocks (both horizontal and vertical near reach), and not where the patch draws all of its finest children.
     */
    private boolean ringed(int level, int cx, int cz, @Nullable Box column, Ring ring) {
        if (level <= finest) return false;
        int width = Far.width(level);
        double ox = (cx + 0.5) * width - x, oz = (cz + 0.5) * width - z;
        double vertical = column == null ? height : Math.max(0, Math.max(column.lowY() - drop(cx, cz, width) - y, y - column.highY()));
        boolean nearHoriz = Math.sqrt(ox * ox + oz * oz) + width * 0.5 < nearBlocks - 8.0;
        boolean nearVert = vertical - CAMERA < Cubic.VERTICAL_RADIUS * 16.0;
        if (level - 1 < Far.MIN_LEVEL && nearHoriz && nearVert) return false;
        return !(level - 1 == Far.FINEST_LEVEL && ring.covered(level, cx, cz));
    }

    /** Blocks the eye is rounded to for the spot, and the share of the spot's angle the look is (see {@link #plan}). */
    static final double EYE_STEP = 4, LOOK_STEP = 0.25;

    /**
     * How far along the look ({@code lx}, {@code ly}, {@code lz}) from the eye ({@code ex}, {@code ey}, {@code ez}) the
     * ground held stands in its way, in blocks, or 0 where the look clears it all: stepped out over the finest column
     * held at each step, against the top of the voxel column under the ray there (see {@link Box#topAt}), to the
     * coarsest level's reach. A whole column's highest ground stopped it on a ridge beside the ray.
     */
    static double target(Held held, int outer, double ex, double ey, double ez, double lx, double ly, double lz) {
        double reach = (outer + 0.5) * Far.width(Far.MAX_LEVEL);
        for (double t = 16; t < reach; t += Math.max(8, t / 128)) {
            double px = ex + lx * t, py = ey + ly * t, pz = ez + lz * t;
            int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
            for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
                Box box = held.at(level, Far.column(bx, level), Far.column(bz, level));
                if (box == null) continue;
                if (py <= box.topAt(bx, bz)) return t;
                break;
            }
        }
        return 0;
    }

    @Override public boolean equals(Object other) {
        return other instanceof FarZoom zoomed && zoomed.zoomSteps == zoomSteps && zoomed.viewSteps == viewSteps && zoomed.x == x && zoomed.y == y && zoomed.z == z
                && zoomed.height == height && zoomed.yaw == yaw && zoomed.pitch == pitch && zoomed.spreadSteps == spreadSteps && zoomed.aspectSteps == aspectSteps
                && zoomed.bobbing == bobbing && zoomed.curvature == curvature;
    }

    @Override public int hashCode() {
        int hash = zoomSteps * 31 + viewSteps;
        for (int value : new int[] {x, y, z, height, yaw, pitch, spreadSteps, aspectSteps, bobbing ? 1 : 0, Float.floatToIntBits(curvature)}) hash = hash * 31 + value;
        return hash;
    }

    @Override public String toString() { return String.format("%.1fx", zoom); }
}
