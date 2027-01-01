package io.earthplatform.minecraft.cubic.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import io.earthplatform.minecraft.cubic.CubeKey;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarSurfacePacket;
import io.earthplatform.minecraft.diagnostics.PerfFailures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Builds one far column's faces: every voxel face that touches air, as a box the voxel's size,
 * packed in 16 bytes each (see {@link FarGpu}) for the far terrain's own shader, as Voxy packs its
 * quads. Each voxel column's stack is lowered by its drop so the top lands at the real height, so
 * a side face may be partly hidden by a neighbour that sits lower or higher; only the visible
 * parts are kept. Matching faces merge: flat tops into rectangles, sides into runs. Voxels whose
 * cube the client already draws are left out, and count as air for their neighbours so the seam
 * stays closed. Faces hidden only by the next column go in a separate wall per side, drawn when
 * that column is not (where a finer or coarser level takes over), so level changes never open
 * holes. Water goes in its own block-format mesh, drawn see-through like near water.
 */
final class FarMesher {
    static final BlockState AIR = Blocks.AIR.defaultBlockState(), GROUND = Blocks.STONE.defaultBlockState();
    static final Direction[] DIRECTIONS = Direction.values();
    /**
     * How far below the next column's ground a wall reaches, in voxels: deep enough to close the
     * seam against a coarser or finer level's ground there, which differs by a few voxels at most.
     */
    static final int WALL_DEPTH = 8;
    /** How far below a column's ground it closes seams against cubes drawn up close, in voxels: deep enough for cave openings. */
    static final int SEAM_DEPTH = 64;
    /** Face groups: the column's own faces by direction (down, up, north, south, west, east), then its walls north, south, west, east. */
    static final int GROUPS = 10, FIRST_WALL = 6;
    /**
     * The order groups are stored in: west, north, up, south, east, so the three a camera can see
     * of a column (up and one of each pair of sides) mostly lie side by side and draw as one range.
     */
    static final int[] STORED = {0, 4, 2, 1, 3, 5, 6, 7, 8, 9};
    /** Heights inside the mesher are in 1/256 blocks, as drops are; faces store 1/16 blocks. */
    static final int UNIT = Far.DROP_UNIT;
    /** Smooth-ground face fourth int mask: full 20-bit look id below the 12-bit normal/side code. */
    static final int LOOK_MASK = (1 << 20) - 1;
    /** Voxel face look-id mask (14 bits = 16,384 looks), leaving 6 bits in q3[19:14] + 2 bits in q2[31:30] for 4-corner AO. */
    static final int VOXEL_LOOK_MASK = (1 << 14) - 1;
    /** Voxel face column-slot mask (17 bits = 131,072 slots), freeing q2[31:30] for corner 3 AO. */
    static final int VOXEL_SLOT_MASK = (1 << 17) - 1;

    private FarMesher() {}

    /** A same-level column next to this one: north, south, west, east. */
    record Side(@Nullable LevelChunkSection[] sections, int bottom, char[] drops, @Nullable FarSurfacePacket packet,
                @Nullable LongOpenHashSet drawn, @Nullable byte[] depths) {
        Side(@Nullable LevelChunkSection[] sections, int bottom, char[] drops, @Nullable FarSurfacePacket packet, @Nullable LongOpenHashSet drawn) {
            this(sections, bottom, drops, packet, drawn, null);
        }
        Side(@Nullable LevelChunkSection[] sections, int bottom, char[] drops) { this(sections, bottom, drops, null, null); }
        Side(@Nullable LevelChunkSection[] sections, int bottom, char[] drops, @Nullable FarSurfacePacket packet) {
            this(sections, bottom, drops, packet, null);
        }
        int height() { return packet == null ? (sections == null ? 0 : sections.length * 16) : packet.height(); }
    }

    /** Everything a worker needs; sections are never changed after they arrive, so sharing them is safe. */
    record Job(long key, int version, int level, int slot, int x0, int z0, int bottom, LevelChunkSection[] sections, char[] drops,
               @Nullable Side[] sides, @Nullable Side[] diagonals, @Nullable LongOpenHashSet drawn, boolean textured, FarLooks looks,
               FarFaces faces, @Nullable Object2IntMap<BlockState> shaderIds, float[] shade, float[] white, @Nullable FarSurfacePacket packet,
               int smoothFrom, boolean cutsWater, @Nullable byte[] depths) {
        Job(long key, int version, int level, int slot, int x0, int z0, int bottom, LevelChunkSection[] sections, char[] drops,
            @Nullable Side[] sides, @Nullable Side[] diagonals, @Nullable LongOpenHashSet drawn, boolean textured, FarLooks looks,
            FarFaces faces, @Nullable Object2IntMap<BlockState> shaderIds, float[] shade, float[] white, @Nullable FarSurfacePacket packet,
            int smoothFrom, boolean cutsWater) {
            this(key,version,level,slot,x0,z0,bottom,sections,drops,sides,diagonals,drawn,textured,looks,faces,shaderIds,shade,white,packet,smoothFrom,
                    cutsWater,null);
        }
        Job(long key, int version, int level, int slot, int x0, int z0, int bottom, LevelChunkSection[] sections, char[] drops,
            @Nullable Side[] sides, @Nullable Side[] diagonals, @Nullable LongOpenHashSet drawn, boolean textured, FarLooks looks,
            FarFaces faces, @Nullable Object2IntMap<BlockState> shaderIds, float[] shade, float[] white, @Nullable FarSurfacePacket packet,
            int smoothFrom) {
            this(key,version,level,slot,x0,z0,bottom,sections,drops,sides,diagonals,drawn,textured,looks,faces,shaderIds,shade,white,packet,smoothFrom,
                    EarthView.cutsWater(false));
        }
        Job(long key, int version, int level, int slot, int x0, int z0, int bottom, LevelChunkSection[] sections, char[] drops,
            @Nullable Side[] sides, @Nullable Side[] diagonals, @Nullable LongOpenHashSet drawn, boolean textured, FarLooks looks,
            FarFaces faces, @Nullable Object2IntMap<BlockState> shaderIds, float[] shade, float[] white, @Nullable FarSurfacePacket packet) {
            this(key,version,level,slot,x0,z0,bottom,sections,drops,sides,diagonals,drawn,textured,looks,faces,shaderIds,shade,white,packet,SMOOTH_FROM);
        }
        Job(long key, int version, int level, int slot, int x0, int z0, int bottom, LevelChunkSection[] sections, char[] drops,
            @Nullable Side[] sides, @Nullable Side[] diagonals, @Nullable LongOpenHashSet drawn, boolean textured, FarLooks looks,
            FarFaces faces, @Nullable Object2IntMap<BlockState> shaderIds, float[] shade, float[] white) {
            this(key,version,level,slot,x0,z0,bottom,sections,drops,sides,diagonals,drawn,textured,looks,faces,shaderIds,shade,white,null);
        }
        int height() { return packet == null ? sections.length * 16 : packet.height(); }
        Job resolveEdits() {
            if (packet == null || packet.editCount() == 0) return this;
            return new Job(key, version, level, slot, x0, z0, bottom,
                    packet.materializeForMeshing().toArray(LevelChunkSection[]::new), drops, sides, diagonals,
                    drawn, textured, looks, faces, shaderIds, shade, white, null, smoothFrom, cutsWater, depths);
        }
        Job dense() {
            Side[] plainSides=denseSides(sides),plainDiagonals=denseSides(diagonals);
            if(packet==null&&plainSides==sides&&plainDiagonals==diagonals)return this;
            return new Job(key,version,level,slot,x0,z0,bottom,packet==null?sections:packet.materializeForMeshing().toArray(LevelChunkSection[]::new),drops,
                    plainSides,plainDiagonals,drawn,textured,looks,faces,shaderIds,shade,white,null,smoothFrom,cutsWater,depths);
        }
    }
    /** For {@link #floor}: the ground goes by its voxels. */
    static final int NO_FLOOR = Integer.MIN_VALUE;
    /** How far a still water block's surface stands below its top, in 1/{@link #UNIT} blocks. */
    private static final int WATER_GAP = Math.round((1 - Far.WATER_SURFACE) * UNIT);

    /**
     * Whether the ground under a column's water is drawn where it really stands, rather than where its voxels end. Its
     * neighbours ask this of it too, and must get the same answer: only a column as it came, in runs, and with none of
     * its cubes drawn up close, as what those hide goes by voxels.
     */
    static boolean trueFloors(@Nullable FarSurfacePacket packet, @Nullable LevelChunkSection[] sections, @Nullable LongOpenHashSet drawn, @Nullable byte[] depths) {
        return depths != null && packet != null && sections == null && packet.editCount() == 0 && (drawn == null || drawn.isEmpty());
    }

    /**
     * Where the ground under a voxel column's water really ends, in 1/{@link #UNIT} blocks over the column's base, or
     * {@link #NO_FLOOR}. Voxels put it up to a voxel too low, and at least a whole voxel under the water: two blocks of
     * water over sand were a dark pit 16 blocks deep four levels out, and every level had pits of its own depth, with a
     * straight edge where two levels meet. A depth more than a voxel from what the voxels say is not this ground's.
     */
    static int floor(FarSurfacePacket packet, char[] drops, byte[] depths, int cell, int groundRow, int voxel) {
        int depth = depths[cell] & 0xFF;
        if (depth == 0 || depth == 255 || groundRow < 0) return NO_FLOOR;
        int first = packet.firstRun(cell), run = packet.afterLastRun(cell) - 1;
        while (run >= first && packet.runState(run).isAir()) run--;
        if (run < first || !seeThrough(packet.runState(run))) return NO_FLOOR;
        int surface = (packet.runEnd(run) - 1) * voxel + Math.round(voxel * Far.fill(packet.runState(run))) - drops[cell];
        while (run >= first && seeThrough(packet.runState(run))) run--;
        if (run < first || packet.runEnd(run) != groundRow + 1 || packet.runState(run).isAir()) return NO_FLOOR;
        int floor = surface - depth * UNIT + WATER_GAP;
        return Math.abs(floor - ((groundRow + 1) * voxel - drops[cell])) <= voxel && floor < surface ? floor : NO_FLOOR;
    }

    @Nullable private static Side[] denseSides(@Nullable Side[] sides) {
        if(sides==null)return null;
        Side[] dense=sides;
        for(int i=0;i<dense.length;i++) if(dense[i]!=null && dense[i].packet!=null) {
            if(dense==sides)dense=sides.clone();
            Side side=dense[i];dense[i]=new Side(side.packet.materializeForMeshing().toArray(LevelChunkSection[]::new),side.bottom,side.drops,null,side.drawn,side.depths);
        }
        return dense;
    }
    static net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome(Job job,int x,int row,int z) {
        return job.packet == null ? job.sections[row>>4].getBiomes().get(x>>2,(row&15)>>2,z>>2) : job.packet.biome(x,z);
    }

    /** A finished water mesh and the memory holding it. */
    record Part(MeshData mesh, ByteBufferBuilder memory) {
        void free() { mesh.close(); memory.close(); }
        long bytes() { return mesh.vertexBuffer().remaining(); }
    }

    /**
     * The column's opaque faces, 4 ints each, grouped as {@link #GROUPS} with {@code counts}
     * faces per group in order, the points of its smooth ground (see {@link FarSmoothGround}) or null, and
     * its water, drawn see-through after everything opaque, and in {@code foot} how far in blocks its
     * faces reach under its base, as a negative number, or 0.
     */
    record Built(long key, int version, int[] quads, int[] counts, @Nullable int[] grid, @Nullable int[] colours, @Nullable Part water,
                 @Nullable Part[] waterWalls, float foot) {
        Built(long key, int version, int[] quads, int[] counts, @Nullable int[] grid, @Nullable Part water, @Nullable Part[] waterWalls) {
            this(key, version, quads, counts, grid, null, water, waterWalls, 0.0F);
        }
        /** What is uploaded after the faces: smooth ground's points, or a blocky column's top colours (see {@link FarColumnMesh#colours}), or null. */
        @Nullable int[] points() { return grid != null ? grid : colours; }
        void free() {
            if (water != null) water.free();
            for (Part wall : waterWalls) if (wall != null) wall.free();
        }
        long bytes() {
            long bytes = quads.length * 4L + (points() == null ? 0 : points().length * 4L) + (water == null ? 0 : water.bytes());
            for (Part wall : waterWalls) if (wall != null) bytes += wall.bytes();
            return bytes;
        }
    }

    private static final boolean AUTO_RUNS=Boolean.parseBoolean(System.getProperty("earthplatform.far.runMesher","true"));
    private static final java.util.concurrent.atomic.LongAdder RUN_ATTEMPTS=new java.util.concurrent.atomic.LongAdder(),
            RUN_USED=new java.util.concurrent.atomic.LongAdder(),RUN_FALLBACK=new java.util.concurrent.atomic.LongAdder();
    record RunStats(long attempts,long used,long fallback) {}
    static RunStats runStats(){return new RunStats(RUN_ATTEMPTS.sum(),RUN_USED.sum(),RUN_FALLBACK.sum());}
    static boolean automaticRuns(){return AUTO_RUNS;}
    static Built buildDenseOracle(Job job){return FarColumnMesh.build(job.dense());}
    static Built buildRunPrototype(Job job) {
        if(job.packet==null&&job.level>=3&&!smooth(job)&&(job.drawn==null||job.drawn.isEmpty())) {
            RUN_ATTEMPTS.increment();
            try {
                var packet=FarSurfacePacket.fromDense(job.level,job.bottom,job.sections,job.drops);
                if(packet!=null)job=new Job(job.key,job.version,job.level,job.slot,job.x0,job.z0,job.bottom,job.sections,job.drops,
                        job.sides,job.diagonals,job.drawn,job.textured,job.looks,job.faces,job.shaderIds,job.shade,job.white,packet,job.smoothFrom,job.cutsWater,job.depths);
            }catch(RuntimeException failure){PerfFailures.record(PerfFailures.Stage.RUN_CONVERSION,failure);}
            if(job.packet==null)RUN_FALLBACK.increment();else RUN_USED.increment();
        }
        return buildPrepared(job);
    }
    static Built build(Job job) {
        // With the run mesher switched off for a comparison, columns that came as runs are filled back into sections.
        if (!AUTO_RUNS) return buildPrepared(job.dense());
        return job.packet==null?buildRunPrototype(job):buildPrepared(job);
    }
    private static Built buildPrepared(Job job) {
        return FarColumnMesh.build(job);
    }

    /** Off with {@code -Dearthplatform.far.cacheCoverage=false} to compare the original cube lookup loop. */
    static final boolean CACHE_COVERAGE = Boolean.parseBoolean(System.getProperty("earthplatform.far.cacheCoverage", "true"));

    /**
     * The first level whose ground is drawn smooth. Off by default, so far terrain stays blocks all
     * the way out as Minecraft looks; on with {@code -Dearthplatform.far.smooth=true}, from the level
     * past {@link Far#EDIT_LEVELS}, or a later one with {@code -Dearthplatform.far.smoothFrom}. The
     * levels that show a player's edits always keep their blocks.
     */
    static final int SMOOTH_FROM = Boolean.getBoolean("earthplatform.far.smooth")
            ? Math.clamp(Integer.getInteger("earthplatform.far.smoothFrom", Far.EDIT_LEVELS + 1), Far.EDIT_LEVELS + 1, Far.MAX_LEVEL)
            : Integer.MAX_VALUE;
    /** Grid points along each side of a column's smooth ground: its two edges and the middles of its 16 voxel columns. */
    static final int POINTS = 18;
    /** The levels whose water is textured; further out it is flat-coloured and merged. */
    static final int TEXTURED_WATER_LEVELS = 2;
    /** The least alpha of the flat-coloured water further out. */
    static final int COARSE_WATER_ALPHA = 250;
    /** Face kinds past the six block directions: a piece of smooth ground, and a wall hanging from its edge. */
    static final int SMOOTH_TOP = 6, SMOOTH_WALL = 7;

    /** True when a column's ground is drawn as a smooth surface: a level from its job's first smooth one, with nothing of its ground drawn up close. */
    static boolean smooth(Job job) {
        return smooth(job.level, job.smoothFrom, job.bottom, job.height(), job.drawn);
    }

    static boolean smooth(int level, int smoothFrom, int bottom, int rows, @Nullable LongOpenHashSet drawn) {
        if (level <= Far.EDIT_LEVELS || level < smoothFrom) return false;
        if (drawn == null || drawn.isEmpty()) return true;
        int voxel = Far.voxel(level), baseY = bottom * 16 * voxel, top = baseY + rows * voxel;
        for (long key : drawn) {
            int y = CubeKey.y(key) << 4;
            if (y + 16 > baseY && y < top) return false;
        }
        // Cubes drawn far above or below the column's own height cut no blocky square into its ground.
        return true;
    }

    /** A visible part of a voxel's side, from and to in 1/256 blocks above the column's base. */
    static final class Piece {
        int from, to;
        final long look;
        final int group;
        boolean used;

        Piece(int from, int to, long look, int group) { this.from = from; this.to = to; this.look = look; this.group = group; }
    }

    /** Joins a voxel column's pieces that touch and look the same into one tall piece. */
    static void stack(List<Piece> list) {
        list.sort((a, b) -> Integer.compare(a.from, b.from));
        List<Piece> merged = new ArrayList<>(list.size());
        for (Piece piece : list) {
            Piece last = merged.isEmpty() ? null : merged.getLast();
            if (last != null && last.to == piece.from && last.look == piece.look && last.group == piece.group) last.to = piece.to;
            else merged.add(piece);
        }
        list.clear();
        list.addAll(merged);
    }

    @Nullable static Piece match(@Nullable List<Piece> list, Piece piece) {
        if (list == null) return null;
        for (Piece other : list) {
            if (!other.used && other != piece && other.from == piece.from && other.to == piece.to && other.look == piece.look
                    && other.group == piece.group) return other;
        }
        return null;
    }

    record WaterLook(BlockState state, int argb, Direction direction) {}

    interface Rectangle {
        void accept(Direction direction, int x, int z, int width, int depth, int height, Object look);
    }

    /** The highest voxel row holding anything in each voxel column, or -1 where all is air. */
    static int[] tops(LevelChunkSection[] sections) {
        int[] tops = new int[256];
        for (int i = 0; i < 256; i++) tops[i] = top(sections, i & 15, i >> 4, false);
        return tops;
    }

    static int[] tops(Job job) {
        if (job.packet == null) return tops(job.sections);
        int[] tops = new int[256];
        for (int cell = 0; cell < 256; cell++) tops[cell] = FarRunCandidates.top(job.packet, cell, false);
        return tops;
    }
    private static int top(Side side, int x, int z, boolean solid) {
        return side.packet == null ? top(side.sections, x, z, solid) : FarRunCandidates.top(side.packet, (z << 4) | x, solid);
    }
    static int groundRow(Job job, int x, int z) {
        return job.packet == null ? groundRow(job.sections, x, z) : FarRunCandidates.groundRow(job.packet, (z << 4) | x, foliageTable());
    }
    static int groundRow(Side side, int x, int z) {
        return side.packet == null ? groundRow(side.sections, x, z) : FarRunCandidates.groundRow(side.packet, (z << 4) | x, foliageTable());
    }

    /**
     * For each side (north, south, west, east) and place along it, the highest solid voxel row of
     * the next column's facing edge, in this column's rows; walls only need to reach a little below it.
     */
    static int[][] sideTops(Job job) {
        int[][] tops = new int[4][16];
        for (int side = 0; side < 4; side++) {
            Side next = job.sides == null ? null : job.sides[side];
            for (int along = 0; along < 16; along++) {
                if (next == null || next.sections == null && next.packet == null) { tops[side][along] = Integer.MAX_VALUE; continue; }
                int x = side == 2 ? 15 : side == 3 ? 0 : along, z = side == 0 ? 15 : side == 1 ? 0 : along;
                tops[side][along] = top(next, x, z, true) + (next.bottom - job.bottom) * 16;
            }
        }
        return tops;
    }

    /**
     * For each side (north, south, west, east) and place along it, the height of the top of
     * whatever stands highest in the next column's facing edge, its water's surface or its ground,
     * in 1/{@link #UNIT} blocks above this column's base, or {@link Integer#MIN_VALUE} where unknown.
     */
    static int[][] sideSurfaces(Job job) {
        int[][] surfaces = new int[4][16];
        int voxel = UNIT << job.level;
        for (int side = 0; side < 4; side++) {
            Side next = job.sides == null ? null : job.sides[side];
            for (int along = 0; along < 16; along++) {
                int x = side == 2 ? 15 : side == 3 ? 0 : along, z = side == 0 ? 15 : side == 1 ? 0 : along;
                int row = next == null || next.sections == null && next.packet == null ? -1 : top(next, x, z, false);
                if (row < 0) { surfaces[side][along] = Integer.MIN_VALUE; continue; }
                BlockState state = next.packet == null ? at(next.sections, row, x, z) : packetAt(next.packet, row, x, z);
                row += (next.bottom - job.bottom) * 16;
                surfaces[side][along] = row * voxel + Math.round(voxel * Far.fill(state)) - next.drops[z * 16 + x];
            }
        }
        return surfaces;
    }

    /** The highest voxel row in a voxel column holding anything (or, when {@code solid}, anything but water); below the sections is ground. */
    static int top(@Nullable LevelChunkSection[] sections, int x, int z, boolean solid) {
        for (int si = sections.length - 1; si >= 0; si--) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 15; y >= 0; y--) {
                BlockState state = section.getBlockState(x, y, z);
                if (!state.isAir() && !(solid && seeThrough(state))) return si * 16 + y;
            }
        }
        return -1;
    }

    /** Height of the water's surface above the column's base in each voxel column, in blocks, or below zero where there is none. */
    static float[] surface(Job job, int v) {
        float[] surface = new float[256];
        java.util.Arrays.fill(surface, -1.0F);
        if(job.packet!=null) {
            for(int cell=0;cell<256;cell++) for(int run=job.packet.firstRun(cell);run<job.packet.afterLastRun(cell);run++) {
                BlockState state=job.packet.runState(run);
                if(seeThrough(state)) surface[cell]=Math.max(surface[cell],(job.packet.runEnd(run)-1+Far.fill(state))*v-job.drops[cell]/(float)UNIT);
            }
            return surface;
        }
        LevelChunkSection[] sections = job.sections;
        for (int si = 0; si < sections.length; si++) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                BlockState state = section.getBlockState(x, y, z);
                if (!seeThrough(state)) continue;
                int cell = z * 16 + x;
                float top = (si * 16 + y + Far.fill(state)) * v - job.drops[cell] / (float) UNIT;
                surface[cell] = Math.max(surface[cell], top);
            }
        }
        return surface;
    }

    /** Ground top heights in 1/{@link #UNIT} blocks above this column's base, on an 18 x 18 grid including cardinal neighbours. */
    record GroundHeights(int[] height, boolean[] known) {}

    static GroundHeights groundHeights(Job job, int voxel, int[] groundRows) {
        int[] ground = new int[18 * 18];
        boolean[] known = new boolean[18 * 18];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int cell = z * 16 + x;
            ground[(z + 1) * 18 + x + 1] = (groundRows[cell] + 1) * voxel - job.drops[cell];
            known[(z + 1) * 18 + x + 1] = true;
        }
        for (int side = 0; side < 4 && job.sides != null; side++) {
            Side next = job.sides[side];
            if (next == null || next.sections == null && next.packet == null) continue;
            for (int along = 0; along < 16; along++) {
                int x = side == 2 ? 15 : side == 3 ? 0 : along, z = side == 0 ? 15 : side == 1 ? 0 : along;
                int gx = side == 2 ? 0 : side == 3 ? 17 : along + 1, gz = side == 0 ? 0 : side == 1 ? 17 : along + 1;
                int row = groundRow(next, x, z) + (next.bottom - job.bottom) * 16;
                ground[gz * 18 + gx] = (row + 1) * voxel - next.drops[z * 16 + x];
                known[gz * 18 + gx] = true;
            }
        }
        return new GroundHeights(ground, known);
    }

    /**
     * The ground's slope at each voxel column, from the ground heights either side of it, so a
     * stepped hillside is lit, with or without a shader pack, as the slope it stands for instead
     * of as stripes of lit tops and dark risers. Columns next door give the heights past the
     * edges, where they are known.
     */
    static void fillNormals(int[] height, boolean[] known, int voxel, int[] out) {
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int at = (z + 1) * 18 + x + 1;
            out[(z << 4) | x] = normalCode(slope(height, known, at, 1, voxel), slope(height, known, at, 18, voxel));
        }
    }

    static int[] normals(GroundHeights heights, int voxel) {
        int[] normals = new int[256];
        fillNormals(heights.height, heights.known, voxel, normals);
        return normals;
    }


    /** Rise over run across a voxel column along one axis, from whichever neighbours are known. */
    private static float slope(int[] ground, boolean[] known, int at, int step, int voxel) {
        boolean before = known[at - step], after = known[at + step];
        if (before && after) return (ground[at + step] - ground[at - step]) / (2.0F * voxel);
        if (after) return (ground[at + step] - ground[at]) / (float) voxel;
        if (before) return (ground[at] - ground[at - step]) / (float) voxel;
        return 0.0F;
    }

    /**
     * An upward normal for ground with the given slopes, in 12 bits: x and z from -31 to 31 over
     * 31, each stored plus 32, so 0 never occurs and stands for "use the face's own normal".
     */
    static int normalCode(float slopeX, float slopeZ) {
        float length = (float) Math.sqrt(slopeX * slopeX + 1.0F + slopeZ * slopeZ);
        int nx = Math.round(-slopeX / length * 31.0F) + 32, nz = Math.round(-slopeZ / length * 31.0F) + 32;
        return nx | nz << 6;
    }

    /**
     * The finest level whose ground cover is evened out (see {@link #evenCover}). Level 1, with
     * its 2-block voxels, is included: it is the finest far level, and through a zoom it fills the
     * screen out to tens of kilometres, where left as it came its cover read as a mosaic of flat
     * squares. It does meet the real blocks at the edge of the render distance; 2 leaves it as it
     * was, sitting by them with the cover of its own blocks. On level 1 only natural ground is
     * evened, so what players built stays as built there; levels 2 and up even every block.
     */
    static final int COVER_FROM = Integer.getInteger("earthplatform.far.coverFrom", 1);

    private static final class CoverScratch {
        final BlockState[] temp = new BlockState[256];
        final BlockState[] made = new BlockState[256];
        final BlockState[] seen = new BlockState[8];
        final int[] counts = new int[8];
    }

    private static final ThreadLocal<CoverScratch> COVER_SCRATCH = ThreadLocal.withInitial(CoverScratch::new);

    /**
     * Evens out what the ground shows from voxel to voxel. A far voxel takes the block found at
     * its spot, so where thin snow lies on rock, or grass on scree, neighbouring voxels flip
     * between the two and a mountainside reads as salt and pepper rather than snowfields and
     * rock. A voxel whose neighbours clearly agree on something else takes that on instead, twice
     * over, so lone specks go and patches round off, the way a snowfield or a meadow looks from
     * afar. Its shape and height stay as they are. Ground under a tree top shows nothing and has
     * no say: from 16-block voxels a forest's leaves lie on the stone voxel under them, and that
     * hidden stone outvoted the grass of every clearing, which stood as pale stone squares in
     * the forest while the coarse levels stood in after arriving. On level 1 only natural ground
     * takes part (see {@link #natural}): what a player built, a path or a marker of wool a voxel
     * wide, keeps its own block there and does not lend it to its neighbours, so does any other
     * block the generator lays that is not natural ground. From level 2 up every ground block
     * takes part, built or not, as it always has, but what is built only heeds ground about as high
     * as itself: the fort round a statue and the street round a tower are not what their tops show.
     * A low roof stands over the street as well, if by less than a coarse voxel (see {@link #offLevel}).
     */
    @Nullable static BlockState[] evenCover(Job job, int[] groundRows) {
        CoverScratch scratch = COVER_SCRATCH.get();
        BlockState[] cover = new BlockState[256];
        byte[] foliageTbl = foliageTable();
        byte[] naturalTbl = job.level() == Far.MIN_LEVEL ? naturalTable() : null;
        BlockState first = null;
        boolean mixed = false;
        for (int cell = 0; cell < 256; cell++) {
            int row = groundRows[cell];
            if (row < 0) continue;
            int x = cell & 15, z = cell >> 4;
            if (foliage(foliageTbl, at(job, x, row + 1, z))) continue;
            BlockState state = at(job, x, row, z);
            if (naturalTbl != null && !natural(naturalTbl, state)) continue;
            cover[cell] = state;
            if (first == null) first = state;
            else if (state != first) mixed = true;
        }
        if (first == null) return null;
        if (!mixed) return cover;
        // The second pass writes over the cover, and what the ground was made of has to outlast it.
        BlockState[] next = scratch.temp, made = scratch.made;
        System.arraycopy(cover, 0, made, 0, 256);
        CoverEdge edge = coverEdge(job);
        if (!evenCoverPass(made, cover, next, groundRows, job.drops(), edge, job.level(), naturalTable(), scratch.seen, scratch.counts)) return cover;
        evenCoverPass(made, next, cover, groundRows, job.drops(), edge, job.level(), naturalTable(), scratch.seen, scratch.counts);
        return cover;
    }

    /** Zero-allocation ping-pong {@link #evenCover} from pre-scanned ground states, foliage flags and heights, and the ground a cell past the edges. */
    @Nullable static BlockState[] evenCoverFromGround(BlockState[] groundStates, boolean[] groundAboveFoliage,
                                                      int[] groundRows, char[] drops, CoverEdge edge, int level, byte[] naturalTbl,
                                                      BlockState[] coverA, BlockState[] coverB,
                                                      BlockState[] seen, int[] counts) {
        BlockState first = null;
        boolean mixed = false;
        for (int cell = 0; cell < 256; cell++) {
            int row = groundRows[cell];
            if (row < 0 || groundAboveFoliage[cell]) {
                coverA[cell] = null;
                continue;
            }
            BlockState state = groundStates[cell];
            if (level == Far.MIN_LEVEL && !natural(naturalTbl, state)) {
                coverA[cell] = null;
                continue;
            }
            coverA[cell] = state;
            if (first == null) first = state;
            else if (state != first) mixed = true;
        }
        if (first == null) return null;
        if (!mixed) return coverA;
        if (!evenCoverPass(groundStates, coverA, coverB, groundRows, drops, edge, level, naturalTbl, seen, counts)) return coverA;
        evenCoverPass(groundStates, coverB, coverA, groundRows, drops, edge, level, naturalTbl, seen, counts);
        return coverA;
    }

    /**
     * The ground a cell past each edge (north, south, west, east, 16 each), for {@link #offLevel}: the top of its voxel row by
     * {@link #stepTo}'s measure, without what is known of a sea's bed, as the heights inside are, and what it has to say there.
     */
    static final class CoverEdge {
        static final byte UNSEEN = 0, NO_SAY = 1, NATURAL = 2, BUILT = 3;
        final int[] height = new int[64];
        final byte[] kind = new byte[64];

        /** A side that has not come, in scratch that held another one. */
        void unseen(int wall) {
            java.util.Arrays.fill(kind, wall << 4, wall + 1 << 4, UNSEEN);
        }

        /** Ground under a tree top has no say, nor on level 1 what is built, both as in {@link #evenCoverFromGround}. */
        void set(int at, int top, @Nullable BlockState ground, boolean aboveFoliage, int level, byte[] naturalTbl) {
            height[at] = top;
            boolean natural = ground != null && natural(naturalTbl, ground);
            kind[at] = ground == null || aboveFoliage || level == Far.MIN_LEVEL && !natural ? NO_SAY : natural ? NATURAL : BUILT;
        }
    }

    private static CoverEdge coverEdge(Job job) {
        CoverEdge edge = new CoverEdge();
        int voxel = Far.DROP_UNIT << job.level;
        for (int side = 0; side < 4 && job.sides != null; side++) {
            Side next = job.sides[side];
            if (next == null || next.sections == null && next.packet == null) continue;
            for (int along = 0; along < 16; along++) {
                int x = side == 2 ? 15 : side == 3 ? 0 : along, z = side == 0 ? 15 : side == 1 ? 0 : along, row = groundRow(next, x, z);
                BlockState ground = row < 0 ? null : next.packet == null ? at(next.sections, row, x, z) : packetAt(next.packet, row, x, z);
                BlockState above = next.packet == null ? at(next.sections, row + 1, x, z) : packetAt(next.packet, row + 1, x, z);
                edge.set(side << 4 | along, (row + (next.bottom - job.bottom) * 16) * voxel - next.drops[z << 4 | x], ground,
                        foliage(foliageTable(), above), job.level, naturalTable());
            }
        }
        return edge;
    }

    /**
     * One pass from {@code src} to {@code dst}. {@code made} is the ground before any pass, which says what is built, for a cell
     * and for those round it. So it can be neither of the two.
     */
    private static boolean evenCoverPass(BlockState[] made, BlockState[] src, BlockState[] dst, int[] groundRows, char[] drops, CoverEdge edge, int level, byte[] naturalTbl,
                                         BlockState[] seen, int[] counts) {
        boolean changed = false;
        // Three quarters of a voxel: more than a road climbs from one to the next, less than anything that stands out.
        int voxel = Far.DROP_UNIT << level, apart = voxel * 3 / 4;
        for (int cell = 0; cell < 256; cell++) {
            BlockState own = src[cell];
            if (own == null) {
                dst[cell] = null;
                continue;
            }
            int x = cell & 15, z = cell >> 4, same = 0;
            boolean built = !natural(naturalTbl, made[cell]);
            int height = !built ? 0 : groundRows[cell] * voxel - drops[cell];
            BlockState best = null;
            int bestCount = 0;
            int kinds = 0;
            int zMin = z > 0 ? z - 1 : 0, zMax = z < 15 ? z + 1 : 15;
            int xMin = x > 0 ? x - 1 : 0, xMax = x < 15 ? x + 1 : 15;
            for (int nz = zMin; nz <= zMax; nz++) {
                int rowBase = nz << 4;
                for (int nx = xMin; nx <= xMax; nx++) {
                    if (nx == x && nz == z) continue;
                    BlockState other = src[rowBase | nx];
                    if (other == null) continue;
                    if (built && Math.abs(groundRows[rowBase | nx] * voxel - drops[rowBase | nx] - height) > apart) continue;
                    if (other == own) { same++; continue; }
                    int k = 0;
                    while (k < kinds && seen[k] != other) k++;
                    int c;
                    if (k == kinds) {
                        seen[kinds] = other;
                        counts[kinds] = 1;
                        kinds++;
                        c = 1;
                    } else {
                        c = ++counts[k];
                    }
                    if (c > bestCount) { bestCount = c; best = other; }
                }
            }
            if (best != null && bestCount >= same + 2 && bestCount - offLevel(made, src, groundRows, drops, edge, level, naturalTbl, cell, best) >= same + 2) {
                dst[cell] = best;
                changed = true;
            } else {
                dst[cell] = own;
            }
        }
        return changed;
    }

    /**
     * How many of the neighbours that show {@code best} a cell should not heed, as it stands over them like the roof of a low
     * house over a street, or lies under them like a yard between houses. That takes a storey, and a built block on one of the
     * two sides: natural ground is as steep as it likes. Nor does it count where the ground goes on up or down on the cell's
     * other side, as along a road on a slope. Ground past the column's edge shows nothing here, but it says whether there is a
     * slope. Where that is not known, past a corner or a side that has not come, see {@link #across}.
     */
    private static int offLevel(BlockState[] made, BlockState[] src, int[] groundRows, char[] drops, CoverEdge edge, int level, byte[] naturalTbl, int cell, BlockState best) {
        int apart = (Far.DROP_UNIT << level) * 3 / 4, under = 0, over = 0, bestUnder = 0, bestOver = 0;
        boolean built = !natural(naturalTbl, made[cell]);
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dz == 0) continue;
            int rise = stepTo(made, src, groundRows, drops, edge, level, naturalTbl, cell, dx, dz);
            if (rise == UNKNOWN) rise = across(made, src, groundRows, drops, edge, level, naturalTbl, cell, dx, dz);
            if (rise == 0) continue;
            int x = (cell & 15) + dx, z = (cell >> 4) + dz;
            // What a built cell is too far from to have heeded at all is not to be taken off a second time.
            boolean counted = x >= 0 && z >= 0 && x < 16 && z < 16 && src[z << 4 | x] == best && (!built || Math.abs(rise) <= apart);
            if (rise < 0) { under++; if (counted) bestUnder++; }
            else { over++; if (counted) bestOver++; }
        }
        return under >= over + 2 ? bestUnder : over >= under + 2 ? bestOver : 0;
    }

    private static final int UNKNOWN = Integer.MAX_VALUE;

    /** The least a house has up to its eaves, two and a half blocks. Over the coarsest voxels ground varies by more. */
    private static int storey(int level) {
        return Math.max(Far.DROP_UNIT * 5 / 2, (Far.DROP_UNIT << level) / 4);
    }

    /** How far the ground beside a cell is above it, if by a storey or more and with something built on one side of the step; otherwise 0. */
    private static int stepTo(BlockState[] made, BlockState[] src, int[] groundRows, char[] drops, CoverEdge edge, int level, byte[] naturalTbl, int cell, int dx, int dz) {
        int x = (cell & 15) + dx, z = (cell >> 4) + dz, top;
        boolean natural, pastX = x < 0 || x > 15, pastZ = z < 0 || z > 15;
        if (pastX && pastZ) return UNKNOWN;
        if (pastX || pastZ) {
            int at = pastZ ? (z < 0 ? 0 : 16) + x : (x < 0 ? 32 : 48) + z;
            byte kind = edge.kind[at];
            if (kind == CoverEdge.UNSEEN) return UNKNOWN;
            if (kind == CoverEdge.NO_SAY) return 0;
            natural = kind == CoverEdge.NATURAL;
            top = edge.height[at];
        } else {
            int at = z << 4 | x;
            if (src[at] == null) return 0;
            natural = natural(naturalTbl, made[at]);
            top = (groundRows[at] * Far.DROP_UNIT << level) - drops[at];
        }
        if (natural && natural(naturalTbl, made[cell])) return 0;
        int rise = top - (groundRows[cell] * Far.DROP_UNIT << level) + drops[cell];
        return Math.abs(rise) < storey(level) ? 0 : rise;
    }

    /**
     * The step to a neighbour that is not known, from the one on the cell's other side: on a slope the ground goes on as it does
     * there. It is a slope if it goes on that way a cell further in as well, by half a storey. A house over its street does not,
     * and there the ground is taken to be level, or the street behind a roof at the edge would stand as high over it as it lies
     * under it.
     */
    private static int across(BlockState[] made, BlockState[] src, int[] groundRows, char[] drops, CoverEdge edge, int level, byte[] naturalTbl, int cell, int dx, int dz) {
        int step = stepTo(made, src, groundRows, drops, edge, level, naturalTbl, cell, -dx, -dz);
        if (step == 0 || step == UNKNOWN) return 0;
        int x = (cell & 15) - 2 * dx, z = (cell >> 4) - 2 * dz;
        if (x >= 0 && z >= 0 && x < 16 && z < 16) {
            int far = z << 4 | x, near = far + dz * 16 + dx, on = (groundRows[far] - groundRows[near]) * (Far.DROP_UNIT << level) - drops[far] + drops[near];
            if ((step < 0 ? -on : on) < storey(level) / 2) return 0;
        }
        return -step;
    }

    /** Lock-free registry-id tag cache, invalidated automatically whenever tags are rebound. */
    private static final class TagCache {
        final int signature;
        final byte[] flags; // 0 = unknown, 1 = false, 2 = true

        TagCache(int signature, int size) {
            this.signature = signature;
            this.flags = new byte[size];
        }
    }

    private static volatile TagCache naturalCache;
    private static volatile TagCache foliageCache;
    private static volatile net.minecraft.core.HolderSet.Named<Block>[] naturalTagSets;
    private static volatile net.minecraft.core.HolderSet.Named<Block>[] foliageTagSets;

    /** Clears cached block-tag lookup tables on resource/datapack reload. */
    static void invalidateTagCaches() {
        naturalCache = null;
        foliageCache = null;
    }

    @SuppressWarnings("unchecked")
    private static net.minecraft.core.HolderSet.Named<Block>[] naturalSets() {
        var sets = naturalTagSets;
        if (sets != null) return sets;
        sets = new net.minecraft.core.HolderSet.Named[] {
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.DIRT),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.SAND),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.SNOW),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.ICE),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.BASE_STONE_OVERWORLD),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.TERRACOTTA)
        };
        naturalTagSets = sets;
        return sets;
    }

    @SuppressWarnings("unchecked")
    private static net.minecraft.core.HolderSet.Named<Block>[] foliageSets() {
        var sets = foliageTagSets;
        if (sets != null) return sets;
        sets = new net.minecraft.core.HolderSet.Named[] {
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.LEAVES),
                BuiltInRegistries.BLOCK.getOrCreateTag(BlockTags.LOGS)
        };
        foliageTagSets = sets;
        return sets;
    }

    private static int tagSetsHash(net.minecraft.core.HolderSet.Named<Block>[] sets) {
        int h = 1;
        for (var set : sets) {
            int size = set.size();
            int th = 0;
            if (size > 0) {
                th = size * 31 + System.identityHashCode(set.get(0));
                if (size > 1) th = th * 31 + System.identityHashCode(set.get(size - 1));
            }
            h = h * 31 + th;
        }
        return h;
    }

    static byte[] naturalTable() {
        int sig = tagSetsHash(naturalSets());
        int size = Block.BLOCK_STATE_REGISTRY.size();
        TagCache cache = naturalCache;
        if (cache != null && cache.signature == sig && cache.flags.length >= size) return cache.flags;
        TagCache fresh = new TagCache(sig, Math.max(size, 1));
        naturalCache = fresh;
        return fresh.flags;
    }

    static byte[] foliageTable() {
        int sig = tagSetsHash(foliageSets());
        int size = Block.BLOCK_STATE_REGISTRY.size();
        TagCache cache = foliageCache;
        if (cache != null && cache.signature == sig && cache.flags.length >= size) return cache.flags;
        TagCache fresh = new TagCache(sig, Math.max(size, 1));
        foliageCache = fresh;
        return fresh.flags;
    }

    private static boolean extraGround(Block block) {
        return block == Blocks.GRAVEL || block == Blocks.CLAY || block == Blocks.SANDSTONE
                || block == Blocks.RED_SANDSTONE || block == Blocks.CALCITE || block == Blocks.SMOOTH_BASALT
                || block == Blocks.BLACKSTONE || block == Blocks.PACKED_MUD;
    }

    private static boolean computeNatural(BlockState state) {
        Block block = state.getBlock();
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.SNOW) || state.is(BlockTags.ICE)
                || state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.TERRACOTTA)
                || extraGround(block) || block instanceof HugeMushroomBlock;
    }

    static boolean natural(byte[] table, BlockState state) {
        int id = Block.getId(state);
        if (id >= 0 && id < table.length) {
            byte cached = table[id];
            if (cached != 0) return cached == 2;
            boolean result = computeNatural(state);
            table[id] = result ? (byte) 2 : (byte) 1;
            return result;
        }
        return computeNatural(state);
    }

    /**
     * Whether a ground block is one the generator lays as ground cover, the only kind {@link #evenCover}
     * works on at level 1; from level 2 up it works on every block. A far voxel holds only a block, not whether a player put it there, so what was built is
     * told from natural ground by its material: soils, sands, snow, ice, base rocks and terracottas by
     * tag, the few other ground blocks the generator lays (above), and the mushroom blocks it stands as
     * a huge mushroom's cap. A natural block that is missing from these is simply left as it is on level 1. A
     * pattern a player makes from natural blocks, such as a gravel path on grass, is evened like the
     * ground it lies on.
     */
    static boolean natural(BlockState state) {
        return natural(naturalTable(), state);
    }

    /** The highest voxel row of ground in a voxel column: solid, not water and not foliage. */
    static int groundRow(LevelChunkSection[] sections, int x, int z) {
        byte[] foliageTbl = foliageTable();
        for (int si = sections.length - 1; si >= 0; si--) {
            LevelChunkSection section = sections[si];
            if (section == null || section.hasOnlyAir()) continue;
            for (int y = 15; y >= 0; y--) {
                BlockState state = section.getBlockState(x, y, z);
                if (!state.isAir() && !seeThrough(state) && !foliage(foliageTbl, state)) return si * 16 + y;
            }
        }
        return -1;
    }

    static boolean foliage(byte[] table, BlockState state) {
        int id = Block.getId(state);
        if (id >= 0 && id < table.length) {
            byte cached = table[id];
            if (cached != 0) return cached == 2;
            boolean result = state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS);
            table[id] = result ? (byte) 2 : (byte) 1;
            return result;
        }
        return state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS);
    }

    /** Trees, which stand on the ground rather than shape it. */
    static boolean foliage(BlockState state) {
        return foliage(foliageTable(), state);
    }

    /** Water, which is drawn see-through after the opaque terrain; lava and the rest are opaque. */
    static boolean seeThrough(BlockState state) {
        // Most voxels hold no fluid; asking the tag for those cost a third of meshing.
        var fluid = state.getFluidState();
        return !fluid.isEmpty() && fluid.is(FluidTags.WATER);
    }

    /** Which neighbouring column a voxel position outside this one lies in (north, south, west, east), or -1 inside. */
    static int side(int x, int z) {
        return z < 0 ? 0 : z > 15 ? 1 : x < 0 ? 2 : x > 15 ? 3 : -1;
    }

    /**
     * Whether a neighbouring voxel covers this voxel's face on its side. Water is see-through, so
     * it only covers water: above and below it, and beside it where it stands at least as high.
     */
    static boolean hides(BlockState state, BlockState neighbour, Direction direction) {
        if (neighbour.isAir()) return false;
        if (!seeThrough(neighbour)) return true;
        if (!seeThrough(state)) return false;
        return direction.getAxis() == Direction.Axis.Y || Far.fill(state) <= Far.fill(neighbour);
    }

    /** The voxel at a position relative to this column; below a column's sections is ground, above is air. */
    static BlockState at(Job job, int x, int vy, int z) {
        if (x >= 0 && x < 16 && z >= 0 && z < 16) return job.packet == null ? at(job.sections, vy, x, z) : packetAt(job.packet, vy, x, z);
        Side side = job.sides == null ? null : job.sides[side(x, z)];
        if (side == null || side.sections == null && side.packet == null || (x < 0 || x > 15) && (z < 0 || z > 15)) return AIR;
        int row = vy + (job.bottom - side.bottom) * 16;
        return side.packet == null ? at(side.sections, row, x & 15, z & 15) : packetAt(side.packet, row, x & 15, z & 15);
    }

    static BlockState packetAt(FarSurfacePacket packet, int row, int x, int z) {
        return FarRunCandidates.stateAt(packet, (z << 4) | x, row);
    }

    static BlockState at(LevelChunkSection[] sections, int vy, int x, int z) {
        if (vy < 0) return GROUND;
        int si = vy >> 4;
        if (si >= sections.length || sections[si] == null || sections[si].hasOnlyAir()) return AIR;
        return sections[si].getBlockState(x, vy & 15, z);
    }

    /**
     * The drop of a voxel column here or on the facing edge of a cardinal neighbour column;
     * missing neighbours, corners and out-of-footprint queries fall back to this column's clamped edge.
     */
    static int drop(char[] drops, @Nullable Side[] sides, int x, int z) {
        if (x >= 0 && x <= 15 && z >= 0 && z <= 15) return drops[z * 16 + x];
        if (sides != null) {
            int wall = -1;
            if (z >= 0 && z <= 15) {
                if (x == -1) wall = 2;
                else if (x == 16) wall = 3;
            } else if (x >= 0 && x <= 15) {
                if (z == -1) wall = 0;
                else if (z == 16) wall = 1;
            }
            if (wall >= 0) {
                Side side = sides[wall];
                if (side != null && side.drops != null) return side.drops[(z & 15) * 16 + (x & 15)];
            }
        }
        return drops[Mth.clamp(z, 0, 15) * 16 + Mth.clamp(x, 0, 15)];
    }

    /**
     * True when the cubes under a voxel are all drawn by the cube renderer. A voxel is drawn lowered by its column's
     * drop, so it can reach into the cube below its own row: with only the air cube above the ground compiled, a far
     * water voxel lowered into a cube still loading would otherwise vanish and leave a hole down to the sky.
     */
    static boolean drawn(Job job, int x, int vy, int z) {
        return drawn(job.drawn, job.level, job.x0, job.z0, job.bottom, x, vy, z, drop(job.drops, job.sides, x, z));
    }

    static boolean drawn(@Nullable LongOpenHashSet drawn, int level, int x0, int z0, int bottom, int x, int vy, int z, int drop) {
        if (drawn == null || drawn.isEmpty()) return false;
        int v = 1 << level;
        int bx = x0 + x * v, by = bottom * (Far.SIZE << level) + vy * v, bz = z0 + z * v;
        int low = by - Mth.positiveCeilDiv(drop, Far.DROP_UNIT), high = by + v - 1 - drop / Far.DROP_UNIT, cubes = Math.max(1, v >> 4);
        for (int cy = low >> 4; cy <= high >> 4; cy++) for (int cz = bz >> 4; cz < (bz >> 4) + cubes; cz++)
            for (int cx = bx >> 4; cx < (bx >> 4) + cubes; cx++) if (!drawn.contains(CubeKey.pack(cx, cy, cz))) return false;
        return true;
    }

    /** True when every near cube covered by voxel column {@code (x, z)} at cube row {@code cy} is drawn. */
    static boolean cubeDrawn(Job job, int x, int cy, int z) {
        return cubeDrawn(job.drawn, job.level, job.x0, job.z0, x, cy, z);
    }

    static boolean cubeDrawn(@Nullable LongOpenHashSet drawn, int level, int x0, int z0, int x, int cy, int z) {
        if (drawn == null || drawn.isEmpty()) return false;
        int v = 1 << level, cubes = Math.max(1, v >> 4);
        int bx = x0 + x * v, bz = z0 + z * v;
        for (int cz = bz >> 4; cz < (bz >> 4) + cubes; cz++)
            for (int cx = bx >> 4; cx < (bx >> 4) + cubes; cx++)
                if (!drawn.contains(CubeKey.pack(cx, cy, cz))) return false;
        return true;
    }

    /** True when any near cube overlapped by voxel column {@code (x, z)} at cube row {@code cy} is drawn. */
    static boolean anyCubeDrawn(Job job, int x, int cy, int z) {
        return anyCubeDrawn(job.drawn, job.level, job.x0, job.z0, x, cy, z);
    }

    static boolean anyCubeDrawn(@Nullable LongOpenHashSet drawn, int level, int x0, int z0, int x, int cy, int z) {
        if (drawn == null || drawn.isEmpty()) return false;
        int v = 1 << level, cubes = Math.max(1, v >> 4);
        int bx = x0 + x * v, bz = z0 + z * v;
        for (int cz = bz >> 4; cz < (bz >> 4) + cubes; cz++)
            for (int cx = bx >> 4; cx < (bx >> 4) + cubes; cx++)
                if (drawn.contains(CubeKey.pack(cx, cy, cz))) return true;
        return false;
    }

    /** Corners in order top-left, bottom-left, bottom-right, top-right as seen from outside. */
    static void quad(BufferBuilder builder, int argb, int light, float nx, float ny, float nz, float u0, float v0, float u1, float v1,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz) {
        builder.addVertex(ax, ay, az).setColor(argb).setUv(u0, v0).setLight(light).setNormal(nx, ny, nz);
        builder.addVertex(bx, by, bz).setColor(argb).setUv(u0, v1).setLight(light).setNormal(nx, ny, nz);
        builder.addVertex(cx, cy, cz).setColor(argb).setUv(u1, v1).setLight(light).setNormal(nx, ny, nz);
        builder.addVertex(dx, dy, dz).setColor(argb).setUv(u1, v0).setLight(light).setNormal(nx, ny, nz);
    }

    static int multiply(int a, int b) {
        return (a >> 16 & 255) * (b >> 16 & 255) / 255 << 16 | (a >> 8 & 255) * (b >> 8 & 255) / 255 << 8 | (a & 255) * (b & 255) / 255;
    }

    static int shade(int rgb, float shade) {
        int r = Math.min(255, (int) ((rgb >> 16 & 255) * shade)), g = Math.min(255, (int) ((rgb >> 8 & 255) * shade));
        int b = Math.min(255, (int) ((rgb & 255) * shade));
        return r << 16 | g << 8 | b;
    }
}
