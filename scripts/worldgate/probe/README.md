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
