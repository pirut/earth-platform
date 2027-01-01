package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.FieldShapes;

/**
 * What stands between real fields: which kind of boundary a part of the world has, and which columns are on it.
 * The kinds follow what is seen there, as the table's sources describe; the boxes and the shares are our own rough
 * reading of them, not a dataset. Nothing is downloaded for it.
 */
final class FieldEdges {
    private FieldEdges() {}

    enum Kind {
        /** Nothing known: the plain grass strip a field always had. */
        NONE,
        /** Open fields: one crop meets the next. */
        OPEN,
        HEDGE,
        /** Dry stone, a block high. */
        WALL,
        /** Water in a trench a block wide. */
        DITCH,
        /** Grass margins, some with a farm track; posts and rails round pasture. */
        MARGIN,
        /** Grass margins, some with a shelter belt of trees; posts and rails round pasture. */
        BELT,
        /** A low earth bank, such as holds water on a field. */
        BUND
    }

    /** A box of latitudes and longitudes, and how many edges in a hundred there carry the kind's own feature. */
    private record Rule(double south, double north, double west, double east, Kind kind, int share) {
        boolean holds(double latitude, double longitude) {
            return latitude >= south && latitude < north && longitude >= west && longitude < east;
        }
    }

    /** The first box that holds a place decides. */
    private static final Rule[] TABLE = {
            // Open-field country. https://en.wikipedia.org/wiki/Beauce ("the granary of France", large unhedged fields)
            new Rule(47.9, 48.6, 1.0, 2.3, Kind.OPEN, 0),
            // The black-earth steppe of Ukraine and the Cerrado's mechanised farms.
            // https://en.wikipedia.org/wiki/Field_system (open fields)
            new Rule(44.5, 52.2, 23, 40, Kind.OPEN, 0),
            new Rule(-24, -3, -60, -42, Kind.OPEN, 0),
            // Dry stone walls: Connemara and the Burren, the Yorkshire Dales, Scotland.
            // https://en.wikipedia.org/wiki/Burren https://en.wikipedia.org/wiki/Yorkshire_Dales https://en.wikipedia.org/wiki/Dry_stone
            new Rule(52.8, 54.3, -10.7, -8.7, Kind.WALL, 90),
            new Rule(53.95, 54.5, -2.6, -1.7, Kind.WALL, 90),
            new Rule(55.35, 59, -7.8, -1.6, Kind.WALL, 70),
            // Hedgerows: the rest of Ireland, England and Wales, Brittany and Normandy.
            // https://en.wikipedia.org/wiki/Bocage
            new Rule(51.4, 55.4, -10.7, -5.9, Kind.HEDGE, 85),
            new Rule(49.9, 55.35, -5.8, 1.8, Kind.HEDGE, 80),
            new Rule(47.2, 49.8, -5.2, 0.9, Kind.HEDGE, 75),
            // Drained polders: Flevoland, the Dutch and Flemish low coast, Friesland and Groningen.
            // https://en.wikipedia.org/wiki/Flevoland https://en.wikipedia.org/wiki/Polder
            new Rule(52.25, 52.9, 5.2, 5.95, Kind.DITCH, 90),
            new Rule(51.1, 53.5, 3.3, 5.2, Kind.DITCH, 85),
            new Rule(52.9, 53.5, 5.2, 7.2, Kind.DITCH, 85),
            // Shelter belts on the US Great Plains. https://en.wikipedia.org/wiki/Great_Plains_Shelterbelt
            new Rule(30, 49, -104, -96, Kind.BELT, 14),
            new Rule(36, 49, -96, -90, Kind.BELT, 5),
            // Punjab's levelled, banked fields, on both sides of the border. https://en.wikipedia.org/wiki/Levee
            // (irrigation levees round paddies)
            new Rule(29.5, 32.6, 73, 77, Kind.BUND, 100),
            // Paddy country whose climate is not the one told as rice country: Japan, Korea and the lower Yangtze.
            // https://en.wikipedia.org/wiki/Paddy_field
            new Rule(30, 46, 129.5, 146, Kind.BUND, 100),
            new Rule(33, 39, 124.5, 129.5, Kind.BUND, 100),
            new Rule(28, 32.5, 104, 122, Kind.BUND, 100),
            // The rest of farmed Europe: grass margins and tracks.
            new Rule(36, 71, -10, 40, Kind.MARGIN, 20),
    };

    /** How wide a line is, in blocks, so that a slanting one still joins up; and a shelter belt. */
    static final double WIDTH = 1.4, BELT_WIDTH = 3;
    /**
     * The widest gap between two fields' outlines that one line serves, in metres. Where they lie further apart,
     * something is likely between them, such as a lane: a line midway would be lost under it, so each field has its own.
     */
    static final double SHARED_METRES = 3;
    /** Blocks from one opening in a line to the next. */
    static final int GATES = 40;

    private static final Rule ELSEWHERE = new Rule(-90, 90, -180, 180, Kind.NONE, 0);
    /** Rice paddies anywhere in monsoon Asia. */
    private static final Rule PADDY = new Rule(-11, 40, 60, 150, Kind.BUND, 100);

    private static Rule rule(double latitude, double longitude, boolean paddy) {
        for (Rule rule : TABLE) if (rule.holds(latitude, longitude)) return rule;
        return paddy && PADDY.holds(latitude, longitude) ? PADDY : ELSEWHERE;
    }

    /** @param paddy whether the climate is rice country's */
    static Kind kind(double latitude, double longitude, boolean paddy) { return rule(latitude, longitude, paddy).kind; }

    /** Whether an edge between these two fields, or round this one, carries its country's own feature. */
    static boolean has(double latitude, double longitude, boolean paddy, long pair) {
        return Long.remainderUnsigned(pair >>> 7, 100) < rule(latitude, longitude, paddy).share;
    }

    /** One number for an edge, the same from both of its fields. */
    static long pair(FieldShapes.Border border) {
        if (!shared(border)) return border.id();
        long a = Math.min(border.id(), border.otherId()), b = Math.max(border.id(), border.otherId());
        long hash = (a * 0x9E3779B97F4A7C15L + b) * 0xBF58476D1CE4E5B9L;
        return hash ^ hash >>> 31;
    }

    /**
     * Whether one line serves both outlines. Between the two, and inside either, the signed distances add up to the gap
     * between them, or to less than nothing by as much as they overlap, so every column that sees both answers alike.
     */
    static boolean shared(FieldShapes.Border border) {
        return border.otherMetres() != FieldShapes.Border.FAR && Math.abs(border.metres() + border.otherMetres()) <= SHARED_METRES;
    }

    /**
     * Whether a column is on the line of an edge: midway between two fields that lie close, so that both share it, and
     * else just inside a field's own outline.
     *
     * @param block ground metres to a block
     * @param width blocks across the line
     */
    static boolean on(FieldShapes.Border border, double block, double width) {
        double across = width * block;
        // Closed at both ends where it is shared, so that samples two blocks apart never both miss a line two wide.
        if (shared(border)) return Math.abs(border.otherMetres() - border.metres()) <= across;
        return border.metres() <= 0 && border.metres() > -across;
    }
}
