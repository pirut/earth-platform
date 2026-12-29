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
| `wilderness` | `e015374dec20df69` | 6357 | `465d82e6241a5e8b` |
| `city-v1` | `d2702063fc4f2bae` | 6357 | `a74626e3996d0c12` |
| `city-waterfront-v2` | `199e3414191d96c6` | 6357 | `e6f0d91a311e13d9` |
| `city-horizon-v3` | `86f19cca00503bb9` | 6357 | `39500b31c871b764` |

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
| `wilderness` | — | 1.40, 1.41 s | not measured | not measured |
| `city-v1` | 90, 105 ms | 2.72, 2.67 s | 2,022,620 bytes | 236 |
| `city-waterfront-v2` | 389, 399 ms | 3.03, 3.18 s | 1,960,416 bytes | 236 |
| `city-horizon-v3` | 406, 434 ms | 2.23, 2.69 s | 1,963,291 bytes | 236 |

| `visit` | Run 1 | Run 2 |
| --- | --- | --- |
| Arrival, **simulated** (27 cubes generated) | 5.2 s | 4.9 s |
| All near cubes | 8.9 s | 8.7 s |
| All 17,021 far columns | 21.5 s | 23.5 s |
