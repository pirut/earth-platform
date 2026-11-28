package io.earthplatform.minecraft.cubic.compat;

import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
