package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.minecraft.cubic.earth.CityBuildingStyle.Roof;
import io.earthplatform.minecraft.cubic.earth.CityBuildingStyle.Use;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** Low-rise architecture. All evidence is resolved once per footprint, never per voxel.
 * Geometry uses source coordinates, so near cubes and every far level share the same building.
 */
final class CityLowRise {
    enum Kind { OUTBUILDING, HOME, ROW, SHOP, BLOCK }
    private enum Windows { ORDINARY, SHOP, SASH, DISPLAY }
    private static final int WINDOW=1, DISPLAY=2;
    private record Bounds(double minX, double minZ, double maxX, double maxZ) {
        double x() { return (minX + maxX) * .5; }
        double z() { return (minZ + maxZ) * .5; }
    }
    private static final int NEIGHBOR_LIMIT = 256;
    private record Neighbor(Building building, Bounds bounds, double distance) {
        boolean contains(double x,double z) {
            return x>=bounds.minX && x<=bounds.maxX && z>=bounds.minZ && z<=bounds.maxZ
                    && inside(building.rings(),x,z);
        }
    }
    /** One surveyed segment. A run is a chain of near-collinear segments that reads as one facade:
     * start is the canonical start's arc position inside its run, sign the direction along it. */
    private record Edge(double x, double z, double dx, double dz, double length,
                        double nx, double nz, boolean party, double run, double start, double sign,
                        int from, int to, boolean[] touch, int vertex) {
        Edge party(boolean value) {
            return new Edge(x,z,dx,dz,length,nx,nz,value,run,start,sign,from,to,touch,vertex);
        }
        /** Whether a neighbour actually abuts this segment at distance t along it. */
        boolean touched(double t) {
            return touch!=null && touch[Math.min(touch.length-1,(int)(t/length*touch.length))];
        }
    }
    private record Street(double score, double distance, boolean urban) {}
    private static final Comparator<Edge> EDGE_ORDER = Comparator.comparingDouble(Edge::x)
            .thenComparingDouble(Edge::z).thenComparingDouble(Edge::dx).thenComparingDouble(Edge::dz);
    // Neighbourhood palettes, most common first. A lot draws mostly the first, sometimes the others.
    private static final Block[][] WARM_WALLS = {
            {SMOOTH_SANDSTONE,CALCITE,POLISHED_DIORITE}, {CALCITE,SMOOTH_SANDSTONE,WHITE_TERRACOTTA},
            {SMOOTH_SANDSTONE,WHITE_TERRACOTTA,END_STONE_BRICKS}, {POLISHED_DIORITE,CALCITE,SMOOTH_SANDSTONE}};
    private static final Block[][] STONE_WALLS = {
            {SMOOTH_SANDSTONE,BRICKS,STONE_BRICKS}, {STONE_BRICKS,SMOOTH_SANDSTONE,BRICKS},
            {BRICKS,SMOOTH_SANDSTONE,WHITE_TERRACOTTA}, {SMOOTH_SANDSTONE,WHITE_TERRACOTTA,BRICKS}};
    private static final Block[][] TEMPERATE_WALLS = {
            {BRICKS,STONE_BRICKS,MUD_BRICKS}, {BRICKS,WHITE_TERRACOTTA,STONE_BRICKS},
            {BRICKS,SMOOTH_SANDSTONE,STONE_BRICKS}, {BRICKS,MUD_BRICKS,TERRACOTTA}};
    private static final Set<Block> PALE = Set.of(SMOOTH_SANDSTONE,CALCITE,POLISHED_DIORITE,WHITE_TERRACOTTA,
            END_STONE_BRICKS,WHITE_CONCRETE,SMOOTH_QUARTZ,SANDSTONE,LIGHT_GRAY_CONCRETE);

    final Kind kind;
    final int front;
    final double width, depth;
    private final List<double[]> rings;
    private final List<Edge> edges;
    private final Edge[] seg;
    private final Bay bay;
    private final Bounds bounds;
    final int height;
    private final double ridgeX, ridgeZ, ridgeMid, ridgeHalf;
    private final Roof shape;
    private final int rise, floors;
    private final boolean enriched, garage, shed, display, cornice;
    private final Block casing;
    private final Block opaqueWall, opaqueRoof;
    private final long hash;
    private final Block wall, trim, frame, glass, roof, stair, floor, coping, join;

    static CityLowRise prepare(Building feature, long seed, CityPlan.Terrain terrain) {
        CityBuildingStyle evidence = terrain.urbanCities() ? CityBuildingStyle.resolve(feature) : CityBuildingStyle.NONE;
        boolean nominal = feature.height() == 5 && feature.base() == 0;
        int h = nominal && evidence.height() > 0 ? evidence.height() : feature.height();
        return prepare(feature, seed, terrain, evidence, h, nominal && evidence.height() == 0);
    }

    static CityLowRise prepare(Building feature, long seed, CityPlan.Terrain terrain,
                               CityBuildingStyle evidence, int height, boolean estimate) {
        // Parts retain their parent's architecture and surveyed bearings. A compact piece of a
        // tower must never become a house. Large civic/industrial lots keep the existing path.
        if (!terrain.urbanCities() || feature.parent() != null || feature.base() != 0
                || height > 24 || feature.rings().isEmpty() || feature.rings().getFirst().length < 6) return null;
        Bounds bounds = bounds(feature);
        int x = (int)Math.floor(bounds.x()), z = (int)Math.floor(bounds.z());
        double scale = Math.max(.1, terrain.scale(x,z));
        double area = area(feature.rings().getFirst()) * scale * scale;
        if (area > 1800 || (bounds.maxX-bounds.minX)*scale > 72
                || (bounds.maxZ-bounds.minZ)*scale > 72) return null;
        // The existing terrain context cache owns these aligned windows. The 192-block halo
        // covers the whole bounded footprint and its frontage, including at tile boundaries.
        CitySource.Features context = terrain.surroundings((x & ~127)-192, (z & ~127)-192, 512);
        return new CityLowRise(feature, seed, terrain, bounds, scale, area, context, evidence, height, estimate);
    }

    private CityLowRise(Building feature, long seed, CityPlan.Terrain terrain, Bounds bounds,
                        double scale, double area, CitySource.Features context,
                        CityBuildingStyle evidence, int measured, boolean estimate) {
        this.rings = feature.rings(); this.bounds = bounds;
        List<Neighbor> neighbors = neighbors(feature, bounds, context, Math.min(96,48/scale));
        List<Road> roads = context == null ? List.of() : context.roads();
        edges = edges(rings.getFirst(), neighbors);
        seg = edges.toArray(new Edge[0]);
        int selected = -1, fallback = -1;
        double best = Double.POSITIVE_INFINITY;
        double setback = Double.POSITIVE_INFINITY;
        boolean urbanRoad = false;
        for (int i=0;i<edges.size();i++) {
            Edge e = edges.get(i);
            if (e.party || e.length < 3.5 || !clearEntry(e,neighbors)) continue;
            if (fallback < 0 || e.length > edges.get(fallback).length) fallback = i;
            Street street = street(e, roads, neighbors, scale, 0);
            // Canonical geometric edge order breaks ties, independently of source ring order.
            if (street != null && street.score < best) {
                selected=i; best=street.score; setback=street.distance; urbanRoad=street.urban;
            }
        }
        int facing = selected >= 0 ? selected : fallback;
        Edge facade = edges.get(facing >= 0 ? facing : 0);
        double[] span = spans(rings.getFirst(), facade.dx, facade.dz);
        width = (span[1]-span[0])*scale; depth = (span[3]-span[2])*scale;
        long nearby = neighbors.stream().filter(n -> n.distance*scale <= 32).count();
        long shared = edges.stream().filter(Edge::party).count();
        enriched = evidence != CityBuildingStyle.NONE;
        Use use = evidence.use();
        int h = enriched ? measured : feature.height();
        boolean row = width <= 11 && depth >= Math.max(9,width*1.35) && h >= 5
                && (shared > 0 || nearby >= 6 && setback < 12);
        boolean small = area <= 420 && Math.max(width,depth) <= 34;
        boolean tiny = area < 45 || Math.min(width,depth) < 3.5;
        // A survey can supply the only evidence that a small footprint is part of a tall building.
        boolean measuredV5 = terrain.overtureCities() && !estimate;
        boolean tall = measuredV5 && measured >= 12;
        boolean pier = tall && tiny && use == Use.UNKNOWN;
        String parent = pier && feature.details()!=null ? feature.details().parentId() : "";
        boolean familyFinish = !parent.isBlank();
        hash = CityBuilding.mix((familyFinish ? parent.hashCode() : feature.id()) ^ seed);

        Kind baseline;
        if (enriched && h > 12 || use == Use.APARTMENTS || use == Use.COMMERCIAL) baseline=Kind.BLOCK;
        else if (use == Use.GARAGE || use == Use.SHED) baseline=Kind.OUTBUILDING;
        else if (use == Use.ATTACHED || use == Use.HOME && shared > 0) baseline=Kind.ROW;
        else if (use == Use.HOME) baseline=Kind.HOME;
        else if (use == Use.RESIDENTIAL) baseline=row || small && shared > 0 ? Kind.ROW : small ? Kind.HOME : Kind.BLOCK;
        else if (use == Use.SHOP) baseline=Kind.SHOP;
        else if (tall && (small || tiny)) baseline=Kind.BLOCK;
        else if ((!enriched || h <= 6) && tiny) baseline=Kind.OUTBUILDING;
        else if (row) baseline=Kind.ROW;
        else if (width >= 12 && depth <= width*1.2 && h <= 12 && setback < 12
                && (nearby >= 6 || urbanRoad && nearby >= 3)) baseline=Kind.SHOP;
        else if (small && shared == 0) baseline=Kind.HOME;
        else baseline=Kind.BLOCK;
        boolean homeEligible = measuredV5 && small && !tiny && measured>=3 && measured<=18
                && homeLot(feature,neighbors);
        // Keep the original footprint axes for massing and pitch. Only a proven street bay
        // can replace a fallback, and it must pass the row dimensions on its own axes.
        bay = selected<0 && homeEligible && enriched && measured>=12 && shared>=2
                && (use==Use.HOME || use==Use.ATTACHED || feature.details().kind().isEmpty()
                    || feature.details().kind().equals("residential")) ? streetBay(roads,neighbors,scale) : null;
        if(bay!=null) selected=facing=bay.front();
        front = pier ? -1 : facing;
        Kind home = homeEligible ? homeKind(feature, use, measured, shared>0, selected, setback, neighbors, scale) : null;
        kind = home == null ? baseline : home;
        garage = kind == Kind.OUTBUILDING && use == Use.GARAGE;
        shed = kind == Kind.OUTBUILDING && use == Use.SHED;
        int x=(int)Math.floor(bounds.x()), z=(int)Math.floor(bounds.z());
        height = estimate ? nominalHeight(terrain.typicalHeight(x,z)) : measured;

        // Ridge follows the long footprint axis, independently of which face meets the street.
        Edge longest=edges.stream().max(Comparator.comparingDouble(Edge::run).thenComparingDouble(Edge::length)
                .thenComparing(EDGE_ORDER)).orElseThrow();
        double[] roofSpan=spans(rings.getFirst(),longest.dx,longest.dz);
        ridgeX=-longest.dz; ridgeZ=longest.dx;
        ridgeMid=(roofSpan[2]+roofSpan[3])*.5;
        ridgeHalf=Math.max(1,(roofSpan[3]-roofSpan[2])*.5);
        boolean warm=terrain.warmCoast(x,z) || Math.abs(terrain.latitude(x,z)) < 36;
        boolean stone=terrain.realm(x,z)==Ecoregions.PALEARCTIC && Math.abs(terrain.latitude(x,z))>=42;
        long district=CityBuilding.mix(seed ^ ((long)(x & ~127)<<32) ^ (z & ~127));
        // Sibling piers can straddle a district boundary. Keep their default palette together.
        int choice=(int)Math.floorMod(familyFinish ? hash : district,4);
        // Only lots without a usable mapped colour draw from the neighbourhood palette.
        Block[] family=(warm ? WARM_WALLS : stone ? STONE_WALLS : TEMPERATE_WALLS)[choice];
        int rgb=CityBuilding.rgb(feature.colour());
        wall=feature.colour().equalsIgnoreCase("red") || feature.colour().equalsIgnoreCase("brick") ? BRICKS
                : rgb>=0 ? CityBuilding.nearest(rgb) : evidence.wall()!=null ? evidence.wall() : pick(family,roll(1));
        opaqueWall = opaque(wall);
        trim=warm ? PALE.contains(wall) && wall!=CALCITE && wall!=POLISHED_DIORITE ? CALCITE : SMOOTH_SANDSTONE
                : wall==STONE_BRICKS ? POLISHED_ANDESITE : STONE_BRICKS;
        frame=roll(2)<50 ? warm ? DARK_OAK_PLANKS : SPRUCE_PLANKS : roll(3)<50 ? DARK_OAK_PLANKS : JUNGLE_PLANKS;
        // Pale facades need a dark pane to read at all; masonry reads against a light one.
        glass=PALE.contains(wall) ? GRAY_STAINED_GLASS : LIGHT_GRAY_STAINED_GLASS;
        // Stucco parapets match their wall. Masonry ones take a muted stone cap.
        coping=warm ? wall : trim;
        join=COBBLED_DEEPSLATE;
        boolean regular = Math.min(width,depth)>=4 && rings.size()==1 && rectangular(rings.getFirst(),roofSpan);
        // A fallback can still have a door, but carries no evidence of a street frontage.
        boolean street=terrain.overtureCities() && selected>=0 && front==selected;
        var d=feature.details();
        display=street && regular && kind!=Kind.SHOP && kind!=Kind.OUTBUILDING
                && feature.shape()!=null && feature.shape().shopfront()
                && (d==null || d.kind().isEmpty() && d.subtype().isEmpty());
        boolean attached=street && homeEligible && kind==Kind.ROW
                && (home==Kind.ROW || use==Use.ATTACHED || use==Use.HOME && shared>0);
        casing=attached ? (PALE.contains(wall) ? POLISHED_DEEPSLATE : SMOOTH_SANDSTONE) : null;
        boolean bareRoof=d!=null && d.roofColor().isEmpty() && d.roofMaterial().isEmpty() && evidence.roof()==null;
        cornice=attached && bareRoof;

        // Preserve the old pitch decision outside a proven detached home with no mapped finishes.
        boolean detached=street && home==Kind.HOME && enriched && regular && height>=4
                && bareRoof && d.roofShape().isEmpty() && d.roofHeight()==0
                && evidence.shape()==Roof.UNKNOWN && evidence.rise()==0 && evidence.wall()==null
                && feature.colour().isBlank() && d.facadeColor().isEmpty() && d.facadeMaterial().isEmpty()
                && edges.stream().noneMatch(e->e.touch!=null);
        boolean localPitch = (baseline==Kind.HOME || baseline==Kind.OUTBUILDING)
                && (!warm || roll(5) < 55+8*((int)district & 3));
        shape = !regular ? Roof.FLAT : evidence.shape()!=Roof.UNKNOWN ? evidence.shape()
                : detached ? (warm ? Roof.HIP : Roof.GABLE)
                : localPitch || evidence.rise()>0 ? Roof.GABLE : Roof.FLAT;
        // Reserve at least a floor slab and two blocks of air per plausible storey.
        int count = evidence.floors();
        floors = count>0 && 3*count<=height && height<=7*count+evidence.rise() ? count : 0;
        int headroom = enriched ? Math.max(3,3*floors) : 4;
        int pitch = (int)Math.round(ridgeHalf*(.45+.0025*roll(4)));
        int desired = evidence.rise()>0 ? evidence.rise() : Math.min(4,pitch);
        rise = shape==Roof.FLAT ? 0 : Math.min(desired,Math.max(0,height-headroom));
        int tile=roll(6);
        if (evidence.roof()!=null) roof=evidence.roof();
        else if (shape==Roof.FLAT) roof=new Block[]{TUFF,STONE,ANDESITE}[tile%3];
        else if (warm) roof=tile<60 ? BRICKS : tile<88 ? MUD_BRICKS : STONE_BRICKS;
        else roof=tile<45 ? DEEPSLATE_TILES : tile<72 ? STONE_BRICKS : tile<88 ? BRICKS : COBBLED_DEEPSLATE;
        opaqueRoof = opaque(roof);
        stair=roof==BRICKS ? BRICK_STAIRS : roof==MUD_BRICKS ? MUD_BRICK_STAIRS
                : roof==DEEPSLATE_TILES ? DEEPSLATE_TILE_STAIRS : roof==STONE_BRICKS ? STONE_BRICK_STAIRS
                : roof==COBBLED_DEEPSLATE ? COBBLED_DEEPSLATE_STAIRS : roof==SPRUCE_PLANKS ? SPRUCE_STAIRS
                : roof==WAXED_CUT_COPPER ? WAXED_CUT_COPPER_STAIRS : null;
        floor=kind==Kind.SHOP || kind==Kind.BLOCK ? SMOOTH_STONE : OAK_PLANKS;
    }

    // Stitched and buffered shapes can be complete, but only an interior match carries details.
    private static boolean whole(Building f) {
        var shape=f.shape();
        var d=f.details();
        return f.base()==0 && f.parent()==null && f.rings().size()==1 && shape!=null && shape.complete()
                && !shape.pyramid() && shape.landmarkRoof()==null && f.architecture()==null
                && d!=null && !d.id().isBlank() && d.parentId().isEmpty() && !d.hasParts();
    }

    private boolean homeLot(Building f,List<Neighbor> neighbors) {
        if(!whole(f) || f.shape().shopfront() || neighbors.size()==NEIGHBOR_LIMIT) return false;
        var d=f.details();
        if(!d.subtype().isEmpty() && !d.subtype().equals("residential")) return false;
        for(Neighbor n:neighbors) {
            Bounds b=n.bounds;
            if(n.building.base()>0 && b.minX<bounds.maxX && b.maxX>bounds.minX
                    && b.minZ<bounds.maxZ && b.maxZ>bounds.minZ) return false;
        }
        return true;
    }

    private Kind homeKind(Building f,Use use,int measured,boolean shared,int selected,double setback,
                          List<Neighbor> neighbors,double scale) {
        var d=f.details();
        if(bay!=null) return Kind.ROW; // Both neighbours already proved against the chord.
        if(measured>12 && (use==Use.HOME || use==Use.ATTACHED))
            return use==Use.ATTACHED || shared ? Kind.ROW : Kind.HOME;
        if(selected<0 || !d.kind().isEmpty() && !d.kind().equals("residential")) return null;
        if(shared && measured>=12 && width>=4 && width<=10 && depth>=1.35*width
                && rowSides(edges.get(selected),neighbors,scale,depth)) return Kind.ROW;
        if(enriched && measured<=9 && d.kind().isEmpty() && d.subtype().isEmpty() && setback>4
                && edges.stream().noneMatch(e->e.touch!=null)) return Kind.HOME;
        return null;
    }

    /** A short bowed frontage between party walls. Only the measurement is straightened.
     * The surveyed edges still decide containment, wall thickness and roof profile. */
    private record Bay(Edge face,int members) {
        int front() { return Integer.numberOfTrailingZeros(members); }
        boolean contains(int i) { return (members & (1<<i))!=0; }
    }

    private Bay streetBay(List<Road> roads,List<Neighbor> neighbors,double scale) {
        double[] ring=rings.getFirst();
        int n=seg.length;
        // The mask uses sorted edge indices. Skip degenerate rings and busy outlines before
        // revisiting any neighbour samples or streets. At most two ends can compete.
        if(n<5 || n>Integer.SIZE || ring.length!=2*n || roads.isEmpty()) return null;
        int[] order=new int[n];
        for(int i=0;i<n;i++) order[seg[i].vertex]=i;
        Bay found=null;
        int ends=0;
        for(int start=0;start<n;start++) {
            Edge before=seg[order[(start+n-1)%n]];
            if(!before.party) continue;
            int count=0,mask=0;
            while(count<5) {
                int i=order[(start+count)%n];
                Edge part=seg[i];
                if(part.party || part.touch!=null || part.length>=3.5 || part.length*scale>=3.5) break;
                mask|=1<<i;
                count++;
            }
            if(count<2 || count>4) continue;
            int end=(start+count)%n;
            Edge after=seg[order[end]];
            if(!after.party || before.nx*after.nx+before.nz*after.nz>-.9) continue;
            if(++ends>2) return null;
            boolean reverse=ring[2*start]>ring[2*end]
                    || ring[2*start]==ring[2*end] && ring[2*start+1]>ring[2*end+1];
            int from=reverse ? end : start,to=reverse ? start : end;
            double x=ring[2*from],z=ring[2*from+1],dx=ring[2*to]-x,dz=ring[2*to+1]-z;
            double length=Math.hypot(dx,dz);
            if(length<3.5 || length*scale<4 || length*scale>10) continue;
            dx/=length;dz/=length;
            Edge left=reverse ? after : before,right=reverse ? before : after;
            if(left.nx*dx+left.nz*dz>-.9 || right.nx*dx+right.nz*dz<.9) continue;
            double[] span=spans(ring,dx,dz);
            double w=(span[1]-span[0])*scale,d=(span[3]-span[2])*scale;
            if(w>10 || d<1.35*w || d>34) continue;

            Edge first=seg[order[reverse ? (end+n-1)%n : start]];
            double nx=-dz,nz=dx;
            if(nx*first.nx+nz*first.nz<0) { nx=-nx;nz=-nz; }
            Edge face=new Edge(x,z,dx,dz,length,nx,nz,false,length,0,1,from,to,null,-1);
            if(!clearBay(face,ring,order,reverse ? -1 : 1,count,neighbors,roads,scale)) continue;
            if(!rowSides(face,neighbors,scale,d)) continue;
            if(found!=null) return null;
            found=new Bay(face,mask);
        }
        return found;
    }

    private boolean clearBay(Edge face,double[] ring,int[] order,int step,int count,
                             List<Neighbor> neighbors,List<Road> roads,double scale) {
        // Walk in canonical chord order. Interpolate the actual wall under both entrance
        // probes so a projecting bay can't hide an obstruction just outside the door.
        double door=doorAt(face.length,true),mid=face.length*.5;
        double along=0,bow=0,peak=0,atDoor=0,atMid=0;
        boolean descending=false;
        int n=order.length;
        for(int k=1;k<=count;k++) {
            int v=Math.floorMod(face.from+step*k,n);
            Edge part=seg[order[step>0 ? (v+n-1)%n : v]];
            double x=ring[2*v]-face.x,z=ring[2*v+1]-face.z;
            double next=x*face.dx+z*face.dz,out=x*face.nx+z*face.nz;
            if(next<=along || part.nx*face.nx+part.nz*face.nz<.45
                    || out*scale<-.1 || out*scale>2) return false;
            // Allow small survey offsets on the flat stretch after a single crest.
            if((peak-out)*scale>.15) descending=true;
            if(descending && (out-bow)*scale>.15) return false;
            peak=Math.max(peak,out);
            if(along<door && door<=next) atDoor=bow+(out-bow)*(door-along)/(next-along);
            if(along<mid && mid<=next) atMid=bow+(out-bow)*(mid-along)/(next-along);
            along=next;bow=out;
        }
        return peak*scale>=.2 && clearEntry(face,neighbors,door,atDoor)
                && clearEntry(face,neighbors,mid,atMid) && street(face,roads,neighbors,scale,atMid)!=null;
    }

    private boolean rowSides(Edge face,List<Neighbor> neighbors,double scale,double depth) {
        Neighbor left=sharedSide(face,-1,neighbors,scale,depth);
        if(left==null) return false;
        Neighbor right=sharedSide(face,1,neighbors,scale,depth);
        return right!=null && right!=left;
    }

    /** Sum party segments along one side. A qualifying run must reach this end of the full
     * street facade, and the same low neighbour must account for every contact on the side. */
    private Neighbor sharedSide(Edge face,int direction,List<Neighbor> neighbors,double scale,double depth) {
        int corner=direction*face.sign>0 ? face.to : face.from;
        boolean adjacent=false;
        double length=0;
        Neighbor owner=null;
        // Bound the second pass even on a heavily subdivided outline.
        int remaining=1024;
        for(Edge e:edges) {
            if(direction*(e.nx*face.dx+e.nz*face.dz)<.9) continue;
            if(e.party) {
                length+=e.length;
                adjacent|=e.from==corner || e.to==corner;
            }
            if(e.touch==null) continue;
            // Revisit only the existing half-block hits. Overlapping occupants are ambiguous.
            if((remaining-=e.touch.length)<0) return null;
            for(int i=0;i<e.touch.length;i++) if(e.touch[i]) {
                double t=(i+.5)*e.length/e.touch.length;
                double x=e.x+e.dx*t+e.nx*.6,z=e.z+e.dz*t+e.nz*.6;
                for(Neighbor n:neighbors) if(n.contains(x,z)) {
                    if(owner!=null && owner!=n) return null;
                    if(owner==null && !lowNeighbor(n.building)) return null;
                    owner=n;
                }
            }
        }
        return adjacent && length*scale>=depth*.5 ? owner : null;
    }

    private static boolean lowNeighbor(Building b) {
        if(b.base()!=0 || b.parent()!=null) return false;
        if(b.height()!=5) return b.height()>0 && b.height()<=18;
        if(!whole(b)) return false;
        // Require an accepted total. A floor count alone cannot prove a neighbour's height.
        int height=b.details().height();
        return height>=3 && height<=18 && CityBuildingStyle.resolve(b).height()==height;
    }

    private int roll(int salt) { return (int)Math.floorMod(CityBuilding.mix(hash ^ salt*0x9E3779B97F4A7C15L),100); }
    private static Block pick(Block[] family,int roll) { return roll<55 ? family[0] : roll<85 ? family[1] : family[2]; }

    int nominalHeight(int neighborhood) {
        return switch (kind) {
            case OUTBUILDING -> 4;
            case HOME -> width*depth < 160 ? 6 : (hash & 3)==0 ? 9 : 6;
            case ROW -> neighborhood>=12 && width>=5 ? 12 : 9;
            case SHOP -> width*depth>450 && neighborhood>=10 ? 9 : 5;
            case BLOCK -> Math.clamp(neighborhood,8,width*depth<600 ? 16 : 20);
        };
    }

    static Block opaque(Block block) {
        return block == LIGHT_BLUE_STAINED_GLASS ? CLAY : block;
    }

    CityBuilding.Slice sample(CityBuilding building, double x, double z, int voxel) {
        if (x<bounds.minX || x>bounds.maxX || z<bounds.minZ || z>bounds.maxZ || !inside(rings,x,z)) return null;
        int nearest=0;
        double best=Double.POSITIVE_INFINITY, along=0, courtyard=0, thr=1;
        for(int i=0;i<seg.length;i++) {
            Edge e=seg[i];
            double t=Math.clamp((x-e.x)*e.dx+(z-e.z)*e.dz,0,e.length);
            double ox=x-e.x-t*e.dx,oz=z-e.z-t*e.dz,d=ox*ox+oz*oz;
            if(d<best) { best=d; nearest=i; along=t; }
        }
        // Courtyards remain open and their walls have windows, but never a guessed front door.
        for(int r=1;r<rings.size();r++) {
            double[] ring=rings.get(r);
            for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) {
                double dx=ring[i]-ring[j],dz=ring[i+1]-ring[j+1],len=Math.hypot(dx,dz);
                if(len==0) continue;
                double t=Math.clamp(((x-ring[j])*dx+(z-ring[j+1])*dz)/(len*len),0,1);
                double ox=x-ring[j]-t*dx,oz=z-ring[j+1]-t*dz,d=ox*ox+oz*oz;
                if(d<best) { best=d; nearest=-1; along=t*len; courtyard=len;
                    thr=Math.max(Math.abs(dx),Math.abs(dz))/len; }
            }
        }
        double distance=Math.sqrt(best);
        Edge edge=nearest>=0 ? seg[nearest] : null;
        boolean onBay=bay!=null && bay.contains(nearest);
        if(edge!=null) thr=Math.max(Math.abs(edge.dx),Math.abs(edge.dz));
        if(onBay) {
            // Keep the local edge normal for coping. Measure every opening on the chord.
            edge=bay.face;
            along=(x-edge.x)*edge.dx+(z-edge.z)*edge.dz;
            nearest=front;
        }
        boolean frontage=nearest==front && front>=0;
        // The street face keeps its own rhythm so its door and bays agree. Every other face
        // measures along its whole run, so a wall surveyed as many short collinear pieces is
        // still one wall with one set of windows.
        double pos=along, span=courtyard;
        if(edge!=null) {
            span=frontage ? edge.length : edge.run;
            pos=frontage ? along : edge.start+edge.sign*along;
        }
        double end=Math.min(pos,span-pos);
        boolean shell=distance<1.05;
        boolean party=edge!=null && (edge.party || edge.touched(along));
        int eave=building.top-rise;
        int top=building.top;
        boolean coped=false;
        double side=x*ridgeX+z*ridgeZ-ridgeMid;
        int slope=Math.abs(side)<.5 ? 0 : side>0 ? 1 : -1;
        if(building.cap!=null) {
            eave=building.top-building.cap.rise();
            top=building.cap.roof(building.top,x,z,voxel);
            slope=0;
        } else if(rise>0) {
            // Sample the same planes at every zoom. Allow half a cell at the ridge and eaves
            // so both extremes survive a raster whose centres straddle the ridge.
            double drop = Math.abs(side)/ridgeHalf;
            if (enriched) {
                double run = Math.max(1,ridgeHalf-1);
                if (shape==Roof.SKILLION) {
                    drop=(ridgeHalf-side-.5)/(2*ridgeHalf-1);
                    slope=-1;
                } else if (shape==Roof.HIP) {
                    drop=(ridgeHalf-distance-.5)/run;
                    // Full blocks at the hips avoid stair treads facing across a diagonal join.
                    slope=0;
                } else drop=(Math.abs(side)-.5)/run;
            }
            top=building.top-(int)Math.round(Math.clamp(drop,0,1)*rise);
            if(enriched && top==building.top) slope=0;
        } else if(building.height>=5 && (!enriched || height>3*floors)) {
            // One block of coping on exposed edges only. A shared wall is flush and takes a dark seam.
            // The ring is a single block however the wall runs; the shell below it stays watertight.
            coped=shell && distance<thr+.02;
            if(!coped || party) top--;
        }
        double door=edge==null ? 0 : door(edge);
        // Keep the ordinary window bit for every upper storey, even above a display bay.
        // Chimney marks the parapet or seam ring, dormer a solid party wall.
        boolean entry=frontage && Math.abs(along-door)<(garage ? 1.55 : .8) && (!enriched || !party)
                && (!onBay || shell && end>=1);
        int columns=0;
        if(shell && !party && !garage && !shed) {
            Windows windows=frontage && casing!=null ? Windows.SASH
                    : frontage && kind==Kind.SHOP ? Windows.SHOP : Windows.ORDINARY;
            if(edge!=null ? window(pos,span,edge,windows) : end>=1.25 && Math.floorMod((int)Math.floor(along),4)==1)
                columns|=WINDOW;
            if(display && frontage && window(pos,span,edge,Windows.DISPLAY)) columns|=DISPLAY;
        }
        // v is the door offset in quarters, kit the signed roof slope.
        return new CityBuilding.Slice(building,top,eave,columns,nearest,
                frontage ? (int)Math.round((along-door)*4) : 0,
                shell,entry,end<1,coped,party,distance,end,slope);
    }

    BlockState state(CityBuilding.Slice s, int y, int voxel) {
        CityBuilding b=s.building();
        int level=y-b.bottom;
        boolean party=s.dormer();
        boolean frontage=s.u()==front && front>=0;
        if(b.cap!=null && y>=s.eave()) return (voxel>1 ? opaqueRoof : roof).defaultBlockState();
        int walls=s.eave()-b.bottom;
        int storey=storey(walls);
        int row=Math.floorMod(level,storey);
        boolean divided=floors>0 && (b.cap==null || 3*floors<=walls);
        // The first span can be longer than the current storey when floors divide unevenly.
        int firstSpan=display && frontage ? (divided ? Math.ceilDiv(walls,floors) : storey) : 0;
        if(divided && level<walls) {
            // Divide any spare metres across storeys, keeping the last window below the roof.
            int index=level*floors/walls;
            int start=Math.ceilDiv(index*walls,floors);
            storey=Math.ceilDiv((index+1)*walls,floors)-start;
            row=level-start;
        }
        if(y>=s.roof()) {
            if(rise>0) {
                // Stair treads soften long roof slopes at block scale. Keep oblique roofs solid
                // rather than inserting stairs whose cardinal direction would fight the ridge.
                if(voxel==1 && stair!=null && Math.max(Math.abs(ridgeX),Math.abs(ridgeZ))>.985) {
                    double side=s.kit();
                    if(Math.abs(side)>.6) {
                        double dx=-Math.signum(side)*ridgeX,dz=-Math.signum(side)*ridgeZ;
                        Direction facing=Math.abs(dx)>Math.abs(dz) ? dx>0?Direction.EAST:Direction.WEST
                                : dz>0?Direction.SOUTH:Direction.NORTH;
                        return stair.defaultBlockState().setValue(StairBlock.FACING,facing);
                    }
                }
                return (voxel>1 ? opaqueRoof : roof).defaultBlockState();
            }
            Block cap=s.chimney() && b.height>=5 ? party ? join : coping : roof;
            if(cornice && frontage && s.chimney() && !party && !s.corner()) cap=casing;
            return (voxel>1 ? opaque(cap) : cap).defaultBlockState();
        }
        if(rise>0 && y>=s.eave()) return (voxel>1 || party ? opaqueWall : wall).defaultBlockState();
        // Windows are 2 blocks tall above a sill, 3 in a tall storey, and a shopfront's display glass
        // runs to the fascia. A pitched house glazes up to its eaves.
        int glassTop=Math.min(storey-1,storey>=6 ? storey-2 : 3),glassBottom=Math.max(2,glassTop-2);
        if(kind==Kind.SHOP && frontage && level<storey) { glassTop=storey-1;glassBottom=2; }
        boolean sash=frontage && casing!=null;
        if(sash && (storey==3 || walls==3)) glassBottom=1;
        boolean shopfront=level<firstSpan;
        // Leave two courses of glazing where possible. Never borrow an upper floor for a lintel.
        int lintel=firstSpan>=5 ? firstSpan-1 : -1;
        if(shopfront) {
            glassBottom=2;
            glassTop=lintel>0 ? lintel-1 : firstSpan-1;
        }
        boolean window=(s.along() & (shopfront ? DISPLAY : WINDOW))!=0;
        boolean door=frontage && walls>=(enriched ? 3 : 4) && Math.abs(s.v())<=(garage ? 10 : 6) && level<=3;
        if(voxel>1) {
            // Coarse samples keep exactly the same massing, but never transparent roof or
            // facade holes. Windows remain occasional small grey accents at the first far level.
            if(voxel<=2 && s.edge() && !party && !s.corner() && window
                    && row>=glassBottom && row<=glassTop && !door)
                return CLAY.defaultBlockState();
            return opaqueWall.defaultBlockState();
        }
        if(!s.edge()) {
            boolean ceiling = y==s.eave()-1 && (!enriched || row>2);
            return (row==0 || ceiling ? floor : AIR).defaultBlockState();
        }
        if(party) return opaqueWall.defaultBlockState();
        // A shallow open threshold is deliberately one opening with solid jambs and lintel.
        // It is passable immediately and does not rely on a door's second block or updates.
        // Only the ground storey is reserved: upper floors window straight above the door.
        if(door) {
            if(s.entry() && level<=2) return AIR.defaultBlockState();
            if(!sash) return frame.defaultBlockState();
            if(!s.corner()) return casing.defaultBlockState();
        }
        if(s.corner()) return wall.defaultBlockState();
        if(sash && row==0) return casing.defaultBlockState();
        if(level==lintel) return trim.defaultBlockState();
        if(window) {
            if(row>=glassBottom && row<=glassTop) return glass.defaultBlockState();
            if(row==glassBottom-1) return trim.defaultBlockState(); // continuous masonry below the glazing
        }
        if(rise>0 && y==s.eave()-1) return trim.defaultBlockState();
        if(kind==Kind.ROW && row==0 && frontage || kind==Kind.SHOP && y==b.bottom+storey)
            return trim.defaultBlockState();
        return wall.defaultBlockState();
    }

    private int storey(int height) {
        int floors=Math.max(1,Math.round((height-1)/4.5f));
        return Math.max(4,(height-1)/floors);
    }
    private static int bays(double length,double target) { return Math.max(1,(int)Math.round(length/target)); }
    /** Whether a point pos along a facade of the given length falls inside a window. Windows sit at
     * the centre of evenly spaced bays and keep a metre of wall at each end. One metre of facade is
     * one cell on an axis-aligned wall and 1.4 on a diagonal, so the width scales and no wall
     * steps past its windows. */
    private static boolean window(double pos,double length,Edge e,Windows windows) {
        if(length<3 || pos<1 || pos>length-1) return false;
        int bays=bays(length,windows==Windows.SHOP || windows==Windows.DISPLAY ? 5 : 4);
        double pitch=length/bays;
        int cells=switch(windows) {
            case ORDINARY -> pitch>=3.9 ? 2 : 1;
            case SHOP -> pitch>=4.8 ? 3 : 2;
            case SASH -> 1; // The first four-metre bay shares its centre with doorAt.
            case DISPLAY -> pitch>=5.5 ? 4 : pitch>=4 ? 3 : 2;
        };
        double half=cells*.5/Math.max(Math.abs(e.dx),Math.abs(e.dz));
        double centre=(Math.min(bays-1,Math.floor(pos/pitch))+.5)*pitch;
        return pos>=centre-half && pos<centre+half;
    }
    private double door(Edge edge) {
        // Rows traditionally put the narrow entrance to one side, in the first bay, leaving the
        // rest of the facade to windows. Windows on the floors above stand over the door.
        return garage ? edge.length*.5 : doorAt(edge.length,kind==Kind.ROW);
    }
    private static double doorAt(double length,boolean row) {
        return length>=6 && (row || length<10) ? length/(2*bays(length,4)) : length*.5;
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
        return all.stream().filter(n->seen.add(n.building.id())).limit(NEIGHBOR_LIMIT).toList();
    }

    private static List<Edge> edges(double[] ring,List<Neighbor> neighbors) {
        // Surveyed segments in ring order: x, z, ex, ez, length, unit dx, unit dz.
        List<double[]> raw=new ArrayList<>();
        for(int i=0,j=ring.length-2;i<ring.length;j=i,i+=2) {
            double len=Math.hypot(ring[i]-ring[j],ring[i+1]-ring[j+1]);
            if(len>=.01) raw.add(new double[]{ring[j],ring[j+1],ring[i],ring[i+1],len,
                    (ring[i]-ring[j])/len,(ring[i+1]-ring[j+1])/len});
        }
        int m=raw.size(),first=0;
        // Runs start at a real corner (a turn of more than ~10 degrees), so rotating the ring or
        // reversing its winding cannot change which pieces belong together.
        for(int k=0;k<m;k++) if(!straight(raw.get((k+m-1)%m),raw.get(k))) { first=k;break; }
        // raw[0] runs from the last vertex to vertex zero. Keep ring indices for the
        // individual segments as well as the two corners of each full run.
        int base=first==0 ? m-1 : first-1;
        List<Edge> result=new ArrayList<>();
        for(int from=0;from<m;) {
            int to=from;
            while(to+1<m && straight(raw.get((first+to)%m),raw.get((first+to+1)%m))) to++;
            double total=0;
            for(int k=from;k<=to;k++) total+=raw.get((first+k)%m)[4];
            double[] a=raw.get((first+from)%m),b=raw.get((first+to)%m);
            boolean reverse=a[0]>b[2] || a[0]==b[2] && a[1]>b[3];
            // Preserve both canonical corner indices across the geometric edge sort.
            int startCorner=(base+(reverse ? to+1 : from))%m,endCorner=(base+(reverse ? from : to+1))%m;
            List<Edge> run=new ArrayList<>();
            double arc=0;
            int touching=0,samples=0;
            for(int k=from;k<=to;k++) {
                double[] r=raw.get((first+k)%m);
                // Normalize endpoint order. Winding and cyclic rotation cannot change architecture.
                boolean swap=r[0]>r[2] || r[0]==r[2] && r[1]>r[3];
                double x=swap?r[2]:r[0],z=swap?r[3]:r[1],ex=swap?r[0]:r[2],ez=swap?r[1]:r[3],len=r[4];
                double dx=(ex-x)/len,dz=(ez-z)/len,nx=-dz,nz=dx;
                if(inside(ring,x+dx*len*.5+nx*.2,z+dz*len*.5+nz*.2)) { nx=-nx;nz=-nz; }
                double pa=reverse ? total-arc : arc,pb=reverse ? total-arc-len : arc+len;
                double start=swap ? pb : pa,finish=swap ? pa : pb;
                boolean[] touch=touches(x,z,dx,dz,len,nx,nz,neighbors);
                if(touch!=null) for(boolean t:touch) if(t) touching++;
                samples+=Math.max(2,(int)Math.ceil(len*2));
                run.add(new Edge(x,z,dx,dz,len,nx,nz,false,total,start,finish>start ? 1 : -1,
                        startCorner,endCorner,touch,(base+k)%m));
                arc+=len;
            }
            // A wall is shared when most of its run abuts a neighbour. A neighbour that only grazes
            // it leaves the rest of the wall open, and only the abutting stretch stays solid.
            boolean party=touching>=.75*samples;
            for(Edge e:run) result.add(e.party(party));
            from=to+1;
        }
        result.sort(EDGE_ORDER);
        return List.copyOf(result);
    }

    private static boolean straight(double[] a,double[] b) { return a[5]*b[5]+a[6]*b[6]>=.985; }

    /** Which half-metre stretches of an edge have a neighbouring footprint right against them, or null. */
    private static boolean[] touches(double x,double z,double dx,double dz,double len,double nx,double nz,
                                     List<Neighbor> neighbors) {
        if(neighbors.isEmpty()) return null;
        int count=Math.max(2,(int)Math.ceil(len*2));
        boolean[] hit=new boolean[count];
        boolean any=false;
        for(int i=0;i<count;i++) {
            double t=(i+.5)*len/count;
            hit[i]=occupied(neighbors,x+dx*t+nx*.6,z+dz*t+nz*.6);
            any|=hit[i];
        }
        return any ? hit : null;
    }

    private static boolean clearEntry(Edge e,List<Neighbor> neighbors) {
        // Both possible entrance positions must have breathing room. Partial shared walls
        // are handled conservatively instead of cutting an opening into a neighbor's wing.
        return clearEntry(e,neighbors,e.length*.5,0) && clearEntry(e,neighbors,doorAt(e.length,true),0);
    }

    private static boolean clearEntry(Edge e,List<Neighbor> neighbors,double along,double bow) {
        for(double offset:new double[]{bow+.5,bow+1.5})
            if(occupied(neighbors,e.x+e.dx*along+e.nx*offset,e.z+e.dz*along+e.nz*offset)) return false;
        return true;
    }

    private static Street street(Edge edge,List<Road> roads,List<Neighbor> neighbors,double scale,double bow) {
        double mx=edge.x+edge.dx*edge.length*.5+edge.nx*bow,mz=edge.z+edge.dz*edge.length*.5+edge.nz*bow;
        double best=Double.POSITIVE_INFINITY,distance=best;
        boolean urban=false;
        for(Road r:roads) {
            if(r.bridge() || r.layer()!=0 || r.dirt() || r.kind().equals("motorway") || r.kind().equals("trunk")
                    || r.info()!=null && (r.info().ramp() || r.info().expressway())) continue;
            if(!switch(r.kind()) { case "primary","secondary","tertiary","minor","residential",
                    "living_street","unclassified","service","pedestrian" -> true; default -> false; }) continue;
            double dx=r.endX()-r.x(),dz=r.endZ()-r.z(),len=Math.hypot(dx,dz);
            if(len<1 || Math.abs((dx*edge.dx+dz*edge.dz)/len)<.65) continue;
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
        for(Neighbor n:neighbors) if(n.contains(x,z)) return true;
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
