package io.earthplatform.minecraft.diagnostics;

import com.google.gson.Gson;
import io.earthplatform.geography.globe.*;
import io.earthplatform.minecraft.cubic.*;
import io.earthplatform.minecraft.cubic.earth.*;
import io.earthplatform.minecraft.cubic.gen.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

/** Opt-in baseline instrumentation. Never active in ordinary worlds. */
public final class FrozenCorpus {
    private static final Gson JSON = new Gson();
    private static final long SEED = 339088L;
    private FrozenCorpus() {}
    public static boolean driving() { return System.getProperty("earthplatform.baseline.output") != null; }
    public static void run(MinecraftServer server) {
        if (FaultCorpus.active()) {
            FaultCorpus.run(server);
            return;
        }
        String output = System.getProperty("earthplatform.baseline.output");
        if (output == null) return;
        try {
            Path out = Path.of(output).toAbsolutePath();
            Files.createDirectories(out);
            ServerLevel level = server.getLevel(Cubic.LEVEL);
            if (level == null) throw new IllegalStateException("Missing cubic level");
            Path folder = DimensionType.getStorageFolder(level.dimension(), server.getWorldPath(LevelResource.ROOT));
            ((ServerCubeWorld) CubicLevel.of(level)).close();
            ((CubicLevel) level).earthplatform$setCubes(null);
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
            level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
            level.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
            boolean online = Boolean.getBoolean("earthplatform.baseline.warm");
            boolean currentData = "1".equals(System.getenv("EARTH_BASELINE_CURRENT_DATA"));
            Path cache = Path.of(System.getProperty("earthplatform.baseline.cache"));
            if (currentData) {
                System.setProperty("earthplatform.earth.offline", Boolean.toString(!online));
                cache = cache.resolve(TerrariumTileSource.DATASET_ID);
            }
            try (TerrariumTileSource tiles = new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache, online, 256, 8, Duration.ofSeconds(20))) {
                for (String pin : List.of("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1")) {
                    String replayPin = System.getenv("EARTH_BASELINE_CARRIER_PIN");
                    String onlyPin = System.getenv("EARTH_BASELINE_ONLY_PIN");
                    if ((replayPin != null && !replayPin.equals(pin)) || (onlyPin != null && !onlyPin.equals(pin))) continue;
                    CorpusRandom.begin(SEED, pin, !System.getProperty("earthplatform.baseline.source", "").isEmpty());
                    Path fixture = out.resolve(pin); Files.createDirectories(fixture);
                    // Each fixture has its own region root; only these agent-created files are moved.
                    Path active = folder.resolve("cubes");
                    if (Files.exists(active)) {
                        Path previous = folder.resolve("cubes-before-" + pin);
                        if (Files.exists(previous)) throw new IllegalStateException("Refusing reused run directory");
                        Files.move(active, previous);
                    }
                    var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
                    String modNamespace = System.getenv("EARTH_BASELINE_BIOME_NAMESPACE");
                    if (currentData && modNamespace != null && (biomes.keySet().stream().noneMatch(id -> id.getNamespace().equals(modNamespace))
                            || net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet().stream()
                                .noneMatch(id -> id.getNamespace().equals(System.getenv().getOrDefault("EARTH_BASELINE_ORE_NAMESPACE", "galosphere")) && id.getPath().endsWith("_ore")))) {
                        throw new IllegalStateException("Required biome or ore registry is missing");
                    }
                    Files.writeString(fixture.resolve("inputs.json"),JSON.toJson(Map.of(
                        "java",System.getProperty("java.runtime.version"),"vm",System.getProperty("java.vm.name"),
                        "structures",currentData,"seed",SEED,"elevation",currentData ? "see generator.properties" : "terrarium-v1","cover",currentData ? "current Earth defaults" : "disabled",
                        "biomes",biomes.keySet().stream().map(Object::toString).sorted().toList(),
                        "blocks",net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet().stream().map(Object::toString).sorted().toList(),
                        "projection",pin)));

                    CubeGenerator generator;
                    Path settingsFile = folder.resolve("generator.properties");
                    if (currentData && !pin.equals("highlands-v1")) {
                        Files.deleteIfExists(settingsFile);
                        CubicSettings.pinEarth(folder, EarthSettings.at(37.745, -119.59, pin), "Yosemite");
                        generator = CubicSettings.open(folder, SEED, biomes);
                    } else if (pin.equals("highlands-v1")) {
                        generator = new HighlandsGenerator(SEED, biomes);
                        Files.writeString(settingsFile, "generator=" + generator.id() + "\n");
                    } else {
                        EarthSettings settings = EarthSettings.at(37.745, -119.59, pin);
                        generator = new EarthGenerator(SEED, biomes, settings, tiles, null, null, null, null);
                        Files.writeString(settingsFile, "generator=" + generator.id() + "\nearth.latitude=37.745\nearth.longitude=-119.59"
                                + "\nearth.metresPerBlock=" + settings.metresPerBlock() + "\nearth.projection=" + pin
                                + "\nearth.elevation=terrarium-v1\nearth.caves=" + SurfaceGenerator.VANILLA_CAVES + "\n");
                    }
                    Files.copy(settingsFile, fixture.resolve("generator.properties"));
                    String resume=System.getProperty("earthplatform.baseline.source", "");
                    if(!resume.isEmpty()) {
                        Path source=Path.of(resume).resolve(pin);
                        copy(source.resolve("post-simulation/cubes"), active);
                        var manifest=JSON.fromJson(Files.readString(source.resolve("coordinates.json")),com.google.gson.JsonObject.class);
                        List<List<Integer>> resumed=new ArrayList<>();
                        for(var cube:manifest.getAsJsonArray("cubes")) { var c=cube.getAsJsonArray(); resumed.add(List.of(c.get(0).getAsInt(),c.get(1).getAsInt(),c.get(2).getAsInt())); }
                        Files.copy(source.resolve("coordinates.json"),fixture.resolve("coordinates.json"));
                        ServerCubeWorld reopened=new ServerCubeWorld(level,generator);
                        ((CubicLevel)level).earthplatform$setCubes(reopened);
                        for(List<Integer> c:resumed) if(reopened.loadNow(c.get(0),c.get(1),c.get(2))==null) throw new IllegalStateException("Restart missing cube " + c);
                        if (replayPin != null) replayCarriers(server, level, reopened, fixture);
                        heights(reopened,resumed,fixture.resolve("post-restart/heightmaps.jsonl"));
                        // Production saves the level while its cube world is still attached.
                        if (replayPin != null) level.save(null, true, false);
                        reopened.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                        Files.createDirectories(fixture.resolve("post-restart/dimension"));
                        copy(active,fixture.resolve("post-restart/cubes"));
                        if (replayPin != null) {
                            for (String lane : List.of("region", "entities")) {
                                if (Files.isDirectory(folder.resolve(lane))) {
                                    copy(folder.resolve(lane), fixture.resolve("post-restart/dimension").resolve(lane));
                                }
                            }
                        } else {
                            Path carrier = source.resolve("post-simulation/dimension");
                            if (Files.exists(carrier)) copy(carrier,fixture.resolve("post-restart/dimension"));
                        }
                        Files.writeString(fixture.resolve("rng-inputs.json"), JSON.toJson(CorpusRandom.receipt()));
                        CorpusRandom.end();
                        Files.writeString(fixture.resolve("receipt.json"),JSON.toJson(Map.of("restart", replayPin == null ? "fresh JVM; cube regions reloaded; carrier copied offline" : "fresh JVM; carrier fluid queues loaded and simulated", "source",source.toString(),"cubes",resumed.size())));
                        continue;
                    }
                    ServerCubeWorld world = new ServerCubeWorld(level, generator);
                    ((CubicLevel) level).earthplatform$setCubes(world);
                    server.getWorldData().overworldData().setGameTime(1000); level.setDayTime(6000); level.random.setSeed(SEED);
                    LinkedHashSet<List<Integer>> coords = new LinkedHashSet<>();
                    List<int[]> centres = new ArrayList<>();
                    boolean waterOnly = "1".equals(System.getenv("EARTH_BASELINE_WATER_ONLY"));
                    if (generator instanceof EarthGenerator earth) {
                        double[][] places = currentData
                                ? new double[][] {{37.745,-119.59},{36.96,-122.02},{36.95,-122.05},{64.047,-16.185},{51.4166,-116.2150},{48.2,8.2},{47.0,10.0},{45.0,0}}
                                : new double[][] {{37.745,-119.59},{36.96,-122.02},{46.58,8.41},{47.0,10.0},{45.0,0}};
                        for (double[] place : waterOnly ? new double[0][] : places) {
                            double[] xz = earth.grid().toBlock(place[0],place[1]);
                            int cx = ((int)Math.floor(xz[0])) >> 4, cz = ((int)Math.floor(xz[1])) >> 4;
                            if (currentData) generator.prepareNear(cx * 16, cz * 16);
                            centres.add(new int[]{cx, generator.surfaceY(cx*16,cz*16)>>4, cz});
                        }
                        if (waterOnly) {
                            String path = Objects.requireNonNull(System.getenv("EARTH_BASELINE_WATER_SITES"));
                            var allSites = JSON.fromJson(Files.readString(Path.of(path)), com.google.gson.JsonObject.class);
                            var sites = allSites.getAsJsonArray(pin);
                            Files.writeString(fixture.resolve("water-sites.json"), JSON.toJson(sites));
                            for (var site : sites) {
                                var xyz = site.getAsJsonObject().getAsJsonArray("xyz");
                                int x = xyz.get(0).getAsInt(), y = xyz.get(1).getAsInt(), z = xyz.get(2).getAsInt();
                                generator.prepareNear(x, z);
                                centres.add(new int[]{x >> 4, y >> 4, z >> 4});
                            }
                        }
                    } else { centres.add(new int[]{0,generator.surfaceY(0,0)>>4,0}); centres.add(new int[]{-1,generator.surfaceY(-16,-16)>>4,-1}); }
                    for (int[] c : centres) for(int dx=-1;dx<=1;dx++) for(int dz=-1;dz<=1;dz++) {
                        int x=c[0]+dx,z=c[2]+dz;
                        world.pregenerate(x,z);
                        int ground=generator.surfaceY(x*16+8,z*16+8)>>4; int[] band={ground-1,Math.max(ground+1,generator.skyTopY(x*16+8,z*16+8)>>4)};
                        for(int y=band[0];y<=band[1];y++) coords.add(List.of(x,y,z));
                    }
                    if (currentData && !waterOnly && generator instanceof EarthGenerator) {
                        // The coast and ocean are adjacent fixed sites. Locate a natural shipwreck
                        // or ocean ruin with the old engine, then retain its whole 3x3 neighbourhood.
                        var structures = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
                        int[] ocean = centres.get(2);
                        BlockPos start = generator.locate(structure -> {
                            var id = structures.getKey(structure);
                            return id != null && id.getNamespace().equals("minecraft")
                                    && (id.getPath().contains("shipwreck") || id.getPath().startsWith("ocean_ruin"));
                        }, ocean[0] * 16, ocean[2] * 16, 32);
                        if (start != null) {
                            int sx = start.getX() >> 4, sy = start.getY() >> 4, sz = start.getZ() >> 4;
                            addNeighbourhood(world, coords, sx, sy, sz);
                            String description = generator.structuresAt(start.getX(), start.getY(), start.getZ());
                            var bounds = retainStructure(world, coords, description);
                            Files.writeString(fixture.resolve("structure-search.json"), JSON.toJson(Map.of(
                                    "xyz", List.of(start.getX(), start.getY(), start.getZ()),
                                    "placedCubeBounds", bounds, "structures", description)));
                        }
                        // Match Earth-relative underground heights across both projections.
                        for (int[] centre : centres) {
                            addNeighbourhood(world, coords, centre[0], centre[1] - 4, centre[2]);
                        }
                    }
                    for(int[] c:new int[][]{{-1,-640,-1},{0,768,0}}) for(int dx=-1;dx<=1;dx++) for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++) coords.add(List.of(c[0]+dx,c[1]+dy,c[2]+dz));
                    // Generate sentinel sections while the owning world still has attached structures.
                    // Open a separate storage writer only after that world closes and flushes.
                    var edits = new LinkedHashMap<Long, net.minecraft.nbt.CompoundTag>();
                    CubeCodec codec = new CubeCodec(biomes);
                    for (List<Integer> c : coords) {
                        if (Math.abs(c.get(1) + 640) > 1 && Math.abs(c.get(1) - 768) > 1) continue;
                        int x=c.get(0),y=c.get(1),z=c.get(2);
                        var section=generator.generate(x,y,z);
                        boolean central = c.equals(List.of(-1,-640,-1)) || c.equals(List.of(0,768,0));
                        if(central) section.setBlockState(8,8,8,Blocks.REDSTONE_LAMP.defaultBlockState().setValue(net.minecraft.world.level.block.RedstoneLampBlock.LIT,true),false);
                        if(central) section.setBlockState(9,8,8,Blocks.WATER.defaultBlockState(),false);
                        var ticks = new CubeCodec.PendingTicks(List.of(new CubeCodec.PendingTick<>(new BlockPos(x*16+8,y*16+8,z*16+8),Blocks.REDSTONE_LAMP,3,net.minecraft.world.ticks.TickPriority.NORMAL)), List.of(new CubeCodec.PendingTick<>(new BlockPos(x*16+9,y*16+8,z*16+8),net.minecraft.world.level.material.Fluids.WATER,4,net.minecraft.world.ticks.TickPriority.NORMAL)));
                        List<net.minecraft.nbt.CompoundTag> blockEntities=new ArrayList<>();
                        if(central) {
                            section.setBlockState(8,9,8,Blocks.CHEST.defaultBlockState(),false);
                            var chest=new net.minecraft.nbt.CompoundTag(); chest.putString("id","minecraft:chest"); chest.putInt("x",x*16+8); chest.putInt("y",y*16+9); chest.putInt("z",z*16+8);
                            var item=new net.minecraft.nbt.CompoundTag(); item.putByte("Slot",(byte)0); item.putString("id","minecraft:diamond"); item.putInt("count",3);
                            var inventory=new net.minecraft.nbt.ListTag(); inventory.add(item); chest.put("Items",inventory); blockEntities.add(chest);
                        }
                        var tag=codec.writeGenerated(x,y,z,section,blockEntities,central ? ticks : CubeCodec.PendingTicks.EMPTY); if(central) tag.remove(CubeCodec.UNTOUCHED);
                        edits.put(CubeKey.pack(x,y,z),tag);
                    }
                    world.close(); ((CubicLevel) level).earthplatform$setCubes(null);
                    CubeStorage store = new CubeStorage(active);
                    try {
                        for (var entry : edits.entrySet()) store.put(entry.getKey(), entry.getValue());
                    } finally { store.close(); }
                    if(pin.equals("highlands-v1")) {
                        Files.deleteIfExists(folder.resolve("generator.properties"));
                        Path empty = Files.createDirectory(fixture.resolve("empty-new-world"));
                        CubeGenerator newWorld = CubicSettings.open(empty, SEED, biomes);
                        if (!(newWorld instanceof EarthGenerator)) throw new IllegalStateException("Empty world selected " + newWorld.id());
                        Files.copy(empty.resolve("generator.properties"), fixture.resolve("new-world-generator.properties"));
                        newWorld.detach();
                        CubeGenerator selected=CubicSettings.open(folder,SEED,biomes);
                        if(!selected.id().equals("highlands-v1")) throw new IllegalStateException("No-pin selection changed");
                        Files.copy(folder.resolve("generator.properties"),fixture.resolve("selected-generator.properties"));
                        ServerCubeWorld legacy=new ServerCubeWorld(level,selected);
                        ((CubicLevel)level).earthplatform$setCubes(legacy);
                        // This column lies beyond the original saved footprint.
                        legacy.pregenerate(5,5);
                        int ground=selected.surfaceY(88,88)>>4;
                        for(int y=ground-1;y<=Math.max(ground+1,selected.skyTopY(88,88)>>4);y++) coords.add(List.of(5,y,5));
                        legacy.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                    }
                    List<List<Integer>> all = new ArrayList<>(coords);
                    Files.writeString(fixture.resolve("coordinates.json"), JSON.toJson(Map.of("seed",SEED,"pin",pin,"cubes",all,"heightmaps",java.util.stream.Stream.concat(java.util.stream.Stream.of("surface","sky"),Arrays.stream(Heightmap.Types.values()).map(Enum::name)).toList())));
                    Files.createDirectories(fixture.resolve("pre-dispatch/dimension"));
                    copy(active,fixture.resolve("pre-dispatch/cubes"));
                    // Reopen disk state, exercise the normal synchronous adoption entrypoint.
                    world = new ServerCubeWorld(level,generator); ((CubicLevel)level).earthplatform$setCubes(world);
                    for(List<Integer> c: all) if(world.loadNow(c.get(0),c.get(1),c.get(2))==null) throw new IllegalStateException("Missing cube " + c);
                    heights(world,all,fixture.resolve("pre-dispatch/heightmaps.jsonl"));
                    // Make the two tick-fixture carriers block-ticking before advancing their delays.
                    level.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.START,new net.minecraft.world.level.ChunkPos(-1,-1),2,net.minecraft.util.Unit.INSTANCE);
                    level.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.START,new net.minecraft.world.level.ChunkPos(0,0),2,net.minecraft.util.Unit.INSTANCE);
                    level.getChunk(-1,-1); level.getChunk(0,0);
                    for(int barrier=0;barrier<100 && (!level.shouldTickBlocksAt(net.minecraft.world.level.ChunkPos.asLong(-1,-1)) || !level.shouldTickBlocksAt(net.minecraft.world.level.ChunkPos.asLong(0,0)));barrier++) level.getChunkSource().tick(() -> true,true);
                    if(!level.shouldTickBlocksAt(net.minecraft.world.level.ChunkPos.asLong(-1,-1)) || !level.shouldTickBlocksAt(net.minecraft.world.level.ChunkPos.asLong(0,0))) throw new IllegalStateException("Tick carriers not ready");
                    // Fix the clock and RNG; tick carrier and owed dispatcher on the server thread.
                    for(int tick=0;tick<20;tick++) { server.getWorldData().overworldData().setGameTime(1000+tick); level.random.setSeed(SEED+tick); level.tick(() -> true); world.tick(); }
                    heights(world,all,fixture.resolve("post-simulation/heightmaps.jsonl"));
                    level.save(null, true, false);
                    world.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                    copy(active,fixture.resolve("post-simulation/cubes"));
                    for(String lane:List.of("region","entities")) if(Files.exists(folder.resolve(lane))) copy(folder.resolve(lane),fixture.resolve("post-simulation/dimension/"+lane));
                    // A second storage/engine open validates persistence independently of resident sections.
                    world = new ServerCubeWorld(level,generator); ((CubicLevel)level).earthplatform$setCubes(world);
                    for(List<Integer> c:all) world.loadNow(c.get(0),c.get(1),c.get(2));
                    heights(world,all,fixture.resolve("post-restart/heightmaps.jsonl"));
                    world.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                    Files.createDirectories(fixture.resolve("post-restart/dimension"));
                    copy(active,fixture.resolve("post-restart/cubes"));
                    for(String lane:List.of("region","entities")) if(Files.exists(folder.resolve(lane))) copy(folder.resolve(lane),fixture.resolve("post-restart/dimension/"+lane));
                    Files.writeString(fixture.resolve("rng-inputs.json"), JSON.toJson(CorpusRandom.receipt()));
                    CorpusRandom.end();
                    Files.writeString(fixture.resolve("receipt.json"),JSON.toJson(Map.of("cubes",all.size(),"ticks",20,"restart","storage-and-engine reopen; same JVM","network",online,"pin",pin)));
                }
            }
            Files.writeString(out.resolve("COMPLETE"),"Frozen corpus completed\n");
        } catch(Exception error) { error.printStackTrace(); throw new IllegalStateException("Frozen corpus failed",error); }
        finally { CorpusRandom.end(); server.halt(false); }
    }
    /** The locator identifies a start. Its placed overlay may be at a different height. */
    private static List<List<Integer>> retainStructure(ServerCubeWorld world, Set<List<Integer>> coords,
                                                        String description) {
        var pattern = java.util.regex.Pattern.compile("minecraft:(?:shipwreck[^ ]*|ocean_ruin[^ ]*) box [^;]*?"
                + " cubes x (-?\\d+)\\.\\.(-?\\d+) y (-?\\d+)\\.\\.(-?\\d+) z (-?\\d+)\\.\\.(-?\\d+)");
        var matcher = pattern.matcher(description);
        List<List<Integer>> matches = new ArrayList<>();
        while (matcher.find()) {
            List<Integer> box = new ArrayList<>();
            for (int i = 1; i <= 6; i++) box.add(Integer.parseInt(matcher.group(i)));
            if (box.get(0) > box.get(1) || box.get(2) > box.get(3) || box.get(4) > box.get(5)) continue;
            matches.add(box);
            for (int x = box.get(0) - 1; x <= box.get(1) + 1; x++)
                for (int y = box.get(2) - 1; y <= box.get(3) + 1; y++)
                    for (int z = box.get(4) - 1; z <= box.get(5) + 1; z++)
                        retainCube(world, coords, x, y, z);
        }
        if (matches.isEmpty()) throw new IllegalStateException("Located structure has no placed cubes: " + description);
        return matches;
    }

    private static void retainCube(ServerCubeWorld world, Set<List<Integer>> coords, int x, int y, int z) {
        Cube cube = world.loadNow(x, y, z);
        if (cube == null) throw new IllegalStateException("Failed to load neighbourhood");
        SnapshotCube.retain(cube);
        coords.add(List.of(x, y, z));
    }

    private static void addNeighbourhood(ServerCubeWorld world, Set<List<Integer>> coords,
                                         int x, int y, int z) {
        for (int cx = x - 1; cx <= x + 1; cx++) {
            for (int cy = y - 1; cy <= y + 1; cy++) {
                for (int cz = z - 1; cz <= z + 1; cz++) {
                    retainCube(world, coords, cx, cy, cz);
                }
            }
        }
    }

    /** The frozen post-simulation snapshots contain three overdue water ticks. */
    private static void replayCarriers(MinecraftServer server, ServerLevel level, ServerCubeWorld world,
                                       Path fixture) throws Exception {
        var data = server.getWorldData().overworldData();
        data.setGameTime(1020);
        var positions = List.of(new BlockPos(9, 12296, 8), new BlockPos(9, 12295, 8),
                                new BlockPos(-7, -10232, -8));
        var fluids = List.of(net.minecraft.world.level.material.Fluids.WATER,
                             net.minecraft.world.level.material.Fluids.FLOWING_WATER,
                             net.minecraft.world.level.material.Fluids.WATER);
        var chunks = level.getChunkSource();
        for (int column : List.of(-1, 0)) {
            var pos = new net.minecraft.world.level.ChunkPos(column, column);
            chunks.addRegionTicket(net.minecraft.server.level.TicketType.START, pos, 2, net.minecraft.util.Unit.INSTANCE);
            level.getChunk(column, column);
        }
        // Vanilla LevelTicks gates on entity data and the ticking chunk future.
        // A distance-manager ticket alone can become ready before either one.
        var clock = server.tickRateManager();
        boolean frozen = clock.isFrozen();
        clock.setFrozen(true);
        clock.tick();
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        try {
            server.managedBlock(() -> {
                boolean ready = true;
                for (int column : List.of(-1, 0)) {
                    long key = net.minecraft.world.level.ChunkPos.asLong(column, column);
                    boolean entities = level.areEntitiesLoaded(key), ticking = chunks.isPositionTicking(key);
                    if (System.nanoTime() > deadline && (!entities || !ticking)) {
                        throw new IllegalStateException("Carrier " + column + " entities=" + entities
                                + " tickingChunk=" + ticking + " ticket=" + level.shouldTickBlocksAt(key));
                    }
                    ready &= entities && ticking;
                }
                if (!ready) {
                    chunks.pollTask();
                    level.tick(() -> true);
                }
                return ready;
            });
        } finally {
            clock.setFrozen(frozen);
            clock.tick();
        }
        for (int i = 0; i < positions.size(); i++) {
            BlockPos pos = positions.get(i);
            if (!level.shouldTickBlocksAt(new net.minecraft.world.level.ChunkPos(pos).toLong())
                    || !level.getFluidTicks().hasScheduledTick(pos, fluids.get(i))) {
                throw new IllegalStateException("Persisted carrier tick missing or not ready at " + pos);
            }
        }
        // The frozen pins have different stopped water fronts. Measure the next
        // dry block, retaining its exact XYZ and outcome as comparison data.
        BlockPos downstream = positions.get(1).below();
        while (downstream.getY() >= 12288 && level.getFluidState(downstream).is(net.minecraft.tags.FluidTags.WATER)) {
            downstream = downstream.below();
        }
        if (downstream.getY() < 12288 || !level.getFluidState(downstream).isEmpty()) {
            throw new IllegalStateException("Replay witness already contains fluid before dispatch");
        }
        for (int tick = 0; tick < 20; tick++) {
            data.setGameTime(1020 + tick);
            level.random.setSeed(SEED + 20 + tick);
            level.tick(() -> true);
            world.tick();
        }
        Files.writeString(fixture.resolve("carrier-observation.json"), JSON.toJson(Map.of(
                "gameTime", level.getGameTime(), "runsNormally", clock.runsNormally(),
                "source", fluidState(level, positions.get(0)),
                "falling", fluidState(level, positions.get(1)),
                "downstream", fluidState(level, downstream),
                "fallingTickStillScheduled", level.getFluidTicks().hasScheduledTick(positions.get(1), fluids.get(1)))));
        if (level.getFluidTicks().hasScheduledTick(positions.get(1), fluids.get(1))) {
            throw new IllegalStateException("Saved falling-water tick is still scheduled after replay");
        }
        if (fixture.getFileName().toString().equals("highlands-v1")
                && !level.getFluidState(downstream).is(net.minecraft.tags.FluidTags.WATER)) {
            throw new IllegalStateException("Expected falling water at " + downstream);
        }
        Files.writeString(fixture.resolve("live-carriers.json"), JSON.toJson(Map.of(
                "loadedObligations", 3, "ticks", 20, "witnessXYZ", List.of(downstream.getX(), downstream.getY(), downstream.getZ()),
                "fluid", fluidState(level, downstream))));
    }

    private static Map<String, Object> fluidState(ServerLevel level, BlockPos pos) {
        var state = level.getFluidState(pos);
        var falling = net.minecraft.world.level.material.FlowingFluid.FALLING;
        return Map.of("id", net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(state.getType()).toString(),
                "amount", state.getAmount(), "source", state.isSource(),
                "falling", state.hasProperty(falling) && state.getValue(falling));
    }

    private static void heights(ServerCubeWorld world,List<List<Integer>> cubes,Path path) throws Exception {
        Files.createDirectories(path.getParent());
        try(var writer=Files.newBufferedWriter(path)) {
            for(List<Integer> c:cubes) for(int z=0;z<16;z++) for(int x=0;x<16;x++) {
                int bx=c.get(0)*16+x,bz=c.get(2)*16+z;
                Map<String,Integer> values=new LinkedHashMap<>();
                values.put("surface",world.generator().surfaceY(bx,bz)); values.put("sky",world.skyTop(bx,bz));
                for(var type:Heightmap.Types.values()) values.put(type.name(),world.heightTop(type,bx,bz));
                for(var entry:values.entrySet()) { writer.write(JSON.toJson(Map.of("cube",c,"xyz",List.of(bx,c.get(1)*16,bz),"type",entry.getKey(),"value",entry.getValue()))); writer.newLine(); }
            }
        }
    }
    private static void copy(Path from,Path to) throws Exception {
        Files.createDirectories(to);
        try(var files=Files.walk(from)) { for(Path file:files.toList()) if(Files.isRegularFile(file)) { Path target=to.resolve(from.relativize(file)); Files.createDirectories(target.getParent()); Files.copy(file,target); } }
    }
}
