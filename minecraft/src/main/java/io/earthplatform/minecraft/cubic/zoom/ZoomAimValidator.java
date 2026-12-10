package io.earthplatform.minecraft.cubic.zoom;

import io.earthplatform.minecraft.cubic.net.CubePayloads;
import javax.annotation.Nullable;

/**
 * Validates and clamps a client's {@link CubePayloads.ZoomAim} against the player's authoritative server-side pose,
 * dimension, alive/connected state, and server caps. Runs on the server thread before any ray march or snapshot work.
 */
public final class ZoomAimValidator {
    public static final int MIN_RADIUS = 16;
    /** Base horizontal/vertical tolerance between client camera eye and server eye (covers F5 third-person + latency). */
    public static final double BASE_EYE_TOLERANCE = 12.0;
    /** Maximum eye tolerance even at high flight speed. */
    public static final double MAX_EYE_TOLERANCE = 36.0;
    /** Minimum dot product between client look and server look (~60 degrees max latency divergence). */
    public static final double MIN_LOOK_DOT = 0.5;
    /** Minimum zoom fovFactor to activate a zoom patch. */
    public static final float MIN_FOV_FACTOR = 1.05F;
    /** Maximum allowed nearReach hint, in blocks. */
    public static final double MAX_NEAR_REACH = 2048.0;

    private ZoomAimValidator() {}

    /** Authoritative server-side pose of a player. */
    public record ServerPose(boolean alive, boolean sameDimension,
                             double eyeX, double eyeY, double eyeZ,
                             double lookX, double lookY, double lookZ,
                             double speedBlocksPerTick, double heightAboveGround,
                             double blocksPerMetre, double minNearReachBlocks) {
        /** Convenience overload defaulting {@code minNearReachBlocks} to 0. */
        public ServerPose(boolean alive, boolean sameDimension,
                          double eyeX, double eyeY, double eyeZ,
                          double lookX, double lookY, double lookZ,
                          double speedBlocksPerTick, double heightAboveGround,
                          double blocksPerMetre) {
            this(alive, sameDimension, eyeX, eyeY, eyeZ, lookX, lookY, lookZ,
                    speedBlocksPerTick, heightAboveGround, blocksPerMetre, 0.0);
        }
    }

    /** Validated, clamped aim ready for the worker ray march. */
    public record Validated(boolean active, int sequence,
                            double eyeX, double eyeY, double eyeZ,
                            double lookX, double lookY, double lookZ,
                            float fovFactor, int radius, float curvature, double nearReach) {}

    /** Why an aim packet was rejected (for diagnostics/tests). */
    public enum RejectReason {
        NOT_ALIVE,
        DIMENSION_MISMATCH,
        NON_FINITE,
        BAD_LOOK_LENGTH,
        SPOOFED_EYE,
        LOOK_DIVERGENCE
    }

    public record Result(@Nullable Validated aim, @Nullable RejectReason rejected) {
        public boolean ok() { return aim != null; }
        static Result accept(Validated aim) { return new Result(aim, null); }
        static Result reject(RejectReason reason) { return new Result(null, reason); }
    }

    /** Validates {@code raw} against {@code pose} and clamps radius/curvature/nearReach to {@code maxRadius}. */
    public static Result validate(CubePayloads.ZoomAim raw, ServerPose pose, int maxRadius) {
        if (!pose.alive()) return Result.reject(RejectReason.NOT_ALIVE);
        if (!pose.sameDimension()) return Result.reject(RejectReason.DIMENSION_MISMATCH);
        if (!raw.active()) {
            return Result.accept(new Validated(false, raw.sequence(), pose.eyeX(), pose.eyeY(), pose.eyeZ(),
                    pose.lookX(), pose.lookY(), pose.lookZ(), 1.0F, 0, 0.0F, 0.0));
        }
        if (!Double.isFinite(raw.eyeX()) || !Double.isFinite(raw.eyeY()) || !Double.isFinite(raw.eyeZ())
                || !Double.isFinite(raw.lookX()) || !Double.isFinite(raw.lookY()) || !Double.isFinite(raw.lookZ())
                || !Float.isFinite(raw.fovFactor()) || !Float.isFinite(raw.curvature()) || !Double.isFinite(raw.nearReach())) {
            return Result.reject(RejectReason.NON_FINITE);
        }
        double lx = raw.lookX(), ly = raw.lookY(), lz = raw.lookZ();
        double lenSq = lx * lx + ly * ly + lz * lz;
        if (lenSq < 0.25 || lenSq > 4.0) return Result.reject(RejectReason.BAD_LOOK_LENGTH);
        double invLen = 1.0 / Math.sqrt(lenSq);
        lx *= invLen; ly *= invLen; lz *= invLen;

        double dx = raw.eyeX() - pose.eyeX(), dy = raw.eyeY() - pose.eyeY(), dz = raw.eyeZ() - pose.eyeZ();
        double maxEyeDist = Math.min(MAX_EYE_TOLERANCE, BASE_EYE_TOLERANCE + Math.max(0.0, pose.speedBlocksPerTick()) * 6.0);
        if (dx * dx + dy * dy + dz * dz > maxEyeDist * maxEyeDist) return Result.reject(RejectReason.SPOOFED_EYE);

        double sLenSq = pose.lookX() * pose.lookX() + pose.lookY() * pose.lookY() + pose.lookZ() * pose.lookZ();
        if (sLenSq > 1e-6) {
            double sInv = 1.0 / Math.sqrt(sLenSq);
            double dot = lx * (pose.lookX() * sInv) + ly * (pose.lookY() * sInv) + lz * (pose.lookZ() * sInv);
            if (dot < MIN_LOOK_DOT) return Result.reject(RejectReason.LOOK_DIVERGENCE);
        }

        float fov = Math.clamp(raw.fovFactor(), 1.0F, 100.0F);
        if (fov < MIN_FOV_FACTOR) {
            return Result.accept(new Validated(false, raw.sequence(), raw.eyeX(), raw.eyeY(), raw.eyeZ(),
                    lx, ly, lz, fov, 0, 0.0F, 0.0));
        }

        int ceil = Math.max(MIN_RADIUS, maxRadius);
        int radius = Math.clamp(raw.requestedRadius(), MIN_RADIUS, ceil);
        // Allow small +16 block height headroom for client vs server ground estimate differences.
        float curvature = ZoomRay.clampCurvature(raw.curvature(), pose.heightAboveGround() + 16.0, pose.blocksPerMetre());
        double minNear = Double.isFinite(pose.minNearReachBlocks())
                ? Math.clamp(pose.minNearReachBlocks(), 0.0, MAX_NEAR_REACH) : 0.0;
        double nearReach = Math.max(minNear, Math.clamp(raw.nearReach(), 0.0, MAX_NEAR_REACH));
        return Result.accept(new Validated(true, raw.sequence(), raw.eyeX(), raw.eyeY(), raw.eyeZ(),
                lx, ly, lz, fov, radius, curvature, nearReach));
    }
}
