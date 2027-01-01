package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.minecraft.cubic.gen.Strata;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Relief v3's rock in layered country. The engine's {@link Strata} lays every bed of a formation a metre either side of one
 * thickness and at the same height all along a wall, so a canyon looks striped by a machine. Here each formation is one main rock
 * with beds of others in it: thin partings and thick ledges unevenly apart, and each swells and pinches out along the wall over a
 * few hundred blocks. The formations keep the engine's depths, for the ground's cliffs and benches are cut to them; only what they
 * are made of changes.
 *
 * <p>What lies at a depth depends on the column and the depth alone, never on a cube or a voxel's size, so beds run on from cube to
 * cube and far levels sample the very rock that stands near by.
 */
final class CanyonBeds {
    /** A kind of bed in a unit: its rock, how many metres thick where it is thickest, from the thin ones to the thick, and its share of the unit's beds. */
    private record Bed(Block rock, double thin, double thick, int share) {}

    /** A formation or a part of one: metres thick, its main rock, the metres of that between two beds, and its beds. */
    private record Unit(String name, int thickness, Block main, double close, double apart, List<Bed> beds) {}

    private static Bed bed(Block rock, double thin, double thick, int share) { return new Bed(rock, thin, thick, share); }
    private static Unit unit(String name, int thickness, Block main, double close, double apart, Bed... beds) { return new Unit(name, thickness, main, close, apart, List.of(beds)); }

    private static final Block WHITE = Blocks.WHITE_TERRACOTTA, GREY = Blocks.LIGHT_GRAY_TERRACOTTA, TAN = Blocks.TERRACOTTA, RED = Blocks.RED_TERRACOTTA,
            ORANGE = Blocks.ORANGE_TERRACOTTA, BROWN = Blocks.BROWN_TERRACOTTA, YELLOW = Blocks.YELLOW_TERRACOTTA, PINK = Blocks.PINK_TERRACOTTA,
            PURPLE = Blocks.PURPLE_TERRACOTTA, SAND = Blocks.SANDSTONE, RED_SAND = Blocks.RED_SANDSTONE,
            GRANITE = Blocks.GRANITE, MUD = Blocks.PACKED_MUD, DUN = Blocks.DRIPSTONE_BLOCK, ANDESITE = Blocks.ANDESITE, TUFF = Blocks.TUFF;

    /**
     * The Grand Canyon's walls, rim to river. Colours, how each formation weathers and how thick it is in the eastern canyon are from the U.S.
     * Geological Survey's map of the Grand Canyon quadrangle (G. H. Billingsley, 2000, Geologic Investigations Series I-2688,
     * https://pubs.usgs.gov/imap/i-2688/), rounded to the engine's depths: Kaibab 73-143 m, Toroweap about 45-120, Hermit 80 in the east,
     * Redwall 150-210, Muav 107 in the east, Bright Angel 107 in the east, Tapeats 0-122.
     */
    private static final List<Unit> GRAND_CANYON = List.of(
            // Slopes of gypsum and reddish siltstone with ledges of limestone, over a cliff of cream-grey cherty limestone.
            unit("Kaibab Formation, Harrisburg Member", 35, WHITE, 3, 9, bed(GREY, 1.5, 6, 3), bed(TAN, 1, 3, 1)),
            unit("Kaibab Formation, Fossil Mountain Member", 55, WHITE, 8, 26, bed(GREY, 1, 4, 2), bed(SAND, 2, 7, 1)),
            // Grey and light red gypsum slopes, a limestone cliff, and yellowish tan sandstone at the foot.
            unit("Toroweap Formation, Woods Ranch Member", 30, GREY, 3, 10, bed(WHITE, 2, 6, 3), bed(TAN, 1, 3, 1)),
            unit("Toroweap Formation, Brady Canyon Member", 25, WHITE, 6, 14, bed(GREY, 1, 3, 1)),
            unit("Toroweap Formation, Seligman Member", 15, SAND, 3, 6, bed(YELLOW, 1, 2.5, 1), bed(GREY, 1, 2.5, 1)),
            // One pale cliff of wind-laid sand in sets of about 11 m, with hardly a mark on it.
            unit("Coconino Sandstone", 100, SAND, 14, 40, bed(WHITE, 1.5, 6, 1), bed(Blocks.SMOOTH_SANDSTONE, 4, 12, 2)),
            // Crumbling deep red siltstone, the reddest rock of the wall. Red terracotta is redder than it and turns purple in blue haze, so no other formation is mostly red.
            unit("Hermit Formation", 100, RED, 12, 26, bed(TAN, 11, 16, 3), bed(GRANITE, 1.5, 4, 1)),
            // Red ledges and slopes: the light red Esplanade cliff, then siltstone and sandstone by turns, greyer with limestone at the foot.
            unit("Supai Group, Esplanade Sandstone", 90, TAN, 8, 22, bed(RED, 11, 18, 3), bed(MUD, 8, 16, 2), bed(BROWN, 1, 3, 2)),
            unit("Supai Group, Wescogame Formation", 45, MUD, 6, 13, bed(RED, 10, 15, 3), bed(BROWN, 1, 3, 1)),
            unit("Supai Group, Manakacha Formation", 75, TAN, 7, 16, bed(ORANGE, 10, 16, 2), bed(RED, 10, 15, 2), bed(GREY, 1, 3, 2)),
            unit("Supai Group, Watahomigi Formation", 90, MUD, 6, 16, bed(RED, 11, 18, 3), bed(BROWN, 2, 5, 2), bed(GREY, 1.5, 4, 1)),
            // Grey limestone stained red by what washes down from the Supai: a sheer wall, grey only where it is fresh.
            unit("Redwall Limestone", 150, TAN, 15, 36, bed(MUD, 2, 6, 2), bed(GREY, 1.5, 4, 2)),
            unit("Muav Limestone", 120, GREY, 9, 22, bed(WHITE, 3, 9, 2), bed(Blocks.TUFF, 8, 14, 3), bed(BROWN, 1, 4, 2)),
            // Grey-green shale, dull and never bright, with more and more brown sandstone towards the foot. Tuff has that very grey.
            unit("Bright Angel Shale", 65, Blocks.TUFF, 4, 13, bed(GREY, 1, 5, 3), bed(Blocks.DRIPSTONE_BLOCK, 1, 3, 1)),
            unit("Bright Angel Shale, sandy foot", 35, Blocks.TUFF, 2, 6, bed(Blocks.DRIPSTONE_BLOCK, 1.5, 5, 3), bed(BROWN, 1, 2.5, 1)),
            unit("Tapeats Sandstone", 70, BROWN, 3, 11, bed(TAN, 1, 5, 2), bed(Blocks.DRIPSTONE_BLOCK, 1, 4, 2)),
            unit("Vishnu Schist", 600, Blocks.DEEPSLATE, 0, 0));

    /**
     * The other sequences' formations at the engine's depths and in its colours. What the engine has in dark red is red-brown here with bands of dark
     * red, as at the Grand Canyon: whole slopes of it were redder than any real one, and purple behind a few miles of blue air.
     */
    private static final List<Unit> ZION = List.of(
            unit("Carmel Formation", 40, GREY, 2, 8, bed(WHITE, 2, 7, 1)),
            unit("Navajo Sandstone, upper", 250, WHITE, 12, 45, bed(SAND, 4, 18, 3), bed(ORANGE, 1.5, 6, 1)),
            unit("Navajo Sandstone, lower", 400, ORANGE, 14, 48, bed(TAN, 4, 20, 3), bed(RED_SAND, 3, 12, 2)),
            unit("Kayenta Formation", 180, TAN, 10, 24, bed(RED, 11, 24, 4), bed(MUD, 8, 15, 1), bed(BROWN, 1, 4, 3)),
            unit("Moenave Formation", 110, RED, 9, 20, bed(ORANGE, 8, 18, 3), bed(TAN, 8, 16, 2), bed(WHITE, 1, 4, 2)),
            unit("Chinle Formation", 120, GREY, 9, 20, bed(PURPLE, 3, 9, 2), bed(RED, 8, 14, 2), bed(WHITE, 1, 4, 2)),
            unit("Moenkopi Formation", 300, TAN, 10, 24, bed(RED, 11, 26, 4), bed(WHITE, 2, 9, 2), bed(BROWN, 1.5, 8, 2)),
            unit("Kaibab Limestone", 90, WHITE, 4, 18, bed(GREY, 1.5, 7, 1)));

    private static final List<Unit> BRYCE = List.of(
            unit("Claron Formation, white", 60, WHITE, 3, 14, bed(PINK, 1.5, 7, 1)),
            unit("Claron Formation, pink", 200, ORANGE, 2, 8, bed(PINK, 1.5, 7, 2), bed(WHITE, 1, 4, 2), bed(TAN, 1.5, 6, 2)),
            unit("Kaiparowits Formation", 250, GREY, 4, 16, bed(WHITE, 2, 9, 2), bed(YELLOW, 1.5, 5, 1)),
            unit("Straight Cliffs Formation", 300, WHITE, 5, 20, bed(YELLOW, 2, 9, 2), bed(GREY, 2, 10, 2)));

    private static final List<Unit> MONUMENT_VALLEY = List.of(
            unit("Shinarump and Moenkopi", 50, BROWN, 5, 12, bed(GREY, 3, 9, 2), bed(RED, 8, 12, 2)),
            unit("De Chelly Sandstone", 250, ORANGE, 14, 46, bed(TAN, 4, 18, 2), bed(RED_SAND, 3, 14, 2)),
            unit("Organ Rock Formation", 200, TAN, 10, 22, bed(RED, 12, 30, 4), bed(BROWN, 1, 4, 2)),
            // No yellow sandstone among the pinkish white: beside it and in the blue of distance it reads green.
            unit("Cedar Mesa Sandstone", 200, WHITE, 6, 24, bed(GREY, 2, 8, 1), bed(TAN, 2, 9, 1)));

    private static final List<Unit> CANYONLANDS = List.of(
            unit("Entrada Sandstone", 100, ORANGE, 10, 34, bed(RED_SAND, 3, 12, 1), bed(TAN, 3, 12, 1)),
            unit("Navajo Sandstone", 120, WHITE, 10, 36, bed(SAND, 4, 16, 1)),
            unit("Kayenta Formation", 70, TAN, 9, 18, bed(RED, 10, 18, 3), bed(BROWN, 1, 4, 2)),
            unit("Wingate Sandstone", 110, ORANGE, 14, 40, bed(TAN, 4, 16, 1)),
            unit("Chinle Formation", 100, GREY, 9, 18, bed(PURPLE, 3, 9, 1), bed(RED, 8, 15, 1), bed(WHITE, 1, 4, 1)),
            unit("Moenkopi Formation", 120, TAN, 9, 18, bed(RED, 11, 24, 3), bed(BROWN, 1.5, 8, 2)),
            unit("White Rim Sandstone", 60, WHITE, 6, 22, bed(SAND, 3, 12, 1)),
            unit("Organ Rock Formation", 100, TAN, 9, 18, bed(RED, 11, 24, 3), bed(BROWN, 1, 4, 1)),
            unit("Cedar Mesa Sandstone", 200, WHITE, 6, 24, bed(SAND, 3, 14, 1), bed(ORANGE, 2, 10, 1)));

    /**
     * The beds of dry country that has no sequence of its own, by what {@link DryMaps} says its rock is: limestone plateaus, pale as Oman's and the
     * Dead Sea's shores or weathered grey as Socotra's and the Zagros', tan sandstone, and red beds. Units of cliffs and softer slopes by turns,
     * and dull blocks, for desert rock is duller than terracotta.
     */
    static final String PALE_LIMESTONE = "Pale limestone", GREY_LIMESTONE = "Grey limestone", TAN_SANDSTONE = "Tan sandstone", RED_BEDS = "Red beds";

    private static final List<Unit> PALE = List.of(
            unit("pale, cliff", 70, WHITE, 6, 22, bed(SAND, 1.5, 7, 2), bed(GREY, 1, 4, 2), bed(Blocks.DIORITE, 1.5, 6, 1)),
            unit("pale, marl", 45, GREY, 3, 10, bed(WHITE, 1.5, 6, 3), bed(MUD, 1, 4, 2)),
            unit("pale, massive", 90, WHITE, 10, 34, bed(SAND, 2, 9, 2), bed(GREY, 1, 4, 1)),
            unit("pale, ledges", 60, WHITE, 2, 9, bed(GREY, 1.5, 6, 3), bed(DUN, 1, 3, 1)),
            unit("pale, chalk", 85, WHITE, 8, 26, bed(Blocks.DIORITE, 2, 8, 2), bed(SAND, 1.5, 5, 1)));

    private static final List<Unit> GREY_BEDS = List.of(
            unit("grey, cliff", 80, ANDESITE, 6, 20, bed(GREY, 2, 8, 2), bed(WHITE, 1.5, 7, 3)),
            unit("grey, marl", 40, GREY, 3, 10, bed(MUD, 1.5, 5, 2), bed(WHITE, 1, 4, 2)),
            unit("grey, massive", 100, ANDESITE, 8, 26, bed(Blocks.DIORITE, 2, 9, 3), bed(WHITE, 1.5, 6, 2), bed(GREY, 1.5, 6, 1)),
            unit("grey, ledges", 70, WHITE, 2, 9, bed(ANDESITE, 1.5, 6, 3), bed(GREY, 1, 4, 2)));

    private static final List<Unit> TAN_BEDS = List.of(
            unit("tan, cliff", 80, MUD, 7, 24, bed(SAND, 1.5, 6, 2), bed(GREY, 1.5, 6, 2)),
            unit("tan, slope", 45, DUN, 3, 11, bed(MUD, 1.5, 6, 3), bed(BROWN, 1, 2.5, 1)),
            unit("tan, massive", 110, MUD, 10, 32, bed(GREY, 2, 9, 2), bed(SAND, 2, 7, 1), bed(DUN, 2, 7, 2)),
            unit("tan, ledges", 65, GREY, 3, 10, bed(MUD, 1.5, 6, 3), bed(SAND, 1, 3, 1), bed(TAN, 1, 3, 1)));

    private static final List<Unit> RED_COUNTRY = List.of(
            unit("red, cliff", 90, TAN, 9, 30, bed(GRANITE, 2, 9, 3), bed(ORANGE, 2, 7, 1)),
            unit("red, slope", 50, GRANITE, 3, 11, bed(TAN, 1.5, 7, 3), bed(RED, 1, 3, 1)),
            unit("red, massive", 110, TAN, 12, 38, bed(MUD, 3, 11, 2), bed(ORANGE, 2, 8, 1), bed(RED, 1, 3, 1)),
            unit("red, ledges", 60, TAN, 3, 10, bed(RED, 1, 3, 1), bed(DUN, 1.5, 5, 2), bed(GRANITE, 2, 6, 2)));

    /** Metres from which a bed is a band that marks its formation from afar. It thins and swells like the others, but never ends along a wall. */
    private static final double BAND = 8;

    /** Blocks along a wall over which a bed swells and pinches, for the thinnest and the thickest. */
    private static final double SHORT = 110, LONG = 460;

    private final Map<String, Column> sequences;
    private final DoubleBinaryOperator noise;

    /** @param noise smooth noise between -1 and 1 over the plane, the world's own */
    CanyonBeds(DoubleBinaryOperator noise) {
        this.noise = noise;
        sequences = Map.of("Grand Canyon", new Column(GRAND_CANYON, Blocks.DEEPSLATE), "Zion", new Column(ZION, Blocks.STONE), "Bryce Canyon", new Column(BRYCE, Blocks.STONE),
                "Monument Valley", new Column(MONUMENT_VALLEY, Blocks.STONE), "Canyonlands", new Column(CANYONLANDS, Blocks.STONE),
                PALE_LIMESTONE, Column.over(PALE), GREY_LIMESTONE, Column.over(GREY_BEDS), TAN_SANDSTONE, Column.over(TAN_BEDS), RED_BEDS, Column.over(RED_COUNTRY));
    }

    /** The rock of one block column of the sequence named, or null where this class has none of its own. */
    @Nullable Strata.Rock at(String sequence, int x, int z) {
        Column column = sequences.get(sequence);
        return column == null ? null : new Layered(column, x, z);
    }

    /** The rock on a hillside at a height in metres, where no layered country has a datum to count depths from: the same beds over and over. */
    BlockState hillside(String sequence, int x, int z, int metres) { return hillside(sequence, x, z).at(metres); }

    /** All the rock of a hillside, by height. */
    Hillside hillside(String sequence, int x, int z) {
        Column column = sequences.get(sequence);
        return new Hillside(new Layered(column, x, z), column.total);
    }

    /** The beds of one column of a hillside, by height in metres above the sea. */
    static final class Hillside {
        private final Strata.Rock beds;
        private final int total;

        private Hillside(Strata.Rock beds, int total) { this.beds = beds; this.total = total; }

        BlockState at(int metres) { return beds.at(Math.floorMod(-metres, total)); }

        /** A height, {@code metres} itself or more, up to which all is one rock. */
        int top(int metres) { int depth = Math.floorMod(-metres, total); return metres + depth - beds.top(depth); }
    }

    /** The rock most of a sequence is made of. */
    BlockState mostly(String sequence) { return sequences.get(sequence).most; }

    /**
     * One rock all the way down with upright ribs a shade darker, as Uluru: its sandstone stands on end, and shows no level bed at all.
     * The ribs run a little north of west, as its beds do.
     */
    Strata.Rock ribbed(int x, int z) {
        double along = 0.93 * x + 0.37 * z, across = -0.37 * x + 0.93 * z;
        double rib = 0.7 * noise.applyAsDouble(along / 210.0 + 55.3, across / 13.0 - 21.7) + 0.3 * noise.applyAsDouble(along / 60.0 - 7.9, across / 5.0 + 3.1);
        BlockState rock = (rib > 0.34 ? Blocks.TERRACOTTA : Blocks.ORANGE_TERRACOTTA).defaultBlockState();
        return new Strata.Rock() {
            @Override public BlockState at(int depth) { return rock; }
            @Override public int top(int depth) { return 0; }
        };
    }

    /** Metres each unit of a sequence is thick, for the test that holds the formations to the engine's depths. */
    static List<Integer> thicknesses(String sequence) {
        return (switch (sequence) {
            case "Grand Canyon" -> GRAND_CANYON;
            case "Zion" -> ZION;
            case "Bryce Canyon" -> BRYCE;
            case "Monument Valley" -> MONUMENT_VALLEY;
            case PALE_LIMESTONE -> PALE;
            case GREY_LIMESTONE -> GREY_BEDS;
            case TAN_SANDSTONE -> TAN_BEDS;
            case RED_BEDS -> RED_COUNTRY;
            default -> CANYONLANDS;
        }).stream().map(Unit::thickness).toList();
    }

    /** A sequence worked out once: its beds from the top down, and by whole metres of depth the main rock and the bed there, if any. */
    private static final class Column {
        static Column over(List<Unit> units) { Column made = new Column(units, Blocks.STONE); made.repeats = true; return made; }

        final BlockState[] main;
        /** The bed whose room a depth lies in, or -1, and the shallowest depth of that room or stretch of main rock. */
        final int[] bed, top;
        final BlockState[] rock;
        final double[] start, thick, wave;
        final BlockState basement, most;
        final int total, schist;
        /** Whether the units come over and over, as where no formation is known and the country may be cut deeper than they are thick. */
        boolean repeats;

        Column(List<Unit> units, Block basement) {
            total = units.stream().mapToInt(Unit::thickness).sum();
            main = new BlockState[total];
            bed = new int[total];
            top = new int[total];
            Arrays.fill(bed, -1);
            this.basement = basement.defaultBlockState();
            var metres = new java.util.LinkedHashMap<Block, Integer>();
            for (Unit unit : units) metres.merge(unit.main(), unit.thickness(), Integer::sum);
            most = java.util.Collections.max(metres.entrySet(), Map.Entry.comparingByValue()).getKey().defaultBlockState();
            var rocks = new ArrayList<BlockState>();
            var starts = new ArrayList<Double>();
            var thicks = new ArrayList<Double>();
            var waves = new ArrayList<Double>();
            int from = 0, deep = Integer.MAX_VALUE;
            for (Unit unit : units) {
                int foot = from + unit.thickness();
                Arrays.fill(main, from, foot, unit.main().defaultBlockState());
                if (unit.beds().isEmpty()) deep = from;
                else {
                    int shares = unit.beds().stream().mapToInt(Bed::share).sum();
                    double d = from;
                    for (int n = 0; ; n++) {
                        long h = hash(unit.name().hashCode(), n);
                        // Evenly spread on a scale of ratios: many thin, a few thick.
                        d += unit.close() * Math.pow(unit.apart() / unit.close(), part(h, 0));
                        int pick = (int) (part(h, 1) * shares), k = 0;
                        while ((pick -= unit.beds().get(k).share()) >= 0) k++;
                        Bed kind = unit.beds().get(k);
                        double size = part(h, 2), thick = kind.thin() * Math.pow(kind.thick() / kind.thin(), size);
                        if (d + thick > foot) break;
                        for (int m = Mth.floor(d); m < Math.min(foot, Mth.ceil(d + thick)); m++) bed[m] = rocks.size();
                        rocks.add(kind.rock().defaultBlockState());
                        starts.add(d);
                        thicks.add(thick);
                        waves.add(Mth.lerp(size, SHORT, LONG));
                        d += Math.ceil(thick);
                    }
                }
                from = foot;
            }
            schist = deep;
            rock = rocks.toArray(BlockState[]::new);
            start = starts.stream().mapToDouble(v -> v).toArray();
            thick = thicks.stream().mapToDouble(v -> v).toArray();
            wave = waves.stream().mapToDouble(v -> v).toArray();
            for (int d = 1; d < total; d++) top[d] = bed[d] == bed[d - 1] && main[d] == main[d - 1] ? top[d - 1] : d;
        }
    }

    private static long hash(long a, long b) {
        long h = a * 0x9E3779B97F4A7C15L ^ b * 0xC2B2AE3D27D4EB4FL ^ 0x43414E594F4EL;
        h ^= h >>> 33; h *= 0xFF51AFD7ED558CCDL; h ^= h >>> 33; h *= 0xC4CEB9FE1A85EC53L; h ^= h >>> 33;
        return h;
    }

    /** One of a hash's three numbers from 0 to 1. */
    private static double part(long h, int which) { return (h >>> which * 21 & 0x1FFFFF) / (double) 0x200000; }

    private final class Layered implements Strata.Rock {
        private final Column column;
        private final int x, z;
        /** The span asked for last, see {@link #span}. */
        private volatile long last;

        Layered(Column column, int x, int z) { this.column = column; this.x = x; this.z = z; }

        @Override public BlockState at(int depth) {
            if (column.repeats) depth %= column.total;
            if (depth >= column.total) return column.basement;
            if (depth >= column.schist) return schist(depth);
            int bed = column.bed[depth];
            if (bed < 0) return column.main[depth];
            long span = span(bed);
            return depth >= first(span) && depth < after(span) ? column.rock[bed] : column.main[depth];
        }

        @Override public int top(int depth) {
            if (column.repeats && depth >= column.total) return depth - depth % column.total + top(depth % column.total);
            if (depth >= column.total) return column.total;
            if (depth >= column.schist) return depth;
            int bed = column.bed[depth], room = column.top[depth];
            if (bed < 0) return room;
            long span = span(bed);
            int first = first(span), after = after(span);
            if (first >= after || depth < first) return room;
            return Math.max(room, depth < after ? first : after);
        }

        /**
         * The whole depths a bed fills at this column, from its first to the one after its last, packed with its number. The last bed asked
         * for is kept, for a band asks for its top and its rock.
         */
        private long span(int bed) {
            long known = last;
            if (known >>> 40 == bed + 1) return known;
            // A metre is the bed's where its middle is.
            double middle = column.start[bed] + column.thick[bed] / 2, half = half(bed);
            return last = (long) (bed + 1) << 40 | (long) (Mth.floor(middle - half - 0.5) + 1) << 20 | Mth.ceil(middle + half - 0.5);
        }

        private static int first(long span) { return (int) (span >>> 20) & 0xFFFFF; }
        private static int after(long span) { return (int) span & 0xFFFFF; }

        /** Half the bed's thickness at this column: nothing where it has pinched out, over about a sixth of its length, but for a {@link #BAND}. */
        private double half(int bed) {
            double wave = column.wave[bed], across = bed * 71.3, swell = noise.applyAsDouble(x / wave + across, z / wave - across);
            return column.thick[bed] / 2 * Mth.clamp(0.5 + 1.25 * swell, column.thick[bed] >= BAND ? 0.75 : 0, 1);
        }

        /** Dark schist stood on end, cut by upright dikes and sheets of pink granite, as the Zoroaster's are. */
        private BlockState schist(int depth) {
            // The dikes lean a little as they go down.
            double vein = noise.applyAsDouble((x + 0.22 * depth) / 95.0 + 813.1, (z - 0.13 * depth) / 95.0 - 377.7);
            if (Math.abs(vein) < 0.075) return Blocks.GRANITE.defaultBlockState();
            return noise.applyAsDouble((x + 0.22 * depth) / 24.0 - 91.7, (z - 0.13 * depth) / 24.0 + 41.9) > 0.55 ? Blocks.TUFF.defaultBlockState() : column.basement;
        }
    }
}
