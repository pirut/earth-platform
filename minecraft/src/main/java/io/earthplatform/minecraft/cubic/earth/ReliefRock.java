package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.WorldCoverSource;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Cliff, outcrop, scree and gully materials for worlds with a relief pin. Materials only: no column's
 * height changes, so every peak stays as surveyed. Where they lie follows the survey's own slope and hollows.
 */
final class ReliefRock {
    private ReliefRock() {}

    /**
     * The survey's shape at a column, in metres of rise per metre of ground.
     *
     * @param slope  slope over a few tens of metres
     * @param above  uphill slope within about 60 m: the steepest interval in v1, the gentler in v2
     * @param hollow how much the column lies below its neighbours, per metre of their distance; negative on ribs
     * @param range  height range within about 200 m, in metres
     */
    record Shape(double slope, double above, double hollow, double range) {}

    /** Ground flatter than this, or than {@link #FOOT}, is left alone. */
    static final double FOOT = 0.35, HILL = 0.4;

    /** Elevation in metres at a place given in metres east and south of the column. */
    @FunctionalInterface interface Heights { double at(double east, double south); }

    /** The shape of the ground round a column, or null where it is too gentle for any of these materials. */
    static Shape shape(Heights h) { return shape(h, false); }

    /**
     * V2 requires both uphill intervals to rise steeply, so a single survey join cannot imply a face. It also
     * reads the slope no steeper than the sustained flanks and discounts curvature they do not support.
     */
    static Shape shape(Heights h, boolean v2) {
        double here = h.at(0, 0), e = h.at(12, 0), w = h.at(-12, 0), s = h.at(0, 12), n = h.at(0, -12);
        double gx = (e - w) / 24, gz = (s - n) / 24, slope = Math.hypot(gx, gz);
        if (!(slope >= FOOT)) return null;
        double ux = gx / slope, uz = gz / slope;
        // A centred difference still sees a survey step however wide its span. Check the flanks separately,
        // reusing the inner samples: a step cannot make both outer intervals steep along the same axis.
        double flankX = sustained((w - h.at(-32, 0)) / 20, (h.at(32, 0) - e) / 20);
        double flankZ = sustained((n - h.at(0, -32)) / 20, (h.at(0, 32) - s) / 20);
        double flank = Math.hypot(flankX, flankZ);
        if (!(flank >= FOOT)) return null;
        slope = Math.min(slope, v2 ? flank : 1.35 * flank);
        if (!(slope >= FOOT)) return null;
        double up = h.at(ux * 24, uz * 24), far = h.at(ux * 56, uz * 56);
        double nearRise = (up - here) / 24, farRise = (far - up) / 32;
        double above = v2 ? Math.min(nearRise, farRise) : Math.max(nearRise, farRise);
        double a = h.at(200, 0), b = h.at(-200, 0), c = h.at(0, 200), d = h.at(0, -200);
        double range = Math.max(here, Math.max(Math.max(a, b), Math.max(c, d)))
                - Math.min(here, Math.min(Math.min(a, b), Math.min(c, d)));
        double hollow = (e + w + s + n - 4 * here) / 4 / 12;
        // A join can also masquerade as a rib or hollow. Take off as much as the inner gradient departs from
        // the flanks: with no threshold, a small step cannot slip under it.
        if (v2) {
            double unsupported = (Math.abs(gx - flankX) + Math.abs(gz - flankZ)) / 2;
            hollow = Math.copySign(Math.max(0, Math.abs(hollow) - unsupported), hollow);
        }
        return new Shape(slope, above, hollow, range);
    }

    /** Slope supported on both sides; opposite signs describe a crest or hollow, not a continuous flank. */
    private static double sustained(double before, double after) {
        return before * after > 0 ? Math.copySign(Math.min(Math.abs(before), Math.abs(after)), before) : 0;
    }

    /** Only natural open ground: never snow, ice, water, towns, fields or wetland. */
    static boolean natural(int cover) {
        return cover == WorldCoverSource.TREE_COVER || cover == WorldCoverSource.SHRUBLAND || cover == WorldCoverSource.GRASSLAND
                || cover == WorldCoverSource.BARE || cover == WorldCoverSource.MOSS_AND_LICHEN;
    }

    /**
     * @param lithology a class of {@link EarthMaps}
     * @param broad     noise about -1 to 1 over tens of metres, for patches
     * @param kind      a second such noise, for which rock shows
     * @param bedY      the column's height in blocks with the beds' gentle dip added
     */
    static Surface apply(Surface s, int cover, Shape shape, int lithology, double rain, double temperature,
                         double broad, double kind, int bedY) {
        if (shape == null || !natural(cover)) return s;
        BlockState top = s.top();
        boolean rock = top.is(Blocks.STONE);
        boolean soil = top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.COARSE_DIRT) || top.is(Blocks.PODZOL);
        boolean loose = top.is(Blocks.GRAVEL) || top.is(Blocks.SAND) || top.is(Blocks.RED_SAND);
        if (!rock && !soil && !loose) return s;
        boolean arid = rain < 450, wooded = cover == WorldCoverSource.TREE_COVER;
        double slope = shape.slope();
        // Coarse surveys round a mountain's faces off, so where the country is high and steep a gentler reading is a cliff.
        double cliff = (wooded ? 1.4 : shape.range() > 150 ? 0.85 : 0.98) + 0.12 * broad;
        if (slope >= cliff) {
            // Hollows down a face that is not sheer collect its rubble.
            if (shape.hollow() > 0.06 && slope < 1.4) return loose(s, Blocks.GRAVEL.defaultBlockState());
            return bare(s, rock(lithology, arid, kind, bedY));
        }
        // Already bare: show which rock it is.
        if (rock) return slope >= HILL ? bare(s, rock(lithology, arid, kind, bedY)) : s;
        // Sand below a cliff's slope is a dune face or wash, not rock.
        if (top.is(Blocks.SAND) || top.is(Blocks.RED_SAND)) return s;
        // Scree at the foot of a face: the ground above is far steeper than here.
        if (!wooded && slope < 0.85 && shape.above() >= 0.95 && shape.above() - slope > 0.25 && broad + 2 * Math.max(0, shape.hollow()) > -0.25)
            return loose(s, Blocks.GRAVEL.defaultBlockState());
        if (slope < HILL || wooded) return s;
        boolean lush = rain > 1500 && temperature > 18;
        // Outcrops break out of ordinary hills' steeper flanks and ribs, more of them the drier and steeper the ground.
        double outcrop = broad + (slope - HILL) * 1.2 - Math.min(0, shape.hollow()) * 3 + (arid ? 0.2 : 0) - (lush ? 0.2 : 0);
        if (outcrop > 0.65) return bare(s, rock(lithology, arid, kind, bedY));
        // Thin soil washes out of the hollows in dry and seasonal country.
        if (rain < 800 && shape.hollow() > 0.02 && slope > 0.55) return loose(s, Blocks.COARSE_DIRT.defaultBlockState());
        return s;
    }

    private static Surface bare(Surface s, BlockState top) {
        return new Surface(s.biome(), top, Blocks.STONE.defaultBlockState(), 0, 0, 0, 0, 0, false);
    }

    private static Surface loose(Surface s, BlockState top) {
        boolean dirt = top.is(Blocks.COARSE_DIRT);
        return new Surface(s.biome(), top, dirt ? Blocks.DIRT.defaultBlockState() : Blocks.STONE.defaultBlockState(), 0, s.spruce(), s.birch(),
                dirt ? s.grass() / 4 : 0, dirt ? s.grass() / 4 : 0, false, s.broadleaf(), s.scrub());
    }

    /** The rock a face shows: its class from the lithology map, in level beds where it was laid down. */
    static BlockState rock(int lithology, boolean arid, double kind, int bedY) {
        int bed = Math.floorMod(Math.floorDiv(bedY, 4) * 0x5851F42D, 101);
        BlockState stone = Blocks.STONE.defaultBlockState(), andesite = Blocks.ANDESITE.defaultBlockState();
        return switch (lithology) {
            case EarthMaps.ACID_PLUTONIC, EarthMaps.INTERMEDIATE_PLUTONIC ->
                    kind > 0.3 ? Blocks.DIORITE.defaultBlockState() : kind < -0.3 ? andesite : stone;
            case EarthMaps.BASIC_VOLCANIC, EarthMaps.BASIC_PLUTONIC ->
                    kind > 0.2 ? Blocks.SMOOTH_BASALT.defaultBlockState() : kind < -0.35 ? Blocks.TUFF.defaultBlockState() : stone;
            case EarthMaps.ACID_VOLCANIC, EarthMaps.INTERMEDIATE_VOLCANIC, EarthMaps.PYROCLASTIC ->
                    kind > 0.2 ? andesite : kind < -0.2 ? Blocks.TUFF.defaultBlockState() : stone;
            case EarthMaps.CARBONATE -> bed < 30 ? Blocks.DIORITE.defaultBlockState() : arid && bed > 85 ? Blocks.CALCITE.defaultBlockState() : stone;
            case EarthMaps.SILICICLASTIC, EarthMaps.MIXED_SEDIMENTARY, EarthMaps.SEDIMENT -> arid
                    ? bed < 45 ? Blocks.SANDSTONE.defaultBlockState() : bed < 70 ? Blocks.TERRACOTTA.defaultBlockState() : stone
                    : bed < 25 ? andesite : stone;
            case EarthMaps.METAMORPHIC -> kind > 0.25 ? andesite : kind < -0.35 ? Blocks.TUFF.defaultBlockState() : stone;
            default -> kind < -0.25 ? andesite : stone;
        };
    }
}
