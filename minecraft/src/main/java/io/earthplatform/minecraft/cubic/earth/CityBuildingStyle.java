package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.BuildingDetails;
import io.earthplatform.geography.globe.CitySource.Building;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/** Optional evidence for a single OpenFreeMap footprint. Resolved before any columns are sampled. */
record CityBuildingStyle(Use use, int height, int floors, String color, Block wall,
                         Roof shape, int rise, Block roof) {
    enum Use { UNKNOWN, HOME, ATTACHED, RESIDENTIAL, APARTMENTS, GARAGE, SHED, SHOP, COMMERCIAL }
    enum Roof { UNKNOWN, FLAT, GABLE, HIP, SKILLION }
    static final CityBuildingStyle NONE = new CityBuildingStyle(Use.UNKNOWN, 0, 0, "", null, Roof.UNKNOWN, 0, null);

    static CityBuildingStyle resolve(Building b) {
        BuildingDetails d = b.details();
        if (d == null || b.parent() != null || b.architecture() != null || b.shape().pyramid()) return NONE;
        Use use = switch (d.kind()) {
            case "house", "dwelling_house", "detached", "bungalow", "cabin", "allotment_house" -> Use.HOME;
            case "semi", "semidetached_house", "terrace", "townhouse", "row_house" -> Use.ATTACHED;
            case "apartments", "dormitory" -> Use.APARTMENTS;
            case "residential" -> Use.RESIDENTIAL;
            case "garage", "garages", "carport" -> Use.GARAGE;
            case "shed", "hut", "outbuilding", "barn", "farm_auxiliary" -> Use.SHED;
            case "retail", "supermarket", "shop", "kiosk" -> Use.SHOP;
            case "commercial", "office", "hotel" -> Use.COMMERCIAL;
            default -> switch (d.subtype()) {
                case "residential" -> Use.RESIDENTIAL;
                case "outbuilding" -> Use.SHED;
                case "commercial" -> Use.COMMERCIAL;
                default -> Use.UNKNOWN;
            };
        };
        Roof shape = switch (d.roofShape()) {
            case "flat" -> Roof.FLAT;
            case "gabled" -> Roof.GABLE;
            case "hipped", "half_hipped" -> Roof.HIP;
            case "skillion" -> Roof.SKILLION;
            default -> Roof.UNKNOWN;
        };
        // A building's total height and floor count say nothing about an individual part.
        boolean whole = b.base() == 0 && d.parentId().isEmpty() && !d.hasParts();
        // Reject obvious unit errors before using a nominal footprint as a high-rise.
        int limit = switch (use) {
            case GARAGE, SHED -> 12;
            case HOME, ATTACHED -> 24;
            default -> 900; // same ceiling as OpenFreeMap
        };
        int floors = whole && d.floors() > 0 && d.floors() <= Math.min(200, (limit-1)/3) ? d.floors() : 0;
        int height = whole && d.height() >= 3 && d.height() <= limit ? d.height() : 0;
        int rise = d.roofHeight() > 0 && d.roofHeight() <= 12 && shape != Roof.FLAT ? d.roofHeight() : 0;
        if (height == 0 && floors > 0) {
            boolean pitched = shape != Roof.FLAT && (shape != Roof.UNKNOWN || use == Use.HOME);
            height = Math.min(limit, 3 * floors + (rise > 0 ? rise : pitched ? 2 : 1));
        }
        String color = d.facadeColor().trim();
        Block wall = finish(color, d.facadeMaterial());
        Block roof = finish(d.roofColor().trim(), d.roofMaterial());
        if (use == Use.UNKNOWN && height == 0 && wall == null && roof == null && shape == Roof.UNKNOWN && rise == 0)
            return NONE;
        return new CityBuildingStyle(use, height, floors, CityBuilding.rgb(color) >= 0 ? color : "", wall,
                shape, rise, roof);
    }

    private static Block finish(String color, String material) {
        int rgb = CityBuilding.rgb(color);
        if (rgb >= 0) return color.equalsIgnoreCase("red") || color.equalsIgnoreCase("brick")
                ? BRICKS : CityBuilding.nearest(rgb);
        return switch (material) {
            case "brick", "roof_tiles" -> BRICKS;
            case "slate", "tar_paper" -> DEEPSLATE_TILES;
            case "metal" -> IRON_BLOCK;
            case "copper" -> WAXED_CUT_COPPER;
            case "wood", "timber_framing" -> SPRUCE_PLANKS;
            case "concrete", "cement_block" -> LIGHT_GRAY_CONCRETE;
            case "stone", "masonry" -> STONE_BRICKS;
            case "glass" -> LIGHT_BLUE_STAINED_GLASS;
            case "plaster", "stucco" -> CALCITE;
            case "clay" -> TERRACOTTA;
            case "thatch" -> HAY_BLOCK;
            case "gravel", "eternit" -> ANDESITE;
            default -> null;
        };
    }
}
