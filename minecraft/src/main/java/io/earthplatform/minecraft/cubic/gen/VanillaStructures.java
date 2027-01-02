package io.earthplatform.minecraft.cubic.gen;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.CubeWorld;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.Fluid;
import org.slf4j.Logger;

/**
 * Vanilla's structures in the cubic world, made by vanilla's own structure code: the same
 * placement grid, the same choice of structure and pieces, the same blocks, loot and mobs.
 *
 * <p>Vanilla code sees the world through a {@link Frame}, a chunk generator over the cubic
 * terrain. Surface structures see real heights. Structures vanilla puts at fixed depths
 * (mineshafts, strongholds, ancient cities, trial chambers) see a frame shifted so that vanilla's
 * Y 64 lies at the local floor, the same datum the rock layers hang from (see {@link Underground}).
 * Ruined portals see real ground in such a shifted frame too, as they bury themselves at fixed
 * heights (vanilla's Y 70 in mountains, its bottom underground).
 *
 * <p>Each structure is laid out once, on the terrain as generated, into an overlay of blocks,
 * block entities, entities and pending ticks bucketed by cube. A cube copies its part of every
 * overlay reaching it, so cubes come out the same whichever order they generate in.
 */
final class VanillaStructures {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** What vanilla code is shown of the world as generated. Real coordinates. */
    interface Host {
        int ground(int x, int z);
        int water(int x, int z);
        Holder<Biome> biome(int x, int y, int z);
        /** The local floor: vanilla's Y 64 for structures at fixed depths. */
        int floor(int x, int z);
        /** The base cube, before structures, or null where it is empty sky. */
        @Nullable LevelChunkSection cube(int cx, int cy, int cz);
        /** The block a column's ground would have {@code depth} blocks under its top, if its top stood at or above y. */
        BlockState fill(int x, int y, int z, int depth);
        /** Vanilla's sea level: one above the top water block of the sea. */
        int seaLevel();
        Stream<Holder<Biome>> possibleBiomes();
        /** Makes ahead the base cubes (packed section positions) a layout is about to read. */
        default void prepare(LongCollection cubes) {}
        /**
         * Whether a structure that shows on the surface may take some ground: a box for each of its pieces, at real heights,
         * wider by what it levels round it. Null where any may, as in every world without such a rule. The answer depends on
         * nothing but the place. While it cannot be had, a {@link MissingTerrainException}; on the server thread it never waits.
         */
        @Nullable default Predicate<List<BoundingBox>> sites() { return null; }
        /** Whether a sunken wreck or an ocean ruin that would stand out of the water is left out. Vanilla's seas are deep enough for most. */
        default boolean drowns() { return false; }
        /** A mark on what the calling thread's ground has lacked so far, for {@link #lackedSince}. */
        default long lackMark() { return 0; }
        /**
         * Null where the ground read since the mark lacked no data. Otherwise a test asked before each later use of what was made by
         * it: where it says no, the data may be there, and it is made anew.
         */
        @Nullable default BooleanSupplier lackedSince(long mark) { return null; }
    }

    /** What is kept of something made by the ground, and while that lacked data the test of whether it may still be used. */
    private record Kept<V>(V value, @Nullable BooleanSupplier good) {
        boolean holds() { return good == null || good.getAsBoolean(); }
    }

    /** What is kept under a key, or null where nothing is, or what is may be used no more. */
    @Nullable private static <V> Kept<V> kept(Generations<Kept<V>> map, long key) {
        Kept<V> known = map.get(key);
        return known == null || known.holds() ? known : null;
    }

    /** Keeps something unless another thread's that may still be used is there already. The one that is kept. */
    private static <V> Kept<V> keep(Generations<Kept<V>> map, long key, Kept<V> made) {
        Kept<V> there = map.putIfAbsent(key, made);
        if (there == made || there.holds()) return there;
        map.put(key, made);
        return made;
    }

    /** Structure sets placed at vanilla's fixed depths under the local floor. */
    private static final Set<String> DEEP = Set.of("minecraft:mineshafts", "minecraft:strongholds", "minecraft:ancient_cities", "minecraft:trial_chambers");
    /** Surface structure sets that bury themselves at fixed heights, shown real ground in a frame with vanilla's Y 64 at the local floor. */
    private static final Set<String> FLOOR_RELATIVE = Set.of("minecraft:ruined_portals");
    /** How many chunks from its start chunk a structure reaches, as vanilla's structure references. */
    private static final int REACH = 8;
    /** How many chunks out /locate looks for structures another mod places by its own rules, which are asked chunk by chunk. */
    private static final int OWN_PLACEMENT_SEARCH = 128;
    /** How far terrain adaptation reaches from a piece: sideways, downhill fill depth, and uphill air headroom above a piece's top. */
    static final int ADAPT = 12, ADAPT_FILL = 16, ADAPT_HEADROOM = 6;
    /** Surface-structure terrain limits: reject cliffs and steep mountain walls while allowing gentle slopes. */
    static final int MIN_SLOPE_SPAN = 12, MAX_PIECE_RELIEF = 16, MIN_LOCAL_SLOPE_RELIEF = 6;
    static final double MAX_SLOPE = 0.60, MAX_LOCAL_SLOPE = 0.90;
    /** Strongholds sit on a spread grid rather than vanilla's rings around the origin, which a planet does not have. */
    private static final int STRONGHOLD_SPACING = 64, STRONGHOLD_SEPARATION = 32, STRONGHOLD_SALT = 0x53544E44;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState(), WATER = Blocks.WATER.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState();

    /**
     * A structure set and where it may start: {@code spread} is the grid of vanilla's random spread,
     * or null for another mod's own kind of placement, which is asked chunk by chunk. {@code apart}
     * keeps it away from this world's stronghold grid where its placement kept it from vanilla's rings.
     */
    private record Kind(int index, Holder<StructureSet> set, StructurePlacement placement, @Nullable RandomSpreadStructurePlacement spread,
                        @Nullable StructurePlacement.ExclusionZone apart, boolean deep, boolean relative) {}
    /**
     * A structure start; {@code reach} covers its pieces and terrain adaptation in real coordinates.
     * {@code low} is the lowest real height its layout may write: in a frame at vanilla's depths, down
     * to the frame's bottom, where YUNG's stronghold legs and zombie dungeon legs reach over a void.
     * {@code key} is what its blocks and its settled copy are kept under: its place, or where it was laid out on ground that
     * lacked data a key of its own, so that the one made after it never stands where this one did.
     */
    private record Start(int kind, int chunkX, int chunkZ, StructureStart start, Frame frame, BoundingBox reach, int low, @Nullable Site site, long key) {
        Start underKey(long key) { return new Start(kind, chunkX, chunkZ, start, frame, reach, low, site, key); }
    }
    /** The ground a start would take, where the world has a say in that, and what it said once it did. */
    private static final class Site {
        final List<BoundingBox> ground;
        @Nullable volatile Boolean free;
        Site(List<BoundingBox> ground) { this.ground = ground; }
    }
    /** The part of an overlay in one cube: block indices and states, block entity and entity tags, and pending ticks. */
    record Patch(short[] at, BlockState[] states, List<CompoundTag> blockEntities, List<CompoundTag> entities,
                 List<CubeCodec.PendingTick<Block>> blockTicks, List<CubeCodec.PendingTick<Fluid>> fluidTicks) {}

    @Nullable private final ServerLevel level;
    private final RegistryAccess registries;
    @Nullable private final Registry<Biome> biomeRegistry;
    private final Host host;
    private final long seed;
    private final RandomState randomState;
    private final boolean generate;
    private final ChunkGeneratorStructureState state;
    private final List<Kind> kinds;
    /** Each structure's decoration step and index within it, from which vanilla seeds its placement. */
    private final Map<Structure, int[]> seeding = new HashMap<>();
    private final Generations<Kept<Optional<Start>>> starts = new Generations<>(16384);
    /** Single-flight deduplication for cold start computations so concurrent workers never re-run the same start. */
    private final ConcurrentHashMap<Long, CompletableFuture<Kept<Optional<Start>>>> computingStarts = new ConcurrentHashMap<>();
    /** How many starts were laid out on ground that lacked data: each has a key of its own. */
    private final java.util.concurrent.atomic.AtomicLong passing = new java.util.concurrent.atomic.AtomicLong();
    /** The starts reaching chunk columns. */
    private final Generations<Kept<List<Start>>> columns = new Generations<>(4096);
    /** Bounded generational overlay cache (never wiped wholesale) + single-flight in-flight builders. */
    private final Generations<Long2ObjectOpenHashMap<Patch>> overlayCache = new Generations<>(256);
    private final ConcurrentHashMap<Long, CompletableFuture<Long2ObjectOpenHashMap<Patch>>> buildingOverlays = new ConcurrentHashMap<>();
    /**
     * Starts at real heights for vanilla's structure-at checks: moved copies for shifted deep
     * starts, and settled copies (after {@code placeInChunk}) for {@code shift == 0} surface
     * starts whose pieces drop onto Earth ground height during placement.
     */
    private final Generations<StructureStart> realStarts = new Generations<>(4096);
    /**
     * Columns whose starts are laid out and prepared (moved for deep starts, settled for
     * {@code shift == 0} starts on reload): stores {@link Start} descriptors so {@link #startsAt}
     * always resolves the latest settled/moved {@link StructureStart} from {@link #realStarts}
     * without any stale-snapshot publication race.
     */
    private final Generations<Kept<List<Start>>> known = new Generations<>(4096);
    /**
     * Columns and starts being laid out aside, at most {@link #MOST_QUEUED} at once. Mob spawns
     * probing every chunk round every player, and columns loaded from the save, may fill only
     * {@link #MOST_PROBES} of that, so lookups for one structure (a player's own) are not crowded out.
     */
    private final Set<Long> asked = ConcurrentHashMap.newKeySet(), askedStarts = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicInteger queued = new java.util.concurrent.atomic.AtomicInteger();
    static final int MOST_QUEUED = 1024, MOST_PROBES = 768;
    /** Columns whose layout for a lookup failed, by when, so they are not tried again every tick. */
    private final ConcurrentHashMap<Long, Long> failed = new ConcurrentHashMap<>();
    private volatile long retryNanos = 30_000_000_000L;
    private final java.util.concurrent.atomic.AtomicBoolean lookupFailed = new java.util.concurrent.atomic.AtomicBoolean(), copyFailed = new java.util.concurrent.atomic.AtomicBoolean(),
            startFailed = new java.util.concurrent.atomic.AtomicBoolean();
    /** Set when the world closes: work queued for it is dropped. */
    private volatile boolean closed;
    /** Whether the asking thread is the server's, which never waits for starts to be laid out. */
    private BooleanSupplier onServerThread;
    private static final java.util.concurrent.ExecutorService LOOKUPS = java.util.concurrent.Executors.newFixedThreadPool(2,
            io.earthplatform.geography.globe.NamedThreads.numbered("Earth structure lookups", Thread.NORM_PRIORITY - 1));
    @Nullable private Frame view;
    @Nullable private StructurePieceSerializationContext testSerializationContext;
    @Nullable private net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager testTemplates;

    /** Whether natural structure generation is enabled for a level's structure manager. */
    static boolean shouldGenerate(@Nullable StructureManager structures) {
        return structures == null || structures.shouldGenerateStructures();
    }

    VanillaStructures(ServerLevel level, Host host, long seed) {
        this(level, level.registryAccess(), level.getChunkSource().randomState(),
                shouldGenerate(level.structureManager()), host, seed);
    }

    VanillaStructures(@Nullable ServerLevel level, RegistryAccess registries, RandomState randomState,
                      boolean generate, Host host, long seed) {
        this.level = level;
        this.registries = registries;
        this.biomeRegistry = level != null
                ? level.registryAccess().registryOrThrow(Registries.BIOME)
                : registries.registry(Registries.BIOME).orElse(null);
        this.host = host;
        this.seed = seed;
        this.randomState = randomState;
        this.generate = generate;
        this.onServerThread = level == null ? () -> false : () -> level.getServer() != null && level.getServer().isSameThread();
        Registry<StructureSet> sets = registries.registryOrThrow(Registries.STRUCTURE_SET);
        this.state = ChunkGeneratorStructureState.createForFlat(randomState, seed, new FrameBiomes(0), sets.holders().map(h -> (Holder<StructureSet>) h));
        List<Kind> found = new ArrayList<>();
        for (Holder<StructureSet> set : state.possibleStructureSets()) {
            String id = set.unwrapKey().map(k -> k.location().toString()).orElse("");
            StructurePlacement placement = set.value().placement();
            StructurePlacement.ExclusionZone apart = null;
            if (placement instanceof ConcentricRingsStructurePlacement) placement = strongholdGrid();
            else {
                StructurePlacement.ExclusionZone rings = ringExclusion(placement, id);
                StructurePlacement alone = rings == null ? null : withoutExclusion(placement, id);
                if (alone != null) {
                    placement = alone;
                    apart = new StructurePlacement.ExclusionZone(
                            Holder.direct(new StructureSet(rings.otherSet().value().structures(), strongholdGrid())), rings.chunkCount());
                } else if (rings != null) LOGGER.warn("Cubic world: structure set {} is kept from vanilla's stronghold rings and could not be moved to this world's grid", id);
            }
            found.add(new Kind(found.size(), set, placement, placement instanceof RandomSpreadStructurePlacement spread ? spread : null,
                    apart, deep(id, set.value()), FLOOR_RELATIVE.contains(id)));
        }
        this.kinds = List.copyOf(found);
        long added = found.stream().filter(k -> !k.set.unwrapKey().map(key -> key.location().getNamespace().equals("minecraft")).orElse(false)).count();
        if (added > 0) LOGGER.info("Cubic world: {} structure sets from other mods, {} placed by their own rules, {} at vanilla depths",
                added, found.stream().filter(k -> k.spread == null).count(), found.stream().filter(k -> k.deep && !DEEP.contains(k.set.getRegisteredName())).count());
        Map<Integer, Integer> counts = new HashMap<>();
        for (Structure structure : registries.registryOrThrow(Registries.STRUCTURE)) {
            int step = structure.step().ordinal();
            seeding.put(structure, new int[]{step, counts.merge(step, 1, Integer::sum) - 1});
        }
    }

    /** Where strongholds may start: a spread grid, as a planet has no origin for vanilla's rings. */
    static RandomSpreadStructurePlacement strongholdGrid() {
        return new RandomSpreadStructurePlacement(STRONGHOLD_SPACING, STRONGHOLD_SEPARATION, RandomSpreadType.TRIANGULAR, STRONGHOLD_SALT);
    }

    /**
     * A placement's exclusion zone when it keeps away from a set on vanilla's concentric rings
     * (Dungeons and Taverns' shrines keep 15 chunks from strongholds), or null. Vanilla works its
     * rings out once, searching biomes round 128 spots up to 1,300 chunks from the origin, and every
     * check waits for that: here each of those biomes is real Earth data from far away.
     */
    @Nullable private StructurePlacement.ExclusionZone ringExclusion(StructurePlacement placement, String set) {
        var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registries);
        var json = written(ops, placement, set);
        if (json == null || !json.has("exclusion_zone")) return null;
        StructurePlacement.ExclusionZone zone = read(StructurePlacement.ExclusionZone.CODEC, ops, json.get("exclusion_zone"), set);
        return zone != null && zone.otherSet().isBound() && zone.otherSet().value().placement() instanceof ConcentricRingsStructurePlacement ? zone : null;
    }

    /** The same placement with no exclusion zone, or null if its codec cannot say it. */
    @Nullable private StructurePlacement withoutExclusion(StructurePlacement placement, String set) {
        var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registries);
        var json = written(ops, placement, set);
        if (json == null) return null;
        json.remove("exclusion_zone");
        return read(StructurePlacement.CODEC, ops, json, set);
    }

    /** A placement as its codec writes it, or null if a mod's codec cannot, by error or by throwing (#200). */
    @Nullable private static com.google.gson.JsonObject written(com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops,
                                                              StructurePlacement placement, String set) {
        try {
            return StructurePlacement.CODEC.encodeStart(ops, placement).result()
                    .filter(com.google.gson.JsonElement::isJsonObject).map(com.google.gson.JsonElement::getAsJsonObject).orElse(null);
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("Cubic world: could not inspect the placement of structure set {}; keeping it as it is", set, failure);
            return null;
        }
    }

    /** What a codec reads from a placement's own JSON, or null if a mod's codec cannot, by error or by throwing (#200). */
    @Nullable private static <T> T read(com.mojang.serialization.Codec<T> codec,
            com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops, com.google.gson.JsonElement json, String set) {
        try {
            return codec.parse(ops, json).result().orElse(null);
        } catch (RuntimeException | LinkageError failure) {
            LOGGER.warn("Cubic world: could not read back the placement of structure set {}; keeping it as it is", set, failure);
            return null;
        }
    }

    /** Whether a structure set's placement allows a start in a chunk. */
    private boolean startsIn(Kind kind, int chunkX, int chunkZ) {
        if (!kind.placement.isStructureChunk(state, chunkX, chunkZ)) return false;
        return kind.apart == null || !state.hasStructureChunkInRange(kind.apart.otherSet(), chunkX, chunkZ, kind.apart.chunkCount());
    }

    /**
     * Whether a structure set lies at vanilla's fixed depths, so it is laid out in a frame with
     * vanilla's Y 64 at the local floor. Vanilla's are listed. Another mod's are if every structure
     * in the set starts at a fixed height rather than on the ground (a jigsaw start height with no
     * heightmap to project it onto, as Repurposed Structures' mineshafts), or, for structures built
     * by code that say neither, if they are made in an underground step (YUNG's mineshafts).
     */
    private boolean deep(String id, StructureSet set) {
        if (id.startsWith("minecraft:")) return DEEP.contains(id);
        if (set.structures().isEmpty()) return false;
        var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, registries);
        for (StructureSet.StructureSelectionEntry entry : set.structures()) {
            Structure structure = entry.structure().value();
            if (!fixedHeight(structure.step(), () -> Structure.DIRECT_CODEC.encodeStart(ops, structure).result().orElse(null),
                    id + "/" + entry.structure().unwrapKey().map(k -> k.location().toString()).orElse("<unregistered>"))) return false;
        }
        return true;
    }

    /** Codec inspection is advisory: a mod's encoder can fail even when its structure generates normally. */
    static boolean fixedHeight(GenerationStep.Decoration step, java.util.function.Supplier<com.google.gson.JsonElement> encode,
                               String id) {
        com.google.gson.JsonElement json = null;
        try {
            json = encode.get();
        } catch (RuntimeException | LinkageError failure) {
            // SGJourney 0.6.55, for example, throws from Optional.of in its encoder (#200).
            // Keep the structure and use the same fallback as an unsuccessful DataResult.
            LOGGER.warn("Cubic world: could not inspect structure {} for depth; using generation step {}", id, step, failure);
        }
        if (json != null && json.isJsonObject()) {
            var object = json.getAsJsonObject();
            if (object.has("project_start_to_heightmap")) return false;
            if (object.has("start_height")) return true;
        }
        return switch (step) {
            case UNDERGROUND_STRUCTURES, STRONGHOLDS, UNDERGROUND_DECORATION -> true;
            default -> false;
        };
    }

    /** Copies into a cube every structure block, block entity and entity falling in it. */
    void place(LevelChunkSection section, int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities) {
        place(section, cx, cy, cz, blockEntities, entities, null, null);
    }

    /** Copies into a cube every structure block, block entity, entity and scheduled tick falling in it; returns true if any block was written. */
    boolean place(LevelChunkSection section, int cx, int cy, int cz, List<CompoundTag> blockEntities, List<CompoundTag> entities,
                  @Nullable List<CubeCodec.PendingTick<Block>> blockTicks,
                  @Nullable List<CubeCodec.PendingTick<Fluid>> fluidTicks) {
        if (!generate) return false;
        boolean wroteBlocks = false;
        long key = SectionPos.asLong(cx, cy, cz);
        for (Start start : column(cx, cz)) {
            if (!placesInto(start.low, start.reach.maxY(), cy)) continue;
            Patch patch = overlay(start).get(key);
            if (patch == null) continue;
            if (patch.at.length > 0) wroteBlocks = true;
            for (int i = 0; i < patch.at.length; i++) {
                int at = patch.at[i];
                section.setBlockState(at & 15, at >> 8 & 15, at >> 4 & 15, patch.states[i], false);
            }
            if (patch.at.length > 0 && (!blockEntities.isEmpty()
                    || (blockTicks != null && !blockTicks.isEmpty())
                    || (fluidTicks != null && !fluidTicks.isEmpty()))) {
                // Whatever the terrain or an earlier structure had at a written position is gone.
                Set<Integer> written = new java.util.HashSet<>();
                for (short at : patch.at) written.add((int) at);
                if (!blockEntities.isEmpty()) {
                    blockEntities.removeIf(tag -> written.contains((tag.getInt("y") & 15) << 8 | (tag.getInt("z") & 15) << 4 | tag.getInt("x") & 15));
                }
                if (blockTicks != null && !blockTicks.isEmpty()) {
                    blockTicks.removeIf(t -> written.contains((t.y() & 15) << 8 | (t.z() & 15) << 4 | t.x() & 15));
                }
                if (fluidTicks != null && !fluidTicks.isEmpty()) {
                    fluidTicks.removeIf(t -> written.contains((t.y() & 15) << 8 | (t.z() & 15) << 4 | t.x() & 15));
                }
            }
            for (CompoundTag tag : patch.blockEntities) blockEntities.add(tag.copy());
            for (CompoundTag tag : patch.entities) entities.add(tag.copy());
            if (blockTicks != null && !patch.blockTicks.isEmpty()) blockTicks.addAll(patch.blockTicks);
            if (fluidTicks != null && !patch.fluidTicks.isEmpty()) fluidTicks.addAll(patch.fluidTicks);
        }
        return wroteBlocks;
    }

    /** Lookup-boundary placement check: treats StartFailed and transient MissingTerrainException as absent. */
    private boolean startsInForLookup(Kind kind, int chunkX, int chunkZ) { return Boolean.TRUE.equals(placedIn(kind, chunkX, chunkZ)); }

    /** Whether a structure set's placement allows a start in a chunk, or null if that cannot be told now. */
    @Nullable private Boolean placedIn(Kind kind, int chunkX, int chunkZ) {
        try {
            return startsIn(kind, chunkX, chunkZ);
        } catch (StartFailed | MissingTerrainException failed) {
            return null;
        } catch (RuntimeException e) {
            if (isMissingTerrain(e)) return null;
            throw e;
        }
    }

    /**
     * Whether the world has a say in where any structure of a set stands: by what is built there, or, for what lies in the
     * sea, by how deep the water is.
     */
    private boolean asksForGround(Kind kind) {
        boolean sites = host.sites() != null, drowns = host.drowns();
        return (sites || drowns) && kind.set.value().structures().stream().map(e -> e.structure().value())
                .anyMatch(structure -> sites && canShow(kind, structure) || drowns && lies(structure));
    }

    /** At most so many starts are laid out aside for one search on the server thread, the nearest ones. */
    private static final int MOST_LOCATED = 64;

    /**
     * The nearest start of a wanted structure within {@code radius} chunks of a block column, as
     * the centre of its pieces at real heights, or null. Slow where starts are not yet known.
     */
    @Nullable BlockPos locate(java.util.function.Predicate<Structure> wanted, int x, int z, int radius) { return search(wanted, x, z, radius).at(); }

    /**
     * The same with what was found, and whether it is sure to be the nearest one.
     *
     * <p>In a world with a say in where structures stand, the server thread is told only what is already known of those it
     * has a say in: whether one stands can take a map that has to come first, so one place after another would be laid out
     * there for nothing. The nearest unknown ones are laid out aside for the next time. So it is for wrecks and ruins where
     * those have to lie under the water, which takes the ground under all of each.
     */
    SurfaceGenerator.Located search(java.util.function.Predicate<Structure> wanted, int x, int z, int radius) {
        if (!generate) return SurfaceGenerator.Located.NONE;
        boolean says = host.sites() != null || host.drowns(), server = says && onServerThread.getAsBoolean();
        long unknown = Long.MAX_VALUE; // how far the nearest place is that could not be judged
        boolean waiting = false;
        int aside = 0;
        int cx = x >> 4, cz = z >> 4;
        // Nearest candidate first, so only the few closest starts are laid out (eyes of ender ask on the server thread)
        List<long[]> candidates = new ArrayList<>();
        for (Kind kind : kinds) {
            if (kind.set.value().structures().stream().noneMatch(e -> wanted.test(e.structure().value()))) continue;
            if (kind.spread == null) {
                // Another mod's placement: every chunk in reach, nearest first, out to 2,000 blocks.
                int r = Math.min(radius, OWN_PLACEMENT_SEARCH);
                for (int qz = cz - r; qz <= cz + r; qz++) for (int qx = cx - r; qx <= cx + r; qx++) {
                    long d = (long) (qx - cx) * (qx - cx) + (long) (qz - cz) * (qz - cz);
                    if (d > (long) r * r) continue;
                    Boolean placed = placedIn(kind, qx, qz);
                    if (placed == null) {
                        unknown = Math.min(unknown, d);
                        waiting |= server && asksForGround(kind);
                    } else if (placed) candidates.add(new long[]{d, kind.index, qx, qz});
                }
                continue;
            }
            int spacing = kind.spread.spacing();
            for (int rz = Math.floorDiv(cz - radius, spacing); rz <= Math.floorDiv(cz + radius, spacing); rz++)
                for (int rx = Math.floorDiv(cx - radius, spacing); rx <= Math.floorDiv(cx + radius, spacing); rx++) {
                    ChunkPos chunk = kind.spread.getPotentialStructureChunk(seed, rx * spacing, rz * spacing);
                    long d = (long) (chunk.x - cx) * (chunk.x - cx) + (long) (chunk.z - cz) * (chunk.z - cz);
                    if (d <= (long) radius * radius) candidates.add(new long[]{d, kind.index, chunk.x, chunk.z});
                }
        }
        candidates.sort(java.util.Comparator.comparingLong(c -> c[0]));
        for (long[] c : candidates) {
            Kind kind = kinds.get((int) c[1]);
            int chunkX = (int) c[2], chunkZ = (int) c[3];
            boolean only = server && asksForGround(kind); // what is known
            if (closed && says) return new SurfaceGenerator.Located(null, null, false, waiting || only);
            Start start;
            if (only) {
                Boolean placed = placedIn(kind, chunkX, chunkZ);
                if (Boolean.FALSE.equals(placed)) continue;
                Kept<Optional<Start>> cached = placed == null ? null : kept(starts, startKey(kind.index, chunkX, chunkZ));
                if (cached == null) {
                    unknown = Math.min(unknown, c[0]);
                    waiting = true;
                    // Only whether it stands. Its blocks can be a village a kilometre away, ahead of where somebody is.
                    if (placed != null && aside++ < MOST_LOCATED)
                        ask(askedStarts, startKey(kind.index, chunkX, chunkZ), () -> start(kind, chunkX, chunkZ), false);
                    continue;
                }
                start = cached.value.orElse(null);
                if (start == null || !wanted.test(start.start.getStructure())) {
                    // Left out by ground that lacks data, it is not known to be none.
                    if (cached.good != null) {
                        unknown = Math.min(unknown, c[0]);
                        waiting = true;
                    }
                    continue;
                }
                if (!standsForLookup(start)) {
                    // A worker can have found it free since. Only one that is known to be refused is none.
                    if (start.site != null && !Boolean.FALSE.equals(start.site.free)) {
                        unknown = Math.min(unknown, c[0]);
                        waiting = true;
                    }
                    continue;
                }
            } else {
                boolean passing;
                try {
                    if (!startsIn(kind, chunkX, chunkZ)) continue;
                    Kept<Optional<Start>> laid = laidOut(kind, chunkX, chunkZ);
                    start = laid.value.orElse(null);
                    passing = laid.good != null && (start == null || !wanted.test(start.start.getStructure()));
                    if (start != null && !stands(start)) start = null;
                }
                catch (StartFailed | MissingTerrainException failed) { unknown = Math.min(unknown, c[0]); continue; } // asked again next time
                catch (RuntimeException e) { if (isMissingTerrain(e)) { unknown = Math.min(unknown, c[0]); continue; } throw e; }
                if (passing) {
                    unknown = Math.min(unknown, c[0]);
                    waiting = true;
                }
                if (start == null || !wanted.test(start.start.getStructure())) continue;
            }
            Structure structure = start.start.getStructure();
            boolean sure = unknown > c[0]; // one as near as this may be in its place
            if (start.frame.shift == 0) {
                StructureStart settled = realStarts.get(start.key);
                if (settled != null) return new SurfaceGenerator.Located(settled.getBoundingBox().getCenter(), structure, sure, waiting);
            }
            BlockPos centre = start.start.getBoundingBox().getCenter().above(start.frame.shift);
            // At the height it was laid out at: nobody goes there by the height, and the ground may have to be read.
            if (only) return new SurfaceGenerator.Located(centre, structure, sure, waiting);
            // Pieces that settle onto the ground as they are placed (temples, shipwrecks) still sit at vanilla's start height here
            int ground;
            try { ground = host.ground(centre.getX(), centre.getZ()); }
            catch (MissingTerrainException failed) { unknown = Math.min(unknown, c[0]); continue; }
            catch (RuntimeException e) { if (isMissingTerrain(e)) { unknown = Math.min(unknown, c[0]); continue; } throw e; }
            return new SurfaceGenerator.Located(start.frame.shift == 0 && Math.abs(centre.getY() - ground) > 64 && start.start.getPieces().size() == 1
                    && !(structure instanceof OceanMonumentStructure) ? centre.atY(ground) : centre, structure, sure, waiting);
        }
        return unknown == Long.MAX_VALUE ? SurfaceGenerator.Located.NONE : new SurfaceGenerator.Located(null, null, false, waiting);
    }

    /**
     * The starts reaching a chunk column at real heights, standing in for the structure references
     * vanilla keeps in chunks, which the carrier's chunks never get. Mob spawns (guardians in
     * monuments, none in trial chambers) and advancements ask about these.
     */
    /**
     * The one biome a structure reaching a cube keeps to, as ancient cities keep to the deep dark, or null. The cube's
     * caves are then all that biome, so no lush cave grows through a city that started in the deep dark beside it.
     */
    @Nullable Holder<Biome> soleBiome(int cx, int cy, int cz) {
        BoundingBox cube = new BoundingBox(cx << 4, cy << 4, cz << 4, (cx << 4) + 15, (cy << 4) + 15, (cz << 4) + 15);
        for (Start start : column(cx, cz)) {
            var biomes = start.start.getStructure().biomes();
            if (biomes.size() == 1 && start.reach.intersects(cube)) return biomes.get(0);
        }
        return null;
    }

    List<StructureStart> startsAt(int cx, int cz) { return startsAt(cx, cz, null, true); }

    List<StructureStart> startsAt(int cx, int cz, @Nullable Predicate<Structure> wanted) { return startsAt(cx, cz, wanted, false); }

    /**
     * The starts of wanted structures (all, if null) reaching a chunk column at real heights. Off
     * the server thread, only the structure sets that hold a wanted structure are laid out. A
     * {@code probe} (mob spawns asking round every player) is queued from a smaller share.
     */
    List<StructureStart> startsAt(int cx, int cz, @Nullable Predicate<Structure> wanted, boolean probe) {
        if (!generate) return List.of();
        long key = ChunkPos.asLong(cx, cz);
        boolean server = onServerThread.getAsBoolean();
        Kept<List<Start>> knownLaid = kept(known, key);
        Kept<List<Start>> laid = knownLaid != null ? knownLaid : kept(columns, key); // laid out when the column's cubes generated or loaded
        List<StructureStart> ready = laid == null ? null : (server ? realIfMade(laid.value) : real(laid.value));
        if (ready != null) {
            if (allRealStartsPresent(laid.value)) {
                if (knownLaid == null) known.offer(key, laid); // the server thread: kept only if no other thread is writing
            } else if (server && !backingOff(key)) {
                ask(asked, key, () -> startsLaidOut(cx, cz, true), probe);
            }
            return only(ready, wanted);
        }
        Predicate<Kind> holding = wanted == null ? kind -> true
                : kind -> kind.set.value().structures().stream().anyMatch(e -> wanted.test(e.structure().value()));
        if (isReentrantStart()) {
            // Inside a structure-generation callback: read cached starts only and never publish partial columns.
            try {
                return only(real(reaching(cx, cz, holding)), wanted);
            } catch (StartFailed | MissingTerrainException failed) {
                return List.of();
            } catch (RuntimeException e) {
                if (isMissingTerrain(e)) return List.of();
                throw e;
            }
        }
        if (server) {
            // Mods ask from players' ticks which structure a player stands in (YUNG's desert temples every tick),
            // and mob spawns ask for every chunk round every player. Laying starts out there held the server
            // thread, behind cube workers laying out big jigsaw structures, for minutes; even walking every
            // set's placement grid there costs seconds a tick with sets whose placement reads its config each
            // time (Create: Structures Arise). Every generated cube lays its column out, so where a player
            // stands is known; a column not yet laid out is laid out aside, and until then the answer is none.
            if (!backingOff(key)) ask(asked, key, () -> startsLaidOut(cx, cz, true), probe);
            return List.of();
        }
        try {
            if (wanted != null && kept(columns, key) == null) return only(real(reaching(cx, cz, holding)), wanted);
            return only(startsLaidOut(cx, cz, false), wanted);
        } catch (StartFailed | MissingTerrainException failed) {
            return List.of(); // nothing kept: asked again next time
        } catch (RuntimeException e) {
            if (isMissingTerrain(e)) return List.of();
            throw e;
        }
    }

    private static List<StructureStart> only(List<StructureStart> starts, @Nullable Predicate<Structure> wanted) {
        return wanted == null ? starts : starts.stream().filter(start -> wanted.test(start.getStructure())).toList();
    }

    private List<StructureStart> real(List<Start> starts) {
        List<StructureStart> real = new ArrayList<>(starts.size());
        for (Start start : starts) real.add(real(start));
        return List.copyOf(real);
    }

    private List<StructureStart> startsLaidOut(int cx, int cz, boolean settle) {
        long key = ChunkPos.asLong(cx, cz);
        Kept<List<Start>> laid = kept(columns, key);
        if (laid == null) laid = kept(known, key);
        if (laid == null) {
            laid = reaching(cx, cz);
            if (!settle) laid = keep(columns, key, laid);
        }
        for (Start start : laid.value) {
            if (start.frame.shift != 0) real(start);
            else if (settle && realStarts.get(start.key) == null) overlay(start);
        }
        if (settle) laid = keep(columns, key, laid);
        if (allRealStartsPresent(laid.value)) known.put(key, laid);
        failed.remove(key);
        return real(laid.value);
    }

    private boolean allRealStartsPresent(List<Start> laid) {
        for (Start start : laid) {
            if (realStarts.get(start.key) == null) return false;
        }
        return true;
    }

    /** The starts at real heights where each is already made, without making deep ones' copies here; null if one is not. */
    @Nullable private List<StructureStart> realIfMade(List<Start> laid) {
        if (laid.isEmpty()) return List.of();
        List<StructureStart> real = new ArrayList<>(laid.size());
        for (Start start : laid) {
            StructureStart made = realStarts.get(start.key);
            if (made == null && start.frame.shift == 0) made = start.start;
            if (made == null) return null;
            real.add(made);
        }
        return List.copyOf(real);
    }

    /**
     * A cube came from the save: its column is laid out aside, as a generated cube's is laid out,
     * so lookups in structures there (mob spawns, YUNG's temples) find them. Never on the thread
     * that read it: a cube worker laying it out waited on the start lock behind whatever slow start
     * held it (an ancient city), though its cube was already made. An arrival waits for it instead
     * (see {@link #ready}).
     */
    void warm(int cx, int cz) {
        if (!generate || closed) return;
        long key = ChunkPos.asLong(cx, cz);
        if (backingOff(key)) return;
        Kept<List<Start>> knownLaid = kept(known, key);
        Kept<List<Start>> laid = knownLaid != null ? knownLaid : kept(columns, key);
        if (laid != null && allRealStartsPresent(laid.value)) {
            if (knownLaid == null) known.offer(key, laid);
            return;
        }
        ask(asked, key, () -> startsLaidOut(cx, cz, true), true);
    }

    /**
     * Server thread, for an arrival: whether a chunk column's starts are laid out and published, so
     * the first lookups there answer right. Until they are, asks for them aside as a lookup of its
     * own, not a probe, so mob spawns cannot crowd it out. A column whose layout failed is asked
     * again once its backoff ends, and is not ready meanwhile.
     */
    boolean ready(int cx, int cz) {
        if (!generate || closed) return true;
        long key = ChunkPos.asLong(cx, cz);
        Kept<List<Start>> knownLaid = kept(known, key);
        Kept<List<Start>> laid = knownLaid != null ? knownLaid : kept(columns, key);
        if (laid != null && allRealStartsPresent(laid.value)) {
            if (knownLaid == null) known.offer(key, laid);
            return true;
        }
        if (!backingOff(key)) ask(asked, key, () -> startsLaidOut(cx, cz, true), false);
        return false;
    }

    private boolean backingOff(long key) {
        Long failedAt = failed.get(key);
        return failedAt != null && System.nanoTime() - failedAt <= retryNanos;
    }

    /** For tests: how long a failed column is left before it is tried again. */
    void retryAfter(long nanos) { retryNanos = nanos; }

    private void failedAt(long key, Throwable failure) {
        if (closed) return;
        if (failed.size() > 4096) failed.clear();
        failed.put(key, System.nanoTime());
        if (lookupFailed.compareAndSet(false, true))
            LOGGER.warn("Cubic world: laying out structures for a lookup failed; that place answers none for a while", failure);
    }

    /** How many lookups are queued or running. For tests. */
    int queued() { return queued.get(); }

    /** Whether a chunk column's starts are laid out and published. For tests. */
    boolean laidOut(int cx, int cz) { return kept(known, ChunkPos.asLong(cx, cz)) != null; }

    /**
     * Lays something out aside for the server thread, once per key and at most {@link #MOST_QUEUED}
     * at a time, probes (and columns loaded from the save) at most {@link #MOST_PROBES}. A failure
     * is remembered apart from what is known, and the column is not tried again for a while.
     */
    private void ask(Set<Long> pending, long key, Runnable work, boolean probe) {
        if (closed) return;
        int most = probe ? MOST_PROBES : MOST_QUEUED;
        for (int now = queued.get(); ; now = queued.get()) { // a place is taken before anything is queued, so no share is overrun
            if (now >= most) return;
            if (queued.compareAndSet(now, now + 1)) break;
        }
        if (!pending.add(key)) {
            queued.decrementAndGet();
            return;
        }
        try {
            LOOKUPS.execute(() -> {
                try {
                    if (!closed) work.run();
                } catch (java.util.concurrent.CancellationException closing) {
                    // the world is closing
                } catch (RuntimeException | LinkageError failure) {
                    // Transient MissingTerrainException must never poison column backoff so lookups recover immediately.
                    if (!isMissingTerrain(failure)) {
                        if (pending != askedStarts) failedAt(key, failure);
                        // One that could not be laid out has been told of and counted there.
                        else if (!(failure instanceof StartFailed) && failedAside.size() < 64 && failedAside.add(key))
                            LOGGER.warn("Cubic world: a structure start could not be worked out aside; asked again later (logged once for each)", failure);
                    }
                } finally {
                    pending.remove(key);
                    queued.decrementAndGet();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException full) {
            pending.remove(key);
            queued.decrementAndGet();
        }
    }

    /** Starts whose failure aside has been told of. */
    private final Set<Long> failedAside = ConcurrentHashMap.newKeySet();

    /** Drops the lookups queued for this world. */
    void close() { closed = true; }

    @Nullable StructureStart startOf(Structure structure, int chunkX, int chunkZ) { return startOf(structure, chunkX, chunkZ, false); }

    /**
     * One structure's start in a chunk at real heights, or null. On the server thread, only one
     * already known (see {@link #startsAt}); one not known is laid out aside, from the probes'
     * share when a {@code probe} asks (mob spawns following up {@code getAllStructuresAt}).
     */
    @Nullable StructureStart startOf(Structure structure, int chunkX, int chunkZ, boolean probe) {
        if (!generate) return null;
        boolean server = onServerThread.getAsBoolean();
        for (Kind kind : kinds) {
            if (server) {
                // A start already laid out is answered; one not yet known is laid out aside.
                if (kind.set.value().structures().stream().noneMatch(e -> e.structure().value() == structure)) continue;
                if (!startsInForLookup(kind, chunkX, chunkZ)) continue;
                long key = startKey(kind.index, chunkX, chunkZ);
                Kept<Optional<Start>> cached = kept(starts, key);
                if (cached == null) {
                    layAside(kind, chunkX, chunkZ, probe);
                    continue;
                }
                Start start = cached.value.orElse(null);
                if (start == null || start.start.getStructure() != structure || !standsForLookup(start)) continue;
                StructureStart made = realStarts.get(start.key);
                if (made == null) {
                    if (start.frame.shift != 0) {
                        ask(askedStarts, key, () -> real(start), probe); // a deep start's copy, made aside
                        return null;
                    }
                    ask(askedStarts, key, () -> overlay(start), probe); // settle shift == 0 bounds aside (or retry after MissingTerrainException / eviction)
                    return start.start;
                }
                return made;
            }
            if (kind.set.value().structures().stream().noneMatch(e -> e.structure().value() == structure)) continue;
            Start start;
            try {
                if (!startsIn(kind, chunkX, chunkZ)) continue;
                start = start(kind, chunkX, chunkZ);
            }
            catch (StartFailed | MissingTerrainException failed) { continue; }
            catch (RuntimeException e) { if (isMissingTerrain(e)) continue; throw e; }
            if (start != null && start.start.getStructure() == structure) return real(start);
        }
        return null;
    }

    /** Lays a start out aside for a lookup on the server thread, with what the next ask for it reads. */
    private void layAside(Kind kind, int chunkX, int chunkZ, boolean probe) {
        long key = startKey(kind.index, chunkX, chunkZ);
        ask(askedStarts, key, () -> {
            Start made = start(kind, chunkX, chunkZ);
            if (made == null) return;
            if (made.frame.shift != 0) real(made); // a deep start's copy too, so the next ask only reads
            else if (realStarts.get(made.key) == null) overlay(made);
        }, probe);
    }

    /**
     * Whether a structure clears the ground at a column: within {@link #ADAPT} of a rigid piece of
     * a surface structure that fits the terrain to itself, where {@link #adapt} cuts away whatever
     * stands above its floor. Trees rooted there would be cut to stumps.
     */
    boolean clears(int x, int z) {
        for (Start start : column(x >> 4, z >> 4)) {
            if (start.frame.shift != 0) continue;
            TerrainAdjustment how = start.start.getStructure().terrainAdaptation();
            if (how != TerrainAdjustment.BEARD_THIN && how != TerrainAdjustment.BEARD_BOX) continue;
            if (x < start.reach.minX() || x > start.reach.maxX() || z < start.reach.minZ() || z > start.reach.maxZ()) continue;
            for (StructurePiece piece : start.start.getPieces()) {
                if (piece instanceof PoolElementStructurePiece pool && pool.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) continue;
                BoundingBox b = piece.getBoundingBox();
                if (x >= b.minX() - ADAPT && x <= b.maxX() + ADAPT && z >= b.minZ() - ADAPT && z <= b.maxZ() + ADAPT) return true;
            }
        }
        return false;
    }

    /** A start as it stands in the real world: settled copies for surface structures, moved copies for deep ones. */
    private StructureStart real(Start start) {
        StructureStart cached = realStarts.get(start.key);
        if (cached != null) return cached;
        if (start.frame.shift == 0) return start.start;
        StructureStart copy = moved(start.start, new ChunkPos(start.chunkX, start.chunkZ), start.frame.shift);
        return realStarts.putIfAbsent(start.key, copy != null ? copy : start.start); // one that cannot be copied stands as it is
    }

    /**
     * A copy of a start laid out in a frame, moved up by the frame's shift to real heights, or null,
     * also where a piece (another mod's) throws as it is saved or loaded: else every ask would make
     * the same failing copy again.
     */
    @Nullable private StructureStart moved(StructureStart start, ChunkPos chunk, int shift) {
        StructureStart copy;
        try {
            StructurePieceSerializationContext context = testSerializationContext != null
                    ? testSerializationContext
                    : StructurePieceSerializationContext.fromLevel(level);
            copy = StructureStart.loadStaticStart(context, start.createTag(context, chunk), seed);
        } catch (RuntimeException | LinkageError failure) {
            if (copyFailed.compareAndSet(false, true))
                LOGGER.warn("Cubic world: a start of {} could not be copied to real heights; lookups see it at its layout's depth",
                        registries.registryOrThrow(Registries.STRUCTURE).getKey(start.getStructure()), failure);
            return null;
        }
        if (copy == null || !copy.isValid() || copy.getPieces().size() != start.getPieces().size()) return null;
        for (StructurePiece piece : copy.getPieces()) piece.move(0, shift, 0);
        return copy;
    }

    /**
     * A start of a structure in a chunk made as /place structure makes one: whatever the biome and
     * whether or not the placement grid has one there, laid out in the frame its structure set
     * uses and returned at real heights. Null where it cannot start.
     */
    @Nullable StructureStart placed(Structure structure, ChunkPos chunk) {
        Kind kind = null;
        for (Kind k : kinds) {
            if (k.set.value().structures().stream().anyMatch(e -> e.structure().value() == structure)) { kind = k; break; }
        }
        boolean deep = kind != null && kind.deep, relative = kind != null && kind.relative;
        Frame frame = new Frame(deep || relative ? host.floor(chunk.getMiddleBlockX(), chunk.getMiddleBlockZ()) - 64 : 0, deep);
        StructureStart made;
        synchronized (STARTS) {
            made = structure.generate(registries, frame, frame.getBiomeSource(), randomState, level == null ? testTemplates : level.getStructureManager(),
                    seed, chunk, 0, frame.heights, biome -> true);
        }
        if (!made.isValid()) return null;
        return frame.shift == 0 ? made : moved(made, chunk, frame.shift);
    }

    /** For tests without a level: where structures read their templates. */
    void templates(net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager templates) { testTemplates = templates; }

    /** For tests: which thread counts as the server's. */
    void serverThread(BooleanSupplier onServerThread) { this.onServerThread = onServerThread; }

    /** The chunk generator vanilla structure code sees this world through, at real heights. */
    ChunkGenerator view() {
        Frame frame = view;
        if (frame == null) view = frame = new Frame(0, false);
        return frame;
    }

    /** The structures reaching a block column, with how many blocks each lays and how many in the cube at y. For checking. */
    String describe(int x, int y, int z) {
        StringBuilder text = new StringBuilder();
        long cube = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
        for (Start start : column(x >> 4, z >> 4)) {
            Long2ObjectOpenHashMap<Patch> overlay = overlay(start);
            int blocks = 0, entities = 0;
            for (Patch patch : overlay.values()) { blocks += patch.at.length; entities += patch.entities.size(); }
            Patch here = overlay.get(cube);
            text.append(registries.registryOrThrow(Registries.STRUCTURE).getKey(start.start.getStructure()))
                    .append(" box ").append(start.start.getBoundingBox().moved(0, start.frame.shift, 0))
                    .append(": ").append(blocks).append(" blocks, ").append(entities).append(" entities, ")
                    .append(here == null ? 0 : here.at.length).append(" here, by cube y in this column:");
            for (int cy = (start.low >> 4); cy <= (start.reach.maxY() >> 4); cy++) {
                Patch p = overlay.get(SectionPos.asLong(x >> 4, cy, z >> 4));
                if (p != null) text.append(' ').append(cy).append('=').append(p.at.length);
            }
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = minX, maxY = maxX, minZ = minX, maxZ = maxX;
            for (long key : overlay.keySet()) {
                minX = Math.min(minX, SectionPos.x(key)); maxX = Math.max(maxX, SectionPos.x(key));
                minY = Math.min(minY, SectionPos.y(key)); maxY = Math.max(maxY, SectionPos.y(key));
                minZ = Math.min(minZ, SectionPos.z(key)); maxZ = Math.max(maxZ, SectionPos.z(key));
            }
            text.append(" cubes x ").append(minX).append("..").append(maxX).append(" y ").append(minY).append("..").append(maxY)
                    .append(" z ").append(minZ).append("..").append(maxZ).append(", ").append(start.start.getPieces().size()).append(" pieces: ");
            java.util.TreeMap<Integer, Integer> byY = new java.util.TreeMap<>();
            java.util.TreeMap<String, Integer> lowest = new java.util.TreeMap<>();
            final int bottom = minY;
            overlay.forEach((key, patch) -> {
                byY.merge(SectionPos.y(key), patch.at.length, Integer::sum);
                if (SectionPos.y(key) == bottom) for (BlockState state : patch.states) lowest.merge(state.getBlock().getDescriptionId(), 1, Integer::sum);
            });
            text.append(" by cube y ").append(byY).append(" lowest ").append(lowest).append(' ');
            text.append("; ");
        }
        return text.length() == 0 ? "No structures here." : text.toString();
    }

    // Placement: which structures start where -----------------------------------------------------

    /**
     * Collision-free 64-bit cache key for {@code (kind, chunkX, chunkZ)}: 20 bits for structure
     * set index (up to 1,048,576 sets) and 22 signed bits each for chunk X/Z (±2,097,151 chunks =
     * ±33.55M blocks), passed through {@link it.unimi.dsi.fastutil.HashCommon#mix(long)} (bijective).
     */
    static long startKey(int kind, int chunkX, int chunkZ) {
        long raw = ((long) (kind & 0xFFFFF) << 44)
                | (((long) chunkX & 0x3FFFFFL) << 22)
                | ((long) chunkZ & 0x3FFFFFL);
        return it.unimi.dsi.fastutil.HashCommon.mix(raw);
    }

    /** Tracks in-flight {@link #makeStart} recursion on the current thread to prevent self-join and lock-inversion deadlocks. */
    private static final ThreadLocal<Integer> START_DEPTH = ThreadLocal.withInitial(() -> 0);

    private static boolean isReentrantStart() {
        return Thread.holdsLock(STARTS) || START_DEPTH.get() > 0;
    }

    /** The starts reaching a chunk column, in a fixed order. */
    private List<Start> column(int cx, int cz) {
        if (!generate) return List.of();
        long key = ChunkPos.asLong(cx, cz);
        Kept<List<Start>> cached = kept(columns, key);
        if (cached != null) return cached.value;
        if (isReentrantStart()) return reaching(cx, cz, kind -> true);
        Kept<List<Start>> made = keep(columns, key, reaching(cx, cz));
        // Deep starts' moved copies are made here (a few milliseconds), so the server thread only reads them.
        for (Start start : made.value) if (start.frame.shift != 0) real(start);
        if (kept(known, key) == null && allRealStartsPresent(made.value)) known.put(key, made);
        return made.value;
    }

    /** The starts reaching a chunk column, for as long as the ground they were laid out on may be used. */
    private Kept<List<Start>> reaching(int cx, int cz) {
        long mark = host.lackMark();
        List<Start> found = reaching(cx, cz, kind -> true);
        return new Kept<>(found, host.lackedSince(mark));
    }

    /** The starts of some structure sets reaching a chunk column, in a fixed order. */
    private List<Start> reaching(int cx, int cz, Predicate<Kind> which) {
        List<Start> found = new ArrayList<>();
        int x0 = cx << 4, z0 = cz << 4;
        for (Kind kind : kinds) {
            if (closed) throw new java.util.concurrent.CancellationException("cubic world closed"); // nothing half laid out is kept
            if (!which.test(kind)) continue;
            if (kind.spread == null) {
                for (int z = cz - REACH; z <= cz + REACH; z++) for (int x = cx - REACH; x <= cx + REACH; x++) {
                    if (!startsIn(kind, x, z)) continue;
                    Start start = laid(kind, x, z);
                    if (start != null && start.reach.intersects(x0, z0, x0 + 15, z0 + 15) && stands(start)) found.add(start);
                }
                continue;
            }
            int spacing = kind.spread.spacing();
            for (int rz = Math.floorDiv(cz - REACH, spacing); rz <= Math.floorDiv(cz + REACH, spacing); rz++)
                for (int rx = Math.floorDiv(cx - REACH, spacing); rx <= Math.floorDiv(cx + REACH, spacing); rx++) {
                    ChunkPos chunk = kind.spread.getPotentialStructureChunk(seed, rx * spacing, rz * spacing);
                    if (Math.abs(chunk.x - cx) > REACH || Math.abs(chunk.z - cz) > REACH) continue;
                    if (!startsIn(kind, chunk.x, chunk.z)) continue;
                    Start start = laid(kind, chunk.x, chunk.z);
                    if (start != null && start.reach.intersects(x0, z0, x0 + 15, z0 + 15) && stands(start)) found.add(start);
                }
        }
        return List.copyOf(found);
    }

    /** A structure set's start in a chunk, or null where it has none or the world has other use for the ground. */
    @Nullable private Start start(Kind kind, int chunkX, int chunkZ) {
        Start laid = laid(kind, chunkX, chunkZ);
        return laid == null || stands(laid) ? laid : null;
    }

    /**
     * Whether the world leaves a start its ground. Asked after the start is laid out, outside the locks and the single
     * flights that takes, as the answer can wait for a map: nobody else then waits behind it. Until the map is there
     * nothing is known and nothing kept, and whatever asked fails like any other place whose data is on its way.
     */
    private boolean stands(Start start) {
        Site site = start.site;
        if (site == null) return true;
        Boolean known = site.free;
        if (known != null) return known;
        if (isReentrantStart()) return false; // left out, as a start not laid out yet is there
        try {
            boolean free = host.sites().test(site.ground);
            site.free = free;
            return free;
        } catch (MissingTerrainException missing) {
            // The server thread does not wait. It finds the answer there when it asks again.
            if (onServerThread.getAsBoolean()) ask(askedStarts, startKey(start.kind, start.chunkX, start.chunkZ), () -> stands(start), false);
            throw missing;
        }
    }

    private boolean standsForLookup(Start start) {
        try { return stands(start); }
        catch (MissingTerrainException missing) { return false; }
    }

    /**
     * A structure set's start in a chunk as laid out, or null where it has none. Concurrent callers for the
     * same cold key share a single computation via {@link #computingStarts}. A start that throws is
     * not taken for none: the layout asking fails (a lookup's column backs off, a cube is made
     * again later), as the failure may pass (map data still coming). Transient
     * {@link MissingTerrainException} never counts toward permanent give-up. Only after
     * {@link #MOST_START_FAILURES} non-terrain failure windows is a start given up and left out.
     * One laid out on ground that lacked data, or left out for it, is kept as long as that ground is.
     */
    @Nullable private Start laid(Kind kind, int chunkX, int chunkZ) { return laidOut(kind, chunkX, chunkZ).value.orElse(null); }

    private static final Kept<Optional<Start>> NO_START = new Kept<>(Optional.empty(), null);

    /** {@link #laid} with how long that holds: for good, or while the ground it was judged by lacks data. */
    private Kept<Optional<Start>> laidOut(Kind kind, int chunkX, int chunkZ) {
        long key = startKey(kind.index, chunkX, chunkZ);
        while (true) {
            Kept<Optional<Start>> cached = kept(starts, key);
            if (cached != null) return cached;
            // Reentrant calls from inside makeStart / synchronized(STARTS) must stay cache-only to avoid
            // self-join deadlocks and AB-BA lock inversion across computingStarts and STARTS.
            if (isReentrantStart()) return NO_START;
            CompletableFuture<Kept<Optional<Start>>> flight = computingStarts.get(key);
            if (flight == null) {
                StartFailure recent = startFailures.get(key);
                if (recent != null && System.nanoTime() - recent.at < startRetryNanos) throw new StartFailed(null); // inside its backoff: not tried
                CompletableFuture<Kept<Optional<Start>>> mine = new CompletableFuture<>();
                flight = computingStarts.putIfAbsent(key, mine);
                if (flight == null) return layOut(key, mine, kind, chunkX, chunkZ);
            }
            // What this thread made of a start another one lays out would lack the same data.
            Kept<Optional<Start>> made = joinUnwrapping(flight);
            if (made.holds()) return made;
            // The data has come since, so it is laid out anew, though the other thread may not have taken its own away yet.
            computingStarts.remove(key, flight);
        }
    }

    private Kept<Optional<Start>> layOut(long key, CompletableFuture<Kept<Optional<Start>>> mine, Kind kind, int chunkX, int chunkZ) {
        try {
            Kept<Optional<Start>> afterLock = kept(starts, key);
            if (afterLock != null) {
                mine.complete(afterLock);
                return afterLock;
            }
            long mark = host.lackMark();
            Start made = null;
            try {
                try { made = makeStart(kind, chunkX, chunkZ); }
                // A mod's structure whose classes do not link (an optional dependency missing) fails the same way
                // every time: counted like any other failed start, so it is left out after a few tries, not thrown
                // out of every cube near it for as long as the world runs.
                catch (LinkageError unlinked) { throw new IllegalStateException("Structure code failed to link", unlinked); }
            } catch (java.util.concurrent.CancellationException closing) {
                mine.completeExceptionally(closing);
                throw closing; // the world is closing: not known to be missing
            } catch (MissingTerrainException missing) {
                mine.completeExceptionally(missing);
                throw missing; // transient terrain gap: never count toward permanent give-up
            } catch (RuntimeException e) {
                if (isMissingTerrain(e)) {
                    mine.completeExceptionally(e);
                    throw e;
                }
                long now = System.nanoTime();
                // Callers failing together in one window (generation and lookups, one outage) count as one try.
                int tries = startFailures.compute(key, (k, had) -> had != null && now - had.at < startRetryNanos ? had
                        : new StartFailure(had == null ? 1 : had.tries + 1, now)).tries;
                if (tries < MOST_START_FAILURES) {
                    if (startFailures.size() > 4096) startFailures.clear();
                    if (startFailed.compareAndSet(false, true))
                        LOGGER.warn("Cubic world: structure set {} failed to start in chunk {}, {}; asked again later (logged once)",
                                kind.set.getRegisteredName(), chunkX, chunkZ, e);
                    StartFailed failed = new StartFailed(e);
                    mine.completeExceptionally(failed);
                    throw failed;
                }
                LOGGER.warn("Cubic world: structure set {} failed to start in chunk {}, {} {} times; left out",
                        kind.set.getRegisteredName(), chunkX, chunkZ, tries, e);
            } catch (Error err) {
                mine.completeExceptionally(err);
                throw err;
            }
            startFailures.remove(key);
            BooleanSupplier good = host.lackedSince(mark);
            if (good != null && made != null) {
                long nth = passing.getAndIncrement();
                made = made.underKey(startKey(PASSING, (int) (nth >> 22), (int) nth));
            }
            Kept<Optional<Start>> kept = keep(starts, key, new Kept<>(Optional.ofNullable(made), good));
            mine.complete(kept);
            return kept;
        } finally {
            if (!mine.isDone()) {
                mine.completeExceptionally(new IllegalStateException("single-flight terminated without completion"));
            }
            computingStarts.remove(key, mine);
        }
    }

    /** The set index, which no set has, of the keys for starts on ground that lacked data. */
    private static final int PASSING = 0xFFFFF;

    private static <T> T joinUnwrapping(CompletableFuture<T> future) {
        try {
            return future.join();
        } catch (CompletionException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw wrapped;
        }
    }

    private static boolean isMissingTerrain(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cur = failure; cur != null && seen.add(cur); cur = cur.getCause()) {
            if (cur instanceof MissingTerrainException) return true;
        }
        return false;
    }

    /** A start that threw, not yet given up: whatever asked fails, and is asked again later. */
    static final class StartFailed extends RuntimeException {
        StartFailed(Throwable cause) { super(cause); }
    }

    @Nullable private Start makeStart(Kind kind, int chunkX, int chunkZ) {
        int depth = START_DEPTH.get();
        START_DEPTH.set(depth + 1);
        try {
            Frame frame = new Frame(kind.deep || kind.relative ? host.floor((chunkX << 4) + 8, (chunkZ << 4) + 8) - 64 : 0, kind.deep);
            ChunkPos chunk = new ChunkPos(chunkX, chunkZ);
            List<StructureSet.StructureSelectionEntry> entries = kind.set.value().structures();
            StructureStart made = StructureStart.INVALID_START;
            if (entries.size() == 1) made = generate(entries.get(0), frame, chunk);
            else {
                // Vanilla's weighted choice, retrying the others where the chosen one cannot start.
                List<StructureSet.StructureSelectionEntry> left = new ArrayList<>(entries);
                WorldgenRandom random = new WorldgenRandom(new net.minecraft.world.level.levelgen.LegacyRandomSource(0L));
                random.setLargeFeatureSeed(seed, chunkX, chunkZ);
                int total = 0;
                for (StructureSet.StructureSelectionEntry entry : left) total += entry.weight();
                while (!left.isEmpty()) {
                    int roll = random.nextInt(total), k = 0;
                    for (StructureSet.StructureSelectionEntry entry : left) {
                        roll -= entry.weight();
                        if (roll < 0) break;
                        k++;
                    }
                    StructureSet.StructureSelectionEntry entry = left.get(k);
                    made = generate(entry, frame, chunk);
                    if (made.isValid()) break;
                    left.remove(k);
                    total -= entry.weight();
                }
            }
            if (!made.isValid()) return null;
            if (made.getStructure() instanceof OceanMonumentStructure) {
                if (!monumentFloor(made.getBoundingBox())) return null;
            } else if (onSurface(kind, made, frame.shift) && !piecesFit(made.getPieces(), host::ground)) return null;
            if (host.drowns() && lies(made.getStructure()) && !beached(made.getStructure()) && standsOut(made)) return null;
            BoundingBox box = made.getBoundingBox().moved(0, frame.shift, 0);
            if (made.getStructure().terrainAdaptation() != TerrainAdjustment.NONE) box = box.inflatedBy(ADAPT, ADAPT_FILL + 4, ADAPT);
            else box = box.inflatedBy(4, 4, 4); // features in pieces (trees) reach a little past them
            if (frame.shift == 0) {
                // Temples, huts, igloos, shipwrecks and ocean ruins drop onto the ground only as they are placed
                int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
                for (int x : new int[]{box.minX(), box.getCenter().getX(), box.maxX()})
                    for (int z : new int[]{box.minZ(), box.getCenter().getZ(), box.maxZ()}) {
                        int ground = host.ground(x, z);
                        low = Math.min(low, ground); high = Math.max(high, ground);
                    }
                box = new BoundingBox(box.minX(), Math.min(box.minY(), low - 48), box.minZ(), box.maxX(), Math.max(box.maxY(), high + 32), box.maxZ());
            }
            Site site = host.sites() != null && shows(kind, made, frame.shift) ? new Site(ground(made, frame.shift)) : null;
            return new Start(kind.index, chunkX, chunkZ, made, frame, box, lowestWrite(box.minY(), frame.minY, frame.shift), site, startKey(kind.index, chunkX, chunkZ));
        } finally {
            if (depth == 0) START_DEPTH.remove(); else START_DEPTH.set(depth);
        }
    }

    /**
     * The lowest real height a layout may write. A frame at vanilla's depths ends at its
     * {@code frameMinY} (even where the local floor lies at vanilla's Y 64, so the frame is not
     * shifted), and processors extend legs down to it over a void: placed down there too, or the
     * legs stop in mid-air at the reach of the pieces. A surface frame reaches the world's bottom.
     */
    static int lowestWrite(int reachMinY, int frameMinY, int shift) {
        return frameMinY > CubeWorld.MIN_Y ? Math.min(reachMinY, frameMinY + shift) : reachMinY;
    }

    /** Whether a layout writing from {@code low} up to {@code top} (real heights) can write in cubes at {@code cy}. */
    static boolean placesInto(int low, int top, int cy) {
        return top >= cy << 4 && low <= (cy << 4) + 15;
    }

    /**
     * Whether the seabed under a monument lies about as deep as vanilla's deep oceans, so it stands
     * on its legs. Earth's open oceans are kilometres deep, so monuments keep to the shelves.
     */
    private boolean monumentFloor(BoundingBox box) {
        int surface = host.seaLevel() - 1;
        for (int x : new int[]{box.minX(), box.getCenter().getX(), box.maxX()})
            for (int z : new int[]{box.minZ(), box.getCenter().getZ(), box.maxZ()}) {
                int depth = surface - host.ground(x, z);
                if (depth < MONUMENT_DEPTH_MIN || depth > MONUMENT_DEPTH_MAX) return false;
            }
        return true;
    }

    private static final int MONUMENT_DEPTH_MIN = 25, MONUMENT_DEPTH_MAX = 75;

    private static boolean underground(Structure structure) {
        GenerationStep.Decoration step = structure.step();
        return step == GenerationStep.Decoration.UNDERGROUND_STRUCTURES
                || step == GenerationStep.Decoration.STRONGHOLDS
                || step == GenerationStep.Decoration.UNDERGROUND_DECORATION;
    }

    private static boolean ofTheSea(Structure structure) {
        return structure instanceof OceanMonumentStructure
                || structure instanceof OceanRuinStructure
                || structure instanceof ShipwreckStructure
                || structure instanceof BuriedTreasureStructure;
    }

    /** One that vanilla lays on the beach, where the rest of its kind lie in the sea. */
    private static boolean beached(Structure structure) { return structure instanceof ShipwreckStructure wreck && wreck.isBeached; }

    /** One that vanilla sets on the sea's floor, or a beach, only as its blocks are placed, however deep the water is. */
    static boolean lies(Structure structure) { return structure instanceof ShipwreckStructure || structure instanceof OceanRuinStructure; }

    /** Whether any part of a wreck or ruin reaches over the water it lies in, or takes the place of its topmost block, once vanilla has set it on the floor. */
    private boolean standsOut(StructureStart made) {
        for (StructurePiece piece : made.getPieces()) {
            BoundingBox box = piece.getBoundingBox();
            BlockPos middle = box.getCenter();
            if (highest(made.getStructure(), piece) + box.getYSpan() > host.water(middle.getX(), middle.getZ())) return true;
        }
        return false;
    }

    /**
     * The highest that vanilla sets any part of a piece at. It sets a ruin down anew in every chunk it reaches into, and from the second on
     * the ruin's own blocks are under it, so it hangs over nothing and that part is not lowered.
     */
    private int highest(Structure structure, StructurePiece piece) {
        int settled = settled(structure, piece);
        BoundingBox box = piece.getBoundingBox();
        if (!(structure instanceof OceanRuinStructure && piece instanceof TemplateStructurePiece part)
                || box.minX() >> 4 == box.maxX() >> 4 && box.minZ() >> 4 == box.maxZ() >> 4) return settled;
        return Math.max(settled, host.ground(part.templatePosition().getX(), part.templatePosition().getZ()) + 1);
    }

    /**
     * The height vanilla sets the lowest blocks of a piece of a wreck or ruin at as it places them, over the same blocks as there. A wreck
     * goes on the mean of the floor ({@code ShipwreckPieces}), along its template as it was before it was turned; a ruin on the floor under
     * its first corner, or on the lowest where much of it would hang over that ({@code OceanRuinPieces}).
     */
    private int settled(Structure structure, StructurePiece piece) {
        if (!(piece instanceof TemplateStructurePiece part)) {
            BoundingBox box = piece.getBoundingBox();
            return mean(box.minX(), box.minZ(), box.getXSpan(), box.getZSpan());
        }
        Vec3i size = part.template().getSize();
        BlockPos at = part.templatePosition();
        if (structure instanceof ShipwreckStructure) {
            // One so large is not moved at all.
            return size.getX() > 32 || size.getY() > 32 ? at.getY() : mean(at.getX(), at.getZ(), size.getX(), size.getZ());
        }
        int height = host.ground(at.getX(), at.getZ()) + 1, lowest = 512, hanging = 0;
        BlockPos corner = StructureTemplate.transform(new BlockPos(size.getX() - 1, 0, size.getZ() - 1), Mirror.NONE, part.placeSettings().getRotation(), BlockPos.ZERO);
        for (BlockPos column : BlockPos.betweenClosed(BlockPos.ZERO, corner)) {
            int floor = Math.min(height - 1, host.ground(at.getX() + column.getX(), at.getZ() + column.getZ()));
            lowest = Math.min(lowest, floor);
            if (floor < height - 3) hanging++;
        }
        return height - 1 - lowest > 2 && hanging > Math.abs(corner.getX()) - 2 ? lowest + 1 : height;
    }

    private int mean(int x, int z, int wide, int deep) {
        if (wide * deep == 0) return host.ground(x, z) + 1;
        int sum = 0;
        for (int dz = 0; dz < deep; dz++) for (int dx = 0; dx < wide; dx++) sum += host.ground(x + dx, z + dz) + 1;
        return sum / (wide * deep);
    }

    /** Whether a piece of a wreck or ruin lies in water no deeper than a harbour's. */
    private boolean inHarbour(StructurePiece piece) {
        BlockPos middle = piece.getBoundingBox().getCenter();
        return host.water(middle.getX(), middle.getZ()) - (long) host.ground(middle.getX(), middle.getZ()) <= HARBOUR;
    }

    /** Water deeper than this, in blocks, has nobody's quays or bridges near what lies under it. */
    private static final int HARBOUR = 30;

    /**
     * Whether a structure of a set can be seen from the surface at all, wherever it is. What vanilla lays at fixed depths
     * never counts, nor do monuments, and a chest under a beach least of all: a map that leads to one is drawn once.
     */
    private static boolean canShow(Kind kind, Structure structure) { return !kind.deep && (!ofTheSea(structure) || lies(structure)); }

    /**
     * Whether a structure stands on the surface, by what it is and where it ended up, so another mod's counts too. One
     * there needs gentle enough ground ({@link #piecesFit}): on cliffs and steep mountain walls buildings would jut out
     * of rock or carve deep trenches. Underground and underwater structures are left alone.
     */
    private boolean onSurface(Kind kind, StructureStart made, int shift) {
        if (kind.deep) return false;
        Structure structure = made.getStructure();
        if (underground(structure) || ofTheSea(structure)) return false;
        BoundingBox full = made.getBoundingBox().moved(0, shift, 0);
        int cx = full.getCenter().getX(), cz = full.getCenter().getZ();
        int centerGround = host.ground(cx, cz);
        if (host.water(cx, cz) > centerGround + 2 && host.biome(cx, centerGround, cz).is(BiomeTags.IS_OCEAN)) return false;
        return !((kind.relative || structure.terrainAdaptation() == TerrainAdjustment.BURY
                || structure.terrainAdaptation() == TerrainAdjustment.ENCAPSULATE)
                && full.maxY() < centerGround - 2);
    }

    /**
     * Whether a structure can be seen from the surface: one that stands there, or one laid under it whose top comes
     * through, as trail ruins can. Those at vanilla's fixed depths never count, whatever a cliff lays bare. A wreck on the
     * beach, and wrecks and ruins in water as shallow as a harbour's, count here alone: {@link #onSurface} also decides about
     * steep ground, which would move wrecks in saved worlds.
     */
    private boolean shows(Kind kind, StructureStart made, int shift) {
        if (!canShow(kind, made.getStructure())) return false;
        if (onSurface(kind, made, shift) || beached(made.getStructure())) return true;
        if (lies(made.getStructure())) return made.getPieces().stream().anyMatch(this::inHarbour);
        if (!underground(made.getStructure())) return false;
        for (StructurePiece piece : made.getPieces()) {
            BoundingBox box = piece.getBoundingBox();
            if (box.maxY() + shift > host.ground(box.getCenter().getX(), box.getCenter().getZ())) return true;
        }
        return false;
    }

    /**
     * The ground each piece of a start takes, with what {@link #adapt} levels round the ones that stand on it. Of a cluster of ruins in the
     * sea only those in water as shallow as a harbour's: deep water covers the others.
     */
    private List<BoundingBox> ground(StructureStart made, int shift) {
        boolean cluster = lies(made.getStructure()) && !beached(made.getStructure());
        TerrainAdjustment how = made.getStructure().terrainAdaptation();
        boolean levels = how == TerrainAdjustment.BEARD_THIN || how == TerrainAdjustment.BEARD_BOX;
        List<BoundingBox> ground = new ArrayList<>(made.getPieces().size());
        for (StructurePiece piece : made.getPieces()) {
            if (cluster && !inHarbour(piece)) continue;
            boolean rigid = !(piece instanceof PoolElementStructurePiece pool)
                    || pool.getElement().getProjection() == StructureTemplatePool.Projection.RIGID;
            BoundingBox box = piece.getBoundingBox().moved(0, shift, 0);
            ground.add(levels && rigid ? box.inflatedBy(ADAPT, 0, ADAPT) : box);
        }
        return List.copyOf(ground);
    }

    /** Whether every piece of a surface structure fits the ground under its footprint. */
    static boolean piecesFit(List<StructurePiece> pieces, IntBinaryOperator ground) {
        for (StructurePiece piece : pieces) {
            boolean rigid = !(piece instanceof PoolElementStructurePiece pool)
                    || pool.getElement().getProjection() == StructureTemplatePool.Projection.RIGID;
            if (!footprintFits(piece.getBoundingBox(), rigid, ground)) return false;
        }
        return true;
    }

    /**
     * Whether the ground across a horizontal footprint is gentle enough for a surface piece:
     * bounded relief across rigid buildings, and bounded full-span and half-span slope across a 3x3 sample grid.
     */
    static boolean footprintFits(BoundingBox box, boolean rigid, IntBinaryOperator ground) {
        int x0 = box.minX(), x2 = box.maxX(), z0 = box.minZ(), z2 = box.maxZ();
        if (x2 - x0 < MIN_SLOPE_SPAN) {
            int mid = (x0 + x2) >> 1;
            x0 = mid - (MIN_SLOPE_SPAN >> 1);
            x2 = x0 + MIN_SLOPE_SPAN;
        }
        if (z2 - z0 < MIN_SLOPE_SPAN) {
            int mid = (z0 + z2) >> 1;
            z0 = mid - (MIN_SLOPE_SPAN >> 1);
            z2 = z0 + MIN_SLOPE_SPAN;
        }
        int x1 = (x0 + x2) >> 1, z1 = (z0 + z2) >> 1;
        int[] xs = {x0, x1, x2}, zs = {z0, z1, z2};
        int[][] g = new int[3][3];
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int ix = 0; ix < 3; ix++) for (int iz = 0; iz < 3; iz++) {
            int h = ground.applyAsInt(xs[ix], zs[iz]);
            g[ix][iz] = h;
            low = Math.min(low, h);
            high = Math.max(high, h);
        }
        int relief = high - low;
        if (rigid && relief > MAX_PIECE_RELIEF) return false;
        double spanX = x2 - x0, spanZ = z2 - z0;
        double maxGx = 0, maxGz = 0;
        for (int i = 0; i < 3; i++) {
            maxGx = Math.max(maxGx, Math.abs(g[2][i] - g[0][i]) / spanX);
            maxGz = Math.max(maxGz, Math.abs(g[i][2] - g[i][0]) / spanZ);
        }
        if (Math.hypot(maxGx, maxGz) > MAX_SLOPE) return false;
        if (relief > MIN_LOCAL_SLOPE_RELIEF) {
            double dx0 = x1 - x0, dx1 = x2 - x1, dz0 = z1 - z0, dz1 = z2 - z1;
            for (int i = 0; i < 3; i++) {
                if (Math.abs(g[1][i] - g[0][i]) / dx0 > MAX_LOCAL_SLOPE
                        || Math.abs(g[2][i] - g[1][i]) / dx1 > MAX_LOCAL_SLOPE
                        || Math.abs(g[i][1] - g[i][0]) / dz0 > MAX_LOCAL_SLOPE
                        || Math.abs(g[i][2] - g[i][1]) / dz1 > MAX_LOCAL_SLOPE) return false;
            }
        }
        return true;
    }

    private static final Object STARTS = new Object();
    /** Starts that threw, by start key: how many windows they threw in, and when the last began. */
    private record StartFailure(int tries, long at) {}
    private final ConcurrentHashMap<Long, StartFailure> startFailures = new ConcurrentHashMap<>();
    static final int MOST_START_FAILURES = 3;
    private volatile long startRetryNanos = 10_000_000_000L;

    /** For tests: how long a start that threw is left before it is tried again. */
    void startRetryAfter(long nanos) { startRetryNanos = nanos; }

    private StructureStart generate(StructureSet.StructureSelectionEntry entry, Frame frame, ChunkPos chunk) {
        Structure structure = entry.structure().value();
        // Vanilla keeps monuments to its deep ocean biomes, but Earth names its seas by climate and
        // has no deep warm or lukewarm ones; monumentFloor checks the real seabed depth instead.
        Predicate<Holder<Biome>> biomes = structure instanceof OceanMonumentStructure
                ? biome -> biome.is(BiomeTags.IS_OCEAN) : structure.biomes()::contains;
        // Vanilla lays starts out on one thread; some piece builders (strongholds) keep static state
        synchronized (STARTS) {
            // After waiting for the lock, behind other worlds' layouts: a closed world's lays nothing out.
            if (closed) throw new java.util.concurrent.CancellationException("cubic world closed");
            return structure.generate(registries, frame, frame.getBiomeSource(), randomState, level == null ? testTemplates : level.getStructureManager(),
                    seed, chunk, 0, frame.heights, biomes);
        }
    }

    // Layout: a structure's blocks, once -------------------------------------------------------

    private Long2ObjectOpenHashMap<Patch> overlay(Start start) {
        long key = start.key;
        Long2ObjectOpenHashMap<Patch> cached = overlayCache.get(key);
        if (cached != null && (start.frame.shift != 0 || realStarts.get(key) != null)) return cached;
        CompletableFuture<Long2ObjectOpenHashMap<Patch>> existing = buildingOverlays.get(key);
        if (existing != null) return joinUnwrapping(existing);
        CompletableFuture<Long2ObjectOpenHashMap<Patch>> mine = new CompletableFuture<>();
        existing = buildingOverlays.putIfAbsent(key, mine);
        if (existing != null) return joinUnwrapping(existing);
        try {
            Long2ObjectOpenHashMap<Patch> afterLock = overlayCache.get(key);
            if (afterLock != null && (start.frame.shift != 0 || realStarts.get(key) != null)) {
                mine.complete(afterLock);
                return afterLock;
            }
            Long2ObjectOpenHashMap<Patch> built = build(start);
            overlayCache.put(key, built);
            mine.complete(built);
            return built;
        } catch (java.util.concurrent.CancellationException closing) {
            // The world is closing: nothing half laid out is kept.
            Long2ObjectOpenHashMap<Patch> empty = new Long2ObjectOpenHashMap<>();
            mine.complete(empty);
            return empty;
        } catch (MissingTerrainException missing) {
            mine.completeExceptionally(missing);
            throw missing;
        } catch (RuntimeException | LinkageError e) {
            if (isMissingTerrain(e)) {
                mine.completeExceptionally(e);
                throw e;
            }
            LOGGER.warn("Cubic world: structure {} failed to place at chunk {}, {}",
                    registries.registryOrThrow(Registries.STRUCTURE).getKey(start.start.getStructure()), start.chunkX, start.chunkZ, e);
            Long2ObjectOpenHashMap<Patch> empty = new Long2ObjectOpenHashMap<>();
            if (start.frame.shift == 0) realStarts.put(key, start.start);
            overlayCache.put(key, empty);
            mine.complete(empty);
            return empty;
        } catch (Error err) {
            mine.completeExceptionally(err);
            throw err;
        } finally {
            if (!mine.isDone()) {
                mine.completeExceptionally(new IllegalStateException("single-flight terminated without completion"));
            }
            buildingOverlays.remove(key, mine);
        }
    }

    /** For tests: clears the overlay cache to exercise eviction and rebuilds against cached starts. */
    void clearOverlaysForTest() {
        overlayCache.clear();
    }

    /** For tests: clears the realStarts cache to exercise eviction while known/columns remain cached. */
    void clearRealStartsForTest() {
        realStarts.clear();
    }

    /** For tests: supplies a serialization context when no live {@link ServerLevel} is attached. */
    void serializationContextForTest(@Nullable StructurePieceSerializationContext context) {
        this.testSerializationContext = context;
    }

    /**
     * Returns an un-mutated {@link StructureStart} for {@link #build(Start)} so vanilla's stateful
     * {@code placeInChunk} (chests, settled Y, etc.) never corrupts the cached {@code start.start}
     * if this overlay is later evicted and rebuilt. Partial NBT clones are rejected and regenerated;
     * if regeneration also fails, returns {@code null} rather than mutating {@code start.start}.
     */
    @Nullable private StructureStart freshStart(Start start) {
        StructurePieceSerializationContext context = testSerializationContext != null
                ? testSerializationContext
                : (level != null ? StructurePieceSerializationContext.fromLevel(level) : null);
        if (context != null) {
            try {
                ChunkPos chunk = new ChunkPos(start.chunkX, start.chunkZ);
                StructureStart copy = StructureStart.loadStaticStart(context, start.start.createTag(context, chunk), seed);
                if (copy != null && copy.isValid() && copy.getPieces().size() == start.start.getPieces().size()) {
                    return copy;
                }
                LOGGER.debug("Cubic world: NBT clone of {} at {}, {} was incomplete (expected {} pieces, got {}); regenerating fresh start",
                        registries.registryOrThrow(Registries.STRUCTURE).getKey(start.start.getStructure()),
                        start.chunkX, start.chunkZ, start.start.getPieces().size(),
                        copy == null ? 0 : copy.getPieces().size());
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.debug("Cubic world: could not NBT-clone start of {} at {}, {}; regenerating fresh start",
                        registries.registryOrThrow(Registries.STRUCTURE).getKey(start.start.getStructure()),
                        start.chunkX, start.chunkZ, failure);
            }
        }
        Start regenerated = makeStart(kinds.get(start.kind), start.chunkX, start.chunkZ);
        if (regenerated != null && regenerated.start.isValid()) return regenerated.start;
        LOGGER.warn("Cubic world: could not clone or regenerate start of {} at {}, {}; skipping overlay to keep cached start pristine",
                registries.registryOrThrow(Registries.STRUCTURE).getKey(start.start.getStructure()),
                start.chunkX, start.chunkZ);
        return null;
    }

    @Nullable private volatile Registry<Biome> fallbackBiomes;

    private Registry<Biome> biomeRegistry() {
        if (biomeRegistry != null) return biomeRegistry;
        Registry<Biome> cached = fallbackBiomes;
        if (cached != null) return cached;
        net.minecraft.core.MappedRegistry<Biome> reg = new net.minecraft.core.MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
        int[] idx = {0};
        host.possibleBiomes().forEach(h -> {
            var key = h.unwrapKey().orElseGet(() -> net.minecraft.resources.ResourceKey.create(Registries.BIOME,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("test", "biome_" + idx[0]++)));
            if (!reg.containsKey(key)) reg.register(key, h.value(), net.minecraft.core.RegistrationInfo.BUILT_IN);
        });
        reg.freeze();
        fallbackBiomes = reg;
        return reg;
    }

    private Long2ObjectOpenHashMap<Patch> build(Start start) {
        long key = start.key;
        Frame frame = start.frame;
        int[] yBounds = StructureLevel.bounds(start.low, start.reach.maxY(), frame.minY, frame.height, frame.shift);
        if (yBounds == null) {
            if (frame.shift == 0) realStarts.put(key, start.start);
            return new Long2ObjectOpenHashMap<>();
        }
        StructureStart working = freshStart(start);
        if (working == null) {
            if (frame.shift == 0) realStarts.put(key, start.start);
            return new Long2ObjectOpenHashMap<>();
        }
        long rngSeed = ((long) start.kind << 56 | ((long) start.chunkX & 0xFFFFFFFL) << 28 | (long) start.chunkZ & 0xFFFFFFFL) ^ seed;
        StructureLevel world = new StructureLevel(level, biomeRegistry(), new Reader(), frame.shift, yBounds[0], yBounds[1], frame.sea,
                new BlockPos(start.chunkX << 4, (start.reach.minY() + start.reach.maxY()) >> 1, start.chunkZ << 4),
                working.getStructure() instanceof OceanMonumentStructure ? start.start.getBoundingBox().minY() - 64 : CubeWorld.MIN_Y, seed,
                RandomSource.create(rngSeed));
        host.prepare(reads(working.getPieces(), start.frame.shift, working.getStructure().terrainAdaptation(), start.chunkX, start.chunkZ));
        stopIfClosed();
        adapt(world, start, working);
        // Use the un-settled start's bounding box for horizontal chunk iteration so working's cachedBoundingBox
        // is not frozen before placeInChunk settles surface pieces to Earth ground height.
        BoundingBox box = start.start.getBoundingBox();
        int[] seeds = seeding.getOrDefault(working.getStructure(), new int[]{GenerationStep.Decoration.SURFACE_STRUCTURES.ordinal(), 0});
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
        StructureManager structures = level == null ? null : level.structureManager();
        int boxMinY = Math.max(Math.max(yBounds[0], frame.minY + 1), CubeWorld.MIN_Y - frame.shift);
        int boxMaxY = Math.min(yBounds[0] + yBounds[1] - 1, CubeWorld.MAX_Y - frame.shift);
        if (boxMinY <= boxMaxY) {
            for (int cx = Math.max(box.minX() >> 4, start.chunkX - REACH); cx <= Math.min(box.maxX() >> 4, start.chunkX + REACH); cx++)
                for (int cz = Math.max(box.minZ() >> 4, start.chunkZ - REACH); cz <= Math.min(box.maxZ() >> 4, start.chunkZ + REACH); cz++) {
                    long decoration = random.setDecorationSeed(seed, cx << 4, cz << 4);
                    random.setFeatureSeed(decoration, seeds[1], seeds[0]);
                    stopIfClosed();
                    BoundingBox chunkBox = new BoundingBox(cx << 4, boxMinY, cz << 4,
                            (cx << 4) + 15, boxMaxY, (cz << 4) + 15);
                    working.placeInChunk(world, structures, frame, random, chunkBox, new ChunkPos(cx, cz));
                }
        }
        world.postProcessAll();
        if (frame.shift == 0) {
            // Preserve settled piece bounds (e.g. temples, witch huts, igloos, shipwrecks) for real() / structure-at
            // lookups while keeping cached start.start pristine for future overlay rebuilds; record start.start as a
            // settled sentinel if working became invalid so realStarts presence reliably distinguishes settled vs evicted.
            StructureStart settled = working.isValid()
                    ? new StructureStart(
                            working.getStructure(),
                            working.getChunkPos(),
                            working.getReferences(),
                            new PiecesContainer(working.getPieces()))
                    : start.start;
            realStarts.put(key, settled);
        }
        return patches(world);
    }

    /**
     * The cubes a layout reads, as far as its pieces tell: their boxes and the terrain adaptation
     * round them, in the chunks it is laid out in. An ancient city or a big mineshaft reads some
     * hundreds, each a whole base cube (caves, ores, dungeons) to make.
     */
    static LongOpenHashSet reads(List<StructurePiece> pieces, int shift, TerrainAdjustment how, int chunkX, int chunkZ) {
        LongOpenHashSet cubes = new LongOpenHashSet();
        for (StructurePiece piece : pieces) {
            BoundingBox p = piece.getBoundingBox().moved(0, shift, 0);
            // As far as adapt reaches round a piece: beards fill down to ADAPT_FILL under its floor and cut up to
            // ADAPT_HEADROOM over its top, ADAPT sideways; buried ones are wrapped 3 blocks round.
            BoundingBox b = switch (how) {
                case BEARD_THIN, BEARD_BOX -> new BoundingBox(p.minX() - ADAPT, p.minY() - ADAPT_FILL - 1, p.minZ() - ADAPT,
                        p.maxX() + ADAPT, p.maxY() + ADAPT_HEADROOM, p.maxZ() + ADAPT);
                case BURY, ENCAPSULATE -> p.inflatedBy(3);
                default -> p.inflatedBy(1);
            };
            int y0 = Math.max(b.minY(), CubeWorld.MIN_Y) >> 4, y1 = Math.min(b.maxY(), CubeWorld.MAX_Y) >> 4;
            for (int cx = Math.max(b.minX() >> 4, chunkX - REACH); cx <= Math.min(b.maxX() >> 4, chunkX + REACH); cx++)
                for (int cz = Math.max(b.minZ() >> 4, chunkZ - REACH); cz <= Math.min(b.maxZ() >> 4, chunkZ + REACH); cz++)
                    for (int cy = y0; cy <= y1; cy++) cubes.add(SectionPos.asLong(cx, cy, cz));
        }
        return cubes;
    }

    private void stopIfClosed() {
        if (closed || Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException("cubic world closed");
    }

    /**
     * A map kept in two generations: the newer fills to a size and becomes the older, and the older
     * is dropped then. A hit in the older moves to the newer, so what is used stays. Reads take no
     * lock. Writes take this map's lock, held only for a map operation, so a write never lands in a
     * generation a roll has already passed over: a valid start put while another thread rolled was
     * shadowed by the roller's failed result for the same key. A hit's move only tries the lock, and
     * {@link #offer} too, so a reader (the server thread) never waits on a writer.
     */
    static final class Generations<V> {
        /** Both generations, published together, so no reader sees one without the other. */
        private record Pair<V>(ConcurrentHashMap<Long, V> newer, ConcurrentHashMap<Long, V> older) {}
        private final int most;
        private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        private volatile Pair<V> maps = new Pair<>(new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
        /** For tests: run inside a write, with the lock held, once it has read the generations. */
        @Nullable private volatile Runnable writing;

        Generations(int most) { this.most = most; }

        @Nullable V get(long key) {
            Pair<V> now = maps;
            V found = now.newer.get(key);
            if (found != null) return found;
            found = now.older.get(key);
            if (found == null || !lock.tryLock()) return found; // still read in the older while another thread writes
            try { return keep(key, found); }
            finally { lock.unlock(); }
        }

        boolean containsKey(long key) { return get(key) != null; }

        void put(long key, V value) {
            lock.lock();
            try {
                Pair<V> now = maps;
                pause();
                into(now).put(key, value);
            } finally { lock.unlock(); }
        }

        /** The value kept: this one, or one already there in either generation, which wins. */
        V putIfAbsent(long key, V value) {
            lock.lock();
            try { return keep(key, value); }
            finally { lock.unlock(); }
        }

        /** As {@link #putIfAbsent}, but only if the lock is free: a cache fill nobody has to wait for. */
        void offer(long key, V value) {
            if (!lock.tryLock()) return;
            try { keep(key, value); }
            finally { lock.unlock(); }
        }

        /** Clears both generations atomically; for tests. */
        void clear() {
            lock.lock();
            try {
                maps = new Pair<>(new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
            } finally { lock.unlock(); }
        }

        /** Lock held. */
        private V keep(long key, V value) {
            Pair<V> now = maps;
            pause();
            V had = now.newer.get(key);
            if (had != null) return had;
            had = now.older.get(key);
            V kept = had != null ? had : value;
            into(now).put(key, kept);
            return kept;
        }

        /** The generation a write goes into, rolling first where the newer is full. Lock held. */
        private ConcurrentHashMap<Long, V> into(Pair<V> now) {
            if (now.newer.size() < most) return now.newer;
            Pair<V> next = new Pair<>(new ConcurrentHashMap<>(), now.newer);
            maps = next;
            return next.newer;
        }

        private void pause() {
            Runnable hook = writing;
            if (hook != null) hook.run();
        }

        /** For tests. */
        void whileWriting(@Nullable Runnable hook) { writing = hook; }

        /** For tests: whether another thread holds the write lock. */
        boolean writeLocked() { return lock.isLocked(); }
    }

    /** Buckets a laid-out structure (blocks, block entities, entities, and pending ticks) by cube. */
    static Long2ObjectOpenHashMap<Patch> patches(StructureLevel world) {
        Long2ObjectOpenHashMap<ShortArrayList> at = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<List<BlockState>> states = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<List<CompoundTag>> blockEntities = new Long2ObjectOpenHashMap<>(), entities = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<List<CubeCodec.PendingTick<Block>>> blockTicks = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<List<CubeCodec.PendingTick<Fluid>>> fluidTicks = new Long2ObjectOpenHashMap<>();
        LongOpenHashSet allCubes = new LongOpenHashSet();
        for (var entry : world.blocks.long2ObjectEntrySet()) {
            long pos = entry.getLongKey();
            BlockPos real = world.at(pos);
            int x = real.getX(), y = real.getY(), z = real.getZ();
            if (!CubeWorld.inRange(y)) continue;
            long cube = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            allCubes.add(cube);
            at.computeIfAbsent(cube, k -> new ShortArrayList()).add((short) ((y & 15) << 8 | (z & 15) << 4 | x & 15));
            states.computeIfAbsent(cube, k -> new ArrayList<>()).add(entry.getValue());
        }
        for (CompoundTag tag : world.blockEntityTags()) {
            int y = tag.getInt("y");
            if (!CubeWorld.inRange(y)) continue;
            long cube = SectionPos.asLong(tag.getInt("x") >> 4, y >> 4, tag.getInt("z") >> 4);
            allCubes.add(cube);
            blockEntities.computeIfAbsent(cube, k -> new ArrayList<>()).add(tag);
        }
        for (CompoundTag tag : world.entities) {
            ListTag pos = tag.getList("Pos", Tag.TAG_DOUBLE);
            if (pos.size() != 3) continue;
            int x = (int) Math.floor(pos.getDouble(0)), y = (int) Math.floor(pos.getDouble(1)), z = (int) Math.floor(pos.getDouble(2));
            if (!CubeWorld.inRange(y)) continue;
            long cube = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            allCubes.add(cube);
            entities.computeIfAbsent(cube, k -> new ArrayList<>()).add(tag);
        }
        for (CubeCodec.PendingTick<Block> tick : world.capturedBlockTicks()) {
            long cube = SectionPos.asLong(tick.x() >> 4, tick.y() >> 4, tick.z() >> 4);
            allCubes.add(cube);
            blockTicks.computeIfAbsent(cube, k -> new ArrayList<>()).add(tick);
        }
        for (CubeCodec.PendingTick<Fluid> tick : world.capturedFluidTicks()) {
            long cube = SectionPos.asLong(tick.x() >> 4, tick.y() >> 4, tick.z() >> 4);
            allCubes.add(cube);
            fluidTicks.computeIfAbsent(cube, k -> new ArrayList<>()).add(tick);
        }
        Long2ObjectOpenHashMap<Patch> patches = new Long2ObjectOpenHashMap<>(allCubes.size());
        short[] emptyAt = new short[0];
        BlockState[] emptyStates = new BlockState[0];
        for (long cube : allCubes) {
            ShortArrayList a = at.get(cube);
            List<BlockState> s = states.get(cube);
            patches.put(cube, new Patch(
                    a == null ? emptyAt : a.toShortArray(),
                    s == null ? emptyStates : s.toArray(BlockState[]::new),
                    blockEntities.getOrDefault(cube, List.of()),
                    entities.getOrDefault(cube, List.of()),
                    blockTicks.getOrDefault(cube, List.of()),
                    fluidTicks.getOrDefault(cube, List.of())));
        }
        return patches;
    }

    /**
     * Fits the terrain to a structure as vanilla's beardifier does, in a simpler shape: under each
     * rigid piece the ground is built up to its floor and over it the ground is cut away, both
     * sloping off at one block per block out to {@link #ADAPT}; buried structures are wrapped in rock.
     */
    private void adapt(StructureLevel world, Start start, StructureStart working) {
        TerrainAdjustment how = working.getStructure().terrainAdaptation();
        if (how == TerrainAdjustment.NONE) return;
        int shift = start.frame.shift;
        List<BoundingBox> boxes = new ArrayList<>();
        IntArrayList floors = new IntArrayList();
        for (StructurePiece piece : working.getPieces()) {
            int delta = 0;
            if (piece instanceof PoolElementStructurePiece pool) {
                if (pool.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) continue;
                delta = pool.getGroundLevelDelta();
            }
            BoundingBox box = piece.getBoundingBox().moved(0, shift, 0);
            boxes.add(box);
            floors.add(box.minY() + delta);
        }
        if (boxes.isEmpty()) return;
        BoundingBox all = start.reach;
        for (int x = all.minX(); x <= all.maxX(); x++) for (int z = all.minZ(); z <= all.maxZ(); z++) {
            int best = -1, r = ADAPT + 1;
            for (int i = 0; i < boxes.size(); i++) {
                BoundingBox b = boxes.get(i);
                int d = Math.max(0, Math.max(Math.max(b.minX() - x, x - b.maxX()), Math.max(b.minZ() - z, z - b.maxZ())));
                if (d < r) { r = d; best = i; }
            }
            if (best < 0) continue;
            BoundingBox box = boxes.get(best);
            int floor = floors.getInt(best);
            switch (how) {
                case BEARD_THIN, BEARD_BOX -> {
                    int top = floor - 1 - r, bottom = adaptFillBottom(floor);
                    for (int y = top; y >= bottom; y--) {
                        BlockState was = world.realState(x, y, z);
                        if (was.blocksMotion() && !(was.getBlock() instanceof LeavesBlock)) break;
                        world.putReal(x, y, z, host.fill(x, y, z, top - y));
                    }
                    int from = floor + r, ground = host.ground(x, z);
                    int to = adaptCutTop(how, box.maxY(), r, ground, host.water(x, z));
                    for (int y = from; y <= to; y++)
                        if (!world.realState(x, y, z).isAir()) world.putReal(x, y, z, AIR);
                    if (how == TerrainAdjustment.BEARD_THIN && from <= ground && ground <= to && world.realState(x, from - 1, z).blocksMotion())
                        world.putReal(x, from - 1, z, host.fill(x, from - 1, z, 0));
                }
                case BURY, ENCAPSULATE -> {
                    if (r > 3) continue;
                    for (int y = box.minY() - 3 + r; y <= box.maxY() + 3 - r; y++)
                        if (!world.realState(x, y, z).blocksMotion()) world.putReal(x, y, z, host.fill(x, y, z, 64));
                }
                default -> {}
            }
        }
    }

    /** Lowest real Y filled beneath a piece floor by {@link #adapt}, bounding downhill pedestals. */
    static int adaptFillBottom(int floor) {
        return floor - ADAPT_FILL;
    }

    /** Highest real Y cleared to air above a piece by {@link #adapt}, bounding uphill cuts above the piece top. */
    static int adaptCutTop(TerrainAdjustment how, int boxMaxY, int r, int ground, int water) {
        if (how == TerrainAdjustment.BEARD_BOX) return boxMaxY - r;
        return Math.min(Math.max(ground, water) + 4, boxMaxY + ADAPT_HEADROOM);
    }

    /**
     * The base terrain for one layout. Each cube read is held until the layout is done with: one made while data was
     * lacking is kept nowhere else, and would be made again every time the layout came back to it.
     */
    private final class Reader implements StructureLevel.Terrain {
        private final Long2ObjectOpenHashMap<LevelChunkSection> cubes = new Long2ObjectOpenHashMap<>();
        private long lastKey = Long.MIN_VALUE;
        @Nullable private LevelChunkSection last;

        @Override public BlockState block(int x, int y, int z) {
            if (!CubeWorld.inRange(y)) return AIR;
            long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            if (key != lastKey) {
                last = cubes.get(key);
                if (last == null && !cubes.containsKey(key)) cubes.put(key, last = host.cube(x >> 4, y >> 4, z >> 4));
                lastKey = key;
            }
            return last == null ? AIR : last.getBlockState(x & 15, y & 15, z & 15);
        }
        @Override public int ground(int x, int z) { return host.ground(x, z); }
        @Override public int water(int x, int z) { return host.water(x, z); }
        @Override public Holder<Biome> biome(int x, int y, int z) { return host.biome(x, y, z); }
    }

    // Frames: vanilla's view of the world -------------------------------------------------------

    /** Biomes as vanilla sees them in a frame {@code shift} blocks below the real world. */
    private final class FrameBiomes extends BiomeSource {
        private final int shift;
        FrameBiomes(int shift) { this.shift = shift; }
        @Override protected MapCodec<? extends BiomeSource> codec() { throw new UnsupportedOperationException("cubic structure frame"); }
        @Override protected Stream<Holder<Biome>> collectPossibleBiomes() { return host.possibleBiomes(); }
        @Override public Holder<Biome> getNoiseBiome(int qx, int qy, int qz, Climate.Sampler sampler) {
            return host.biome(QuartPos.toBlock(qx), QuartPos.toBlock(qy) + shift, QuartPos.toBlock(qz));
        }
    }

    /**
     * The chunk generator vanilla structure code asks about heights and biomes. Real heights for
     * surface structures; for deep ones, vanilla's -64..320 world with Y 64 at the local floor.
     */
    private final class Frame extends ChunkGenerator {
        final int shift, minY, height, sea;
        final LevelHeightAccessor heights;

        Frame(int shift, boolean deep) {
            super(new FrameBiomes(shift));
            this.shift = shift;
            // A shifted surface frame starts at vanilla's bottom and reaches the top of the real world.
            this.minY = deep || shift != 0 ? -64 : CubeWorld.MIN_Y;
            this.height = deep ? 384 : CubeWorld.MAX_Y - shift - minY + 1;
            this.sea = deep ? 63 : host.seaLevel() - shift;
            this.heights = LevelHeightAccessor.create(minY, height);
        }

        @Override public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor heights, RandomState random) {
            int ground = host.ground(x, z);
            int top = switch (type) {
                case OCEAN_FLOOR, OCEAN_FLOOR_WG -> ground;
                default -> Math.max(ground, host.water(x, z));
            };
            return top + 1 - shift;
        }

        @Override public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor heights, RandomState random) {
            int ground = host.ground(x, z), water = host.water(x, z);
            // Down to the bottom of a shifted frame, so searches down a column find rock, not air; plain stone deep down.
            int lo = shift != 0 ? heights.getMinBuildHeight() : Math.max(heights.getMinBuildHeight(), ground - 128);
            int hi = Math.min(heights.getMaxBuildHeight(), Math.max(ground, water) - shift + 32);
            BlockState[] states = new BlockState[Math.max(0, hi - lo)];
            for (int i = 0; i < states.length; i++) {
                int y = lo + i + shift;
                states[i] = y < ground - 128 ? STONE : y <= ground ? host.fill(x, y, z, ground - y) : y <= water ? WATER : AIR;
            }
            return new NoiseColumn(lo, states);
        }

        @Override public int getSeaLevel() { return sea; }
        @Override public int getMinY() { return minY; }
        @Override public int getGenDepth() { return height; }
        @Override protected MapCodec<? extends ChunkGenerator> codec() { throw new UnsupportedOperationException("cubic structure frame"); }
        @Override public void applyCarvers(WorldGenRegion region, long seed, RandomState random, BiomeManager biomes, StructureManager structures, ChunkAccess chunk, GenerationStep.Carving step) {}
        @Override public void buildSurface(WorldGenRegion region, StructureManager structures, RandomState random, ChunkAccess chunk) {}
        @Override public void spawnOriginalMobs(WorldGenRegion region) {}
        @Override public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk) {
            return CompletableFuture.completedFuture(chunk);
        }
        @Override public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {}
    }
}
