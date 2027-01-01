import re,sys
p=sys.argv[1]; s=open(p).read()
def sub(a,b,n=1):
    global s
    assert s.count(a)==n,(a,s.count(a)); s=s.replace(a,b)
sub("int k = j * WATER_SAMPLES + i, code = point == null ? WorldCoverSource.NO_DATA : cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW);","int k = j * WATER_SAMPLES + i, code = point == null ? WorldCoverSource.NO_DATA : probeCode(point.latitude(), point.longitude(), WATER_OVERVIEW);")
sub("""                int code = point == null ? WorldCoverSource.NO_DATA : cover.code(point.latitude(), point.longitude(), WATER_OVERVIEW);
                kind[k] =""","""                int code = point == null ? WorldCoverSource.NO_DATA : probeCode(point.latitude(), point.longitude(), WATER_OVERVIEW);
                kind[k] =""")
sub("            int code = cover.code(point.latitude(), point.longitude(), overview);\n            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return false;","            int code = probeCode(point.latitude(), point.longitude(), overview);\n            if (code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA) return false;")
sub("        if (!isWorldCoverWater(coverMemo(), x, z, 1))\n","        if (!probeWet(x, z))\n")
sub("@Override public boolean wet(int x, int z) { return isWorldCoverWater(coverMemo(), x, z, 1) ||","@Override public boolean wet(int x, int z) { return probeWet(x, z) ||")
sub("        boolean wet = code == WorldCoverSource.WATER;\n        int overview = wet","        boolean wet = code == WorldCoverSource.WATER || probeWet(x, z);\n        int overview = wet")
sub("    private final class LakeWater implements","""    boolean openProbe = Boolean.getBoolean("probe.open");
    private int probeCode(double lat, double lon, int overview) {
        int code = cover.code(lat, lon, overview);
        return openProbe && bridges != null && code != WorldCoverSource.WATER && code != WorldCoverSource.NO_DATA && bridges.opens(lat, lon, overview) ? WorldCoverSource.WATER : code;
    }
    private boolean probeWet(int x, int z) { return isWorldCoverWater(coverMemo(), x, z, 1) || openProbe && bridges != null && letThrough(x, z, 1); }
    /** metres; 1 wet, 2 deck, 4 no data, 8 seaWater, 16 followsToSea, 32 seaGround of wet; why; level; water top; ground */
    void probe(int x, int z, float[] o) {
        double[] sample = new double[3];
        double m = levels.sample(x + 0.5, z + 0.5, sample), steep = Math.min(2.5, Math.hypot(sample[0], sample[1]));
        boolean water = isWorldCoverWater(coverMemo(), x, z, 1), none = worldCoverAt(x, z, 1) == WorldCoverSource.NO_DATA, deck = !water && !none && bridges != null && letThrough(x, z, 1);
        int f = (water ? 1 : 0) | (deck ? 2 : 0) | (none ? 4 : 0);
        o[2] = -1; o[3] = Float.NaN;
        if (water || deck) {
            if (seaWater(x, z, 1)) f |= 8;
            if (followsToSea(x, z)) f |= 16;
            if (seaGround(levels, x, z, m, steep, 1)) f |= 32;
            LakeLevels.Answer a = lakeAnswer(x, z, 1);
            o[2] = a.why.ordinal(); if (a.level()) o[3] = (float) a.surface();
        }
        int[] at = new int[2];
        farGround(0, x, z, at);
        o[0] = (float) m; o[1] = f; o[4] = at[1] < -20000 ? -30000 : at[1]; o[5] = at[0];
    }

    private final class LakeWater implements""")
open(p,'w').write(s)
