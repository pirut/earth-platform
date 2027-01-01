package io.earthplatform.minecraft.cubic.gen;

import static io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.*;

import io.earthplatform.minecraft.cubic.earth.ModdedBiomes;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Tree;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.PinkPetalsBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SnowyDirtBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BambooLeaves;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;

/**
 * What grows on a {@link SurfaceGenerator}'s ground, as vanilla grows it: grass, ferns, flowers,
 * mushrooms and crops by biome, sugar cane by water, bamboo, cacti and dead bushes, snow on cold
 * ground; Minecraft's own trees ({@link Trees}); and in water, lily pads, seagrass, kelp, sea
 * pickles and coral reefs, with ice on frozen water. Everything is decided per column or tree
 * from a hash, so each cube is decorated on its own and agrees with its neighbours.
 */
final class Vegetation {
    /** How high above the ground a plant (bamboo) can reach. */
    static final int TALLEST_PLANT = 15;

    private static BlockState state(Block block) { return block.defaultBlockState(); }
    private static final BlockState CACTUS = state(Blocks.CACTUS), SUGAR_CANE = state(Blocks.SUGAR_CANE), ICE = state(Blocks.ICE),
            RED_SAND = state(Blocks.RED_SAND), PODZOL = state(Blocks.PODZOL), MYCELIUM = state(Blocks.MYCELIUM),
            COARSE_DIRT = state(Blocks.COARSE_DIRT), MOSS = state(Blocks.MOSS_BLOCK), SEAGRASS = state(Blocks.SEAGRASS),
            KELP = state(Blocks.KELP), KELP_PLANT = state(Blocks.KELP_PLANT);
    private static final BlockState[] DEFAULT_FLOWERS = flowers(Blocks.POPPY, Blocks.DANDELION, Blocks.CORNFLOWER, Blocks.AZURE_BLUET),
            PLAINS_FLOWERS = flowers(Blocks.DANDELION, Blocks.POPPY, Blocks.AZURE_BLUET, Blocks.OXEYE_DAISY, Blocks.CORNFLOWER,
                    Blocks.RED_TULIP, Blocks.ORANGE_TULIP, Blocks.WHITE_TULIP, Blocks.PINK_TULIP),
            MEADOW_FLOWERS = flowers(Blocks.ALLIUM, Blocks.AZURE_BLUET, Blocks.CORNFLOWER, Blocks.OXEYE_DAISY, Blocks.DANDELION, Blocks.POPPY),
            FOREST_FLOWERS = flowers(Blocks.DANDELION, Blocks.POPPY, Blocks.LILY_OF_THE_VALLEY, Blocks.LILAC, Blocks.ROSE_BUSH, Blocks.PEONY),
            ALL_FLOWERS = flowers(Blocks.DANDELION, Blocks.POPPY, Blocks.ALLIUM, Blocks.AZURE_BLUET, Blocks.RED_TULIP, Blocks.ORANGE_TULIP,
                    Blocks.WHITE_TULIP, Blocks.PINK_TULIP, Blocks.OXEYE_DAISY, Blocks.CORNFLOWER, Blocks.LILY_OF_THE_VALLEY,
                    Blocks.LILAC, Blocks.ROSE_BUSH, Blocks.PEONY),
            CORAL_BLOCKS = flowers(Blocks.TUBE_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK, Blocks.FIRE_CORAL_BLOCK, Blocks.HORN_CORAL_BLOCK),
            CORALS = flowers(Blocks.TUBE_CORAL, Blocks.BRAIN_CORAL, Blocks.BUBBLE_CORAL, Blocks.FIRE_CORAL, Blocks.HORN_CORAL),
            CORAL_FANS = flowers(Blocks.TUBE_CORAL_FAN, Blocks.BRAIN_CORAL_FAN, Blocks.BUBBLE_CORAL_FAN, Blocks.FIRE_CORAL_FAN, Blocks.HORN_CORAL_FAN);
    private static BlockState[] flowers(Block... blocks) {
        BlockState[] states = new BlockState[blocks.length];
        for (int i = 0; i < blocks.length; i++) states[i] = blocks[i].defaultBlockState();
        return states;
    }
    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private final SurfaceGenerator gen;
    private final Trees trees;

    Vegetation(SurfaceGenerator gen) {
        this.gen = gen;
        this.trees = new Trees(gen);
    }

    /** See {@link SurfaceGenerator#plantedHeight}. */
    int treeHeight(SurfaceGenerator.Surface surface, Tree kind, int x, int ground, int z, long roll, int canopy) {
        return trees.height(surface, kind, x, ground, z, roll, canopy);
    }

    /** Plants, water life and trees for the cube at (x0, y0, z0), from its column's heights, water and cover (with a one-block border). */
    void decorate(LevelChunkSection section, int x0, int y0, int z0, int[] height, int[] water, Surface[] surface) {
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int gi = (lz + 1) * 18 + lx + 1, h = height[gi];
            Surface s = surface[lz * 16 + lx];
            if (water[gi] != DRY) {
                // Frozen water is iced over, however deep: its bed may lie cubes below.
                if (water[gi] > h && gen.iced(s, x0 + lx, z0 + lz)) {
                    if (water[gi] >= y0 && water[gi] <= y0 + 15) replaceWater(section, lx, water[gi] - y0, lz, ICE);
                } else if (h + 1 <= y0 + 15 && water[gi] + 1 >= y0) underwater(section, x0 + lx, y0, z0 + lz, h, water[gi], s);
            } else if (h + 1 + TALLEST_PLANT >= y0 && h <= y0 + 15) ground(section, x0 + lx, y0, z0 + lz, gi, height, water, s);
        }
        placeTrees(section, x0, y0, z0, height, water);
        if (gen.wholePlants()) mendPlants(section, y0, height, water);
    }

    /** A plant two blocks tall as one a single block tall, or null for those that have none. */
    @javax.annotation.Nullable private static BlockState low(BlockState plant) {
        return plant.is(Blocks.LARGE_FERN) ? state(Blocks.FERN) : plant.is(Blocks.TALL_GRASS) ? state(Blocks.SHORT_GRASS) : null;
    }

    /**
     * Clears up after trees that took one half of a plant two blocks tall: the upper half goes, the lower half grows low.
     * {@link #ground} lets no pair cross from one cube into the next, so both halves are always in this one.
     */
    private static void mendPlants(LevelChunkSection section, int y0, int[] height, int[] water) {
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            int gi = (lz + 1) * 18 + lx + 1, ly = height[gi] + 1 - y0;
            if (water[gi] != DRY || ly < 0 || ly >= 15) continue;
            BlockState lower = section.getBlockState(lx, ly, lz), upper = section.getBlockState(lx, ly + 1, lz);
            boolean low = lower.getBlock() instanceof DoublePlantBlock, high = upper.getBlock() instanceof DoublePlantBlock;
            if (low == high) continue;
            BlockState left = low ? low(lower) : null;
            section.setBlockState(lx, low ? ly : ly + 1, lz, left == null ? Blocks.AIR.defaultBlockState() : left, false);
        }
    }

    /** Writes only trees reaching into the cube at (x0, y0, z0), used for sky cubes above ground and plants. */
    void placeTrees(LevelChunkSection section, int x0, int y0, int z0, int[] height, int[] water) {
        trees.place(x0, y0, z0, x0 + 15, y0 + 15, z0 + 15, false, true,
                (x, y, z, state, kind, aquatic) -> put(section, x - x0, y - y0, z - z0, height, water, state, kind, aquatic));
    }

    /** How high above the ground the trees around this cube column can reach. */
    int tallest(int cx, int cz) { return trees.tallest(cx, cz); }

    /** Whether any tree rooted in a neighbouring chunk reaches into chunk (cx, cz) at or above {@code y0}. */
    boolean hasOverhangingTrees(int cx, int cz, int y0, int colMax) { return trees.hasOverhangingTrees(cx, cz, y0, colMax); }

    /** Whether any local or neighbouring tree reaches into chunk {@code (cx, cz)} at or above {@code y0}. */
    boolean hasTreesReaching(int cx, int cz, int y0, int colMax) { return trees.hasTreesReaching(cx, cz, y0, colMax); }

    /** Drops cached tree chunks and ceilings when memory runs short. */
    void shedCaches() { trees.shedCaches(); }

    /** Writes the trees in a box, for far terrain; {@code mats} is whether dwarf pine is drawn as a tree. */
    void trees(int x0, int y0, int z0, int x1, int y1, int z1, boolean giantsOnly, boolean mats, TreeShape.Sink sink) {
        trees.place(x0, y0, z0, x1, y1, z1, giantsOnly, mats, sink);
    }

    /**
     * Block entity tags for the bee nests in a generated cube whose lowest corner is (x0, y0, z0),
     * each holding two or three bees, as vanilla's beehive decorator stocks a nest.
     */
    static void bees(LevelChunkSection section, int x0, int y0, int z0, List<CompoundTag> blockEntities) {
        if (!section.maybeHas(state -> state.is(Blocks.BEE_NEST))) return;
        String id = BlockEntityType.getKey(BlockEntityType.BEEHIVE).toString();
        for (int i = 0; i < 4096; i++) {
            int lx = i & 15, lz = i >> 4 & 15, ly = i >> 8;
            if (!section.getBlockState(lx, ly, lz).is(Blocks.BEE_NEST)) continue;
            int x = x0 + lx, y = y0 + ly, z = z0 + lz;
            RandomSource random = RandomSource.create(BlockPos.asLong(x, y, z) * 0x9E3779B97F4A7C15L);
            List<BeehiveBlockEntity.Occupant> bees = new ArrayList<>();
            for (int b = 2 + random.nextInt(2); b > 0; b--) bees.add(BeehiveBlockEntity.Occupant.create(random.nextInt(599)));
            CompoundTag tag = new CompoundTag();
            tag.putString("id", id);
            tag.putInt("x", x);
            tag.putInt("y", y);
            tag.putInt("z", z);
            tag.put("bees", BeehiveBlockEntity.Occupant.LIST_CODEC.encodeStart(NbtOps.INSTANCE, bees).getOrThrow());
            blockEntities.add(tag);
        }
    }

    // Ground ---------------------------------------------------------------------------------------

    private void ground(LevelChunkSection section, int x, int y0, int z, int gi, int[] height, int[] water, Surface s) {
        int h = height[gi], lx = x & 15, lz = z & 15;
        BlockState top = s.top();
        Holder<Biome> biome = s.biome();
        long r = gen.mix(x, h, z);
        int roll = (int) Math.floorMod(r, 1000);
        boolean snowy = biome.value().getBaseTemperature() < 0.15f;
        boolean soil = top == GRASS || top == PODZOL || top == MYCELIUM || top == MOSS;
        BlockState plant = null;
        // A stack of one plant: cacti, sugar cane, bamboo.
        BlockState stalk = null;
        int stalkHeight = 0;
        boolean byWater = !snowy && nextToWater(gi, height, water, h);
        if (top == SNOW_BLOCK) plant = SNOW;
        else if (byWater && roll < 150 && (soil || ModdedBiomes.isSand(top) || top == DIRT || top == COARSE_DIRT || top == MUD)) {
            stalk = SUGAR_CANE;
            stalkHeight = 2 + (int) Math.floorMod(r >>> 20, 3);
        } else if (ModdedBiomes.isSand(top)) {
            // Desert scrub: dead bushes, and cacti on every other column (so no two touch) with no higher ground beside them.
            if (roll < s.grass()) plant = state(Blocks.DEAD_BUSH);
            else if (roll < s.flowers() && ((x | z) & 1) == 0 && height[gi - 1] <= h && height[gi + 1] <= h
                    && height[gi - 18] <= h && height[gi + 18] <= h && gen.cacti(x, z)) {
                stalk = CACTUS;
                stalkHeight = 1 + (int) Math.floorMod(r >>> 20, 3);
            }
        } else if ((top == COARSE_DIRT || s.scrub() || top.is(Blocks.PACKED_MUD) || top.is(Blocks.LIGHT_GRAY_TERRACOTTA)) && ModdedBiomes.isArid(biome)) {
            // Dry scrub on bare dirt: sagebrush and saltbush stand-ins, with a few tufts of grass.
            if (roll < s.grass() / 5) plant = state(Blocks.DEAD_BUSH);
            else if (roll < s.grass() / 3 && (top == COARSE_DIRT || s.scrub())) plant = state(Blocks.SHORT_GRASS);
        } else if (top.is(Blocks.WATER)) {
            // Marsh pools level with the ground: freeze in cold biomes, lily pads in warm ones.
            if (snowy || gen.iced(s, x, z)) {
                if (h >= y0 && h <= y0 + 15) replaceWater(section, lx, h - y0, lz, ICE);
            } else if (roll < 90) plant = state(Blocks.LILY_PAD);
        } else if (top == MUD) {
            if (biome.is(Biomes.MANGROVE_SWAMP) && roll < 120) plant = state(Blocks.MOSS_CARPET);
        } else if (soil) {
            boolean shade = s.trees() >= 50 || top == PODZOL || top == MYCELIUM;
            // Crops grow wild in patches: one 16-block square in many has some.
            long region = gen.mix(x >> 4, 0x50415443L, z >> 4);
            int patch = (int) Math.floorMod(r >>> 32, 100);
            boolean jungle = ModdedBiomes.isJungle(biome);
            boolean taiga = ModdedBiomes.isTaiga(biome);
            Undergrowth floor = gen.undergrowth(s, x, z);
            if (biome.is(Biomes.BAMBOO_JUNGLE) && roll < 300 && top != MYCELIUM) {
                stalk = state(Blocks.BAMBOO);
                stalkHeight = 5 + (int) Math.floorMod(r >>> 20, 10);
            } else if (top == GRASS && jungle && Math.floorMod(region, 10) == 1 && patch < 8) plant = state(Blocks.MELON);
            else if (taiga && Math.floorMod(region, 8) == 2 && patch < 8)
                plant = state(Blocks.SWEET_BERRY_BUSH).setValue(SweetBerryBushBlock.AGE, 1 + (int) Math.floorMod(r >>> 40, 3));
            else if (floor == null && top == GRASS && !snowy && !jungle && Math.floorMod(region, 90) == 3 && patch < 6 && gen.pumpkins(x, z)) plant = state(Blocks.PUMPKIN);
            else if (floor != null && roll < Math.max(s.grass(), s.flowers()))
                plant = roll < s.grass() ? floor.green(r) : floor.flower(r, gen.mix(x >> 3, 0x464C4F57L, z >> 3));
            else if (roll < s.grass()) {
                boolean fern = s.ferns() && roll % 3 == 0, tall = Math.floorMod(r >>> 24, 6) == 0;
                plant = fern ? state(tall ? Blocks.LARGE_FERN : Blocks.FERN) : state(tall ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS);
            } else if (roll < s.flowers()) plant = flower(biome, x, z, r);
            else if (shade && roll < s.flowers() + (top == MYCELIUM ? 60 : 8))
                plant = state((r >>> 44) % 3 == 0 ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM);
            // Cold ground is under snow, with a few plants showing through.
            if (snowy && stalk == null && !(plant != null && plant.is(Blocks.SWEET_BERRY_BUSH)) && roll >= s.grass() / 3) plant = SNOW;
        }
        if (snowy && plant == null && stalk == null && !top.is(Blocks.WATER) && !top.is(Blocks.POWDER_SNOW) && !top.is(Blocks.ICE) && !top.is(Blocks.PACKED_ICE)) plant = SNOW;
        if (plant == SNOW && top.hasProperty(SnowyDirtBlock.SNOWY) && h >= y0 && h <= y0 + 15 && section.getBlockState(lx, h - y0, lz) == top)
            section.setBlockState(lx, h - y0, lz, top.setValue(SnowyDirtBlock.SNOWY, true), false);
        int y = h + 1;
        if (stalk != null) {
            for (int k = 0; k < stalkHeight; k++) {
                BlockState piece = stalk;
                if (stalk.is(Blocks.BAMBOO)) piece = stalk.setValue(BambooStalkBlock.AGE, 1).setValue(BambooStalkBlock.LEAVES,
                        k >= stalkHeight - 2 ? BambooLeaves.LARGE : k == stalkHeight - 3 ? BambooLeaves.SMALL : BambooLeaves.NONE);
                plant(section, lx, y + k - y0, lz, piece);
            }
        } else if (plant != null) {
            // Each cube is made alone, and neither of two could tell what a tree does to the half in the other.
            if (plant.getBlock() instanceof DoublePlantBlock && Math.floorMod(y, 16) == 15 && gen.wholePlants()) {
                plant = low(plant);
                if (plant == null) return;
            }
            if (plant.getBlock() instanceof DoublePlantBlock) {
                // Both halves or neither, as far as this cube can tell.
                if (y + 1 - y0 < 16 && y - y0 >= 0 && !section.getBlockState(lx, y + 1 - y0, lz).isAir()) return;
                plant(section, lx, y - y0, lz, plant);
                plant(section, lx, y + 1 - y0, lz, plant.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
            } else plant(section, lx, y - y0, lz, plant);
        }
    }

    /** Whether a column has water beside it level with its ground, as sugar cane needs. */
    private static boolean nextToWater(int gi, int[] height, int[] water, int h) {
        return wet(gi - 1, height, water, h) || wet(gi + 1, height, water, h) || wet(gi - 18, height, water, h) || wet(gi + 18, height, water, h);
    }
    private static boolean wet(int n, int[] height, int[] water, int h) { return water[n] != DRY && height[n] < h && water[n] >= h; }

    /** The flower a biome grows here; each kind grows in patches a few blocks across. */
    private BlockState flower(Holder<Biome> biome, int x, int z, long r) {
        if (ModdedBiomes.isWetland(biome) && !biome.is(Biomes.MANGROVE_SWAMP)) return state(Blocks.BLUE_ORCHID);
        if (biome.is(Biomes.CHERRY_GROVE)) return state(Blocks.PINK_PETALS).setValue(PinkPetalsBlock.FACING, SIDES[(int) (r >>> 40 & 3)])
                .setValue(PinkPetalsBlock.AMOUNT, 1 + (int) (r >>> 42 & 3));
        long patch = gen.mix(x >> 3, 0x464C4F57L, z >> 3);
        if (biome.is(Biomes.SUNFLOWER_PLAINS) && Math.floorMod(patch, 10) < 6) return state(Blocks.SUNFLOWER);
        BlockState[] kinds;
        if (biome.is(Biomes.FLOWER_FOREST)) { kinds = ALL_FLOWERS; patch = gen.mix(x >> 2, 0x464C4F57L, z >> 2); }
        else if (ModdedBiomes.isMeadow(biome)) kinds = MEADOW_FLOWERS;
        else if (ModdedBiomes.isPlains(biome)) kinds = PLAINS_FLOWERS;
        else if (ModdedBiomes.isForest(biome)) kinds = FOREST_FLOWERS;
        else kinds = DEFAULT_FLOWERS;
        return kinds[(int) Math.floorMod(patch >>> 8, kinds.length)];
    }

    // Water ----------------------------------------------------------------------------------------

    private void underwater(LevelChunkSection section, int x, int y0, int z, int h, int water, Surface s) {
        int depth = water - h, lx = x & 15, lz = z & 15;
        if (depth <= 0 || !gen.underwaterPlants(s, x, z)) return;
        Holder<Biome> b = s.biome();
        long r = gen.mix(x, water, z);
        int roll = (int) Math.floorMod(r, 1000);
        boolean swampy = ModdedBiomes.isWetland(b), river = b.is(Biomes.RIVER);
        if (swampy && depth <= 3 && roll < 70 || river && depth <= 2 && roll < 12) plant(section, lx, water + 1 - y0, lz, state(Blocks.LILY_PAD));
        boolean warm = b.is(Biomes.WARM_OCEAN), lukewarm = b.is(Biomes.LUKEWARM_OCEAN) || b.is(Biomes.DEEP_LUKEWARM_OCEAN);
        boolean sea = warm || lukewarm || b.is(Biomes.OCEAN) || b.is(Biomes.DEEP_OCEAN) || b.is(Biomes.COLD_OCEAN) || b.is(Biomes.DEEP_COLD_OCEAN);
        int y = h + 1 - y0;
        SeaLife.Growth life = gen.seaLife(s, x, z, depth, water);
        // Coral reefs in patches on shallow warm sea beds.
        if (life != null) {
            if (life.coral() >= 0) {
                // Whatever the generator asks for, water stays over it.
                int coral = Math.min(life.coral(), depth - 2);
                for (int k = 0; k < coral; k++) replaceWater(section, lx, y + k, lz, CORAL_BLOCKS[life.kind()]);
                if (roll < 700 && coral >= 0 && depth > coral + 1)
                    replaceWater(section, lx, y + coral, lz, (r >>> 16 & 1) == 0 ? CORALS[life.kind()] : CORAL_FANS[life.kind()]);
            } else if (roll < life.kelp() && depth >= 5) kelp(section, lx, y, lz, depth, r);
            else if (roll < life.kelp() + life.seagrass() && depth >= 2) seagrass(section, lx, y, lz, depth >= 3 && roll % 5 == 0);
        } else if (warm && depth >= 3 && depth <= 24 && Math.floorMod(gen.mix(x >> 2, 0x52454546L, z >> 2), 100) < 40 && openWater(x, z, water)) {
            int color = (int) Math.floorMod(gen.mix(x >> 3, 0x434F52L, z >> 3), 5);
            int blocks = Math.min(depth - 2, 1 + (int) Math.floorMod(r >>> 12, 3));
            for (int k = 0; k < blocks; k++) replaceWater(section, lx, y + k, lz, CORAL_BLOCKS[color]);
            if (roll < 700) replaceWater(section, lx, y + blocks, lz, (r >>> 16 & 1) == 0 ? CORALS[color] : CORAL_FANS[color]);
        } else if (sea && !warm && depth >= 5 && depth <= 40 && roll < 60) {
            kelp(section, lx, y, lz, depth, r);
        } else if (depth > 60) {
            // No light reaches the deep sea floor: bare sediment, no seagrass.
        } else if ((sea || river || swampy) && depth >= 2 && roll < 360) {
            seagrass(section, lx, y, lz, depth >= 3 && roll % 5 == 0);
        } else if (warm && depth >= 2 && roll < 440 && Math.floorMod(gen.mix(x >> 4, 0x5049434BL, z >> 4), 16) == 0) {
            // Sea pickles glow, so as in vanilla they grow only in warm seas and in a few clusters: one 16 by 16
            // patch in sixteen. Strewn over every warm and lukewarm bed they lit it in pale blotches.
            replaceWater(section, lx, y, lz, state(Blocks.SEA_PICKLE).setValue(SeaPickleBlock.PICKLES, 1 + (int) (r >>> 20 & 3)));
        }
    }

    /** Kelp up to just under the surface. */
    private static void kelp(LevelChunkSection section, int lx, int y, int lz, int depth, long r) {
        int length = Math.min(depth - 1, 2 + (int) Math.floorMod(r >>> 20, depth - 2));
        for (int k = 0; k < length; k++) replaceWater(section, lx, y + k, lz, k == length - 1 ? KELP : KELP_PLANT);
    }

    private static void seagrass(LevelChunkSection section, int lx, int y, int lz, boolean high) {
        if (high) {
            BlockState tall = state(Blocks.TALL_SEAGRASS);
            replaceWater(section, lx, y, lz, tall);
            replaceWater(section, lx, y + 1, lz, tall.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER));
        } else replaceWater(section, lx, y, lz, SEAGRASS);
    }

    private final java.util.concurrent.ConcurrentHashMap<Long, Boolean> openWater = new java.util.concurrent.ConcurrentHashMap<>();
    /** The same told from ground that lacks data. */
    private final Lacking<Boolean> lackingOpenWater = new Lacking<>(1 << 16);

    /**
     * Whether water is open sea or a wide lagoon rather than a pool among rocks, judged for a 4 by 4 patch by
     * whether the same water reaches out a hundred and seven hundred blocks in nearly every direction. Reefs grow only there:
     * enclosed pools, such as Ha Long Bay's karst lagoons, are too brackish and still for coral.
     */
    private boolean openWater(int x, int z, int water) {
        long key = it.unimi.dsi.fastutil.HashCommon.mix((long) (x >> 2) << 32 | (z >> 2) & 0xFFFFFFFFL);
        Boolean known = openWater.get(key);
        if (known == null) known = lackingOpenWater.get(key);
        if (known != null) return known;
        long mark = gen.lackMark();
        int cx = (x & ~3) + 2, cz = (z & ~3) + 2;
        boolean open = true;
        // Near and far: a lagoon behind barrier islands, such as Lake Worth Lagoon, is wide but has a sand and seagrass floor.
        for (int radius = 100; radius <= 700 && open; radius += 600) {
            int same = 0;
            for (int k = 0; k < 8; k++) {
                double a = k * Math.PI / 4;
                int px = cx + (int) Math.round(Math.cos(a) * radius), pz = cz + (int) Math.round(Math.sin(a) * radius);
                long gw = gen.groundAndWater(px, pz);
                if ((int) gw == water && (int) (gw >> 32) < water) same++;
            }
            open = same >= 6;
        }
        var passing = gen.lackedSince(mark);
        if (passing != null) {
            lackingOpenWater.put(key, open, passing);
            return open;
        }
        if (openWater.size() > 1 << 16) openWater.clear();
        openWater.putIfAbsent(key, open);
        return open;
    }

    // Trees ----------------------------------------------------------------------------------------

    /** Leaves standing for a tree kind in far terrain too coarse for its shape. */
    static BlockState leaves(Tree kind) {
        return switch (kind) {
            case SPRUCE, SEQUOIA -> state(Blocks.SPRUCE_LEAVES);
            case BIRCH -> state(Blocks.BIRCH_LEAVES);
            case OAK -> state(Blocks.OAK_LEAVES);
            case JUNGLE -> state(Blocks.JUNGLE_LEAVES);
            case ACACIA -> state(Blocks.ACACIA_LEAVES);
            case MANGROVE -> state(Blocks.MANGROVE_LEAVES);
            case DARK_OAK -> state(Blocks.DARK_OAK_LEAVES);
            case CHERRY -> state(Blocks.CHERRY_LEAVES);
            case AZALEA -> state(Blocks.AZALEA_LEAVES);
        };
    }

    // Placement ------------------------------------------------------------------------------------

    /**
     * A tree block at a section-local position: trunks replace non-water (and water only for
     * water-admitted aquatic trees), crowns fill air, plants and water (waterlogged where they
     * can be), and ground blocks replace only dry ground unless the planted tree is aquatic.
     */
    private static void put(LevelChunkSection section, int lx, int ly, int lz, int[] height, int[] water, BlockState state, byte kind, boolean aquatic) {
        BlockState here = section.getBlockState(lx, ly, lz);
        var fluid = here.getFluidState();
        // Check Fluids.WATER / FLOWING_WATER alongside FluidTags.WATER so unit tests running before tag binding still detect waterlogged flora.
        boolean inWater = fluid.is(FluidTags.WATER) || fluid.is(Fluids.WATER) || fluid.is(Fluids.FLOWING_WATER);
        int gi = (lz + 1) * 18 + lx + 1;
        switch (kind) {
            case TreeShape.GROUND -> {
                if (here.isAir() || !here.getFluidState().isEmpty()) return;
                if (!aquatic && water[gi] != DRY && water[gi] >= height[gi]) return;
            }
            case TreeShape.CROWN -> {
                if (!here.isAir() && !here.canBeReplaced()) return;
                if (inWater && !state.hasProperty(BlockStateProperties.WATERLOGGED)) return;
            }
            default -> {
                if (inWater && !aquatic) return;
            }
        }
        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) state = state.setValue(BlockStateProperties.WATERLOGGED, inWater);
        section.setBlockState(lx, ly, lz, state, false);
    }

    /** A plant into air at a section-local height, if it is in this section. */
    private static void plant(LevelChunkSection section, int lx, int ly, int lz, BlockState state) {
        if (ly >= 0 && ly < 16 && section.getBlockState(lx, ly, lz).isAir()) section.setBlockState(lx, ly, lz, state, false);
    }

    /** A block in place of water at a section-local height, if it is in this section. */
    private static void replaceWater(LevelChunkSection section, int lx, int ly, int lz, BlockState state) {
        if (ly >= 0 && ly < 16 && section.getBlockState(lx, ly, lz).is(Blocks.WATER)) section.setBlockState(lx, ly, lz, state, false);
    }
}
