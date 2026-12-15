package io.earthplatform.minecraft.cubic.earth;

import io.earthplatform.geography.MissingTerrainException;
import io.earthplatform.geography.globe.*;
import io.earthplatform.minecraft.cubic.CubeCodec;
import io.earthplatform.minecraft.cubic.far.Far;
import io.earthplatform.minecraft.cubic.gen.FarColumn;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;

/** Only an opted-in Earth constructs this generator. Wilderness retains the batched sky-top path. */
public final class CityEarthGenerator extends EarthGenerator implements CityPlan.Terrain {
    private static final int LAST_CITY_LEVEL = 3;
    private final CitySource source;
    private final RotatingCache<Long, CityPlan> plans = new RotatingCache<>(4096);
    private final RotatingCache<Long, Integer> districts = new RotatingCache<>(2048);
    private final RotatingCache<Long, CityBuilding> buildings = new RotatingCache<>(32768);
    private final ConcurrentHashMap<Long, CompletableFuture<CityPlan>> loading = new ConcurrentHashMap<>();
    private final MemoryPressure.Hook pressure = MemoryPressure.keep(() -> { plans.shed(); buildings.shed(); districts.shed(); });
    private final Set<Long> landingRequests = ConcurrentHashMap.newKeySet();
    private volatile MinecraftServer server;

    public CityEarthGenerator(long seed, Registry<Biome> biomes, EarthSettings settings, TerrariumTileSource tiles,
                              @Nullable WorldCoverSource cover, @Nullable ClimateSource climate, @Nullable ImagerySource imagery,
                              @Nullable RiverMap rivers, @Nullable BareEarth bareEarth, Path world, boolean online) {
        super(seed, biomes, settings, tiles, cover, climate, imagery, rivers, bareEarth);
        source = new CitySource(world, grid(), online);
    }

    @Override protected boolean cities() { return true; }
    @Override public String credits() { return super.credits() + ". Cities & Roads: " + CitySource.CREDIT; }
    @Override public String farFingerprint() { return super.farFingerprint() + ",cities=" + CitySource.ID + ",cityLod=2"; }
    @Override public void attach(ServerLevel level) {
        server = level.getServer();
        super.attach(level);
    }

    @Override public int land(int x, int z) { return surfaceY(x, z); }
    @Override public int water(int x, int z) { return waterY(x, z); }
    @Override public double latitude(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        return p == null ? 0 : p.latitude();
    }
    @Override public double scale(int x, int z) { return grid().groundMetresPerBlock(x, z); }

    @Override public int realm(int x, int z) {
        var p = grid().tryBlockCentre(x, z);
        Ecoregions regions = Ecoregions.get();
        if (p == null || regions == null) return Ecoregions.NO_REALM;
        return regions.realm(regions.ecoregion(p.latitude(), p.longitude()));
    }

    /** A fixed neighbourhood around the lot, independent of the camera, zoom and request order. */
    @Override public int typicalHeight(int x, int z) {
        int west = x & ~127, north = z & ~127;
        long key = ((long) west << 32) ^ (north & 0xffffffffL);
        Integer cached = districts.get(key);
        if (cached != null) return cached;
        var neighbours = source.query(west, north, 128).buildings();
        int[] measured = neighbours.stream().filter(b -> b.base() == 0 && b.height() > 5)
                .mapToInt(CitySource.Building::height).sorted().toArray();
        int median = measured.length >= 5 ? measured[measured.length / 2] : neighbours.size() >= 45 ? 11 : 0;
        districts.put(key, median);
        return median;
    }

    private CityBuilding building(CitySource.Building feature) {
        CityBuilding old = buildings.get(feature.id());
        if (old != null) return old;
        CityBuilding made = new CityBuilding(feature, seed, this);
        CityBuilding other = buildings.putIfAbsent(feature.id(), made);
        return other == null ? made : other;
    }

    private CityPlan make(int cx, int cz, int level) {
        int step = 1 << level, width = 16 * step, x = cx*width, z = cz*width;
        return CityPlan.build(x, z, step, this, source.query(x, z, width), this::building);
    }

    private CityPlan plan(int cx, int cz) {
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        CityPlan cached = plans.get(key);
        if (cached != null) return cached;
        MinecraftServer current = server;
        if (current != null && current.isSameThread())
            throw new MissingTerrainException("Awaiting city plan at " + cx + ", " + cz);
        return RotatingCache.singleFlight(loading, key, () -> {
            CityPlan again = plans.get(key);
            if (again != null) return again;
            CityPlan made = make(cx, cz, 0);
            plans.put(key, made);
            return made;
        });
    }

    // With no canopy data the base generator can also draw individual giant trees at
    // 16-block resolution. Those trees sample near surfaces, so keep them in the fine rings.
    @Override protected boolean farGiants(int x, int z, int voxel) {
        return voxel <= (1 << LAST_CITY_LEVEL) && super.farGiants(x, z, voxel);
    }

    // Suppressing the root avoids leaving fragments of the canopy hanging outside a
    // stamped lot. The near surface is also used to choose individual trees at fine LODs.
    // Preview and coarse canopy sampling use farSurface, which never enters this method.
    @Override protected Surface placementSurface(int x, int z, int y, int water, int slope) {
        Surface s = super.surface(x, z, y, water, slope);
        if (s.trees() == 0) return s;
        // A synchronous column probe must never wait for map downloads.
        MinecraftServer current = server;
        if (current != null && current.isSameThread()) return s;
        if (plan(x >> 4, z >> 4).cells[(z & 15)*16 + (x & 15)] == null) return s;
        return new Surface(s.biome(), s.top(), s.under(), 0, 0, 0, 0, 0, false);
    }

    @Override public boolean allowsLanding(int x, int z) {
        MinecraftServer current = server;
        if (current != null && current.isSameThread()) return landingIfReady(x, z, net.minecraft.Util.ioPool());
        return open(plan(x >> 4, z >> 4), x, z);
    }

    // A saved cube can load without running generation. Ask a worker to recover its plan
    // once, then let the normal arrival retry check it. Never read map files on a tick.
    boolean landingIfReady(int x, int z, Executor workers) {
        int cx = x >> 4, cz = z >> 4;
        long key = ((long) cx << 32) ^ (cz & 0xffffffffL);
        CityPlan ready = plans.get(key);
        if (ready != null) return open(ready, x, z);
        if (landingRequests.size() < 16 && landingRequests.add(key)) {
            workers.execute(() -> {
                try { plan(cx, cz); }
                catch (MissingTerrainException pending) { /* A later arrival tick can retry. */ }
                finally { landingRequests.remove(key); }
            });
        }
        throw new MissingTerrainException("Awaiting city landing plan at " + cx + ", " + cz);
    }

    private static boolean open(CityPlan plan, int x, int z) {
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c == null || c.open();
    }

    @Override protected int extraColumnTop(int cx, int cz) { return plan(cx, cz).highest; }

    // A ray can cross hundreds of kilometres. Use only buildings we have already planned
    // along it. The zoom target itself still gets exact heights and generated blocks.
    @Override public int zoomRayTopY(int x, int z) {
        CityPlan layout = plans.get(((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL));
        if (layout == null) return UNKNOWN_Y;
        CityPlan.Cell cell = layout.cells[(z & 15)*16 + (x & 15)];
        return cell == null ? UNKNOWN_Y : cell.top();
    }

    @Override public int skyTopY(int x, int z) {
        var c = plan(x >> 4, z >> 4).cells[(z & 15)*16 + (x & 15)];
        if (c != null) return c.top();
        MinecraftServer current = server;
        if (current == null || !current.isSameThread()) return surfaceY(x, z);
        int h = surfaceYIfKnown(x, z);
        if (h == UNKNOWN_Y) throw new MissingTerrainException("Ground not ready for city lighting");
        return h;
    }

    @Override public int[] skyTopsColumn(int cx, int cz) {
        CityPlan layout = plan(cx, cz);
        int[] tops = super.skyTopsColumn(cx, cz);
        for (int i = 0; i < 256; i++) if (layout.cells[i] != null) tops[i] = layout.cells[i].top();
        return tops;
    }

    @Override public LevelChunkSection generateZoom(int cx, int cy, int cz) {
        LevelChunkSection section = super.generateZoom(cx, cy, cz);
        stamp(section, plan(cx, cz), cy);
        return section;
    }

    @Override public LevelChunkSection generate(int cx, int cy, int cz, List<CompoundTag> blockEntities,
            List<CompoundTag> entities, List<CubeCodec.PendingTick<Block>> blocks, List<CubeCodec.PendingTick<Fluid>> fluids) {
        LevelChunkSection section = super.generate(cx, cy, cz, blockEntities, entities, blocks, fluids);
        CityPlan layout = plan(cx, cz);
        if (stamp(section, layout, cy)) {
            if (!blockEntities.isEmpty()) blockEntities.removeIf(tag -> overwritten(layout, cx, cz,
                    tag.getInt("x"), tag.getInt("y"), tag.getInt("z")));
            if (!entities.isEmpty()) entities.removeIf(tag -> {
                if (tag.contains("TileX", Tag.TAG_ANY_NUMERIC) && tag.contains("TileY", Tag.TAG_ANY_NUMERIC)
                        && tag.contains("TileZ", Tag.TAG_ANY_NUMERIC) && overwritten(layout, cx, cz,
                        tag.getInt("TileX"), tag.getInt("TileY"), tag.getInt("TileZ"))) return true;
                var pos = tag.getList("Pos", Tag.TAG_DOUBLE);
                return pos.size() == 3 && overwritten(layout, cx, cz, (int)Math.floor(pos.getDouble(0)),
                        (int)Math.floor(pos.getDouble(1)), (int)Math.floor(pos.getDouble(2)));
            });
            if (!blocks.isEmpty()) blocks.removeIf(tick -> overwritten(layout, cx, cz, tick.pos()));
            if (!fluids.isEmpty()) fluids.removeIf(tick -> overwritten(layout, cx, cz, tick.pos()));
        }
        return section;
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, BlockPos pos) {
        return overwritten(plan, cx, cz, pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean overwritten(CityPlan plan, int cx, int cz, int x, int y, int z) {
        if (x >> 4 != cx || z >> 4 != cz) return false;
        CityPlan.Cell c = plan.cells[(z & 15)*16 + (x & 15)];
        return c != null && c.state(y, 1) != null;
    }

    private static boolean stamp(LevelChunkSection section, CityPlan plan, int cy) {
        int y0 = cy << 4;
        if (plan == CityPlan.EMPTY || y0 > plan.highest + 34 || y0 + 15 < plan.lowest) return false;
        boolean changed = false;
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell cell = plan.cells[i];
            if (cell == null) continue;
            for (int y = 0; y < 16; y++) {
                BlockState target = cell.state(y0+y, 1);
                if (target == null) continue;
                section.setBlockState(i & 15, y, i >> 4, target, false);
                changed = true;
            }
        }
        if (changed) section.recalcBlockCounts();
        return changed;
    }

    @Override public void farColumn(int level, int cx, int cz, FarColumn out) {
        super.farColumn(level, cx, cz, out);
        overlay(level, cx, cz, out);
    }

    @Override public void farColumnCompact(int level, int cx, int cz, FarColumn out) {
        super.farColumnCompact(level, cx, cz, out);
        overlay(level, cx, cz, out);
    }

    // The wire format has a fixed section budget. Like the terrain generator, keep the
    // top when a deep valley and a tall building share a column.
    static void fitRoof(FarColumn out, int level, int top) {
        int bottom = (top >> (level + 4)) - Far.MAX_SECTIONS + 1;
        if (bottom <= out.bottom) return;
        int skip = Math.min(out.sections.size(), bottom - out.bottom);
        out.sections.subList(0, skip).clear();
        out.bottom = bottom;
    }

    /** No city reads in speculative previews or the outer, continent-scale rings. */
    private void overlay(int level, int cx, int cz, FarColumn out) {
        if (level > LAST_CITY_LEVEL) return;
        CityPlan layout = level == 0 ? plan(cx, cz) : make(cx, cz, level);
        if (layout == CityPlan.EMPTY) return;
        if (out.sections.isEmpty() && out.packet != null) out.sections.addAll(out.packet.materialize(biomeIds));
        // A stale packet would silently replace our sections on the wire.
        out.packet = null;
        Holder<Biome> biome = null;
        for (var section : out.sections) if (section != null) { biome = section.getNoiseBiome(0, 0, 0); break; }
        if (biome == null) biome = holder(biomeRegistry, net.minecraft.world.level.biome.Biomes.PLAINS);
        fitRoof(out, level, layout.highest);
        int step = 1 << level, base = out.bottom << (level + 4);
        int last = Math.min(Far.MAX_SECTIONS*16-1, (layout.highest + 34 - base) >> level);
        boolean[] changed = new boolean[Far.MAX_SECTIONS];
        for (int i = 0; i < 256; i++) {
            CityPlan.Cell c = layout.cells[i];
            if (c == null) continue;
            int roof = c.top(), high = (roof - base) >> level;
            if (high < 0) continue;
            // The drop applies to the whole stack, including the river under a bridge.
            if (!c.overWater()) out.drops[i] = (short) ((step - 1 - Math.floorMod(roof, step)) * Far.DROP_UNIT);
            for (int row = Math.max(0, (layout.lowest-base) >> level); row <= Math.min(last, high + (34 >> level)); row++) {
                int y0 = base + row*step;
                int y = row == high ? roof : y0 + (step>>1);
                BlockState state = c.state(y, step);
                if (state == null) continue;
                int sy = row >> 4;
                LevelChunkSection section = sy < out.sections.size() ? out.sections.get(sy) : null;
                if (section == null) {
                    if (state.isAir()) continue;
                    while (out.sections.size() <= sy) out.sections.add(null);
                    section = new LevelChunkSection(
                            new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                            new PalettedContainer<>(biomeIds, biome, PalettedContainer.Strategy.SECTION_BIOMES));
                    out.sections.set(sy, section);
                }
                section.setBlockState(i & 15, row & 15, i >> 4, state, false);
                changed[sy] = true;
            }
        }
        for (int i = 0; i < changed.length; i++) if (changed[i]) out.sections.get(i).recalcBlockCounts();
    }
}
