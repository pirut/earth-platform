package io.earthplatform.minecraft.cubic.client;

/**
 * Far columns put in the world, let go and meshed, by frame, for the performance log: how many, and the most in one
 * frame. Also how often a column is meshed while the view loads: every column that comes has its neighbours meshed
 * again, and this says how much of the meshers' work that is. Counts only. Render thread only.
 */
final class FarWorkCounts {
    /** Since the last {@link #take}; {@code loadingMeshes} are all the meshes begun while loading, {@code loadingFirst} those of a column with none before. */
    record Counts(long frames, long installed, int mostInstalled, long freed, int mostFreed, long meshed, int mostMeshed,
                  long loadingMeshes, long loadingFirst) {
        /** How often a column was meshed while loading, on average. */
        double meshesPerColumn() { return loadingFirst == 0 ? 0 : loadingMeshes / (double) loadingFirst; }
    }

    private long frames, installed, freed, meshed, loadingMeshes, loadingFirst;
    private int mostInstalled, mostFreed, mostMeshed, frameInstalled, frameFreed, frameMeshed;

    void installed() { frameInstalled++; }

    void freed(int columns) { frameFreed += columns; }

    void meshed() { frameMeshed++; }

    /** A mesh was begun: the column's {@code nth}, from 1. */
    void meshing(int nth, boolean loading) {
        if (!loading) return;
        loadingMeshes++;
        if (nth == 1) loadingFirst++;
    }

    /** A frame began: what was counted since the last one is that frame's. */
    void frame() {
        frames++;
        installed += frameInstalled;
        freed += frameFreed;
        meshed += frameMeshed;
        mostInstalled = Math.max(mostInstalled, frameInstalled);
        mostFreed = Math.max(mostFreed, frameFreed);
        mostMeshed = Math.max(mostMeshed, frameMeshed);
        frameInstalled = frameFreed = frameMeshed = 0;
    }

    Counts take() {
        Counts counts = new Counts(frames, installed, mostInstalled, freed, mostFreed, meshed, mostMeshed, loadingMeshes, loadingFirst);
        frames = installed = freed = meshed = loadingMeshes = loadingFirst = 0;
        mostInstalled = mostFreed = mostMeshed = 0;
        return counts;
    }
}
