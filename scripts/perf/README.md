# Performance benchmarks

## Comparable cases

`bench.py` runs one case, fails if it did not finish or if any data was missing
or failed to download, and compares its fingerprints (what was generated) with
[the baseline for 9b3dc591](../../docs/perf/benchmarks-9b3dc591.md). Set
`JAVA_HOME` and the build inputs from `docs/BUILDING.md`, and `GRADLE_921` or
have the wrapper jar in `minecraft/`. On Windows use `py` for `python3`.

```sh
python3 scripts/perf/bench.py CASE --cache DIR --warm      # once, online
python3 scripts/perf/bench.py CASE --cache DIR --repeat 2  # measured, offline
```

| Case | What runs | World properties |
| --- | --- | --- |
| `visit` | FirstVisitBench: a first visit to Mount Shasta, every far column | pinned at run time by `CubicSettings`, so it follows today's new-world defaults |
| `wilderness` | CubicBench at Mount Shasta | [`pins/wilderness.properties`](pins/wilderness.properties) |
| `city-v1` | CubicBench at West Palm Beach | [`pins/city-v1.properties`](pins/city-v1.properties) |
| `city-waterfront-v2` | the same | [`pins/city-waterfront-v2.properties`](pins/city-waterfront-v2.properties) |
| `city-horizon-v3` | the same | [`pins/city-horizon-v3.properties`](pins/city-horizon-v3.properties) |

All use seed 1234. CubicBench cases make the cubes within 12 across and 6 up and
down of the pinned home, then the 64 nearest far columns at each of levels 1–8.
City cases also report city plan time, cube time, the size of a real save of
every cube made and the block entities in them. City plan time is measured first
and is not part of the cube time.

A measured run fails if the baseline file or its case is missing, or if the
fingerprints differ from it. Use `--no-baseline` to record a new one.

`DIR` belongs to the benchmarks: `bench.py` refuses a non-empty folder it did
not make, and deletes the derived caches in it (`processed`, `bare-earth-v1`)
before every run so each run does the same work. Logs and city map tiles go to
`DIR-runs` (`--out`). Timings count only on an idle machine; the output says
when other Java processes were running. The arrival time is **simulated**: the
moment the 27 cubes about the landing are generated, with no game, client,
lighting, meshing or network behind it.

City map tiles come from OpenFreeMap's current edition, which changes. A warm
run over a new cache and folder can fetch a newer map than the baseline's, and
city fingerprints then differ for that reason alone. Keep the warm cache and
`DIR-runs/worlds` for comparisons.

## Memory left behind by travel

`TravelMemoryBench` makes the ground of five places far apart, one after another, with the
game's number of threads, and prints what is still in use after a pause and a whole
collection of the heap. Run it with a game's heap, first with `EARTH_TRAVEL_WARM=1`:

```sh
EARTH_TRAVEL=DIR EARTH_BENCH_HEAP=7168m gradle -I ../scripts/perf/bench-heap.gradle test --tests '*TravelMemoryBench' -i
```

`EARTH_TRAVEL_FAR=100000` makes the whole far view at each place, as in the game, and
`EARTH_TRAVEL_CITY=1` goes round New York with cities on. In a city a few far columns
differ from run to run on the same code, so compare its cubes, not its far fingerprint.

## Old-engine paired performance baseline

This harness runs the existing `CubicBench` and `FirstVisitBench` methods in
fresh JVMs, sequentially, with two old-engine members (A, B) per pair. The later
candidate should replace B without changing inputs. Five pairs per benchmark
are the minimum. This is a NeoForge **test-classpath** measurement: Fabric has
no configured JUnit test source set. It does not certify either retail loader.

All runtime state and large logs live in
`~/.t3/status-reports/earth-on-chunks3/baseline/perf/`. The runner creates its own
cache and refuses existing run directories. It never reads a game instance,
opens Prism, logs in, or touches player saves. It does not purge OS disk caches
or stop unrelated processes. Run this when other baseline workers have finished;
Measured members hold when the one-minute load exceeds 30. `--max-load` can
raise this for explicitly provisional exploration; retain the captured evidence.

Prepare using JDK 21 and the checked inputs from `docs/BUILDING.md`
(`python3 scripts/perf/prepare.py` automates these paths when inputs are in
`~/.cache/earth-platform-1.21.1-inputs`):

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export EARTH_PERF_CLASSPATH="$HOME/.t3/status-reports/earth-on-chunks3/baseline/perf/classpath.txt"
# Set EARTH_INSTALLED_{IRIS_JAR,SODIUM_JAR,SHADER_PACK} and EARTH_BUG_COURIER_JAR.
cd minecraft
# Use the pinned Gradle 9.2.1 binary if the wrapper jar is absent.
./gradlew --no-daemon --max-workers=2 -I ../scripts/perf/export-classpath.gradle perfClasspath
cd ..
python3 scripts/perf/run.py --name warm-01 --warm
python3 scripts/perf/run.py --name paired-01 --pairs 5
```

Warmup permits downloads into the agent cache. Repeat warmup if needed. Measured
runs use macOS `sandbox-exec` to deny network and require unchanged SHA-256 cache
manifests. A missing tile fails; do not treat fallbacks or partial output as a
pass. These are warm **disk tile** runs with fresh JVMs, not cold physical disk
cache runs. OS caches remain uncontrolled; document that limit. No cache copied
from a JR game instance is allowed.

Defaults are Greenwich (45 N, 0 E), seed 1234 (the existing benchmarks), 4 GiB max
heap, 512 MiB initial heap, G1's JDK default, 4 active processors, 2 cube workers,
8 far samples per CubicBench level, levels 1–8, no elevation-traced streams in
CubicBench, FirstVisit search 256 and the existing 600-second far-loop cap measured from before preparation.
This is not a process timeout: preparation and final joins can exceed it.
All actual environment settings and the exact command are recorded. FirstVisit
retains its normal stream/preview generation; the two benchmarks are different
workloads. CubicBench uses its existing fixed `CubeOffsets` volume (horizontal
radius 12, vertical radius 6). FirstVisit uses its existing arrival/near volume
and full far-request set. A FirstVisit that times out, or has
data missing, fails. Use a longer `--seconds` when needed and freeze that setting
across pairs. The benchmarks now build the current new-world data sources and
size workers as the game does, so their numbers are not comparable with ones
recorded before that change.

Each run captures:

- benchmark stdout: cubes/s, codec costs, fingerprints; FirstVisit arrival,
  coverage milestones, worker failures and synthetic tick p50/p95/p99/max;
- exact aggregate allocated bytes from `com.sun.management.ThreadMXBean`,
  including bootstrap and all threads (not retained heap or a sampled JFR estimate);
- elapsed method time; `/usr/bin/time -l` wall/user/system time and maximum RSS
  in bytes on macOS (includes JVM bootstrap, not Gradle);
- before/after machine model, CPU, memory pages, load averages and process CPU/RSS;
- source revision, JDK, classpath hash, harness hashes and cache hashes.

The synthetic tick is not an actual server tick; the only benchmark source edit adds p95 to its existing tick report. No GPU is involved. First-playable here is the benchmark's 27-cube
arrival proxy, not a client play assertion. Frame p95/p99, fixed-pan/zoom,
upload stalls, wire/player and Mac mini evidence remain separate runtime gates.
A busy-host old/old pair can bound observed variability but cannot approve the
plan's >10% candidate regression gate. Cold OS disk-cache proof, real loader
parity and fixed-pan Mac mini measurements must be collected separately on
agent-created worlds with frozen settings.

## Dedicated loader runs

Install the worldgate probe into a new pinned worktree, then add the benchmark
bodies with `python3 scripts/perf/install_server.py "$CHECKOUT"`. It does not
work with the current benchmarks, which use JUnit's `@TempDir`, test helpers and
newer engine methods that the old engine's server does not have. It removes
JUnit discovery annotations and invokes the same methods after the dedicated
loader starts. From the PR checkout, with JAVA_HOME and build inputs set:

```sh
python3 scripts/perf/server_pair.py fabric "$CHECKOUT" "$GRADLE_FABRIC" "$CACHE" "$WARM" CubicBench --warm
python3 scripts/perf/server_pair.py fabric "$CHECKOUT" "$GRADLE_FABRIC" "$CACHE" "$PAIRS" CubicBench
```

Use a fresh output directory for FirstVisitBench and repeat both workloads with
neoforge and its Gradle version. Warmups can populate the agent cache. Measured
servers deny remote IP connections and rehash the cache. Check each runtime.log
for missing data and fallback warnings, all workload completion milestones and
the final fingerprints. Compare within the same harness. Allocation covers all
JVM threads during the benchmark body. RSS is the largest one-second sample
starting at method entry. Each member records its starting and ending load.

Use `--cache-name first-visit-full-cache` with the JUnit runner for a separate
long FirstVisit warmup while preserving a previously frozen measured cache.
Create that cache under the performance evidence root. A 600-second offline
FirstVisit member reached near completion but had missing far elevation and
land-cover tiles. Check the dataset failure counts and per-workload completion
in summary.json before interpreting a first-visit or settle-time result.

### Hardware-rendered Yosemite pan (NeoForge)

From a graphical Mac session, use a fresh Earth worktree at 1dbf1ef5 and the
same checked development build inputs as the dedicated-server benchmarks.
The source is a completed single-pin historical Mercator probe run with a
stopped, agent-generated server world. Supply its 384-file Terrarium cache.
Both clients use separate copies, a local development player and offline tiles.

```sh
python3 scripts/perf/pan/run.py install "$PAN_CHECKOUT"
python3 scripts/perf/pan/run.py pair "$PAN_CHECKOUT" "$GRADLE_NEOFORGE" "$SOURCE_RUN" "$FROZEN_CACHE" "$NEW_OUTPUT"
```

The first-playable clock starts at the travel request and stops at a visible
cube mesh with no screen covering the destination. The Apple GPU renders at
960 × 540 with shaders off, six chunks of view distance and five of simulation.
The 16-second pan turns 90° with FOV 70 → 30 → 70. It starts two seconds after
the far columns settle, or 120 seconds after arrival if they are still pending.
Read capture.json for the sample count, nearest-rank frame p95/p99, actual GPU,
heap, resolution, and far-column counts. Check runtime logs for offline misses
and invocation.json and result.json for machine load before using the timing.
