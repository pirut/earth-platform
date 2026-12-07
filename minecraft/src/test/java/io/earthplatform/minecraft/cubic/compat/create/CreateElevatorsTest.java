package io.earthplatform.minecraft.cubic.compat.create;

import io.earthplatform.minecraft.cubic.CubeKey;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Create's elevator in a cubic level: the saved floors, how they rejoin a column, and the cubes a moving elevator keeps. */
class CreateElevatorsTest {
    private static final ElevatorFloors.Column COLUMN = new ElevatorFloors.Column(100, -40, 2);

    @Test void floorsTargetAndPulleyAreSavedPerColumn() {
        ElevatorFloors floors = new ElevatorFloors();
        floors.addFloor(COLUMN, 3400);
        floors.addFloor(COLUMN, 3000);
        floors.addFloor(COLUMN, 3000);
        floors.addFloor(new ElevatorFloors.Column(100, -40, 3), 64); // the same x and z facing another way: another column
        floors.target(COLUMN, 3000);
        floors.pulley(COLUMN, new BlockPos(101, 3410, -40));
        assertArrayEquals(new int[]{3000, 3400}, floors.floors(COLUMN), "lowest first, once each");

        ElevatorFloors loaded = ElevatorFloors.load(floors.save(new CompoundTag(), null), null);
        assertEquals(2, loaded.columns());
        assertArrayEquals(new int[]{3000, 3400}, loaded.floors(COLUMN));
        assertEquals(3000, loaded.target(COLUMN));
        assertEquals(new BlockPos(101, 3410, -40), loaded.pulley(COLUMN));
        assertArrayEquals(new int[]{64}, loaded.floors(new ElevatorFloors.Column(100, -40, 3)));
        assertNull(loaded.target(new ElevatorFloors.Column(100, -40, 3)));

        // A floor broken goes; the column is forgotten once it has no floor and no pulley.
        loaded.removeFloor(COLUMN, 3400);
        assertFalse(loaded.hasFloor(COLUMN, 3400));
        loaded.removeFloor(COLUMN, 3000);
        assertEquals(2, loaded.columns(), "still has its pulley");
        loaded.pulley(COLUMN, null);
        assertEquals(1, loaded.columns());
        assertArrayEquals(new int[0], loaded.floors(COLUMN));
        assertNull(loaded.pulley(COLUMN));
    }

    @Test void savedFloorsRejoinCreatesListInOrder() {
        List<Integer> contacts = new ArrayList<>(List.of(3000, 3200));
        CreateElevators.merge(contacts, new int[]{-50, 3000, 3100, 3400});
        assertEquals(List.of(-50, 3000, 3100, 3200, 3400), contacts);
    }

    @Test void aMovingElevatorKeepsItsPulleyItsCageAndTheWayAhead() {
        BlockPos pulley = new BlockPos(100, 3410, -40);
        // Cage 400 blocks down (at 3009), on its way up to 3399: the pulley, the cage and 64 blocks above it are kept.
        long[] keys = CreateElevators.moving(pulley, 400f, 10);
        int cx = 100 >> 4, cz = -40 >> 4;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            for (int y = (3009 >> 4) - 2; y <= ((3009 + 64) >> 4) + 1; y++) assertTrue(has(keys, CubeKey.pack(cx + dx, y, cz + dz)), "cage way, cube y " + y);
            for (int y = (3410 >> 4) - 1; y <= (3410 >> 4) + 1; y++) assertTrue(has(keys, CubeKey.pack(cx + dx, y, cz + dz)), "pulley, cube y " + y);
        }
        assertFalse(has(keys, CubeKey.pack(cx, (3009 + 64 + 32) >> 4, cz)), "only so far ahead");
        assertFalse(has(keys, CubeKey.pack(cx, 3300 >> 4, cz)), "not the whole rope");
        // On its way down, near its floor: the way ahead stops at the floor.
        long[] down = CreateElevators.moving(pulley, 10f, 30);
        assertTrue(has(down, CubeKey.pack(cx, (3410 - 31 - 1) >> 4, cz)));
        assertEquals(keys.length, java.util.Arrays.stream(keys).distinct().count(), "each cube once");
    }

    private static boolean has(long[] keys, long key) {
        for (long each : keys) if (each == key) return true;
        return false;
    }
}
