package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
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

    private final List<double[]> rings;
    final double minX, maxX, minZ, maxZ;
    final int ground, bottom, height, top;
    final long id;
    private final double ax, az, mid, across, depth;
    private final int front, storey, bay, rise, style;
    private final Palette palette;
    private final Block wall;
    private final boolean tower, house, hipped, parapet, mansard;
    private final Block roofMaterial;

    static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    CityBuilding(Building feature, long seed, CityPlan.Terrain terrain) {
        rings = feature.rings();
        id = feature.id();
        long hash = mix(id ^ seed);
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
        int x = (int) Math.floor((left + right) / 2), z = (int) Math.floor((north + south) / 2);
        double scale = terrain.scale(x, z);
        double area = (hi - lo) * depth * 2 * scale * scale;
        double latitude = Math.abs(terrain.latitude(x, z));
        int realm = terrain.realm(x, z);
        boolean warm = latitude < 36 || realm == Ecoregions.INDOMALAYAN;
        boolean stone = realm == Ecoregions.PALEARCTIC && latitude >= 42;
        // OpenMapTiles gives unmeasured buildings a nominal five metres. Preserve mapped parts.
        int h = feature.height();
        if (h == 5 && feature.base() == 0) {
            int floors = area < 46 ? 1 : area < 240 ? 1 + (int)(hash & 1)
                    : area > 1800 ? 2 + (int)(hash & 1) : 2 + Math.floorMod(hash, 4);
            int neighbourhood = area > 75 ? terrain.typicalHeight(x, z) : 0;
            if (neighbourhood >= 11 && area < 2200) {
                int nearbyFloors = Math.clamp((neighbourhood - 1) / 3, 3, area > 400 ? 11 : 6);
                floors = Math.max(floors, nearbyFloors + Math.floorMod(hash >>> 3, 3) - 1);
            }
            h = floors * 3 + 2;
        }
        ground = Math.max(terrain.land(x, z), terrain.water(x, z));
        bottom = ground + feature.base();
        height = h - feature.base();
        top = ground + h;
        tower = h >= 36;
        house = h <= 12 && area <= 420 && feature.base() == 0;
        // Mapped setbacks and the spire often come as independent polygons. A named
        // finish governs the whole facade, including mullions, glass and horizontal bands.
        Palette finish = finish(feature.colour());
        style = finish == LIMESTONE ? 3 : finish == STEEL ? 1 : finish == BLUE_GLASS ? 2 : (int)(hash >>> 9) & 7;
        Palette[] set = tower ? TOWERS : !house ? (stone ? STONE_BLOCKS : BLOCKS) : warm ? WARM : HOMES;
        palette = finish != null ? finish : set[Math.floorMod(hash >>> 16, set.length)];
        wall = colour(feature.colour(), palette.wall);
        storey = tower || !house && (style & 1) == 0 ? 4 : 3;
        bay = tower ? 4 + style % 3 : 3 + (style & 1);
        boolean pitched = house && h >= 5 && (style != 0 || latitude > 45);
        boolean attic = !house && !tower && area < (stone ? 2200 : 1000) && height > 10 && feature.base() == 0 && style < (stone ? 7 : 4);
        rise = pitched || attic ? Math.clamp((int) Math.round(depth * (warm ? .45 : .68)), 2, Math.min(height-3, attic ? 3 : 6)) : 0;
        mansard = stone && attic;
        roofMaterial = stone && !tower && !house ? STONE_BRICKS : palette.roof;
        hipped = attic || (style & 1) == 0;
        parapet = rise == 0 && height > 4 && (style & 2) == 0;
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

    /** A single stack in a footprint. Depth, door and window positions use the nearest facade. */
    record Slice(CityBuilding building, int roof, int eave, int along, int u, int v,
                 boolean edge, boolean entry, boolean corner, boolean chimney, boolean dormer, double inset) {
        int bottom() { return building.bottom; }
        BlockState state(int y, int voxel) { return building.block(this, y, voxel).defaultBlockState(); }
    }

    Slice sample(double x, double z, int voxel) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return null;
        boolean inside = false, door = false, longFace = false;
        double closest = Double.MAX_VALUE, along = 0, end = 0;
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
                    double length = Math.sqrt(len2);
                    along = t * length;
                    end = Math.min(along, length - along);
                    longFace = length >= 8;
                    door = ring == rings.getFirst() && i == front && length >= 4 && Math.abs(along - length/2) <= (house ? .75 : 1.45);
                }
            }
        }
        if (!inside) return null;
        double distance = Math.sqrt(closest);
        double u = ax*x + az*z - mid, v = ax*z - az*x - across;
        boolean edge = distance < 1.05;
        int eave = top - rise, roof = top;
        boolean chimney = false, dormer = false;
        if (rise > 0) {
            double run = hipped ? distance : depth - Math.abs(v);
            double span = house ? depth : Math.min(depth, 4);
            // A steep outer slope gives way to a near-flat zinc deck on perimeter blocks.
            roof = mansard ? top - (distance < 1.1 ? 2 : distance < 2.1 ? 1 : 0)
                    : eave + Math.clamp((int) Math.floor(run * (rise+1) / span), 0, rise);
            dormer = !house && longFace && distance < 2.1 && end > 2 && Math.floorMod((int)along, 6) < 2;
            if (dormer) roof = Math.max(roof, eave + 2);
            chimney = house && style >= 4 && Math.abs(u - 2.5) < .75 && Math.abs(v - 1) < .75;
            if (chimney) roof = top;
        } else if (parapet && !edge) {
            roof = top - 1;
        }
        if (rise == 0 && !house && depth > 7 && distance > 2 && height > 10) {
            // Keep lifts and ventilation below the surveyed roofline on parapeted roofs.
            if (Math.abs(u) < 3 && Math.abs(v) < 2) roof = top;
            else if (style >= 3 && Math.abs(v+4) < 1 && Math.floorMod((int)Math.floor(u), 11) < 2)
                roof = top;
        }
        if (tower && height > 50 && bottom == ground && depth > 6 && style % 3 != 0) {
            // Leave terraces below the crown without moving the measured high point.
            if (distance < 1.6) roof = top - Math.min(12, height / 5);
            else if (distance < 3.2) roof = top - Math.min(6, height / 10);
        }
        return new Slice(this, roof, eave, (int) Math.floor(along), (int) Math.floor(u), (int) Math.floor(v),
                edge, door, end < 1, chimney, dormer, distance);
    }

    private boolean roofVent(Slice s) {
        return parapet && !house && depth > 7 && s.inset > 2 && s.v == -4
                && style >= 3 && Math.floorMod(s.u, 11) < 2;
    }

    private Block block(Slice s, int y, int voxel) {
        int floor = y - bottom;
        if (floor <= 0) return floor == 0 ? palette.floor : STONE_BRICKS;
        if (s.chimney && y >= s.eave) return BRICKS;
        if (tower && depth <= 2.5 && top - ground > 100) return height > 100 && y % 9 == 0 ? IRON_BLOCK : palette.frame;
        if (rise == 0 && roofVent(s) && y == s.roof) return POLISHED_TUFF;
        if (y >= s.roof) {
            if (rise > 0) return roofMaterial;
            if (s.edge) return palette.trim;
            // Raised service housings and glazed skylights on broad flat roofs.
            if (depth > 6 && Math.abs(s.u) < 3 && Math.abs(s.v) < 2) return POLISHED_ANDESITE;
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
            if (house || voxel >= 8) return wall;
            int col = Math.floorMod(s.along, bay);
            if (col < 2 && (style == 3 || voxel <= 2)) return style == 3 ? wall : palette.frame;
            if (Math.floorMod(y-ground, storey*4) < voxel) return palette.trim;
            if (!tower && (voxel > 2 || Math.floorMod(floor,storey) < 2)) return wall;
            if (palette.glazing == CYAN_STAINED_GLASS || palette.glazing == BLUE_STAINED_GLASS)
                return CYAN_TERRACOTTA;
            return palette.glazing == GRAY_STAINED_GLASS ? GRAY_CONCRETE : LIGHT_GRAY_CONCRETE;
        }
        int row = Math.floorMod(floor, storey), col = Math.floorMod(s.along, bay);
        boolean terraceWall = tower && height > 50 && bottom == ground && depth > 6 && style % 3 != 0
                && ((y > top - Math.min(12, height / 5) && s.inset < 2.65)
                    || (y > top - Math.min(6, height / 10) && s.inset < 4.25));
        if (!s.edge && !terraceWall) {
            if (floor % storey == 0 || y == s.roof - 1) return palette.floor;
            if (Math.abs(s.u) <= 1 && Math.abs(s.v) <= 1 && !house) return palette.frame;
            if (tower && Math.floorMod(s.u, 8) == 0 && Math.floorMod(s.v, 8) == 0) return palette.trim;
            return AIR;
        }
        if (s.entry && bottom == ground && floor <= 2) return AIR;
        if (s.entry && floor == 3) return palette.frame;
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
}
