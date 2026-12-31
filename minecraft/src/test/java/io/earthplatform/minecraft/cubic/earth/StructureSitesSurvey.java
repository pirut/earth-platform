package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** How near a structure comes to what is mapped, for {@code StructureSitesBench}. */
public final class StructureSitesSurvey {
    private StructureSitesSurvey() {}

    /**
     * How many pieces show; metres to the nearest landmark, up to 3 km; from the edge of the nearest street and of the nearest
     * that is no path or track; how many buildings are within 150 and 400 m, and how far the nearest twenty are.
     */
    public static String of(CityEarthGenerator city, List<BoundingBox> ground) throws Exception {
        if (ground.isEmpty()) return "buried";
        CitySource map = (CitySource) field(city, "source");
        Landmarks landmarks = (Landmarks) field(city, "landmarks");
        List<Rectangle2D> pieces = ground.stream().map(StructureSites::floor).toList();
        Rectangle2D all = (Rectangle2D) pieces.getFirst().clone();
        pieces.forEach(all::add);
        double block = city.grid().groundMetresPerBlock(all.getCenterX(), all.getCenterY()), reach = 400/block;
        double landmark = 3000;
        for (double d = 0; d < 3000; d += 25) {
            double by = d/block;
            if (pieces.stream().anyMatch(p -> landmarks.near(p.getMinX()-by, p.getMinY()-by, p.getMaxX()+by, p.getMaxY()+by))) { landmark = d; break; }
        }
        CitySource.Features near = map.on(all.getMinX()-reach, all.getMinY()-reach, all.getMaxX()+reach, all.getMaxY()+reach, true);
        double street = 400, paved = 400;
        for (CitySource.Road road : near.roads()) for (Rectangle2D p : pieces) {
            double d = (StructureSites.distance(p, road.x(), road.z(), road.endX(), road.endZ()) - StructureSites.halfWidth(road, block))*block;
            street = Math.min(street, d);
            if (!road.kind().equals("path") && !road.kind().equals("track")) paved = Math.min(paved, d);
        }
        double[] far = near.buildings().stream().mapToDouble(b -> pieces.stream().mapToDouble(p -> StructureSites.distance(p, b.rings().getFirst())).min().orElseThrow()*block)
                .filter(d -> d <= 400).sorted().toArray();
        StringBuilder houses = new StringBuilder();
        for (int i = 0; i < Math.min(20, far.length); i++) houses.append(',').append(Math.round(far[i]));
        long close = java.util.Arrays.stream(far).filter(d -> d <= 150).count();
        return String.format(Locale.ROOT, "%d,%.0f,%.1f,%.1f,%d,%d%s", pieces.size(), landmark, street, paved, close, far.length, houses);
    }

    private static Object field(CityEarthGenerator city, String name) throws Exception {
        var field = CityEarthGenerator.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(city);
    }
}
