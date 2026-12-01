# Install the old-engine probe

Use a clean, linked worktree at 1dbf1ef5 and run
`python install.py /absolute/path/to/disposable-worktree` from this directory.
The installer adds startup and tick hooks to that checkout to generate
pre-dispatch and post-simulation files on both loaders. Ordinary builds from
the PR do not include the driver. The opt-in Gradle properties are
`baselineRun`, `baselineOutput`, `baselineCache`, `baselineWarm` and
`baselineSource`. Use fresh run and output directories for each invocation.

Set JDK 21 and the checked build inputs described in docs/BUILDING.md. From this directory:

```sh
python run.py "$CHECKOUT" neoforge "$GRADLE_9_2_1" "$OFFLINE_CACHE" "$RUN_A"
python run.py "$CHECKOUT" neoforge "$GRADLE_9_2_1" "$OFFLINE_CACHE" "$RESTART_A" --restart-from "$RUN_A/capture"
```

Use Fabric with Gradle 9.8.2. Repeat each pair in independently generated
directories and use the generation comparator for each phase. The restart probe
reads cube storage in a fresh JVM. It copies the saved carrier snapshot for
comparison. The played-save drill exercises a full-server world restore.

For a live carrier restart use a fresh process for each pin:

```sh
python run.py "$CHECKOUT" neoforge "$GRADLE_9_2_1" "$OFFLINE_CACHE" "$REPLAY" \
  --restart-from "$RUN_A/capture" --live-carrier-pin highlands-v1
```

The probe loads the two carrier columns, checks three saved water ticks,
advances 20 simulation ticks and checks for water at (9, 12294, 8), which was
dry before dispatch. Read the completion and live-carriers receipts together.

For the current-data panel add `--current-data --generation-mods "$LOADER_JARS"`
and use a separate dataset cache. The runner verifies the four jars against
`../corpus/generation-mods.json` before boot. Warm the cache once with
`--warm`, pass the resulting `--cache-manifest "$WARM/cache-sha256.json"` to each offline run. The runner rehashes the entire cache before and after the capture.
The probe pins settings through CubicSettings, enables structures, searches
the ocean site for a shipwreck or ruin, and retains underground neighbour
cubes. Check actual generated witnesses with coverage.py. Finding a structure
start alone does not prove it emitted a fluid tick.

During live replay, wait for vanilla's entity-data and ticking-chunk futures
before advancing the simulation clock. A ticket can satisfy block-ticking
distance while the carrier still has outstanding I/O. The probe freezes
simulation during this barrier and records the fluid state and whether its
follow-up tick is still scheduled after 20 steps.

Use `--generation-pack stock` without additional jars to run the old Earth
preset by itself. `--generation-pack regions` selects the separate Regions
Unexplored and Galosphere lock for the modded panel. The default modded pack
uses Biomes O' Plenty. Preserve each pack's own registry receipt, cache
manifest and comparison. Never compare one pack's output against another's.

Compare two independent live replays after both servers have stopped. Use
the specific pin and each run's capture directory. The command checks their
source receipts, settings, registry inputs, complete coordinate panel and
matched simulation before writing the semantic per-XYZ diff.

```sh
python ../verify_live.py fabric highlands-v1 "$REPLAY_A/capture" "$REPLAY_B/capture" "$DIFF"
```

In the historical Fabric Highlands pair both runs loaded three saved fluid
ticks and produced falling water after 20 steps. Across 99 cubes, all 405,504
block states, 6,336 biomes, 202,752 heightmap entries and the remaining semantic
records matched. The raw carrier files differed in LastUpdate on 18 chunks
outside the manifest. No additional normalized field was needed.

To isolate a pin in its own empty server directory and JVM, pass
`--only-pin web-mercator-v1` on generation and restart, and verify the four
resulting capture directories with `verify_repeats.py --pin web-mercator-v1`.
Repeat with BTE and Highlands. The earlier three-pin historical proof used
the fixed Highlands, Mercator, BTE order in a shared server process. Its
post-simulation cubes put the first dry block under the water column at Y
12294, 12291 and 12292, respectively. The live replay records that block's
actual XYZ, verifies adoption and consumption of the saved falling-water tick,
and compares the resulting fluid and matched clock on both sides.

`panel_pair.py CHECKOUT LOADER GRADLE CACHE OUTPUT PIN` runs two independent
single-pin generations, restarts their actual carriers, and writes semantic
diffs for pre-dispatch, post-simulation and restart. Use fresh output roots.
For current data, supply the same cache manifest and generation-pack arguments
as run.py. The full-data regional panel uses the eight search centers in sites.json.
Use `--water-witnesses-only` to run a separate panel over the two surface
neighborhoods in `../corpus/current/water-sites.json` and the edit fixtures.
The two workloads have separate cache manifests.
The optional `--match-generated-uuids` uses the pre-dispatch bijection and
writes its complete mapping alongside the three reports.

Warm the exact generation workload on both Earth pins before freezing its
shared cache. An earlier offline biome lookup succeeded while full cube
generation needed an additional climate row. For a water-panel warmup, add
`--warm --water-witnesses-only --only-pin PIN` to run.py with the current
generation pack, giving each pin a separate run directory and sharing only the
agent-created cache. Use the manifest written after the last warmup for all
offline panel_pair.py runs. Each offline capture checks the entire key set
and SHA-256 values both before and after the server.

The pair runner checks an available checked-in coordinate manifest against each
original before replay. To freeze a new profile, supply its warmup coordinates
with `--coordinate-manifest PATH`; include the seed, pin, heightmap types and
the full cube list in generation order. The two independently captured panels
must also agree with each other.

For the Fabric Regions Unexplored profile, the runner stages the two original
NightConfig 3.8.0 nested jars from the pinned Forge Config API Port 21.1.6.
Loom's dev classpath lost those nested mod entries, so TerraBlender's older
3.6.7 won discovery and startup failed on WritingMode.REPLACE_ATOMIC. The
runner verifies all three artifact hashes and records the selected libraries in
the invocation. Set EARTH_FABRIC_CONFIG_PORT_JAR to the original config port
jar if it is outside the Gradle module cache.

### Fixing the test inputs for modded generation

The first NeoForge regional Mercator warmup and its first offline generation
had the same 604 cube coordinates. Before dispatch 286 voxel states differed
in pine and larch foliage, branches and logs. The nine drowned also had
different spawn-reinforcement and knockback-resistance attributes. This is a
warmup-to-offline diagnostic and cannot establish offline repeatability. All
three phases retained the differences. The comparator keeps these fields.

The locked Regions Unexplored 0.5.6.1 pine and larch feature methods construct
unseeded java.util.Random instances even when the world gives them a seeded
RandomSource. Vanilla's Entity constructor also creates an unseeded source,
used by drowned for spawn attributes. In an instrumented checkout,
`--seed-constructors` supplies two separate deterministic streams to these
constructors on the thread driving the corpus. Their seed uses the corpus
seed, projection and generation/restart phase. Other threads and ordinary
server gameplay keep their usual RNG. The two test mixins supply random
inputs only. All resulting blocks, attributes, UUID references and passenger
data still enter the comparison. Each phase records its seed and both draw
counts in rng-inputs.json. A mismatched profile or draw count invalidates a
pair. Preserve the original uncontrolled diagnostic alongside the controlled
runs.

The locked Galosphere Fabric build reaches server startup after selecting the
correct config libraries, then fails inside Earth's VanillaCaves when the
vanilla-only registry builder finds an unreferenced galosphere:pink_salt_caves
key. The `regions-mythic` profile selects a separate ore provider, Mythic
Upgrades 5.1.0, and keeps Regions Unexplored and TerraBlender. It pins Cloth
Config as required by the loader metadata. Supply the matching jars in
`--generation-mods` and keep this pack's receipts separate from Galosphere.

The optional `--normal-overworld` current-data profile exercises the same
pinned Earth dimension alongside a vanilla noise overworld. Use independent
fresh runs for this preset. Mythic Upgrades 5.1.0 on Fabric registers its
global necoium features with Fabric's foundInOverworld biome selector. Earth's
primary preset uses a flat void overworld. Its saved Mercator regional panel
had zero Mythic ore blocks on Fabric and 57 on NeoForge. Its loader-specific
ore registrations and block-tick differences remain visible in the primary
profile. The other overworld profile has a distinct server.properties hash.

In the alternate vanilla-overworld profile, Fabric generated 28 Mythic ore
voxels inside untouched Earth Mercator cubes. One necoium ore was at
(−10,229,824, 1,761, −5,294,276). The 604 coordinates and their generation
order matched the primary profile. See corpus/current/fabric-overworld-ore-witness.json
for the first saved generation. That receipt establishes feature coverage.
The independent pair and fresh-server replays have separate receipts.
