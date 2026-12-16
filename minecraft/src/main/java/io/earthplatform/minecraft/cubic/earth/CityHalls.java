package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Architecture;
import io.earthplatform.geography.globe.CitySource.Use;
import io.earthplatform.minecraft.cubic.earth.CityBuilding.Slice;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** V4 halls have one open volume. Roofs and bays use the same footprint coordinates at every LOD. */
final class CityHalls {
    private final Architecture design;
    private final Use use;
    private final double halfWidth, crossing, offset;
    private final boolean swap, elongated;
    private final Block stone;
    private final int bay, shellRise;

    CityHalls(Architecture design, double depth, double reach, double axisX, double axisZ,
              double mid, double across, String colour, double scale) {
        this.design = design;
        use = design.use();
        swap = depth > reach;
        elongated = Math.max(depth, reach) >= 1.5 * Math.min(depth, reach);
        halfWidth = Math.min(depth, reach);
        double a = axisX * design.x() + axisZ * design.z() - mid;
        double b = axisX * design.z() - axisZ * design.x() - across;
        crossing = swap ? b : a;
        offset = swap ? a : b;
        int rgb = CityBuilding.rgb(colour);
        stone = rgb >= 0 ? CityBuilding.nearest(rgb) : use == Use.CIVIC ? CALCITE : SMOOTH_SANDSTONE;
        // Seat the shell above the drum. Its rise is about one physical radius.
        shellRise = Math.max(2, (int)Math.round(design.radius() * scale));
        bay = use == Use.NAVE ? 10 : use == Use.SHED ? 12 : 6;
    }

    int nominalHeight(double scale) {
        int span = (int)Math.round(halfWidth * 2 * scale);
        return switch (use) {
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
        int h = y - b.bottom;
        if (use == Use.WORSHIP && b.bottom > b.ground)
            return y >= s.roof() ? POLISHED_ANDESITE : y == s.eave() ? CUT_SANDSTONE : stone;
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
        boolean pier = round ? s.kit() == 1 : col == 0 || col == bay - 1 || s.corner();
        int cornice = (use == Use.DOME ? b.top - shellRise : Math.min(s.eave(), s.roof())) - 1;
        if (near && s.inset() > 2.15) return AIR;
        if (y == cornice || h == 1 && !s.entry()) return CUT_SANDSTONE;
        if (s.entry() && !round && h <= Math.min(6, b.height / 3)) return near ? AIR : DARK_OAK_PLANKS;
        if (pier) return s.edge() ? CUT_SANDSTONE : stone;
        if (near && s.edge()) return AIR;
        int sill = Math.max(2, (cornice - b.bottom) / 4);
        int arch = use == Use.CIVIC ? 0 : Math.abs(col * 2 + 1 - bay) / 2;
        if (h > sill && y <= cornice - 2 - arch)
            return glass(near);
        return stone;
    }

    private static Block glass(boolean near) {
        return near ? GRAY_STAINED_GLASS : GRAY_CONCRETE;
    }
}
