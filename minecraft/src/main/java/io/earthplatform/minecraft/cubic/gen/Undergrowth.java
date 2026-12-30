package io.earthplatform.minecraft.cubic.gen;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What grows on a forest's floor in place of the biome's own grass and garden flowers. A column's {@code grass} and
 * {@code flowers} odds stay as they are; this says which plants stand there.
 *
 * @param ferns   percent of the green plants that are ferns; the rest is grass
 * @param tall    percent of the ferns and grass that stand two blocks tall
 * @param moss    percent of the green plants that are a carpet of moss
 * @param bloom   percent of the flower odds that really bear a flower
 * @param flowers the region's flowers, each in patches a few blocks across
 */
public record Undergrowth(int ferns, int tall, int moss, int bloom, BlockState... flowers) {
    /** Dripping southern beech and podocarp forest: ferns and moss, no flowers. */
    public static final Undergrowth SOUTHERN_RAINFOREST = of(72, 30, 12, 0);
    /** Lenga woods of Patagonia: thin, with a few yellow violets. */
    public static final Undergrowth LENGA = of(25, 8, 6, 25, Blocks.DANDELION);
    /** Snow gums over tussock grass, with a few snow daisies and billy buttons. */
    public static final Undergrowth SNOW_GUM = of(0, 45, 0, 35, Blocks.OXEYE_DAISY, Blocks.AZURE_BLUET, Blocks.DANDELION);
    /** Tall wet eucalypt forest: ferns. */
    public static final Undergrowth WET_GUM = of(60, 35, 0, 0);
    /** Dry gums over grass, with everlastings. */
    public static final Undergrowth DRY_GUM = of(0, 30, 0, 40, Blocks.DANDELION, Blocks.OXEYE_DAISY);
    /** Tropical rainforest: large ferns, and an orchid here and there. */
    public static final Undergrowth TROPICAL = of(65, 40, 0, 20, Blocks.BLUE_ORCHID);
    /** Tropical woods with a dry season: grass, hardly a flower. */
    public static final Undergrowth DRY_TROPICAL = of(15, 35, 0, 20, Blocks.DANDELION);
    /** Rainforest and old growth of the temperate north: sword ferns, moss, and a few white lilies. */
    public static final Undergrowth OLD_GROWTH = of(70, 35, 12, 25, Blocks.LILY_OF_THE_VALLEY);
    /** Taiga: small ferns, moss and small white flowers. */
    public static final Undergrowth BOREAL = of(45, 6, 15, 40, Blocks.LILY_OF_THE_VALLEY, Blocks.AZURE_BLUET);
    /** Broadleaf woods in spring: lily of the valley, wood anemones and ramsons. */
    public static final Undergrowth BROADLEAF = of(30, 12, 0, 60, Blocks.LILY_OF_THE_VALLEY, Blocks.AZURE_BLUET, Blocks.ALLIUM);
    /** Holm oak and pine woods of dry summers. */
    public static final Undergrowth MEDITERRANEAN = of(0, 15, 0, 50, Blocks.ALLIUM, Blocks.OXEYE_DAISY, Blocks.DANDELION);

    /** Trees standing apart over grass, as in longleaf pine flatwoods: grass, with asters and other small wild flowers. */
    public static final Undergrowth OPEN_WOODS = of(8, 30, 0, 35, Blocks.OXEYE_DAISY, Blocks.AZURE_BLUET, Blocks.ALLIUM);

    private static final BlockState FERN = Blocks.FERN.defaultBlockState(), LARGE_FERN = Blocks.LARGE_FERN.defaultBlockState(),
            SHORT_GRASS = Blocks.SHORT_GRASS.defaultBlockState(), TALL_GRASS = Blocks.TALL_GRASS.defaultBlockState(),
            MOSS_CARPET = Blocks.MOSS_CARPET.defaultBlockState();

    private static Undergrowth of(int ferns, int tall, int moss, int bloom, Block... flowers) {
        BlockState[] states = new BlockState[flowers.length];
        for (int i = 0; i < flowers.length; i++) {
            if (flowers[i] instanceof DoublePlantBlock) throw new IllegalArgumentException(flowers[i] + " is a garden's");
            states[i] = flowers[i].defaultBlockState();
        }
        return new Undergrowth(ferns, tall, moss, bloom, states);
    }

    /** A green plant from a column's own roll. */
    BlockState green(long roll) {
        int kind = (int) Math.floorMod(roll >>> 24, 100);
        if (kind < moss) return MOSS_CARPET;
        boolean high = Math.floorMod(roll >>> 34, 100) < tall;
        return Math.floorMod(roll >>> 14, 100) < ferns ? high ? LARGE_FERN : FERN : high ? TALL_GRASS : SHORT_GRASS;
    }

    /** A flower from a column's own roll and its patch's, or null where none opens. */
    @javax.annotation.Nullable BlockState flower(long roll, long patch) {
        if (flowers.length == 0 || Math.floorMod(roll >>> 24, 100) >= bloom) return null;
        return flowers[(int) Math.floorMod(patch >>> 8, flowers.length)];
    }
}
