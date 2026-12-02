# Old-engine tick fault traces

These fixtures exercise the production storage, codec and pending-tick dispatcher
at Earth 1dbf1ef5. Install the probe in a disposable worktree with
`../probe/install.py`. The installer copies the four Java test sources into the
NeoForge test source set and the dedicated-server driver into the common source
set of that worktree. Set JDK 21 and the build inputs documented in docs/BUILDING.md.

From the installed worktree's minecraft directory, use:

```sh
EARTH_FAULT_EVIDENCE="$EVIDENCE/faults/java" "$GRADLE_9_2_1" test \
  --tests 'io.earthplatform.minecraft.cubic.OldEngineFaultTraceTest'
```

The child JVM parks at a specific I/O or dispatch boundary. The test kills that
child, opens the files it left, and compares every obligation to the uninterrupted
control. The injected filesystem exercises listing, read, temporary write, force,
atomic move and cleanup. The test also records malformed entries and damaged
regions. Each run uses independent temporary directories.

From this directory run a dedicated-server control and a kill/restart pair:

```sh
python run.py --checkout "$CHECKOUT" --gradle "$GRADLE_9_2_1" --loader neoforge --name nf-control --mode script
python run.py --checkout "$CHECKOUT" --gradle "$GRADLE_9_2_1" --loader neoforge --name nf-kill --kill r2.after-carrier
python run.py --checkout "$CHECKOUT" --gradle "$GRADLE_9_2_1" --loader neoforge --name nf-restart --mode verify --reuse nf-kill
python fault_summary.py "$EVIDENCE/faults"
```

Use Fabric with Gradle 9.8.2 and fresh names for its traces. Use the labels from
the control trace to select more kill points. Modes `io` and `damaged` exercise
dedicated-server save failures and malformed cubes. The runner records the
selected process, boundary, stopped region files, state at restart and live
observations under `~/.t3/status-reports/earth-on-chunks3/baseline/faults`.
The process-kill test covers data visible after a writer dies with the OS still
running.

## Row 2 comparison

The original 76 process kills and 27 injected storage I/O scenarios left complete
region files. Each regional snapshot was exactly the old or the new contents.
All nine modeled obligations were still owed or already effected after a kill.
Uncommitted work replayed. Different regions could recover at different saved
rounds. Keep the per-region state and replay sequence when comparing the candidate.

Transient write faults propagated from CubeStorage.flush and a later flush
could retry them. Persistent faults left edits unwritten. A failed region read
could cause subsequent flushes to return normally while updates in that region
were discarded. Use a separate outcome for read failures. The region-level
model co-locates effects with obligations, while vanilla follow-up ticks reside
in separate carrier files. Use the dedicated-server traces for that handoff.

On both dedicated loaders, death immediately after the second carrier save
left five cube-owned ticks on disk and restored two carrier fluid ticks at
adoption. After the subsequent cube save on NeoForge, the same fixture had
three cube-owned ticks and two carrier fluid ticks at adoption. Compare the
two stores at each logical boundary when measuring candidate replay.

Unknown IDs and positions outside the cube are dropped without counters. A
malformed list container can empty an entire lane. Numeric tag types coerce.
A missing or string coordinate becomes zero and can be accepted in cube zero.
Valid entries interleaved with rejected entries retain order and multiplicity.
Row 2 must count rejected entries and preserve valid obligations across conversion.
See the local raw JSON, FAULT-BASELINE.md and FAULT-TABLES.md for individual
boundaries and observed outcomes.

On a real server, changing directory permissions left already-open carrier
region channels writable. In the disposable worktree the installer adds a
test mixin at RegionFile.write. Mode `io` rejects writes to the fixture's
carrier region directory during the save, counts actual IOException injections
and rejects a run with a count of zero. This keeps a successful write through
an open descriptor from masquerading as a carrier failure.

In the NeoForge clean-shutdown control, the server had nine live follow-up
fluid ticks before shutdown. Only the two from the first carrier save appeared
on adoption in the next process. Later cube edits had not marked the carrier
chunk dirty. Keep a count of follow-up ticks still in the carrier at every
boundary, in addition to the cube-owned dispatcher queues.

In the Fabric whole-carrier injection, 55 attempted chunk writes threw the
injected IOException. The carrier save propagated a CompletionException.
Making the cube region directory unwritable separately caused the cube-save
wrapper to log a write error and return normally. The injected run reached its
completion receipt. Its raw trace is faults/fabric-write-failure/trace.jsonl.

The NeoForge whole-carrier injection also rejected 55 writes and raised
CompletionException(IOException). Both loaders passed the independent
dirty-carrier control. With the carrier clean, a save left its follow-up
ticks at the old round. Marking it dirty caused the next save to write the
new list. A failed carrier save allowed the cube region to advance, and an
explicit dirty-carrier retry after clearing the fault wrote the newer list.
On both loaders the separate cube-save failure returned normally and a later
writable save succeeded. The independent channel-injection source is archived
with the raw evidence in faults/reference-channel-probe.zip.

Both loaders also regenerated a cube with a missing block palette. A save of
the pristine replacement preserved the original region bytes. Editing and
saving the replacement destroyed the damaged cube and its four owed ticks
without a recovery copy. Row 2 requires quarantine for such an edited cube.
results.json records scenario counts, real-server boundaries and report hashes.
The Java layer distinguishes duplicate effects. The real lamp is idempotent,
so observing its final state alone cannot certify exactly-once execution.

## Divergent clean saves after a matched replay

Two independent NeoForge historical Mercator saves began with the same three
carrier fluid ticks. Each fresh JVM loaded those entries, advanced 20 steps
and observed the same water-front state at game time 1039. The falling-water
tick was absent from both live queues. One stopped save still contained the
three original overdue entries while the other contained none. The post-save
snapshot and final shutdown files agreed within each run. The comparator
reported three missing keys, with every other compared value equal across
189 cubes. mercator-carrier-replay.json records the full three rows, live
observations and receipts' SHA-256. This is a failed old/old equality gate
with the original probe save order. That probe closed and detached its cube
world before calling ServerLevel.save. The normal level-save event calls
cubes.save while attached. With the level saved while the cube world was still attached, both independent
Mercator replays persisted the same three overdue entries. All 35 files
outside the four carrier region files matched canonically, and the semantic
carrier rows matched between the snapshots and the final stopped worlds.
The attachedLevelSaveReplay receipt records that separate result. The nine cube-owned
obligations in the storage fault model remain independently accounted for.
