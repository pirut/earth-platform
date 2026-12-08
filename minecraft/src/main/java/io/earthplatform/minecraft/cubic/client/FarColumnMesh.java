package io.earthplatform.minecraft.cubic.client;

import static io.earthplatform.minecraft.cubic.client.FarMesher.COARSE_WATER_ALPHA;
import static io.earthplatform.minecraft.cubic.client.FarMesher.COVER_FROM;
import static io.earthplatform.minecraft.cubic.client.FarMesher.DIRECTIONS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.FIRST_WALL;
import static io.earthplatform.minecraft.cubic.client.FarMesher.GROUND;
import static io.earthplatform.minecraft.cubic.client.FarMesher.GROUPS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.LOOK_MASK;
import static io.earthplatform.minecraft.cubic.client.FarMesher.SEAM_DEPTH;
import static io.earthplatform.minecraft.cubic.client.FarMesher.STORED;
import static io.earthplatform.minecraft.cubic.client.FarMesher.TEXTURED_WATER_LEVELS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.UNIT;
import static io.earthplatform.minecraft.cubic.client.FarMesher.WALL_DEPTH;
import static io.earthplatform.minecraft.cubic.client.FarMesher.at;
import static io.earthplatform.minecraft.cubic.client.FarMesher.evenCover;
import static io.earthplatform.minecraft.cubic.client.FarMesher.foliage;
import static io.earthplatform.minecraft.cubic.client.FarMesher.groundRow;
import static io.earthplatform.minecraft.cubic.client.FarMesher.hides;
import static io.earthplatform.minecraft.cubic.client.FarMesher.match;
import static io.earthplatform.minecraft.cubic.client.FarMesher.multiply;
import static io.earthplatform.minecraft.cubic.client.FarMesher.quad;
import static io.earthplatform.minecraft.cubic.client.FarMesher.seeThrough;
import static io.earthplatform.minecraft.cubic.client.FarMesher.shade;
import static io.earthplatform.minecraft.cubic.client.FarMesher.side;
import static io.earthplatform.minecraft.cubic.client.FarMesher.sideSurfaces;
import static io.earthplatform.minecraft.cubic.client.FarMesher.sideTops;
import static io.earthplatform.minecraft.cubic.client.FarMesher.smooth;
import static io.earthplatform.minecraft.cubic.client.FarMesher.stack;
import static io.earthplatform.minecraft.cubic.client.FarMesher.surface;
import static io.earthplatform.minecraft.cubic.client.FarMesher.tops;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.earthplatform.minecraft.cubic.client.FarMesher.Built;
import io.earthplatform.minecraft.cubic.client.FarMesher.Job;
import io.earthplatform.minecraft.cubic.client.FarMesher.Part;
import io.earthplatform.minecraft.cubic.client.FarMesher.Piece;
import io.earthplatform.minecraft.cubic.client.FarMesher.Side;
import io.earthplatform.minecraft.cubic.client.FarMesher.WaterLook;
import io.earthplatform.minecraft.cubic.far.Far;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Meshes one far column for {@link FarMesher#build}: reads the column's voxels, collects their
 * visible faces (merged through {@link FarFaceMerger}, or as smooth ground through {@link FarSmoothGround}), packs
 * the opaque ones into face groups and draws water into its own block-format meshes.
 * {@link FarRenderer}'s far mesher threads make one per {@link FarMesher.Job} and drop it once
 * its {@link FarMesher.Built} is returned.
 */
final class FarColumnMesh {
    final Job job;
    final int v, voxel;
    /** Near-cube masks belong to this job only; its drawn snapshot never changes while it meshes. */
    @Nullable final FarCoverage coverage;
    final int[] tops;
    final int[][] sideTops;
    /** The height of what stands highest along each side of the next columns (see {@link FarMesher#sideSurfaces}). */
    final int[][] sideSurfaces;
    final float[] surface;
    /** Each voxel column's ground slope as a {@link FarMesher#normalCode}. */
    final int[] normals;
    /** Ground top heights (this column and cardinal neighbours) shared by slope normals and downhill seam closure. */
    final FarMesher.GroundHeights groundHeights;
    /** Each voxel column's highest ground row (not water or trees), or -1. */
    final int[] groundRows = new int[256];
    /** Downhill-seam extended ground top heights (18 x 18 matching {@link #groundHeights}), or null if none extended. */
    @Nullable final int[] extendedTops;
    /** What each voxel column's ground shows on top and on its step risers (see {@link FarMesher#evenCover}), or null for its own block. */
    @Nullable final BlockState[] cover;
    final FarFaceMerger opaqueFlat = new FarFaceMerger(), waterFlat = new FarFaceMerger();
    /** Side face pieces by direction (north, south, west, east) and voxel column. */
    @SuppressWarnings("unchecked") final List<Piece>[][] pieces = new List[4][256];
    @Nullable ByteBufferBuilder waterMemory;
    @Nullable BufferBuilder water;
    /** Water's own walls, north, south, west, east: water faces the next column's water hides, drawn when that column is not. */
    final ByteBufferBuilder[] wallMemory = new ByteBufferBuilder[4];
    final BufferBuilder[] waterWalls = new BufferBuilder[4];
    /** Water shows its texture only near by: drawn face by face, textured oceans would cost far more faces than merged flat ones. */
    final boolean texturedWater;
    /** The looks this thread asked for last (see {@link FarLooks.Recent}). */
    private final FarLooks.Recent recent;

    FarColumnMesh(Job job) {
        boolean smooth = smooth(job);
        boolean hasDrawn = job.drawn() != null && !job.drawn().isEmpty();
        // Match FarMesher.buildPrepared: smooth ground, near-cube masking and packet edit overlays
        // materialize dense sections up front so surface(), groundRow() and meshing stay exact.
        if (smooth || job.packet() != null && (hasDrawn || job.packet().editCount() != 0)) {
            job = job.dense();
        }
        this.job = job;
        recent = FarLooks.Recent.of(job.looks(), job.faces());
        texturedWater = job.textured() && job.level() <= TEXTURED_WATER_LEVELS;
        v = 1 << job.level();
        voxel = v * UNIT;
        coverage = FarMesher.CACHE_COVERAGE && hasDrawn
                ? new FarCoverage(job.level(), job.x0(), job.z0(), job.bottom(),
                job.height(), job.drops(), job.sides(), job.drawn()) : null;
        tops = tops(job);
        sideTops = sideTops(job);
        sideSurfaces = sideSurfaces(job);
        surface = surface(job, v);
        for (int cell = 0; cell < 256; cell++) groundRows[cell] = groundRow(job, cell & 15, cell >> 4);
        groundHeights = FarMesher.groundHeights(job, voxel, groundRows);
        normals = FarMesher.normals(groundHeights, voxel);
        cover = job.level() >= COVER_FROM ? evenCover(job, groundRows) : null;
        extendedTops = !smooth && hasDrawn ? computeExtendedTops() : null;
    }

    Built build() {
        try {
            return buildParts();
        } catch (Throwable failure) {
            // The water's vertex memory is off the heap: a mesh that throws part way must not leave it behind.
            if (waterMemory != null) waterMemory.close();
            for (ByteBufferBuilder each : wallMemory) if (each != null) each.close();
            throw failure;
        }
    }

    private Built buildParts() {
        // The ground is drawn as one smooth surface rather than voxels, so only water is meshed voxel by voxel.
        // Trees are part of that surface: a leaf voxel this far out is 32 blocks or more, and as a box it floated over the slope.
        boolean smooth = smooth(job);
        if (job.packet() != null) {
            // Smooth jobs, near-cube masks and edit overlays were densified in the constructor above.
            java.util.BitSet candidates = FarRunCandidates.make(job.packet());
            for (int bit = candidates.nextSetBit(0); bit >= 0; bit = candidates.nextSetBit(bit + 1)) {
                int cell = bit & 255, row = bit >>> 8, x = cell & 15, z = cell >> 4;
                BlockState state = job.packet().block(x, row, z);
                if (state.isAir()) continue;
                voxel(state, x, row, z);
            }
        } else {
            LevelChunkSection[] sections = job.sections();
            for (int si = 0; si < sections.length; si++) {
                LevelChunkSection section = sections[si];
                if (section == null || section.hasOnlyAir()) continue;
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (state.isAir() || smooth && !seeThrough(state)) continue;
                    int vy = si * 16 + y;
                    if (drawn(x, vy, z)) continue;
                    voxel(state, x, vy, z);
                }
            }
        }
        if (!smooth) emitBottomCap();
        IntArrayList[] groups = new IntArrayList[GROUPS];
        for (int g = 0; g < GROUPS; g++) groups[g] = new IntArrayList();
        int[] grid = null, colours = null;
        if (smooth) {
            grid = new FarSmoothGround(this).emit(groups);
        } else {
            opaqueFlat.emitQuads(this, groups);
            emitSides(groups);
            if (FarShaders.GRADIENT_ON && job.level() >= FarShaders.GRADIENT_FROM) colours = colours();
        }
        waterFlat.emitWater(this);
        int total = 0;
        int[] counts = new int[GROUPS];
        for (int g = 0; g < GROUPS; g++) { counts[g] = groups[g].size() / 4; total += groups[g].size(); }
        int[] quads = new int[total];
        int at = 0;
        for (int g : STORED) { groups[g].getElements(0, quads, at, groups[g].size()); at += groups[g].size(); }
        Part waterPart = part(water, waterMemory);
        Part[] wallParts = new Part[4];
        for (int wall = 0; wall < 4; wall++) wallParts[wall] = part(waterWalls[wall], wallMemory[wall]);
        return new Built(job.key(), job.version(), quads, counts, grid, colours, waterPart, wallParts);
    }

    /** The ints of {@link #colours}: 18 x 18 voxel columns, two to an int and eight to a texel. */
    static final int COLOUR_INTS = 164;
    /** Marks a voxel column topped by leaves: leaves and ground do not blend into each other. */
    private static final int LEAVES = 1 << 15;

    /**
     * The colour of what tops each voxel column (water aside), from one voxel column past each edge: this column's
     * and the facing edges of the columns around it, so colours blend across column edges as within them
     * (see {@code earth_gradient} in {@link FarShaders}). A column not here yet lends this one's edge. Each is 16
     * bits, five each of red, green and blue under {@link #LEAVES}; null when all are one colour, which blends into nothing.
     */
    @Nullable int[] colours() {
        int[] grid = new int[18 * 18];
        boolean[] known = new boolean[18 * 18];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = z * 16 + x;
            int row = job.packet() == null ? FarMesher.top(job.sections(), x, z, true)
                    : job.packet().top(cell, state -> !state.isAir() && !seeThrough(state));
            BlockState state = at(job, x, row, z);
            Holder<Biome> biome = row < 0 ? null : FarMesher.biome(job, x, row, z);
            grid[(z + 1) * 18 + x + 1] = colour(row == groundRows[cell] ? cover(cell, state) : state, biome);
            known[(z + 1) * 18 + x + 1] = true;
        }
        for (int cz = -1; cz <= 16; cz++) for (int cx = -1; cx <= 16; cx++) {
            boolean insideX = cx >= 0 && cx < 16, insideZ = cz >= 0 && cz < 16;
            if (insideX && insideZ) continue;
            Side next = insideX || insideZ ? (job.sides() == null ? null : job.sides()[side(cx, cz)])
                    : job.diagonals() == null ? null : job.diagonals()[(cz < 0 ? 0 : 2) + (cx < 0 ? 0 : 1)];
            if (next == null || next.sections() == null && next.packet() == null) continue;
            int x = cx & 15, z = cz & 15, row;
            BlockState state;
            Holder<Biome> biome = null;
            if (next.packet() != null) {
                row = next.packet().top(z * 16 + x, each -> !each.isAir() && !seeThrough(each));
                state = row < 0 ? GROUND : next.packet().block(x, row, z);
                if (row >= 0) biome = next.packet().biome(x, z);
            } else {
                row = FarMesher.top(next.sections(), x, z, true);
                state = at(next.sections(), row, x, z);
                if (row >= 0) biome = next.sections()[row >> 4].getBiomes().get(x >> 2, (row & 15) >> 2, z >> 2);
            }
            grid[(cz + 1) * 18 + cx + 1] = colour(state, biome);
            known[(cz + 1) * 18 + cx + 1] = true;
        }
        for (int cz = -1; cz <= 16; cz++) for (int cx = -1; cx <= 16; cx++) {
            int at = (cz + 1) * 18 + cx + 1;
            if (!known[at]) grid[at] = grid[(Mth.clamp(cz, 0, 15) + 1) * 18 + Mth.clamp(cx, 0, 15) + 1];
        }
        int[] packed = new int[COLOUR_INTS];
        boolean even = true;
        for (int at = 0; at < grid.length; at++) {
            even &= grid[at] == grid[0];
            packed[at >> 1] |= grid[at] << (at & 1) * 16;
        }
        return even ? null : packed;
    }

    /** The block and biome {@link #colour} was last asked for: next-door voxel columns mostly share both. */
    @Nullable private BlockState colouredState;
    @Nullable private Holder<Biome> colouredBiome;
    private int coloured;

    private int colour(BlockState state, @Nullable Holder<Biome> biome) {
        if (state == colouredState && biome == colouredBiome) return coloured;
        FarFaces.Face face = job.faces().face(state, Direction.UP);
        int rgb = multiply(face.rgb(), job.faces().tint(state, biome, face));
        coloured = (rgb >> 19 & 31) << 10 | (rgb >> 11 & 31) << 5 | rgb >> 3 & 31 | (state.is(net.minecraft.tags.BlockTags.LEAVES) ? LEAVES : 0);
        colouredState = state;
        colouredBiome = biome;
        return coloured;
    }

    @Nullable private static Part part(@Nullable BufferBuilder builder, @Nullable ByteBufferBuilder memory) {
        if (builder == null) return null;
        MeshData mesh = builder.build();
        if (mesh == null) { memory.close(); return null; }
        return new Part(mesh, memory);
    }

    /**
     * Closes the top of the implicit {@link FarMesher#GROUND} at {@code vy = -1} wherever an air or
     * water opening or a near-drawn cube reaches the column's base, so cave mouths cannot open into
     * the sky below the column.
     */
    private void emitBottomCap() {
        if (job.height() == 0) return;
        long look = -1L;
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            if (drawn(x, -1, z)) continue;
            if (!drawn(x, 0, z) && hides(GROUND, at(job, x, 0, z), Direction.UP)) continue;
            if (look < 0) look = (long) recent.id(GROUND, Direction.UP, null, job.textured()) << 8;
            opaqueFlat.add(Direction.UP, x, -1, z, -job.drops()[z * 16 + x], look);
        }
    }

    private void voxel(BlockState state, int x, int vy, int z) {
        int cell = z * 16 + x, drop = job.drops()[cell];
        boolean liquid = seeThrough(state);
        // Under water, sky light fades a level per block of water above, as it does near by.
        int sky = liquid ? 15 : Mth.clamp(15 - (int) (surface[cell] - ((vy + 1) * voxel - drop) / (float) UNIT), 0, 15);
        int bottom = vy * voxel - drop, top = bottom + Math.round(voxel * Far.fill(state));
        if (!liquid && vy == groundRows[cell] && extendedTops != null) {
            int ext = extendedTops[(z + 1) * 18 + x + 1];
            if (ext > top) top = ext;
        }
        int seamTop = groundRows[cell] >= 0 ? groundRows[cell] : tops[cell];
        Holder<Biome> biome = null;
        for (Direction direction : DIRECTIONS) {
            if (direction.getAxis() == Direction.Axis.Y) {
                int ny = vy + direction.getStepY();
                BlockState neighbour = at(job, x, ny, z);
                if (drawn(x, ny, z)) {
                    if (liquid && seeThrough(neighbour) || vy < seamTop - SEAM_DEPTH) continue;
                } else if (hides(state, neighbour, direction)) continue;
                if (biome == null) biome = FarMesher.biome(job,x,vy,z);
                int height = direction == Direction.UP ? top : bottom;
                BlockState shown = direction == Direction.UP && vy == groundRows[cell] ? cover(cell, state) : state;
                if (!liquid) opaqueFlat.add(direction, x, vy, z, height, look(shown, biome, direction, sky, cell));
                else if (!texturedWater) waterFlat.add(direction, x, vy, z, height, waterLook(state, biome, direction));
                else waterFace(water(), state, biome, direction, x, z, height, 0);
                continue;
            }
            int nx = x + direction.getStepX(), nz = z + direction.getStepZ(), wall = side(nx, nz);
            int neighbourDrop = FarMesher.drop(job.drops(), job.sides(), nx, nz);
            if (top <= bottom) continue;
            int nbAt = (nz + 1) * 18 + nx + 1;
            int nbExtTop = extendedTops != null ? extendedTops[nbAt] : Integer.MIN_VALUE;
            int nbOrigTop = nbExtTop != Integer.MIN_VALUE ? groundHeights.height()[nbAt] : Integer.MIN_VALUE;
            // Our face spans [bottom, top), which meets every neighbour row overlapping that range
            // (normally 1-2 rows, or more when top was extended up to a near-cube floor seam).
            int firstRow = Math.floorDiv(bottom + neighbourDrop, voxel);
            int lastRow = Math.floorDiv(top - 1 + neighbourDrop, voxel);
            for (int row = firstRow; row <= lastRow; row++) {
                int from = Math.max(bottom, row * voxel - neighbourDrop);
                int to = Math.min(top, (row + 1) * voxel - neighbourDrop);
                if (to <= from) continue;
                BlockState neighbour = at(job, nx, row, nz);
                if (nbExtTop > nbOrigTop && from < nbExtTop && to > nbOrigTop && neighbour.isAir()) {
                    assert from >= nbOrigTop;
                    int hiddenTo = Math.min(to, nbExtTop);
                    biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid, sky, seamTop, from, hiddenTo, neighbour, true);
                    if (hiddenTo < to) {
                        biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid, sky, seamTop, hiddenTo, to, neighbour, false);
                    }
                } else {
                    biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid, sky, seamTop, from, to, neighbour, false);
                }
            }
        }
    }

    @Nullable private Holder<Biome> emitSideSlice(BlockState state, @Nullable Holder<Biome> biome, Direction direction,
            int x, int vy, int z, int cell, int nx, int row, int nz, int wall, boolean liquid, int sky, int seamTop,
            int from, int to, BlockState neighbour, boolean extendedSolid) {
        int group;
        if (!extendedSolid && drawn(nx, row, nz)) {
            // The cubes there are drawn up close; water carries on into theirs without a wall.
            if (liquid && seeThrough(neighbour) || vy < seamTop - SEAM_DEPTH) return biome;
            group = direction.get3DDataValue();
        } else if (extendedSolid || hides(state, neighbour, direction)) {
            if (wall < 0) return biome;
            if (liquid) {
                // Where a coarser or finer level's water meets this, at a slightly different
                // height, a wall of water closes the slit that showed the dark bed below.
                if (vy < tops[cell] - WALL_DEPTH) return biome;
                // It reaches only as far below what stands beside as the two differ, as the
                // other level's surface there lies near both: a level lake gets no wall at
                // all. Far off the depth buffer can't hide one under the other level's
                // water, and it showed as a line across the lake.
                int beside = sideSurfaces[wall][wall < 2 ? x : z], low = from;
                if (beside != Integer.MIN_VALUE) {
                    int own = Math.round(surface[cell] * UNIT);
                    low = Math.max(from, Math.min(own, beside) - Math.abs(own - beside));
                }
                if (to <= low) return biome;
                if (biome == null) biome = FarMesher.biome(job, x, vy, z);
                waterFace(waterWall(wall), state, biome, direction, x, z, low, to - low);
                return biome;
            }
            if (vy < sideTops[wall][wall < 2 ? x : z] - WALL_DEPTH) return biome;
            group = FIRST_WALL + wall;
        } else group = direction.get3DDataValue();
        if (biome == null) biome = FarMesher.biome(job, x, vy, z);
        if (liquid) waterFace(water(), state, biome, direction, x, z, from, to - from);
        else {
            int index = direction.get3DDataValue() - 2;
            // The ground's own step risers look like the ground's top, so a gentle slope of
            // voxel stairs reads as one surface rather than stripes of top and side texture.
            List<Piece> list = pieces[index][cell];
            if (list == null) list = pieces[index][cell] = new ArrayList<>(2);
            boolean ground = vy == groundRows[cell];
            list.add(new Piece(from, to, look(ground ? cover(cell, state) : state, biome, ground ? Direction.UP : direction, sky, cell), group));
        }
        return biome;
    }

    private BlockState cover(int cell, BlockState own) {
        return cover == null || cover[cell] == null ? own : cover[cell];
    }

    private boolean drawn(int x, int vy, int z) {
        return coverage == null ? FarMesher.drawn(job, x, vy, z) : coverage.drawn(x, vy, z);
    }

    private boolean cubeDrawn(int x, int cy, int z) {
        return coverage == null ? FarMesher.cubeDrawn(job, x, cy, z) : coverage.cubeDrawn(x, cy, z);
    }

    private boolean anyCubeDrawn(int x, int cy, int z) {
        return coverage == null ? FarMesher.anyCubeDrawn(job, x, cy, z) : coverage.anyCubeDrawn(x, cy, z);
    }

    private static boolean isIce(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE) || state.is(Blocks.FROSTED_ICE);
    }

    @Nullable private int[] computeExtendedTops() {
        int[] ext = new int[18 * 18];
        Arrays.fill(ext, Integer.MIN_VALUE);
        boolean any = false;
        long ownCeiling = (long) job.height() * voxel;
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = z * 16 + x, gy = groundRows[cell];
            if (gy < 0 || drawn(x, gy, z)) continue;
            int at = (z + 1) * 18 + x + 1, origTop = groundHeights.height()[at];
            int top = downhillSeamTop(x, gy, z, at(job, x, gy, z), job.drops()[cell], origTop, ownCeiling, -1, null);
            if (top > origTop) { ext[at] = top; any = true; }
        }
        Side[] sides = job.sides();
        for (int wall = 0; wall < 4 && sides != null; wall++) {
            Side next = sides[wall];
            if (next == null || next.sections() == null && next.packet() == null || next.drops() == null) continue;
            LongOpenHashSet sideDrawn = next.drawn();
            if (sideDrawn == null || sideDrawn.isEmpty()) continue;
            int sideRows = next.height();
            if (FarMesher.smooth(job.level(), job.smoothFrom(), next.bottom(), sideRows, sideDrawn)) continue;
            int rowShift = (next.bottom() - job.bottom()) * 16;
            long sideCeiling = (long) (sideRows + rowShift) * voxel;
            for (int along = 0; along < 16; along++) {
                int nx = wall == 2 ? -1 : wall == 3 ? 16 : along;
                int nz = wall == 0 ? -1 : wall == 1 ? 16 : along;
                int sx = nx & 15, sz = nz & 15;
                int sideRow = FarMesher.groundRow(next, sx, sz);
                if (sideRow < 0) continue;
                int sideDrop = next.drops()[sz * 16 + sx];
                if (FarMesher.drawn(sideDrawn, job.level(), job.x0(), job.z0(), next.bottom(), nx, sideRow, nz, sideDrop)) continue;
                int gy = sideRow + rowShift;
                int at = (nz + 1) * 18 + nx + 1, origTop = groundHeights.height()[at];
                int top = downhillSeamTop(nx, gy, nz, at(job, nx, gy, nz), sideDrop, origTop, sideCeiling, wall, next);
                if (top > origTop) { ext[at] = top; any = true; }
            }
        }
        return any ? ext : null;
    }

    /**
     * Closes the downhill horizontal slit below the lowest loaded near-cube floor {@code y_floor}
     * (#264): when a dry, non-ice ground surface voxel sits immediately below a fully drawn near
     * cube with zero drawn coverage in its own cube row, its sampled top strictly below
     * {@code y_floor} within both the voxel and block gap limits, air in every overlapped row above
     * it, and a non-cliff uphill cardinal neighbour rising to or above {@code y_floor} with near
     * coverage at {@code topCy + 1}, extend the far top strictly up to {@code y_floor} (never above
     * {@code y_floor} or the column ceiling).
     */
    private int downhillSeamTop(int x, int vy, int z, BlockState state, int drop, int top,
                                long columnCeiling, int sideWall, @Nullable Side side) {
        if (!state.getFluidState().isEmpty() || isIce(state)) return top;
        long baseY256 = (long) job.bottom() * (16L * voxel);
        long worldTop256 = baseY256 + top;
        int topCy = (int) Math.floorDiv(worldTop256, 16L * UNIT);
        boolean cellAnyDrawn = side == null ? anyCubeDrawn(x, topCy, z)
                : FarMesher.anyCubeDrawn(side.drawn(), job.level(), job.x0(), job.z0(), x, topCy, z);
        boolean aboveFullDrawn = side == null ? cubeDrawn(x, topCy + 1, z)
                : FarMesher.cubeDrawn(side.drawn(), job.level(), job.x0(), job.z0(), x, topCy + 1, z);
        if (cellAnyDrawn || !aboveFullDrawn) return top;
        long yFloor256 = (topCy + 1L) * (16L * UNIT);
        long gap = yFloor256 - worldTop256;
        long maxGap = Math.min(2L * voxel, 4L * UNIT);
        if (gap <= 0 || gap > maxGap) return top;
        long yFloorRel = yFloor256 - baseY256;
        if (yFloorRel > columnCeiling) return top;
        int lastRow = Math.floorDiv(top + (int) gap - 1 + drop, voxel);
        for (int r = vy + 1; r <= lastRow; r++) {
            if (!at(job, x, r, z).isAir()) return top;
        }
        long maxRise = Math.min(3L * voxel, 12L * UNIT);
        long midpointLimit = Math.min(voxel, 2L * UNIT);
        int[] heights = groundHeights.height();
        boolean[] known = groundHeights.known();
        boolean uphill = false;
        for (int dir = 0; dir < 4; dir++) {
            int dx = dir == 2 ? -1 : dir == 3 ? 1 : 0;
            int dz = dir == 0 ? -1 : dir == 1 ? 1 : 0;
            int nx = x + dx, nz = z + dz;
            int nb;
            if (nx >= -1 && nx <= 16 && nz >= -1 && nz <= 16) {
                int nAt = (nz + 1) * 18 + nx + 1;
                if (!known[nAt]) continue;
                nb = heights[nAt];
            } else if (side != null && dir == sideWall) {
                int sx = nx & 15, sz = nz & 15;
                int sRow = FarMesher.groundRow(side, sx, sz) + (side.bottom() - job.bottom()) * 16;
                nb = (sRow + 1) * voxel - side.drops()[sz * 16 + sx];
            } else {
                continue;
            }
            if (nb < yFloorRel) continue;
            if ((long) nb - top > maxRise) continue;
            if (gap > midpointLimit && (long) top + nb < 2L * yFloorRel) continue;
            boolean nbCubeDrawn = side == null ? anyCubeDrawn(nx, topCy + 1, nz)
                    : FarMesher.anyCubeDrawn(side.drawn(), job.level(), job.x0(), job.z0(), nx, topCy + 1, nz);
            if (!nbCubeDrawn) continue;
            uphill = true;
            break;
        }
        if (!uphill) return top;
        return top + (int) gap;
    }

    /**
     * A face's look id, its light and its ground slope, which faces must share to merge.
     * Foliage and undersides keep their own face's normal.
     */
    private long look(BlockState state, Holder<Biome> biome, Direction direction, int sky, int cell) {
        int id = recent.id(state, direction, biome, job.textured());
        int normal = direction == Direction.DOWN || foliage(state) ? 0 : normals[cell];
        return (long) normal << 40 | (long) id << 8 | sky;
    }

    private WaterLook waterLook(BlockState state, Holder<Biome> biome, Direction direction) {
        return new WaterLook(state, colour(state, biome, direction), direction);
    }

    /** Merges each voxel column's side pieces upward, then matching runs along the row, and packs them. */
    private void emitSides(IntArrayList[] groups) {
        for (int index = 0; index < 4; index++) {
            Direction direction = DIRECTIONS[index + 2];
            boolean alongX = direction.getAxis() == Direction.Axis.Z;
            List<Piece>[] cells = pieces[index];
            for (List<Piece> list : cells) if (list != null && list.size() > 1) stack(list);
            for (int plane = 0; plane < 16; plane++) {
                for (int u = 0; u < 16; u++) {
                    List<Piece> list = cells[alongX ? plane * 16 + u : u * 16 + plane];
                    if (list == null) continue;
                    for (Piece piece : list) {
                        if (piece.used) continue;
                        int width = 1;
                        while (u + width < 16) {
                            Piece next = match(cells[alongX ? plane * 16 + u + width : (u + width) * 16 + plane], piece);
                            if (next == null) break;
                            next.used = true;
                            width++;
                        }
                        int x = alongX ? u : plane + (direction == Direction.EAST ? 1 : 0);
                        int z = alongX ? plane + (direction == Direction.SOUTH ? 1 : 0) : u;
                        int from = Math.floorDiv(piece.from + 8, 16), to = Math.floorDiv(piece.to + 8, 16);
                        if (to > from) pack(groups[piece.group], x, z, direction, width, piece.from, to - from, piece.look);
                    }
                }
            }
        }
    }

    /** Packs one face: y in 1/256 blocks, extent in 1/16 blocks for side faces or depth - 1 for up and down faces. */
    void pack(IntArrayList out, int x, int z, Direction direction, int width, int y256, int extent, long look) {
        int slot = job.slot(), light = (int) (look & 0xFF);
        out.add(x | z << 5 | direction.get3DDataValue() << 10 | (width - 1) << 13 | light << 17 | (slot & 0x7F) << 25);
        out.add(Math.floorDiv(y256 + 8, 16));
        out.add(Math.min(extent, 0xFFFFF) | (slot >>> 7) << 20);
        out.add((int) (look >>> 8) & LOOK_MASK | (int) (look >>> 40) << 20);
    }

    /** One water face drawn on its own, from {@code y} up by {@code height} (both in 1/256 blocks); up and down faces take no height. */
    private void waterFace(BufferBuilder builder, BlockState state, Holder<Biome> biome, Direction direction, int x, int z, int y, int height) {
        float unit = 1.0F / UNIT;
        ShaderBlocks.begin(builder, job.shaderIds(), state, true, x, 0, z);
        face(builder, state, colour(state, biome, direction), direction, x * v, y * unit, z * v, v, height * unit, v,
                LightTexture.FULL_SKY, texturedWater);
        ShaderBlocks.end(builder, job.shaderIds());
    }

    BufferBuilder water() {
        if (water == null) {
            waterMemory = new ByteBufferBuilder(8192);
            water = new BufferBuilder(waterMemory, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        }
        return water;
    }

    BufferBuilder waterWall(int wall) {
        if (waterWalls[wall] == null) {
            wallMemory[wall] = new ByteBufferBuilder(1024);
            waterWalls[wall] = new BufferBuilder(wallMemory[wall], VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        }
        return waterWalls[wall];
    }

    /** A water face's vertex colour: its biome tint, times its average colour when flat, shaded for its side. */
    int colour(BlockState state, Holder<Biome> biome, Direction direction) {
        FarFaces.Face face = job.faces().face(state, direction);
        int tint = job.faces().tint(state, biome, face);
        // A plain face (no texture to show, see FarFaces.Face#plain) lies on the white sprite and carries its colour here.
        boolean textured = texturedWater && !face.plain();
        int rgb = textured ? tint : multiply(face.rgb(), tint);
        // Flat faces have no texture to carry water's see-through alpha, so the vertices do. Merged water
        // this far out stands for deep water, nearly opaque, so the bed under it does not show through.
        int alpha = textured ? 255 : Math.max(COARSE_WATER_ALPHA, face.rgb() >>> 24);
        return alpha << 24 | shade(rgb, job.shade()[direction.get3DDataValue()]);
    }

    /** One side of a box of blocks, in blocks from the column's base. */
    void face(BufferBuilder builder, BlockState state, int argb, Direction direction,
              float x, float y, float z, float sx, float sy, float sz, int light, boolean textured) {
        // Under the Earth's curve only a face's corners follow it, so wide flat water is cut into
        // faces at most EarthView.WATER_GRID across: at most sixteen for a coarsest column's sea.
        int grid = EarthView.WATER_GRID;
        if (job.cutsWater() && !textured && (sx > grid || sz > grid)) {
            for (float dz = 0; dz < sz; dz += grid)
                for (float dx = 0; dx < sx; dx += grid)
                    face(builder, state, argb, direction, x + dx, y, z + dz, Math.min(grid, sx - dx), sy, Math.min(grid, sz - dz), light, false);
            return;
        }
        FarFaces.Face face = textured ? job.faces().face(state, direction) : null;
        float u0 = face != null ? face.u0() : job.white()[0], u1 = face != null ? face.u1() : job.white()[2];
        float v0 = face != null ? face.v0() : job.white()[1], v1 = face != null ? face.v1() : job.white()[3];
        if (face != null) {
            // Half a texel in from the sprite's edges: far off, a whole row of faces shares one
            // edge on screen, and sampling exactly there read the next sprite in the atlas, a
            // dark line across the sea.
            float du = (u1 - u0) / 32.0F, dv = (v1 - v0) / 32.0F;
            u0 += du; u1 -= du; v0 += dv; v1 -= dv;
        }
        float x1 = x + sx, y1 = y + sy, z1 = z + sz;
        float nx = direction.getStepX(), ny = direction.getStepY(), nz = direction.getStepZ();
        switch (direction) {
            case UP -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x, y, z, x, y, z1, x1, y, z1, x1, y, z);
            case DOWN -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x, y, z1, x, y, z, x1, y, z, x1, y, z1);
            case NORTH -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x1, y1, z, x1, y, z, x, y, z, x, y1, z);
            case SOUTH -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x, y1, z1, x, y, z1, x1, y, z1, x1, y1, z1);
            case WEST -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x, y1, z, x, y, z, x, y, z1, x, y1, z1);
            case EAST -> quad(builder, argb, light, nx, ny, nz, u0, v0, u1, v1, x1, y1, z1, x1, y, z1, x1, y, z, x1, y1, z);
        }
    }
}
