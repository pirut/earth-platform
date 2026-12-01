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
            Path cache = Path.of(System.getProperty("earthplatform.baseline.cache"));
            try (TerrariumTileSource tiles = new TerrariumTileSource(TerrariumTileSource.AWS_TERRAIN_TILES, cache, online, 256, 8, Duration.ofSeconds(20))) {
                for (String pin : List.of("highlands-v1", "web-mercator-v1", "bte-dymaxion-v1")) {
                    Path fixture = out.resolve(pin); Files.createDirectories(fixture);
                    // Each fixture has its own region root; only these agent-created files are moved.
                    Path active = folder.resolve("cubes");
                    if (Files.exists(active)) {
                        Path previous = folder.resolve("cubes-before-" + pin);
                        if (Files.exists(previous)) throw new IllegalStateException("Refusing reused run directory");
                        Files.move(active, previous);
                    }
                    var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
                    Files.writeString(fixture.resolve("inputs.json"),JSON.toJson(Map.of(
                        "java",System.getProperty("java.runtime.version"),"vm",System.getProperty("java.vm.name"),
                        "structures",false,"seed",SEED,"elevation","terrarium-v1","cover","disabled",
                        "biomes",biomes.keySet().stream().map(Object::toString).sorted().toList(),
                        "blocks",net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet().stream().map(Object::toString).sorted().toList(),
                        "projection",pin)));

                    CubeGenerator generator;
                    if (pin.equals("highlands-v1")) generator = new HighlandsGenerator(SEED, biomes);
                    else generator = new EarthGenerator(SEED, biomes, EarthSettings.at(37.745, -119.59, pin), tiles, null, null, null, null);
                    String properties="generator="+generator.id()+"\n";
                    if(generator instanceof EarthGenerator earth) properties += "earth.latitude=37.745\nearth.longitude=-119.59\nearth.metresPerBlock="+earth.settings().metresPerBlock()+"\nearth.projection="+pin+"\nearth.elevation=terrarium-v1\nearth.caves="+SurfaceGenerator.VANILLA_CAVES+"\n";
                    Files.writeString(folder.resolve("generator.properties"),properties);
                    Files.writeString(fixture.resolve("generator.properties"),properties);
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
                        heights(reopened,resumed,fixture.resolve("post-restart/heightmaps.jsonl"));
                        reopened.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                        Files.createDirectories(fixture.resolve("post-restart/dimension"));
                    copy(active,fixture.resolve("post-restart/cubes"));
                        Path carrier=source.resolve("post-simulation/dimension");
                        if(Files.exists(carrier)) copy(carrier,fixture.resolve("post-restart/dimension"));
                        Files.writeString(fixture.resolve("receipt.json"),JSON.toJson(Map.of("restart","fresh JVM; cube regions reloaded; carrier copied offline, not reloaded", "source",source.toString(),"cubes",resumed.size())));
                        continue;
                    }
                    ServerCubeWorld world = new ServerCubeWorld(level, generator);
                    ((CubicLevel) level).earthplatform$setCubes(world);
                    server.getWorldData().overworldData().setGameTime(1000); level.setDayTime(6000); level.random.setSeed(SEED);
                    LinkedHashSet<List<Integer>> coords = new LinkedHashSet<>();
                    List<int[]> centres = new ArrayList<>();
                    if (generator instanceof EarthGenerator earth) {
                        for (double[] place : new double[][] {{37.745,-119.59},{36.96,-122.02},{46.58,8.41},{47.0,10.0},{45.0,0}}) {
                            double[] xz = earth.grid().toBlock(place[0],place[1]);
                            int cx = ((int)Math.floor(xz[0])) >> 4, cz = ((int)Math.floor(xz[1])) >> 4;
                            centres.add(new int[]{cx, generator.surfaceY(cx*16,cz*16)>>4, cz});
                        }
                    } else { centres.add(new int[]{0,generator.surfaceY(0,0)>>4,0}); centres.add(new int[]{-1,generator.surfaceY(-16,-16)>>4,-1}); }
                    for (int[] c : centres) for(int dx=-1;dx<=1;dx++) for(int dz=-1;dz<=1;dz++) {
                        int x=c[0]+dx,z=c[2]+dz;
                        world.pregenerate(x,z);
                        int ground=generator.surfaceY(x*16+8,z*16+8)>>4; int[] band={ground-1,Math.max(ground+1,generator.skyTopY(x*16+8,z*16+8)>>4)};
                        for(int y=band[0];y<=band[1];y++) coords.add(List.of(x,y,z));
                    }
                    for(int[] c:new int[][]{{-1,-640,-1},{0,768,0}}) for(int dx=-1;dx<=1;dx++) for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++) coords.add(List.of(c[0]+dx,c[1]+dy,c[2]+dz));
                    world.close(); ((CubicLevel) level).earthplatform$setCubes(null);
                    // Explicit deep/high edited fixtures, with both owed tick lanes before dispatch.
                    CubeStorage store = new CubeStorage(active);
                    try {
                        CubeCodec codec = new CubeCodec(biomes);
                        for (List<Integer> c : coords) {
                            if(c.get(1)>-600 && c.get(1)<700) continue;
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
                            store.put(CubeKey.pack(x,y,z),tag);
                        }
                    }
                    finally { store.close(); }
                    if(pin.equals("highlands-v1")) {
                        Files.deleteIfExists(folder.resolve("generator.properties"));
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
                    world.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                    copy(active,fixture.resolve("post-simulation/cubes"));
                    level.save(null,true,false);
                    for(String lane:List.of("region","entities")) if(Files.exists(folder.resolve(lane))) copy(folder.resolve(lane),fixture.resolve("post-simulation/dimension/"+lane));
                    // A second storage/engine open validates persistence independently of resident sections.
                    world = new ServerCubeWorld(level,generator); ((CubicLevel)level).earthplatform$setCubes(world);
                    for(List<Integer> c:all) world.loadNow(c.get(0),c.get(1),c.get(2));
                    heights(world,all,fixture.resolve("post-restart/heightmaps.jsonl"));
                    world.close(); ((CubicLevel)level).earthplatform$setCubes(null);
                    Files.createDirectories(fixture.resolve("post-restart/dimension"));
                    copy(active,fixture.resolve("post-restart/cubes"));
                    for(String lane:List.of("region","entities")) if(Files.exists(folder.resolve(lane))) copy(folder.resolve(lane),fixture.resolve("post-restart/dimension/"+lane));
                    Files.writeString(fixture.resolve("receipt.json"),JSON.toJson(Map.of("cubes",all.size(),"ticks",20,"restart","storage-and-engine reopen; same JVM","network",online,"pin",pin)));
                }
            }
            Files.writeString(out.resolve("COMPLETE"),"Frozen corpus completed\n");
        } catch(Exception error) { error.printStackTrace(); throw new IllegalStateException("Frozen corpus failed",error); }
        finally { server.halt(false); }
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
