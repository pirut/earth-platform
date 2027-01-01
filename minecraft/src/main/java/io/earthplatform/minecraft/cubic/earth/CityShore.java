package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.globe.CitySource;
import io.earthplatform.geography.globe.CityWaterfront;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import static io.earthplatform.geography.globe.CityWaterfront.OCEAN;
import static io.earthplatform.geography.globe.CityWaterfront.LAKE;
import static io.earthplatform.geography.globe.CityWaterfront.PIER;
import static io.earthplatform.geography.globe.CityWaterfront.GRASS;
import static io.earthplatform.geography.globe.CityWaterfront.SAND;
import static io.earthplatform.geography.globe.CityWaterfront.POOL;
import static io.earthplatform.geography.globe.CityWaterfront.PITCH;
import static io.earthplatform.geography.globe.CityWaterfront.PARKING;
import static net.minecraft.world.level.block.Blocks.*;

/** Mapped urban ground and water, shared by near cubes and the first four zoom levels. */
final class CityShore {
    private static final int SEA = EarthGenerator.SEA;
    private static final int MANAGED = GRASS | POOL | PITCH | PARKING;
    private static final int PALM_SPACING = 20;
    private static final BlockState FROND = JUNGLE_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);

    /** Optional evidence from the existing land-cover source, sampled once per context window. */
    interface Urban {
        boolean builtUp(int x,int z);
        /** Whether harbours have stone quays and one even depth: worlds pinned to shore v2. */
        default boolean harbours() { return false; }
        /** In such worlds, whether water is joined by water to the sea. */
        default boolean harbour(int x,int z) { return harbours(); }
        /** In such worlds, whether the land cover has bare ground: at the water's edge a beach, of sand or of pebbles. */
        default boolean bare(int x,int z) { return false; }
        /** Whether what ends at the water here is walled in gray stone in every world, as the grounds of a landmark are. */
        default boolean walled(int x,int z) { return false; }
        /** False only where a square this wide has no {@link #bare} ground at all. */
        default boolean mayHaveBare(int x0,int z0,int width) { return true; }
        /** {@link Town} for a square of 128 blocks, kept by whoever makes many chunks. */
        default Town town(int x,int z,CitySource.Features central) { return new Town(x,z,central); }
    }

    private CityShore() {}

    /** Null means no changes. Coordinates and mask samples always refer to world block centres. */
    static Column[] plan(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features) {
        return plan(x0, z0, step, terrain, features, -1);
    }

    /** Keep chunk-wide ocean and development evidence even when only one cell is needed. */
    static Column[] plan(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features, int target) {
        return plan(prepare(x0, z0, step, terrain, features), target);
    }

    /** Immutable chunk evidence plus private, lazily sampled palm roots. Owned by one job only. */
    static final class Input {
        private final int x0, z0, step;
        private final CityPlan.Terrain terrain;
        private final CityWaterfront map, rootMap;
        private final int[] flags;
        private final boolean[] candidate;
        private final Development developed;
        private final WaterEvidence waterEvidence;
        private final Palms palms;
        /** Null in worlds without {@link Urban#harbours}. Which cells are water at the sea's level, and the town round them. */
        private final boolean[] basin;
        private final Town town;
        private final boolean harbours;
        /** Whether the land cover may have bare ground within 48 blocks. */
        private final boolean bare;

        private Input(int x0, int z0, int step, CityPlan.Terrain terrain, CityWaterfront map,
                      CityWaterfront rootMap, int[] flags, boolean[] candidate,
                      Development developed, WaterEvidence waterEvidence, boolean[] basin, Town town, boolean harbours) {
            this.x0=x0; this.z0=z0; this.step=step; this.terrain=terrain;
            this.map=map; this.rootMap=rootMap; this.flags=flags; this.candidate=candidate;
            this.developed=developed; this.waterEvidence=waterEvidence;
            this.basin=basin; this.town=town; this.harbours=harbours;
            bare = basin != null && ((Urban) terrain).mayHaveBare(x0-48,z0-48,16*step+96);
            palms = new Palms(terrain,rootMap,developed);
        }
    }

    static Input prepare(int x0, int z0, int step, CityPlan.Terrain terrain, CitySource.Features features) {
        if (!terrain.detailedCities() || step < 1 || step > 8) return null;
        boolean harbours = terrain instanceof Urban urban && urban.harbours();
        if (features.waterfront().isEmpty() && !harbours) return null;
        CityEarthGenerator city = terrain instanceof CityEarthGenerator generator ? generator : null;
        if (city != null) terrain = city.shoreTerrain(step);
        CityWaterfront map = features.waterfront();
        boolean searchPiers = step > 1 && map.mayHavePiers();
        int[] flags = new int[256];
        boolean[] candidate = new boolean[256];
        boolean allOcean = true;
        for (int i = 0; i < 256; i++) {
            int x = x0 + (i & 15)*step + (step >> 1), z = z0 + (i >> 4)*step + (step >> 1);
            int f = map.flags(x,z);
            // Preserve a thin mapped pier anywhere inside the zoom voxel, including deep water.
            if (searchPiers && (f & PIER) == 0) {
                int half = step >> 1;
                // Most voxels have no deck anywhere near; the map proves that without a probe.
                if (map.mayHave(x-half,z-half,x+step-half,z+step-half,PIER)) {
                    search: for (int dz = -half; dz < step-half; dz++) for (int dx = -half; dx < step-half; dx++) {
                        if (map.has(x+dx,z+dz,PIER)) { f |= PIER; break search; }
                    }
                }
            }
            flags[i] = f;
            allOcean &= flags[i] == OCEAN;
        }
        // A deep-ocean tile must not expand into 256 full-resolution terrain probes or an
        // urban-context request. Five existing height samples are enough to reject it.
        if (allOcean) {
            boolean deep = true, high = true;
            for (int i : new int[]{0,15,136,240,255}) {
                int x = x0 + (i & 15)*step + (step >> 1), z = z0 + (i >> 4)*step + (step >> 1);
                int y=terrain.land(x,z);
                deep &= y < SEA-12;
                high &= y > SEA+6;
                if (!deep && !high) break;
            }
            if (deep || high) return null;
        }
        boolean any = false, waterCandidate = false;
        // Establish mapped candidates and development before the expensive fine hydrology.
        // Wilderness water must never turn into 256 lagoon-bed surveys per far column.
        for (int i = 0; i < 256; i++) {
            int x = x0 + (i & 15)*step + (step >> 1), z = z0 + (i >> 4)*step + (step >> 1);
            int f = flags[i];
            if ((f & SAND) != 0 && (f & PIER) == 0) continue;
            if ((f & (OCEAN | LAKE | PIER | MANAGED)) == 0 && distance(map,x,z,OCEAN,6) > 6
                    && distance(map,x,z,GRASS,8) > 8) continue;
            candidate[i] = true;
            any = true;
            waterCandidate |= (f & OCEAN) != 0 && (f & SAND) == 0;
        }
        if (!any && !harbours) return null;
        int anchorX = x0 & ~127, anchorZ = z0 & ~127;
        CitySource.Features context = terrain.surroundings(anchorX-192,anchorZ-192,512);
        if (context == null) context = features;
        Town town = null;
        boolean[] basin = null;
        if (harbours) {
            // Buildings near and mapped water near are known at once for many chunks; most have one of them missing, and
            // only the rest look at their ground.
            town = ((Urban) terrain).town(anchorX,anchorZ,context);
            CityWaterfront near = context.waterfront().isEmpty() ? map : context.waterfront();
            if (!town.none() && near.mayHaveNear(x0+8*step,z0+8*step,MAPPED+9*step,OCEAN | LAKE))
                basin = basins(x0,z0,step,terrain,(Urban) terrain,map,flags);
            if (basin != null) for (int i = 0; i < 256; i++) candidate[i] |= basin[cell(i)] || beside(basin,i);
        }
        if (!any && basin == null) return null;
        Development developed = new Development(context);
        WaterEvidence waterEvidence = !waterCandidate ? null : city == null
                ? new WaterEvidence(terrain,anchorX,anchorZ,context) : city.shoreEvidence(anchorX,anchorZ,context);
        // This broad map includes every possible root and its shore/development tests, even
        // across a fine chunk boundary. A query's narrow 12-block halo cannot do that reliably.
        CityWaterfront rootMap = context.waterfront().isEmpty() ? map : context.waterfront();
        return new Input(x0,z0,step,terrain,map,rootMap,flags,candidate,developed,waterEvidence,basin,town,harbours);
    }

    /**
     * Water the terrain has at the sea's level, shallow enough to dig and joined by water to the sea, which the city's map does not have as the ocean: for
     * the 16 by 16 cells and one more all round, whose water edges this square's quays. Null where there is none.
     */
    private static boolean[] basins(int x0,int z0,int step,CityPlan.Terrain terrain,Urban urban,CityWaterfront map,int[] flags) {
        boolean[] found = null;
        for (int j = -1; j <= 16; j++) for (int i = -1; i <= 16; i++) {
            int x = x0 + i*step + (step >> 1), z = z0 + j*step + (step >> 1);
            int f = (i & 15) == i && (j & 15) == j ? flags[j*16+i] : map.flags(x,z);
            if ((f & (OCEAN | SAND | POOL)) != 0) continue;
            // A canal has its own bed and banks, also where it runs into the harbour.
            if (terrain.canals() != null && terrain.canals().wet(step,x,z)) continue;
            int y = terrain.land(x,z);
            if (y >= SEA || y < SEA-12 || terrain.water(x,z) != SEA || !urban.harbour(x,z)) continue;
            if (found == null) found = new boolean[18*18];
            found[(j+1)*18+i+1] = true;
        }
        return found;
    }

    private static int cell(int i) { return ((i >> 4)+1)*18+(i & 15)+1; }

    /** Whether one of a cell's four neighbours is a basin. */
    private static boolean beside(boolean[] basin,int i) {
        int k = cell(i);
        return basin[k-1] || basin[k+1] || basin[k-18] || basin[k+18];
    }

    static Column[] plan(Input input, int target) {
        if (input == null) return null;
        int x0=input.x0, z0=input.z0, step=input.step;
        CityPlan.Terrain terrain=input.terrain;
        CityWaterfront map=input.map, rootMap=input.rootMap;
        int[] flags=input.flags;
        boolean[] candidate=input.candidate;
        Development developed=input.developed;
        WaterEvidence waterEvidence=input.waterEvidence;
        Palms palms=input.palms;
        Column[] result = new Column[256];
        boolean changed = false;
        for (int i = target < 0 ? 0 : target; i < (target < 0 ? 256 : target+1); i++) {
            if (!candidate[i]) continue;
            int x = x0 + (i & 15)*step + (step >> 1), z = z0 + (i >> 4)*step + (step >> 1);
            int f = flags[i];
            boolean canal = terrain.canals() != null && terrain.canals().wet(step,x,z);
            // In a town's harbour the bed is even right up to the quays, wherever the water's edge was mapped.
            double dock = input.basin == null || !input.basin[cell(i)] ? 0 : input.town.at(x,z)*mapped(rootMap,x,z);
            boolean wetLake = (f & LAKE) != 0 && (f & (OCEAN | PIER | POOL)) == 0;
            // A canal that was dug here has a bed of its own.
            if (wetLake && canal && terrain.canals().dug(step,x,z)) continue;
            if (wetLake && dock < 1) {
                if (developed.near(x,z,192,false) && broadWater(rootMap,x,z)) dock = dock > 0 ? 1 : 0;
                else if (dock <= 0) continue;
            }
            double influence = waterEvidence == null ? 0 : waterEvidence.at(x,z);
            if ((f & OCEAN) != 0 && (f & PIER) == 0 && influence <= 0) continue;
            int y = terrain.land(x,z);
            if ((f & OCEAN) != 0 && (f & PIER) == 0 && (y < SEA-12 || y > SEA+6)) continue;
            // Wet piers and adjacent water use one bed profile, even when an entire
            // voxel is covered by the deck. Posts never excavate their own channel.
            boolean shelf = (f & (OCEAN | SAND)) == OCEAN && influence > 0 && y >= SEA-12 && y <= SEA+6;
            int sand = shelf ? beachDistance(rootMap,x,z) : 49;
            int depth = sand <= 48 ? ShoreRules.lakeDepth(sand-1,0,7,7) : 7;
            int bed = shelf ? (int)Math.round(y+Math.min(0,SEA-depth-y)*influence) : y;
            Block sediment = sand <= 48 || (f & SAND) != 0 ? net.minecraft.world.level.block.Blocks.SAND : COARSE_DIRT;
            Column c = null;
            if (dock > 0) {
                sand = beachDistance(input,x,z);
                depth = sand <= 48 ? ShoreRules.lakeDepth(sand-1,0,7,7) : 7;
                bed = (int)Math.round(y+Math.min(0,SEA-depth-y)*dock);
                sediment = sand <= 48 ? net.minecraft.world.level.block.Blocks.SAND : COARSE_DIRT;
            }
            if (dock > 0 && (f & PIER) == 0) {
                if (bed == y && dock < 1 && (seed(x,z) >>> 11)*0x1.0p-53 >= dock) continue;
                c = new Column(y,bed,SEA,SEA,Kind.WET_BED,false,sediment);
            } else if ((f & PIER) != 0) {
                int water = (f & OCEAN) != 0 ? SEA : terrain.water(x,z);
                boolean sideX = !map.has(x-1,z,PIER) || !map.has(x+1,z,PIER);
                boolean sideZ = !map.has(x,z-1,PIER) || !map.has(x,z+1,PIER);
                boolean post = sideX && Math.floorMod(z,6) == 0 || sideZ && Math.floorMod(x,6) == 0;
                // A mapped pier can start on a dry bank. The walkway must not
                // excavate a canal on the way out to the water.
                if (water <= y) {
                    c = new Column(y,y,Math.max(y+1,water+2),Integer.MIN_VALUE,Kind.BOARDWALK,post,STONE);
                } else {
                    c = new Column(y,bed,water+2,water,Kind.PIER,post,sediment);
                    c.canal = canal;
                }
            } else if ((f & OCEAN) != 0) {
                // The map wins over low false sand bars, only within a developed waterfront.
                // Existing deeper beds retain their elevation; wilderness and cliffs are untouched.
                if (bed == y) {
                    // Leave existing deep water at its original depth. Blend the sediment
                    // and removal of reef plants over the same transition as the depth.
                    if (y >= SEA || influence < 1 && (seed(x,z) >>> 11)*0x1.0p-53 >= influence) continue;
                }
                c = new Column(y,bed,SEA,SEA,Kind.WATER,false,sediment);
            } else if (wetLake) {
                // Tidal rivers and low reservoirs can be mapped as lakes. Only deepen
                // existing shallow sea-level water; never flood their mapped dry ground.
                if (y >= SEA || y <= SEA-7 || terrain.water(x,z) != SEA) continue;
                c = new Column(y,SEA-7,SEA,SEA,Kind.WET_BED,false,COARSE_DIRT);
            } else if ((f & POOL) != 0) {
                if (terrain.water(x,z) > y) continue;
                boolean edge = distanceMissing(map,x,z,POOL,1) <= 1;
                c = new Column(y,y-3,y, y-1,edge ? Kind.POOL_EDGE : Kind.POOL,false,WHITE_CONCRETE);
            } else {
                int coast = distance(map,x,z,OCEAN,6);
                boolean quay = !canal && coast <= 3 && y >= SEA-1 && y <= SEA+6
                        && distance(map,x,z,SAND,4) > 4 && developed.near(x,z,96,false)
                        && (!input.harbours || !pebbles((Urban) terrain,x,z));
                // Where the water's edge lies elsewhere than on the map, or the map has no sea, the quay follows the water.
                if (!quay && !canal && (f & (LAKE | POOL)) == 0 && input.basin != null && beside(input.basin,i) && y >= SEA && y <= SEA+6 && terrain.water(x,z) <= y
                        && beachDistance(rootMap,x,z) > 48 && !pebbles((Urban) terrain,x,z) && input.town.at(x,z)*mapped(rootMap,x,z) >= .5) {
                    quay = true;
                    coast = 1;
                }
                if (!quay && terrain.water(x,z) > y) continue;
                if (quay) {
                    c = new Column(y,SEA-4,SEA+2,SEA,coast == 1 ? Kind.CAP : Kind.PLAZA,false,input.harbours || terrain instanceof Urban urban && urban.walled(x,z) ? STONE_BRICKS : SANDSTONE);
                } else if ((f & PARKING) != 0) {
                    c = new Column(y,y-2,y,Integer.MIN_VALUE,Kind.LOT,false,STONE);
                } else if ((f & PITCH) != 0) {
                    c = new Column(y,y-2,y,Integer.MIN_VALUE,Kind.PITCH,false,DIRT);
                } else if ((f & GRASS) != 0 && !terrain.wildTurf(x,z,y)) {
                    c = new Column(y,y-3,y,Integer.MIN_VALUE,Kind.LAWN,false,DIRT);
                }
            }
            // Palm crowns may project over the promenade or water; their roots must be on
            // mapped lawn or a developed, non-sandy shore. Climate is cached by root-128 group.
            PalmPart palm = wetLake ? null : palms.at(x,z,step);
            if (palm != null) {
                if (c == null) c = new Column(y,y,y,Integer.MIN_VALUE,Kind.NONE,false,DIRT);
                c.palm = palm;
            }
            if (c != null) { result[i] = c; changed = true; }
        }
        return changed ? result : null;
    }

    /** A continuous field on a fixed 128-block lattice, shared by every near/far sample.
     * Full correction extends across urban inlets, then fades instead of cutting a round cliff.
     * At most nine adjacent 512-block queries; no point can trigger its own remote search.
     */
    static final class WaterEvidence {
        final int x0,z0;
        final double[] strength = new double[4];
        WaterEvidence(CityPlan.Terrain terrain,int x0,int z0,CitySource.Features central) {
            this.x0=x0; this.z0=z0;
            add(terrain,central,x0+64,z0+64);
            // Most waterfront chunks are settled by the central window alone.
            for (int[] offset : new int[][]{{-1,0},{1,0},{0,-1},{0,1},{-1,-1},{1,-1},{-1,1},{1,1}}) {
                if (strength[0] == 1 && strength[1] == 1 && strength[2] == 1 && strength[3] == 1) break;
                int x=x0-192+offset[0]*512,z=z0-192+offset[1]*512;
                CitySource.Features f=terrain.surroundings(x,z,512);
                if (f != null) add(terrain,f,x+256,z+256);
            }
        }
        private void add(CityPlan.Terrain terrain,CitySource.Features features,int cx,int cz) {
            Development development = new Development(features);
            for (int i=0;i<4;i++) {
                if (strength[i] == 1) continue;
                int x=x0+(i&1)*128,z=z0+(i>>1)*128;
                strengthen(i,development.distance(x,z,true));
            }
            if (strength[0] == 1 && strength[1] == 1 && strength[2] == 1 && strength[3] == 1) return;
            // The marker lattice must also be independent of which 128-block plan asked.
            // Snapping these sparse context samples prevents seams at evidence boundaries.
            cx=(cx & ~511)+256; cz=(cz & ~511)+256;
            if (terrain instanceof Urban urban && urban.builtUp(cx,cz))
                for (int i=0;i<4;i++) strengthen(i,Math.hypot(x0+(i&1)*128-cx,z0+(i>>1)*128-cz));
        }
        private void strengthen(int i,double distance) {
            double t=Math.clamp((704-distance)/64,0,1);
            strength[i]=Math.max(strength[i],t*t*(3-2*t));
        }
        double at(int x,int z) {
            double a=Math.clamp((x-x0)/128.0,0,1),b=Math.clamp((z-z0)/128.0,0,1);
            a=a*a*(3-2*a); b=b*b*(3-2*b);
            return (strength[0]*(1-a)+strength[1]*a)*(1-b)+(strength[2]*(1-a)+strength[3]*a)*b;
        }
    }

    /**
     * How much of a town lies round a place: 0 with one building at most within 192 blocks, 1 with five. Smooth between
     * the corners of a fixed lattice, whose every corner sees the same buildings from any square it is part of.
     */
    static final class Town {
        private static final int REACH = 192, FEW = 1, MANY = 5;
        private final int x0,z0;
        private final double[] strength = new double[4];

        /** @param central the features of the 512 blocks round the 128 at {@code (x0, z0)} */
        Town(int x0,int z0,CitySource.Features central) {
            this.x0=x0; this.z0=z0;
            double[][] lots = new Development(central).lots;
            for (int i=0;i<4;i++) {
                int x=x0+(i&1)*128,z=z0+(i>>1)*128,near=0;
                for (double[] box : lots) if (box[0] < x+REACH && box[2] > x-REACH && box[1] < z+REACH && box[3] > z-REACH) near++;
                double t=Math.clamp((near-FEW)/(double)(MANY-FEW),0,1);
                strength[i]=t*t*(3-2*t);
            }
        }
        boolean none() { return strength[0]+strength[1]+strength[2]+strength[3] == 0; }
        double at(int x,int z) {
            double a=Math.clamp((x-x0)/128.0,0,1),b=Math.clamp((z-z0)/128.0,0,1);
            return (strength[0]*(1-a)+strength[1]*a)*(1-b)+(strength[2]*(1-a)+strength[3]*a)*b;
        }
    }

    /**
     * 1 for water within 64 blocks of water on the city's map, falling to 0 at 128. The land cover has water where new
     * land has been built since, and beside quays its pixels cut across; but also in the shadows among towers.
     */
    private static final int MAPPED = 128;

    private static double mapped(CityWaterfront map,int x,int z) {
        if (!map.mayHaveNear(x,z,MAPPED,OCEAN | LAKE)) return 0;
        if (map.has(x,z,OCEAN | LAKE)) return 1;
        // Slanting ways as well as straight ones, or a slanting shore's reach ends in straight cuts.
        for (int d=4; d<MAPPED; d+=4) {
            int e=(int)Math.round(d*Math.sqrt(.5));
            if (map.has(x-d,z,OCEAN | LAKE) || map.has(x+d,z,OCEAN | LAKE) || map.has(x,z-d,OCEAN | LAKE) || map.has(x,z+d,OCEAN | LAKE)
                    || map.has(x-e,z-e,OCEAN | LAKE) || map.has(x+e,z-e,OCEAN | LAKE) || map.has(x-e,z+e,OCEAN | LAKE) || map.has(x+e,z+e,OCEAN | LAKE))
                return Math.min(1,(MAPPED-d)/64.0);
        }
        return 0;
    }

    private static boolean broadWater(CityWaterfront map,int x,int z) {
        int arms = 0;
        for (int d=0;d<4;d++) {
            int dx=d == 0 ? -1 : d == 1 ? 1 : 0, dz=d == 2 ? -1 : d == 3 ? 1 : 0;
            if (map.has(x+dx*32,z+dz*32,LAKE | OCEAN) && map.has(x+dx*64,z+dz*64,LAKE | OCEAN)) arms++;
        }
        return arms >= 3;
    }

    static boolean nearPark(CityWaterfront map,int x,int z) {
        if (map.isEmpty()) return false;
        // Every probe below stays within eight blocks; the map says whether any park is that close.
        if (!map.mayHaveNear(x,z,8,GRASS | PITCH)) return false;
        if (distance(map,x,z,GRASS | PITCH,8) <= 8) return true;
        // A diagonal corner can lie within a crown even when the cardinal rays miss.
        for (int d=1; d<=6; d++) {
            if (map.has(x-d,z-d,GRASS | PITCH) || map.has(x+d,z-d,GRASS | PITCH)
                    || map.has(x-d,z+d,GRASS | PITCH) || map.has(x+d,z+d,GRASS | PITCH)) return true;
        }
        return false;
    }

    // Beach polygons can overlap the ocean by tens of metres. Start at the seaward sand edge.
    // Probe at most twelve rings in the broad context, then refine the first hit.
    private static int beachDistance(CityWaterfront map,int x,int z) {
        // No mapped sand within 48 blocks means no ray can hit; skip all sixty probes.
        if (!map.mayHaveNear(x,z,48,SAND)) return 49;
        for (int d=4; d<=48; d+=4) {
            if (!sandAt(map,x,z,d)) continue;
            for (int near=d-3; near<d; near++) if (sandAt(map,x,z,near)) return near;
            return d;
        }
        return 49;
    }

    /** As above, or to bare ground, which is a beach the city's map does not have. */
    private static int beachDistance(Input input,int x,int z) {
        int sand = beachDistance(input.rootMap,x,z);
        Urban urban = (Urban) input.terrain;
        if (input.bare) for (int d=4; d<=48 && d<sand; d+=4) if (bareAt(urban,x,z,d)) return d;
        return sand;
    }

    private static boolean bareAt(Urban urban,int x,int z,int d) {
        return urban.bare(x-d,z) || urban.bare(x+d,z) || urban.bare(x,z-d) || urban.bare(x,z+d);
    }

    /** Whether ground by the water is a beach on the land cover: bare here or a few blocks off. */
    private static boolean pebbles(Urban urban,int x,int z) { return urban.bare(x,z) || bareAt(urban,x,z,6) || bareAt(urban,x,z,12); }

    private static boolean sandAt(CityWaterfront map,int x,int z,int d) {
        return map.has(x-d,z,SAND) || map.has(x+d,z,SAND) || map.has(x,z-d,SAND) || map.has(x,z+d,SAND);
    }

    private static int distance(CityWaterfront map,int x,int z,int mask,int radius) {
        // The window holds every probe below; when the map has nothing there, none can hit.
        if (!map.mayHaveNear(x,z,radius,mask)) return radius+1;
        if (map.has(x,z,mask)) return 0;
        for (int d = 1; d <= radius; d++) {
            if (map.has(x-d,z,mask) || map.has(x+d,z,mask)
                    || map.has(x,z-d,mask) || map.has(x,z+d,mask)) return d;
        }
        return radius+1;
    }

    private static int distanceMissing(CityWaterfront map,int x,int z,int mask,int radius) {
        for (int d = 1; d <= radius; d++) {
            if (!map.has(x-d,z,mask) || !map.has(x+d,z,mask)
                    || !map.has(x,z-d,mask) || !map.has(x,z+d,mask)) return d;
        }
        return radius+1;
    }

    private static long seed(int x,int z) {
        long n = x*0x632BE59BD9B4E019L ^ z*0x9E3779B97F4A7C15L;
        n = (n ^ n >>> 27)*0x94D049BB133111EBL;
        return n ^ n >>> 31;
    }

    /** Bounds are calculated once, not by traversing footprint rings per column. */
    private static final class Development {
        final CitySource.Features features;
        final double[][] lots;
        Development(CitySource.Features features) {
            this.features = features;
            lots = new double[features.buildings().size()][4];
            for (int i = 0; i < lots.length; i++) {
                double[] box = lots[i];
                box[0] = box[1] = Double.POSITIVE_INFINITY;
                box[2] = box[3] = Double.NEGATIVE_INFINITY;
                for (double[] ring : features.buildings().get(i).rings()) for (int j=0; j+1<ring.length; j+=2) {
                    box[0] = Math.min(box[0],ring[j]); box[1] = Math.min(box[1],ring[j+1]);
                    box[2] = Math.max(box[2],ring[j]); box[3] = Math.max(box[3],ring[j+1]);
                }
            }
        }
        boolean near(int x,int z,int radius,boolean bridges) {
            return distance(x,z,bridges,radius*(double)radius) <= radius;
        }
        double distance(int x,int z,boolean bridges) { return distance(x,z,bridges,-1); }
        private double distance(int x,int z,boolean bridges,double stop) {
            double px = x+.5, pz = z+.5, closest = Double.POSITIVE_INFINITY;
            for (double[] box : lots) {
                double dx = Math.max(0,Math.max(box[0]-px,px-box[2]));
                double dz = Math.max(0,Math.max(box[1]-pz,pz-box[3]));
                closest = Math.min(closest,dx*dx+dz*dz);
                if (closest <= stop) return Math.sqrt(closest);
            }
            for (var road : features.roads()) {
                if (road.dirt() || road.bridge() && !bridges) continue;
                if (!road.bridge() && switch (road.kind()) {
                    case "motorway", "trunk", "primary", "secondary", "tertiary", "minor", "residential", "living_street", "unclassified" -> false;
                    default -> true;
                }) continue;
                double dx = road.endX()-road.x(), dz = road.endZ()-road.z(), len = dx*dx+dz*dz;
                double t = len == 0 ? 0 : Math.clamp(((px-road.x())*dx+(pz-road.z())*dz)/len,0,1);
                double a = px-road.x()-t*dx, b = pz-road.z()-t*dz;
                closest = Math.min(closest,a*a+b*b);
                if (closest <= stop) return Math.sqrt(closest);
            }
            return Math.sqrt(closest);
        }
    }

    private record Palm(int x,int z,int base,int height) {}
    private record PalmPart(int bottom,int top,int trunkTop) {}

    private static final class Palms {
        final CityPlan.Terrain terrain;
        final CityWaterfront map;
        final Development development;
        final Map<Long,Palm> cache = new HashMap<>();
        final Map<Long,Boolean> warmth = new HashMap<>();
        Palms(CityPlan.Terrain terrain,CityWaterfront map,Development development) {
            this.terrain = terrain; this.map = map; this.development = development;
        }
        PalmPart at(int x,int z,int step) {
            int gx = Math.floorDiv(x,PALM_SPACING), gz = Math.floorDiv(z,PALM_SPACING);
            PalmPart found = null;
            for (int j=gz-1; j<=gz+1; j++) for (int i=gx-1; i<=gx+1; i++) {
                long s = seed(i,j);
                int cx = i*PALM_SPACING+5+(int)Math.floorMod(s,10L);
                int cz = j*PALM_SPACING+5+(int)Math.floorMod(s >>> 12,10L);
                int dx = Math.abs(x-cx), dz = Math.abs(z-cz), half = step >> 1;
                if (dx > 5+half || dz > 5+half) continue;
                long key = ((long)i << 32) ^ (j & 0xffffffffL);
                Palm p;
                if (cache.containsKey(key)) p = cache.get(key);
                else {
                    p = make(cx,cz,s);
                    cache.put(key,p);
                }
                if (p == null) continue;
                boolean trunk = cx >= x-half && cx < x-half+step && cz >= z-half && cz < z-half+step;
                double r = Math.hypot(dx,dz);
                // Narrow fronds with air between them and a connected central crown.
                boolean ray = Math.min(dx,dz) <= half || Math.abs(dx-dz) <= half;
                if (!trunk && (r > 5+half || r > 2+half && !ray)) continue;
                int drop = (int)Math.round(Math.max(0,r-half)*Math.max(0,r-half)/6);
                // Keep consecutive two-block frond sections overlapping on the diagonals.
                int top = p.base+p.height+2-Math.min(drop,Math.max(0,Math.max(dx,dz)-1));
                PalmPart part = new PalmPart(trunk ? p.base+1 : top-1,top,trunk ? p.base+p.height : Integer.MIN_VALUE);
                if (found == null || part.top > found.top) found = part;
            }
            return found;
        }
        private Palm make(int x,int z,long s) {
            int f = map.flags(x,z);
            if ((f & (OCEAN | LAKE | SAND | POOL | PITCH | PARKING | PIER)) != 0) return null;
            int coast = distance(map,x,z,OCEAN,6);
            if ((f & GRASS) == 0 && coast > 3 || !development.near(x,z,96,false)) return null;
            int y = terrain.land(x,z);
            if (y < SEA || y > SEA+30 || terrain.water(x,z) > y) return null;
            int anchorX = (x & ~127)+64, anchorZ = (z & ~127)+64;
            long climateKey = ((long)anchorX << 32) ^ (anchorZ & 0xffffffffL);
            if (!warmth.computeIfAbsent(climateKey,k -> terrain.warmCoast(anchorX,anchorZ))) return null;
            if (coast <= 3 && y <= SEA+6 && distance(map,x,z,SAND,4) > 4) y = SEA+2;
            return new Palm(x,z,y,14+(int)(s >>> 24 & 3));
        }
    }

    private enum Kind { NONE, WATER, WET_BED, PIER, BOARDWALK, CAP, PLAZA, LAWN, PITCH, LOT, POOL, POOL_EDGE }

    static final class Column {
        private final int original,bed,surface,water;
        private final Kind kind;
        private final boolean post;
        private final Block sediment;
        private PalmPart palm;
        private boolean canal;
        private Column(int original,int bed,int surface,int water,Kind kind,boolean post,Block sediment) {
            this.original=original; this.bed=bed; this.surface=surface; this.water=water;
            this.kind=kind; this.post=post; this.sediment=sediment;
        }
        int low() { return bed-1; }
        int top() {
            int top = kind == Kind.POOL ? water : surface;
            return palm == null ? top : Math.max(top,palm.top);
        }
        /** The block people stand on, with this shore laid. */
        int footing() {
            if (overWater() || kind == Kind.POOL_EDGE || palm != null && palm.trunkTop != Integer.MIN_VALUE) return CityPlan.NO_FOOTING;
            return kind == Kind.NONE ? original : surface;
        }
        boolean overWater() { return kind == Kind.WATER || kind == Kind.WET_BED || kind == Kind.PIER || kind == Kind.POOL; }
        int waterLevel() { return overWater() ? water : Integer.MIN_VALUE; }
        int bed() { return bed; }
        boolean open() { return palm == null && !overWater() && kind != Kind.POOL_EDGE; }
        boolean quayEdge() { return kind == Kind.CAP; }
        boolean keepsVegetation() { return palm == null && (kind == Kind.LAWN || kind == Kind.PITCH); }

        /** Null keeps the base terrain. Every carved water column has a continuous solid bed. */
        BlockState state(int y,int step) {
            if (y < low() || y > Math.max(original+32,top()+32)) return null;
            if (palm != null && y >= palm.bottom && y <= palm.top)
                return (y <= palm.trunkTop ? STRIPPED_BIRCH_LOG.defaultBlockState() : FROND);
            if (keepsVegetation() && y != surface) return null;
            // A palm owns only its trunk and fronds above the pedestrian clearance.
            if (palm != null && !overWater() && y > Math.max(original,surface)+4) return null;
            if (kind == Kind.BOARDWALK) {
                if (y <= original) return null;
                if (y == surface) return SPRUCE_PLANKS.defaultBlockState();
                return (post && y < surface ? STRIPPED_SPRUCE_LOG : AIR).defaultBlockState();
            }
            if (kind == Kind.NONE) return y <= original ? null : AIR.defaultBlockState();
            if (kind == Kind.WET_BED && y > water) return null;
            if (kind == Kind.WATER || kind == Kind.WET_BED || kind == Kind.PIER) {
                if (y <= bed) return (y == bed ? sediment : STONE).defaultBlockState();
                if (kind == Kind.PIER) {
                    if (y == surface) return SPRUCE_PLANKS.defaultBlockState();
                    if (post && y < surface) return STRIPPED_SPRUCE_LOG.defaultBlockState();
                }
                // Water that comes down a canal's sill falls on under a pier.
                if (canal && y == water+1) return null;
                return (y <= water ? WATER : AIR).defaultBlockState();
            }
            if (kind == Kind.POOL || kind == Kind.POOL_EDGE) {
                if (y <= bed || kind == Kind.POOL_EDGE && y <= surface) return WHITE_CONCRETE.defaultBlockState();
                return (y <= water ? WATER : AIR).defaultBlockState();
            }
            if (y > surface) return AIR.defaultBlockState();
            if (kind == Kind.CAP || kind == Kind.PLAZA)
                return (y < water-2 ? STONE : sediment == SANDSTONE ? y == surface ? SMOOTH_SANDSTONE : SANDSTONE
                        : y == surface ? POLISHED_ANDESITE : STONE_BRICKS).defaultBlockState();
            if (y < surface) return (kind == Kind.LOT ? STONE : DIRT).defaultBlockState();
            return switch (kind) {
                case LAWN -> GRASS_BLOCK.defaultBlockState();
                case PITCH -> MOSS_BLOCK.defaultBlockState();
                case LOT -> ANDESITE.defaultBlockState();
                default -> sediment.defaultBlockState();
            };
        }
    }
}
