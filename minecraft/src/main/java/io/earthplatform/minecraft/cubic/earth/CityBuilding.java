package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CityKind;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CityUse;
import io.earthplatform.geography.globe.RotatingCache;
import io.earthplatform.minecraft.cubic.earth.rooms.Element;
import io.earthplatform.minecraft.cubic.earth.rooms.HomeCell;
import io.earthplatform.minecraft.cubic.earth.rooms.HomePlan;
import java.lang.ref.WeakReference;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import javax.annotation.Nullable;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static net.minecraft.world.level.block.Blocks.*;

/** Architecture follows the footprint's own axes. No local chunk coordinate is used for decoration. */
final class CityBuilding {
    private static final Logger LOG = LoggerFactory.getLogger("earthplatform");
    private record Palette(Block wall, Block trim, Block frame, Block glazing, Block roof, Block floor) {}
    private static final Palette[] HOMES = {
        new Palette(BRICKS, SMOOTH_SANDSTONE, DARK_OAK_PLANKS, LIGHT_GRAY_STAINED_GLASS, DEEPSLATE_TILES, OAK_PLANKS),
        new Palette(WHITE_TERRACOTTA, STRIPPED_SPRUCE_WOOD, SPRUCE_PLANKS, GRAY_STAINED_GLASS, DARK_OAK_PLANKS, BIRCH_PLANKS),
        new Palette(CALCITE, POLISHED_ANDESITE, WHITE_CONCRETE, LIGHT_BLUE_STAINED_GLASS, TUFF_BRICKS, OAK_PLANKS),
        new Palette(STRIPPED_OAK_WOOD, DARK_OAK_WOOD, BIRCH_PLANKS, GRAY_STAINED_GLASS, DEEPSLATE_BRICKS, SPRUCE_PLANKS),
        new Palette(STONE_BRICKS, POLISHED_TUFF, SMOOTH_QUARTZ, LIGHT_GRAY_STAINED_GLASS, WAXED_WEATHERED_CUT_COPPER, DARK_OAK_PLANKS)
    };
    private static final Palette[] WARM = {
        new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, STRIPPED_ACACIA_WOOD, BROWN_STAINED_GLASS, ORANGE_TERRACOTTA, BIRCH_PLANKS),
        new Palette(WHITE_CONCRETE, SMOOTH_QUARTZ, POLISHED_ANDESITE, CYAN_STAINED_GLASS, RED_TERRACOTTA, SMOOTH_STONE),
        new Palette(TERRACOTTA, SANDSTONE, DARK_OAK_PLANKS, LIGHT_GRAY_STAINED_GLASS, MUD_BRICKS, OAK_PLANKS),
        new Palette(WHITE_TERRACOTTA, SMOOTH_SANDSTONE, STRIPPED_BIRCH_WOOD, LIGHT_BLUE_STAINED_GLASS, BRICKS, SMOOTH_STONE)
    };
    private static final Palette[] BLOCKS = {
        new Palette(BRICKS, POLISHED_GRANITE, SMOOTH_SANDSTONE, GRAY_STAINED_GLASS, TUFF_BRICKS, OAK_PLANKS),
        new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, CALCITE, LIGHT_GRAY_STAINED_GLASS, DEEPSLATE_TILES, BIRCH_PLANKS),
        new Palette(LIGHT_GRAY_TERRACOTTA, POLISHED_ANDESITE, DIORITE, CYAN_STAINED_GLASS, STONE_BRICKS, SMOOTH_STONE),
        new Palette(WHITE_TERRACOTTA, POLISHED_DIORITE, WHITE_CONCRETE, GRAY_STAINED_GLASS, WAXED_OXIDIZED_CUT_COPPER, BIRCH_PLANKS),
        new Palette(PACKED_MUD, MUD_BRICKS, SANDSTONE, BROWN_STAINED_GLASS, GRAY_TERRACOTTA, SPRUCE_PLANKS)
    };
    private static final Palette[] STONE_BLOCKS = {
        new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, BONE_BLOCK, GRAY_STAINED_GLASS, DEEPSLATE_BRICKS, BIRCH_PLANKS),
        new Palette(WHITE_TERRACOTTA, POLISHED_DIORITE, WHITE_CONCRETE, GRAY_STAINED_GLASS, POLISHED_TUFF, OAK_PLANKS),
        new Palette(CALCITE, SMOOTH_QUARTZ, STRIPPED_BIRCH_WOOD, LIGHT_GRAY_STAINED_GLASS, DEEPSLATE_TILES, BIRCH_PLANKS),
        new Palette(CUT_SANDSTONE, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE, GRAY_STAINED_GLASS, STONE_BRICKS, BIRCH_PLANKS),
        new Palette(SMOOTH_SANDSTONE, BONE_BLOCK, POLISHED_DIORITE, GRAY_STAINED_GLASS, STONE_BRICKS, BIRCH_PLANKS),
        new Palette(CALCITE, SMOOTH_SANDSTONE, POLISHED_ANDESITE, LIGHT_GRAY_STAINED_GLASS, STONE_BRICKS, BIRCH_PLANKS)
    };
    private static final Palette[] TOWERS = {
        new Palette(CYAN_TERRACOTTA, POLISHED_DEEPSLATE, LIGHT_GRAY_CONCRETE, CYAN_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(WHITE_CONCRETE, SMOOTH_QUARTZ, POLISHED_DIORITE, LIGHT_BLUE_STAINED_GLASS, QUARTZ_BRICKS, SMOOTH_STONE),
        new Palette(GRAY_CONCRETE, BLACK_CONCRETE, POLISHED_BLACKSTONE, GRAY_STAINED_GLASS, POLISHED_ANDESITE, GRAY_CONCRETE),
        new Palette(CUT_SANDSTONE, SMOOTH_SANDSTONE, BONE_BLOCK, LIGHT_GRAY_STAINED_GLASS, POLISHED_TUFF, SMOOTH_STONE),
        new Palette(LIGHT_GRAY_CONCRETE, WHITE_CONCRETE, IRON_BLOCK, BLUE_STAINED_GLASS, STONE_BRICKS, POLISHED_ANDESITE)
    };

    /** Towers in streets-v4: most are pale gray, white or beige, some are blue glass or brick, and one in twelve is dark. */
    private static final Palette[] PALE_TOWERS = {
        new Palette(WHITE_CONCRETE, SMOOTH_QUARTZ, POLISHED_DIORITE, LIGHT_BLUE_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(LIGHT_GRAY_CONCRETE, POLISHED_DIORITE, SMOOTH_STONE, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, POLISHED_ANDESITE),
        new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, BONE_BLOCK, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(CALCITE, POLISHED_DIORITE, LIGHT_GRAY_CONCRETE, LIGHT_BLUE_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(CLAY, SMOOTH_QUARTZ, LIGHT_GRAY_CONCRETE, LIGHT_BLUE_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(WHITE_TERRACOTTA, SMOOTH_SANDSTONE, CALCITE, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, BIRCH_PLANKS),
        new Palette(POLISHED_DIORITE, WHITE_CONCRETE, SMOOTH_STONE, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(LIGHT_GRAY_CONCRETE, WHITE_CONCRETE, POLISHED_ANDESITE, CYAN_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(SMOOTH_QUARTZ, WHITE_CONCRETE, CALCITE, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(CUT_SANDSTONE, SMOOTH_SANDSTONE, WHITE_TERRACOTTA, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE),
        new Palette(BRICKS, SMOOTH_SANDSTONE, LIGHT_GRAY_CONCRETE, LIGHT_GRAY_STAINED_GLASS, SMOOTH_STONE, OAK_PLANKS),
        new Palette(GRAY_CONCRETE, POLISHED_ANDESITE, LIGHT_GRAY_CONCRETE, GRAY_STAINED_GLASS, SMOOTH_STONE, SMOOTH_STONE)
    };
    /** Belfries, gate towers and the like. */
    private static final Palette[] OLD_TOWERS = {
        new Palette(STONE_BRICKS, POLISHED_ANDESITE, STONE_BRICKS, GRAY_STAINED_GLASS, STONE_BRICKS, OAK_PLANKS),
        new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, SANDSTONE, GRAY_STAINED_GLASS, STONE_BRICKS, OAK_PLANKS),
        new Palette(BRICKS, SMOOTH_SANDSTONE, BRICKS, GRAY_STAINED_GLASS, STONE_BRICKS, OAK_PLANKS),
        new Palette(CALCITE, POLISHED_ANDESITE, CALCITE, GRAY_STAINED_GLASS, STONE_BRICKS, OAK_PLANKS)
    };

    private static final Palette LIMESTONE = new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, BONE_BLOCK,
            GRAY_STAINED_GLASS, POLISHED_ANDESITE, SMOOTH_STONE);
    private static final Palette STEEL = new Palette(LIGHT_GRAY_CONCRETE, SMOOTH_QUARTZ, IRON_BLOCK,
            LIGHT_GRAY_STAINED_GLASS, POLISHED_ANDESITE, SMOOTH_STONE);
    private static final Palette BLUE_GLASS = new Palette(CYAN_TERRACOTTA, LIGHT_GRAY_CONCRETE, POLISHED_ANDESITE,
            CYAN_STAINED_GLASS, STONE_BRICKS, SMOOTH_STONE);

    // Warm-coast forms in detailed worlds. Zero keeps the original styles.
    private static final int BALCONY = 1, GLASS = 2, MEDITERRANEAN = 3, MODERN = 4, COTTAGE = 5;
    // What is left of a building: a low solid block with sloping sides, as the tombs of a desert, broken walls, or low steps.
    private static final int MASTABA = 1, WALLS = 2, MOUND = 3;
    /** Square metres, without its courtyards, over which a ruin is a platform or a pyramid, not a house that lost its roof. */
    private static final int LARGE_RUIN = 2000;
    private static final Palette DESERT_RUIN = new Palette(SANDSTONE, CUT_SANDSTONE, SANDSTONE, SANDSTONE, SANDSTONE, SANDSTONE);
    private static final Palette RUIN = new Palette(STONE_BRICKS, COBBLESTONE, STONE_BRICKS, STONE_BRICKS, STONE_BRICKS, STONE_BRICKS);
    private static final Palette JUNGLE_RUIN = new Palette(MOSSY_STONE_BRICKS, STONE_BRICKS, STONE_BRICKS, STONE_BRICKS, STONE_BRICKS, STONE_BRICKS);
    private static final Palette LAVA_RUIN = new Palette(ANDESITE, COBBLESTONE, ANDESITE, ANDESITE, ANDESITE, ANDESITE);
    // Rooftop kit: a stair and lift housing, or a small group of plant units.
    private static final int CORE = 1, PLANT = 2;
    // Stucco in the proportions seen along warm, sunny waterfronts: white, cream, peach.
    private static final Block[] STUCCO = {WHITE_CONCRETE, SMOOTH_SANDSTONE, CALCITE, WHITE_TERRACOTTA,
            SMOOTH_SANDSTONE, WHITE_CONCRETE, SMOOTH_QUARTZ, WHITE_TERRACOTTA};
    private static final Block[] MEMBRANES = {CALCITE, POLISHED_DIORITE, CALCITE, SMOOTH_QUARTZ};
    private static final Block[] METAL_ROOFS = {SMOOTH_STONE, POLISHED_DIORITE, WHITE_CONCRETE};
    // Average texture colours, for matching a mapped colour to a facade material.
    private static final Block[] CLADDING = {WHITE_CONCRETE, SMOOTH_QUARTZ, CALCITE, POLISHED_DIORITE, SMOOTH_SANDSTONE,
            SANDSTONE, WHITE_TERRACOTTA, PINK_TERRACOTTA, TERRACOTTA, ORANGE_TERRACOTTA, RED_TERRACOTTA, BRICKS,
            YELLOW_TERRACOTTA, BROWN_TERRACOTTA, LIGHT_GRAY_TERRACOTTA, LIGHT_GRAY_CONCRETE, CLAY, LIGHT_BLUE_TERRACOTTA,
            CYAN_TERRACOTTA, GREEN_TERRACOTTA, LIME_TERRACOTTA, GRAY_CONCRETE, POLISHED_BLACKSTONE, MUD_BRICKS};
    private static final int[] CLADDING_RGB = {0xcfd5d6, 0xece6df, 0xdfe0dc, 0xc1c1c3, 0xe0d6aa,
            0xd8cb9b, 0xd2b2a1, 0xa24e4f, 0x985e43, 0xa25426, 0x8f3d2e, 0x976253,
            0xba8523, 0x4d3324, 0x876b62, 0x7d7d73, 0xa0a6b3, 0x716d8a,
            0x575b5b, 0x4c532a, 0x677535, 0x36393d, 0x35303a, 0x89684f};

    /** The outline, then any courtyards, as x, z pairs in either direction. Shared: never write to them. */
    final List<double[]> rings;
    final double minX, maxX, minZ, maxZ;
    final int ground, base, height, top;
    final long id;
    /**
     * The building's own axes: (ax, az) is the unit direction of its longest wall. A point's place along them is
     * {@code u = ax*x + az*z - mid} and across them {@code v = ax*z - az*x - across}; the footprint reaches
     * {@code reach} blocks each way along and {@code depth} each way across.
     */
    final double ax, az, mid, across, depth, reach;
    /** The outline point that ends the longest wall, where the shell has its door. That wall starts at the point before it. */
    final int front;
    /** Blocks from one floor block to the next, columns from one window to the next, and blocks the roof rises above the eaves. */
    final int storey, bay, rise;
    /** How many storeys of a home reach up into its roof with more than their highest block, see {@link #levels}: 0 or 1. */
    private final int attic;
    /** The floor, counted in blocks from the lowest one, over a storey that is a block lower than the others, or far up if there is none. */
    private final int dip;
    private final int style, form;
    private final Palette palette;
    /** What the outer walls are made of. */
    final Block wall;
    final boolean tower, house;
    private final boolean hipped, parapet, mansard, coastal, terraced, solidRail;
    final Block roofMaterial;
    // Warm coast only: the opaque stand-in for glass in distant voxels, and the flat deck inside a tiled rim.
    private final Block proxy, deck;
    /** What roofs are like here, in streets-v4 only. Without it a building keeps the roof of the older styles. */
    @Nullable private final CityRoofKit kit;
    /** The slopes of this building, if it has any and its place has a {@link #kit}, and what covers them. */
    @Nullable final CityRoof roof;
    @Nullable final CityRoofKit.Tile tile;
    /** A slim old tower where pitched roofs are usual: stone with small windows and a pointed roof, not an office block. */
    final boolean belfry;
    /** A church, temple or mosque under a pitched roof: one hall with tall windows, never an office block however high it is. */
    final boolean nave;
    /** The walls and windows of a building in streets-v4 that is no tower, church or villa on a warm coast, or null. */
    @Nullable final CityFront facade;
    /** What fronts are like in that part of the world, or null. The rooms of a home go by it too. */
    @Nullable final CityFront.Kit region;
    /** A town house in a row. Only that has a stoop, or walls between it and the next one. */
    private final boolean row;
    /** What a town house in a row knows of its neighbours, see {@link #beside}. */
    private volatile CityFront.Beside beside;
    private final double scale;
    /** How far round a round outline each of its points lies from its westernmost one, and the first once more, or null: its windows go right round it. */
    @Nullable private final double[] arcs;
    private final long look;
    /** 0 unless this is a ruin. */
    private final int ruin;
    private final boolean bearing;
    /** Unknown in styles before streets-v4. */
    final CityUse use;
    /** What exactly it is, as far as its rooms go. */
    final CityKind kind;
    final long seed;
    private final boolean streets;
    // Only streets-v4 keeps these, for its rooms.
    private final CityPlan.Terrain terrain;
    private final CityBuilding split;
    /** The rooms for as long as {@link RoomPlans} or a cube being made holds them. */
    private volatile WeakReference<CityRooms> rooms;
    /** The rooms where nothing limits them, and of a building that has none. */
    private volatile CityRooms own;
    /** A home in streets-v4, see {@link CityHome#is}. Its front door faces the street, and its rooms are planned. */
    final boolean home;
    /** Any other building in streets-v4 with room for people. It has a front door too, or stairs from the part it stands on, see {@link CityIndoors}. */
    final boolean entered;
    /** The mapped building a surveyed tower was split from, or null. */
    @Nullable private final Building mapped;
    private volatile WeakReference<CityIndoors> indoors;
    /** What the map has of a place of worship, and the whole place if this is one of its parts: they stand on one floor, look alike and share one plan. */
    @Nullable final Building holy;
    @Nullable private final CityBuilding place;
    private volatile WeakReference<CityWorship> worship;
    /** The front doors of such a place, by the part they are in. */
    private volatile Map<Long, CityHome.Front> gates;
    private volatile CityHome.Front entrance;
    /** The columns that looking for the front door had to work out, for as long as they are about. */
    private volatile WeakReference<CityHome.Columns> columns;
    // Shared, as few of the many buildings are being planned at any moment.
    private static final ConcurrentHashMap<CityBuilding, CompletableFuture<CityRooms>> PLANNING = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<CityBuilding, CompletableFuture<CityWorship>> JOINING = new ConcurrentHashMap<>();
    private static final Set<CityBuilding> REQUESTED = ConcurrentHashMap.newKeySet();
    static final int MAX_REQUESTED = 16;
    /** The first buildings the planner failed on. The same building can be made again after it leaves the cache. */
    private static final int MOST_LOGGED = 256;
    private static final Set<Long> LOGGED = ConcurrentHashMap.newKeySet();

    /**
     * The building this is a part of, or itself. A surveyed tower is split into a podium and towers, each furnished
     * on its own; the id, outline and axes here are the same for all of them, so stairs and lifts can line up.
     */
    CityBuilding whole() { return split == null ? this : split; }

    /**
     * What is mapped within at least {@code margin} blocks of the whole building, itself left out: the neighbours that make
     * it a terrace, and the streets its walls can face. Meant for a {@link CityRooms} constructor. It is the same
     * whichever cube asks. It can wait for a download, and throws if the map can't be had yet; the cube is then made later.
     * The server thread never gets here through {@link #rooms()}. If it asks directly this always throws, even for a
     * map that is in memory.
     */
    CitySource.Features nearby(int margin) {
        CityBuilding all = whole();
        int x0 = (int) Math.floor(all.minX) - margin, z0 = (int) Math.floor(all.minZ) - margin;
        int wide = (int) Math.ceil(all.maxX - x0) + margin, deep = (int) Math.ceil(all.maxZ - z0) + margin;
        // Square windows no larger than the short side, so a long building doesn't ask for map far beyond its walls.
        int step = Math.min(Math.clamp(Math.min(wide, deep), 64, 256), Math.max(wide, deep));
        Map<Long, Building> buildings = new LinkedHashMap<>();
        Set<CitySource.Road> roads = new LinkedHashSet<>();
        for (int z = 0; z < deep; z += step) for (int x = 0; x < wide; x += step) {
            // The last window of a row or column is pulled back to end with it.
            CitySource.Features found = terrain == null ? null : terrain.nearby(
                    x0 + Math.max(0, Math.min(x, wide - step)), z0 + Math.max(0, Math.min(z, deep - step)), step);
            if (found == null) continue;
            for (Building b : found.buildings()) if (b.id() != all.id) buildings.putIfAbsent(b.id(), b);
            roads.addAll(found.roads());
        }
        return new CitySource.Features(List.copyOf(buildings.values()), List.copyOf(roads));
    }

    /**
     * This building's interior, planned on first use; null in styles before streets-v4. Ask for near cubes only.
     *
     * <p>Workers that ask at once share one plan, or its one failure, and a later request tries a failed plan again. The
     * server thread never plans or waits: without a plan it asks a worker for one and throws at once.
     */
    @Nullable CityRooms rooms() { return rooms(null); }

    /** What a cube reads of a building: its first column, and its heights with both ends. */
    record Cube(int x0, int z0, int y0, int y1) { }

    /** The same with all planned that one cube reads, as only some of the storeys of a large building are at first. */
    @Nullable private CityRooms rooms(@Nullable Cube cube) {
        if (!streets) return null;
        // A place of many parts is no building itself, but has the rooms of all of them.
        if (place != null && entered) return place.rooms(cube, true);
        return rooms(cube, home || entered);
    }

    @Nullable private CityRooms rooms(@Nullable Cube cube, boolean any) {
        CityRooms plan = own;
        if (plan == null) {
            WeakReference<CityRooms> kept = rooms;
            plan = kept == null ? null : kept.get();
        }
        if (plan != null && (cube == null || plan.ready(cube.x0, cube.z0, cube.y0, cube.y1))) return plan;
        // Nothing to plan, and nothing worth a worker.
        if (!any) return own = new CityRooms(this, null);
        Executor workers = terrain.roomWorkers();
        if (workers == null) return prepared(planRooms(), cube);
        if (REQUESTED.size() < MAX_REQUESTED && REQUESTED.add(this)) {
            try {
                workers.execute(() -> {
                    try { keepAwaited(prepared(planRooms(), cube)); }
                    catch (MissingTerrainException pending) { /* A later request can retry. */ }
                    finally { REQUESTED.remove(this); }
                });
            } catch (RuntimeException refused) {
                REQUESTED.remove(this);
                if (!(refused instanceof RejectedExecutionException)) throw refused;
            }
        }
        throw new MissingTerrainException("Awaiting the rooms of building " + id);
    }

    private static CityRooms prepared(CityRooms plan, @Nullable Cube cube) {
        if (cube != null) plan.prepare(cube.x0, cube.z0, cube.y0, cube.y1);
        return plan;
    }

    CityRooms takeRooms() { return takeRooms(null); }

    /** {@link #rooms()} for a cube that is about to be made and holds on to them until it is. */
    CityRooms takeRooms(@Nullable Cube cube) {
        CityRooms plan = rooms(cube);
        RoomPlans plans = terrain.roomPlans();
        if (plans != null && (home || entered || holy != null)) plans.use(plan);
        return plan;
    }

    /** Has rooms wait for the server thread, which comes back for them later. A worker needs none of that. */
    void awaitRooms(CityRooms plan) {
        if (terrain != null && terrain.roomWorkers() != null) keepAwaited(plan);
    }

    private void keepAwaited(CityRooms plan) {
        RoomPlans plans = terrain.roomPlans();
        if (plans != null && (home || entered || holy != null)) plans.await(plan);
    }

    private CityRooms planRooms() {
        return RotatingCache.singleFlight(PLANNING, this, () -> {
            WeakReference<CityRooms> kept = rooms;
            CityRooms plan = own != null ? own : kept == null ? null : kept.get();
            if (plan == null) {
                try { plan = terrain.planRooms(this); }
                catch (MissingTerrainException pending) { throw pending; }
                catch (RuntimeException bug) {
                    // Failing the cube would look like a map that never arrives.
                    logOnce(bug);
                    plan = new CityRooms(this, null);
                }
                RoomPlans plans = terrain.roomPlans();
                if (plans == null) own = plan;
                else {
                    plans.use(plan);
                    rooms = new WeakReference<>(plan);
                }
            }
            return plan;
        });
    }

    /**
     * The front door of a home and what leads to it. Worked out on first use, as only views at full size show them. Two
     * threads may both do so; they get the same.
     */
    CityHome.Front front() {
        CityHome.Front found = entrance;
        if (found != null) return found;
        try {
            if (holy != null && entered) return entrance = (place == null ? this : place).gates().getOrDefault(id, CityHome.Front.NONE);
            if (entered) return entrance = CityIndoors.of(this).front();
            CityHome.Start start = new CityHome.Start(this);
            found = start.front();
            // A near cube wants the rooms right after the door. A zoomed or far view never does.
            RoomPlans plans = terrain.roomPlans();
            if (plans != null) plans.begun(this, start);
        } catch (MissingTerrainException pending) { throw pending; }
        catch (RuntimeException bug) {
            logOnce(bug);
            found = CityHome.Front.NONE;
        }
        return entrance = found;
    }

    private Map<Long, CityHome.Front> gates() {
        Map<Long, CityHome.Front> found = gates;
        if (found == null) {
            // The doors of a cathedral come with its whole plan, which the server thread leaves to a worker, and which is kept for the cubes that need it next.
            rooms(null, true);
            found = gates;
        }
        // Not even a plan, if the planner failed.
        return found == null ? Map.of() : found;
    }

    /** Whether its windows are those of a church. */
    boolean stained() { return holy != null && kind == CityKind.CHURCH; }

    /** The place of worship this is one of the parts of, or null. */
    @Nullable CityBuilding place() { return place; }

    /** What a place of worship is made of, for as long as somebody has it. Whoever asks while it is worked out waits for that. */
    CityWorship worship() {
        WeakReference<CityWorship> kept = worship;
        CityWorship found = kept == null ? null : kept.get();
        return found != null ? found : RotatingCache.singleFlight(JOINING, this, () -> {
            WeakReference<CityWorship> other = worship;
            CityWorship made = other == null ? null : other.get();
            if (made == null) {
                made = new CityWorship(this);
                // Whoever finds the place asks for its doors next, so they come first.
                gates = made.gates();
                worship = new WeakReference<>(made);
            }
            return made;
        });
    }

    void keep(CityIndoors found) { indoors = new WeakReference<>(found); }
    @Nullable CityIndoors indoors() {
        WeakReference<CityIndoors> kept = indoors;
        return kept == null ? null : kept.get();
    }

    /** The other parts of a surveyed tower. */
    List<Building> siblings() { return mapped == null ? List.of() : terrain.parts(mapped).stream().filter(part -> part.id() != id).toList(); }

    /** Blocks between the lowest floor and the lid over the rooms. */
    int room() { return top - rise - (parapet ? 1 : 0) - bottom(); }
    /** Whether it steps back towards the top, or its windows stand behind balconies. */
    boolean steps() { return terraced; }
    boolean balconies() { return coastal && form == BALCONY && depth > 5; }

    /** How far from the outline the rooms begin on a storey that goes from one height to another. */
    double margin(int low, int high) {
        if (terraced && high >= top - Math.min(6, height / 10)) return 4.25;
        if (terraced && high >= top - Math.min(12, height / 5)) return 2.65;
        return balconies() && (low > ground || base != ground) ? 2.1 : 1.05;
    }

    void keep(CityHome.Columns found) { columns = new WeakReference<>(found); }

    HomePlan door() { return front().door(); }
    CityHome.Porch porch() { return front().porch(); }

    /** What {@link #front} has worked out already, if it is still there, or a fresh start. The caller has it to itself. */
    CityHome.Start takeStart() {
        RoomPlans plans = terrain.roomPlans();
        CityHome.Start start = plans == null ? null : plans.take(this);
        return start != null ? start : new CityHome.Start(this);
    }

    void logOnce(RuntimeException bug) {
        if (LOGGED.size() < MOST_LOGGED && LOGGED.add(id)) LOG.error("Could not plan all rooms of building {}; what is missing stays bare", id, bug);
    }

    CityPlan.Terrain terrain() { return terrain; }

    /**
     * What a town house in a row knows of its neighbours. Worked out on first use, as only views at full size show it: it asks for
     * the map round the house. Two threads may both do so; they get the same.
     */
    private CityFront.Beside beside() {
        CityFront.Beside found = beside;
        return found != null ? found : row ? beside = CityFront.beside(this, scale, (use == CityUse.HOME || use == CityUse.UNKNOWN)
                // Steps to a raised floor are not worth the storey over it.
                && height - 1 - CityFront.STOOP >= CityHome.STOREY + 3) : CityFront.Beside.NONE;
    }

    /** Blocks the lowest floor lies over the ground, with steps up to the front door. */
    int stoop() { return beside().stoop(); }
    /** The lowest floor, at full size. From afar a house has no stoop. */
    int bottom() { return row ? base + stoop() : base; }

    /**
     * The storeys under the eaves of a building with a {@link #facade}. Within a parapet the roof lies a block lower.
     *
     * @param loft whether rooms lie in the roof
     */
    private int storeys(Slice s, boolean loft) {
        int room = s.eave - (parapet ? 1 : 0) - s.bottom;
        // One that reaches up into the roof counts if its window is under the eaves.
        return Math.max(1, home ? CityHome.fit(room, storey) + (loft && storeyTop(room) ? 1 : 0) : entered && !nave ? CityIndoors.storeys(room).length : room / storey);
    }

    /** Whether the eaves are high enough for a window in the storey that reaches up into the roof. */
    private boolean storeyTop(int room) { return dip != Integer.MAX_VALUE || CityHome.fit(room, storey) * storey + 1 < room; }

    /** See {@link #arcs}. */
    @Nullable private static double[] arcs(double[] ring) {
        int sides = ring.length/2;
        if (sides < 8) return null;
        double[] out = new double[sides + 1];
        for (int i = 0; i < sides; i++) {
            int j = i == 0 ? sides - 1 : i - 1;
            double length = Math.hypot(ring[2*i] - ring[2*j], ring[2*i+1] - ring[2*j+1]);
            if (length >= 2.8) return null;
            out[i+1] = out[i] + length;
        }
        // Counted from the corner furthest west, whichever one the map has first.
        int first = 0;
        for (int i = 1; i < sides; i++) if (ring[2*i] < ring[2*first] || ring[2*i] == ring[2*first] && ring[2*i+1] < ring[2*first+1]) first = i;
        double start = out[first+1];
        for (int i = 0; i <= sides; i++) out[i] -= start;
        return out;
    }

    Block glazing() { return palette.glazing; }
    /** People live here: a window starts over a sill, and only a shop downstairs has glass down to the floor. */
    private boolean sill(int floor) { return home && !(floor < storey && (use == CityUse.RETAIL || use == CityUse.FOOD || use == CityUse.OFFICE)); }
    /** What closes a gap beside the front door where a window would lose its light to a wall. */
    Block pane(int height) { return height == 1 && sill(1) ? wall : palette.glazing; }
    Block floor() { return palette.floor; }
    /** What fills the gap between a slope and the lowest floor. */
    Block foundation() { return ruin != 0 ? wall : facade != null ? facade.plinth() : STONE_BRICKS; }

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    CityBuilding(Building feature, long seed, CityPlan.Terrain terrain) {
        rings = feature.rings();
        id = feature.id();
        use = feature.use();
        kind = feature.kind();
        this.seed = seed;
        streets = terrain.streetCities();
        this.terrain = streets ? terrain : null;
        holy = streets && use == CityUse.WORSHIP ? feature : null;
        Building around = holy == null ? null : feature.place() != null ? feature.place() : feature.parent();
        place = around == null ? null : terrain.building(around, seed);
        long hash = mix((place == null ? id : place.id) ^ seed);
        double[] outline = rings.getFirst();
        int face = 0;
        double longest = -1, dx = 1, dz = 0;
        double left = outline[0], right = left, north = outline[1], south = north;
        for (int i = 0, j = outline.length-2; i < outline.length; j=i, i+=2) {
            double x = outline[i], z = outline[i+1];
            left = Math.min(left, x); right = Math.max(right, x);
            north = Math.min(north, z); south = Math.max(south, z);
            double d = Math.hypot(x - outline[j], z - outline[j+1]);
            if (d > longest && d > 0) {
                face = i;
                longest = d;
                dx = (x - outline[j]) / d;
                dz = (z - outline[j+1]) / d;
            }
        }
        front = face;
        minX = left; minZ = north; maxX = right; maxZ = south;
        ax = dx; az = dz;
        double lo = Double.POSITIVE_INFINITY, hi = -lo, from = lo, to = hi;
        for (int i = 0; i < outline.length; i+=2) {
            double a = ax * outline[i] + az * outline[i+1], b = ax * outline[i+1] - az * outline[i];
            lo = Math.min(lo, a); hi = Math.max(hi, a);
            from = Math.min(from, b); to = Math.max(to, b);
        }
        mid = (lo + hi) / 2;
        across = (from + to) / 2;
        depth = Math.max(1, (to - from) / 2);
        reach = Math.max(1, (hi - lo) / 2);
        // A surveyed split retains the whole building's terrain anchor and facade choices.
        // Its own outline still controls orientation, windows, and footprint containment.
        boolean detailed = terrain.detailedCities();
        bearing = detailed && feature.parent() != null && feature.base() == 0;
        if (detailed && feature.parent() != null) {
            CityBuilding parent = new CityBuilding(feature.parent(), seed, terrain);
            split = streets ? parent : null;
            home = false;
            mapped = streets ? feature.parent() : null;
            ground = parent.ground;
            base = ground + feature.base();
            height = feature.height() - feature.base();
            top = ground + feature.height();
            tower = parent.tower;
            house = parent.house;
            belfry = parent.belfry;
            nave = parent.nave;
            coastal = parent.coastal;
            look = parent.look;
            form = parent.form;
            style = parent.style;
            palette = parent.palette;
            wall = parent.wall;
            proxy = parent.proxy;
            deck = parent.deck;
            storey = parent.storey;
            attic = 0;
            dip = Integer.MAX_VALUE;
            bay = parent.bay;
            kit = parent.kit;
            tile = parent.tile;
            facade = parent.facade;
            row = false;
            region = null;
            scale = 1;
            arcs = parent.facade == null ? null : arcs(outline);
            CityRoof slopes = bearing || parent.roof == null ? null : CityRoof.of(rings, 1, Math.min(parent.rise, Math.max(0, height - 3)), true);
            roof = slopes == null || slopes.rise == 0 ? null : slopes;
            rise = bearing ? 0 : roof != null ? roof.rise : kit != null ? 0 : Math.min(parent.rise, Math.max(0, height - 3));
            mansard = !bearing && parent.mansard;
            roofMaterial = parent.roofMaterial;
            hipped = parent.hipped;
            parapet = !bearing && parent.parapet;
            solidRail = parent.solidRail;
            terraced = false;
            ruin = 0;
            entered = streets && (!belfry || place != null) && room() >= 3;
            return;
        }
        split = null;
        mapped = null;
        int x = (int) Math.floor((left + right) / 2), z = (int) Math.floor((north + south) / 2);
        scale = terrain.scale(x, z);
        double area = (hi - lo) * depth * 2 * scale * scale;
        double latitude = Math.abs(terrain.latitude(x, z));
        int realm = terrain.realm(x, z);
        boolean warm = latitude < 36 || realm == Ecoregions.INDOMALAYAN;
        boolean stone = realm == Ecoregions.PALEARCTIC && latitude >= 42;
        if (streets && use == CityUse.RUINS && feature.base() == 0) {
            // The map has no heights for these, only its usual ones for a house.
            boolean desert = realm == Ecoregions.PALEARCTIC && latitude > 14 && latitude < 34 && terrain.dry(x, z);
            double covered = 0, half = Math.min(depth, reach)*scale;
            boolean courts = false;
            for (double[] ring : rings) {
                boolean court = court(ring);
                courts |= court;
                covered += court ? -CityHome.area(ring) : CityHome.area(ring);
            }
            ruin = covered*scale*scale > LARGE_RUIN ? MOUND : desert && rings.size() == 1 && covered > .8*(hi - lo)*(to - from) ? MASTABA : WALLS;
            ground = base = Math.max(terrain.land(x, z), terrain.water(x, z));
            height = ruin == MOUND ? courts ? 4 : half > 30 ? 8 : half > 18 ? 6 : 4 : 3 + (int) Math.floorMod(hash >>> 5, 2) + (half > 6 ? 1 : 0);
            top = ground + height;
            // Sandstone, the mossy stone of south Asia's temples, the lava of Mexico's, and gray stone for the rest.
            palette = desert ? DESERT_RUIN : realm == Ecoregions.INDOMALAYAN ? JUNGLE_RUIN
                    : latitude < 30 && (realm == Ecoregions.NEARCTIC || realm == Ecoregions.NEOTROPIC) ? LAVA_RUIN : RUIN;
            wall = roofMaterial = palette.wall;
            belfry = nave = tower = house = coastal = home = mansard = hipped = parapet = solidRail = terraced = false;
            look = hash;
            form = style = rise = 0;
            storey = bay = 3;
            attic = 0;
            dip = Integer.MAX_VALUE;
            proxy = deck = null;
            kit = null;
            facade = null;
            row = false;
            region = null;
            arcs = null;
            roof = null;
            tile = null;
            entered = false;
            return;
        }
        ruin = 0;
        // OpenMapTiles gives unmeasured buildings a nominal five metres. Preserve mapped parts.
        int h = feature.height();
        boolean nominal = h == 5 && feature.base() == 0;
        // A detailed world prefers a surveyed roof height to a guess from the lot and its neighbours.
        int surveyed = detailed && nominal ? terrain.surveyedHeight(feature) : 0;
        coastal = detailed && terrain.warmCoast(x, z);
        CityPlan.Looks looks = streets ? terrain.looks(x, z) : null;
        kit = looks == null ? null : looks.roofs();
        boolean guessed = nominal && surveyed == 0;
        CityRoof slopes = null;
        int storeys = 0;
        if (surveyed > 0) h = Math.max(3, surveyed);
        // As wide one way as the other, so not a narrow house of an old street.
        belfry = kit != null && !coastal && !guessed && kit.blocks() >= 40 && feature.base() == 0 && area < 170 && h > 16 && h <= 100
                && Math.max(depth, reach)*scale*5 < h;
        if (kit != null && !coastal) {
            int about = guessed ? area > 75 ? terrain.typicalHeight(x, z) : 0 : h;
            slopes = slopes(feature, hash, area, guessed ? 0 : h, about);
            if (guessed) {
                // A room to live in is three blocks high, and nothing is left between the highest one and the roof.
                int over = slopes == null ? 1 : slopes.rise;
                storeys = storeys(hash, area, about, over, CityHome.STOREY);
                if (lived(feature, storeys, storeys <= 3 && area <= 420)) h = storeys * CityHome.STOREY + over;
                else {
                    storeys = storeys(hash, area, about, over + 1, 3);
                    h = storeys * 3 + over + 1;
                }
                if (slopes != null && h >= 36 && use != CityUse.WORSHIP) {
                    // As high as an office tower, and those are flat.
                    slopes = null;
                    storeys = storeys(hash, area, about, 2, 3);
                    h = storeys * 3 + 2;
                }
            }
        } else if (guessed) {
            int floors = area < 46 ? 1 : area < 240 ? 1 + (int)(hash & 1)
                    : area > 1800 ? 2 + (int)(hash & 1) : 2 + Math.floorMod(hash, 4);
            int neighbourhood = area > 75 ? terrain.typicalHeight(x, z) : 0;
            if (neighbourhood >= 11 && area < 2200) {
                int nearbyFloors = Math.clamp((neighbourhood - 1) / 3, 3, area > 400 ? 11 : 6);
                floors = Math.max(floors, nearbyFloors + Math.floorMod(hash >>> 3, 3) - 1);
            }
            h = floors * 3 + 2;
            if (kit != null && floors <= 3 && area <= 420 && lived(feature, floors, true)) {
                // As many high storeys as come closest to that.
                floors = Math.max(1, Math.round(floors * 3f / CityHome.STOREY));
                h = floors * CityHome.STOREY + 2;
            }
            storeys = floors;
        }
        int middle = Math.max(terrain.land(x, z), terrain.water(x, z));
        if (place != null) ground = place.ground;
        else if (terrain.streets() == null) ground = middle;
        else {
            // In streets-v4 the ground floor is level with the street at the front. A storey from the ground under the
            // middle is the most: further down a steep hill the house would disappear in it.
            int before = front == 0 ? outline.length - 2 : front - 2;
            ground = Math.clamp(terrain.streets().doorstep((outline[front] + outline[before]) / 2, (outline[front+1] + outline[before+1]) / 2),
                    middle - 3, middle + 3);
        }
        height = h - feature.base();
        top = ground + h;
        nave = use == CityUse.WORSHIP && !belfry && (place != null || slopes != null && h > 10);
        tower = h >= 36 && !belfry && !nave;
        // A guessed height goes by storeys, and whatever roof is on them makes no other building of a house.
        house = place == null && (kit != null && storeys > 0 ? storeys <= 3 : h <= (slopes != null ? 14 : 12)) && area <= 420 && feature.base() == 0;
        // The balconies of warm coast blocks run through their upper rooms.
        home = streets && feature.base() == 0 && !tower && !belfry && !(coastal && !house)
                && lived(feature, guessed ? storeys : CityHome.storeys(h), house);
        region = looks == null ? null : looks.fronts();
        CityFront.Kit fronts = kit == null || coastal || belfry || tower || nave && !house ? null : region;
        // Town houses under flat roofs stand in a row. Some places have a look of their own for them.
        row = fronts != null && fronts.rows() != null && home && slopes == null && h >= 8 && Math.min(depth, reach)*2*scale <= 11;
        base = ground + feature.base();
        arcs = fronts == null ? null : arcs(outline);
        if (!coastal) {
            // Only the plant on a roof goes by it here.
            look = kit == null ? 0 : hash;
            form = 0;
            proxy = null;
            deck = null;
            solidRail = false;
            // Mapped setbacks and the spire often come as independent polygons. A named
            // finish governs the whole facade, including mullions, glass and horizontal bands.
            Palette finish = finish(feature.colour());
            style = finish == LIMESTONE ? 3 : finish == STEEL ? 1 : finish == BLUE_GLASS ? 2 : (int)(hash >>> 9) & 7;
            Palette[] set = belfry || nave && !house ? OLD_TOWERS : tower ? kit != null ? PALE_TOWERS : TOWERS : !house ? (stone ? STONE_BLOCKS : BLOCKS) : warm ? WARM : HOMES;
            int mapped = kit == null ? -1 : rgb(feature.colour());
            long district = kit == null ? 0 : mix(((long) Math.floorDiv(x, 96) << 32 ^ Math.floorDiv(z, 96) & 0xffffffffL) ^ seed);
            // The parts of a large building lie close together, and mostly come out alike.
            long own = house || kit == null ? hash >>> 20 : mix(((long) Math.floorDiv(x, 48) << 32 ^ Math.floorDiv(z, 48) & 0xffffffffL) ^ ~seed) >>> 20;
            facade = fronts == null ? null : CityFront.of(fronts, use, home, row, slopes != null, area, h, colour(feature.colour(), mapped < 0 ? null : nearest(mapped)),
                    hash, district, home ? hash >>> 20 : own);
            Palette usual = set[Math.floorMod(hash >>> 16, set.length)];
            palette = facade != null ? new Palette(facade.look().wall(), facade.look().lintel(), facade.look().lintel(), facade.glazing(), usual.roof, facade.floor())
                    : finish != null ? finish : usual;
            wall = facade != null ? palette.wall : colour(feature.colour(), mapped < 0 ? palette.wall : nearest(mapped));
            // A guessed height has three blocks for each storey.
            int blocks = nave ? height : tower || !house && !row && (facade != null && !home || (style & 1) == 0) && (kit == null || storeys == 0) ? 4 : 3;
            bay = tower ? 4 + style % 3 : 3 + (style & 1);
            boolean pitched = house && h >= 5 && (style != 0 || latitude > 45);
            boolean attic = !house && !tower && area < (stone ? 2200 : 1000) && height > 10 && feature.base() == 0 && style < (stone ? 7 : 4);
            roof = slopes;
            tile = roof == null ? null : CityRoofKit.pick(house ? kit.tiles() : kit.blockTiles(), district, own);
            rise = roof != null ? roof.rise : kit == null && (pitched || attic) ? Math.clamp((int) Math.round(depth * (warm ? .45 : .68)), 2, Math.min(height-3, attic ? 3 : 6)) : 0;
            mansard = kit == null && stone && attic;
            roofMaterial = tile != null ? tile.full() : kit != null ? CityRoofKit.pick(kit.flats(), district, own) : stone && !tower && !house ? STONE_BRICKS : palette.roof;
            hipped = attic || (style & 1) == 0;
            parapet = rise == 0 && height > 4 && (kit != null || (style & 2) == 0);
            int room = top - rise - (parapet ? 1 : 0) - base;
            // The foot of a tower is part of the church round it.
            entered = streets && !home && (!belfry || place != null) && room >= 3;
            boolean loft = home && roof != null && !guessed && CityHome.loft(h) && lofty(h);
            storey = !home ? entered && !nave && !belfry ? CityHome.STOREY : blocks : loft ? CityHome.STOREY : CityHome.storey(room);
            dip = loft && h % CityHome.STOREY != 0 ? h - CityHome.STOREY : Integer.MAX_VALUE;
            this.attic = loft ? (h + 1) / CityHome.STOREY - CityHome.fit(room, storey) : home && roof != null && storey == CityHome.STOREY && attic(room) ? 1 : 0;
            terraced = tower && height > 50 && base == ground && depth > 6 && style % 3 != 0;
            return;
        }
        // Tower parts and raised parts share a look with the rest of their block, so a podium,
        // its setbacks and its crown read as one building. Houses and low lots vary one by one.
        boolean part = tower || feature.base() > 0;
        long key = part ? ((long) Math.floorDiv(x, 48) << 32) ^ (Math.floorDiv(z, 48) & 0xffffffffL) : id;
        look = mix(key ^ mix(seed ^ 0x57a7c0a5e1L));
        facade = null;
        String named = feature.colour();
        int rgb = rgb(named);
        boolean metal = metal(named);
        boolean glassy = metal || named.equalsIgnoreCase("glass") || rgb >= 0 && blue(rgb);
        Block tinted = colour(named, null);
        if (tinted == null && rgb >= 0) tinted = nearest(rgb);
        int roll = (int) Math.floorMod(look >>> 20, 100);
        // Tiled revival styles suit villas, hotels and shopfronts, not big-box lots.
        boolean villa = area < 3000;
        int f;
        if (house) f = roll < 55 ? MEDITERRANEAN : roll < 78 ? MODERN : COTTAGE;
        else if (glassy) f = GLASS;
        else if (tower) f = roll < 42 ? BALCONY : roll < 68 ? MEDITERRANEAN : roll < 86 && tinted == null ? GLASS : MODERN;
        else if (height >= 15) f = roll < 40 ? BALCONY : roll < 72 && villa ? MEDITERRANEAN : MODERN;
        else f = roll < 45 && villa ? MEDITERRANEAN : MODERN;
        form = f;
        style = (int)(look >>> 9) & 7;
        Block skin = f == GLASS ? ((look >>> 26 & 1) == 0 ? SMOOTH_QUARTZ : POLISHED_DIORITE)
                : tinted != null ? tinted : STUCCO[(int)(look >>> 24) & 7];
        Block trim = f == MEDITERRANEAN && !house ? (skin == SMOOTH_SANDSTONE ? CUT_SANDSTONE : SMOOTH_SANDSTONE)
                : skin == SMOOTH_QUARTZ ? WHITE_CONCRETE : SMOOTH_QUARTZ;
        Block frame = f == GLASS ? skin : f == MODERN && !house ? POLISHED_DIORITE : trim;
        Block glazing;
        if (f == GLASS) {
            glazing = metal ? LIGHT_GRAY_STAINED_GLASS
                    : rgb >= 0 && glassy ? (luma(rgb) < 90 ? GRAY_STAINED_GLASS
                        : (rgb >> 8 & 255) + 16 >= (rgb & 255) ? CYAN_STAINED_GLASS : LIGHT_BLUE_STAINED_GLASS)
                    : (look >>> 28 & 1) == 0 ? CYAN_STAINED_GLASS : LIGHT_BLUE_STAINED_GLASS;
        } else if (f == BALCONY) {
            Block[] tints = {CYAN_STAINED_GLASS, LIGHT_BLUE_STAINED_GLASS, LIGHT_GRAY_STAINED_GLASS};
            glazing = tints[(int) Math.floorMod(look >>> 28, 3)];
        } else if (f == MODERN && !house) {
            glazing = (look >>> 28 & 1) == 0 ? LIGHT_BLUE_STAINED_GLASS : GRAY_STAINED_GLASS;
        } else {
            glazing = (look >>> 28 & 1) == 0 ? GRAY_STAINED_GLASS : LIGHT_GRAY_STAINED_GLASS;
        }
        // The coast has its own colours: clay on the old Spanish forms, pale metal on cottages.
        tile = kit == null ? null : f == COTTAGE ? (look >>> 34 & 1) == 0 ? CityRoofKit.METAL : CityRoofKit.PALE : (look >>> 32 & 3) == 0 ? CityRoofKit.BRICK : CityRoofKit.CLAY;
        Block tiles = tile != null ? tile.full() : (look >>> 32 & 3) == 0 ? TERRACOTTA : ORANGE_TERRACOTTA;
        Block membrane = MEMBRANES[(int)(look >>> 34) & 3];
        Block cover = f == MEDITERRANEAN ? tiles : f == COTTAGE ? tile != null ? tiles : METAL_ROOFS[(int) Math.floorMod(look >>> 34, 3)] : membrane;
        palette = new Palette(skin, trim, frame, glazing, cover, house ? BIRCH_PLANKS : SMOOTH_STONE);
        wall = skin;
        // Sunlit glass reads as pale blue-grey from afar. A mapped glass colour keeps its own match.
        proxy = f == GLASS && glassy && tinted != null ? tinted : CLAY;
        int pair = (int)(look >>> 36 & 1);
        bay = house ? 3 + pair : f == BALCONY ? 4 + pair : f == MODERN ? 4 + 2*pair : 3;
        int r = 0, eaves = home ? height - CityHome.roof(height) : 3;
        if (house) {
            if (f != MODERN && h >= 5) r = home ? Math.min((int) Math.max(2, Math.round(depth * .45)), Math.min(height - eaves, 6)) : Math.clamp(Math.round(depth * .45), 2, Math.min(height - 3, 6));
        } else if (f == MEDITERRANEAN && height >= 8 && (tower || feature.base() == 0)) {
            // A tiled pyramid crowns a tower; a lower block gets a tiled rim round a flat deck.
            r = Math.clamp(Math.round(depth * .45), 2, Math.min(height - 3, tower ? 6 : 3));
        }
        if (kit != null && r > 0) {
            // A tiled rim round a deck is two blocks high, a house as high as it is wide allows.
            slopes = CityRoof.of(rings, tower ? 1 : .5, house ? Math.min(height - eaves, 5) : r, !house || (look >>> 50 & 1) == 0);
            if (home && house && slopes.rise > 1 && CityHome.squeezed(height - slopes.rise)) slopes = CityRoof.of(rings, .5, slopes.rise - 1, (look >>> 50 & 1) == 0);
            r = slopes.rise;
        }
        roof = r == 0 ? null : slopes;
        rise = r;
        deck = f == MEDITERRANEAN && !house && !tower ? membrane : cover;
        mansard = false;
        roofMaterial = cover;
        hipped = true;
        parapet = rise == 0 && height > 4;
        attic = 0;
        dip = Integer.MAX_VALUE;
        entered = streets && !home && top - rise - (parapet ? 1 : 0) - base >= 3;
        storey = home ? CityHome.storey(top - rise - (parapet ? 1 : 0) - base) : entered || !house && (f == GLASS || f == MODERN) ? 4 : 3;
        solidRail = (look >>> 48 & 1) == 0;
        terraced = tower && height > 50 && base == ground && depth > 6 && (f == BALCONY || f == MODERN)
                && (look >>> 44 & 1) == 0;
    }

    /**
     * The slopes of a building that is not on a warm coast, or null for a flat roof.
     *
     * @param mapped its height if the map has one, which the roof stays within, or 0
     * @param about  the same, or the height that is usual round it, or 0 if nothing is known
     */
    @Nullable private CityRoof slopes(Building feature, long hash, double area, int mapped, int about) {
        if (place != null) {
            // The parts of a church have the heights the map gives them. A long one on top of the others is its roof.
            int high = feature.height() - feature.base();
            if (feature.base() == 0 || kind != CityKind.CHURCH || kit.houses() < 50 || high < 4 || high > 20 || area < 100 || Math.max(depth, reach) < 1.8 * Math.min(depth, reach)) return null;
            CityRoof ridge = CityRoof.of(rings, 1, high - 1, false);
            return ridge.rise == 0 ? null : ridge;
        }
        if (feature.base() != 0 || mapped >= 36 && !belfry && !(use == CityUse.WORSHIP && mapped <= 60) || mapped > 0 && mapped < 4) return null;
        boolean worship = use == CityUse.WORSHIP, small = area <= 420;
        int roll = (int) Math.floorMod(hash >>> 24, 100L);
        if (worship || belfry) {
            // Where houses are flat a mosque or temple is not under a ridge either.
            if (kit.houses() < 50) return null;
        } else if (use == CityUse.INDUSTRIAL || use == CityUse.RETAIL && !small || area > (rings.size() > 1 && kit.blocks() >= 40 ? 9000 : 2600)
                || roll >= (small ? kit.houses() : kit.blocks()) || small && about > kit.tallest() + 3) return null;
        // The map gives 3.66 m for a storey. The highest one is the one under the roof.
        int most = mapped == 0 ? small ? 7 : 5
                : worship || belfry ? Math.min(16, mapped / 2)
                : Math.min(small ? 7 : 5, mapped - Math.max(3, 3 * (CityHome.storeys(mapped) - 1)));
        if (most < 1) return null;
        boolean hip = belfry || !worship && Math.floorMod(hash >>> 32, 100L) < kit.hips();
        double pitch = worship || belfry ? 1 : kit.pitch();
        CityRoof found = CityRoof.of(rings, pitch, most, hip);
        // Too wide for its height, a steep one would be cut off. A low one still has its ridge.
        if (pitch > .75 && found.flat && !belfry) found = CityRoof.of(rings, .5, most, hip);
        if (small && mapped == 0 && about >= 11 && !worship && !belfry && lived(feature, 2, true)) {
            // No higher than leaves two storeys the height that is usual here.
            int left = Math.max(CityHome.LOFT, about - 2 * CityHome.STOREY);
            if (found.rise > left) found = CityRoof.of(rings, Math.min(pitch, .75), left, hip);
            if (pitch > .5 && found.flat) found = CityRoof.of(rings, .5, left, hip);
        }
        if (small && mapped > 0 && mapped <= 14 && !worship && !belfry) {
            // The storeys come first, and the roof has what they leave of the height; the highest one is under it if they leave nearly nothing.
            int left = mapped - 3 * CityHome.storeys(mapped);
            if (left < 2) left += 3;
            boolean dwelling = lived(feature, CityHome.storeys(mapped), true), loft = dwelling && CityHome.loft(mapped);
            if (dwelling) left = loft ? CityHome.LOFT : CityHome.roof(mapped);
            if (found.rise > left) {
                // Three in four is still steep, and has its ridge where the steepest one would be cut off.
                found = CityRoof.of(rings, Math.min(pitch, .75), left, hip);
                // Over rooms a ridge a few blocks wide is better than a low slope that leaves them no height.
                if (pitch > .5 && found.flat && !(loft && found.width(left) <= 5)) found = CityRoof.of(rings, .5, left, hip);
            }
        }
        // A block lower is worth it where two storeys under it would be low ones.
        if (small && mapped > 0 && !worship && !belfry && found.rise > 1 && CityHome.squeezed(mapped - found.rise) && !CityHome.loft(mapped) && lived(feature, CityHome.storeys(mapped), true))
            found = CityRoof.of(rings, Math.min(pitch, .75), found.rise - 1, hip);
        return found.rise == 0 ? null : found;
    }

    /** Whether people live there, going by all but its height. */
    private boolean lived(Building feature, int storeys, boolean house) {
        return feature.base() == 0 && CityHome.is(use, area(), storeys, house);
    }

    /** Square metres of ground it stands on. */
    double area() { return CityHome.area(rings.getFirst()) * scale * scale; }

    /** Whether the highest storey of a home of a height that {@link CityHome#loft} picks can lie half in its roof: that has to leave room to stand. */
    private boolean lofty(int h) { return rise <= CityHome.LOFT && h - rise >= 5 && roof.width(rise - 1) >= 3; }

    /**
     * Whether a storey more fits in the roof over those under it: three blocks high in a strip wide enough for a room, and with a window,
     * in a gable or just under the eaves.
     *
     * @param room blocks from the lowest floor to the eaves
     */
    private boolean attic(int room) {
        int floor = CityHome.fit(room, CityHome.STOREY) * CityHome.STOREY, high = floor + CityHome.STOREY - room;
        // Three blocks left under the eaves are a storey of their own, and the next floor would lie in the slope.
        return floor <= room && roof.width(high) >= 2.6 && roof.width(high - 1) >= 4.6 && (roof.gabled || floor + 1 < room);
    }

    /**
     * The storeys of a home with so many blocks between its lowest floor and the lowest block of its roof, each with its floor.
     *
     * @param roofed whether the highest one reaches up into a pitched roof, where it is as high as the slope leaves it. If not,
     *               all of them lie under the eaves, see {@link CityHome#heights}
     */
    int[] levels(int room, boolean roofed) {
        int[] heights = CityHome.heights(room, storey);
        if (!roofed || roof == null || heights.length == 0) return heights;
        // Something else than the eaves can lie lower over the rooms.
        boolean more = attic > 0 && room == top - rise - bottom();
        int count = heights.length + (more ? 1 : 0);
        int[] all = java.util.Arrays.copyOf(heights, count);
        if (more) {
            java.util.Arrays.fill(all, CityHome.STOREY);
            if (dip != Integer.MAX_VALUE) all[count - 2]--;
        } else all[count - 1] = Math.max(all[count - 1], CityHome.STOREY);
        return all;
    }

    /** Whether the highest storey can reach up into the roof. */
    boolean sloped() { return roof != null; }
    /** Whether a storey more than fits under the eaves may lie in the roof. Whether one does is for the plan to say, see {@link CityHome.Front#loft}. */
    boolean lofty() { return attic > 0; }

    /** Blocks over the lowest floor, counted as if all storeys were equally high: what walls with their windows go by. */
    private int row(int floor) { return floor >= dip ? floor + 1 : floor; }

    /**
     * How many storeys to give a building the map has no height for: mostly as many as its neighbours.
     *
     * @param roof what of its height is no storey
     * @param each blocks from one floor to the next
     */
    private static int storeys(long hash, double area, int about, int roof, int each) {
        if (area < 46) return 1;
        int odd = (int) Math.floorMod(hash >>> 3, 6L);
        if (about >= 11 && area < 2200 && area > 75) {
            float fit = (about - roof) / (float) each;
            // High storeys seldom come out even. So many of a hundred homes get one more that on the whole they are as high as their neighbours.
            int most = each == 3 ? Math.round(fit) : (int) Math.floor(fit + (hash >>> 13 & 255) / 256f);
            return Math.clamp(most + (odd == 0 ? 1 : odd == 1 ? -1 : 0), 2, area > 400 ? 11 : 6);
        }
        return area < 90 ? odd < 3 ? 1 : 2 : odd == 0 ? 1 : odd == 1 && area > 240 ? 3 : 2;
    }

    private static int luma(int rgb) {
        return ((rgb >> 16) * 299 + (rgb >> 8 & 255) * 587 + (rgb & 255) * 114) / 1000;
    }

    private static boolean blue(int rgb) {
        int r = rgb >> 16, g = rgb >> 8 & 255, b = rgb & 255;
        return b > r + 24 && g > r;
    }

    private static boolean metal(String name) {
        String value = name.toLowerCase(java.util.Locale.ROOT);
        return value.equals("silver") || value.equals("metal") || value.equals("steel") || value.equals("aluminium");
    }

    /** A mapped colour as RGB, or -1. Covers hex and the common names mappers use. */
    static int rgb(String name) {
        String value = name.toLowerCase(java.util.Locale.ROOT).trim();
        if (value.startsWith("#") && (value.length() == 7 || value.length() == 4)) {
            for (int i = 1; i < value.length(); i++) if (Character.digit(value.charAt(i), 16) < 0) return -1;
            if (value.length() == 4) value = "#" + value.charAt(1) + value.charAt(1) + value.charAt(2) + value.charAt(2)
                    + value.charAt(3) + value.charAt(3);
            return Integer.parseInt(value.substring(1), 16);
        }
        return switch (value) {
            case "white" -> 0xffffff;
            case "ivory" -> 0xfffff0;
            case "beige" -> 0xf5f5dc;
            case "cream" -> 0xfffdd0;
            case "tan" -> 0xd2b48c;
            case "sandstone" -> 0xd8cb9b;
            case "yellow" -> 0xf0dc82;
            case "orange" -> 0xe59866;
            case "peach" -> 0xffdab9;
            case "pink" -> 0xf4c2c2;
            case "salmon" -> 0xfa8072;
            case "red", "brick" -> 0xa0503c;
            case "brown" -> 0x8b5a2b;
            case "grey", "gray" -> 0x808080;
            case "lightgrey", "lightgray", "light_grey", "light_gray" -> 0xd3d3d3;
            case "darkgrey", "darkgray", "dark_grey", "dark_gray" -> 0x505050;
            case "silver", "steel", "aluminium" -> 0xc0c0c0;
            case "black" -> 0x000000;
            case "blue" -> 0x4f81bd;
            case "lightblue", "light_blue", "skyblue" -> 0xa8cce0;
            case "navy" -> 0x1f3a5f;
            case "teal", "cyan" -> 0x3f8f99;
            case "green" -> 0x6b8e5a;
            default -> -1;
        };
    }

    /** The cladding closest to a colour in CIELAB, so a pale pink stays pink rather than cream. */
    static Block nearest(int rgb) {
        double[] want = lab(rgb);
        Block best = CLADDING[0];
        double closest = Double.MAX_VALUE;
        for (int i = 0; i < CLADDING.length; i++) {
            double[] have = lab(CLADDING_RGB[i]);
            double dl = want[0] - have[0], da = want[1] - have[1], db = want[2] - have[2];
            double d = dl*dl + da*da + db*db;
            if (d < closest) {
                closest = d;
                best = CLADDING[i];
            }
        }
        return best;
    }

    private static double[] lab(int rgb) {
        double r = linear(rgb >> 16), g = linear(rgb >> 8 & 255), b = linear(rgb & 255);
        double x = lab((.4124*r + .3576*g + .1805*b) / .95047);
        double y = lab(.2126*r + .7152*g + .0722*b);
        double z = lab((.0193*r + .1192*g + .9505*b) / 1.08883);
        return new double[]{116*y - 16, 500*(x - y), 200*(y - z)};
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }

    private static double lab(double t) {
        return t > .008856 ? Math.cbrt(t) : 7.787*t + 16/116.0;
    }

    private static Palette finish(String name) {
        String value = name.toLowerCase(java.util.Locale.ROOT);
        if (value.equals("beige") || value.equals("cream") || value.equals("sandstone")) return LIMESTONE;
        if (value.equals("silver") || value.equals("metal")) return STEEL;
        if (value.length() != 7 || value.charAt(0) != '#') return null;
        for (int i = 1; i < 7; i++) if (Character.digit(value.charAt(i), 16) < 0) return null;
        int rgb = Integer.parseInt(value.substring(1), 16);
        int r = rgb >> 16, g = (rgb >> 8) & 255, b = rgb & 255;
        if (b > r + 24 && g > r) return BLUE_GLASS;
        if (r > 160 && g > 140 && r > b + 20) return LIMESTONE;
        return Math.min(r, Math.min(g, b)) > 155 ? STEEL : null;
    }

    private static Block colour(String name, Block fallback) {
        return switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "white", "#ffffff", "#fff" -> WHITE_CONCRETE;
            case "red", "brick", "#ff0000" -> BRICKS;
            case "beige", "cream", "#f5f5dc" -> SMOOTH_SANDSTONE;
            case "brown" -> BROWN_TERRACOTTA;
            case "black", "#000000" -> POLISHED_BLACKSTONE;
            case "grey", "gray", "#808080" -> LIGHT_GRAY_CONCRETE;
            case "yellow" -> YELLOW_TERRACOTTA;
            default -> fallback;
        };
    }

    /**
     * A single stack in a footprint. Depth, door and window positions use the nearest facade. {@code x} and {@code z}
     * are the exact block sampled, {@code u} and {@code v} its place along and across the building's own axes, and
     * {@code wall} the way out through the nearest facade. {@code face} is the outline point that ends the nearest wall, or -1
     * in a courtyard. {@code door} holds the front door blocks of a home at heights 1 and 2, the upper one in the high half.
     * {@code closing} marks a bit of wall beside a front door, outside the outline. {@code pane} is the {@link CityFront#place} of a wall column.
     * {@code bottom} is the lowest floor, which from afar is that of a house without a stoop.
     */
    record Slice(CityBuilding building, int x, int z, int roof, int eave, int along, int u, int v, Direction wall,
                 boolean edge, boolean entry, boolean corner, boolean chimney, boolean dormer, double inset,
                 double end, int kit, int face, int door, boolean closing, int pane, int bottom) {
        /** Which building has a column that several stand on: the one that starts highest, then the one that is highest right there. The first one has it up to its roof. */
        static final Comparator<Slice> ORDER = Comparator.comparingInt(Slice::bottom).reversed().thenComparing(Comparator.comparingInt(Slice::roof).reversed())
                .thenComparingLong(s -> s.building.id);

        /** Whether it stands on the ground, not over it. */
        boolean grounded() { return building.ruin != 0 || building.base == building.ground; }
        /** What stands here without rooms, for planning them: walls, windows, doorway, floors and air. */
        BlockState shell(int y) {
            int h = y - bottom;
            if (door != 0 && (h == 1 || h == 2)) {
                int cell = h == 1 ? (short) door : door >> 16;
                Element front = HomeCell.element(cell);
                if (front == Element.DOOR) return CityHome.doorState(building.palette.floor == DARK_OAK_PLANKS ? SPRUCE_DOOR : DARK_OAK_DOOR, cell);
                if (front != Element.EMPTY) return (front == Element.WALL ? building.wall : front == Element.GLASS ? building.pane(h) : AIR).defaultBlockState();
            }
            return sloped(y) ? CityRoof.state(building.tile, kit) : building.outside(this, y).defaultBlockState();
        }
        /** Whether there is glass at a height, with rooms in the roof or without. Only for planning them: {@link #shell} has what comes of it. */
        boolean glass(int y, boolean loft) {
            // The shell's own doorway is closed in a home that gets a front door, so a window beside or under its lintel counts.
            Slice closed = !entry ? this : new Slice(building, x, z, roof, eave, along, u, v, wall, edge, false, corner, chimney, dormer, inset, end, kit, face, door, closing, pane, bottom);
            return building.block(closed, y, 1, loft) == building.palette.glazing;
        }
        /** Whether a block is the top of a slope. A chimney there is only bricks. */
        private boolean sloped(int y) { return y == roof && kit >= CityRoof.FULL && y > bottom && building.block(this, y, 1) == building.tile.full(); }
        BlockState state(int y, int voxel, CitySampling purpose) {
            if (purpose == CitySampling.NEAR) {
                CityRooms rooms = building.rooms();
                if (rooms != null) return rooms.state(this, y);
            }
            // Far away stairs and slabs would only cost, and could be drawn in another colour.
            BlockState plain = voxel == 1 && !(purpose == CitySampling.FAR && sloped(y)) ? shell(y) : building.block(this, y, voxel).defaultBlockState();
            // The coloured windows of a church do not wait for somebody to come near.
            return voxel == 1 && building.stained() && plain.is(building.palette.glazing) ? CityShrine.pane(this, y).defaultBlockState() : plain;
        }
        @Nullable CompoundTag blockEntity(int y, BlockState placed) {
            CityRooms rooms = building.rooms();
            if (rooms == null || shell(y) == placed || state(y, 1, CitySampling.NEAR) != placed) return null;
            CompoundTag tag = rooms.blockEntity(x, y, z, placed);
            return tag == null ? new CompoundTag() : tag;
        }
    }

    /** Whether one of the {@link #rings} is a courtyard, not a second outline: it lies in an odd number of the others. */
    private boolean court(double[] ring) {
        double x = (ring[0] + ring[2])/2, z = (ring[1] + ring[3])/2;
        boolean in = false;
        for (double[] r : rings) if (r != ring) for (int i = 0, j = r.length - 2; i < r.length; j = i, i += 2)
            if (r[j+1] > z != r[i+1] > z && x < r[j] + (z - r[j+1]) * (r[i] - r[j]) / (r[i+1] - r[j+1])) in = !in;
        return in;
    }

    /** Whether a ring runs clockwise on the map: with it, the outside of the ring is to the left. */
    static boolean clockwise(double[] ring) {
        double area = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) area += ring[j] * ring[i+1] - ring[i] * ring[j+1];
        return area > 0;
    }

    /** The compass direction closest to (nx, nz). */
    private static Direction towards(double nx, double nz) {
        return Math.abs(nx) > Math.abs(nz) ? nx > 0 ? Direction.EAST : Direction.WEST : nz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    Slice sample(double x, double z, int voxel) {
        // Coarser voxels never showed a door.
        if (!home && (!entered || base != ground) || voxel != 1 || x < minX - 1 || x > maxX + 1 || z < minZ - 1 || z > maxZ + 1) return column(x, z, voxel);
        CityHome.Front entry = front();
        HomePlan front = entry.door();
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        WeakReference<CityHome.Columns> kept = columns;
        CityHome.Columns known = kept == null ? null : kept.get();
        Slice plain = known != null && x - bx == .5 && z - bz == .5 ? known.at(bx, bz) : column(x, z, 1);
        if (!front.any()) return plain;
        int cell = front.at(bx, 0, 1, bz) & 0xffff | front.at(bx, 0, 2, bz) << 16;
        if (plain != null) return new Slice(this, plain.x, plain.z, plain.roof, plain.eave, plain.along, plain.u, plain.v, plain.wall, plain.edge,
                false, plain.corner, plain.chimney, plain.dormer, plain.inset, plain.end, plain.kit, plain.face, cell, false, plain.pane, plain.bottom);
        // A bit of wall beside the door, where a slanted front left a gap.
        return cell == 0 || entry.inner() ? null : new Slice(this, bx, bz, bottom() + 2, top, 0, 0, 0, Direction.NORTH, true, false, true, false, false, 0, 0, 0, -1, cell, true, 0, bottom());
    }

    /** The building at a point without its home's own front door, which is worked out from these. */
    Slice column(double x, double z, int voxel) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return null;
        boolean inside = false, door = false, longFace = false;
        double closest = Double.MAX_VALUE, along = 0, end = 0, width = 0, step = 1, off = 0;
        boolean level = false;
        int face = -1;
        double wallX = 0, wallZ = 0;
        double[] standing = null;
        for (double[] ring : rings) {
            for (int i = 0, j = ring.length - 2; i < ring.length; j=i, i+=2) {
                double px = ring[j], pz = ring[j+1], dx = ring[i]-px, dz = ring[i+1]-pz;
                if ((pz > z) != (ring[i+1] > z) && x < px + (z-pz)*dx/dz) inside = !inside;
                double len2 = dx*dx + dz*dz;
                if (len2 == 0) continue;
                double t = Math.clamp(((x-px)*dx + (z-pz)*dz) / len2, 0, 1);
                double rx = x - (px+t*dx), rz = z - (pz+t*dz), d = rx*rx + rz*rz;
                if (d < closest) {
                    closest = d;
                    // The way to the wall, or for a point that stands on it, across it.
                    standing = d > 1e-12 ? null : ring;
                    wallX = standing == null ? -rx : dz;
                    wallZ = standing == null ? -rz : -dx;
                    double length = Math.sqrt(len2);
                    along = t * length;
                    end = Math.min(along, length - along);
                    width = length;
                    step = length / Math.max(Math.abs(dx), Math.abs(dz));
                    off = Math.abs(Math.abs(dx) >= Math.abs(dz) ? x - px - dx/2 : z - pz - dz/2);
                    level = Math.abs(dx*ax + dz*az) > .7*length;
                    longFace = length >= 8;
                    face = ring == rings.getFirst() ? i : -1;
                    door = !entered && ring == rings.getFirst() && i == front && length >= 4 && Math.abs(along - length/2) <= (house ? .75 : 1.45);
                }
            }
        }
        if (!inside) return null;
        // Mapped and joined rings run either way round. Across means out of an outline, but into a courtyard.
        if (standing != null && clockwise(standing) != (standing == rings.getFirst())) {
            wallX = -wallX;
            wallZ = -wallZ;
        }
        double distance = Math.sqrt(closest);
        if (ruin != 0) return ruined(x, z, voxel, distance, along, end, face, towards(wallX, wallZ));
        double u = ax*x + az*z - mid, v = ax*z - az*x - across;
        boolean edge = distance < 1.05;
        int eave = top - rise, roof = top;
        boolean chimney = false, dormer = false;
        int shape = 0;
        if (this.roof != null) {
            int found = this.roof.top(x, z);
            shape = found & 255;
            roof = eave + (found >> 8);
            chimney = voxel == 1 && !coastal && house && this.kit.chimneys() && this.roof.chimney(x, z);
            if (chimney) {
                // A stack stands a block over the ridge, which is as high as the map says the building is. It is never cut to the slope.
                roof = top + 1;
                shape = CityRoof.FULL;
            }
        } else if (rise > 0) {
            double run = hipped ? distance : depth - Math.abs(v);
            // A warm-coast tower's tiles rise to a single hip at the measured high point.
            double span = house || coastal && tower ? depth : Math.min(depth, 4);
            // A steep outer slope gives way to a near-flat zinc deck on perimeter blocks.
            roof = mansard ? top - (distance < 1.1 ? 2 : distance < 2.1 ? 1 : 0)
                    : eave + Math.clamp((int) Math.floor(run * (rise+1) / span), 0, rise);
            dormer = !coastal && !house && longFace && distance < 2.1 && end > 2 && Math.floorMod((int)along, 6) < 2;
            if (dormer) roof = Math.max(roof, eave + 2);
            chimney = !coastal && house && style >= 4 && Math.abs(u - 2.5) < .75 && Math.abs(v - 1) < .75;
            if (chimney) roof = top;
        } else if (parapet && !edge) {
            roof = top - 1;
        }
        int kit = 0;
        if (coastal && !bearing) {
            // One housing at the core and a few plant units placed once per roof, never a grid.
            if (rise == 0 && !house && depth > 5 && distance > 1.6 && height > 6) {
                if (depth > 7 && height > 10 && Math.abs(u) < 3 && Math.abs(v) < 2) kit = CORE;
                else if (plant(u, v)) kit = PLANT;
                if (kit != 0) roof = top;
            }
        } else if (!bearing && rise == 0 && !house && !nave && depth > 7 && distance > 2 && height > 10) {
            // Keep lifts and ventilation below the surveyed roofline on parapeted roofs.
            if (Math.abs(u) < 3 && Math.abs(v) < 2) roof = top;
            else if (this.kit != null) {
                if (plant(u, v)) roof = top;
            } else if (style >= 3 && Math.abs(v+4) < 1 && Math.floorMod((int)Math.floor(u), 11) < 2)
                roof = top;
        }
        if (terraced) {
            // Leave terraces below the crown without moving the measured high point.
            if (distance < 1.6) roof = top - Math.min(12, height / 5);
            else if (distance < 3.2) roof = top - Math.min(6, height / 10);
        }
        if (roof < top) kit = 0;
        if (shape != 0) kit = shape;
        boolean round = arcs != null && face >= 0;
        int pane = 0;
        if (facade != null && edge) {
            pane = round ? facade.round(arcs[face/2] + along, arcs[arcs.length-1] - arcs[0]) : facade.place(along, width, off, step, reach > depth*1.2 && level);
            // The wall may be one block thick here and two there. Outside is where the outline ends.
            if (row && voxel == 1 && !CityFront.corner(end)) {
                double out = Math.sqrt(wallX*wallX + wallZ*wallZ);
                if (out > 1e-6 && beside().touches(x + wallX/out*(distance + .7), z + wallZ/out*(distance + .7))) pane += CityFront.BLIND;
            }
        }
        return new Slice(this, (int) Math.floor(x), (int) Math.floor(z), roof, eave, (int) Math.floor(along),
                (int) Math.floor(u), (int) Math.floor(v), towards(wallX, wallZ), edge,
                door, !round && (facade != null ? CityFront.corner(end) : end < 1), chimney, dormer, distance, end, kit, face, 0, false, pane, voxel == 1 ? bottom() : base);
    }

    /** What is left of a ruin at a point, or null where that is no more than the ground. */
    private Slice ruined(double x, double z, int voxel, double distance, double along, double end, int face, Direction out) {
        double u = ax*x + az*z - mid, v = ax*z - az*x - across;
        int roof, base = this.base, bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        if (ruin != MASTABA) base = Math.max(voxel > 1 ? terrain.drawnLand(bx, bz, voxel) : terrain.land(bx, bz), terrain.water(bx, bz));
        if (ruin == MOUND) {
            // Steps two blocks high, up to a flat top over the middle half.
            double tread = rings.size() > 1 ? 2 : Math.max(2, Math.min(depth, reach)/height);
            roof = base + (int) Math.min(height, 2 + 2*Math.floor(distance/tread));
        } else if (ruin == MASTABA) {
            // Steep sides, and a top that has lost a course here and there.
            roof = top - (distance < 1 ? height > 3 ? 2 : 1 : distance < 2 && height > 3 ? 1 : 0);
            if (voxel == 1 && distance >= 2 && Math.floorMod(patch(u, v), 5) == 0) roof--;
        } else {
            if (distance > Math.max(1.2, voxel*.6)) return null;
            // The walls go up and down along each side, and best stand at the corners.
            double at = along/4, low = Math.floor(at), t = at - low;
            double left = (1-t)*Math.floorMod(patch(low, face), 8) + t*Math.floorMod(patch(low+1, face), 8);
            roof = base + Math.min(height, (int) Math.round((left/7)*height*1.1) + (end < 1.5 ? 1 : 0));
            if (roof <= base) return null;
        }
        return new Slice(this, bx, bz, roof, ruin == MASTABA ? top : base, (int) Math.floor(along), (int) Math.floor(u), (int) Math.floor(v),
                out, distance < 1.05, false, end < 1, false, false, distance, end, 0, face, 0, false, 0, base);
    }

    /** One number for each patch of three by three blocks, or each piece of a wall. */
    private int patch(double a, double b) {
        return (int) (mix(look ^ mix(((long) Math.floor(ruin == MASTABA ? a/3 : a) << 32) ^ (long) Math.floor(ruin == MASTABA ? b/3 : b) & 0xffffffffL)) >>> 33);
    }

    private boolean plant(double u, double v) {
        int units = Math.min(6, 1 + (int) Math.floorMod(look >>> 40, 3) + (int) (reach * depth / 300));
        for (int i = 0; i < units; i++) {
            long r = mix(look + i + 1);
            double cu = ((r & 0xffff) / 32767.5 - 1) * Math.max(0, reach - 3);
            double cv = ((r >>> 16 & 0xffff) / 32767.5 - 1) * Math.max(0, depth - 3);
            if (Math.abs(u - cu) < 1.5 && Math.abs(v - cv) < 1) return true;
        }
        return false;
    }

    private boolean roofVent(Slice s) {
        return kit == null && parapet && !house && depth > 7 && s.inset > 2 && s.v == -4
                && style >= 3 && Math.floorMod(s.u, 11) < 2;
    }

    /** A block at full size. What glass the storey in the roof of a home has, if there is one, its plan says. */
    private Block outside(Slice s, int y) {
        if (attic == 0 || !s.edge || y <= s.bottom || y >= s.roof) return block(s, y, 1);
        CityHome.Loft loft = front().loft();
        if (y <= s.bottom + loft.floor() || !loft.window(s.x, s.z)) return block(s, y, 1);
        if (loft.glass(s.x, y - s.bottom - loft.floor(), s.z)) return palette.glazing;
        Block other = block(s, y, 1, true);
        return other == palette.glazing ? wall : other;
    }

    private Block block(Slice s, int y, int voxel) { return block(s, y, voxel, false); }

    /** @param loft whether rooms lie in the roof, and its gables or the walls under its eaves have windows for them */
    private Block block(Slice s, int y, int voxel, boolean loft) {
        int floor = row(y - s.bottom);
        // A few stones of another cut, which from afar are not to be told apart.
        if (ruin != 0) return voxel == 1 && Math.floorMod(mix(look + y*31L + s.x*7919L + s.z*104729L), 7) == 0 ? palette.trim : wall;
        // The floor lies within the walls, which stand on a plinth.
        if (floor <= 0) return floor < 0 ? STONE_BRICKS : kit == null || !s.edge ? palette.floor : s.grounded() ? coastal ? wall : foundation() : wall;
        if (bearing && y >= top) return roofMaterial;
        if (s.chimney && y >= s.eave) return BRICKS;
        if (tower && depth <= 2.5 && top - ground > 100) return height > 100 && y % 9 == 0 ? IRON_BLOCK : palette.frame;
        if (coastal) return coast(s, y, voxel, floor, loft);
        if (rise == 0 && roofVent(s) && y == s.roof) return POLISHED_TUFF;
        if (y >= s.roof) {
            if (rise > 0) return roofMaterial;
            if (s.edge) return facade != null ? facade.rim(s.pane) : palette.trim;
            // Raised service housings and glazed skylights on broad flat roofs.
            if (depth > 6 && !nave && Math.abs(s.u) < 3 && Math.abs(s.v) < 2) return POLISHED_ANDESITE;
            // Plant stands a block over the roof. Panes level with it only looked like puddles.
            if (kit != null && y == top && s.inset > 2) return LIGHT_GRAY_CONCRETE;
            if (!tower && depth > 8 && kit == null && Math.floorMod(s.u, 9) < 2 && Math.floorMod(s.v, 15) < 6)
                return LIGHT_BLUE_STAINED_GLASS;
            return roofMaterial;
        }
        if (rise > 0 && y >= s.eave) {
            // Where a wall goes up into the roof it is a gable.
            if (roof != null) return !s.edge ? roofMaterial : facade != null && voxel == 1 ? facade.gable(s.pane, s.corner, floor, storey, loft && y < s.roof - 1) : wall;
            if (s.dormer && s.edge && y == s.eave + 1)
                return palette.glazing;
            return y >= s.roof - 1 ? roofMaterial : palette.frame;
        }
        if (voxel > 1) {
            // Do not turn every distant tower into the same dark slab with white stripes.
            // Retain facade rhythm down to paired windows, with solid proxy glass for the skyline.
            if (facade != null && voxel == 2) return facade.distant(s.pane, floor, storey, storeys(s, loft), s.eave - y);
            if (house || belfry || nave || voxel >= 8 || facade != null) return wall;
            int col = Math.floorMod(s.along, bay);
            if (col < 2 && (style == 3 || voxel <= 2)) return style == 3 ? wall : palette.frame;
            if (Math.floorMod(y-ground, storey*4) < voxel) return palette.trim;
            if (!tower && (voxel > 2 || Math.floorMod(floor,storey) < 2)) return wall;
            // What stained glass before a lit room comes to; in streets-v4 only dark towers are dark from afar.
            if (kit != null) return palette.glazing == GRAY_STAINED_GLASS ? tower ? GRAY_CONCRETE : wall
                    : palette.glazing == LIGHT_GRAY_STAINED_GLASS ? LIGHT_GRAY_CONCRETE : CLAY;
            if (palette.glazing == CYAN_STAINED_GLASS || palette.glazing == BLUE_STAINED_GLASS)
                return CYAN_TERRACOTTA;
            return palette.glazing == GRAY_STAINED_GLASS ? GRAY_CONCRETE : LIGHT_GRAY_CONCRETE;
        }
        int row = Math.floorMod(floor, storey), col = Math.floorMod(s.along, bay);
        boolean terraceWall = terraceWall(s, y);
        if (!s.edge && !terraceWall) {
            if (floor % storey == 0 || y == s.roof - 1) return palette.floor;
            if (Math.abs(s.u) <= 1 && Math.abs(s.v) <= 1 && !house && !nave) return palette.frame;
            if (tower && Math.floorMod(s.u, 8) == 0 && Math.floorMod(s.v, 8) == 0) return palette.trim;
            return AIR;
        }
        if (s.entry && base == ground && floor <= 2) return AIR;
        if (s.entry && floor == 3) return palette.frame;
        if (facade != null) return facade.wall(s.pane, s.corner, floor, storey, storeys(s, loft), s.eave - y, rise == 0, s.grounded());
        if (nave) return s.corner || y == s.eave - 1 ? palette.trim : Math.floorMod(s.along, 5) == 2 && s.end > 2 && floor > 2 && y < s.eave - 2 ? palette.glazing : wall;
        if (belfry) return row == 2 && col == bay/2 && s.end > 1.5 || y >= s.eave - 3 && y < s.eave - 1 && s.end > 1.5 && (s.along & 1) == 0 ? palette.glazing
                : s.corner || y == s.eave - 1 ? palette.trim : wall;
        if (s.corner) return palette.trim;
        if (tower && style == 3 && col < 2) return col == 0 ? palette.frame : wall;
        // Under a kit's slopes a window just below the eaves stays one.
        if (row == 0 || y == s.eave - 1 && roof == null) return tower && style % 3 == 0 ? wall : palette.trim;
        boolean sill = sill(floor);
        if (!house && floor <= 3 && !sill) return col == 0 ? palette.frame : palette.glazing;
        if (tower) {
            if (col == 0) return style == 3 ? wall : palette.frame;
            if (row == 1 && style % 3 == 1) return wall;
            return palette.glazing;
        }
        // Under low eaves the block at the floor is all the window there is.
        // What is left over the highest storey of a home is no room.
        if (home && floor > storeys(s, loft) * storey) return wall;
        if (col == 0 || row == 1 && (storey == 4 && !home || sill && y + 2 < s.eave)) return wall;
        if (house && col == bay-1) return style % 2 == 0 ? palette.frame : wall;
        return palette.glazing;
    }

    private boolean terraceWall(Slice s, int y) {
        return terraced && ((y > top - Math.min(12, height / 5) && s.inset < 2.65)
                || (y > top - Math.min(6, height / 10) && s.inset < 4.25));
    }

    /** Warm-coast masonry: stucco, restrained tinted glass, shaded balcony recesses and light roofs. */
    private Block coast(Slice s, int y, int voxel, int floor, boolean loft) {
        if (y >= s.roof) {
            if (rise > 0) return s.roof == top && s.inset >= 4 && deck != roofMaterial ? deck : roofMaterial;
            if (s.edge) return palette.trim;
            if (s.kit == CORE) return wall;
            if (s.kit == PLANT) return LIGHT_GRAY_CONCRETE;
            return roofMaterial;
        }
        if (rise > 0 && y >= s.eave) return roof != null ? s.edge ? wall : roofMaterial : y >= s.roof - 1 ? roofMaterial : wall;
        if (voxel > 1) {
            // Distant facades keep their light masonry and read glass as a pale, sky-toned band.
            // Slab lines keep the same share of the facade at every voxel size.
            if (house) return wall;
            boolean glass = form == GLASS;
            if (voxel >= 8) return glass ? proxy : wall;
            if (s.end < voxel * .75) return glass ? palette.frame : wall;
            if (!glass && Math.floorMod(Math.floorDiv(s.along, voxel), form == BALCONY ? 4 : 3) == 0) return wall;
            int period = storey * (glass ? voxel : Math.max(1, voxel / 2));
            int first = Math.floorMod(floor - voxel / 2, period);
            if (first == 0 || first + voxel > period) return form == BALCONY || glass ? palette.trim : wall;
            return proxy;
        }
        int row = Math.floorMod(floor, storey), col = Math.floorMod(s.along, bay);
        boolean terrace = terraceWall(s, y);
        boolean upper = floor > storey || base != ground;
        boolean recessed = form == BALCONY && depth > 5 && upper;
        if (!s.edge && !terrace) {
            // The glass line sits one block behind the balcony edge, in shade.
            if (recessed && s.inset < 2.1 && y < s.roof - 1) return row == 0 ? palette.floor : palette.glazing;
            if (floor % storey == 0 || y == s.roof - 1) return palette.floor;
            if (Math.abs(s.u) <= 1 && Math.abs(s.v) <= 1 && !house) return palette.frame;
            if (tower && Math.floorMod(s.u, 8) == 0 && Math.floorMod(s.v, 8) == 0) return palette.trim;
            return AIR;
        }
        if (s.entry && base == ground && floor <= 2) return AIR;
        if (s.entry && floor == 3) return palette.trim;
        if (!house && (rise == 0 ? y == s.roof - 1 : y == s.eave - 1)) return palette.trim;
        if (s.corner) return form == MEDITERRANEAN && (y & 1) == 0 ? palette.trim : form == GLASS ? palette.frame : wall;
        if (house && home && (floor > storeys(s, loft) * storey || parapet && y == s.roof - 1)) return wall;
        if (house) return row == 0 || row == 1 && sill(floor) && y + 1 < s.eave || col == 0 || col == bay - 1 ? wall : palette.glazing;
        if (terrace && !s.edge) return col == 0 ? wall : row == 0 ? palette.trim : palette.glazing;
        boolean lobby = !upper;
        return switch (form) {
            // Curtain wall with slab edges, frameless across the top two storeys.
            case GLASS -> col == 0 ? palette.frame
                    : row == 0 && !(tower && y >= s.roof - 1 - 2*storey) ? palette.trim : palette.glazing;
            case MEDITERRANEAN -> {
                if (lobby) yield col == 0 ? palette.trim : row == storey - 1 ? wall : palette.glazing;
                if (floor == storey) yield palette.trim;
                // An open-looking loggia under the tiled crown.
                if (tower && rise > 0 && y >= s.eave - storey) yield col == 0 ? palette.trim : palette.glazing;
                if (row == 0) yield col == 1 ? palette.trim : wall;
                yield col == 1 ? palette.glazing : wall;
            }
            case BALCONY -> {
                if (lobby) yield col == 0 ? wall : palette.glazing;
                if (col == 0) yield wall;
                if (row == 0) yield palette.trim;
                if (row == 1) yield solidRail ? palette.trim : LIGHT_GRAY_STAINED_GLASS;
                yield depth > 5 ? AIR : palette.glazing;
            }
            // Ribbon windows over stucco spandrels, with aluminium mullions.
            default -> lobby ? (col == 0 ? palette.frame : palette.glazing)
                    : row <= storey / 4 ? wall : col == 0 ? palette.frame : palette.glazing;
        };
    }
}
