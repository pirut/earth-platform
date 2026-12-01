package io.earthplatform.minecraft.cubic;

/** Include a naturally generated underground cube in a stopped-world test snapshot. */
public final class SnapshotCube {
    private SnapshotCube() {}

    public static void retain(Cube cube) {
        cube.markUnsaved();
    }
}
