package io.earthplatform.minecraft.cubic.play.client;

/** A cache-only great-circle cross section. Unknown samples stay gaps, never sea level. */
record TerrainProfile(double kilometres, double[][] points, int[] elevation, int low, int high) {
    static final int UNKNOWN = Short.MIN_VALUE;
    static final int SAMPLES = 121;
    interface Source { Tile find(long key); }

    /**
     * Both globe renderers use only RGB and output opaque pixels. Store the height
     * residual in the spare byte. Each 8x8 area has a signed base and a positive
     * step, just 3 KiB of additional storage per 256x256 tile. Code 255 is a gap.
     */
    record Tile(int[] colour, short[] base, byte[] step) {
        static Tile encode(int[] colour, float[] metres) {
            short[] base = new short[1024];
            byte[] step = new byte[1024];
            for (int cell=0; cell<1024; cell++) {
                int first = (cell >> 5)*2048 + (cell & 31)*8;
                int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
                for (int y=first; y<first+2048; y+=256) for (int i=y; i<y+8; i++) {
                    float height = metres[i];
                    if (!(height > -12000 && height < 10000)) continue;
                    int value = Math.round(height);
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                }
                int scale = max < min ? 1 : Math.max(1, (max-min+253)/254);
                base[cell] = (short) (max < min ? 0 : min);
                step[cell] = (byte) scale;
                for (int y=first; y<first+2048; y+=256) for (int i=y; i<y+8; i++) {
                    float height = metres[i];
                    int code = height > -12000 && height < 10000
                            ? (Math.round(height)-min+scale/2)/scale : 255;
                    colour[i] = (colour[i] & 0xFFFFFF) | (code << 24);
                }
            }
            return new Tile(colour, base, step);
        }

        int height(int x, int y) {
            int code = colour[y*256+x] >>> 24;
            int cell = (y >> 3)*32 + (x >> 3);
            return code == 255 ? UNKNOWN : base[cell] + step[cell]*code;
        }
    }

    static TerrainProfile trace(double fromLat, double fromLon, double toLat, double toLon, Source source) {
        int[] heights = new int[SAMPLES];
        double[][] points = new double[SAMPLES][];
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        double km = FlightPath.angle(fromLat, fromLon, toLat, toLon) * 6371.0088;
        for (int i=0; i<SAMPLES; i++) {
            double[] p = FlightPath.along(fromLat, fromLon, toLat, toLon, i / (SAMPLES - 1.0));
            points[i] = p;
            int value = sample(p[0], p[1], source);
            heights[i] = value;
            if (value == UNKNOWN) continue;
            low = Math.min(low, value);
            high = Math.max(high, value);
        }
        return new TerrainProfile(km, points, heights, low, high);
    }

    static int sample(double lat, double lon, Source source) {
        if (Math.abs(lat) >= 85) return UNKNOWN;
        double u = lon/360 + .5;
        double s = Math.sin(Math.toRadians(lat));
        double v = .5 - Math.log((1+s)/(1-s)) / (4*Math.PI);
        int extent = 256 << GlobeImagery.MAX_DETAIL;
        int x = (int) ((u-Math.floor(u)) * extent), y = (int) (v * extent);
        for (int z=GlobeImagery.MAX_DETAIL; z>=GlobeImagery.MIN_DETAIL; z--) {
            Tile data = source.find(GlobeImagery.key(z,x >> 8,y >> 8));
            if (data != null) {
                int value = data.height(x & 255, y & 255);
                if (value != UNKNOWN) return value;
            }
            x >>= 1;
            y >>= 1;
        }
        return UNKNOWN;
    }
}
