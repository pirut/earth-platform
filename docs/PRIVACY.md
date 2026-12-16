# Privacy

Earth Platform downloads map data (elevation, climate, land cover, rivers and, if you turn it on, satellite imagery) from the hosts listed in [CREDITS.md](../CREDITS.md). Those requests ask for map tiles by area, as any map viewer does; they carry no account or player data.

When you enable Cities & Roads, the computer running the world requests a map edition and nearby vector tiles from `tiles.openfreemap.org`. The host receives the requesting IP address and the tile coordinates of areas you view, including distant zoom targets. Each tile stays in the world's `cities/openfreemap-v1` folder under the cubic dimension. Sharing a save can reveal those areas. The normal cache limit does not remove these files.

New Cities & Roads worlds (urban-v5) also check the Overture Maps catalog at `stac.overturemaps.org` and request byte ranges of `buildings.pmtiles` from `overturemaps-extras-us-west-2.s3.us-west-2.amazonaws.com` for mapped tiles with buildings. Both hosts see the requesting IP address. The catalog lookup identifies the dataset and the archive ranges can reveal the area viewed. The save keeps selected details and tile decisions in `cities/overture-buildings-v1`, outside the cache limit. Sharing it can reveal those areas too. Older styles, previews and the Satellite map make no Overture requests.

The **Satellite** button on the world setup globe and N map is a separate client-only opt-in, off when each map opens. While enabled it requests area tiles from `tiles.maps.eox.at` (only the 2016 `s2cloudless_3857` mosaic), and at fine zoom a map edition and vector tiles from `tiles.openfreemap.org`. Those hosts receive your IP address and the coordinates of areas you look at, even without creating a world or travelling. These requests contain no player, account, world or server information. Turning the layer off or closing the map cancels queued work and discards late display results; a transfer already in progress may finish. Neither world-generation option turns this map layer on.

The client map keeps imagery and source street tiles under `earthplatform/cache/map-satellite-v1`, outside saves. The normal cache limit covers that folder, and its raw street cache also trims to 48 MiB. Deleting it is safe. Offline mode reads cached data only; missing imagery, open ocean and failed downloads fall back to the bundled NASA globe or terrain colors. No EOX or OpenFreeMap map requests are made while the map layer is off. Separately enabled world layers retain their existing download behavior.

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
