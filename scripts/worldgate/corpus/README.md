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
