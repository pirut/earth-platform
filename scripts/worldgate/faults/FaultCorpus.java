package io.earthplatform.minecraft.diagnostics;

import com.google.gson.Gson;
import io.earthplatform.minecraft.cubic.*;
import io.earthplatform.minecraft.cubic.gen.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.ticks.TickPriority;

/**
 * Opt-in old-engine fault traces on a real dedicated server: owed block and fluid ticks in edited cubes, the vanilla carrier
 * chunks they depend on, and the two saves (carrier first, then cubes, as {@code ServerLevel.save} does it).
 * Selected by the environment, never active in an ordinary world:
 * <ul>
 * <li>{@code EARTH_FAULT_OUTPUT}: directory for {@code trace.jsonl} (appended) and the kill marker.</li>
 * <li>{@code EARTH_FAULT_MODE}: {@code script} (seed the fixture, run three rounds), {@code verify} (restart on what is on disk and run on),
 *     {@code io} (injected I/O failures inside one JVM), {@code damaged} (a malformed saved cube read by the real engine).</li>
 * <li>{@code EARTH_FAULT_KILL}: a boundary label; the server thread writes {@code kill-marker} with its pid and parks until killed from outside.</li>
 * </ul>
 */
public final class FaultCorpus {
    private static final Gson JSON = new Gson();
    private static final long SEED = 339088L;
    private static final int[][] CUBES = {{2, 768, -1}, {3, 768, -1}, {10, 768, -1}};

    private FaultCorpus() {}

    public static boolean active() { return System.getenv("EARTH_FAULT_OUTPUT") != null; }

    /** One owed tick of the real-server fixture. */
    private record Fx(String id, boolean fluid, int cube, int dx, int dy, int dz, int delay) {
        BlockPos pos() { return new BlockPos(CUBES[cube][0] * 16 + dx, CUBES[cube][1] * 16 + dy, CUBES[cube][2] * 16 + dz); }
    }

    private static final List<Fx> FIXTURE = List.of(
            new Fx("b0", false, 0, 8, 8, 8, 3), new Fx("b1", false, 0, 9, 8, 8, 0),
            new Fx("f0", true, 0, 8, 12, 8, 4), new Fx("f1", true, 0, 12, 12, 8, 30),
            new Fx("b4", false, 1, 8, 8, 8, 2), new Fx("f2", true, 1, 8, 12, 8, 1),
            new Fx("b5", false, 2, 8, 8, 8, 5));

    private static final class Run {
        final MinecraftServer server;
        final ServerLevel level;
        final Path out, active;
        final String killAt;
        final CubeGenerator generator;
        final net.minecraft.core.Registry<net.minecraft.world.level.biome.Biome> biomes;
        ServerCubeWorld world;
        int tick;
        Run(MinecraftServer server, ServerLevel level, Path out, Path active, String killAt, CubeGenerator generator) {
            this.server = server; this.level = level; this.out = out; this.active = active; this.killAt = killAt; this.generator = generator;
            this.biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        }
    }

    public static void run(MinecraftServer server) {
        Path out = Path.of(System.getenv("EARTH_FAULT_OUTPUT")).toAbsolutePath();
        String mode = Optional.ofNullable(System.getenv("EARTH_FAULT_MODE")).orElse("script");
        String kill = Optional.ofNullable(System.getenv("EARTH_FAULT_KILL")).orElse("");
        try {
            Files.createDirectories(out);
            ServerLevel level = server.getLevel(Cubic.LEVEL);
            if (level == null) throw new IllegalStateException("Missing cubic level");
            Path folder = DimensionType.getStorageFolder(level.dimension(), server.getWorldPath(LevelResource.ROOT));
            ((ServerCubeWorld) CubicLevel.of(level)).close();
            ((CubicLevel) level).earthplatform$setCubes(null);
            level.getGameRules().getRule(GameRules.RULE_RANDOMTICKING).set(0, server);
            level.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
            level.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
            var biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
            Run run = new Run(server, level, out, folder.resolve("cubes"), kill, new HighlandsGenerator(SEED, biomes));
            emit(run, "start", Map.of("mode", mode, "kill", kill, "pid", ProcessHandle.current().pid(), "folder", folder.toString()));
            switch (mode) {
                case "script" -> script(run, folder);
                case "verify" -> verify(run, folder);
                case "io" -> io(run, folder);
                case "damaged" -> damaged(run, folder);
                default -> throw new IllegalArgumentException(mode);
            }
            Files.writeString(out.resolve("COMPLETE"), "done\n");
        } catch (Throwable error) {
            error.printStackTrace();
            try { Files.writeString(out.resolve("FAILED"), String.valueOf(error) + "\n"); } catch (Exception ignored) {}
            throw new IllegalStateException("Fault corpus failed", error);
        } finally { server.halt(false); }
    }

    // ------------------------------------------------------------------------------------------------------

    private static void emit(Run run, String label, Map<String, Object> data) throws Exception {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("label", label);
        line.putAll(data);
        Files.writeString(run.out.resolve("trace.jsonl"), JSON.toJson(line) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** A boundary: records what is observable, then parks for good when it is the one to die at. */
    private static void boundary(Run run, String label) throws Exception {
        emit(run, label, snapshot(run));
        if (label.equals(run.killAt)) {
            Files.writeString(run.out.resolve("kill-marker"), ProcessHandle.current().pid() + "\n" + label + "\n");
            while (true) Thread.sleep(1000);
        }
    }

    private static Map<String, Object> snapshot(Run run) throws Exception {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("tick", run.tick);
        s.put("gameTime", run.level.getGameTime());
        // Live effects: a lit lamp turns off when its tick runs; water spreads one block down when its tick runs.
        Map<String, Object> live = new LinkedHashMap<>();
        for (Fx fx : FIXTURE) live.put(fx.id(), observe(run.level, fx, false));
        s.put("liveEffects", live);
        s.put("carrierScheduledBlockTicks", run.level.getBlockTicks().count());
        s.put("carrierScheduledFluidTicks", run.level.getFluidTicks().count());
        s.put("durableCubes", durable(run));
        s.put("carrierFiles", carrierFiles(run));
        return s;
    }

    private static String observe(ServerLevel level, Fx fx, boolean durable) {
        BlockPos pos = fx.pos();
        if (fx.fluid()) return level.getBlockState(pos).getFluidState().isEmpty() ? "no fluid at source" : "source " + level.getBlockState(pos).getFluidState().isSource() + ", below=" + level.getBlockState(pos.below()).getBlock().builtInRegistryHolder().key().location().getPath();
        var state = level.getBlockState(pos);
        return state.getBlock().builtInRegistryHolder().key().location().getPath() + (state.hasProperty(RedstoneLampBlock.LIT) ? " lit=" + state.getValue(RedstoneLampBlock.LIT) : "");
    }

    /** What a restart would find: each fixture cube's owed ticks and lamp state, read from the region files on disk right now. */
    private static Map<String, Object> durable(Run run) {
        Map<String, Object> out = new LinkedHashMap<>();
        CubeStorage storage = new CubeStorage(run.active);
        CubeCodec codec = new CubeCodec(run.biomes);
        try {
            for (int[] c : CUBES) {
                long key = CubeKey.pack(c[0], c[1], c[2]);
                CompoundTag tag = storage.read(key);
                if (tag == null) { out.put(CubeKey.toString(key), "absent"); continue; }
                CubeCodec.PendingTicks ticks = CubeCodec.readPendingTicks(tag, key);
                List<String> owed = new ArrayList<>();
                for (var t : ticks.blocks()) owed.add("block " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(t.type()).getPath() + "@" + t.x() + "," + t.y() + "," + t.z() + " d" + t.delay());
                for (var t : ticks.fluids()) owed.add("fluid " + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(t.type()).getPath() + "@" + t.x() + "," + t.y() + "," + t.z() + " d" + t.delay());
                var decoded = codec.read(tag, key);
                List<String> lamps = new ArrayList<>();
                for (Fx fx : FIXTURE) if (!fx.fluid() && CUBES[fx.cube()][0] == c[0] && CUBES[fx.cube()][2] == c[2]) {
                    var state = decoded.section().getBlockState(fx.dx(), fx.dy(), fx.dz());
                    lamps.add(fx.id() + "=" + state.getBlock().builtInRegistryHolder().key().location().getPath() + (state.hasProperty(RedstoneLampBlock.LIT) ? " lit=" + state.getValue(RedstoneLampBlock.LIT) : ""));
                }
                out.put(CubeKey.toString(key), Map.of("owed", owed, "blocks", lamps, "untouchedFlag", tag.getBoolean(CubeCodec.UNTOUCHED)));
            }
        } catch (Exception failure) { out.put("error", failure.toString()); }
        return out;
    }

    private static Map<String, Object> carrierFiles(Run run) throws Exception {
        Map<String, Object> out = new TreeMap<>();
        Path region = run.active.getParent().resolve("region");
        if (!Files.isDirectory(region)) return out;
        try (var files = Files.list(region)) {
            for (Path file : files.sorted().toList()) {
                byte[] bytes = Files.readAllBytes(file);
                out.put(file.getFileName().toString(), bytes.length + " bytes sha256 " + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 16));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------

    private static void seed(Run run) throws Exception {
        CubeStorage store = new CubeStorage(run.active);
        try {
            CubeCodec codec = new CubeCodec(run.biomes);
            for (int c = 0; c < CUBES.length; c++) {
                int x = CUBES[c][0], y = CUBES[c][1], z = CUBES[c][2];
                var section = run.generator.generate(x, y, z);
                List<CubeCodec.PendingTick<net.minecraft.world.level.block.Block>> blocks = new ArrayList<>();
                List<CubeCodec.PendingTick<net.minecraft.world.level.material.Fluid>> fluids = new ArrayList<>();
                for (Fx fx : FIXTURE) {
                    if (fx.cube() != c) continue;
                    if (fx.fluid()) {
                        boolean lava = fx.id().equals("f1");
                        section.setBlockState(fx.dx(), fx.dy(), fx.dz(), (lava ? Blocks.LAVA : Blocks.WATER).defaultBlockState(), false);
                        fluids.add(new CubeCodec.PendingTick<>(fx.pos(), lava ? Fluids.LAVA : Fluids.WATER, fx.delay(), TickPriority.NORMAL));
                    } else {
                        section.setBlockState(fx.dx(), fx.dy(), fx.dz(), Blocks.REDSTONE_LAMP.defaultBlockState().setValue(RedstoneLampBlock.LIT, true), false);
                        blocks.add(new CubeCodec.PendingTick<>(fx.pos(), Blocks.REDSTONE_LAMP, fx.delay(), TickPriority.NORMAL));
                    }
                }
                CompoundTag tag = codec.writeGenerated(x, y, z, section, List.of(), new CubeCodec.PendingTicks(blocks, fluids));
                tag.remove(CubeCodec.UNTOUCHED);
                store.put(CubeKey.pack(x, y, z), tag);
            }
        } finally { store.close(); }
    }

    /** Opens the engine on whatever is on disk, makes the carrier chunks tick, adopts the fixture cubes and every face neighbour. */
    private static void open(Run run) throws Exception {
        run.world = new ServerCubeWorld(run.level, run.generator);
        ((CubicLevel) run.level).earthplatform$setCubes(run.world);
        run.server.getWorldData().overworldData().setGameTime(1000);
        for (int[] c : CUBES) {
            ChunkPos carrier = new ChunkPos(c[0], c[2]);
            run.level.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.START, carrier, 2, net.minecraft.util.Unit.INSTANCE);
            run.level.getChunk(carrier.x, carrier.z);
        }
        for (int barrier = 0; barrier < 200 && !carriersTicking(run); barrier++) run.level.getChunkSource().tick(() -> true, true);
        if (!carriersTicking(run)) throw new IllegalStateException("Carriers not ticking");
        for (int[] c : CUBES) {
            if (run.world.loadNow(c[0], c[1], c[2]) == null) throw new IllegalStateException("Missing fixture cube");
            for (int[] d : new int[][]{{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}})
                if (run.world.loadNow(c[0] + d[0], c[1] + d[1], c[2] + d[2]) == null) throw new IllegalStateException("Missing neighbour");
        }
    }

    private static boolean carriersTicking(Run run) {
        for (int[] c : CUBES) if (!run.level.shouldTickBlocksAt(ChunkPos.asLong(c[0], c[2]))) return false;
        return true;
    }

    private static void step(Run run) {
        run.tick++;
        run.server.getWorldData().overworldData().setGameTime(1000 + run.tick);
        run.level.random.setSeed(SEED + run.tick);
        run.level.tick(() -> true);
        run.world.tick();
    }

    private static void script(Run run, Path folder) throws Exception {
        seed(run);
        boundary(run, "seeded");
        open(run);
        boundary(run, "adopted");
        for (int round = 1; round <= 3; round++) {
            step(run); boundary(run, "r" + round + ".t1");
            step(run); boundary(run, "r" + round + ".t2");
            boundary(run, "r" + round + ".pre-save");
            if (round < 3) {
                // The vanilla level save writes the carrier chunks first; the cube save follows inside ServerLevel.save.
                run.level.getChunkSource().save(true);
                boundary(run, "r" + round + ".after-carrier");
                CubicEvents.save(run.level);
                boundary(run, "r" + round + ".after-cubes");
            } else {
                run.level.save(null, true, false);
                boundary(run, "r3.after-level-save");
            }
        }
        for (int t = 0; t < 2; t++) step(run);
        boundary(run, "r4.t2");
        run.world.close();
        ((CubicLevel) run.level).earthplatform$setCubes(null);
        boundary(run, "closed");
        run.level.save(null, true, false);
        boundary(run, "closed.carrier-saved");
    }

    private static void verify(Run run, Path folder) throws Exception {
        boundary(run, "disk-on-arrival");
        open(run);
        boundary(run, "verify.adopted");
        for (int t = 0; t < 40; t++) {
            step(run);
            if (t < 12 || t % 10 == 9) boundary(run, "verify.t" + (t + 1));
        }
        run.world.save();
        run.level.save(null, true, false);
        run.world.close();
        ((CubicLevel) run.level).earthplatform$setCubes(null);
        boundary(run, "verify.closed");
    }

    // ------------------------------------------------------------------------------------------------------
    // Injected I/O failures on the real server, in one JVM.

    private static volatile Path rejectCarrierDirectory;
    private static final java.util.concurrent.atomic.AtomicInteger rejectedWrites = new java.util.concurrent.atomic.AtomicInteger();

    public static void checkCarrierWrite(Path region, ChunkPos chunk) throws java.io.IOException {
        Path directory = rejectCarrierDirectory;
        if (directory != null && region.toAbsolutePath().normalize().getParent().equals(directory)) {
            rejectedWrites.incrementAndGet();
            throw new java.io.IOException("Worldgate injected carrier write failure for " + chunk + " in " + region);
        }
    }

    private static void io(Run run, Path folder) throws Exception {
        seed(run);
        open(run);
        for (int t = 0; t < 2; t++) step(run);
        boundary(run, "io.ready");
        Path cubes = run.active, carrier = folder.resolve("region");

        // A directory permission change cannot invalidate an already-open .mca channel.
        // Reject writes inside the actual carrier write method, before bytes change.
        rejectedWrites.set(0);
        rejectCarrierDirectory = carrier.toAbsolutePath().normalize();
        String carrierResult;
        try { run.level.getChunkSource().save(true); carrierResult = "returned normally"; }
        catch (Exception failure) { carrierResult = "threw " + failure; }
        finally { rejectCarrierDirectory = null; }
        int failures = rejectedWrites.get();
        emit(run, "io.carrier-save-injected", Map.of("result", carrierResult, "rejectedWrites", failures, "afterwards", snapshot(run)));
        if (failures == 0) throw new IllegalStateException("Carrier write injection never fired");
        CubicEvents.save(run.level);
        emit(run, "io.cube-save-after-failed-carrier-save", snapshot(run));

        // 2. The cube save cannot write: the cube region directory is read-only.
        for (int t = 0; t < 2; t++) step(run);
        setWritable(cubes, false);
        String cubeResult;
        try { run.world.save(); cubeResult = "returned normally"; }
        catch (Throwable failure) { cubeResult = "threw " + failure; }
        finally { setWritable(cubes, true); }
        emit(run, "io.cube-save-unwritable", Map.of("result", cubeResult, "afterwards", snapshot(run)));
        // Retry with the directory writable again.
        run.world.save();
        emit(run, "io.cube-save-retried", snapshot(run));
        run.world.close();
        ((CubicLevel) run.level).earthplatform$setCubes(null);
        emit(run, "io.closed", snapshot(run));
    }

    private static void setWritable(Path path, boolean writable) throws Exception {
        Files.setPosixFilePermissions(path, PosixFilePermissionsSupport.of(writable));
    }

    private static final class PosixFilePermissionsSupport {
        static Set<java.nio.file.attribute.PosixFilePermission> of(boolean writable) {
            return java.nio.file.attribute.PosixFilePermissions.fromString(writable ? "rwxr-xr-x" : "r-xr-xr-x");
        }
    }

    // ------------------------------------------------------------------------------------------------------
    // A malformed saved cube read by the real engine.

    private static void damaged(Run run, Path folder) throws Exception {
        seed(run);
        // Damage the owed cube's block palette in place, then keep the original bytes to compare.
        CubeStorage store = new CubeStorage(run.active);
        long key = CubeKey.pack(CUBES[0][0], CUBES[0][1], CUBES[0][2]);
        CompoundTag tag = store.read(key).copy();
        tag.remove("blocks");
        store.put(key, tag);
        store.close();
        Map<String, Object> before = Map.of("regionFiles", regionHashes(run));
        emit(run, "damaged.seeded", before);
        open(run);
        emit(run, "damaged.opened", Map.of("cubeLoaded", run.world.loadNow(CUBES[0][0], CUBES[0][1], CUBES[0][2]) != null, "durable", durable(run)));
        // Is the region still byte-identical after a save and a close, with the engine having regenerated a stand-in?
        run.world.save();
        emit(run, "damaged.saved-unedited", Map.of("regionFiles", regionHashes(run)));
        // Edit the regenerated stand-in, as a player would, and save.
        var cube = run.world.loadNow(CUBES[0][0], CUBES[0][1], CUBES[0][2]);
        cube.set(1, 1, 1, Blocks.STONE.defaultBlockState(), false);
        cube.markModified();
        run.world.save();
        emit(run, "damaged.saved-after-edit", Map.of("regionFiles", regionHashes(run), "durable", durable(run)));
        run.world.close();
        ((CubicLevel) run.level).earthplatform$setCubes(null);
        emit(run, "damaged.closed", Map.of("regionFiles", regionHashes(run)));
    }

    private static Map<String, Object> regionHashes(Run run) throws Exception {
        Map<String, Object> out = new TreeMap<>();
        try (var files = Files.list(run.active)) {
            for (Path file : files.sorted().toList()) out.put(file.getFileName().toString(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))).substring(0, 16));
        }
        return out;
    }
}
