package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.minecraft.cubic.earth.CityBuilding.Slice;
import java.util.Arrays;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** Mapped halls have one open volume. Roofs and bays use the same footprint coordinates at every LOD. */
final class CityHalls {
    private final Architecture design;
    private final Use use;
    private final double halfWidth, crossing, offset;
    private final boolean swap, elongated, monument;
    private final int threshold;
    private final Block stone;
    private final int bay, shellRise;

    CityHalls(Architecture design, double depth, double reach, double axisX, double axisZ,
              double mid, double across, Building feature, double scale, CityPlan.Terrain terrain, int front) {
        this.design = design;
        use = design.use();
        swap = depth > reach;
        elongated = Math.max(depth, reach) >= 1.5 * Math.min(depth, reach);
        halfWidth = Math.min(depth, reach);
        double a = axisX * design.x() + axisZ * design.z() - mid;
        double b = axisX * design.z() - axisZ * design.x() - across;
        crossing = swap ? b : a;
        offset = swap ? a : b;
        int rgb = CityBuilding.rgb(feature.colour());
        stone = rgb >= 0 ? CityBuilding.nearest(rgb) : use == Use.CIVIC ? CALCITE : SMOOTH_SANDSTONE;
        // Only parts of a mapped crossing carry a radius, including detached roof pieces.
        monument = terrain.overtureCities() && design.radius() > 0 && switch (use) {
            case NAVE, WORSHIP, DRUM, DOME, LANTERN -> true;
            default -> false;
        };
        // A verified rise is already in vertical metres. Only the radius estimate needs map scale.
        var shape = feature.shape();
        var roof = shape == null ? null : shape.landmarkRoof();
        if (monument && use == Use.DOME && Double.isFinite(design.radius()) && feature.base() > 0
                && roof != null && shape.complete() && !shape.pyramid() && "dome".equals(roof.shape())
                && roof.rise() >= 2 && roof.rise() <= (long)feature.height() - feature.base()) {
            shellRise = roof.rise();
        } else shellRise = Math.max(2, (int)Math.round(design.radius() * scale));
        bay = monument || use == Use.NAVE ? 10 : use == Use.SHED ? 12 : 6;
        if (monument && feature.base() == 0 && (use == Use.NAVE || use == Use.WORSHIP)) {
            // The door is centred on the longest outer face. Never cut an open door over a drop.
            double[] ring = feature.rings().getFirst();
            int prev = front == 0 ? ring.length - 2 : front - 2;
            threshold = terrain.land((int)Math.floor((ring[prev] + ring[front]) / 2),
                    (int)Math.floor((ring[prev+1] + ring[front+1]) / 2));
        } else threshold = Integer.MIN_VALUE;
    }

    int ground(CityPlan.Terrain terrain, int x, int z, int anchor) {
        // A surface model can include the dome. Read the same ring for every wing, drum and
        // lantern, even when the source saw only a smaller cupola on the next tile.
        if (!monument || anchor == Integer.MIN_VALUE || terrain.land(x, z) != anchor) return anchor;
        int[] rim = new int[16];
        for (int i = 0; i < rim.length; i++) {
            double angle = i * Math.PI / 8;
            int px = x + (int)Math.round(96 * Math.cos(angle));
            int pz = z + (int)Math.round(96 * Math.sin(angle));
            int land = terrain.land(px, pz);
            if (land == Integer.MIN_VALUE || terrain.water(px, pz) > land) return anchor;
            rim[i] = land;
        }
        Arrays.sort(rim);
        int median = rim[8], high = rim[12];
        // Leave flat sites, hilltops and steep slopes alone. Limit both the drop beneath
        // the crossing and how far the floor can cut into the uphill side.
        if (anchor - median <= 2 || anchor - median > 20 || high - rim[4] > 18) return anchor;
        return Math.min(anchor, Math.max(anchor - 12, Math.max(median, high - 8)));
    }

    boolean ruins() { return use == Use.RUINS; }

    int nominalHeight(double scale) {
        int span = (int)Math.round(halfWidth * 2 * scale);
        return switch (use) {
            case RUINS -> 3;
            case SHED -> Math.clamp(6 + span / 12, 7, 14);
            case CIVIC -> Math.clamp(8 + span / 5, 10, 20);
            default -> Math.clamp(6 + span / 2, 9, 24);
        };
    }

    Slice sample(CityBuilding b, double x, double z, double u, double v, double along, double end,
                 double inset, boolean door) {
        double longitudinal = swap ? v : u, transverse = swap ? u : v;
        double span = Math.abs(transverse);
        int roof = b.top, eave = b.top, detail = 0;
        switch (use) {
            case RUINS -> {
                // Leave the ground exposed between surviving stretches of the original perimeter.
                if (inset >= 1.35) return null;
                long run = CityBuilding.mix(b.id ^ ((long)Math.floor(x / 3) << 32) ^ (long)Math.floor(z / 3));
                if ((run & 7) == 0) return null;
                roof = eave = b.ground + 1 + Math.floorMod(run >>> 3, 3);
                door = false;
            }
            case DOME, DRUM, LANTERN -> {
                double dx = x - (b.minX + b.maxX) * .5, dz = z - (b.minZ + b.maxZ) * .5;
                double radius = Math.hypot(dx, dz);
                double angle = Math.atan2(dz, dx);
                // Sixteen radial stone ribs continue the drum piers up the lead roof.
                double arc = radius * Math.abs(Math.IEEEremainder(angle, Math.PI / 8));
                if (arc < .85) detail = 1;
                along = (angle / (2 * Math.PI) + 1) * 16 * bay;
                if (use == Use.DOME) {
                    // The inset uses the actual polygon edge, including projection distortion.
                    double run = radius + inset;
                    roof = dome(b, radius, run);
                    if (detail == 1) roof = Math.min(b.top, roof + 1);
                    eave = Math.max(b.bottom, dome(b, radius + 1.6, run) - 1);
                } else if (use == Use.LANTERN) {
                    int rise = Math.max(2, b.height / 3);
                    eave = b.top - rise;
                    roof = radius <= 1 ? b.top : eave + (int)(rise * .75 * inset / (radius + inset));
                }
            }
            case NAVE -> {
                // Raised crossing and transepts over the aisles. Keep the whole drum supported.
                double r = design.radius();
                double cross = Math.min(Math.abs(longitudinal - crossing), Math.abs(transverse - offset));
                double radial = Math.hypot(longitudinal - crossing, transverse - offset);
                int drop = Math.max(3, b.height / 4);
                eave = b.top - drop;
                if (radial > r + 1) {
                    if (cross < r * .62) {
                        roof -= (int)Math.round(cross / (r * .62));
                        if (cross > r * .62 - 1.2) detail = 1;
                    } else {
                        // Mapped cupolas can sit over the side aisles. Step the cornice at
                        // the perimeter, keeping a continuous seat one block below their base.
                        roof -= inset < 1 ? 3 : inset < 2 ? 2 : 1;
                    }
                }
            }
            case WORSHIP -> {
                if (b.bottom > b.ground) {
                    // A low ridge over a long span, or a shallow rounded cap over a chapel.
                    int rise = Math.max(1, b.height * 2 / 3);
                    eave = b.top - rise;
                    if (elongated) {
                        roof -= (int)Math.round(rise * Math.min(1, span / halfWidth));
                    } else {
                        double radius = Math.hypot(x - (b.minX + b.maxX) * .5, z - (b.minZ + b.maxZ) * .5);
                        double t = radius / (radius + inset);
                        roof = eave + (int)Math.round(rise * Math.sqrt(1 - t * t));
                    }
                    break;
                }
                int rise = Math.min(b.height / 3, Math.max(2, (int)Math.round(halfWidth * .65)));
                eave = b.top - rise;
                roof -= (int)Math.round(rise * Math.min(1, span / halfWidth));
            }
            case SHED -> {
                // A wide shed is a series of low pitched spans with ridged metal seams.
                int spans = Math.max(1, (int)Math.round(halfWidth / 10));
                double phase = (transverse / halfWidth + 1) * .5 * spans;
                double slope = Math.abs(phase - Math.floor(phase) - .5) * 2;
                int rise = Math.min(3, b.height / 4);
                eave = b.top - rise;
                roof -= (int)Math.round(rise * slope);
                if (Math.floorMod((int)Math.floor(longitudinal), 8) == 0) detail = 1;
            }
            case CIVIC -> {
                eave = b.top - 2;
                if (inset >= 1.1 && inset < 4) roof = eave;
                else if (inset >= 4) roof = b.top - 1;
            }
        }
        return new Slice(b, roof, eave, (int)Math.floor(along), (int)Math.floor(u), (int)Math.floor(v),
                inset < 1.05, door, end < 1, false, false, inset, end, detail);
    }

    private int dome(CityBuilding b, double radius, double run) {
        // Flat seating at the crown for the mapped lantern. A steep skirt rounds into the cap.
        double t = Math.clamp((radius / run - .28) / .72, 0, 1);
        return b.top - (int)Math.round(Math.min(shellRise, b.height) * (1 - Math.sqrt(1 - t * t)));
    }

    Block block(Slice s, int y, int voxel) {
        CityBuilding b = s.building();
        if (ruins()) return STONE_BRICKS;
        int h = y - b.bottom;
        if (use == Use.WORSHIP && b.bottom > b.ground)
            return y >= s.roof() ? POLISHED_ANDESITE : y == s.eave() ? CUT_SANDSTONE : stone;
        if (monument && h < 0) return h == -1 || h % 4 == 0 ? CUT_SANDSTONE : SANDSTONE;
        if (h <= 0) return h == 0 ? SMOOTH_STONE : STONE_BRICKS;
        boolean near = voxel == 1;
        if (use == Use.DOME && y >= b.top - shellRise) {
            if (near && y < s.eave() && !s.edge()) return AIR;
            return s.kit() == 1 ? POLISHED_DIORITE : POLISHED_ANDESITE;
        }
        if (use == Use.LANTERN && y >= s.eave()) return y == b.top ? GOLD_BLOCK : POLISHED_ANDESITE;
        if (y >= s.roof()) {
            return switch (use) {
                case SHED -> s.kit() == 1 ? POLISHED_ANDESITE : LIGHT_GRAY_CONCRETE;
                case CIVIC -> s.edge() ? SMOOTH_QUARTZ : SMOOTH_STONE;
                case WORSHIP -> DEEPSLATE_TILES;
                case NAVE -> STONE_BRICKS;
                default -> CUT_SANDSTONE;
            };
        }
        if (use == Use.NAVE && y >= s.eave()) {
            if (s.kit() == 1 && y < s.roof() - 2 && y > s.eave() + 1)
                return Math.floorMod(s.u() + s.v(), 6) < 3 ? glass(near) : stone;
            return y >= s.roof() - 1 ? STONE_BRICKS : stone;
        }
        int col = Math.floorMod(s.along(), bay);
        if (use == Use.SHED) {
            if (near && !s.edge()) return AIR;
            if (h < 2) return STONE_BRICKS;
            if (col == 0 || s.corner()) return POLISHED_ANDESITE;
            if (col >= 4 && col <= 8 && h <= Math.min(5, b.height / 2)) return GRAY_CONCRETE;
            if (y == s.eave() - 2 && h > 4) return glass(near);
            return LIGHT_GRAY_CONCRETE;
        }
        boolean round = use == Use.DRUM || use == Use.LANTERN || use == Use.DOME;
        int cornice = (use == Use.DOME ? b.top - shellRise : Math.min(s.eave(), s.roof())) - 1;
        if (near && s.inset() > 2.15) return AIR;
        if (monument) return arcade(s, h, col, cornice - b.bottom, near, round);
        if (y == cornice || h == 1 && !s.entry()) return CUT_SANDSTONE;
        if (s.entry() && !round && h <= Math.min(6, b.height / 3)) return near ? AIR : DARK_OAK_PLANKS;
        boolean pier = round ? s.kit() == 1 : col == 0 || col == bay - 1 || s.corner();
        if (pier) return s.edge() ? CUT_SANDSTONE : stone;
        if (near && s.edge()) return AIR;
        int sill = Math.max(2, (cornice - b.bottom) / 4);
        int arch = use == Use.CIVIC ? 0 : Math.abs(col * 2 + 1 - bay) / 2;
        if (h > sill && y <= cornice - 2 - arch)
            return glass(near);
        return stone;
    }

    private Block arcade(Slice s, int h, int col, int cornice, boolean near, boolean round) {
        CityBuilding b = s.building();
        if (s.entry() && !round && b.bottom == b.ground) {
            int lintel = Math.min(7, cornice / 3 + 1);
            if (h < lintel) return near && Math.abs((long)threshold - b.ground) <= 1 ? AIR : DARK_OAK_PLANKS;
            if (h == lintel) return CUT_SANDSTONE;
        }
        // A tall nave has a second tier of lights above a continuous stone string course.
        int course = cornice >= 20 ? cornice * 3 / 5 : 0;
        if (h == 1 || h == cornice || h == course) return CUT_SANDSTONE;
        int side = Math.abs(col * 2 + 1 - bay) / 2;
        if (side >= 3 || (round ? s.kit() == 1 : s.corner()))
            return h == 2 || h == cornice - 1 ? CUT_SANDSTONE : SMOOTH_QUARTZ;
        int base = h > course ? course : 0;
        int head = base == 0 && course > 0 ? course : cornice;
        int sill = base + Math.max(2, (head - base) / 4);
        // Recess only the opening. The stepped arch and its surround stay at the wall face.
        int arch = head - 2 - side;
        if (side <= 1 && h > sill && h <= arch)
            return near && s.edge() && halfWidth >= 2.5 ? AIR : glass(near);
        if (h == sill || h == arch + 1 || side == 2 && h > sill && h <= arch) return CUT_SANDSTONE;
        return stone;
    }

    private static Block glass(boolean near) {
        return near ? GRAY_STAINED_GLASS : GRAY_CONCRETE;
    }
}
