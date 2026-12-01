# Chunks3 migration: old-engine performance baseline

Status: **not certified; paired measurements outstanding**. Harness instructions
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

The first high-load, back-to-back offline CubicBench pair generated 6,357 cubes
per member and matched the complete benchmark fingerprint 79b10f193c8a3c12.
Both retained the cache hash and reported zero elevation, cover and climate
failures. A ran at 33 cubes/s (4,778,310,744 bytes allocated, 906,608,640 bytes
peak RSS), B at 39 cubes/s (4,763,068,720 bytes allocated, 643,350,528 bytes
peak RSS). Their one-minute load samples ranged from 162 to 192. A separate
Fabric dedicated-server run reached 28 cubes/s (1,919,607,456 bytes allocated
during the method and 786,235,392 bytes maximum sampled RSS). The dedicated
and JUnit harnesses produced different fingerprints and have different
allocation windows. Compare repeatability within each harness.
