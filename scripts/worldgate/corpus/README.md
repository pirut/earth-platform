# Terrain panel captured at 1dbf1ef5

The coordinate manifests are the actual output of the NeoForge terrain warmup at
seed 339088. Each cube triple is ordered X, Y, Z. Preserve the array order for
generation. Compare both loaders against the same golden panel. The Highlands
panel includes the existing-region, absent-pin fallback. The Mercator and BTE
panels use a Terrarium-only Earth generator with home 37.745, -119.59.

The checksum file lists the contents of the offline Terrarium cache relative to
its root. Verify with `shasum -a 256 -c /absolute/path/to/terrarium.sha256`
from that directory and check that its file set matches the manifest exactly.
The coordinate panel by itself does not establish that a particular structure,
biome, ore or pending-tick lane was exercised.
