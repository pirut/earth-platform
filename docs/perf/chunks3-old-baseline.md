# Chunks3 migration: old-engine performance baseline

**The offline pairs below are provisional.** Harness instructions
are in [scripts/perf/README.md](../../scripts/perf/README.md). Large evidence is
`~/.t3/status-reports/earth-on-chunks3/baseline/perf/`; see its `REPORT.md` for the
actual run outcomes and limitations. Do not use a warmup or successful Gradle
compilation as the plan row 1A performance gate.

The harness preserves NeoForge's generated JUnit JVM/module arguments and
transforming loader, runs each benchmark in a separate JVM, measures total
allocated bytes, method/process elapsed time and macOS maximum RSS, and captures
machine/load evidence and input hashes. Measured members deny network and require
an unchanged cache. Five old/old pairs establish repeatability before replacing
one member with the candidate. The runner holds measured loads above 30 by
default; a deliberately raised ceiling is exploratory evidence only.

The only benchmark workload source edit adds p95 to FirstVisitBench's existing
synthetic tick report. Generation, seed, sampling and tick work are unchanged.
No production engine changes are part of this work. Fixed cube volume is 6,357
near cubes in CubicBench. Far sampling uses 8 columns per supported level, 1–8.
FirstVisitBench's capped far loop can exit successfully before completion; inspect
its completion milestones and worker failures, not just the exit status.

These headless measurements do not supply cold physical disk-cache evidence,
Fabric retail-loader parity, actual server tick/frame distributions, rendered far
quality, fixed pan/zoom, upload stalls, bytes/player, or a hardware-rendered Mac mini run. Those gates
require the later controlled client/server scenario on agent-created worlds.

## Warmup evidence

Earth 1dbf1ef5, Apple M6 (12 CPUs, 24 GiB), macOS 27.2.1, OpenJDK
21.0.13.0.3, 4 active JVM processors, 2 cube workers, 512 MiB initial heap
and 4 GiB maximum. Both runs used Greenwich at 45° N, 0° E and seed 1234.

| Network-enabled warmup | Cubes/s | Arrival | p95 synthetic tick work | Allocated bytes | Maximum RSS bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| CubicBench | 45 (6,357 cubes) | — | — | 5,118,038,016 | 703,250,432 |
| FirstVisitBench | — | 122.7 s | 247.6 ms | 7,504,128,032 | 933,330,944 |

FirstVisit's 30-second warmup cap expired before near and far coverage
completed. Its arrival milestone precedes first-playable client state. CubicBench
sampled an empty ninth far level, so its aggregate far estimate was invalid.
The runner now samples levels 1–8. Warmup allowed downloads and encountered
upstream climate and elevation failures. The first measured run held at
one-minute load 348.95, leaving zero measured pairs. The Mac mini frame and
settle-time measurements remain outstanding.

The Mac18,5 benchmark host is the Mac mini. For loader-specific measurements,
the disposable server harness also runs both benchmark bodies after Fabric or
NeoForge startup and records sampled process RSS and method allocation. A
busy-host pair retains its load samples and can be inspected as provisional
evidence. The frame and settle-time columns require a rendered client.

## Offline pairs on the Mac mini

Each column gives members A and B of the first completed pair in that harness.
Allocation and RSS are in decimal GB.

| Workload | Cubes/s | 27-cube arrival (s) | Synthetic tick work p95 (ms) | Allocation (GB) | Peak RSS (GB) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Dedicated NeoForge CubicBench | 35 / 21 | — | — | 1.84 / 1.90 | 0.585 / 0.676 |
| Dedicated Fabric CubicBench | 46 / 34 | — | — | 1.85 / 1.88 | 1.126 / 0.852 |
| NeoForge JUnit CubicBench | 33 / 39 | — | — | 4.78 / 4.76 | 0.907 / 0.643 |
| Dedicated NeoForge FirstVisitBench, 600 s | — | 122.1 / 154.3 | 246.2 / 281.3 | 12.88 / 11.43 | 0.900 / 0.603 |
| Dedicated Fabric FirstVisitBench, 600 s | — | 87.8 / 157.7 | 259.9 / 398.9 | 14.01 / 7.19 | 0.963 / 0.610 |
| NeoForge JUnit FirstVisitBench, 600 s | — | 60.1 / 61.0 | 103.5 / 212.3 | 32.10 / 19.63 | 1.556 / 1.758 |

Each CubicBench member generated 6,357 cubes and recorded zero elevation, land
cover and climate failures. Both dedicated loaders matched fingerprint
3bf6204224ae1885. The JUnit pair matched 79b10f193c8a3c12. Every member kept
the frozen cache unchanged. Dedicated allocation covers the method and RSS is
sampled once per second. JUnit allocation includes bootstrap and RSS is the OS
process maximum. Compare members within the same harness.

The 600-second JUnit FirstVisit pair reached all near cubes in 124.7 / 153.9 seconds. It recorded
5,972 / 1,797 far-worker failures on offline cache misses and did not reach full
far coverage.  The measured pairs ran well above the
preferred one-minute load of 30 and cannot set a regression threshold.


The extended NeoForge JUnit FirstVisit pair reused the same offline cache.
Both finished with zero downloads, zero worker or dataset failures, 4,112 near
cubes, identical near and eight far-level fingerprints, and 17,021 far columns.

| Extended offline FirstVisit | A | B |
| --- | ---: | ---: |
| 27-cube arrival, s | 106.4 | 111.5 |
| All near cubes, s | 284.2 | 271.2 |
| All far columns, s | 2,566.0 | 1,974.9 |
| Full in-view coverage, s | 2,044.7 | 1,429.4 |
| Full drawn coverage, s | 2,538.7 | 1,947.5 |
| Synthetic tick work p95, ms | 352.6 | 255.1 |
| Allocation, GB | 49.93 | 50.03 |
| Process peak RSS, GB | 1.189 | 1.147 |

The shorter dedicated FirstVisit pairs recorded 1,999 / 503 far-worker
failures on Fabric and 604 / 335 on NeoForge.

### Hardware-rendered Yosemite

The NeoForge Mac mini client rendered the same 16-second pan and zoom twice
at 960 × 540 with shaders off. From the travel request to a visible cube mesh
took **35.41 / 21.25 s**. The two runs produced five and nine frame intervals.
Nearest-rank p95 and p99 therefore both select the slowest frame in each run,
**4,328.75 / 2,427.15 ms**. The first run started at one-minute load 341 and
ended at 318. The second ended at 230. Both had settled 60 of 19,870 wanted
far columns when the pan started after 120 seconds. The historical cache
missed distant tiles. Rendered time-to-settle exceeded the observation
window. The full-coverage numbers above come from the headless workload.
