Earth Platform build 98 improves mountains, shores, forests and distant terrain during flight. Create a **fresh Earth world** for the new survey and surface rules. Existing worlds keep their saved terrain settings. Older saves without the new detail settings keep those modes off.

Requires Minecraft 1.21.1 on NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API 0.116 or newer and **Forge Config API Port 21.1.6 or newer**. The Fabric pack selects Loader **0.19.5** and includes both required dependencies. Optional mods may require newer loader versions.

### Mountain detail

- New worlds use swissALTI3D across surveyed parts of Switzerland and Liechtenstein. Wider views use swissALTIRegio. Both come from swisstopo. See the [data credits](https://github.com/pirut/earth-platform/blob/combined-98/CREDITS.md) for the regional sources.
- US terrain uses finer readings at distance. The closest US views still use the same 10 m data. Canada gets finer readings up close where surveys exist. First visits can download more data.
- Across the world, steep snowy faces expose more rock. Larger patches of stone, andesite and tuff remain visible from a distance. High glaciers retain more snow in summer, with less exposed blue ice. Low icefalls retain their existing treatment.
- New worlds enable relief `v2` by default. Dry natural slopes gain rock outcrops, scree and soil patches based on slope, climate and local rock. Relief changes surface materials and preserves terrain heights. The v2 rules filter false detail at some survey joins.

### Lakes and shores

Water stays level over more survey dips. A distant low bank has less influence on a lake when other shores support its water level. Some shoreline gaps and stepped river reaches remain.

New worlds enable shore `v1` by default. Lake and river beds deepen gradually from their banks. Bed materials vary with depth, temperature and slope, with coral in suitable warm, shallow seas. Freezing water, glacial lakes and warm-lagoon lakes retain their existing beds.

### Forests

New worlds enable forest `v1` by default. Tree density, species, shapes and ground cover vary with climate, slope and nearby open land. Forest edges grow thinner and lower, and mapped canopy heights guide tree height. Distant forest views retain canopies and use updated crown textures and shading.

### Flight and distant views

The globe shows relief and route profiles. Arrival data starts loading earlier. Zoom prioritises detail along your line of sight, and smooth terrain follows ridges more closely.

Terrain requests look ahead during creative and elytra flight as well as at jet-stream speeds. Retained terrain previews ahead of the player are queued for replacement. During sustained slow frames in fast flight, adaptive pacing limits queued terrain meshes. Mesh uploads can use more time when a backlog builds up, and block appearance uploads proceed independently of terrain workers.

### Saved builds and data caches

Recovery of distant views for older saved builds respects edits made during recovery, including demolition. Terrain generation reuses coordinate calculations, land-cover samples and shoreline searches. Temporary fallback survey data stays out of derived terrain caches. Cache cleanup continues when a download finishes during a directory scan.
