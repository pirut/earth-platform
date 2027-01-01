package io.earthplatform.minecraft.cubic.earth;

import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * What the furniture of one home is made of. The map knows nothing of the inside of a house, so this is a rule: each part of the
 * world has its own woods, colours and worktops, large homes have finer ones, and within these every home rolls its own. All are
 * blocks of the plain game, none holds or gives anything worth taking.
 */
record CityDecor(Wood wood, Block wall, Block bed, Block rug, Block border, Block seat, Block counter, Block hood, Block curtain, Block picture,
                 Block plant, Block flowers, Block bush, Block tub, Block lamp, @Nullable Block hearth, Block tile, boolean modern) {
    /** One kind of wood for all the furniture of a home. */
    record Wood(Block planks, Block slab, Block stairs, Block door, Block fence, Block trapdoor, Block front) {}
    private static final Wood OAK = new Wood(OAK_PLANKS, OAK_SLAB, OAK_STAIRS, OAK_DOOR, OAK_FENCE, OAK_TRAPDOOR, STRIPPED_OAK_LOG);
    private static final Wood SPRUCE = new Wood(SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_DOOR, SPRUCE_FENCE, SPRUCE_TRAPDOOR, STRIPPED_SPRUCE_LOG);
    private static final Wood BIRCH = new Wood(BIRCH_PLANKS, BIRCH_SLAB, BIRCH_STAIRS, BIRCH_DOOR, BIRCH_FENCE, BIRCH_TRAPDOOR, STRIPPED_BIRCH_LOG);
    private static final Wood DARK_OAK = new Wood(DARK_OAK_PLANKS, DARK_OAK_SLAB, DARK_OAK_STAIRS, DARK_OAK_DOOR, DARK_OAK_FENCE, DARK_OAK_TRAPDOOR, STRIPPED_DARK_OAK_LOG);
    private static final Wood JUNGLE = new Wood(JUNGLE_PLANKS, JUNGLE_SLAB, JUNGLE_STAIRS, JUNGLE_DOOR, JUNGLE_FENCE, JUNGLE_TRAPDOOR, STRIPPED_JUNGLE_LOG);
    private static final Wood ACACIA = new Wood(ACACIA_PLANKS, ACACIA_SLAB, ACACIA_STAIRS, ACACIA_DOOR, ACACIA_FENCE, ACACIA_TRAPDOOR, STRIPPED_ACACIA_LOG);
    private static final Wood CHERRY = new Wood(CHERRY_PLANKS, CHERRY_SLAB, CHERRY_STAIRS, CHERRY_DOOR, CHERRY_FENCE, CHERRY_TRAPDOOR, STRIPPED_CHERRY_LOG);
    private static final Wood MANGROVE = new Wood(MANGROVE_PLANKS, MANGROVE_SLAB, MANGROVE_STAIRS, MANGROVE_DOOR, MANGROVE_FENCE, MANGROVE_TRAPDOOR, STRIPPED_MANGROVE_LOG);
    private static final Wood BAMBOO = new Wood(BAMBOO_PLANKS, BAMBOO_SLAB, BAMBOO_STAIRS, BAMBOO_DOOR, BAMBOO_FENCE, BAMBOO_TRAPDOOR, STRIPPED_BAMBOO_BLOCK);

    /** A colour for the bed, the rug, its border and the picture. */
    private record Colour(Block bed, Block rug, Block border, Block picture) {}
    private static final Colour RED = new Colour(RED_BED, RED_CARPET, YELLOW_CARPET, RED_WALL_BANNER);
    private static final Colour BLUE = new Colour(BLUE_BED, BLUE_CARPET, LIGHT_GRAY_CARPET, BLUE_WALL_BANNER);
    private static final Colour GREEN = new Colour(GREEN_BED, GREEN_CARPET, WHITE_CARPET, GREEN_WALL_BANNER);
    private static final Colour WHITE = new Colour(WHITE_BED, WHITE_CARPET, LIGHT_GRAY_CARPET, LIGHT_BLUE_WALL_BANNER);
    private static final Colour GRAY = new Colour(LIGHT_GRAY_BED, LIGHT_GRAY_CARPET, GRAY_CARPET, BLACK_WALL_BANNER);
    private static final Colour CYAN = new Colour(CYAN_BED, CYAN_CARPET, WHITE_CARPET, CYAN_WALL_BANNER);
    private static final Colour YELLOW = new Colour(YELLOW_BED, YELLOW_CARPET, ORANGE_CARPET, ORANGE_WALL_BANNER);
    private static final Colour BROWN = new Colour(BROWN_BED, BROWN_CARPET, YELLOW_CARPET, BROWN_WALL_BANNER);
    private static final Colour ORANGE = new Colour(ORANGE_BED, ORANGE_CARPET, RED_CARPET, YELLOW_WALL_BANNER);
    private static final Colour PURPLE = new Colour(PURPLE_BED, PURPLE_CARPET, MAGENTA_CARPET, PURPLE_WALL_BANNER);
    private static final Colour PINK = new Colour(PINK_BED, PINK_CARPET, WHITE_CARPET, PINK_WALL_BANNER);
    private static final Colour SKY = new Colour(LIGHT_BLUE_BED, LIGHT_BLUE_CARPET, WHITE_CARPET, WHITE_WALL_BANNER);

    /**
     * What homes have in one part of the world.
     *
     * @param plain    woods of most homes
     * @param fine     woods of large ones
     * @param hearths  what a chimney breast is made of, or null where it is too warm for one
     * @param curtains shutters of coloured wood that stand open beside the windows
     */
    private record Manner(Wood[] plain, Wood[] fine, Block[] walls, Colour[] colours, Block[] seats, Block[] counters, @Nullable Block[] hearths,
                          Block[] curtains, Block[] tiles, Block lamp) {}

    private static final Manner NORTH = new Manner(of(BIRCH, OAK, SPRUCE), of(OAK, DARK_OAK, BIRCH), of(WHITE_CONCRETE, WHITE_TERRACOTTA, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE),
            of(BLUE, WHITE, GRAY, CYAN, SKY, RED), of(DARK_PRISMARINE_STAIRS, SMOOTH_QUARTZ_STAIRS, BRICK_STAIRS, DEEPSLATE_TILE_STAIRS, WARPED_STAIRS),
            of(QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, SMOOTH_QUARTZ_STAIRS), of(BRICKS, STONE_BRICKS, CALCITE), of(BIRCH_TRAPDOOR, WARPED_TRAPDOOR, SPRUCE_TRAPDOOR),
            of(POLISHED_DIORITE, SMOOTH_STONE, CALCITE), LANTERN);
    private static final Manner CENTRE = new Manner(of(SPRUCE, OAK, BIRCH), of(DARK_OAK, SPRUCE, OAK), of(WHITE_TERRACOTTA, SMOOTH_SANDSTONE, WHITE_CONCRETE, BIRCH_PLANKS),
            of(RED, GREEN, BROWN, WHITE, BLUE, YELLOW), of(MANGROVE_STAIRS, BRICK_STAIRS, DARK_OAK_STAIRS, DARK_PRISMARINE_STAIRS, MUD_BRICK_STAIRS),
            of(POLISHED_GRANITE_STAIRS, STONE_BRICK_STAIRS, POLISHED_DIORITE_STAIRS, QUARTZ_STAIRS), of(STONE_BRICKS, BRICKS, POLISHED_ANDESITE),
            of(SPRUCE_TRAPDOOR, MANGROVE_TRAPDOOR, WARPED_TRAPDOOR, BIRCH_TRAPDOOR), of(POLISHED_DIORITE, POLISHED_ANDESITE, TERRACOTTA), LANTERN);
    private static final Manner BRITAIN = new Manner(of(OAK, SPRUCE, BIRCH), of(DARK_OAK, OAK, MANGROVE), of(SMOOTH_SANDSTONE, WHITE_TERRACOTTA, WHITE_CONCRETE, LIGHT_BLUE_TERRACOTTA),
            of(GREEN, RED, BLUE, PINK, GRAY, PURPLE), of(DARK_PRISMARINE_STAIRS, MANGROVE_STAIRS, CRIMSON_STAIRS, SANDSTONE_STAIRS, DEEPSLATE_TILE_STAIRS),
            of(POLISHED_ANDESITE_STAIRS, QUARTZ_STAIRS, POLISHED_GRANITE_STAIRS), of(BRICKS, STONE_BRICKS, POLISHED_BLACKSTONE),
            of(MANGROVE_TRAPDOOR, WARPED_TRAPDOOR, CRIMSON_TRAPDOOR, BAMBOO_TRAPDOOR), of(POLISHED_DIORITE, SMOOTH_STONE, TERRACOTTA), LANTERN);
    private static final Manner SOUTH = new Manner(of(OAK, JUNGLE, ACACIA), of(DARK_OAK, MANGROVE, OAK), of(WHITE_CONCRETE, YELLOW_TERRACOTTA, SMOOTH_SANDSTONE, WHITE_TERRACOTTA),
            of(ORANGE, YELLOW, BLUE, WHITE, RED, CYAN), of(SANDSTONE_STAIRS, RED_SANDSTONE_STAIRS, MUD_BRICK_STAIRS, PRISMARINE_STAIRS, SMOOTH_QUARTZ_STAIRS),
            of(SMOOTH_SANDSTONE_STAIRS, POLISHED_GRANITE_STAIRS, QUARTZ_STAIRS), of(CUT_SANDSTONE, BRICKS, CALCITE), of(WARPED_TRAPDOOR, JUNGLE_TRAPDOOR, BIRCH_TRAPDOOR, ACACIA_TRAPDOOR),
            of(TERRACOTTA, ORANGE_TERRACOTTA, SMOOTH_SANDSTONE), LANTERN);
    private static final Manner DRY = new Manner(of(ACACIA, JUNGLE, OAK), of(DARK_OAK, MANGROVE, ACACIA), of(SMOOTH_SANDSTONE, WHITE_TERRACOTTA, WHITE_CONCRETE, PACKED_MUD),
            of(RED, ORANGE, PURPLE, BLUE, YELLOW, GREEN), of(RED_SANDSTONE_STAIRS, CRIMSON_STAIRS, PURPUR_STAIRS, PRISMARINE_STAIRS, MUD_BRICK_STAIRS),
            of(SMOOTH_SANDSTONE_STAIRS, WAXED_CUT_COPPER_STAIRS, MUD_BRICK_STAIRS), null, of(ACACIA_TRAPDOOR, CRIMSON_TRAPDOOR, WARPED_TRAPDOOR, MANGROVE_TRAPDOOR),
            of(TERRACOTTA, CYAN_TERRACOTTA, SMOOTH_SANDSTONE), LANTERN);
    private static final Manner TROPICS = new Manner(of(BAMBOO, JUNGLE, OAK), of(JUNGLE, MANGROVE, DARK_OAK), of(WHITE_CONCRETE, WHITE_TERRACOTTA, BIRCH_PLANKS, SMOOTH_SANDSTONE),
            of(CYAN, GREEN, YELLOW, WHITE, SKY, ORANGE), of(BAMBOO_STAIRS, PRISMARINE_STAIRS, SMOOTH_QUARTZ_STAIRS, SANDSTONE_STAIRS, WARPED_STAIRS),
            of(QUARTZ_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_ANDESITE_STAIRS), null, of(BAMBOO_TRAPDOOR, JUNGLE_TRAPDOOR, WARPED_TRAPDOOR), of(SMOOTH_STONE, CALCITE, TERRACOTTA), LANTERN);
    private static final Manner AMERICA = new Manner(of(OAK, BIRCH, SPRUCE), of(DARK_OAK, OAK, CHERRY), of(WHITE_CONCRETE, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE, WHITE_TERRACOTTA),
            of(BLUE, GRAY, RED, WHITE, GREEN, SKY), of(DEEPSLATE_TILE_STAIRS, SANDSTONE_STAIRS, DARK_PRISMARINE_STAIRS, BRICK_STAIRS, MUD_BRICK_STAIRS),
            of(QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, POLISHED_DIORITE_STAIRS, SMOOTH_QUARTZ_STAIRS), of(BRICKS, STONE_BRICKS, CALCITE, POLISHED_DEEPSLATE),
            of(BIRCH_TRAPDOOR, MANGROVE_TRAPDOOR, DARK_OAK_TRAPDOOR, WARPED_TRAPDOOR), of(POLISHED_DIORITE, SMOOTH_STONE, CALCITE), LANTERN);
    private static final Manner EAST_ASIA = new Manner(of(BAMBOO, SPRUCE, BIRCH), of(CHERRY, DARK_OAK, SPRUCE), of(BIRCH_PLANKS, WHITE_CONCRETE, SMOOTH_SANDSTONE, WHITE_TERRACOTTA),
            of(WHITE, GRAY, GREEN, RED, CYAN, PINK), of(SPRUCE_STAIRS, BAMBOO_MOSAIC_STAIRS, DEEPSLATE_TILE_STAIRS, SMOOTH_QUARTZ_STAIRS, PRISMARINE_STAIRS),
            of(SMOOTH_QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, POLISHED_DIORITE_STAIRS), null, of(BIRCH_TRAPDOOR, BAMBOO_TRAPDOOR, CHERRY_TRAPDOOR), of(SMOOTH_STONE, POLISHED_ANDESITE, POLISHED_DIORITE),
            OCHRE_FROGLIGHT);

    private static final Map<CityFront.Kit, Manner> MANNERS = Map.ofEntries(Map.entry(CityFront.DUTCH, NORTH), Map.entry(CityFront.DANISH, NORTH), Map.entry(CityFront.NORDIC, NORTH),
            Map.entry(CityFront.GERMAN, CENTRE), Map.entry(CityFront.EASTERN, CENTRE), Map.entry(CityFront.FRENCH, CENTRE), Map.entry(CityFront.BRITISH, BRITAIN),
            Map.entry(CityFront.MEDITERRANEAN, SOUTH), Map.entry(CityFront.LATIN, SOUTH), Map.entry(CityFront.ANDEAN, SOUTH), Map.entry(CityFront.AFRICAN, DRY),
            Map.entry(CityFront.DESERT, DRY), Map.entry(CityFront.MOROCCAN, DRY), Map.entry(CityFront.INDIAN, DRY), Map.entry(CityFront.TROPICAL, TROPICS),
            Map.entry(CityFront.CHINESE, EAST_ASIA), Map.entry(CityFront.JAPANESE, EAST_ASIA), Map.entry(CityFront.AMERICAN, AMERICA), Map.entry(CityFront.AUSTRALIAN, AMERICA));

    private static final Block[] PLANTS = {POTTED_FERN, POTTED_AZALEA, POTTED_BAMBOO, POTTED_FLOWERING_AZALEA, POTTED_CACTUS, POTTED_OAK_SAPLING};
    private static final Block[] FLOWERS = {POTTED_CORNFLOWER, POTTED_OXEYE_DAISY, POTTED_POPPY, POTTED_RED_TULIP, POTTED_WHITE_TULIP, POTTED_PINK_TULIP, POTTED_ALLIUM, POTTED_DANDELION, POTTED_BLUE_ORCHID};
    private static final Block[] BUSHES = {AZALEA_LEAVES, FLOWERING_AZALEA_LEAVES, OAK_LEAVES, JUNGLE_LEAVES};
    private static final Block[] TUBS = {TERRACOTTA, PACKED_MUD, WHITE_CONCRETE, GRAY_CONCRETE};
    /** Square metres of floor on all storeys from which a home is a large one. */
    private static final double LARGE = 260;

    /**
     * @param fronts what fronts are like there, which goes by the country
     * @param floors square metres on all storeys
     * @param look   a number of the home's own
     */
    static CityDecor of(@Nullable CityFront.Kit fronts, double floors, long look) {
        Manner manner = fronts == null ? AMERICA : MANNERS.getOrDefault(fronts, AMERICA);
        boolean large = floors >= LARGE;
        Colour colour = pick(manner.colours, look, 1);
        Wood wood = pick(large ? manner.fine : manner.plain, look, 0);
        return new CityDecor(wood, pick(manner.walls, look, 2), colour.bed, colour.rug, colour.border, pick(manner.seats, look, 3), pick(manner.counters, look, 4),
                POLISHED_DEEPSLATE_STAIRS, pick(manner.curtains, look, 5), colour.picture, pick(PLANTS, look, 6), pick(FLOWERS, look, 7), pick(BUSHES, look, 8), pick(TUBS, look, 9),
                manner.lamp, manner.hearths == null ? null : pick(manner.hearths, look, 10), pick(manner.tiles, look, 11), large || (look >>> 60 & 1) == 0);
    }

    private static <T> T pick(T[] from, long look, int which) { return from[(int) Math.floorMod(CityBuilding.mix(look + which * 0x9E3779B97F4A7C15L), (long) from.length)]; }
    @SafeVarargs private static <T> T[] of(T... all) { return all; }
}
