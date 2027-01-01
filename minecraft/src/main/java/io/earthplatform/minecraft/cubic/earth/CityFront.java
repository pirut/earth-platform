package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.CityUse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * The front of one building that is not a tower, a church or a villa on a warm coast, for streets-v4: a window grid of its own on every
 * wall, centred between the corners, with a lintel over each window and a sill under it, on a wall of one material. The city tiles
 * carry a height, a use for some and a colour for a few buildings, and nothing of windows, material or style. So the colour is the
 * map's where it has one; all else is a rule, by country, use, size and shape.
 */
record CityFront(Look look, Kind kind, boolean shop, double bay, double window, Block glazing, Block floor, Block plinth) {
    /** What a wall looks like. A sill is close to the wall's own colour, so that windows over each other don't join into a stripe. */
    record Look(Block wall, Block lintel, Block sill, Block cornice, @Nullable Block beam) {
        Look(Block wall, Block lintel, Block sill, Block cornice) { this(wall, lintel, sill, cornice, null); }
        /** The same with another wall, as the map has a colour for it. */
        Look of(Block mapped) {
            if (mapped == wall) return beam == null ? this : new Look(wall, lintel, sill, cornice);
            Block other = mapped == CALCITE ? SMOOTH_SANDSTONE : CALCITE;
            return new Look(mapped, lintel == mapped ? other : lintel, mapped, cornice == mapped ? other : cornice);
        }
    }

    /** A town house in a row with a flat roof, any other home, large buildings by what they are for, and a hall with few windows. */
    enum Kind { ROW, HOUSE, FLATS, OFFICE, HALL }

    /** Where a wall column lies in the window grid. A post is on the line between two windows. */
    static final int PLAIN = 0, WINDOW = 1, POST = 2;
    /** Added to the place of a column in the long side of a town house, which stands against the next one. */
    static final int PARTY = 4;
    /** Added to that at full size where the next house really stands. */
    static final int BLIND = 8;

    private static final Look BRICK = new Look(BRICKS, SMOOTH_SANDSTONE, POLISHED_GRANITE, SMOOTH_QUARTZ);
    private static final Look BRICK_BROWN = new Look(BRICKS, LIGHT_GRAY_TERRACOTTA, POLISHED_GRANITE, BROWN_TERRACOTTA);
    private static final Look BRICK_WHITE = new Look(BRICKS, CALCITE, POLISHED_GRANITE, SMOOTH_QUARTZ);
    private static final Look BRICK_RED = new Look(TERRACOTTA, SMOOTH_SANDSTONE, BRICKS, SMOOTH_SANDSTONE);
    private static final Look BRICK_RED_SAND = new Look(TERRACOTTA, LIGHT_GRAY_TERRACOTTA, BRICKS, SANDSTONE);
    private static final Look BRICK_DARK = new Look(MUD_BRICKS, CALCITE, PACKED_MUD, SMOOTH_QUARTZ);
    private static final Look BROWNSTONE = new Look(LIGHT_GRAY_TERRACOTTA, PACKED_MUD, POLISHED_GRANITE, BROWN_TERRACOTTA);
    private static final Look BROWNSTONE_GRAY = new Look(LIGHT_GRAY_TERRACOTTA, POLISHED_ANDESITE, POLISHED_GRANITE, POLISHED_ANDESITE);
    private static final Look BROWNSTONE_WARM = new Look(PACKED_MUD, LIGHT_GRAY_TERRACOTTA, MUD_BRICKS, MUD_BRICKS);
    private static final Look LIMESTONE = new Look(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE, CUT_SANDSTONE);
    private static final Look LIMESTONE_WHITE = new Look(SMOOTH_SANDSTONE, CALCITE, CUT_SANDSTONE, CALCITE);
    private static final Look SANDSTONES = new Look(CUT_SANDSTONE, SMOOTH_SANDSTONE, SANDSTONE, SMOOTH_SANDSTONE);
    private static final Look GRAYSTONE = new Look(STONE_BRICKS, SMOOTH_SANDSTONE, POLISHED_ANDESITE, POLISHED_ANDESITE);
    private static final Look WHITE = new Look(CALCITE, POLISHED_DIORITE, SMOOTH_QUARTZ, POLISHED_DIORITE);
    private static final Look WHITE_PAINT = new Look(WHITE_CONCRETE, SMOOTH_QUARTZ, CALCITE, SMOOTH_QUARTZ);
    private static final Look CREAM = new Look(SMOOTH_SANDSTONE, CALCITE, CUT_SANDSTONE, SMOOTH_QUARTZ);
    private static final Look PEACH = new Look(WHITE_TERRACOTTA, CALCITE, WHITE_TERRACOTTA, SMOOTH_QUARTZ);
    private static final Look PALE_GRAY = new Look(POLISHED_DIORITE, CALCITE, DIORITE, SMOOTH_STONE);
    private static final Look GRAY = new Look(LIGHT_GRAY_CONCRETE, POLISHED_DIORITE, POLISHED_ANDESITE, SMOOTH_STONE);
    private static final Look GRAY_BRICK = new Look(TUFF_BRICKS, POLISHED_ANDESITE, POLISHED_TUFF, SMOOTH_STONE);
    private static final Look TILED = new Look(CLAY, SMOOTH_STONE, CLAY, SMOOTH_STONE);
    private static final Look OCHER = new Look(YELLOW_TERRACOTTA, CALCITE, YELLOW_TERRACOTTA, SMOOTH_QUARTZ);
    private static final Look RED = new Look(RED_TERRACOTTA, CALCITE, RED_TERRACOTTA, SMOOTH_QUARTZ);
    private static final Look ORANGE = new Look(ORANGE_TERRACOTTA, SMOOTH_SANDSTONE, ORANGE_TERRACOTTA, SMOOTH_SANDSTONE);
    private static final Look PINK = new Look(PINK_TERRACOTTA, CALCITE, PINK_TERRACOTTA, CALCITE);
    private static final Look BLUE = new Look(LIGHT_BLUE_TERRACOTTA, CALCITE, LIGHT_BLUE_TERRACOTTA, CALCITE);
    private static final Look RED_WOOD = new Look(MANGROVE_PLANKS, SMOOTH_QUARTZ, MANGROVE_PLANKS, SMOOTH_QUARTZ);
    private static final Look BROWN_WOOD = new Look(SPRUCE_PLANKS, DARK_OAK_PLANKS, SPRUCE_PLANKS, DARK_OAK_PLANKS);
    private static final Look ADOBE = new Look(PACKED_MUD, SMOOTH_SANDSTONE, PACKED_MUD, MUD_BRICKS);
    private static final Look ADOBE_RED = new Look(TERRACOTTA, WHITE_TERRACOTTA, TERRACOTTA, PACKED_MUD);
    /** White or cream plaster between dark beams. */
    private static final Look TIMBER = new Look(WHITE_TERRACOTTA, DARK_OAK_PLANKS, WHITE_TERRACOTTA, DARK_OAK_PLANKS, DARK_OAK_PLANKS);
    private static final Look TIMBER_WHITE = new Look(CALCITE, SPRUCE_PLANKS, CALCITE, SPRUCE_PLANKS, SPRUCE_PLANKS);

    /**
     * What fronts are like in one part of the world.
     *
     * @param homes  walls of homes: first those that are usual, of which a street mostly shares one, then those of one house in ten
     * @param blocks the same for the larger buildings
     * @param rows   the same for town houses in a row under flat roofs, or null where those are like any other home
     * @param plinth what the lowest course is made of
     * @param wide   whether homes have wide windows
     */
    record Kit(Look[][] homes, Look[][] blocks, @Nullable Look[][] rows, Block plinth, boolean wide) {}

    static final Kit DUTCH = new Kit(set(usual(BRICK_WHITE, BRICK, BRICK_RED, BRICK_WHITE, BRICK_DARK), WHITE, PEACH, GRAYSTONE),
            set(usual(BRICK, BRICK_WHITE, BRICK_DARK, BRICK_RED), CREAM, GRAY), null, STONE_BRICKS, true);
    static final Kit GERMAN = new Kit(set(usual(CREAM, PEACH, TIMBER, WHITE, CREAM, PALE_GRAY, TIMBER_WHITE), OCHER, PINK, BRICK),
            set(usual(CREAM, PEACH, PALE_GRAY, WHITE), BRICK, OCHER, SANDSTONES), null, STONE_BRICKS, false);
    /** From Poland's neighbours to Mongolia: the same plaster, but no timber frames. */
    static final Kit EASTERN = new Kit(set(usual(CREAM, PEACH, WHITE, CREAM, PALE_GRAY), OCHER, PINK, BRICK), GERMAN.blocks, null, STONE_BRICKS, false);
    static final Kit DANISH = new Kit(set(usual(OCHER, BRICK_WHITE, CREAM, RED, PEACH, BRICK_RED), WHITE, ORANGE, GRAY),
            set(usual(BRICK_WHITE, BRICK_RED, CREAM, PEACH), RED, WHITE, GRAY, OCHER), null, STONE_BRICKS, true);
    static final Kit NORDIC = new Kit(set(usual(RED_WOOD, WHITE_PAINT, CREAM, OCHER), BROWN_WOOD, GRAY, PEACH),
            set(usual(CREAM, PEACH, OCHER, BRICK), WHITE, GRAY, RED), null, STONE_BRICKS, false);
    static final Kit BRITISH = new Kit(set(usual(BRICK_WHITE, BRICK_DARK, BRICK_RED, BRICK), WHITE, CREAM, GRAYSTONE),
            set(usual(BRICK_WHITE, LIMESTONE_WHITE, BRICK_DARK, BRICK_RED), WHITE, GRAY, GRAYSTONE), null, STONE_BRICKS, false);
    static final Kit FRENCH = new Kit(set(usual(LIMESTONE_WHITE, WHITE, LIMESTONE, CREAM, PEACH), TIMBER, BRICK, GRAYSTONE),
            set(usual(LIMESTONE, LIMESTONE_WHITE, SANDSTONES, WHITE), PEACH, BRICK, GRAY), null, STONE_BRICKS, false);
    static final Kit MEDITERRANEAN = new Kit(set(usual(CREAM, PEACH, LIMESTONE, WHITE, CREAM), OCHER, ORANGE, PINK),
            set(usual(CREAM, PEACH, LIMESTONE, PEACH), OCHER, BRICK, ORANGE, WHITE), null, STONE_BRICKS, false);
    static final Kit AMERICAN = new Kit(set(usual(WHITE_PAINT, CREAM, BRICK_WHITE, GRAY, WHITE), BLUE, BRICK_DARK, OCHER, BROWN_WOOD),
            set(usual(BRICK, BRICK_BROWN, BRICK_RED, BRICK_DARK), LIMESTONE, GRAY, WHITE),
            set(usual(BRICK_BROWN, BROWNSTONE, BRICK_RED_SAND, BROWNSTONE_WARM, BRICK, BROWNSTONE_GRAY), LIMESTONE, PALE_GRAY, BRICK_DARK), STONE_BRICKS, false);
    static final Kit LATIN = new Kit(set(usual(WHITE_PAINT, CREAM, PEACH, WHITE), OCHER, PINK, BLUE, ORANGE),
            set(usual(CREAM, WHITE, PEACH, PALE_GRAY), BRICK, OCHER, GRAY), null, SMOOTH_STONE, false);
    static final Kit ANDEAN = new Kit(set(usual(WHITE, ADOBE, CREAM, PEACH), BRICK_RED, OCHER, BLUE),
            set(usual(WHITE, CREAM, PEACH), GRAYSTONE, ADOBE, BRICK_RED), null, STONE_BRICKS, false);
    static final Kit AFRICAN = new Kit(set(usual(CREAM, PEACH, ADOBE_RED, WHITE), GRAY, OCHER, BLUE),
            set(usual(CREAM, WHITE, PEACH), GRAY, OCHER, BRICK), null, SMOOTH_STONE, false);
    static final Kit DESERT = new Kit(set(usual(LIMESTONE, PEACH, ADOBE, CREAM), WHITE, SANDSTONES),
            set(usual(LIMESTONE, CREAM, PEACH, SANDSTONES), WHITE, GRAY), null, SANDSTONE, false);
    /** The red earth walls of Marrakesh and the towns round it. */
    static final Kit MOROCCAN = new Kit(set(usual(ADOBE_RED, PEACH, ADOBE, ADOBE_RED), CREAM, WHITE),
            set(usual(ADOBE_RED, PEACH, ADOBE), CREAM, WHITE), null, PACKED_MUD, false);
    static final Kit INDIAN = new Kit(set(usual(CREAM, PEACH, WHITE, GRAY), PINK, BLUE, OCHER, BRICK),
            set(usual(CREAM, PEACH, GRAY, WHITE), PINK, BRICK), null, SMOOTH_STONE, false);
    static final Kit TROPICAL = new Kit(set(usual(WHITE, CREAM, WHITE_PAINT, PEACH), BROWN_WOOD, OCHER, BLUE),
            set(usual(CREAM, WHITE, PALE_GRAY, PEACH), GRAY, OCHER), null, SMOOTH_STONE, true);
    static final Kit CHINESE = new Kit(set(usual(WHITE, GRAY_BRICK, PALE_GRAY, CREAM), BRICK, PEACH, GRAY),
            set(usual(PALE_GRAY, CREAM, PEACH, GRAY), BRICK, WHITE, TILED), null, SMOOTH_STONE, true);
    static final Kit JAPANESE = new Kit(set(usual(WHITE, CREAM, PALE_GRAY, WHITE_PAINT, PEACH), BROWN_WOOD, GRAY, ADOBE),
            set(usual(PALE_GRAY, TILED, CREAM, WHITE, GRAY), PEACH, BRICK, BRICK_DARK), null, SMOOTH_STONE, true);
    static final Kit AUSTRALIAN = new Kit(set(usual(BRICK, BRICK_RED, SANDSTONES, BRICK_WHITE, CREAM), WHITE_PAINT, BRICK_DARK, GRAY),
            set(usual(BRICK, LIMESTONE, BRICK_RED, CREAM), GRAY, WHITE, BRICK_DARK), null, SMOOTH_STONE, true);

    private static final Map<String, Kit> COUNTRIES = new HashMap<>();
    private static final Map<CityRoofKit, Kit> OTHERS = new HashMap<>();
    static {
        in(DUTCH, "Netherlands", "Belgium");
        in(DANISH, "Denmark");
        in(NORDIC, "Sweden", "Norway", "Finland", "Iceland", "Faroe Islands", "Greenland", "Åland", "Estonia");
        in(BRITISH, "United Kingdom", "Ireland", "Isle of Man", "Guernsey", "Jersey");
        in(MOROCCAN, "Morocco", "Western Sahara");
        OTHERS.put(CityRoofKit.RED_TILE, GERMAN);
        OTHERS.put(CityRoofKit.SLATES, FRENCH);
        OTHERS.put(CityRoofKit.NORTHERN, EASTERN);
        OTHERS.put(CityRoofKit.SOUTHERN, MEDITERRANEAN);
        OTHERS.put(CityRoofKit.AMERICAN, AMERICAN);
        OTHERS.put(CityRoofKit.LATIN, LATIN);
        OTHERS.put(CityRoofKit.HIGHLAND, LATIN);
        OTHERS.put(CityRoofKit.ANDEAN, ANDEAN);
        OTHERS.put(CityRoofKit.AFRICAN, AFRICAN);
        OTHERS.put(CityRoofKit.DESERT, DESERT);
        OTHERS.put(CityRoofKit.INDIAN, INDIAN);
        OTHERS.put(CityRoofKit.TROPICAL, TROPICAL);
        OTHERS.put(CityRoofKit.CHINESE, CHINESE);
        OTHERS.put(CityRoofKit.JAPANESE, JAPANESE);
        OTHERS.put(CityRoofKit.AUSTRALIAN, AUSTRALIAN);
    }

    private static final Block[] PANES = {GRAY_STAINED_GLASS, LIGHT_GRAY_STAINED_GLASS, GRAY_STAINED_GLASS};
    private static final Block[] BOARDS = {OAK_PLANKS, SPRUCE_PLANKS, BIRCH_PLANKS, OAK_PLANKS, DARK_OAK_PLANKS};

    private static Look[] usual(Look... looks) { return looks; }
    private static Look[][] set(Look[] usual, Look... rare) { return new Look[][] {usual, rare}; }

    private static void in(Kit kit, String... countries) {
        for (String country : countries) if (COUNTRIES.put(country, kit) != null) throw new IllegalStateException(country);
    }

    /** The countries named here, for a test that the border data knows them. */
    static java.util.Set<String> countries() { return COUNTRIES.keySet(); }

    /** @param country as {@link CityRegions#at} names it, or empty: then it goes by the roofs of the place, which know its latitude and realm */
    static Kit kit(@Nullable String country, double latitude, CityRoofKit roofs) {
        // The Dutch islands of the Caribbean go by the same name.
        Kit known = "Netherlands".equals(country) && latitude < 30 ? null : COUNTRIES.get(country);
        return known != null ? known : OTHERS.get(roofs);
    }

    /** Half of the buildings share the usual look of their district, four in ten have another usual one, and one in ten a rare one. */
    static Look pick(Look[][] from, long district, long own) {
        long roll = Math.floorMod(own, 100L);
        Look[] set = from[roll < 90 ? 0 : 1];
        return set[(int) Math.floorMod(roll < 50 ? district : own >>> 8, (long) set.length)];
    }

    /**
     * @param use      what the map says it is for
     * @param home     whether it has rooms
     * @param row      whether it is a town house in a row under a flat roof
     * @param pitched  whether it has slopes
     * @param area     of its outline, in square metres
     * @param height   in blocks
     * @param hash     the building's own number
     * @param district one number for all buildings of a district
     * @param own      the building's own number, or that of the few lots round a large one
     */
    static CityFront of(Kit kit, CityUse use, boolean home, boolean row, boolean pitched, double area, int height, @Nullable Block mapped, long hash, long district, long own) {
        boolean shop = use == CityUse.RETAIL || use == CityUse.FOOD || home && use == CityUse.OFFICE
                || !home && use == CityUse.UNKNOWN && height >= 11 && area < 2500 && Math.floorMod(hash >>> 40, 5L) < 2;
        Kind kind = row ? Kind.ROW : home || height <= 14 && area <= 420 ? Kind.HOUSE
                : use == CityUse.INDUSTRIAL || use == CityUse.RETAIL && height <= 12 || use == CityUse.UNKNOWN && height <= 9 && area > 1500 ? Kind.HALL
                : use == CityUse.OFFICE || use == CityUse.CIVIC || use == CityUse.HEALTH || use == CityUse.EDUCATION || use == CityUse.CULTURE ? Kind.OFFICE : Kind.FLATS;
        Look look = pick(kind == Kind.ROW ? kit.rows : kind == Kind.HOUSE ? kit.homes : kit.blocks, mix(district), own);
        if (mapped != null) look = look.of(mapped);
        // Beams belong under an old pitched roof.
        if (look.beam != null && (!pitched || height > 16)) look = CREAM;
        long roll = hash >>> 44;
        int size = (int) Math.floorMod(roll, 3L);
        double bay = switch (kind) {
            case ROW -> 2;
            case HOUSE -> look.beam != null || size == 0 ? 3.8 : 3;
            case FLATS -> use == CityUse.WORSHIP ? 5 : 3 + size * .5;
            case OFFICE -> use == CityUse.OFFICE ? 3 : 4;
            case HALL -> 6;
        };
        double window = switch (kind) {
            case ROW -> 1;
            case HOUSE -> look.beam == null && (kit.wide || bay > 3.5) ? 2 : 1;
            case FLATS -> size == 0 || use == CityUse.WORSHIP ? 1 : 2;
            case OFFICE -> 2;
            case HALL -> 3;
        };
        return new CityFront(look, kind, shop, bay, window,
                // People look out of the windows of their homes, and the dark panes of an office are like dirty ones there.
                home || kind == Kind.ROW || kind == Kind.HOUSE ? LIGHT_GRAY_STAINED_GLASS : PANES[(int) Math.floorMod(roll >>> 2, 3L)],
                home || kind == Kind.HOUSE ? BOARDS[(int) Math.floorMod(roll >>> 4, 5L)] : SMOOTH_STONE,
                kind == Kind.ROW ? LIGHT_GRAY_TERRACOTTA : kit.plinth);
    }

    /** How many blocks the lowest floor of a town house lies over the ground where it has a stoop: one for each step up to the door. */
    static final int STOOP = 2;
    /** How far a street can be from the middle of a front with a stoop. */
    private static final double STREET = 22;

    /** What a town house knows of the lots round it, for full size only: the blocks its lowest floor is raised by, and what may touch its walls. */
    record Beside(int stoop, List<CityHome.Lot> lots) {
        static final Beside NONE = new Beside(0, List.of());

        /** Whether another building stands on the block next to a wall, which then is a wall between two houses. */
        boolean touches(double x, double z) { return CityHome.built(lots, x, z); }
    }

    /** Known from the map alone, so it is the same whoever asks. */
    static Beside beside(CityBuilding home, double scale, boolean lived) {
        CitySource.Features around = home.nearby(CityHome.STREET);
        List<CityHome.Lot> lots = around.buildings().stream().map(CityHome.Lot::new).toList();
        boolean stoop = lived && stoop(home, around, lots, scale);
        return new Beside(stoop ? STOOP : 0, lots.stream().filter(lot -> lot.west <= home.maxX + 2 && lot.east >= home.minX - 2
                && lot.north <= home.maxZ + 2 && lot.south >= home.minZ - 2).toList());
    }

    /**
     * Whether steps fit before every block of the wall the front door belongs in, which has to look at a street close by: on
     * open, nearly level ground clear of the neighbours and of what hangs over it, of water, of the paving of any road, and with
     * room to stand before them.
     */
    private static boolean stoop(CityBuilding home, CitySource.Features around, List<CityHome.Lot> lots, double scale) {
        double[] outline = home.rings.getFirst();
        CityHome.Facing front = CityHome.street(outline, around, lots);
        if (front.road() == null || front.away() > STREET || !CityHome.street(front.road().kind())) return false;
        int i = front.wall(), j = i == 0 ? outline.length - 2 : i - 2;
        double dx = outline[i] - outline[j], dz = outline[i+1] - outline[j+1], length = Math.hypot(dx, dz);
        if (length < 3) return false;
        dx /= length;
        dz /= length;
        boolean clockwise = CityBuilding.clockwise(outline);
        double nx = clockwise ? dz : -dz, nz = clockwise ? -dx : dx;
        List<Road> close = new ArrayList<>();
        List<CityRoads> paved = new ArrayList<>();
        for (Road road : around.roads()) {
            if (road.bridge() || road.layer() != 0) continue;
            CityRoads design = CityRoads.design(road, CityPlan.rank(road.kind()), scale);
            if (away(road, (outline[i] + outline[j]) / 2, (outline[i+1] + outline[j+1]) / 2) > length / 2 + design.extent + 6) continue;
            close.add(road);
            paved.add(design);
        }
        int columns = (int) Math.ceil(length - 2) + 1;
        for (int c = 0; c < columns; c++) {
            double along = 1 + (length - 2) * c / (columns - 1);
            int last = 0;
            boolean step = false;
            for (int k = 0, most = STOOP + 2; k < most; k++) {
                double x = outline[j] + along*dx + (k + .5)*nx, z = outline[j+1] + along*dz + (k + .5)*nz;
                if (CityHome.built(lots, x, z)) return false;
                // Counted in half blocks. A slab counts as high as it is, as it does for the porch.
                int halves = home.terrain().footing((int) Math.floor(x), (int) Math.floor(z));
                int footing = halves == CityPlan.NO_FOOTING ? halves : halves + 1 >> 1;
                if (footing == CityPlan.NO_FOOTING || Math.abs(footing - home.ground) > 1 || k > 0 && Math.abs(footing - last) > 1) return false;
                last = footing;
                int tread = home.ground + STOOP - k;
                if (!CityHome.clear(Math.max(footing, tread), CityHome.over(lots, home.terrain(), x, z))) return false;
                // Ground that lies a block lower takes one more step.
                boolean before = step;
                step = k < STOOP || k == STOOP && footing < tread;
                if (step && k == STOOP) most++;
                // The steps keep off the sidewalk too, and people come down on something else than the carriageway.
                for (int r = 0; r < close.size() && (step || before); r++)
                    if (away(close.get(r), x, z) < (step ? paved.get(r).extent : paved.get(r).radius) + .5) return false;
            }
        }
        return true;
    }

    private static double away(Road road, double x, double z) {
        double dx = road.endX() - road.x(), dz = road.endZ() - road.z(), square = dx*dx + dz*dz;
        double t = square == 0 ? 0 : Math.clamp(((x - road.x())*dx + (z - road.z())*dz) / square, 0, 1);
        return Math.hypot(road.x() + t*dx - x, road.z() + t*dz - z);
    }

    private static final Map<Kit, BlockState[]> UNDERS = new java.util.concurrent.ConcurrentHashMap<>();
    /** The walls of the raised ground of a town far away, for each of {@link CityHorizon}'s twelve looks: four low ones, four higher, and downtown. */
    static BlockState[] unders(Kit kit) {
        return UNDERS.computeIfAbsent(kit, k -> {
            Look[][] low = {k.homes[0], k.rows == null ? k.homes[0] : k.rows[0]};
            BlockState[] out = new BlockState[13];
            for (int i = 0; i < 4; i++) {
                out[1 + i] = low[i / 2][i * low[i / 2].length / 4].wall.defaultBlockState();
                out[5 + i] = k.blocks[0][i * k.blocks[0].length / 4].wall.defaultBlockState();
            }
            return out;
        });
    }

    private static long mix(long district) { return CityBuilding.mix(district ^ 0x46726f6e7473L); }

    /**
     * The place of a column in the grid of its wall. The grid leaves the corner blocks alone and goes by the distance from the
     * middle of the wall, so it is the same from both ends and does not depend on which way round the map drew the outline.
     *
     * @param along from one end of the wall
     * @param off   blocks from its middle, east to west or north to south, whichever the wall mostly runs. The blocks of a slanted
     *              wall are one apart that way, but not along the wall, where a window could fall between two of them.
     * @param step  how far the wall goes from one such block to the next
     * @param side  whether it is a long side of the building
     */
    int place(double along, double length, double off, double step, boolean side) {
        boolean corner = corner(Math.min(along, length - along));
        int place = corner ? PLAIN : grid(off, (length - 2) / step);
        // The corners belong to the street front, whose cornice runs from house to house.
        return side && kind == Kind.ROW && !corner ? PARTY + place : place;
    }

    /** Whether a block of a wall so far from its end is the corner. */
    static boolean corner(double end) { return end < 1 - NEARLY; }

    /**
     * @param off   blocks from the middle of a wall
     * @param inner blocks between those at the corners
     */
    private int grid(double off, double inner) {
        if (inner < .5 || off > inner/2 + NEARLY) return PLAIN;
        // The last window may stand right beside the corner block, so only the bays between need all of their width.
        int count = Math.max(1, (int) Math.floor((inner + 1)/bay + NEARLY));
        double wide = (inner + 1)/count, half = Math.max(1, Math.min(window, inner))/2;
        // With an odd number of bays there is one in the middle, else a line between two.
        double from = off - (count % 2 == 0 ? wide/2 : 0), at = from - wide*Math.rint(from/wide);
        // The outer edge of a window belongs to it, the inner one does not. That leaves a block of wall between any two.
        if (at > -half + NEARLY && at <= half + NEARLY) return WINDOW;
        double line = Math.abs(wide/2 - Math.abs(at));
        return line < .5 - NEARLY && off < inner/2 - .5 - NEARLY ? POST : PLAIN;
    }

    /**
     * The same for a building with a round outline, whose sides are too short for a grid each: it runs right round.
     *
     * @param along from the corner where it starts, either way
     */
    int round(double along, double length) {
        double wide = length/Math.max(1, Math.floor(length/bay + NEARLY)), at = Math.abs(along) % wide - wide/2;
        return Math.abs(at) < Math.min(window, wide/2)/2 - NEARLY ? WINDOW : Math.abs(at) > wide/2 - .5 + NEARLY ? POST : PLAIN;
    }
    /** Block centres often lie just on the edge of a window. */
    private static final double NEARLY = 1e-6;

    /**
     * The block of an outside wall under the eaves.
     *
     * @param floor   blocks over the lowest floor's own
     * @param storey  blocks from one floor to the next
     * @param storeys how many there are; what is left over them under a roof is no storey, and has no windows
     * @param below   blocks up to the eaves, or to the top of a wall under a flat roof
     * @param flat    whether the roof is flat
     * @param ground  whether the wall stands on the ground
     */
    Block wall(int place, boolean corner, int floor, int storey, int storeys, int below, boolean flat, boolean ground) {
        // A flat roof has a cornice, over a frieze on a town house, but not on its long sides.
        if (flat && below == 1) return kind == Kind.ROW && (place & PARTY) == 0 ? look.lintel : look.wall;
        // The wall between two houses.
        if (place >= BLIND) return look.wall;
        place &= PARTY - 1;
        if (shop && ground && floor <= storey && below > 2) return floor == storey ? look.cornice : corner || place == POST ? look.wall : glazing;
        if (kind == Kind.HALL) return place == WINDOW && floor > 1 && below <= (flat ? 3 : 2) ? glazing : look.wall;
        int row = floor % storey;
        if (look.beam != null && floor >= storey && (row == 0 || corner || place == POST)) return look.beam;
        if (place != WINDOW || floor > storeys * storey) return look.wall;
        if (row == 0) return look.lintel;
        // Under low eaves the block at the floor is all the window there is.
        return row == 1 && below > 2 ? kind == Kind.HOUSE && storey < 4 ? look.wall : look.sill : glazing;
    }

    /**
     * The same from a street away, in voxels of two blocks: the windows of large buildings by the same grid, in a solid block
     * between the colour of the glass and that of the wall. Homes are plain, as their windows are smaller than a voxel.
     */
    Block distant(int place, int floor, int storey, int storeys, int below) {
        return (kind == Kind.FLATS || kind == Kind.OFFICE) && place == WINDOW && floor % storey >= (storey > 3 ? storey - 2 : 2) && floor < storeys * storey && below > 1
                ? shade(look.wall) : look.wall;
    }

    /** What a window comes to beside a wall: darker by day, but never so much that far walls turn into a pattern. */
    private static Block shade(Block wall) {
        if (wall == CLAY || wall == STONE_BRICKS || wall == BROWN_TERRACOTTA || wall == GRAY_CONCRETE || wall == POLISHED_BLACKSTONE) return LIGHT_GRAY_CONCRETE;
        int c = wall.defaultMapColor().col;
        return (c >> 16 & 255) * 299 + (c >> 8 & 255) * 587 + (c & 255) * 114 > 165000 ? CLAY : CYAN_TERRACOTTA;
    }

    /** The top course of a wall under a flat roof. */
    Block rim(int place) { return (place & PARTY) != 0 ? look.wall : look.cornice; }

    /**
     * A gable over the eaves.
     *
     * @param room whether there is a room behind it under the roof, which gets its windows here
     */
    Block gable(int place, boolean corner, int floor, int storey, boolean room) {
        if (room && floor % storey > 1 && place < BLIND && (place & PARTY - 1) == WINDOW) return glazing;
        return look.beam != null && (floor % storey == 0 || corner || place == POST) ? look.beam : look.wall;
    }
}
