package io.earthplatform.minecraft.cubic.client;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Every distinct look a far face can have, shared by all far columns so each face only carries a
 * small id, as Voxy keeps one table of block models: the sprite the block shows on that side, its
 * average colour (for faces drawn without the texture), the biome tint, and the shader pack's block
 * id. Ids are handed out on mesher threads and never reused; the render thread uploads new ones.
 * The pack's block id is not part of a look's identity: when a pack comes, goes or remaps its
 * blocks, {@link #rebind} replaces its published data, so far meshes keep their look ids and need no
 * rebuild.
 */
final class FarLooks {
    /**
     * Ints per look (3 {@code uvec4} texels):
     * <ul>
     *   <li>texel 0 {@code [0..3]}: sprite u0, v0, u1, v1 (float bits);</li>
     *   <li>texel 1 {@code [4..7]}: average RGB, tint RGB, pack block id, flags (and above them the material, see {@link #MATERIAL_SHIFT});</li>
     *   <li>texel 2 {@code [8..11]}: packed {@link FarTextureArray} layers ({@code baseLayer | overlayLayer << 16}),
     *       overlay tint RGB, overlay mean ARGB, and extra material/surface flags.</li>
     * </ul>
     */
    static final int INTS = 12;
    /** Number of RGBA32UI texels stored per look in {@code earth_Looks}. */
    static final int TEXELS = INTS / 4;
    /** Flag: the face shows its block texture rather than the texture's average colour. */
    static final int TEXTURED = 1;

    /** Extra flags in texel 2 word {@code w} ({@code [11]}). */
    static final int EXTRA_FOLIAGE = 1;
    static final int EXTRA_GRASS_SIDE = 1 << 1;
    static final int EXTRA_ROCK = 1 << 2;
    static final int EXTRA_SNOW = 1 << 3;
    static final int EXTRA_EMISSIVE = 1 << 4;
    static final int EXTRA_CUTOUT = 1 << 5;

    /** Where a look's flags hold its Distant Horizons material: four bits, for packs drawn with their Distant Horizons program. */
    static final int MATERIAL_SHIFT = 4;

    /**
     * A block's material as Distant Horizons names it for shader packs ({@code dhMaterialId}): the
     * numbers Iris defines as {@code DH_BLOCK_*}. Packs use it to pick out water, leaves, snow and
     * lights among far terrain, as they use block ids near by.
     */
    static int material(BlockState state) {
        var fluid = state.getFluidState();
        if (fluid.is(net.minecraft.tags.FluidTags.WATER)) return 12;
        if (fluid.is(net.minecraft.tags.FluidTags.LAVA) || state.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)) return 6;
        if (state.getLightEmission() > 0) return 15;
        if (state.is(net.minecraft.tags.BlockTags.LEAVES)) return 1;
        if (state.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK)) return 13;
        if (state.is(net.minecraft.tags.BlockTags.SNOW) || state.is(net.minecraft.tags.BlockTags.ICE)) return 8;
        if (state.is(net.minecraft.tags.BlockTags.SAND) || state.is(net.minecraft.world.level.block.Blocks.SANDSTONE)
                || state.is(net.minecraft.world.level.block.Blocks.RED_SANDSTONE) || state.is(net.minecraft.world.level.block.Blocks.GRAVEL)) return 9;
        if (state.is(net.minecraft.tags.BlockTags.TERRACOTTA)) return 10;
        if (state.is(net.minecraft.tags.BlockTags.DIRT)) return 5;
        if (state.is(net.minecraft.tags.BlockTags.LOGS) || state.is(net.minecraft.tags.BlockTags.PLANKS)) return 3;
        if (state.is(net.minecraft.tags.BlockTags.BASE_STONE_NETHER)) return 11;
        var sound = state.getSoundType();
        if (sound == net.minecraft.world.level.block.SoundType.DEEPSLATE || sound == net.minecraft.world.level.block.SoundType.DEEPSLATE_BRICKS
                || sound == net.minecraft.world.level.block.SoundType.DEEPSLATE_TILES || sound == net.minecraft.world.level.block.SoundType.POLISHED_DEEPSLATE) return 7;
        if (sound == net.minecraft.world.level.block.SoundType.METAL || sound == net.minecraft.world.level.block.SoundType.COPPER
                || sound == net.minecraft.world.level.block.SoundType.NETHERITE_BLOCK) return 4;
        if (sound == net.minecraft.world.level.block.SoundType.WOOD) return 3;
        if (sound == net.minecraft.world.level.block.SoundType.STONE || state.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)) return 2;
        return 0;
    }

    /** Maximum look ids representable in the 14-bit voxel face field ({@link FarMesher#VOXEL_LOOK_MASK}). */
    static final int MAX_IDS = FarMesher.VOXEL_LOOK_MASK + 1;
    /** Once this many looks are allocated, new tints quantize to 5 bits/channel to preserve headroom. */
    static final int QUANTIZE_THRESHOLD = (MAX_IDS * 3) / 4;

    private record Key(BlockState state, int face, int tint, int overlayTint, boolean textured) {}
    private record FallbackKey(BlockState state, int face, boolean textured) {}

    private final Object2IntOpenHashMap<Key> ids = new Object2IntOpenHashMap<>();
    private final Object2IntOpenHashMap<FallbackKey> fallbacks = new Object2IntOpenHashMap<>();
    private int[] data = new int[INTS * 1024];
    private BlockState[] states = new BlockState[1024];
    private int count, rebinds;
    /**
     * Writers hold this table's monitor. Published rows are immutable: allocations only append,
     * and rebind/reload replace the backing array. The volatile descriptor publishes all row
     * writes before an id can escape to a completed mesh, without copying the table per id.
     */
    private volatile Read published = new Read(data, 0, 0);

    static final class Read {
        private final int[] data;
        private final int count, rebinds;

        private Read(int[] data, int count, int rebinds) {
            this.data = data;
            this.count = count;
            this.rebinds = rebinds;
        }

        int count() { return count; }
        int rebinds() { return rebinds; }

        int[] copy(int from, int to) {
            if (from < 0 || to < from || to > count) throw new IndexOutOfBoundsException();
            return Arrays.copyOfRange(data, from * INTS, to * INTS);
        }
    }

    /** One coherent generation for an upload; never waits for a mesher holding the monitor. */
    Read read() { return published; }

    private void publish() { published = new Read(data, count, rebinds); }
    private boolean overflowWarned;
    /** Counts {@link #reload}s, so each mesher thread drops the looks it remembered from before one. */
    private volatile int reloads;
    @Nullable private Object2IntMap<BlockState> blockIds;

    /** Quantizes an RGB tint to 5 bits per channel with top-bit replication so white stays {@code 0xFFFFFF}. */
    static int quantizeTint(int rgb) {
        int r = (rgb >> 16) & 0xF8;
        int g = (rgb >> 8) & 0xF8;
        int b = rgb & 0xF8;
        return (r | (r >> 5)) << 16 | (g | (g >> 5)) << 8 | (b | (b >> 5));
    }

    /** The id of a block's look on one side, in a biome. Never exceeds {@link FarMesher#VOXEL_LOOK_MASK}. */
    synchronized int id(FarFaces faces, BlockState state, Direction direction, Holder<Biome> biome, boolean textured) {
        FarFaces.Face face = faces.face(state, direction);
        return id(state, direction, face, faces.tint(state, biome, face), faces.overlayTint(state, biome, face), textured);
    }

    /** Core allocation, shared with the Chunks3 implementation. */
    synchronized int id(BlockState state, Direction direction, FarFaces.Face face, int tint, int overlayTint, boolean textured) {
        int dir = direction.get3DDataValue();
        tint &= 0xFFFFFF;
        overlayTint &= 0xFFFFFF;
        Key key = new Key(state, dir, tint, overlayTint, textured);
        int id = ids.getOrDefault(key, -1);
        if (id >= 0) return id;
        if (count >= QUANTIZE_THRESHOLD) {
            tint = quantizeTint(tint);
            overlayTint = quantizeTint(overlayTint);
            key = new Key(state, dir, tint, overlayTint, textured);
            id = ids.getOrDefault(key, -1);
            if (id >= 0) return id;
        }
        if (count >= MAX_IDS) {
            if (!overflowWarned) {
                overflowWarned = true;
                io.earthplatform.minecraft.EarthPlatformMod.LOGGER.warn(
                        "Far look table reached {} entries; reusing existing block looks instead of wrapping look ids", MAX_IDS);
            }
            int fb = fallbacks.getOrDefault(new FallbackKey(state, dir, textured), -1);
            if (fb >= 0) return fb;
            fb = fallbacks.getOrDefault(new FallbackKey(state, dir, !textured), -1);
            if (fb >= 0) return fb;
            fb = fallbacks.getOrDefault(new FallbackKey(state, Direction.UP.get3DDataValue(), textured), -1);
            return fb >= 0 ? fb : 0;
        }
        id = count++;
        if (count * INTS > data.length) data = Arrays.copyOf(data, data.length * 2);
        if (count > states.length) states = Arrays.copyOf(states, states.length * 2);
        states[id] = state;
        int at = id * INTS;
        writeLook(at, state, direction, face, tint, overlayTint, textured);
        ids.put(key, id);
        fallbacks.putIfAbsent(new FallbackKey(state, dir, textured), id);
        publish();
        return id;
    }

    private void writeLook(int at, BlockState state, Direction direction, FarFaces.Face face, int tint, int overlayTint, boolean textured) {
        data[at] = Float.floatToIntBits(face.u0());
        data[at + 1] = Float.floatToIntBits(face.v0());
        data[at + 2] = Float.floatToIntBits(face.u1());
        data[at + 3] = Float.floatToIntBits(face.v1());
        data[at + 4] = face.rgb() & 0xFFFFFF;
        data[at + 5] = tint & 0xFFFFFF;
        data[at + 6] = blockId(state);
        data[at + 7] = flags(state, face, textured);
        data[at + 8] = (face.layer() & 0xFFFF) | ((face.overlayLayer() & 0xFFFF) << 16);
        data[at + 9] = overlayTint & 0xFFFFFF;
        data[at + 10] = face.overlayRgb();
        data[at + 11] = extraFlags(state, direction, face);
    }

    /** Extra surface classification flags packed into texel 2 word {@code w} for lighting, overlays, and cliff strata. */
    static int extraFlags(BlockState state, Direction direction, FarFaces.Face face) {
        int extra = 0;
        int mat = material(state);
        if (mat == 1) extra |= EXTRA_FOLIAGE;
        if (direction.getAxis().isHorizontal() && (face.overlayLayer() != 0 || face.overlayRgb() != 0 || mat == 13)) {
            extra |= EXTRA_GRASS_SIDE;
        }
        if (mat == 2 || mat == 7 || mat == 9 || mat == 10 || mat == 11) extra |= EXTRA_ROCK;
        if (mat == 8) extra |= EXTRA_SNOW;
        if (mat == 6 || mat == 15 || state.getLightEmission() > 0) extra |= EXTRA_EMISSIVE;
        if (mat == 1 || (face.rgb() >>> 24) < 240) extra |= EXTRA_CUTOUT;
        return extra;
    }

    /** A look's flags: textured only where the level wants textures and the face has one to show (see {@link FarFaces.Face#plain}). */
    static int flags(BlockState state, FarFaces.Face face, boolean textured) {
        return (textured && !face.plain() ? TEXTURED : 0) | material(state) << MATERIAL_SHIFT;
    }

    private int blockId(BlockState state) { return blockIds == null ? 0 : Math.max(0, blockIds.getOrDefault(state, 0)); }

    /**
     * Whether far meshes ask their thread's {@link Recent} looks first; {@code -Dearthplatform.far.recentLooks=false}
     * asks {@link #id} for every face, for comparing. The same looks.
     */
    static final boolean RECENT_LOOKS = !"false".equals(System.getProperty("earthplatform.far.recentLooks"));
    private static final ThreadLocal<Recent> RECENT = ThreadLocal.withInitial(Recent::new);

    /**
     * The looks a far mesher thread asked for last, by block, side, biome and whether textured. A far column asks for the
     * same few looks for thousands of faces, and each ask of {@link #id} took the lock the far meshers share and three hash
     * lookups. A face's look and a look's id never change once worked out, so remembering them gives the same ids.
     */
    static final class Recent {
        private static final int SIZE = 512;
        private final BlockState[] states = new BlockState[SIZE];
        private final Object[] biomes = new Object[SIZE];
        private final int[] sides = new int[SIZE], ids = new int[SIZE];
        @Nullable private FarLooks looks;
        @Nullable private FarFaces faces;
        private int reloads;

        /** The calling thread's, for one mesh's looks from these tables. */
        static Recent of(FarLooks looks, FarFaces faces) {
            Recent recent = RECENT.get();
            if (recent.looks != looks || recent.faces != faces || recent.reloads != looks.reloads) {
                recent.reloads = looks.reloads;
                Arrays.fill(recent.states, null);
                Arrays.fill(recent.biomes, null);
                recent.looks = looks;
                recent.faces = faces;
            }
            return recent;
        }

        int id(BlockState state, Direction direction, @Nullable Holder<Biome> biome, boolean textured) {
            if (!RECENT_LOOKS) return looks.id(faces, state, direction, biome, textured);
            int side = direction.get3DDataValue() << 1 | (textured ? 1 : 0);
            int slot = it.unimi.dsi.fastutil.HashCommon.mix(System.identityHashCode(state) * 31 + System.identityHashCode(biome) * 16 + side) & (SIZE - 1);
            if (states[slot] == state && biomes[slot] == biome && sides[slot] == side) return ids[slot];
            int id = looks.id(faces, state, direction, biome, textured);
            states[slot] = state;
            biomes[slot] = biome;
            sides[slot] = side;
            ids[slot] = id;
            return id;
        }
    }

    /** Takes the shader pack's block ids, or null with no pack, rewriting every look's if they changed. */
    synchronized void rebind(@Nullable Object2IntMap<BlockState> ids) {
        if (ids == blockIds) return;
        blockIds = ids;
        int[] replacement = data.clone();
        for (int id = 0; id < count; id++) replacement[id * INTS + 6] = blockId(states[id]);
        data = replacement;
        rebinds++;
        publish();
    }

    /**
     * Rewrites every look from the block atlas as it is now, after a resource reload stitched it again. Looks keep
     * their ids, so the far meshes drawn meanwhile show the new textures at once; a look whose biome tint changed
     * with the pack's colour maps gets a new id as its columns mesh again.
     */
    synchronized void reload(FarFaces faces) {
        int[] data = this.data.clone();
        for (var entry : ids.object2IntEntrySet()) {
            Key key = entry.getKey();
            Direction direction = Direction.from3DDataValue(key.face());
            FarFaces.Face face = faces.face(key.state(), direction);
            int at = entry.getIntValue() * INTS;
            data[at] = Float.floatToIntBits(face.u0());
            data[at + 1] = Float.floatToIntBits(face.v0());
            data[at + 2] = Float.floatToIntBits(face.u1());
            data[at + 3] = Float.floatToIntBits(face.v1());
            data[at + 4] = face.rgb() & 0xFFFFFF;
            // A face can gain or lose its texture or overlay with the resource packs.
            data[at + 7] = flags(key.state(), face, key.textured());
            data[at + 8] = (face.layer() & 0xFFFF) | ((face.overlayLayer() & 0xFFFF) << 16);
            data[at + 10] = face.overlayRgb();
            data[at + 11] = extraFlags(key.state(), direction, face);
        }
        this.data = data;
        rebinds++;
        publish();
        reloads++;
    }

    /** Counts {@link #rebind}s that changed the ids, so the render thread knows to upload every look again. */
    int rebinds() { return published.rebinds(); }

    int count() { return published.count(); }

    /** The ints of looks {@code from} (inclusive) to {@code to} (exclusive). */
    int[] copy(int from, int to) { return published.copy(from, to); }
}
