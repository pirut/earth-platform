package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.EarthPlatformMod;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import javax.annotation.Nullable;

/**
 * {@link SableOrigin.Natives} on Sable's own Rapier bindings ({@code Rapier3D}), bound to one scene.
 * Most of them are package-private there, so they are looked up once by reflection; if any is missing
 * (an older or newer Sable), the origin simply doesn't follow ships.
 */
public final class SableNatives implements SableOrigin.Natives {
    private static final String RAPIER = "dev.ryanhcode.sable.physics.impl.rapier.Rapier3D";
    private static volatile boolean looked;
    private static MethodHandle getPose, teleport, removeChunk, addChunk, moveContraption, valid, setFrame, setMotor,
            queryRope, removeRope, createRope, attachRope;

    private final long scene;

    private SableNatives(long scene) { this.scene = scene; }

    /** The calls for a scene, or null when this Sable's bindings don't match. */
    @Nullable public static SableNatives of(long scene) {
        if (!looked) lookUp();
        return getPose == null ? null : new SableNatives(scene);
    }

    private static synchronized void lookUp() {
        if (looked) return;
        looked = true;
        try {
            Class<?> r = Class.forName(RAPIER);
            Class<?> J = long.class, I = int.class, D = double.class, Z = boolean.class;
            Class<?> DA = double[].class;
            MethodHandle teleport1 = find(r, "teleportObject", J, I, D, D, D, D, D, D, D);
            MethodHandle removeChunk1 = find(r, "removeChunk", J, I, I, I, Z);
            MethodHandle addChunk1 = find(r, "addChunk", J, I, I, I, int[].class, Z, I);
            MethodHandle moveContraption1 = find(r, "setKinematicContraptionTransform", J, I, DA, DA, DA);
            MethodHandle valid1 = find(r, "isConstraintValid", J, J);
            MethodHandle setFrame1 = find(r, "setConstraintFrame", J, J, I, D, D, D, D, D, D, D);
            MethodHandle setMotor1 = find(r, "setConstraintMotor", J, J, I, D, D, D, Z, D);
            MethodHandle queryRope1 = find(r, "queryRope", J, J);
            MethodHandle removeRope1 = find(r, "removeRope", J, J);
            MethodHandle createRope1 = find(r, "createRope", J, D, D, DA, I);
            MethodHandle attachRope1 = find(r, "setRopeAttachment", J, J, I, D, D, D, Z);
            teleport = teleport1;
            removeChunk = removeChunk1;
            addChunk = addChunk1;
            moveContraption = moveContraption1;
            valid = valid1;
            setFrame = setFrame1;
            setMotor = setMotor1;
            queryRope = queryRope1;
            removeRope = removeRope1;
            createRope = createRope1;
            attachRope = attachRope1;
            getPose = find(r, "getPose", J, I, DA);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getPose = null;
            EarthPlatformMod.LOGGER.warn("Sable's physics bindings don't match what Earth Platform knows; the physics origin won't follow ships", e);
        }
    }

    private static MethodHandle find(Class<?> owner, String name, Class<?>... parameters) throws ReflectiveOperationException {
        Method method = owner.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return MethodHandles.lookup().unreflect(method);
    }

    private static RuntimeException rethrow(Throwable e) {
        if (e instanceof RuntimeException runtime) return runtime;
        if (e instanceof Error error) throw error;
        return new IllegalStateException(e);
    }

    @Override public void getPose(int id, double[] pose) {
        try { getPose.invoke(scene, id, pose); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void teleport(int id, double x, double y, double z, double qx, double qy, double qz, double qw) {
        try { teleport.invoke(scene, id, x, y, z, qx, qy, qz, qw); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void removeChunk(int x, int y, int z) {
        try { removeChunk.invoke(scene, x, y, z, true); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void addChunk(int x, int y, int z, int[] data) {
        try { addChunk.invoke(scene, x, y, z, data, true, SableOrigin.WORLD); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void moveContraption(int id, double[] centerOfMass, double[] pose, double[] velocity) {
        try { moveContraption.invoke(scene, id, centerOfMass, pose, velocity); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public boolean constraintValid(long handle) {
        try { return (boolean) valid.invoke(scene, handle); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void setFrame(long handle, int side, double x, double y, double z, double qx, double qy, double qz, double qw) {
        try { setFrame.invoke(scene, handle, side, x, y, z, qx, qy, qz, qw); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void setMotor(long handle, int axis, double target, double stiffness, double damping, boolean limited, double max) {
        try { setMotor.invoke(scene, handle, axis, target, stiffness, damping, limited, max); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public double[] queryRope(long rope) {
        try { return (double[]) queryRope.invoke(scene, rope); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void removeRope(long rope) {
        try { removeRope.invoke(scene, rope); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public long createRope(double radius, double firstLength, double[] points, int count) {
        try { return (long) createRope.invoke(scene, radius, firstLength, points, count); } catch (Throwable e) { throw rethrow(e); }
    }

    @Override public void attachRope(long rope, int body, double x, double y, double z, boolean end) {
        try { attachRope.invoke(scene, rope, body, x, y, z, end); } catch (Throwable e) { throw rethrow(e); }
    }
}
