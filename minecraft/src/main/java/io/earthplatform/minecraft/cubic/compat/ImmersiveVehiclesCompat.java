package io.earthplatform.minecraft.cubic.compat;

import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.EntityHold;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cubic-world constants and helpers for Immersive Vehicles (MTS).
 *
 * <p>MTS computes atmospheric air density from {@code world.getMaxHeight()} via
 * {@code 1.225 * 2^(-(y - seaLevel) / (500 * maxHeight / 256))}. Against the cubic level's
 * 16-block carrier that half-density height collapses to 31.25 blocks, stripping aircraft of lift
 * and thrust just above sea level. Using 4352 (17 * 256) yields an 8500 m half-density height so
 * sea-level flight has standard 1.225 kg/m^3 density while high mountain ranges remain flyable.
 */
public final class ImmersiveVehiclesCompat {
    /** Effective world height reported to MTS for atmospheric density (half-density height = 8500 m). */
    public static final int ATMOSPHERE_HEIGHT = 4352;
    /** Standard sea-level air density used by MTS (kg/m^3). */
    public static final double SEA_LEVEL_AIR_DENSITY = 1.225;

    private ImmersiveVehiclesCompat() {}

    /** MTS air-density formula for a given altitude, sea level and reported world max height. */
    public static double airDensity(double y, double seaLevel, long maxHeight) {
        double halfHeight = 500.0 * maxHeight / 256.0;
        return SEA_LEVEL_AIR_DENSITY * Math.pow(2.0, -(y - seaLevel) / halfHeight);
    }

    /**
     * During MTS's downward ground-height scan, unloaded cubes below the column's known sky top
     * count as solid ground so high-altitude aircraft do not scan thousands of unloaded void-air
     * blocks down to {@link CubeWorld#MIN_Y}.
     */
    public static boolean isEmptyForGroundScan(CubeWorld cubes, BlockPos pos, boolean vanillaEmpty) {
        if (cubes.isLoaded(pos)) return vanillaEmpty;
        return pos.getY() > cubes.skyTop(pos.getX(), pos.getZ());
    }

    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/Compat");
    /** The entity class that stands in the level for a vehicle and follows it. */
    private static final String ENTITY_CLASS = "mcinterface1211.BuilderEntityExisting";
    /** Most vehicles followed in one line of trailers. */
    private static final int MAX_TOWED = 32;

    /** MTS's own classes, found on first use; {@link #FAILED} once they turn out not to be as expected. */
    private static volatile Handles handles;
    private static final AtomicBoolean FAILED = new AtomicBoolean();

    /**
     * Whether MTS should leave this object of its own out of a tick: a vehicle in a cubic level that no player rides,
     * or a part set down on its own (the mod drops those too), while its cube, the one under it, or those at any corner
     * of it are not loaded. Everything else ticks, a vehicle's parts included.
     */
    public static boolean holds(Object entity) {
        Handles mts = handles(entity);
        if (mts == null) return false;
        try {
            return holds(mts, entity);
        } catch (Throwable problem) {
            fail(problem);
            return false;
        }
    }

    static boolean holds(Handles mts, Object entity) throws Throwable {
        if (!mts.falls(entity)) return false;
        // The level first: outside cubic levels nothing below runs.
        Object world = mts.world.invoke(entity);
        if (!mts.wrapperWorld.isInstance(world) || !(mts.level.invoke(world) instanceof CubicLevel level) || level.earthplatform$cubes() == null) return false;
        Object position = mts.position.invoke(entity), box = mts.box.invoke(entity);
        return waits(level, (double) mts.x.invoke(position), (double) mts.y.invoke(position), (double) mts.z.invoke(position),
                (double) mts.halfWidth.invoke(box), (double) mts.halfHeight.invoke(box), (double) mts.halfDepth.invoke(box))
                && !ridden(mts, entity);
    }

    /**
     * Whether a vehicle here waits for its cubes: {@link EntityHold#waits} at its position or at any corner of the
     * box around it, since a car can stand across the edge of a cube. MTS measures the box from the position, and a
     * new vehicle's box has no size and lies at the world's origin until its first tick, so the box's own centre is
     * not used: it would hold that vehicle forever.
     */
    static boolean waits(CubicLevel level, double x, double y, double z, double halfWidth, double halfHeight, double halfDepth) {
        if (EntityHold.waits(level, Mth.floor(x), Mth.floor(y), Mth.floor(z))) return true;
        for (int corner = 0; corner < 8; corner++) {
            if (EntityHold.waits(level, Mth.floor((corner & 1) == 0 ? x - halfWidth : x + halfWidth),
                    Mth.floor((corner & 2) == 0 ? y - halfHeight : y + halfHeight),
                    Mth.floor((corner & 4) == 0 ? z - halfDepth : z + halfDepth))) return true;
        }
        return false;
    }

    /**
     * Whether this Minecraft entity stands for a vehicle a player rides. Riders sit on an entity of the seat's own, so
     * the vehicle's looks empty; held still in an unloaded cube, it would stay behind as the vehicle flew on.
     */
    public static boolean ridden(Entity entity) {
        if (!entity.getClass().getName().equals(ENTITY_CLASS)) return false;
        Handles mts = handles(entity);
        if (mts == null) return false;
        try {
            return ridden(mts, (Object) mts.entity.invoke(entity));
        } catch (Throwable problem) {
            fail(problem);
            return false;
        }
    }

    /**
     * Whether a player sits in the vehicle or in any other of its line of trailers: a plane that outruns the cubes must
     * not stop in the air, nor its trailer, and a trailer moves only when the one in front does. An animal in a seat
     * does not count: it would fall out of the world with the car.
     */
    static boolean ridden(Handles mts, Object entity) throws Throwable {
        if (!mts.falls(entity)) return false;
        if (!mts.vehicle.isInstance(entity)) return playerIn(mts, entity);
        Object front = entity;
        for (int i = 0; i < MAX_TOWED; i++) {
            Object hitch = mts.towedBy.invoke(front), ahead = hitch == null ? null : mts.towing.invoke(hitch);
            if (ahead == null) break;
            front = ahead;
        }
        ArrayDeque<Object> line = new ArrayDeque<>(List.of(front));
        for (int i = 0; !line.isEmpty() && i < MAX_TOWED; i++) {
            Object vehicle = line.poll();
            if (playerIn(mts, vehicle)) return true;
            for (Object hitch : (List<?>) mts.hitches.invoke(vehicle)) {
                Object behind = mts.towed.invoke(hitch);
                if (behind != null) line.add(behind);
            }
        }
        return false;
    }

    private static boolean playerIn(Handles mts, Object entity) throws Throwable {
        if (mts.player.isInstance(mts.rider.invoke(entity))) return true;
        for (Object part : (List<?>) mts.parts.invoke(entity)) if (mts.player.isInstance(mts.rider.invoke(part))) return true;
        return false;
    }

    private static Handles handles(Object mtsObject) {
        Handles found = handles;
        if (found != null || FAILED.get() || mtsObject == null) return found;
        try {
            return handles = Handles.find(name -> Class.forName(name, false, mtsObject.getClass().getClassLoader()));
        } catch (Throwable problem) {
            fail(problem);
            return null;
        }
    }

    private static void fail(Throwable problem) {
        // The client's and the server's threads may both get here; it is said once.
        if (!FAILED.compareAndSet(false, true)) return;
        handles = null;
        LOG.warn("Could not read Immersive Vehicles' vehicles, so a parked one is not held while the ground under it is unloaded. "
                + "Please report it with both mods' versions.", problem);
    }

    /** Getters for the fields read above, by the names in Immersive Vehicles 25.0.0. */
    record Handles(Class<?> vehicle, Class<?> placedPart, Class<?> player, Class<?> wrapperWorld, MethodHandle world, MethodHandle level, MethodHandle position,
            MethodHandle x, MethodHandle y, MethodHandle z, MethodHandle box, MethodHandle halfWidth, MethodHandle halfHeight, MethodHandle halfDepth,
            MethodHandle parts, MethodHandle rider, MethodHandle towedBy, MethodHandle towing, MethodHandle hitches, MethodHandle towed,
            MethodHandle entity) {
        /** What the mod moves by its own gravity. */
        boolean falls(Object entity) { return vehicle.isInstance(entity) || placedPart.isInstance(entity); }

        interface Types { Class<?> find(String name) throws ClassNotFoundException; }

        static Handles find(Types types) throws ReflectiveOperationException {
            String mts = "minecrafttransportsimulator.", components = mts + "entities.components.";
            Class<?> wrapperWorld = types.find("mcinterface1211.WrapperWorld"), point = types.find(mts + "baseclasses.Point3D"),
                    box = types.find(mts + "baseclasses.BoundingBox"), existing = types.find(components + "AEntityB_Existing"),
                    towable = types.find(components + "AEntityG_Towable"), hitch = types.find(mts + "baseclasses.TowingConnection");
            return new Handles(types.find(mts + "entities.instances.EntityVehicleF_Physics"), types.find(mts + "entities.instances.EntityPlacedPart"),
                    types.find(mts + "mcinterface.IWrapperPlayer"), wrapperWorld,
                    getter(types.find(components + "AEntityA_Base"), "world"), getter(wrapperWorld, "world"), getter(existing, "position"),
                    getter(point, "x"), getter(point, "y"), getter(point, "z"),
                    getter(types.find(components + "AEntityE_Interactable"), "encompassingBox"),
                    getter(box, "widthRadius"), getter(box, "heightRadius"), getter(box, "depthRadius"),
                    getter(types.find(components + "AEntityF_Multipart"), "allParts"), getter(existing, "rider"),
                    getter(towable, "towedByConnection"), getter(hitch, "towingVehicle"),
                    getter(towable, "towingConnections"), getter(hitch, "towedVehicle"),
                    getter(types.find(ENTITY_CLASS), "entity"));
        }

        private static MethodHandle getter(Class<?> owner, String name) throws ReflectiveOperationException {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(field);
        }
    }
}
