package io.earthplatform.minecraft.cubic;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Child JVM for the process-kill traces: runs {@link OldEngineFaultScript} against a seeded directory and, at the one
 * rule it was given, parks forever so the parent can SIGKILL it. Arguments: directory, event log, kill marker, rule spec, journal directory.
 */
public final class OldEngineFaultChild {
    private static final Gson JSON = new Gson();
    public static void main(String[] args) throws Exception {
                Path dir = Path.of(args[0]), events = Path.of(args[1]), marker = Path.of(args[2]);
        OldEngineFaultScript.Sink sink = e -> OldEngineFaultScript.appendLine(events, JSON.toJson(e));
        OldEngineFaultScript.Plan plan = new OldEngineFaultScript.Plan(sink, marker);
        if (args.length > 3 && !args[3].isEmpty()) plan.rule(OldEngineFaultScript.Rule.parse(args[3]));
        OldEngineFaultScript.replay(FaultFileSystem.wrap(dir, plan), plan, sink, OldEngineFaultScript.readJournal(Path.of(args[4])));
        Files.writeString(marker.resolveSibling("child-finished"), "finished\n");
        // Daemon threads of the storage are not waited for: the process ends the way a finished server would.
        System.exit(0);
    }
}
