package io.earthplatform.minecraft.cubic.gen;

import io.earthplatform.minecraft.cubic.far.Far;
import java.io.*;
import java.util.*;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * A far column as exact vertical runs: for each of its 256 voxel columns, the few spans of one block
 * from the bottom up. The base and its revisioned sparse block overlay are immutable. The server sends
 * and keeps a column this way where its generator can make one (see {@link CubeGenerator#farColumnCompact});
 * trees and rock layers are runs too. Columns with builds standing in them, and the few too broken up for
 * {@link #MAX_RUNS} runs or {@link #MAX_BYTES}, stay dense sections.
 */
public final class FarSurfacePacket {
    private static final int MAGIC = 0x45505231, VERSION = 2;
    public static final int MAX_RUNS = 8192, MAX_EDITS = 16384, MAX_BYTES = 1 << 20;
    public record Run(int end, BlockState state) {
        public Run { Objects.requireNonNull(state); }
    }
    public record Edit(int x, int row, int z, BlockState state) {
        public Edit { Objects.requireNonNull(state); }
    }
    private final int level, bottom, height, runCount;
    private final int[] offsets;
    /** Exclusive row end in the high word, exact registry block-state id in the low word. */
    private final long[] runs;
    private final short[] drops;
    private final Holder<Biome> initialBiome;
    private final List<Holder<Biome>> biomes;
    private final long revision;
    private final Map<Integer, BlockState> edits;

    private record Runs(int[] offsets, long[] words) {}
    public FarSurfacePacket(int level, int bottom, int height, short[] drops, Holder<Biome> initialBiome,
                            List<Holder<Biome>> biomes, List<List<Run>> columns) {
        this(level, bottom, height, drops, initialBiome, biomes, pack(columns));
    }
    private static Runs pack(List<List<Run>> columns) {
        if (columns.size() != 256) throw new IllegalArgumentException("Invalid column count");
        int total = 0;
        for (var column : columns) {
            if (column.isEmpty() || (total += column.size()) > MAX_RUNS) throw new IllegalArgumentException("Run budget exceeded");
        }
        int[] offsets = new int[257]; long[] words = new long[total]; int at = 0;
        for (int cell = 0; cell < 256; cell++) {
            for (Run run : columns.get(cell)) words[at++] = (long) run.end << 32 | (Block.getId(run.state) & 0xffffffffL);
            offsets[cell + 1] = at;
        }
        return new Runs(offsets, words);
    }
    /**
     * Package-private trusted ownership transfer from the generator / {@link #fromDense}: the arrays have no
     * surviving mutable aliases and every packed run was constructed directly from valid {@link Block#getId} states.
     */
    static FarSurfacePacket generated(int level, int bottom, int height, short[] drops, Holder<Biome> initialBiome,
                                      List<Holder<Biome>> biomes, int[] offsets, long[] words) {
        if (level < Far.FINEST_LEVEL || level > Far.MAX_LEVEL || height < 16 || height % 16 != 0
                || height > Far.MAX_SECTIONS * 16 || drops.length != 256 || biomes.size() != 16
                || offsets.length != 257 || offsets[0] != 0 || offsets[256] > MAX_RUNS
                || offsets[256] > words.length) throw new IllegalArgumentException("Unsupported surface packet dimensions");
        return new FarSurfacePacket(level, bottom, height, drops, Objects.requireNonNull(initialBiome),
                List.copyOf(biomes), offsets, words, offsets[256], 0L, Map.of());
    }
    private FarSurfacePacket(int level, int bottom, int height, short[] drops, Holder<Biome> initialBiome,
                             List<Holder<Biome>> biomes, Runs data) {
        if (level < Far.FINEST_LEVEL || level > Far.MAX_LEVEL || height < 16 || height % 16 != 0
                || height > Far.MAX_SECTIONS * 16 || drops.length != 256 || biomes.size() != 16
                || data.offsets.length != 257 || data.offsets[0] != 0 || data.offsets[256] > MAX_RUNS
                || data.offsets[256] > data.words.length) throw new IllegalArgumentException("Unsupported surface packet dimensions");
        this.level = level; this.bottom = bottom; this.height = height;
        this.drops = drops.clone(); this.initialBiome = Objects.requireNonNull(initialBiome); this.biomes = List.copyOf(biomes);
        offsets = data.offsets; runs = data.words; runCount = offsets[256];
        for (int cell = 0; cell < 256; cell++) {
            if (offsets[cell] < 0 || offsets[cell + 1] <= offsets[cell] || offsets[cell + 1] > runCount)
                throw new IllegalArgumentException("Invalid run offsets");
            int previous = 0, last = -1;
            for (int i = offsets[cell]; i < offsets[cell + 1]; i++) {
                int end = (int) (runs[i] >>> 32), state = (int) runs[i];
                if (end <= previous || end > height || state == last || state < 0 || Block.BLOCK_STATE_REGISTRY.byId(state) == null)
                    throw new IllegalArgumentException("Invalid or redundant vertical runs");
                previous = end; last = state;
            }
            if (previous != height) throw new IllegalArgumentException("Incomplete vertical run coverage");
        }
        revision = 0; edits = Map.of();
    }

    private FarSurfacePacket(FarSurfacePacket base, long revision, Map<Integer, BlockState> edits) {
        level = base.level; bottom = base.bottom; height = base.height; runCount = base.runCount;
        offsets = base.offsets; runs = base.runs; drops = base.drops;
        initialBiome = base.initialBiome; biomes = base.biomes;
        this.revision = revision; this.edits = Map.copyOf(edits);
    }

    /** Trusted constructor for {@link #decode}, which has already validated every field and owns fresh arrays. */
    private FarSurfacePacket(int level, int bottom, int height, short[] drops, Holder<Biome> initialBiome,
                             List<Holder<Biome>> biomes, int[] offsets, long[] runs, int runCount,
                             long revision, Map<Integer, BlockState> edits) {
        this.level = level; this.bottom = bottom; this.height = height; this.runCount = runCount;
        this.offsets = offsets; this.runs = runs; this.drops = drops;
        this.initialBiome = initialBiome; this.biomes = biomes;
        this.revision = revision; this.edits = edits;
    }

    public int level() { return level; }
    public int bottom() { return bottom; }
    public int height() { return height; }
    public int runCount() { return runCount; }
    public int editCount() { return edits.size(); }
    public long revision() { return revision; }
    public short drop(int cell) { return drops[cell]; }
    public Holder<Biome> biome(int x, int z) { return biomes.get((z >> 2) * 4 + (x >> 2)); }

    /** Exact transient client view; unsupported vertical biome variation/run counts keep dense input. */
    @javax.annotation.Nullable public static FarSurfacePacket fromDense(int level,int bottom,LevelChunkSection[] sections,char[] drops) {
        if(level<3||level>Far.MAX_LEVEL||sections.length==0||sections.length>Far.MAX_SECTIONS||drops.length!=256)return null;
        LevelChunkSection first=null;boolean any=false;
        for(var section:sections)if(section!=null){if(first==null)first=section;if(!section.hasOnlyAir())any=true;}
        if(first==null||!any)return null;
        List<Holder<Biome>> quarts=new ArrayList<>(16);
        for(int z=0;z<4;z++)for(int x=0;x<4;x++)quarts.add(first.getBiomes().get(x,0,z));
        for(var section:sections)if(section!=null)for(int z=0;z<4;z++)for(int x=0;x<4;x++)for(int y=0;y<4;y++)
            if(section.getBiomes().get(x,y,z)!=quarts.get(z*4+x))return null;
        int height=sections.length*16,total=0;int[] offsets=new int[257];long[] words=new long[1024];
        BlockState air=Blocks.AIR.defaultBlockState();
        for(int cell=0;cell<256;cell++) {
            BlockState previous=null;
            for(int row=0;row<=height;row++) {
                LevelChunkSection section=row==height?null:sections[row>>4];
                BlockState state=row==height?null:section==null?air:section.getBlockState(cell&15,row&15,cell>>4);
                if(row!=0&&state!=previous) {
                    if(total==MAX_RUNS)return null;
                    if(total==words.length)words=Arrays.copyOf(words,Math.min(MAX_RUNS,words.length*2));
                    words[total++]=(long)row<<32|(Block.getId(previous)&0xffffffffL);
                }
                previous=state;
            }
            offsets[cell+1]=total;
        }
        short[] lowered=new short[256];for(int i=0;i<256;i++)lowered[i]=(short)drops[i];
        return generated(level,bottom,height,lowered,first.getBiomes().get(2,2,2),quarts,offsets,words);
    }

    public int firstRun(int cell) { return offsets[cell]; }
    public int afterLastRun(int cell) { return offsets[cell + 1]; }
    public int runEnd(int run) { return (int) (runs[run] >>> 32); }
    public BlockState runState(int run) { return Block.BLOCK_STATE_REGISTRY.byId((int) runs[run]); }
    public int runStateId(int run) { return (int) runs[run]; }
    /** Read-only run offset table (length 257); callers must not mutate. */
    public int[] rawOffsets() { return offsets; }
    /** Read-only packed runs array (exclusive row end in high 32 bits, state registry id in low 32 bits); callers must not mutate. */
    public long[] rawRuns() { return runs; }
    /** Carries on a 64-bit print with all this holds but its revision: two of the same content give the same, others another but for a chance of about one in 2^64. */
    public long print(long print) {
        print = mix(print ^ bottom);
        print = mix(print ^ ((long) level << 32 | height));
        for (int cell = 1; cell <= 256; cell++) print = mix(print ^ offsets[cell]);
        for (int run = 0; run < runCount; run++) print = mix(print ^ runs[run]);
        for (short drop : drops) print = mix(print ^ drop);
        for (Holder<Biome> biome : biomes) print = mix(print ^ biome.unwrapKey().map(key -> key.location().hashCode()).orElse(0));
        // In no order, as the map gives them in none.
        long edited = 0;
        for (var edit : edits.entrySet()) edited += mix((long) edit.getKey() << 32 | Block.getId(edit.getValue()));
        return mix(print ^ edited);
    }

    /** SplitMix64's finalizer: a bijection, so prints that differ at one step stay different. */
    public static long mix(long x) {
        x += 0x9E3779B97F4A7C15L;
        x = (x ^ x >>> 30) * 0xBF58476D1CE4E5B9L;
        x = (x ^ x >>> 27) * 0x94D049BB133111EBL;
        return x ^ x >>> 31;
    }

    /** About how much of Java's memory this takes. */
    public int memoryBytes() { return 256 + 4 * offsets.length + 8 * runs.length + 2 * drops.length + 48 * edits.size(); }

    /** Exact height of the current immutable snapshot, including raised/removed sparse edits. */
    public int top(int cell, java.util.function.Predicate<BlockState> included) {
        Objects.checkIndex(cell,256);
        if(!edits.isEmpty()) {
            for(int row=height-1;row>=0;row--)if(included.test(block(cell&15,row,cell>>4)))return row;
            return -1;
        }
        for (int i=offsets[cell+1]-1;i>=offsets[cell];i--) if(included.test(runState(i))) return runEnd(i)-1;
        return -1;
    }
    /** Filled the first time a mesh needs sections, and never changed after. */
    private volatile List<LevelChunkSection> meshing;
    /** The column as sections for edit overlays and reference meshes; the same list each time, not to be changed. */
    public List<LevelChunkSection> materializeForMeshing() {
        List<LevelChunkSection> made = meshing;
        if (made == null) meshing = made = java.util.Collections.unmodifiableList(fillForMeshing());
        return made;
    }
    private List<LevelChunkSection> fillForMeshing() {
        net.minecraft.core.IdMapper<Holder<Biome>> ids = new net.minecraft.core.IdMapper<>(32);
        ids.add(initialBiome);
        for (var biome:biomes) if(ids.getId(biome)<0) ids.add(biome);
        return materialize(ids);
    }

    private int index(int x, int row, int z) {
        if (x < 0 || x > 15 || z < 0 || z > 15 || row < 0 || row >= height)
            throw new IndexOutOfBoundsException("Voxel outside surface packet");
        return row * 256 + z * 16 + x;
    }
    private static BlockState baseState(int[] offsets, long[] runs, int cell, int row) {
        int low = offsets[cell], high = offsets[cell + 1];
        while (low < high) {
            int mid = (low + high) >>> 1;
            if ((runs[mid] >>> 32) <= row) low = mid + 1; else high = mid;
        }
        return Block.BLOCK_STATE_REGISTRY.byId((int) runs[low]);
    }
    private BlockState base(int cell, int row) {
        return baseState(offsets, runs, cell, row);
    }
    public BlockState block(int x, int row, int z) {
        int key = index(x, row, z);
        BlockState edit = edits.isEmpty() ? null : edits.get(key);
        return edit == null ? base(z * 16 + x, row) : edit;
    }

    /** A stale revision cannot overwrite a newer snapshot. Edits never mutate the shared base. */
    public FarSurfacePacket withEdits(long expectedRevision, long nextRevision, List<Edit> changes) {
        if (expectedRevision != revision || nextRevision <= revision)
            throw new IllegalArgumentException("Stale or non-increasing surface edit revision");
        Map<Integer, BlockState> changed = new HashMap<>(edits);
        for (Edit e : changes) {
            int key = index(e.x, e.row, e.z);
            if (e.state == base(e.z * 16 + e.x, e.row)) changed.remove(key);
            else changed.put(key, e.state);
            if (changed.size() > MAX_EDITS) throw new IllegalArgumentException("Use dense fallback for a large edit overlay");
        }
        return new FarSurfacePacket(this, nextRevision, changed);
    }

    /** Mutable sections to receive saved builds. Uniform rock already gets a one-state palette here. */
    public List<LevelChunkSection> materializeForEdits(IdMap<Holder<Biome>> biomeIds) {
        return materialize(biomeIds);
    }

    /** Existing section/palette and traversal order, including biome defaults and all block states. */
    public List<LevelChunkSection> materialize(IdMap<Holder<Biome>> biomeIds) {
        int sectionCount = height / 16;
        List<LevelChunkSection> result = new ArrayList<>(sectionCount);
        BlockState air = Blocks.AIR.defaultBlockState();
        if (edits.isEmpty()) {
            int airId = Block.getId(air);
            boolean uniformBiome = true;
            for (int i = 0; i < 16; i++) {
                if (biomes.get(i) != initialBiome) { uniformBiome = false; break; }
            }
            int[] cursor = new int[256];
            System.arraycopy(offsets, 0, cursor, 0, 256);
            long[] runs = this.runs;
            int lastId = airId;
            BlockState lastState = air;
            for (int si = 0; si < sectionCount; si++) {
                int baseRow = si * 16, endRow = baseRow + 16;
                long firstEntry = runs[cursor[0]];
                int firstId = (int) firstEntry;
                boolean uniform = (int) (firstEntry >>> 32) >= endRow;
                if (uniform) {
                    for (int cell = 1; cell < 256; cell++) {
                        long entry = runs[cursor[cell]];
                        if ((int) entry != firstId || (int) (entry >>> 32) < endRow) { uniform = false; break; }
                    }
                }
                if (uniform) {
                    for (int cell = 0; cell < 256; cell++) {
                        int run = cursor[cell];
                        if ((int) (runs[run] >>> 32) == endRow) cursor[cell] = run + 1;
                    }
                    if (firstId == airId) {
                        result.add(null);
                        continue;
                    }
                    BlockState fill = firstId == lastId ? lastState : (lastState = Block.BLOCK_STATE_REGISTRY.byId(lastId = firstId));
                    var palette = new PalettedContainer<>(biomeIds, initialBiome, PalettedContainer.Strategy.SECTION_BIOMES);
                    if (!uniformBiome) {
                        for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++)
                            palette.set(x, y, z, biomes.get(z * 4 + x));
                    }
                    var section = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, fill,
                            PalettedContainer.Strategy.SECTION_STATES), palette);
                    section.recalcBlockCounts();
                    result.add(section.hasOnlyAir() ? null : section);
                    continue;
                }
                var palette = new PalettedContainer<>(biomeIds, initialBiome, PalettedContainer.Strategy.SECTION_BIOMES);
                if (!uniformBiome) {
                    for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++)
                        palette.set(x, y, z, biomes.get(z * 4 + x));
                }
                var section = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, air,
                        PalettedContainer.Strategy.SECTION_STATES), palette);
                boolean anyNonAir = false;
                for (int y = 0; y < 16; y++) {
                    int row = baseRow + y;
                    for (int z = 0; z < 16; z++) {
                        int zOff = z << 4;
                        for (int x = 0; x < 16; x++) {
                            int cell = zOff | x;
                            int run = cursor[cell];
                            long entry = runs[run];
                            if ((int) (entry >>> 32) <= row) entry = runs[cursor[cell] = ++run];
                            int stateId = (int) entry;
                            if (stateId != airId) {
                                BlockState state = stateId == lastId ? lastState : (lastState = Block.BLOCK_STATE_REGISTRY.byId(lastId = stateId));
                                section.setBlockState(x, y, z, state, false);
                                anyNonAir = true;
                            }
                        }
                    }
                }
                if (!anyNonAir) {
                    result.add(null);
                } else {
                    section.recalcBlockCounts();
                    result.add(section.hasOnlyAir() ? null : section);
                }
            }
            return result;
        }
        for (int si = 0; si < sectionCount; si++) {
            var palette = new PalettedContainer<>(biomeIds, initialBiome, PalettedContainer.Strategy.SECTION_BIOMES);
            for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++)
                palette.set(x, y, z, biomes.get(z * 4 + x));
            var section = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, air,
                    PalettedContainer.Strategy.SECTION_STATES), palette);
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                BlockState state = block(x, si * 16 + y, z);
                if (state != air) section.setBlockState(x, y, z, state, false);
            }
            section.recalcBlockCounts(); result.add(section.hasOnlyAir() ? null : section);
        }
        return result;
    }

    private static final int HEADER_BYTES = 524;
    private static final int MAX_POOLED_BUF = 65536;
    private static final ThreadLocal<byte[]> ENCODE_BUF = ThreadLocal.withInitial(() -> new byte[8192]);

    private static byte[] grow(byte[] buf, int minCapacity) {
        return Arrays.copyOf(buf, Math.max(buf.length << 1, minCapacity));
    }

    private static void putInt(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24); b[p + 1] = (byte) (v >>> 16); b[p + 2] = (byte) (v >>> 8); b[p + 3] = (byte) v;
    }

    private static void putShort(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 8); b[p + 1] = (byte) v;
    }

    private static void putLong(byte[] b, int p, long v) {
        b[p] = (byte) (v >>> 56); b[p + 1] = (byte) (v >>> 48); b[p + 2] = (byte) (v >>> 40); b[p + 3] = (byte) (v >>> 32);
        b[p + 4] = (byte) (v >>> 24); b[p + 5] = (byte) (v >>> 16); b[p + 6] = (byte) (v >>> 8); b[p + 7] = (byte) v;
    }

    private static int readInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static int readUnsignedShort(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static long readLong(byte[] b, int p) {
        return ((long) (b[p] & 0xFF) << 56) | ((long) (b[p + 1] & 0xFF) << 48)
                | ((long) (b[p + 2] & 0xFF) << 40) | ((long) (b[p + 3] & 0xFF) << 32)
                | ((long) (b[p + 4] & 0xFF) << 24) | ((long) (b[p + 5] & 0xFF) << 16)
                | ((long) (b[p + 6] & 0xFF) << 8) | (b[p + 7] & 0xFFL);
    }

    /** Deterministic bounded experimental encoding; no existing packet id or world data changes. */
    public byte[] encode(IdMap<Holder<Biome>> biomeIds) throws IOException {
        byte[] pooled = ENCODE_BUF.get();
        byte[] buf = pooled;
        putInt(buf, 0, MAGIC);
        buf[4] = VERSION;
        buf[5] = (byte) level;
        putInt(buf, 6, bottom);
        putShort(buf, 10, height);
        short[] drops = this.drops;
        for (int i = 0, p = 12; i < 256; i++, p += 2) putShort(buf, p, drops[i]);
        int pos = HEADER_BYTES;
        pos = writeVarInt(buf, pos, id(biomeIds, initialBiome));
        for (int i = 0; i < 16; i++) pos = writeVarInt(buf, pos, id(biomeIds, biomes.get(i)));
        int[] offsets = this.offsets;
        long[] runs = this.runs;
        for (int cell = 0; cell < 256; cell++) {
            int start = offsets[cell], end = offsets[cell + 1], count = end - start;
            int need = 5 + count * 10;
            if (pos + need > buf.length) buf = grow(buf, pos + need);
            pos = writeVarInt(buf, pos, count);
            for (int i = start; i < end; i++) {
                long word = runs[i];
                pos = writeVarInt(buf, pos, (int) (word >>> 32));
                pos = writeVarInt(buf, pos, (int) word);
            }
        }
        int editCount = edits.size();
        int tailNeed = 13 + editCount * 10;
        if (pos + tailNeed > buf.length) buf = grow(buf, pos + tailNeed);
        putLong(buf, pos, revision);
        pos += 8;
        pos = writeVarInt(buf, pos, editCount);
        if (editCount > 0) {
            int[] keys = new int[editCount];
            int k = 0;
            for (Integer key : edits.keySet()) keys[k++] = key;
            if (editCount > 1) Arrays.sort(keys);
            for (int key : keys) {
                pos = writeVarInt(buf, pos, key);
                pos = writeVarInt(buf, pos, Block.getId(edits.get(key)));
            }
        }
        if (buf != pooled && buf.length <= MAX_POOLED_BUF) ENCODE_BUF.set(buf);
        if (pos > MAX_BYTES) throw new IOException("Surface packet byte budget exceeded");
        return Arrays.copyOf(buf, pos);
    }

    private static int writeVarInt(byte[] buf, int pos, int value) throws IOException {
        if (value < 0) throw new IOException("Negative surface packet integer");
        if (value < 128) {
            buf[pos] = (byte) value;
            return pos + 1;
        }
        while ((value & ~127) != 0) {
            buf[pos++] = (byte) ((value & 127) | 128);
            value >>>= 7;
        }
        buf[pos++] = (byte) value;
        return pos;
    }

    /** Reads an unsigned varint from {@code bytes[pos..]}, returning {@code (value << 32) | nextPos}. */
    private static long readVarInt(byte[] bytes, int pos) throws IOException {
        if (pos >= bytes.length) throw new IOException("Truncated surface packet");
        int next = bytes[pos++] & 0xFF;
        if (next < 128) return ((long) next << 32) | (pos & 0xFFFFFFFFL);
        int value = next & 127;
        for (int shift = 7; shift <= 28; shift += 7) {
            if (pos >= bytes.length) throw new IOException("Truncated surface packet");
            next = bytes[pos++] & 0xFF;
            if (shift == 28 && (next & 248) != 0) throw new IOException("Surface packet integer overflow");
            value |= (next & 127) << shift;
            if ((next & 128) == 0) return ((long) value << 32) | (pos & 0xFFFFFFFFL);
        }
        throw new IOException("Unterminated surface packet integer");
    }

    private static int id(IdMap<Holder<Biome>> ids, Holder<Biome> biome) throws IOException {
        int id = ids.getId(biome);
        if (id < 0) throw new IOException("Unknown biome");
        return id;
    }

    private static BlockState state(int id) throws IOException {
        BlockState state = id < 0 ? null : Block.BLOCK_STATE_REGISTRY.byId(id);
        if (state == null) throw new IOException("Unknown block state");
        return state;
    }

    private static Holder<Biome> biome(IdMap<Holder<Biome>> ids, int id) throws IOException {
        Holder<Biome> biome = id < 0 ? null : ids.byId(id);
        if (biome == null) throw new IOException("Unknown biome");
        return biome;
    }

    public static FarSurfacePacket decode(byte[] bytes, IdMap<Holder<Biome>> ids) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Surface packet byte budget exceeded");
        if (bytes.length < HEADER_BYTES) throw new IOException("Truncated surface packet");
        if (readInt(bytes, 0) != MAGIC || (bytes[4] & 0xFF) != VERSION) throw new IOException("Unknown surface packet format");
        int level = bytes[5] & 0xFF;
        int bottom = readInt(bytes, 6);
        int height = readUnsignedShort(bytes, 10);
        if (level < Far.FINEST_LEVEL || level > Far.MAX_LEVEL) throw new IOException("Invalid surface packet level");
        if (height < 16 || height % 16 != 0 || height > Far.MAX_SECTIONS * 16) throw new IOException("Invalid height");
        short[] drops = new short[256];
        for (int i = 0, p = 12; i < 256; i++, p += 2) {
            drops[i] = (short) ((bytes[p] << 8) | (bytes[p + 1] & 0xFF));
        }
        int pos = HEADER_BYTES;
        long vr = readVarInt(bytes, pos);
        Holder<Biome> initial = biome(ids, (int) (vr >>> 32));
        pos = (int) vr;
        @SuppressWarnings("unchecked") Holder<Biome>[] biomeArr = new Holder[16];
        for (int i = 0; i < 16; i++) {
            vr = readVarInt(bytes, pos);
            biomeArr[i] = biome(ids, (int) (vr >>> 32));
            pos = (int) vr;
        }
        List<Holder<Biome>> biomes = List.of(biomeArr);
        int[] offsets = new int[257];
        long[] words = new long[Math.clamp((bytes.length - HEADER_BYTES) >> 1, 256, MAX_RUNS)];
        int total = 0;
        for (int cell = 0; cell < 256; cell++) {
            vr = readVarInt(bytes, pos);
            int count = (int) (vr >>> 32);
            pos = (int) vr;
            if (count < 1 || count > height || total + count > MAX_RUNS) throw new IOException("Invalid run count");
            if (total + count > words.length) {
                words = Arrays.copyOf(words, Math.min(MAX_RUNS, Math.max(words.length << 1, total + count)));
            }
            int previous = 0, lastState = -1;
            for (int i = 0; i < count; i++) {
                vr = readVarInt(bytes, pos);
                int end = (int) (vr >>> 32);
                pos = (int) vr;
                vr = readVarInt(bytes, pos);
                int stateId = (int) (vr >>> 32);
                pos = (int) vr;
                if (Block.BLOCK_STATE_REGISTRY.byId(stateId) == null) throw new IOException("Unknown block state");
                if (end <= previous || end > height || stateId == lastState) throw new IOException("Invalid or redundant vertical runs");
                previous = end;
                lastState = stateId;
                words[total++] = (long) end << 32 | (stateId & 0xFFFFFFFFL);
            }
            if (previous != height) throw new IOException("Incomplete vertical run coverage");
            offsets[cell + 1] = total;
        }
        if (pos + 8 > bytes.length) throw new IOException("Truncated surface packet");
        long revision = readLong(bytes, pos);
        pos += 8;
        vr = readVarInt(bytes, pos);
        int editCount = (int) (vr >>> 32);
        pos = (int) vr;
        if (revision < 0 || editCount < 0 || editCount > MAX_EDITS || (revision == 0 && editCount != 0)) {
            throw new IOException("Invalid edit overlay");
        }
        if (editCount == 0) {
            if (pos != bytes.length) throw new IOException("Trailing surface packet data");
            return new FarSurfacePacket(level, bottom, height, drops, initial, biomes, offsets, words, total, revision, Map.of());
        }
        Map<Integer, BlockState> edits = new HashMap<>(editCount * 2);
        for (int i = 0; i < editCount; i++) {
            vr = readVarInt(bytes, pos);
            int key = (int) (vr >>> 32);
            pos = (int) vr;
            vr = readVarInt(bytes, pos);
            BlockState state = state((int) (vr >>> 32));
            pos = (int) vr;
            if (key < 0 || key >= height * 256 || edits.putIfAbsent(key, state) != null) throw new IOException("Invalid edit index");
            if (state == baseState(offsets, words, key & 255, key >> 8)) throw new IOException("Redundant edit");
        }
        if (pos != bytes.length) throw new IOException("Trailing surface packet data");
        return new FarSurfacePacket(level, bottom, height, drops, initial, biomes, offsets, words, total, revision, Map.copyOf(edits));
    }
}
