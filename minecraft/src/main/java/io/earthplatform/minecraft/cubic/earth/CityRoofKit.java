package io.earthplatform.minecraft.cubic.earth;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.Block;

import static net.minecraft.world.level.block.Blocks.*;

/**
 * What roofs are like in one part of the world, for streets-v4. The city tiles carry no shape, colour or material of a roof
 * (nothing of OpenStreetMap's {@code roof:*} tags), so this goes by country, and by latitude and realm where there is none.
 *
 * @param pitch      blocks a pitched roof rises for each block inwards: 1 is steep, made of stairs, and a half is low, made of slabs
 * @param houses     how many of a hundred houses have a pitched roof
 * @param blocks     the same for larger and higher buildings that are not towers
 * @param tallest    the highest walls, in blocks, a house with a pitched roof has; higher ones stand in a row and are flat
 * @param hips       how many of a hundred pitched roofs slope on all four sides
 * @param chimneys   whether houses have a chimney
 * @param tiles      what pitched roofs of houses are covered with, the common ones more than once
 * @param blockTiles the same for the larger buildings
 * @param flats      what covers a flat roof
 */
record CityRoofKit(double pitch, int houses, int blocks, int tallest, int hips, boolean chimneys, Tile[] tiles, Tile[] blockTiles, Block[] flats) {
    /** A covering for a slope. */
    record Tile(Block full, Block stairs, Block slab) {}

    // Cut copper has the look of rows of new orange-red clay tiles, and brick and granite that of older ones. Should a shader pack
    // give copper a shine, this one line exchanges it everywhere.
    static final Tile CLAY = new Tile(WAXED_CUT_COPPER, WAXED_CUT_COPPER_STAIRS, WAXED_CUT_COPPER_SLAB);
    static final Tile BRICK = new Tile(BRICKS, BRICK_STAIRS, BRICK_SLAB);
    static final Tile WORN = new Tile(GRANITE, GRANITE_STAIRS, GRANITE_SLAB);
    static final Tile BROWN = new Tile(MUD_BRICKS, MUD_BRICK_STAIRS, MUD_BRICK_SLAB);
    static final Tile RED = new Tile(MANGROVE_PLANKS, MANGROVE_STAIRS, MANGROVE_SLAB);
    static final Tile SLATE = new Tile(DEEPSLATE_TILES, DEEPSLATE_TILE_STAIRS, DEEPSLATE_TILE_SLAB);
    static final Tile SHINGLE = new Tile(DEEPSLATE_BRICKS, DEEPSLATE_BRICK_STAIRS, DEEPSLATE_BRICK_SLAB);
    static final Tile WOOD = new Tile(DARK_OAK_PLANKS, DARK_OAK_STAIRS, DARK_OAK_SLAB);
    static final Tile METAL = new Tile(POLISHED_ANDESITE, POLISHED_ANDESITE_STAIRS, POLISHED_ANDESITE_SLAB);
    static final Tile PALE = new Tile(POLISHED_DIORITE, POLISHED_DIORITE_STAIRS, POLISHED_DIORITE_SLAB);

    private static final Block[] TAR = {GRAY_CONCRETE, GRAY_CONCRETE, DEEPSLATE_BRICKS, SMOOTH_STONE};
    private static final Block[] GRAVEL = {SMOOTH_STONE, POLISHED_ANDESITE, GRAY_CONCRETE, ANDESITE};
    private static final Block[] LIGHT = {SMOOTH_STONE, LIGHT_GRAY_CONCRETE, SMOOTH_SANDSTONE, CALCITE};
    private static final Block[] CONCRETE = {SMOOTH_STONE, LIGHT_GRAY_CONCRETE, POLISHED_DIORITE, ANDESITE};
    private static final Block[] SAND = {SMOOTH_SANDSTONE, PACKED_MUD, WHITE_TERRACOTTA, SANDSTONE};

    static final CityRoofKit RED_TILE = new CityRoofKit(1, 95, 80, 14, 10, true, tiles(CLAY, BRICK, CLAY, BRICK, WORN, SLATE), tiles(BRICK, CLAY, BRICK, SLATE), GRAVEL);
    static final CityRoofKit SLATES = new CityRoofKit(1, 95, 60, 14, 15, true, tiles(SLATE, SHINGLE, SLATE, BRICK, BROWN), tiles(SLATE, SLATE, SHINGLE, BRICK), GRAVEL);
    static final CityRoofKit NORTHERN = new CityRoofKit(1, 90, 40, 12, 10, true, tiles(BRICK, SLATE, SHINGLE, RED, CLAY), tiles(BRICK, SLATE, SHINGLE), GRAVEL);
    static final CityRoofKit SOUTHERN = new CityRoofKit(.5, 90, 65, 14, 25, true, tiles(CLAY, CLAY, BRICK, WORN), tiles(CLAY, BRICK, WORN), LIGHT);
    static final CityRoofKit AMERICAN = new CityRoofKit(.5, 95, 0, 7, 30, true, tiles(SHINGLE, SLATE, SHINGLE, WOOD, BROWN), tiles(SHINGLE), TAR);
    static final CityRoofKit LATIN = new CityRoofKit(.5, 60, 10, 7, 20, false, tiles(CLAY, BRICK, CLAY, WORN), tiles(CLAY, BRICK), LIGHT);
    static final CityRoofKit HIGHLAND = new CityRoofKit(.5, 25, 0, 7, 10, false, tiles(CLAY, BRICK, METAL), tiles(BRICK), LIGHT);
    static final CityRoofKit ANDEAN = new CityRoofKit(.5, 75, 50, 10, 10, false, tiles(CLAY, BRICK, WORN, BRICK), tiles(BRICK, CLAY, WORN), LIGHT);
    static final CityRoofKit AFRICAN = new CityRoofKit(.5, 85, 5, 7, 30, false, tiles(METAL, RED, METAL, BRICK), tiles(METAL, BRICK), LIGHT);
    static final CityRoofKit DESERT = new CityRoofKit(.5, 4, 0, 7, 10, false, tiles(WORN), tiles(WORN), SAND);
    static final CityRoofKit INDIAN = new CityRoofKit(.5, 12, 0, 7, 10, false, tiles(BRICK, METAL), tiles(BRICK), LIGHT);
    static final CityRoofKit TROPICAL = new CityRoofKit(.5, 90, 10, 10, 40, false, tiles(BRICK, CLAY, RED, METAL), tiles(BRICK, CLAY), LIGHT);
    static final CityRoofKit CHINESE = new CityRoofKit(.5, 55, 5, 7, 5, false, tiles(SHINGLE, SLATE, SHINGLE, BRICK), tiles(SHINGLE), CONCRETE);
    static final CityRoofKit JAPANESE = new CityRoofKit(.5, 85, 0, 10, 45, false, tiles(SLATE, SHINGLE, SLATE, WOOD), tiles(SLATE), CONCRETE);
    static final CityRoofKit AUSTRALIAN = new CityRoofKit(.5, 95, 15, 10, 60, false, tiles(BRICK, SHINGLE, METAL, CLAY, WORN), tiles(METAL), LIGHT);

    private static final Map<String, CityRoofKit> COUNTRIES = new HashMap<>();
    static {
        in(RED_TILE, "Netherlands", "Belgium", "Luxembourg", "Germany", "Denmark", "Poland", "Czech Republic", "Slovakia", "Austria", "Switzerland",
                "Liechtenstein", "Hungary", "Romania", "Moldova", "Serbia", "Slovenia", "Sweden", "Åland", "Lithuania", "Belarus", "Ukraine");
        in(SLATES, "United Kingdom", "Ireland", "Isle of Man", "Jersey", "Guernsey", "Andorra");
        in(NORTHERN, "Norway", "Finland", "Iceland", "Faroe Islands", "Greenland", "Estonia", "Latvia", "Russia", "Kazakhstan", "Kyrgyzstan", "Mongolia",
                "Saint Pierre and Miquelon", "Falkland Islands", "Baikonur");
        in(SOUTHERN, "Spain", "Portugal", "Italy", "San Marino", "Vatican City", "Monaco", "Gibraltar", "Greece", "Albania", "North Macedonia", "Kosovo",
                "Montenegro", "Croatia", "Bosnia and Herzegovina", "Bulgaria", "Turkey", "Georgia", "Armenia", "Azerbaijan", "Lebanon");
        in(AMERICAN, "United States of America", "Canada", "Bermuda");
        in(LATIN, "Brazil", "Colombia", "Costa Rica", "Guatemala", "Honduras", "El Salvador", "Nicaragua", "Panama", "Venezuela", "Paraguay", "Uruguay",
                "Argentina", "Chile", "Cuba", "Jamaica", "Puerto Rico", "Trinidad and Tobago", "Belize");
        in(HIGHLAND, "Mexico", "Peru", "Bolivia", "Ecuador", "Dominican Republic", "Haiti", "Cyprus", "Turkish Republic of Northern Cyprus", "Israel", "Tajikistan",
                "Uzbekistan");
        in(DESERT, "Morocco", "Western Sahara", "Algeria", "Tunisia", "Libya", "Egypt", "Sudan", "Mauritania", "Mali", "Niger", "Chad", "Palestine", "Jordan", "Syria",
                "Iraq", "Iran", "Kuwait", "Saudi Arabia", "Yemen", "Oman", "United Arab Emirates", "Qatar", "Bahrain", "Afghanistan", "Turkmenistan", "Malta");
        in(INDIAN, "India", "Pakistan", "Bangladesh", "Nepal", "Maldives");
        in(CHINESE, "People's Republic of China", "Taiwan", "Hong Kong", "Macau", "South Korea", "North Korea");
        in(JAPANESE, "Japan");
        in(TROPICAL, "Indonesia", "Malaysia", "Thailand", "Laos", "Cambodia", "Myanmar", "Vietnam", "Philippines", "Brunei", "East Timor", "Singapore", "Sri Lanka", "Bhutan");
        in(AUSTRALIAN, "Australia", "New Zealand", "Norfolk Island", "New Caledonia", "South Africa");
    }

    private static Tile[] tiles(Tile... tiles) { return tiles; }

    private static void in(CityRoofKit kit, String... countries) {
        for (String country : countries) if (COUNTRIES.put(country, kit) != null) throw new IllegalStateException(country);
    }

    /** The countries named here, for a test that the border data knows them. */
    static java.util.Set<String> countries() { return COUNTRIES.keySet(); }

    /**
     * @param country as {@link CityRegions#at} names it, or empty
     * @param realm   gives one of {@link Ecoregions}, asked only where no country is known
     * @param dry     whether hardly any rain falls there, asked only where it matters
     */
    static CityRoofKit of(@Nullable String country, double latitude, IntSupplier realm, BooleanSupplier dry) {
        // Slate and flat brown tiles north of the Loire, round clay ones south of it.
        if ("France".equals(country)) return latitude > 46.3 ? SLATES : SOUTHERN;
        // Its islands in the Caribbean are in the border data under the same name.
        if ("Netherlands".equals(country) && latitude < 30) return LATIN;
        // Flat on the desert coast, clay tiles in the towns of the Andes.
        if (("Peru".equals(country) || "Bolivia".equals(country) || "Ecuador".equals(country)) && !dry.getAsBoolean()) return ANDEAN;
        CityRoofKit known = COUNTRIES.get(country);
        if (known != null) return known;
        double off = Math.abs(latitude);
        int land = realm.getAsInt();
        return land == Ecoregions.AFROTROPIC ? AFRICAN : land == Ecoregions.INDOMALAYAN ? TROPICAL : land == Ecoregions.NEOTROPIC ? LATIN
                : land == Ecoregions.NEARCTIC ? off < 30 ? HIGHLAND : AMERICAN : land == Ecoregions.AUSTRALASIA || land == Ecoregions.OCEANIA ? AUSTRALIAN
                : off > 58 ? NORTHERN : off > 45 ? RED_TILE : off > 35 ? SOUTHERN : off > 15 ? DESERT : TROPICAL;
    }

    /** One of these for a building, mostly the one that is usual round it, so that a row of houses varied but calm. */
    static <T> T pick(T[] from, long district, long own) {
        long roll = Math.floorMod(own, 100L) < 60 ? district : own >>> 8;
        return from[(int) Math.floorMod(roll, (long) from.length)];
    }
}
