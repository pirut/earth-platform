package io.earthplatform.minecraft.cubic.gen;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.MangroveRootsBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.EmptyBlockGetter;

/**
 * One tree as block offsets from its origin, the first block above the ground its trunk stands
 * on, placeable in any of four quarter turns. Blocks below the origin are ground the tree changed
 * (dirt under the trunk, podzol, roots in mud): they follow each column's own ground height, so a
 * tree grown on flat ground sits on any slope. Above it, trunks (logs, stems, roots) replace what
 * is there and crowns (leaves, vines, cocoa, propagules, nests) only fill open space. In cold
 * places a layer of snow lies on each column's top, as vanilla's freezing leaves it on trees.
 *
 * <p>A tree can be placed taller than it grew, where the real forest stands taller: its crown is
 * lifted and the upright trunk under its lowest leaves is carried on up to meet it.
 */
final class TreeShape {
    static final byte GROUND = 0, TRUNK = 1, CROWN = 2;

    /** Receives a tree's blocks. */
    interface Sink { void put(int x, int y, int z, BlockState state, byte kind); }

    private static final BlockState NEST = Blocks.BEE_NEST.defaultBlockState().setValue(BeehiveBlock.FACING, Direction.SOUTH),
            SNOW = Blocks.SNOW.defaultBlockState();
    private static final Rotation[] TURNS = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90};

    private final int[] at;
    private final short[] look;
    private final BlockState[][] palette;
    private final byte[] kinds;
    final int minY, maxY;
    /** Whether the tree creeps: every block lies on its own column's ground, up to {@link #CREEP} blocks off the origin's. */
    private final boolean creeping;
    private static final int CREEP = 2;
    private final int[] minX = new int[4], maxX = new int[4], minZ = new int[4], maxZ = new int[4];
    /** The chance of a bee nest, and the packed spots one can take in each quarter turn. */
    private final float bees;
    private final int[][] nests = new int[4][];
    /** The packed top of each column the tree covers, where snow can settle on a full top face. */
    private final int[] tops;
    /**
     * The layer a taller tree parts at, its lowest with leaves: everything from there up is lifted, and
     * {@link #bole}, the upright trunk blocks of the layer below, fills the gap. 0 for a shape that cannot
     * be made taller (no leaves, leaves down to the ground, or no upright trunk under them).
     */
    private final int split;
    private final int[] bole;

    /** Flag packed into a bee-nest spot when its supporting log moves up by {@code lift} on a stretched tree. */
    private static final int LIFT_NEST = 1 << 30;
    private static int pack(int dx, int dy, int dz) { return (dx + 512) | (dz + 512) << 10 | (dy + 512) << 20; }
    private static int dx(int p) { return (p & 1023) - 512; }
    private static int dz(int p) { return (p >> 10 & 1023) - 512; }
    private static int dy(int p) { return (p >> 20 & 1023) - 512; }
    /** An offset turned clockwise by {@code turn} quarters, as {@link Rotation} turns facings. */
    private static int turnX(int turn, int dx, int dz) { return switch (turn) { case 1 -> -dz; case 2 -> -dx; case 3 -> dz; default -> dx; }; }
    private static int turnZ(int turn, int dx, int dz) { return switch (turn) { case 1 -> dx; case 2 -> -dz; case 3 -> -dx; default -> dz; }; }

    /** A shape from blocks keyed by packed offset ({@link BlockPos#asLong}), with a chance of a bee nest on its trunk. */
    TreeShape(Long2ObjectMap<BlockState> blocks, float bees) { this(blocks, bees, false); }

    /** As {@link #TreeShape(Long2ObjectMap, float)}; a {@code creeping} tree lies on the ground of each column it covers. */
    TreeShape(Long2ObjectMap<BlockState> blocks, float bees, boolean creeping) {
        this.bees = bees;
        this.creeping = creeping;
        at = new int[blocks.size()];
        look = new short[blocks.size()];
        Object2IntOpenHashMap<BlockState> index = new Object2IntOpenHashMap<>();
        List<BlockState> states = new ArrayList<>();
        int lowY = Integer.MAX_VALUE, highY = Integer.MIN_VALUE, lowX = Integer.MAX_VALUE, highX = Integer.MIN_VALUE,
                lowZ = Integer.MAX_VALUE, highZ = Integer.MIN_VALUE, i = 0;
        int lowestLeaf = Integer.MAX_VALUE, lowestLog = Integer.MAX_VALUE;
        IntOpenHashSet taken = new IntOpenHashSet();
        IntArrayList logs = new IntArrayList();
        Int2IntOpenHashMap top = new Int2IntOpenHashMap();
        Int2ObjectOpenHashMap<BlockState> topState = new Int2ObjectOpenHashMap<>();
        for (Long2ObjectMap.Entry<BlockState> entry : blocks.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            BlockState state = entry.getValue();
            int id = index.computeIfAbsent(state, s -> { states.add((BlockState) s); return states.size() - 1; });
            at[i] = pack(x, y, z);
            look[i++] = (short) id;
            lowY = Math.min(lowY, y); highY = Math.max(highY, y);
            lowX = Math.min(lowX, x); highX = Math.max(highX, x);
            lowZ = Math.min(lowZ, z); highZ = Math.max(highZ, z);
            if (y < 0) continue;
            taken.add(pack(x, y, z));
            int column = pack(x, 0, z);
            if (!top.containsKey(column) || top.get(column) < y) { top.put(column, y); topState.put(column, state); }
            if (state.getBlock() instanceof LeavesBlock) lowestLeaf = Math.min(lowestLeaf, y);
            else if (state.getBlock() instanceof RotatedPillarBlock) { lowestLog = Math.min(lowestLog, y); logs.add(pack(x, y, z)); }
        }
        minY = lowY; maxY = highY + 1;
        IntArrayList upright = new IntArrayList();
        if (lowestLeaf != Integer.MAX_VALUE && lowestLeaf >= 1) for (int j = 0; j < at.length; j++) {
            if (dy(at[j]) != lowestLeaf - 1) continue;
            BlockState state = states.get(look[j]);
            if (state.getBlock() instanceof RotatedPillarBlock && state.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.Y) upright.add(j);
        }
        split = upright.isEmpty() ? 0 : lowestLeaf;
        bole = upright.toIntArray();
        IntArrayList settled = new IntArrayList();
        for (var entry : top.int2IntEntrySet()) {
            BlockState state = topState.get(entry.getIntKey());
            if (Block.isFaceFull(state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), Direction.UP))
                settled.add(pack(dx(entry.getIntKey()), entry.getIntValue() + 1, dz(entry.getIntKey())));
        }
        tops = settled.toIntArray();
        palette = new BlockState[4][states.size()];
        kinds = new byte[states.size()];
        for (int s = 0; s < states.size(); s++) {
            BlockState state = states.get(s);
            for (int turn = 0; turn < 4; turn++) palette[turn][s] = state.rotate(TURNS[turn]);
            Block block = state.getBlock();
            kinds[s] = block instanceof RotatedPillarBlock || block == Blocks.MUSHROOM_STEM || block instanceof MangroveRootsBlock ? TRUNK : CROWN;
        }
        for (int turn = 0; turn < 4; turn++) {
            int ax = turnX(turn, lowX, lowZ), bx = turnX(turn, highX, highZ), az = turnZ(turn, lowX, lowZ), bz = turnZ(turn, highX, highZ);
            minX[turn] = Math.min(ax, bx); maxX[turn] = Math.max(ax, bx);
            minZ[turn] = Math.min(az, bz); maxZ[turn] = Math.max(az, bz);
        }
        IntOpenHashSet boleSet = new IntOpenHashSet();
        for (int idx : bole) boleSet.add(at[idx]);
        // As vanilla's beehive decorator: beside a log just under the crown, on a side other than
        // north, facing south with open air in front.
        int nestY = lowestLeaf == Integer.MAX_VALUE ? lowestLog + 1 : Math.max(lowestLeaf - 1, lowestLog + 1);
        for (int turn = 0; turn < 4; turn++) {
            if (bees <= 0) { nests[turn] = new int[0]; continue; }
            IntOpenHashSet turned = new IntOpenHashSet();
            for (int p : taken) turned.add(pack(turnX(turn, dx(p), dz(p)), dy(p), turnZ(turn, dx(p), dz(p))));
            IntArrayList spots = new IntArrayList();
            for (int p : logs) {
                if (dy(p) != nestY) continue;
                boolean lifts = split > 0 && (nestY >= split || nestY == split - 1 && boleSet.contains(p));
                int x = turnX(turn, dx(p), dz(p)), z = turnZ(turn, dx(p), dz(p));
                for (Direction side : new Direction[]{Direction.EAST, Direction.SOUTH, Direction.WEST}) {
                    int sx = x + side.getStepX(), sz = z + side.getStepZ();
                    if (!turned.contains(pack(sx, nestY, sz)) && !turned.contains(pack(sx, nestY, sz + 1))) {
                        int packed = pack(sx, nestY, sz);
                        if (lifts) packed |= LIFT_NEST;
                        spots.add(packed);
                    }
                }
            }
            nests[turn] = spots.toIntArray();
        }
    }

    int blocks() { return at.length; }

    /** How many blocks the tree stands above its origin. */
    int height() { return maxY; }

    boolean creeping() { return creeping; }

    /** The most blocks any of the tree stands above its origin: a creeping one climbs the slope beside it. */
    int top() { return creeping ? maxY + CREEP : maxY; }

    /** Whether the tree has leaves, and none but this block's. */
    boolean hasOnlyLeaves(Block leaves) {
        boolean any = false;
        for (BlockState state : palette[0]) {
            if (!(state.getBlock() instanceof LeavesBlock)) continue;
            if (state.getBlock() != leaves) return false;
            any = true;
        }
        return any;
    }

    /** Whether the tree can be placed taller than it grew. */
    boolean stretches() { return split > 0; }

    int minX(int turn) { return minX[turn]; }
    int maxX(int turn) { return maxX[turn]; }
    int minZ(int turn) { return minZ[turn]; }
    int maxZ(int turn) { return maxZ[turn]; }

    /**
     * Writes the blocks that fall in the box (x0..x1, y0..y1, z0..z1) for a tree whose origin is
     * at (ox, oy, oz), turned {@code turn} quarters; {@code ground} gives a column's ground height.
     * {@code seed} decides the bee nest; with {@code snow}, snow lies on the tree. {@code lift} blocks of
     * trunk are added under the crown of a tree that {@link #stretches}.
     */
    void place(int ox, int oy, int oz, int turn, long seed, boolean snow, int lift, int x0, int y0, int z0, int x1, int y1, int z1,
               IntBinaryOperator ground, Sink sink) {
        if (ox + maxX[turn] < x0 || ox + minX[turn] > x1 || oz + maxZ[turn] < z0 || oz + minZ[turn] > z1) return;
        if (split == 0) lift = 0;
        if (oy + top() + lift < y0 || oy + minY - 8 > y1) return;
        BlockState[] states = palette[turn];
        if (lift > 0) for (int i : bole) {
            int p = at[i], dx = dx(p), dz = dz(p);
            int x = ox + turnX(turn, dx, dz), z = oz + turnZ(turn, dx, dz);
            if (x < x0 || x > x1 || z < z0 || z > z1) continue;
            for (int y = Math.max(y0, oy + split); y <= Math.min(y1, oy + split + lift - 1); y++) sink.put(x, y, z, states[look[i]], TRUNK);
        }
        for (int i = 0; i < at.length; i++) {
            int p = at[i], dx = dx(p), dy = dy(p), dz = dz(p);
            int x = ox + turnX(turn, dx, dz), z = oz + turnZ(turn, dx, dz);
            if (x < x0 || x > x1 || z < z0 || z > z1) continue;
            int y;
            byte kind;
            if (dy < 0) {
                kind = GROUND;
                y = ground.applyAsInt(x, z) + 1 + dy;
                // Ground well off the origin's height is a drop or a wall beside the tree, not under it.
                if (Math.abs(y - (oy + dy)) > 3) continue;
            } else if (creeping) {
                kind = kinds[look[i]];
                int up = ground.applyAsInt(x, z) + 1 - oy;
                if (Math.abs(up) > CREEP) continue;
                y = oy + up + dy;
            } else {
                kind = kinds[look[i]];
                y = oy + dy + (dy >= split ? lift : 0);
            }
            if (y >= y0 && y <= y1) sink.put(x, y, z, states[look[i]], kind);
        }
        int[] spots = nests[turn];
        if (bees > 0 && spots.length > 0 && (seed >>> 40 & 0xFFFFFF) < bees * 0x1000000) {
            int spot = spots[(int) Math.floorMod(seed >>> 8, spots.length)];
            int x = ox + dx(spot), y = oy + dy(spot) + ((spot & LIFT_NEST) != 0 ? lift : 0), z = oz + dz(spot);
            if (x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1) sink.put(x, y, z, NEST, CROWN);
        }
        if (snow) for (int p : tops) {
            int x = ox + turnX(turn, dx(p), dz(p)), y = oy + dy(p) + (dy(p) > split ? lift : 0), z = oz + turnZ(turn, dx(p), dz(p));
            if (x < x0 || x > x1 || z < z0 || z > z1) continue;
            if (creeping) {
                int up = ground.applyAsInt(x, z) + 1 - oy;
                if (Math.abs(up) > CREEP) continue;
                y += up;
            }
            if (y >= y0 && y <= y1) sink.put(x, y, z, SNOW, CROWN);
        }
    }
}
