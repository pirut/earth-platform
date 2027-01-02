package io.earthplatform.minecraft.cubic;

import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Lights one cube from its 48-block neighbourhood: skylight above each column's sky top, block
 * light from emitters, both spread breadth-first. What is not loaded passes light as the edge beside it
 * does (see {@link #fillMissing}). The server and the client mesher share it so
 * gameplay and rendering agree. Safe on worker threads; it only reads copied containers.
 */
public final class CubeLight {
    public static final int SIZE = 48;
    private static final int STRIDE = 64, STRIDE_SHIFT = 6, STRIDE_MASK = STRIDE - 1, AREA_SHIFT = 12;
    public static final int AREA = STRIDE * STRIDE, VOLUME = AREA * SIZE;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState();
    private static final ThreadLocal<Field> FIELDS = ThreadLocal.withInitial(Field::new);
    /**
     * Fills a cube whose palette holds one state at once instead of block by block, starts the skylight's spread from
     * each column's lowest sky and its neighbors' instead of looking at every block for a darker neighbor, and looks
     * for light sources only in cubes whose palette has one. Light spreads to the same levels in whatever order it
     * starts. {@code false} goes over every block, for comparing. The same light
     */
    public static final boolean FAST_LIGHT = !"false".equals(System.getProperty("earthplatform.cubes.fastLight"));

    private CubeLight() {}

    /** Per-thread scratch for one neighbourhood: states and both light layers. */
    public static final class Field {
        public final BlockState[] states = new BlockState[VOLUME];
        public final byte[] sky = new byte[VOLUME], block = new byte[VOLUME];
        private final byte[] reducedOpacity = new byte[VOLUME];
        private int[] queue = new int[VOLUME];
        /** Each column's sky top (see {@link #fillTops}). */
        private final int[] tops = new int[SIZE * SIZE];
        /** Each column's lowest sky block, or {@link #SIZE} with none. */
        private final int[] lowest = new int[SIZE * SIZE];
    }

    public static int index(int x, int y, int z) { return (y << AREA_SHIFT) | (z << STRIDE_SHIFT) | x; }

    /**
     * Lights the neighbourhood of a cube at cube Y {@code cy}. {@code states} holds the 27 cubes
     * ordered y, then z, then x (missing cubes read as air); {@code tops} the 9 columns' sky tops, null for one
     * not known, which is taken to go on as the known ones beside it do.
     */
    public static Field light(@Nullable PalettedContainer<BlockState>[] states, @Nullable int[][] tops, int cy) {
        return light(states, tops, cy, FAST_LIGHT);
    }

    /** As {@link #light(PalettedContainer[], int[][], int)}, the fast way or block by block. */
    public static Field light(@Nullable PalettedContainer<BlockState>[] states, @Nullable int[][] tops, int cy, boolean fast) {
        return light(states, tops, cy, fast, null);
    }

    /**
     * As {@link #light(PalettedContainer[], int[][], int, boolean)}, optionally accepting reduced
     * outside-served-range halo sections ({@code reducedHalos[c]} is 4,096 packed {@code (opacity << 4 | emission)}
     * bytes, indexed {@code y << 8 | z << 4 | x}). Reduced slots preserve BOTH exact 4-bit opacity and exact 4-bit
     * emission losslessly without real block IDs.
     */
    public static Field light(@Nullable PalettedContainer<BlockState>[] states, @Nullable int[][] tops, int cy, boolean fast,
                              @Nullable byte[][] reducedHalos) {
        Field field = FIELDS.get();
        if (reducedHalos != null) {
            lightWithReduced(field, states, reducedHalos, tops, cy);
            lightWalls(field, states, reducedHalos, cy);
            return field;
        }
        if (fast) {
            fillFast(field, states);
            lightFast(field, states, tops, cy);
        } else {
            fill(field, states);
            light(field, states, tops, cy);
        }
        lightWalls(field, states, null, cy);
        return field;
    }

    /** The centre cube's light as {@code sky << 4 | block}, indexed {@code y << 8 | z << 4 | x}. */
    public static byte[] centre(Field field) {
        byte[] light = new byte[4096];
        for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int i = index(x + 16, y + 16, z + 16);
            light[(y << 8) | (z << 4) | x] = (byte) (field.sky[i] << 4 | field.block[i]);
        }
        return light;
    }

    private static void fill(Field field, @Nullable PalettedContainer<BlockState>[] containers) {
        BlockState[] states = field.states;
        for (int c = 0; c < 27; c++) {
            PalettedContainer<BlockState> container = containers[c];
            int ox = (c % 3) * 16, oz = (c / 3 % 3) * 16, oy = (c / 9) * 16;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                int base = index(ox, oy + y, oz + z);
                if (container == null) { Arrays.fill(states, base, base + 16, AIR); continue; }
                for (int x = 0; x < 16; x++) states[base + x] = container.get(x, y, z);
            }
        }
    }

    private static void fillFast(Field field, @Nullable PalettedContainer<BlockState>[] containers) {
        BlockState[] states = field.states;
        for (int c = 0; c < 27; c++) {
            PalettedContainer<BlockState> container = containers[c];
            int ox = (c % 3) * 16, oz = (c / 3 % 3) * 16, oy = (c / 9) * 16;
            BlockState only = container == null ? AIR : container.get(0, 0, 0);
            // A palette with nothing but that state can only fill the cube with it.
            if (container == null || !container.maybeHas(state -> state != only)) {
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    int base = index(ox, oy + y, oz + z);
                    Arrays.fill(states, base, base + 16, only);
                }
                continue;
            }
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                int base = index(ox, oy + y, oz + z);
                for (int x = 0; x < 16; x++) states[base + x] = container.get(x, y, z);
            }
        }
    }

    /**
     * Each column's sky top. One of a cube column not loaded is that of the nearest loaded one's edge. With its sky open
     * to the bottom, as if nothing were there, full daylight came in from the side under water and ground: a bright rim
     * on the sea floor all round what is loaded.
     */
    private static void fillTops(Field field, @Nullable int[][] tops) {
        for (int cz = 0; cz < 3; cz++) for (int cx = 0; cx < 3; cx++) {
            int fromX = cx, fromZ = cz;
            if (tops[cz * 3 + cx] == null) {
                if (cx != 1 && tops[cz * 3 + 1] != null) fromX = 1;
                else if (cz != 1 && tops[3 + cx] != null) fromZ = 1;
                else fromX = fromZ = 1;
            }
            int[] column = tops[fromZ * 3 + fromX];
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int atX = fromX == cx ? x : cx < fromX ? 0 : 15, atZ = fromZ == cz ? z : cz < fromZ ? 0 : 15;
                field.tops[(cz * 16 + z) * SIZE + cx * 16 + x] = column == null ? CubeWorld.MIN_Y - 1 : column[atZ << 4 | atX];
            }
        }
    }

    /** How much light a block takes on top of the one level every step costs. */
    public static int opacity(BlockState state) {
        return state.isAir() ? 0 : state.getLightBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /**
     * Cubes not loaded, for the light to pass or not: as the loaded one beside them ends. Its rock, its water, a cave or
     * an overhang goes on past the edge, as far under the column's own sky top as it is under the edge's, and over that is
     * air. Read as air, they let light spread sideways under the ground, round walls and into caves. A lamp at the edge is
     * not repeated, only what water it stands in. Only for the light: the field's blocks there are no one's to draw.
     */
    private static void fillMissing(Field field, @Nullable PalettedContainer<BlockState>[] containers, @Nullable byte[][] reduced, int cy) {
        BlockState[] states = field.states;
        int baseY = (cy - 1) << 4;
        for (int c = 0; c < 27; c++) {
            if (there(containers, reduced, c)) continue;
            int from = beside(containers, reduced, c);
            if (from < 0) continue;
            int cubeX = c % 3, cubeZ = c / 3 % 3, cubeY = c / 9, fromX = from % 3, fromZ = from / 3 % 3, fromY = from / 9;
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                int toX = cubeX * 16 + x, toZ = cubeZ * 16 + z;
                int atX = fromX * 16 + (fromX == cubeX ? x : cubeX < fromX ? 0 : 15), atZ = fromZ * 16 + (fromZ == cubeZ ? z : cubeZ < fromZ ? 0 : 15);
                int top = field.tops[toZ * SIZE + toX] - baseY, edgeTop = field.tops[atZ * SIZE + atX] - baseY;
                for (int y = cubeY * 16, end = Math.min(y + 15, top); y <= end; y++) {
                    int atY = Math.clamp(y - top + edgeTop, fromY * 16, fromY * 16 + 15);
                    int to = index(toX, y, toZ), at = index(atX, atY, atZ);
                    BlockState there = atY > edgeTop ? STONE : states[at], edge = there;
                    if (edge.getLightEmission() > 0) edge = opacity(edge) >= 15 ? STONE : unlit(edge);
                    states[to] = edge;
                    if (reduced != null) field.reducedOpacity[to] = atY > edgeTop || edge != there ? (byte) opacity(edge) : field.reducedOpacity[at];
                }
            }
        }
    }

    /** The water a lamp stands in, as a sea pickle does, or air. Lava is a lamp itself. */
    private static BlockState unlit(BlockState lamp) {
        BlockState fluid = lamp.getFluidState().createLegacyBlock();
        return fluid.getLightEmission() > 0 ? AIR : fluid;
    }

    private static boolean there(@Nullable PalettedContainer<BlockState>[] containers, @Nullable byte[][] reduced, int c) {
        return containers[c] != null || reduced != null && c < reduced.length && reduced[c] != null && reduced[c].length == 4096;
    }

    /** The loaded cube nearest to one not loaded, towards the middle; the ones at the same height first. -1 for none. */
    private static int beside(@Nullable PalettedContainer<BlockState>[] containers, @Nullable byte[][] reduced, int c) {
        int x = c % 3, z = c / 3 % 3;
        for (int y = c / 9; ; y = 1) {
            int[] near = {y * 9 + z * 3 + 1, y * 9 + 3 + x, y * 9 + 4};
            if (y == 1 && c / 9 != 1 && there(containers, reduced, 9 + z * 3 + x)) return 9 + z * 3 + x;
            for (int from : near) if (there(containers, reduced, from)) return from;
            if (y == 1) return -1;
        }
    }

    /**
     * A face of the middle cube's rock that looks into rock not loaded is drawn until that cube comes, and is no black hole
     * until then: it is as light as open water is at its depth under the column's top, and ground that is the top row of its
     * cube as light as {@link #overGround} says. Only for that face: the faces of
     * floors, roofs and walls that meet it read the same places at their corners, and daylight would shine through the
     * rock into a closed room. So it is never lighter than the open places next to the face, and stays dark where there is
     * no such face.
     */
    private static void lightWalls(Field field, @Nullable PalettedContainer<BlockState>[] containers, @Nullable byte[][] reduced, int cy) {
        int baseY = (cy - 1) << 4;
        for (int axis = 0; axis < 3; axis++) for (int toward = -1; toward <= 1; toward += 2) {
            // What looks down has no daylight to lose: under it there is ground, or a cave.
            if (axis == 2 && toward < 0 || there(containers, reduced, 13 + toward * (axis == 0 ? 1 : axis == 1 ? 3 : 9))) continue;
            // From the place outside to the one in the middle cube, and along the face.
            int in = -toward * (axis == 0 ? 1 : axis == 1 ? STRIDE : AREA), side = axis == 0 ? STRIDE : 1, up = axis == 2 ? STRIDE : AREA;
            int out = toward < 0 ? 15 : 32;
            byte[] over = axis == 2 ? overGround(field, containers, reduced, baseY) : null;
            for (int a = 16; a < 32; a++) for (int b = 16; b < 32; b++) {
                int x = axis == 0 ? out : a, z = axis == 1 ? out : axis == 0 ? a : b, y = axis == 2 ? out : b;
                int top = field.tops[z * SIZE + x];
                if (top < baseY + y) continue;
                int i = index(x, y, z), light = over != null ? over[z * SIZE + x] : 14 - (top - baseY - y);
                if (light <= field.sky[i] || opacity(field.states[i]) < 15 || opacity(field.states[i + in]) < 15) continue;
                light = Math.min(light, darkest(field, i + in, side, up));
                if (light > field.sky[i]) field.sky[i] = (byte) light;
            }
        }
    }

    /**
     * The sky light right over the middle cubes if the ground that ends with them went on under trees or a bridge, and not
     * up into a hill: it comes down from the columns' tops and in from the sides, and never gets into the rock itself.
     */
    private static byte[] overGround(Field field, @Nullable PalettedContainer<BlockState>[] containers, @Nullable byte[][] reduced, int baseY) {
        byte[] light = new byte[SIZE * SIZE];
        boolean[] open = new boolean[SIZE * SIZE];
        for (int z = 0, at = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++, at++) {
            int i = index(x, 32, z), top = field.tops[at];
            if (opacity(field.states[i]) < 15) { light[at] = field.sky[i]; continue; }
            open[at] = !there(containers, reduced, 18 + (z >> 4) * 3 + (x >> 4));
            if (open[at]) light[at] = (byte) Math.max(0, 14 - (top - baseY - 32));
        }
        for (int z = 0, at = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++, at++)
            if (open[at]) light[at] = (byte) Math.max(light[at], Math.max(x > 0 ? light[at - 1] : 0, z > 0 ? light[at - SIZE] : 0) - 1);
        for (int z = SIZE - 1, at = SIZE * SIZE - 1; z >= 0; z--) for (int x = SIZE - 1; x >= 0; x--, at--)
            if (open[at]) light[at] = (byte) Math.max(light[at], Math.max(x < SIZE - 1 ? light[at + 1] : 0, z < SIZE - 1 ? light[at + SIZE] : 0) - 1);
        return light;
    }

    /** The least sky light of the eight places round one in a face that light passes, 15 if there is none. */
    private static int darkest(Field field, int at, int side, int up) {
        int light = 15;
        for (int u = -up; u <= up; u += up) for (int s = -side; s <= side; s += side) {
            int i = at + u + s;
            if (field.sky[i] < light && opacity(field.states[i]) < 15) light = field.sky[i];
        }
        return light;
    }

    private static void light(Field field, @Nullable PalettedContainer<BlockState>[] containers, @Nullable int[][] tops, int cy) {
        byte[] sky = field.sky, block = field.block;
        Arrays.fill(sky, (byte) 0);
        Arrays.fill(block, (byte) 0);
        int baseY = (cy - 1) << 4;
        fillTops(field, tops);
        for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            int top = field.tops[z * SIZE + x];
            for (int y = SIZE - 1; y >= 0 && baseY + y > top; y--) sky[index(x, y, z)] = 15;
        }
        fillMissing(field, containers, null, cy);
        int tail = 0;
        for (int y = 0; y < SIZE; y++) {
            int yBase = y << AREA_SHIFT;
            for (int z = 0; z < SIZE; z++) {
                int base = yBase | (z << STRIDE_SHIFT);
                for (int x = 0; x < SIZE; x++) {
                    int i = base | x;
                    if (sky[i] == 15 && hasDarkNeighbour(sky, i)) field.queue[tail++] = i;
                }
            }
        }
        spread(field, sky, tail);
        tail = 0;
        for (int y = 0; y < SIZE; y++) {
            int yBase = y << AREA_SHIFT;
            for (int z = 0; z < SIZE; z++) {
                int base = yBase | (z << STRIDE_SHIFT);
                for (int x = 0; x < SIZE; x++) {
                    int i = base | x;
                    int emission = field.states[i].getLightEmission();
                    if (emission > 0) { block[i] = (byte) emission; field.queue[tail++] = i; }
                }
            }
        }
        spread(field, block, tail);
    }

    /**
     * As the slow way. The sky reaches down each column from the top to its lowest sky block, so a
     * sky block has a darker neighbor only at that lowest one (unless it is the bottom) or below a neighboring column's
     * lowest sky: the spread starts from those, column by column. Light sources are looked for only in the cubes whose
     * palette holds one.
     */
    private static void lightFast(Field field, @Nullable PalettedContainer<BlockState>[] containers, @Nullable int[][] tops, int cy) {
        byte[] sky = field.sky, block = field.block;
        Arrays.fill(sky, (byte) 0);
        Arrays.fill(block, (byte) 0);
        int baseY = (cy - 1) << 4;
        int[] lowest = field.lowest;
        fillTops(field, tops);
        for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            int top = field.tops[z * SIZE + x];
            int y = SIZE - 1;
            for (; y >= 0 && baseY + y > top; y--) sky[index(x, y, z)] = 15;
            lowest[z * SIZE + x] = y + 1;
        }
        fillMissing(field, containers, null, cy);
        int tail = 0;
        for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            int low = lowest[z * SIZE + x];
            if (low == SIZE) continue;
            // Sky blocks of this column beside a neighboring column's blocks under its sky.
            int high = low > 0 ? low : -1;
            if (x > 0) high = Math.max(high, lowest[z * SIZE + x - 1] - 1);
            if (x < SIZE - 1) high = Math.max(high, lowest[z * SIZE + x + 1] - 1);
            if (z > 0) high = Math.max(high, lowest[(z - 1) * SIZE + x] - 1);
            if (z < SIZE - 1) high = Math.max(high, lowest[(z + 1) * SIZE + x] - 1);
            for (int y = low, end = Math.min(high, SIZE - 1); y <= end; y++) field.queue[tail++] = index(x, y, z);
        }
        spread(field, sky, tail);
        tail = 0;
        for (int c = 0; c < 27; c++) {
            PalettedContainer<BlockState> container = containers[c];
            if (container == null || !container.maybeHas(state -> state.getLightEmission() > 0)) continue;
            int ox = (c % 3) * 16, oz = (c / 3 % 3) * 16, oy = (c / 9) * 16;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                int base = index(ox, oy + y, oz + z);
                for (int i = base; i < base + 16; i++) {
                    int emission = field.states[i].getLightEmission();
                    if (emission > 0) { block[i] = (byte) emission; field.queue[tail++] = i; }
                }
            }
        }
        spread(field, block, tail);
    }

    private static boolean hasDarkNeighbour(byte[] light, int i) {
        int x = i & STRIDE_MASK, z = (i >>> STRIDE_SHIFT) & STRIDE_MASK, y = i >>> AREA_SHIFT;
        return (y > 0 && light[i - AREA] < 15) || (x > 0 && light[i - 1] < 15) || (x < SIZE - 1 && light[i + 1] < 15)
                || (z > 0 && light[i - STRIDE] < 15) || (z < SIZE - 1 && light[i + STRIDE] < 15) || (y < SIZE - 1 && light[i + AREA] < 15);
    }

    /** Breadth-first spread; every step costs at least one level, more through translucent blocks. */
    private static void spread(Field field, byte[] light, int tail) {
        BlockState[] states = field.states;
        int head = 0;
        while (head < tail) {
            int i = field.queue[head++];
            int level = light[i];
            if (level <= 1) continue;
            int nextMax = level - 1;
            int x = i & STRIDE_MASK, z = (i >>> STRIDE_SHIFT) & STRIDE_MASK, y = i >>> AREA_SHIFT;
            for (int d = 0; d < 6; d++) {
                int n;
                switch (d) {
                    case 0 -> { if (x == 0) continue; n = i - 1; }
                    case 1 -> { if (x == SIZE - 1) continue; n = i + 1; }
                    case 2 -> { if (z == 0) continue; n = i - STRIDE; }
                    case 3 -> { if (z == SIZE - 1) continue; n = i + STRIDE; }
                    case 4 -> { if (y == 0) continue; n = i - AREA; }
                    default -> { if (y == SIZE - 1) continue; n = i + AREA; }
                }
                if (light[n] >= nextMax) continue;
                int next = level - Math.max(1, opacity(states[n]));
                if (next > light[n]) {
                    light[n] = (byte) next;
                    if (tail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                    field.queue[tail++] = n;
                }
            }
        }
    }

    private static void lightWithReduced(Field field, @Nullable PalettedContainer<BlockState>[] containers,
                                         byte[][] reducedHalos, @Nullable int[][] tops, int cy) {
        BlockState[] states = field.states;
        byte[] opacities = field.reducedOpacity;
        byte[] sky = field.sky, block = field.block;
        Arrays.fill(sky, (byte) 0);
        Arrays.fill(block, (byte) 0);
        int blockTail = 0;
        for (int c = 0; c < 27; c++) {
            int ox = (c % 3) * 16, oz = (c / 3 % 3) * 16, oy = (c / 9) * 16;
            byte[] reduced = c < reducedHalos.length ? reducedHalos[c] : null;
            if (reduced != null && reduced.length == 4096) {
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    int base = index(ox, oy + y, oz + z);
                    int rbase = (y << 8) | (z << 4);
                    for (int x = 0; x < 16; x++) {
                        byte packed = reduced[rbase | x];
                        int op = (packed >>> 4) & 0xF;
                        int em = packed & 0xF;
                        int i = base + x;
                        states[i] = op >= 15 ? STONE : AIR;
                        opacities[i] = (byte) op;
                        if (em > 0) {
                            block[i] = (byte) em;
                            if (blockTail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                            field.queue[blockTail++] = i;
                        }
                    }
                }
                continue;
            }
            PalettedContainer<BlockState> container = containers[c];
            if (container == null) {
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    int base = index(ox, oy + y, oz + z);
                    Arrays.fill(states, base, base + 16, AIR);
                    Arrays.fill(opacities, base, base + 16, (byte) 0);
                }
                continue;
            }
            BlockState only = container.get(0, 0, 0);
            if (!container.maybeHas(s -> s != only)) {
                byte op = (byte) opacity(only);
                int em = only.getLightEmission();
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    int base = index(ox, oy + y, oz + z);
                    Arrays.fill(states, base, base + 16, only);
                    Arrays.fill(opacities, base, base + 16, op);
                    if (em > 0) {
                        for (int i = base; i < base + 16; i++) {
                            block[i] = (byte) em;
                            if (blockTail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                            field.queue[blockTail++] = i;
                        }
                    }
                }
                continue;
            }
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                int base = index(ox, oy + y, oz + z);
                for (int x = 0; x < 16; x++) {
                    BlockState state = container.get(x, y, z);
                    int i = base + x;
                    states[i] = state;
                    opacities[i] = (byte) opacity(state);
                    int em = state.getLightEmission();
                    if (em > 0) {
                        block[i] = (byte) em;
                        if (blockTail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                        field.queue[blockTail++] = i;
                    }
                }
            }
        }
        fillTops(field, tops);
        fillMissing(field, containers, reducedHalos, cy);
        spreadReduced(field, block, blockTail);

        int baseY = (cy - 1) << 4;
        fillTops(field, tops);
        for (int z = 0; z < SIZE; z++) for (int x = 0; x < SIZE; x++) {
            int top = field.tops[z * SIZE + x];
            for (int y = SIZE - 1; y >= 0 && baseY + y > top; y--) sky[index(x, y, z)] = 15;
        }
        int skyTail = 0;
        for (int y = 0; y < SIZE; y++) {
            int yBase = y << AREA_SHIFT;
            for (int z = 0; z < SIZE; z++) {
                int base = yBase | (z << STRIDE_SHIFT);
                for (int x = 0; x < SIZE; x++) {
                    int i = base | x;
                    if (sky[i] == 15 && hasDarkNeighbour(sky, i)) {
                        if (skyTail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                        field.queue[skyTail++] = i;
                    }
                }
            }
        }
        spreadReduced(field, sky, skyTail);
    }

    private static void spreadReduced(Field field, byte[] light, int tail) {
        byte[] opacities = field.reducedOpacity;
        int head = 0;
        while (head < tail) {
            int i = field.queue[head++];
            int level = light[i];
            if (level <= 1) continue;
            int nextMax = level - 1;
            int x = i & STRIDE_MASK, z = (i >>> STRIDE_SHIFT) & STRIDE_MASK, y = i >>> AREA_SHIFT;
            for (int d = 0; d < 6; d++) {
                int n;
                switch (d) {
                    case 0 -> { if (x == 0) continue; n = i - 1; }
                    case 1 -> { if (x == SIZE - 1) continue; n = i + 1; }
                    case 2 -> { if (z == 0) continue; n = i - STRIDE; }
                    case 3 -> { if (z == SIZE - 1) continue; n = i + STRIDE; }
                    case 4 -> { if (y == 0) continue; n = i - AREA; }
                    default -> { if (y == SIZE - 1) continue; n = i + AREA; }
                }
                if (light[n] >= nextMax) continue;
                int next = level - Math.max(1, opacities[n] & 0xFF);
                if (next > light[n]) {
                    light[n] = (byte) next;
                    if (tail == field.queue.length) field.queue = Arrays.copyOf(field.queue, field.queue.length * 2);
                    field.queue[tail++] = n;
                }
            }
        }
    }
}
