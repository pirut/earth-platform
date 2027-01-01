package io.earthplatform.minecraft.cubic.client;

import static io.earthplatform.minecraft.cubic.client.FarMesher.AIR;
import static io.earthplatform.minecraft.cubic.client.FarMesher.COARSE_WATER_ALPHA;
import static io.earthplatform.minecraft.cubic.client.FarMesher.COVER_FROM;
import static io.earthplatform.minecraft.cubic.client.FarMesher.DIRECTIONS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.FIRST_WALL;
import static io.earthplatform.minecraft.cubic.client.FarMesher.GROUND;
import static io.earthplatform.minecraft.cubic.client.FarMesher.GROUPS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.NO_FLOOR;
import static io.earthplatform.minecraft.cubic.client.FarMesher.SEAM_DEPTH;
import static io.earthplatform.minecraft.cubic.client.FarMesher.STORED;
import static io.earthplatform.minecraft.cubic.client.FarMesher.TEXTURED_WATER_LEVELS;
import static io.earthplatform.minecraft.cubic.client.FarMesher.UNIT;
import static io.earthplatform.minecraft.cubic.client.FarMesher.VOXEL_LOOK_MASK;
import static io.earthplatform.minecraft.cubic.client.FarMesher.VOXEL_SLOT_MASK;
import static io.earthplatform.minecraft.cubic.client.FarMesher.WALL_DEPTH;
import static io.earthplatform.minecraft.cubic.client.FarMesher.at;
import static io.earthplatform.minecraft.cubic.client.FarMesher.hides;
import static io.earthplatform.minecraft.cubic.client.FarMesher.multiply;
import static io.earthplatform.minecraft.cubic.client.FarMesher.quad;
import static io.earthplatform.minecraft.cubic.client.FarMesher.seeThrough;
import static io.earthplatform.minecraft.cubic.client.FarMesher.shade;
import static io.earthplatform.minecraft.cubic.client.FarMesher.side;
import static io.earthplatform.minecraft.cubic.client.FarMesher.smooth;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.earthplatform.minecraft.cubic.client.FarMesher.Built;
import io.earthplatform.minecraft.cubic.client.FarMesher.Job;
import io.earthplatform.minecraft.cubic.client.FarMesher.Part;
import io.earthplatform.minecraft.cubic.client.FarMesher.Side;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Meshes one far column for {@link FarMesher#build}: reads the column's voxels (directly via
 * O(runs) interval sweep for compact {@link FarSurfacePacket}s or via a single-pass unpacked
 * section buffer for dense columns), collects their visible faces (merged through
 * {@link FarFaceMerger} and pooled primitive {@link SideScratch}, or as smooth ground through
 * {@link FarSmoothGround}), packs the opaque ones into face groups and draws water into its own
 * block-format meshes. Per-mesher-thread scratch buffers are pooled via {@link #SCRATCH} so
 * steady-state meshing allocates only the returned {@link FarMesher.Built} output arrays.
 */
final class FarColumnMesh {
    private static final int[] EMPTY_QUADS = new int[0];
    private static final ThreadLocal<MeshScratch> SCRATCH = ThreadLocal.withInitial(MeshScratch::new);

    final Job job;
    final int v, voxel, height;
    final boolean smoothMode, hasDrawn, needColours;
    /** Near-cube masks belong to this job only; its drawn snapshot never changes while it meshes. */
    @Nullable final FarCoverage coverage;
    final MeshScratch scratch;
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
    final int[] groundRows;
    /** Downhill-seam extended ground top heights (18 x 18 matching {@link #groundHeights}), or null if none extended. */
    @Nullable final int[] extendedTops;
    /** What each voxel column's ground shows on top and on its step risers (see {@link FarMesher#evenCover}), or null for its own block. */
    @Nullable final BlockState[] cover;
    final FarFaceMerger opaqueFlat, waterFlat;
    final SideScratch sidePieces;
    @Nullable final BlockState[] denseStates;
    @Nullable ByteBufferBuilder waterMemory;
    @Nullable BufferBuilder water;
    /** Water's own walls, north, south, west, east: water faces the next column's water hides, drawn when that column is not. */
    final ByteBufferBuilder[] wallMemory = new ByteBufferBuilder[4];
    final BufferBuilder[] waterWalls = new BufferBuilder[4];
    /** The lowest a face reaches under the column's base, in 1/{@link FarMesher#UNIT} blocks; 0 when none does. */
    private int foot;
    /** Water shows its texture only near by: drawn face by face, textured oceans would cost far more faces than merged flat ones. */
    final boolean texturedWater;
    /** Under shader packs, levels 0..TEXTURED_WATER_LEVELS emit textured per-voxel water faces; plain mode merges all levels. */
    final boolean shaderTexturedWater;
    /** The looks this thread asked for last (see {@link FarLooks.Recent}). */
    private final FarLooks.Recent recent;
    private final byte[] foliageTable;
    @Nullable private BlockState lastFoliageState;
    private boolean lastFoliage;

    /** Pooled entry point used by {@link FarMesher#build} and {@link FarMesher#buildDenseOracle}. */
    static Built build(Job job) {
        MeshScratch pooled = SCRATCH.get();
        if (pooled.inUse) return new FarColumnMesh(job, new MeshScratch()).build();
        pooled.inUse = true;
        try {
            return new FarColumnMesh(job, pooled).build();
        } finally {
            pooled.release();
        }
    }

    /** Standalone constructor with unshared scratch arrays (safe when tests hold multiple instances concurrently). */
    FarColumnMesh(Job job) {
        this(job, new MeshScratch());
    }

    private FarColumnMesh(Job job, MeshScratch scratch) {
        boolean smooth = smooth(job);
        boolean hasDrawn = job.drawn() != null && !job.drawn().isEmpty();
        // Only an edited centre needs sections. Borders, diagonals and coverage use the runs directly.
        job = job.resolveEdits();
        this.job = job;
        this.scratch = scratch;
        this.smoothMode = smooth;
        this.hasDrawn = hasDrawn;
        this.needColours = !smooth && FarShaders.GRADIENT_ON && job.level() >= FarShaders.GRADIENT_FROM;
        this.recent = FarLooks.Recent.of(job.looks(), job.faces());
        this.foliageTable = FarMesher.foliageTable();
        this.texturedWater = job.textured() && job.level() <= TEXTURED_WATER_LEVELS;
        this.shaderTexturedWater = this.texturedWater && job.shaderIds() != null;
        this.v = 1 << job.level();
        this.voxel = v * UNIT;
        this.height = job.height();
        this.tops = scratch.tops;
        this.sideTops = scratch.sideTops;
        this.sideSurfaces = scratch.sideSurfaces;
        this.surface = scratch.surface;
        this.groundRows = scratch.groundRows;
        this.groundHeights = scratch.groundHeights;
        this.normals = scratch.normals;
        this.opaqueFlat = scratch.opaqueFlat;
        this.waterFlat = scratch.waterFlat;
        this.sidePieces = scratch.sides;
        this.opaqueFlat.reset();
        this.waterFlat.reset();
        this.sidePieces.reset();
        this.coverage = FarMesher.CACHE_COVERAGE && hasDrawn
                ? new FarCoverage(job.level(), job.x0(), job.z0(), job.bottom(),
                height, job.drops(), job.sides(), job.drawn()) : null;

        // Single fused pass over this column (and unpack sections once when dense).
        if (job.packet() != null) {
            this.denseStates = null;
            scanOwnPacket(job.packet());
        } else {
            this.denseStates = scanOwnDense(job.sections());
        }
        // Single fused pass over the 16 facing edge cells of each cardinal neighbour.
        scanSides();
        FarMesher.fillNormals(groundHeights.height(), groundHeights.known(), voxel, normals);
        this.cover = job.level() >= COVER_FROM
                ? FarMesher.evenCoverFromGround(scratch.groundState, scratch.groundAboveFoliage, groundRows,
                job.drops(), scratch.coverEdge, job.level(), FarMesher.naturalTable(),
                scratch.coverA, scratch.coverB, scratch.coverSeen, scratch.coverCounts)
                : null;
        this.extendedTops = !smooth && hasDrawn ? computeExtendedTops() : null;
    }

    private boolean isFoliage(BlockState state) {
        if (state == lastFoliageState) return lastFoliage;
        lastFoliageState = state;
        return lastFoliage = FarMesher.foliage(foliageTable, state);
    }

    /** Single fused pass over a zero-edit {@link FarSurfacePacket}: computes tops, surface, ground, solidTop, cover inputs and solid floors. */
    private void scanOwnPacket(FarSurfacePacket packet) {
        char[] drops = job.drops();
        int[] sTop = scratch.solidTop;
        BlockState[] sTopState = scratch.solidTopState;
        BlockState[] gState = scratch.groundState;
        boolean[] gAboveFoliage = scratch.groundAboveFoliage;
        int[] sFloorArr = scratch.solidFloor;
        int[] fFloorArr = scratch.fullFloor;
        int[] gHeight = groundHeights.height();
        boolean[] gKnown = groundHeights.known();
        int[] sHeight = scratch.solidHeight;
        int[] wBedArr = scratch.waterBed;
        boolean floors = FarMesher.trueFloors(packet, job.sections(), job.drawn(), job.depths());
        Arrays.fill(gKnown, false);
        Arrays.fill(sHeight, Integer.MIN_VALUE);
        float invUnit = 1.0F / UNIT;
        for (int cell = 0; cell < 256; cell++) {
            int top = -1, solidTop = -1, ground = -1, lastSolid = -1, wBed = -1;
            int sFloor = 0, fFloor = 0;
            boolean sOpen = true, fOpen = true;
            float surf = -1.0F;
            BlockState solidState = GROUND, groundSt = null;
            boolean aboveFol = false;
            int drop = drops[cell];
            float dropBlocks = drop * invUnit;
            int prevEnd = 0;
            int after = packet.afterLastRun(cell);
            for (int r = packet.firstRun(cell); r < after; r++) {
                int end = packet.runEnd(r);
                BlockState state = packet.runState(r);
                if (state.isAir()) {
                    sOpen = false;
                    fOpen = false;
                } else if (seeThrough(state)) {
                    sOpen = false;
                    wBed = lastSolid;
                    float fill = Far.fill(state);
                    if (fOpen) {
                        if (fill >= 1.0F) fFloor = end;
                        else fOpen = false;
                    }
                    top = end - 1;
                    float wTop = (end - 1 + fill) * v - dropBlocks;
                    if (wTop > surf) surf = wTop;
                } else {
                    if (sOpen) sFloor = end;
                    if (fOpen) fFloor = end;
                    top = end - 1;
                    solidTop = end - 1;
                    lastSolid = end - 1;
                    solidState = state;
                    if (!isFoliage(state)) {
                        ground = end - 1;
                        groundSt = state;
                        aboveFol = false;
                    } else if (ground >= 0 && prevEnd == ground + 1) {
                        aboveFol = true;
                    }
                }
                prevEnd = end;
            }
            tops[cell] = top;
            surface[cell] = surf;
            groundRows[cell] = ground;
            sTop[cell] = solidTop;
            sTopState[cell] = solidState;
            gState[cell] = groundSt;
            gAboveFoliage[cell] = aboveFol;
            sFloorArr[cell] = sFloor;
            fFloorArr[cell] = fFloor;
            wBedArr[cell] = wBed;
            int floor = scratch.floor[cell] = floors ? FarMesher.floor(packet, drops, job.depths(), cell, ground, voxel) : NO_FLOOR;
            int solidDrop = floor == NO_FLOOR ? drop : (ground + 1) * voxel - floor;
            int gIdx = ((cell >> 4) + 1) * 18 + (cell & 15) + 1;
            gHeight[gIdx] = (ground + 1) * voxel - solidDrop;
            sHeight[gIdx] = solidTop < 0 ? Integer.MIN_VALUE : (solidTop + 1) * voxel - solidDrop;
            gKnown[gIdx] = true;
        }
    }

    /** Single fused pass over dense sections: unpacks states once into a flat array and computes all per-cell metadata simultaneously. */
    private BlockState[] scanOwnDense(LevelChunkSection[] sections) {
        char[] drops = job.drops();
        int[] sTop = scratch.solidTop;
        BlockState[] sTopState = scratch.solidTopState;
        BlockState[] gState = scratch.groundState;
        boolean[] gAboveFoliage = scratch.groundAboveFoliage;
        int[] sFloorArr = scratch.solidFloor;
        int[] fFloorArr = scratch.fullFloor;
        int[] wBedArr = scratch.waterBed;
        int[] lastSolidArr = scratch.denseLastSolid;
        boolean[] sOpen = scratch.denseSOpen;
        boolean[] fOpen = scratch.denseFOpen;
        Arrays.fill(tops, -1);
        Arrays.fill(surface, -1.0F);
        Arrays.fill(groundRows, -1);
        Arrays.fill(sTop, -1);
        Arrays.fill(sTopState, GROUND);
        Arrays.fill(gState, null);
        Arrays.fill(gAboveFoliage, false);
        Arrays.fill(sFloorArr, 0);
        Arrays.fill(fFloorArr, 0);
        Arrays.fill(wBedArr, -1);
        Arrays.fill(scratch.floor, NO_FLOOR);
        Arrays.fill(lastSolidArr, -1);
        Arrays.fill(sOpen, true);
        Arrays.fill(fOpen, true);
        int totalStates = height * 256;
        BlockState[] states = totalStates > 0 ? scratch.denseStates(totalStates) : null;
        float invUnit = 1.0F / UNIT;
        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            int secBase = si << 12;
            if (section == null || section.hasOnlyAir()) {
                Arrays.fill(states, secBase, secBase + 4096, AIR);
                Arrays.fill(sOpen, false);
                Arrays.fill(fOpen, false);
                continue;
            }
            int rowBase = si << 4;
            for (int y = 0; y < 16; y++) {
                int vy = rowBase | y;
                int vyBase = vy << 8;
                for (int z = 0; z < 16; z++) {
                    int zBase = z << 4;
                    for (int x = 0; x < 16; x++) {
                        int cell = zBase | x;
                        BlockState state = section.getBlockState(x, y, z);
                        states[vyBase | cell] = state;
                        if (state.isAir()) {
                            sOpen[cell] = false;
                            fOpen[cell] = false;
                        } else if (seeThrough(state)) {
                            sOpen[cell] = false;
                            wBedArr[cell] = lastSolidArr[cell];
                            float fill = Far.fill(state);
                            if (fOpen[cell]) {
                                if (fill >= 1.0F) fFloorArr[cell] = vy + 1;
                                else fOpen[cell] = false;
                            }
                            tops[cell] = vy;
                            float wTop = (vy + fill) * v - drops[cell] * invUnit;
                            if (wTop > surface[cell]) surface[cell] = wTop;
                        } else {
                            if (sOpen[cell]) sFloorArr[cell] = vy + 1;
                            if (fOpen[cell]) fFloorArr[cell] = vy + 1;
                            tops[cell] = vy;
                            sTop[cell] = vy;
                            lastSolidArr[cell] = vy;
                            sTopState[cell] = state;
                            if (!isFoliage(state)) {
                                groundRows[cell] = vy;
                                gState[cell] = state;
                                gAboveFoliage[cell] = false;
                            } else if (groundRows[cell] >= 0 && vy == groundRows[cell] + 1) {
                                gAboveFoliage[cell] = true;
                            }
                        }
                    }
                }
            }
        }
        int[] gHeight = groundHeights.height();
        boolean[] gKnown = groundHeights.known();
        int[] sHeight = scratch.solidHeight;
        Arrays.fill(gKnown, false);
        Arrays.fill(sHeight, Integer.MIN_VALUE);
        for (int z = 0; z < 16; z++) {
            int rowBase = z << 4;
            int gRowBase = (z + 1) * 18 + 1;
            for (int x = 0; x < 16; x++) {
                int cell = rowBase | x;
                gHeight[gRowBase + x] = (groundRows[cell] + 1) * voxel - drops[cell];
                sHeight[gRowBase + x] = sTop[cell] < 0 ? Integer.MIN_VALUE : (sTop[cell] + 1) * voxel - drops[cell];
                gKnown[gRowBase + x] = true;
            }
        }
        return states;
    }

    /** Single fused pass over only the 16 facing edge cells of each cardinal neighbour column. */
    private void scanSides() {
        Side[] sides = job.sides();
        int[] gHeight = groundHeights.height();
        boolean[] gKnown = groundHeights.known();
        int[] sHeight = scratch.solidHeight;
        int[][] sSolidFloor = scratch.sideSolidFloor;
        int[][] sFullFloor = scratch.sideFullFloor;
        BlockState[] sideColState = scratch.sideColourState;
        Holder<Biome>[] sideColBiome = scratch.sideColourBiome;
        boolean[] sideColKnown = scratch.sideColourKnown;
        FarMesher.CoverEdge edge = scratch.coverEdge;
        byte[] naturalTbl = FarMesher.naturalTable();

        for (int wall = 0; wall < 4; wall++) {
            Side next = sides == null ? null : sides[wall];
            Arrays.fill(scratch.sideFloor[wall], NO_FLOOR);
            if (next == null || next.sections() == null && next.packet() == null) {
                Arrays.fill(sideTops[wall], Integer.MAX_VALUE);
                Arrays.fill(sideSurfaces[wall], Integer.MIN_VALUE);
                Arrays.fill(sSolidFloor[wall], Integer.MIN_VALUE);
                Arrays.fill(sFullFloor[wall], Integer.MIN_VALUE);
                sideColKnown[wall] = false;
                edge.unseen(wall);
                continue;
            }
            sideColKnown[wall] = true;
            int rowShift = (next.bottom() - job.bottom()) * 16;
            char[] nextDrops = next.drops();
            int colourBase = wall << 4;
            FarSurfacePacket pkt = next.packet();
            if (pkt != null && pkt.editCount() == 0) {
                boolean floors = FarMesher.trueFloors(pkt, next.sections(), next.drawn(), next.depths());
                for (int along = 0; along < 16; along++) {
                    int sx = wall == 2 ? 15 : wall == 3 ? 0 : along;
                    int sz = wall == 0 ? 15 : wall == 1 ? 0 : along;
                    int nCell = (sz << 4) | sx;
                    int top = -1, solidTop = -1, ground = -1;
                    int sFloor = 0, fFloor = 0;
                    boolean sOpen = true, fOpen = true, aboveFol = false;
                    BlockState topState = null, solidState = GROUND, groundSt = null;
                    int prevEnd = 0, after = pkt.afterLastRun(nCell);
                    for (int r = pkt.firstRun(nCell); r < after; r++) {
                        int end = pkt.runEnd(r);
                        BlockState state = pkt.runState(r);
                        if (state.isAir()) {
                            sOpen = false;
                            fOpen = false;
                        } else if (seeThrough(state)) {
                            sOpen = false;
                            if (fOpen) {
                                if (Far.fill(state) >= 1.0F) fFloor = end;
                                else fOpen = false;
                            }
                            top = end - 1;
                            topState = state;
                        } else {
                            if (sOpen) sFloor = end;
                            if (fOpen) fFloor = end;
                            top = end - 1;
                            topState = state;
                            solidTop = end - 1;
                            solidState = state;
                            if (!isFoliage(state)) {
                                ground = end - 1;
                                groundSt = state;
                                aboveFol = false;
                            } else if (ground >= 0 && prevEnd == ground + 1) {
                                aboveFol = true;
                            }
                        }
                        prevEnd = end;
                    }
                    sideTops[wall][along] = solidTop + rowShift;
                    sideSurfaces[wall][along] = top < 0 ? Integer.MIN_VALUE
                            : (top + rowShift) * voxel + Math.round(voxel * Far.fill(topState)) - nextDrops[nCell];
                    sSolidFloor[wall][along] = sFloor + rowShift;
                    sFullFloor[wall][along] = fFloor + rowShift;
                    int gx = wall == 2 ? 0 : wall == 3 ? 17 : along + 1;
                    int gz = wall == 0 ? 0 : wall == 1 ? 17 : along + 1;
                    int gIdx = gz * 18 + gx, solidDrop = nextDrops[nCell];
                    int floor = floors ? FarMesher.floor(pkt, nextDrops, next.depths(), nCell, ground, voxel) : NO_FLOOR;
                    if (floor != NO_FLOOR) {
                        solidDrop = (ground + 1) * voxel - floor;
                        scratch.sideFloor[wall][along] = floor + rowShift * voxel;
                        scratch.sideFloorRow[wall][along] = ground + rowShift;
                    }
                    gHeight[gIdx] = (ground + rowShift + 1) * voxel - solidDrop;
                    sHeight[gIdx] = solidTop < 0 ? Integer.MIN_VALUE : (solidTop + rowShift + 1) * voxel - solidDrop;
                    gKnown[gIdx] = true;
                    edge.set(wall << 4 | along, (ground + rowShift) * voxel - nextDrops[nCell], groundSt, aboveFol, job.level(), naturalTbl);
                    if (needColours) {
                        sideColState[colourBase | along] = solidState;
                        sideColBiome[colourBase | along] = solidTop < 0 ? null : pkt.biome(sx, sz);
                    }
                }
            } else if (pkt != null) {
                // Edited neighbour packet (rare): scan the 16 facing edge columns via packet.block.
                int pHeight = pkt.height();
                for (int along = 0; along < 16; along++) {
                    int sx = wall == 2 ? 15 : wall == 3 ? 0 : along;
                    int sz = wall == 0 ? 15 : wall == 1 ? 0 : along;
                    int nCell = (sz << 4) | sx;
                    int top = -1, solidTop = -1, ground = -1;
                    int sFloor = 0, fFloor = 0;
                    boolean sOpen = true, fOpen = true, aboveFol = false;
                    BlockState topState = null, solidState = GROUND, groundSt = null;
                    for (int row = 0; row < pHeight; row++) {
                        BlockState state = pkt.block(sx, row, sz);
                        if (state.isAir()) {
                            sOpen = false;
                            fOpen = false;
                        } else if (seeThrough(state)) {
                            sOpen = false;
                            if (fOpen) {
                                if (Far.fill(state) >= 1.0F) fFloor = row + 1;
                                else fOpen = false;
                            }
                            top = row;
                            topState = state;
                        } else {
                            if (sOpen) sFloor = row + 1;
                            if (fOpen) fFloor = row + 1;
                            top = row;
                            topState = state;
                            solidTop = row;
                            solidState = state;
                            if (!isFoliage(state)) {
                                ground = row;
                                groundSt = state;
                                aboveFol = false;
                            } else if (ground >= 0 && row == ground + 1) {
                                aboveFol = true;
                            }
                        }
                    }
                    sideTops[wall][along] = solidTop + rowShift;
                    sideSurfaces[wall][along] = top < 0 ? Integer.MIN_VALUE
                            : (top + rowShift) * voxel + Math.round(voxel * Far.fill(topState)) - nextDrops[nCell];
                    sSolidFloor[wall][along] = sFloor + rowShift;
                    sFullFloor[wall][along] = fFloor + rowShift;
                    int gx = wall == 2 ? 0 : wall == 3 ? 17 : along + 1;
                    int gz = wall == 0 ? 0 : wall == 1 ? 17 : along + 1;
                    int gIdx = gz * 18 + gx;
                    gHeight[gIdx] = (ground + rowShift + 1) * voxel - nextDrops[nCell];
                    sHeight[gIdx] = solidTop < 0 ? Integer.MIN_VALUE : (solidTop + rowShift + 1) * voxel - nextDrops[nCell];
                    gKnown[gIdx] = true;
                    edge.set(wall << 4 | along, (ground + rowShift) * voxel - nextDrops[nCell], groundSt, aboveFol, job.level(), naturalTbl);
                    if (needColours) {
                        sideColState[colourBase | along] = solidState;
                        sideColBiome[colourBase | along] = solidTop < 0 ? null : pkt.biome(sx, sz);
                    }
                }
            } else {
                // Dense neighbour: iterate section -> y -> along so north/south edges read sequentially in palette storage.
                LevelChunkSection[] secs = next.sections();
                int[] sTop = scratch.sTop, sSolidTop = scratch.sSolidTop, sGround = scratch.sGround;
                int[] sSFloor = scratch.sSFloor, sFFloor = scratch.sFFloor;
                boolean[] sSOpen = scratch.sSOpen, sFOpen = scratch.sFOpen;
                BlockState[] sTopSt = scratch.sTopState, sSolidSt = scratch.sSolidTopState, sGroundSt = scratch.sGroundState;
                boolean[] sAboveFol = scratch.sAboveFoliage;
                Arrays.fill(sTop, -1);
                Arrays.fill(sSolidTop, -1);
                Arrays.fill(sGround, -1);
                Arrays.fill(sSFloor, 0);
                Arrays.fill(sFFloor, 0);
                Arrays.fill(sSOpen, true);
                Arrays.fill(sFOpen, true);
                Arrays.fill(sTopSt, null);
                Arrays.fill(sSolidSt, GROUND);
                Arrays.fill(sGroundSt, null);
                Arrays.fill(sAboveFol, false);
                for (int si = 0; si < secs.length; si++) {
                    LevelChunkSection sec = secs[si];
                    if (sec == null || sec.hasOnlyAir()) {
                        Arrays.fill(sSOpen, false);
                        Arrays.fill(sFOpen, false);
                        continue;
                    }
                    int baseRow = si << 4;
                    for (int y = 0; y < 16; y++) {
                        int row = baseRow | y;
                        for (int along = 0; along < 16; along++) {
                            int sx = wall == 2 ? 15 : wall == 3 ? 0 : along;
                            int sz = wall == 0 ? 15 : wall == 1 ? 0 : along;
                            BlockState state = sec.getBlockState(sx, y, sz);
                            if (state.isAir()) {
                                sSOpen[along] = false;
                                sFOpen[along] = false;
                            } else if (seeThrough(state)) {
                                sSOpen[along] = false;
                                if (sFOpen[along]) {
                                    if (Far.fill(state) >= 1.0F) sFFloor[along] = row + 1;
                                    else sFOpen[along] = false;
                                }
                                sTop[along] = row;
                                sTopSt[along] = state;
                            } else {
                                if (sSOpen[along]) sSFloor[along] = row + 1;
                                if (sFOpen[along]) sFFloor[along] = row + 1;
                                sTop[along] = row;
                                sTopSt[along] = state;
                                sSolidTop[along] = row;
                                sSolidSt[along] = state;
                                if (!isFoliage(state)) {
                                    sGround[along] = row;
                                    sGroundSt[along] = state;
                                    sAboveFol[along] = false;
                                } else if (sGround[along] >= 0 && row == sGround[along] + 1) {
                                    sAboveFol[along] = true;
                                }
                            }
                        }
                    }
                }
                for (int along = 0; along < 16; along++) {
                    int sx = wall == 2 ? 15 : wall == 3 ? 0 : along;
                    int sz = wall == 0 ? 15 : wall == 1 ? 0 : along;
                    int nCell = (sz << 4) | sx;
                    int top = sTop[along], solidTop = sSolidTop[along], ground = sGround[along];
                    sideTops[wall][along] = solidTop + rowShift;
                    sideSurfaces[wall][along] = top < 0 ? Integer.MIN_VALUE
                            : (top + rowShift) * voxel + Math.round(voxel * Far.fill(sTopSt[along])) - nextDrops[nCell];
                    sSolidFloor[wall][along] = sSFloor[along] + rowShift;
                    sFullFloor[wall][along] = sFFloor[along] + rowShift;
                    int gx = wall == 2 ? 0 : wall == 3 ? 17 : along + 1;
                    int gz = wall == 0 ? 0 : wall == 1 ? 17 : along + 1;
                    int gIdx = gz * 18 + gx;
                    gHeight[gIdx] = (ground + rowShift + 1) * voxel - nextDrops[nCell];
                    sHeight[gIdx] = solidTop < 0 ? Integer.MIN_VALUE : (solidTop + rowShift + 1) * voxel - nextDrops[nCell];
                    gKnown[gIdx] = true;
                    edge.set(wall << 4 | along, (ground + rowShift) * voxel - nextDrops[nCell], sGroundSt[along], sAboveFol[along], job.level(), naturalTbl);
                    if (needColours) {
                        sideColState[colourBase | along] = sSolidSt[along];
                        sideColBiome[colourBase | along] = solidTop < 0 ? null
                                : secs[solidTop >> 4].getBiomes().get(sx >> 2, (solidTop & 15) >> 2, sz >> 2);
                    }
                }
            }
        }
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
        if (job.packet() != null && !hasDrawn) {
            buildPacketVoxels(job.packet());
        } else if (height > 0) {
            buildVoxelSlices();
        }
        if (!smoothMode) {
            emitSidesBelow();
            emitBottomCap();
        }
        IntArrayList[] groups = scratch.groups;
        for (int g = 0; g < GROUPS; g++) groups[g].clear();
        int[] grid = null, colours = null;
        if (smoothMode) {
            grid = new FarSmoothGround(this).emit(groups);
        } else {
            opaqueFlat.emitQuads(this, groups);
            sidePieces.emitSides(this, groups);
            if (needColours) colours = colours();
        }
        waterFlat.emitWater(this);
        int total = 0;
        int[] counts = new int[GROUPS];
        for (int g = 0; g < GROUPS; g++) {
            int size = groups[g].size();
            counts[g] = size / 4;
            total += size;
        }
        int[] quads = total == 0 ? EMPTY_QUADS : new int[total];
        if (total > 0) {
            int at = 0;
            for (int g : STORED) {
                int size = groups[g].size();
                if (size > 0) {
                    groups[g].getElements(0, quads, at, size);
                    at += size;
                }
            }
        }
        Part waterPart = part(water, waterMemory);
        Part[] wallParts = new Part[4];
        for (int wall = 0; wall < 4; wall++) wallParts[wall] = part(waterWalls[wall], wallMemory[wall]);
        return new Built(job.key(), job.version(), quads, counts, grid, colours, waterPart, wallParts, foot / (float) UNIT);
    }

    /**
     * Direct O(runs) mesher for unmasked {@link FarSurfacePacket}s. Visits cells in (z, x) order and sweeps vertical runs bottom-up,
     * skipping completely buried interior/underground spans in O(1) and advancing 4 neighbour run cursors
     * monotonically without binary searches or {@code edits.get(Integer)} boxing.
     */
    private void buildPacketVoxels(FarSurfacePacket packet) {
        char[] drops = job.drops();
        Side[] sidesArr = job.sides();
        int[] ownSFloor = scratch.solidFloor, ownFFloor = scratch.fullFloor;
        int[][] sSFloor = scratch.sideSolidFloor, sFFloor = scratch.sideFullFloor;
        int[] nbRun = scratch.nbRun, nbEnd = scratch.nbEnd, nbHeight = scratch.nbHeight;
        int[] nbShift = scratch.nbShift, nbDrop = scratch.nbDrop, nbCell = scratch.nbCell;
        int[] nbWall = scratch.nbWall, nbX = scratch.nbX, nbZ = scratch.nbZ;
        int[] dirSolidBuried = scratch.dirSolidBuried, dirWaterBuried = scratch.dirWaterBuried;
        int[] nbFloor = scratch.nbFloor, nbFloorRow = scratch.nbFloorRow;
        byte[] nbKind = scratch.nbKind;
        BlockState[] nbState = scratch.nbState;
        FarSurfacePacket[] nbPacket = scratch.nbPacket;
        LevelChunkSection[][] nbSections = scratch.nbSections;
        float invUnit = 1.0F / UNIT;

        for (int z = 0; z < 16; z++) {
            int zBase = z << 4;
            for (int x = 0; x < 16; x++) {
                int cell = zBase | x;
                if (tops[cell] < 0) continue;
                int drop = drops[cell];
                int gRow = groundRows[cell];
                int solidDrop = solidDrop(cell);
                int sTopCell = scratch.solidTop[cell];
                float surf = surface[cell];
                if (smoothMode && surf < 0.0F) continue;
                boolean dryFullSky = surf < 0.0F && drop <= voxel;
                Holder<Biome> cellBiome = packet.biome(x, z);

                int solidBuriedMax = Integer.MAX_VALUE;
                int waterBuriedMax = Integer.MAX_VALUE;
                for (int d = 0; d < 4; d++) {
                    int nx = d == 2 ? x - 1 : d == 3 ? x + 1 : x;
                    int nz = d == 0 ? z - 1 : d == 1 ? z + 1 : z;
                    int wall = side(nx, nz);
                    nbX[d] = nx;
                    nbZ[d] = nz;
                    nbWall[d] = wall;
                    int nDrop = FarMesher.drop(drops, sidesArr, nx, nz);
                    nbDrop[d] = nDrop;
                    int nFloor = nbFloor[d] = wall < 0 ? scratch.floor[nz << 4 | nx] : scratch.sideFloor[wall][wall < 2 ? x : z];
                    int nSolidDrop = nDrop;
                    if (nFloor != NO_FLOOR) {
                        nbFloorRow[d] = wall < 0 ? groundRows[nz << 4 | nx] : scratch.sideFloorRow[wall][wall < 2 ? x : z];
                        nSolidDrop = (nbFloorRow[d] + 1) * voxel - nFloor;
                    }
                    int sf, ff;
                    if (wall < 0) {
                        int nCell = (nz << 4) | nx;
                        nbCell[d] = nCell;
                        nbShift[d] = 0;
                        nbKind[d] = 1;
                        nbPacket[d] = packet;
                        nbHeight[d] = height;
                        nbRun[d] = packet.firstRun(nCell);
                        nbEnd[d] = 0;
                        sf = ownSFloor[nCell];
                        ff = ownFFloor[nCell];
                    } else {
                        int along = wall < 2 ? x : z;
                        Side next = sidesArr == null ? null : sidesArr[wall];
                        if (next == null || next.sections() == null && next.packet() == null) {
                            nbKind[d] = 0;
                            sf = Integer.MIN_VALUE;
                            ff = Integer.MIN_VALUE;
                        } else {
                            int sx = nx & 15, sz = nz & 15, nCell = (sz << 4) | sx;
                            nbCell[d] = nCell;
                            nbShift[d] = (job.bottom() - next.bottom()) * 16;
                            FarSurfacePacket sPkt = next.packet();
                            if (sPkt != null) {
                                nbPacket[d] = sPkt;
                                nbHeight[d] = sPkt.height();
                                if (sPkt.editCount() == 0) {
                                    nbKind[d] = 1;
                                    nbRun[d] = sPkt.firstRun(nCell);
                                    nbEnd[d] = 0;
                                } else {
                                    nbKind[d] = 2;
                                }
                            } else {
                                nbKind[d] = 3;
                                nbSections[d] = next.sections();
                            }
                            sf = sSFloor[wall][along];
                            ff = sFFloor[wall][along];
                        }
                    }
                    int dropRowShift = Math.floorDiv(drop - Math.max(nDrop, nSolidDrop), voxel);
                    int solidRowShift = Math.floorDiv(solidDrop - nSolidDrop, voxel);
                    int sLim;
                    if (sf == Integer.MIN_VALUE) {
                        sLim = Integer.MIN_VALUE;
                    } else {
                        sLim = sf - 1 + solidRowShift;
                        if (wall >= 0) sLim = Math.min(sLim, sideTops[wall][wall < 2 ? x : z] - WALL_DEPTH - 1);
                    }
                    dirSolidBuried[d] = sLim;
                    if (sLim < solidBuriedMax) solidBuriedMax = sLim;

                    int wLim;
                    if (ff == Integer.MIN_VALUE) {
                        wLim = Integer.MIN_VALUE;
                    } else {
                        wLim = ff - 1 + dropRowShift;
                        if (wall >= 0) wLim = Math.min(wLim, tops[cell] - WALL_DEPTH - 1);
                    }
                    dirWaterBuried[d] = wLim;
                    if (wLim < waterBuriedMax) waterBuriedMax = wLim;
                }

                BlockState prevState = GROUND;
                int startRow = 0;
                int after = packet.afterLastRun(cell);
                for (int r = packet.firstRun(cell); r < after; r++) {
                    int endRow = packet.runEnd(r);
                    BlockState state = packet.runState(r);
                    if (state.isAir() || smoothMode && !seeThrough(state)) {
                        prevState = state;
                        startRow = endRow;
                        continue;
                    }
                    boolean liquid = seeThrough(state);
                    int ownDrop = liquid ? drop : solidDrop;
                    BlockState nextState = r + 1 < after ? packet.runState(r + 1) : AIR;
                    int fillHeight = Math.round(voxel * Far.fill(state));
                    int buriedMax = liquid ? waterBuriedMax : solidBuriedMax;
                    int[] dirBuried = liquid ? dirWaterBuried : dirSolidBuried;

                    if (endRow - 1 <= buriedMax) {
                        // Entire run is buried on all 4 sides: only DOWN at startRow and UP at endRow - 1 can emit.
                        if (!hides(state, prevState, Direction.DOWN)) {
                            int bottom = startRow * voxel - ownDrop;
                            int light = verticalFaceLight(state, Direction.DOWN, liquid, dryFullSky, surf, startRow, ownDrop, gRow, sTopCell, invUnit);
                            emitVertical(state, cellBiome, Direction.DOWN, x, startRow, z, cell, liquid, light, bottom, gRow);
                        }
                        if (!hides(state, nextState, Direction.UP)) {
                            int vy = endRow - 1;
                            int top = vy * voxel - ownDrop + fillHeight;
                            int light = verticalFaceLight(state, Direction.UP, liquid, dryFullSky, surf, vy, ownDrop, gRow, sTopCell, invUnit);
                            emitVertical(state, cellBiome, Direction.UP, x, vy, z, cell, liquid, light, top, gRow);
                        }
                    } else {
                        int firstActive = startRow;
                        if (startRow <= buriedMax) {
                            if (!hides(state, prevState, Direction.DOWN)) {
                                int bottom = startRow * voxel - ownDrop;
                                int light = verticalFaceLight(state, Direction.DOWN, liquid, dryFullSky, surf, startRow, ownDrop, gRow, sTopCell, invUnit);
                                emitVertical(state, cellBiome, Direction.DOWN, x, startRow, z, cell, liquid, light, bottom, gRow);
                            }
                            firstActive = buriedMax + 1;
                        }
                        int stepLimit = Math.max(2 * UNIT, (voxel * 3) / 4);
                        for (int vy = firstActive; vy < endRow; vy++) {
                            int bottom = vy * voxel - ownDrop;
                            int top = bottom + fillHeight;
                            // The lowest water reaches down to the ground at its true height.
                            if (liquid && scratch.floor[cell] != NO_FLOOR && vy == gRow + 1) bottom = scratch.floor[cell];
                            if (vy == startRow && !hides(state, prevState, Direction.DOWN)) {
                                int light = verticalFaceLight(state, Direction.DOWN, liquid, dryFullSky, surf, vy, ownDrop, gRow, sTopCell, invUnit);
                                emitVertical(state, cellBiome, Direction.DOWN, x, vy, z, cell, liquid, light, bottom, gRow);
                            }
                            if (vy == endRow - 1 && !hides(state, nextState, Direction.UP)) {
                                int light = verticalFaceLight(state, Direction.UP, liquid, dryFullSky, surf, vy, ownDrop, gRow, sTopCell, invUnit);
                                emitVertical(state, cellBiome, Direction.UP, x, vy, z, cell, liquid, light, top, gRow);
                            }
                            if (top <= bottom) continue;
                            boolean ground = vy == gRow;
                            for (int d = 0; d < 4; d++) {
                                if (vy <= dirBuried[d]) continue;
                                int wall = nbWall[d];
                                Direction direction = DIRECTIONS[d + 2];
                                for (int from = bottom, to; from < top; from = to) {
                                    int row = besideRow(d, from);
                                    to = Math.min(top, besideEnd(d, row, from));
                                    BlockState neighbour = neighborBlock(d, row, nbKind, nbPacket, nbSections, nbRun, nbEnd, nbHeight, nbShift, nbCell, nbX, nbZ, nbState);
                                    int group;
                                    if (hides(state, neighbour, direction)) {
                                        if (wall < 0) continue;
                                        if (liquid) {
                                            if (vy < tops[cell] - WALL_DEPTH) continue;
                                            int beside = sideSurfaces[wall][wall < 2 ? x : z], low = from;
                                            if (beside != Integer.MIN_VALUE) {
                                                int own = Math.round(surf * UNIT);
                                                low = Math.max(from, Math.min(own, beside) - Math.abs(own - beside));
                                            }
                                            if (to <= low) continue;
                                            waterFace(waterWall(wall), state, cellBiome, direction, x, z, cell, low, to - low);
                                            continue;
                                        }
                                        if (vy < sideTops[wall][wall < 2 ? x : z] - WALL_DEPTH) continue;
                                        group = FIRST_WALL + wall;
                                    } else {
                                        group = d + 2;
                                    }
                                    if (liquid) {
                                        waterFace(water(), state, cellBiome, direction, x, z, cell, from, to - from);
                                    } else {
                                        boolean shortRiser = job.level() >= 1 && ground && (to - from) <= stepLimit;
                                        int sideLight = sideFaceLight(state, false, dryFullSky, surf, vy, ownDrop, to, nbX[d], nbZ[d], invUnit);
                                        int aoDark = sideAo(d, nbX[d], nbZ[d], from, to);
                                        long packedLook = look(shortRiser ? cover(cell, state) : state, cellBiome,
                                                shortRiser ? Direction.UP : direction, sideLight, aoDark, cell);
                                        sidePieces.add(d, cell, from, to, packedLook, group);
                                    }
                                }
                            }
                        }
                    }
                    prevState = state;
                    startRow = endRow;
                }
            }
        }
    }

    /**
     * Coverage can expose interior faces. Keep the same seam rules for dense and compact input,
     * skipping uniform runs only below the seam and below all four neighbours' solid floors.
     */
    private void buildVoxelSlices() {
        char[] drops = job.drops();
        Side[] sidesArr = job.sides();
        FarSurfacePacket packet = job.packet();
        BlockState[] states = this.denseStates;
        int[] ownSFloor = scratch.solidFloor, ownFFloor = scratch.fullFloor;
        int[][] sSFloor = scratch.sideSolidFloor, sFFloor = scratch.sideFullFloor;
        int[] nbRun = scratch.nbRun, nbEnd = scratch.nbEnd, nbHeight = scratch.nbHeight;
        int[] nbShift = scratch.nbShift, nbDrop = scratch.nbDrop, nbCell = scratch.nbCell;
        int[] nbWall = scratch.nbWall, nbX = scratch.nbX, nbZ = scratch.nbZ;
        int[] dirSolidBuried = scratch.dirSolidBuried, dirWaterBuried = scratch.dirWaterBuried;
        int[] nbFloor = scratch.nbFloor, nbFloorRow = scratch.nbFloorRow;
        byte[] nbKind = scratch.nbKind;
        BlockState[] nbState = scratch.nbState;
        FarSurfacePacket[] nbPacket = scratch.nbPacket;
        LevelChunkSection[][] nbSections = scratch.nbSections;
        float invUnit = 1.0F / UNIT;
        boolean canSkipBuried = !hasDrawn || packet != null;

        for (int z = 0; z < 16; z++) {
            int zBase = z << 4;
            for (int x = 0; x < 16; x++) {
                int cell = zBase | x;
                int maxVy = tops[cell];
                if (maxVy < 0) continue;
                float surf = surface[cell];
                if (smoothMode && surf < 0.0F) continue;
                int drop = drops[cell];
                int gRow = groundRows[cell];
                int solidDrop = solidDrop(cell);
                int sTopCell = scratch.solidTop[cell];
                int seamTop = gRow >= 0 ? gRow : maxVy;
                boolean dryFullSky = surf < 0.0F && drop <= voxel;

                int solidBuriedMax = canSkipBuried ? Integer.MAX_VALUE : Integer.MIN_VALUE;
                int waterBuriedMax = canSkipBuried ? Integer.MAX_VALUE : Integer.MIN_VALUE;
                for (int d = 0; d < 4; d++) {
                    int nx = d == 2 ? x - 1 : d == 3 ? x + 1 : x;
                    int nz = d == 0 ? z - 1 : d == 1 ? z + 1 : z;
                    int wall = side(nx, nz);
                    nbX[d] = nx;
                    nbZ[d] = nz;
                    nbWall[d] = wall;
                    int nDrop = FarMesher.drop(drops, sidesArr, nx, nz);
                    nbDrop[d] = nDrop;
                    int nFloor = nbFloor[d] = wall < 0 ? scratch.floor[nz << 4 | nx] : scratch.sideFloor[wall][wall < 2 ? x : z];
                    int nSolidDrop = nDrop;
                    if (nFloor != NO_FLOOR) {
                        nbFloorRow[d] = wall < 0 ? groundRows[nz << 4 | nx] : scratch.sideFloorRow[wall][wall < 2 ? x : z];
                        nSolidDrop = (nbFloorRow[d] + 1) * voxel - nFloor;
                    }
                    int sf, ff;
                    if (wall < 0) {
                        int nCell = (nz << 4) | nx;
                        nbCell[d] = nCell;
                        nbShift[d] = 0;
                        if (packet == null) nbKind[d] = 4;
                        else {
                            nbKind[d] = 2; // An extended top may revisit the previous neighbour row.
                            nbPacket[d] = packet;
                            nbHeight[d] = height;
                        }
                        sf = ownSFloor[nCell];
                        ff = ownFFloor[nCell];
                    } else {
                        int along = wall < 2 ? x : z;
                        Side next = sidesArr == null ? null : sidesArr[wall];
                        if (next == null || next.sections() == null && next.packet() == null) {
                            nbKind[d] = 0;
                            sf = Integer.MIN_VALUE;
                            ff = Integer.MIN_VALUE;
                        } else {
                            int sx = nx & 15, sz = nz & 15, nCell = (sz << 4) | sx;
                            nbCell[d] = nCell;
                            nbShift[d] = (job.bottom() - next.bottom()) * 16;
                            FarSurfacePacket sPkt = next.packet();
                            if (sPkt != null) {
                                nbPacket[d] = sPkt;
                                nbHeight[d] = sPkt.height();
                                if (sPkt.editCount() == 0 && extendedTops == null) {
                                    nbKind[d] = 1;
                                    nbRun[d] = sPkt.firstRun(nCell);
                                    nbEnd[d] = 0;
                                } else {
                                    nbKind[d] = 2;
                                }
                            } else {
                                nbKind[d] = 3;
                                nbSections[d] = next.sections();
                            }
                            sf = sSFloor[wall][along];
                            ff = sFFloor[wall][along];
                        }
                    }
                    if (canSkipBuried) {
                        int dropRowShift = Math.floorDiv(drop - Math.max(nDrop, nSolidDrop), voxel);
                        int solidRowShift = Math.floorDiv(solidDrop - nSolidDrop, voxel);
                        int sLim;
                        if (sf == Integer.MIN_VALUE) {
                            sLim = Integer.MIN_VALUE;
                        } else {
                            sLim = sf - 1 + solidRowShift;
                            if (wall >= 0) sLim = Math.min(sLim, sideTops[wall][wall < 2 ? x : z] - WALL_DEPTH - 1);
                        }
                        if (hasDrawn) sLim = Math.min(sLim, seamTop - SEAM_DEPTH - 1);
                        dirSolidBuried[d] = sLim;
                        if (sLim < solidBuriedMax) solidBuriedMax = sLim;

                        int wLim;
                        if (ff == Integer.MIN_VALUE) {
                            wLim = Integer.MIN_VALUE;
                        } else {
                            wLim = ff - 1 + dropRowShift;
                            if (wall >= 0) wLim = Math.min(wLim, maxVy - WALL_DEPTH - 1);
                        }
                        if (hasDrawn) wLim = Math.min(wLim, seamTop - SEAM_DEPTH - 1);
                        dirWaterBuried[d] = wLim;
                        if (wLim < waterBuriedMax) waterBuriedMax = wLim;
                    } else {
                        dirSolidBuried[d] = Integer.MIN_VALUE;
                        dirWaterBuried[d] = Integer.MIN_VALUE;
                    }
                }

                int run = packet == null ? 0 : packet.firstRun(cell);
                int start = 0, end = 0;
                BlockState current = AIR;
                for (int vy = 0; vy <= maxVy; vy++) {
                    if (packet != null && vy >= end) {
                        start = end;
                        end = packet.runEnd(run);
                        current = packet.runState(run++);
                        if (current.isAir()) { vy = end - 1; continue; }
                    }
                    BlockState state = packet == null ? states[(vy << 8) | cell] : current;
                    if (state.isAir()) continue;
                    boolean liquid = seeThrough(state);
                    if (smoothMode && !liquid) continue;
                    int buriedMax = liquid ? waterBuriedMax : solidBuriedMax;
                    if (packet != null && vy > start && vy + 1 < end && vy <= buriedMax) {
                        vy = Math.min(end - 2, buriedMax);
                        continue;
                    }
                    if (hasDrawn && drawn(x, vy, z)) continue;
                    BlockState below = vy == 0 ? GROUND : packet == null ? states[((vy - 1) << 8) | cell]
                            : vy == start ? packet.runState(run - 2) : current;
                    BlockState above = vy + 1 >= height ? AIR : packet == null ? states[((vy + 1) << 8) | cell]
                            : vy + 1 == end ? packet.runState(run) : current;
                    if (!hasDrawn && vy <= buriedMax) {
                        // All 4 sides are buried (and !hasDrawn): fast-skip completely enclosed interior voxels.
                        if (below == state && above == state) continue;
                        Holder<Biome> biome = null;
                        int bottom = vy * voxel - drop;
                        if (!hides(state, below, Direction.DOWN)) {
                            biome = FarMesher.biome(job, x, vy, z);
                            int downLight = verticalFaceLight(state, Direction.DOWN, liquid, dryFullSky, surf, vy, drop, gRow, sTopCell, invUnit);
                            emitVertical(state, biome, Direction.DOWN, x, vy, z, cell, liquid, downLight, bottom, gRow);
                        }
                        if (!hides(state, above, Direction.UP)) {
                            if (biome == null) biome = FarMesher.biome(job, x, vy, z);
                            int top = bottom + Math.round(voxel * Far.fill(state));
                            int upLight = verticalFaceLight(state, Direction.UP, liquid, dryFullSky, surf, vy, drop, gRow, sTopCell, invUnit);
                            emitVertical(state, biome, Direction.UP, x, vy, z, cell, liquid, upLight, top, gRow);
                        }
                        continue;
                    }

                    int bottom = vy * voxel - drop;
                    int top = bottom + Math.round(voxel * Far.fill(state));
                    if (!liquid && vy == gRow && extendedTops != null) {
                        int ext = extendedTops[(z + 1) * 18 + x + 1];
                        if (ext > top) top = ext;
                    }
                    Holder<Biome> biome = null;
                    // DOWN (0)
                    boolean emitDown;
                    if (hasDrawn && drawn(x, vy - 1, z)) {
                        emitDown = !(liquid && seeThrough(below) || vy < seamTop - SEAM_DEPTH);
                    } else {
                        emitDown = !hides(state, below, Direction.DOWN);
                    }
                    if (emitDown) {
                        biome = FarMesher.biome(job, x, vy, z);
                        int downLight = verticalFaceLight(state, Direction.DOWN, liquid, dryFullSky, surf, vy, drop, gRow, sTopCell, invUnit);
                        emitVertical(state, biome, Direction.DOWN, x, vy, z, cell, liquid, downLight, bottom, gRow);
                    }
                    // UP (1)
                    boolean emitUp;
                    if (hasDrawn && drawn(x, vy + 1, z)) {
                        emitUp = !(liquid && seeThrough(above) || vy < seamTop - SEAM_DEPTH);
                    } else {
                        emitUp = !hides(state, above, Direction.UP);
                    }
                    if (emitUp) {
                        if (biome == null) biome = FarMesher.biome(job, x, vy, z);
                        int upLight = verticalFaceLight(state, Direction.UP, liquid, dryFullSky, surf, vy, drop, gRow, sTopCell, invUnit);
                        emitVertical(state, biome, Direction.UP, x, vy, z, cell, liquid, upLight, top, gRow);
                    }
                    if (top <= bottom) continue;

                    int[] dirBuried = liquid ? dirWaterBuried : dirSolidBuried;
                    for (int d = 0; d < 4; d++) {
                        if (vy <= dirBuried[d]) continue;
                        int wall = nbWall[d];
                        Direction direction = DIRECTIONS[d + 2];
                        int nx = nbX[d], nz = nbZ[d];
                        int nbExtTop = Integer.MIN_VALUE, nbOrigTop = Integer.MIN_VALUE;
                        if (extendedTops != null) {
                            int nbAt = (nz + 1) * 18 + nx + 1;
                            nbExtTop = extendedTops[nbAt];
                            if (nbExtTop != Integer.MIN_VALUE) nbOrigTop = groundHeights.height()[nbAt];
                        }
                        for (int from = bottom, to; from < top; from = to) {
                            int row = besideRow(d, from);
                            to = Math.min(top, besideEnd(d, row, from));
                            BlockState neighbour = neighborBlock(d, row, nbKind, nbPacket, nbSections, nbRun, nbEnd, nbHeight, nbShift, nbCell, nbX, nbZ, nbState);
                            if (nbExtTop > nbOrigTop && from < nbExtTop && to > nbOrigTop && neighbour.isAir()) {
                                assert from >= nbOrigTop;
                                int hiddenTo = Math.min(to, nbExtTop);
                                biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid,
                                        dryFullSky, surf, drop, invUnit, seamTop, from, hiddenTo, neighbour, true);
                                if (hiddenTo < to) {
                                    biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid,
                                            dryFullSky, surf, drop, invUnit, seamTop, hiddenTo, to, neighbour, false);
                                }
                            } else {
                                biome = emitSideSlice(state, biome, direction, x, vy, z, cell, nx, row, nz, wall, liquid,
                                        dryFullSky, surf, drop, invUnit, seamTop, from, to, neighbour, false);
                            }
                        }
                    }
                }
            }
        }
    }

    /** How far a voxel column's ground sits below the voxel grid: as far as its water, but for a floor at its true height. */
    private int solidDrop(int cell) {
        int floor = scratch.floor[cell];
        return floor == NO_FLOOR ? job.drops()[cell] : (groundRows[cell] + 1) * voxel - floor;
    }

    /** The row the voxel column beside on side {@code d} has at a height: of its ground below its floor, of its water above. */
    private int besideRow(int d, int height) {
        int floor = scratch.nbFloor[d];
        if (floor == NO_FLOOR) return Math.floorDiv(height + scratch.nbDrop[d], voxel);
        int ground = scratch.nbFloorRow[d];
        return height < floor ? Math.floorDiv(height - floor, voxel) + ground + 1
                : Math.max(ground + 1, Math.floorDiv(height + scratch.nbDrop[d], voxel));
    }

    /** Where that row ends. */
    private int besideEnd(int d, int row, int height) {
        int floor = scratch.nbFloor[d];
        return floor != NO_FLOOR && height < floor ? floor + (row - scratch.nbFloorRow[d]) * voxel : (row + 1) * voxel - scratch.nbDrop[d];
    }

    private BlockState neighborBlock(int d, int row, byte[] nbKind, FarSurfacePacket[] nbPacket,
                                     LevelChunkSection[][] nbSections, int[] nbRun, int[] nbEnd, int[] nbHeight,
                                     int[] nbShift, int[] nbCell, int[] nbX, int[] nbZ, BlockState[] nbState) {
        int kind = nbKind[d];
        if (kind == 4) {
            if (row < 0) return GROUND;
            if (row >= height) return AIR;
            return denseStates[(row << 8) | nbCell[d]];
        }
        if (kind == 1) {
            int nbRow = row + nbShift[d];
            if (nbRow < 0) return GROUND;
            if (nbRow >= nbHeight[d]) return AIR;
            if (nbRow >= nbEnd[d]) {
                FarSurfacePacket pkt = nbPacket[d];
                int run = nbRun[d];
                while (pkt.runEnd(run) <= nbRow) run++;
                nbRun[d] = run;
                nbEnd[d] = pkt.runEnd(run);
                nbState[d] = pkt.runState(run);
            }
            return nbState[d];
        }
        if (kind == 3) {
            return at(nbSections[d], row + nbShift[d], nbX[d] & 15, nbZ[d] & 15);
        }
        if (kind == 2) {
            int nbRow = row + nbShift[d];
            if (nbRow < 0) return GROUND;
            if (nbRow >= nbHeight[d]) return AIR;
            return nbPacket[d].block(nbX[d] & 15, nbRow, nbZ[d] & 15);
        }
        return AIR;
    }

    /**
     * Packed 8-bit light ({@code blockLight << 4 | skyLight}) for vertical faces ({@link Direction#UP} /
     * {@link Direction#DOWN}): preserves full open-sky illumination on canopies and exposed tops, applies gentle
     * dappled shade on forest floors under foliage, shades recessed cave floors/undersides, attenuates sky light
     * with water depth (reaching 0 beneath deep water, matching vanilla), and preserves real emissive block light.
     */
    private int verticalFaceLight(BlockState state, Direction dir, boolean liquid, boolean dryFullSky,
                                  float surf, int vy, int drop, int gRow, int sTopCell, float invUnit) {
        if (liquid) return 15;
        // A level a block of water, as up close: to the nearest, as still water's surface is a ninth of a block low.
        int sky = dryFullSky ? 15 : Mth.clamp(15 - Math.round(surf - ((vy + 1) * voxel - drop) * invUnit), 0, 15);
        if (dir == Direction.UP) {
            if (vy < gRow) {
                sky = Math.min(sky, Math.max(8, 12 - Math.min(4, gRow - vy)));
            } else if (vy == gRow && vy < sTopCell) {
                sky = Math.min(sky, 12);
            }
        } else {
            sky = Math.min(sky, vy < gRow ? 9 : 12);
        }
        int blockLight = state.getLightEmission() & 15;
        return (blockLight << 4) | sky;
    }

    /**
     * Packed 8-bit light ({@code blockLight << 4 | skyLight}) for horizontal side faces: evaluates sky exposure
     * against the neighbour column {@code (nx, nz)} that the face looks into, so exposed cliffs and trunks receive
     * open-sky light (preserving vertical greedy face merging) while shaded canopy sides and narrow recesses receive
     * soft natural shade rather than cave darkness.
     */
    private int sideFaceLight(BlockState state, boolean liquid, boolean dryFullSky, float surf,
                              int vy, int drop, int to, int nx, int nz, float invUnit) {
        if (liquid) return 15;
        int sky = dryFullSky ? 15 : Mth.clamp(15 - Math.round(surf - ((vy + 1) * voxel - drop) * invUnit), 0, 15);
        int nIdx = (nz + 1) * 18 + (nx + 1);
        if (groundHeights.known()[nIdx]) {
            int nSolid = scratch.solidHeight[nIdx];
            if (nSolid != Integer.MIN_VALUE && to < nSolid) {
                sky = Math.min(sky, to >= groundHeights.height()[nIdx] ? 12 : 11);
            }
        }
        int blockLight = state.getLightEmission() & 15;
        return (blockLight << 4) | sky;
    }

    /**
     * 4-corner baked AO darkening ({@code 0..3} per corner, 2 bits each in {@code c0, c1, c2, c3} = NW, SW, SE, NE)
     * for an {@link Direction#UP} face at levels {@code 0..2}. Levels {@code 3+} return {@code 0} so greedy quad
     * merging stays intact on distant hills and there is no discontinuity between AO schemes.
     */
    private int upAo(int x, int z, int faceHeight) {
        if (job.level() > 2) return 0;
        int cx = x + 1, cz = z + 1;
        int rowM = (cz - 1) * 18, row0 = cz * 18, rowP = (cz + 1) * 18;
        boolean[] known = groundHeights.known();
        int[] heights = scratch.solidHeight;
        int thresh = faceHeight + Math.max(UNIT >> 1, voxel >> 2);
        boolean n  = known[rowM + cx]     && heights[rowM + cx] > thresh;
        boolean s  = known[rowP + cx]     && heights[rowP + cx] > thresh;
        boolean w  = known[row0 + cx - 1] && heights[row0 + cx - 1] > thresh;
        boolean e  = known[row0 + cx + 1] && heights[row0 + cx + 1] > thresh;
        boolean nw = known[rowM + cx - 1] && heights[rowM + cx - 1] > thresh;
        boolean sw = known[rowP + cx - 1] && heights[rowP + cx - 1] > thresh;
        boolean se = known[rowP + cx + 1] && heights[rowP + cx + 1] > thresh;
        boolean ne = known[rowM + cx + 1] && heights[rowM + cx + 1] > thresh;
        int c0 = (w && n) ? 3 : ((w ? 1 : 0) + (n ? 1 : 0) + (nw ? 1 : 0));
        int c1 = (w && s) ? 3 : ((w ? 1 : 0) + (s ? 1 : 0) + (sw ? 1 : 0));
        int c2 = (e && s) ? 3 : ((e ? 1 : 0) + (s ? 1 : 0) + (se ? 1 : 0));
        int c3 = (e && n) ? 3 : ((e ? 1 : 0) + (n ? 1 : 0) + (ne ? 1 : 0));
        return c0 | (c1 << 2) | (c2 << 4) | (c3 << 6);
    }

    /** Subtle underside darkening for {@link Direction#DOWN} faces (soft, never crushed black). */
    private static int downAo(int vy, int gRow) {
        return vy < gRow ? 0x55 : 0x00;
    }

    /**
     * Contact-shadow AO for horizontal side faces ({@code d}: 0=N, 1=S, 2=W, 3=E): applies a gentle base contact
     * shadow where a wall meets solid ground beside it, and darkens the top edge only when the neighbour has a
     * solid overhang strictly above {@code to}, keeping open cliffs bright and vertically mergeable.
     */
    private int sideAo(int d, int nx, int nz, int from, int to) {
        int nIdx = (nz + 1) * 18 + (nx + 1);
        int b = 0, t = 0;
        if (groundHeights.known()[nIdx]) {
            int nh = scratch.solidHeight[nIdx];
            if (nh != Integer.MIN_VALUE) {
                int margin = voxel >> 1;
                if (nh >= from - margin && nh <= from + margin) {
                    b = 1;
                }
                if (groundHeights.height()[nIdx] > to) {
                    t = 1;
                }
            }
        }
        if (b == 0 && t == 0) return 0;
        // NORTH (0) and EAST (3) have bottom corners at 0 & 3; SOUTH (1) and WEST (2) at 0 & 1 (see FarShaders.CORNERS).
        return (d == 0 || d == 3)
                ? (b | (t << 2) | (t << 4) | (b << 6))
                : (b | (b << 2) | (t << 4) | (t << 6));
    }

    private void emitVertical(BlockState state, Holder<Biome> biome, Direction direction,
                              int x, int vy, int z, int cell, boolean liquid, int light, int faceHeight, int gRow) {
        if (!liquid) {
            BlockState shown = direction == Direction.UP && vy == gRow ? cover(cell, state) : state;
            int aoDark = direction == Direction.UP ? (job.level() <= 2 ? upAo(x, z, faceHeight) : 0) : downAo(vy, gRow);
            opaqueFlat.addOpaque(direction, x, vy, z, faceHeight, look(shown, biome, direction, light, aoDark, cell));
        } else if (shaderTexturedWater) {
            waterFace(water(), state, biome, direction, x, z, cell, faceHeight, 0);
        } else {
            // Merge water quads at every level in plain mode (world-space tiling in earthplatform_water.fsh)
            // and at coarse levels under shader packs.
            waterFlat.addWater(direction, x, vy, z, faceHeight, state, mergedWaterColour(state, biome, direction, cell, faceHeight));
        }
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
        int[] grid = scratch.colourGrid;
        int[] sTop = scratch.solidTop;
        BlockState[] sTopState = scratch.solidTopState;
        FarSurfacePacket ownPacket = job.packet();
        LevelChunkSection[] ownSections = job.sections();

        // Interior 16 x 16 cells from the fused own-column scan (zero redundant top/at scans).
        for (int z = 0; z < 16; z++) {
            int rowBase = z << 4;
            int gRowBase = (z + 1) * 18 + 1;
            for (int x = 0; x < 16; x++) {
                int cell = rowBase | x;
                int row = sTop[cell];
                BlockState state = sTopState[cell];
                Holder<Biome> biome = row < 0 ? null
                        : ownPacket != null ? ownPacket.biome(x, z)
                        : ownSections[row >> 4].getBiomes().get(x >> 2, (row & 15) >> 2, z >> 2);
                grid[gRowBase + x] = colour(row == groundRows[cell] ? cover(cell, state) : state, biome);
            }
        }

        // 4 cardinal borders from the fused side scan (zero redundant neighbour scans).
        BlockState[] sideColState = scratch.sideColourState;
        Holder<Biome>[] sideColBiome = scratch.sideColourBiome;
        boolean[] sideColKnown = scratch.sideColourKnown;
        // North (wall 0): cz = -1, cx = 0..15
        if (sideColKnown[0]) {
            for (int along = 0; along < 16; along++) grid[along + 1] = colour(sideColState[along], sideColBiome[along]);
        } else {
            System.arraycopy(grid, 19, grid, 1, 16);
        }
        // South (wall 1): cz = 16, cx = 0..15
        if (sideColKnown[1]) {
            for (int along = 0; along < 16; along++) grid[17 * 18 + along + 1] = colour(sideColState[16 + along], sideColBiome[16 + along]);
        } else {
            System.arraycopy(grid, 16 * 18 + 1, grid, 17 * 18 + 1, 16);
        }
        // West (wall 2): cx = -1, cz = 0..15
        if (sideColKnown[2]) {
            for (int along = 0; along < 16; along++) grid[(along + 1) * 18] = colour(sideColState[32 + along], sideColBiome[32 + along]);
        } else {
            for (int along = 0; along < 16; along++) grid[(along + 1) * 18] = grid[(along + 1) * 18 + 1];
        }
        // East (wall 3): cx = 16, cz = 0..15
        if (sideColKnown[3]) {
            for (int along = 0; along < 16; along++) grid[(along + 1) * 18 + 17] = colour(sideColState[48 + along], sideColBiome[48 + along]);
        } else {
            for (int along = 0; along < 16; along++) grid[(along + 1) * 18 + 17] = grid[(along + 1) * 18 + 16];
        }

        // 4 diagonal corners: (-1,-1), (16,-1), (-1,16), (16,16).
        Side[] diagonals = job.diagonals();
        fillDiagonalColour(grid, diagonals, 0, 15, 15, 0, 18 + 1);
        fillDiagonalColour(grid, diagonals, 1, 0, 15, 17, 18 + 16);
        fillDiagonalColour(grid, diagonals, 2, 15, 0, 17 * 18, 16 * 18 + 1);
        fillDiagonalColour(grid, diagonals, 3, 0, 0, 17 * 18 + 17, 16 * 18 + 16);

        int first = grid[0];
        boolean even = true;
        for (int i = 1; i < 18 * 18; i++) {
            if (grid[i] != first) { even = false; break; }
        }
        if (even) return null;
        int[] packed = new int[COLOUR_INTS];
        for (int i = 0; i < 18 * 18 / 2; i++) {
            packed[i] = grid[i << 1] | (grid[(i << 1) | 1] << 16);
        }
        return packed;
    }

    private void fillDiagonalColour(int[] grid, @Nullable Side[] diagonals, int index, int x, int z, int gridAt, int fallbackAt) {
        Side next = diagonals == null ? null : diagonals[index];
        if (next == null || next.sections() == null && next.packet() == null) {
            grid[gridAt] = grid[fallbackAt];
            return;
        }
        int row;
        BlockState state;
        Holder<Biome> biome = null;
        FarSurfacePacket pkt = next.packet();
        if (pkt != null) {
            int cell = (z << 4) | x;
            row = FarRunCandidates.top(pkt, cell, true);
            state = row < 0 ? GROUND : FarRunCandidates.stateAt(pkt, cell, row);
            if (row >= 0) biome = pkt.biome(x, z);
        } else {
            row = FarMesher.top(next.sections(), x, z, true);
            state = at(next.sections(), row, x, z);
            if (row >= 0) biome = next.sections()[row >> 4].getBiomes().get(x >> 2, (row & 15) >> 2, z >> 2);
        }
        grid[gridAt] = colour(state, biome);
    }

    /** The block and biome {@link #colour} was last asked for: next-door voxel columns mostly share both. */
    @Nullable private BlockState colouredState;
    @Nullable private Holder<Biome> colouredBiome;
    private int coloured;

    private int colour(BlockState state, @Nullable Holder<Biome> biome) {
        if (state == colouredState && biome == colouredBiome) return coloured;
        FarFaces.Face face = job.faces().face(state, Direction.UP);
        int rgb = multiply(face.rgb(), job.faces().tint(state, biome, face));
        coloured = (rgb >> 19 & 31) << 10 | (rgb >> 11 & 31) << 5 | rgb >> 3 & 31 | (state.is(BlockTags.LEAVES) ? LEAVES : 0);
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
     * Closes the sides of the ground under the column's lowest row (see {@link #emitBottomCap}) where
     * the next column's ground stops lower still. On a sheer face the next column's ground can end
     * below this column's lowest section; its rows hold no side there and the sky showed through.
     */
    private void emitSidesBelow() {
        Side[] sides = job.sides();
        if (height == 0 || sides == null) return;
        char[] drops = job.drops();
        FarSurfacePacket packet = job.packet();
        for (int wall = 0; wall < 4; wall++) {
            Side next = sides[wall];
            if (next == null || next.sections() == null && next.packet() == null) continue;
            int shift = (job.bottom() - next.bottom()) * 16;
            Direction direction = DIRECTIONS[wall + 2];
            for (int along = 0; along < 16; along++) {
                int x = wall == 2 ? 0 : wall == 3 ? 15 : along, z = wall == 0 ? 0 : wall == 1 ? 15 : along;
                int nx = x + direction.getStepX(), nz = z + direction.getStepZ();
                int sx = nx & 15, sz = nz & 15, cell = z << 4 | x, drop = solidDrop(cell), nDrop = next.drops()[sz << 4 | sx];
                int nFloor = scratch.sideFloor[wall][along];
                // This column's ground without rows of its own ends at the bottom of its lowest one.
                int under = -drop;
                for (int row = scratch.sideSolidFloor[wall][along]; ; row++) {
                    int from = row * voxel - nDrop, to = Math.min(under, from + voxel), nRow = row + shift;
                    if (nFloor != NO_FLOOR && row == scratch.sideFloorRow[wall][along] + 1) from = nFloor;
                    if (from >= under) break;
                    BlockState state = at(job, x, 0, z);
                    if (state.isAir() || seeThrough(state)) state = GROUND;
                    BlockState neighbour = nRow < 0 ? GROUND : nRow >= next.height() ? AIR
                            : next.packet() != null ? next.packet().block(sx, nRow, sz) : at(next.sections(), nRow, sx, sz);
                    // Cubes drawn up close may be air there and draw nothing on this side: what far data has
                    // behind them hides nothing (as in emitSideSlice). The row is this column's, the piece
                    // lies where the next column's drop puts it, as drawn(nx, ...) takes it.
                    if (!(hasDrawn && drawn(nx, row, nz)) && hides(state, neighbour, direction)) continue;
                    Holder<Biome> biome = packet != null ? packet.biome(x, z)
                            : job.sections()[0] == null ? null : job.sections()[0].getBiomes().get(x >> 2, 0, z >> 2);
                    // This column's cubes drawn up close show their own side. The piece lies at the next
                    // column's drop, so the cubes it crosses are asked for by height, not by row.
                    int open = from;
                    if (hasDrawn) {
                        long base = job.bottom() * (16L << job.level());
                        int last = Math.toIntExact(Math.floorDiv(base + Math.floorDiv(to - 1, UNIT), 16L));
                        for (int cy = Math.toIntExact(Math.floorDiv(base + Math.floorDiv(from, UNIT), 16L)); cy <= last; cy++) {
                            if (!cubeDrawn(x, cy, z)) continue;
                            int low = Math.toIntExact((cy * 16L - base) * UNIT);
                            if (open < low) sideBelow(wall, cell, nx, nz, open, low, state, biome, direction);
                            open = low + 16 * UNIT;
                        }
                    }
                    if (open < to) sideBelow(wall, cell, nx, nz, open, to, state, biome, direction);
                }
            }
        }
    }

    /** One piece of a side below the column's lowest row (see {@link #emitSidesBelow}). */
    private void sideBelow(int wall, int cell, int nx, int nz, int from, int to, BlockState state,
            @Nullable Holder<Biome> biome, Direction direction) {
        float surf = surface[cell];
        int drop = solidDrop(cell);
        int light = sideFaceLight(state, false, surf < 0.0F && drop <= voxel, surf, -1, drop, to, nx, nz, 1.0F / UNIT);
        sidePieces.add(wall, cell, from, to, look(state, biome, direction, light, sideAo(wall, nx, nz, from, to), cell), wall + 2);
        foot = Math.min(foot, from);
    }

    /**
     * Closes the top of the implicit {@link FarMesher#GROUND} at {@code vy = -1} wherever an air or
     * water opening or a near-drawn cube reaches the column's base, so cave mouths cannot open into
     * the sky below the column.
     */
    private void emitBottomCap() {
        if (height == 0) return;
        long look = -1L;
        char[] drops = job.drops();
        if (!hasDrawn) {
            int[] sFloor = scratch.solidFloor;
            for (int z = 0; z < 16; z++) {
                int zBase = z << 4;
                for (int x = 0; x < 16; x++) {
                    int cell = zBase | x;
                    if (sFloor[cell] > 0) continue;
                    if (look < 0) look = (long) (recent.id(GROUND, Direction.UP, null, job.textured()) & VOXEL_LOOK_MASK) << 8;
                    opaqueFlat.addOpaque(Direction.UP, x, -1, z, -drops[cell], look);
                }
            }
            return;
        }
        BlockState[] states = this.denseStates;
        for (int z = 0; z < 16; z++) {
            int zBase = z << 4;
            for (int x = 0; x < 16; x++) {
                if (drawn(x, -1, z)) continue;
                int cell = zBase | x;
                if (!drawn(x, 0, z) && hides(GROUND, states == null ? at(job, x, 0, z) : states[cell], Direction.UP)) continue;
                if (look < 0) look = (long) (recent.id(GROUND, Direction.UP, null, job.textured()) & VOXEL_LOOK_MASK) << 8;
                opaqueFlat.addOpaque(Direction.UP, x, -1, z, -drops[cell], look);
            }
        }
    }

    @Nullable private Holder<Biome> emitSideSlice(BlockState state, @Nullable Holder<Biome> biome, Direction direction,
            int x, int vy, int z, int cell, int nx, int row, int nz, int wall, boolean liquid, boolean dryFullSky,
            float surf, int drop, float invUnit, int seamTop, int from, int to, BlockState neighbour, boolean extendedSolid) {
        int group;
        if (!extendedSolid && hasDrawn && drawn(nx, row, nz)) {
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
                waterFace(waterWall(wall), state, biome, direction, x, z, cell, low, to - low);
                return biome;
            }
            if (vy < sideTops[wall][wall < 2 ? x : z] - WALL_DEPTH) return biome;
            group = FIRST_WALL + wall;
        } else {
            group = direction.get3DDataValue();
        }
        if (biome == null) biome = FarMesher.biome(job, x, vy, z);
        if (liquid) {
            waterFace(water(), state, biome, direction, x, z, cell, from, to - from);
        } else {
            int index = direction.get3DDataValue() - 2;
            // Level 0 keeps real block side textures (with grass-side overlays in shader). At levels 1+, project
            // Direction.UP only on gentle short step risers so tall cliffs and vertical walls keep side textures + strata.
            int gRow = groundRows[cell];
            boolean ground = vy == gRow;
            boolean shortRiser = job.level() >= 1 && ground && (to - from) <= Math.max(2 * UNIT, (voxel * 3) / 4);
            int sideLight = sideFaceLight(state, false, dryFullSky, surf, vy, drop, to, nx, nz, invUnit);
            int aoDark = sideAo(index, nx, nz, from, to);
            sidePieces.add(index, cell, from, to,
                    look(shortRiser ? cover(cell, state) : state, biome, shortRiser ? Direction.UP : direction, sideLight, aoDark, cell), group);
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
        long ownCeiling = (long) height * voxel;
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = (z << 4) | x, gy = groundRows[cell];
            if (gy < 0 || drawn(x, gy, z)) continue;
            int atIdx = (z + 1) * 18 + x + 1, origTop = groundHeights.height()[atIdx];
            BlockState gSt = denseStates != null ? denseStates[(gy << 8) | cell] : at(job, x, gy, z);
            int top = downhillSeamTop(x, gy, z, gSt, job.drops()[cell], origTop, ownCeiling, -1, null);
            if (top > origTop) { ext[atIdx] = top; any = true; }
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
                int atIdx = (nz + 1) * 18 + nx + 1, origTop = groundHeights.height()[atIdx];
                int top = downhillSeamTop(nx, gy, nz, at(job, nx, gy, nz), sideDrop, origTop, sideCeiling, wall, next);
                if (top > origTop) { ext[atIdx] = top; any = true; }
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
     * A face's look id, light, 8-bit 4-corner AO darkening, and ground slope, which faces must share to merge.
     * Foliage and undersides keep their own face's normal.
     */
    private long look(BlockState state, Holder<Biome> biome, Direction direction, int light, int aoDark, int cell) {
        int id = recent.id(state, direction, biome, job.textured()) & VOXEL_LOOK_MASK;
        int normal = direction == Direction.DOWN || isFoliage(state) ? 0 : normals[cell];
        return (long) normal << 40 | (long) (aoDark & 0xFF) << 22 | (long) id << 8 | (light & 0xFF);
    }

    /**
     * Packs one voxel face (16 bytes, zero VRAM overhead for 8-bit 4-corner AO):
     * {@code q0}: x[4:0], z[9:5], dir[12:10], width-1[16:13], light[24:17], slotLow[31:25];
     * {@code q1}: y in 1/16 blocks;
     * {@code q2}: extent[19:0], slotHigh[29:20], aoDark3[31:30];
     * {@code q3}: lookId[13:0], aoDark0[15:14], aoDark1[17:16], aoDark2[19:18], normal[31:20].
     */
    void pack(IntArrayList out, int x, int z, Direction direction, int width, int y256, int extent, long look) {
        pack16(out, x, z, direction, width, Math.floorDiv(y256 + 8, 16), extent, look);
    }

    /** Packs one voxel face whose {@code y16} height is already quantized to 1/16 blocks. */
    void pack16(IntArrayList out, int x, int z, Direction direction, int width, int y16, int extent, long look) {
        int slot = job.slot() & VOXEL_SLOT_MASK;
        int light = (int) (look & 0xFF);
        int lookId = (int) ((look >>> 8) & VOXEL_LOOK_MASK);
        int aoDark = (int) ((look >>> 22) & 0xFF);
        int normal = (int) ((look >>> 40) & 0xFFF);
        out.add(x | z << 5 | direction.get3DDataValue() << 10 | (width - 1) << 13 | light << 17 | (slot & 0x7F) << 25);
        out.add(y16);
        out.add(Math.min(extent, 0xFFFFF) | ((slot >>> 7) & 0x3FF) << 20 | ((aoDark >>> 6) & 3) << 30);
        out.add(lookId | (aoDark & 0x3F) << 14 | normal << 20);
    }

    /** 1-entry cache for water face tint/shading across consecutive ocean/lake cells sharing (state, biome, dir). */
    @Nullable private BlockState cachedWaterState;
    @Nullable private Holder<Biome> cachedWaterBiome;
    @Nullable private Direction cachedWaterDir;
    private int cachedWaterShadedRgb, cachedWaterFaceAlpha, cachedWaterColourPacked;

    private void cacheWaterLook(BlockState state, Holder<Biome> biome, Direction direction) {
        if (state == cachedWaterState && biome == cachedWaterBiome && direction == cachedWaterDir) return;
        FarFaces.Face face = job.faces().face(state, direction);
        int tint = job.faces().tint(state, biome, face);
        int dirIdx = direction.get3DDataValue();
        float dirShade = job.shade()[dirIdx];
        int multiplied = multiply(face.rgb(), tint);
        cachedWaterShadedRgb = shade(multiplied, dirShade);
        cachedWaterFaceAlpha = Math.max(COARSE_WATER_ALPHA, face.rgb() >>> 24);
        boolean textured = texturedWater && !face.plain();
        int rgb = textured ? tint : multiplied;
        int alpha = textured ? 255 : cachedWaterFaceAlpha;
        cachedWaterColourPacked = alpha << 24 | (textured ? shade(rgb, dirShade) : cachedWaterShadedRgb);
        cachedWaterState = state;
        cachedWaterBiome = biome;
        cachedWaterDir = direction;
    }

    /** Water this deep or deeper looks the same: {@code earthplatform_water.fsh} reads depths up to it from the alpha. */
    private static final int DEEPEST = io.earthplatform.minecraft.cubic.gen.FarColumn.DEEPEST;
    /**
     * The alpha of each whole block of depth, which {@code earthplatform_water.fsh} turns back into that depth to absorb light
     * by. Whole blocks, as the ground under water is, so the shade steps no more than the ground does; past ten blocks,
     * where one more changes the colour less than any of those, by twos, and past twenty by fours, to merge more faces.
     */
    private static final int[] WATER_DEPTH_ALPHA = new int[DEEPEST + 1];
    static {
        for (int depth = 0; depth <= DEEPEST; depth++) {
            int step = depth < 10 ? 1 : depth < 20 ? 2 : 4;
            WATER_DEPTH_ALPHA[depth] = Math.round(255 * (0.69F + 0.30F * Mth.sqrt(depth / step * step / (float) DEEPEST)));
        }
    }

    static int waterDepthAlpha(float depthBlocks) {
        return WATER_DEPTH_ALPHA[Mth.clamp(Math.round(depthBlocks), 0, DEEPEST)];
    }

    /**
     * How deep a voxel column's water is under a face at {@code faceHeight}: as its column says, or as its voxels do
     * where that is not known or is further from the voxels than they can be wrong, as where the ground was built on.
     */
    private float waterDepth(int cell, int faceHeight) {
        int bedRow = scratch.waterBed[cell];
        float byVoxels = bedRow < 0 ? DEEPEST
                : Math.max(0.0F, (faceHeight - ((bedRow + 1) * voxel - job.drops()[cell])) * (1.0F / UNIT));
        byte[] depths = job.depths();
        int depth = depths == null ? 0 : depths[cell] & 0xFF;
        return depth != 0 && Math.abs(depth - byVoxels) <= v + 1 ? depth : byVoxels;
    }

    /** Vertex ARGB for merged water quads at any level, encoding water-column depth in alpha for plain mode. */
    private int mergedWaterColour(BlockState state, Holder<Biome> biome, Direction direction, int cell, int faceHeight) {
        cacheWaterLook(state, biome, direction);
        int alpha;
        if (job.shaderIds() != null) {
            alpha = cachedWaterFaceAlpha;
        } else {
            alpha = waterDepthAlpha(waterDepth(cell, faceHeight));
        }
        return alpha << 24 | cachedWaterShadedRgb;
    }

    /** One water face drawn on its own, from {@code y} up by {@code height} (both in 1/256 blocks); up and down faces take no height. */
    private void waterFace(BufferBuilder builder, BlockState state, Holder<Biome> biome, Direction direction, int x, int z, int cell, int y, int height) {
        float unit = 1.0F / UNIT;
        int argb = shaderTexturedWater ? colour(state, biome, direction) : mergedWaterColour(state, biome, direction, cell, y + height);
        ShaderBlocks.begin(builder, job.shaderIds(), state, true, x, 0, z);
        face(builder, state, argb, direction, x * v, y * unit, z * v, v, height * unit, v,
                LightTexture.FULL_SKY, shaderTexturedWater);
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
        cacheWaterLook(state, biome, direction);
        return cachedWaterColourPacked;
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

    /**
     * Pooled primitive storage for side face pieces across all 4 cardinal directions x 256 cells.
     * Coalesces vertically touching pieces with matching (look, group) on insertion in O(1),
     * eliminating {@code Piece} objects, per-cell {@code ArrayList}s and {@code stack()} sorting.
     */
    static final class SideScratch {
        private static final int USED_BIT = 1 << 30;
        private static final int INITIAL_PIECES = 256;

        private final int[] head = new int[1024];
        private final int[] tail = new int[1024];
        private final int[] touchedBuckets = new int[1024];
        private int touchedBucketCount;
        /** 64 planes (4 directions x 16 planes): bit {@code u} set when bucket (index, plane, u) received a face. */
        private final int[] planeUMask = new int[64];
        /** Bitmask over the 64 planes with at least one touched bucket so {@link #emitSides} skips all empty buckets. */
        private long activePlanes;

        private int[] from = new int[INITIAL_PIECES];
        private int[] to = new int[INITIAL_PIECES];
        private long[] look = new long[INITIAL_PIECES];
        private int[] group = new int[INITIAL_PIECES];
        private int[] next = new int[INITIAL_PIECES];
        private int count;
        private boolean anyOutOfOrder;

        SideScratch() {
            Arrays.fill(head, -1);
            Arrays.fill(tail, -1);
        }

        void add(int index, int cell, int pFrom, int pTo, long pLook, int pGroup) {
            // Quantize to 1/16 blocks BEFORE merging so cells within 1/16 block coalesce cleanly.
            int f16 = Math.floorDiv(pFrom + 8, 16);
            int t16 = Math.floorDiv(pTo + 8, 16);
            if (t16 <= f16) return;
            int bucket = (index << 8) | cell;
            int t = tail[bucket];
            if (t >= 0) {
                if (to[t] == f16 && look[t] == pLook && group[t] == pGroup) {
                    to[t] = t16;
                    return;
                }
                if (f16 < from[t]) anyOutOfOrder = true;
            }
            int p = count++;
            if (p == from.length) grow();
            from[p] = f16;
            to[p] = t16;
            look[p] = pLook;
            group[p] = pGroup;
            next[p] = -1;
            if (t < 0) {
                head[bucket] = p;
                tail[bucket] = p;
                touchedBuckets[touchedBucketCount++] = bucket;
                boolean alongX = index < 2;
                int plane = alongX ? (cell >>> 4) : (cell & 15);
                int u = alongX ? (cell & 15) : (cell >>> 4);
                int planeIdx = (index << 4) | plane;
                planeUMask[planeIdx] |= 1 << u;
                activePlanes |= 1L << planeIdx;
            } else {
                next[t] = p;
                tail[bucket] = p;
            }
        }

        private void grow() {
            int newCap = from.length * 2;
            from = Arrays.copyOf(from, newCap);
            to = Arrays.copyOf(to, newCap);
            look = Arrays.copyOf(look, newCap);
            group = Arrays.copyOf(group, newCap);
            next = Arrays.copyOf(next, newCap);
        }

        void emitSides(FarColumnMesh builder, IntArrayList[] groups) {
            if (count == 0) return;
            if (anyOutOfOrder) sortAndStackOutOfOrder();
            for (long planes = activePlanes; planes != 0L; planes &= planes - 1L) {
                int planeIdx = Long.numberOfTrailingZeros(planes);
                int index = planeIdx >>> 4;
                int plane = planeIdx & 15;
                int dirBase = index << 8;
                Direction direction = DIRECTIONS[index + 2];
                boolean alongX = index < 2;
                int eastOff = index == 3 ? 1 : 0;
                int southOff = index == 1 ? 1 : 0;
                int uBits = planeUMask[planeIdx];
                for (int rem = uBits; rem != 0; rem &= rem - 1) {
                    int u = Integer.numberOfTrailingZeros(rem);
                    int bucket = dirBase | (alongX ? (plane << 4) | u : (u << 4) | plane);
                    for (int p = head[bucket]; p >= 0; p = next[p]) {
                        int grp = group[p];
                        if ((grp & USED_BIT) != 0) continue;
                        int pf = from[p], pt = to[p];
                        long pl = look[p];
                        int width = 1;
                        while (u + width < 16 && (uBits & (1 << (u + width))) != 0) {
                            int nbBucket = dirBase | (alongX ? (plane << 4) | (u + width) : ((u + width) << 4) | plane);
                            int match = -1;
                            for (int q = head[nbBucket]; q >= 0; q = next[q]) {
                                if (group[q] == grp && from[q] == pf && to[q] == pt && look[q] == pl) {
                                    match = q;
                                    break;
                                }
                            }
                            if (match < 0) break;
                            group[match] = grp | USED_BIT;
                            width++;
                        }
                        int x = alongX ? u : plane + eastOff;
                        int z = alongX ? plane + southOff : u;
                        builder.pack16(groups[grp], x, z, direction, width, pf, pt - pf, pl);
                    }
                }
            }
        }

        private void sortAndStackOutOfOrder() {
            int[] buf = new int[16];
            for (int i = 0; i < touchedBucketCount; i++) {
                int bucket = touchedBuckets[i];
                int n = 0;
                for (int p = head[bucket]; p >= 0; p = next[p]) {
                    if (n == buf.length) buf = Arrays.copyOf(buf, n * 2);
                    buf[n++] = p;
                }
                if (n <= 1) continue;
                for (int a = 1; a < n; a++) {
                    int idx = buf[a], pf = from[idx], b = a - 1;
                    while (b >= 0 && from[buf[b]] > pf) {
                        buf[b + 1] = buf[b];
                        b--;
                    }
                    buf[b + 1] = idx;
                }
                int last = buf[0];
                head[bucket] = last;
                next[last] = -1;
                for (int a = 1; a < n; a++) {
                    int cur = buf[a];
                    if (to[last] == from[cur] && look[last] == look[cur] && group[last] == group[cur]) {
                        to[last] = to[cur];
                    } else {
                        next[last] = cur;
                        next[cur] = -1;
                        last = cur;
                    }
                }
                tail[bucket] = last;
            }
            anyOutOfOrder = false;
        }

        void reset() {
            for (int i = 0; i < touchedBucketCount; i++) {
                int b = touchedBuckets[i];
                head[b] = -1;
                tail[b] = -1;
            }
            for (long planes = activePlanes; planes != 0L; planes &= planes - 1L) {
                planeUMask[Long.numberOfTrailingZeros(planes)] = 0;
            }
            activePlanes = 0L;
            touchedBucketCount = 0;
            count = 0;
            anyOutOfOrder = false;
        }

        void trim() {
            if (from.length > 16384) {
                from = new int[INITIAL_PIECES];
                to = new int[INITIAL_PIECES];
                look = new long[INITIAL_PIECES];
                group = new int[INITIAL_PIECES];
                next = new int[INITIAL_PIECES];
            }
        }
    }

    /** Per-mesher-thread scratch workspace recycled across columns with zero steady-state allocations. */
    static final class MeshScratch {
        boolean inUse;
        final int[] tops = new int[256];
        final int[] groundRows = new int[256];
        final int[] normals = new int[256];
        final float[] surface = new float[256];
        final int[] solidTop = new int[256];
        final BlockState[] solidTopState = new BlockState[256];
        final BlockState[] groundState = new BlockState[256];
        final boolean[] groundAboveFoliage = new boolean[256];
        final int[] solidFloor = new int[256];
        final int[] fullFloor = new int[256];
        final int[][] sideTops = new int[4][16];
        final int[][] sideSurfaces = new int[4][16];
        final int[][] sideSolidFloor = new int[4][16];
        final int[][] sideFullFloor = new int[4][16];
        final BlockState[] sideColourState = new BlockState[64];
        @SuppressWarnings("unchecked") final Holder<Biome>[] sideColourBiome = new Holder[64];
        final boolean[] sideColourKnown = new boolean[4];
        final int[] groundHeight = new int[18 * 18];
        final int[] solidHeight = new int[18 * 18];
        final boolean[] groundKnown = new boolean[18 * 18];
        final FarMesher.GroundHeights groundHeights = new FarMesher.GroundHeights(groundHeight, groundKnown);
        final int[] waterBed = new int[256];
        /** The true height of the ground under each voxel column's water, and along each side (see {@link FarMesher#floor}), with its row there. */
        final int[] floor = new int[256];
        final int[][] sideFloor = new int[4][16], sideFloorRow = new int[4][16];
        final int[] nbFloor = new int[4], nbFloorRow = new int[4];
        final int[] denseLastSolid = new int[256];
        final FarMesher.CoverEdge coverEdge = new FarMesher.CoverEdge();
        final BlockState[] coverA = new BlockState[256];
        final BlockState[] coverB = new BlockState[256];
        final BlockState[] coverSeen = new BlockState[8];
        final int[] coverCounts = new int[8];
        final int[] colourGrid = new int[18 * 18];
        final FarFaceMerger opaqueFlat = new FarFaceMerger();
        final FarFaceMerger waterFlat = new FarFaceMerger();
        final SideScratch sides = new SideScratch();
        final IntArrayList[] groups = newGroups();
        @Nullable BlockState[] denseStates;
        final boolean[] denseSOpen = new boolean[256];
        final boolean[] denseFOpen = new boolean[256];
        final int[] sTop = new int[16], sSolidTop = new int[16], sGround = new int[16], sSFloor = new int[16], sFFloor = new int[16];
        final boolean[] sSOpen = new boolean[16], sFOpen = new boolean[16];
        final BlockState[] sTopState = new BlockState[16], sSolidTopState = new BlockState[16], sGroundState = new BlockState[16];
        final boolean[] sAboveFoliage = new boolean[16];
        final int[] nbRun = new int[4], nbEnd = new int[4], nbHeight = new int[4];
        final int[] nbShift = new int[4], nbDrop = new int[4], nbCell = new int[4];
        final int[] nbWall = new int[4], nbX = new int[4], nbZ = new int[4];
        final int[] dirSolidBuried = new int[4], dirWaterBuried = new int[4];
        final byte[] nbKind = new byte[4];
        final BlockState[] nbState = new BlockState[4];
        final FarSurfacePacket[] nbPacket = new FarSurfacePacket[4];
        final LevelChunkSection[][] nbSections = new LevelChunkSection[4][];

        private static IntArrayList[] newGroups() {
            IntArrayList[] result = new IntArrayList[GROUPS];
            for (int g = 0; g < GROUPS; g++) result[g] = new IntArrayList(256);
            return result;
        }

        BlockState[] denseStates(int size) {
            if (denseStates == null || denseStates.length < size) {
                denseStates = new BlockState[Math.max(size, 4096)];
            }
            return denseStates;
        }

        void release() {
            opaqueFlat.reset();
            waterFlat.reset();
            sides.reset();
            sides.trim();
            for (int g = 0; g < GROUPS; g++) {
                groups[g].clear();
                if (groups[g].elements().length > 65536) groups[g] = new IntArrayList(256);
            }
            Arrays.fill(sideColourBiome, null);
            Arrays.fill(nbPacket, null);
            Arrays.fill(nbSections, null);
            if (denseStates != null && denseStates.length > 65536) denseStates = null;
            inUse = false;
        }
    }
}
