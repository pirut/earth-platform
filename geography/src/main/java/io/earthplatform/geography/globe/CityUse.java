package io.earthplatform.geography.globe;

/**
 * What a mapped building is used for. The order is the tie-break when a building has equal evidence for two uses:
 * uses that name the whole building come before the shops and offices that can share it, and homes come last.
 */
public enum CityUse {
    HEALTH, EDUCATION, WORSHIP, CIVIC, CULTURE, LODGING, INDUSTRIAL, RETAIL, FOOD, OFFICE, HOME,
    /** What is left of a building at most {@link #TALLEST_RUIN} high. Only for sources that are asked for ruins, see {@link CitySource}. */
    RUINS,
    /** Nothing on the map says, and neither does the building's shape. Always the answer in styles before streets-v4. */
    UNKNOWN;

    /** The highest mapped building, in metres, that can be a ruin. What is higher than that still stands. */
    public static final int TALLEST_RUIN = 20;

    /**
     * The use an OpenMapTiles {@code poi} feature gives the building it stands in, or UNKNOWN when it says nothing. The
     * subclass is the mapped tag itself, so it wins where the broader class would mislead: a post box is not a post office.
     */
    static CityUse ofPoi(String kind, String subclass) {
        if (kind.equals("office")) return OFFICE; // a university's office is not a university
        return switch (subclass) {
            case "post_box", "parcel_locker", "artwork", "ruins" -> UNKNOWN;
            case "books" -> RETAIL;
            default -> {
                CityUse exact = poi(subclass);
                yield exact != UNKNOWN ? exact : kind.equals("stadium") && !subclass.isEmpty() ? UNKNOWN : poi(kind);
            }
        };
    }

    /**
     * Whether such a point names the whole building, not one of the tenants it may share it with. A place of worship is
     * known by its class: its subclass is the religion.
     */
    static boolean whole(String kind, String subclass) {
        return kind.equals("place_of_worship") || !kind.equals("office") && switch (subclass.isEmpty() ? kind : subclass) {
            case "hospital", "school", "kindergarten", "college", "university", "place_of_worship", "town_hall", "townhall",
                    "hotel", "hostel", "motel", "museum", "theatre", "cinema", "stadium", "castle" -> true;
            default -> false;
        };
    }

    /** Whether a point with no use of its own still says that a building stands there, whatever ruins are beside it. */
    static boolean stands(String kind, String subclass) {
        return switch (subclass.isEmpty() ? kind : subclass) {
            case "station", "bus_station", "ferry_terminal", "palace", "fort", "monument" -> true;
            default -> false;
        };
    }

    private static CityUse poi(String name) {
        return switch (name) {
            case "hospital", "clinic", "doctors", "dentist", "nursing_home", "veterinary" -> HEALTH;
            case "school", "kindergarten", "college", "university" -> EDUCATION;
            case "place_of_worship", "monastery" -> WORSHIP;
            case "town_hall", "townhall", "public_building", "courthouse", "community_centre", "police", "fire_station",
                    "prison", "post", "post_office", "library" -> CIVIC;
            case "museum", "theatre", "cinema", "arts_centre", "art_gallery", "gallery", "stadium", "castle" -> CULTURE;
            case "lodging", "hotel", "hostel", "motel", "guest_house", "bed_and_breakfast" -> LODGING;
            case "shop", "grocery", "supermarket", "convenience", "clothing_store", "alcohol_shop", "laundry", "pharmacy",
                    "bank", "hairdresser", "car", "music", "department_store", "mall", "marketplace" -> RETAIL;
            case "restaurant", "fast_food", "food_court", "cafe", "bar", "pub", "beer", "ice_cream", "bakery", "nightclub" -> FOOD;
            case "office" -> OFFICE;
            default -> UNKNOWN;
        };
    }

    /** The use an OpenMapTiles {@code landuse} class suggests for buildings on it, or UNKNOWN. */
    static CityUse ofLanduse(String kind) {
        return switch (kind) {
            case "hospital" -> HEALTH;
            case "school", "kindergarten", "college", "university" -> EDUCATION;
            case "library" -> CIVIC;
            case "stadium", "theme_park", "zoo" -> CULTURE;
            case "industrial", "garages", "railway", "quarry" -> INDUSTRIAL;
            case "retail" -> RETAIL;
            case "commercial" -> OFFICE;
            case "residential", "suburb", "quarter", "neighbourhood" -> HOME;
            default -> UNKNOWN;
        };
    }

    /** With no map evidence, a small low building is most likely a home. Nothing is claimed about the rest. */
    static CityUse fallback(long squareMetres, int height, int base) {
        return base == 0 && height <= 12 && squareMetres <= 420 ? HOME : UNKNOWN;
    }
}
