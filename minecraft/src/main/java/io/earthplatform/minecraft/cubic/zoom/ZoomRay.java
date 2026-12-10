package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.geography.globe.MercatorGrid;
import javax.annotation.Nullable;

/**
 * Server-side look-ray march against generated terrain ({@code max(surfaceY, waterY, skyTopY)} plus optional
 * tree-canopy margin), accounting for the clamped Earth curvature visual drop ({@code EarthView} math) when Earth
 * curvature is active. Uses clearance-aware adaptive stepping and binary refinement so narrow mountain ridges and peaks
 * remain crisp targets out to the full 397 km far reach. Runs on a worker thread so the server thread never blocks on
 * surface height queries.
 */
public final class ZoomRay {
    /** Default farthest distance marched, in blocks (400 km, covering the full 397 km far reach). */
    public static final double MAX_REACH = 400_000.0;
    /** The Earth's mean radius, in metres (matches client {@code EarthView.RADIUS}). */
    public static final double CURVE_RADIUS = 6_371_000.0;
    /** Web Mercator's equatorial radius, in metres (matches {@link MercatorGrid#RADIUS}). */
    public static final double MERCATOR_RADIUS = MercatorGrid.RADIUS;
    /** How far around the camera, in blocks, the ground stays flat before the curve drop begins (matches {@code EarthView.FLAT}). */
    public static final double CURVE_FLAT = 2_000.0;
    /** Vertical clearance below which canopy headroom is consulted and ray steps tighten over ridges. */
    private static final double CANOPY_MARGIN = 24.0;
    private static final double GRAZE_CLEARANCE = 96.0;

    private ZoomRay() {}

    /**
     * Blocks per ground metre at block Z for a Web Mercator world of {@code metresPerBlock} at the equator;
     * 1 for flat worlds ({@code metresPerBlock <= 0}).
     */
    public static double blocksPerMetre(double metresPerBlock, double z) {
        return metresPerBlock > 0 && Double.isFinite(metresPerBlock) && Double.isFinite(z)
                ? Math.cosh(z * metresPerBlock / MERCATOR_RADIUS) / metresPerBlock : 1.0;
    }

    /**
     * Blocks per ground metre at {@code (x, z)} for any {@link GlobeProjection} (Web Mercator or BTE Dymaxion);
     * 1 when {@code projection} is null. Matches client {@code FarRenderer#hazeScale(double, double)}.
     */
    public static double blocksPerMetre(@Nullable GlobeProjection projection, double x, double z) {
        if (projection == null) return 1.0;
        if (!projection.isWebMercator()) {
            double mpb = projection.groundMetresPerBlock(x, z);
            return mpb > 0 && Double.isFinite(mpb) ? 1.0 / mpb : 1.0;
        }
        return blocksPerMetre(projection.metresPerBlock(), z);
    }

    /** The Earth's own drop per square block: {@code d^2 / (2R)} metres at {@code d} metres. */
    public static float fullCurvature(double blocksPerMetre) {
        return (float) (1.0 / (2.0 * CURVE_RADIUS * blocksPerMetre));
    }

    /**
     * The drop per square block past {@link #CURVE_FLAT}, for a camera this high above the ground: none up to 1,500
     * blocks, the Earth's own by 6,000, and none under a shader pack (matches client {@code EarthView#curvature}).
     */
    public static float curvature(double heightAboveGround, double blocksPerMetre, boolean shaderPack) {
        if (shaderPack || !Double.isFinite(heightAboveGround) || !(blocksPerMetre > 0)) return 0.0F;
        double t = Math.clamp((heightAboveGround - 1500.0) / 4500.0, 0.0, 1.0);
        return (float) (t * t * (3.0 - 2.0 * t)) * fullCurvature(blocksPerMetre);
    }

    /**
     * Clamps a client-reported curvature to what a camera at {@code heightAboveGround} in a world with
     * {@code blocksPerMetre} could legitimately have ({@code [0, curvature(heightAboveGround, blocksPerMetre, false)]}).
     */
    public static float clampCurvature(float requested, double heightAboveGround, double blocksPerMetre) {
        if (!Float.isFinite(requested) || requested <= 0.0F) return 0.0F;
        float max = curvature(heightAboveGround, blocksPerMetre, false);
        return Math.min(requested, max);
    }

    /** How far below its flat place a point {@code (dx, dz)} from the camera is drawn under {@code curvature}, in blocks. */
    public static double curveDrop(double dx, double dz, float curvature) {
        double r = Math.max(0.0, Math.hypot(dx, dz) - CURVE_FLAT);
        return curvature * r * r;
    }

    /** Returns {@code max(surfaceY(x, z), waterY(x, z))} (and optionally sky top) for a block column. */
    @FunctionalInterface
    public interface SurfaceLookup {
        int topAt(int x, int z);

        /**
         * Optional canopy/structure headroom above {@link #topAt} when the ray grazes within {@value #CANOPY_MARGIN}
         * blocks of terrain. Default leaves {@code baseTop} unchanged.
         */
        default int canopyAt(int x, int z, int baseTop) { return baseTop; }
    }

    /** Where the look ray meets terrain, in world block coordinates (true uncurved world Y). */
    public record Hit(double x, double y, double z, double distance) {}

    /**
     * Marches from {@code (eyeX, eyeY, eyeZ)} along unit direction {@code (lookX, lookY, lookZ)} up to {@code maxReach}
     * blocks, returning the first terrain hit or null if the ray clears all terrain (e.g. looking at the sky).
     */
    @Nullable
    public static Hit march(SurfaceLookup surface, double eyeX, double eyeY, double eyeZ,
                            double lookX, double lookY, double lookZ, float curvature,
                            double maxReach, int highestPossibleY) {
        if (!Double.isFinite(eyeX) || !Double.isFinite(eyeY) || !Double.isFinite(eyeZ)
                || !Double.isFinite(lookX) || !Double.isFinite(lookY) || !Double.isFinite(lookZ)
                || !(maxReach > 0)) {
            return null;
        }
        double reach = Math.min(maxReach, MAX_REACH);
        double hSpeed = Math.hypot(lookX, lookZ);
        double prevT = 0;
        for (double t = 16; t <= reach; ) {
            double dx = lookX * t, dz = lookZ * t;
            double px = eyeX + dx, py = eyeY + lookY * t, pz = eyeZ + dz;
            double drop = curvature > 0 ? curveDrop(dx, dz, curvature) : 0;
            double effectiveY = py + drop;
            // Looking level/upward (or curving upward past Earth's horizon) above the world's highest possible terrain can never hit ground.
            double hDist = hSpeed * t;
            double slopeY = lookY + (curvature > 0 && hDist > CURVE_FLAT ? 2.0 * curvature * (hDist - CURVE_FLAT) * hSpeed : 0.0);
            if (slopeY >= 0 && effectiveY > highestPossibleY + 64.0) return null;
            int bx = (int) Math.floor(px), bz = (int) Math.floor(pz);
            int ground = surface.topAt(bx, bz);
            if (effectiveY <= ground + CANOPY_MARGIN) {
                ground = Math.max(ground, surface.canopyAt(bx, bz, ground));
            }
            if (effectiveY <= ground) {
                double hitT = refine(surface, eyeX, eyeY, eyeZ, lookX, lookY, lookZ, curvature, prevT, t);
                double hitDx = lookX * hitT, hitDz = lookZ * hitT;
                double hitDrop = curvature > 0 ? curveDrop(hitDx, hitDz, curvature) : 0;
                return new Hit(eyeX + hitDx, eyeY + lookY * hitT + hitDrop, eyeZ + hitDz, hitT);
            }
            double clearance = effectiveY - ground;
            double baseStep = effectiveY > highestPossibleY + 32.0
                    ? Math.max(8.0, Math.min(256.0, t / 128.0))
                    : Math.max(4.0, Math.min(64.0, t / 256.0));
            double step = clearance < GRAZE_CLEARANCE
                    ? Math.max(4.0, Math.min(baseStep, clearance * 0.5))
                    : baseStep;
            prevT = t;
            t += step;
        }
        return null;
    }

    private static double refine(SurfaceLookup surface, double eyeX, double eyeY, double eyeZ,
                                 double lookX, double lookY, double lookZ, float curvature,
                                 double lo, double hi) {
        double a = lo, b = hi;
        for (int i = 0; i < 10 && b - a > 0.5; i++) {
            double mid = 0.5 * (a + b);
            double dx = lookX * mid, dz = lookZ * mid;
            double py = eyeY + lookY * mid + (curvature > 0 ? curveDrop(dx, dz, curvature) : 0);
            int bx = (int) Math.floor(eyeX + dx), bz = (int) Math.floor(eyeZ + dz);
            int ground = surface.topAt(bx, bz);
            if (py <= ground + CANOPY_MARGIN) {
                ground = Math.max(ground, surface.canopyAt(bx, bz, ground));
            }
            if (py <= ground) b = mid;
            else a = mid;
        }
        return b;
    }
}
