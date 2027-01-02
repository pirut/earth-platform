package io.earthplatform.minecraft.cubic.earth;

import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * What the furniture of one home is made of. The map knows nothing of the inside of a house, so this is a rule: each part of the
 * world has its own woods, colours and worktops, large homes have finer ones, and within these every home rolls its own. All are
 * blocks of the plain game, none holds or gives anything worth taking. The seats are grey, beige or dark, the bed, the rug and
 * the picture share one colour, and the curtains are of wood without a pattern, so that the room is what one sees and not the blocks.
 */
record CityDecor(Wood wood, Block wall, Block bed, Block rug, Block border, Block seat, Block counter, Block hood, Block curtain, Block picture,
                 Block plant, Block flowers, Block bush, Block tub, Block lamp, @Nullable Block hearth, Block tile, @Nullable Block upstairs, boolean modern) {
    /** One kind of wood for all the furniture of a home. */
    record Wood(Block planks, Block slab, Block stairs, Block door, Block fence, Block trapdoor, Block front) {
        /** Boards of this or a lighter kind, for a floor that is the ceiling of the flat below. */
        Block light() { return planks == OAK_PLANKS || planks == BAMBOO_PLANKS ? planks : BIRCH_PLANKS; }
    }
    private static final Wood OAK = new Wood(OAK_PLANKS, OAK_SLAB, OAK_STAIRS, OAK_DOOR, OAK_FENCE, OAK_TRAPDOOR, STRIPPED_OAK_LOG);
    private static final Wood SPRUCE = new Wood(SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_DOOR, SPRUCE_FENCE, SPRUCE_TRAPDOOR, STRIPPED_SPRUCE_LOG);
    private static final Wood BIRCH = new Wood(BIRCH_PLANKS, BIRCH_SLAB, BIRCH_STAIRS, BIRCH_DOOR, BIRCH_FENCE, BIRCH_TRAPDOOR, STRIPPED_BIRCH_LOG);
    private static final Wood DARK_OAK = new Wood(DARK_OAK_PLANKS, DARK_OAK_SLAB, DARK_OAK_STAIRS, DARK_OAK_DOOR, DARK_OAK_FENCE, DARK_OAK_TRAPDOOR, STRIPPED_DARK_OAK_LOG);
    private static final Wood JUNGLE = new Wood(JUNGLE_PLANKS, JUNGLE_SLAB, JUNGLE_STAIRS, JUNGLE_DOOR, JUNGLE_FENCE, JUNGLE_TRAPDOOR, STRIPPED_JUNGLE_LOG);
    private static final Wood ACACIA = new Wood(ACACIA_PLANKS, ACACIA_SLAB, ACACIA_STAIRS, ACACIA_DOOR, ACACIA_FENCE, ACACIA_TRAPDOOR, STRIPPED_ACACIA_LOG);
    private static final Wood MANGROVE = new Wood(MANGROVE_PLANKS, MANGROVE_SLAB, MANGROVE_STAIRS, MANGROVE_DOOR, MANGROVE_FENCE, MANGROVE_TRAPDOOR, STRIPPED_MANGROVE_LOG);
    private static final Wood BAMBOO = new Wood(BAMBOO_PLANKS, BAMBOO_SLAB, BAMBOO_STAIRS, BAMBOO_DOOR, BAMBOO_FENCE, BAMBOO_TRAPDOOR, STRIPPED_BAMBOO_BLOCK);

    /** A colour for the bed, the rug, its border and the picture. */
    private record Colour(Block bed, Block rug, Block border, Block picture) {}
    private static final Colour RED = new Colour(RED_BED, RED_CARPET, LIGHT_GRAY_CARPET, RED_WALL_BANNER);
    private static final Colour BLUE = new Colour(BLUE_BED, BLUE_CARPET, LIGHT_GRAY_CARPET, BLUE_WALL_BANNER);
    private static final Colour GREEN = new Colour(GREEN_BED, GREEN_CARPET, WHITE_CARPET, GREEN_WALL_BANNER);
    private static final Colour WHITE = new Colour(LIGHT_BLUE_BED, WHITE_CARPET, LIGHT_GRAY_CARPET, LIGHT_BLUE_WALL_BANNER);
    private static final Colour GRAY = new Colour(CYAN_BED, LIGHT_GRAY_CARPET, GRAY_CARPET, CYAN_WALL_BANNER);
    private static final Colour CYAN = new Colour(CYAN_BED, CYAN_CARPET, WHITE_CARPET, CYAN_WALL_BANNER);
    private static final Colour YELLOW = new Colour(YELLOW_BED, YELLOW_CARPET, WHITE_CARPET, YELLOW_WALL_BANNER);
    private static final Colour BROWN = new Colour(BROWN_BED, BROWN_CARPET, WHITE_CARPET, BROWN_WALL_BANNER);
    private static final Colour ORANGE = new Colour(ORANGE_BED, ORANGE_CARPET, WHITE_CARPET, ORANGE_WALL_BANNER);
    private static final Colour PURPLE = new Colour(PURPLE_BED, PURPLE_CARPET, LIGHT_GRAY_CARPET, PURPLE_WALL_BANNER);
    private static final Colour PINK = new Colour(PINK_BED, PINK_CARPET, WHITE_CARPET, PINK_WALL_BANNER);
    private static final Colour SKY = new Colour(LIGHT_BLUE_BED, LIGHT_BLUE_CARPET, WHITE_CARPET, LIGHT_BLUE_WALL_BANNER);

    /**
     * What homes have in one part of the world.
     *
     * @param plain    woods of most homes
     * @param fine     woods of large ones
     * @param hearths  what a chimney breast is made of, or null where it is too warm for one
     * @param lamp     what lights homes of today
     */
    private record Manner(Wood[] plain, Wood[] fine, Block[] walls, Colour[] colours, Block[] seats, Block[] counters, @Nullable Block[] hearths,
                          Block[] tiles, Block lamp) {}

    private static final Manner NORTH = new Manner(of(BIRCH, OAK, SPRUCE), of(OAK, DARK_OAK, BIRCH), of(WHITE_CONCRETE, WHITE_TERRACOTTA, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE),
            of(BLUE, WHITE, GRAY, CYAN, SKY, RED), of(POLISHED_ANDESITE_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_DEEPSLATE_STAIRS, POLISHED_TUFF_STAIRS),
            of(QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, SMOOTH_QUARTZ_STAIRS), of(BRICKS, STONE_BRICKS, CALCITE),
            of(POLISHED_DIORITE, SMOOTH_STONE, CALCITE), END_ROD);
    private static final Manner CENTRE = new Manner(of(SPRUCE, OAK, BIRCH), of(DARK_OAK, SPRUCE, OAK), of(WHITE_TERRACOTTA, SMOOTH_SANDSTONE, WHITE_CONCRETE, BIRCH_PLANKS),
            of(RED, GREEN, BROWN, WHITE, BLUE, YELLOW), of(POLISHED_ANDESITE_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_DEEPSLATE_STAIRS, DARK_OAK_STAIRS),
            of(POLISHED_GRANITE_STAIRS, STONE_BRICK_STAIRS, POLISHED_DIORITE_STAIRS, QUARTZ_STAIRS), of(STONE_BRICKS, BRICKS, POLISHED_ANDESITE), of(POLISHED_DIORITE, POLISHED_ANDESITE, TERRACOTTA), END_ROD);
    private static final Manner BRITAIN = new Manner(of(OAK, SPRUCE, BIRCH), of(DARK_OAK, OAK, MANGROVE), of(SMOOTH_SANDSTONE, WHITE_TERRACOTTA, WHITE_CONCRETE, LIGHT_BLUE_TERRACOTTA),
            of(GREEN, RED, BLUE, PINK, GRAY, PURPLE), of(POLISHED_DEEPSLATE_STAIRS, SMOOTH_SANDSTONE_STAIRS, DARK_OAK_STAIRS, POLISHED_ANDESITE_STAIRS),
            of(POLISHED_ANDESITE_STAIRS, QUARTZ_STAIRS, POLISHED_GRANITE_STAIRS), of(BRICKS, STONE_BRICKS, POLISHED_BLACKSTONE), of(POLISHED_DIORITE, SMOOTH_STONE, TERRACOTTA), END_ROD);
    private static final Manner SOUTH = new Manner(of(OAK, JUNGLE, ACACIA), of(DARK_OAK, MANGROVE, OAK), of(WHITE_CONCRETE, YELLOW_TERRACOTTA, SMOOTH_SANDSTONE, WHITE_TERRACOTTA),
            of(ORANGE, YELLOW, BLUE, WHITE, RED, CYAN), of(SMOOTH_SANDSTONE_STAIRS, POLISHED_GRANITE_STAIRS, POLISHED_ANDESITE_STAIRS, DARK_OAK_STAIRS),
            of(SMOOTH_SANDSTONE_STAIRS, POLISHED_GRANITE_STAIRS, QUARTZ_STAIRS), of(CUT_SANDSTONE, BRICKS, CALCITE),
            of(TERRACOTTA, ORANGE_TERRACOTTA, SMOOTH_SANDSTONE), END_ROD);
    private static final Manner DRY = new Manner(of(ACACIA, JUNGLE, OAK), of(DARK_OAK, MANGROVE, ACACIA), of(SMOOTH_SANDSTONE, WHITE_TERRACOTTA, WHITE_CONCRETE, PACKED_MUD),
            of(RED, ORANGE, PURPLE, BLUE, YELLOW, GREEN), of(SMOOTH_SANDSTONE_STAIRS, POLISHED_GRANITE_STAIRS, MUD_BRICK_STAIRS, DARK_OAK_STAIRS),
            of(SMOOTH_SANDSTONE_STAIRS, WAXED_CUT_COPPER_STAIRS, MUD_BRICK_STAIRS), null,
            of(TERRACOTTA, CYAN_TERRACOTTA, SMOOTH_SANDSTONE), END_ROD);
    private static final Manner TROPICS = new Manner(of(BAMBOO, JUNGLE, OAK), of(JUNGLE, MANGROVE, DARK_OAK), of(WHITE_CONCRETE, WHITE_TERRACOTTA, BIRCH_PLANKS, SMOOTH_SANDSTONE),
            of(CYAN, GREEN, YELLOW, WHITE, SKY, ORANGE), of(BAMBOO_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_ANDESITE_STAIRS, JUNGLE_STAIRS),
            of(QUARTZ_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_ANDESITE_STAIRS), null, of(SMOOTH_STONE, CALCITE, TERRACOTTA), END_ROD);
    private static final Manner AMERICA = new Manner(of(OAK, BIRCH, SPRUCE), of(DARK_OAK, OAK, BIRCH), of(WHITE_CONCRETE, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE),
            of(BLUE, GRAY, RED, WHITE, GREEN, SKY), of(POLISHED_ANDESITE_STAIRS, SMOOTH_SANDSTONE_STAIRS, POLISHED_DEEPSLATE_STAIRS, DARK_OAK_STAIRS, POLISHED_TUFF_STAIRS),
            of(QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, POLISHED_DIORITE_STAIRS, SMOOTH_QUARTZ_STAIRS), of(BRICKS, STONE_BRICKS, CALCITE, POLISHED_DEEPSLATE), of(POLISHED_DIORITE, SMOOTH_STONE, CALCITE), END_ROD);
    private static final Manner EAST_ASIA = new Manner(of(BAMBOO, SPRUCE, BIRCH), of(BIRCH, DARK_OAK, SPRUCE), of(BIRCH_PLANKS, WHITE_CONCRETE, SMOOTH_SANDSTONE, WHITE_TERRACOTTA),
            of(WHITE, GRAY, GREEN, RED, CYAN, PINK), of(SPRUCE_STAIRS, POLISHED_ANDESITE_STAIRS, POLISHED_DEEPSLATE_STAIRS, SMOOTH_SANDSTONE_STAIRS),
            of(SMOOTH_QUARTZ_STAIRS, POLISHED_ANDESITE_STAIRS, POLISHED_DIORITE_STAIRS), null, of(SMOOTH_STONE, POLISHED_ANDESITE, POLISHED_DIORITE),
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
     * @param farm   whether it is an old house by itself out in the fields, which has lanterns and open shelves
     */
    static CityDecor of(@Nullable CityFront.Kit fronts, double floors, long look, boolean farm) {
        Manner manner = fronts == null ? AMERICA : MANNERS.getOrDefault(fronts, AMERICA);
        // Houses there are much the same, out in the fields or not.
        if (manner == EAST_ASIA) farm = false;
        boolean large = floors >= LARGE;
        Colour colour = pick(manner.colours, look, 1);
        Wood wood = pick(large ? manner.fine : manner.plain, look, 0);
        return new CityDecor(wood, pick(manner.walls, look, 2), colour.bed, colour.rug, colour.border, pick(manner.seats, look, 3), pick(manner.counters, look, 4),
                POLISHED_DEEPSLATE_STAIRS, curtain(wood), colour.picture, pick(PLANTS, look, 6), pick(FLOWERS, look, 7), pick(BUSHES, look, 8), pick(TUBS, look, 9),
                farm ? LANTERN : manner.lamp, manner.hearths == null ? null : pick(manner.hearths, look, 10), pick(manner.tiles, look, 11),
                // Bedrooms have a fitted carpet, and so the rooms under them a white ceiling.
                manner == AMERICA && !farm ? WHITE_WOOL : null, !farm);
    }

    /** Plain wood near the colour of the furniture. */
    private static Block curtain(Wood wood) {
        return wood == BIRCH || wood == BAMBOO || wood == OAK ? BIRCH_TRAPDOOR : wood == DARK_OAK || wood == MANGROVE ? DARK_OAK_TRAPDOOR : SPRUCE_TRAPDOOR;
    }

    private static <T> T pick(T[] from, long look, int which) { return from[(int) Math.floorMod(CityBuilding.mix(look + which * 0x9E3779B97F4A7C15L), (long) from.length)]; }
    @SafeVarargs private static <T> T[] of(T... all) { return all; }
}
