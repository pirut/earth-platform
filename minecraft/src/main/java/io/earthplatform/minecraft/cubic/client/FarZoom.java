package io.earthplatform.minecraft.cubic.client;

import io.earthplatform.minecraft.cubic.Cubic;
import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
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
     * server makes them (it says so when the far terrain starts), else {@link Far#MIN_LEVEL}. Render thread.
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

    /** Live camera velocity (blocks/s) and angular turn rates (deg/s) for movement/pan safe-area and parallax lead rays. */
    record Motion(double velX, double velY, double velZ, float yawRate, float pitchRate) {
        static final Motion STILL = new Motion(0, 0, 0, 0, 0);
    }

    /** Vertical half-FOV tangent implied by this view's spread, zoom, and aspect ratio. */
    double tanHalfV() {
        double corner = spreadSteps / 100.0 / Math.pow(2, viewSteps / 2.0);
        double asp = aspectSteps > 0 ? aspectSteps / 100.0 : 1.0;
        return corner / Math.sqrt(1.0 + asp * asp);
    }

    /** Horizontal half-FOV tangent implied by this view's spread, zoom, and aspect ratio. */
    double tanHalfH() {
        double asp = aspectSteps > 0 ? aspectSteps / 100.0 : 1.0;
        return tanHalfV() * asp;
    }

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
        // Using 0.36 * width (> width * sqrt(2) / 4) eliminates the old 56-block foreground dead-band past nearBlocks
        // while still guaranteeing every L0 child center of a split L1 column sits strictly outside nearBlocks.
        boolean nearHoriz = flat - width * 0.36 < nearBlocks;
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
     * which the walk then splits (and no other). The column whose voxels look biggest through the zoom goes
     * first, the spot the player looks at ({@link #FOCUS}) counting many times bigger and the edges of the view up
     * to {@link #EDGE} times smaller: the ground looked at comes down to the sharpness {@link #SHARPER} gives, a
     * voxel a couple of pixels across, single blocks where blocks are that big, and then the rest of the view as
     * evenly as the budget lets it. A spyglass's view across open land holds hundreds of thousands of columns at
     * that sharpness; before, the view counted less of the zoom until all of it fitted, under three times for a
     * spyglass, so the ground it looked at never came near its blocks. A column counts only where it is held, or
     * a quarter of one held above it; the coarsest level's columns round {@code topX}, {@code topZ} begin it.
     * {@code eyeX}, {@code eyeY}, {@code eyeZ}, {@code yaw} and {@code pitch} are the player's eye and look now, in
     * blocks and degrees, not rounded as the view's are for its culling: that rounding, 32 blocks and a quarter of
     * the view's half angle, is wider than the spot, and a camera 9 blocks over the ground rounded down under it.
     * They are rounded much more finely here ({@link #EYE_STEP}, {@link #LOOK_STEP}; the spot's distance to a quarter
     * of an octave), so panning a little or walking does not change the columns split, which walks the far terrain again.
     */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split) {
        return plan(horizon, eyeX, eyeY, eyeZ, yaw, pitch, topX, topZ, outer, held, kept, budget, split, null);
    }

    /** As above, with a zoom patch's {@code ring} coming first and kept at the finest level (see {@link Ring}). */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split, @Nullable Ring ring) {
        return plan(horizon, eyeX, eyeY, eyeZ, yaw, pitch, topX, topZ, outer, held, kept, budget, split, ring,
                Motion.STILL, tanHalfH(), tanHalfV(), null);
    }

    /**
     * View-ray + occlusion + movement safe-area zoom planner.
     *
     * <p>Casts a screen-space visibility ray grid across the live frustum plus an asymmetric pan/bob safe area (and
     * parallax lead rays while moving) against the finest held column heights ({@link Box#topAt}), stopping each ray on
     * solid occlusion while grazing silhouette crests so both foreground ridges and distant peaks behind them sharpen
     * cleanly and occluded valleys behind hills are skipped. Falls back to the angular cone planner when no ray strikes
     * terrain (e.g. open sky or synthetic tests without surface hits).
     */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split, @Nullable Ring ring,
            Motion motion, double tanHalfH, double tanHalfV, @Nullable LongOpenHashSet previousSplit) {
        return plan(horizon, eyeX, eyeY, eyeZ, yaw, pitch, topX, topZ, outer, held, kept, budget, split, ring,
                motion, tanHalfH, tanHalfV, previousSplit, null);
    }

    /** Optionally report the sightline hits without changing the split set or casting a second ray. */
    LongArrayList plan(@Nullable Horizon horizon, double eyeX, double eyeY, double eyeZ, float yaw, float pitch, int topX, int topZ, int outer,
            Held held, Kept kept, int budget, LongOpenHashSet split, @Nullable Ring ring,
            Motion motion, double tanHalfH, double tanHalfV, @Nullable LongOpenHashSet previousSplit, @Nullable LongArrayList aim) {
        record Node(long key, Box box, double size, boolean hysteresis) {}
        @FunctionalInterface
        interface NodeFactory { Node create(long key, Box box); }
        Motion m = motion == null ? Motion.STILL : motion;
        double thH = tanHalfH > 1e-4 ? tanHalfH : tanHalfH();
        double thV = tanHalfV > 1e-4 ? tanHalfV : tanHalfV();

        // Filter micro-jitter (< 2-4% of half-FOV) so holding still never thrashes the split set, while remaining
        // precise near horizontal pitch (where 0.05 deg spans tens of km over flat terrain).
        double yawStep = Math.clamp(Math.toDegrees(Math.atan(Math.min(thH, thV)) * 0.04), 0.05, 0.25);
        double pitchStep = Math.abs(pitch) <= 0.5F ? 0.005 : yawStep;
        double qYawRad = Math.toRadians(Math.round(yaw / yawStep) * yawStep);
        double qPitchRad = Math.toRadians(Math.round(pitch / pitchStep) * pitchStep);
        double sinY = Math.sin(qYawRad), cosY = Math.cos(qYawRad);
        double sinP = Math.sin(qPitchRad), cosP = Math.cos(qPitchRad);
        // Orthonormal Minecraft camera basis: +screenRight is +yaw (right on screen), +screenUp is -pitch (up on screen).
        double fx = -sinY * cosP, fy = -sinP, fz = cosY * cosP;
        double rx = -cosY, ry = 0.0, rz = -sinY;
        double ux = -sinY * sinP, uy = cosP, uz = cosY * sinP;

        // Asymmetric safe area around core screen [-1..+1] x [-1..+1]: 1.40x base + view bob + 0.35s pan lookahead.
        double bobU = bobbing ? Math.min(1.0, (BOB_ROLL * (Math.atan(thV) + BOB_PITCH)) / Math.max(1e-4, thH)) : 0.0;
        double bobV = bobbing ? Math.min(1.0, (BOB_PITCH + BOB_ROLL * Math.atan(thH)) / Math.max(1e-4, thV)) : 0.0;
        double baseU = 1.40 + bobU;
        double baseV = 1.40 + bobV;
        double panU = Math.clamp(Math.toRadians(m.yawRate()) * 0.35 / Math.max(1e-4, thH), -0.65, 0.65);
        double panV = Math.clamp(-Math.toRadians(m.pitchRate()) * 0.35 / Math.max(1e-4, thV), -0.65, 0.65);
        double uMin = -baseU + Math.min(0.0, panU);
        double uMax = baseU + Math.max(0.0, panU);
        double vMin = -baseV + Math.min(0.0, panV);
        double vMax = baseV + Math.max(0.0, panV);

        Visibility hits = new Visibility();
        hits.aim = aim;
        double reach = (outer + 0.5) * Far.width(Far.MAX_LEVEL);
        double startT = Math.max(16.0, nearBlocks * 0.4);
        Held rayColumns = new RayColumns(held);
        double[] us = buildRayAxis(uMin, uMax, 3, 19, 3);
        double[] vs = buildRayAxis(vMin, vMax, 2, 13, 2);
        for (int iv = 0; iv < vs.length; iv++) {
            double v = vs[iv];
            double dv = Math.max(iv > 0 ? v - vs[iv - 1] : 0.0, iv + 1 < vs.length ? vs[iv + 1] - v : 0.0);
            for (int iu = 0; iu < us.length; iu++) {
                double u = us[iu];
                double du = Math.max(iu > 0 ? u - us[iu - 1] : 0.0, iu + 1 < us.length ? us[iu + 1] - u : 0.0);
                double rdx = fx + u * thH * rx + v * thV * ux;
                double rdy = fy + u * thH * ry + v * thV * uy;
                double rdz = fz + u * thH * rz + v * thV * uz;
                double len = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                double edge = Math.max(Math.abs(u), Math.abs(v));
                double rayAngularStep = Math.max(du * thH, dv * thV);
                castRay(rayColumns, eyeX, eyeY, eyeZ, eyeX, eyeY, eyeZ, rdx / len, rdy / len, rdz / len,
                        startT, reach, rayAngularStep, edge, hits);
            }
        }

        // Horizon-hugging strips: when the local horizon lies in or near the view, flat plains/oceans compress
        // tens of kilometres into < 1 degree below horizontal. Add logarithmically spaced sub-horizon rows
        // (still subject to full solid occlusion) so distant foreshortened terrain is never skipped between grid rows.
        if (uy > 1e-4) {
            double vHorizon = -fy / (uy * thV);
            if (vHorizon >= vMin - 0.5 && vHorizon <= vMax + 1.0) {
                double[] hUs = buildRayAxis(uMin, uMax, 2, 11, 2);
                double[] dipsDeg = {0.006, 0.012, 0.025, 0.05, 0.10, 0.20, 0.40, 0.80};
                for (double dipDeg : dipsDeg) {
                    double targetPitch = Math.toRadians(dipDeg);
                    // Solve fy + v * thV * uy = -sin(targetPitch) * |dir| ≈ -tan(targetPitch) along center column.
                    double v = (Math.tan(qPitchRad) - Math.tan(targetPitch)) / thV;
                    if (v < vMin || v > vMax) continue;
                    double dvRad = Math.toRadians(dipDeg * 0.75);
                    for (int iu = 0; iu < hUs.length; iu++) {
                        double u = hUs[iu];
                        double du = Math.max(iu > 0 ? u - hUs[iu - 1] : 0.0, iu + 1 < hUs.length ? hUs[iu + 1] - u : 0.0);
                        double rdx = fx + u * thH * rx + v * thV * ux;
                        double rdy = fy + u * thH * ry + v * thV * uy;
                        double rdz = fz + u * thH * rz + v * thV * uz;
                        double len = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                        double edge = Math.max(Math.abs(u), Math.abs(v));
                        double rayAngularStep = Math.max(du * thH, dvRad);
                        castRay(rayColumns, eyeX, eyeY, eyeZ, eyeX, eyeY, eyeZ, rdx / len, rdy / len, rdz / len,
                                startT, reach, rayAngularStep, edge, hits);
                    }
                }
            }
        }

        // Parallax lead rays while moving (> 4 blocks/s): pre-sharpen terrain disoccluding behind foreground ridges.
        double speed3d = Math.sqrt(m.velX() * m.velX() + m.velY() * m.velY() + m.velZ() * m.velZ());
        if (speed3d > 4.0) {
            double leadX = m.velX() * 0.35, leadY = m.velY() * 0.35, leadZ = m.velZ() * 0.35;
            double leadMag = Math.sqrt(leadX * leadX + leadY * leadY + leadZ * leadZ);
            if (leadMag > 48.0) {
                double scale = 48.0 / leadMag;
                leadX *= scale;
                leadY *= scale;
                leadZ *= scale;
            }
            double lx0 = eyeX + leadX, ly0 = eyeY + leadY, lz0 = eyeZ + leadZ;
            double leadAng = Math.max((2.30 / 6.0) * thH, (2.30 / 4.0) * thV);
            for (int iv = 0; iv < 5; iv++) {
                double v = -1.15 + 2.30 * iv / 4.0;
                for (int iu = 0; iu < 7; iu++) {
                    double u = -1.15 + 2.30 * iu / 6.0;
                    double rdx = fx + u * thH * rx + v * thV * ux;
                    double rdy = fy + u * thH * ry + v * thV * uy;
                    double rdz = fz + u * thH * rz + v * thV * uz;
                    double len = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                    double edge = Math.max(1.05, Math.max(Math.abs(u), Math.abs(v)));
                    castRay(rayColumns, lx0, ly0, lz0, eyeX, eyeY, eyeZ, rdx / len, rdy / len, rdz / len,
                            startT, reach, leadAng, edge, hits);
                }
            }
        }

        boolean usedRays = !hits.pages.isEmpty();
        if (usedRays) {
            // The viewport fan uses quantised pitch. At grazing angles that can move the hit
            // by kilometres. Trace one true-pitch sightline, retaining the stable yaw bin.
            double angle = Math.toRadians(pitch);
            // Keep the split set stable within a yaw bin. At 50 km even 0.025°
            // can move a hit by 22 blocks, so rank only the already wanted columns
            // using the real heading at the distance traced by the stable ray.
            if (aim != null) {
                double heading = Math.toRadians(yaw);
                hits.aimX = -Math.sin(heading) * Math.cos(angle);
                hits.aimZ = Math.cos(heading) * Math.cos(angle);
            }
            focus(rayColumns, eyeX, eyeY, eyeZ, -sinY * Math.cos(angle), -Math.sin(angle),
                    cosY * Math.cos(angle), startT, reach, hits);
        }
        PriorityQueue<Node> queue = new PriorityQueue<>((a, b) -> Double.compare(b.size, a.size));
        NodeFactory node;
        if (usedRays) {
            node = (key, box) -> {
                int level = Far.level(key), width = Far.width(level);
                double ox = (Far.x(key) + 0.5) * width - eyeX;
                double oy = (box.lowY() + box.highY()) * 0.5 - eyeY;
                double oz = (Far.z(key) + 0.5) * width - eyeZ;
                double colDist = Math.max(width, Math.sqrt(ox * ox + oy * oy + oz * oz));
                if (ring != null && ring.near(level, Far.x(key), Far.z(key))) {
                    return new Node(key, box, Double.MAX_VALUE / (2.0 + colDist), false);
                }
                float edge = hits.edge(key);
                // Complete both centre paths, then their border, before the wider fan.
                // The real-block ring retains absolute precedence.
                if (edge < 0) return new Node(key, box, -edge * 1e12 + level, false);
                if (edge < Float.POSITIVE_INFINITY) {
                    double hitDist = hits.distance(key);
                    double effDist = Math.max(width, Math.min(colDist, hitDist));
                    double mult;
                    if (edge <= 1.0F) {
                        double c = 1.0 - edge;
                        mult = 1.0 + 1.4 * c * c;
                    } else {
                        mult = 0.55 / (1.0 + 0.25 * (edge - 1.0));
                    }
                    return new Node(key, box, Far.voxel(level) / effDist * zoom * mult, false);
                }
                return new Node(key, box, Far.voxel(level) / colDist * zoom * 0.35, true);
            };
        } else {
            // Fallback when no ray hit terrain (e.g. sky or synthetic boxes without hits).
            double half = Math.acos(cone), step = Math.toDegrees(half * FOCUS * LOOK_STEP);
            double eyR = Math.toRadians(yaw), epR = Math.toRadians(pitch);
            double hit = target(held, outer, eyeX, eyeY, eyeZ, -Math.sin(eyR) * Math.cos(epR), -Math.sin(epR), Math.cos(eyR) * Math.cos(epR));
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
                if (ring != null && ring.near(level, Far.x(key), Far.z(key))) return new Node(key, box, Double.MAX_VALUE / (2 + distance), false);
                if (focus) {
                    double near = from / FOCUS;
                    return new Node(key, box, Far.voxel(level) / (target > 0 ? Math.max(width, target) : distance) * zoom * FOCUS_WEIGHT / (1 + 3 * near * near), false);
                }
                return new Node(key, box, Far.voxel(level) / distance * zoom / (1 + (EDGE - 1) * Math.min(1, from * from)), false);
            };
        }

        for (int cz = topZ - outer; cz <= topZ + outer; cz++) for (int cx = topX - outer; cx <= topX + outer; cx++) {
            long rootKey = Far.key(Far.MAX_LEVEL, cx, cz);
            if (usedRays && !(ring != null && ring.near(Far.MAX_LEVEL, cx, cz))
                    && hits.edge(rootKey) == Float.POSITIVE_INFINITY
                    && (previousSplit == null || !previousSplit.contains(rootKey))) {
                continue;
            }
            Box box = held.at(Far.MAX_LEVEL, cx, cz);
            if (box != null) queue.add(node.create(rootKey, box));
        }

        LongArrayList asked = new LongArrayList();
        long[] kids = new long[4];
        boolean firstFan = usedRays;
        while (!queue.isEmpty()) {
            Node at = queue.poll();
            if (firstFan && at.size < 1e12) {
                // Protect the transition around the sightline before the outer fan consumes
                // the entire budget. Unused space immediately returns to the fan.
                firstFan = false;
                if (!split.isEmpty() && asked.size() < budget)
                    balance(topX, topZ, outer, held, kept, Math.min(budget, asked.size() + Math.min(512, budget / 12)), split, asked);
            }
            int level = Far.level(at.key), cx = Far.x(at.key), cz = Far.z(at.key);
            boolean inRing = ring != null && ring.near(level, cx, cz);
            if (inRing) {
                if (!ringed(level, cx, cz, at.box, ring)) continue;
            } else if (usedRays) {
                if (!rayRefined(level, cx, cz, at.box, horizon, at.hysteresis, hits.edge(at.key) < 0,
                        eyeX, eyeY, eyeZ, fx, fy, fz, rx, ry, rz, ux, uy, uz, thH, thV)) {
                    continue;
                }
            } else if (!refined(level, cx, cz, at.box, horizon)) {
                continue;
            }
            boolean balanced = split.contains(at.key);
            int count = 0;
            for (int q = 0; q < 4; q++) {
                kids[q] = Far.key(level - 1, 2 * cx + (q & 1), 2 * cz + (q >> 1));
                if (!balanced && !kept.kept(kids[q])) count++;
            }
            // A column is split whole or not at all: its parent stands in for it until all four come.
            if (asked.size() + count > budget) continue;
            split.add(at.key);
            for (int q = 0; q < 4; q++) {
                if (!balanced && !kept.kept(kids[q])) asked.add(kids[q]);
                if (level - 1 <= finest) continue;
                int childX = 2 * cx + (q & 1), childZ = 2 * cz + (q >> 1);
                if (usedRays && !(ring != null && ring.near(level - 1, childX, childZ))
                        && hits.edge(kids[q]) == Float.POSITIVE_INFINITY
                        && (previousSplit == null || !previousSplit.contains(kids[q]))) {
                    continue;
                }
                Box box = held.at(level - 1, childX, childZ);
                queue.add(node.create(kids[q], box != null ? box : at.box.quarter(q)));
            }
        }

        if (usedRays && asked.size() < budget && !split.isEmpty())
            balance(topX, topZ, outer, held, kept, budget, split, asked);
        return asked;
    }

    /**
     * Propagate one-level transitions from fine splits outward. Only the two neighbours
     * across parent boundaries can require work. Stage their entire missing path before
     * emitting any requests, then publish whole sibling groups from root to leaf.
     */
    private static void balance(int topX, int topZ, int outer, Held held, Kept kept, int limit,
                                LongOpenHashSet split, LongArrayList asked) {
        LongArrayList[] levels = new LongArrayList[Far.MAX_LEVEL + 1];
        for (int l = 0; l <= Far.MAX_LEVEL; l++) levels[l] = new LongArrayList();
        for (var it = split.iterator(); it.hasNext();) {
            long key = it.nextLong();
            levels[Far.level(key)].add(key);
        }
        long[] path = new long[Far.MAX_LEVEL + 1];
        long[] batch = new long[4 * path.length];
        for (int l = finest + 1; l < Far.MAX_LEVEL && asked.size() < limit; l++) {
            for (int i = 0; i < levels[l].size() && asked.size() < limit; i++) {
                long key = levels[l].getLong(i);
                int x = Far.x(key), z = Far.z(key);
                for (int axis = 0; axis < 2; axis++) {
                    int nx = axis == 0 ? x + (x & 1) * 2 - 1 : x;
                    int nz = axis == 1 ? z + (z & 1) * 2 - 1 : z;
                    if (kept.kept(Far.key(l, nx, nz))) continue;
                    int shift = Far.MAX_LEVEL - l;
                    if (Math.abs((nx >> shift) - topX) > outer || Math.abs((nz >> shift) - topZ) > outer) continue;
                    int depth = 0, count = 0;
                    for (int p = l + 1; p <= Far.MAX_LEVEL; p++) {
                        nx >>= 1;
                        nz >>= 1;
                        long parent = Far.key(p, nx, nz);
                        if (split.contains(parent)) break;
                        if (p == Far.MAX_LEVEL && held.at(p, nx, nz) == null) { depth = 0; break; }
                        path[depth++] = parent;
                        for (int q = 3; q >= 0; q--) {
                            long child = Far.key(p - 1, 2 * nx + (q & 1), 2 * nz + (q >> 1));
                            if (!kept.kept(child)) batch[count++] = child;
                        }
                        if (kept.kept(parent)) break;
                    }
                    if (depth == 0 || asked.size() + count > limit) continue;
                    while (depth > 0) {
                        long parent = path[--depth];
                        split.add(parent);
                        levels[Far.level(parent)].add(parent);
                    }
                    while (count > 0) asked.add(batch[--count]);
                }
            }
        }
    }

    private static double[] buildRayAxis(double min, double max, int leftMargin, int coreCount, int rightMargin) {
        double[] out = new double[leftMargin + coreCount + rightMargin];
        for (int i = 0; i < leftMargin; i++) out[i] = min + (-1.0 - min) * i / leftMargin;
        for (int i = 0; i < coreCount; i++) out[leftMargin + i] = -1.0 + 2.0 * i / (coreCount - 1);
        for (int i = 0; i < rightMargin; i++) out[leftMargin + coreCount + i] = 1.0 + (max - 1.0) * (i + 1) / rightMargin;
        return out;
    }

    /**
     * Adjacent hits and their ancestors have high spatial locality. Keep both minima
     * in one sparse 8x8 page with one hot page per level. Most updates then do no
     * hashing or allocation. Non-creating lookups keep empty sky cheap.
     */
    private static final class Visibility {
        @Nullable LongArrayList aim;
        int centers;
        double aimX, aimZ;
        private final Long2ObjectOpenHashMap<float[]> pages = new Long2ObjectOpenHashMap<>();
        private final float[][] hot = new float[Far.MAX_LEVEL + 1][];
        private final long[] tags = new long[Far.MAX_LEVEL + 1];

        private float[] page(int level, int x, int z, boolean create) {
            long key = Far.key(level, x >> 3, z >> 3);
            if (tags[level] == key && hot[level] != null) return hot[level];
            float[] page = pages.get(key);
            if (page == null && create) {
                page = new float[128];
                java.util.Arrays.fill(page, Float.POSITIVE_INFINITY);
                pages.put(key, page);
            }
            tags[level] = key;
            return hot[level] = page;
        }

        private static int index(int x, int z) { return ((z & 7) << 4) | ((x & 7) << 1); }

        boolean improve(int level, int x, int z, float edge, float distance) {
            float[] p = page(level, x, z, true);
            int i = index(x, z);
            if (edge >= p[i] && distance >= p[i + 1]) return false;
            if (edge < p[i]) p[i] = edge;
            if (distance < p[i + 1]) p[i + 1] = distance;
            return true;
        }

        float edge(long key) { return get(key, 0); }
        float distance(long key) { return get(key, 1); }
        private float get(long key, int offset) {
            int x = Far.x(key), z = Far.z(key);
            float[] p = page(Far.level(key), x, z, false);
            return p == null ? Float.POSITIVE_INFINITY : p[index(x, z) + offset];
        }
    }

    // Each ray paints overlapping rectangles. At fixed angular weight, a point already
    // painted at a smaller distance cannot improve either minimum, at any ancestor.
    private static final class Footprint {
        int level = -1, left, right, near, far;
        float distance;
    }

    /** A planner owns one immutable snapshot. Cache absent children too, never across snapshots. */
    private static final class RayColumns implements Held {
        private final Held source;
        private final long[] keys = new long[8192];
        private final Box[] boxes = new Box[keys.length];
        RayColumns(Held source) { this.source = source; }
        @Override public Box at(int level, int x, int z) {
            int i = (x * 149 + z * 653 + level * 983) & (keys.length - 1);
            long key = Far.key(level, x, z) + 1;
            if (keys[i] != key) {
                boxes[i] = source.at(level, x, z);
                keys[i] = key;
            }
            return boxes[i];
        }
    }

    private void castRay(Held held, double ox, double oy, double oz, double refEyeX, double refEyeY, double refEyeZ,
            double rdx, double rdy, double rdz, double startT, double reach, double rayAngularStep, double edge,
            Visibility hits) {
        Footprint previous = new Footprint();
        Box cachedBox = null;
        int cachedX0 = 0, cachedX1 = 0, cachedZ0 = 0, cachedZ1 = 0;
        double cachedHighY = 0, cachedVoxel = 1;
        double t = startT;
        while (t < reach) {
            double px = ox + rdx * t;
            double py = oy + rdy * t;
            double pz = oz + rdz * t;
            int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
            if (cachedBox == null || bx < cachedX0 || bx >= cachedX1 || bz < cachedZ0 || bz >= cachedZ1) {
                cachedBox = null;
                for (int lvl = Far.FINEST_LEVEL; lvl <= Far.MAX_LEVEL; lvl++) {
                    int cx = Far.column(bx, lvl), cz = Far.column(bz, lvl);
                    Box b = held.at(lvl, cx, cz);
                    if (b != null) {
                        int w = Far.width(lvl);
                        cachedBox = b;
                        cachedX0 = cx * w;
                        cachedX1 = cachedX0 + w;
                        cachedZ0 = cz * w;
                        cachedZ1 = cachedZ0 + w;
                        cachedHighY = b.highY();
                        cachedVoxel = b.voxel();
                        break;
                    }
                }
                if (cachedBox == null) {
                    t += Math.clamp(t / 64.0, 16.0, 256.0);
                    continue;
                }
            }
            double drop = curvature > 0.0F ? EarthView.drop(px - refEyeX, pz - refEyeZ, curvature) : 0.0;
            double dt = Math.clamp(Math.max(cachedVoxel * 0.5, t / 128.0), 4.0, 256.0);
            if (py <= cachedHighY - drop + 32.0) {
                dt = Math.min(dt, Math.max(8.0, t / 256.0));
                double top = cachedBox.topAt(bx, bz);
                if (Double.isFinite(top)) {
                    double surfaceY = top - drop;
                    double grazeAbove = Math.max(4.0, cachedVoxel * 1.5);
                    double solidBelow = Math.max(2.0, cachedVoxel * 0.5);
                    if (py <= surfaceY + grazeAbove) {
                        double hitDist = ox == refEyeX && oy == refEyeY && oz == refEyeZ ? t
                                : Math.hypot(Math.hypot(px - refEyeX, pz - refEyeZ), py - refEyeY);
                        double radius = Math.clamp(t * rayAngularStep * 1.45, 16.0, 2048.0);
                        recordHit(px, pz, hitDist, radius, edge, hits, previous);
                        if (py <= surfaceY - solidBelow) return;
                    }
                }
            }
            t += dt;
        }
    }

    private void recordHit(double hx, double hz, double dist, double radius, double edge,
            Visibility hits, Footprint previous) {
        int targetLvl = Math.min(Far.MAX_LEVEL, finest + 1);
        double nearDist = Math.max(0.0, dist - radius);
        while (targetLvl < Far.MAX_LEVEL
                && nearDist > Far.hole(targetLvl) * (double) Far.width(targetLvl) * zoom * SHARPER) {
            targetLvl++;
        }
        int w = Far.width(targetLvl);
        int pad = Math.min(4, Math.max(1, (int) Math.ceil(radius / w)));
        int centerCx = Far.column((int) Math.floor(hx), targetLvl);
        int centerCz = Far.column((int) Math.floor(hz), targetLvl);
        int minCx = Math.max(centerCx - pad, Far.column((int) Math.floor(hx - radius), targetLvl));
        int maxCx = Math.min(centerCx + pad, Far.column((int) Math.floor(hx + radius), targetLvl));
        int minCz = Math.max(centerCz - pad, Far.column((int) Math.floor(hz - radius), targetLvl));
        int maxCz = Math.min(centerCz + pad, Far.column((int) Math.floor(hz + radius), targetLvl));
        float fEdge = (float) edge;
        float fDist = (float) dist;
        boolean reuse = previous.level == targetLvl && fDist >= previous.distance;
        if (reuse && minCx >= previous.left && maxCx <= previous.right
                && minCz >= previous.near && maxCz <= previous.far) return;
        for (int cz = minCz; cz <= maxCz; cz++) {
            boolean sharedRow = reuse && cz >= previous.near && cz <= previous.far;
            for (int cx = minCx; cx <= maxCx; cx++) {
                if (sharedRow && cx >= previous.left && cx <= previous.right) {
                    cx = previous.right;
                    continue;
                }
                int ax = cx, az = cz;
                for (int lvl = targetLvl; lvl <= Far.MAX_LEVEL; lvl++) {
                    if (!hits.improve(lvl, ax, az, fEdge, fDist)) break;
                    ax >>= 1;
                    az >>= 1;
                }
            }
        }
        previous.level = targetLvl;
        previous.left = minCx;
        previous.right = maxCx;
        previous.near = minCz;
        previous.far = maxCz;
        previous.distance = fDist;
    }

    /**
     * Mark two narrow paths through the quadtree, for the visible face and the block it covers.
     * At shallow incidence their projections can be hundreds of blocks apart. Only the first
     * surface wins. Air shafts, curvature, a nearer cliff and actual per-cell heights all count.
     */
    private void focus(Held held, double ex, double ey, double ez, double dx, double dy, double dz,
                       double start, double reach, Visibility hits) {
        double last = start;
        for (double t = start; t < reach; t += Math.clamp(t / 512, 1, 64)) {
            int x = (int) Math.floor(ex + t * dx), z = (int) Math.floor(ez + t * dz);
            double drop = curvature > 0 ? EarthView.drop(dx * t, dz * t, curvature) : 0;
            double y = ey + t * dy + drop;
            for (int level = Far.FINEST_LEVEL; level <= Far.MAX_LEVEL; level++) {
                Box box = held.at(level, Far.column(x, level), Far.column(z, level));
                if (box == null) continue;
                double top = box.topAt(x, z);
                if (Double.isFinite(top) && y <= top) {
                    double face = dy < 0 ? Math.clamp((top - drop - ey) / dy, last, t) : t;
                    markFocus(ex, ez, dx, dz, face, hits);
                    if (dy < 0 && y >= top - 1 && t > start) {
                        double base = face - 1 / dy;
                        if (base < reach && base <= face * 1.1) {
                            int bx = (int) Math.floor(ex + dx * base), bz = (int) Math.floor(ez + dz * base);
                            Box other = held.at(level, Far.column(bx, level), Far.column(bz, level));
                            if (other != null && Math.abs(other.topAt(bx, bz) - top) < 1)
                                markFocus(ex, ez, dx, dz, base, hits);
                        }
                    }
                    return;
                }
                break;
            }
            last = t;
        }
    }

    private void markFocus(double ex, double ez, double dx, double dz, double distance,
                           Visibility hits) {
        int x = (int) Math.floor(ex + dx * distance), z = (int) Math.floor(ez + dz * distance);
        // A one-block rounding difference at a column edge can select the opposite
        // sibling group. Include both sides at boundaries, for the top and base hits.
        if (hits.aim != null) {
            // Suppress sub-centimetre drift from float pitch or sin(pi) at a boundary.
            int ax0 = (int) Math.floor(ex + hits.aimX * distance + 0.01);
            int az0 = (int) Math.floor(ez + hits.aimZ * distance + 0.01);
            int cx = Far.column(ax0, finest), cz = Far.column(az0, finest);
            hits.aim.add(hits.centers++, Far.key(finest, cx, cz));
            for (int ax = Far.column(ax0 - 1, finest); ax <= Far.column(ax0 + 1, finest); ax++)
                for (int az = Far.column(az0 - 1, finest); az <= Far.column(az0 + 1, finest); az++)
                    if (ax != cx || az != cz) hits.aim.add(Far.key(finest, ax, az));
        }
        for (int level = Far.MAX_LEVEL; level > finest; level--) {
            int cx = Far.column(x, level), cz = Far.column(z, level);
            int width = Far.width(level);
            // A small apron protects detail at a column edge without splitting a whole cone.
            for (int v = -1; v <= 1; v++) for (int u = -1; u <= 1; u++) {
                int ax = cx + u, az = cz + v;
                // A hit on a split plane can round to either side. Treat the one-block
                // neighbourhood equally, including the negative side of the origin.
                boolean core = x >= ax * width - 1 && x <= (ax + 1) * width
                        && z >= az * width - 1 && z <= (az + 1) * width;
                if (!core && hits.edge(Far.key(level, ax, az)) == Float.POSITIVE_INFINITY && level > finest + 3) continue;
                hits.improve(level, ax, az, core ? -2 : -1, (float) distance);
            }
        }
    }

    private boolean rayRefined(int level, int cx, int cz, @Nullable Box column, @Nullable Horizon horizon, boolean hysteresis, boolean focus,
            double eyeX, double eyeY, double eyeZ, double fx, double fy, double fz,
            double rx, double ry, double rz, double ux, double uy, double uz, double thH, double thV) {
        if (level <= finest) return false;
        int width = Far.width(level);
        double ox = (cx + 0.5) * width - eyeX, oz = (cz + 0.5) * width - eyeZ;
        double vertical = column == null ? height : Math.max(0, Math.max(column.lowY() - drop(cx, cz, width) - eyeY, eyeY - column.highY()));
        double flat = Math.sqrt(ox * ox + oz * oz);
        double range = Far.hole(level) * width * zoom * SHARPER;
        // Spend at most two extra levels on the focus. Stop once a child would
        // subtend less than about half a pixel at 1080p with a 70 degree view.
        if (focus) range = Math.max(range, Math.min(4 * range, Far.voxel(level - 1) * zoom * 1540));
        if (Math.max(flat, vertical) > range) return false;
        boolean nearHoriz = flat - width * 0.36 < nearBlocks;
        boolean nearVert = vertical - CAMERA < Cubic.VERTICAL_RADIUS * 16.0;
        if (level - 1 < Far.MIN_LEVEL && nearHoriz && nearVert) return false;
        if (!hysteresis || column == null) return true;
        return inExpandedFrustum(cx, cz, width, column.lowY(), column.highY(),
                eyeX, eyeY, eyeZ, fx, fy, fz, rx, ry, rz, ux, uy, uz, thH, thV, 1.65)
                && (horizon == null || !horizon.hidden((cx + 0.5) * width, (cz + 0.5) * width, width / 2.0, column.highY() + 2 * column.voxel()));
    }

    private boolean inExpandedFrustum(int cx, int cz, int width, double lowY, double highY,
            double eyeX, double eyeY, double eyeZ, double fx, double fy, double fz,
            double rx, double ry, double rz, double ux, double uy, double uz, double thH, double thV, double scale) {
        double bottom = lowY - drop(cx, cz, width);
        double ox = (cx + 0.5) * width - eyeX;
        double oy = (bottom + highY) * 0.5 - eyeY;
        double oz = (cz + 0.5) * width - eyeZ;
        double halfH = Math.max(0.0, (highY - bottom) * 0.5);
        double rad = Math.sqrt(0.5 * width * width + halfH * halfH);
        double ahead = ox * fx + oy * fy + oz * fz;
        if (ahead + rad <= 0.0) return false;
        if (ahead <= rad) return true;
        double rightOff = Math.abs(ox * rx + oy * ry + oz * rz);
        double upOff = Math.abs(ox * ux + oy * uy + oz * uz);
        double maxH = thH * scale;
        double maxV = thV * scale;
        return rightOff <= ahead * maxH + rad * Math.hypot(1.0, maxH)
                && upOff <= ahead * maxV + rad * Math.hypot(1.0, maxV);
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
        boolean nearHoriz = Math.sqrt(ox * ox + oz * oz) - width * 0.36 < nearBlocks;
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
