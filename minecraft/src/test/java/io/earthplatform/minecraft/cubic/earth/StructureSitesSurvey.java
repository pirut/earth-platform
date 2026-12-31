package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/** How near a structure comes to what is mapped, for {@code StructureSitesBench}. */
public final class StructureSitesSurvey {
    private StructureSitesSurvey() {}

    /** Metres to the nearest landmark up to 3 km, from the nearest street's edge, and to the nearest twelve buildings within 400 m. */
    public static String of(CityEarthGenerator city, StructureStart start) throws Exception {
        CitySource map = (CitySource) field(city, "source");
        Landmarks landmarks = (Landmarks) field(city, "landmarks");
        List<Rectangle2D> pieces = new ArrayList<>();
        for (var piece : start.getPieces()) pieces.add(StructureSites.floor(piece.getBoundingBox()));
        BoundingBox all = start.getBoundingBox();
        double block = city.grid().groundMetresPerBlock(all.getCenter().getX(), all.getCenter().getZ()), reach = 400/block;
        double landmark = 3000;
        for (double d = 0; d < 3000; d += 25) {
            double by = d/block;
            if (pieces.stream().anyMatch(p -> landmarks.near(p.getMinX()-by, p.getMinY()-by, p.getMaxX()+by, p.getMaxY()+by))) { landmark = d; break; }
        }
        CitySource.Features near = map.on(all.minX()-reach, all.minZ()-reach, all.maxX()+reach, all.maxZ()+reach, true);
        double street = 400;
        String kind = "none";
        for (CitySource.Road road : near.roads()) for (Rectangle2D p : pieces) {
            double d = (StructureSites.distance(p, road.x(), road.z(), road.endX(), road.endZ()) - StructureSites.halfWidth(road, block))*block;
            if (d < street) { street = d; kind = road.kind(); }
        }
        StringBuilder houses = new StringBuilder();
        double[] far = near.buildings().stream().mapToDouble(b -> pieces.stream().mapToDouble(p -> StructureSites.distance(p, b.rings().getFirst())).min().orElseThrow()*block)
                .filter(d -> d <= 400).sorted().toArray();
        for (int i = 0; i < Math.min(12, far.length); i++) houses.append(',').append(Math.round(far[i]));
        long close = java.util.Arrays.stream(far).filter(d -> d <= 150).count();
        return String.format(Locale.ROOT, "%d,%.0f,%.1f,%s,%d,%d%s", start.getPieces().size(), landmark, street, kind, close, far.length, houses);
    }

    private static Object field(CityEarthGenerator city, String name) throws Exception {
        var field = CityEarthGenerator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(city);
    }
}
