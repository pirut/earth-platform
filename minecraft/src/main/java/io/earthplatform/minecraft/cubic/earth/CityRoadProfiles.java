package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.RotatingCache;
import java.util.*;

/** V4 road grades. Fixed 128-block cores have a 192-block map halo; only terrain and
 * source geometry are read here, never another plan or a world/lighting lookup. */
final class CityRoadProfiles {
    private static final int CORE = 128, HALO = 192, WIDTH = 512, REACH = 128;
    private static final double STEP = 8, GRADE = 1.0 / 8, JOIN = .8;
    private final CityPlan.Terrain terrain;
    private final RotatingCache<Long, Tile> tiles = new RotatingCache<>(64);

    CityRoadProfiles(CityPlan.Terrain terrain) { this.terrain = terrain; }
    void shed() { tiles.shed(); }

    /** The fallback exists for synthetic sources without surroundings, not for production IO. */
    Profile profile(Road road, double x, double z, CitySource.Features fallback) {
        int gx = Math.floorDiv((int)Math.floor(x), CORE), gz = Math.floorDiv((int)Math.floor(z), CORE);
        long key = key(gx,gz);
        Tile tile = tiles.get(key);
        if (tile == null) {
            int x0 = gx*CORE-HALO, z0 = gz*CORE-HALO;
            CitySource.Features context = terrain.surroundings(x0,z0,WIDTH);
            tile = new Tile(context == null ? fallback : context, x0,z0);
            // No single-flight wait: a worker can construct the same immutable input concurrently.
            Tile raced = tiles.putIfAbsent(key,tile);
            if (raced != null) tile = raced;
        }
        return tile.sample(road,x,z);
    }

    record Profile(int y, boolean endcap) {}
    private static long key(int x,int z) { return ((long)x<<32) ^ (z&0xffffffffL); }
    private static boolean elevated(Road r) { return r.bridge() || r.layer()>0; }
    private static double length(Road r) { return Math.hypot(r.endX()-r.x(),r.endZ()-r.z()); }
    private static final Comparator<Road> ORDER = Comparator.comparingInt(Road::layer)
            .thenComparingDouble(r -> Math.min(r.x(),r.endX()))
            .thenComparingDouble(r -> Math.min(r.z(),r.endZ()))
            .thenComparingDouble(r -> Math.max(r.x(),r.endX()))
            .thenComparingDouble(r -> Math.max(r.z(),r.endZ()))
            .thenComparing(Road::bridge).thenComparing(Road::kind)
            .thenComparing(r -> String.valueOf(r.info()));

    private final class Tile {
        final List<Segment> segments = new ArrayList<>();
        final List<Node> nodes = new ArrayList<>();
        final Map<Long,List<Node>> buckets = new HashMap<>();
        final Map<Integer,List<Segment>> spatial = new HashMap<>();
        final int x0,z0;

        Tile(CitySource.Features features,int x0,int z0) {
            this.x0=x0; this.z0=z0;
            for (Road road : features.roads().stream().map(CityRoads::canonical).sorted(ORDER).toList()) {
                Segment s = new Segment(road,x0,z0);
                if (s.end-s.start > .001) segments.add(s);
            }
            // Index candidate pairs; dense city windows must not do a quadratic all-road scan.
            Map<Long,List<Segment>> index = new HashMap<>();
            for (Segment s : segments) {
                Set<Segment> nearby = new HashSet<>();
                int ax=(int)Math.floor(s.x(s.start)/32), bx=(int)Math.floor(s.x(s.end)/32);
                int az=(int)Math.floor(s.z(s.start)/32), bz=(int)Math.floor(s.z(s.end)/32);
                for (int gz=Math.min(az,bz)-1;gz<=Math.max(az,bz)+1;gz++)
                    for (int gx=Math.min(ax,bx)-1;gx<=Math.max(ax,bx)+1;gx++) {
                        List<Segment> bin=index.get(key(gx,gz));
                        if (bin!=null) nearby.addAll(bin);
                    }
                for (Segment other : nearby) split(s,other);
                for (int gz=Math.min(az,bz);gz<=Math.max(az,bz);gz++)
                    for (int gx=Math.min(ax,bx);gx<=Math.max(ax,bx);gx++)
                        index.computeIfAbsent(key(gx,gz),k->new ArrayList<>()).add(s);
            }
            for (Segment s : segments) {
                double dominant = Math.abs(s.dx)>=Math.abs(s.dz)?s.dx:s.dz;
                double origin = Math.abs(s.dx)>=Math.abs(s.dz)?s.road.x():s.road.z();
                double a=origin+s.start*dominant, b=origin+s.end*dominant;
                for (double at=Math.ceil(Math.min(a,b)/STEP)*STEP;at<Math.max(a,b);at+=STEP)
                    s.cuts.add((at-origin)/dominant);
                Node previous=null;
                for (double at : s.cuts) {
                    Node n=node(s.x(at),s.z(at),s.road.layer());
                    s.samples.add(new Sample(at,n));
                    n.segments.add(s);
                    if (previous!=null && previous!=n) link(previous,n);
                    previous=n;
                }
                spatial.computeIfAbsent(s.road.layer(),k->new ArrayList<>()).add(s);
            }
            // A change of layer is a connection only at actual shared mapped endpoints.
            // Interior crossings remain separate surfaces, including coincident stacked decks.
            for (Segment s : segments) for (Segment other : s.transitions) {
                for (Sample a : List.of(s.samples.getFirst(),s.samples.getLast()))
                    for (Sample b : List.of(other.samples.getFirst(),other.samples.getLast()))
                        if (Math.hypot(a.node.x-b.node.x,a.node.z-b.node.z)<=JOIN) link(a.node,b.node);
            }
            PriorityQueue<Visit> anchors=new PriorityQueue<>(Comparator.comparingDouble(Visit::distance));
            for (Segment s : segments) if (elevated(s.road)) for (boolean start : new boolean[]{true,false})
                if (abutment(s,start)) {
                    Node n=(start?s.samples.getFirst():s.samples.getLast()).node;
                    n.anchor=0;anchors.add(new Visit(n,0));
                }
            while(!anchors.isEmpty()) {
                Visit v=anchors.remove();if(v.distance>v.node.anchor)continue;
                for(Node next:v.node.neighbours) {
                    double d=v.distance+Math.hypot(next.x-v.node.x,next.z-v.node.z);
                    if(d<next.anchor) {next.anchor=d;anchors.add(new Visit(next,d));}
                }
            }
            for (Node n : nodes) {
                List<Integer> smooth = new ArrayList<>();
                for (Segment s : n.segments) for (int d=-24;d<=24;d+=8)
                    smooth.add(datum(n.x+d*s.dx,n.z+d*s.dz));
                smooth.sort(Integer::compare);
                n.base=smooth.get(smooth.size()/2);
                double lift=0;
                for (Segment s : n.segments) if (elevated(s.road)) {
                    lift=Math.max(lift,Math.min(Math.max(1,s.road.layer())*6,n.anchor*GRADE));
                }
                n.required=n.base+lift;
                // Water is a surface datum, not the submerged elevation bed.
                int water=terrain.water((int)Math.floor(n.x),(int)Math.floor(n.z));
                if (water>terrain.land((int)Math.floor(n.x),(int)Math.floor(n.z)))
                    n.required=Math.max(n.required,water+(lift>0?lift:1));
            }
            // Resolve lower layers first. Crossing constraints use the complete lower profile,
            // not raw terrain or the deck selected as the visible winner in one cell.
            for (int layer : nodes.stream().map(n->n.layer).distinct().sorted().toList()) {
                for (Node n : nodes) if (n.layer==layer) n.y=grade(n);
                for (Node n : nodes) if (n.layer>layer) {
                    for (Segment lower : spatial.getOrDefault(layer,List.of())) {
                        double at=lower.project(n.x,n.z);
                        if (at<lower.start || at>lower.end || lower.distance(n.x,n.z)>lower.radius+1) continue;
                        boolean upperElevated=n.segments.stream().anyMatch(s->elevated(s.road));
                        if (!upperElevated || merges(n,lower)) continue;
                        n.required=Math.max(n.required,height(lower,at)+6);
                    }
                }
            }
            // Connections at a layer change also share the final approach grade.
            for (Node n : nodes) n.y=grade(n);
        }

        private boolean merges(Node n,Segment lower) {
            // At a real layer transition the clearance tapers toward the shared endpoint.
            for (Segment upper : n.segments) if (upper.transitions.contains(lower)) return true;
            return false;
        }

        private boolean abutment(Segment s,boolean start) {
            if (start?s.start>0:s.end<s.length) return false; // query clipping is never an abutment
            if ((start?s.road.before():s.road.after())>.01) return false;
            Sample sample=start?s.samples.getFirst():s.samples.getLast();
            Node n=sample.node;
            double outwardX=start?-s.dx:s.dx,outwardZ=start?-s.dz:s.dz;
            for(Segment other:n.segments) if(other!=s && elevated(other.road))
                for(double at:new double[]{other.start,other.end})
                    if((other.x(at)-n.x)*outwardX+(other.z(at)-n.z)*outwardZ>JOIN) return false;
            if (!s.transitions.isEmpty()) return false;
            return terrain.land((int)Math.floor(n.x),(int)Math.floor(n.z))
                    >=terrain.water((int)Math.floor(n.x),(int)Math.floor(n.z));
        }

        private double grade(Node origin) {
            double result=origin.required;
            PriorityQueue<Visit> queue=new PriorityQueue<>(Comparator.comparingDouble(Visit::distance));
            Map<Node,Double> seen=new HashMap<>();
            queue.add(new Visit(origin,0));seen.put(origin,0.0);
            while (!queue.isEmpty()) {
                Visit v=queue.remove();
                if (v.distance>seen.get(v.node)) continue;
                result=Math.max(result,v.node.required-v.distance*GRADE);
                for (Node next : v.node.neighbours) {
                    double d=v.distance+Math.hypot(next.x-v.node.x,next.z-v.node.z);
                    if (d<=REACH && d<seen.getOrDefault(next,Double.POSITIVE_INFINITY)) {
                        seen.put(next,d);queue.add(new Visit(next,d));
                    }
                }
            }
            return result;
        }

        Profile sample(Road road,double x,double z) {
            double len=length(road),ux=(road.endX()-road.x())/len,uz=(road.endZ()-road.z())/len;
            double projection=(x-road.x())*ux+(z-road.z())*uz;
            double px=road.x()+Math.clamp(projection,0,len)*ux,pz=road.z()+Math.clamp(projection,0,len)*uz;
            Segment best=null;double distance=Double.POSITIVE_INFINITY;
            for (Segment s : spatial.getOrDefault(road.layer(),List.of())) {
                if (elevated(s.road)!=elevated(road)) continue;
                // Keep a crossing road's grade off this cross section.
                if (Math.abs((road.endX()-road.x())*s.dx+(road.endZ()-road.z())*s.dz)<len*.8) continue;
                double d=s.distance(px,pz);
                if (d<distance) { best=s;distance=d; }
            }
            if (best==null) return new Profile(datum(x,z),true);
            double at=best.project(px,pz);
            return new Profile((int)Math.round(height(best,Math.clamp(at,best.start,best.end))),projection<0 || projection>len);
        }

        private double height(Segment s,double at) {
            int lo=0,hi=s.samples.size()-1;
            while (hi-lo>1) { int mid=(lo+hi)>>>1;if(s.samples.get(mid).at<=at) lo=mid;else hi=mid; }
            Sample a=s.samples.get(lo),b=s.samples.get(hi);
            if (b.at==a.at) return a.node.y;
            return a.node.y+(b.node.y-a.node.y)*Math.clamp((at-a.at)/(b.at-a.at),0,1);
        }

        private Node node(double x,double z,int layer) {
            int gx=(int)Math.floor(x/JOIN),gz=(int)Math.floor(z/JOIN);
            Node best=null;
            for(int dz=-1;dz<=1;dz++)for(int dx=-1;dx<=1;dx++)
                for(Node n:buckets.getOrDefault(key(gx+dx,gz+dz),List.of()))
                    if(n.layer==layer && Math.hypot(n.x-x,n.z-z)<=JOIN && (best==null || n.id<best.id)) best=n;
            if(best!=null)return best;
            Node n=new Node(nodes.size(),x,z,layer);nodes.add(n);
            buckets.computeIfAbsent(key(gx,gz),k->new ArrayList<>()).add(n);return n;
        }
        private void split(Segment a,Segment b) {
            double dot=Math.abs(a.dx*b.dx+a.dz*b.dz);
            if(a.road.layer()!=b.road.layer()) {
                double det=a.dx*b.dz-a.dz*b.dx;
                if(Math.abs(det)>1e-8) {
                    double x=b.road.x()-a.road.x(),z=b.road.z()-a.road.z();
                    double t=(x*b.dz-z*b.dx)/det,u=(x*a.dz-z*a.dx)/det;
                    // Split both profiles at a crossing, but do not connect their travel graphs.
                    if(t>=a.start && t<=a.end && u>=b.start && u<=b.end) {a.cuts.add(t);b.cuts.add(u);}
                }
                boolean ramp=a.road.info()!=null && a.road.info().ramp() || b.road.info()!=null && b.road.info().ramp();
                if(dot<.7 && !ramp)return;
                for(double t:new double[]{0,a.length})for(double u:new double[]{0,b.length})
                    if(Math.hypot(a.x(t)-b.x(u),a.z(t)-b.z(u))<=JOIN) {
                        a.transitions.add(b);b.transitions.add(a);
                    }
                return;
            }
            for(double t:new double[]{a.start,a.end})cut(b,a.x(t),a.z(t));
            for(double t:new double[]{b.start,b.end})cut(a,b.x(t),b.z(t));
            double det=a.dx*b.dz-a.dz*b.dx;
            if(Math.abs(det)<1e-8)return;
            double x=b.road.x()-a.road.x(),z=b.road.z()-a.road.z();
            double t=(x*b.dz-z*b.dx)/det,u=(x*a.dz-z*a.dx)/det;
            if(t>=a.start && t<=a.end && u>=b.start && u<=b.end) {a.cuts.add(t);b.cuts.add(u);}
        }
        private void cut(Segment s,double x,double z) {
            double at=s.project(x,z);
            if(at>=s.start && at<=s.end && s.distance(x,z)<=JOIN)s.cuts.add(at);
        }
    }

    private int datum(double x,double z) {
        int ix=(int)Math.floor(x),iz=(int)Math.floor(z);
        return Math.max(terrain.land(ix,iz),terrain.water(ix,iz));
    }
    private static void link(Node a,Node b) {
        if(a!=b) {if(!a.neighbours.contains(b))a.neighbours.add(b);if(!b.neighbours.contains(a))b.neighbours.add(a);}
    }
    private static final class Node {
        final int id,layer;final double x,z;
        final List<Node> neighbours=new ArrayList<>();final Set<Segment> segments=new LinkedHashSet<>();
        double base,required,y,anchor=Double.POSITIVE_INFINITY;
        Node(int id,double x,double z,int layer){this.id=id;this.x=x;this.z=z;this.layer=layer;}
    }
    private record Visit(Node node,double distance) {}
    private record Sample(double at,Node node) {}
    private final class Segment {
        final Road road;final double length,dx,dz,start,end,radius;
        final TreeSet<Double> cuts=new TreeSet<>();final List<Sample> samples=new ArrayList<>();
        final Set<Segment> transitions=new HashSet<>();
        Segment(Road road,int x0,int z0) {
            this.road=road;length=length(road);
            dx=(road.endX()-road.x())/Math.max(.001,length);dz=(road.endZ()-road.z())/Math.max(.001,length);
            double lo=0,hi=length;
            for(int axis=0;axis<2;axis++) {
                double origin=axis==0?road.x():road.z(),dir=axis==0?dx:dz,min=axis==0?x0:z0;
                if(Math.abs(dir)<1e-12) {if(origin<min || origin>min+WIDTH)hi=-1;continue;}
                double a=(min-origin)/dir,b=(min+WIDTH-origin)/dir;
                lo=Math.max(lo,Math.min(a,b));hi=Math.min(hi,Math.max(a,b));
            }
            start=lo;end=hi;cuts.add(lo);cuts.add(hi);
            radius=CityRoads.design(road,CityPlan.rank(road.kind()),terrain.scale((int)x((lo+hi)/2),(int)z((lo+hi)/2))).radius;
        }
        double x(double at){return road.x()+at*dx;}double z(double at){return road.z()+at*dz;}
        double project(double x,double z){return (x-road.x())*dx+(z-road.z())*dz;}
        double distance(double x,double z){double at=Math.clamp(project(x,z),start,end);return Math.hypot(x-x(at),z-z(at));}
    }
}
