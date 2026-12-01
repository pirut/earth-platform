# Terrain panel captured at 1dbf1ef5

The coordinate manifests are the actual output of the NeoForge offline capture at
seed 339088. Each cube triple is ordered X, Y, Z. Preserve the array order for
generation. Compare both loaders against the same golden panel. The Highlands
panel includes the existing-region, absent-pin fallback. The Mercator and BTE
panels use a Terrarium-only Earth generator with home 37.745, -119.59.

The checksum file lists the contents of the offline Terrarium cache relative to
its root. Verify with `shasum -a 256 -c /absolute/path/to/terrarium.sha256`
from that directory and check that its file set matches the manifest exactly.
The coordinate panel by itself does not establish that a particular structure,
biome, ore or pending-tick lane was exercised.

The pinned engine is Earth Platform 0.1.0-beta.88, Minecraft 1.21.1,
NeoForge 21.1.259, Fabric Loader 0.16.14, Fabric API 0.116.17+1.21.1,
Forge Config API Port 21.1.6 and OpenJDK 21.0.13.0.3. Runtime registry
receipts and effective settings accompany each generated capture.

Run `python coverage.py PRE_DISPATCH.sqlite [...]` from the parent directory to
list sample XYZ and counts for naturally generated lava, tree wood, ocean,
shore, glacial and non-Earth modded biomes, modded ore, and generated fluid
obligations. Edited sentinels are excluded. A nonzero status reports missing
witnesses across the supplied panels. Verify further location-specific claims,
including regional tree species and cave geometry, against the actual coordinates.


The final runtime panel is `baseline/corpus/neoforge-old-a`, repeated against
`neoforge-old-b`. These manifests supersede the development warmup panel: the
last Earth site is the Greenwich sign boundary at 45° N, 0° E, and the cache
checksum list includes its prewarmed tiles. Generation, stopped-world captures,
heightmaps and exact comparison reports live under
`~/.t3/status-reports/earth-on-chunks3/baseline/`; see `README-runtime.md` there.
The selected Earth pin remains historical Terrarium-only with structures off.

## Historical-pin result

Two independent runs and two fresh-JVM reloads per loader produced zero
old-vs-old differences in all 18 combinations of loader, pin and phase. All
24 scripted edit checks passed. See historical-results.json for counts and
scope. To repeat the strict decoded-file check from the parent directory:

```sh
python verify_repeats.py neoforge "$A" "$B" "$RESTART_A" "$RESTART_B"
```

Supply four capture directories with their own COMPLETE receipts. Use the same
command with fabric for Fabric. A differing file requires a coordinate-level
semantic dump and diff. The gate still needs full-data pins, generated modded
ore and biome, a generated fluid-bearing structure, and live carrier replay.

The current-data probe also visits the Lake Louise coordinates from EarthPlaces
and the Black Forest coordinates from ForestTypesTest. Its empty-world control
opens a directory with neither a generator pin nor cube regions and records
the Earth settings selected there. The historical fallback control removes
the pin beside existing cube regions and checks the newly selected Highlands
settings. Coverage also reports forest biomes and air at least 16 blocks below
the generated surface. Inspect the witnesses within the intended geographic
site before accepting a regional forest, cave or glacial-lake claim.

current/web-mercator-v1.properties is the file emitted by old Earth on
NeoForge with the current-data preset. It records the exact elevation, cover,
climate, forests, canopy, hydrology, river and projection settings. Its capture
is a network-enabled warmup. Use the offline receipts to establish equality.

The first current-data NeoForge warmup registered the expected Galosphere ore
features and Biomes O' Plenty biomes, then failed in Trees.grow at the
tree.rootPlacer read while generating the Mercator panel. The source is Earth
1dbf1ef5. See current-warm-1/runtime.log for the exception. Registry discovery
is insufficient to count either modded generation witness.

The current directory also contains the BTE settings emitted by the same
1dbf1ef5 CubicSettings.pinEarth call at Yosemite. Its companion Mercator
settings matched the live capture property for property. current/preset.json
pins both complete files and the Earth world preset, dimension, and dimension
type resources by source revision, path and SHA-256.

current/sites.json records the eight search centers in generation order, with
the exact block and cube X/Z returned by the pinned engine on both projections.
The complete cube manifest adds terrain-dependent surface Y, population
neighbors, edited cubes and structure placements. A search center alone cannot
establish its intended feature. In the interrupted Regions Unexplored Mercator
warmup, the cold ocean ruin's locate position was (-10743367, 98, -3504590);
its actual placed blocks instead intersected cube Y 3 and 4. The current probe
retains the placed cube bounds and their neighbors. The partial save also
contained naturally generated Galosphere deepslate palladium ore at
(-5, 18, -4445169) and Regions Unexplored pine taiga and logs in the Black Forest.

The stopped 604-cube Mercator warmup contained 376 ordered fluid ticks, 690
block ticks and nine generated entity tags within the cold ocean ruin's placed
bounds. mercator-ruin-witness.json and regions-mercator-coordinates.json in
current/ record the observed values and coordinate order. The final repeated
offline runs provide the equality proof for this panel.

The offline water discovery identified minecraft:beach and
earthplatform:glacial_lake on both projections. Its 5,106-file cache has the
same checksums before and after the lookup. Use current/water-cache-sha256.json
with the independent water panel. Lookup receipts alone do not certify every
generated cube or tick. The water-panel run captures the actual regions,
heightmaps and live restart to compare.
