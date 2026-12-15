# Cities & Roads

![Midtown Manhattan in Minecraft with the same camera and seed, with Cities & Roads off and on](images/cities-manhattan-photon.jpg)

## Start a filming world

1. In Minecraft 1.21.1 choose **Create New World → Earth → Customize**. Switch **Cities & Roads** on. Pick Creative, allow commands and use seed `1234` for the shots below. On a dedicated server set `cities = true` in `config/earthplatform-common.toml` before creating the world. The choice stays with the save. Existing worlds keep their settings.
2. For a trip across continents, choose **BTE Dymaxion**. For identical before and after shots, make two Web Mercator worlds with the same home latitude, longitude and seed. Change only **Cities & Roads**. Web Mercator is true to scale at the home latitude.
3. Use stock Photon with Iris and Sodium, or play without shaders. Give the game at least 6 GB with shaders. Start at 12 chunks and low far detail. Fly the route once and let nearby buildings and the distant skyline finish loading before recording. Press **F1** to hide the HUD.

## Camera stops

| Area | Travel command | Shot |
| --- | --- | --- |
| Midtown Manhattan | `/earth goto 40.7484 -73.9857` | Start at street level, then climb past the tower setbacks. |
| Paris, Left Bank | `/earth goto 48.8540 2.3400` | Track along the roofline and look down into the courtyards. |
| Shibuya, Tokyo | `/earth goto 35.6595 139.7005` | Follow the diagonal streets through the high-rises. |
| Downtown Dubai | `/earth goto 25.1972 55.2744` | Back away about a kilometre to fit the tallest spire in frame. |
| West Palm Beach | `/earth goto 26.7135 -80.0520` | Fly low above the lane markings and planted lots. |
| Sydney | `/earth goto -33.8680 151.2100` | Follow the grid north to the harbour. |

For the Manhattan comparison, use Web Mercator with home **40.7458, -73.9891** in both worlds. From the Earth dimension run `/tp @s -6240024.253 335 -3769062.637 -136 7` in Creative flight. Set noon and clear weather. These block coordinates apply only to that projection and home latitude.

For a longer Midtown flyover, make a separate Web Mercator world with home **40.7391, -73.9898**. Start in Creative flight and run `/tp @s -6240711.900 439 -3768696.446 -151 23`. Fly straight ahead at a fixed altitude to pass the Empire State Building on your left. A 1.67 km take ends near X −6239900, Z −3770160. For a bridge shot, try `/earth goto 48.8579 2.3393`, climb to Y 156 and look northeast toward the Île de la Cité.

## What comes from the map

OpenStreetMap supplies footprints, available heights, streets and bridge tags through OpenFreeMap. The generator fills gaps in heights, chooses materials and builds the windows, entrances, floors and roofs. The streets follow the game terrain. A mapped tunnel is omitted at the surface. Building interiors are shells with floors. Some streets and buildings are missing from the source, and terrain and maps can disagree, especially along shorelines. The finest detail appears close to the camera. Distant towers use simpler materials and eventually give way to terrain.

The first visit needs internet access. Each visited area keeps its own copy of the city tiles in `dimensions/earthplatform/cubic/cities/openfreemap-v1/` inside the save. Keep these files and the accompanying `NOTICE.txt` when backing it up. They are separate from the normal terrain cache. Unvisited areas may use a newer map edition. If downloads fail, let the game retry. To fly offline, first cover the whole route online and keep the terrain cache as well as the world. If a saved city file is damaged and its original edition is still available, the game can fetch that edition again. Otherwise restore the file from a backup.

## Video credit

Keep this credit legible on screen and include the links in the description.

[OpenFreeMap](https://openfreemap.org/) · [© OpenMapTiles](https://openmaptiles.org/) · © OpenStreetMap contributors (ODbL) · https://www.openstreetmap.org/copyright

See [Earth Platform credits](../CREDITS.md) for terrain sources and [third-party notices](../THIRD_PARTY_NOTICES.md) before redistributing map data.
