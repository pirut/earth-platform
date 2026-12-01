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
| Dedicated Fabric FirstVisitBench, 600 s | — | 87.8 / 157.7 | 259.9 / 398.9 | 14.01 / 7.19 | 0.963 / 0.610 |
| NeoForge JUnit FirstVisitBench, 600 s | — | 60.1 / 61.0 | 103.5 / 212.3 | 32.10 / 19.63 | 1.556 / 1.758 |

Each CubicBench member generated 6,357 cubes and recorded zero elevation, land
cover and climate failures. Both dedicated loaders matched fingerprint
3bf6204224ae1885. The JUnit pair matched 79b10f193c8a3c12. Every member kept
the frozen cache unchanged. Dedicated allocation covers the method and RSS is
sampled once per second. JUnit allocation includes bootstrap and RSS is the OS
process maximum. Compare members within the same harness.

The FirstVisit pair reached all near cubes in 124.7 / 153.9 seconds. It recorded
5,972 / 1,797 far-worker failures on offline cache misses and did not reach full
far coverage. The first-playable client timestamp, rendered settle time and
p95/p99 frame time remain unmeasured. The measured pairs ran well above the
preferred one-minute load of 30 and cannot set a regression threshold.


The 3,600-second NeoForge JUnit FirstVisit warmup populated a separate cache.
Its first network-denied member completed with zero worker and dataset failures,
zero downloads and unchanged cache contents. The 27-cube arrival took 106.4 s,
all near cubes 284.2 s, and all 17,021 far columns 2,566.0 s. The headless
benchmark reached 100% in-view coverage at 2,044.7 s and 100% drawn coverage
at 2,538.7 s. Synthetic tick work p95 was 352.6 ms, allocation 49.93 GB and
process peak RSS 1.189 GB. One-minute load ranged from 151 to 167. Far-worker
failures in the shorter Fabric dedicated pair were 1,999 / 503.
