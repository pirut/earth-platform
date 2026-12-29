# Benchmark baseline for 9b3dc591

Recorded on 2026-12-29 with the benchmarks of [`scripts/perf`](../../scripts/perf/README.md)
run against `src/main` as it is at 9b3dc591. The exact fingerprint lines are in
[`benchmarks-9b3dc591.json`](benchmarks-9b3dc591.json); `bench.py` compares a
measured run with them and fails on any difference.

```sh
python3 scripts/perf/bench.py CASE --cache DIR --warm
python3 scripts/perf/bench.py CASE --cache DIR --repeat 2
```

Cases: `visit`, `wilderness`, `city-v1`, `city-waterfront-v2`, `city-horizon-v3`.
Seed 1234. World properties are in `scripts/perf/pins/`; `visit` pins a new
world at 41.4092, -122.1949 with `CubicSettings`.

## Fingerprints

| Case | Everything | Near cubes | Far |
| --- | --- | --- | --- |
| `visit` | | 3217, `f7576afa764cb43f` | one per level, in the JSON |
| `wilderness` | `777eba05f02e80a4` | 6357 | `b19775f14e950be4` |
| `city-v1` | `628160ec4a0dba5d` | 6357 | `909e622f2354ed47` |
| `city-waterfront-v2` | `f9ee2ca405d06755` | 6357 | `1bcc2d133f08e677` |
| `city-horizon-v3` | `3c3da471630b3085` | 6357 | `7fb1525c0fb85110` |

The far and "everything" values replaced earlier ones recorded the same day. The
far fingerprint now also hashes each packet as it is encoded, with its edits, and
the bench registers biomes by name so their ids are the same in every run. Near
cube fingerprints did not change, and neither did `src/main`.

Each case agreed with itself over two offline runs of one warm cache.
`city-horizon-v3` also matched from a second cache filled from empty. The city
cases used the OpenFreeMap edition current on 2026-12-29; a newer edition can
change city fingerprints without any code change.

## Timings: not idle

**These are not a speed baseline.** Another agent was building on the machine
during most of the runs. They show the size of each figure and need repeating on
an idle machine before any comparison. Ryzen 9 3900X (24 threads), Windows 10,
JDK 21, 4 GB heap, 16 cube workers, warm disk cache, two runs each.

| Case | City plan, 489 columns | 6,357 cubes, 16 threads | Save of every cube | Block entities |
| --- | --- | --- | --- | --- |
| `wilderness` | — | 1.79, 2.21 s | not measured | not measured |
| `city-v1` | 178, 133 ms | 4.03, 4.02 s | 2,022,620 bytes | 236 |
| `city-waterfront-v2` | 417, 404 ms | 4.37, 2.04 s | 1,960,416 bytes | 236 |
| `city-horizon-v3` | 411, 444 ms | 2.46, 3.06 s | 1,963,291 bytes | 236 |

| `visit` | Run 1 | Run 2 |
| --- | --- | --- |
| Arrival, **simulated** (27 cubes generated) | 9.4 s | 5.1 s |
| All near cubes | 13.9 s | 9.5 s |
| All 17,021 far columns | 34.3 s | 22.6 s |
