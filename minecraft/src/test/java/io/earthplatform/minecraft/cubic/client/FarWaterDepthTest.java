package io.earthplatform.minecraft.cubic.client;

import static org.junit.jupiter.api.Assertions.*;

import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator;
import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The same water looks the same at every level: its shade and the ground under it go by how deep it really is, which
 * its column says (see {@link FarColumn#depths}), not by how many of the level's voxels it fills. By voxels every level
 * had a blue and a floor of its own, and a straight edge ran through the sea wherever two levels met.
 */
class FarWaterDepthTest {
    private static Map<TagKey<Fluid>, List<Holder<Fluid>>> previousFluidTags;

    @BeforeAll static void fluidTags() {
        SurfacePacketFixtures.biomes();
        var registry = BuiltInRegistries.FLUID;
        previousFluidTags = registry.getTags().collect(Collectors.toMap(p -> p.getFirst(), p -> p.getSecond().stream().toList()));
        var tags = new HashMap<>(previousFluidTags);
        tags.put(FluidTags.WATER, List.of(registry.wrapAsHolder(Fluids.WATER), registry.wrapAsHolder(Fluids.FLOWING_WATER)));
        registry.bindTags(tags);
    }

    @AfterAll static void restoreTags() { BuiltInRegistries.FLUID.bindTags(previousFluidTags); }

    private static final int SEA = 62;
    /** Parts of a block a mesh's heights are in. */
    private static final int UNIT = 16;

    private interface Depths { int at(int x, int z); }

    /** A sea {@link #SEA} high over ground {@code depths} blocks below it, or that much above where negative. */
    private static class Sea extends SurfaceGenerator {
        private final Depths depths;
        Sea(Depths depths) {
            super(1, SurfacePacketFixtures.biomes(), RandomSource.create(1));
            this.depths = depths;
        }
        @Override protected void ground(int x, int z, int[] out) {
            int depth = depths.at(x, z);
            out[0] = SEA - depth;
            out[1] = depth > 0 ? SEA : DRY;
        }
        @Override protected Surface surface(int x, int z, int h, int w, int slope) {
            return new Surface(SurfacePacketFixtures.biomes().getHolderOrThrow(Biomes.OCEAN), SAND, SAND, 0, 0, 0, 0, 0, false);
        }
        @Override public String id() { return "far_water_depth"; }
        @Override public int seaLevel() { return SEA; }
        @Override protected int shoreLevel() { return SEA; }
        @Override protected boolean emeralds(int maxGround) { return false; }
        private static final BlockState SAND = Blocks.SAND.defaultBlockState();

        FarColumn column(int level, int x, int z) {
            FarColumn out = new FarColumn();
            farColumnCompact(level, x, z, out);
            assertNotNull(out.packet);
            assertTrue(out.sections.isEmpty(), "sent as runs");
            return out;
        }
    }

    /** A river over flat ground {@code bed} high, that steps up by {@code up} blocks from {@link #SEA} at x {@code edge}. */
    private static final class Steps extends Sea {
        private final int bed, water, up, edge;
        Steps(int bed, int water, int up, int edge) { super((x, z) -> 1); this.bed = bed; this.water = water; this.up = up; this.edge = edge; }
        @Override protected void ground(int x, int z, int[] out) {
            out[0] = bed;
            out[1] = x < edge ? water : water + up;
        }
    }

    private static char[] drops(FarColumn column) {
        char[] drops = new char[256];
        for (int i = 0; i < 256; i++) drops[i] = (char) (column.drops[i] & 0xFFFF);
        return drops;
    }

    private static FarMesher.Side side(FarColumn column, LongOpenHashSet drawn) {
        return new FarMesher.Side(null, column.packet.bottom(), drops(column), column.packet, drawn, column.depths);
    }

    /** {@code sides} north, south, west, east, as {@link FarMesher.Side}. */
    private static FarMesher.Job job(int level, int x, int z, FarColumn column, FarMesher.Side[] sides, LongOpenHashSet drawn, int smoothFrom) throws Exception {
        int width = Far.width(level);
        return new FarMesher.Job(1, 1, level, 0, x * width, z * width, column.packet.bottom(), null, drops(column), sides, null, drawn, false,
                new FarLooks(), faces(), null, new float[] {.5f, 1, .8f, .8f, .6f, .6f}, new float[] {1, 1, 1, 1, 1, 1}, column.packet,
                smoothFrom, false, column.depths);
    }

    private static FarMesher.Built mesh(Sea sea, int level, int x, int z) throws Exception {
        FarMesher.Side[] sides = {side(sea.column(level, x, z - 1), null), side(sea.column(level, x, z + 1), null),
                side(sea.column(level, x - 1, z), null), side(sea.column(level, x + 1, z), null)};
        return FarMesher.build(job(level, x, z, sea.column(level, x, z), sides, null, Integer.MAX_VALUE));
    }

    @SuppressWarnings("unchecked") private static FarFaces faces() throws Exception {
        FarFaces result = new FarFaces();
        var field = FarFaces.class.getDeclaredField("faces");
        field.setAccessible(true);
        Map<BlockState, FarFaces.Face[]> cache = (Map<BlockState, FarFaces.Face[]>) field.get(result);
        for (var block : List.of(Blocks.SAND, Blocks.STONE, Blocks.DEEPSLATE, Blocks.BEDROCK, Blocks.WATER, Blocks.DIRT, Blocks.SANDSTONE)) {
            FarFaces.Face[] look = new FarFaces.Face[6];
            Arrays.fill(look, new FarFaces.Face(0, 0, 1, 1, block == Blocks.WATER ? 0x604070a0 : 0xff808080, -1));
            cache.put(block.defaultBlockState(), look);
        }
        return result;
    }

    /** The alpha each voxel column's water top is drawn with, or 0 where there is none. */
    private static int[] shades(FarMesher.Built built, int level) {
        int[] shades = new int[256];
        if (built.water() == null) return shades;
        var mesh = built.water().mesh();
        int stride = mesh.drawState().format().getVertexSize(), v = 1 << level;
        var bytes = mesh.vertexBuffer();
        for (int quad = 0; quad < mesh.drawState().vertexCount() / 4; quad++) {
            float x0 = Float.MAX_VALUE, x1 = -x0, z0 = x0, z1 = -x0, y0 = x0, y1 = -x0;
            int alpha = 0;
            for (int i = 0; i < 4; i++) {
                int at = bytes.position() + (quad * 4 + i) * stride;
                float x = bytes.getFloat(at), y = bytes.getFloat(at + 4), z = bytes.getFloat(at + 8);
                x0 = Math.min(x0, x); x1 = Math.max(x1, x); z0 = Math.min(z0, z); z1 = Math.max(z1, z); y0 = Math.min(y0, y); y1 = Math.max(y1, y);
                alpha = bytes.get(at + 15) & 0xFF;
            }
            if (y1 - y0 > 1e-3) continue;
            for (int cz = Math.round(z0 / v); cz < Math.round(z1 / v); cz++) for (int cx = Math.round(x0 / v); cx < Math.round(x1 / v); cx++)
                shades[cz << 4 | cx] = alpha;
        }
        return shades;
    }

    /** The height of each voxel column's highest solid top in 1/{@link #UNIT} blocks, times 256, and its light. */
    private static long[] floors(FarMesher.Built built, int bottom, int level) {
        long[] floors = new long[256];
        Arrays.fill(floors, Long.MIN_VALUE);
        int base = bottom * (16 << level) * UNIT, at = 0;
        int[] quads = built.quads();
        for (int group : FarMesher.STORED) for (int n = 0; n < built.counts()[group]; n++, at += 4) {
            int q = quads[at], x = q & 31, z = q >>> 5 & 31;
            if ((q >>> 10 & 7) != Direction.UP.get3DDataValue()) continue;
            long floor = (long) (base + quads[at + 1]) << 8 | q >>> 17 & 255;
            for (int cz = z; cz <= z + (quads[at + 2] & 0xFFFFF); cz++) for (int cx = x; cx <= x + (q >>> 13 & 15); cx++)
                floors[cz << 4 | cx] = Math.max(floors[cz << 4 | cx], floor);
        }
        return floors;
    }

    @Test void theSameWaterHasOneShadeAndOneFloorAtEveryLevel() throws Exception {
        for (int depth : new int[] {1, 2, 3, 5, 7, 9, 12, 17, 26, 40}) {
            Sea sea = new Sea((x, z) -> depth);
            for (int level = 0; level <= Far.MAX_LEVEL; level++) {
                FarMesher.Built built = mesh(sea, level, 1, -2);
                try {
                    String where = depth + " blocks of water at level " + level;
                    for (int shade : shades(built, level)) assertEquals(FarColumnMesh.waterDepthAlpha(depth), shade, where);
                    for (long floor : floors(built, sea.column(level, 1, -2).packet.bottom(), level)) {
                        // Under deeper water it may stand higher, where it makes no difference.
                        if (depth <= FarColumn.DEEPEST) assertEquals((SEA - depth + 1) * (long) UNIT, floor >> 8, 2, where + ": the floor's height");
                        else assertTrue(floor >> 8 <= (SEA - FarColumn.DEEPEST + 1) * (long) UNIT, where + ": the floor's height");
                        assertEquals(Math.max(0, 15 - depth), floor & 15, where + ": the light on the floor, as in blocks up close");
                    }
                } finally { built.free(); }
            }
        }
    }

    /** Where a river steps down, the water pouring over the edge stands in whole voxels over the lower one's own; its bed stays down. */
    @Test void waterPouringOverAStepLeavesTheRiverbedWhereItIs() throws Exception {
        int poured = 0;
        for (int level = 1; level <= 4; level++) {
            int voxel = 1 << level, width = Far.width(level);
            for (int phase = 0; phase < Math.min(voxel, 8); phase++) for (int depth : new int[] {1, 3, 5, 9, 14}) for (int up : new int[] {1, 2, 5}) {
                int water = SEA + phase, bed = water - depth;
                Steps river = new Steps(bed, water, up, width / 2);
                FarColumn column = river.column(level, 0, 0);
                var built = FarMesher.build(job(level, 0, 0, column, null, null, Integer.MAX_VALUE));
                try {
                    String where = "level " + level + ", bed " + bed + ", water " + water + " under " + (water + up);
                    long[] floors = floors(built, column.packet.bottom(), level);
                    for (int cell = 0; cell < 256; cell++) assertEquals((bed + 1) * (long) UNIT, floors[cell] >> 8, 2, where + ", voxel column " + (cell & 15));
                    int over = (Math.floorDiv(water + up, voxel) - Math.floorDiv(water, voxel)) * voxel;
                    if (over > 0) poured++;
                    int[] shades = shades(built, level);
                    assertEquals(FarColumnMesh.waterDepthAlpha(depth), shades[3], where);
                    assertEquals(FarColumnMesh.waterDepthAlpha(depth + over), shades[7], where + ": the shade where it pours goes by the water drawn there");
                    assertEquals(FarColumnMesh.waterDepthAlpha(depth + up), shades[12], where);
                } finally { built.free(); }
            }
        }
        assertTrue(poured > 100, poured + " with water pouring");
    }

    /** Smooth ground takes its corners from four columns: all eight round one are made again when its water's floor moves. */
    @Test void columnsAcrossACornerFollowTheFloorWhereTheGroundIsSmooth() throws Throwable {
        var game = FarRendererFixture.game(FarRendererFixture.emptyGame());
        var thread = FarRendererFixture.renderThread(Thread.currentThread());
        try {
            for (int level : new int[] {2, FarAtmosphere.FIRST_SMOOTH}) for (boolean water : new boolean[] {true, false}) {
                FarRenderer renderer = FarRendererFixture.renderer();
                FarRendererFixture.set(FarRenderer.class, renderer, "cruising", true);
                // Found by name alone: to list the renderer's methods would load its mixins too, which the game does not allow.
                var lookup = MethodHandles.privateLookupIn(FarRenderer.class, MethodHandles.lookup());
                var hand = lookup.findVirtual(FarRenderer.class, "hand", MethodType.methodType(void.class, FarRenderer.Column.class, LongOpenHashSet.class, boolean.class));
                var link = lookup.findVirtual(FarRenderer.class, "link", MethodType.methodType(void.class, FarRenderer.Column.class));
                @SuppressWarnings("unchecked") var columns = (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<FarRenderer.Column>) FarRendererFixture.get(renderer, "columns");
                @SuppressWarnings("unchecked") var places = (FarPlaces<FarRenderer.Column>) FarRendererFixture.get(renderer, "places");
                Sea sea = new Sea((x, z) -> water ? 5 : -5);
                for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
                    FarColumn made = sea.column(level, x, z);
                    FarRenderer.Column column = new FarRenderer.Column(Far.key(level, x, z), made.packet.bottom(), null, drops(made), made.depths, made.packet, false);
                    column.meshed = true;
                    column.drawnPick = -7;
                    columns.put(column.key, column);
                    places.add(column);
                    link.invoke(renderer, column);
                }
                hand.invoke(renderer, columns.get(Far.key(level, 0, 0)), new LongOpenHashSet(new long[] {CubeKey.pack(0, 200, 0)}), false);
                for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
                    boolean corner = x != 0 && z != 0, own = x == 0 && z == 0;
                    assertEquals(own || water && (!corner || level >= FarAtmosphere.FIRST_SMOOTH), columns.get(Far.key(level, x, z)).maskStale,
                            "level " + level + (water ? "" : " without water") + ", the column at " + x + ", " + z);
                }
            }
        } finally {
            FarRendererFixture.renderThread(thread);
            FarRendererFixture.game(game);
        }
    }

    /** Where two levels meet over a sloping floor, each side's shade is that of the depth there, and no step runs along the line. */
    @Test void aLagoonKeepsItsShadesWhereLevelsMeet() throws Exception {
        // From 1 to 30 blocks deep over 1500 blocks, whichever way the levels are laid.
        Sea sea = new Sea((x, z) -> 1 + Math.clamp((x + 2 * z) / 50, 0, 29));
        int steps = 0, most = 0;
        for (int level = 1; level < 5; level++) {
            int width = Far.width(level + 1);
            for (int at = 1; at * width < 700; at++) {
                FarMesher.Built fine = mesh(sea, level, 2 * at - 1, 0), coarse = mesh(sea, level + 1, at, 0);
                try {
                    int[] near = shades(fine, level), far = shades(coarse, level + 1);
                    for (int row = 0; row < 16; row++) {
                        int apart = Math.abs(near[row << 4 | 15] - far[row / 2 << 4]);
                        most = Math.max(most, apart);
                        steps++;
                    }
                } finally { fine.free(); coarse.free(); }
            }
        }
        assertEquals(16 * (10 + 5 + 2 + 1), steps);
        // A block of depth is up to 14 of 255 in the shallowest water, and voxel columns next to each other are a block apart at most here.
        assertTrue(most <= FarColumnMesh.waterDepthAlpha(2) - FarColumnMesh.waterDepthAlpha(1), "a step of " + most + " where two levels meet");
    }

    /** Ground under water at its true height leaves no gap and no double wall between voxel columns, in a column and across its edges. */
    @Test void theFloorIsClosedWhereverItsNeighboursStand() throws Exception {
        var random = new java.util.SplittableRandom(7);
        int checked = 0, across = 0;
        for (int round = 0; round < 60; round++) {
            int level = 1 + round % 5, roughness = new int[] {3, 12, 60, 320}[round % 4], salt = random.nextInt();
            // Smooth slopes, pits, land standing out of the water, and trenches too deep for a byte.
            Sea sea = new Sea((x, z) -> {
                long hash = (Math.floorDiv(x, 3) * 73428767L ^ Math.floorDiv(z, 3) * 912931L ^ salt) * 0x9E3779B97F4A7C15L;
                return (int) Math.floorMod(hash >>> 40, (long) roughness) - roughness / 6 + 1;
            });
            // Each of two columns side by side, and the same with the second's water going by voxels: cubes drawn in it
            // (far above, so that they hide nothing), or no depths said.
            int kind = round / 5 % 3;
            FarColumn a = sea.column(level, 0, 0), b = sea.column(level, 1, 0), c = sea.column(level, 0, 1);
            LongOpenHashSet drawn = kind == 1 ? new LongOpenHashSet(new long[] {CubeKey.pack(Far.width(level) / 16, 200, 0)}) : null;
            if (kind == 2) b.depths = null;
            var builtA = FarMesher.build(job(level, 0, 0, a, new FarMesher.Side[] {null, side(c, null), null, side(b, drawn)}, null, Integer.MAX_VALUE));
            var builtB = FarMesher.build(job(level, 1, 0, b, new FarMesher.Side[] {null, null, side(a, null), null}, drawn, Integer.MAX_VALUE));
            var builtC = FarMesher.build(job(level, 0, 1, c, new FarMesher.Side[] {side(a, null), null, null, null}, null, Integer.MAX_VALUE));
            try {
                long[] ofA = floors(builtA, a.packet.bottom(), level), ofB = floors(builtB, b.packet.bottom(), level), ofC = floors(builtC, c.packet.bottom(), level);
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int cell = z << 4 | x;
                    if (x < 15) { closed(builtA, a, level, x, z, Direction.EAST, ofA[cell], ofA[cell + 1]); closed(builtA, a, level, x + 1, z, Direction.WEST, ofA[cell + 1], ofA[cell]); }
                    if (z < 15) { closed(builtA, a, level, x, z, Direction.SOUTH, ofA[cell], ofA[cell + 16]); closed(builtA, a, level, x, z + 1, Direction.NORTH, ofA[cell + 16], ofA[cell]); }
                    checked++;
                }
                for (int i = 0; i < 16; i++) {
                    closed(builtA, a, level, 15, i, Direction.EAST, ofA[i << 4 | 15], ofB[i << 4]);
                    closed(builtB, b, level, 0, i, Direction.WEST, ofB[i << 4], ofA[i << 4 | 15]);
                    closed(builtA, a, level, i, 15, Direction.SOUTH, ofA[15 << 4 | i], ofC[i]);
                    closed(builtC, c, level, i, 0, Direction.NORTH, ofC[i], ofA[15 << 4 | i]);
                    across++;
                }
            } finally { builtA.free(); builtB.free(); builtC.free(); }
        }
        assertEquals(60 * 256, checked);
        assertEquals(60 * 16, across);
    }

    /** A voxel column's side is drawn once all the way from the top next to it up to its own, if that is lower. */
    private static void closed(FarMesher.Built built, FarColumn column, int level, int x, int z, Direction side, long own, long next) {
        int from = (int) (next >> 8), to = (int) (own >> 8);
        if (from >= to) return;
        int base = column.packet.bottom() * (16 << level) * UNIT, at = 0;
        int plane = (side.getAxis() == Direction.Axis.X ? x : z) + (side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1 : 0);
        int along = side.getAxis() == Direction.Axis.X ? z : x;
        byte[] times = new byte[to - from];
        int[] quads = built.quads();
        for (int group : FarMesher.STORED) for (int n = 0; n < built.counts()[group]; n++, at += 4) {
            // Walls for seams against other levels are not drawn where the next column of the same level is there.
            if (group >= FarMesher.FIRST_WALL) continue;
            int q = quads[at], qx = q & 31, qz = q >>> 5 & 31, width = (q >>> 13 & 15) + 1;
            if ((q >>> 10 & 7) != side.get3DDataValue() || (side.getAxis() == Direction.Axis.X ? qx : qz) != plane) continue;
            int first = side.getAxis() == Direction.Axis.X ? qz : qx;
            if (along < first || along >= first + width) continue;
            int low = base + quads[at + 1], high = low + (quads[at + 2] & 0xFFFFF);
            for (int y = Math.max(low, from); y < Math.min(high, to); y++) times[y - from]++;
        }
        for (int i = 0; i < times.length; i++) if (times[i] != 1)
            fail("level " + level + " voxel column " + x + ", " + z + " toward " + side + " is " + (times[i] == 0 ? "open" : "drawn " + times[i] + " times")
                    + " at " + (from + i) / (double) UNIT + ", between " + from / (double) UNIT + " and " + to / (double) UNIT);
    }

    /** Ground built up or dug out since, cubes drawn up close, and columns from a server that does not say: all go by their voxels as before. */
    @Test void whereTheDepthIsNotThatOfTheVoxelsTheVoxelsAreGoneBy() throws Exception {
        int level = 3;
        Sea sea = new Sea((x, z) -> 2);
        FarColumn said = sea.column(level, 0, 0), wrong = sea.column(level, 0, 0), not = sea.column(level, 0, 0);
        Arrays.fill(wrong.depths, (byte) 90);
        not.depths = null;
        var right = FarMesher.build(job(level, 0, 0, said, null, null, Integer.MAX_VALUE));
        var far = FarMesher.build(job(level, 0, 0, wrong, null, null, Integer.MAX_VALUE));
        var without = FarMesher.build(job(level, 0, 0, not, null, null, Integer.MAX_VALUE));
        var drawn = FarMesher.build(job(level, 0, 0, said, null, new LongOpenHashSet(new long[] {CubeKey.pack(0, 200, 0)}), Integer.MAX_VALUE));
        try {
            int bottom = said.packet.bottom();
            long[] voxels = floors(without, bottom, level);
            assertTrue(voxels[0] >> 8 < (SEA - 2 + 1) * (long) UNIT - UNIT, "the voxels' floor is too low");
            assertArrayEquals(voxels, floors(far, bottom, level));
            assertArrayEquals(voxels, floors(drawn, bottom, level));
            assertArrayEquals(shades(without, level), shades(far, level));
            assertNotEquals(voxels[0], floors(right, bottom, level)[0]);
            assertEquals(FarColumnMesh.waterDepthAlpha(2), shades(drawn, level)[0], "the shade still goes by the true depth");
        } finally { right.free(); far.free(); without.free(); drawn.free(); }
        // A bed raised to two blocks under deep water leaves the voxels water, and its depth is known to the server alone.
        for (int coarse = 1; coarse <= 4; coarse++) {
            FarColumn deep = new Sea((x, z) -> 30).column(coarse, 0, 0), raised = new Sea((x, z) -> 30).column(coarse, 0, 0);
            Arrays.fill(raised.depths, (byte) 2);
            var cubes = new LongOpenHashSet(new long[] {CubeKey.pack(0, 200, 0)});
            var before = FarMesher.build(job(coarse, 0, 0, deep, null, cubes, Integer.MAX_VALUE));
            var after = FarMesher.build(job(coarse, 0, 0, raised, null, cubes, Integer.MAX_VALUE));
            try {
                assertEquals(FarColumnMesh.waterDepthAlpha(2), shades(after, coarse)[0], "level " + coarse);
                assertArrayEquals(floors(before, deep.packet.bottom(), coarse), floors(after, deep.packet.bottom(), coarse), "the floor stays where its voxels are, and closed");
            } finally { before.free(); after.free(); }
        }
    }

    /** One blue for the whole of a flat sea costs one face, and shades run in whole blocks that only grow with depth. */
    @Test void shadesRunFineAndStillMerge() throws Exception {
        FarMesher.Built built = mesh(new Sea((x, z) -> 200), 5, 0, 0);
        try { assertEquals(4, built.water().mesh().drawState().vertexCount()); } finally { built.free(); }
        for (int depth = 1; depth <= 32; depth++) {
            int step = FarColumnMesh.waterDepthAlpha(depth) - FarColumnMesh.waterDepthAlpha(depth - 1);
            assertTrue(step >= 0 && (depth < 3 || step <= 10), "from " + (depth - 1) + " to " + depth + " blocks: " + step);
            // What the shader reads back (see chunks3_water.fsh) is the depth, to within its step.
            double read = Math.pow(Math.clamp((FarColumnMesh.waterDepthAlpha(depth) / 255.0 - 0.69) / 0.30, 0, 1), 2) * 32;
            assertEquals(depth, read, depth < 10 ? 0.35 : depth < 20 ? 1.5 : 3.6);
        }
        assertEquals(FarColumnMesh.waterDepthAlpha(32), FarColumnMesh.waterDepthAlpha(5000));
    }

    /** Smooth ground, as on a fast flight, takes the true floor too. */
    @Test void smoothGroundStandsOnTheTrueFloorToo() throws Exception {
        for (int level = 5; level <= 7; level++) {
            FarColumn column = new Sea((x, z) -> 6).column(level, 0, 0);
            FarMesher.Side side = side(column, null);
            var job = job(level, 0, 0, column, new FarMesher.Side[] {side, side, side, side}, null, 5);
            var built = FarMesher.build(job);
            try {
                assertNotNull(built.grid());
                int centre = (8 * FarMesher.POINTS + 8) * 4;
                assertEquals((SEA - 6 + 1) * 256 - column.packet.bottom() * (16 << level) * 256, built.grid()[centre], 1);
            } finally { built.free(); }
        }
    }
}
