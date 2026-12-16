package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Podium;
import io.earthplatform.geography.globe.CitySource.Use;
import java.util.List;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** Architecture follows the footprint's own axes. No local chunk coordinate is used for decoration. */
final class CityBuilding {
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

    private static final Palette LIMESTONE = new Palette(SMOOTH_SANDSTONE, CUT_SANDSTONE, BONE_BLOCK,
            GRAY_STAINED_GLASS, POLISHED_ANDESITE, SMOOTH_STONE);
    private static final Palette STEEL = new Palette(LIGHT_GRAY_CONCRETE, SMOOTH_QUARTZ, IRON_BLOCK,
            LIGHT_GRAY_STAINED_GLASS, POLISHED_ANDESITE, SMOOTH_STONE);
    private static final Palette BLUE_GLASS = new Palette(CYAN_TERRACOTTA, LIGHT_GRAY_CONCRETE, POLISHED_ANDESITE,
            CYAN_STAINED_GLASS, STONE_BRICKS, SMOOTH_STONE);

    // Warm-coast forms in detailed worlds. Zero keeps the original styles.
    private static final int BALCONY = 1, GLASS = 2, MEDITERRANEAN = 3, MODERN = 4, COTTAGE = 5;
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

    private final List<double[]> rings;
    final double minX, maxX, minZ, maxZ;
    final int ground, bottom, height, top;
    final long id;
    private final boolean urban;
    private final double ax, az, mid, across, depth, reach;
    private final int front, storey, bay, rise, style, form;
    private final Palette palette;
    // A tower joined from mapped parts shares one facade, opens interior walls between its parts and runs
    // its window columns from one origin. Every tower part drops invented roof features; a mast keeps its colour.
    private final CityTowers.Member member;
    private final boolean joined, quiet;
    private final Block spire;
    private final Block wall;
    private final boolean tower, house, hipped, parapet, mansard, coastal, terraced, solidRail;
    private final Block roofMaterial;
    // Warm coast only: the opaque stand-in for glass in distant voxels, and the flat deck inside a tiled rim.
    private final Block proxy, deck;
    private final long look;
    private final boolean bearing;
    private final CityLowRise lowRise;
    private final CityHalls hall;
    final CityPyramid pyramid;
    final CityMappedRoof cap;
    final CityBridgeFrame frame;
    final Podium podium;
    record RoofBand(long sourceId, int ground, int base, int height) {}
    final RoofBand roofBand;
    private final boolean clippedPyramid, gallery;

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    /** A solid gallery course keeps the original footprint and any fitted pitch. Never cache this copy. */
    CityBuilding(CityBuilding part, Building feature, CityBuilding span) {
        gallery = true;
        podium = null;
        frame = null;
        urban = true;
        id = part.id;
        rings = part.rings;
        minX = part.minX; maxX = part.maxX; minZ = part.minZ; maxZ = part.maxZ;
        ground = span.ground;
        bottom = ground + feature.base();
        height = part.height;
        top = bottom + height;
        cap = part.cap;
        roofBand = part.roofBand == null ? null : new RoofBand(part.roofBand.sourceId(), ground, feature.base(), feature.height());
        wall = colour(feature.colour(), SMOOTH_SANDSTONE);
        Block cover = CityBuildingStyle.resolve(feature).roof();
        roofMaterial = cover == null ? wall : cover;
        rise = feature.details() == null ? 0 : feature.details().roofHeight();
        palette = null;
        member = null; hall = null; pyramid = null; lowRise = null;
        spire = proxy = deck = null;
        ax = az = mid = across = depth = reach = 0;
        front = storey = bay = style = form = 0;
        look = 0;
        joined = quiet = tower = house = hipped = parapet = mansard = coastal = terraced = false;
        solidRail = bearing = clippedPyramid = false;
    }

    CityBuilding(Building feature, long seed, CityPlan.Terrain terrain) {
        gallery = false;
        var clue = feature.shape() == null ? null : feature.shape().podium();
        podium = clue != null && terrain.overtureCities() && feature.parent() == null && feature.shape().complete()
                ? clue : null;
        rings = feature.rings();
        id = feature.id();
        urban = terrain.urbanCities();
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
        clippedPyramid = terrain.urbanCities() && feature.shape() != null
                && feature.shape().pyramid() && !feature.shape().complete();
        boolean detailed = terrain.detailedCities();
        member = detailed && urban && CityTowers.eligible(feature) ? terrain.tower(feature) : null;
        pyramid = member == null ? CityPyramid.prepare(feature, terrain) : null;
        joined = member != null && member.joined();
        quiet = member != null;
        String mapped = member == null ? feature.colour() : feature.colour().trim();
        CityBuildingStyle evidence = urban ? CityBuildingStyle.resolve(feature) : CityBuildingStyle.NONE;
        // Resolve a joined facade through the same palette as its explicitly painted neighbour.
        if (mapped.isBlank() && joined) mapped = member.facadeColor();
        Block cladding = null;
        if (mapped.isBlank() && !joined && evidence != CityBuildingStyle.NONE) {
            mapped = evidence.color();
            cladding = evidence.wall();
        }
        Block coverOverride = quiet ? null : evidence.roof();
        spire = member != null && member.role() == CityTowers.Role.SPIRE ? mast(mapped) : null;
        // Keep the source id for overlap ordering. Only the facade seed is shared.
        long hash = mix((member == null ? id : member.key()) ^ seed);
        bearing = detailed && feature.parent() != null && feature.base() == 0;
        if (detailed && feature.parent() != null) {
            hall = null;
            cap = null;
            frame = null;
            roofBand = null;
            lowRise = null;
            CityBuilding parent = new CityBuilding(feature.parent(), seed, terrain);
            ground = parent.ground;
            bottom = ground + feature.base();
            height = feature.height() - feature.base();
            top = ground + feature.height();
            tower = parent.tower;
            house = parent.house;
            coastal = parent.coastal;
            look = parent.look;
            form = parent.form;
            style = parent.style;
            palette = parent.palette;
            wall = parent.wall;
            proxy = parent.proxy;
            deck = parent.deck;
            storey = parent.storey;
            bay = parent.bay;
            rise = bearing ? 0 : Math.min(parent.rise, Math.max(0, height - 3));
            mansard = !bearing && parent.mansard;
            roofMaterial = parent.roofMaterial;
            hipped = parent.hipped;
            parapet = !bearing && parent.parapet;
            solidRail = parent.solidRail;
            terraced = false;
            return;
        }
        // Every part of one tower reads its ground, climate and coast at the same datum.
        int x = member != null ? member.datumX() : (int) Math.floor((left + right) / 2);
        int z = member != null ? member.datumZ() : (int) Math.floor((north + south) / 2);
        var architecture = urban ? feature.architecture() : null;
        if (architecture != null && architecture.radius() > 0) {
            x = (int)Math.floor(architecture.x());
            z = (int)Math.floor(architecture.z());
        }
        double scale = terrain.scale(x, z);
        double area = (joined ? member.area() : (hi - lo) * depth * 2) * scale * scale;
        double latitude = Math.abs(terrain.latitude(x, z));
        int realm = terrain.realm(x, z);
        boolean warm = latitude < 36 || realm == Ecoregions.INDOMALAYAN;
        boolean stone = realm == Ecoregions.PALEARCTIC && latitude >= 42;
        // OpenMapTiles gives unmeasured buildings a nominal five metres. Preserve mapped parts.
        int h = pyramid == null ? feature.height() : pyramid.height;
        boolean nominal = h == 5 && feature.base() == 0;
        // A detailed world prefers a surveyed roof height to a guess from the lot and its neighbours.
        int surveyed = detailed && nominal ? terrain.surveyedHeight(feature) : 0;
        // A surveyed roof overrules a ruin label, even on a nominal five-metre lot.
        if (architecture != null && architecture.use() == Use.RUINS
                && (!terrain.overtureCities() || surveyed > 0)) architecture = null;
        hall = architecture == null ? null
                : new CityHalls(architecture, depth, reach, ax, az, mid, across, feature, scale, terrain, front);
        if (surveyed > 0) h = Math.max(3, surveyed);
        else if (nominal && hall != null) h = hall.nominalHeight(scale);
        else if (nominal && evidence.height() > 0) h = evidence.height();
        boolean estimate = nominal && surveyed <= 0 && hall == null && evidence.height() == 0;
        CityLowRise design = pyramid == null && hall == null
                ? CityLowRise.prepare(feature, seed, terrain, evidence, h, estimate) : null;
        if (design != null) h = design.height;
        else if (estimate) {
            int floors = area < 46 ? 1 : area < 240 ? 1 + (int)(hash & 1)
                    : area > 1800 ? 2 + (int)(hash & 1) : 2 + Math.floorMod(hash, 4);
            int neighbourhood = area > 75 ? terrain.typicalHeight(x, z) : 0;
            if (neighbourhood >= 11 && area < 2200) {
                int nearbyFloors = Math.clamp((neighbourhood - 1) / 3, 3, area > 400 ? 11 : 6);
                floors = Math.max(floors, nearbyFloors + Math.floorMod(hash >>> 3, 3) - 1);
            }
            h = floors * 3 + 2;
        }
        lowRise = h <= 24 ? design : null;
        // On unmapped false water an urban footprint stands on the street grade, not the channel.
        int anchor = pyramid == null ? CityGround.anchor(terrain, x, z) : pyramid.ground;
        ground = hall == null ? anchor : hall.ground(terrain, x, z, anchor);
        bottom = ground + feature.base();
        height = h - feature.base();
        top = ground + h;
        cap = terrain.overtureCities() && hall == null && pyramid == null && !joined && spire == null
                ? CityMappedRoof.prepare(feature, height, scale, lowRise != null) : null;
        frame = terrain.overtureCities() && member == null && hall == null && pyramid == null
                && cap == null && lowRise == null ? CityBridgeFrame.prepare(feature, scale) : null;
        // Only a complete raised part with no independent evidence can yield to a mapped cap.
        var shape = feature.shape();
        roofBand = terrain.overtureCities() && feature.base() > 0 && feature.parent() == null
                && shape != null && shape.complete() && shape.sourceId() != 0 && !shape.pyramid()
                && feature.architecture() == null && !joined && spire == null
                && (cap != null || feature.details() == null && feature.colour().isBlank())
                ? new RoofBand(shape.sourceId(), ground, feature.base(), feature.height()) : null;
        // A nested tower part borrows its ground, but its mapped cap has its own finish.
        if (cap != null) coverOverride = evidence.roof();
        tower = h >= 36;
        house = h <= 12 && area <= 420 && feature.base() == 0;
        // Asked once per building, so a footprint never straddles two looks.
        coastal = detailed && terrain.warmCoast(x, z);
        if (!coastal) {
            look = 0;
            form = 0;
            proxy = null;
            deck = null;
            solidRail = false;
            // Mapped setbacks and the spire often come as independent polygons. A named
            // finish governs the whole facade, including mullions, glass and horizontal bands.
            Palette finish = finish(mapped);
            style = finish == LIMESTONE ? 3 : finish == STEEL ? 1 : finish == BLUE_GLASS ? 2 : (int)(hash >>> 9) & 7;
            Palette[] set = tower ? TOWERS : !house ? (stone ? STONE_BLOCKS : BLOCKS) : warm ? WARM : HOMES;
            Palette dark = joined ? restrained(mapped) : null;
            palette = dark != null ? dark : finish != null ? finish : set[Math.floorMod(hash >>> 16, set.length)];
            wall = cladding != null ? cladding : colour(mapped, palette.wall);
            storey = tower || !house && (style & 1) == 0 ? 4 : 3;
            bay = tower ? 4 + style % 3 : 3 + (style & 1);
            boolean pitched = house && h >= 5 && (style != 0 || latitude > 45);
            boolean attic = !house && !tower && area < (stone ? 2200 : 1000) && height > 10 && feature.base() == 0 && style < (stone ? 7 : 4);
            rise = pitched || attic ? Math.clamp((int) Math.round(depth * (warm ? .45 : .68)), 2, Math.min(height-3, attic ? 3 : 6)) : 0;
            mansard = stone && attic;
            roofMaterial = coverOverride != null ? coverOverride : stone && !tower && !house ? STONE_BRICKS : palette.roof;
            hipped = attic || (style & 1) == 0;
            parapet = rise == 0 && height > 4 && (style & 2) == 0;
            terraced = cap == null && !quiet && tower && height > 50 && bottom == ground && depth > 6 && style % 3 != 0;
            return;
        }
        // Tower parts and raised parts share a look with the rest of their block, so a podium,
        // its setbacks and its crown read as one building. Houses and low lots vary one by one.
        boolean part = tower || feature.base() > 0;
        long key = joined ? member.key() : part ? ((long) Math.floorDiv(x, 48) << 32) ^ (Math.floorDiv(z, 48) & 0xffffffffL) : id;
        look = mix(key ^ mix(seed ^ 0x57a7c0a5e1L));
        String named = mapped;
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
        Block skin = cladding != null ? cladding : f == GLASS ? ((look >>> 26 & 1) == 0 ? SMOOTH_QUARTZ : POLISHED_DIORITE)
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
        Block tile = (look >>> 32 & 3) == 0 ? TERRACOTTA : ORANGE_TERRACOTTA;
        Block membrane = MEMBRANES[(int)(look >>> 34) & 3];
        Block cover = coverOverride != null ? coverOverride : f == MEDITERRANEAN ? tile : f == COTTAGE ? METAL_ROOFS[(int) Math.floorMod(look >>> 34, 3)] : membrane;
        palette = new Palette(skin, trim, frame, glazing, cover, house ? BIRCH_PLANKS : SMOOTH_STONE);
        wall = skin;
        // Sunlit glass reads as pale blue-grey from afar. A mapped glass colour keeps its own match.
        proxy = f == GLASS && glassy && tinted != null ? tinted : CLAY;
        storey = !house && (f == GLASS || f == MODERN) ? 4 : 3;
        int pair = (int)(look >>> 36 & 1);
        bay = house ? 3 + pair : f == BALCONY ? 4 + pair : f == MODERN ? 4 + 2*pair : 3;
        int r = 0;
        if (house) {
            if (f != MODERN && h >= 5) r = Math.clamp(Math.round(depth * .45), 2, Math.min(height - 3, 6));
        } else if (!quiet && f == MEDITERRANEAN && height >= 8 && (tower || feature.base() == 0)) {
            // A tiled pyramid crowns a tower; a lower block gets a tiled rim round a flat deck.
            r = Math.clamp(Math.round(depth * .45), 2, Math.min(height - 3, tower ? 6 : 3));
        }
        rise = r;
        deck = f == MEDITERRANEAN && !house && !tower ? membrane : cover;
        mansard = false;
        roofMaterial = cover;
        hipped = true;
        parapet = rise == 0 && height > 4;
        solidRail = (look >>> 48 & 1) == 0;
        terraced = cap == null && !quiet && tower && height > 50 && bottom == ground && depth > 6 && (f == BALCONY || f == MODERN)
                && (look >>> 44 & 1) == 0;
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

    /** One restrained dark finish for a joined tower mapped black or near it: no pale frames or bands. */
    private static Palette restrained(String name) {
        int rgb = rgb(name);
        if (rgb < 0 || luma(rgb) >= 80) return null;
        Block skin = colour(name, null);
        if (skin == null) skin = nearest(rgb);
        Block mullion = skin == GRAY_CONCRETE ? POLISHED_BLACKSTONE : POLISHED_DEEPSLATE;
        return new Palette(skin, skin, mullion, GRAY_STAINED_GLASS, GRAY_CONCRETE, GRAY_CONCRETE);
    }

    /** A mast in its mapped colour, or the usual steel. */
    private static Block mast(String name) {
        Block mapped = colour(name, null);
        if (mapped != null) return mapped;
        int rgb = rgb(name);
        return rgb < 0 ? IRON_BLOCK : nearest(rgb);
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

    /** A single stack in a footprint. Depth, door and window positions use the nearest facade. */
    record Slice(CityBuilding building, int roof, int eave, int along, int u, int v,
                 boolean edge, boolean entry, boolean corner, boolean chimney, boolean dormer, double inset,
                 double end, int kit, int hidden) {
        /** {@code hidden}: up to this level the slice's edge stands against another joined part. */
        Slice(CityBuilding building, int roof, int eave, int along, int u, int v, boolean edge, boolean entry,
              boolean corner, boolean chimney, boolean dormer, double inset, double end, int kit) {
            this(building, roof, eave, along, u, v, edge, entry, corner, chimney, dormer, inset, end, kit, Integer.MIN_VALUE);
        }
        int bottom() { return building.bottom; }
        boolean portal() { return building.frame != null && !edge; }
        BlockState state(int y, int voxel) {
            if (building.frame != null) return building.frame.block(this, y, voxel).defaultBlockState();
            if (building.pyramid != null) return building.pyramid.state(this, y, voxel);
            return building.lowRise != null && y > building.bottom ? building.lowRise.state(this, y, voxel)
                    : building.block(this, y, voxel).defaultBlockState();
        }
    }

    boolean ordinaryRaisedFloor() {
        return bottom > ground && !gallery && hall == null && member == null && spire == null
                && pyramid == null && cap == null && frame == null && lowRise == null;
    }

    // Tower membership can change the datum and facade without replacing the original floor.
    boolean podiumTower() {
        return bottom > ground && !gallery && hall == null && pyramid == null
                && cap == null && frame == null && lowRise == null;
    }

    boolean galleryPitch() { return gallery && cap != null; }

    boolean ruins() { return hall != null && hall.ruins(); }

    boolean tinyPlinth() {
        return bottom == ground && height == 2 && hall == null && pyramid == null && cap == null
                && !bearing && rings.size() == 1 && maxX - minX <= 2 && maxZ - minZ <= 2;
    }

    boolean isCompactSpire(int step) {
        return spire != null && maxX - minX <= 1.5 * step && maxZ - minZ <= 1.5 * step;
    }

    Slice sample(double x, double z, int voxel) {
        return sample(x, z, voxel, false);
    }

    // A single voxel represents the whole mast, including its rim at the mapped height.
    Slice sample(double x, double z, int voxel, boolean spireTip) {
        // Retain the DEM until the existing query supplies a complete landmark outline.
        if (clippedPyramid) return null;
        if (frame != null) return frame.sample(this, x, z, voxel);
        if (pyramid != null) return pyramid.sample(this, x, z, voxel);
        if (lowRise != null) return lowRise.sample(this, x, z, voxel);
        if (x < minX || x > maxX || z < minZ || z > maxZ) return null;
        boolean inside = false, door = false, longFace = false;
        double closest = Double.MAX_VALUE, along = 0, end = 0, faceX = 1, faceZ = 0;
        double[][][] walls = joined ? member.shared() : null;
        // A joined part counts its window columns along the nearest outside face, not an inner wall.
        double open = Double.MAX_VALUE, openX = 1, openZ = 0;
        boolean exposed = false;
        int cover = Integer.MAX_VALUE;
        for (int r = 0; r < rings.size(); r++) {
            double[] ring = rings.get(r);
            for (int i = 0, j = ring.length - 2; i < ring.length; j=i, i+=2) {
                double px = ring[j], pz = ring[j+1], dx = ring[i]-px, dz = ring[i+1]-pz;
                if ((pz > z) != (ring[i+1] > z) && x < px + (z-pz)*dx/dz) inside = !inside;
                double len2 = dx*dx + dz*dz;
                if (len2 == 0) continue;
                double t = Math.clamp(((x-px)*dx + (z-pz)*dz) / len2, 0, 1);
                double rx = x - (px+t*dx), rz = z - (pz+t*dz), d = rx*rx + rz*rz;
                if (d < closest) {
                    closest = d;
                    double length = Math.sqrt(len2);
                    along = t * length;
                    end = Math.min(along, length - along);
                    longFace = length >= 8;
                    door = ring == rings.getFirst() && i == front && length >= 4 && Math.abs(along - length/2) <= (house ? .75 : 1.45);
                    faceX = dx / length;
                    faceZ = dz / length;
                }
                if (joined && d < 1.05 * 1.05) {
                    // An edge against a joined part is an interior up to that part's roof.
                    double[] runs = walls == null || walls[r] == null ? null : walls[r][i / 2];
                    double at = t * Math.sqrt(len2);
                    int against = Integer.MAX_VALUE;
                    if (runs != null) for (int k = 0; k < runs.length; k += 3)
                        if (at >= runs[k] - .25 && at <= runs[k+1] + .25) against = Math.min(against, (int) runs[k+2]);
                    if (against != Integer.MAX_VALUE) cover = Math.min(cover, against);
                    else {
                        exposed = true;
                        if (d < open) {
                            open = d;
                            openX = dx / Math.sqrt(len2);
                            openZ = dz / Math.sqrt(len2);
                        }
                    }
                }
            }
        }
        if (!inside) return null;
        if (gallery) {
            int roof = cap == null ? top : cap.roof(top, x, z, voxel);
            return new Slice(this, roof, top - rise, 0, 0, 0, false, false, false, false, false, 0, 0, 0);
        }
        double distance = Math.sqrt(closest);
        double u = ax*x + az*z - mid, v = ax*z - az*x - across;
        if (hall != null) return hall.sample(this, x, z, u, v, along, end, distance, door);
        int hidden = exposed || cover == Integer.MAX_VALUE ? Integer.MIN_VALUE : ground + cover - 2;
        if (joined) along = exposed ? rhythm(x, z, openX, openZ) : rhythm(x, z, faceX, faceZ);
        boolean edge = distance < 1.05, rim = edge && top > hidden;
        if (cap != null)
            return new Slice(this, cap.roof(top, x, z, voxel), top - cap.rise(), (int)Math.floor(along),
                    (int)Math.floor(u), (int)Math.floor(v), edge, door, end < 1, false, false, distance, end, 0);
        int eave = top - rise, roof = top;
        boolean chimney = false, dormer = false;
        if (rise > 0) {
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
        } else if (parapet && !rim && !spireTip) {
            roof = top - 1;
        }
        int kit = 0;
        if (!quiet && coastal && !bearing) {
            // One housing at the core and a few plant units placed once per roof, never a grid.
            if (rise == 0 && !house && depth > 5 && distance > 1.6 && height > 6) {
                if (depth > 7 && height > 10 && Math.abs(u) < 3 && Math.abs(v) < 2) kit = CORE;
                else if (plant(u, v)) kit = PLANT;
                if (kit != 0) roof = top;
            }
        } else if (!quiet && !bearing && rise == 0 && !house && depth > 7 && distance > 2 && height > 10) {
            // Keep lifts and ventilation below the surveyed roofline on parapeted roofs.
            if (Math.abs(u) < 3 && Math.abs(v) < 2) roof = top;
            else if (style >= 3 && Math.abs(v+4) < 1 && Math.floorMod((int)Math.floor(u), 11) < 2)
                roof = top;
        }
        if (terraced) {
            // Leave terraces below the crown without moving the measured high point.
            if (distance < 1.6) roof = top - Math.min(12, height / 5);
            else if (distance < 3.2) roof = top - Math.min(6, height / 10);
        }
        if (roof < top) kit = 0;
        return new Slice(this, roof, eave, (int) Math.floor(along), (int) Math.floor(u), (int) Math.floor(v),
                edge, door, end < 1, chimney, dormer, distance, end, kit, hidden);
    }

    /** True when this footprint is thin enough along at least one axis (including rotated/diagonal) to miss coarse centres. */
    boolean isThinFor(int step) {
        double threshold = step * 1.5;
        return (maxX - minX) < threshold || (maxZ - minZ) < threshold || depth * 2.0 < threshold;
    }

    // Stratified interior sub-grid fractions (cardinal midpoints first so the closest hit to cell centre wins).
    private static final double[] THIN_SUB_X = {0.5, 0.5, 1.0 / 6.0, 5.0 / 6.0, 1.0 / 6.0, 5.0 / 6.0, 1.0 / 6.0, 5.0 / 6.0};
    private static final double[] THIN_SUB_Z = {1.0 / 6.0, 5.0 / 6.0, 0.5, 0.5, 1.0 / 6.0, 1.0 / 6.0, 5.0 / 6.0, 5.0 / 6.0};

    /**
     * Multi-samples and intersects a coarse cell {@code [cellMinX, cellMinX+step] x [cellMinZ, cellMinZ+step]}
     * for tall thin/elongated/diagonal footprints so they stay continuous at L1–L3 without bloating into streets.
     */
    Slice sampleThinCell(double cellMinX, double cellMinZ, int step, boolean centreMissed) {
        if (frame != null) return frame.sample(this, cellMinX + step*.5, cellMinZ + step*.5, step);
        double cellMaxX = cellMinX + step, cellMaxZ = cellMinZ + step;
        if (maxX < cellMinX || minX > cellMaxX || maxZ < cellMinZ || minZ > cellMaxZ) return null;

        // 1. Stratified interior sub-grid.
        for (int i = 0; i < THIN_SUB_X.length; i++) {
            Slice hit = sample(cellMinX + THIN_SUB_X[i] * step, cellMinZ + THIN_SUB_Z[i] * step, step);
            if (hit != null) return hit;
        }

        // 2. Footprint centroid inside this cell (preserves compact sub-voxel spires).
        double cx = (minX + maxX) * 0.5, cz = (minZ + maxZ) * 0.5;
        if (!centreMissed && cx >= cellMinX && cx <= cellMaxX && cz >= cellMinZ && cz <= cellMaxZ) {
            Slice cap = sample(cx, cz, step);
            if (cap != null) return cap;
        }

        // 3. Clipped outline-edge intersection against an inset cell box (retains ultra-thin diagonal blades).
        double margin = step * 0.125;
        double boxMinX = cellMinX + margin, boxMaxX = cellMaxX - margin;
        double boxMinZ = cellMinZ + margin, boxMaxZ = cellMaxZ - margin;
        double eps = Math.min(0.25, Math.max(0.05, depth * 0.25));
        double[] outline = rings.getFirst();
        for (int i = 0, j = outline.length - 2; i < outline.length; j = i, i += 2) {
            double px = outline[j], pz = outline[j + 1];
            double dx = outline[i] - px, dz = outline[i + 1] - pz;
            double len2 = dx * dx + dz * dz;
            if (len2 == 0) continue;
            double t0 = 0.0, t1 = 1.0;
            // Liang-Barsky clip against [boxMinX, boxMaxX] x [boxMinZ, boxMaxZ].
            if (dx == 0.0) {
                if (px < boxMinX || px > boxMaxX) continue;
            } else {
                double tx1 = (boxMinX - px) / dx, tx2 = (boxMaxX - px) / dx;
                t0 = Math.max(t0, Math.min(tx1, tx2));
                t1 = Math.min(t1, Math.max(tx1, tx2));
                if (t1 < t0) continue;
            }
            if (dz == 0.0) {
                if (pz < boxMinZ || pz > boxMaxZ) continue;
            } else {
                double tz1 = (boxMinZ - pz) / dz, tz2 = (boxMaxZ - pz) / dz;
                t0 = Math.max(t0, Math.min(tz1, tz2));
                t1 = Math.min(t1, Math.max(tz1, tz2));
                if (t1 < t0) continue;
            }
            double midT = 0.5 * (t0 + t1);
            double mx = px + midT * dx, mz = pz + midT * dz;
            double invLen = 1.0 / Math.sqrt(len2);
            double nx = -dz * invLen, nz = dx * invLen;
            Slice hit = sample(mx + eps * nx, mz + eps * nz, step);
            if (hit != null) return hit;
            hit = sample(mx - eps * nx, mz - eps * nz, step);
            if (hit != null) return hit;
            hit = sample(mx, mz, step);
            if (hit != null) return hit;
        }
        return null;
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
        return !quiet && parapet && !house && depth > 7 && s.inset > 2 && s.v == -4
                && style >= 3 && Math.floorMod(s.u, 11) < 2;
    }

    private Block block(Slice s, int y, int voxel) {
        if (gallery) return y < s.eave ? wall : voxel > 1 ? CityLowRise.opaque(roofMaterial) : roofMaterial;
        if (hall != null) return hall.block(s, y, voxel);
        if (cap != null && y >= s.eave) return voxel > 1 ? CityLowRise.opaque(roofMaterial) : roofMaterial;
        int floor = y - bottom;
        if (floor <= 0) return floor == 0 ? palette.floor : STONE_BRICKS;
        if (bearing && y >= top) return roofMaterial;
        if (s.chimney && y >= s.eave) return BRICKS;
        if (tower && depth <= 2.5 && top - ground > 100) return height > 100 && y % 9 == 0 ? IRON_BLOCK : spire != null ? spire : palette.frame;
        if (coastal) return coast(s, y, voxel, floor);
        if (rise == 0 && roofVent(s) && y == s.roof) return POLISHED_TUFF;
        if (y >= s.roof) {
            if (rise > 0) return roofMaterial;
            if (edge(s, y)) return palette.trim;
            // Raised service housings and glazed skylights on broad flat roofs.
            if (!quiet && depth > 6 && Math.abs(s.u) < 3 && Math.abs(s.v) < 2) return POLISHED_ANDESITE;
            if (!tower && depth > 8 && Math.floorMod(s.u, 9) < 2 && Math.floorMod(s.v, 15) < 6)
                return LIGHT_BLUE_STAINED_GLASS;
            return roofMaterial;
        }
        if (rise > 0 && y >= s.eave) {
            if (s.dormer && s.edge && y == s.eave + 1)
                return palette.glazing;
            return y >= s.roof - 1 ? roofMaterial : palette.frame;
        }
        if (voxel > 1) {
            // Do not turn every distant tower into the same dark slab with white stripes.
            // Retain facade rhythm down to paired windows, with solid proxy glass for the skyline.
            if (house || voxel > 8 || (voxel == 8 && !urban)) return wall;
            if (voxel == 8) {
                if (height < 16) return wall;
                Block glass = palette.glazing == CYAN_STAINED_GLASS || palette.glazing == BLUE_STAINED_GLASS
                        ? CYAN_TERRACOTTA
                        : palette.glazing == GRAY_STAINED_GLASS ? GRAY_CONCRETE : LIGHT_GRAY_CONCRETE;
                Block accent = glass != wall ? glass : palette.trim != wall ? palette.trim : palette.frame;
                int band = Math.floorDiv(y - ground, 8);
                if (tower) {
                    if (style == 3 && (s.end < 6 || Math.floorMod(Math.floorDiv(s.along, 8), 3) == 0)) return wall;
                    if (band > 0 && Math.floorMod(band, 4) == 0 && palette.trim != accent) return palette.trim;
                    return (band & 1) == 1 ? accent : wall;
                }
                return (band & 1) == 1 && y < s.roof - 4 ? accent : wall;
            }
            int col = Math.floorMod(s.along, bay);
            if (col < 2 && (style == 3 || voxel <= 2)) return style == 3 ? wall : palette.frame;
            if (Math.floorMod(y-ground, storey*4) < voxel) return palette.trim;
            if (!tower && (voxel > 2 || Math.floorMod(floor,storey) < 2)) return wall;
            if (palette.glazing == CYAN_STAINED_GLASS || palette.glazing == BLUE_STAINED_GLASS)
                return CYAN_TERRACOTTA;
            return palette.glazing == GRAY_STAINED_GLASS ? GRAY_CONCRETE : LIGHT_GRAY_CONCRETE;
        }
        int row = Math.floorMod(floor, storey), col = Math.floorMod(s.along, bay);
        boolean terraceWall = terraceWall(s, y);
        if (!edge(s, y) && !terraceWall) {
            if (floor % storey == 0 || y == s.roof - 1) return palette.floor;
            if (Math.abs(s.u) <= 1 && Math.abs(s.v) <= 1 && !house) return palette.frame;
            if (tower && Math.floorMod(s.u, 8) == 0 && Math.floorMod(s.v, 8) == 0) return palette.trim;
            return AIR;
        }
        if (s.entry && bottom == ground && floor <= 2) return AIR;
        if (s.entry && floor == 3) return palette.frame;
        if (joined) {
            // One curtain wall: unbroken mullions, a spandrel at each floor, no contrasting bands.
            if (s.corner || col == 0) return palette.frame;
            return row == 0 || y == s.eave - 1 ? wall : palette.glazing;
        }
        if (s.corner) return palette.trim;
        if (tower && style == 3 && col < 2) return col == 0 ? palette.frame : wall;
        if (row == 0 || y == s.eave - 1) return tower && style % 3 == 0 ? wall : palette.trim;
        if (!house && floor <= 3) return col == 0 ? palette.frame : palette.glazing;
        if (tower) {
            if (col == 0) return style == 3 ? wall : palette.frame;
            if (row == 1 && style % 3 == 1) return wall;
            return palette.glazing;
        }
        if (col == 0 || row == 1 && storey == 4) return wall;
        if (house && col == bay-1) return style % 2 == 0 ? palette.frame : wall;
        return palette.glazing;
    }

    private boolean terraceWall(Slice s, int y) {
        return terraced && ((y > top - Math.min(12, height / 5) && s.inset < 2.65)
                || (y > top - Math.min(6, height / 10) && s.inset < 4.25));
    }

    /** Distance along a face from the tower's shared origin, so window columns run on across joined parts. */
    private double rhythm(double x, double z, double dx, double dz) {
        double a = dx * member.axisX() + dz * member.axisZ(), b = dz * member.axisX() - dx * member.axisZ();
        if (Math.abs(a) >= Math.abs(b) ? a < 0 : b < 0) { dx = -dx; dz = -dz; }
        return (x - member.datumX()) * dx + (z - member.datumZ()) * dz;
    }

    /** An edge facing the street, not one standing against another joined part. */
    private static boolean edge(Slice s, int y) {
        return s.edge && y > s.hidden;
    }

    /** Warm-coast masonry: stucco, restrained tinted glass, shaded balcony recesses and light roofs. */
    private Block coast(Slice s, int y, int voxel, int floor) {
        if (y >= s.roof) {
            if (rise > 0) return s.roof == top && s.inset >= 4 && deck != roofMaterial ? deck : roofMaterial;
            if (edge(s, y)) return palette.trim;
            if (s.kit == CORE) return wall;
            if (s.kit == PLANT) return LIGHT_GRAY_CONCRETE;
            return roofMaterial;
        }
        if (rise > 0 && y >= s.eave) return y >= s.roof - 1 ? roofMaterial : wall;
        if (voxel > 1) {
            // Distant facades keep their light masonry and read glass as a pale, sky-toned band.
            // Slab lines keep the same share of the facade at every voxel size.
            if (house) return wall;
            boolean glass = form == GLASS;
            if (voxel > 8 || (voxel == 8 && !urban)) return glass ? proxy : wall;
            if (voxel == 8) {
                if (height < 16) return glass ? proxy : wall;
                if (s.end < 6) return glass ? palette.frame : wall;
                if (!glass && Math.floorMod(Math.floorDiv(s.along, 8), form == BALCONY ? 4 : 3) == 0) return wall;
                int band = Math.floorDiv(floor, 8);
                if (glass) return Math.floorMod(band, 3) == 0 ? palette.trim : proxy;
                return (band & 1) == 1 ? proxy : form == BALCONY && Math.floorMod(band, 4) == 0 ? palette.trim : wall;
            }
            if (s.end < voxel * .75) return glass ? palette.frame : wall;
            if (!glass && Math.floorMod(Math.floorDiv(s.along, voxel), form == BALCONY ? 4 : 3) == 0) return wall;
            int period = storey * (glass ? voxel : Math.max(1, voxel / 2));
            int first = Math.floorMod(floor - voxel / 2, period);
            if (first == 0 || first + voxel > period) return form == BALCONY || glass ? palette.trim : wall;
            return proxy;
        }
        int row = Math.floorMod(floor, storey), col = Math.floorMod(s.along, bay);
        boolean terrace = terraceWall(s, y);
        boolean upper = floor > storey || bottom != ground;
        boolean recessed = form == BALCONY && depth > 5 && upper;
        if (!edge(s, y) && !terrace) {
            // The glass line sits one block behind the balcony edge, in shade.
            if (recessed && s.inset < 2.1 && y < s.roof - 1) return row == 0 ? palette.floor : palette.glazing;
            if (floor % storey == 0 || y == s.roof - 1) return palette.floor;
            if (Math.abs(s.u) <= 1 && Math.abs(s.v) <= 1 && !house) return palette.frame;
            if (tower && Math.floorMod(s.u, 8) == 0 && Math.floorMod(s.v, 8) == 0) return palette.trim;
            return AIR;
        }
        if (s.entry && bottom == ground && floor <= 2) return AIR;
        if (s.entry && floor == 3) return palette.trim;
        if (!house && (rise == 0 ? y == s.roof - 1 : y == s.eave - 1)) return palette.trim;
        if (s.corner) return form == MEDITERRANEAN && (y & 1) == 0 ? palette.trim : form == GLASS ? palette.frame : wall;
        if (house) return row == 0 || col == 0 || col == bay - 1 ? wall : palette.glazing;
        if (terrace && !edge(s, y)) return col == 0 ? wall : row == 0 ? palette.trim : palette.glazing;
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
