Earth Platform build 96 fixes spurious water and forest generation inside bare volcanic calderas such as Hawaii's Kīlauea (Halemaʻumaʻu crater) and prevents stripped narrow rivers on bare rock slopes from falling back to climate-default forest worldwide.

Requires Minecraft 1.21.1 with NeoForge 21.1.256 or newer, or Fabric Loader 0.16.14 or newer with Fabric API. Optional mods may require newer loader versions.

### Volcanic caldera & bare-slope hydrology fixes

- **Eliminated false water inside bare volcanic calderas and fresh lava fields (e.g. Kīlauea):** JRC Global Surface Water (Landsat optical/SWIR) intermittently misclassifies dark unweathered volcanic basalt and deep crater-wall shadows as surface water even where 10 m ESA WorldCover maps bare rock (`BARE`) and elevation drainage sees no valley stream. In `hydrologyV2`, `EarthGenerator.coverAt()` now ignores unbacked (`!rivers.drained()`) `RiverMap` promotions over bare volcanic rock while keeping genuine WorldCover crater lakes (`WATER`) and drainage-backed volcanic valley streams intact.
- **Prevented stripped narrow rivers from planting trees on bare rock:** Added `EarthGenerator.landCover()` / `worldCoverAt()` so `groundCover()` reads the underlying dry WorldCover class whenever a `RiverMap`-promoted `RIVER` column is stripped back to dry land (e.g. by hillside or cliff-shadow filters), instead of passing `WorldCoverSource.WATER` into `covered()` and falling back to `typical(climateZone)` forest (`grass_block` + dense trees) on bare volcanic or alpine slopes.

### Saved worlds

- Both rules apply under `earth.hydrology=v2`; legacy pre-v2 worlds are unchanged.
