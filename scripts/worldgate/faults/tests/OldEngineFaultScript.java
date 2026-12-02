package io.earthplatform.minecraft.cubic;

import io.earthplatform.minecraft.cubic.gen.SurfacePacketFixtures;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.TickPriority;

/**
 * The old engine's owed-tick persistence pipeline, driven through its own production classes: {@link CubeCodec} encodes
 * and decodes, {@link ServerCubeWorld.PendingTickDispatcher} counts delays down and runs ticks, and {@link CubeStorage}
 * puts and flushes the 8x8x8-cube region files. Only the cube bodies and the "effect" a tick leaves behind (a list
 * of executed fixture IDs written into the same cube tag, as a changed block would be) are stand-ins.
 *
 * <p>The same script runs in the test JVM (injected I/O failures) and in a child JVM that is killed (process death).
 */
final class OldEngineFaultScript {
    private OldEngineFaultScript() {}

    /** One owed tick of the fixture. Cube is derived from the absolute position. */
    record Fx(String id, String lane, String registry, int x, int y, int z, int delay, TickPriority priority) {
        long cube() { return CubeKey.ofBlock(new BlockPos(x, y, z)); }
        String describe() { return id + " " + lane + " " + registry + " (" + x + "," + y + "," + z + ") delay " + delay + " " + priority.name(); }
    }

    static final long CUBE_C = CubeKey.pack(2, 3, -1), CUBE_N = CubeKey.pack(3, 3, -1), CUBE_R = CubeKey.pack(10, 3, -1);
    static final long[] CUBES = {CUBE_C, CUBE_N, CUBE_R};
    static final String FILE_A = "r.0.0.-1.nbt", FILE_B = "r.1.0.-1.nbt";

    static final List<Fx> FIXTURE = List.of(
            new Fx("b0", "block", "minecraft:redstone_lamp", 40, 56, -8, 3, TickPriority.NORMAL),
            new Fx("b1", "block", "minecraft:sand", 41, 56, -8, 0, TickPriority.HIGH),
            new Fx("b2", "block", "minecraft:redstone_torch", 42, 57, -9, 3, TickPriority.EXTREMELY_HIGH),
            new Fx("b3", "block", "minecraft:redstone_lamp", 40, 56, -8, 3, TickPriority.NORMAL),
            new Fx("f0", "fluid", "minecraft:water", 43, 56, -8, 4, TickPriority.NORMAL),
            new Fx("f1", "fluid", "minecraft:lava", 44, 56, -8, 30, TickPriority.LOW),
            new Fx("b4", "block", "minecraft:sand", 50, 56, -8, 2, TickPriority.NORMAL),
            new Fx("f2", "fluid", "minecraft:water", 51, 56, -8, 1, TickPriority.NORMAL),
            new Fx("b5", "block", "minecraft:redstone_lamp", 170, 56, -8, 5, TickPriority.NORMAL));

    /** Ticks per flush: flush 1 after tick 2, flush 2 after tick 4, flush 3 after tick 6. */
    static final int TICKS_PER_FLUSH = 2, FLUSHES = 3;
    /** Round 4 puts after two more ticks and is never flushed explicitly: the final save inside close writes it. */
    static final int ROUNDS = 4;

    // ---------------------------------------------------------------------------------------------------------
    // Fault plan

    enum Action { THROW, KILL }

    /** At the Nth time {@code point} happens on a file matching {@code file}, during flush {@code flush} (-1: any), do {@code action}. */
    record Rule(String point, String file, int flush, int occurrence, Action action, boolean persistent) {
        boolean matches(String p, String name, int currentFlush) {
            return point.equals(p) && Pattern.matches(file, name) && (flush < 0 || flush == currentFlush);
        }
        String spec() { return point + "|" + file + "|" + flush + "|" + occurrence + "|" + action + "|" + persistent; }
        static Rule parse(String spec) {
            String[] s = spec.split("\\|");
            return new Rule(s[0], s[1], Integer.parseInt(s[2]), Integer.parseInt(s[3]), Action.valueOf(s[4]), Boolean.parseBoolean(s[5]));
        }
    }

    interface Sink { void event(Map<String, Object> event); }

    /** Records every file operation the production storage makes, and applies the rules. */
    static final class Plan implements FaultFileSystem.Hook {
        final List<Rule> rules = new ArrayList<>();
        final Map<String, Integer> counts = new TreeMap<>();
        final Sink sink;
        final Path killMarker;
        volatile int flush;
        volatile boolean tracing = true;
        final List<String> trace = new ArrayList<>();
        Plan(Sink sink, Path killMarker) { this.sink = sink; this.killMarker = killMarker; }
        Plan rule(Rule rule) { rules.add(rule); return this; }

        /** A boundary in the script itself (no file): rules for these use the file pattern {@code -}. */
        void mark(String point) {
            try { at(point, Path.of("-")); }
            catch (IOException impossible) { throw new IllegalStateException(impossible); }
        }

        @Override public void at(String point, Path path) throws IOException {
            Path fileName = path.getFileName();
            String name = fileName == null ? "" : fileName.toString();
            // Temporary files are r.X.Y.Z.nbt.<hex>.tmp: report them as the region they belong to.
            String owner = name.endsWith(".tmp") && name.contains(".nbt.") ? name.substring(0, name.indexOf(".nbt.") + 4) : name;
            String key = flush + ":" + point + ":" + owner;
            int nth;
            synchronized (this) { nth = counts.merge(key, 1, Integer::sum); if (tracing) trace.add(key + "#" + nth); }
            Map<String, Object> io = new LinkedHashMap<>();
            io.put("ev", "io"); io.put("flush", flush); io.put("point", point); io.put("file", owner); io.put("nth", nth);
            sink.event(io);
            for (Rule rule : rules) {
                if (!rule.matches(point, owner, flush)) continue;
                if (rule.persistent ? nth >= rule.occurrence : nth == rule.occurrence) {
                    Map<String, Object> hit = new LinkedHashMap<>();
                    hit.put("ev", "fault"); hit.put("rule", rule.spec()); hit.put("flush", flush); hit.put("file", owner); hit.put("point", point); hit.put("nth", nth);
                    sink.event(hit);
                    if (rule.action == Action.THROW) throw new IOException("injected at " + point + " on " + owner + " (flush " + flush + ", #" + nth + ")");
                    try {
                        Files.writeString(killMarker, ProcessHandle.current().pid() + "\n" + point + " " + owner + " flush " + flush + " #" + nth + "\n");
                    } catch (IOException ignored) {}
                    while (true) LockSupport.park();
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Fixture and codec

    static CubeCodec codec() { return new CubeCodec(SurfacePacketFixtures.biomes()); }

    static LevelChunkSection emptySection() {
        var biomes = SurfacePacketFixtures.biomes();
        Holder<Biome> plains = biomes.getHolderOrThrow(Biomes.PLAINS);
        return new LevelChunkSection(
                new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES),
                new PalettedContainer<>(biomes.asHolderIdMap(), plains, PalettedContainer.Strategy.SECTION_BIOMES));
    }

    @SuppressWarnings("unchecked")
    static CubeCodec.PendingTicks ticksOf(long cube, List<Fx> fixture) {
        List<CubeCodec.PendingTick<Block>> blocks = new ArrayList<>();
        List<CubeCodec.PendingTick<Fluid>> fluids = new ArrayList<>();
        for (Fx fx : fixture) {
            if (fx.cube() != cube) continue;
            ResourceLocation id = ResourceLocation.parse(fx.registry());
            if (fx.lane().equals("block")) blocks.add(new CubeCodec.PendingTick<>(new BlockPos(fx.x(), fx.y(), fx.z()), BuiltInRegistries.BLOCK.get(id), fx.delay(), fx.priority()));
            else fluids.add(new CubeCodec.PendingTick<>(new BlockPos(fx.x(), fx.y(), fx.z()), BuiltInRegistries.FLUID.get(id), fx.delay(), fx.priority()));
        }
        return new CubeCodec.PendingTicks(blocks, fluids);
    }

    static CompoundTag cubeTag(CubeCodec codec, long cube, CubeCodec.PendingTicks ticks, List<String> fx) {
        CompoundTag tag = codec.writeGenerated(CubeKey.x(cube), CubeKey.y(cube), CubeKey.z(cube), emptySection(), List.of(), ticks);
        tag.remove(CubeCodec.UNTOUCHED); // edited: untouched cubes take the async path, edited ones the one this baseline measures
        ListTag done = new ListTag();
        for (String id : fx) done.add(StringTag.valueOf(id));
        tag.put("fx", done);
        return tag;
    }

    /** Writes the durable starting state S0 on the plain file system and closes cleanly. */
    static void seed(Path dir) throws IOException {
        CubeCodec codec = codec();
        CubeStorage storage = new CubeStorage(dir);
        for (long cube : CUBES) storage.put(cube, cubeTag(codec, cube, ticksOf(cube, FIXTURE), List.of()));
        storage.flush();
        storage.close();
    }

    // ---------------------------------------------------------------------------------------------------------
    // The run

    static final class World {
        final CubeCodec codec = codec();
        final ServerCubeWorld.PendingTickDispatcher dispatcher = new ServerCubeWorld.PendingTickDispatcher();
        final LongOpenHashSet loaded = new LongOpenHashSet();
        final Map<Long, List<String>> effects = new LinkedHashMap<>();
        final Set<Long> dirty = new HashSet<>();
        final Set<String> executed = new HashSet<>();
        final Set<String> consumed = new HashSet<>();
        final Sink sink;
        /** Receives every cube tag the production persist step hands to storage, with the flush round it belongs to. */
        java.util.function.BiConsumer<Long, CompoundTag> journal;
        int round;
        int tick, order;
        World(Sink sink) {
            this.sink = sink;
            for (long cube : CUBES) {
                int x = CubeKey.x(cube), y = CubeKey.y(cube), z = CubeKey.z(cube);
                loaded.add(cube);
                for (int[] d : new int[][]{{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}, {0, -1, 0}}) loaded.add(CubeKey.pack(x + d[0], y + d[1], z + d[2]));
            }
        }

        /** Mirrors ServerCubeWorld.readSaved/adopt: a failed or missing read adopts nothing (the engine generates instead). */
        String adopt(CubeStorage storage, long cube) {
            try {
                CompoundTag saved = storage.read(cube);
                if (saved == null) return "absent";
                CubeCodec.PendingTicks ticks = CubeCodec.filterForCube(cube, codec.read(saved, cube).pendingTicks());
                dispatcher.put(cube, ticks);
                List<String> fx = new ArrayList<>();
                for (Tag t : saved.getList("fx", Tag.TAG_STRING)) fx.add(t.getAsString());
                effects.put(cube, fx);
                executed.addAll(fx);
                consumed.addAll(fx);
                return "decoded";
            } catch (IOException | RuntimeException failure) {
                return "read-failed:" + failure.getClass().getSimpleName();
            }
        }

        void tick() {
            tick++;
            dispatcher.tick(loaded::contains, (cx, cz) -> true,
                    t -> ran("block", BuiltInRegistries.BLOCK.getKey(t.type()).toString(), t.pos(), t.priority()),
                    t -> ran("fluid", BuiltInRegistries.FLUID.getKey(t.type()).toString(), t.pos(), t.priority()),
                    dirty::add);
        }

        private void ran(String lane, String registry, BlockPos pos, TickPriority priority) {
            String id = match(lane, registry, pos, priority, consumed);
            order++;
            executed.add(id);
            long cube = CubeKey.ofBlock(pos);
            effects.computeIfAbsent(cube, k -> new ArrayList<>()).add(id);
            dirty.add(cube);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("ev", "exec"); e.put("tick", tick); e.put("order", order); e.put("id", id); e.put("lane", lane); e.put("registry", registry);
            e.put("pos", pos.getX() + "," + pos.getY() + "," + pos.getZ()); e.put("priority", priority.name());
            sink.event(e);
        }

        /** What production {@code store} does for each dirty cube: one tag from the dispatcher's current lists, then put. */
        void persist(CubeStorage storage) throws IOException {
            for (long cube : new ArrayList<>(dirty)) {
                CubeCodec.PendingTicks owed = dispatcher.getOrDefault(cube, CubeCodec.PendingTicks.EMPTY);
                CompoundTag tag = cubeTag(codec, cube, owed, effects.getOrDefault(cube, List.of()));
                if (journal != null) journal.accept(cube, tag);
                storage.put(cube, tag);
                dirty.remove(cube);
            }
        }

        /** What a flush acknowledges: per cube, the ticks still owed and the effects done. */
        Map<String, Object> state() {
            Map<String, Object> out = new LinkedHashMap<>();
            for (long cube : CUBES) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("owed", describeOwed(cube, dispatcher.getOrDefault(cube, CubeCodec.PendingTicks.EMPTY), executed));
                c.put("fx", new ArrayList<>(effects.getOrDefault(cube, List.of())));
                out.put(CubeKey.toString(cube), c);
            }
            return out;
        }
    }

    /** Fixture IDs for a tick list, matched by lane, registry ID, position and priority (delay changes as time passes). */
    static List<String> describeOwed(long cube, CubeCodec.PendingTicks owed, Set<String> alreadyExecuted) {
        Set<String> used = new HashSet<>(alreadyExecuted);
        List<String> out = new ArrayList<>();
        for (var t : owed.blocks()) out.add(match("block", BuiltInRegistries.BLOCK.getKey(t.type()).toString(), t.pos(), t.priority(), used) + "@d" + t.delay());
        for (var t : owed.fluids()) out.add(match("fluid", BuiltInRegistries.FLUID.getKey(t.type()).toString(), t.pos(), t.priority(), used) + "@d" + t.delay());
        return out;
    }

    static String match(String lane, String registry, BlockPos pos, TickPriority priority, Set<String> used) {
        for (Fx fx : FIXTURE) {
            if (used.contains(fx.id())) continue;
            if (fx.lane().equals(lane) && fx.registry().equals(registry) && fx.x() == pos.getX() && fx.y() == pos.getY() && fx.z() == pos.getZ() && fx.priority() == priority) {
                used.add(fx.id());
                return fx.id();
            }
        }
        return "?" + lane + ":" + registry + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    /** What a restart would find in the region files right now, read straight from disk with no hooks. */
    static Map<String, Object> diskState(Path plainDir) {
        World probe = new World(e -> {});
        CubeStorage storage = new CubeStorage(plainDir);
        for (long cube : CUBES) probe.adopt(storage, cube);
        return probe.state();
    }

    /** One cube tag the persist step handed to storage in a flush round. */
    record Put(int round, long cube, CompoundTag tag) {}

    /**
     * The scripted run on a seeded directory: adopt the three cubes, then three rounds of two dispatcher ticks, persist and flush,
     * and a final close. {@code plan.flush} is 0 outside storage calls, 1..3 inside a flush and 9 inside close. Script boundaries
     * are reported to the plan as {@code script.*} marks, so kills and faults can be placed between storage calls too.
     */
    static void run(Path dir, Plan plan, Sink sink, List<Put> journal) {
        World world = new World(sink);
        CubeStorage storage = new CubeStorage(dir);
        storage.onProblem(problem -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("ev", "problem"); e.put("file", String.valueOf(problem.file().getFileName())); e.put("keptAs", problem.keptAs() == null ? null : String.valueOf(problem.keptAs().getFileName()));
            sink.event(e);
        });
        plan.flush = 0;
        for (long cube : CUBES) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("ev", "adopt"); e.put("cube", CubeKey.toString(cube)); e.put("result", world.adopt(storage, cube));
            sink.event(e);
        }
        plan.mark("script.adopted");
        event(sink, "state", "tick", 0, "state", world.state());
        for (int n = 1; n <= FLUSHES; n++) {
            final int round = n;
            world.journal = journal == null ? null : (cube, tag) -> journal.add(new Put(round, cube, tag));
            plan.flush = n;
            for (int t = 0; t < TICKS_PER_FLUSH; t++) { world.tick(); plan.mark("script.tick.after"); }
            plan.flush = 0;
            try { world.persist(storage); }
            catch (IOException | RuntimeException failure) { event(sink, "put.fail", "flush", n, "error", failure.toString()); }
            plan.flush = n;
            plan.mark("script.put.done");
            event(sink, "flush.begin", "flush", n, "tick", world.tick, "state", world.state());
            try {
                storage.flush();
                event(sink, "flush.ack", "flush", n, "tick", world.tick, "state", world.state());
                plan.mark("script.flush.ack");
            } catch (IOException | RuntimeException failure) {
                event(sink, "flush.fail", "flush", n, "tick", world.tick, "error", failure.toString());
            }
            plan.flush = 0;
            event(sink, "disk.after.flush", "flush", n, "state", diskState(FaultFileSystem.unwrap(dir)));
        }
        world.journal = journal == null ? null : (cube, tag) -> journal.add(new Put(ROUNDS, cube, tag));
        plan.flush = 4;
        for (int t = 0; t < TICKS_PER_FLUSH; t++) { world.tick(); plan.mark("script.tick.after"); }
        plan.flush = 0;
        try { world.persist(storage); }
        catch (IOException | RuntimeException failure) { event(sink, "put.fail", "flush", 4, "error", failure.toString()); }
        plan.flush = 4;
        plan.mark("script.put.done");
        event(sink, "flush.begin", "flush", 4, "tick", world.tick, "state", world.state());
        plan.flush = 9;
        plan.mark("script.close.begin");
        event(sink, "close.begin", "tick", world.tick);
        try { storage.close(); event(sink, "close.end", "unsaved", storage.unsavedReport()); }
        catch (IOException | RuntimeException failure) { event(sink, "close.fail", "error", failure.toString()); }
        plan.flush = 0;
        event(sink, "done");
    }

    /**
     * The same storage calls with the tags taken from a journal recorded by {@link #run}, so a child JVM needs no game registries.
     * Marks and flush numbering match {@link #run} exactly.
     */
    static void replay(Path dir, Plan plan, Sink sink, List<Put> journal) {
        CubeStorage storage = new CubeStorage(dir);
        plan.flush = 0;
        for (long cube : CUBES) {
            String result;
            try { result = storage.read(cube) == null ? "absent" : "decoded"; }
            catch (IOException | RuntimeException failure) { result = "read-failed:" + failure.getClass().getSimpleName(); }
            event(sink, "adopt", "cube", CubeKey.toString(cube), "result", result);
        }
        plan.mark("script.adopted");
        for (int n = 1; n <= FLUSHES; n++) {
            plan.flush = n;
            for (int t = 0; t < TICKS_PER_FLUSH; t++) plan.mark("script.tick.after");
            plan.flush = 0;
            for (Put put : journal) {
                if (put.round() != n) continue;
                try { storage.put(put.cube(), put.tag()); }
                catch (IOException | RuntimeException failure) { event(sink, "put.fail", "flush", n, "error", failure.toString()); }
            }
            plan.flush = n;
            plan.mark("script.put.done");
            event(sink, "flush.begin", "flush", n);
            try { storage.flush(); event(sink, "flush.ack", "flush", n); plan.mark("script.flush.ack"); }
            catch (IOException | RuntimeException failure) { event(sink, "flush.fail", "flush", n, "error", failure.toString()); }
            plan.flush = 0;
        }
        plan.flush = 4;
        for (int t = 0; t < TICKS_PER_FLUSH; t++) plan.mark("script.tick.after");
        plan.flush = 0;
        for (Put put : journal) {
            if (put.round() != 4) continue;
            try { storage.put(put.cube(), put.tag()); }
            catch (IOException | RuntimeException failure) { event(sink, "put.fail", "flush", 4, "error", failure.toString()); }
        }
        plan.flush = 4;
        plan.mark("script.put.done");
        plan.flush = 9;
        plan.mark("script.close.begin");
        event(sink, "close.begin");
        try { storage.close(); event(sink, "close.end", "unsaved", storage.unsavedReport()); }
        catch (IOException | RuntimeException failure) { event(sink, "close.fail", "error", failure.toString()); }
        plan.flush = 0;
        event(sink, "done");
    }

    static void writeJournal(Path dir, List<Put> journal) throws IOException {
        Files.createDirectories(dir);
        for (Put put : journal) net.minecraft.nbt.NbtIo.writeCompressed(put.tag(), dir.resolve("round-" + put.round() + "-" + CubeKey.x(put.cube()) + "." + CubeKey.y(put.cube()) + "." + CubeKey.z(put.cube()) + ".nbt"));
    }

    static List<Put> readJournal(Path dir) throws IOException {
        List<Put> out = new ArrayList<>();
        try (var files = Files.list(dir)) {
            for (Path file : files.sorted().toList()) {
                // round-<round>-<x>.<y>.<z>: the round comes first; coordinates may be negative.
                String name = file.getFileName().toString();
                String body = name.substring("round-".length(), name.length() - 4);
                int dash = body.indexOf('-');
                int round = Integer.parseInt(body.substring(0, dash));
                String[] xyz = body.substring(dash + 1).split("\\.");
                long cube = CubeKey.pack(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]));
                out.add(new Put(round, cube, net.minecraft.nbt.NbtIo.readCompressed(file, net.minecraft.nbt.NbtAccounter.unlimitedHeap())));
            }
        }
        out.sort(java.util.Comparator.comparingInt(Put::round).thenComparingLong(Put::cube));
        return out;
    }

    static void event(Sink sink, String kind, Object... kv) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ev", kind);
        for (int i = 0; i + 1 < kv.length; i += 2) e.put((String) kv[i], kv[i + 1]);
        sink.event(e);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Verification: a fresh storage and engine, same registry, run on until nothing is due

    record Restart(Map<String, Object> disk, List<String> owedOnDisk, List<String> fxOnDisk, List<String> executedAfter,
                   List<String> leftoverFiles, List<String> regionFiles) {}

    static Restart restart(Path dir, int ticks) throws IOException {
        List<String> after = new ArrayList<>();
        Sink collect = e -> { if ("exec".equals(e.get("ev"))) after.add((String) e.get("id")); };
        World world = new World(collect);
        CubeStorage storage = new CubeStorage(dir);
        Map<String, Object> disk = new LinkedHashMap<>();
        for (long cube : CUBES) disk.put(CubeKey.toString(cube), world.adopt(storage, cube));
        List<String> owed = new ArrayList<>(), fx = new ArrayList<>();
        Map<String, Object> state = world.state();
        for (long cube : CUBES) {
            @SuppressWarnings("unchecked") Map<String, Object> c = (Map<String, Object>) state.get(CubeKey.toString(cube));
            for (Object o : (List<?>) c.get("owed")) owed.add((String) o);
            for (Object o : (List<?>) c.get("fx")) fx.add((String) o);
        }
        for (int t = 0; t < ticks; t++) world.tick();
        List<String> leftovers = new ArrayList<>(), regions = new ArrayList<>();
        if (Files.isDirectory(dir)) try (var files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString()).sorted().forEach(name -> (name.endsWith(".nbt") ? regions : leftovers).add(name));
        }
        // The storage is never flushed or closed here, so the directory stays exactly as the crash left it.
        return new Restart(disk, owed, fx, after, leftovers, regions);
    }

    static void appendLine(Path file, String line) {
        try { Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (IOException ignored) {}
    }
}
