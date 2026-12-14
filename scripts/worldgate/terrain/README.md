# Worldwide numeric terrain gate

This opt-in runner samples the real `EarthGenerator` at 64 fixed geographic sites. `sites.json` is an ordered array of `id,lat,lon,yaw,pitch,terrain` records. Cameras are capture inputs; the numeric probe uses the pinned home coordinates, without a safe-arrival search. Seed 1234, a 5×5 grid at eight-block spacing, and far levels 3, 4, 5, 6 and 8 are frozen in the runner. Samples cover ground Y, water Y and the named surface block state, including its properties. Heights retain the generator's sea level (62); the dry-water sentinel remains `Integer.MIN_VALUE`.

The probe follows the existing AlpineProbeTest approach: boot test registries, redirect the data cache, and open a pinned world through `CubicSettings`. It copies each supplied `generator.properties` byte for byte. It never derives old pins by stripping new defaults. For each site it resets source objects before a cold pass and repeats on the same generator for the warm pass. Cold means empty source memory with an already populated disk cache, not a download benchmark. Full caches are required; the tool does not download them.

## Prepare inputs

Use separate private directories per pin profile. Supply a populated cache and a `pins/` directory containing exactly one saved pin file per catalog site (`matterhorn.properties`, for example). Each file must use its site's latitude and longitude; preserve all other pins from that historical profile. Record any preparation separately. Do not replace surveyed data with synthetic tiles to obtain a passing terrain run.

The runner rejects empty files, symlinks, partial files, `.none` and `.missing` markers, missing pins and extra pins. This is deliberately stricter than normal playback: even confirmed absence markers require investigation or a separate qualified input corpus. SHA-256 covers the full catalog, every cache file and every pin. The exact same inventory must remain after generation. Derived cache misses that write new files therefore fail the first attempt; prepare the complete cache before freezing it.

After integrating these new files into a checkout at baseline `f25e1bd70252ce41ef2288ab4bc5970eb32797db`:

```sh
python3 scripts/worldgate/terrain/run.py freeze \
  --catalog scripts/worldgate/terrain/sites.json \
  --cache /absolute/profile-cache --pins /absolute/profile-pins \
  --output /absolute/profile-inputs.json
```

Use JDK 21 and the checked build inputs in `docs/BUILDING.md`. Compile the probe first. Prepare a separate immutable `runtime/` directory containing the actual runtime jars, compiled classes, resources and external checked build inputs used by the command, without credentials or logs. Include loose `.class` files for `EarthTerrainRegressionProbeTest`, `EarthGenerator` and `CubicSettings`: the probe hashes its actual loaded class resources and requires those bytes in the runtime bundle. The bundle inventory is checked before and after execution. The `--head` value is the operator's declared source revision; the tool does not infer it from jars. Keep the build's own artifact provenance with the receipt.

## Capture

Run from `minecraft/`, using absolute paths for all input arguments:

```sh
EARTH_TERRAIN_OPT_IN=1 python3 ../scripts/worldgate/terrain/run.py capture \
  --cache /absolute/profile-cache --pins /absolute/profile-pins \
  --manifest /absolute/profile-inputs.json --runtime /absolute/runtime \
  --probe-source /absolute/checkout/minecraft/src/test/java/io/earthplatform/minecraft/cubic/earth/EarthTerrainRegressionProbeTest.java \
  --loader neoforge --head f25e1bd70252ce41ef2288ab4bc5970eb32797db \
  --output /absolute/new-evidence-directory \
  -- ./gradlew --offline --no-daemon test --tests '*EarthTerrainRegressionProbeTest' --rerun-tasks
```

`--catalog` defaults to the catalog beside the runner. A custom path must be the exact frozen catalog. `--timeout` defaults to 7200 seconds. The command is an argument array, never shell-evaluated. A nonzero command, timeout, skipped test, absent output, source failure, network-enabled source, transfer, unfinished source read, degraded elevation reading or layer warning prevents a receipt. The probe checks the actual classpath's loader service provider against the declared loader. This is a headless generator check, not proof of a launched loader/client.

For Fabric, `fabric-tests.init.gradle` supplies the shared probe, registry helper and JUnit dependencies without changing the published mod. Compile with this init script, prepare the immutable runtime bundle, and repeat capture from `fabric/`, with `--loader fabric` and this command after `--`:

```sh
gradle --offline --no-daemon -I ../scripts/worldgate/terrain/fabric-tests.init.gradle test \
  --tests '*EarthTerrainRegressionProbeTest' --rerun-tasks
```

Both commands are integration recipes. This handoff has not compiled or executed Java or Gradle. Fabric test wiring needs its first build check during integration.

## Compare

```sh
python3 scripts/worldgate/terrain/run.py compare /absolute/old-a /absolute/old-b
python3 scripts/worldgate/terrain/run.py compare /absolute/old-neoforge /absolute/candidate-neoforge
python3 scripts/worldgate/terrain/run.py compare /absolute/candidate-neoforge /absolute/candidate-fabric
python3 scripts/worldgate/terrain/run.py compare /absolute/old /absolute/new-pins --mode delta
```

Old-pin comparisons require identical full input manifests, probe and runner revisions, and distinct run IDs. Every sampled integer and material string must agree. Same-loader independent old repeats establish determinism; cross-loader comparison then checks the same frozen pin profile. Repeat this for every historical pin profile under test. Keep raw output, receipts and process logs together. Receipts bind file hashes; they are local evidence records, not signatures or a hostile-tamper defense.

Reports include exact numeric SHA-256 fingerprints, near/far height drift, changed water/material counts, argmax displacement, cold/warm latency and p95, source download/failure/cache counters, observed used heap and cache bytes by namespace. The Java probe rejects degraded source readings and elevation-layer warnings; Python rejects incomplete or mismatched output and post-run cache changes.

Exit 0 with `gate: pass` means sampled old-pin equality. Exit 1 means numeric differences or `review-required` for new pins. Exit 2 means incomplete/invalid evidence. Delta mode always needs review, including zero-delta runs: the tool cannot determine intended changes or real-world height accuracy. Argmax displacement is only a ridge proxy over this small grid. Equal-height ties use the first cell in catalog sample order.

The runner does not certify full generated cubes, vegetation, save/reload/replay, edited worlds, drainage, shore-step topology, surveyed datum controls, renderer seams, frame times, stalls, process peak memory, cold network transfer budgets or height error against survey truth. Use the existing worldgate save/replay tools and the paired client capture gates for those checks. Used heap is a sample, not process peak memory; zero offline transfer bytes is supported by offline source settings and zero download counters, not packet capture. No new source or terrain pin should activate on this receipt alone.

## Offline contract tests

```sh
cd scripts/worldgate/terrain
python3 -m unittest -v test_terrain
```

These tests use synthetic output and a mocked process. They check input sealing, incomplete-output rejection, changed cache rejection, receipt integrity, independent-run checks, exact drift failure and mandatory new-pin review. They do not produce generator evidence.

## Single-location smoke check

`smoke` runs the same real generator probe at exactly one catalog location. It
writes `smoke.json` and a process log, never a gate receipt. `freeze`, `capture`
and `compare` still require 50–100 sites and reject smoke output.

Prepare a one-record catalog with the same fields as `sites.json`, its matching
saved pin in a directory containing no other pins, and a populated data cache.
Use a disposable copy of the data cache: smoke permits derived cache writes and
does not freeze the full cache inventory. Source failures, degraded elevation,
network use and cold/warm mismatches still fail the check.

```sh
EARTH_TERRAIN_OPT_IN=1 python3 ../scripts/worldgate/terrain/run.py smoke \
  --catalog /absolute/one-site.json --pins /absolute/one-site-pins \
  --cache /absolute/disposable-cache --output /absolute/new-smoke-directory \
  -- ./gradlew --offline --no-daemon test --tests '*EarthTerrainRegressionProbeTest' --rerun
```
