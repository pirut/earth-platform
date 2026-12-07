package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.EarthPlatformMod;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.core.SectionPos;

/**
 * Sable's Rapier physics runs in 32-bit floats, which hold whole numbers exactly only up to about
 * 8 million and keep a hundredth of a block only within about 100,000. Earth coordinates reach tens of
 * millions of blocks, so a ship there was snapped to coarse positions and shook. This keeps one physics
 * scene near zero: every world position handed to Rapier has a whole-chunk origin subtracted, and every
 * pose read back has it added again.
 *
 * <p>The origin is picked from the first ship or terrain chunk the scene sees. It then follows what is in
 * the scene: once a ship, box or contraption is more than {@link #REBASE_AT} blocks from it, the whole
 * scene is moved so the origin sits in the middle of everything again ({@link #rebase}). Ships keep their
 * speed and spin; terrain, world anchors of constraints, ropes and contraptions fixed in the world move
 * with them. Ships far apart in one world share the middle, so each keeps the precision of its distance
 * from that middle. A scene exists here only for cubic levels, and only after something of the world
 * has been given to it.
 */
public final class SableOrigin {
    /** The id Sable uses for the world itself in a constraint. */
    public static final int WORLD = -1;

    /** How far (blocks, on x or z) anything may get from the origin before the scene is moved; floats keep 1/2000 of a block here. */
    public static final int REBASE_AT = 4096;

    /** {@code -Dearthplatform.sable.followShips=false} keeps the origin where the first ship put it, as before. */
    public static final boolean FOLLOW = !"false".equals(System.getProperty("earthplatform.sable.followShips"));

    /**
     * The native calls a rebase needs, bound to one scene. Positions are in the scene's own (shifted)
     * space. See {@code SableNatives} for the real one.
     */
    public interface Natives {
        void getPose(int id, double[] pose);

        void teleport(int id, double x, double y, double z, double qx, double qy, double qz, double qw);

        void removeChunk(int x, int y, int z);

        void addChunk(int x, int y, int z, int[] data);

        void moveContraption(int id, double[] centerOfMass, double[] pose, double[] velocity);

        boolean constraintValid(long handle);

        void setFrame(long handle, int side, double x, double y, double z, double qx, double qy, double qz, double qw);

        void setMotor(long handle, int axis, double target, double stiffness, double damping, boolean limited, double max);

        double[] queryRope(long rope);

        void removeRope(long rope);

        long createRope(double radius, double firstLength, double[] points, int count);

        void attachRope(long rope, int body, double x, double y, double z, boolean end);
    }

    private static final Long2ObjectMap<SableOrigin> SCENES = Long2ObjectMaps.synchronize(new Long2ObjectOpenHashMap<>());

    /** World terrain sections in the scene, by section, with the data last given for each (kept to move them). */
    private final Long2ObjectOpenHashMap<int[]> chunks = new Long2ObjectOpenHashMap<>();
    /** Ships and boxes, whose poses are read back on a rebase. */
    private final IntOpenHashSet bodies = new IntOpenHashSet();
    /** Contraptions fixed in the world, to their last centre of mass, world pose and velocity. */
    private final Int2ObjectOpenHashMap<double[][]> worldContraptions = new Int2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Joint> joints = new Long2ObjectOpenHashMap<>();
    /** Ropes by the handle Sable knows them by (the handle at creation), which a rebase may have replaced. */
    private final Long2ObjectOpenHashMap<Rope> ropes = new Long2ObjectOpenHashMap<>();
    private boolean set;
    private int ox, oz;
    private int live;
    private boolean rebaseFailed;

    /** A constraint with at least one end in the world. */
    private static final class Joint {
        /** World-space frame (x, y, z, qx, qy, qz, qw) of each end in the world, null for an end on a body. */
        final double[][] frames = new double[2][];
        /** For the physics staff's free constraint: its world anchor's x and z and frame rotation; see the constraint mixin. */
        @Nullable double[] staff;
        double[] shift;
        /** The last motor call on each linear axis, as Sable made it, to send again after the staff's shift changes. */
        final double[][] motors = new double[3][];
        final boolean[] limited = new boolean[3];
    }

    private static final class Rope {
        long handle;
        final double radius;
        double firstLength;
        /** Start and end attachments: body id, then x, y, z (world space for the world). */
        final double[][] ends = new double[2][];

        Rope(long handle, double radius, double firstLength) {
            this.handle = handle;
            this.radius = radius;
            this.firstLength = firstLength;
        }
    }

    /** The scene's origin, created on first use. Only for cubic levels. */
    public static SableOrigin of(long scene) {
        synchronized (SCENES) {
            SableOrigin origin = SCENES.get(scene);
            if (origin == null) SCENES.put(scene, origin = new SableOrigin());
            return origin;
        }
    }

    /** The scene's origin, or null when nothing has been shifted for it. */
    @Nullable public static SableOrigin find(long scene) { return SCENES.get(scene); }

    public static void drop(long scene) { SCENES.remove(scene); }

    SableOrigin() {}

    /** Picks the origin at a chunk when the scene is empty. */
    private void pick(int chunkX, int chunkZ) {
        if (set && (live > 0 || !chunks.isEmpty())) return;
        set = true;
        ox = chunkX;
        oz = chunkZ;
        joints.clear();
        EarthPlatformMod.LOGGER.info("Sable physics origin set to block ({}, {})", chunkX << 4, chunkZ << 4);
    }

    private static int chunkOf(double blocks) { return (int) Math.floor(blocks) >> 4; }

    /** The block offset to subtract from world x and z (zero while there is no origin). */
    public synchronized int blockX() { return set ? ox << 4 : 0; }

    public synchronized int blockZ() { return set ? oz << 4 : 0; }

    public synchronized boolean isSet() { return set; }

    /** A body is about to enter the scene at this world position. */
    public synchronized void bodyAdded(double x, double z) {
        pick(chunkOf(x), chunkOf(z));
        live++;
    }

    public synchronized void bodyRemoved() { live = Math.max(0, live - 1); }

    /** A ship or box with this id is about to enter the scene at this world position. */
    public synchronized void bodyAdded(int id, double x, double z) {
        bodyAdded(x, z);
        bodies.add(id);
    }

    public synchronized void bodyRemoved(int id) {
        if (bodies.remove(id)) bodyRemoved();
    }

    /** Registers the frame Rapier uses for a kinematic collider for its lifetime. */
    public synchronized void contraptionAdded(int id, int mountId, double[] pose) {
        if (mountId == WORLD) {
            bodyAdded(pose[0], pose[2]);
            worldContraptions.put(id, new double[][] {new double[3], pose.clone(), new double[6]});
            toPhysicsPose(pose);
        } else {
            live++;
        }
    }

    public synchronized void contraptionRemoved(int id) {
        worldContraptions.remove(id);
        bodyRemoved();
    }

    /** A ship-mounted collider's pose is already relative to its parent. */
    public synchronized void contraptionToPhysics(int id, double[] pose) {
        contraptionMoved(id, null, pose, null);
    }

    /** A contraption is about to be moved; a world one is remembered (to move it again on a rebase) and shifted. */
    public synchronized void contraptionMoved(int id, @Nullable double[] centerOfMass, double[] pose, @Nullable double[] velocity) {
        double[][] last = worldContraptions.get(id);
        if (last == null) return;
        if (centerOfMass != null) last[0] = centerOfMass.clone();
        last[1] = pose.clone();
        if (velocity != null) last[2] = velocity.clone();
        toPhysicsPose(pose);
    }

    /** Pose arrays start with x, y, z, followed by the orientation. */
    public synchronized void toPhysicsPose(double[] pose) {
        pose[0] -= blockX();
        pose[2] -= blockZ();
    }

    /**
     * A world terrain section is about to enter the scene (see {@link #chunkX} for where it goes). Its
     * physics data is kept to move it on a rebase; Sable makes a new array for every section.
     */
    public synchronized void chunkAdded(int x, int y, int z, int[] data) {
        pick(x, z);
        chunks.put(SectionPos.asLong(x, y, z), data);
    }

    public synchronized void chunkRemoved(int x, int y, int z) { chunks.remove(SectionPos.asLong(x, y, z)); }

    /** A world block's physics state changed; keeps the remembered section data current. */
    public synchronized void blockChanged(int x, int y, int z, int state) {
        int[] data = chunks.get(SectionPos.asLong(x >> 4, y >> 4, z >> 4));
        if (data != null) data[(x & 15) + ((z & 15) << 4) + ((y & 15) << 8)] = state;
    }

    public synchronized int chunkX(int x) { return set ? x - ox : x; }

    public synchronized int chunkZ(int z) { return set ? z - oz : z; }

    /** Shifts the x and z of a flat array of x, y, z triples, as for a rope's points. */
    public synchronized void toPhysics(double[] triples, int count) {
        for (int i = 0; i < count; i++) {
            triples[i * 3] -= blockX();
            triples[i * 3 + 2] -= blockZ();
        }
    }

    /** The inverse of {@link #toPhysics}. */
    public synchronized void fromPhysics(double[] triples) {
        for (int i = 0; i + 2 < triples.length; i += 3) {
            triples[i] += blockX();
            triples[i + 2] += blockZ();
        }
    }

    /**
     * Collision reports come back as 15 numbers each: body a, body b, force, two normals, then a point on
     * each body in that body's space. For the world (id -1) that space is the scene's, so those points get
     * the origin back.
     */
    public synchronized void collisionsFromPhysics(double[] reports) {
        for (int i = 0; i + 14 < reports.length; i += 15) {
            if ((int) reports[i] == WORLD) {
                reports[i + 9] += blockX();
                reports[i + 11] += blockZ();
            }
            if ((int) reports[i + 1] == WORLD) {
                reports[i + 12] += blockX();
                reports[i + 14] += blockZ();
            }
        }
    }

    // ---- Constraints --------------------------------------------------------------------------------

    /** Records which frames of a new constraint are anchored in the world (frames unknown: not moved on a rebase). */
    public synchronized void constraintAdded(long handle, int bodyA, int bodyB) { constraintAdded(handle, bodyA, bodyB, null, null); }

    /**
     * Records a new constraint. The frames are its two ends as Sable gave them, x, y, z then a rotation
     * (x, y, z, w); only ends in the world are kept, to move with the scene on a rebase.
     */
    public synchronized void constraintAdded(long handle, int bodyA, int bodyB, @Nullable double[] frameA, @Nullable double[] frameB) {
        if (bodyA != WORLD && bodyB != WORLD) return;
        Joint joint = new Joint();
        if (bodyA == WORLD) joint.frames[0] = frameA == null ? new double[0] : frameA.clone();
        if (bodyB == WORLD) joint.frames[1] = frameB == null ? new double[0] : frameB.clone();
        joints.put(handle, joint);
    }

    public synchronized void constraintRemoved(long handle) { joints.remove(handle); }

    /**
     * The physics staff's free constraint has its world frame at the scene origin and its linear motor
     * targets moved instead (see the constraint mixin). Records the anchor (world x, z) and frame rotation
     * so the move can be worked out again for a new origin, and returns the move for this one.
     */
    public synchronized double[] staffAdded(long handle, double anchorX, double anchorZ, double qx, double qy, double qz, double qw) {
        Joint joint = joints.get(handle);
        if (joint == null) joints.put(handle, joint = new Joint());
        joint.frames[0] = null;
        joint.staff = new double[] {anchorX, anchorZ, qx, qy, qz, qw};
        joint.shift = staffShift(joint.staff, blockX(), blockZ());
        return joint.shift;
    }

    /** The world origin's offset from the anchor, in the frame's own axes: what linear motor targets lose. */
    static double[] staffShift(double[] staff, double originX, double originZ) {
        return inverseRotate(staff[2], staff[3], staff[4], staff[5], originX - staff[0], 0, originZ - staff[1]);
    }

    /** Remembers that a constraint's world frame was moved, so its linear motor targets must move with it. */
    public synchronized void motorShift(long handle, double[] shift) {
        Joint joint = joints.get(handle);
        if (joint == null) joints.put(handle, joint = new Joint());
        joint.shift = shift;
    }

    @Nullable public synchronized double[] motorShift(long handle) {
        Joint joint = joints.get(handle);
        return joint == null ? null : joint.shift;
    }

    /** A motor call as Sable made it; remembered for the staff's linear axes so a rebase can send it again. */
    public synchronized void motorSet(long handle, int axis, double target, double stiffness, double damping, boolean limited, double max) {
        Joint joint = joints.get(handle);
        if (joint == null || joint.shift == null || axis < 0 || axis > 2) return;
        joint.motors[axis] = new double[] {target, stiffness, damping, max};
        joint.limited[axis] = limited;
    }

    /** Whether frame 0 or 1 of a constraint is anchored in the world. */
    public synchronized boolean worldFrame(long handle, int frame) {
        if (!set) return false;
        Joint joint = joints.get(handle);
        return joint != null && (joint.frames[frame] != null || frame == 0 && joint.staff != null);
    }

    /** A world frame was set again (world space, before the shift); remembered for a rebase. */
    public synchronized void frameSet(long handle, int frame, double x, double y, double z, double qx, double qy, double qz, double qw) {
        Joint joint = joints.get(handle);
        if (joint == null) return;
        joint.frames[frame] = new double[] {x, y, z, qx, qy, qz, qw};
        if (frame == 0) joint.staff = null;
    }

    /**
     * The rotation Rapier gives a hinge's frame from its axis (Pixar's orthonormal basis, as in Rapier's
     * {@code complete_ang_frame}), so a hinge end in the world can be set again with the same rotation.
     */
    public static double[] hingeFrame(double ax, double ay, double az) {
        double length = Math.sqrt(ax * ax + ay * ay + az * az);
        if (length == 0) return new double[] {0, 0, 0, 1};
        double x = ax / length, y = ay / length, z = az / length;
        double sign = Math.copySign(1.0, z);
        double a = -1.0 / (sign + z);
        double b = x * y * a;
        double[] u = {1.0 + sign * x * x * a, sign * b, -sign * x};
        double[] v = {b, sign + y * y * a, -y};
        return fromColumns(x, y, z, u[0], u[1], u[2], v[0], v[1], v[2]);
    }

    /** Quaternion (x, y, z, w) of the rotation matrix with these columns. */
    private static double[] fromColumns(double m00, double m10, double m20, double m01, double m11, double m21, double m02, double m12, double m22) {
        double trace = m00 + m11 + m22;
        double qx, qy, qz, qw;
        if (trace > 0) {
            double s = Math.sqrt(trace + 1.0) * 2;
            qw = 0.25 * s;
            qx = (m21 - m12) / s;
            qy = (m02 - m20) / s;
            qz = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(1.0 + m00 - m11 - m22) * 2;
            qw = (m21 - m12) / s;
            qx = 0.25 * s;
            qy = (m01 + m10) / s;
            qz = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = Math.sqrt(1.0 + m11 - m00 - m22) * 2;
            qw = (m02 - m20) / s;
            qx = (m01 + m10) / s;
            qy = 0.25 * s;
            qz = (m12 + m21) / s;
        } else {
            double s = Math.sqrt(1.0 + m22 - m00 - m11) * 2;
            qw = (m10 - m01) / s;
            qx = (m02 + m20) / s;
            qy = (m12 + m21) / s;
            qz = 0.25 * s;
        }
        return new double[] {qx, qy, qz, qw};
    }

    /** The inverse of a unit quaternion's rotation applied to a vector. */
    static double[] inverseRotate(double qx, double qy, double qz, double qw, double vx, double vy, double vz) {
        // Conjugate rotation: v' = v + 2w(c x v) + 2 c x (c x v), with c = -q.xyz.
        double cx = -qx, cy = -qy, cz = -qz;
        double tx = 2 * (cy * vz - cz * vy), ty = 2 * (cz * vx - cx * vz), tz = 2 * (cx * vy - cy * vx);
        return new double[] {
                vx + qw * tx + (cy * tz - cz * ty),
                vy + qw * ty + (cz * tx - cx * tz),
                vz + qw * tz + (cx * ty - cy * tx)};
    }

    // ---- Ropes --------------------------------------------------------------------------------------

    /** A new rope; Sable keeps {@code handle} for it from now on. */
    public synchronized void ropeAdded(long handle, double radius, double firstLength) {
        ropes.put(handle, new Rope(handle, radius, firstLength));
    }

    /** The rope's handle in Rapier now (a rebase makes the rope again under a new one). */
    public synchronized long rope(long handle) {
        Rope rope = ropes.get(handle);
        return rope == null ? handle : rope.handle;
    }

    public synchronized void ropeRemoved(long handle) { ropes.remove(handle); }

    public synchronized void ropeFirstLength(long handle, double length) {
        Rope rope = ropes.get(handle);
        if (rope != null) rope.firstLength = length;
    }

    /** An attachment as Sable gave it (world space for the world). */
    public synchronized void ropeAttached(long handle, int body, double x, double y, double z, boolean end) {
        Rope rope = ropes.get(handle);
        if (rope != null) rope.ends[end ? 1 : 0] = new double[] {body, x, y, z};
    }

    /** Adding or removing the rope's first point drops its start attachment in Rapier. */
    public synchronized void ropeStartChanged(long handle) {
        Rope rope = ropes.get(handle);
        if (rope != null) rope.ends[0] = null;
    }

    // ---- Rebase -------------------------------------------------------------------------------------

    /**
     * Moves the scene when something in it has got more than {@link #REBASE_AT} blocks from the origin and
     * a new origin in the middle of everything would bring it well back. Called once a tick, before
     * physics. Returns whether it moved.
     */
    public synchronized boolean maybeRebase(Natives natives) {
        if (!FOLLOW || !set || rebaseFailed || bodies.isEmpty() && worldContraptions.isEmpty()) return false;
        double[] pose = new double[7];
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        try {
            for (int id : bodies) {
                natives.getPose(id, pose);
                minX = Math.min(minX, pose[0]);
                maxX = Math.max(maxX, pose[0]);
                minZ = Math.min(minZ, pose[2]);
                maxZ = Math.max(maxZ, pose[2]);
            }
        } catch (RuntimeException | LinkageError e) {
            return giveUp(e);
        }
        for (double[][] contraption : worldContraptions.values()) {
            double x = contraption[1][0] - blockX(), z = contraption[1][2] - blockZ();
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minZ)) return false;
        double reach = Math.max(Math.max(-minX, maxX), Math.max(-minZ, maxZ));
        if (reach <= REBASE_AT) return false;
        int dx = chunkOf((minX + maxX) / 2) << 4, dz = chunkOf((minZ + maxZ) / 2) << 4;
        double after = Math.max(Math.max(dx - minX, maxX - dx), Math.max(dz - minZ, maxZ - dz));
        if (after > reach - REBASE_AT / 2.0) return false;
        try {
            rebase(natives, dx, dz);
        } catch (RuntimeException | LinkageError e) {
            return giveUp(e);
        }
        return true;
    }

    private boolean giveUp(Throwable e) {
        rebaseFailed = true;
        EarthPlatformMod.LOGGER.warn("Sable physics origin can't follow ships in this Sable version; it stays at block ({}, {})", blockX(), blockZ(), e);
        return false;
    }

    /** Moves everything in the scene by -dx, -dz (whole chunks) and the origin by +dx, +dz. */
    synchronized void rebase(Natives natives, int dx, int dz) {
        int fromX = blockX(), fromZ = blockZ();
        double[] pose = new double[7];
        for (int id : bodies) {
            natives.getPose(id, pose);
            natives.teleport(id, pose[0] - dx, pose[1], pose[2] - dz, pose[3], pose[4], pose[5], pose[6]);
        }
        int cx = dx >> 4, cz = dz >> 4;
        List<Map.Entry<Long, int[]>> sections = new ArrayList<>(chunks.long2ObjectEntrySet());
        for (Map.Entry<Long, int[]> section : sections) {
            long key = section.getKey();
            natives.removeChunk(SectionPos.x(key) - ox, SectionPos.y(key), SectionPos.z(key) - oz);
        }
        for (Map.Entry<Long, int[]> section : sections) {
            long key = section.getKey();
            natives.addChunk(SectionPos.x(key) - ox - cx, SectionPos.y(key), SectionPos.z(key) - oz - cz, section.getValue());
        }
        ox += cx;
        oz += cz;
        int toX = blockX(), toZ = blockZ();
        for (Int2ObjectOpenHashMap.Entry<double[][]> entry : worldContraptions.int2ObjectEntrySet()) {
            double[][] last = entry.getValue();
            double[] shifted = last[1].clone();
            shifted[0] -= toX;
            shifted[2] -= toZ;
            natives.moveContraption(entry.getIntKey(), last[0].clone(), shifted, last[2].clone());
        }
        for (Long2ObjectMap.Entry<Joint> entry : joints.long2ObjectEntrySet()) {
            long handle = entry.getLongKey();
            Joint joint = entry.getValue();
            if (!natives.constraintValid(handle)) continue;
            for (int side = 0; side < 2; side++) {
                double[] frame = joint.frames[side];
                if (frame == null || frame.length < 7) continue;
                natives.setFrame(handle, side, frame[0] - toX, frame[1], frame[2] - toZ, frame[3], frame[4], frame[5], frame[6]);
            }
            if (joint.staff != null) {
                joint.shift = staffShift(joint.staff, toX, toZ);
                for (int axis = 0; axis < 3; axis++) {
                    double[] motor = joint.motors[axis];
                    if (motor != null) natives.setMotor(handle, axis, motor[0] - joint.shift[axis], motor[1], motor[2], joint.limited[axis], motor[3]);
                }
            }
        }
        for (Rope rope : ropes.values()) {
            double[] points = natives.queryRope(rope.handle);
            if (points == null || points.length < 6) continue;
            for (int i = 0; i + 2 < points.length; i += 3) {
                points[i] -= dx;
                points[i + 2] -= dz;
            }
            natives.removeRope(rope.handle);
            rope.handle = natives.createRope(rope.radius, rope.firstLength, points, points.length / 3);
            for (int end = 0; end < 2; end++) {
                double[] at = rope.ends[end];
                if (at == null) continue;
                boolean world = (int) at[0] == WORLD;
                natives.attachRope(rope.handle, (int) at[0], world ? at[1] - toX : at[1], at[2], world ? at[3] - toZ : at[3], end == 1);
            }
        }
        EarthPlatformMod.LOGGER.info("Sable physics origin moved from block ({}, {}) to ({}, {}) to follow ships", fromX, fromZ, toX, toZ);
    }
}
