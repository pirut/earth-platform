package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Building;
import io.earthplatform.geography.globe.CitySource.Features;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.RotatingCache;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.awt.geom.Path2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.world.level.block.Blocks.*;

/** Worker-side, bounded discovery of mapped multipart suspension towers and their shared span. */
final class CityBridges {
    @FunctionalInterface interface Query { Features query(int x, int z, int width); }
    private static final int GRID = 256, HALO = 96, MAX_PROBES = 96, MAX_ROADS = 512;
    private final Query source;
    private final RotatingCache<Long, Probe> probes = new RotatingCache<>(512);
    private final RotatingCache<Road, List<Span>> corridors = new RotatingCache<>(256);
    private final ConcurrentHashMap<Road, CompletableFuture<List<Span>>> loading = new ConcurrentHashMap<>();

    CityBridges(CitySource source) { this(source::query); }
    CityBridges(Query source) { this.source = source; }

    /** Called only while constructing a near/zoom plan, never by landing or lighting lookups. */
    static boolean candidate(Features features) {
        return features.roads().stream().anyMatch(r -> motorway(r) && r.bridge())
                || features.buildings().stream().filter(b -> b.base()>0 && b.height()>=100).limit(4).count()>=4;
    }

    List<Span> spans(int x, int z, int width, CityPlan.Terrain terrain) {
        Map<String, Span> found = new LinkedHashMap<>();
        // Use fixed cells, independent of the requested LOD and the first sampled column.
        for (int gz = Math.floorDiv(z, GRID); gz <= Math.floorDiv(z+width-1, GRID); gz++)
            for (int gx = Math.floorDiv(x, GRID); gx <= Math.floorDiv(x+width-1, GRID); gx++) {
                for (Road seed : probe(gx, gz).seeds) {
                    List<Span> spans = corridors.get(seed);
                    if (spans == null) spans = RotatingCache.singleFlight(loading, seed, () -> {
                        List<Span> old = corridors.get(seed);
                        if (old != null) return old;
                        List<Span> made = discover(seed, terrain);
                        // Publish only complete discoveries. Missing inputs must be retried.
                        corridors.put(seed, made);
                        return made;
                    });
                    for (Span span : spans) if (span.intersects(x, z, width)) found.put(span.identity(), span);
                }
            }
        return found.values().stream().sorted(Comparator.comparing(Span::identity)).toList();
    }

    /** What one cell of the map holds for the search: thousands of searches go through the same cells of a big city. */
    private static final class Probe {
        final List<Building> buildings;
        /** The bridges that carry a motorway or a trunk road, and beside each its {@link #key}. */
        final Road[] bridges, keys;
        final List<Road> seeds, paths;

        Probe(Features features) {
            buildings = features.buildings();
            List<Road> wide = new ArrayList<>(), named = new ArrayList<>(), from = new ArrayList<>(), beside = new ArrayList<>();
            for (Road r : features.roads()) {
                if (!r.bridge()) continue;
                boolean path = (r.kind().equals("path") || r.kind().equals("pedestrian")) && length(r) >= 64;
                if (!path && !motorway(r)) continue;
                Road key = key(r);
                if (path) { beside.add(key); continue; }
                wide.add(r);
                named.add(key);
                if (length(r) >= 1) from.add(key);
            }
            bridges = wide.toArray(Road[]::new);
            keys = named.toArray(Road[]::new);
            seeds = from.stream().distinct().sorted(ROAD_ORDER).toList();
            paths = List.copyOf(beside);
        }
    }

    private Probe probe(int gx, int gz) {
        long key = ((long)gx << 32) ^ (gz & 0xffffffffL);
        Probe old = probes.get(key);
        if (old != null) return old;
        // A road can run along a probe boundary. Include both uprights, their
        // footings and the parallel footpaths even when the road stays on one side.
        Probe made = new Probe(source.query(gx*GRID-HALO, gz*GRID-HALO, GRID+2*HALO));
        probes.put(key, made);
        return made;
    }

    private List<Span> discover(Road seed, CityPlan.Terrain terrain) {
        Set<Road> roads = new HashSet<>();
        Map<Long, Probe> visited = new LinkedHashMap<>();
        ArrayDeque<Road> pending = new ArrayDeque<>();
        roads.add(key(seed));
        pending.add(seed);
        for (int searched = 1; !pending.isEmpty(); searched++) {
            Road road = pending.remove();
            if (searched > MAX_ROADS) return List.of(); // Not an isolated suspension corridor.
            // Leave at least 64 blocks on either side of the nearest sample.
            int n = Math.max(1, (int)Math.ceil(length(road)/64));
            long before = 0;
            for (int i=0; i<=n; i++) {
                double t = (double)i/n;
                int gx = (int)Math.floor((road.x()+(road.endX()-road.x())*t)/GRID);
                int gz = (int)Math.floor((road.z()+(road.endZ()-road.z())*t)/GRID);
                long cell = ((long)gx << 32) ^ (gz & 0xffffffffL);
                if (i > 0 && cell == before) continue;
                before = cell;
                Probe probe = visited.get(cell);
                if (probe == null) {
                    if (visited.size() == MAX_PROBES) return List.of();
                    probe = probe(gx,gz); // MissingTerrainException deliberately propagates.
                    visited.put(cell, probe);
                }
                for (int at = 0; at < probe.bridges.length; at++) {
                    Road r = probe.bridges[at];
                    if (!connected(r,road)) continue;
                    if (Math.hypot((r.x()+r.endX())*.5-seed.x(),(r.z()+r.endZ())*.5-seed.z())>4800)
                        return List.of();
                    if (roads.add(probe.keys[at])) pending.add(r);
                }
            }
        }
        // Only now, and once for each cell: most searches in a big city are given up above, and its cells hold thousands of buildings.
        List<Building> buildings = new ArrayList<>();
        LongOpenHashSet known = new LongOpenHashSet();
        Set<Road> paths = new HashSet<>();
        for (Probe probe : visited.values()) {
            for (Building b : probe.buildings) if (known.add(b.id())) buildings.add(b);
            paths.addAll(probe.paths);
        }
        List<Tower> towers = towers(buildings);
        roads.addAll(paths);
        List<Span> result = new ArrayList<>();
        for (int i=0; i<towers.size(); i++) for (int j=i+1; j<towers.size(); j++) {
            Tower a = towers.get(i), b = towers.get(j);
            double dx=b.x-a.x, dz=b.z-a.z, distance=Math.hypot(dx,dz);
            double scale=terrain.scale((int)a.x,(int)a.z);
            if (distance*scale < 300 || distance*scale > 2400) continue;
            if (!a.colour.equals(b.colour) || Math.abs(a.height-b.height)>3 || !a.beams.equals(b.beams)) continue;
            if (a.x>b.x || a.x==b.x && a.z>b.z) { Tower swap=a; a=b; b=swap; }
            Span span = Span.create(a,b,roads,terrain);
            if (span != null) result.add(span);
        }
        List<Span> complete = List.copyOf(result);
        for (Road road : roads) if (motorway(road)) corridors.put(road, complete);
        return complete;
    }

    private static boolean connected(Road a, Road b) {
        double al=length(a),bl=length(b);
        if (al<.1 || bl<.1 || Math.abs((a.endX()-a.x())*(b.endX()-b.x())
                +(a.endZ()-a.z())*(b.endZ()-b.z()))/(al*bl)<.97) return false;
        return Line2D.ptSegDist(a.x(),a.z(),a.endX(),a.endZ(),b.x(),b.z())<32
                || Line2D.ptSegDist(a.x(),a.z(),a.endX(),a.endZ(),b.endX(),b.endZ())<32
                || Line2D.ptSegDist(b.x(),b.z(),b.endX(),b.endZ(),a.x(),a.z())<32
                || Line2D.ptSegDist(b.x(),b.z(),b.endX(),b.endZ(),a.endX(),a.endZ())<32;
    }

    private static boolean motorway(Road r) { return r.kind().equals("motorway") || r.kind().equals("trunk"); }
    private static double length(Road r) { return Math.hypot(r.endX()-r.x(),r.endZ()-r.z()); }
    private static final Comparator<Road> ROAD_ORDER = Comparator.comparingDouble(Road::x).thenComparingDouble(Road::z)
            .thenComparingDouble(Road::endX).thenComparingDouble(Road::endZ).thenComparing(Road::kind);
    private static Road key(Road r) {
        boolean reverse = r.x()>r.endX() || r.x()==r.endX() && r.z()>r.endZ();
        return new Road(reverse?r.endX():r.x(), reverse?r.endZ():r.z(), reverse?r.x():r.endX(), reverse?r.z():r.endZ(),
                r.kind(),r.dirt(),r.bridge(),r.oneWay(),r.layer(),0,0);
    }

    private static List<Tower> towers(List<Building> buildings) {
        List<Part> parts = buildings.stream().filter(b -> b.base()>0 && b.height()>=20 && !b.colour().isBlank())
                .map(Part::new).sorted(Comparator.comparingLong(p -> p.id)).toList();
        Set<Long> used = new HashSet<>();
        List<Tower> towers = new ArrayList<>();
        for (Part seed : parts) {
            if (seed.height<100 || used.contains(seed.id)) continue;
            List<Part> cluster = parts.stream().filter(p -> p.colour.equals(seed.colour)
                    && Math.hypot(p.x-seed.x,p.z-seed.z)<48).toList();
            TreeSet<Integer> beams = new TreeSet<>();
            int height=0;
            Rectangle2D bounds=null;
            for (Part p : cluster) {
                height=Math.max(height,p.height);
                if (p.height-p.base<=12 && p.base>=30) beams.add(p.height);
                if (bounds==null) bounds=(Rectangle2D)p.bounds.clone(); else bounds.add(p.bounds);
            }
            if (cluster.size()<8 || beams.size()<4 || bounds.getWidth()>100 || bounds.getHeight()>100) continue;
            List<Part> complete = new ArrayList<>(cluster);
            double cx=bounds.getCenterX(), cz=bounds.getCenterY();
            // Include the mapped pale footing rather than stretching steel down from local terrain.
            for (Building b : buildings) if (b.base()==0 && b.height()<=25) {
                Part p=new Part(b);
                if (Math.hypot(p.x-cx,p.z-cz)<32) complete.add(p);
            }
            for (Part p : complete) used.add(p.id);
            towers.add(new Tower(cx,cz,height,seed.colour,List.copyOf(beams),List.copyOf(complete)));
        }
        towers.sort(Comparator.comparingDouble(Tower::x).thenComparingDouble(Tower::z));
        return towers;
    }

    private record Tower(double x, double z, int height, String colour, List<Integer> beams, List<Part> parts) {}

    private static final class Part {
        final long id;
        final int base,height;
        final String colour;
        final Path2D.Double shape = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        final Rectangle2D bounds;
        final double x,z;
        Part(Building b) {
            id=b.id(); base=b.base(); height=b.height(); colour=b.colour();
            for (double[] ring : b.rings()) {
                shape.moveTo(ring[0],ring[1]);
                for (int i=2;i<ring.length;i+=2) shape.lineTo(ring[i],ring[i+1]);
                shape.closePath();
            }
            bounds=shape.getBounds2D(); x=bounds.getCenterX(); z=bounds.getCenterY();
        }
        boolean intersects(double x,double z,int step) { return shape.intersects(x,z,step,step); }
    }

    /** Immutable, canonically oriented model; no chunk-local phases or independently lifted parts. */
    static final class Span {
        final Tower a,b;
        final double originX,originZ,ux,uz,length,scale,halfWidth,cableSide,extent,start,end,leftAnchor,rightAnchor;
        final int datum,deck,towerTop,startY,endY;
        private final Set<Long> owned;
        private final List<ApproachSupport> supports;
        private final int leftAnchorBase,rightAnchorBase;
        private Span(Tower a,Tower b,double scale,double halfWidth,double start,double end,
                     int datum,int deck,int startY,int endY,double saddle,CityPlan.Terrain terrain) {
            this.a=a;this.b=b;this.originX=a.x;this.originZ=a.z;this.scale=scale;this.halfWidth=halfWidth;this.start=start;this.end=end;
            length=Math.hypot(b.x-a.x,b.z-a.z); ux=(b.x-a.x)/length;uz=(b.z-a.z)/length;
            cableSide=saddle;
            double bound=halfWidth+5/scale;
            for (Tower tower : List.of(a,b)) for (Part p : tower.parts) {
                Rectangle2D r=p.bounds;
                for (double x : new double[]{r.getMinX(),r.getMaxX()})
                    for (double z : new double[]{r.getMinY(),r.getMaxY()})
                        bound=Math.max(bound,Math.abs((x-a.x)*uz-(z-a.z)*ux));
            }
            extent=bound;

            leftAnchor=Math.max(start,-length*.27);rightAnchor=Math.min(end,length*1.27);
            this.datum=datum;this.deck=deck;this.startY=startY;this.endY=endY;
            towerTop=datum+a.height;
            leftAnchorBase=groundAt(leftAnchor,terrain);rightAnchorBase=groundAt(rightAnchor,terrain);
            List<ApproachSupport> approach=new ArrayList<>();
            for (boolean left : new boolean[]{true,false}) {
                double anchor=left?leftAnchor:rightAnchor,endpoint=left?start:end;
                int count=(int)Math.ceil(Math.abs(endpoint-anchor)/(72/scale));
                for (int i=1;i<count;i++) {
                    double at=anchor+(endpoint-anchor)*i/count;
                    int x=(int)Math.floor(originX+at*ux),z=(int)Math.floor(originZ+at*uz);
                    int land=terrain.land(x,z);
                    // Infer trestles only on the mapped landward approach, never as piers across the bay.
                    if (land>=terrain.water(x,z) && deckAt(at)-land>12/scale)
                        approach.add(new ApproachSupport(at,land,deckAt(at)-2));
                }
            }
            supports=List.copyOf(approach);
            Set<Long> ids=new HashSet<>();
            for (Part p : a.parts) ids.add(p.id);
            for (Part p : b.parts) ids.add(p.id);
            owned=Set.copyOf(ids);
        }
        String identity() { return Double.toHexString(a.x)+":"+Double.toHexString(a.z)+":"+Double.toHexString(b.x)+":"+Double.toHexString(b.z); }
        boolean owns(Building b) { return owned.contains(b.id()); }
        static Span create(Tower a,Tower b,Set<Road> roads,CityPlan.Terrain terrain) {
            double len=Math.hypot(b.x-a.x,b.z-a.z),ux=(b.x-a.x)/len,uz=(b.z-a.z)/len;
            double scale=terrain.scale((int)Math.floor((a.x+b.x)*.5),(int)Math.floor((a.z+b.z)*.5));
            if (!Double.isFinite(scale) || scale<=0) throw new MissingTerrainException("Suspension bridge scale unavailable");
            double start=0,end=len;
            boolean negative=false,positive=false,pathNegative=false,pathPositive=false;
            for (Road road : roads) {
                double dx=road.endX()-road.x(),dz=road.endZ()-road.z(),rl=Math.hypot(dx,dz);
                if (Math.abs(dx*ux+dz*uz)/rl<.98) continue;
                double side=((road.x()+road.endX())*.5-a.x)*uz-((road.z()+road.endZ())*.5-a.z)*ux;
                if (Math.abs(side)>24/scale) continue;
                if (!motorway(road)) {
                    pathNegative|=side < -8/scale; pathPositive|=side > 8/scale;
                    continue;
                }
                negative|=side < -1/scale; positive|=side > 1/scale;
                start=Math.min(start,Math.min((road.x()-a.x)*ux+(road.z()-a.z)*uz,(road.endX()-a.x)*ux+(road.endZ()-a.z)*uz));
                end=Math.max(end,Math.max((road.x()-a.x)*ux+(road.z()-a.z)*uz,(road.endX()-a.x)*ux+(road.endZ()-a.z)*uz));
            }
            if (!negative || !positive || !pathNegative || !pathPositive) return null;
            List<Integer> waters=new ArrayList<>();
            for (int i=1;i<=7;i++) {
                int x=(int)Math.floor(a.x+(b.x-a.x)*i/8),z=(int)Math.floor(a.z+(b.z-a.z)*i/8);
                int water=terrain.water(x,z);
                if (water>terrain.land(x,z)) waters.add(water);
            }
            if (waters.size()<3) return null;
            waters.sort(Integer::compare);
            int datum=waters.get(waters.size()/2);
            int beam=a.beams.stream().min(Comparator.comparingDouble(h -> Math.abs(h-a.height/3.0))).orElseThrow();
            // Locate the actual steel at the tower tops. A wide concrete footing is not a cable saddle.
            double saddle=saddle(a,ux,uz,scale);
            if (saddle<5/scale) return null;
            double halfWidth=saddle+1.5/scale;
            start=Math.max(start,-len*.8);end=Math.min(end,len*1.8);
            int sx=(int)Math.floor(a.x+start*ux),sz=(int)Math.floor(a.z+start*uz);
            int ex=(int)Math.floor(a.x+end*ux),ez=(int)Math.floor(a.z+end*uz);
            int sy=Math.max(terrain.land(sx,sz),terrain.water(sx,sz))+1;
            int ey=Math.max(terrain.land(ex,ez),terrain.water(ex,ez))+1;
            return new Span(a,b,scale,halfWidth,start,end,datum,datum+beam,sy,ey,saddle,terrain);
        }
        private static double saddle(Tower tower,double ux,double uz,double scale) {
            double total=0;
            int count=0;
            for (int sign : new int[]{-1,1}) {
                double first=Double.NaN,last=Double.NaN;
                for (double d=0;d<=32/scale;d+=.2/scale) {
                    double x=tower.x+sign*d*uz,z=tower.z-sign*d*ux;
                    boolean steel=false;
                    for (Part p : tower.parts) if (p.height==tower.height && p.shape.contains(x,z)) steel=true;
                    if (steel) { if (Double.isNaN(first)) first=d;last=d; }
                }
                if (!Double.isNaN(first)) { total+=(first+last)*.5;count++; }
            }
            return count==2?total/2:0;
        }
        boolean intersects(int x,int z,int width) {
            double cx=x+width*.5-a.x,cz=z+width*.5-a.z,r=width*.5*(Math.abs(ux)+Math.abs(uz));
            double s=cx*ux+cz*uz,d=cx*uz-cz*ux;
            return s+r>=start && s-r<=end && Math.abs(d)<=extent+r;
        }
        private int groundAt(double at,CityPlan.Terrain terrain) {
            int x=(int)Math.floor(originX+at*ux),z=(int)Math.floor(originZ+at*uz);
            return Math.max(datum,terrain.land(x,z));
        }
        double deckAt(double s) {
            if (s<0 && start<0) return approachDeck(s/start,startY);
            if (s>length && end>length) return approachDeck((s-length)/(end-length),endY);
            return deck;
        }
        private double approachDeck(double t,int endpoint) {
            t=Math.clamp(t,0,1);
            // Zero grade at the tower, exact terrain endpoint, and at most 4/3 of the mean grade.
            return deck+(endpoint-deck)*t*t*(2-t);
        }
        double cableAt(double s) {
            if (s>=0 && s<=length) {
                double t=2*s/length-1;
                return deck+8+(towerTop-deck-8)*t*t;
            }
            double anchor=s<0?leftAnchor:rightAnchor;
            double t=Math.clamp(s<0?s/anchor:(s-length)/(anchor-length),0,1);
            double landing=deckAt(anchor)+7/scale;
            // The back span is almost a straight pull into its anchorage, with only shallow sag.
            double sag=Math.max(0,(towerTop-landing)*.03);
            return towerTop+(landing-towerTop)*t-4*sag*t*(1-t);
        }
        Slice sample(int x,int z,int step) {
            double cx=x+step*.5-a.x,cz=z+step*.5-a.z;
            double s=cx*ux+cz*uz,d=cx*uz-cz*ux,r=step*.5*(Math.abs(ux)+Math.abs(uz));
            if (s+r<start || s-r>end || Math.abs(d)>extent+r) return null;
            List<Volume> volumes=new ArrayList<>();
            boolean onDeck=Math.abs(d)-r<halfWidth;
            int deckY=(int)Math.round(deckAt(Math.clamp(s,start,end)));
            double from=Math.max(start,s-r),to=Math.min(end,s+r);
            if (onDeck) {
                double lo=Math.min(deckAt(from),deckAt(to)),hi=Math.max(deckAt(from),deckAt(to));
                volumes.add(new Volume(lo-2,hi,RED_TERRACOTTA));
                volumes.add(new Volume(lo,hi+1,paving(d,s,step)));
            }
            for (Tower tower : List.of(a,b)) if (Math.hypot(x+step*.5-tower.x,z+step*.5-tower.z)<80+step) {
                for (Part p : tower.parts) if (p.intersects(x,z,step))
                    volumes.add(new Volume(datum+p.base,datum+p.height,p.base==0?SMOOTH_SANDSTONE:RED_TERRACOTTA));
                // The mapped upper portals stay open; bracing is confined below the deck.
                double ts=(tower.x-a.x)*ux+(tower.z-a.z)*uz;
                if (Math.abs(s-ts)<=3/scale+r && Math.abs(d)<=cableSide+r) {
                    // A mapped leg can be a stack of narrowing sections. Start above
                    // the footing and its sill, never at the base of the top section.
                    double bottom=tower.parts.stream().filter(p -> p.height < (deck-datum)*.5
                                    && (p.base==0 || p.shape.contains(tower.x,tower.z)))
                            .mapToInt(p -> p.height).max().orElse(0)+datum;
                    List<Part> beams=tower.parts.stream().filter(p -> tower.beams.contains(p.height)
                            && p.height+datum<=deck).sorted(Comparator.comparingInt(p -> p.base)).toList();
                    // Each mapped crossbeam closes one panel; do not run one X through the intermediate beam.
                    for (Part beam : beams) {
                        brace(volumes,bottom,datum+beam.base,d,r,1.2/scale);
                        bottom=Math.max(bottom,datum+beam.height);
                    }
                }
            }
            // Paired concrete anchor legs and their wider caps leave the road corridor open.
            double anchor=s<0 ? leftAnchor : rightAnchor;
            if (Math.abs(s-anchor)<5/scale+r && Math.abs(Math.abs(d)-cableSide)<2/scale+r) {
                double top=deckAt(anchor)+8/scale;
                volumes.add(new Volume(s<0?leftAnchorBase:rightAnchorBase,top,SMOOTH_SANDSTONE));
            }
            if (Math.abs(s-anchor)<6/scale+r && Math.abs(Math.abs(d)-cableSide)<3/scale+r)
                volumes.add(new Volume(deckAt(anchor)+6/scale,deckAt(anchor)+8/scale,SMOOTH_SANDSTONE));
            for (ApproachSupport support : supports) if (Math.abs(s-support.at)<1/scale+r) {
                if (Math.abs(Math.abs(d)-cableSide)<1/scale+r)
                    volumes.add(new Volume(support.base,support.top,RED_TERRACOTTA));
                if (Math.abs(d)<=cableSide+r) {
                    int panels=(int)Math.ceil((support.top-support.base)/(20/scale));
                    for (int i=0;i<panels;i++) {
                        double bottom=support.base+(support.top-support.base)*i/panels;
                        double top=support.base+(support.top-support.base)*(i+1)/panels;
                        brace(volumes,bottom,top,d,r,.65/scale);
                        volumes.add(new Volume(top-.65/scale,top+.65/scale,RED_TERRACOTTA));
                    }
                }
            }
            if (Math.abs(Math.abs(d)-cableSide)<=r && to>=leftAnchor && from<=rightAnchor) {
                double lo=Math.max(from,leftAnchor),hi=Math.min(to,rightAnchor);
                double low=Math.min(cableAt(lo),cableAt(hi)),high=Math.max(cableAt(lo),cableAt(hi));
                if (lo<=length*.5 && hi>=length*.5) low=Math.min(low,cableAt(length*.5));
                if (lo<=0 && hi>=0 || lo<=length && hi>=length) high=Math.max(high,towerTop);
                volumes.add(new Volume(low-.55/scale,high+.55/scale,RED_TERRACOTTA));
                // A hanger is one point in plan. Rounding it out across every adjacent
                // voxel closes the view through the portals when looking along the road.
                double spacing=20*step/scale;
                if (step<=4) {
                    double at=Math.rint(s/spacing)*spacing;
                    double side=Math.copySign(cableSide,d);
                    double hx=a.x+at*ux+side*uz, hz=a.z+at*uz-side*ux;
                    if (hx>=x && hx<x+step && hz>=z && hz<z+step
                            && at>leftAnchor && at<rightAnchor
                            && Math.min(Math.abs(at),Math.abs(at-length))>step*12/scale)
                        volumes.add(new Volume(deckAt(at)+1,cableAt(at),RED_TERRACOTTA));
                }
            }
            if (Math.abs(Math.abs(d)-(halfWidth-.5/scale))<=r+.65/scale) {
                volumes.add(new Volume(deckY-7/scale,deckY-6/scale,RED_TERRACOTTA));
                volumes.add(new Volume(deckY+1,deckY+2,RED_TERRACOTTA));
                double period=12/scale;
                double a=triangle(from/period),b=triangle(to/period);
                double low=Math.min(a,b),high=Math.max(a,b);
                if (Math.floor(from/period)!=Math.floor(to/period)) low=0;
                if (Math.floor(from/period-.5)!=Math.floor(to/period-.5)) high=1;
                volumes.add(new Volume(deckY-6/scale+5/scale*low-.6/scale,
                        deckY-6/scale+5/scale*high+.6/scale,RED_TERRACOTTA));
            }
            if (volumes.isEmpty()) return null;
            return new Slice(List.copyOf(volumes),onDeck?deckY:Integer.MAX_VALUE);
        }
        private void brace(List<Volume> volumes,double bottom,double top,double d,double r,double thickness) {
            if (top<=bottom) return;
            double q=Math.clamp((d+cableSide)/(2*cableSide),0,1);
            double pad=thickness+(top-bottom)*r/(2*cableSide);
            double y=bottom+(top-bottom)*q,other=bottom+(top-bottom)*(1-q);
            volumes.add(new Volume(Math.max(bottom,y-pad),Math.min(top,y+pad),RED_TERRACOTTA));
            volumes.add(new Volume(Math.max(bottom,other-pad),Math.min(top,other+pad),RED_TERRACOTTA));
        }
        private record ApproachSupport(double at,int base,double top) {}
        private Block paving(double d,double s,int step) {
            double across=Math.abs(d)*scale;
            if (across>halfWidth*scale-2.5) return SMOOTH_STONE;
            if (step==1) {
                if (across<.5) return YELLOW_TERRACOTTA;
                if (Math.abs(across-(halfWidth*scale-3))<.5) return WHITE_CONCRETE;
                double lane=3.3;
                if (Math.abs(across-lane)<.4 || Math.abs(across-2*lane)<.4)
                    if (Math.floorMod((int)Math.floor(s*scale),12)<5) return WHITE_CONCRETE;
            }
            return GRAY_CONCRETE;
        }
        private static double triangle(double x) { return Math.abs(2*(x-Math.floor(x))-1); }
    }

    private record Volume(double low,double high,Block block) {}
    static final class Slice {
        final List<Volume> volumes;
        final int deck,low,top;
        Slice(List<Volume> volumes,int deck) {
            this.volumes=volumes;this.deck=deck;
            low=(int)Math.floor(volumes.stream().mapToDouble(Volume::low).min().orElseThrow());
            top=(int)Math.ceil(volumes.stream().mapToDouble(Volume::high).max().orElseThrow())-1;
        }
        BlockState state(int y,int step) {
            double bottom=y-(step>>1),upper=bottom+step;
            // Steel takes precedence over distant paving when a voxel also covers a tower leg.
            for (int i=volumes.size()-1;i>=0;i--) {
                Volume v=volumes.get(i);
                if (upper>v.low && bottom<v.high) return v.block.defaultBlockState();
            }
            return y>=deck ? AIR.defaultBlockState() : null;
        }
    }
}
