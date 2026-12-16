package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import java.util.Arrays;
import java.util.Objects;

/**
 * The map ID orders buildings and seeds their appearance. Equal bounds can give different
 * outlines the same ID. V5 also checks the immutable input, including the vertex order used
 * to index shared tower walls. Keep references to the existing rings, never copies.
 */
record CityBuildingKey(long id, Building feature) {
    static CityBuildingKey of(Building feature, boolean v5) {
        return new CityBuildingKey(feature.id(), v5 ? feature : null);
    }

    @Override public int hashCode() { return Long.hashCode(id); }

    @Override public boolean equals(Object other) {
        return other instanceof CityBuildingKey key && id == key.id && same(feature, key.feature);
    }

    private static boolean same(Building a, Building b) {
        if (a == b) return true;
        if (a == null || b == null || a.id() != b.id() || a.height() != b.height() || a.base() != b.base()
                || !Objects.equals(a.colour(), b.colour()) || !Objects.equals(a.shape(), b.shape())
                || a.rings().size() != b.rings().size()) return false;
        for (int i = 0; i < a.rings().size(); i++)
            if (!Arrays.equals(a.rings().get(i), b.rings().get(i))) return false;
        return same(a.parent(), b.parent());
    }
}
