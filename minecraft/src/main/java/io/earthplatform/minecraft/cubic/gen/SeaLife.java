package io.earthplatform.minecraft.cubic.gen;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The shapes in which corals, seagrass and kelp stand on a sea bed, for generators that answer
 * {@link SurfaceGenerator#seaLife}. Reefs are patches, winding ridges and, where the bed falls away, spurs that run down
 * the slope with sand between them; seagrass grows in meadows with bare sand round them and round every reef; kelp in
 * stands. Everything is a smooth function of the position, so it has no squares in it and is the same for every cube and
 * far level.
 */
public final class SeaLife {
    private SeaLife() {}

    /** Smooth noise from -1 to 1, about 0. */
    @FunctionalInterface public interface Noise { double at(double x, double z); }

    /**
     * What grows on one column of a sea bed.
     *
     * @param coral    blocks of coral standing on the bed, or -1 where no coral grows; 0 is fans and small corals alone
     * @param kind     which coral, an index into {@link #CORALS}
     * @param seagrass chance of seagrass, in thousandths
     * @param kelp     chance of kelp, in thousandths
     */
    public record Growth(int coral, int kind, int seagrass, int kelp) {}

    /** The coral blocks of the kinds: tube, brain, bubble, fire and horn. */
    private static final Block[] CORALS = {Blocks.TUBE_CORAL_BLOCK, Blocks.BRAIN_CORAL_BLOCK, Blocks.BUBBLE_CORAL_BLOCK, Blocks.FIRE_CORAL_BLOCK, Blocks.HORN_CORAL_BLOCK};
    public static final int KINDS = CORALS.length;
    public static BlockState coralBlock(int kind) { return CORALS[kind].defaultBlockState(); }

    /**
     * Noise {@code size} blocks wide, turned by an angle of its own: simplex noise favours its axes, and layers that all lay along the
     * world's drew reefs and meadows with square corners.
     */
    private record Layer(double cos, double sin, double own) {
        static Layer of(double size, double own) { return new Layer(Math.cos(own) / size, Math.sin(own) / size, own); }
        double at(Noise noise, double x, double z) { return noise.at(x * cos - z * sin + own, x * sin + z * cos - own); }
    }
    private static final Layer COUNTRY = Layer.of(1130, 71.9), REEFS = Layer.of(151, 13.7), BASINS = Layer.of(53, 27.1), HEADS = Layer.of(19, 81.3), KNOBS = Layer.of(7, 33.1), WINDING = Layer.of(47, 59.9),
            SPURS = Layer.of(11, 3.1), ROUGH = Layer.of(4.3, 9.7), KIND_A = Layer.of(15, 45.1), KIND_B = Layer.of(16, 91.9),
            BANKS = Layer.of(5300, 17.9), FLATS = Layer.of(2100, 66.1), GROUNDS = Layer.of(690, 20.3), MEADOWS = Layer.of(233, 36.7), PATCHES = Layer.of(127, 61.7), CLEARINGS = Layer.of(41, 38.3), TUFTS = Layer.of(13, 5.3), STANDS = Layer.of(83, 55.7), FRONDS = Layer.of(23, 47.3);

    /** Depths, in blocks, between which corals grow. */
    public static final int REEF_TOP = 3, REEF_FOOT = 24;
    /** Slope of the bed, in blocks per block, from which spurs begin to show, and from which the reef is all spurs. */
    private static final double SPURS_FROM = 0.012, SPURS_FULL = 0.05;
    /** Half a spur's length in steps, and a step in blocks. */
    private static final int SPUR_STEPS = 4;
    private static final double SPUR_STEP = 4.5;
    /** How far below {@link #reef} 0 seagrass keeps off: fish that hide in a reef graze the sand round it bare. */
    private static final double GRAZED = 0.14;

    /**
     * How far inside a reef a column is: coral stands where this is over 0, the higher the more it is.
     *
     * @param share how good the water is for reefs, 0 (none) to 1
     * @param downX the way the bed falls, blocks down per block east
     * @param downZ the same per block south
     */
    public static double reef(Noise noise, int x, int z, int depth, double share, double downX, double downZ) {
        if (share <= 0 || depth < REEF_TOP || depth > REEF_FOOT) return Double.NEGATIVE_INFINITY;
        // Whole reefs, a few hundred blocks wide, with sandy basins between, and stretches with more of them and with fewer.
        double broad = 0.45 * COUNTRY.at(noise, x, z) + 0.6 * REEFS.at(noise, x, z) + 0.35 * BASINS.at(noise, x, z);
        // The best water is two fifths reef; poorer water has fewer and smaller ones, down to none.
        double field = 0.62 * broad - 0.04 - 1.1 * (1 - share) - 0.04 * Math.max(0, depth - 14);
        // The finer shapes add at most 0.75.
        if (field < -0.75) return field;
        double slope = Math.sqrt(downX * downX + downZ * downZ), spurs = ramp(slope, SPURS_FROM, SPURS_FULL);
        double fine = 0;
        if (spurs < 1) {
            double heads = 0.6 * HEADS.at(noise, x, z) + 0.4 * KNOBS.at(noise, x, z);
            double winding = 1 - 3.2 * Math.abs(WINDING.at(noise, x, z));
            fine = (1 - spurs) * (0.4 * heads + 0.28 * Math.max(-1, winding));
        }
        if (spurs > 0) {
            // Fine noise drawn out along the slope: what is as wide as a spur across it is as long as the way it is averaged over.
            double ex = downX / slope * SPUR_STEP, ez = downZ / slope * SPUR_STEP, sum = 0;
            for (int k = -SPUR_STEPS; k <= SPUR_STEPS; k++) sum += SPURS.at(noise, x + k * ex, z + k * ez);
            fine += spurs * Math.max(-0.7, Math.min(0.7, 0.2 * sum));
        }
        return field + fine;
    }

    /** Blocks of coral on the bed at a column of {@link #reef} strength {@code reef} over 0: fans at the edge, two or three blocks inside. */
    public static int height(Noise noise, int x, int z, int depth, double reef) {
        double rough = 0.5 * ROUGH.at(noise, x, z);
        return Math.max(0, Math.min(Math.min(3, depth - 2), (int) Math.floor(reef * 5 + rough + 0.3)));
    }

    /** The coral at a column: clumps of one kind some ten blocks wide, with others strewn among them. */
    public static int kind(Noise noise, int x, int z, long roll) {
        if (Math.floorMod(roll, 4) == 0) return (int) Math.floorMod(roll >>> 8, KINDS);
        double a = KIND_A.at(noise, x, z), b = KIND_B.at(noise, x, z);
        // The way two noises point is spread evenly over the kinds, which one noise's value is not.
        return Math.min(KINDS - 1, (int) ((Math.atan2(a, b) / (2 * Math.PI) + 0.5) * KINDS));
    }

    /**
     * How thick seagrass grows, 0 to 1: meadows with ragged edges and bare sand between, the fewer the deeper, for seagrass needs light.
     *
     * @param reef {@link #reef} there
     */
    public static double meadow(Noise noise, int x, int z, int depth, double reef) {
        if (depth < 2 || depth > 20 || reef > -GRAZED) return 0;
        // Of every size from miles down to a few blocks: any one of them alone looked, from far up, like a leopard's skin.
        double field = 0.5 * BANKS.at(noise, x, z) + 0.45 * FLATS.at(noise, x, z) + 0.4 * GROUNDS.at(noise, x, z) + 0.32 * MEADOWS.at(noise, x, z);
        // What is finer adds at most 0.5.
        if (field < -0.5) return 0;
        field += 0.24 * PATCHES.at(noise, x, z) + 0.16 * CLEARINGS.at(noise, x, z) + 0.1 * TUFTS.at(noise, x, z);
        return ramp(field - 0.06 * Math.max(0, depth - 5), 0, 0.14);
    }

    /** Chance of seagrass in thousandths, by how thick the {@link #meadow} is: single blades on the sand between meadows too, where there is light for them and no reef by. */
    public static int seagrass(int depth, double reef, double meadow) { return depth < 2 || depth > 20 || reef > -GRAZED ? 0 : (int) (6 + 760 * meadow); }

    /** How thick kelp stands, 0 to 1. */
    public static double kelp(Noise noise, int x, int z, int depth) {
        if (depth < 5 || depth > 40) return 0;
        return ramp(0.7 * STANDS.at(noise, x, z) + 0.3 * FRONDS.at(noise, x, z), 0.08, 0.3);
    }

    /** 0 up to {@code from}, 1 from {@code to} on, and smooth between. */
    private static double ramp(double v, double from, double to) {
        double t = Math.max(0, Math.min(1, (v - from) / (to - from)));
        return t * t * (3 - 2 * t);
    }
}
