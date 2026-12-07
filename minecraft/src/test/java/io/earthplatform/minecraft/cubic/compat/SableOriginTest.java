package io.earthplatform.minecraft.cubic.compat;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.SectionPos;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SableOriginTest {
    private static final double X = 3_960_000;
    private static final double Z = -4_176_000;

    @Test void mountedContraptionKeepsItsLeverArm() {
        SableOrigin origin = SableOrigin.of(1);
        try {
            origin.bodyAdded(X, Z);
            double[] initialPose = {20_480_002.5, 95.25, 20_480_000.75, 0, 0, 0, 1};
            double[] unshifted = initialPose.clone();
            origin.contraptionAdded(2, 1, initialPose);
            assertArrayEquals(unshifted, initialPose);

            double[] localPose = {2.5, 0.25, -0.75, 0, 0, 0, 1};
            origin.contraptionToPhysics(2, localPose);
            assertArrayEquals(new double[] {2.5, 0.25, -0.75, 0, 0, 0, 1}, localPose);

            Quaterniond rotation = new Quaterniond().rotateY(Math.PI / 2);
            Vector3d body = new Vector3d(X + 1, 95, Z + 2);
            Vector3d physicsBody = new Vector3d(body).sub(origin.blockX(), 0, origin.blockZ());
            Vector3d contact = rotation.transform(new Vector3d().set(localPose)).add(physicsBody);
            Vector3d torque = contact.sub(physicsBody).cross(0, 1, 0);
            Vector3d worldContact = rotation.transform(new Vector3d(2.5, 0.25, -0.75)).add(body);
            Vector3d expectedTorque = worldContact.sub(body).cross(0, 1, 0);
            assertEquals(expectedTorque.x, torque.x, 1.0e-9);
            assertEquals(expectedTorque.y, torque.y, 1.0e-9);
            assertEquals(expectedTorque.z, torque.z, 1.0e-9);
        } finally {
            SableOrigin.drop(1);
        }
    }

    @Test void worldContraptionUsesSceneOriginUntilRemoved() {
        SableOrigin origin = SableOrigin.of(2);
        try {
            double[] pose = {X + 2.5, 95, Z - 0.75, 0, 0, 0, 1};
            origin.contraptionAdded(3, SableOrigin.WORLD, pose);
            assertArrayEquals(new double[] {2.5, 95, 15.25, 0, 0, 0, 1}, pose);

            double[] updated = {X + 3.25, 96, Z + 0.125, 0, 0, 1, 0};
            origin.contraptionToPhysics(3, updated);
            assertArrayEquals(new double[] {3.25, 96, 16.125, 0, 0, 1, 0}, updated);

            origin.contraptionRemoved(3);
            origin.bodyAdded(X + 160, Z - 160);
            assertEquals(X + 160, origin.blockX());
            assertEquals(Z - 160, origin.blockZ());
            origin.contraptionAdded(3, 4, new double[] {0, 0, 0, 0, 0, 0, 1});

            double[] mounted = {1.5, 0, 0, 0, 0, 0, 1};
            origin.contraptionToPhysics(3, mounted);
            assertArrayEquals(new double[] {1.5, 0, 0, 0, 0, 0, 1}, mounted);
        } finally {
            SableOrigin.drop(2);
        }
    }

    /** A scene that keeps what it is told, in its own (shifted) space. */
    private static final class Scene implements SableOrigin.Natives {
        final Int2ObjectOpenHashMap<double[]> poses = new Int2ObjectOpenHashMap<>();
        final Long2ObjectOpenHashMap<int[]> chunks = new Long2ObjectOpenHashMap<>();
        final Int2ObjectOpenHashMap<double[]> contraptions = new Int2ObjectOpenHashMap<>();
        final Map<String, double[]> frames = new HashMap<>();
        final Map<String, double[]> motors = new HashMap<>();
        final Long2ObjectOpenHashMap<double[]> ropes = new Long2ObjectOpenHashMap<>();
        final List<String> attachments = new ArrayList<>();
        long nextRope = 100;

        @Override public void getPose(int id, double[] pose) { System.arraycopy(poses.get(id), 0, pose, 0, 7); }

        @Override public void teleport(int id, double x, double y, double z, double qx, double qy, double qz, double qw) {
            poses.put(id, new double[] {x, y, z, qx, qy, qz, qw});
        }

        @Override public void removeChunk(int x, int y, int z) { assertNotNull(chunks.remove(SectionPos.asLong(x, y, z))); }

        @Override public void addChunk(int x, int y, int z, int[] data) { assertNull(chunks.put(SectionPos.asLong(x, y, z), data)); }

        @Override public void moveContraption(int id, double[] centerOfMass, double[] pose, double[] velocity) { contraptions.put(id, pose); }

        @Override public boolean constraintValid(long handle) { return true; }

        @Override public void setFrame(long handle, int side, double x, double y, double z, double qx, double qy, double qz, double qw) {
            frames.put(handle + "/" + side, new double[] {x, y, z, qx, qy, qz, qw});
        }

        @Override public void setMotor(long handle, int axis, double target, double stiffness, double damping, boolean limited, double max) {
            motors.put(handle + "/" + axis, new double[] {target, stiffness, damping, max});
        }

        @Override public double[] queryRope(long rope) { return ropes.get(rope).clone(); }

        @Override public void removeRope(long rope) { assertNotNull(ropes.remove(rope)); }

        @Override public long createRope(double radius, double firstLength, double[] points, int count) {
            assertEquals(points.length, count * 3);
            ropes.put(nextRope, points.clone());
            return nextRope++;
        }

        @Override public void attachRope(long rope, int body, double x, double y, double z, boolean end) {
            attachments.add(rope + " " + body + " " + x + " " + y + " " + z + " " + end);
        }
    }

    @Test void staysPutWhileShipsAreNear() {
        SableOrigin origin = new SableOrigin();
        Scene scene = new Scene();
        origin.bodyAdded(1, X, Z);
        scene.poses.put(1, new double[] {SableOrigin.REBASE_AT - 10, 70, -SableOrigin.REBASE_AT + 10, 0, 0, 0, 1});
        assertFalse(origin.maybeRebase(scene));
        assertEquals(X, origin.blockX());
    }

    @Test void followsAShipThatFliesAway() {
        SableOrigin origin = new SableOrigin();
        Scene scene = new Scene();
        origin.bodyAdded(1, X + 8, Z + 8);
        int[] ground = new int[4096];
        ground[5] = 42;
        int sx = (int) X >> 4, sz = (int) Z >> 4;
        origin.chunkAdded(sx + 1, 4, sz, ground);
        scene.chunks.put(SectionPos.asLong(origin.chunkX(sx + 1), 4, origin.chunkZ(sz)), ground);

        // 100 km east, still flying: the ship keeps its height, turn and position in the world.
        double[] pose = {100_000.5, 300.25, -7.75, 0, 0.3826834, 0, 0.9238795};
        scene.poses.put(1, pose.clone());
        assertTrue(origin.maybeRebase(scene));
        double[] moved = scene.poses.get(1);
        assertEquals(X + pose[0], moved[0] + origin.blockX(), 0);
        assertEquals(Z + pose[2], moved[2] + origin.blockZ(), 0);
        assertEquals(pose[1], moved[1], 0);
        assertArrayEquals(new double[] {pose[3], pose[4], pose[5], pose[6]}, new double[] {moved[3], moved[4], moved[5], moved[6]});
        assertTrue(Math.abs(moved[0]) < 16 && Math.abs(moved[2]) < 16, "ship near the new origin");
        assertEquals(0, origin.blockX() % 16);

        // The ground section moved with it, keyed by its new place in the scene, with the same data.
        assertEquals(1, scene.chunks.size());
        assertTrue(scene.chunks.get(SectionPos.asLong(origin.chunkX(sx + 1), 4, origin.chunkZ(sz))) == ground);

        // Nothing more to do until it flies off again.
        assertFalse(origin.maybeRebase(scene));
    }

    @Test void shipsFarApartShareTheMiddleWithoutThrashing() {
        SableOrigin origin = new SableOrigin();
        Scene scene = new Scene();
        origin.bodyAdded(1, X, Z);
        origin.bodyAdded(2, X, Z);
        scene.poses.put(1, new double[] {0, 64, 0, 0, 0, 0, 1});
        scene.poses.put(2, new double[] {60_000, 64, 0, 0, 0, 0, 1});
        assertTrue(origin.maybeRebase(scene));
        assertEquals(30_000, origin.blockX() - (int) X, 16);
        assertEquals(-30_000, scene.poses.get(1)[0], 16);
        assertFalse(origin.maybeRebase(scene), "already as central as it gets");
    }

    @Test void worldAnchorsContraptionsAndRopesMoveWithTheScene() {
        SableOrigin origin = new SableOrigin();
        Scene scene = new Scene();
        origin.bodyAdded(1, X, Z);
        scene.poses.put(1, new double[] {50_000, 80, 0, 0, 0, 0, 1});

        double[] contraption = {X + 3.5, 70, Z - 2.5, 0, 0, 0, 1};
        origin.contraptionAdded(7, SableOrigin.WORLD, contraption.clone());
        double[] moving = {X + 4.5, 70, Z - 2.5, 0, 0, 0, 1};
        double[] sent = moving.clone();
        origin.contraptionMoved(7, new double[] {0.5, 0.5, 0.5}, sent, new double[6]);
        assertEquals(4.5, sent[0], 0);

        // A ship nailed to the ground at a world point, and a hinge on the ground.
        origin.constraintAdded(11, SableOrigin.WORLD, 1, new double[] {X + 10, 65, Z + 20, 0, 0, 0, 1}, new double[] {1, 2, 3, 0, 0, 0, 1});
        double[] hinge = SableOrigin.hingeFrame(0, 1, 0);
        origin.constraintAdded(12, 1, SableOrigin.WORLD, null, new double[] {X - 5, 66, Z + 5, hinge[0], hinge[1], hinge[2], hinge[3]});

        // The physics staff: its world frame sits at the origin and motor targets carry the difference.
        double[] shift = origin.staffAdded(13, X + 100, Z + 200, 0, 0, 0, 1);
        assertArrayEquals(new double[] {-100, 0, -200}, shift, 1e-9);
        origin.motorSet(13, 0, X + 105, 1, 2, false, 0);

        // A rope tied to the ground at one end and to the ship at the other.
        origin.ropeAdded(5, 0.2, 1.5);
        scene.ropes.put(5, new double[] {10, 70, 10, 11, 70, 10, 12, 70, 10});
        origin.ropeAttached(5, SableOrigin.WORLD, X + 10, 70, Z + 10, false);
        origin.ropeAttached(5, 1, 0.5, 1, 0.5, true);

        assertTrue(origin.maybeRebase(scene));
        int ox = origin.blockX() - (int) X, oz = origin.blockZ() - (int) Z;
        assertTrue(ox > 20_000);

        assertArrayEquals(new double[] {X + 4.5 - origin.blockX(), 70, Z - 2.5 - origin.blockZ(), 0, 0, 0, 1}, scene.contraptions.get(7), 0);
        assertArrayEquals(new double[] {X + 10 - origin.blockX(), 65, Z + 20 - origin.blockZ(), 0, 0, 0, 1}, scene.frames.get("11/0"), 0);
        assertNull(scene.frames.get("11/1"), "the ship's end is in the ship's own space");
        double[] hingeSent = scene.frames.get("12/1");
        assertEquals(X - 5 - origin.blockX(), hingeSent[0], 0);
        assertArrayEquals(hinge, new double[] {hingeSent[3], hingeSent[4], hingeSent[5], hingeSent[6]}, 0);
        double[] newShift = origin.motorShift(13);
        assertArrayEquals(new double[] {origin.blockX() - (X + 100), 0, origin.blockZ() - (Z + 200)}, newShift, 1e-9);
        assertEquals(X + 105 - newShift[0], scene.motors.get("13/0")[0], 1e-9);

        long rope = origin.rope(5);
        assertTrue(rope != 5, "the rope was made again");
        assertArrayEquals(new double[] {10 - ox, 70, 10 - oz, 11 - ox, 70, 10 - oz, 12 - ox, 70, 10 - oz}, scene.ropes.get(rope), 0);
        assertEquals(List.of(
                rope + " -1 " + (X + 10 - origin.blockX()) + " 70.0 " + (Z + 10 - origin.blockZ()) + " false",
                rope + " 1 0.5 1.0 0.5 true"), scene.attachments);
        origin.ropeRemoved(5);
        assertEquals(5, origin.rope(5));
    }

    @Test void hingeFrameTurnsXOntoTheAxis() {
        double[][] axes = {{0, 1, 0}, {1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0.6, 0, -0.8}, {0.2, -0.9, 0.3}};
        for (double[] axis : axes) {
            double[] q = SableOrigin.hingeFrame(axis[0], axis[1], axis[2]);
            Quaterniond rotation = new Quaterniond(q[0], q[1], q[2], q[3]);
            assertEquals(1, rotation.lengthSquared(), 1e-12);
            Vector3d x = rotation.transform(new Vector3d(1, 0, 0));
            Vector3d expected = new Vector3d(axis[0], axis[1], axis[2]).normalize();
            assertEquals(expected.x, x.x, 1e-12);
            assertEquals(expected.y, x.y, 1e-12);
            assertEquals(expected.z, x.z, 1e-12);
            // The other two columns are Rapier's (Pixar's) basis for the axis.
            double sign = Math.copySign(1, expected.z), a = -1 / (sign + expected.z), b = expected.x * expected.y * a;
            Vector3d y = rotation.transform(new Vector3d(0, 1, 0));
            assertEquals(1 + sign * expected.x * expected.x * a, y.x, 1e-12);
            assertEquals(sign * b, y.y, 1e-12);
            assertEquals(-sign * expected.x, y.z, 1e-12);
        }
    }

    @Test void staffShiftMatchesTheFrameRotation() {
        Quaterniond q = new Quaterniond().rotateY(0.7).rotateX(0.2);
        double[] staff = {X + 3, Z - 4, q.x, q.y, q.z, q.w};
        double[] shift = SableOrigin.staffShift(staff, X + 64, Z - 32);
        Vector3d expected = q.transformInverse(new Vector3d(61, 0, -28));
        assertArrayEquals(new double[] {expected.x, expected.y, expected.z}, shift, 1e-9);
    }

    @Test void worldCollisionPointsComeBackInTheWorld() {
        SableOrigin origin = new SableOrigin();
        origin.bodyAdded(1, X, Z);
        double[] reports = new double[15];
        reports[0] = 1;
        reports[1] = SableOrigin.WORLD;
        reports[9] = 1;
        reports[12] = 2.5;
        reports[14] = -3.5;
        origin.collisionsFromPhysics(reports);
        assertEquals(1, reports[9], 0);
        assertEquals(X + 2.5, reports[12], 0);
        assertEquals(Z - 3.5, reports[14], 0);
    }

    @Test void blockEditsReachTheKeptSection() {
        SableOrigin origin = new SableOrigin();
        int[] data = new int[4096];
        origin.chunkAdded(10, 4, -3, data);
        origin.blockChanged((10 << 4) + 1, (4 << 4) + 2, (-3 << 4) + 3, 9);
        assertEquals(9, data[1 + (3 << 4) + (2 << 8)]);
    }
}
