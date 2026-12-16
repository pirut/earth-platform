package io.earthplatform.geography.globe;

import java.io.IOException;
import java.nio.file.Path;

/** The EMPTY counterpart of CityFixture.write, for offline V5 generation tests. */
public final class OvertureFixture {
    private OvertureFixture() {}

    public static void empty(Path world, int x, int y, byte[] ofmBytes) throws IOException {
        var saves = new OvertureSnapshots(world, true,
                (tx, ty) -> new OvertureArchive.Tile("2026-01-01.0", OvertureArchive.Outcome.EMPTY, new byte[0]),
                (tile, ty, data) -> { throw new AssertionError(); });
        try {
            saves.resolve(x, y, "20260101_000000_pt", ofmBytes, CityTile.read(ofmBytes, true),
                    () -> { throw new AssertionError(); });
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }
}
