package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource.Building;
import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** Stone pyramids from named attractions or explicit full-height V5 roofs. */
final class CityPyramid {
    final int ground, height;
    private final List<double[]> rings;
    private final double ax, az, mid, across, halfWidth, halfDepth, centreX, centreZ;

    private CityPyramid(Building f, int ground, int height, double ax, double az,
                        double mid, double across, double halfWidth, double halfDepth) {
        this.rings = f.rings(); this.ground = ground; this.height = height;
        this.ax = ax; this.az = az; this.mid = mid; this.across = across;
        this.halfWidth = halfWidth; this.halfDepth = halfDepth;
        centreX = ax*mid-az*across; centreZ = az*mid+ax*across;
    }

    static CityPyramid prepare(Building f, CityPlan.Terrain terrain) {
        if (!terrain.urbanCities() || f.parent() != null || f.base() != 0 || f.shape() == null
                || !f.shape().complete() || f.rings().size() != 1) return null;
        var d = f.details();
        // The two sources round heights independently. A small pyramid needs an explicit
        // full-height roof on a single building, even when the attraction is named.
        boolean whole = terrain.overtureCities() && d != null && f.architecture() == null
                && d.parentId().isEmpty() && !d.hasParts() && d.roofShape().equals("pyramidal")
                && d.roofHeight() > 0 && Math.abs(d.roofHeight() - f.height()) <= 1;
        if (!f.shape().pyramid() && !whole) return null;
        double[] ring = f.rings().getFirst();
        if (ring.length < 8) return null;
        double ax = 1, az = 0, longest = 0, signedArea = 0;
        for (int i = 0, j = ring.length-2; i < ring.length; j=i, i+=2) {
            double dx = ring[i]-ring[j], dz = ring[i+1]-ring[j+1], length = Math.hypot(dx,dz);
            if (length > longest) { longest=length; ax=dx/length; az=dz/length; }
            signedArea += ring[j]*ring[i+1]-ring[i]*ring[j+1];
        }
        if (longest == 0) return null;
        double minU = Double.POSITIVE_INFINITY, maxU = -minU, minV = minU, maxV = -minU;
        for (int i = 0; i < ring.length; i+=2) {
            double u = ax*ring[i]+az*ring[i+1], v = ax*ring[i+1]-az*ring[i];
            minU=Math.min(minU,u); maxU=Math.max(maxU,u); minV=Math.min(minV,v); maxV=Math.max(maxV,v);
        }
        double width=maxU-minU, depth=maxV-minV, mid=(minU+maxU)/2, across=(minV+maxV)/2;
        double cx=ax*mid-az*across, cz=az*mid+ax*across;
        double scale=terrain.scale((int)Math.floor(cx),(int)Math.floor(cz));
        if (!Double.isFinite(scale) || scale <= 0 || width <= 0 || depth <= 0) return null;
        double side=Math.min(width,depth)*scale, ratio=f.height()/side;
        // A square label alone is insufficient: reject narrow, small, irregular and box-height lots.
        boolean named = f.shape().pyramid() && side >= 60;
        if (!named && (!whole || side < 35 || ratio < .5)) return null;
        if (Math.max(width,depth)*scale > 450 || Math.min(width,depth)/Math.max(width,depth) < .85
                || Math.abs(signedArea)/(2*width*depth) < .94) return null;
        // CityTile already decodes protobuf signed heights. Keep the mapped rise exactly.
        if (ratio < .35 || ratio > .8) return null;
        int height=f.height();
        int[] dry = new int[64];
        int count=0;
        // Stay outside the four base edges. The centre DEM already contains the monument.
        // A median rejects raised entrances, isolated DEM spikes and small dry depressions.
        double offset=6/scale;
        for (int face=0;face<4;face++) for (int i=0;i<16;i++) {
            double t=(i+.5)/16, u=0, v=0;
            switch (face) {
                case 0 -> { u=minU+t*width; v=minV-offset; }
                case 1 -> { u=maxU+offset; v=minV+t*depth; }
                case 2 -> { u=minU+t*width; v=maxV+offset; }
                case 3 -> { u=minU-offset; v=minV+t*depth; }
            }
            int x=(int)Math.floor(ax*u-az*v), z=(int)Math.floor(az*u+ax*v);
            int land=terrain.land(x,z);
            if (terrain.water(x,z) <= land) dry[count++]=land;
        }
        if (count < 48) return null;
        Arrays.sort(dry,0,count);
        if (dry[count*9/10]-dry[count/10] > Math.max(12,height/5)) return null;
        int ground=dry[count/2];
        return new CityPyramid(f,ground,height,ax,az,mid,across,width/2,depth/2);
    }

    CityBuilding.Slice sample(CityBuilding building, double x, double z, int voxel) {
        if (!inside(x,z)) return null;
        double u=ax*x+az*z-mid, v=ax*z-az*x-across;
        double radius=Math.max(Math.abs(u)/halfWidth,Math.abs(v)/halfDepth);
        int roof=ground+(int)Math.floor(height*Math.clamp(1-radius,0,1));
        // The one mapped cell containing the apex keeps it at every supported voxel level.
        // All remaining cells use the same four face planes, with no rooftop equipment.
        if (centreX >= x-voxel*.5 && centreX < x+voxel*.5
                && centreZ >= z-voxel*.5 && centreZ < z+voxel*.5) roof=ground+height;
        return new CityBuilding.Slice(building,roof,ground,(int)Math.floor(u),(int)Math.floor(u),(int)Math.floor(v),
                false,false,false,false,false,0,0,0);
    }

    private boolean inside(double x, double z) {
        boolean inside=false;
        double[] ring=rings.getFirst();
        for (int i=0,j=ring.length-2;i<ring.length;j=i,i+=2)
            if ((ring[j+1]>z)!=(ring[i+1]>z)
                    && x<ring[j]+(z-ring[j+1])*(ring[i]-ring[j])/(ring[i+1]-ring[j+1])) inside=!inside;
        return inside;
    }

    BlockState state(CityBuilding.Slice s, int y, int voxel) {
        // Solid limestone mass, including its foundation. No rooms, doors or glass proxies.
        Block stone;
        if (y >= ground+height-3) stone=SMOOTH_SANDSTONE;
        else {
            long patch=CityBuilding.mix(((long)Math.floorDiv(s.u(),8)<<32)
                    ^ Math.floorDiv(s.v(),8) ^ Math.floorDiv(y-ground,4));
            stone=(patch & 31)==0 ? CUT_SANDSTONE : SANDSTONE;
        }
        return stone.defaultBlockState();
    }
}
