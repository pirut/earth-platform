package io.earthplatform.minecraft.cubic.earth;

import java.util.Map;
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
 * lie in the same places at every level that has them. What lies between them is strewn voxel by voxel, in the same shares at
 * every level. Where a voxel is too wide for a line of street, its share is strewn as well.
 */
final class CityGrain {
    /** Change this with anything that changes what is drawn. */
    static final String STAMP = "v1";
    private static final int SHIFT = 4, CELL = 1 << SHIFT;
    /** The coarsest level that shows streets as lines, and the finest that has only the wide ones between quarters. */
    private static final int STREETS = 5, WIDE = 5;
    /** Blocks between the middles of two quarters. */
    private static final int QUARTER = 768;
    /** Of 128 green spots, those under a tree. */
    private static final int TREES = 58;
    /** Of 128 dark roofs or paved spots, those that show as the gray between the two, as a voxel is wider than either. */
    private static final int MIXED = 51;
    /** As high as this, a district is a centre of towers, which has its own look. */
    static final int TOWERS = 35;
    private static final long SALT_SPOT = 0x53706F74L, SALT_QUARTER = 0x517561727465L, SALT_STREET = 0x537472656574L, SALT_TONE = 0x546F6E65L;

    /** What a voxel shows, what lies under it, and whether that stands as high as the houses. */
    record Piece(BlockState top, BlockState under, boolean roof) {
        private static Piece ground(Block top) { return new Piece(top.defaultBlockState(), STONE.defaultBlockState(), false); }
    }

    private static final int[] TURNS = {1, 2, 4, 5};
    private static final Piece PAVING = Piece.ground(SMOOTH_STONE), DUST = new Piece(WHITE_TERRACOTTA.defaultBlockState(), SANDSTONE.defaultBlockState(), false);
    private static final Piece STREET = Piece.ground(GRAY_CONCRETE), LANE = Piece.ground(LIGHT_GRAY_CONCRETE), BLEND = Piece.ground(TUFF),
            SETTS = Piece.ground(STONE_BRICKS), CLINKER = Piece.ground(BRICKS),
            LAWN = new Piece(GRASS_BLOCK.defaultBlockState(), DIRT.defaultBlockState(), false), MOSS = new Piece(MOSS_BLOCK.defaultBlockState(), DIRT.defaultBlockState(), false),
            SHADE = new Piece(GREEN_TERRACOTTA.defaultBlockState(), DIRT.defaultBlockState(), false);
    /**
     * The far mesher gives a voxel the block that most of its neighbours show, so that what is strewn over much of a district grows
     * together and swallows the rest. So what there is much of comes in nine kinds that look alike or nearly so, one for each
     * place of three by three voxels, and no voxel sees the same one twice. A full block and a double slab look the same.
     */
    private static final BlockState[] PAVED = nine(SMOOTH_STONE, ANDESITE_SLAB, LIGHT_GRAY_CONCRETE_POWDER, LIGHT_GRAY_WOOL, SMOOTH_STONE_SLAB, LODESTONE, CLAY, ANDESITE, POLISHED_DIORITE);
    private static final BlockState[] GRAY = nine(LIGHT_GRAY_CONCRETE, ANDESITE_SLAB, POLISHED_ANDESITE, LIGHT_GRAY_WOOL, COBBLESTONE_SLAB, COBBLESTONE, POLISHED_ANDESITE_SLAB, ANDESITE, STONE);
    private static final BlockState[] BLENT = nine(STONE_BRICKS, CRACKED_STONE_BRICKS, STONE_BRICK_SLAB, TUFF, TUFF_SLAB, POLISHED_TUFF, POLISHED_TUFF_SLAB, TUFF_BRICKS, TUFF_BRICK_SLAB);
    private static final BlockState[] ASPHALT = nine(GRAY_CONCRETE, DEEPSLATE_TILE_SLAB, GRAY_WOOL, DEEPSLATE_TILES, POLISHED_DEEPSLATE_SLAB, CRACKED_DEEPSLATE_TILES, COBBLED_DEEPSLATE, CHISELED_DEEPSLATE, POLISHED_DEEPSLATE);
    private static final BlockState[] LIGHT = nine(DIORITE, DIORITE_SLAB, POLISHED_DIORITE_SLAB, MUSHROOM_STEM, SMOOTH_STONE_SLAB, BONE_BLOCK, CLAY, WHITE_TERRACOTTA, POLISHED_DIORITE);
    private static final BlockState[] SANDY = nine(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE_SLAB, CUT_SANDSTONE_SLAB, SANDSTONE, SMOOTH_SANDSTONE_SLAB, CHISELED_SANDSTONE, SAND, END_STONE);
    private static final BlockState[] PALE = nine(WHITE_TERRACOTTA, BIRCH_PLANKS, MUSHROOM_STEM, CUT_SANDSTONE_SLAB, WHITE_TERRACOTTA, SMOOTH_SANDSTONE_SLAB, POLISHED_GRANITE_SLAB, BIRCH_SLAB, END_STONE);
    private static final BlockState[] EARTHY = nine(PACKED_MUD, MUD_BRICKS, ROOTED_DIRT, BROWN_MUSHROOM_BLOCK, MUD_BRICK_SLAB, GRANITE, DIRT, COARSE_DIRT, DRIPSTONE_BLOCK);
    private static final BlockState[] TILED = nine(BRICKS, GRANITE_SLAB, POLISHED_GRANITE, TERRACOTTA, BRICK_SLAB, GRANITE, POLISHED_GRANITE_SLAB, JUNGLE_PLANKS, JUNGLE_SLAB);
    private static final BlockState[] ORANGE = nine(WAXED_CUT_COPPER, WAXED_COPPER_BLOCK, ACACIA_PLANKS, WAXED_CUT_COPPER_SLAB, COPPER_BLOCK, WAXED_CHISELED_COPPER, ACACIA_SLAB, CUT_COPPER, CUT_COPPER_SLAB);
    private static final BlockState[] RED = nine(MANGROVE_PLANKS, RED_TERRACOTTA, MANGROVE_SLAB, TERRACOTTA, BROWN_CONCRETE, RED_CONCRETE, BROWN_WOOL, CRIMSON_PLANKS, BRICKS);
    private static final BlockState[] BROWN = nine(DARK_OAK_PLANKS, BROWN_TERRACOTTA, DARK_OAK_SLAB, SOUL_SOIL, BROWN_CONCRETE, SPRUCE_PLANKS, MUD, SOUL_SAND, SPRUCE_SLAB);
    private static final BlockState[] LAID = nine(STONE_BRICKS, CRACKED_STONE_BRICKS, STONE_BRICK_SLAB, CHISELED_STONE_BRICKS, COBBLESTONE_SLAB, COBBLESTONE, POLISHED_ANDESITE_SLAB, ANDESITE, STONE);
    /** Dry yards where most are pale, where most are sandy, and where most are brown. */
    private static final BlockState[][] YARDS = {
            nine(WHITE_TERRACOTTA, CUT_SANDSTONE, MUSHROOM_STEM, CUT_SANDSTONE_SLAB, POLISHED_GRANITE, SMOOTH_SANDSTONE_SLAB, PACKED_MUD, BIRCH_SLAB, GRANITE),
            nine(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE_SLAB, CUT_SANDSTONE_SLAB, WHITE_TERRACOTTA, SMOOTH_SANDSTONE_SLAB, PACKED_MUD, SAND, BIRCH_PLANKS),
            nine(PACKED_MUD, MUD_BRICKS, ROOTED_DIRT, WHITE_TERRACOTTA, MUD_BRICK_SLAB, GRANITE, DIRT, SMOOTH_SANDSTONE, MUSHROOM_STEM)};
    private static final Map<Block, BlockState[]> ALIKE = Map.ofEntries(Map.entry(SMOOTH_STONE, PAVED), Map.entry(LIGHT_GRAY_CONCRETE, GRAY), Map.entry(ANDESITE, GRAY), Map.entry(POLISHED_ANDESITE, GRAY),
            Map.entry(GRAY_CONCRETE, ASPHALT), Map.entry(DEEPSLATE_TILES, ASPHALT), Map.entry(DEEPSLATE_BRICKS, ASPHALT), Map.entry(DIORITE, LIGHT), Map.entry(POLISHED_DIORITE, LIGHT),
            Map.entry(SMOOTH_SANDSTONE, SANDY), Map.entry(SANDSTONE, SANDY), Map.entry(WHITE_TERRACOTTA, PALE), Map.entry(PACKED_MUD, EARTHY), Map.entry(MUD_BRICKS, EARTHY),
            Map.entry(BRICKS, TILED), Map.entry(GRANITE, TILED), Map.entry(WAXED_CUT_COPPER, ORANGE), Map.entry(MANGROVE_PLANKS, RED), Map.entry(DARK_OAK_PLANKS, BROWN), Map.entry(STONE_BRICKS, LAID), Map.entry(TUFF, BLENT));
    /** The walls of towers. */
    private static final BlockState[] SHAFTS = {CLAY.defaultBlockState(), WHITE_CONCRETE.defaultBlockState(), LIGHT_GRAY_CONCRETE.defaultBlockState(), POLISHED_ANDESITE.defaultBlockState()};

    private static BlockState[] nine(Block... blocks) {
        BlockState[] nine = new BlockState[9];
        for (int i = 0; i < 9; i++) nine[i] = blocks[i] instanceof SlabBlock ? doubled(blocks[i]) : blocks[i].defaultBlockState();
        return nine;
    }

    private static BlockState doubled(Block slab) { return slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE); }

    private final CityPlan.Looks looks;
    private final BlockState[] unders;
    private final long seed;
    private final int level, voxel;
    /** Whether yards are paved rather than green there, whether streets lie in a grid, and whether it hardly rains. */
    private final boolean bare, grid, dry;
    /** What the old streets of a town are laid with, or null. */
    private final Piece old;
    private final Piece tree;
    /** {@link #MIXED} for paved spots, fewer where few roofs are dark. */
    private final int mixed;
    /** The middles of the quarters round this column, x and z in turn, or NaN until they are wanted. */
    private final int firstX, firstZ, wide;
    private final double[] middles;
    /** The quarter last asked about, and how its grid lies. */
    private int turned = -1;
    private long quarter;
    private double cos, sin;
    /** The far column last asked about, and the order of its nine kinds. */
    private int columnX = Integer.MIN_VALUE, columnZ, times, plus;

    /** @param x0 the first block of the far column this is for, as {@code z0} */
    CityGrain(CityPlan.Looks looks, double latitude, boolean dry, long seed, int level, int x0, int z0) {
        this.looks = looks;
        unders = CityFront.unders(looks.fronts());
        this.seed = seed;
        this.level = level;
        voxel = Math.max(CELL, 1 << level);
        bare = CityPlots.bare(looks.country());
        old = !CityStreets.setts(looks.country()) ? null : CityStreets.bricks(looks.country(), latitude) ? CLINKER : SETTS;
        this.dry = dry;
        tree = new Piece((dry ? ACACIA_LEAVES : Math.abs(latitude) < 23.5 ? JUNGLE_LEAVES : OAK_LEAVES).defaultBlockState(), DIRT.defaultBlockState(), false);
        grid = looks.roofs() == CityRoofKit.AMERICAN;
        CityRoofKit kit = looks.roofs();
        double dark = 0;
        for (CityRoofKit.Tile tile : kit.tiles()) if (ALIKE.get(tile.full()) == ASPHALT) dark += kit.houses() / 100.0 / kit.tiles().length;
        for (Block flat : kit.flats()) if (ALIKE.get(flat) == ASPHALT) dark += (1 - kit.houses() / 100.0) / kit.flats().length;
        mixed = (int) (MIXED * Math.min(1, 2 * dark));
        int width = 16 << level;
        firstX = Math.floorDiv(x0 - voxel, QUARTER) - 1;
        firstZ = Math.floorDiv(z0 - voxel, QUARTER) - 1;
        wide = (width + 2 * voxel) / QUARTER + 4;
        middles = level > STREETS ? null : new double[2 * wide * wide];
        if (middles != null) java.util.Arrays.fill(middles, Double.NaN);
    }

    /**
     * @param lift   blocks from the ground to the roofs round here
     * @param own    whether the land cover has the place itself as built up, and not as the trees or grass between houses
     * @param around how many of the eight places round it are
     * @param tower  whether the place is on one of its towers, which leave no room for anything else
     * @return null for what the land itself shows there
     */
    @Nullable Piece at(int x, int z, int lift, boolean own, int around, boolean tower) {
        int vx = x >> level, vz = z >> level;
        Piece piece = piece(x, z, lift, own, around, tower);
        if (piece == null) return null;
        // Which of nine, in another order for each far column, as a pattern would show otherwise.
        if (vx >> 4 != columnX || vz >> 4 != columnZ) {
            long column = mix(columnX = vx >> 4, columnZ = vz >> 4, SALT_SPOT);
            times = TURNS[(int) (column & 3)];
            plus = (int) (column >>> 8 & 255);
        }
        int nine = ((Math.floorMod(vx, 3) + 3 * Math.floorMod(vz, 3)) * times + plus) % 9;
        Block top = piece.top.getBlock();
        if (piece == LAWN) return nine < 4 ? LAWN : nine < 7 ? MOSS : SHADE;
        if (piece == DUST) {
            // One thing for a neighbourhood, and another for some.
            long tone = mix(Math.floorDiv(x, CityPlots.ALIKE), Math.floorDiv(z, CityPlots.ALIKE), SALT_TONE);
            return new Piece(YARDS[Math.max(0, (int) (tone & 3) - 1)][nine], piece.under, false);
        }
        BlockState[] alike = ALIKE.get(top);
        if (alike != null) return new Piece(alike[nine], piece.under, piece.roof);
        return piece;
    }

    @Nullable private Piece piece(int x, int z, int lift, boolean own, int around, boolean tower) {
        boolean shaft = own && tower && lift >= TOWERS;
        double close = around / 8.0, open = 1 - close, tall = Math.clamp((lift - 9) / 12.0, 0, 1), high = Math.clamp((lift - 20) / 20.0, 0, 1);
        double roof, street, yard, paved = 0;
        if (own) {
            roof = grid ? .17 + .06 * close : bare ? .29 + .18 * close : .17 + .23 * close;
            roof += tall * (.55 - .17 * high - roof);
            street = old != null ? .09 : grid ? .16 - .05 * close : .09 + (bare ? dry ? .12 : .07 : .05) * close;
            yard = (grid ? .57 - (dry ? .1 : .4) * close : bare ? .01 + .42 * open * open : .12 + .45 * open) * (1 - .8 * tall) * (dry && level > STREETS ? .75 : 1);
        } else {
            roof = grid ? .14 : bare ? .08 + .12 * close : .04 + .13 * close;
            street = .03 + .05 * close;
            paved = grid ? .15 : .04 + .12 * close;
            yard = grid ? .45 : .2 + .2 * close;
        }
        int wide = own && level <= STREETS ? street(x, z, street) : 0;
        // How much of a district the streets that show as lines take up. The rest is strewn.
        double lines = !own || level > STREETS ? 0 : level == WIDE ? Math.min(street, .05) : street;
        if (shaft && wide < 2) return tower(x, z);
        if (wide > 0) return (wide == 2 ? STREET : tall > .5 ? PAVING : old != null ? old : LANE);
        int cx = x >> Math.max(SHIFT, level), cz = z >> Math.max(SHIFT, level);
        long roll = mix(cx, cz, SALT_SPOT);
        // Evenly strewn rather than by chance, which would leave clusters of one kind.
        double spot = strewn(cx * .7548776662466927 + cz * .5698402909980532, roll) * (1 - lines);
        if (spot < roof) return lift >= TOWERS ? tower(x, z) : roof(x, z, lift, roll);
        if (spot < roof + yard) return dry && (roll & 127) >= 25 ? DUST : (roll >>> 40 & 127) < TREES ? tree : LAWN;
        if (!own) return spot > 1 - street ? STREET : spot > 1 - street - paved ? PAVING : null;
        // Half street and half pavement, which is what a voxel wider than both shows.
        if (spot > 1 - lines - 2 * (street - lines)) return BLEND;
        return old != null && strewn(cx * .6180339887498949 + cz * .4142135623730951, roll >>> 20) < .35 ? old : (roll >>> 50 & 127) < mixed ? BLEND : PAVING;
    }

    private static double strewn(double at, long roll) {
        at += ((roll & 1023) / 1024.0 - .5) * .5;
        return at - Math.floor(at);
    }

    /** One look for each lot, which is as large as a tower. */
    private Piece tower(int x, int z) {
        long lot = mix(x >> 5, z >> 5, SALT_TONE);
        Block[] flats = looks.roofs().flats();
        Block top = flats[(int) (lot >>> 8 & 255) % flats.length];
        if (top == CALCITE) top = DIORITE;
        else if ((lot >>> 20 & 127) < MIXED && ALIKE.get(top) == ASPHALT) top = TUFF;
        return new Piece(top.defaultBlockState(), SHAFTS[(int) (lot & 3)], true);
    }

    private Piece roof(int x, int z, int lift, long own) {
        CityRoofKit kit = looks.roofs();
        // By the same neighbourhoods as the houses themselves, so that a quarter of one color keeps it.
        long district = CityBuilding.mix(((long) Math.floorDiv(x, 96) << 32 ^ Math.floorDiv(z, 96) & 0xffffffffL) ^ seed);
        double roll = (own >>> 8 & 1023) / 10.24;
        boolean small = (own >>> 18 & 15) < (lift < 10 ? 14 : lift < 17 ? 8 : 2), pitched = roll < (small ? .84 * kit.houses() : .55 * kit.blocks());
        Block top = pitched ? CityRoofKit.pick(small ? kit.tiles() : kit.blockTiles(), district, own >>> 22).full() : CityRoofKit.pick(kit.flats(), district, own >>> 22);
        // A voxel is wider than a roof: what lies round a white one is gray, and round a dark one light.
        if (top == CALCITE) top = DIORITE;
        else if ((own >>> 50 & 127) < MIXED && ALIKE.get(top) == ASPHALT) top = TUFF;
        return new Piece(top.defaultBlockState(), unders[(small ? 1 : 5) + (int) (own >>> 30 & 3)], true);
    }

    /** 2 where a wide street runs over a voxel, 1 for one of those between the wide ones, 0 for none. */
    private int street(int x, int z, double share) {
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
        if (edge < voxel * (level < WIDE ? .5 : .36) && (level < WIDE || (mix((int) (mx + middles[next]), (int) (mz + middles[next + 1]), SALT_STREET) >>> 40 & 127) < 77)) return 2;
        if (level >= WIDE) return 0;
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
