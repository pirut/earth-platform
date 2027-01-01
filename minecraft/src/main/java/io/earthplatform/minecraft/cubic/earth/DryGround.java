package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.MountainGround.Noise;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Relief v3's bare ground in dry country, by the rock of the place: dark brown varnish on old lava, grey or warm granite, and between the hills
 * plains of one quiet ground each, sand where a place is bright from orbit or a hollow gathers it and grit elsewhere. A second ground, close to
 * the first in brightness, lies on it in drifts tens of blocks across. Every mark has its own size and place, and a voxel too coarse for one shows
 * what most of it is made of, so a plain grows calmer with distance and never flickers.
 */
final class DryGround {
    private DryGround() {}

    private static final BlockState BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), BROWN = Blocks.BROWN_TERRACOTTA.defaultBlockState(), COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState(),
            TUFF = Blocks.TUFF.defaultBlockState(), DRIPSTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState(), PACKED_MUD = Blocks.PACKED_MUD.defaultBlockState(), GRANITE = Blocks.GRANITE.defaultBlockState(),
            STONE = Blocks.STONE.defaultBlockState(), ANDESITE = Blocks.ANDESITE.defaultBlockState(), GRAVEL = Blocks.GRAVEL.defaultBlockState(),
            DUSTY = Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(), TERRACOTTA = Blocks.TERRACOTTA.defaultBlockState(), ORANGE = Blocks.ORANGE_TERRACOTTA.defaultBlockState(), SAND = Blocks.SAND.defaultBlockState(), SANDSTONE = Blocks.SANDSTONE.defaultBlockState(),
            PINK = Blocks.WHITE_TERRACOTTA.defaultBlockState(), RED_SAND = Blocks.RED_SAND.defaultBlockState();

    /** Rise per run from which a hillside shows its rock in patches, and from which it is all rock. */
    static final double ROCKY = 0.14, ROCK = 0.36;

    /** How bright a plain is from orbit from where some of it is sand, and where nearly all is. */
    private static final double STONY = 112, SANDY = 146;

    /** How high the noise stands where a drift begins. */
    private static final double DRIFT = 0.5;

    /** How many of a thousand blocks of grit are single stones. */
    private static final int STONES = 6;

    /** A mark so many blocks wide, about -1 to 1. It fades from ten voxels across and is gone at five: a mark of a few voxels is a speck in the picture. */
    private static double mark(Noise noise, double x, double z, double wide, int voxel) {
        double kept = Mth.clamp(wide / voxel / 5 - 1, 0, 1);
        return kept > 0 ? kept * noise.at(x / wide, z / wide) : 0;
    }

    /** What one stretch of a plain has more of than the next, about -1 to 1: a kilometre or two across, with a wandering edge. */
    private static double stretch(Noise noise, double x, double z, int voxel) {
        return 0.85 * mark(noise, x + 7100, z - 3300, 2600, voxel) + 0.16 * mark(noise, x - 905, z + 441, 420, voxel) + 0.03 * mark(noise, x + 83, z + 29, 90, voxel) + 0.012 * mark(noise, x - 47, z + 66, 21, voxel);
    }

    /** Whether a plain's second ground lies at a column: in drifts 10 to 60 blocks across, more of them towards the foot of a slope, and none to be seen from afar. */
    static boolean drift(Noise noise, int x, int z, double slope, int voxel) {
        return 0.8 * mark(noise, x - 371, z + 1214, 46, voxel) + 0.28 * mark(noise, x + 655, z - 87, 17, voxel) + 0.1 * mark(noise, x - 23, z + 61, 10, voxel)
                > DRIFT - 1.6 * Mth.clamp(slope - 0.03, 0, ROCKY - 0.03);
    }

    /** Whether a column has a single stone on it. Only blocks do: in a voxel it is lost. */
    private static boolean stone(int x, int z, int voxel) {
        if (voxel > 1) return false;
        long h = (x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL) * 0xFF51AFD7ED558CCDL;
        return Math.floorMod(h ^ h >>> 33, 1000L) < STONES;
    }

    /** Whether a hillside shows its rock at a column, rather than the grit that lies on gentler ground. */
    static boolean rocky(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - ROCKY) / (ROCK - ROCKY);
        if (share <= 0 || share >= 1) return share >= 1;
        return 0.5 + 0.55 * mark(noise, x + 2683, z - 773, 42, voxel) + 0.14 * mark(noise, x - 281, z + 699, 9, voxel) < share;
    }

    /** A tone from about 0, the darkest, to 1: long streaks down the slope over broad stretches, brighter where the land is from orbit. Far levels have the middle tone alone. */
    private static double tone(Noise noise, int x, int z, double fallX, double fallZ, double light, int voxel) {
        double thin = MountainGround.kept(17, voxel), run = thin > 0 ? thin * MountainGround.streak(noise, x + 377.1, z - 912.4, fallX, fallZ, 17, 130, voxel) : 0;
        return 0.44 + 0.26 * run + 0.22 * mark(noise, x - 4997, z + 883.5, 95, 2 * voxel) + Mth.clamp((light - 95) / 130, -0.15, 0.3);
    }

    /**
     * The rock of a hillside that has no beds: dark brown with varnish where it is old lava, or any dark rock with a warm cast; grey, or warm
     * and speckled, where it is granite or gneiss.
     *
     * @param warm how red the ground is from orbit, as {@link DryMaps#red} has it
     */
    static BlockState massive(Noise noise, int kind, int x, int z, double fallX, double fallZ, double light, double warm, int voxel) {
        double tone = tone(noise, x, z, fallX, fallZ, light, voxel);
        boolean grey = !DryMaps.volcanic(kind) && warm < 0.08;
        if (grey) return tone < 0.24 ? TUFF : tone < 0.52 ? ANDESITE : tone < 0.78 ? STONE : DUSTY;
        if (kind == DryMaps.PLUTONIC && light >= 104) return tone < 0.3 ? TUFF : tone < 0.56 ? DUSTY : tone < 0.84 ? GRANITE : DRIPSTONE;
        if (kind == DryMaps.METAMORPHIC) tone += 0.1;
        return tone < 0.1 ? BASALT : tone < 0.36 ? BROWN : tone < 0.58 ? COARSE_DIRT : tone < 0.68 ? TUFF : tone < 0.92 ? DRIPSTONE : PACKED_MUD;
    }

    /**
     * What a face of a rock shows from the side: a rock the generator draws all the way down a wall, or stone.
     */
    static BlockState side(BlockState top) {
        // Never basalt: the walls of young lava are told by it.
        if (top == COARSE_DIRT || top == BROWN || top == BASALT) return BROWN;
        if (top == PACKED_MUD || top == GRANITE || top == DRIPSTONE || top == DUSTY) return DUSTY;
        if (top == TUFF || top == ANDESITE || top == STONE || top == GRAVEL) return STONE;
        if (top == SAND) return SANDSTONE;
        return top == RED_SAND ? Blocks.RED_SANDSTONE.defaultBlockState() : top;
    }

    /**
     * How much of a plain is sand, 0 to 1: by its brightness, for sand is brighter than gravel, varnished pebbles and clay; and all of a plain as
     * red as the Namib's dunes and Australia's sand plains are, which are darker. Limestone and chalk are as bright as sand themselves, so of their plains
     * never more than a third is.
     *
     * @param chalk whether the plain is bare limestone or chalk, with no loose ground mapped over it as in Arabia's sand seas
     */
    static double sandy(boolean chalk, double light, double red) {
        return Math.max(Mth.clamp((light - STONY) / (SANDY - STONY), 0, chalk ? 0.34 : 1), Mth.clamp((red - 0.34) / 0.12, 0, 1));
    }

    /**
     * The sand of a place by how red the land is from orbit: pale in most deserts; pinkish with pale drifts where it has a red cast or its rock is red,
     * as in Wadi Rum; rust where it is as red as the dunes of Sossusvlei; and in Australia's centre with drifts of deep red earth, duller than any sand.
     * A stretch of a plain has one of them, for pale sand and red mixed block by block flicker.
     */
    static BlockState sandOf(Noise noise, boolean redRock, int x, int z, double red, double slope, int voxel) {
        double share = (red - 0.2) / 0.28;
        if (share < 1) {
            // Sand between red rocks is made of them.
            double lie = Math.max(share, redRock ? 0.4 : 0) + 0.2 * stretch(noise, x + 5200, z, voxel);
            if (share < 0.12 && !redRock || lie < 0.12) return SAND;
            if (lie < 0.66) return drift(noise, x, z, slope, voxel) == (lie < 0.3) ? PINK : SAND;
        }
        return red > 0.68 && drift(noise, x, z, slope, voxel) ? ORANGE : RED_SAND;
    }

    /** Metres a wash, a valley floor or the foot of a slope lies under the ground round it from where sand gathers in it, and where it gathers most. */
    private static final double SHALLOW = 4, DEEP = 20;

    /** How much of a hollow is sand, 0 to 0.6: more the deeper it lies, and none on a slope steep enough to show rock. */
    static double gathered(double depth, double slope) {
        return 0.6 * Mth.clamp((depth - SHALLOW) / (DEEP - SHALLOW), 0, 1) * Mth.clamp((ROCKY - slope) / 0.06, 0, 1);
    }

    /** Whether a column of a plain is sand: whole stretches are and others not. Sand runs out in tongues at their edges, longer ones up the foot of a slope, where it would end in a line. */
    static boolean sand(Noise noise, int x, int z, double sandy, double slope, int voxel) {
        if (sandy <= 0 || sandy >= 1) return sandy >= 1;
        double ragged = 0.05 * mark(noise, x - 234, z + 264, 60, voxel) + 0.08 * mark(noise, x + 941, z + 77, 18, voxel) + 0.06 * mark(noise, x - 530, z + 95, 10, voxel);
        return 0.5 + 0.26 * stretch(noise, x, z, voxel) + Mth.clamp((slope - 0.07) / 0.05, 0.1, 1) * ragged < sandy;
    }

    /**
     * The ground of a stony plain: clay and grit, browner where the land is dark from orbit and redder where its rock is red, with a stone here and there.
     *
     * @param warm how red the ground is from orbit
     */
    static BlockState stony(Noise noise, int kind, int x, int z, double light, double warm, double slope, int voxel) {
        double lie = Mth.clamp((light - 102) / 75, -0.25, 0.4) + 0.3 * stretch(noise, x, z + 2900, voxel);
        boolean drift = drift(noise, x, z, slope, voxel), stone = !drift && stone(x, z, voxel);
        if (kind == DryMaps.RED) return lie < 0.2 ? drift ? GRANITE : stone ? COARSE_DIRT : TERRACOTTA : drift ? TERRACOTTA : stone ? GRAVEL : PACKED_MUD;
        // Limestone weathers to tan gravel where the land is dull, and to buff rock and sand where it is bright, as on the Najd at Riyadh. White is for the beds of its hillsides:
        // white and dusty terracotta are pinkish on a plain, and purple together. Lime with a warm cast is all tan, as the floor of the Atacama.
        if (kind == DryMaps.PALE && light > 118) {
            if (stretch(noise, x, z, voxel) < Mth.clamp((light - 143) / 30, -1, 0.5) && warm + 0.03 * stretch(noise, x - 2600, z + 1700, voxel) <= 0.045) return drift ? SAND : SANDSTONE;
            return drift ? DRIPSTONE : stone ? GRAVEL : PACKED_MUD;
        }
        if (lie < -0.16) return drift ? PACKED_MUD : stone ? TUFF : COARSE_DIRT;
        return stone ? GRAVEL : drift == (lie < 0.3) ? DRIPSTONE : PACKED_MUD;
    }

    /**
     * The ground between the shrubs of desert scrub: a stony plain's in blocks that a dead bush can stand on, which falls off packed mud, dripstone and sandstone.
     * Dusty terracotta is hardly to be told from the first two, and sand from the last.
     */
    static BlockState scrub(Noise noise, int kind, int x, int z, double light, double warm, double slope, int voxel) {
        BlockState top = stony(noise, kind, x, z, light, warm, slope, voxel);
        return top == SANDSTONE ? SAND : top == DRIPSTONE || top == PACKED_MUD ? DUSTY : top;
    }

    /** Whether a small drift of sand lies under desert scrub, of a kind that cacti grow on: about a fifth of the ground near by, and none to be seen from afar. */
    static boolean pocket(Noise noise, int x, int z, int voxel) { return drift(noise, x + 4170, z - 5230, 0.08, voxel); }

    /** Bare soil between the shrubs of a dry steppe: brown dirt with drifts of pale alkaline crust. */
    static BlockState soil(Noise noise, int x, int z, int voxel) { return drift(noise, x, z, 0.06, voxel) ? DUSTY : COARSE_DIRT; }
}
