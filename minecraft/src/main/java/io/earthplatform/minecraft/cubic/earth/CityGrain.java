package io.earthplatform.minecraft.cubic.earth;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * What the voxels of a far district of streets-v4 show, where houses are no longer drawn: a roof, a street, paving or a yard, in
 * the shares the finer levels have of them. They were counted in real towns at 4 and 8 m voxels, roofs by country, and follow
 * from what is at hand without any map tile: the country, how closely and how high a place is built, and whether it is dry.
 *
 * <p>All of it depends on the place and the level alone. Wide streets part a town into quarters, each with a grid of its own, and
 * lie in the same places at every level that has them. What lies between them is strewn in pairs of voxels, in the same shares at
 * every level. Where a voxel is too wide for a line of street, its share is strewn as well. Measured towers stand before all of it.
 */
final class CityGrain {
    /** Change this with anything that changes what is drawn. */
    static final String STAMP = "v1";
    private static final int SHIFT = 4, CELL = 1 << SHIFT;
    /** The coarsest level that shows streets as lines, and the finest that has only the wide ones between quarters. */
    private static final int STREETS = 5, WIDE = 5;
    /** Blocks between the middles of two quarters. */
    private static final int QUARTER = 768;
    /** Of 128 dark roofs or paved spots, those that show as the gray between the two, as a voxel is wider than either. */
    private static final int MIXED = 51;
    /** The same for towers where a voxel is wider than one, and shows what lies round it with it. */
    private static final int WIDE_MIXED = 80;
    /** As high as this, a district is a centre of towers, which has its own look. */
    static final int TOWERS = 35;
    private static final long SALT_SPOT = 0x53706F74L, SALT_QUARTER = 0x517561727465L, SALT_STREET = 0x537472656574L, SALT_TONE = 0x546F6E65L, SALT_RUN = 0x52756E73L;

    /** Blocks along the side of the squares of the world whose far districts are all of one kind. */
    static final int DISTRICT = 256;

    /**
     * What the districts of a place follow from. It is found for a fixed square of the world, whichever column or level asks, so
     * that a border, or the line where dry country begins, runs in the same place for all.
     *
     * @param bricks  whether old streets are laid with bricks rather than setts
     * @param whole   whether this holds for all of the square, or for the one place alone, as where the map is cut
     * @param guessed whether it is for a quick stand-in, which has only a rough idea of the rain
     */
    record District(CityPlan.Looks looks, boolean bricks, boolean dry, boolean whole, boolean guessed) {
        /** As it is at one place, or null where roofs are not by country. */
        @Nullable static District at(CityPlan.Terrain terrain, int x, int z, boolean whole, boolean guessed) {
            CityPlan.Looks looks = terrain.looks(x, z);
            if (looks == null) return null;
            return new District(looks, looks.country() != null && CityStreets.bricks(looks.country(), terrain.latitude(x, z)), terrain.dry(x, z), whole, guessed);
        }

        /** The middle of the square a block lies in, along one side. */
        static int middle(int at) { return Math.floorDiv(at, DISTRICT) * DISTRICT + DISTRICT / 2; }

        private boolean like(District other) { return bricks == other.bricks && dry == other.dry && looks.equals(other.looks); }
    }

    private static final int[] TURNS = {1, 2, 4, 5};
    /**
     * The far mesher gives a voxel the block that most of its neighbours show, so that what is strewn over much of a district grows
     * together and swallows the rest. So all of it comes in nine kinds that look alike or nearly so, laid out so that within
     * a far column no pair of voxels touches another of its own kind. Across its edges two may, as each column has its own order.
     * A block in several lists has the same place in each. A full block and a double slab
     * look the same. What a roof or a street can have is never a block that lies on open land as well, which the mesher would turn
     * to the grass beside it, and no list has leaves, which it takes for no ground.
     */
    private static final BlockState[] PAVED = nine(POLISHED_ANDESITE, SMOOTH_STONE, LIGHT_GRAY_CONCRETE_POWDER, POLISHED_DIORITE_SLAB, SMOOTH_STONE_SLAB, COBBLESTONE_SLAB, ANDESITE_SLAB, LIGHT_GRAY_WOOL, LODESTONE);
    private static final BlockState[] GRAY = nine(POLISHED_ANDESITE, COBBLESTONE, POLISHED_ANDESITE_SLAB, STONE_SLAB, LIGHT_GRAY_CONCRETE, COBBLESTONE_SLAB, ANDESITE_SLAB, LIGHT_GRAY_WOOL, LODESTONE);
    private static final BlockState[] BLENT = nine(CHISELED_TUFF_BRICKS, TUFF_SLAB, POLISHED_TUFF_SLAB, TUFF_BRICKS, STONE_BRICKS, POLISHED_TUFF, CRACKED_STONE_BRICKS, STONE_BRICK_SLAB, TUFF_BRICK_SLAB);
    private static final BlockState[] ASPHALT = nine(GRAY_CONCRETE, DEEPSLATE_TILE_SLAB, GRAY_WOOL, DEEPSLATE_TILES, POLISHED_DEEPSLATE_SLAB, CRACKED_DEEPSLATE_TILES, COBBLED_DEEPSLATE, CHISELED_DEEPSLATE, POLISHED_DEEPSLATE);
    private static final BlockState[] LIGHT = nine(BONE_BLOCK, SMOOTH_STONE, LIGHT_GRAY_CONCRETE_POWDER, POLISHED_DIORITE_SLAB, SMOOTH_STONE_SLAB, IRON_BLOCK, DIORITE_SLAB, BIRCH_SLAB, POLISHED_DIORITE);
    private static final BlockState[] SANDY = nine(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE_SLAB, CUT_SANDSTONE_SLAB, END_STONE_BRICKS, SMOOTH_SANDSTONE_SLAB, CHISELED_SANDSTONE, END_STONE_BRICK_SLAB, END_STONE);
    private static final BlockState[] PALE = nine(BONE_BLOCK, CHERRY_SLAB, BIRCH_PLANKS, CUT_SANDSTONE_SLAB, CHERRY_PLANKS, SMOOTH_SANDSTONE_SLAB, POLISHED_GRANITE_SLAB, BIRCH_SLAB, END_STONE);
    private static final BlockState[] EARTHY = nine(GRANITE_SLAB, MUD_BRICKS, POLISHED_GRANITE, SPRUCE_SLAB, MUD_BRICK_SLAB, SPRUCE_PLANKS, WAXED_EXPOSED_CUT_COPPER, JUNGLE_PLANKS, DRIPSTONE_BLOCK);
    private static final BlockState[] TILED = nine(GRANITE_SLAB, BRICKS, POLISHED_GRANITE, ACACIA_SLAB, MUD_BRICK_SLAB, BRICK_SLAB, POLISHED_GRANITE_SLAB, JUNGLE_PLANKS, JUNGLE_SLAB);
    private static final BlockState[] ORANGE = nine(WAXED_CUT_COPPER, WAXED_COPPER_BLOCK, ACACIA_PLANKS, ACACIA_SLAB, WAXED_CUT_COPPER_SLAB, COPPER_BLOCK, WAXED_CHISELED_COPPER, CUT_COPPER, CUT_COPPER_SLAB);
    private static final BlockState[] RED = nine(RED_CONCRETE_POWDER, BRICKS, MANGROVE_SLAB, BROWN_CONCRETE_POWDER, BROWN_CONCRETE, RED_CONCRETE, BROWN_WOOL, CRIMSON_PLANKS, MANGROVE_PLANKS);
    private static final BlockState[] BROWN = nine(DARK_OAK_PLANKS, NOTE_BLOCK, DARK_OAK_SLAB, SPRUCE_SLAB, BROWN_CONCRETE, SPRUCE_PLANKS, SOUL_SOIL, NETHERITE_BLOCK, SOUL_SAND);
    private static final BlockState[] LAID = nine(POLISHED_ANDESITE, COBBLESTONE, POLISHED_ANDESITE_SLAB, STONE_SLAB, STONE_BRICKS, COBBLESTONE_SLAB, CRACKED_STONE_BRICKS, STONE_BRICK_SLAB, CHISELED_STONE_BRICKS);
    private static final BlockState[] LAWNS = nine(GRASS_BLOCK, MOSS_BLOCK, GREEN_TERRACOTTA, GREEN_WOOL, LIME_TERRACOTTA, GREEN_CONCRETE_POWDER, GREEN_CONCRETE, GREEN_GLAZED_TERRACOTTA, DRIED_KELP_BLOCK);
    /** Dry yards where most are pale, where most are sandy, and where most are brown. */
    private static final BlockState[][] YARDS = {
            nine(WHITE_TERRACOTTA, CUT_SANDSTONE, MUSHROOM_STEM, CUT_SANDSTONE_SLAB, MUD_BRICK_SLAB, SMOOTH_SANDSTONE_SLAB, DIRT, BIRCH_SLAB, DRIPSTONE_BLOCK),
            nine(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE_SLAB, CUT_SANDSTONE_SLAB, CHERRY_PLANKS, SMOOTH_SANDSTONE_SLAB, DIRT, SAND, END_STONE),
            nine(PACKED_MUD, MUD_BRICKS, ROOTED_DIRT, CUT_SANDSTONE_SLAB, MUD_BRICK_SLAB, GRANITE, DIRT, BIRCH_SLAB, END_STONE)};
    /**
     * What streets that show as lines are made of: two kinds in turn, each for two voxels, so that a street neither breaks up nor
     * spreads to what lies beside it. Where there are any, they are blocks that no list of nine has.
     */
    private static final BlockState[] LINE_ASPHALT = pair(CRACKED_DEEPSLATE_BRICKS, DEEPSLATE_BRICKS), LINE_GRAY = pair(INFESTED_COBBLESTONE, INFESTED_STONE),
            LINE_SETTS = pair(INFESTED_STONE, INFESTED_STONE_BRICKS), LINE_BRICKS = pair(BRICKS, POLISHED_GRANITE_SLAB), LINE_PAVED = pair(SMOOTH_STONE, ANDESITE_SLAB);
    /** The nine for a block that the kits cover roofs with. */
    private static final Map<Block, BlockState[]> ALIKE = Map.ofEntries(Map.entry(SMOOTH_STONE, PAVED), Map.entry(LIGHT_GRAY_CONCRETE, GRAY), Map.entry(ANDESITE, GRAY), Map.entry(POLISHED_ANDESITE, GRAY),
            Map.entry(GRAY_CONCRETE, ASPHALT), Map.entry(DEEPSLATE_TILES, ASPHALT), Map.entry(DEEPSLATE_BRICKS, ASPHALT), Map.entry(CALCITE, LIGHT), Map.entry(POLISHED_DIORITE, LIGHT),
            Map.entry(SMOOTH_SANDSTONE, SANDY), Map.entry(SANDSTONE, SANDY), Map.entry(WHITE_TERRACOTTA, PALE), Map.entry(PACKED_MUD, EARTHY), Map.entry(MUD_BRICKS, EARTHY),
            Map.entry(BRICKS, TILED), Map.entry(GRANITE, TILED), Map.entry(WAXED_CUT_COPPER, ORANGE), Map.entry(MANGROVE_PLANKS, RED), Map.entry(DARK_OAK_PLANKS, BROWN));

    /**
     * The roofs of a kit as lists of nine.
     *
     * @param mixed {@link #MIXED} for paved spots, fewer where few roofs are dark
     */
    private record Tops(BlockState[][] tiles, BlockState[][] blockTiles, BlockState[][] flats, int mixed) {
        private static final Map<CityRoofKit, Tops> KITS = new ConcurrentHashMap<>();

        static Tops of(CityRoofKit kit) {
            return KITS.computeIfAbsent(kit, k -> {
                Tops tops = new Tops(tiles(k.tiles()), tiles(k.blockTiles()), Arrays.stream(k.flats()).map(Tops::nine).toArray(BlockState[][]::new), 0);
                double dark = k.houses() / 100.0 * dark(tops.tiles) + (1 - k.houses() / 100.0) * dark(tops.flats);
                return new Tops(tops.tiles, tops.blockTiles, tops.flats, (int) (MIXED * Math.min(1, 2 * dark)));
            });
        }

        private static BlockState[][] tiles(CityRoofKit.Tile[] tiles) { return Arrays.stream(tiles).map(tile -> nine(tile.full())).toArray(BlockState[][]::new); }
        private static BlockState[] nine(Block block) {
            BlockState[] nine = ALIKE.get(block);
            if (nine == null) throw new IllegalStateException("No look-alikes for a roof of " + block);
            return nine;
        }
        private static double dark(BlockState[][] lists) { return Arrays.stream(lists).filter(list -> list == ASPHALT).count() / (double) lists.length; }
    }

    /** The walls of towers. */
    private static final BlockState[] SHAFTS = {CLAY.defaultBlockState(), WHITE_CONCRETE.defaultBlockState(), LIGHT_GRAY_CONCRETE.defaultBlockState(), POLISHED_ANDESITE.defaultBlockState()};

    private static BlockState[] nine(Block... blocks) { return states(9, blocks); }
    private static BlockState[] pair(Block... blocks) { return states(2, blocks); }

    private static BlockState[] states(int count, Block... blocks) {
        BlockState[] states = new BlockState[count];
        for (int i = 0; i < count; i++) states[i] = blocks[i] instanceof SlabBlock ? doubled(blocks[i]) : blocks[i].defaultBlockState();
        return states;
    }

    private static BlockState doubled(Block slab) { return slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE); }

    /** More than the voxels of a far column and those round it. */
    private static final int KEPT = 32;

    private final District district;
    private final Tops tops;
    private final BlockState[] unders;
    private final long seed;
    private final int level, voxel, shift;
    /** Whether yards are paved rather than green there, whether streets lie in a grid, and whether it hardly rains. */
    private final boolean bare, grid, dry;
    /** What the old streets of a town are laid with, or null. */
    @Nullable private final BlockState[] old;
    /** The middles of the quarters round this column, x and z in turn, or NaN until they are wanted. */
    private final int firstX, firstZ, wide;
    private final double[] middles;
    /** The places {@link #quarterOf} was asked about, x and z in turn, and what it found: a voxel is asked about for its neighbours too. */
    private final int[] places, quarters;
    /** The quarter last asked about, and how its grid lies. */
    private int turned = -1;
    private long quarter;
    private double cos, sin;
    /** The far column last asked about, and the order of its nine kinds. */
    private int columnX = Integer.MIN_VALUE, columnZ, times, plus;

    /** What {@link #at} found: what a voxel shows, what lies under it, and whether that stands as high as the houses. */
    BlockState top, under;
    boolean roof;

    /** @param x0 the first block of the far column this is for, as {@code z0} */
    CityGrain(District district, long seed, int level, int x0, int z0) {
        this.district = district;
        CityPlan.Looks looks = district.looks;
        tops = Tops.of(looks.roofs());
        unders = CityFront.unders(looks.fronts());
        this.seed = seed;
        this.level = level;
        shift = Math.max(SHIFT, level);
        voxel = 1 << shift;
        bare = CityPlots.bare(looks.country());
        old = !CityStreets.setts(looks.country()) ? null : district.bricks ? TILED : LAID;
        dry = district.dry;
        grid = looks.roofs() == CityRoofKit.AMERICAN;
        int width = 16 << level;
        // A voxel past the edge asks for the one beside it as well.
        firstX = Math.floorDiv(x0 - 2 * voxel, QUARTER) - 1;
        firstZ = Math.floorDiv(z0 - 2 * voxel, QUARTER) - 1;
        wide = (width + 4 * voxel) / QUARTER + 4;
        middles = level > STREETS ? null : new double[2 * wide * wide];
        if (middles != null) Arrays.fill(middles, Double.NaN);
        places = middles == null ? null : new int[2 * KEPT * KEPT];
        quarters = middles == null ? null : new int[KEPT * KEPT];
    }

    boolean suits(District other) { return district == other || district.like(other); }

    /**
     * Finds {@link #top}, {@link #under} and {@link #roof} of a voxel.
     *
     * @param lift   blocks from the ground to the roofs round here
     * @param own    whether the land cover has the place itself as built up, and not as the trees or grass between houses
     * @param around how many of the eight places round it are
     * @param tower  whether the place is on one of its towers, which leave no room for anything else
     * @return false for what the land itself shows there
     */
    boolean at(int x, int z, int lift, boolean own, int around, boolean tower) {
        // A measured tower is there, and the streets are made up.
        boolean stands = own && tower && lift >= TOWERS, lines = own && !stands && level <= STREETS;
        double close = around / 8.0, tall = Math.clamp((lift - 9) / 12.0, 0, 1);
        double street = !own ? .03 + .05 * close : old != null ? .09 : grid ? .16 - .05 * close : .09 + (bare ? dry ? .12 : .07 : .05) * close;
        int cx = x >> shift, cz = z >> shift, wide = lines ? street(x, z, street) : 0;
        if (wide > 0) {
            top = ground(wide == 2 ? LINE_ASPHALT : tall > .5 ? LINE_PAVED : old == TILED ? LINE_BRICKS : old == LAID ? LINE_SETTS : LINE_GRAY)[(cx + cz) >> 1 & 1];
            return true;
        }
        // Two voxels side by side are one thing: the grain is as fine as a house is long, and takes half as many faces.
        boolean lying = lying(cx, cz);
        if (lines) {
            // Where a street cuts a pair in two, what is left of it goes with the pair behind it. The mesher would give it to the street.
            int dx = lying ? 1 - 2 * (cx & 1) : 0, dz = lying ? 0 : 1 - 2 * (cz & 1);
            if (street(x + dx * voxel, z + dz * voxel, street) > 0 && street(x - dx * voxel, z - dz * voxel, street) == 0) lying = lying(cx -= dx, cz -= dz);
        }
        int bx = cx >> 1, bz = cz >> 1, rx = lying ? bx << 1 : cx, rz = lying ? cz : bz << 1;
        // What goes by neighbourhoods is the same for all of a pair.
        BlockState[] nine = show((rx << shift) + (voxel >> 1), (rz << shift) + (voxel >> 1), lying ? bx : cx, lying ? cz : bz, mix(rx, rz, SALT_SPOT), lift, own, close, tall, street, stands);
        if (nine == null) return false;
        // Which of nine, in another order for each far column, as a pattern would show otherwise.
        if (rx >> 4 != columnX || rz >> 4 != columnZ) {
            long column = mix(columnX = rx >> 4, columnZ = rz >> 4, SALT_SPOT);
            times = TURNS[(int) (column & 3)];
            plus = (int) (column >>> 8 & 255);
        }
        // Eight of them for the two pairs in each of four blocks of two by two, so that no voxel has one of its own kind beside it but its pair.
        top = nine[(((bx & 1) + 2 * (bz & 1) + 4 * (lying ? cz & 1 : cx & 1)) * times + plus) % 9];
        return true;
    }

    /** Whether the two pairs of a block of two by two voxels lie east to west. */
    private static boolean lying(int cx, int cz) { return (mix(cx >> 1, cz >> 1, SALT_RUN) & 1) == 0; }

    /**
     * The nine for a pair of voxels off the {@link #LINE_GRAY lines} of street, or null, with {@link #under} and {@link #roof} set as well.
     *
     * @param street how much of a district its streets take up, and {@code tall} how much it is one of apartment blocks
     */
    @Nullable private BlockState[] show(int x, int z, int runX, int runZ, long roll, int lift, boolean own, double close, double tall, double street, boolean stands) {
        if (stands) return tower(x, z);
        double open = 1 - close, high = Math.clamp((lift - 20) / 20.0, 0, 1), roofs, yard, paved = 0;
        if (own) {
            roofs = grid ? .17 + .06 * close : bare ? .29 + .18 * close : .17 + .23 * close;
            roofs += tall * (.55 - .17 * high - roofs);
            yard = (grid ? .57 - (dry ? .1 : .4) * close : bare ? .01 + .42 * open * open : .12 + .45 * open) * (1 - .8 * tall) * (dry && level > STREETS ? .75 : 1);
        } else {
            roofs = grid ? .14 : bare ? .08 + .12 * close : .04 + .13 * close;
            paved = grid ? .15 : .04 + .12 * close;
            yard = grid ? .45 : .2 + .2 * close;
        }
        // How much the streets that show as lines take up. The rest is strewn.
        double lines = !own || level > STREETS ? 0 : level == WIDE ? Math.min(street, .05) : street;
        // Evenly strewn rather than by chance, which would leave clusters of one kind.
        double spot = strewn(runX * .7548776662466927 + runZ * .5698402909980532, roll) * (1 - lines);
        if (spot < roofs) return lift >= TOWERS ? tower(x, z) : roof(x, z, lift, roll);
        if (spot < roofs + yard) {
            under = DIRT.defaultBlockState();
            roof = false;
            if (!dry || (roll & 127) < 25) return LAWNS;
            under = SANDSTONE.defaultBlockState();
            // One thing for a neighbourhood, and another for some.
            long tone = mix(Math.floorDiv(x, CityPlots.ALIKE), Math.floorDiv(z, CityPlots.ALIKE), SALT_TONE);
            return YARDS[Math.max(0, (int) (tone & 3) - 1)];
        }
        if (!own) return spot > 1 - street ? ground(ASPHALT) : spot > 1 - street - paved ? ground(PAVED) : null;
        // Half street and half pavement, which is what a voxel wider than both shows.
        if (spot > 1 - lines - 2 * (street - lines)) return ground(BLENT);
        return ground(old != null && strewn(runX * .6180339887498949 + runZ * .4142135623730951, roll >>> 20) < .35 ? old : (roll >>> 50 & 127) < tops.mixed ? BLENT : PAVED);
    }

    private BlockState[] ground(BlockState[] nine) {
        under = STONE.defaultBlockState();
        roof = false;
        return nine;
    }

    /** How high a roof is drawn: in steps an eighth of a voxel high, so that roofs side by side are often level. Towers keep their height. */
    static int level(int lift, int level) {
        int step = Math.min(8, (1 << level) >> 3);
        return lift >= TOWERS || step < 2 ? lift : Math.max(step, (lift + step / 2) / step * step);
    }

    private static double strewn(double at, long roll) {
        at += ((roll & 1023) / 1024.0 - .5) * .5;
        return at - Math.floor(at);
    }

    /** One look for each lot, which is as large as a tower. */
    private BlockState[] tower(int x, int z) {
        long lot = mix(x >> 5, z >> 5, SALT_TONE);
        under = SHAFTS[(int) (lot & 3)];
        roof = true;
        return softened(tops.flats[(int) (lot >>> 8 & 255) % tops.flats.length], lot >>> 20, level > STREETS ? WIDE_MIXED : MIXED);
    }

    private BlockState[] roof(int x, int z, int lift, long own) {
        CityRoofKit kit = district.looks.roofs();
        // By the same neighbourhoods as the houses themselves, so that a quarter of one color keeps it.
        long near = CityBuilding.mix(((long) Math.floorDiv(x, 96) << 32 ^ Math.floorDiv(z, 96) & 0xffffffffL) ^ seed);
        double roll = (own >>> 8 & 1023) / 10.24;
        boolean small = (own >>> 18 & 15) < (lift < 10 ? 14 : lift < 17 ? 8 : 2), pitched = roll < (small ? .84 * kit.houses() : .55 * kit.blocks());
        under = unders[(small ? 1 : 5) + (int) (own >>> 30 & 3)];
        roof = true;
        return softened(CityRoofKit.pick(!pitched ? tops.flats : small ? tops.tiles : tops.blockTiles, near, own >>> 22), own >>> 50, MIXED);
    }

    /** A voxel is wider than a roof, and what lies round a dark one is light. */
    private static BlockState[] softened(BlockState[] roof, long roll, int mixed) { return roof == ASPHALT && (roll & 127) < mixed ? BLENT : roof; }

    /** 2 where a wide street runs over a voxel, 1 for one of those between the wide ones, 0 for none. */
    private int street(int x, int z, double share) {
        int slot = (z >> shift & KEPT - 1) * KEPT + (x >> shift & KEPT - 1), nearest = quarters[slot] - 2;
        if (nearest == -2 || places[2 * slot] != x || places[2 * slot + 1] != z) {
            places[2 * slot] = x;
            places[2 * slot + 1] = z;
            quarters[slot] = (nearest = quarterOf(x, z)) + 2;
        }
        if (nearest < 0) return 2;
        if (level >= WIDE) return 0;
        double mx = middles[nearest], mz = middles[nearest + 1];
        if (nearest != turned) {
            turned = nearest;
            quarter = mix((int) mx, (int) mz, SALT_QUARTER);
            double turn = grid ? (quarter & 7) == 0 ? Math.PI / 4 : 0 : (quarter & 1023) * (Math.PI / 2048);
            cos = Math.cos(turn);
            sin = Math.sin(turn);
        }
        double along = (x - mx) * cos + (z - mz) * sin, across = (z - mz) * cos - (x - mx) * sin;
        // At a level twice as coarse a street is twice as wide, and every other one is left.
        int skip = Math.max(1, voxel >> SHIFT);
        double length = skip * (176 + (quarter >>> 10 & 7) * 16), depth = skip * (112 + (quarter >>> 13 & 3) * 16);
        double keep = (share - 2.0 * voxel / QUARTER) / (voxel / length + voxel / depth);
        return on(along, across, length, 2 * depth, quarter, keep) || on(across, along, depth, 2 * length, ~quarter, keep) ? 1 : 0;
    }

    /** Where {@link #middles} has the quarter that a place is in, or -1 on a wide street. */
    private int quarterOf(int x, int z) {
        int qx = Math.floorDiv(x, QUARTER) - firstX, qz = Math.floorDiv(z, QUARTER) - firstZ;
        int i0 = Math.max(0, qx - 1), i1 = Math.min(wide - 1, qx + 1), j0 = Math.max(0, qz - 1), j1 = Math.min(wide - 1, qz + 1), nearest = 0;
        double least = Double.MAX_VALUE;
        for (int j = j0; j <= j1; j++) for (int i = i0; i <= i1; i++) {
            int at = middle(i, j);
            double dx = x - middles[at], dz = z - middles[at + 1], square = dx * dx + dz * dz;
            if (square >= least) continue;
            least = square;
            nearest = at;
        }
        // How far it is to the line halfway to the next quarter.
        double mx = middles[nearest], mz = middles[nearest + 1], edge = Double.MAX_VALUE;
        int next = nearest;
        for (int j = j0; j <= j1; j++) for (int i = i0; i <= i1; i++) {
            int at = 2 * (j * wide + i);
            if (at == nearest) continue;
            double ox = middles[at], oz = middles[at + 1], dx = x - ox, dz = z - oz, ex = ox - mx, ez = oz - mz;
            double off = (dx * dx + dz * dz - least) / (2 * Math.sqrt(ex * ex + ez * ez));
            if (off >= edge) continue;
            edge = off;
            next = at;
        }
        // Where a street is much narrower than a voxel, some are left out, the same ones from both sides.
        if (edge < voxel * (level < WIDE ? .5 : .36) && (level < WIDE || (mix((int) (mx + middles[next]), (int) (mz + middles[next + 1]), SALT_STREET) >>> 40 & 127) < 77)) return -1;
        return nearest;
    }

    /** Whether a place is on one of the streets that lie a period apart, each of which has pieces missing. */
    private boolean on(double off, double along, double period, double piece, long quarter, double keep) {
        double line = Math.rint(off / period);
        return Math.abs(off - line * period) < voxel * .5 && (mix((int) line, (int) Math.floor(along / piece), quarter ^ SALT_STREET) >>> 40) * 0x1p-24 < keep;
    }

    private int middle(int i, int j) {
        int at = 2 * (j * wide + i);
        if (Double.isNaN(middles[at])) {
            long roll = mix(firstX + i, firstZ + j, SALT_QUARTER);
            double east = (roll & 1023) / 1023.0 - .5, south = (roll >>> 10 & 1023) / 1023.0 - .5;
            if (grid) {
                // A row of quarters keeps to one line, so that the streets between them are straight.
                east = (mix(firstX + i, 0, SALT_QUARTER) >>> 20 & 7) / 12.0 - 7 / 24.0;
                south = (mix(firstZ + j, 1, SALT_QUARTER) >>> 20 & 7) / 12.0 - 7 / 24.0;
            } else {
                east *= .7;
                south *= .7;
            }
            // Half a cell aside, so that a straight street runs along the middle of a row of voxels and not between two.
            middles[at] = (firstX + i) * QUARTER + Math.round((.5 + east) * QUARTER / 32) * 32 + CELL / 2;
            middles[at + 1] = (firstZ + j) * QUARTER + Math.round((.5 + south) * QUARTER / 32) * 32 + CELL / 2;
        }
        return at;
    }

    private static long mix(int a, int b, long salt) {
        return CityBuilding.mix(a * 0x9E3779B97F4A7C15L ^ b * 0xBF58476D1CE4E5B9L ^ salt);
    }
}
