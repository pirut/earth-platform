package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** V4 low-rise architecture. All evidence is resolved once per footprint, never per voxel.
 * Geometry uses source coordinates, so near cubes and every far level share the same building.
 */
final class CityLowRise {
    enum Kind { OUTBUILDING, HOME, ROW, SHOP, BLOCK }
    private record Bounds(double minX, double minZ, double maxX, double maxZ) {
        double x() { return (minX + maxX) * .5; }
        double z() { return (minZ + maxZ) * .5; }
    }
    private record Neighbor(Building building, Bounds bounds, double distance) {}
    private record Edge(double x, double z, double dx, double dz, double length,
                        double nx, double nz, boolean party) {}
    private record Street(double score, double distance, boolean urban) {}
    private static final Comparator<Edge> EDGE_ORDER = Comparator.comparingDouble(Edge::x)
            .thenComparingDouble(Edge::z).thenComparingDouble(Edge::dx).thenComparingDouble(Edge::dz);

    final Kind kind;
    final int front;
    final double width, depth;
    private final List<double[]> rings;
    private final List<Edge> edges;
    private final Bounds bounds;
    private final double ridgeX, ridgeZ, ridgeMid, ridgeHalf;
    private final boolean pitched;
    private final long hash;
    private final Block wall, trim, frame, glass, roof, stair, floor;

    static CityLowRise prepare(Building feature, long seed, CityPlan.Terrain terrain) {
        // Parts retain their parent's architecture and surveyed bearings. A compact piece of a
        // tower must never become a house. Large civic/industrial lots keep the existing path.
        if (!terrain.urbanCities() || feature.parent() != null || feature.base() != 0
                || feature.height() > 24 || feature.rings().isEmpty() || feature.rings().getFirst().length < 6) return null;
        Bounds bounds = bounds(feature);
        int x = (int)Math.floor(bounds.x()), z = (int)Math.floor(bounds.z());
        double scale = Math.max(.1, terrain.scale(x,z));
        double area = area(feature.rings().getFirst()) * scale * scale;
        if (area > 1800 || (bounds.maxX-bounds.minX)*scale > 72
                || (bounds.maxZ-bounds.minZ)*scale > 72) return null;
        // The existing terrain context cache owns these aligned windows. The 192-block halo
        // covers the whole bounded footprint and its frontage, including at tile boundaries.
        CitySource.Features context = terrain.surroundings((x & ~127)-192, (z & ~127)-192, 512);
        return new CityLowRise(feature, seed, terrain, bounds, scale, area, context);
    }

    private CityLowRise(Building feature, long seed, CityPlan.Terrain terrain, Bounds bounds,
                        double scale, double area, CitySource.Features context) {
        this.rings = feature.rings(); this.bounds = bounds;
        hash = CityBuilding.mix(feature.id() ^ seed);
        List<Neighbor> neighbors = neighbors(feature, bounds, context, Math.min(96,48/scale));
        List<Road> roads = context == null ? List.of() : context.roads();
        edges = edges(rings.getFirst(), neighbors);
        int selected = -1, fallback = -1;
        double best = Double.POSITIVE_INFINITY;
        double setback = Double.POSITIVE_INFINITY;
        boolean urbanRoad = false;
        for (int i=0;i<edges.size();i++) {
            Edge e = edges.get(i);
            if (e.party || e.length < 3.5 || !clearEntry(e,neighbors)) continue;
            if (fallback < 0 || e.length > edges.get(fallback).length) fallback = i;
            Street street = street(e, roads, neighbors, scale);
            // Canonical geometric edge order breaks ties, independently of source ring order.
            if (street != null && street.score < best) {
                selected=i; best=street.score; setback=street.distance; urbanRoad=street.urban;
            }
        }
        front = selected >= 0 ? selected : fallback;
        Edge facade = edges.get(front >= 0 ? front : 0);
        double[] span = spans(rings.getFirst(), facade.dx, facade.dz);
        width = (span[1]-span[0])*scale; depth = (span[3]-span[2])*scale;
        long nearby = neighbors.stream().filter(n -> n.distance*scale <= 32).count();
        long shared = edges.stream().filter(Edge::party).count();
        if (area < 45 || Math.min(width,depth) < 3.5) kind=Kind.OUTBUILDING;
        else if (width <= 11 && depth >= Math.max(9,width*1.35) && feature.height() >= 5
                && (shared > 0 || nearby >= 6 && setback < 12)) kind=Kind.ROW;
        else if (width >= 12 && depth <= width*1.2 && feature.height() <= 12 && setback < 12
                && (nearby >= 6 || urbanRoad && nearby >= 3)) kind=Kind.SHOP;
        else if (area <= 420 && Math.max(width,depth) <= 34 && shared == 0) kind=Kind.HOME;
        else kind=Kind.BLOCK;

        // Ridge follows the long footprint axis, independently of which face meets the street.
        Edge longest=edges.stream().max(Comparator.comparingDouble(Edge::length).thenComparing(EDGE_ORDER)).orElseThrow();
        double[] roofSpan=spans(rings.getFirst(),longest.dx,longest.dz);
        ridgeX=-longest.dz; ridgeZ=longest.dx;
        ridgeMid=(roofSpan[2]+roofSpan[3])*.5;
        ridgeHalf=Math.max(1,(roofSpan[3]-roofSpan[2])*.5);
        int x=(int)Math.floor(bounds.x()), z=(int)Math.floor(bounds.z());
        boolean warm=terrain.warmCoast(x,z) || Math.abs(terrain.latitude(x,z)) < 36;
        boolean stone=terrain.realm(x,z)==Ecoregions.PALEARCTIC && Math.abs(terrain.latitude(x,z))>=42;
        long district=CityBuilding.mix(seed ^ ((long)(x & ~127)<<32) ^ (z & ~127));
        int choice=(int)Math.floorMod(district,4);
        // Neighbors share a restrained material family rather than rolling unrelated colours.
        Block skin = warm ? new Block[]{SMOOTH_SANDSTONE,WHITE_CONCRETE,WHITE_TERRACOTTA,SMOOTH_SANDSTONE}[choice]
                : stone ? new Block[]{BRICKS,SMOOTH_SANDSTONE,STONE_BRICKS,BRICKS}[choice]
                : new Block[]{BRICKS,WHITE_TERRACOTTA,STRIPPED_SPRUCE_WOOD,BRICKS}[choice];
        int rgb=CityBuilding.rgb(feature.colour());
        wall=feature.colour().equalsIgnoreCase("red") || feature.colour().equalsIgnoreCase("brick") ? BRICKS
                : rgb>=0 ? CityBuilding.nearest(rgb) : skin;
        trim=warm ? SMOOTH_SANDSTONE : stone ? CUT_SANDSTONE : SMOOTH_STONE;
        frame=warm ? DARK_OAK_PLANKS : SPRUCE_PLANKS;
        glass=LIGHT_GRAY_STAINED_GLASS;
        pitched=(kind==Kind.HOME || kind==Kind.OUTBUILDING) && Math.min(width,depth)>=4
                && rings.size()==1 && rectangular(rings.getFirst(),roofSpan)
                && (!warm || (district & 3)!=0);
        roof=pitched ? (warm ? BRICKS : DEEPSLATE_TILES) : warm ? SMOOTH_STONE : GRAY_TERRACOTTA;
        stair=warm ? BRICK_STAIRS : DEEPSLATE_TILE_STAIRS;
        floor=kind==Kind.SHOP || kind==Kind.BLOCK ? SMOOTH_STONE : OAK_PLANKS;
    }

    int nominalHeight(int neighborhood) {
        return switch (kind) {
            case OUTBUILDING -> 4;
            case HOME -> width*depth < 160 ? 6 : (hash & 3)==0 ? 9 : 6;
            case ROW -> neighborhood>=12 && width>=5 ? 12 : 9;
            case SHOP -> width*depth>450 && neighborhood>=10 ? 9 : 5;
            case BLOCK -> Math.clamp(neighborhood,8,width*depth<600 ? 16 : 20);
        };
    }

    private int rise(int height) {
        // Leave real headroom below the eaves; a tiny explicit height never acquires an attic.
        return pitched ? Math.clamp((int)Math.round(ridgeHalf*.55),0,Math.min(4,Math.max(0,height-4))) : 0;
    }

    CityBuilding.Slice sample(CityBuilding building, double x, double z, int voxel) {
        if (x<bounds.minX || x>bounds.maxX || z<bounds.minZ || z>bounds.maxZ || !inside(rings,x,z)) return null;
        int nearest=0;
        double distance=Double.POSITIVE_INFINITY, along=0, end=0;
        for(int i=0;i<edges.size();i++) {
            Edge e=edges.get(i);
            double t=Math.clamp((x-e.x)*e.dx+(z-e.z)*e.dz,0,e.length);
            double d=Math.hypot(x-e.x-t*e.dx,z-e.z-t*e.dz);
            if(d<distance) { distance=d; nearest=i; along=t; end=Math.min(t,e.length-t); }
        }
        // Courtyards remain open and their walls have windows, but never a guessed front door.
        for(int r=1;r<rings.size();r++) {
            double[] ring=rings.get(r);
            for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) {
                double dx=ring[i]-ring[j],dz=ring[i+1]-ring[j+1],len=Math.hypot(dx,dz);
                if(len==0) continue;
                double t=Math.clamp(((x-ring[j])*dx+(z-ring[j+1])*dz)/(len*len),0,1);
                double d=Math.hypot(x-ring[j]-t*dx,z-ring[j+1]-t*dz);
                if(d<distance) { distance=d; nearest=-1; along=t*len; end=Math.min(along,len-along); }
            }
        }
        int rise=rise(building.height), eave=building.top-rise;
        int top=building.top;
        if(rise>0) {
            double slope=Math.clamp(Math.abs(x*ridgeX+z*ridgeZ-ridgeMid)/ridgeHalf,0,1);
            top=building.top-(int)Math.round(slope*rise);
        } else if(building.height>=5 && distance>1.05) top--;
        Edge edge=nearest>=0 ? edges.get(nearest) : null;
        double door=edge==null ? 0 : door(edge);
        // Quarter-block facade coordinates retain diagonal spacing while reusing Slice's
        // compact decoration fields. These fields are private to this architecture path.
        boolean entry=nearest==front && front>=0 && Math.abs(along-door)<.8;
        int position=(int)Math.floor(along*4);
        double side=x*ridgeX+z*ridgeZ-ridgeMid;
        // u is the facade index, v is door offset in quarters, kit is the signed roof slope.
        return new CityBuilding.Slice(building,top,eave,position,nearest,(int)Math.round((along-door)*4),
                distance<1.05,entry,end<1,false,false,distance,end,Math.abs(side)<.5 ? 0 : side>0 ? 1 : -1);
    }

    BlockState state(CityBuilding.Slice s, int y, int voxel) {
        CityBuilding b=s.building();
        int level=y-b.bottom, rise=rise(b.height);
        Edge edge=s.u()>=0 ? edges.get(s.u()) : null;
        boolean party=edge!=null && edge.party;
        boolean frontage=s.u()==front && front>=0;
        int storey=storey(b.height-rise);
        int row=Math.floorMod(level,storey);
        if(y>=s.roof()) {
            if(rise>0) {
                // Stair treads soften long roof slopes at block scale. Keep oblique roofs solid
                // rather than inserting stairs whose cardinal direction would fight the ridge.
                if(voxel==1 && Math.max(Math.abs(ridgeX),Math.abs(ridgeZ))>.985) {
                    double side=s.kit();
                    if(Math.abs(side)>.6) {
                        double dx=-Math.signum(side)*ridgeX,dz=-Math.signum(side)*ridgeZ;
                        Direction facing=Math.abs(dx)>Math.abs(dz) ? dx>0?Direction.EAST:Direction.WEST
                                : dz>0?Direction.SOUTH:Direction.NORTH;
                        return stair.defaultBlockState().setValue(StairBlock.FACING,facing);
                    }
                }
                return roof.defaultBlockState();
            }
            return (s.edge() && b.height>=5 ? trim : roof).defaultBlockState();
        }
        if(rise>0 && y>=s.eave()) return wall.defaultBlockState();
        if(voxel>1) {
            // Coarse samples keep exactly the same massing, but never transparent roof or
            // facade holes. Windows remain occasional small grey accents at the first far level.
            if(voxel<=2 && s.edge() && !party && !s.corner() && row==2
                    && window(s,edge,frontage) && !(frontage && Math.abs(s.v())<=6))
                return CLAY.defaultBlockState();
            return wall.defaultBlockState();
        }
        if(!s.edge()) return (row==0 || y==s.eave()-1 ? floor : AIR).defaultBlockState();
        if(party) return wall.defaultBlockState();
        // A shallow open threshold is deliberately one opening with solid jambs and lintel.
        // It is passable immediately and does not rely on a door's second block or updates.
        if(frontage && b.height-rise>=4 && Math.abs(s.v())<=6 && level<=3) {
            if(s.entry() && level<=2) return AIR.defaultBlockState();
            return frame.defaultBlockState();
        }
        if(s.corner()) return wall.defaultBlockState();
        if(y==s.eave()-1) return trim.defaultBlockState();
        boolean reserve=frontage && Math.abs(s.v())<=6;
        boolean shop=kind==Kind.SHOP && frontage && level<storey;
        boolean window=!reserve && s.end()>=1.25 && window(s,edge,frontage);
        if(window) {
            if(row==1) return trim.defaultBlockState(); // continuous masonry below the glazing
            if(row==2 || shop && row==3 && y<s.eave()-1) return glass.defaultBlockState();
            if(row==3) return trim.defaultBlockState();
        }
        if(kind==Kind.ROW && row==0 && frontage || kind==Kind.SHOP && y==b.bottom+storey)
            return trim.defaultBlockState();
        return wall.defaultBlockState();
    }

    private int storey(int height) {
        int floors=Math.max(1,Math.round((height-1)/4f));
        return Math.max(3,(height-1)/floors);
    }
    private boolean window(CityBuilding.Slice s,Edge edge,boolean frontage) {
        double along=(s.along()+.5)/4;
        if(edge==null) return Math.floorMod(s.along()/4,4)==1;
        if(frontage && edge.length>=6 && (kind==Kind.ROW || edge.length<10))
            return Math.abs(along-(edge.length-1.8))<.7;
        int bays=Math.max(1,(int)Math.floor((edge.length-2)/(kind==Kind.SHOP && frontage ? 5 : 4)));
        double pitch=(edge.length-2)/bays;
        double phase=(along-1)/pitch;
        double offset=Math.abs((phase-Math.floor(phase)-.5)*pitch);
        return offset<(kind==Kind.SHOP && frontage ? 1.1 : .65);
    }
    private double door(Edge edge) {
        // Rows traditionally put the narrow entrance to one side, leaving one full window bay.
        return edge.length>=6 && (kind==Kind.ROW || edge.length<10) ? 1.8 : edge.length*.5;
    }

    private static List<Neighbor> neighbors(Building feature,Bounds centre,CitySource.Features context,double radius) {
        if(context==null) return List.of();
        List<Neighbor> all=new ArrayList<>();
        for(Building b:context.buildings()) {
            if(b.id()==feature.id() || b.parent()!=null && b.parent().id()==feature.id() || b.rings().isEmpty()) continue;
            Bounds bb=bounds(b);
            double d=Math.hypot(Math.max(0,Math.max(centre.minX-bb.maxX,bb.minX-centre.maxX)),
                    Math.max(0,Math.max(centre.minZ-bb.maxZ,bb.minZ-centre.maxZ)));
            if(d<=radius) all.add(new Neighbor(b,bb,d));
        }
        all.sort(Comparator.comparingDouble(Neighbor::distance).thenComparingLong(n->n.building.id())
                .thenComparingDouble(n->n.bounds.minX).thenComparingDouble(n->n.bounds.minZ));
        HashSet<Long> seen=new HashSet<>();
        return all.stream().filter(n->seen.add(n.building.id())).limit(256).toList();
    }

    private static List<Edge> edges(double[] ring,List<Neighbor> neighbors) {
        List<Edge> result=new ArrayList<>();
        for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) {
            double x=ring[j],z=ring[j+1],ex=ring[i],ez=ring[i+1];
            // Normalize endpoint order. Winding and cyclic rotation cannot change architecture.
            if(x>ex || x==ex && z>ez) { double t=x;x=ex;ex=t;t=z;z=ez;ez=t; }
            double len=Math.hypot(ex-x,ez-z);
            if(len<.01) continue;
            double dx=(ex-x)/len,dz=(ez-z)/len,nx=-dz,nz=dx;
            if(inside(ring,x+dx*len*.5+nx*.2,z+dz*len*.5+nz*.2)) { nx=-nx;nz=-nz; }
            int touching=0;
            for(double t:new double[]{.2,.5,.8}) if(occupied(neighbors,x+dx*len*t+nx*.6,z+dz*len*t+nz*.6)) touching++;
            result.add(new Edge(x,z,dx,dz,len,nx,nz,touching>=2));
        }
        result.sort(EDGE_ORDER);
        return List.copyOf(result);
    }

    private static boolean clearEntry(Edge e,List<Neighbor> neighbors) {
        // Both possible entrance positions must have breathing room. Partial shared walls
        // are handled conservatively instead of cutting an opening into a neighbor's wing.
        for(double along:new double[]{e.length*.5,Math.min(1.8,e.length*.5)})
            for(double offset:new double[]{.5,1.5})
                if(occupied(neighbors,e.x+e.dx*along+e.nx*offset,e.z+e.dz*along+e.nz*offset)) return false;
        return true;
    }

    private static Street street(Edge edge,List<Road> roads,List<Neighbor> neighbors,double scale) {
        double best=Double.POSITIVE_INFINITY,distance=best;
        boolean urban=false;
        for(Road r:roads) {
            if(r.bridge() || r.layer()!=0 || r.dirt() || r.kind().equals("motorway") || r.kind().equals("trunk")
                    || r.info()!=null && (r.info().ramp() || r.info().expressway())) continue;
            if(!switch(r.kind()) { case "primary","secondary","tertiary","minor","residential",
                    "living_street","unclassified","service","pedestrian" -> true; default -> false; }) continue;
            double dx=r.endX()-r.x(),dz=r.endZ()-r.z(),len=Math.hypot(dx,dz);
            if(len<1 || Math.abs((dx*edge.dx+dz*edge.dz)/len)<.65) continue;
            double mx=edge.x+edge.dx*edge.length*.5,mz=edge.z+edge.dz*edge.length*.5;
            double t=Math.clamp(((mx-r.x())*dx+(mz-r.z())*dz)/(len*len),0,1);
            double rx=r.x()+dx*t,rz=r.z()+dz*t,vx=rx-mx,vz=rz-mz,d=Math.hypot(vx,vz);
            if(d<.5 || d*scale>48 || (vx*edge.nx+vz*edge.nz)/d<.45) continue;
            boolean blocked=false;
            for(double q:new double[]{.2,.45,.7}) if(occupied(neighbors,mx+vx*q,mz+vz*q)) { blocked=true;break; }
            if(blocked) continue;
            double radius=r.info()!=null && r.info().width()>0 ? r.info().width()*.5
                    : r.kind().equals("primary") || r.kind().equals("secondary") ? 6 : r.kind().equals("service") ? 2 : 3;
            double clear=Math.max(0,d*scale-radius);
            double score=clear+(1-Math.abs((dx*edge.dx+dz*edge.dz)/len))*8
                    +(r.kind().equals("service")?3:0);
            boolean mappedUrban=r.info()!=null && r.info().urban();
            if(score<best || score==best && clear<distance) { best=score;distance=clear;urban=mappedUrban; }
            else if(score==best && clear==distance) urban|=mappedUrban;
        }
        return Double.isFinite(best) ? new Street(best,distance,urban) : null;
    }

    private static boolean occupied(List<Neighbor> neighbors,double x,double z) {
        for(Neighbor n:neighbors) if(x>=n.bounds.minX && x<=n.bounds.maxX && z>=n.bounds.minZ && z<=n.bounds.maxZ
                && inside(n.building.rings(),x,z)) return true;
        return false;
    }
    private static Bounds bounds(Building b) {
        double minX=Double.POSITIVE_INFINITY,minZ=minX,maxX=-minX,maxZ=-minX;
        double[] ring=b.rings().getFirst();
        for(int i=0;i<ring.length;i+=2) { minX=Math.min(minX,ring[i]);maxX=Math.max(maxX,ring[i]);
            minZ=Math.min(minZ,ring[i+1]);maxZ=Math.max(maxZ,ring[i+1]); }
        return new Bounds(minX,minZ,maxX,maxZ);
    }
    private static double area(double[] ring) {
        double area=0;
        for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) area+=ring[j]*ring[i+1]-ring[i]*ring[j+1];
        return Math.abs(area)*.5;
    }
    private static boolean rectangular(double[] ring,double[] span) {
        // No pitched bounding-box roofs over wings, courtyards, or deeply concave footprints.
        return area(ring)>.93*(span[1]-span[0])*(span[3]-span[2]);
    }
    private static double[] spans(double[] ring,double ax,double az) {
        double lo=Double.POSITIVE_INFINITY,hi=-lo,from=lo,to=hi;
        for(int i=0;i<ring.length;i+=2) { double a=ring[i]*ax+ring[i+1]*az,b=ring[i+1]*ax-ring[i]*az;
            lo=Math.min(lo,a);hi=Math.max(hi,a);from=Math.min(from,b);to=Math.max(to,b); }
        return new double[]{lo,hi,from,to};
    }
    private static boolean inside(List<double[]> rings,double x,double z) {
        boolean in=false;
        for(double[] ring:rings) if(inside(ring,x,z)) in=!in;
        return in;
    }
    private static boolean inside(double[] ring,double x,double z) {
        boolean in=false;
        for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) if((ring[j+1]>z)!=(ring[i+1]>z)
                && x<ring[j]+(z-ring[j+1])*(ring[i]-ring[j])/(ring[i+1]-ring[j+1])) in=!in;
        return in;
    }
}
