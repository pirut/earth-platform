package io.earthplatform.geography.globe;

/**
 * What exactly a building is, for what goes on inside: {@link CityUse} says that it is a shop, this what it sells. Only the kinds
 * that are common on the map and have rooms of their own. The order is the tie-break when a building has as many points of two kinds.
 */
public enum CityKind {
    RESTAURANT, FAST_FOOD, CAFE, BAR, BAKERY,
    CLOTHES, GROCER, SALON, BANK, CHEMIST, BOOKS, HARDWARE,
    SURGERY, LIBRARY, MUSEUM, STAGE,
    /** Places of worship by their religion, which is what the map has for a subclass. Those it gives none are {@link #OTHER}. */
    CHURCH, MOSQUE, SYNAGOGUE, TEMPLE,
    /** The map says what it is, and it is none of these. */
    OTHER,
    /** The map names nothing in it: its use, if it has one, is that of the land. Always the answer in styles before streets-v4. */
    NONE;

    /** The kind of an OpenMapTiles {@code poi} feature. The subclass is the mapped tag itself and goes before the broader class. */
    static CityKind ofPoi(String kind, String subclass) {
        if (kind.equals("office")) return OTHER;
        return switch (subclass.isEmpty() ? kind : subclass) {
            case "restaurant", "food_court" -> RESTAURANT;
            case "fast_food" -> FAST_FOOD;
            case "cafe", "ice_cream" -> CAFE;
            case "bar", "pub", "beer", "nightclub", "biergarten" -> BAR;
            case "bakery", "confectionery", "pastry", "chocolate" -> BAKERY;
            case "clothes", "clothing_store", "shoes", "bag", "boutique", "fashion", "accessories", "department_store" -> CLOTHES;
            case "supermarket", "grocery", "convenience", "deli", "greengrocer", "marketplace", "alcohol_shop", "alcohol", "wine", "beverages", "general" -> GROCER;
            case "hairdresser", "beauty", "massage", "cosmetics", "tattoo" -> SALON;
            case "bank" -> BANK;
            case "pharmacy", "chemist", "optician" -> CHEMIST;
            case "books", "newsagent", "stationery" -> BOOKS;
            case "hardware", "doityourself", "paint", "tiles" -> HARDWARE;
            case "clinic", "doctors", "dentist", "veterinary" -> SURGERY;
            case "library" -> LIBRARY;
            case "museum", "gallery", "art_gallery", "art", "arts_centre" -> MUSEUM;
            case "theatre", "cinema" -> STAGE;
            case "christian" -> CHURCH;
            case "muslim" -> MOSQUE;
            case "jewish" -> SYNAGOGUE;
            case "hindu", "buddhist", "shinto", "taoist", "jain", "sikh" -> TEMPLE;
            default -> OTHER;
        };
    }
}
