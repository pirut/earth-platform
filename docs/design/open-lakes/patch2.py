import os
b=os.path.expanduser('~/.cache/earth-100x/open-lakes/')
p=b+'src/minecraft/src/main/java/io/earthplatform/minecraft/cubic/earth/EarthGenerator.java'; s=open(p).read()
if 'probeLat' not in s:
    a='        return openProbe && bridges != null && code'; assert s.count(a)==1
    s=s.replace(a,'        if (Math.abs(lat - probeLat) > 0.08 || Math.abs(lon - probeLon) > 0.08 / Math.cos(Math.toRadians(lat))) return code;\n'+a)
    s=s.replace('    private int probeCode(','    double probeLat, probeLon;\n    private int probeCode(',1); open(p,'w').write(s)
p=b+'extra/PoolProbe.java'; s=open(p).read()
if 'probeLat' not in s:
    s=s.replace('float[][] rows = new','e.probeLat = Double.parseDouble(p[1]); e.probeLon = Double.parseDouble(p[2]); float[][] rows = new',1)
    s=s.replace('            try (DataOutputStream d','''            int[] n9 = new int[2]; for (int j = 0; j < n; j += 128) for (int i = 0; i < n; i += 128) { var g = e.grid().tryGeographic(x0 + 8 * i, z0 + 8 * j); n9[1]++; if (((io.earthplatform.geography.globe.RoadMap) rf.get(e)).lacking(g.latitude(), g.longitude())) n9[0]++; } System.out.println("lacking at " + n9[0] + " of " + n9[1]);
            try (DataOutputStream d''',1)
    open(p,'w').write(s)
