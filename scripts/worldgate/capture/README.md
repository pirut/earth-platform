# Client capture

Matched real-frame comparison of two Earth test builds, shaders off and stock Photon v1.3b, on both loaders.
Opt-in and test-only. It needs Python 3.9+ and Pillow. Nothing here has been run against a real client yet.

## Prepare

1. In a disposable linked worktree of each build: `python3 run.py install <worktree>`, then build the jar.
   The probe does nothing unless `EARTH_CAPTURE_REQUEST` is set. Never distribute that jar.
2. A `mods` folder with that jar, the pinned Iris and Sodium jars (docs/BUILDING.md) and the loader's other
   requirements. All jars except Earth's must be the same on both sides.
3. A stopped template world: seed 1234, Earth world type, with **no saved cubes at the capture sites** (saved
   cubes would hide what the new build generates). Only its `generator.properties` may differ between sides.
4. An `earthplatform/cache` folder that already holds every tile the sites need. Captures run offline.
5. A launch command for a disposable test instance. It must use `{game}` as the game directory, open the
   save `Capture` (`--quickPlaySingleplayer Capture`) and stay in the foreground until the game exits.

## Run, per loader and shader state

```sh
export EARTH_CAPTURE_OPT_IN=1
python3 run.py capture --loader fabric --shader off --head <sha> --world W --cache C --mods M \
  --photon photon_v1.3b.zip --sites ../terrain/sites.json --output before -- <launch> {game}
# Make masks/<id>.png (1920x1080, white = must not change, black = intended change, shadows, lighting).
python3 run.py freeze-masks before masks masks.json
python3 run.py capture ... --head <new sha> --before before --masks masks.json --output after -- <launch> {game}
python3 run.py compare before after masks.json diff            # exit 1 until reviewed
python3 run.py compare before after masks.json diff-reviewed --review review.json
python3 run.py verdict <four compare.json files>
```

Draw masks from the before frames and the planned change only, never from after frames.

`diff/<id>.png` is the labelled before, after and difference image for the PR. After looking at every one, write
`review.json`: `{"reviewer": "...", "holes": false, "seams": false, "images": {"<id>": "<sheet_sha256>"}}`.

## Gates

A site is captured at 1920x1080, noon, clear, HUD off, after terrain, far LOD, mesh and upload queues have been
empty and counts unchanged for 60 frames. A timeout, missing terrain, a missing or blank frame, a moved camera,
a changed shader pack or input, a different GPU or an unmatched mod set fails the run. A comparison fails when
over 1% of a site's unchanged region differs by more than 8/255 in any channel. A mask must cover at least 25%.

The camera stands 60 blocks above the generated surface; the after run reuses the before positions.
Frame time, memory and bytes are not measured here.

## Tests

`python3 -m unittest test_capture` uses a stand-in launcher with drawn images. It does not start Minecraft.
