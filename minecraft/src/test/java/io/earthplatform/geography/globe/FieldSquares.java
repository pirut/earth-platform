package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Square fields in one real tile, served to a real {@link FieldShapes}, for tests outside this package. */
public final class FieldSquares implements AutoCloseable {
    private static final double WORLD = 8192 * 4096.0;
    private final FieldFixture.Server server;
    public final FieldShapes shapes;
    private final int tileX, tileY;

    private FieldSquares(FieldFixture.Server server, Path cache, int tileX, int tileY) {
        this.server = server;
        this.shapes = new FieldShapes(server.uri, cache, true, Duration.ofSeconds(5), FieldShapes.ZOOM);
        this.tileX = tileX;
        this.tileY = tileY;
    }

    /** @param boxes each field's name and its square in tile units, in the tile that holds the place */
    public static FieldSquares open(Path cache, double latitude, double longitude, Map<String, int[]> boxes) throws IOException {
        int tileX = (int) ((longitude + 180) / 360 * 8192), tileY = (int) (Mercator.row(Math.toRadians(latitude), WORLD) / 4096);
        Map<String, List<int[]>> fields = new LinkedHashMap<>();
        boxes.forEach((name, b) -> fields.put(name, List.of(FieldFixture.box(b[0], b[1], b[2], b[3]))));
        byte[] file = FieldFixture.archive(Map.of(new int[] {tileX, tileY}, FieldFixture.gzip(FieldFixture.tile(fields))), true);
        return new FieldSquares(new FieldFixture.Server(file), cache, tileX, tileY);
    }

    public double latitude(double local) { return Mercator.latitude(tileY * 4096.0 + local, WORLD); }

    public double longitude(double local) { return (tileX * 4096.0 + local) / WORLD * 360 - 180; }

    @Override public void close() {
        shapes.close();
        server.close();
    }
}
