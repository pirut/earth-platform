package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CitySource.Road;
import io.earthplatform.geography.globe.RotatingCache;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** V4 road grades. Fixed 128-block cores have a 192-block map halo; only terrain and
 * source geometry are read here, never another plan or a world/lighting lookup. */
final class CityRoadProfiles {
    private static final int CORE = 128, HALO = 192, WIDTH = 512, REACH = 128;
    static final double STEP = 8, JOIN = .8;
    private static final double GRADE = 1.0 / 8;
    private static final int[] SMOOTH_OFFSETS = {-8,8,-16,16,-24,24};
    private final CityPlan.Terrain terrain;
    private final RotatingCache<Long, Tile> tiles = new RotatingCache<>(64);
    private final ConcurrentHashMap<Long, CompletableFuture<Tile>> inflight = new ConcurrentHashMap<>();

    // Near and far roads use the same full-resolution ground in this generator.
    // Only raw pairs are shared across cores. Smoothing and water lifts stay local.
    private final RotatingCache<Long, Datum> ground = new RotatingCache<>(32768);
    private final ConcurrentHashMap<Long, CompletableFuture<Datum>> sampling = new ConcurrentHashMap<>();

    CityRoadProfiles(CityPlan.Terrain terrain) { this.terrain = terrain; }
    void shed() { tiles.shed(); ground.clear(); }

    /** The fallback exists for synthetic sources without surroundings, not for production IO. */
    Profile profile(Road road, double x, double z, CitySource.Features fallback) {
        return profile(road, x, z, fallback, terrain.overtureCities());
    }

    Profile profile(Road road, double x, double z, CitySource.Features fallback, boolean nearV5) {
        Tile tile = tileFor(x, z, fallback);
        Profile p = tile.sample(road, x, z, nearV5);
        if (p.segmentId < 0) return p;
        return tile.evidence(road, x, z, p, true, CityPlan.narrowFootway(road));
    }

    static boolean sameCore(int x, int z, int otherX, int otherZ) {
        return Math.floorDiv(x, CORE) == Math.floorDiv(otherX, CORE)
                && Math.floorDiv(z, CORE) == Math.floorDiv(otherZ, CORE);
    }

    // A curb tests the same source road at another block centre, possibly in a different core.
    OptionalInt projectedHeight(Road road, int x, int z, CitySource.Features fallback) {
        Tile tile = tileFor(x + .5, z + .5, fallback);
        Profile p = tile.segmentProfile(road, x + .5, z + .5, false);
        return p == null ? OptionalInt.empty() : OptionalInt.of(p.y);
    }

    private Tile tileFor(double x, double z, CitySource.Features fallback) {
        int gx = Math.floorDiv((int)Math.floor(x), CORE), gz = Math.floorDiv((int)Math.floor(z), CORE);
        long key = key(gx,gz);
        Tile tile = tiles.get(key);
        if (tile == null) tile = RotatingCache.singleFlight(inflight,key,() -> {
            Tile cached = tiles.get(key);
            if (cached != null) return cached;
            int x0 = gx*CORE-HALO, z0 = gz*CORE-HALO;
            CitySource.Features context = terrain.surroundings(x0,z0,WIDTH);
            // Inputs are terrain/source geometry only: no plan dependency or worker-pool task.
            Tile built = new Tile(context == null ? fallback : context, x0,z0);
            tiles.put(key,built);
            return built;
        });
        return tile;
    }

    // Segment IDs belong to one solved core. Layouts straddling a core boundary
    // use the eager per-sample API so a winner never refers to another tile.
    Sampler sampler(int x0, int z0) {
        if (Math.floorMod(x0, CORE) > CORE - 16 || Math.floorMod(z0, CORE) > CORE - 16) return null;
        return new Sampler();
    }

    /** Local to one full near V5 layout. An empty footprint never loads a tile. */
    final class Sampler {
        private Tile tile;

        Profile sample(Road road, double x, double z, CitySource.Features fallback) {
            if (tile == null) tile = tileFor(x, z, fallback);
            return tile.sample(road, x, z, true);
        }

        Profile evidence(Road road, double x, double z, Profile p, boolean needLower, boolean needHigher) {
            if (p.segmentId < 0 || !needLower && !needHigher && !tile.hasApproaches) return p;
            return tile.evidence(road, x, z, p, needLower, needHigher);
        }
    }

    // Only a deferred ground sample needs the winning ID. Never retain its tile or segment.
    record Profile(int y, boolean endcap, boolean approach, boolean lower, boolean higher, int segmentId) {
        Profile(int y, boolean endcap, boolean approach, boolean lower, boolean higher) {
            this(y, endcap, approach, lower, higher, -1);
        }
        Profile(int y, boolean endcap) { this(y, endcap, false, false, false); }
    }
    private static long key(int x,int z) { return ((long)x<<32) ^ (z&0xffffffffL); }
    private static boolean elevated(Road r) { return r.bridge() || r.layer()>0; }
    private static double length(Road r) { return Math.hypot(r.endX()-r.x(),r.endZ()-r.z()); }
    private static final Comparator<Road> GEOMETRY = Comparator.comparingInt(Road::layer)
            .thenComparingDouble(r -> Math.min(r.x(),r.endX()))
            .thenComparingDouble(r -> Math.min(r.z(),r.endZ()))
            .thenComparingDouble(r -> Math.max(r.x(),r.endX()))
            .thenComparingDouble(r -> Math.max(r.z(),r.endZ()))
            .thenComparing(Road::bridge).thenComparing(Road::kind);
    private static final Comparator<Road> ORDER = GEOMETRY.thenComparing(r -> String.valueOf(r.info()));
    private static final Comparator<Road> V5_ORDER = GEOMETRY.thenComparing(CityPlan.V5_ROAD_ORDER)
            .thenComparing(r -> String.valueOf(r.info()));

    private Datum probe(int x, int z) {
        long block = HashCommon.mix(key(x,z));
        Datum cached = ground.get(block);
        if (cached != null) return cached;
        // Terrain may wait for data. Never hold a cache lock across either read.
        return RotatingCache.singleFlight(sampling,block,() -> {
            Datum raced = ground.get(block);
            if (raced != null) return raced;
            Datum value = new Datum(terrain.land(x,z),terrain.water(x,z));
            ground.put(block,value);
            return value;
        });
    }

    private final class Tile {
        // Samples index the exact solved heights. No graph nodes survive construction.
        final double[] heights;
        final Map<Integer,List<Segment>> spatial = new HashMap<>();
        final Map<Long,List<Segment>> nearby = new HashMap<>();
        double boundSlack;
        boolean hasApproaches;

        Tile(CitySource.Features features,int x0,int z0) {
            List<Segment> segments = new ArrayList<>();
            List<Node> nodes = new ArrayList<>();
            Long2ObjectOpenHashMap<Node> buckets = new Long2ObjectOpenHashMap<>();
            // A solve still probes a block at most once if the shared cache rotates or sheds.
            Long2ObjectOpenHashMap<Datum> datums = new Long2ObjectOpenHashMap<>();
            boolean v5 = terrain.overtureCities();
            Comparator<Road> order = v5 ? V5_ORDER : ORDER;
            for (Road road : features.roads().stream().map(CityRoads::canonical).sorted(order).toList()) {
                Segment s = new Segment(road,x0,z0,segments.size());
                if (s.end-s.start > .001) segments.add(s);
            }
            // Index candidate pairs; dense city windows must not do a quadratic all-road scan.
            Long2ObjectOpenHashMap<List<Segment>> index = new Long2ObjectOpenHashMap<>();
            int[] seen = new int[segments.size()];
            for (Segment s : segments) {
                // A pair can share several bins. Split it once, keeping cuts sorted on each segment.
                int stamp=s.id+1;
                int ax=(int)Math.floor(s.x(s.start)/32), bx=(int)Math.floor(s.x(s.end)/32);
                int az=(int)Math.floor(s.z(s.start)/32), bz=(int)Math.floor(s.z(s.end)/32);
                for (int gz=Math.min(az,bz)-1;gz<=Math.max(az,bz)+1;gz++)
                    for (int gx=Math.min(ax,bx)-1;gx<=Math.max(ax,bx)+1;gx++) {
                        List<Segment> bin=index.get(key(gx,gz));
                        if (bin==null) continue;
                        for (int i=0;i<bin.size();i++) {
                            Segment other=bin.get(i);
                            if (seen[other.id]==stamp) continue;
                            seen[other.id]=stamp;
                            split(s,other,v5);
                        }
                    }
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
                    Node n=node(nodes,buckets,s.x(at),s.z(at),s.road.layer());
                    s.samples.add(new Sample(at,n.id));
                    // All cuts of one segment are visited together, even if several join this node.
                    if (n.segments.isEmpty() || n.segments.getLast()!=s) n.segments.add(s);
                    if (previous!=null && previous!=n) link(previous,n);
                    previous=n;
                }
                s.cuts.clear();
                spatial.computeIfAbsent(s.road.layer(),k->new ArrayList<>()).add(s);
                int ax=(int)Math.floor(s.x(s.start)/32), bx=(int)Math.floor(s.x(s.end)/32);
                int az=(int)Math.floor(s.z(s.start)/32), bz=(int)Math.floor(s.z(s.end)/32);
                // One-bin halo contains every segment within 32 blocks, in canonical order.
                for (int gz=Math.min(az,bz)-1;gz<=Math.max(az,bz)+1;gz++)
                    for (int gx=Math.min(ax,bx)-1;gx<=Math.max(ax,bx)+1;gx++)
                        nearby.computeIfAbsent(key(gx,gz),k->new ArrayList<>()).add(s);
            }
            // A change of layer is a connection only at actual shared mapped endpoints.
            // Interior crossings remain separate surfaces, including coincident stacked decks.
            for (Segment s : segments) for (Segment other : s.transitions) {
                for (Sample a : List.of(s.samples.getFirst(),s.samples.getLast()))
                    for (Sample b : List.of(other.samples.getFirst(),other.samples.getLast())) {
                        Node u=nodes.get(a.id),v=nodes.get(b.id);
                        if (Math.hypot(u.x-v.x,u.z-v.z)<=JOIN) link(u,v);
                    }
            }
            PriorityQueue<Visit> anchors=new PriorityQueue<>(Comparator.comparingDouble(Visit::distance));
            for (Segment s : segments) if (elevated(s.road)) for (boolean start : new boolean[]{true,false}) {
                Node n=nodes.get((start?s.samples.getFirst():s.samples.getLast()).id);
                if (abutment(s,start,n,datums)) {
                    n.anchor=0;anchors.add(new Visit(n,0));
                }
            }
            while(!anchors.isEmpty()) {
                Visit v=anchors.remove();if(v.distance>v.node.anchor)continue;
                for(Node next:v.node.neighbours) {
                    double d=v.distance+Math.hypot(next.x-v.node.x,next.z-v.node.z);
                    if(d<next.anchor) {next.anchor=d;anchors.add(new Visit(next,d));}
                }
            }
            // Every centre is needed for its water check. Read them first so overlapping
            // smoothing windows can use even the centres of nodes we haven't graded yet.
            int maxSegments=0;
            for (Node n : nodes) {
                cachedDatum(datums,n.x,n.z);
                maxSegments=Math.max(maxSegments,n.segments.size());
            }
            int[] values=new int[(1+SMOOTH_OFFSETS.length)*maxSegments];
            long[] pending=new long[SMOOTH_OFFSETS.length*maxSegments];
            for (Node n : nodes) {
                Datum ground=cachedDatum(datums,n.x,n.z);
                n.base=median(n,ground.surface(),datums,values,pending);
                double lift=0;
                for (Segment s : n.segments) if (elevated(s.road)) {
                    lift=Math.max(lift,Math.min(Math.max(1,s.road.layer())*6,n.anchor*GRADE));
                }
                n.required=n.base+lift;
                // Water is a surface datum, not the submerged elevation bed.
                if (ground.water>ground.land)
                    n.required=Math.max(n.required,ground.water+(lift>0?lift:1));
            }
            // Resolve lower layers first. Crossing constraints use the complete lower profile,
            // not raw terrain or the deck selected as the visible winner in one cell.
            heights=new double[nodes.size()];
            GradeSearch search=new GradeSearch(nodes.size());
            boolean changed=true;
            for (int layer : nodes.stream().map(n->n.layer).distinct().sorted().toList()) {
                if (changed) { bounds(nodes); changed=false; }
                for (Node n : nodes) if (n.layer==layer) grade(n,search);
                for (Node n : nodes) if (n.layer>layer) {
                    boolean upperElevated=n.segments.stream().anyMatch(s->elevated(s.road));
                    if (!upperElevated) continue;
                    for (Segment lower : candidates(n.x,n.z)) {
                        if (lower.road.layer()!=layer) continue;
                        double at=lower.project(n.x,n.z);
                        if (at<lower.start || at>lower.end || lower.distance(n.x,n.z)>lower.radius+1) continue;
                        if (merges(n,lower)) continue;
                        double required=Math.max(n.required,height(lower,at)+6);
                        if (required>n.required) { n.required=required; changed=true; }
                    }
                }
            }
            // Connections at a layer change also share the final approach grade.
            if (changed) bounds(nodes);
            // A solve is reusable until a crossing actually changes a requirement.
            for (Node n : nodes) grade(n,search);
            if (v5) protectApproaches(segments, nodes, search);
            for (Segment s : segments) s.transitions.clear();
        }

        // Reuse the solve's scratch for a single multi-source search. Only a bit on each
        // segment survives. Even a clipped transition still protects its direct approach.
        private void protectApproaches(List<Segment> segments, List<Node> nodes, GradeSearch search) {
            search.begin();
            boolean levelBridge = false;
            for (Segment s : segments) if (s.road.layer() == 0 && s.road.bridge()) {
                levelBridge = true;
                break;
            }
            for (Segment s : segments) {
                if (s.road.layer() != 0 || elevated(s.road)) continue;
                for (Segment other : s.transitions) if (elevated(other.road)) s.approach = true;
                if (s.road.info() != null && s.road.info().ramp()) s.approach = true;
                if (levelBridge || !s.transitions.isEmpty()) seedApproaches(s, nodes, search);
                hasApproaches |= s.approach;
            }
            while (!search.queue.isEmpty()) {
                Visit v = search.queue.remove();
                Node n = v.node;
                if (v.distance > search.distance[n.id] || !unbranched(n)) continue;
                for (Segment s : n.segments) if (!elevated(s.road)) s.approach = true;
                for (Node next : n.neighbours) advance(search, n, next, v.distance);
            }
        }

        private void seedApproaches(Segment s, List<Node> nodes, GradeSearch search) {
            Node previous = null;
            boolean seeded = false;
            for (Sample sample : s.samples) {
                Node n = nodes.get(sample.id);
                if (n == previous) continue;
                // A joint can have any degree. Charge the first edge in either
                // direction on this segment, never a different arm of the joint.
                if (seeded) advance(search, previous, n, 0);
                seeded = seed(s, n);
                if (seeded && previous != null) advance(search, n, previous, 0);
                previous = n;
            }
        }

        private boolean seed(Segment ground, Node n) {
            for (Segment s : n.segments) if (s.road.bridge()) {
                if (s.driving == ground.driving) {
                    ground.approach = true;
                    return true;
                }
                if (s.endsAt(n) && ground.endsAt(n)) ground.approach = true;
            }
            if (!ground.endsAt(n) || ground.transitions.isEmpty()) return false;
            for (Node next : n.neighbours) if (next.layer != 0)
                for (Segment s : next.segments)
                    if (s.driving == ground.driving && elevated(s.road) && ground.transitions.contains(s))
                        return true;
            return false;
        }

        private boolean unbranched(Node n) {
            Segment first = null;
            for (Segment s : n.segments) if (!elevated(s.road)) {
                if (first != null && first.driving != s.driving) return false;
                first = s;
            }
            return first != null;
        }

        private void advance(GradeSearch search, Node from, Node to, double distance) {
            if (to.layer != 0 || to.neighbours.size() != 2) return;
            double d = distance + Math.hypot(to.x - from.x, to.z - from.z);
            if (d <= REACH && (search.seen[to.id] != search.epoch || d < search.distance[to.id]))
                search.offer(to, d);
        }

        private List<Segment> candidates(double x,double z) {
            return nearby.getOrDefault(key((int)Math.floor(x/32),(int)Math.floor(z/32)),List.of());
        }

        private int median(Node n,int centre,Long2ObjectOpenHashMap<Datum> datums,int[] values,long[] pending) {
            // Keep one centre vote per segment, even where several samples floor to the same block.
            int centres=n.segments.size(), known=centres, missing=0;
            for (Segment s : n.segments) for (int d : SMOOTH_OFFSETS) {
                long block=key((int)Math.floor(n.x+d*s.dx),(int)Math.floor(n.z+d*s.dz));
                Datum value=datums.get(block);
                if (value==null) pending[missing++]=block;
                else values[known++]=value.surface();
            }
            // Upper median at zero-based rank k needs k+1 values <= centre and
            // total-k values >= centre. Unread samples cannot undo either bound.
            int total=known+missing, middle=total/2;
            int atMost=centres, atLeast=centres;
            for (int i=centres;i<total;i++) {
                if (i>=known) values[i]=cachedDatum(datums,pending[i-known]).surface();
                if (values[i]<=centre) atMost++;
                if (values[i]>=centre) atLeast++;
                if (atMost>middle && atLeast>=total-middle) return centre;
            }
            Arrays.fill(values,0,centres,centre);
            Arrays.sort(values,0,total);
            return values[middle];
        }

        private Datum cachedDatum(Long2ObjectOpenHashMap<Datum> cache,double x,double z) {
            return cachedDatum(cache,key((int)Math.floor(x),(int)Math.floor(z)));
        }

        private Datum cachedDatum(Long2ObjectOpenHashMap<Datum> cache,long block) {
            Datum value=cache.get(block);
            if (value==null) {
                value=probe((int)(block>>32),(int)block);
                cache.put(block,value);
            }
            return value;
        }

        /** Unbounded cones are an upper bound on the 128-block solve. Flat and already
         * traversable streets need no per-origin traversal. This never substitutes an
         * unbounded grade for the bounded rule. */
        private void bounds(List<Node> nodes) {
            PriorityQueue<Bound> queue=new PriorityQueue<>(Comparator.comparingDouble(Bound::value).reversed());
            for (Node n : nodes) {
                n.bound=n.required; n.solved=false;
            }
            for (Node n : nodes) for (Node next : n.neighbours)
                if (n.required-Math.hypot(next.x-n.x,next.z-n.z)*GRADE>next.required) {
                    queue.add(new Bound(n,n.required)); break;
                }
            // An exact component maximum also proves the common flat-network shortcut,
            // without relying on floating-point equality in propagated bounds.
            boolean[] assigned=new boolean[nodes.size()];
            List<Node> component=new ArrayList<>();
            double magnitude=WIDTH;
            for (Node n : nodes) magnitude=Math.max(magnitude,Math.abs(n.required));
            // Covers roundoff along any simple graph path, including large terrain datums.
            boundSlack=Math.ulp(magnitude)*Math.max(1,nodes.size())*16;
            for (Node root : nodes) if (!assigned[root.id]) {
                assigned[root.id]=true; component.clear(); component.add(root);
                double maximum=root.required;
                for (int i=0;i<component.size();i++) {
                    Node n=component.get(i); maximum=Math.max(maximum,n.required);
                    for (Node next : n.neighbours) if (!assigned[next.id]) {
                        assigned[next.id]=true; component.add(next);
                    }
                }
                for (Node n : component) n.maximum=maximum;
            }
            while (!queue.isEmpty()) {
                Bound v=queue.remove();
                if (v.value<v.node.bound) continue;
                for (Node next : v.node.neighbours) {
                    double value=v.value-Math.hypot(next.x-v.node.x,next.z-v.node.z)*GRADE;
                    if (value>next.bound) { next.bound=value; queue.add(new Bound(next,value)); }
                }
            }
        }

        private boolean merges(Node n,Segment lower) {
            // At a real layer transition the clearance tapers toward the shared endpoint.
            for (Segment upper : n.segments) if (upper.transitions.contains(lower)) return true;
            return false;
        }

        private boolean abutment(Segment s,boolean start,Node n,Long2ObjectOpenHashMap<Datum> datums) {
            if (start?s.start>0:s.end<s.length) return false; // query clipping is never an abutment
            if ((start?s.road.before():s.road.after())>.01) return false;
            double outwardX=start?-s.dx:s.dx,outwardZ=start?-s.dz:s.dz;
            for(Segment other:n.segments) if(other!=s && elevated(other.road))
                for(double at:new double[]{other.start,other.end})
                    if((other.x(at)-n.x)*outwardX+(other.z(at)-n.z)*outwardZ>JOIN) return false;
            if (!s.transitions.isEmpty()) return false;
            Datum d=cachedDatum(datums,n.x,n.z);
            return d.land>=d.water;
        }

        private void grade(Node origin,GradeSearch search) {
            if (origin.solved) return;
            double result=origin.required;
            if (origin.maximum>result) {
                search.begin();
                search.offer(origin,0);
                while (!search.queue.isEmpty()) {
                    Visit v=search.queue.remove();
                    if (v.distance>search.distance[v.node.id]) continue;
                    result=Math.max(result,v.node.required-v.distance*GRADE);
                    // Conservatively allow rounding noise in the shared upper bound.
                    if (v.node.bound-v.distance*GRADE+boundSlack<result) continue;
                    for (Node next : v.node.neighbours) {
                        double d=v.distance+Math.hypot(next.x-v.node.x,next.z-v.node.z);
                        if (d<=REACH && next.bound-d*GRADE+boundSlack>=result
                                && (search.seen[next.id]!=search.epoch || d<search.distance[next.id]))
                            search.offer(next,d);
                    }
                }
            }
            heights[origin.id]=result; origin.solved=true;
        }

        Profile sample(Road road,double x,double z,boolean nearV5) {
            Profile p = segmentProfile(road, x, z, nearV5);
            return p == null ? new Profile(datum(x,z),true,nearV5,false,false) : p;
        }

        private Profile segmentProfile(Road road, double x, double z, boolean nearV5) {
            double len=length(road),ux=(road.endX()-road.x())/len,uz=(road.endZ()-road.z())/len;
            double projection=(x-road.x())*ux+(z-road.z())*uz;
            double px=road.x()+Math.clamp(projection,0,len)*ux,pz=road.z()+Math.clamp(projection,0,len)*uz;
            Segment best=null;double distance=Double.POSITIVE_INFINITY;
            List<Segment> local=candidates(px,pz);
            for (int pass=0;pass<2;pass++) {
                for (Segment s : pass==0?local:spatial.getOrDefault(road.layer(),List.of())) {
                    if (s.road.layer()!=road.layer() || elevated(s.road)!=elevated(road)) continue;
                    // Keep a crossing road's grade off this cross section.
                    if (Math.abs((road.endX()-road.x())*s.dx+(road.endZ()-road.z())*s.dz)<len*.8) continue;
                    double d=s.distance(px,pz);
                    if (d<distance || d==distance && (best==null || s.id<best.id)) { best=s;distance=d; }
                }
                // A farther segment cannot beat a result within the index halo.
                if (distance<=32) break;
            }
            if (best==null) return null;
            double at=best.project(px,pz);
            int y = (int)Math.round(height(best,Math.clamp(at,best.start,best.end)));
            boolean endcap = projection < 0 || projection > len;
            if (!nearV5 || elevated(road) || road.layer() != 0) return new Profile(y, endcap);
            if (best.approach) return new Profile(y, endcap, true, false, false);
            return new Profile(y, endcap, false, false, false, best.id);
        }

        Profile evidence(Road road, double x, double z, Profile p, boolean needLower, boolean needHigher) {
            // An overlapping copy can win the grade tie. Protect the exact source too.
            // Grade evidence uses the block centre, not the projection on the winner.
            boolean lower = false, higher = false;
            for (Segment s : candidates(x,z)) {
                if (s.id == p.segmentId || elevated(s.road)) continue;
                if (s.approach && s.road.equals(road)) return new Profile(p.y, p.endcap, true, false, false);
                if ((!needLower || lower) && (!needHigher || higher)) {
                    if (!hasApproaches) break;
                    continue;
                }
                if (s.distance(x,z) > s.radius + 4) continue;
                long other = Math.round(height(s, Math.clamp(s.project(x,z), s.start, s.end)));
                lower |= needLower && other <= (long)p.y - 2;
                higher |= needHigher && other >= (long)p.y + 2;
            }
            return new Profile(p.y, p.endcap, false, lower, higher);
        }

        private double height(Segment s,double at) {
            int lo=0,hi=s.samples.size()-1;
            while (hi-lo>1) { int mid=(lo+hi)>>>1;if(s.samples.get(mid).at<=at) lo=mid;else hi=mid; }
            Sample a=s.samples.get(lo),b=s.samples.get(hi);
            if (b.at==a.at) return heights[a.id];
            return heights[a.id]+(heights[b.id]-heights[a.id])*Math.clamp((at-a.at)/(b.at-a.at),0,1);
        }

        private Node node(List<Node> nodes,Long2ObjectOpenHashMap<Node> buckets,double x,double z,int layer) {
            int gx=(int)Math.floor(x/JOIN),gz=(int)Math.floor(z/JOIN);
            Node best=null;
            for(int dz=-1;dz<=1;dz++)for(int dx=-1;dx<=1;dx++)
                for(Node n=buckets.get(key(gx+dx,gz+dz));n!=null;n=n.nextInBucket)
                    if(n.layer==layer && Math.hypot(n.x-x,n.z-z)<=JOIN && (best==null || n.id<best.id)) best=n;
            if(best!=null)return best;
            Node n=new Node(nodes.size(),x,z,layer);nodes.add(n);
            n.nextInBucket=buckets.put(key(gx,gz),n);
            return n;
        }
        private void split(Segment a,Segment b,boolean v5) {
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
                if (v5) {
                    if (CityRoads.joinedEndpoints(a.road,b.road)) {
                        a.transitions.add(b);b.transitions.add(a);
                    }
                    return;
                }
                for(int i=0;i<2;i++)for(int j=0;j<2;j++) {
                    double t=i==0?0:a.length,u=j==0?0:b.length;
                    if(Math.hypot(a.x(t)-b.x(u),a.z(t)-b.z(u))<=JOIN) {
                        a.transitions.add(b);b.transitions.add(a);
                    }
                }
                return;
            }
            cut(b,a.x(a.start),a.z(a.start));
            cut(b,a.x(a.end),a.z(a.end));
            cut(a,b.x(b.start),b.z(b.start));
            cut(a,b.x(b.end),b.z(b.end));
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
        Node nextInBucket;
        final List<Node> neighbours=new ArrayList<>(2);
        final List<Segment> segments=new ArrayList<>(1);
        double base,required,bound,maximum,anchor=Double.POSITIVE_INFINITY;
        boolean solved;
        Node(int id,double x,double z,int layer){this.id=id;this.x=x;this.z=z;this.layer=layer;}
    }
    private record Datum(int land,int water) { int surface() { return Math.max(land,water); } }
    private record Bound(Node node,double value) {}
    /** Scratch belongs to a single constructor, never to concurrent readers of the tile. */
    private static final class GradeSearch {
        final double[] distance;
        final int[] seen;
        final PriorityQueue<Visit> queue=new PriorityQueue<>(Comparator.comparingDouble(Visit::distance));
        int epoch;
        GradeSearch(int size) { distance=new double[size]; seen=new int[size]; }
        void begin() { queue.clear(); if (++epoch==0) { Arrays.fill(seen,0); epoch=1; } }
        void offer(Node node,double d) {
            seen[node.id]=epoch; distance[node.id]=d; queue.add(new Visit(node,d));
        }
    }
    private record Visit(Node node,double distance) {}
    private record Sample(double at,int id) {}
    private final class Segment {
        final Road road;final int id;final double length,dx,dz,start,end,radius;
        final TreeSet<Double> cuts=new TreeSet<>();final List<Sample> samples=new ArrayList<>();
        final boolean driving;
        boolean approach;
        boolean endsAt(Node n) { return samples.getFirst().id == n.id || samples.getLast().id == n.id; }
        final Set<Segment> transitions=new HashSet<>();
        Segment(Road road,int x0,int z0,int id) {
            int rank = CityPlan.rank(road.kind());
            driving = rank >= 2;
            this.road=road;this.id=id;length=length(road);
            dx=(road.endX()-road.x())/Math.max(.001,length);dz=(road.endZ()-road.z())/Math.max(.001,length);
            double lo=0,hi=length;
            for(int axis=0;axis<2;axis++) {
                double origin=axis==0?road.x():road.z(),dir=axis==0?dx:dz,min=axis==0?x0:z0;
                if(Math.abs(dir)<1e-12) {if(origin<min || origin>min+WIDTH)hi=-1;continue;}
                double a=(min-origin)/dir,b=(min+WIDTH-origin)/dir;
                lo=Math.max(lo,Math.min(a,b));hi=Math.min(hi,Math.max(a,b));
            }
            start=lo;end=hi;cuts.add(lo);cuts.add(hi);
            double scale = terrain.scale((int)x((lo+hi)/2),(int)z((lo+hi)/2));
            radius = CityRoads.design(road, rank, scale, terrain.overtureCities()).radius;
        }
        double x(double at){return road.x()+at*dx;}double z(double at){return road.z()+at*dz;}
        double project(double x,double z){return (x-road.x())*dx+(z-road.z())*dz;}
        double distance(double x,double z){double at=Math.clamp(project(x,z),start,end);return Math.hypot(x-x(at),z-z(at));}
    }
}
