Earth Platform build 99 adds optional Cities & Roads to new Earth worlds. Explore mapped streets and building footprints, with generated buildings and distant city views.

Requires Minecraft 1.21.1 on NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API 0.116 or newer and **Forge Config API Port 21.1.6 or newer**. The Fabric pack selects Loader 0.19.5 and includes both required dependencies. Optional mods may require newer loader versions.

### Create a city world

Cities & Roads is **off by default**. To turn it on, create a new world and choose **Earth → Customize → Cities & Roads**. On a dedicated server, set `cities = true` in `config/earthplatform-common.toml` before creating the world. The choice is pinned to the save. Existing worlds keep their settings.

OpenStreetMap provides building footprints, available heights, roads and bridge tags through OpenFreeMap. The generator fills missing heights and creates materials, windows, entrances, floors and roofs. Interiors are shells with floors. Mapped suspension bridges use inferred approaches and cables. Buildings, streets and bridges may be missing or differ from their real counterparts, and shorelines can disagree with the map.

Roads follow mapped lines and the game terrain. Lane markings and widths use regional assumptions where map details are missing, so they are approximations. The farthest views estimate skylines from ESA WorldCover built-up land cover. They do not show individual mapped buildings or guarantee that small settlements appear. A bundled height raster derived from 2019 USGS 3DEP lidar helps fill missing building heights in **downtown West Palm Beach only**. Its inferred shapes are approximate and may not reflect newer construction.

### Map data and backups

The first visit to an area needs internet access to download city tiles. Visited tiles are stored in the save and pinned to their map edition. Unvisited areas may use a newer edition. Keep the save's `dimensions/earthplatform/cubic/cities/openfreemap-v1/` directory and its `NOTICE.txt` in backups. To travel offline, visit the whole route online first and keep the terrain cache as well as the world.

[OpenFreeMap](https://openfreemap.org/) · [© OpenMapTiles](https://openmaptiles.org/) · © OpenStreetMap contributors (ODbL) · https://www.openstreetmap.org/copyright

See the [Cities & Roads guide](https://github.com/pirut/earth-platform/blob/combined-99/docs/CITIES.md), [road design](https://github.com/pirut/earth-platform/blob/combined-99/docs/ROAD-DESIGN.md), [data credits](https://github.com/pirut/earth-platform/blob/combined-99/CREDITS.md) and [third-party notices](https://github.com/pirut/earth-platform/blob/combined-99/THIRD_PARTY_NOTICES.md).
