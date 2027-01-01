package io.earthplatform.minecraft.cubic.earth;

import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The surface of glaciers, the bare soil of summer-dry country and open alpine turf, in worlds with relief v3. Materials only.
 *
 * <p>Everything is a function of the column and the ground round it, so it is the same in any order and across any
 * border. Marks never lie finer than a far voxel can show: they span several voxels while the share of the ground they
 * cover stays, so far terrain has the mean colour of the ground it stands for and does not speckle.
 */
final class MountainGround {
    private MountainGround() {}

    /** Smooth noise, about -1 to 1. */
    @FunctionalInterface interface Noise { double at(double x, double z); }

    private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState(), PALE_ICE = Blocks.CALCITE.defaultBlockState(),
            GREY_ICE = Blocks.DIORITE.defaultBlockState(), BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState(),
            GRAVEL = Blocks.GRAVEL.defaultBlockState(), ANDESITE = Blocks.ANDESITE.defaultBlockState(), TUFF = Blocks.TUFF.defaultBlockState(),
            BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), COARSE_DIRT = Blocks.COARSE_DIRT.defaultBlockState(),
            GRASS = Blocks.GRASS_BLOCK.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState(),
            MOSS = Blocks.MOSS_BLOCK.defaultBlockState(), PODZOL = Blocks.PODZOL.defaultBlockState(),
            DRIPSTONE = Blocks.DRIPSTONE_BLOCK.defaultBlockState(), DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();

    /** Directions, over half a turn, in which streaks are drawn; ground between two of them blends both. */
    private static final int DIRECTIONS = 16;
    private static final double[] COS = new double[DIRECTIONS], SIN = new double[DIRECTIONS];
    static {
        for (int k = 0; k < DIRECTIONS; k++) { COS[k] = Math.cos(Math.PI * k / DIRECTIONS); SIN[k] = Math.sin(Math.PI * k / DIRECTIONS); }
    }

    /** Voxels to a mark of far ground. Much fewer and neighbouring voxels share nothing, so the marks read as white noise. */
    static final double FAR_MARK = 5.5;

    /** The size of a mark at a voxel: its own, or as many voxels as let neighbours look alike. */
    static double mark(double blocks, int voxel) { return Math.max(blocks, (voxel < 8 ? 2.5 : FAR_MARK) * voxel); }

    /**
     * Noise drawn out along a line: soft streaks {@code width} blocks across and {@code length} long, wider for wide
     * voxels. Turning the coordinates to the line itself would tear the noise wherever the line bends, far from the
     * origin by whole blocks for a hair of a turn, so only fixed directions are used and the nearest three blended.
     * Three, so that the peaks are about as high along a fixed direction as between two of them.
     */
    static double streak(Noise noise, double x, double z, double alongX, double alongZ, double width, double length, int voxel) {
        double wide = mark(width, voxel), far = Math.max(length, 2 * wide);
        double turn = Math.atan2(alongZ, alongX) / Math.PI * DIRECTIONS;
        int middle = Mth.floor(turn + 0.5);
        double off = turn - middle, before = 0.5 * (0.5 - off) * (0.5 - off), after = 0.5 * (0.5 + off) * (0.5 + off), at = 1 - before - after;
        // What difference in the peaks is left, the last factor takes out.
        return (1.04 - 0.32 * off * off) * (before * drawn(noise, x, z, Math.floorMod(middle - 1, DIRECTIONS), wide, far) + at * drawn(noise, x, z, Math.floorMod(middle, DIRECTIONS), wide, far)
                + after * drawn(noise, x, z, Math.floorMod(middle + 1, DIRECTIONS), wide, far)) / Math.sqrt(before * before + at * at + after * after);
    }

    private static double drawn(Noise noise, double x, double z, int k, double wide, double far) {
        return noise.at((x * COS[k] + z * SIN[k]) / far + 37.7 * k, (z * COS[k] - x * SIN[k]) / wide - 19.3 * k);
    }

    /**
     * Crevasses and snow, the first of what lies on a glacier, or null where its ice lies bare.
     *
     * @param downX   the unit direction down the broad slope, with {@code downZ}
     * @param slope   that slope, rise per run
     * @param melt    0 well above the snow line, where the snow lies all summer, to 1 well below it, where the ice is bare
     */
    @Nullable static BlockState cracksAndSnow(Noise noise, int x, int z, double downX, double downZ, double slope, double melt, int voxel) {
        // Crevasses open across the slope, where the ice steepens over a break; few show through the snow above.
        double open = Mth.clamp((slope - 0.08) / 0.4, 0, 1), crevasse = 1.3 - 0.75 * open + 0.5 * (1 - melt);
        double across = crevasse > 1.25 ? 0 : streak(noise, x + 911.3, z - 377.1, -downZ, downX, 5, 60, voxel);
        // Grey, not blue: a crack is a block or two wide, and packed ice that small is a bright blue fleck on white ice.
        if (across > crevasse) return GREY_ICE;
        if (melt <= 0) return SNOW;
        // The last snow lies in long bands along the contour, more of it the nearer the snow line.
        double drift = streak(noise, x - 5021.7, z + 1733.9, -downZ, downX, 26, 210, voxel);
        return (melt - 0.5) * 2.8 < drift ? SNOW : null;
    }

    /** The long lines, about -1 to 1, in which ice carries its rock and dirt down to the snout. */
    static double lines(Noise noise, int x, int z, double flowX, double flowZ, int voxel) { return streak(noise, x, z, flowX, flowZ, 24, 700, voxel); }

    /** Spread of {@link #lines}, as the scale of a logistic curve. */
    private static final double LINES_SPREAD = 0.22;

    /**
     * Whether rock lies on the ice, fallen from its sides and drawn out along it.
     *
     * @param edge  1 beside the ground the glacier lies in, falling evenly to 0 out on the ice
     * @param share how much of the margin's rock is left: under 1 for voxels wider than the margin, and on narrow ice
     */
    static boolean rocky(double lines, double melt, double edge, double share) {
        // Out on clean ice only the highest lines: more of them read as short brown dashes strewn over it.
        double over = 1.25 - 0.25 * melt, line = over - 2.3 * edge;
        if (share < 1 && edge > 0) {
            // A wide voxel sees a margin wider than there is, and on narrow ice both sides at once.
            double clear = 1 / (1 + Math.exp(over / LINES_SPREAD)), margin = 1 / (1 + Math.exp(line / LINES_SPREAD));
            double wanted = clear + (margin - clear) * share;
            line = LINES_SPREAD * Math.log((1 - wanted) / wanted);
        }
        return lines > line;
    }

    /** A glacier's rock and dirt; {@code dark} where the rock round it is young lava. */
    static BlockState moraine(Noise noise, int x, int z, boolean dark, int voxel) {
        double size = mark(9, voxel), kind = noise.at(x / size + 71.3, z / size - 33.1);
        return dark ? kind < 0 ? TUFF : BASALT : kind < -0.2 ? ANDESITE : kind < 0.45 ? GRAVEL : TUFF;
    }

    /** Bare ice: pale, with thin paler bands down the flow, and grey where it is dirtier. Never blue: as bands or cracks it strewed flecks. */
    static BlockState ice(Noise noise, int x, int z, double lines, double flowX, double flowZ, double melt, double edge, int voxel) {
        // The bands are a few blocks across: wide voxels leave them out rather than speckle with them.
        double fine = voxel >= 8 ? 0 : streak(noise, x + 217.9, z + 88.4, flowX, flowZ, 6, 130, voxel);
        double broad = Math.max(170, 5 * voxel), tone = 0.6 * lines - 0.4 * fine + 0.5 * noise.at(x / broad - 9.7, z / broad + 3.1);
        return tone > 0.55 - 0.55 * melt - 0.5 * edge ? GREY_ICE : PALE_ICE;
    }

    /** Summed block steps over two blocks each way, in voxels, from which a column is a face seen from the side: mostly what lies under its top. */
    static final int SHEER = 5;

    /**
     * High limestone and dolomite, pale where frost keeps it fresh: near white in broad patches, with a little grey.
     *
     * @param top the rock or scree the other rules laid here
     */
    static BlockState limestone(Noise noise, int x, int z, BlockState top, int voxel) {
        double wide = mark(58, voxel), clump = mark(13, voxel), kind = 0.75 * noise.at(x / wide - 71.7, z / wide + 38.2) + 0.25 * noise.at(x / clump + 12.9, z / clump - 60.4);
        // Scree is the same rock broken up; some stays gravel, to read as loose.
        if (top == GRAVEL) return kind > -0.1 ? GREY_ICE : GRAVEL;
        return kind < -0.62 ? STONE : kind < 0.22 ? GREY_ICE : PALE_ICE;
    }

    /** Whether ground is steep enough for the pale rock of a mountainside: from a rise of 25 % in patches, from 50 % all of it. */
    static boolean mountainside(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - 0.25) / 0.25, patch = mark(30, voxel);
        return share >= 1 || share > 0 && 0.5 + 0.5 * noise.at(x / patch + 27.4, z / patch - 66.1) < share;
    }

    /**
     * How much higher the noise of a mark on a wall must stand at a voxel for the mark to show. Marks on walls keep one size and place at
     * every distance, so nothing jumps while a player flies in: coarser voxels show fewer and thinner ones, each a part of
     * one that is there close by too, and none where a mark would be a voxel or two.
     */
    static double fade(double wide, int voxel) {
        double voxels = wide / voxel;
        return voxels >= 5 ? 0 : voxels <= 2 ? Double.POSITIVE_INFINITY : 0.12 * (5 - voxels);
    }

    private static final double STREAK = 12, SCAR = 260, CLUMP = 80, STEEP_PATCH = 48;

    /** Streaks down a wall, about -1 to 1, or nothing at all where a voxel is too coarse for them: {@code fallX} and {@code fallZ} point up or down the wall. */
    static double wallStreak(Noise noise, double x, double z, double fallX, double fallZ, int voxel) {
        double fade = fade(STREAK, voxel);
        return fade == Double.POSITIVE_INFINITY ? Double.NEGATIVE_INFINITY : streak(noise, x, z, fallX, fallZ, STREAK, 150, 1) - fade;
    }

    /**
     * A sheer wall of high limestone: pale, with darker streaks down it where water runs and broad stretches weathered grey. Its plain
     * rock is the palest there is, for the game draws the sides of blocks at 60 to 80 % of their colour: a wall of diorite came out mid-grey.
     */
    static BlockState limestoneWall(Noise noise, int x, int z, double streaks, int voxel) {
        // Two finer layers break up the edge of a stretch, most of which is nowhere near one, and go where a voxel is too coarse for them.
        // The stretches themselves stay at every distance: without them a wall would turn plain white from afar.
        double wide = mark(SCAR, voxel), grey = 0.72 * noise.at(x / wide - 88.2, z / wide + 31.9);
        boolean weathered = grey > -0.03 && grey + 0.2 * frayed(noise, x / 70.0 + 12.4, z / 70.0 - 45.1, 70, voxel)
                + 0.08 * frayed(noise, x / 24.0 - 6.7, z / 24.0 + 91.3, 24, voxel) > 0.25;
        // Streaks gather below some stretches of the rim and leave others clean: evenly spread they read as a barcode.
        return streaks > 0.72 - 0.5 * noise.at(x / CLUMP + 55.3, z / CLUMP - 17.6) ? STONE : weathered ? GREY_ICE : PALE_ICE;
    }

    private static double frayed(Noise noise, double x, double z, double wide, int voxel) {
        double kept = kept(wide, voxel);
        return kept > 0 ? kept * noise.at(x, z) : 0;
    }

    /** Water runs down granite in long dark curtains as well as in single streaks. */
    private static final double CURTAIN = 34, CURTAIN_LONG = 420, BLOCK = 85;

    /**
     * Whether ground is so steep that massive rock stands bare and whole: from 35 to 45 degrees, in patches between. It goes by the
     * survey's slope, as {@link #steepBasalt} does.
     */
    static boolean slab(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - 0.7) / 0.3, wide = Math.max(STEEP_PATCH, 3.0 * voxel);
        return share >= 1 || share > 0 && 0.5 + 0.5 * noise.at(x / wide - 34.7, z / wide + 58.3) < share;
    }

    /**
     * A steep face of granite, or of the gneiss of old mountains: pale massive rock with no beds. Dark streaks stand where water runs down it, gathered below
     * some stretches of the rim into broad curtains, with bare pale rock between them; a few lines of ledges cross it, and it is palest where slabs broke away.
     *
     * @param fallX  the way the ground falls or rises, with {@code fallZ}
     * @param damp   0 in dry country to 1 where it rains so much that much of a face is stained
     * @param gneiss whether the rock is banded and greyer, as in Norway's fjords, rather than granite
     */
    static BlockState graniteWall(Noise noise, int x, int z, double fallX, double fallZ, double damp, boolean gneiss, int voxel) {
        double gather = noise.at(x / CLUMP + 55.3, z / CLUMP - 17.6), stained = 0.16 * damp + (gneiss ? 0.06 : 0);
        double thin = wallStreak(noise, x - 431.7, z + 268.9, fallX, fallZ, voxel), fade = fade(CURTAIN, voxel);
        double broad = fade == Double.POSITIVE_INFINITY ? Double.NEGATIVE_INFINITY : streak(noise, x + 1291.4, z - 733.8, fallX, fallZ, CURTAIN, CURTAIN_LONG, 1) - fade;
        // The middle of a streak, where the water runs longest, is all but black.
        double over = Math.max(thin - 0.78 + 0.55 * gather, broad - 0.86 + 0.25 * gather) + stained;
        if (over > 0) return over > 0.3 ? DEEPSLATE : STONE;
        // Ledges and joints run along the face, a few blocks high, over some stretches of it only.
        if (voxel <= 2 && gather < 0.35 && streak(noise, x - 877.2, z + 1519.6, -fallZ, fallX, 7, 170, 1) > 0.88) return STONE;
        double wide = mark(BLOCK, voxel), kind = 0.8 * noise.at(x / wide + 17.9, z / wide - 82.4) + 0.25 * frayed(noise, x / 24.0 - 6.7, z / 24.0 + 91.3, 24, voxel);
        if (gneiss) return kind < -0.12 ? ANDESITE : GREY_ICE;
        return kind > 0.36 ? PALE_ICE : kind < -0.62 ? ANDESITE : GREY_ICE;
    }

    /** A wall of basalt: dark, with a few grey streaks. */
    static BlockState basaltWall(Noise noise, int x, int z, double streaks, int voxel) {
        return streaks + 0.25 * noise.at(x / CLUMP - 23.1, z / CLUMP + 64.8) > 0.92 ? STONE : BASALT;
    }

    /**
     * Whether basalt too gentle for a sheer face is a wall all the same: it is dark on steep slopes as well. It goes by the
     * survey's slope, with a patchy edge from 40 to 50 degrees, not by block steps, which are rough close by and smooth far off.
     */
    static boolean steepBasalt(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - 0.84) / 0.36;
        if (share <= 0 || share >= 1) return share >= 1;
        // One place at every level up to 16-block voxels; beyond, a patch of 48 blocks is too small to see, and wider ones keep the share.
        double wide = Math.max(STEEP_PATCH, 3.0 * voxel);
        return 0.5 + 0.5 * noise.at(x / wide + 71.6, z / wide - 12.9) < share;
    }

    /** How much of a mark so many blocks wide a voxel still shows: all of it at five voxels, nothing at two. */
    static double kept(double wide, int voxel) { return Mth.clamp((wide / voxel - 2) / 3, 0, 1); }

    /**
     * Bare lava country: long streams down the slope, black where they are young and grey where they have weathered, on smooth dark
     * ash. Streams and nothing finer, so that near and far show the same.
     *
     * @param fallX  which way the ground falls or rises, with {@code fallZ}
     * @param slope  rise per run: on level ground nothing says which way a stream ran, and broad fields take their place
     * @param old    whether most of it has weathered, as on Etna and in Iceland, rather than lying fresh and black as on Hawaii
     */
    static BlockState lava(Noise noise, int x, int z, double fallX, double fallZ, double slope, boolean old, int voxel) {
        // Streams gather on some flanks and leave others to the ash: evenly spread they read as stripes. Each keeps its width and place at
        // every distance, and where a voxel is too coarse for it, or the ground too level, the flank it lies on takes over. The two
        // are weighed so that their sum swings as far as either: there is as much of each rock wherever one gives way to the other.
        double runs = Mth.clamp((slope - 0.03) / 0.05, 0, 1);
        double ragged = 0.12 * kept(15, voxel) * noise.at(x / 15.0 + 8.1, z / 15.0 - 27.4);
        double thin = runs * kept(46, voxel), flank = noise.at(x / mark(520, voxel) - 15.2, z / mark(520, voxel) + 44.6);
        double young = (thin > 0 ? thin * streak(noise, x + 1377.1, z - 641.9, fallX, fallZ, 46, 900, 1) : 0) + Math.sqrt(1.3225 - 1.2 * thin * thin) * flank + ragged;
        if (young > (old ? 0.75 : 0.12)) return BLACKSTONE;
        double broad = runs * kept(80, voxel), side = noise.at(x / mark(640, voxel) + 52.8, z / mark(640, voxel) - 9.3);
        double grey = (broad > 0 ? broad * streak(noise, x - 2291.3, z + 877.6, fallX, fallZ, 80, 1100, 1) : 0) + Math.sqrt(1.44 - 1.08 * broad * broad) * side + ragged;
        return grey > (old ? 0.3 : 0.8) ? TUFF : BASALT;
    }

    /**
     * The rock of a lava flow: black while it is young, then dark grey, then dull grey, and in the end under moss where it is warm and wet enough.
     * A flow is one shade, so that it reads as one lobe and not as a patch of blots.
     *
     * @param old    whether most lava has weathered here, as on Etna and in Iceland, rather than lying fresh and black as on Hawaii
     * @param green  how much of the oldest flows is overgrown, 0 to 1
     */
    static BlockState flow(Noise noise, int x, int z, LavaFlows.Over over, boolean old, double green, int voxel) {
        double age = over.age();
        if (green > 0 && age > 0.45) {
            double tuft = mark(17, voxel);
            if (0.5 + 0.5 * noise.at(x / tuft - 58.8, z / tuft + 40.1) < green * Math.min(1, (age - 0.45) / 0.35)) return MOSS;
        }
        return age < (old ? 0.25 : 0.6) ? BLACKSTONE : age < (old ? 0.42 : 0.8) ? BASALT : TUFF;
    }

    /**
     * The older ground between flows: dark grey ash and rubble on a slope, where only the flows are to be seen, and on nearly level ground, which has
     * none, the broad fields of {@link #lava}.
     */
    static BlockState between(Noise noise, int x, int z, double slope, boolean old, int voxel) {
        return sloping(noise, x, z, slope, voxel) ? BASALT : lava(noise, x, z, 0, 0, 0, old, voxel);
    }

    /** Whether ground is steep enough for flows: from 3 % in patches, from 8 % all of it. */
    private static boolean sloping(Noise noise, int x, int z, double slope, int voxel) {
        double share = (slope - 0.03) / 0.05, wide = mark(160, voxel);
        return share >= 1 || share > 0 && 0.5 + 0.5 * noise.at(x / wide + 33.8, z / wide - 71.4) < share;
    }

    /** Blocks across the patches that stand for flows too narrow to be drawn. */
    private static final double LOST = 700;

    /**
     * A slope of bare lava: the flow over it, or the older ground between. What flow a voxel is too coarse for lies in broad patches instead, of as
     * many ages and over as much ground, the younger on top as ever: there is as much of each rock at every distance.
     *
     * @param gone how much of all flow is missing from {@code over}, as {@link LavaFlows#gone} says, 1 where none was looked for
     */
    static BlockState slope(Noise noise, int x, int z, @Nullable LavaFlows.Over over, double slope, double gone, boolean old, double green, int voxel) {
        if (gone > 0) {
            double wide = mark(LOST, voxel), thick = gone * LavaFlows.THICK, covered = 1 - Math.exp(-thick);
            if (rank(noise.at(x / wide - 15.2, z / wide + 44.6)) < covered && sloping(noise, x, z, slope, voxel)) {
                double broad = 1.25 * wide, age = -Math.log(1 - covered * rank(noise.at(x / broad + 52.8, z / broad - 9.3))) / thick;
                if (over == null || age < over.age()) return flow(noise, x, z, new LavaFlows.Over(age, wide, 0), old, green, voxel);
            }
        }
        return over == null ? between(noise, x, z, slope, old, voxel) : flow(noise, x, z, over, old, green, voxel);
    }

    /** The value smooth noise stays under at 50 to 100 % of all places, in steps of 2.5 %. It is as often as far under 0. */
    private static final double[] RANKS = {0, 0.0379, 0.0758, 0.1124, 0.1482, 0.1841, 0.2210, 0.2584, 0.2955, 0.3332, 0.3711, 0.4071, 0.4425, 0.4784, 0.5134, 0.5495,
            0.5857, 0.6225, 0.6760, 0.7820, 0.9980};

    /** The share of all places with less noise than this. */
    static double rank(double noise) {
        double at = Math.abs(noise);
        int k = 1;
        while (k < RANKS.length - 1 && at > RANKS[k]) k++;
        double half = 0.025 * Math.min(RANKS.length - 1, k - 1 + (at - RANKS[k - 1]) / (RANKS[k] - RANKS[k - 1]));
        return noise < 0 ? 0.5 - half : 0.5 + half;
    }

    /** Rise per run from which bare rock is steep enough for a footpath to be laid in rock. */
    static final double LEDGE = 0.35;

    /**
     * What a footpath across layered rock is laid in, by the tone of the beds it crosses: a quiet shade off most of them. Beds are a few
     * blocks thick and a path climbs through many, so one answer goes by those within a dozen blocks up and down.
     */
    static BlockState bedded(java.util.function.IntFunction<BlockState> beds, int y) {
        int grey = 0, dusty = 0, all = 0;
        for (int k = -12; k <= 12; k += 2, all++) {
            net.minecraft.world.level.block.Block bed = beds.apply(y + k).getBlock();
            if (bed == Blocks.STONE || bed == Blocks.TUFF || bed == Blocks.DEEPSLATE) grey++; else if (bed == Blocks.LIGHT_GRAY_TERRACOTTA) dusty++;
        }
        // Dripstone is a dusty tan, duller than red and orange beds and lighter than brown ones, but all but the colour of light grey terracotta.
        return 2 * grey > all ? TUFF : 2 * dusty > all ? ANDESITE : DRIPSTONE;
    }

    /**
     * The same path in a far voxel: the dressed twin of its rock, all but the same colour. Far drawing evens the tops of natural ground out from
     * voxel to voxel, which would break up a line one voxel wide; dressed stone it keeps as it stands. Dripstone it keeps too.
     */
    static BlockState dressed(BlockState path) {
        net.minecraft.world.level.block.Block rock = path.getBlock();
        if (rock == Blocks.ANDESITE) return Blocks.POLISHED_ANDESITE.defaultBlockState();
        if (rock == Blocks.TUFF) return Blocks.POLISHED_TUFF.defaultBlockState();
        if (rock == Blocks.STONE) return Blocks.COBBLESTONE.defaultBlockState();
        if (rock == Blocks.DEEPSLATE) return Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        return path;
    }

    /**
     * Thin turf high in the mountains, or null where the rock under it lies bare.
     *
     * @param thin  0 for a closed meadow to 1 for the last turf below the snow
     * @param edge  how much of the ground round it is rock, 0 to 1
     * @param grain a value in [0, 1) fixed for the column
     */
    @Nullable static BlockState turf(Noise noise, int x, int z, double thin, double edge, double grain, int voxel) {
        double wide = mark(30, voxel), clump = mark(7, voxel), jitter = voxel >= 8 ? 0 : (grain - 0.5) * 0.5;
        double lies = 0.55 * noise.at(x / wide + 19.4, z / wide - 73.8) + 0.45 * noise.at(x / clump - 31.2, z / clump + 8.6) + jitter;
        if (lies < thin * (0.8 + 0.9 * edge) - 1) return null;
        // Peat and last year's grass. Coarse dirt would show orange among grey rock.
        return noise.at(x / clump + 47.9, z / clump + 66.3) + jitter > 1 - thin ? PODZOL : GRASS;
    }

    /**
     * Bare soil under summer-dry grass and scrub, where coarse dirt alone lay in broad sheets that read bright orange
     * in the sun: part of it is under grass after all, and the rest is grit, stones and brown earth.
     *
     * @param granite whether the rock under it is granite, which weathers to pale grey grit
     * @param cool    whether it is mountain ground, stonier than the lowlands
     * @param grassy  whether some of it may be grass
     * @param grain   a value in [0, 1) fixed for the column
     */
    static BlockState soil(Noise noise, int x, int z, boolean granite, boolean cool, boolean grassy, double grain, int voxel) {
        double wide = mark(34, voxel), clump = mark(6, voxel);
        // A grain of its own to each column blurs the marks near; on far voxels it would only speckle.
        if (voxel >= 8) grain = 0.5;
        double bare = 0.8 * noise.at(x / wide - 41.9, z / wide + 7.3) + 0.25 * noise.at(x / clump + 5.1, z / clump + 19.7) + (grain - 0.5) * 0.5;
        if (grassy && bare < (cool ? -0.05 : 0.12)) return GRASS;
        double kind = 0.5 + 0.42 * noise.at(x / clump + 63.7, z / clump - 12.1) + (voxel >= 8 ? 0 : (grain * 7919 % 1 - 0.5) * 0.3);
        if (granite) return kind < (cool ? 0.45 : 0.3) ? GRAVEL : kind < (cool ? 0.62 : 0.4) ? ANDESITE : COARSE_DIRT;
        return kind < (cool ? 0.45 : 0.3) ? GRAVEL : kind < (cool ? 0.6 : 0.5) ? TUFF : COARSE_DIRT;
    }

    /**
     * The floor of open conifer woods in summer-dry mountains, such as the Sierra Nevada's, where podzol lay in brown sheets of 30 blocks and more
     * that showed between the trees: needles lie in small patches under them, with grass between.
     */
    static BlockState duff(Noise noise, int x, int z, int voxel) {
        double clump = mark(7, voxel), wide = mark(45, voxel);
        return noise.at(x / clump - 44.1, z / clump + 72.9) + 0.35 * noise.at(x / wide + 8.6, z / wide - 95.3) > 0.42 ? PODZOL : GRASS;
    }

    /**
     * Open subarctic and alpine turf: grass, with moss and the brown peat of heath in tufts a few blocks across, more of them
     * in some stretches than in others. Voxels of 4 blocks and up leave the tufts out: they would show as single specks, or as sheets if they were made wider.
     *
     * @param grain a value in [0, 1) fixed for the column
     */
    static BlockState heath(Noise noise, int x, int z, double grain, int voxel) {
        if (voxel >= 4) return GRASS;
        double rough = 0.2 * noise.at(x / 110.0 + 23.9, z / 110.0 - 57.1), jitter = (grain - 0.5) * 0.3;
        if (noise.at(x / 6.0 - 88.1, z / 6.0 + 14.6) + jitter > 0.72 - rough) return MOSS;
        return noise.at(x / 5.0 + 35.4, z / 5.0 + 91.8) + jitter > 0.78 - rough ? PODZOL : GRASS;
    }
}
