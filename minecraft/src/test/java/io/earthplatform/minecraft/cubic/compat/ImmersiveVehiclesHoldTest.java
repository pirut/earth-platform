package io.earthplatform.minecraft.cubic.compat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import io.earthplatform.minecraft.cubic.Cube;
import io.earthplatform.minecraft.cubic.CubeWorld;
import io.earthplatform.minecraft.cubic.CubicLevel;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Earth issue 420: a car of Immersive Vehicles fell out of the world while its player was underground, since the mod
 * moves its cars itself and the ground under them had unloaded. The stand-ins below have the mod's field names; the
 * real ones are checked too when a folder of mod jars is given (see {@link CompatMixinAuditTest}).
 */
class ImmersiveVehiclesHoldTest {
    static class Point { public double x, y, z; }
    static class Box { public final Point globalCenter = new Point(); public double widthRadius, heightRadius, depthRadius; }
    static class World { protected CubicLevel world; }
    static class Base { public World world; }
    static class Existing extends Base { public final Point position = new Point(); public Object rider; }
    static class Interactable extends Existing { public final Box encompassingBox = new Box(); }
    static class Multipart extends Interactable { public final List<Multipart> allParts = new ArrayList<>(); }
    static class Towable extends Multipart { public Hitch towedByConnection; public final List<Hitch> towingConnections = new ArrayList<>(); }
    static class PlacedPart extends Multipart {}
    interface Rider {}
    interface PlayerRider extends Rider {}
    static class Vehicle extends Towable {}
    static class Hitch { public Vehicle towingVehicle, towedVehicle; }
    static class Entity { protected Existing entity; }

    private static final ImmersiveVehiclesCompat.Handles MTS;
    static {
        try {
            MTS = ImmersiveVehiclesCompat.Handles.find(name -> switch (name.substring(name.lastIndexOf('.') + 1)) {
                case "WrapperWorld" -> World.class;
                case "Point3D" -> Point.class;
                case "BoundingBox" -> Box.class;
                case "AEntityA_Base" -> Base.class;
                case "AEntityB_Existing" -> Existing.class;
                case "AEntityE_Interactable" -> Interactable.class;
                case "AEntityF_Multipart" -> Multipart.class;
                case "AEntityG_Towable" -> Towable.class;
                case "EntityVehicleF_Physics" -> Vehicle.class;
                case "EntityPlacedPart" -> PlacedPart.class;
                case "IWrapperPlayer" -> PlayerRider.class;
                case "TowingConnection" -> Hitch.class;
                case "BuilderEntityExisting" -> Entity.class;
                default -> throw new ClassNotFoundException(name);
            });
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Registry<Biome> biomes;

    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).listElements()
                .forEach(h -> registry.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
        biomes = registry.freeze();
    }

    private static CubicLevel level(@Nullable CubeWorld cubes) {
        return new CubicLevel() {
            @Override public CubeWorld earthplatform$cubes() { return cubes; }
            @Override public void earthplatform$setCubes(CubeWorld c) {}
            @Override public void earthplatform$keepInChunks(int minX, int minZ, int maxX, int maxZ) {}
            @Override public boolean earthplatform$keptInChunks(int chunkX, int chunkZ) { return false; }
        };
    }

    private static final class Cubes extends CubeWorld {
        Cubes() { super(null); }
        @Override protected int baselineTop(int x, int z) { return 0; }
        @Override public void blockChanged(BlockPos pos) {}
        void load(int x, int y, int z) { adopt(new Cube(x, y, z, new LevelChunkSection(biomes))); }
    }

    /** Cubes 0..1 on X and Z and 3..4 on Y, but for one: the ground about a car at 16, 64, 16, where four columns meet. */
    private static CubicLevel ground(int missingX, int missingY, int missingZ) {
        Cubes cubes = new Cubes();
        for (int x = 0; x <= 1; x++) for (int y = 3; y <= 4; y++) for (int z = 0; z <= 1; z++)
            if (x != missingX || y != missingY || z != missingZ) cubes.load(x, y, z);
        return level(cubes);
    }

    private static CubicLevel allLoaded() { return ground(9, 9, 9); }

    private static Vehicle car(CubicLevel level, double x, double y, double z) {
        Vehicle car = new Vehicle();
        car.world = new World();
        car.world.world = level;
        car.position.x = x;
        car.position.y = y;
        car.position.z = z;
        car.encompassingBox.widthRadius = car.encompassingBox.depthRadius = 2.5;
        car.encompassingBox.heightRadius = 1.5;
        return car;
    }

    private static boolean held(Object entity) throws Throwable { return ImmersiveVehiclesCompat.holds(MTS, entity); }

    @Test void parkedCarTicksWithAllItsCubes() throws Throwable {
        assertFalse(held(car(allLoaded(), 16, 65, 16)));
    }

    @Test void parkedCarWaitsForItsOwnCube() throws Throwable {
        assertTrue(held(car(ground(1, 4, 1), 24, 72, 24)));
    }

    @Test void parkedCarWaitsForTheCubeUnderIt() throws Throwable {
        Vehicle car = car(ground(1, 3, 1), 24, 64, 24);
        car.encompassingBox.heightRadius = 0;
        assertTrue(held(car));
    }

    @Test void parkedCarWaitsForACubeUnderOneCorner() throws Throwable {
        for (int x = 0; x <= 1; x++) for (int z = 0; z <= 1; z++) {
            assertTrue(held(car(ground(x, 4, z), 16, 72, 16)), "corner over cube " + x + ", " + z);
            assertTrue(held(car(ground(x, 3, z), 16, 65, 16)), "ground under corner " + x + ", " + z);
        }
    }

    @Test void riddenCarIsNeverHeld() throws Throwable {
        Vehicle car = car(level(new Cubes()), 16, 500, 16);
        Multipart seat = new Multipart();
        car.allParts.add(new Multipart());
        car.allParts.add(seat);
        assertTrue(held(car), "an empty seat keeps nothing moving");
        seat.rider = new PlayerRider() {};
        assertFalse(held(car));

        // A trailer ticks through the same method, right after the car that pulls it.
        Vehicle trailer = car(car.world.world, 16, 500, 24);
        assertTrue(held(trailer));
        hitch(car, trailer);
        assertFalse(held(trailer));
        seat.rider = null;
        assertTrue(held(trailer));
    }

    private static void hitch(Vehicle front, Vehicle behind) {
        Hitch hitch = new Hitch();
        hitch.towingVehicle = front;
        hitch.towedVehicle = behind;
        front.towingConnections.add(hitch);
        behind.towedByConnection = hitch;
    }

    /** The mod seats leashed and nearby animals; a parked car with one in it fell out of the world, animal included. */
    @Test void anAnimalInASeatDoesNotKeepACarMoving() throws Throwable {
        Vehicle car = car(level(new Cubes()), 16, 500, 16), trailer = car(car.world.world, 16, 500, 24);
        hitch(car, trailer);
        Multipart seat = new Multipart(), behind = new Multipart();
        car.allParts.add(seat);
        trailer.allParts.add(behind);
        seat.rider = behind.rider = car.rider = new Rider() {};
        assertTrue(held(car));
        assertTrue(held(trailer));
        // What the Minecraft entity that stands for each is held by.
        assertFalse(ImmersiveVehiclesCompat.ridden(MTS, car));
        assertFalse(ImmersiveVehiclesCompat.ridden(MTS, trailer));
        seat.rider = new PlayerRider() {};
        assertTrue(ImmersiveVehiclesCompat.ridden(MTS, car));
        assertTrue(ImmersiveVehiclesCompat.ridden(MTS, trailer));
    }

    /** A trailer moves only in the tick of the one that pulls it, so a player on the last keeps the whole line going. */
    @Test void aPlayerOnATrailerKeepsTheEmptyCarInFrontMoving() throws Throwable {
        Vehicle car = car(level(new Cubes()), 16, 500, 16), middle = car(car.world.world, 16, 500, 24), last = car(car.world.world, 16, 500, 32);
        hitch(car, middle);
        hitch(middle, last);
        assertTrue(held(car));
        last.rider = new PlayerRider() {};
        for (Vehicle each : List.of(car, middle, last)) assertFalse(held(each));
        // A line joined end to end, which the mod should never make, still gets an answer.
        last.rider = null;
        hitch(last, car);
        assertTrue(held(car));
    }

    /** A wheel or a seat set on the ground has gravity of its own. */
    @Test void aPartSetDownWaitsForItsCubes() throws Throwable {
        PlacedPart part = new PlacedPart();
        part.world = new World();
        part.world.world = ground(1, 3, 1);
        part.position.x = part.position.z = 24;
        part.position.y = 64;
        assertTrue(held(part));
        part.rider = new PlayerRider() {};
        assertFalse(held(part));
        part.rider = null;
        part.world.world = allLoaded();
        assertFalse(held(part));
    }

    /** No object is no sign that the mod changed: it must not turn the hold off. */
    @Test void nothingToReadIsNotAFailure() throws Exception {
        assertFalse(ImmersiveVehiclesCompat.holds(null));
        var field = ImmersiveVehiclesCompat.class.getDeclaredField("FAILED");
        field.setAccessible(true);
        assertFalse(((java.util.concurrent.atomic.AtomicBoolean) field.get(null)).get());
    }

    /** The mod's box is made at 0, 0, 0 and only moves in the vehicle's own tick, which a hold would stop for good. */
    @Test void newCarFarFromTheOriginIsNotHeldByItsUnsetBox() throws Throwable {
        Vehicle car = car(allLoaded(), 20, 70, 20);
        car.encompassingBox.widthRadius = car.encompassingBox.heightRadius = car.encompassingBox.depthRadius = 0;
        car.encompassingBox.globalCenter.x = 5_000_000;
        assertFalse(held(car));
    }

    @Test void partsAndOtherLevelsAreLeftAlone() throws Throwable {
        Multipart part = new Multipart();
        part.world = new World();
        part.world.world = ground(1, 4, 1);
        part.position.x = part.position.z = 24;
        part.position.y = 72;
        assertFalse(held(part));
        assertFalse(held(car(level(null), 24, 72, 24)));
        assertFalse(held(null));
    }

    /** Every field read by name is in the mod's real classes. */
    @Test void fieldsAreInTheRealMod() throws Exception {
        String folder = System.getProperty("earthplatform.test.compatJars", System.getenv("EARTH_COMPAT_JARS"));
        Assumptions.assumeTrue(folder != null && Files.isDirectory(Path.of(folder)), "No folder of mod jars given");
        List<URL> jars = new ArrayList<>();
        try (var files = Files.list(Path.of(folder))) {
            for (Path jar : files.filter(path -> path.toString().endsWith(".jar")).toList()) jars.add(jar.toUri().toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(jars.toArray(URL[]::new), getClass().getClassLoader())) {
            Assumptions.assumeTrue(loader.getResource("mcinterface1211/BuilderEntityExisting.class") != null, "Immersive Vehicles is not in the folder");
            assertNotNull(ImmersiveVehiclesCompat.Handles.find(name -> Class.forName(name, false, loader)));
        }
    }
}
