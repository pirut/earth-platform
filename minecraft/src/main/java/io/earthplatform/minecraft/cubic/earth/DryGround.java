package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.earth.MountainGround.Noise;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Relief v3's bare ground in dry country, by the rock of the place: dark brown varnish on old lava, grey or warm granite, and between the hills
 * plains of gravel and grit, with sand only where a place is bright from orbit or a hollow gathers it. Every mark is drawn in clumps a few
 * blocks across at least, and by place alone, so near and far show the same.
 */
final class DryGround {
    private DryGround() {}

    private static final BlockState BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), BROWN = Blocks.BROWN_TERRACOTTA.defaultBlockState(), COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState(),
            TUFF = Blocks.TUFF.defaultBlockState(), DRIPSTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState(), PACKED_MUD = Blocks.PACKED_MUD.defaultBlockState(), GRANITE = Blocks.GRANITE.defaultBlockState(),
            STONE = Blocks.STONE.defaultBlockState(), ANDESITE = Blocks.ANDESITE.defaultBlockState(), GRAVEL = Blocks.GRAVEL.defaultBlockState(), DUSTY = Blocks.LIGHT_GRAY_TERRACOTTA.defaultBlockState(),
            TERRACOTTA = Blocks.TERRACOTTA.defaultBlockState(), ORANGE = Blocks.ORANGE_TERRACOTTA.defaultBlockState(), SAND = Blocks.SAND.defaultBlockState(), PINK = Blocks.WHITE_TERRACOTTA.defaultBlockState(), RED_SAND = Blocks.RED_SAND.defaultBlockState();

    /** Rise per run from which a hillside shows its rock in patches, and from which it is all rock. */
    static final double ROCKY = 0.14, ROCK = 0.36;

    /** How bright a plain is from orbit from where some of it is sand, and where nearly all is. */
    private static final double STONY = 112, SANDY = 146;

    /** Whether a hillside shows its rock at a column, rather than the grit that lies on gentler ground. */
    static boolean rocky(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - ROCKY) / (ROCK - ROCKY);
        if (share <= 0 || share >= 1) return share >= 1;
        double wide = MountainGround.mark(42, voxel), clump = MountainGround.mark(9, voxel);
        return 0.5 + 0.55 * noise.at(x / wide + 63.9, z / wide - 18.4) + 0.2 * noise.at(x / clump - 31.2, z / clump + 77.7) < share;
    }

    /** A tone from about 0, the darkest, to 1: long streaks down the slope over broad stretches, brighter where the land is from orbit. */
    private static double tone(Noise noise, int x, int z, double fallX, double fallZ, double light, int voxel) {
        double wide = MountainGround.mark(95, voxel), run = MountainGround.streak(noise, x + 377.1, z - 912.4, fallX, fallZ, 17, 130, voxel);
        return 0.44 + 0.26 * run + 0.22 * noise.at(x / wide - 52.6, z / wide + 9.3) + Mth.clamp((light - 95) / 130, -0.15, 0.3);
    }

    /**
     * The rock of a hillside that has no beds: dark brown with varnish where it is old lava, or any dark rock with a warm cast; grey, or warm
     * and speckled, where it is granite or gneiss.
     *
     * @param warm how red the ground is from orbit, as {@link DryMaps#red} has it
     */
    static BlockState massive(Noise noise, int kind, int x, int z, double fallX, double fallZ, double light, double warm, int voxel) {
        double tone = tone(noise, x, z, fallX, fallZ, light, voxel);
        boolean grey = kind != DryMaps.VOLCANIC && warm < 0.08;
        if (grey) return tone < 0.24 ? TUFF : tone < 0.52 ? ANDESITE : tone < 0.78 ? STONE : DUSTY;
        if (kind == DryMaps.PLUTONIC && light >= 104) return tone < 0.3 ? TUFF : tone < 0.56 ? DUSTY : tone < 0.84 ? GRANITE : DRIPSTONE;
        if (kind == DryMaps.METAMORPHIC) tone += 0.1;
        return tone < 0.1 ? BASALT : tone < 0.36 ? BROWN : tone < 0.58 ? COARSE_DIRT : tone < 0.68 ? TUFF : tone < 0.92 ? DRIPSTONE : PACKED_MUD;
    }

    /**
     * What a face of a rock shows from the side: a rock the generator draws all the way down a wall, or stone.
     */
    static BlockState side(BlockState top) {
        if (top == COARSE_DIRT || top == BROWN) return BROWN;
        if (top == PACKED_MUD || top == GRANITE || top == DRIPSTONE || top == DUSTY) return DUSTY;
        if (top == TUFF || top == ANDESITE || top == STONE || top == GRAVEL) return STONE;
        return top;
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
     * The sand of a place by how red the land is from orbit: pale in most deserts; pale, pink and orange in small drifts where it has a red cast or
     * its rock is red, as in Wadi Rum and on the Namib's dunes near the coast; rust where it is as red as the dunes of Sossusvlei; and the deep red earth of
     * Australia's centre, duller than any sand.
     */
    static BlockState sandOf(Noise noise, boolean redRock, int x, int z, double red, int voxel) {
        // Sand between red rocks is made of them.
        double share = Math.max((red - 0.2) / 0.28, redRock ? 0.33 : 0);
        // A few red grains in a hundred are no colour but single wrong blocks.
        if (share < 0.12) return SAND;
        double clump = MountainGround.mark(4, voxel), wide = MountainGround.mark(60, voxel);
        if (share < 1) {
            double lie = 0.5 + 0.72 * noise.at(x / clump + 57.1, z / clump - 23.9) + 0.25 * noise.at(x / wide - 33.5, z / wide + 81.2), rust = Math.pow(share, 1.3);
            if (lie >= rust) return lie < rust + 1.2 * share * (1 - share) ? PINK : SAND;
        }
        double earth = Mth.clamp((red - 0.68) / 0.16, 0, 1) * 0.5;
        if (earth <= 0) return RED_SAND;
        clump = MountainGround.mark(5, voxel);
        double lie = 0.5 + 0.42 * noise.at(x / clump - 12.7, z / clump + 48.2) + 0.22 * noise.at(x / wide + 71.9, z / wide - 5.3);
        return lie >= earth ? RED_SAND : lie < 0.42 * earth ? TERRACOTTA : ORANGE;
    }

    /** Metres a wash, a valley floor or the foot of a slope lies under the ground round it from where sand gathers in it, and where it gathers most. */
    private static final double SHALLOW = 4, DEEP = 20;

    /** How much of a hollow is sand, 0 to 0.6: more the deeper it lies, and none on a slope steep enough to show rock. Gravel and clay lie between it. */
    static double gathered(double depth, double slope) {
        return 0.6 * Mth.clamp((depth - SHALLOW) / (DEEP - SHALLOW), 0, 1) * Mth.clamp((ROCKY - slope) / 0.06, 0, 1);
    }

    /** Whether a column of a plain is sand: thicker and thinner over a few hundred metres, in clumps a few blocks across, so that no stretch of it has an outline. */
    static boolean sand(Noise noise, int x, int z, double sandy, int voxel) {
        // A few clumps in a hundred are no sand but specks.
        sandy = (sandy - 0.12) / 0.88;
        if (sandy <= 0 || sandy >= 1) return sandy >= 1;
        double ux = x / 380.0 + 0.8 * noise.at(x / 900.0 - 2.1, z / 900.0 + 6.6), uz = z / 380.0 + 0.8 * noise.at(x / 900.0 + 9.4, z / 900.0 - 3.8), clump = MountainGround.mark(5, voxel);
        return 0.5 + 0.24 * noise.at(ux + 7.7, uz - 19.3) + 0.14 * noise.at(x / 60.0 - 3.9, z / 60.0 + 4.4) + 0.5 * noise.at(x / clump - 88.3, z / clump + 15.8) < sandy;
    }

    /** The ground of a stony plain: clay and grit under gravel, browner where the land is dark from orbit and redder where its rock is red. */
    static BlockState stony(Noise noise, int kind, int x, int z, double light, int voxel) {
        double clump = MountainGround.mark(7, voxel), wide = MountainGround.mark(70, voxel);
        double lie = 0.62 * noise.at(x / clump + 21.4, z / clump - 66.1) + 0.55 * noise.at(x / wide - 8.2, z / wide + 35.9) + Mth.clamp((light - 102) / 75, -0.25, 0.4);
        if (kind == DryMaps.RED) return lie < -0.3 ? COARSE_DIRT : lie < 0.12 ? TERRACOTTA : lie < 0.5 ? PACKED_MUD : GRANITE;
        // Chalk and lime dust, white where the land is brightest.
        if (kind == DryMaps.PALE && light > 118) return lie < 0.05 ? PACKED_MUD : lie < 0.3 ? DUSTY : PINK;
        return lie < -0.12 ? COARSE_DIRT : lie < 0.3 ? PACKED_MUD : lie < 0.5 ? DRIPSTONE : GRAVEL;
    }
}
