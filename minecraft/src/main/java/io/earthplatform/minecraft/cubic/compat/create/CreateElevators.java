package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.CubicLevel;
import io.earthplatform.minecraft.cubic.ResidentCubes;
import io.earthplatform.minecraft.cubic.ServerCubeWorld;
import io.earthplatform.minecraft.cubic.compat.MovingElevatorsCompat;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Create's elevator in a cubic level. An elevator's floors are its elevator contacts, one per floor up a column, and
 * Create knows a floor only while its contact's block entity is loaded: a contact unloading takes its floor out of the
 * column, and the floor list the cage shows is read from the loaded contacts. A normal world loads the column as one
 * chunk, so that never shows. In a cubic level a floor thousands of blocks up or down is in cubes that are not loaded,
 * so it dropped out of the list and could not be called, and after a restart only the floors near a player came back.
 * The elevator's pulley, at the top, and its cage can be just as far from the player who calls it, and stood still.
 *
 * <ul>
 *   <li>A column's floors are saved ({@link ElevatorFloors}) and come back with the column. A contact unloading with
 *       its cube leaves its floor in; only a contact that is broken or replaced takes it out.</li>
 *   <li>Listing or numbering the floors loads the floors' cubes first (one per floor, when the list changes), so their
 *       names are read; a floor whose contact is gone by then is dropped.</li>
 *   <li>Calling a floor loads the floors' cubes, as Create reads and resets every contact. The floor sent to is saved
 *       per column, and a far contact's stale copy no longer sends the cage back when its cube loads.</li>
 *   <li>A call keeps the pulley's and the cage's cubes loaded for a while, and a moving elevator keeps its pulley and
 *       the cubes about its cage, and ahead of it, until it stops (see {@link ServerCubeWorld#keepFor}).</li>
 *   <li>Assembling an elevator turns the redstone contacts up its column into floors; the column's saved cubes are
 *       loaded for it, as a normal world has them all.</li>
 * </ul>
 *
 * Everything here is server-side, and only for a cubic level's columns; other levels keep Create's behaviour.
 */
public final class CreateElevators {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform/CreateElevators");
    private static final ResourceLocation CONTACT = ResourceLocation.fromNamespaceAndPath("create", "elevator_contact");
    /** Ticks a call keeps the pulley and cage loaded for them to start; a moving cage keeps its own after that. */
    static final int CALL_TICKS = 200;
    /** Ticks a moving elevator's cubes stay after it last moved: its arrival opens doors and pulses the floor's contact. */
    static final int MOVE_TICKS = 40;
    /** Blocks ahead of a moving cage whose cubes are asked for, about 30 ticks at full speed. */
    static final int AHEAD = 64;
    /** Ticks the cubes loaded for an assembly stay, for the contacts turned into floors there to join the column. */
    static final int GATHER_TICKS = 100;

    /** What keeps an elevator's cubes loaded: one per pulley. */
    record Hold(BlockPos pulley) {}

    /** What keeps the cubes loaded for an assembly: one per column. */
    record Gather(ElevatorFloors.Column column) {}

    /** The elevator pulley whose code is running on this thread, while it attaches, assembles or comes apart. */
    private static final ThreadLocal<BlockPos> PULLEY = new ThreadLocal<>();

    private CreateElevators() {}

    // ---- Which columns this is for

    /** The cubic world of a block column on its server thread, or null where Create's own behaviour stays. */
    @Nullable static ServerCubeWorld cubes(@Nullable LevelAccessor level, int x, int z) {
        if (!(level instanceof ServerLevel server)) return null;
        return CubicLevel.at(server, x, z) instanceof ServerCubeWorld cubes && cubes.isOwnerThread() ? cubes : null;
    }

    /** A Create {@code ColumnCoords} as a saved column, or null when the column is not in a cubic level. */
    @Nullable public static ElevatorFloors.Column column(@Nullable LevelAccessor level, @Nullable Object coords) {
        if (coords == null) return null;
        try {
            int x = (int) accessor(coords, "x").invoke(coords), z = (int) accessor(coords, "z").invoke(coords);
            if (cubes(level, x, z) == null) return null;
            Direction side = (Direction) accessor(coords, "side").invoke(coords);
            return new ElevatorFloors.Column(x, z, side == null ? 0 : side.get3DDataValue());
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOG.warn("Could not read a Create elevator column; it keeps Create's behaviour", failure);
            return null;
        }
    }

    private static final ClassValue<java.util.Map<String, Method>> ACCESSORS = new ClassValue<>() {
        @Override protected java.util.Map<String, Method> computeValue(Class<?> type) { return new java.util.concurrent.ConcurrentHashMap<>(); }
    };

    private static Method accessor(Object owner, String name) throws NoSuchMethodException {
        java.util.Map<String, Method> methods = ACCESSORS.get(owner.getClass());
        Method method = methods.get(name);
        if (method == null) {
            method = owner.getClass().getMethod(name);
            method.setAccessible(true);
            methods.put(name, method);
        }
        return method;
    }

    @Nullable private static ElevatorFloors floors(LevelAccessor level) {
        return level instanceof ServerLevel server ? ElevatorFloors.of(server) : null;
    }

    // ---- The column (ElevatorColumn)

    /** A column was made: its saved floors come back; returns the floor it was last sent to, or null. */
    @Nullable public static Integer restore(LevelAccessor level, ElevatorFloors.Column column, List<Integer> contacts) {
        ElevatorFloors floors = floors(level);
        if (floors == null) return null;
        merge(contacts, floors.floors(column));
        return floors.target(column);
    }

    /** Adds the floors {@code saved} to Create's list of a column's floors, kept lowest first as Create keeps it. */
    static void merge(List<Integer> contacts, int[] saved) {
        for (int y : saved) {
            if (contacts.contains(y)) continue;
            int index = 0;
            while (index < contacts.size() && contacts.get(index) <= y) index++;
            contacts.add(index, y);
        }
    }

    public static void added(LevelAccessor level, ElevatorFloors.Column column, int y) {
        ElevatorFloors floors = floors(level);
        if (floors != null) floors.addFloor(column, y);
    }

    /**
     * Whether a contact leaving the column is only its cube unloading: the engine takes a cube out of the loaded ones
     * before its block entities are told, so the block is still there, just not loaded. A contact broken or replaced
     * leaves with its cube loaded.
     */
    public static boolean unloading(LevelAccessor level, ElevatorFloors.Column column, BlockPos pos) {
        ServerCubeWorld cubes = cubes(level, column.x(), column.z());
        return cubes != null && cubes.cubeAtBlock(pos.getX(), pos.getY(), pos.getZ()) == null;
    }

    public static void removed(LevelAccessor level, ElevatorFloors.Column column, int y) {
        ElevatorFloors floors = floors(level);
        if (floors != null) floors.removeFloor(column, y);
    }

    /**
     * The column was sent to floor {@code y} ({@code from} is where it was sent before, or null): saved, and the
     * pulley's cubes and those about the cage (at the floor it was sent to before) are kept loaded for a while, so a
     * call from far away finds them there to move; the pulley's and the cage's own cubes are loaded at once.
     */
    public static void targeted(LevelAccessor level, ElevatorFloors.Column column, int y, @Nullable Integer from) {
        ElevatorFloors floors = floors(level);
        if (floors == null) return;
        floors.target(column, y);
        BlockPos pulley = floors.pulley(column);
        ServerCubeWorld cubes = cubes(level, column.x(), column.z());
        if (pulley == null || cubes == null) return;
        LongLinkedOpenHashSet keys = new LongLinkedOpenHashSet();
        for (long key : ResidentCubes.around(pulley)) keys.add(key);
        for (long key : ResidentCubes.around(column.at(y))) keys.add(key);
        if (from != null) for (long key : ResidentCubes.around(column.at(from))) keys.add(key);
        cubes.keepFor(new Hold(pulley.immutable()), CALL_TICKS, keys.toLongArray());
        // The pulley's cube and the cage's are loaded now, a few saved cubes: the cage hangs about the floor it was sent
        // to before, its contact a few blocks from the entity, which needs its own cube and the one under it to tick.
        // The rest come from the workers while the elevator starts.
        load(cubes, pulley);
        if (from != null) for (int dy = -16; dy <= 16; dy += 16) load(cubes, column.at(from + dy));
    }

    private static void load(ServerCubeWorld cubes, BlockPos pos) {
        if (cubes.cubeAtBlock(pos.getX(), pos.getY(), pos.getZ()) == null) cubes.loadNow(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }

    /** The column's elevator was attached ({@code active}) or taken apart, by the pulley running on this thread if any. */
    public static void active(LevelAccessor level, ElevatorFloors.Column column, boolean active) {
        BlockPos pulley = PULLEY.get();
        ElevatorFloors floors = floors(level);
        if (pulley == null || floors == null) return;
        floors.pulley(column, active ? pulley : null);
    }

    /**
     * Before Create reads the floors' contacts (to list or number the floors): loads each floor's cube, one per floor,
     * and returns the floors whose contact is gone, for the column to remove (so the change is saved and the list
     * rebuilt).
     */
    public static List<BlockPos> loadFloors(LevelAccessor level, ElevatorFloors.Column column, List<Integer> contacts) {
        ServerCubeWorld cubes = cubes(level, column.x(), column.z());
        if (cubes == null) return List.of();
        List<BlockPos> gone = new java.util.ArrayList<>();
        for (int y : List.copyOf(contacts)) {
            BlockPos pos = column.at(y);
            if (cubes.cubeAtBlock(pos.getX(), pos.getY(), pos.getZ()) == null && cubes.loadNow(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4) == null) continue;
            if (!isContact(((Level) level).getBlockEntity(pos))) gone.add(pos);
        }
        return gone;
    }

    static boolean isContact(@Nullable BlockEntity entity) {
        return entity != null && CONTACT.equals(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(entity.getType()));
    }

    /**
     * Before an assembly turns the redstone contacts up the column into floors: loads the column's saved cubes that are
     * not loaded (a contact is only where a player built, so only in a saved cube), and keeps them a few seconds for the
     * new floors' contacts to join the column.
     */
    public static void gather(LevelAccessor level, ElevatorFloors.Column column) {
        ServerCubeWorld cubes = cubes(level, column.x(), column.z());
        if (cubes == null) return;
        LongArrayList loaded = new LongArrayList();
        for (long key : cubes.savedIn(column.x() >> 4, column.z() >> 4)) {
            int x = CubeKey.x(key), y = CubeKey.y(key), z = CubeKey.z(key);
            if (cubes.cubeAtBlock(x << 4, y << 4, z << 4) == null && cubes.loadNow(x, y, z) == null) continue;
            loaded.add(key);
        }
        if (!loaded.isEmpty()) cubes.keepFor(new Gather(column), GATHER_TICKS, loaded.toLongArray());
    }

    // ---- The contacts (ElevatorContactBlockEntity)

    /**
     * Whether a contact coming in should leave the floor its column was sent to alone: Create keeps that floor in every
     * contact, and a far one's copy is from before the last calls. In a cubic level the saved one stands.
     */
    public static boolean targetSaved(BlockEntity contact) {
        Level level = contact.getLevel();
        BlockPos pos = contact.getBlockPos();
        if (cubes(level, pos.getX(), pos.getZ()) == null) return false;
        BlockState state = contact.getBlockState();
        if (!state.hasProperty(BlockStateProperties.FACING)) return false;
        ElevatorFloors floors = floors(level);
        return floors != null && floors.target(new ElevatorFloors.Column(pos.getX(), pos.getZ(), state.getValue(BlockStateProperties.FACING).get3DDataValue())) != null;
    }

    // ---- Calls (ElevatorContactBlock, ElevatorTargetFloorPacket)

    /** Before Create reads a floor's contact for a call: its cube is loaded, as a normal world has the column loaded. */
    public static void loadContact(Level level, BlockPos pos) {
        MovingElevatorsCompat.load(level, pos, 1, 1, 1);
    }

    // ---- The pulley (ElevatorPulleyBlockEntity)

    /** The pulley at {@code pos} starts running code that attaches, assembles or takes apart its elevator. */
    public static void pulleyRunning(@Nullable BlockPos pos) {
        if (pos == null) PULLEY.remove();
        else PULLEY.set(pos);
    }

    /**
     * Server tick of an elevator pulley whose cage moves: keeps its own cubes, those about
     * the cage and those ahead of it toward its floor loaded, a column of 3x3 cubes, so the pulley keeps driving, the
     * cage (an entity) keeps ticking, and the floor it reaches is there to open. Its offset is how far below the pulley
     * the cage hangs; {@code targetOffset} where it is going.
     */
    public static void pulleyTick(BlockEntity pulley, int targetOffset) {
        if (pulley.isRemoved()) return;
        BlockPos pos = pulley.getBlockPos();
        ServerCubeWorld cubes = cubes(pulley.getLevel(), pos.getX(), pos.getZ());
        if (cubes == null) return;
        float offset;
        try { offset = offsetField(pulley.getClass()).getFloat(pulley); }
        catch (ReflectiveOperationException | RuntimeException failure) { return; }
        cubes.keepFor(new Hold(pos.immutable()), MOVE_TICKS, moving(pos, offset, targetOffset));
    }

    /**
     * The cubes a moving elevator keeps: the 3x3 columns about its pulley; from one above the pulley down to one
     * above the cage's top, which is where the cage hangs, and from two below it (the cage hangs down from there) to
     * {@link #AHEAD} blocks toward its floor.
     */
    static long[] moving(BlockPos pulley, float offset, int targetOffset) {
        int cage = pulley.getY() - (int) Math.floor(offset) - 1, target = pulley.getY() - targetOffset - 1;
        int ahead = cage + Math.max(-AHEAD, Math.min(AHEAD, target - cage));
        int cx = pulley.getX() >> 4, cz = pulley.getZ() >> 4;
        int low = (Math.min(cage, ahead) >> 4) - 2, high = (Math.max(cage, ahead) >> 4) + 1;
        int pulleyLow = (pulley.getY() >> 4) - 1, pulleyHigh = (pulley.getY() >> 4) + 1;
        LongLinkedOpenHashSet keys = new LongLinkedOpenHashSet();
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            for (int y = low; y <= high; y++) keys.add(CubeKey.pack(cx + dx, y, cz + dz));
            for (int y = pulleyLow; y <= pulleyHigh; y++) keys.add(CubeKey.pack(cx + dx, y, cz + dz));
        }
        return keys.toLongArray();
    }

    private static final ClassValue<Field> OFFSET = new ClassValue<>() {
        @Override protected Field computeValue(Class<?> type) {
            try { return type.getField("offset"); }
            catch (NoSuchFieldException missing) { return null; }
        }
    };

    private static Field offsetField(Class<?> type) throws NoSuchFieldException {
        Field field = OFFSET.get(type);
        if (field == null) throw new NoSuchFieldException(type.getName() + ".offset");
        return field;
    }
}
