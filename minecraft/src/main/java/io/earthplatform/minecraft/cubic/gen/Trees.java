package io.earthplatform.minecraft.cubic.gen;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.DRY;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import io.earthplatform.geography.globe.MemoryPressure;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.concurrent.CompletableFuture;
import io.earthplatform.minecraft.EarthPlatformMod;
import io.earthplatform.minecraft.cubic.earth.ModdedBiomes;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.IntBinaryOperator;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RandomBooleanFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RootSystemConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.levelgen.feature.treedecorators.BeehiveDecorator;
import net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator;
import net.minecraft.world.level.levelgen.feature.rootplacers.RootPlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Minecraft's own trees, grown by vanilla's tree features: each biome's trees as vanilla picks
 * them (jungle trees, bushes and giant jungle trees in a jungle; oak, fancy oak and birch in a
 * forest; spruce and pine in a taiga), at a density from the land cover. Each tree kind is grown
 * a few dozen times on flat ground into {@link TreeShape}s, which are then placed per column from
 * a hash, so every cube a tree reaches gets the same tree. Giant sequoias grow in the groves the
 * generator marks. Where the generator knows how tall the real forest stands, each tree is the
 * nearest to that height of a few of its kind's shapes, with trunk added under its crown to make
 * up some of what it lacks.
 */
final class Trees {
    /** How far a tree reaches sideways from its origin, and the tallest vanilla tree (a giant jungle tree) above it. */
    static final int REACH = 16, TALLEST = 34;
    /** Shapes kept per vanilla tree feature. */
    private static final int VARIANTS = 24;
    /** Sequoia placement cells: at most one per cell, in a grove. */
    private static final int GIANT_CELL = 28;

    /**
     * Each family's tree features by the vanilla biome feature that grows them; a biome's own
     * trees are used when the cover asks for its family, else the family's home biome's.
     */
    private static final Map<String, Tree> FAMILY = Map.ofEntries(
            Map.entry("trees_birch_and_oak", Tree.OAK), Map.entry("trees_flower_forest", Tree.OAK), Map.entry("trees_plains", Tree.OAK),
            Map.entry("trees_meadow", Tree.OAK), Map.entry("trees_swamp", Tree.OAK), Map.entry("trees_badlands", Tree.OAK),
            Map.entry("trees_windswept_hills", Tree.OAK), Map.entry("trees_windswept_forest", Tree.OAK),
            Map.entry("trees_birch", Tree.BIRCH), Map.entry("birch_tall", Tree.BIRCH),
            Map.entry("trees_taiga", Tree.SPRUCE), Map.entry("trees_old_growth_pine_taiga", Tree.SPRUCE),
            Map.entry("trees_old_growth_spruce_taiga", Tree.SPRUCE), Map.entry("trees_grove", Tree.SPRUCE), Map.entry("trees_snowy", Tree.SPRUCE),
            Map.entry("trees_jungle", Tree.JUNGLE), Map.entry("trees_sparse_jungle", Tree.JUNGLE), Map.entry("bamboo_vegetation", Tree.JUNGLE),
            Map.entry("trees_savanna", Tree.ACACIA), Map.entry("trees_windswept_savanna", Tree.ACACIA),
            Map.entry("dark_forest_vegetation", Tree.DARK_OAK), Map.entry("trees_cherry", Tree.CHERRY), Map.entry("trees_mangrove", Tree.MANGROVE));
    private static final Map<Tree, ResourceKey<Biome>> HOME = new EnumMap<>(Map.of(
            Tree.OAK, Biomes.PLAINS, Tree.BIRCH, Biomes.BIRCH_FOREST, Tree.SPRUCE, Biomes.TAIGA, Tree.JUNGLE, Biomes.JUNGLE,
            Tree.ACACIA, Biomes.SAVANNA, Tree.MANGROVE, Biomes.MANGROVE_SWAMP, Tree.DARK_OAK, Biomes.DARK_FOREST, Tree.CHERRY, Biomes.CHERRY_GROVE));

    /**
     * Tree attempts per 16x16 columns where the cover is all trees of a family, after vanilla's
     * own counts less the attempts vanilla loses to trees already standing there.
     */
    static int full(Tree kind) {
        return switch (kind) {
            case JUNGLE -> 24;
            case DARK_OAK, MANGROVE -> 12;
            case CHERRY -> 8;
            case AZALEA -> 6;
            default -> 9;
        };
    }
    private static final int MOST = 24;

    /** Receives tree blocks together with whether the planted tree is admitted in water. */
    @FunctionalInterface
    interface Sink { void put(int x, int y, int z, BlockState state, byte kind, boolean aquatic); }

    /**
     * Effective tree density after canopy-height suppression: explicit 0 m canopy (treeless ground,
     * distinct from -1 no-data) hard-zeroes scattered/non-woodland covers (density {@code <= 10}, used
     * by moors, shrublands, grasslands and clearings) while attenuating true woodland/forest covers
     * ({@code > 10}) to a quarter (minimum 1), consistently across fine placement, modded additions and
     * coarse LOD crowns.
     */
    static int effectiveTrees(int trees, int canopy) {
        if (trees <= 0) return 0;
        if (canopy != 0) return trees;
        if (trees <= 10) return 0;
        return Math.max(1, trees / 4);
    }

    /**
     * A tree standing at (x, y, z), its origin the block above the ground, turned {@code turn} quarters, snowed on
     * where it is cold, with {@code lift} blocks of trunk added under its crown.
     */
    private record Planted(int x, int y, int z, TreeShape shape, int turn, long seed, boolean snow, int lift, boolean aquatic, @Nullable Soil soil) {
        Planted(int x, int y, int z, TreeShape shape, int turn, long seed, boolean snow, boolean aquatic) {
            this(x, y, z, shape, turn, seed, snow, 0, aquatic);
        }
        Planted(int x, int y, int z, TreeShape shape, int turn, long seed, boolean snow, int lift, boolean aquatic) {
            this(x, y, z, shape, turn, seed, snow, lift, aquatic, null);
        }

        /** Whether a creeping tree lies on a column, by its chunk's {@link Soil}. */
        boolean creepsOver(int gx, int gz) { return soil == null || Math.abs(gx - x) <= MAT_REACH && Math.abs(gz - z) <= MAT_REACH && soil.dry(gx, gz); }

        void place(int x0, int y0, int z0, int x1, int y1, int z1, IntBinaryOperator ground, TreeShape.Sink sink) {
            shape.place(x, y, z, turn, seed, snow, lift, x0, y0, z0, x1, y1, z1, ground, sink);
        }
    }

    /** Blocks a creeping tree reaches each way at most. */
    private static final int MAT_REACH = 3;

    /**
     * Which columns under a chunk's creeping trees are dry with soil on top: rock, scree and the bed of a pond stay bare. Each
     * is asked once, when a mat is first drawn there, as wide voxels never do, and the mats and cubes share its answer.
     * Threads may ask at once: they find the same.
     */
    private final class Soil {
        private static final int SIDE = 16 + 2 * MAT_REACH;
        private final byte[] known = new byte[SIDE * SIDE];
        private final int x0, z0;

        Soil(int cx, int cz) {
            x0 = (cx << 4) - MAT_REACH;
            z0 = (cz << 4) - MAT_REACH;
        }

        boolean dry(int x, int z) {
            int at = (z - z0) * SIDE + x - x0;
            byte answer = known[at];
            if (answer == 0) {
                long gw = gen.groundAndWater(x, z);
                int h = (int) (gw >> 32), water = (int) gw;
                known[at] = answer = (byte) (water <= h && RegionalTrees.matSoil(gen.treeCoverAt(x, z, h, water).top()) ? 1 : 2);
            }
            return answer == 1;
        }
    }

    /** Shapes a tree chooses among for the one nearest the real forest's height. */
    private static final int CHOICES = 4;

    /** A vanilla random selector's trees: the first entry whose chance passes, else the default; null entries grow no tree. */
    private record Pick(float[] chances, ConfiguredFeature<?, ?>[] trees, @Nullable ConfiguredFeature<?, ?> otherwise) {
        @Nullable ConfiguredFeature<?, ?> choose(RandomSource random) {
            for (int i = 0; i < chances.length; i++) if (random.nextFloat() < chances[i]) return trees[i];
            return otherwise;
        }
    }
    private record Own(Tree family, Pick pick) {}
    private record ShapeKey(ConfiguredFeature<?, ?> feature, @Nullable BlockState soil) {}

    private static final Planted[] NONE = new Planted[0];
    private final SurfaceGenerator gen;
    private final IntBinaryOperator ground;
    /**
     * A chunk column's trees and, where they were listed from cover that lacked data, what says whether the list may
     * still be used (see {@link SurfaceGenerator#lackedSince}). One entry, so that no list is ever read without it.
     */
    private record Listed(Planted[] trees, @Nullable java.util.function.BooleanSupplier passing) {
        /** Whether the list may still be used; where it lacks data, this notes that the caller's work does too. */
        boolean usable() { return passing == null || passing.getAsBoolean(); }
    }

    private final RotatingCache<Long, Listed> chunks = new RotatingCache<>(32768);
    private final ConcurrentHashMap<Long, CompletableFuture<Listed>> chunkInflight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Listed> giants = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Integer> ceilings = new ConcurrentHashMap<>(), treeCeilings = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Holder<Biome>, Optional<Own>> owns = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Tree, Pick> homes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ShapeKey, TreeShape[]> shapes = new ConcurrentHashMap<>();

    Trees(SurfaceGenerator gen) {
        this.gen = gen;
        this.ground = gen::surfaceY;
    }

    /**
     * Maximum Y offset above a chunk's highest ground that any block placed by a tree rooted there
     * (including giants, stretched trunks and crown snow) can reach.
     */
    int tallest(int cx, int cz) { return (gen.giants((cx << 4) + 8, (cz << 4) + 8) ? Sequoia.TALLEST : TALLEST) + 2; }

    /**
     * Whether any tree rooted in a neighbouring chunk reaches into chunk {@code (cx, cz)} at or above
     * {@code y0}. Rejects sky cubes above all neighbouring terrain without materialising neighbour tree
     * chunks, skips neighbours whose terrain cannot exceed {@code colMax + tallest(cx, cz)}, and
     * coalesces concurrent ceiling computations.
     */
    boolean hasOverhangingTrees(int cx, int cz, int y0, int colMax) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
        Integer cached = ceilings.get(key);
        if (cached != null) return y0 <= cached;
        int baseTop = colMax + tallest(cx, cz);
        int upperBound = Integer.MIN_VALUE;
        for (int nz = cz - 1; nz <= cz + 1; nz++) for (int nx = cx - 1; nx <= cx + 1; nx++) {
            if (nx == cx && nz == cz) continue;
            upperBound = Math.max(upperBound, gen.maxGround(nx, nz) + tallest(nx, nz));
        }
        if (upperBound <= baseTop || y0 > upperBound) return false;
        if (ceilings.size() > MemoryPressure.scaled(32768)) ceilings.clear();
        long mark = gen.lackMark();
        int top = computeOverhangTop(cx, cz, baseTop);
        if (gen.lackedSince(mark) == null) ceilings.put(key, top);
        return y0 <= top;
    }

    /**
     * Whether any tree (rooted in {@code (cx, cz)} itself or overhanging from a neighbouring chunk)
     * reaches into chunk {@code (cx, cz)} at or above {@code y0}. Above {@code colMax + tallest(cx, cz)},
     * delegates to {@link #hasOverhangingTrees} so sky cubes over flat terrain stay free.
     */
    boolean hasTreesReaching(int cx, int cz, int y0, int colMax) {
        if (y0 > colMax + tallest(cx, cz)) return hasOverhangingTrees(cx, cz, y0, colMax);
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
        Integer cached = treeCeilings.get(key);
        if (cached != null) return y0 <= cached;
        if (treeCeilings.size() > MemoryPressure.scaled(32768)) treeCeilings.clear();
        long mark = gen.lackMark();
        int top = computeTreeTop(cx, cz, colMax);
        // A top worked out from trees that lack data is not kept either.
        if (gen.lackedSince(mark) == null) treeCeilings.put(key, top);
        return y0 <= top;
    }

    private int computeOverhangTop(int cx, int cz, int baseTop) {
        int x0 = cx << 4, z0 = cz << 4, x1 = x0 + 15, z1 = z0 + 15;
        int top = Integer.MIN_VALUE;
        for (int nz = cz - 1; nz <= cz + 1; nz++) for (int nx = cx - 1; nx <= cx + 1; nx++) {
            if (nx == cx && nz == cz) continue;
            if (gen.maxGround(nx, nz) + tallest(nx, nz) <= baseTop) continue;
            for (Planted tree : chunk(nx, nz)) top = Math.max(top, topIn(tree, x0, z0, x1, z1));
            if (gen.giants((nx << 4) + 8, (nz << 4) + 8))
                for (Planted tree : giants(nx, nz)) top = Math.max(top, topIn(tree, x0, z0, x1, z1));
        }
        return top;
    }

    private int computeTreeTop(int cx, int cz, int colMax) {
        int x0 = cx << 4, z0 = cz << 4, x1 = x0 + 15, z1 = z0 + 15;
        int cutoff = colMax + 16;
        int top = Integer.MIN_VALUE;
        for (int nz = cz - 1; nz <= cz + 1; nz++) for (int nx = cx - 1; nx <= cx + 1; nx++) {
            int maxG = (nx == cx && nz == cz) ? colMax : gen.maxGround(nx, nz);
            if (maxG + tallest(nx, nz) <= cutoff) continue;
            for (Planted tree : chunk(nx, nz)) top = Math.max(top, topIn(tree, x0, z0, x1, z1));
            if (gen.giants((nx << 4) + 8, (nz << 4) + 8))
                for (Planted tree : giants(nx, nz)) top = Math.max(top, topIn(tree, x0, z0, x1, z1));
        }
        return top;
    }

    /** Drops cached tree chunks, giant groves and ceilings under memory pressure. */
    void shedCaches() {
        int cap = MemoryPressure.scaled(32768);
        chunks.shed();
        if (giants.size() > cap) giants.clear();
        if (ceilings.size() > cap) ceilings.clear();
        if (treeCeilings.size() > cap) treeCeilings.clear();
    }

    private static int topIn(Planted tree, int x0, int z0, int x1, int z1) {
        TreeShape s = tree.shape;
        int turn = tree.turn;
        if (tree.x + s.maxX(turn) < x0 || tree.x + s.minX(turn) > x1 || tree.z + s.maxZ(turn) < z0 || tree.z + s.minZ(turn) > z1)
            return Integer.MIN_VALUE;
        return tree.y + s.top() + tree.lift;
    }

    /** No-op ground lookup when placing into sinks that discard {@link TreeShape#GROUND} blocks (far trees). */
    private static final int NO_GROUND = -100_000_000;
    private static final IntBinaryOperator SKIP_GROUND = (gx, gz) -> NO_GROUND;

    /**
     * Writes every tree block in the box (x0..x1, y0..y1, z0..z1): ordinary trees first, then
     * sequoias, whose trunks win where the two meet. With {@code giantsOnly}, sequoias only.
     * Skips ground-height probes for {@link TreeShape#GROUND} blocks since far-tree sinks ignore them.
     */
    void place(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, TreeShape.Sink sink) {
        place(x0, y0, z0, x1, y1, z1, giantsOnly, true, sink);
    }

    /** As {@link #place(int, int, int, int, int, int, boolean, TreeShape.Sink)}; without {@code mats} no dwarf pine, which wide voxels show as ground. */
    void place(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean mats, TreeShape.Sink sink) {
        place(x0, y0, z0, x1, y1, z1, giantsOnly, false, mats, SKIP_GROUND, (x, y, z, state, kind, aquatic) -> sink.put(x, y, z, state, kind));
    }

    /**
     * As {@link #place(int, int, int, int, int, int, boolean, TreeShape.Sink)}; with {@code clear},
     * trees rooted where a structure clears the ground around its buildings are left out whole,
     * rather than cut to stumps as the ground is cleared.
     */
    void place(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean clear, Sink sink) {
        place(x0, y0, z0, x1, y1, z1, giantsOnly, clear, true, ground, sink);
    }

    private void place(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean clear, boolean mats,
                       IntBinaryOperator groundLookup, Sink sink) {
        int cx0 = Math.floorDiv(x0 - REACH, 16), cx1 = Math.floorDiv(x1 + REACH, 16);
        int cz0 = Math.floorDiv(z0 - REACH, 16), cz1 = Math.floorDiv(z1 + REACH, 16);
        TreeShape.Sink drySink = (x, y, z, state, kind) -> sink.put(x, y, z, state, kind, false);
        TreeShape.Sink wetSink = (x, y, z, state, kind) -> sink.put(x, y, z, state, kind, true);
        if (!giantsOnly) for (int cz = cz0; cz <= cz1; cz++) for (int cx = cx0; cx <= cx1; cx++) {
            Planted[] here;
            try { here = chunk(cx, cz); }
            catch (RuntimeException failure) {
                if (!gen.farWithout(failure)) throw failure;
                continue;
            }
            for (Planted tree : here) {
                if (clear && gen.cleared(tree.x, tree.z) || !mats && RegionalTrees.mat(tree.shape)) continue;
                // A creeping tree needs the ground at every distance.
                tree.place(x0, y0, z0, x1, y1, z1, tree.shape.creeping() ? (gx, gz) -> tree.creepsOver(gx, gz) ? ground.applyAsInt(gx, gz) : NO_GROUND : groundLookup, tree.aquatic ? wetSink : drySink);
            }
        }
        for (int cz = cz0; cz <= cz1; cz++) for (int cx = cx0; cx <= cx1; cx++) {
            if (!gen.giants((cx << 4) + 8, (cz << 4) + 8)) continue;
            Planted[] here;
            try { here = giants(cx, cz); }
            catch (RuntimeException failure) {
                if (!gen.farWithout(failure)) throw failure;
                continue;
            }
            for (Planted tree : here) tree.place(x0, y0, z0, x1, y1, z1, groundLookup, tree.aquatic ? wetSink : drySink);
        }
    }

    // Where trees stand ----------------------------------------------------------------------------

    /** Keeps a chunk column's list, unless it lacks data and one that lacks nothing is there already; the one kept. */
    private Listed keep(long key, Listed made) {
        synchronized (chunks) {
            Listed kept = chunks.get(key);
            if (made.passing() != null && kept != null && kept.passing() == null) return kept;
            chunks.put(key, made);
            return made;
        }
    }

    /** The ordinary trees whose origins are in a chunk column. */
    private Planted[] chunk(int cx, int cz) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
        Listed cached = chunks.get(key);
        if (cached != null && cached.usable()) return cached.trees();
        for (int flight = 0; flight < SurfaceGenerator.FLIGHTS; flight++) {
            boolean[] mine = {false};
            Listed shared = RotatingCache.singleFlight(chunkInflight, key, () -> {
                mine[0] = true;
                return list(cx, cz, key);
            }, () -> gen.joining(cx, cz));
            // Another thread may have made it; see SurfaceGenerator.column.
            if (mine[0] || shared.usable()) return shared.trees();
        }
        return list(cx, cz, key).trees();
    }

    private Listed list(int cx, int cz, long key) {
        Listed again = chunks.get(key);
        if (again != null && again.usable()) return again;
        long mark = gen.lackMark();
        List<Planted> trees = new ArrayList<>();
        boolean colCached = gen.hasColumnCached(cx, cz);
        for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            int x = (cx << 4) + dx, z = (cz << 4) + dz;
            long r = gen.mix(x, 0x54524545L, z);
            // Chances in 65536ths: cover percent x attempts per chunk x 256 / 100, so most columns stop here.
            int roll = (int) (r & 0xFFFF);
            boolean point = gen.certainColumn(x, z);
            if (!point && roll >= 150 * MOST * 256 / 100) continue;
            long gw = gen.groundAndWater(x, z);
            int h = (int) (gw >> 32), water = (int) gw;
            if (!colCached) {
                int maxRoll = gen.maxTreeRoll(x, z, h, water);
                if (!point && maxRoll >= 0 && roll >= maxRoll) continue;
            }
            Surface surface = gen.treeCoverAt(x, z, h, water);
            if (surface.trees() <= 0) continue;
            Tree kind = surface.tree((int) Math.floorMod(r >>> 16, 10));
            if (!point || !gen.certainTree(surface)) {
                // Cheap pre-filter before gen.canopy(x, z): effectiveTrees never exceeds surface.trees().
                if (roll >= surface.trees() * full(kind) * 256 / 100) continue;
                int effective = effectiveTrees(surface.trees(), gen.canopy(x, z));
                if (effective <= 0 || roll >= effective * full(kind) * 256 / 100) continue;
            }
            boolean named = gen.onlyNamedTrees(x, z);
            if (!named && ModdedBiomes.isModdedBiome(surface.biome())) {
                Planted nativeTree = nativeTree(surface, x, h, z, water, r);
                if (nativeTree != null) { trees.add(nativeTree); continue; }
                if (nativeTrees(surface.biome()).trees.length > 0) continue;
            }
            RegionalTrees.Species regional = gen.customTrees() ? gen.regionalTree(x, z, h, surface, kind, r) : null;
            if (!fits(surface, kind, regional, x, h, z, water)) continue;
            boolean aquatic = deepest(surface, kind, regional) > 0;
            if (regional != null) {
                TreeShape[] grown = gen.regionalLeavesByKind() ? RegionalTrees.shapes(regional, kind) : RegionalTrees.shapes(regional);
                if (grown.length > 0) trees.add(sized(x, h + 1, z, grown, r, snowy(surface), false, aquatic));
                continue;
            }
            Pick pick = pick(surface.biome(), kind);
            if (named) pick = named(pick, kind);
            ConfiguredFeature<?, ?> feature = pick.choose(RandomSource.create(r));
            if (feature == null) continue;
            TreeShape[] grown = shapes(feature);
            if (grown.length == 0) continue;
            trees.add(sized(x, h + 1, z, grown, r, snowy(surface), true, aquatic));
        }
        if (mostAdded() > 0) for (int dz = 0; dz < 16; dz++) for (int dx = 0; dx < 16; dx++) {
            Planted tree = added((cx << 4) + dx, (cz << 4) + dz);
            if (tree != null) trees.add(tree);
        }
        Soil soil = null;
        for (int i = 0; i < trees.size(); i++) {
            Planted t = trees.get(i);
            if (!t.shape.creeping()) continue;
            if (soil == null) soil = new Soil(cx, cz);
            trees.set(i, new Planted(t.x, t.y, t.z, t.shape, t.turn, t.seed, t.snow, t.lift, t.aquatic, soil));
        }
        Planted[] made = trees.isEmpty() ? NONE : trees.toArray(Planted[]::new);
        return keep(key, new Listed(made, gen.lackedSince(mark)));
    }

    /**
     * One of a kind's shapes for a tree at (x, z). Where the generator does not know the forest's height, any of
     * them, by the hash. Where it does, the tree aims for three quarters to the whole of that height (the map
     * gives the canopy's top, and a stand's trees are not all its tallest): it takes the nearest of
     * {@value #CHOICES} shapes the hash draws, and a shorter one gains up to three fifths of its own height in trunk,
     * never past the tallest vanilla tree. So taiga stays low, a temperate wood's oaks and spruces stand as tall as
     * vanilla's shapes allow, and rainforest giants reach the 30 m and more the Amazon's do.
     */
    private Planted sized(int x, int y, int z, TreeShape[] grown, long r, boolean snow, boolean stretch, boolean aquatic) {
        int first = (int) Math.floorMod(r >>> 24, grown.length), turn = (int) (r >>> 34 & 3);
        int canopy = gen.canopy(x, z);
        if (canopy < 0) return new Planted(x, y, z, grown[first], turn, r, snow, aquatic);
        long more = gen.mix(x, 0x54414C4CL, z);
        int want = wanted(canopy, more);
        TreeShape best = nearest(grown, first, more, want);
        return new Planted(x, y, z, best, turn, r, snow, lift(best, want, stretch), aquatic);
    }

    private static int wanted(int canopy, long more) {
        return (int) Math.round(canopy * (0.75 + 0.25 * ((more & 0xFFFF) / 65536.0)));
    }

    /** The nearest to {@code want} blocks tall of the {@value #CHOICES} shapes the hash draws. */
    private static TreeShape nearest(TreeShape[] grown, int first, long more, int want) {
        TreeShape best = grown[first];
        for (int k = 1; k < CHOICES; k++) {
            TreeShape other = grown[(int) Math.floorMod(more >>> 16 * k, grown.length)];
            if (Math.abs(other.height() - want) < Math.abs(best.height() - want)) best = other;
        }
        return best;
    }

    /** The blocks of trunk a shorter tree gains toward {@code want}. */
    private static int lift(TreeShape best, int want, boolean stretch) {
        int lift = stretch && best.stretches() ? Math.max(0, Math.min(want, TALLEST - 1) - best.height()) : 0;
        return Math.min(lift, Math.max(2, best.height() * 3 / 5));
    }

    /** How high the tree {@link #sized} would make for a forest of {@code canopy} blocks stands; see SurfaceGenerator#plantedHeight. */
    int height(Surface surface, Tree kind, int x, int ground, int z, long r, int canopy) {
        TreeShape[] grown = null;
        boolean stretch = true;
        boolean named = gen.onlyNamedTrees(x, z);
        if (!named && ModdedBiomes.isModdedBiome(surface.biome())) {
            Additions here = nativeTrees(surface.biome());
            if (here.trees.length > 0) {
                if (here.perChunk <= 0) return -1;
                Added chosen = chosen(here, r);
                grown = shapes(chosen.feature, chosen.soil);
            }
        }
        if (grown == null) {
            RegionalTrees.Species regional = gen.customTrees() ? gen.regionalTree(x, z, ground, surface, kind, r) : null;
            if (regional != null) {
                grown = gen.regionalLeavesByKind() ? RegionalTrees.shapes(regional, kind) : RegionalTrees.shapes(regional);
                stretch = false;
            } else {
                Pick pick = pick(surface.biome(), kind);
                if (named) pick = named(pick, kind);
                ConfiguredFeature<?, ?> feature = pick.choose(RandomSource.create(r));
                if (feature == null) return -1;
                grown = shapes(feature);
            }
        }
        if (grown.length == 0) return -1;
        int first = (int) Math.floorMod(r >>> 24, grown.length);
        if (canopy < 0) return grown[first].height();
        long more = gen.mix(x, 0x54414C4CL, z);
        int want = wanted(canopy, more);
        TreeShape best = nearest(grown, first, more, want);
        return best.height() + lift(best, want, stretch);
    }

    /** Deepest water a tree family or wetland biome can root in (0 for dry-land trees). */
    private static int deepest(Surface surface, Tree kind, @Nullable RegionalTrees.Species regional) {
        if (regional == RegionalTrees.Species.PALM) return 0;
        return kind == Tree.MANGROVE ? 5 : ModdedBiomes.isWetland(surface.biome()) ? 2 : 0;
    }

    /** Whether snow falls where a tree stands, as on the ground around it. */
    static boolean snowy(Surface surface) { return surface.biome().value().getBaseTemperature() < 0.15f; }

    /**
     * Whether a tree of this kind can stand on a column: on soil, out of water (and off tiny
     * water-surrounded specks) except for mangroves (up to 5 deep) and swamp oaks (up to 2).
     */
    boolean fits(Surface surface, Tree kind, @Nullable RegionalTrees.Species regional, int x, int h, int z, int water) {
        boolean dry = water == DRY || water < h;
        if (regional == RegionalTrees.Species.PALM) {
            return dry && (surface.top().is(BlockTags.DIRT) || surface.top().is(BlockTags.SAND) || ModdedBiomes.isSand(surface.top()))
                    && dryFooting(x, z, false);
        }
        if (!(surface.top().is(BlockTags.DIRT) || surface.top().is(Blocks.PACKED_MUD))) return false;
        int deepest = deepest(surface, kind, regional);
        if (deepest == 0) {
            boolean wide = kind == Tree.DARK_OAK || kind == Tree.SEQUOIA
                    || regional == RegionalTrees.Species.RAINFOREST_CANOPY
                    || regional == RegionalTrees.Species.BAOBAB;
            return dry && dryFooting(x, z, wide);
        }
        int depth = water == DRY ? 0 : water - h;
        return depth <= deepest;
    }

    /** Whether a non-aquatic tree has solid dry surroundings rather than sitting on an isolated speck in water. */
    private boolean dryFooting(int x, int z, boolean wide) {
        int wet1 = 0;
        for (int i = 0; i < 4; i++) {
            int nx = x + SIDE_X[i], nz = z + SIDE_Z[i];
            long gw = gen.groundAndWater(nx, nz);
            int nw = (int) gw;
            if (nw != DRY && nw >= (int) (gw >> 32)) wet1++;
        }
        if (wet1 >= (wide ? 1 : 2)) return false;
        int wet2 = 0;
        for (int i = 0; i < 4; i++) {
            int nx = x + SIDE_X[i] * 2, nz = z + SIDE_Z[i] * 2;
            long gw = gen.groundAndWater(nx, nz);
            int nw = (int) gw;
            if (nw != DRY && nw >= (int) (gw >> 32)) wet2++;
        }
        return wet2 < 3;
    }

    /**
     * The sequoias whose origins are in a chunk column: in a grove, one in about a third of the
     * 28-block cells (one per 2,000 or so square metres, as in the denser real groves), rooted at
     * the lowest ground under its trunk.
     */
    private Planted[] giants(int cx, int cz) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) cx << 32 | cz & 0xFFFFFFFFL);
        Listed cached = giants.get(key);
        if (cached != null && cached.usable()) return cached.trees();
        long mark = gen.lackMark();
        List<Planted> trees = new ArrayList<>();
        int x0 = cx << 4, z0 = cz << 4;
        for (int gz = Math.floorDiv(z0, GIANT_CELL); gz <= Math.floorDiv(z0 + 15, GIANT_CELL); gz++)
            for (int gx = Math.floorDiv(x0, GIANT_CELL); gx <= Math.floorDiv(x0 + 15, GIANT_CELL); gx++) {
                long r = gen.mix(gx, 0x53455155L, gz);
                int x = gx * GIANT_CELL + 4 + (int) Math.floorMod(r, GIANT_CELL - 8);
                int z = gz * GIANT_CELL + 4 + (int) Math.floorMod(r >>> 12, GIANT_CELL - 8);
                if (x >> 4 != cx || z >> 4 != cz || Math.floorMod(r >>> 24, 100) >= 35) continue;
                long gw = gen.groundAndWater(x, z);
                int h = (int) (gw >> 32), water = (int) gw;
                if (water != DRY) continue;
                Surface surface = gen.treeCoverAt(x, z, h, water);
                if (surface.broadleaf() != Tree.SEQUOIA || surface.trees() <= 0 || !surface.top().is(BlockTags.DIRT)) continue;
                int foot = h;
                for (int i = 0; i < 8; i++) {
                    double angle = i * Math.PI / 4;
                    foot = Math.min(foot, gen.surfaceY(x + (int) Math.round(4 * Math.cos(angle)), z + (int) Math.round(4 * Math.sin(angle))));
                }
                if (h - foot > 6) continue;
                int form = gen.giantForm(x, z);
                BlockState[] palette = gen.giantBlocks(form < 0 ? Giants.SEQUOIA : form);
                boolean coarse = gen.coarseDirt();
                TreeShape[] grown = form < 0
                        ? (palette == null ? Sequoia.shapes(coarse) : Sequoia.shapes(palette[0], palette[2], coarse))
                        : (palette == null ? Giants.shapes(form, coarse) : Giants.shapes(form, palette[0], palette[1], palette[2], coarse));
                trees.add(new Planted(x, foot + 1, z, grown[(int) Math.floorMod(r >>> 32, grown.length)], (int) (r >>> 50 & 3), r, snowy(surface), false));
            }
        Planted[] made = trees.isEmpty() ? NONE : trees.toArray(Planted[]::new);
        if (giants.size() > 32768) giants.clear();
        return giants.merge(key, new Listed(made, gen.lackedSince(mark)),
                (kept, next) -> next.passing() != null && kept.passing() == null ? kept : next).trees();
    }

    // Trees other mods add -----------------------------------------------------------------------

    /**
     * A tree another mod adds to a biome's vegetation (a walnut in the plains, a palm on the beach),
     * with the attempts per chunk, the deepest water and the ground its own placement asks for.
     */
    private record Added(ConfiguredFeature<?, ?> feature, float perChunk, int deepest, @Nullable BlockState survives, BlockState soil, boolean palm) {}
    /** A biome's added trees; {@code scaled} where the biome has vanilla trees, whose density the land cover sets, so theirs follows it too. */
    private record Additions(Added[] trees, float perChunk, boolean scaled) {}
    private record Rooting(BlockState survives, BlockState top) {}
    private static final Additions NO_ADDITIONS = new Additions(new Added[0], 0, false);
    /** Ground added trees are tried on when their saplings name what they grow on, in order. */
    private static final BlockState[] SOILS = {Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.SAND.defaultBlockState(), Blocks.RED_SAND.defaultBlockState(),
            Blocks.MUD.defaultBlockState(), Blocks.PODZOL.defaultBlockState(), Blocks.MOSS_BLOCK.defaultBlockState(), Blocks.MYCELIUM.defaultBlockState(),
            Blocks.SNOW_BLOCK.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(), Blocks.STONE.defaultBlockState()};
    private final ConcurrentHashMap<Holder<Biome>, Additions> additions = new ConcurrentHashMap<>(), natives = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Rooting, Boolean> rootings = new ConcurrentHashMap<>();
    private final Object mostAddedLock = new Object();
    private volatile float mostAdded = -1;

    /** The most added-tree attempts per chunk in any biome, at the densest cover; 0 where no mod adds trees. */
    private float mostAdded() {
        float most = mostAdded;
        if (most >= 0) return most;
        synchronized (mostAddedLock) {
            most = mostAdded;
            if (most >= 0) return most;
            most = 0;
            for (Holder<Biome> biome : gen.biomeIds) {
                Additions here = additions(biome);
                most = Math.max(most, here.perChunk * (here.scaled ? 1.5f : 1));
            }
            if (most > 0) EarthPlatformMod.LOGGER.info("Earth trees: other mods add trees to {} biomes", additions.values().stream().filter(a -> a.trees.length > 0).count());
            most = Math.min(most, 64);
            mostAdded = most;
            return most;
        }
    }

    /** The added tree whose origin is a column, if one stands there. */
    @Nullable private Planted added(int x, int z) {
        long r = gen.mix(x, 0x4D4F4453L, z);
        int roll = (int) (r & 0xFFFF);
        // Chances in 65536ths: attempts per chunk x 256, as for vanilla's trees.
        if (roll >= mostAdded() * 256 || gen.onlyNamedTrees(x, z)) return null;
        long gw = gen.groundAndWater(x, z);
        int h = (int) (gw >> 32), water = (int) gw;
        Surface surface = gen.treeCoverAt(x, z, h, water);
        Additions here = additions(surface.biome());
        if (here.trees.length == 0) return null;
        int canopy = gen.canopy(x, z);
        int effective = effectiveTrees(surface.trees(), canopy);
        if (canopy == 0 && effective <= 0) return null;
        float scale = here.scaled ? Math.min(100, effective) / 100f : (canopy == 0 ? 0.25f : 1), at = 0;
        for (Added tree : here.trees) {
            at += tree.perChunk * scale * 256;
            if (roll >= at) continue;
            if (tree.palm && !gen.palmsGrow(x, z, h)) return null;
            if (tree.deepest <= 0) {
                if (water != DRY && water >= h || !dryFooting(x, z, false)) return null;
            } else if (water != DRY && water - h > tree.deepest) return null;
            if (!roots(tree, surface.top())) return null;
            TreeShape[] grown = shapes(tree.feature, tree.soil);
            if (grown.length == 0) return null;
            return new Planted(x, h + 1, z, grown[(int) Math.floorMod(r >>> 24, grown.length)], (int) (r >>> 34 & 3), r, snowy(surface), tree.deepest > 0);
        }
        return null;
    }

    /** Whether an added tree takes root in a column's top: where its sapling would survive, else on soil as vanilla's trees. */
    private boolean roots(Added tree, BlockState top) {
        if (tree.survives == null) return top.is(BlockTags.DIRT);
        return rootings.computeIfAbsent(new Rooting(tree.survives, top), k -> survives(k.survives(), k.top()));
    }

    private boolean survives(BlockState sapling, BlockState top) {
        try {
            return sapling.canSurvive(new TreeLevel(top, under(top), gen.biomeIds.byIdOrThrow(0), RandomSource.create(0)), BlockPos.ZERO);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static BlockState under(BlockState top) {
        return top.is(BlockTags.DIRT) && !top.is(Blocks.MUD) && !top.is(Blocks.MOSS_BLOCK) ? Blocks.DIRT.defaultBlockState() : top;
    }

    /**
     * The trees other mods add to a biome: its vegetation features from outside vanilla that grow
     * a tree, a huge mushroom or a feature of the mod's own that turns out to grow logs or leaves.
     * Biome modifiers (NeoForge's add_features) and data packs both land in the biome's own list.
     */
    /** Picks and grows a modded biome's own tree feature at (x, h, z), respecting land-cover density, depth and soil. */
    /** The one of a modded biome's trees a roll picks, each by its share. */
    private static Added chosen(Additions here, long r) {
        float pick = RandomSource.create(r).nextFloat() * here.perChunk, at = 0;
        for (Added tree : here.trees) {
            at += tree.perChunk;
            if (pick < at) return tree;
        }
        return here.trees[here.trees.length - 1];
    }

    @Nullable private Planted nativeTree(Surface surface, int x, int h, int z, int water, long r) {
        Additions here = nativeTrees(surface.biome());
        if (here.trees.length == 0 || here.perChunk <= 0) return null;
        Added chosen = chosen(here, r);
        if (chosen.palm && !gen.palmsGrow(x, z, h)) return null;
        int deepest = Math.max(chosen.deepest, ModdedBiomes.isWetland(surface.biome()) ? 2 : 0);
        if (deepest <= 0) {
            if (water != DRY && water >= h || !dryFooting(x, z, false)) return null;
        } else if (water != DRY && water - h > deepest) return null;
        if (!roots(chosen, surface.top())) return null;
        TreeShape[] grown = shapes(chosen.feature, chosen.soil);
        if (grown.length == 0) return null;
        return sized(x, h + 1, z, grown, r, snowy(surface), true, deepest > 0);
    }

    /**
     * Tree features registered in a third-party modded biome's own {@code VEGETAL_DECORATION} list.
     * Kept separate from {@link #additions} so modded biomes grow their own trees at Earth Platform's
     * land-cover density instead of double-planting alongside vanilla trees or planting on open meadows.
     */
    private Additions nativeTrees(Holder<Biome> biome) {
        Additions known = natives.get(biome);
        if (known != null) return known;
        List<Added> found = new ArrayList<>();
        var steps = biome.value().getGenerationSettings().features();
        int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() > step) for (Holder<PlacedFeature> placed : steps.get(step)) {
            ConfiguredFeature<?, ?> feature = placed.value().feature().value();
            if (feature.getFeatures().noneMatch(Trees::treeLike)) continue;
            Added tree = added(placed);
            if (tree != null && tree.perChunk > 0 && shapes(tree.feature, tree.soil).length > 0) found.add(tree);
        }
        float total = 0;
        for (Added tree : found) total += tree.perChunk;
        Additions made = found.isEmpty() ? NO_ADDITIONS : new Additions(found.toArray(Added[]::new), total, true);
        Additions raced = natives.putIfAbsent(biome, made);
        return raced != null ? raced : made;
    }

    private Additions additions(Holder<Biome> biome) {
        if (ModdedBiomes.isModdedBiome(biome)) return NO_ADDITIONS;
        Additions known = additions.get(biome);
        if (known != null) return known;
        List<Added> found = new ArrayList<>();
        var steps = biome.value().getGenerationSettings().features();
        int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() > step) for (Holder<PlacedFeature> placed : steps.get(step)) {
            String namespace = placed.unwrapKey().map(k -> k.location().getNamespace()).orElse("");
            if (namespace.equals("minecraft") || namespace.equals(EarthPlatformMod.MOD_ID)) continue;
            ConfiguredFeature<?, ?> feature = placed.value().feature().value();
            if (feature.getFeatures().noneMatch(Trees::treeLike)) continue;
            Added tree = added(placed);
            if (tree != null && tree.perChunk > 0 && shapes(tree.feature, tree.soil).length > 0) found.add(tree);
        }
        float total = 0;
        for (Added tree : found) total += tree.perChunk;
        Additions made = found.isEmpty() ? NO_ADDITIONS : new Additions(found.toArray(Added[]::new), total, own(biome).isPresent());
        Additions raced = additions.putIfAbsent(biome, made);
        return raced != null ? raced : made;
    }

    /** A tree feature or a mod's own kind of feature, which might be a tree. Huge mushrooms are not trees here. */
    static boolean treeLike(ConfiguredFeature<?, ?> feature) {
        Feature<?> kind = feature.feature();
        if (kind == Feature.TREE || feature.config() instanceof TreeConfiguration) return true;
        ResourceLocation id = BuiltInRegistries.FEATURE.getKey(kind);
        return id != null && !id.getNamespace().equals("minecraft");
    }

    /**
     * Reads an added tree's placement: its count and rarity give the attempts per chunk, its water
     * depth filter the deepest water, its would-survive check the sapling that names its ground.
     */
    /** Whether a feature's id names a palm (palm_trees, coconut_palm, palmetto): a token starting with "palm". */
    static boolean palmId(@Nullable ResourceLocation id) {
        if (id == null) return false;
        for (String token : id.getPath().toLowerCase(java.util.Locale.ROOT).split("[^a-z0-9]+")) if (token.startsWith("palm")) return true;
        return false;
    }

    @Nullable private Added added(Holder<PlacedFeature> holder) {
        PlacedFeature placed = holder.value();
        boolean palm = holder.unwrapKey().map(k -> palmId(k.location())).orElse(false)
                || placed.feature().unwrapKey().map(k -> palmId(k.location())).orElse(false);
        float perChunk = 1;
        int deepest = 0;
        BlockState survives = null;
        RandomSource random = RandomSource.create(0x434F554EL);
        for (PlacementModifier modifier : placed.placement()) {
            try {
                // Inside the try: a mod's encoder can throw, not just return an error (#200).
                JsonElement json = PlacementModifier.CODEC.encodeStart(JsonOps.INSTANCE, modifier).result().orElse(null);
                if (json == null || !json.isJsonObject()) continue;
                JsonObject object = json.getAsJsonObject();
                switch (object.has("type") ? object.get("type").getAsString() : "") {
                    case "minecraft:count", "minecraft:count_on_every_layer" -> perChunk *= mean(object.get("count"), random);
                    case "minecraft:rarity_filter" -> perChunk /= Math.max(1, object.get("chance").getAsInt());
                    case "minecraft:noise_threshold_count" -> perChunk *= (object.get("below_noise").getAsInt() + object.get("above_noise").getAsInt()) / 2f;
                    case "minecraft:surface_water_depth_filter" -> deepest = object.get("max_water_depth").getAsInt();
                    case "minecraft:block_predicate_filter" -> {
                        BlockState sapling = sapling(object.get("predicate"));
                        if (sapling != null) survives = sapling;
                    }
                    default -> {}
                }
            } catch (RuntimeException | LinkageError unreadable) {
                // A placement this reading does not understand counts as one attempt.
            }
        }
        BlockState soil = SOILS[0];
        if (survives != null) {
            soil = null;
            for (BlockState top : SOILS) if (survives(survives, top)) { soil = top; break; }
            if (soil == null) return null;
        }
        return new Added(placed.feature().value(), perChunk, deepest, survives, soil, palm);
    }

    private static float mean(JsonElement count, RandomSource random) {
        IntProvider provider = IntProvider.CODEC.parse(JsonOps.INSTANCE, count).getOrThrow();
        long sum = 0;
        for (int i = 0; i < 256; i++) sum += provider.sample(random);
        return sum / 256f;
    }

    /** The block a would-survive check tests, anywhere in a block predicate. */
    @Nullable private static BlockState sapling(JsonElement predicate) {
        if (predicate == null) return null;
        if (predicate.isJsonArray()) {
            for (JsonElement each : predicate.getAsJsonArray()) {
                BlockState found = sapling(each);
                if (found != null) return found;
            }
            return null;
        }
        if (!predicate.isJsonObject()) return null;
        JsonObject object = predicate.getAsJsonObject();
        if (object.has("type") && object.get("type").getAsString().equals("minecraft:would_survive") && object.has("state"))
            return BlockState.CODEC.parse(JsonOps.INSTANCE, object.get("state")).result().orElse(null);
        for (var entry : object.entrySet()) {
            BlockState found = sapling(entry.getValue());
            if (found != null) return found;
        }
        return null;
    }

    // Which vanilla trees ------------------------------------------------------------------------

    /** The trees for a kind in a biome: the biome's own if they are that family, else the family's. */
    private Pick pick(Holder<Biome> biome, Tree kind) {
        Tree family = kind == Tree.SEQUOIA ? Tree.SPRUCE : kind;
        Own own = own(biome).orElse(null);
        if (own != null && own.family() == family) return own.pick();
        return homes.computeIfAbsent(family, this::home);
    }

    private record Named(Pick pick, Tree kind) {}
    private final ConcurrentHashMap<Named, Pick> named = new ConcurrentHashMap<>();

    /** The same trees less those without the kind's own leaves; as they are where a mod left none that has them. */
    private Pick named(Pick pick, Tree kind) {
        return named.computeIfAbsent(new Named(pick, kind), k -> {
            Block leaves = Vegetation.leaves(kind).getBlock();
            List<ConfiguredFeature<?, ?>> trees = new ArrayList<>();
            List<Float> chances = new ArrayList<>();
            for (int i = 0; i < pick.chances.length; i++) if (hasOnlyLeaves(pick.trees[i], leaves)) {
                trees.add(pick.trees[i]);
                chances.add(pick.chances[i]);
            }
            ConfiguredFeature<?, ?> otherwise = hasOnlyLeaves(pick.otherwise, leaves) ? pick.otherwise : null;
            if (otherwise == null) {
                if (trees.isEmpty()) return pick;
                otherwise = trees.removeLast();
                chances.removeLast();
            }
            float[] odds = new float[chances.size()];
            for (int i = 0; i < odds.length; i++) odds[i] = chances.get(i);
            return new Pick(odds, trees.toArray(ConfiguredFeature<?, ?>[]::new), otherwise);
        });
    }

    private boolean hasOnlyLeaves(@Nullable ConfiguredFeature<?, ?> feature, Block leaves) {
        if (feature == null) return false;
        TreeShape[] grown = shapes(feature);
        for (TreeShape shape : grown) if (!shape.hasOnlyLeaves(leaves)) return false;
        return grown.length > 0;
    }

    /** A biome's own vanilla trees, from its vegetation features. */
    private Optional<Own> own(Holder<Biome> biome) {
        Optional<Own> known = owns.get(biome);
        if (known != null) return known;
        Optional<Own> found = Optional.empty();
        var steps = biome.value().getGenerationSettings().features();
        int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() > step) for (Holder<PlacedFeature> placed : steps.get(step)) {
            Tree family = placed.unwrapKey().map(k -> FAMILY.get(k.location().getPath())).orElse(null);
            if (family != null) { found = Optional.of(new Own(family, pick(placed.value().feature()))); break; }
        }
        owns.putIfAbsent(biome, found);
        return found;
    }

    /** A family's trees as its home biome grows them; azaleas as the lush caves' rooted azalea grows them. */
    private Pick home(Tree family) {
        if (family == Tree.AZALEA) {
            for (Holder<PlacedFeature> placed : vegetation(Biomes.LUSH_CAVES))
                if (placed.value().feature().value().config() instanceof RootSystemConfiguration roots) return pick(roots.treeFeature.value().feature());
        }
        ResourceKey<Biome> home = HOME.getOrDefault(family, Biomes.PLAINS);
        for (Holder<Biome> biome : gen.biomeIds) {
            if (!biome.is(home)) continue;
            Optional<Own> own = own(biome);
            if (own.isPresent() && own.get().family() == family) return own.get().pick();
        }
        // A mod took the home biome's trees away (Ecologics swaps the plains' oaks for walnuts): any biome still growing them.
        for (Holder<Biome> biome : gen.biomeIds) {
            Optional<Own> own = own(biome);
            if (own.isPresent() && own.get().family() == family) return own.get().pick();
        }
        return new Pick(new float[0], new ConfiguredFeature<?, ?>[0], null);
    }

    private Iterable<Holder<PlacedFeature>> vegetation(ResourceKey<Biome> key) {
        int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        for (Holder<Biome> biome : gen.biomeIds) {
            if (!biome.is(key)) continue;
            var steps = biome.value().getGenerationSettings().features();
            if (steps.size() > step) return steps.get(step);
        }
        return List.of();
    }

    private static Pick pick(Holder<ConfiguredFeature<?, ?>> feature) {
        FeatureConfiguration config = feature.value().config();
        if (config instanceof RandomFeatureConfiguration selector) {
            float[] chances = new float[selector.features.size()];
            ConfiguredFeature<?, ?>[] trees = new ConfiguredFeature<?, ?>[chances.length];
            for (int i = 0; i < chances.length; i++) {
                chances[i] = selector.features.get(i).chance;
                trees[i] = tree(selector.features.get(i).feature.value().feature());
            }
            return new Pick(chances, trees, tree(selector.defaultFeature.value().feature()));
        }
        if (config instanceof RandomBooleanFeatureConfiguration either)
            return new Pick(new float[]{0.5f}, new ConfiguredFeature<?, ?>[]{tree(either.featureTrue.value().feature())}, tree(either.featureFalse.value().feature()));
        return new Pick(new float[0], new ConfiguredFeature<?, ?>[0], tree(feature));
    }

    /** The feature if it grows a tree, else null (excluding huge mushrooms in dark forests and grass patches in bamboo jungles). */
    @Nullable static ConfiguredFeature<?, ?> tree(Holder<ConfiguredFeature<?, ?>> feature) {
        return feature.value().feature() == Feature.TREE ? feature.value() : null;
    }

    // Growing shapes -----------------------------------------------------------------------------

    private TreeShape[] shapes(ConfiguredFeature<?, ?> feature) { return shapes(feature, null); }

    /** A feature's shapes, grown the first time: vanilla's on grass (mud for mangroves), another mod's on {@code soil}. */
    TreeShape[] shapes(ConfiguredFeature<?, ?> feature, @Nullable BlockState soil) {
        return shapes.computeIfAbsent(new ShapeKey(feature, soil), k -> growSafely(k.feature(), k.soil()));
    }

    /**
     * Fills a conifer's crown where vanilla leaves its trunk bare: the log ends on top (a 2x2 spruce gets one leaf
     * over four logs) and the rings between a spruce's tiers. From above, and on far terrain most of all, those
     * dot a conifer forest with brown squares; filled, each crown is one green cone.
     */
    private static void cap(Long2ObjectOpenHashMap<BlockState> kept) {
        int lowestLeaf = Integer.MAX_VALUE;
        BlockState needle = null;
        for (var entry : kept.long2ObjectEntrySet()) {
            if (!entry.getValue().is(Blocks.SPRUCE_LEAVES)) continue;
            lowestLeaf = Math.min(lowestLeaf, BlockPos.getY(entry.getLongKey()));
            needle = entry.getValue().setValue(net.minecraft.world.level.block.LeavesBlock.DISTANCE, 1);
        }
        if (needle == null) return;
        Long2ObjectOpenHashMap<BlockState> added = new Long2ObjectOpenHashMap<>();
        for (var entry : kept.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            if (y < lowestLeaf || !entry.getValue().is(BlockTags.LOGS)) continue;
            if (!kept.containsKey(BlockPos.asLong(x, y + 1, z))) added.put(BlockPos.asLong(x, y + 1, z), needle);
            boolean bare = true;
            for (int side = 0; side < 4 && bare; side++) {
                BlockState beside = kept.get(BlockPos.asLong(x + SIDE_X[side], y, z + SIDE_Z[side]));
                bare = beside == null || beside.is(BlockTags.LOGS);
            }
            if (bare) for (int side = 0; side < 4; side++) {
                long at = BlockPos.asLong(x + SIDE_X[side], y, z + SIDE_Z[side]);
                if (!kept.containsKey(at)) added.put(at, needle);
            }
        }
        kept.putAll(added);
    }
    private static final int[] SIDE_X = {1, -1, 0, 0}, SIDE_Z = {0, 0, 1, -1};

    /**
     * {@link #grow}, but a tree another mod built in a way this code did not expect costs that one tree
     * its real shape, never the cube: a failure here used to leave a hole in the world where the cube
     * never generated.
     */
    private TreeShape[] growSafely(ConfiguredFeature<?, ?> feature, @Nullable BlockState soil) {
        try {
            return grow(feature, soil);
        } catch (RuntimeException failure) {
            EarthPlatformMod.LOGGER.warn("Could not grow tree feature {}, using a simple tree", feature, failure);
            return soil == null ? simpleFallback(feature, 0f) : new TreeShape[0];
        }
    }

    /** A tree's root placer. Some mods' tree configurations leave the field null where vanilla has an empty Optional. */
    private static Optional<RootPlacer> roots(TreeConfiguration tree) {
        return tree.rootPlacer == null ? Optional.empty() : tree.rootPlacer;
    }

    /**
     * Grows a vanilla tree feature on flat ground (mud for mangroves) until it has {@link #VARIANTS}
     * shapes. Bee nests are left out and added as the shape is placed, at the feature's own odds.
     * Huge mushrooms get a patch of mycelium under them.
     */
    TreeShape[] grow(ConfiguredFeature<?, ?> feature, @Nullable BlockState soil) {
        boolean mud = feature.config() instanceof TreeConfiguration tree && roots(tree).isPresent();
        BlockState top = soil != null ? soil : (mud ? Blocks.MUD : Blocks.GRASS_BLOCK).defaultBlockState(), under = soil != null ? under(soil) : (mud ? Blocks.MUD : Blocks.DIRT).defaultBlockState();
        float bees = bees(feature);
        Holder<Biome> anywhere = gen.biomeIds.byIdOrThrow(0);
        List<TreeShape> grown = new ArrayList<>();
        for (int attempt = 0; attempt < VARIANTS * 3 && grown.size() < VARIANTS; attempt++) {
            RandomSource random = RandomSource.create(0x54524545L + attempt * 0x9E3779B97F4A7C15L);
            TreeLevel level = new TreeLevel(top, under, anywhere, random);
            try {
                if (!feature.place(level, level.generator(), random, BlockPos.ZERO)) continue;
            } catch (RuntimeException failure) {
                EarthPlatformMod.LOGGER.warn("Could not grow tree feature {}", feature, failure);
                break;
            }
            TreeShape shape = capture(level, feature, soil, random, bees);
            if (shape != null) grown.add(shape);
        }
        // If a third-party mod broke vanilla TreeFeature.place on our synthetic TreeLevel, grow directly
        // from the TreeConfiguration (or a minimal fallback crown) so Earth forests never turn treeless.
        if (grown.isEmpty() && soil == null) return growFallback(feature, top, under, anywhere, bees);
        return grown.toArray(TreeShape[]::new);
    }

    @Nullable private TreeShape capture(TreeLevel level, ConfiguredFeature<?, ?> feature, @Nullable BlockState soil, RandomSource random, float bees) {
        Long2ObjectOpenHashMap<BlockState> kept = new Long2ObjectOpenHashMap<>();
        for (var entry : level.blocks.long2ObjectEntrySet()) {
            BlockState state = entry.getValue();
            if (state.is(Blocks.BEE_NEST) || state == level.ground(BlockPos.getY(entry.getLongKey()))) continue;
            kept.put(entry.getLongKey(), state);
        }
        // Huge mushrooms (from third-party mod additions) stand on a patch of mycelium.
        if (feature.feature() == Feature.HUGE_RED_MUSHROOM || feature.feature() == Feature.HUGE_BROWN_MUSHROOM)
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++)
                if (Math.abs(dx) + Math.abs(dz) <= 1 || Math.abs(dx) + Math.abs(dz) <= 3 && random.nextBoolean())
                    kept.put(BlockPos.asLong(dx, -1, dz), Blocks.MYCELIUM.defaultBlockState());
        if (kept.isEmpty()) return null;
        if (gen.cappedCrowns()) cap(kept);
        // Other mods' trees must fit the reach cubes look for trees in, and must grow a tree, not a patch of flowers.
        if (soil != null && (!fits(kept) || kept.values().stream().noneMatch(Trees::woody))) return null;
        return new TreeShape(kept, bees);
    }

    /**
     * Fallback when {@code feature.place} fails for an Earth forest tree: runs a {@link TreeConfiguration}'s
     * own root, trunk and foliage placers directly (skipping {@code TreeFeature.place} and decorators), and
     * if even that fails, builds a simple crown from its log and leaf providers (or oak) so forests never empty.
     */
    private TreeShape[] growFallback(ConfiguredFeature<?, ?> feature, BlockState top, BlockState under, Holder<Biome> anywhere, float bees) {
        List<TreeShape> grown = new ArrayList<>();
        if (feature.config() instanceof TreeConfiguration tree) {
            for (int attempt = 0; attempt < VARIANTS * 3 && grown.size() < VARIANTS; attempt++) {
                RandomSource random = RandomSource.create(0x54524545L + attempt * 0x9E3779B97F4A7C15L);
                TreeLevel level = new TreeLevel(top, under, anywhere, random);
                try {
                    if (!placeDirect(level, random, tree)) continue;
                } catch (RuntimeException failure) {
                    EarthPlatformMod.LOGGER.warn("Direct tree placement also failed for {}, using simple fallback", feature, failure);
                    grown.clear();
                    break;
                }
                TreeShape shape = capture(level, feature, null, random, bees);
                if (shape != null) grown.add(shape);
            }
        }
        return grown.isEmpty() ? simpleFallback(feature, bees) : grown.toArray(TreeShape[]::new);
    }

    private static boolean placeDirect(TreeLevel level, RandomSource random, TreeConfiguration tree) {
        Optional<RootPlacer> roots = roots(tree);
        BlockPos origin = roots.map(r -> r.getTrunkOrigin(BlockPos.ZERO, random)).orElse(BlockPos.ZERO);
        BiConsumer<BlockPos, BlockState> writer = (pos, state) -> level.setBlock(pos, state, 19);
        if (roots.isPresent() && !roots.get().placeRoots(level, writer, random, BlockPos.ZERO, origin, tree)) return false;
        int height = tree.trunkPlacer.getTreeHeight(random);
        int foliageHeight = tree.foliagePlacer.foliageHeight(random, height, tree);
        int foliageRadius = tree.foliagePlacer.foliageRadius(random, height - foliageHeight);
        List<FoliagePlacer.FoliageAttachment> attachments = tree.trunkPlacer.placeTrunk(level, writer, random, height, origin, tree);
        FoliagePlacer.FoliageSetter foliage = new FoliagePlacer.FoliageSetter() {
            @Override public void set(BlockPos pos, BlockState state) {
                BlockState leaf = state.hasProperty(LeavesBlock.DISTANCE) ? state.setValue(LeavesBlock.DISTANCE, 1) : state;
                level.setBlock(pos, leaf, 19);
            }
            @Override public boolean isSet(BlockPos pos) { return level.blocks.containsKey(pos.asLong()); }
        };
        for (FoliagePlacer.FoliageAttachment attachment : attachments) {
            tree.foliagePlacer.createFoliage(level, foliage, random, tree, height, attachment, foliageHeight, foliageRadius);
        }
        return !level.blocks.isEmpty();
    }

    private TreeShape[] simpleFallback(ConfiguredFeature<?, ?> feature, float bees) {
        BlockState log = Blocks.OAK_LOG.defaultBlockState();
        BlockState leaf = Blocks.OAK_LEAVES.defaultBlockState();
        if (feature.config() instanceof TreeConfiguration tree) {
            RandomSource r = RandomSource.create(0x54524545L);
            try { log = tree.trunkProvider.getState(r, BlockPos.ZERO); } catch (RuntimeException ignored) {}
            try { leaf = tree.foliageProvider.getState(r, BlockPos.ZERO); } catch (RuntimeException ignored) {}
        }
        if (leaf.hasProperty(LeavesBlock.DISTANCE)) leaf = leaf.setValue(LeavesBlock.DISTANCE, 1);
        TreeShape[] shapes = new TreeShape[3];
        for (int i = 0; i < shapes.length; i++) {
            int height = 4 + i;
            Long2ObjectOpenHashMap<BlockState> kept = new Long2ObjectOpenHashMap<>();
            for (int dy = height - 2; dy <= height; dy++) {
                int radius = dy == height ? 1 : 2;
                for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.abs(dx) == radius && Math.abs(dz) == radius && (dy == height || ((dx + dz + i) & 1) == 0)) continue;
                    kept.put(BlockPos.asLong(dx, dy, dz), leaf);
                }
            }
            kept.put(BlockPos.asLong(0, height + 1, 0), leaf);
            for (int dy = 0; dy < height; dy++) kept.put(BlockPos.asLong(0, dy, 0), log);
            if (gen.cappedCrowns()) cap(kept);
            shapes[i] = new TreeShape(kept, bees);
        }
        return shapes;
    }

    /** Whether a grown tree stays within {@link #REACH} of its origin and {@link #TALLEST} above it. */
    private static boolean fits(Long2ObjectOpenHashMap<BlockState> blocks) {
        for (long key : blocks.keySet())
            if (Math.abs(BlockPos.getX(key)) > REACH || Math.abs(BlockPos.getZ(key)) > REACH || BlockPos.getY(key) > TALLEST) return false;
        return true;
    }

    private static boolean woody(BlockState state) {
        return state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.getBlock() instanceof LeavesBlock || state.getBlock() instanceof HugeMushroomBlock;
    }

    /** The chance of a bee nest a vanilla tree feature gives, from its beehive decorator. */
    private static float bees(ConfiguredFeature<?, ?> feature) {
        if (!(feature.config() instanceof TreeConfiguration tree)) return 0;
        for (TreeDecorator decorator : tree.decorators) {
            if (!(decorator instanceof BeehiveDecorator hive)) continue;
            JsonElement json = BeehiveDecorator.CODEC.codec().encodeStart(JsonOps.INSTANCE, hive).result().orElse(null);
            if (json != null && json.isJsonObject() && json.getAsJsonObject().has("probability")) return json.getAsJsonObject().get("probability").getAsFloat();
        }
        return 0;
    }
}
