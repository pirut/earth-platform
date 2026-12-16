package io.earthplatform.minecraft.cubic.earth;

/** Map colour checks shared by tower grouping and block placement, before registry bootstrap. */
final class CityFacadeColour {
    private CityFacadeColour() {}

    static boolean glassColour(String name) {
        String value = name.strip().toLowerCase(java.util.Locale.ROOT);
        int rgb = rgb(value);
        return value.equals("glass") || value.equals("silver") || rgb >= 0 && blue(rgb);
    }

    static boolean blue(int rgb) {
        int r = rgb >> 16, g = rgb >> 8 & 255, b = rgb & 255;
        return b > r + 24 && g > r;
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
}
