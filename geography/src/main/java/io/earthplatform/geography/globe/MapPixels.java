package io.earthplatform.geography.globe;

/** Shared Web Mercator pixel math for the satellite adapter and the CPU/GPU globe. */
public final class MapPixels {
    private MapPixels() {}

    public static double x(double longitude, int zoom) {
        double turns = longitude / 360 + .5;
        return (turns - Math.floor(turns)) * (1 << zoom);
    }

    public static double y(double latitude, int zoom) {
        double s = Math.sin(Math.toRadians(Math.clamp(latitude, -85, 85)));
        return (.5 - Math.log((1+s)/(1-s)) / (4*Math.PI)) * (1 << zoom);
    }

    /** Pixel centres in a zoomed child, expressed in the parent's 256-pixel grid. */
    public static double parentPixel(int child, int pixel, int shift) {
        int scale = 1 << shift;
        return ((child & (scale - 1)) * 256.0 + pixel + .5) / scale - .5;
    }

    /** Bilinear RGB; alpha is deliberately ignored (the globe uses it for elevation). */
    public static int sample(int[] pixels, double x, double y) {
        x = Math.clamp(x, 0, 255);
        y = Math.clamp(y, 0, 255);
        int ix = (int) x, iy = (int) y;
        int jx = Math.min(ix+1,255), jy = Math.min(iy+1,255);
        double fx = x-ix, fy = y-iy;
        int a = pixels[iy*256+ix], b = pixels[iy*256+jx], c = pixels[jy*256+ix], d = pixels[jy*256+jx];
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            double top = ((a >>> shift)&255)*(1-fx) + ((b >>> shift)&255)*fx;
            double bottom = ((c >>> shift)&255)*(1-fx) + ((d >>> shift)&255)*fx;
            out |= (int) Math.round(top*(1-fy) + bottom*fy) << shift;
        }
        return out;
    }

    /** Resample a parent without inventing new image detail. No caller-owned pixels are changed. */
    public static int[] enlarge(int[] parent, int x, int y, int shift) {
        int[] out = new int[65536];
        for (int row=0; row<256; row++) for (int col=0; col<256; col++)
            out[row*256+col] = sample(parent, parentPixel(x,col,shift), parentPixel(y,row,shift));
        return out;
    }

    /** Elevation stays at its source resolution while the map zooms further. */
    public static float[] enlarge(float[] parent, int x, int y, int shift) {
        if (shift == 0) return parent;
        float[] out = new float[65536];
        for (int row=0; row<256; row++) for (int col=0; col<256; col++) {
            int px = Math.clamp((int) Math.round(parentPixel(x,col,shift)),0,255);
            int py = Math.clamp((int) Math.round(parentPixel(y,row,shift)),0,255);
            out[row*256+col] = parent[py*256+px];
        }
        return out;
    }
}
