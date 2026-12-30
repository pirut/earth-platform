package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.FieldShapes;
import io.earthplatform.geography.GeoPoint;
import io.earthplatform.geography.globe.GlobeProjection;
import io.earthplatform.minecraft.cubic.gen.SurfaceGenerator.Surface;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;
import java.util.function.IntPredicate;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Real fields drawn as fields (#343), in worlds pinned to {@link #PIN}. On WorldCover cropland, where Fields of The
 * World has a field, the field gets one crop, a grass strip at its edges and, where the country has them, a hedge or a
 * row of trees. Elsewhere the ground is as before.
 *
 * <p>A field's crop depends on its own name alone: a number made from the name, and the part of the world the 100 km
 * satellite square the name starts with lies in. So one field has one crop wherever it is asked from, across every
 * border. Which columns get fields at all also follows the column's own climate and slope.
 *
 * <p>Where the field data cannot be had, the column is not made yet ({@link MissingTerrainException}), as with canopy
 * heights and city maps: a cube made green instead would be saved green beside cubes with fields. Offline, ground whose
 * fields were never downloaded stays green.
 */
final class FieldRules {
    /** The value of {@code earth.farmland} for real fields. */
    static final String PIN = EarthGenerator.FARMLAND_FIELDS;
    /** Far levels up to this one show each field's own crop colour; coarser ones a mix, without reading fields. */
    static final int LAST_FIELD_LEVEL = 4;

    /** Degrees to a side of the squares fields are asked for in: a few kilometres. */
    private static final double CELL = 0.04;
    /** Squares kept; all are dropped when there are more. */
    private static final int MOST_CELLS = 128;
    /** The most a column's four neighbours may rise or fall, summed, for a crop to stand on it. */
    static final int STEEPEST = 2;
    /** How far into a field its grass strip and its hedge reach, in blocks. */
    private static final double STRIP = 1.5, HEDGE = 0.9;

    enum Crop { WHEAT, CARROTS, POTATOES, BEETROOT, STUBBLE, GRASS, FALLOW }

    enum Bound { NONE, HEDGE, TREES }

    /** A part of the world: how many fields in a hundred grow each {@link Crop}, and how many have a hedge or trees. */
    enum Region {
        BOCAGE(new int[] {28, 3, 6, 6, 10, 42, 5}, Bound.HEDGE, 60),
        BRITISH(new int[] {30, 4, 6, 5, 10, 40, 5}, Bound.HEDGE, 60),
        LOW_COUNTRIES(new int[] {18, 10, 20, 15, 5, 30, 2}, Bound.TREES, 12),
        PO_VALLEY(new int[] {40, 5, 5, 8, 20, 15, 7}, Bound.TREES, 20),
        MEDITERRANEAN(new int[] {42, 4, 4, 2, 24, 6, 18}, Bound.NONE, 0),
        EUROPE(new int[] {38, 4, 8, 12, 16, 16, 6}, Bound.NONE, 0),
        NORTH_AMERICA(new int[] {42, 6, 18, 8, 16, 6, 4}, Bound.NONE, 0),
        SOUTH_ASIA(new int[] {62, 5, 10, 2, 10, 6, 5}, Bound.NONE, 0),
        ELSEWHERE(new int[] {36, 8, 10, 4, 18, 16, 8}, Bound.NONE, 0);

        private final int[] shares;
        final Bound bound;
        private final int bounded;

        Region(int[] shares, Bound bound, int bounded) {
            this.shares = shares;
            this.bound = bound;
            this.bounded = bounded;
        }

        static Region at(double latitude, double longitude) {
            if (latitude >= 45.5 && latitude < 50 && longitude >= -5.5 && longitude < 0.9) return BOCAGE;
            if (latitude >= 50 && latitude < 59 && longitude >= -10.7 && longitude < 1.6) return BRITISH;
            if (latitude >= 50.5 && latitude < 53.8 && longitude >= 2.5 && longitude < 7.3) return LOW_COUNTRIES;
            if (latitude >= 44.3 && latitude < 46 && longitude >= 7 && longitude < 13) return PO_VALLEY;
            if (latitude >= 30 && latitude < 44.3 && longitude >= -10 && longitude < 40) return MEDITERRANEAN;
            if (latitude >= 44.3 && latitude < 66 && longitude >= -10 && longitude < 60) return EUROPE;
            if (latitude >= 15 && longitude >= -140 && longitude < -52) return NORTH_AMERICA;
            if (latitude >= 5 && latitude < 37 && longitude >= 60 && longitude < 98) return SOUTH_ASIA;
            return ELSEWHERE;
        }

        Crop crop(long id) {
            int roll = (int) Long.remainderUnsigned(id, 100), sum = 0;
            for (Crop crop : Crop.values()) if (roll < (sum += shares[crop.ordinal()])) return crop;
            return Crop.GRASS;
        }

        Bound bound(long id) { return Long.remainderUnsigned(id >>> 17, 100) < bounded ? bound : Bound.NONE; }
    }

    /** The letters of UTM's 100 km squares from west to east, in turn by zone. */
    private static final String[] COLUMNS = {"ABCDEFGH", "JKLMNPQR", "STUVWXYZ"};

    /** The part of the world a field's name places it in. */
    static Region region(String name) {
        double[] at = square(name);
        return at == null ? Region.ELSEWHERE : Region.at(at[0], at[1]);
    }

    /**
     * The middle, roughly, of the satellite square a name such as {@code 30UYV_0_0-35518} starts with: its UTM zone, its
     * latitude band and its 100 km square's two letters. Null for a name of another shape.
     */
    @Nullable static double[] square(String name) {
        int digits = 0;
        while (digits < name.length() && digits < 2 && Character.isDigit(name.charAt(digits))) digits++;
        if (digits == 0 || name.length() < digits + 3) return null;
        int zone = Integer.parseInt(name.substring(0, digits));
        if (zone < 1 || zone > 60) return null;
        int band = "CDEFGHJKLMNPQRSTUVWX".indexOf(name.charAt(digits));
        int column = COLUMNS[(zone - 1) % 3].indexOf(name.charAt(digits + 1));
        int row = "ABCDEFGHJKLMNPQRSTUV".indexOf(name.charAt(digits + 2));
        if (band < 0 || column < 0 || row < 0) return null;
        // Rows repeat every 2,000 km, and start five letters on in even zones; the band says which repeat.
        if (zone % 2 == 0) row = (row + 15) % 20;
        double middle = -76 + 8 * band, south = middle < 0 ? 10_000_000 : 0, expected = south + middle * 111_132;
        double northing = row * 100_000.0 + 50_000;
        northing += Math.round((expected - northing) / 2_000_000) * 2_000_000.0;
        double latitude = (northing - south) / 111_132;
        double east = (column + 1) * 100_000.0 + 50_000 - 500_000;
        return new double[] {latitude, zone * 6 - 183 + east / (111_320 * Math.cos(Math.toRadians(latitude)))};
    }

    /** The fields over a box, as {@link FieldShapes#area} gives them. */
    interface Areas { Lookup area(double south, double west, double north, double east); }

    /** As {@link FieldShapes.Area#at}. */
    interface Lookup { FieldShapes.Hit at(double latitude, double longitude); }

    private static final Lookup NOTHING = (latitude, longitude) -> FieldShapes.Hit.NONE;

    private record Recent(long key, Lookup lookup) {}

    /** A thread's last answers: a column is asked about for its ground and again for what stands on it. */
    private static final class Answers {
        final long[] columns = new long[1 << 10];
        final FieldShapes.Hit[] hits = new FieldShapes.Hit[1 << 10];
    }

    private final Areas areas;
    private final boolean online;
    private final GlobeProjection grid;
    private final ConcurrentHashMap<Long, CompletableFuture<Lookup>> cells = new ConcurrentHashMap<>();
    private final ThreadLocal<Recent> recent = new ThreadLocal<>();
    private final ThreadLocal<Answers> answers = ThreadLocal.withInitial(Answers::new);

    FieldRules(Areas areas, boolean online, GlobeProjection grid) {
        this.areas = areas;
        this.online = online;
        this.grid = grid;
    }

    /** The field at a column, or {@link FieldShapes.Hit#NONE}. */
    FieldShapes.Hit at(int x, int z) {
        Answers memo = answers.get();
        long packed = (long) x << 32 | z & 0xFFFFFFFFL;
        int slot = (int) (packed * 0x9E3779B97F4A7C15L >>> 54);
        FieldShapes.Hit known = memo.hits[slot];
        if (known != null && memo.columns[slot] == packed) return known;
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        if (point == null) return FieldShapes.Hit.NONE;
        double latitude = point.latitude(), longitude = point.longitude();
        int row = (int) Math.floor(latitude / CELL), column = (int) Math.floor(longitude / CELL);
        long key = (long) row << 32 | column & 0xFFFFFFFFL;
        Recent last = recent.get();
        Lookup lookup = last != null && last.key == key ? last.lookup : cell(key, row, column);
        if (lookup == null) return FieldShapes.Hit.NONE;
        if (last == null || last.lookup != lookup) recent.set(new Recent(key, lookup));
        FieldShapes.Hit hit = lookup.at(latitude, longitude);
        memo.columns[slot] = packed;
        memo.hits[slot] = hit;
        return hit;
    }

    /** A square's fields, loading them; null on the server thread when they are not in memory, which never waits. */
    @Nullable private Lookup cell(long key, int row, int column) {
        CompletableFuture<Lookup> ready = cells.get(key);
        if ("Server thread".equals(Thread.currentThread().getName())) return ready != null && ready.isDone() ? ready.getNow(null) : null;
        if (ready == null) {
            CompletableFuture<Lookup> mine = new CompletableFuture<>();
            if (cells.size() >= MOST_CELLS) cells.clear();
            ready = cells.putIfAbsent(key, mine);
            if (ready == null) {
                ready = mine;
                try {
                    mine.complete(load(row, column));
                } catch (Throwable failure) {
                    cells.remove(key, mine);
                    mine.completeExceptionally(failure);
                }
            }
        }
        try {
            return ready.join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw failure;
        }
    }

    private Lookup load(int row, int column) {
        // A hair wide, so that rounding never leaves one of the square's own points outside it.
        double hair = 1e-9;
        try {
            return areas.area(Math.max(-90, row * CELL - hair), column * CELL - hair,
                    Math.min(90, (row + 1) * CELL + hair), (column + 1) * CELL + hair);
        } catch (MissingTerrainException missing) {
            // Offline nothing will ever come, so the ground stays as it was; online it is asked for again.
            if (!online) return NOTHING;
            throw missing;
        }
    }

    /** Loads the fields over a box, for a player arriving; from a worker thread only. */
    void prefetch(double south, double west, double north, double east) {
        for (int row = (int) Math.floor(south / CELL); row <= (int) Math.floor(north / CELL); row++) {
            for (int column = (int) Math.floor(west / CELL); column <= (int) Math.floor(east / CELL); column++) {
                cell((long) row << 32 | column & 0xFFFFFFFFL, row, column);
            }
        }
    }

    /**
     * The ground of a cropland column, or null to leave it as it was: outside every field, on a slope, in the cold, and
     * in rice country, where the paddies stay green.
     *
     * @param temperature the column's mean yearly temperature, °C
     * @param rain        its yearly rain, mm
     * @param voxel       the blocks a voxel is across: 1 up close
     */
    @Nullable Surface plot(int x, int z, double temperature, double rain, int slope, int voxel, Holder<Biome> plains) {
        if (temperature < -3 || rain > 1500 && temperature > 18 || slope > STEEPEST) return null;
        if (voxel > 1 << LAST_FIELD_LEVEL) return mixed(x, z, plains);
        FieldShapes.Hit hit = at(x, z);
        if (!hit.inField()) return null;
        double blocks = hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5);
        Region region = region(hit.name());
        if (blocks < STRIP) {
            // Trees root only in the strip, where the field has a row of them; a hedge stands on bare grass.
            Bound bound = region.bound(hit.id());
            int trees = bound == Bound.TREES ? 180 : 0;
            // The nearest far level draws no plants, so there the hedge is its leaves lying as ground.
            if (bound == Bound.HEDGE && voxel == 2 && blocks < HEDGE) {
                return new Surface(plains, leaves(), dirt(), 0, 0, 0, 0, 0, false);
            }
            // Mown short, so that the strip shows between two fields of grass.
            return new Surface(plains, grass(), dirt(), trees, 0, 0, 0, 0, false);
        }
        return switch (region.crop(hit.id())) {
            case WHEAT, CARROTS, POTATOES, BEETROOT -> new Surface(plains, Blocks.FARMLAND.defaultBlockState(), dirt(), 0, 0, 0, 0, 0, false);
            case STUBBLE -> new Surface(plains, grass(), dirt(), 0, 0, 0, 0, 0, false);
            case GRASS -> new Surface(plains, grass(), dirt(), 0, 0, 0, 450, 0, false);
            case FALLOW -> new Surface(plains, grass(), dirt(), 0, 0, 0, 250, 90, false);
        };
    }

    /** Beyond the levels that read fields: cropland in the mix of its crops' colours. */
    private Surface mixed(int x, int z, Holder<Biome> plains) {
        GeoPoint point = grid.tryGeographic(x + 0.5, z + 0.5);
        Region region = point == null ? Region.ELSEWHERE : Region.at(point.latitude(), point.longitude());
        long hash = (x * 0x9E3779B97F4A7C15L + z) * 0xBF58476D1CE4E5B9L;
        return new Surface(plains, farColour(region.crop(hash ^ hash >>> 31)), dirt(), 0, 0, 0, 0, 0, false);
    }

    private static BlockState grass() { return Blocks.GRASS_BLOCK.defaultBlockState(); }

    private static BlockState dirt() { return Blocks.DIRT.defaultBlockState(); }

    private static BlockState leaves() { return Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true); }

    /** The block that stands for a crop seen from far off, where no plants are drawn: never a brown one (#342). */
    private static BlockState farColour(Crop crop) {
        return switch (crop) {
            case WHEAT -> Blocks.HAY_BLOCK.defaultBlockState();
            case CARROTS, POTATOES, BEETROOT -> Blocks.MOSS_BLOCK.defaultBlockState();
            case STUBBLE, GRASS, FALLOW -> grass();
        };
    }

    /** What a far column shows: the crop's colour for farmland, which has no crop on it there. */
    Surface far(Surface made, int x, int z, int level) {
        if (level > LAST_FIELD_LEVEL || !made.top().is(Blocks.FARMLAND)) return made;
        FieldShapes.Hit hit = at(x, z);
        if (!hit.inField()) return made;
        BlockState top = farColour(region(hit.name()).crop(hit.id()));
        return new Surface(made.biome(), top, made.under(), made.trees(), made.spruce(), made.birch(), made.grass(), made.flowers(), made.ferns(), made.broadleaf(), made.scrub());
    }

    /**
     * Stands the crops, bales and hedges on a cube's ground.
     *
     * @param ground the ground's height at a column
     * @param open   whether the column, as {@code z * 16 + x} in the cube, has ground and room for a field's plants
     */
    void plant(LevelChunkSection section, int cx, int cy, int cz, IntBinaryOperator ground, IntPredicate open) {
        int y0 = cy << 4;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4), y = ground.applyAsInt(x, z) + 1 - y0;
            // A hedge may stand two high, so its upper block can be the first of the cube above its foot's.
            if (y < -1 || y > 15 || !open.test(i)) continue;
            FieldShapes.Hit hit = at(x, z);
            if (!hit.inField()) continue;
            Region region = region(hit.name());
            double blocks = hit.edgeMetres() / grid.groundMetresPerBlock(x + 0.5, z + 0.5);
            BlockState plant = null, above = null;
            Block under = null;
            if (blocks < STRIP) {
                if (region.bound(hit.id()) == Bound.HEDGE && blocks < HEDGE) {
                    under = Blocks.GRASS_BLOCK;
                    plant = leaves();
                    if (Math.floorMod(x * 31 + z * 17, 7) < 2) above = plant;
                }
            } else {
                Crop crop = region.crop(hit.id());
                under = crop == Crop.STUBBLE ? Blocks.GRASS_BLOCK : Blocks.FARMLAND;
                plant = switch (crop) {
                    case WHEAT -> grown(Blocks.WHEAT);
                    case CARROTS -> grown(Blocks.CARROTS);
                    case POTATOES -> grown(Blocks.POTATOES);
                    case BEETROOT -> grown(Blocks.BEETROOTS);
                    // Bales left in rows.
                    case STUBBLE -> Math.floorMod(x, 9) == 4 && Math.floorMod(z, 6) == 2 && blocks > 3 ? Blocks.HAY_BLOCK.defaultBlockState() : null;
                    case GRASS, FALLOW -> null;
                };
            }
            if (plant == null) continue;
            // The ground is in this cube unless the plant is at its foot; there the caller has answered for it.
            if (y > 0 && !section.getBlockState(i & 15, y - 1, i >> 4).is(under)) continue;
            if (y >= 0) {
                BlockState here = section.getBlockState(i & 15, y, i >> 4);
                // Short grass and flowers that the ground's own scattering put there give way.
                if (!here.isAir() && !(here.canBeReplaced() && here.getFluidState().isEmpty())) continue;
                section.setBlockState(i & 15, y, i >> 4, plant, false);
                changed = true;
            }
            if (above != null && y < 15 && section.getBlockState(i & 15, y + 1, i >> 4).isAir()) {
                section.setBlockState(i & 15, y + 1, i >> 4, above, false);
                changed = true;
            }
        }
        if (changed) section.recalcBlockCounts();
    }

    private static BlockState grown(Block crop) {
        CropBlock block = (CropBlock) crop;
        return block.getStateForAge(block.getMaxAge());
    }
}
