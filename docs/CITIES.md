# Cities & Roads

![Midtown Manhattan in Minecraft with the same camera and seed, with Cities & Roads off and on](images/cities-manhattan-photon.jpg)

## Start a filming world

1. In Minecraft 1.21.1 choose **Create New World → Earth → Customize**. Switch **Cities & Roads** on. Pick Creative, allow commands and use seed `1234` for the shots below. On a dedicated server set `cities = true` in `config/earthplatform-common.toml` before creating the world. The choice stays with the save. Existing worlds keep their settings.
2. For a trip across continents, choose **BTE Dymaxion**. For identical before and after shots, make two Web Mercator worlds with the same home latitude, longitude and seed. Change only **Cities & Roads**. Web Mercator is true to scale at the home latitude.
3. Use stock Photon with Iris and Sodium, or play without shaders. Give the game at least 6 GB with shaders. Start at 12 chunks and low far detail. Fly the route once and let nearby buildings and the distant skyline finish loading before recording. Press **F1** to hide the HUD.

New city saves pin `earth.cityStyle=urban-v5`. Existing saves keep their original style (v1–v4). Worlds with Cities & Roads off remain unchanged. The waterfront style includes mapped piers and warm coastal appearances. Where conditions permit near developed shorelines, it also reshapes shallow beds. Existing worlds keep their terrain style. Suspension bridges are reconstructed where tower evidence exists; their approaches and cables use generic inferred geometry, so they may not match the real structure.

## Camera stops

| Area | Travel command | Shot |
| --- | --- | --- |
| Midtown Manhattan | `/earth goto 40.7484 -73.9857` | Start at street level, then climb past the tower setbacks. |
| Paris, Left Bank | `/earth goto 48.8540 2.3400` | Track along the roofline and look down into the courtyards. |
| Shibuya, Tokyo | `/earth goto 35.6595 139.7005` | Follow the diagonal streets through the high-rises. |
| Downtown Dubai | `/earth goto 25.1972 55.2744` | Back away about a kilometre to fit the tallest spire in frame. |
| West Palm Beach | `/earth goto 26.7135 -80.0520` | Fly low above the lane markings and planted lots. |
| Giza | `/earth goto 29.97815 31.1373` | Fly to Y 235 and look west toward the pyramids. |
| Sydney | `/earth goto -33.8680 151.2100` | Follow the grid north to the harbour. |

For these Photon views, create a new city world for each row using Web Mercator and seed `1234`. In Creative flight in the Earth dimension, run the command, set the listed FOV, and use noon and clear weather. The coordinates apply to the specified home latitude and longitude.

| View | Home latitude, longitude | Start command | FOV |
| --- | --- | --- | --- |
| Golden Gate Bridge from Battery | 37.808838, -122.47525 | `/tp @s -10771591.461 114 -3596715.579 157 -5` | 32 |
| West Palm Beach lake | 26.7154, -80.04625 | `/tp @s -7959494.971 231 -2758321.651 74 22` | 70 |
| West Palm Beach harbor | 26.712111, -80.048242 | `/tp @s -7959922.994 67 -2758035.201 33 -4` | 70 |

![West Palm Beach waterfront and Golden Gate Bridge before and after the shoreline and bridge changes, using the same cameras with Photon](images/cities-waterfront-photon.jpg)

For the Manhattan comparison, use Web Mercator with home **40.7458, -73.9891** in both worlds. From the Earth dimension run `/tp @s -6240024.253 335 -3769062.637 -136 7` in Creative flight. Set noon and clear weather. These block coordinates apply only to that projection and home latitude.

For a longer Midtown flyover, make a separate Web Mercator world with home **40.7391, -73.9898**. Start in Creative flight and run `/tp @s -6240711.900 439 -3768696.446 -151 23`. Fly straight ahead at a fixed altitude to pass the Empire State Building on your left. A 1.67 km take ends near X −6239900, Z −3770160. For a bridge shot, try `/earth goto 48.8579 2.3393`, climb to Y 156 and look northeast toward the Île de la Cité.

## What comes from the map

OpenStreetMap supplies building footprints, streets and bridge tags through OpenFreeMap. Where available, the tiles also give building heights, colors and uses. In `urban-v4` and `urban-v5`, the generator treats a height of 5 m at ground level as a placeholder. It uses a local lidar height where available or estimates the height from the building type, footprint and nearby buildings.

Cities & Roads is off by default. Turn it on in a new world and `urban-v5` uses Overture Maps Buildings automatically. Pre-V5 worlds and saved tile decisions stay unchanged.

OpenFreeMap supplies the outlines and takes priority for heights. At mapped detail, only tiles with buildings trigger requests for byte ranges of Overture Maps’ official `buildings.pmtiles` archive at zoom 14. Where the map gives a placeholder height and there’s no local survey, a compatible Overture height can replace the estimate. Matches can also supply floor counts and façade details. No street photos are used.

Ordinary matches require complete footprints strictly inside a tile. Web Mercator alone allows roof details across one tile edge for two shapes, a mapped raised landmark dome or a large named pyramid. Both maps must agree exactly on one whole outline, and the generator must verify that the piece in the neighboring tile is a clipped copy. The main dome can then use its mapped rise.

- **Small buildings.** A compact, detached house may get a pitched roof. A narrow footprint with a shared wall suggests a row house, while a wide frontage close to an urban street suggests a shop. The generator looks for a clear entrance facing the street. Mapped colors and regional palettes guide material choices.
- **Towers.** Tall sections with the same mapped color and base height can join along a long shared wall. In V5, a shared Overture parent ID can link sections of a tower like Willis Tower. Windows line up across the façade while each section keeps its own height. Rooftop antennas share the tower’s ground level for height measurements. Their mast shape takes priority over roof tags.
- **Roofs.** V5 fits domed, pyramidal, mansard, round, gabled and hipped roofs where the footprint and height allow. Landmarks use these same shapes, with no custom models.
- **Halls.** Mapped uses and outlines help distinguish civic buildings and places of worship. A broad rectangle in an industrial area can become a shed with a ridged roof. These halls have open interiors. Three round parts stacked above a worship hall at matching heights can form a drum, dome and lantern.
- **Pyramids.** Large named pyramid attractions need a complete, nearly square footprint. For smaller ones, V5 also requires an Overture pyramidal roof that spans the building’s full height. In both cases the generator checks the proportions and samples the ground around the edges. The result is a solid sandstone pyramid with four slopes meeting at the mapped height.
- **Ruins.** In V5, lots explicitly marked as ruins can have low walls with gaps where sections have fallen.

The generator places windows and floors where they fit. The map gives no room layouts. Coverage varies. Some landmarks, streets and buildings are missing from the source, and terrain and maps can disagree, especially along shorelines.

In urban-v4 and urban-v5, final mapped cities appear at far levels 1–3. Levels 4–8 and temporary previews across levels use discrete distant blocks and street gaps inferred from ESA WorldCover built-up land, without street downloads. These are not mapped individual buildings or streets. Coarse cells do not guarantee small settlements or individual buildings.

V5 paves dry pedestrian squares only where the map outlines them as polygons. Streets and bridge approaches use terrain-based profiles with bounded grades. Crossings on different mapped layers can remain stacked. A mapped tunnel is omitted at the surface. Mapped roads use signed one-way directions and ramps where available. Markings and widths follow regional assumptions informed by road-design guidance. OpenFreeMap samples do not provide actual lane counts or widths. The bundled Natural Earth 1:10m country map selects regional road styling, with approximate coasts and borders. See [road design](ROAD-DESIGN.md) for details. No DOT or OpenStreetMap data is bundled.

A compact edition 1 height raster is bundled for downtown West Palm Beach, Florida. It uses only USGS 3DEP lidar from FL_Peninsular_FDEM_PalmBeach_2019 and represents processed elevation differences between roof and local ground returns. Where the 2019 survey shows distinct roof levels within a mapped footprint, the generator may infer a shared podium and towers while preserving the mapped maximum height. These shapes are approximations and may not reflect later construction or the exact building. The lidar is public domain, courtesy of the U.S. Geological Survey. No USGS lidar is downloaded while playing. [Source lidar](https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/ept.json).

The first visit needs internet access. Back up the entire `dimensions/earthplatform/cubic/cities/` folder with the save, including its notices. It holds OpenFreeMap tiles in `openfreemap-v1/`. In urban-v5, `overture-buildings-v1/` keeps only eligible details and the decisions made for each tile. If city files are corrupt, restore both folders together from the same backup. The game won’t silently replace them.

Brief failures retry. If Overture stays down while OpenFreeMap is reachable, the game may log a warning and permanently save new tiles with OpenFreeMap alone. It tries Overture again for future tiles. Before flying offline, cover the route online and keep the terrain cache and save together. Incomplete tiles wait for a connection.

On the world setup globe and the **N** map, the optional **Satellite** button shows imagery and, when zoomed in, mapped streets and footprints. It never requests Overture data. It is separate from Cities & Roads and resets when the map opens. See [the globe guide](PLAYING.md) and [Satellite privacy details](PRIVACY.md).

## Benchmark a saved city world

First visit the area online and make a separate copy of the game's `earthplatform/cache` directory. Run the benchmark from the repository's `minecraft/` directory. Use absolute paths to the cache copy and the save's `dimensions/earthplatform/cubic/generator.properties`.

```sh
EARTH_BENCH="/absolute/path/to/cache-copy" \
EARTH_BENCH_WORLD="/absolute/path/to/generator.properties" \
EARTH_BENCH_COMPACT=1 EARTH_BENCH_RUNS=1 \
./gradlew test --tests '*CubicBench' --rerun -i
```

The benchmark runs offline at the pinned home and copies the sibling `cities/` directory into a temporary world when cities are enabled. It rejects symbolic links and non-regular files in that directory. Keep the saved tiles and terrain cache populated for the area being measured; missing data can affect the result. The original world is not modified.

## Video credit

Keep this credit legible on screen and include the links in the description.

[OpenFreeMap](https://openfreemap.org/) · [© OpenMapTiles](https://openmaptiles.org/) · © OpenStreetMap contributors (ODbL) · https://www.openstreetmap.org/copyright

For urban-v5 footage, add [© Overture Maps Foundation (ODbL)](https://docs.overturemaps.org/attribution/#buildings) and link the [Buildings source credits](../CREDITS.md#cities--roads--overture-maps-buildings).

See [Earth Platform credits](../CREDITS.md) for terrain sources and [third-party notices](../THIRD_PARTY_NOTICES.md) before redistributing map data.
