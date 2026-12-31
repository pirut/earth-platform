# Privacy

Earth Platform downloads map data (elevation, climate, land cover, rivers and, if you turn it on, satellite imagery) from the hosts listed in [CREDITS.md](../CREDITS.md). Those requests ask for map tiles by area, as any map viewer does; they carry no account or player data.

New worlds use the map of OpenFreeMap whether Cities & Roads is on or off: with it on to build streets and houses, with it off to know where roads and bridges have to be taken out of the ground. The computer running the world requests a map edition and nearby vector tiles from `tiles.openfreemap.org`. The host receives the requesting IP address and the tile coordinates of areas you view, including distant zoom targets. Each tile stays in the world's `cities/openfreemap-v1` folder, or with Cities & Roads off `roads/openfreemap-v1`, under the cubic dimension. With Cities & Roads off a road that runs through water on a narrow strip also has the finer tiles along it asked for, to see whether anyone lives there; they lie in `roads/openfreemap-v1/buildings`. Sharing a save can reveal those areas. The normal cache limit does not remove these files. Worlds made before this version with Cities & Roads off ask this host nothing, and nor do new ones made with `-Dearthplatform.earth.roadless=false`.

A new world with Cities & Roads on also draws real farm fields. The computer running it requests the field outlines near the areas you view from `data.source.coop`, which receives the requesting IP address and which parts of the file are asked for.

Nothing else leaves your computer. The mod sends no reports, analytics or crash data anywhere.

## Performance log and export

The game keeps a small local performance log in `earthplatform/perf/` (see [PERFORMANCE-LOG.md](PERFORMANCE-LOG.md)). `/earthperf export` packs it into one zip under `earthplatform/perf/exports/`. It only saves the file; you decide whether to attach it to a bug report.

| In the log | Never in the log |
| --- | --- |
| Mod version and commit | Player name, UUID or skin |
| Java version, OS name and version, CPU thread count, maximum memory | Coordinates, place names, world names or seeds |
| GPU vendor, model and driver version, OpenGL version | Server addresses, chat or commands |
| Window size, render and simulation distance, frame limit, vsync | File paths or folder names |
| Whether a shader pack is on (not which one), far detail and sharpness | Other mods or resource packs |
| Frame times, memory use, far terrain and cube counts, timings of each stage in milliseconds | Error messages (only the kind of error, such as `java.lang.OutOfMemoryError`) |

Start the game with `-Dearthplatform.perfLog=false` to turn the log off.
