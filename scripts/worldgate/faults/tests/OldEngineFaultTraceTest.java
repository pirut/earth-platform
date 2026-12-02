package io.earthplatform.minecraft.cubic;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import io.earthplatform.minecraft.cubic.OldEngineFaultScript.Action;
import io.earthplatform.minecraft.cubic.OldEngineFaultScript.Plan;
import io.earthplatform.minecraft.cubic.OldEngineFaultScript.Put;
import io.earthplatform.minecraft.cubic.OldEngineFaultScript.Rule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Old-engine (Earth main) fault traces for owed block and fluid ticks: injected I/O failures at every step of a region write,
 * and real SIGKILLs of a child JVM at the same steps and at script boundaries. Each scenario is restarted from whatever the
 * fault left on disk and run until nothing is due. The tests assert what the old engine actually does, so a later engine can
 * be compared with this baseline. Set {@code EARTH_FAULT_EVIDENCE} to a directory to keep the JSON traces.
 */
class OldEngineFaultTraceTest {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();
    private static final Gson LINE = new Gson();
    private static final String FA = OldEngineFaultScript.FILE_A.replace(".", "\\.");
    private static final String FB = OldEngineFaultScript.FILE_B.replace(".", "\\.");
    private static final List<String> ALL_IDS = OldEngineFaultScript.FIXTURE.stream().map(OldEngineFaultScript.Fx::id).toList();

    private static Control control;
    private static Path evidence;

    @BeforeAll static void bootstrap() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        String dir = System.getenv("EARTH_FAULT_EVIDENCE");
        if (dir != null && !dir.isBlank()) { evidence = Path.of(dir); Files.createDirectories(evidence); }
    }

    private static void keep(String name, Object value) throws IOException {
        if (evidence != null) Files.writeString(evidence.resolve(name), JSON.toJson(value));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Control: the uninterrupted run every scenario is measured against

    record Control(List<Map<String, Object>> events, List<Put> journal, Map<Integer, Map<String, String>> roundState,
                   List<String> executionOrder, List<String> operations, Map<String, String> finalDisk, List<String> finalOwed, List<String> finalFx,
                   List<String> regionFiles) {}

    /** Canonical text of each cube's owed list and effects, the same for in-memory and decoded-from-disk state. */
    @SuppressWarnings("unchecked")
    static Map<String, String> flat(Map<String, Object> state) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : state.entrySet()) {
            Map<String, Object> c = (Map<String, Object>) e.getValue();
            out.put(e.getKey(), "owed=" + c.get("owed") + " fx=" + c.get("fx"));
        }
        return out;
    }

    static Map<String, String> diskFlat(Path dir) throws IOException {
        OldEngineFaultScript.World probe = new OldEngineFaultScript.World(e -> {});
        CubeStorage storage = new CubeStorage(dir);
        for (long cube : OldEngineFaultScript.CUBES) probe.adopt(storage, cube);
        return flat(probe.state());
    }

    private static synchronized Control control(Path scratch) throws Exception {
        if (control != null) return control;
        Path dir = scratch.resolve("control-a");
        Files.createDirectories(dir);
        OldEngineFaultScript.seed(dir);
        List<Map<String, Object>> events = new ArrayList<>();
        List<Put> journal = new ArrayList<>();
        Plan plan = new Plan(events::add, scratch.resolve("control-marker"));
        Map<String, String> s0 = diskFlat(dir);
        OldEngineFaultScript.run(FaultFileSystem.wrap(dir, plan), plan, events::add, journal);
        Map<Integer, Map<String, String>> rounds = new TreeMap<>();
        rounds.put(0, s0);
        for (var e : events) if ("flush.begin".equals(e.get("ev"))) rounds.put(((Number) e.get("flush")).intValue(), flat(castState(e.get("state"))));
        List<String> order = new ArrayList<>();
        for (var e : events) if ("exec".equals(e.get("ev"))) order.add((String) e.get("id"));
        OldEngineFaultScript.Restart end = OldEngineFaultScript.restart(dir, 0);
        control = new Control(events, journal, rounds, order, new ArrayList<>(plan.trace), diskFlat(dir), end.owedOnDisk(), end.fxOnDisk(), end.regionFiles());
        // A second, independent run must produce the same decisions: the baseline is deterministic.
        Path dir2 = scratch.resolve("control-b");
        Files.createDirectories(dir2);
        OldEngineFaultScript.seed(dir2);
        List<Map<String, Object>> events2 = new ArrayList<>();
        Plan plan2 = new Plan(events2::add, scratch.resolve("control-marker-2"));
        OldEngineFaultScript.run(FaultFileSystem.wrap(dir2, plan2), plan2, events2::add, null);
        List<String> order2 = new ArrayList<>();
        for (var e : events2) if ("exec".equals(e.get("ev"))) order2.add((String) e.get("id"));
        assertEquals(order, order2, "two uninterrupted runs execute in the same order");
        assertEquals(control.finalDisk(), diskFlat(dir2), "two uninterrupted runs leave the same disk state");
        return control;
    }

    @SuppressWarnings("unchecked") private static Map<String, Object> castState(Object state) { return (Map<String, Object>) state; }

    @Test void controlRunExecutesEveryTickOnceInPriorityOrder(@TempDir Path scratch) throws Exception {
        Control c = control(scratch);
        // Tick 1: b1 (delay 0). Tick 2: f2. Tick 3: b4. Tick 4: b2 (extremely high) then b0 and b3 in list order. Tick 5: f0. Tick 6: b5. f1 (delay 30) is still owed.
        assertEquals(List.of("b1", "f2", "b4", "b2", "b0", "b3", "f0", "b5"), c.executionOrder());
        assertEquals(List.of("f1@d22"), c.finalOwed(), "f1 started at delay 30 and has counted down once per tick, 8 ticks");
        assertEquals(8, c.finalFx().size());
        assertEquals(List.of("r.0.0.-1.nbt", "r.1.0.-1.nbt"), c.regionFiles());
        keep("control.json", Map.of("executionOrder", c.executionOrder(), "roundState", c.roundState(), "operations", c.operations(),
                "events", c.events().stream().filter(e -> !"io".equals(e.get("ev"))).toList()));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Classification of what a fault left behind

    private static Map<String, Object> analyze(String name, Control c, Path dir, List<Map<String, Object>> events, boolean killed) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scenario", name);
        int lastAck = 0;
        List<String> signals = new ArrayList<>();
        List<String> ioOps = new ArrayList<>();
        for (var e : events) {
            switch ((String) e.get("ev")) {
                case "flush.ack" -> lastAck = Math.max(lastAck, ((Number) e.get("flush")).intValue());
                case "flush.fail", "close.fail", "put.fail" -> signals.add(e.get("ev") + " " + e.get("flush") + ": " + e.get("error"));
                case "problem" -> signals.add("problem " + e.get("file") + " keptAs=" + e.get("keptAs"));
                case "close.end" -> { if (!((List<?>) e.get("unsaved")).isEmpty()) signals.add("close.end unsaved " + e.get("unsaved")); }
                case "fault" -> out.put("fault", e);
                case "adopt" -> { if (!"decoded".equals(e.get("result"))) signals.add("adopt " + e.get("cube") + " " + e.get("result")); }
                default -> {}
            }
        }
        Map<String, Object> afterFlush = new LinkedHashMap<>();
        for (var e : events) if ("disk.after.flush".equals(e.get("ev"))) {
            Map<String, String> state = flat(castState(e.get("state")));
            Map<String, Object> per = new LinkedHashMap<>();
            for (var cube : state.entrySet()) {
                List<Integer> match = new ArrayList<>();
                for (var r : c.roundState().entrySet()) if (r.getValue().get(cube.getKey()).equals(cube.getValue())) match.add(r.getKey());
                per.put(cube.getKey(), match.isEmpty() ? "no matching round: " + cube.getValue() : match);
            }
            afterFlush.put("after flush " + e.get("flush"), per);
        }
        out.put("diskRoundsAfterEachFlush", afterFlush);
        out.put("lastAcknowledgedFlush", lastAck);
        out.put("errorSignals", signals);
        out.put("killed", killed);

        Map<String, String> disk = diskFlat(dir);
        Map<String, Object> rounds = new LinkedHashMap<>();
        boolean regression = false, ahead = false;
        Set<Integer> distinct = new LinkedHashSet<>();
        for (var cube : disk.entrySet()) {
            List<Integer> match = new ArrayList<>();
            for (var r : c.roundState().entrySet()) if (r.getValue().get(cube.getKey()).equals(cube.getValue())) match.add(r.getKey());
            rounds.put(cube.getKey(), match.isEmpty() ? "no matching round: " + cube.getValue() : match);
            if (match.isEmpty()) { regression = true; continue; }
            int newest = match.stream().max(Integer::compare).orElse(-1), oldest = match.stream().min(Integer::compare).orElse(-1);
            if (newest < lastAck) regression = true;
            if (oldest > lastAck) ahead = true;
            distinct.add(newest);
        }
        out.put("diskMatchesRoundPerCube", rounds);
        out.put("durableStateRegressedBelowLastAck", regression);
        out.put("durableStateAheadOfLastAck", ahead);

        // Restart with a fresh engine, same registry, and run until nothing is due.
        OldEngineFaultScript.Restart restart = OldEngineFaultScript.restart(dir, 60);
        Set<String> accountedFor = new LinkedHashSet<>();
        for (String owed : restart.owedOnDisk()) accountedFor.add(owed.substring(0, owed.indexOf('@')));
        accountedFor.addAll(restart.fxOnDisk());
        List<String> vanished = new ArrayList<>(ALL_IDS);
        vanished.removeAll(accountedFor);
        List<String> both = new ArrayList<>(restart.fxOnDisk());
        both.retainAll(restart.owedOnDisk().stream().map(o -> o.substring(0, o.indexOf('@'))).toList());
        List<String> executedAfter = restart.executedAfter();
        List<String> replayedExecutions = executedAfter.stream().filter(id -> id.startsWith("?") || restart.fxOnDisk().contains(id)).toList();
        List<String> neverExecutedByEnd = new ArrayList<>(ALL_IDS);
        neverExecutedByEnd.removeAll(restart.fxOnDisk());
        neverExecutedByEnd.removeAll(executedAfter);
        out.put("restartAdoption", restart.disk());
        out.put("owedOnDisk", restart.owedOnDisk());
        out.put("effectsOnDisk", restart.fxOnDisk());
        out.put("executedAfterRestart", executedAfter);
        out.put("regionFiles", restart.regionFiles());
        out.put("leftoverFiles", restart.leftoverFiles());
        out.put("idsVanishedFromDisk", vanished);
        out.put("idsBothExecutedAndOwedOnDisk", both);
        out.put("replayedExecutionsAfterRestart", replayedExecutions);
        out.put("idsNeverExecutedByEndOfRestartRun", neverExecutedByEnd);
        // In-memory state at the end of the run, to expose losses that gave no error.
        Map<String, String> memory = c.roundState().get(OldEngineFaultScript.ROUNDS);
        out.put("diskEqualsInMemoryFinalState", disk.equals(memory));
        return out;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Injected I/O failures

    private record Fault(String name, List<Rule> rules) {}

    private static Fault io(String name, String point, String file, int flush, int occurrence, boolean persistent) {
        return new Fault(name, List.of(new Rule(point, file, flush, occurrence, Action.THROW, persistent)));
    }

    private Map<String, Object> inject(Path scratch, Control c, Fault fault) throws Exception {
        Path dir = scratch.resolve("io-" + fault.name().replaceAll("[^A-Za-z0-9.-]", "_"));
        Files.createDirectories(dir);
        OldEngineFaultScript.seed(dir);
        List<Map<String, Object>> events = new ArrayList<>();
        Plan plan = new Plan(events::add, scratch.resolve("never-" + dir.getFileName()));
        for (Rule rule : fault.rules()) plan.rule(rule);
        OldEngineFaultScript.run(FaultFileSystem.wrap(dir, plan), plan, events::add, null);
        Map<String, Object> result = analyze(fault.name(), c, dir, events, false);
        result.put("rules", fault.rules().stream().map(Rule::spec).toList());
        result.put("flushOutcomes", events.stream().filter(e -> e.get("ev").toString().startsWith("flush.") && !"flush.begin".equals(e.get("ev"))).map(e -> e.get("ev") + " " + e.get("flush")).toList());
        return result;
    }

    private static List<Fault> ioFaults() {
        List<Fault> faults = new ArrayList<>();
        String[] writePoints = {"write.open.before", "write.bytes.before", "write.bytes.after", "write.close.after", "forcechannel.open.before",
                "force.before", "force.after", "move.before", "move.after"};
        for (String point : writePoints) {
            faults.add(io("A-flush2-" + point + "-transient", point, FA, 2, 1, false));
            faults.add(io("A-flush2-" + point + "-persistent", point, FA, -1, 1, true));
        }
        // Region B, the second region of the same flush, and the very first write after seeding.
        faults.add(io("B-flush2-move.before-transient", "move.before", FB, 2, 1, false));
        faults.add(io("A-flush1-move.before-transient", "move.before", FA, 1, 1, false));
        faults.add(io("A-close-move.before-transient", "move.before", FA, 9, 1, false));
        faults.add(io("A-close-write.open.before-persistent", "write.open.before", FA, -1, 1, true));
        // The directory step before each write, and the read of an existing region at adoption.
        faults.add(io("any-flush2-mkdir.before-transient", "mkdir.before", ".*", 2, 1, false));
        faults.add(io("A-adopt-read.open.before", "read.open.before", FA, 0, 1, true));
        faults.add(io("A-adopt-read.bytes.before", "read.bytes.before", FA, 0, 1, true));
        faults.add(io("any-adopt-list.before", "list.before", ".*", 0, 1, true));
        // A write failure and then a failing cleanup of its temporary file.
        faults.add(new Fault("A-flush2-force.before+delete.before", List.of(
                new Rule("force.before", FA, 2, 1, Action.THROW, false), new Rule("delete.before", FA, 2, 1, Action.THROW, true))));
        return faults;
    }

    @Test void injectedIoFailuresAtEveryRegionWriteStep(@TempDir Path scratch) throws Exception {
        Control c = control(scratch);
        List<Map<String, Object>> results = new ArrayList<>();
        for (Fault fault : ioFaults()) results.add(inject(scratch, c, fault));
        keep("io-faults.json", results);
        Map<String, Map<String, Object>> by = new LinkedHashMap<>();
        for (Map<String, Object> r : results) by.put((String) r.get("scenario"), r);
        for (Map<String, Object> r : results) {
            String name = (String) r.get("scenario");
            assertEquals(List.of(), r.get("idsBothExecutedAndOwedOnDisk"), name + ": an effect and its own tick are saved together, so never both");
            assertEquals(List.of(), r.get("idsVanishedFromDisk"), name + ": no obligation vanishes");
            assertEquals(List.of(), r.get("idsNeverExecutedByEndOfRestartRun"), name + ": every obligation still runs once after a restart");
        }
        // A transient failure of any write step fails that flush with an IOException; the next flush writes everything, nothing is lost, no temp file stays.
        for (String point : new String[]{"write.open.before", "write.bytes.before", "write.bytes.after", "write.close.after", "forcechannel.open.before", "force.before", "force.after", "move.before", "move.after"}) {
            Map<String, Object> r = by.get("A-flush2-" + point + "-transient");
            assertEquals(List.of("flush.ack 1", "flush.fail 2", "flush.ack 3"), r.get("flushOutcomes"), point);
            assertEquals(Boolean.TRUE, r.get("diskEqualsInMemoryFinalState"), point + ": retried and complete");
            assertEquals(List.of(), r.get("leftoverFiles"), point + ": the failed temporary file is removed");
            Map<String, Object> persistent = by.get("A-flush2-" + point + "-persistent");
            assertEquals(List.of("flush.fail 1", "flush.fail 2", "flush.fail 3"), persistent.get("flushOutcomes"), point);
            assertTrue(persistent.get("errorSignals").toString().contains("close.end unsaved"), point + ": close reports the edits it could not save");
        }
        // The failing region is first in the flush: the healthy region behind it is not written in that flush either.
        @SuppressWarnings("unchecked") Map<String, Object> afterFlush2 = (Map<String, Object>) ((Map<String, Object>) by.get("A-flush2-move.before-transient").get("diskRoundsAfterEachFlush")).get("after flush 2");
        assertEquals(List.of(1), afterFlush2.get("[10,3,-1]"), "region B stays at its previous round while region A's write fails");
        // A region whose read fails is blocked for the session: flushes still acknowledge, and its edits are never written.
        for (String name : new String[]{"A-adopt-read.open.before", "A-adopt-read.bytes.before"}) {
            assertEquals(List.of("flush.ack 1", "flush.ack 2", "flush.ack 3"), by.get(name).get("flushOutcomes"), name);
            assertEquals(Boolean.TRUE, by.get(name).get("durableStateRegressedBelowLastAck"), name + ": acknowledged, yet not durable");
        }
        // A temporary file survives only when the cleanup delete fails too.
        assertEquals(1, ((List<?>) by.get("A-flush2-force.before+delete.before").get("leftoverFiles")).size());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Real process death

    private record Kill(String name, Rule rule) {}

    private static Kill kill(String name, String point, String file, int flush, int occurrence) {
        return new Kill(name, new Rule(point, file, flush, occurrence, Action.KILL, false));
    }

    private static List<Kill> kills() {
        List<Kill> kills = new ArrayList<>();
        kills.add(kill("script.adopted", "script.adopted", "-", 0, 1));
        for (int n = 1; n <= 4; n++) {
            kills.add(kill("script.tick.after.round" + n + ".first", "script.tick.after", "-", n, 1));
            kills.add(kill("script.tick.after.round" + n + ".second", "script.tick.after", "-", n, 2));
            kills.add(kill("script.put.done.round" + n, "script.put.done", "-", n, 1));
        }
        for (int n = 1; n <= 3; n++) kills.add(kill("script.flush.ack.round" + n, "script.flush.ack", "-", n, 1));
        kills.add(kill("script.close.begin", "script.close.begin", "-", 9, 1));
        String[] writePoints = {"write.open.before", "write.bytes.before", "write.bytes.after", "write.close.after", "forcechannel.open.before",
                "force.before", "force.after", "move.before", "move.after"};
        for (int n = 1; n <= 3; n++) {
            for (String point : writePoints) {
                kills.add(kill("A-flush" + n + "-" + point, point, FA, n, 1));
                kills.add(kill("B-flush" + n + "-" + point, point, FB, n, 1));
            }
        }
        // Round 4 is only ever written by close()'s final save.
        for (String point : new String[]{"write.open.before", "write.bytes.after", "force.after", "move.before", "move.after"}) kills.add(kill("A-close-" + point, point, FA, 9, 1));
        return kills;
    }

    /**
     * The child needs only storage and NBT classes. A test worker's {@code java.class.path} normally has everything; the code
     * sources of the classes the child touches are added as well, in case a launcher keeps the path elsewhere.
     */
    private static String childClasspath() {
        Set<String> entries = new LinkedHashSet<>(List.of(System.getProperty("java.class.path").split(java.io.File.pathSeparator)));
        for (Class<?> probe : new Class<?>[]{OldEngineFaultChild.class, CubeStorage.class, net.minecraft.nbt.CompoundTag.class,
                it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap.class, Gson.class, com.mojang.logging.LogUtils.class,
                org.slf4j.Logger.class, com.mojang.serialization.Codec.class}) {
            try { entries.add(Path.of(probe.getProtectionDomain().getCodeSource().getLocation().toURI()).toString()); }
            catch (Exception unknown) { /* the classpath property already covers it */ }
        }
        return String.join(java.io.File.pathSeparator, entries);
    }

    private Map<String, Object> killAt(Path scratch, Control c, Path journal, Kill kill) throws Exception {
        Path dir = scratch.resolve("kill-" + kill.name().replaceAll("[^A-Za-z0-9.-]", "_"));
        Files.createDirectories(dir);
        OldEngineFaultScript.seed(dir);
        Path events = scratch.resolve(dir.getFileName() + ".events.jsonl");
        Path marker = scratch.resolve(dir.getFileName() + ".marker");
        Path log = scratch.resolve(dir.getFileName() + ".log");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(java, "-cp", childClasspath(), "-Xmx256m",
                OldEngineFaultChild.class.getName(), dir.toString(), events.toString(), marker.toString(), kill.rule().spec(), journal.toString());
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        Process process = builder.start();
        String reached = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (System.nanoTime() < deadline) {
            if (Files.exists(marker) && Files.size(marker) > 0 && Files.readString(marker).trim().lines().count() >= 2) { reached = Files.readString(marker).trim(); break; }
            if (!process.isAlive()) break;
            Thread.sleep(2);
        }
        boolean hit = reached != null;
        if (process.isAlive()) process.destroyForcibly();
        int exit = process.waitFor();
        List<Map<String, Object>> childEvents = new ArrayList<>();
        if (Files.exists(events)) for (String line : Files.readAllLines(events)) childEvents.add(LINE.fromJson(line, new TypeToken<LinkedHashMap<String, Object>>() {}.getType()));
        Map<String, Object> result = analyze(kill.name(), c, dir, childEvents, hit);
        result.put("rule", kill.rule().spec());
        result.put("ruleReached", hit);
        result.put("reached", reached);
        result.put("childExit", exit);
        if (!hit) result.put("childLog", Files.exists(log) ? Files.readString(log) : "");
        result.put("fileOpsBeforeKill", childEvents.stream().filter(e -> "io".equals(e.get("ev"))).map(e -> e.get("flush") + ":" + e.get("point") + ":" + e.get("file") + "#" + e.get("nth")).toList());
        return result;
    }

    @Test void processDeathAtEveryRegionWriteStepAndScriptBoundary(@TempDir Path scratch) throws Exception {
        Control c = control(scratch);
        Path journal = scratch.resolve("journal");
        OldEngineFaultScript.writeJournal(journal, c.journal());
        List<Map<String, Object>> results = new ArrayList<>();
        for (Kill kill : kills()) results.add(killAt(scratch, c, journal, kill));
        keep("process-kills.json", results);
        for (Map<String, Object> r : results) {
            String name = (String) r.get("scenario");
            assertEquals(Boolean.TRUE, r.get("ruleReached"), name + ": the child must reach the boundary: " + r.get("childLog"));
            assertEquals(137, ((Number) r.get("childExit")).intValue(), name + ": killed by SIGKILL");
            assertEquals(Boolean.FALSE, r.get("durableStateRegressedBelowLastAck"), name + ": a crash never takes disk below the last acknowledged flush");
            assertEquals(List.of(), r.get("idsVanishedFromDisk"), name + ": every obligation is owed or done on disk");
            assertEquals(List.of(), r.get("idsBothExecutedAndOwedOnDisk"), name);
            assertEquals(List.of(), r.get("idsNeverExecutedByEndOfRestartRun"), name);
            // Temporary files: left by a death between the temp file's creation and its rename, and never cleaned on restart.
            String rule = (String) r.get("rule");
            String point = rule.split("\\|")[0];
            int expected = switch (point) {
                case "write.bytes.before", "write.bytes.after", "write.close.after", "forcechannel.open.before", "force.before", "force.after", "move.before" -> 1;
                default -> 0;
            };
            if (name.startsWith("A-") || name.startsWith("B-")) assertEquals(expected, ((List<?>) r.get("leftoverFiles")).size(), name + " leftover temp files " + r.get("leftoverFiles"));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Malformed saved entries

    private static net.minecraft.nbt.CompoundTag entry(String id, Object x, Object y, Object z, Object delay, Object priority) {
        var tag = new net.minecraft.nbt.CompoundTag();
        put(tag, "id", id); put(tag, "x", x); put(tag, "y", y); put(tag, "z", z); put(tag, "delay", delay); put(tag, "priority", priority);
        return tag;
    }

    private static void put(net.minecraft.nbt.CompoundTag tag, String key, Object value) {
        if (value == null) return;
        if (value instanceof String s) tag.putString(key, s);
        else if (value instanceof Integer i) tag.putInt(key, i);
        else if (value instanceof Long l) tag.putLong(key, l);
        else if (value instanceof Double d) tag.putDouble(key, d);
        else if (value instanceof Byte b) tag.putByte(key, b);
        else if (value instanceof net.minecraft.nbt.Tag t) tag.put(key, t);
        else throw new IllegalArgumentException(String.valueOf(value));
    }

    private static net.minecraft.nbt.ListTag list(net.minecraft.nbt.Tag... items) {
        var list = new net.minecraft.nbt.ListTag();
        for (var item : items) list.add(item);
        return list;
    }

    private static List<String> accepted(CubeCodec.PendingTicks ticks) {
        List<String> out = new ArrayList<>();
        for (var t : ticks.blocks()) out.add("block " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(t.type()) + " (" + t.x() + "," + t.y() + "," + t.z() + ") delay " + t.delay() + " " + t.priority());
        for (var t : ticks.fluids()) out.add("fluid " + net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(t.type()) + " (" + t.x() + "," + t.y() + "," + t.z() + ") delay " + t.delay() + " " + t.priority());
        return out;
    }

    /** Runs readPendingTicks on a cube tag, catching whatever it throws, and notes what it logged. */
    private static Map<String, Object> observe(String name, long cube, net.minecraft.nbt.CompoundTag cubeTag, int entriesGiven) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("case", name);
        out.put("cube", CubeKey.toString(cube));
        out.put("entriesGiven", entriesGiven);
        try {
            CubeCodec.PendingTicks ticks = CubeCodec.readPendingTicks(cubeTag, cube);
            out.put("accepted", accepted(ticks));
            out.put("acceptedCount", ticks.blocks().size() + ticks.fluids().size());
            out.put("droppedCount", entriesGiven - ticks.blocks().size() - ticks.fluids().size());
            // Through the load path's second filter as well.
            CubeCodec.PendingTicks filtered = CubeCodec.filterForCube(cube, ticks);
            out.put("afterFilterForCube", accepted(filtered));
        } catch (RuntimeException failure) {
            out.put("threw", failure.getClass().getName() + ": " + failure.getMessage());
        }
        out.put("warnedOrCounted", "no: CubeCodec.readPendingTicks has no logging or counters");
        return out;
    }

    private static net.minecraft.nbt.CompoundTag cubeWith(long cube, String lane, net.minecraft.nbt.Tag value) {
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putInt("x", CubeKey.x(cube)); tag.putInt("y", CubeKey.y(cube)); tag.putInt("z", CubeKey.z(cube));
        if (value != null) tag.put(lane, value);
        return tag;
    }

    @Test void malformedTickEntriesAreDroppedSilentlyOrKeptWrongly() throws Exception {
        long c = OldEngineFaultScript.CUBE_C, zero = CubeKey.pack(0, 0, 0);
        String lamp = "minecraft:redstone_lamp";
        List<Map<String, Object>> cases = new ArrayList<>();
        // Entry-level faults, in a cube away from zero (positions 40,56,-8 and so on are inside cube 2,3,-1).
        record Case(String name, net.minecraft.nbt.CompoundTag entry) {}
        List<Case> block = List.of(
                new Case("valid", entry(lamp, 40, 56, -8, 3, 0)),
                new Case("id missing", entry(null, 40, 56, -8, 3, 0)),
                new Case("id empty", entry("", 40, 56, -8, 3, 0)),
                new Case("id unparseable", entry("Not A:Valid ID!", 40, 56, -8, 3, 0)),
                new Case("id unregistered", entry("minecraft:no_such_block", 40, 56, -8, 3, 0)),
                new Case("id wrong tag type (int)", entry(null, 40, 56, -8, 3, 0)),
                new Case("id is a fluid in the block lane", entry("minecraft:water", 40, 56, -8, 3, 0)),
                new Case("x missing", entry(lamp, null, 56, -8, 3, 0)),
                new Case("y missing", entry(lamp, 40, null, -8, 3, 0)),
                new Case("z missing", entry(lamp, 40, 56, null, 3, 0)),
                new Case("x string", entry(lamp, "40", 56, -8, 3, 0)),
                new Case("x long", entry(lamp, 40L, 56, -8, 3, 0)),
                new Case("x double", entry(lamp, 40.9, 56, -8, 3, 0)),
                new Case("x outside the cube", entry(lamp, 48, 56, -8, 3, 0)),
                new Case("y outside the cube", entry(lamp, 40, 64, -8, 3, 0)),
                new Case("z outside the cube", entry(lamp, 40, 56, 0, 3, 0)),
                new Case("delay negative", entry(lamp, 40, 56, -8, -5, 0)),
                new Case("delay string", entry(lamp, 40, 56, -8, "3", 0)),
                new Case("delay missing", entry(lamp, 40, 56, -8, null, 0)),
                new Case("delay huge", entry(lamp, 40, 56, -8, Integer.MAX_VALUE, 0)),
                new Case("priority unknown (99)", entry(lamp, 40, 56, -8, 3, 99)),
                new Case("priority unknown (-99)", entry(lamp, 40, 56, -8, 3, -99)),
                new Case("priority string", entry(lamp, 40, 56, -8, 3, "high")),
                new Case("priority missing", entry(lamp, 40, 56, -8, 3, null)),
                new Case("empty compound", new net.minecraft.nbt.CompoundTag()));
        for (Case k : block) {
            net.minecraft.nbt.CompoundTag e = k.entry();
            if (k.name().equals("id wrong tag type (int)")) e.putInt("id", 7);
            cases.add(observe("block lane / " + k.name, c, cubeWith(c, CubeCodec.BLOCK_TICKS, list(e)), 1));
        }
        // The same entry-level faults in the cube that contains zero.
        for (Case k : block) {
            if (!k.name().startsWith("x ") && !k.name().startsWith("y ") && !k.name().startsWith("z ") && !k.name().equals("valid") && !k.name().equals("empty compound")) continue;
            // Positions here are inside cube 0,0,0: (5,5,5).
            net.minecraft.nbt.CompoundTag e = k.entry().copy();
            if (k.name().equals("valid")) { e = entry(lamp, 5, 5, 5, 3, 0); }
            else if (k.name().equals("x missing")) { e = entry(lamp, null, 5, 5, 3, 0); }
            else if (k.name().equals("y missing")) { e = entry(lamp, 5, null, 5, 3, 0); }
            else if (k.name().equals("z missing")) { e = entry(lamp, 5, 5, null, 3, 0); }
            else if (k.name().equals("x string")) { e = entry(lamp, "5", 5, 5, 3, 0); }
            else if (k.name().equals("x long")) { e = entry(lamp, 5L, 5, 5, 3, 0); }
            else if (k.name().equals("x double")) { e = entry(lamp, 5.9, 5, 5, 3, 0); }
            else if (k.name().equals("x outside the cube")) { e = entry(lamp, 16, 5, 5, 3, 0); }
            else if (k.name().equals("y outside the cube")) { e = entry(lamp, 5, 16, 5, 3, 0); }
            else if (k.name().equals("z outside the cube")) { e = entry(lamp, 5, 5, 16, 3, 0); }
            cases.add(observe("block lane, cube zero / " + k.name, zero, cubeWith(zero, CubeCodec.BLOCK_TICKS, list(e)), 1));
        }
        // Fluid lane.
        cases.add(observe("fluid lane / valid water", c, cubeWith(c, CubeCodec.FLUID_TICKS, list(entry("minecraft:water", 43, 56, -8, 4, 0))), 1));
        cases.add(observe("fluid lane / minecraft:empty", c, cubeWith(c, CubeCodec.FLUID_TICKS, list(entry("minecraft:empty", 43, 56, -8, 4, 0))), 1));
        cases.add(observe("fluid lane / block id", c, cubeWith(c, CubeCodec.FLUID_TICKS, list(entry(lamp, 43, 56, -8, 4, 0))), 1));
        cases.add(observe("fluid lane / unregistered", c, cubeWith(c, CubeCodec.FLUID_TICKS, list(entry("minecraft:no_such_fluid", 43, 56, -8, 4, 0))), 1));
        // Lane-container faults.
        cases.add(observe("block lane / list of ints (non-compound entries)", c, cubeWith(c, CubeCodec.BLOCK_TICKS, list(net.minecraft.nbt.IntTag.valueOf(1), net.minecraft.nbt.IntTag.valueOf(2))), 2));
        cases.add(observe("block lane / list of strings", c, cubeWith(c, CubeCodec.BLOCK_TICKS, list(net.minecraft.nbt.StringTag.valueOf("a"))), 1));
        cases.add(observe("block lane / a compound instead of a list", c, cubeWith(c, CubeCodec.BLOCK_TICKS, entry(lamp, 40, 56, -8, 3, 0)), 1));
        cases.add(observe("block lane / an int instead of a list", c, cubeWith(c, CubeCodec.BLOCK_TICKS, net.minecraft.nbt.IntTag.valueOf(5)), 1));
        cases.add(observe("block lane / empty list", c, cubeWith(c, CubeCodec.BLOCK_TICKS, new net.minecraft.nbt.ListTag()), 0));
        cases.add(observe("fluid lane valid, block lane a compound", c, mergedLanes(c, entry("minecraft:water", 43, 56, -8, 4, 0)), 2));
        // Order, multiplicity and interleaving with bad entries.
        cases.add(observe("block lane / valid, bad, valid, duplicate valid keep order and multiplicity", c, cubeWith(c, CubeCodec.BLOCK_TICKS, list(
                entry(lamp, 40, 56, -8, 3, 0), entry("minecraft:no_such_block", 40, 56, -8, 3, 0), entry("minecraft:sand", 41, 56, -8, 0, 1), entry(lamp, 40, 56, -8, 3, 0))), 4));
        keep("malformed-entries.json", cases);
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (var o : cases) byName.put((String) o.get("case"), o);
        // What was measured, from the engine's own code: asserted so a later change shows up.
        assertEquals(1, byName.get("block lane / valid").get("acceptedCount"));
        assertEquals(0, byName.get("block lane / id unregistered").get("acceptedCount"));
        assertEquals(0, byName.get("block lane / list of ints (non-compound entries)").get("acceptedCount"));
        for (var o : cases) assertNull(o.get("threw"), o.get("case") + " threw " + o.get("threw"));
        // Silent and lenient behaviour measured in the old engine: no warning, no count, and several faults still yield a tick.
        assertEquals(1, byName.get("block lane, cube zero / x string").get("acceptedCount"), "a string x in cube zero reads as 0 and is kept");
        assertEquals(1, byName.get("block lane, cube zero / x missing").get("acceptedCount"));
        assertEquals(0, byName.get("block lane / x string").get("acceptedCount"), "away from zero the same fault falls outside the cube and is dropped");
        assertEquals(1, byName.get("block lane / delay string").get("acceptedCount"), "a string delay reads as 0 and the tick is kept, due at once");
        assertEquals(1, byName.get("block lane / id is a fluid in the block lane").get("acceptedCount"), "water is also a registered block");
        assertEquals(0, byName.get("fluid lane / minecraft:empty").get("acceptedCount"));
        assertEquals(3, byName.get("block lane / valid, bad, valid, duplicate valid keep order and multiplicity").get("acceptedCount"));
    }

    private static net.minecraft.nbt.CompoundTag mergedLanes(long cube, net.minecraft.nbt.CompoundTag compoundInsteadOfList) {
        var tag = cubeWith(cube, CubeCodec.FLUID_TICKS, list(entry("minecraft:water", 43, 56, -8, 4, 0)));
        tag.put(CubeCodec.BLOCK_TICKS, compoundInsteadOfList);
        return tag;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Cube-level and region-level damage, as the old engine reads it

    @Test void damagedCubeAndRegionDataIsReadAsAbsentOrSetAside(@TempDir Path scratch) throws Exception {
        List<Map<String, Object>> cases = new ArrayList<>();
        CubeCodec codec = OldEngineFaultScript.codec();
        long c = OldEngineFaultScript.CUBE_C;
        var good = OldEngineFaultScript.cubeTag(codec, c, OldEngineFaultScript.ticksOf(c, OldEngineFaultScript.FIXTURE), List.of());
        record Damage(String name, java.util.function.Consumer<net.minecraft.nbt.CompoundTag> apply) {}
        List<Damage> damages = List.of(
                new Damage("blocks tag removed", t -> t.remove("blocks")),
                new Damage("blocks is an int", t -> t.putInt("blocks", 1)),
                new Damage("blocks palette holds only an unknown block", t -> {
                    var blocks = new net.minecraft.nbt.CompoundTag();
                    var palette = new net.minecraft.nbt.ListTag();
                    var entry = new net.minecraft.nbt.CompoundTag(); entry.putString("Name", "removedmod:thing"); palette.add(entry);
                    blocks.put("palette", palette);
                    t.put("blocks", blocks);
                }),
                new Damage("blocks palette has an unknown block among known ones", t -> {
                    var blocks = new net.minecraft.nbt.CompoundTag();
                    var palette = new net.minecraft.nbt.ListTag();
                    var a = new net.minecraft.nbt.CompoundTag(); a.putString("Name", "minecraft:air"); palette.add(a);
                    var b = new net.minecraft.nbt.CompoundTag(); b.putString("Name", "removedmod:thing"); palette.add(b);
                    blocks.put("palette", palette);
                    blocks.putLongArray("data", new long[256]);
                    t.put("blocks", blocks);
                }),
                new Damage("biomes tag removed", t -> t.remove("biomes")),
                new Damage("biomes palette holds an unknown biome", t -> {
                    var biomes = new net.minecraft.nbt.CompoundTag();
                    var palette = new net.minecraft.nbt.ListTag();
                    palette.add(net.minecraft.nbt.StringTag.valueOf("removedmod:swamp"));
                    biomes.put("palette", palette);
                    t.put("biomes", biomes);
                }),
                new Damage("x y z fields removed", t -> { t.remove("x"); t.remove("y"); t.remove("z"); }),
                new Damage("version field removed", t -> t.remove("v")),
                new Damage("block_entities is not a list", t -> t.putInt("block_entities", 3)),
                new Damage("block_entities holds a compound without an id", t -> { var l = new net.minecraft.nbt.ListTag(); l.add(new net.minecraft.nbt.CompoundTag()); t.put("block_entities", l); }));
        for (Damage d : damages) {
            var tag = good.copy();
            d.apply().accept(tag);
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("case", d.name());
            try {
                CubeCodec.Decoded decoded = codec.read(tag, c);
                o.put("result", "decoded");
                o.put("blockAtCentre", decoded.section().getBlockState(8, 8, 8).toString());
                o.put("blockEntities", decoded.blockEntities().size());
                o.put("ticksKept", accepted(decoded.pendingTicks()));
            } catch (RuntimeException failure) {
                o.put("result", "threw " + failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage()).lines().findFirst().orElse(""));
                o.put("engineConsequence", "ServerCubeWorld.readSaved catches this, logs 'Could not read saved cube ...; regenerating it' and returns null: the cube is generated again");
            }
            cases.add(o);
        }
        // Region files: garbage, truncated, valid NBT without 'cubes'.
        Path regions = scratch.resolve("regions");
        Files.createDirectories(regions);
        OldEngineFaultScript.seed(regions);
        Path file = regions.resolve(OldEngineFaultScript.FILE_A);
        byte[] original = Files.readAllBytes(file);
        List<Map<String, Object>> regionCases = new ArrayList<>();
        record RegionDamage(String name, byte[] bytes) {}
        var withoutCubes = new net.minecraft.nbt.CompoundTag(); withoutCubes.putInt("v", 1);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        net.minecraft.nbt.NbtIo.writeCompressed(withoutCubes, bos);
        List<RegionDamage> region = List.of(
                new RegionDamage("garbage bytes", new byte[]{1, 2, 3, 4, 5, 6, 7, 8}),
                new RegionDamage("truncated to half", java.util.Arrays.copyOf(original, original.length / 2)),
                new RegionDamage("empty file", new byte[0]),
                new RegionDamage("valid NBT with no 'cubes' compound", bos.toByteArray()));
        for (RegionDamage damage : region) {
            Path dir = scratch.resolve("region-" + damage.name().replaceAll("[^A-Za-z0-9]", "_"));
            Files.createDirectories(dir);
            OldEngineFaultScript.seed(dir);
            Files.write(dir.resolve(OldEngineFaultScript.FILE_A), damage.bytes());
            CubeStorage storage = new CubeStorage(dir);
            List<CubeStorage.Problem> problems = new ArrayList<>();
            storage.onProblem(problems::add);
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("case", damage.name());
            o.put("readOfOwedCube", storage.read(c) == null ? "null (absent: the engine generates it)" : "decoded");
            o.put("problems", problems.stream().map(p -> p.file().getFileName() + " keptAs=" + (p.keptAs() == null ? null : p.keptAs().getFileName().toString().replaceAll("corrupt-.*", "corrupt-<time>"))).toList());
            storage.put(c, OldEngineFaultScript.cubeTag(codec, c, CubeCodec.PendingTicks.EMPTY, List.of("new-edit")));
            storage.flush();
            storage.close();
            try (var files = Files.list(dir)) { o.put("filesAfterANewEditIsSaved", files.map(p -> p.getFileName().toString().replaceAll("corrupt-.*", "corrupt-<time>")).sorted().toList()); }
            var after = new CubeStorage(dir);
            o.put("otherCubeInRegionAfterwards", after.read(OldEngineFaultScript.CUBE_N) == null ? "gone (the region was replaced by one holding only the new edit)" : "still saved");
            regionCases.add(o);
        }
        keep("damaged-data.json", Map.of("cubeLevel", cases, "regionLevel", regionCases));
        assertFalse(cases.isEmpty());
        assertFalse(regionCases.isEmpty());
    }
}
