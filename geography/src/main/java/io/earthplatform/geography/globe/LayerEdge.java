package io.earthplatform.geography.globe;

/** How a layer eases into what lies under it from where its data ends, the same for every tile that sees the same end. */
final class LayerEdge {
    private LayerEdge() {}

    /**
     * A weight for each pixel of a grid: 0 at the ends, 1 from {@code over} metres off the nearest, smooth between.
     * Distances run along rows, columns and diagonals, in a pass down and a pass up.
     *
     * @param ends   the pixels where the data ends, row by row
     * @param across metres between pixels along each row
     * @param down   metres between rows
     */
    static float[] weights(boolean[] ends, double[] across, double down, double over) {
        int height = across.length, width = ends.length / height;
        double[] nearest = new double[ends.length];
        for (int at = 0; at < ends.length; at++) nearest[at] = ends[at] ? 0 : over;
        for (int j = 0; j < height; j++) {
            double diagonal = j == 0 ? 0 : Math.hypot(across[j - 1], down);
            for (int i = 0; i < width; i++) {
                int at = j * width + i;
                double d = nearest[at];
                if (i > 0) d = Math.min(d, nearest[at - 1] + across[j]);
                if (j > 0) {
                    d = Math.min(d, nearest[at - width] + down);
                    if (i > 0) d = Math.min(d, nearest[at - width - 1] + diagonal);
                    if (i < width - 1) d = Math.min(d, nearest[at - width + 1] + diagonal);
                }
                nearest[at] = d;
            }
        }
        for (int j = height - 1; j >= 0; j--) {
            double diagonal = Math.hypot(across[j], down);
            for (int i = width - 1; i >= 0; i--) {
                int at = j * width + i;
                double d = nearest[at];
                if (i < width - 1) d = Math.min(d, nearest[at + 1] + across[j]);
                if (j < height - 1) {
                    d = Math.min(d, nearest[at + width] + down);
                    if (i < width - 1) d = Math.min(d, nearest[at + width + 1] + diagonal);
                    if (i > 0) d = Math.min(d, nearest[at + width - 1] + diagonal);
                }
                nearest[at] = d;
            }
        }
        float[] weights = new float[ends.length];
        for (int at = 0; at < weights.length; at++) {
            double t = nearest[at] / over;
            weights[at] = (float) (t * t * (3 - 2 * t));
        }
        return weights;
    }
}
