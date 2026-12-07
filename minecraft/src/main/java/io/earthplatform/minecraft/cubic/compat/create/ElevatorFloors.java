package io.earthplatform.minecraft.cubic.compat.create;

import it.unimi.dsi.fastutil.ints.IntAVLTreeSet;
import it.unimi.dsi.fastutil.ints.IntSortedSet;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Server thread. The floors of each Create elevator in a cubic level, saved with the world. Create keeps an elevator's
 * floors (its elevator contacts, one per floor up a column) only while each contact's block entity is loaded, and a
 * normal world loads the whole column at once. In a cubic level a floor far up or down is in cubes that are not loaded,
 * so Create forgot it; this remembers it until its contact is broken or replaced (see {@link CreateElevators}).
 *
 * <p>Per column: the floors' heights, the floor the elevator was last sent to (Create keeps that in every contact, and a
 * far contact's copy goes stale), and the elevator pulley that drives it, if one is known.
 */
public final class ElevatorFloors extends SavedData {
    /** The same file as Earth Platform's, so a world keeps its elevators moving between the two. */
    static final String NAME = "earthplatform_create_elevators";

    /** An elevator column, as Create names it: the contacts' x and z, and the side they face ({@code Direction} 3D index). */
    public record Column(int x, int z, int side) {
        public BlockPos at(int y) { return new BlockPos(x, y, z); }
    }

    private static final class Entry {
        final IntSortedSet floors = new IntAVLTreeSet();
        @Nullable Integer target;
        @Nullable BlockPos pulley;

        boolean empty() { return floors.isEmpty() && pulley == null; }
    }

    private final Map<Column, Entry> columns = new HashMap<>();

    public static ElevatorFloors of(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(ElevatorFloors::new, ElevatorFloors::load, null), NAME);
    }

    /** The column's floors, lowest first; empty when none is known. */
    public int[] floors(Column column) {
        Entry entry = columns.get(column);
        return entry == null ? new int[0] : entry.floors.toIntArray();
    }

    public boolean hasFloor(Column column, int y) {
        Entry entry = columns.get(column);
        return entry != null && entry.floors.contains(y);
    }

    public void addFloor(Column column, int y) {
        if (columns.computeIfAbsent(column, c -> new Entry()).floors.add(y)) setDirty();
    }

    public void removeFloor(Column column, int y) {
        Entry entry = columns.get(column);
        if (entry == null || !entry.floors.remove(y)) return;
        if (entry.empty()) columns.remove(column);
        setDirty();
    }

    /** The floor the column was last sent to, or null when none was saved. */
    @Nullable public Integer target(Column column) {
        Entry entry = columns.get(column);
        return entry == null ? null : entry.target;
    }

    public void target(Column column, int y) {
        Entry entry = columns.computeIfAbsent(column, c -> new Entry());
        if (entry.target != null && entry.target == y) return;
        entry.target = y;
        setDirty();
    }

    /** The elevator pulley driving the column, or null when none is known. */
    @Nullable public BlockPos pulley(Column column) {
        Entry entry = columns.get(column);
        return entry == null ? null : entry.pulley;
    }

    /** Sets the column's pulley, or forgets it ({@code null}, the elevator taken apart). */
    public void pulley(Column column, @Nullable BlockPos pulley) {
        Entry entry = columns.get(column);
        if (entry == null) {
            if (pulley == null) return;
            columns.put(column, entry = new Entry());
        }
        if (java.util.Objects.equals(entry.pulley, pulley)) return;
        entry.pulley = pulley == null ? null : pulley.immutable();
        if (entry.empty()) columns.remove(column);
        setDirty();
    }

    /** For tests and reports: how many columns are known. */
    public int columns() { return columns.size(); }

    static ElevatorFloors load(CompoundTag tag, HolderLookup.Provider registries) {
        ElevatorFloors loaded = new ElevatorFloors();
        ListTag list = tag.getList("columns", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag one = list.getCompound(i);
            Entry entry = new Entry();
            for (int y : one.getIntArray("floors")) entry.floors.add(y);
            if (one.contains("target", Tag.TAG_INT)) entry.target = one.getInt("target");
            // Three ints: a packed BlockPos keeps only Y -2048 to 2047, and cubic levels reach far past that.
            int[] pulley = one.getIntArray("pulley");
            if (pulley.length == 3) entry.pulley = new BlockPos(pulley[0], pulley[1], pulley[2]);
            if (!entry.empty()) loaded.columns.put(new Column(one.getInt("x"), one.getInt("z"), one.getByte("side")), entry);
        }
        return loaded;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Map.Entry<Column, Entry> each : columns.entrySet()) {
            Column column = each.getKey();
            Entry entry = each.getValue();
            CompoundTag one = new CompoundTag();
            one.putInt("x", column.x());
            one.putInt("z", column.z());
            one.putByte("side", (byte) column.side());
            one.putIntArray("floors", entry.floors.toIntArray());
            if (entry.target != null) one.putInt("target", entry.target);
            if (entry.pulley != null) one.putIntArray("pulley", new int[]{entry.pulley.getX(), entry.pulley.getY(), entry.pulley.getZ()});
            list.add(one);
        }
        tag.put("columns", list);
        return tag;
    }
}
