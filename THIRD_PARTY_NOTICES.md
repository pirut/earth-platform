# Third-party notices

Earth Platform is licensed LGPL-3.0-only (see LICENSE and COPYING). This file lists the third-party data, documents and build files in the repository and the mod jar, and the services the mod reads at runtime. Player-facing credits are in [CREDITS.md](CREDITS.md); the license audit is in [docs/release/LICENSING-AUDIT.md](docs/release/LICENSING-AUDIT.md). The NeoForge mod jar contains no third-party code: only `io/earthplatform` classes, our own resources and the data listed below. The Fabric jar adds the bundled libraries under [Fabric jar](#fabric-jar).

## Build files

- The Gradle build in `minecraft/` started from the NeoForged MDK template, © 2023 NeoForged project, MIT License; the license text is in `minecraft/TEMPLATE_LICENSE.txt`.
- `minecraft/gradlew` and `minecraft/gradlew.bat` are the Gradle wrapper scripts, © the original authors (Gradle), Apache License 2.0, as stated in their headers.
- Neither is part of the mod jar, apart from the layout of `neoforge.mods.toml`, which follows the template.
- `fabric/gradlew` and `fabric/gradlew.bat` are the same Gradle wrapper scripts, Apache License 2.0. The Fabric build uses Fabric Loom (MIT) and Mojang's official mappings with Parchment parameter names (CC0); none of it is in the jar.

## Fabric jar

The Fabric jar nests no other mods or libraries. It requires [Forge Config API Port](https://github.com/Fuzss/forgeconfigapiport) (21.1.6 or newer) by Fuzs, Mozilla Public License 2.0, installed as a separate mod; Modrinth and CurseForge list it as a required dependency, so launchers install it with Earth Platform. It gives Fabric NeoForge's config classes, so Earth Platform's settings files and screen are the same on both loaders. Earth Platform only builds against it.

## Distant Horizons

Earth Platform no longer contains a Distant Horizons backend, compiles against no Distant Horizons code and needs no Distant Horizons file to build or test. If a player has Distant Horizons installed, a small client hook reaches its public API by reflection to pause it in Earth worlds. DH is copyright James Seibel and contributors, LGPL-3.0-only. No Voxy source or binary is included or executed.

## Earth data

Cities & Roads (optional) — OpenFreeMap https://openfreemap.org/ · © OpenMapTiles https://openmaptiles.org/ · © OpenStreetMap contributors (ODbL) https://www.openstreetmap.org/copyright. The optional layer downloads tiles from https://tiles.openfreemap.org/ at runtime. The [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/) applies to OpenStreetMap data. No city tiles ship with the code or mod jars. The save retains source tiles separately from the generated blocks. Keep attribution with shared imagery and check the ODbL requirements before redistributing saved map databases.

A compact edition 1 height raster is bundled for downtown West Palm Beach, Florida. It uses only USGS 3DEP lidar from FL_Peninsular_FDEM_PalmBeach_2019 and represents processed elevation differences between roof and local ground returns. The survey fills gaps in building heights and helps distinguish towers from their shared podium. The lidar is public domain, courtesy of the U.S. Geological Survey. No USGS lidar is downloaded while playing. Source lidar: https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/ept.json. No OpenStreetMap data is bundled.

ESA WorldCover: © ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium. Zanaga, D. et al. (2022), ESA WorldCover 10m 2021 v200: https://doi.org/10.5281/zenodo.7254221. CC BY 4.0: https://creativecommons.org/licenses/by/4.0/.

AWS Terrain Tiles (streamed at runtime by `geography/.../globe/TerrariumTileSource`, never bundled): https://registry.opendata.aws/terrain-tiles/ . Required attribution, from https://github.com/tilezen/joerd/blob/master/docs/attribution.md : ArcticDEM terrain data DEM(s) were created from DigitalGlobe, Inc., imagery and funded under National Science Foundation awards 1043681, 1559691, and 1542736; Australia terrain data © Commonwealth of Australia (Geoscience Australia) 2017; Austria terrain data © offene Daten Österreichs – Digitales Geländemodell (DGM) Österreich; Canada terrain data contains information licensed under the Open Government Licence – Canada; Europe terrain data produced using Copernicus data and information funded by the European Union - EU-DEM layers; Global ETOPO1 terrain data U.S. National Oceanic and Atmospheric Administration; Mexico terrain data source: INEGI, Continental relief, 2016; New Zealand terrain data Copyright 2011 Crown copyright (c) Land Information New Zealand and the New Zealand Government (All rights reserved); Norway terrain data © Kartverket; United Kingdom terrain data © Environment Agency copyright and/or database right 2015. All rights reserved; United States 3DEP (formerly NED) and global GMTED2010 and SRTM terrain data courtesy of the U.S. Geological Survey. The same text is exposed as `TerrariumTileSource.ATTRIBUTION` for in-game display.

NASA Blue Marble Next Generation (bundled as `minecraft/src/main/resources/assets/earthplatform/textures/globe/blue_marble.jpg`, the July 2004 topography and bathymetry image downscaled to 4096x2048 for the spawn picker globe): NASA Earth Observatory, Reto Stöckli, Blue Marble Next Generation, https://visibleearth.nasa.gov/collection/1484/blue-marble . NASA imagery is not subject to copyright in the United States; credited as NASA asks. The globe also draws AWS Terrain Tiles and ESA WorldCover at runtime, with the attributions above.

GeoNames towns of 1,000 people or more (bundled as `minecraft/src/main/resources/earthplatform/towns.bin`, converted by `minecraft/scripts/towns.py` from `cities1000`, `admin1CodesASCII` and `countryInfo`, for finding places by name): GeoNames, https://www.geonames.org/. Creative Commons Attribution 4.0, https://creativecommons.org/licenses/by/4.0/. Changes: only names, regions and positions are kept, positions rounded to 1/1000 degree. GeoNames natural features (bundled as `minecraft/src/main/resources/earthplatform/features.bin`, converted by `minecraft/scripts/features.py` from `allCountries` and `alternateNamesV2`, for finding lakes, peaks, waterfalls and the like by name): same source, license and changes.

Fields of The World field boundaries (test data only, not in the jars: `minecraft/src/test/resources/fields/normandy-13-4100-2809.mvt.gz`, one zoom 13 vector tile of the 2024 global predictions, unchanged): Fields of The World, Global Data 2nd Edition, Taylor Geospatial and contributors, https://source.coop/ftw/global-data-2e, Creative Commons Attribution 4.0, https://creativecommons.org/licenses/by/4.0/; derived from modified Copernicus Sentinel data. The field reader (`FieldShapes`) is not connected to the game yet.

Natural Earth Admin 0 countries, 1:10m (bundled as `minecraft/src/main/resources/earthplatform/countries.bin`, converted by `minecraft/scripts/countries.py`, for country names, country borders on servers and regional traffic rules for mapped roads; coasts and borders are approximate): Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com. Public domain.

Regional relief and surface appearance are explicitly procedural heuristics layered on pinned measurements. They are not additional measured elevation, climate, biome or geology data.

Ecoregions: RESOLVE Ecoregions 2017, Dinerstein et al. 2017, An Ecoregion-Based Approach to Protecting Half the Terrestrial Realm, BioScience 67(6):534-545, CC BY 4.0; derived 0.05 degree raster. Bundled as `minecraft/src/main/resources/earthplatform/ecoregions.png` (derived raster) and `ecoregions.tsv` (ecoregion names). https://doi.org/10.1093/biosci/bix014 . Changes: polygons rasterized to 0.05 degree cells.

Forest types: Copernicus Global Land Service, Land Cover 100 m: collection 3, epoch 2019, Globe (Buchhorn et al. 2020), forest type layer, CC BY 4.0, https://doi.org/10.5281/zenodo.3939050 . Bundled as `minecraft/src/main/resources/earthplatform/forests.png` (derived raster). Changes: 100 m forest type classes counted into 1/24 degree cells holding the needleleaf share and the broadleaf's evergreen share; cells with under 4% forest take a neighbor's value.

Estonian Topographic Database (ETAK) watercourses, 2026-11-14, Republic of Estonia Land and Spatial Development Board. Bundled derived river centre lines. [Open data licence](https://geoportaal.maaruum.ee/opendata-licence).

"IS 50V Vatnafar" by Náttúrufræðistofnun (Natural Science Institute of Iceland), release 29 January 2025, is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). [Dataset record](https://gatt.natt.is/geonetwork/srv/api/records/83E61CBF-8498-4259-A40C-3B628EA34FB7). Bundled as `geography/src/main/resources/io/earthplatform/geography/globe/iceland-rivers-v1.bin.gz`, made by `geography/tools/iceland-rivers.py`. Changes: only rivers, streams, waterfalls and rapids are kept (no ditches, canals, lakes or springs); river areas are turned into centre lines with a measured width; coordinates are reprojected and rounded, lines are simplified, joined and ordered downstream. The direction was worked out with "IS 50V Strandlína" (release 23 November 2026, same institute, CC BY 4.0, [record](https://gatt.natt.is/geonetwork/srv/api/records/FE3E66F8-7749-409A-8795-02207CE27613)) and Copernicus DEM GLO-30 heights; neither is in the file. That data file stays under CC BY 4.0; it is not under this project's LGPL-3.0 licence.

Switzerland and Liechtenstein. [swissALTI3D](https://www.swisstopo.admin.ch/en/height-model-swissalti3d) © swisstopo. Reprojected, resampled and blended by Earth Platform under [swisstopo’s open geodata terms](https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices).

[swissALTIRegio](https://www.swisstopo.admin.ch/en/height-model-swissaltiregio), 2026 edition, supplies the wider views inside the same mask. Earth Platform resamples and blends these data. Source references for the regional product follow.

- Bundesamt für Landestopografie swisstopo.
- Tarquini S., I. Isola, M. Favalli, A. Battistini and G. Dotta (2023). [TINITALY, a digital elevation model of Italy with a 10 meters cell size, version 1.1](https://doi.org/10.13127/tinitaly/1.1). Istituto Nazionale di Geofisica e Vulcanologia (INGV).
- Austria, DGM Österreich from [geoland.at](https://www.geoland.at/).
- DGM1 for Bavaria from [Bayerische Vermessungsverwaltung](https://www.geodaten.bayern.de/).
- DGM1 for Baden-Württemberg from [LGL](https://www.lgl-bw.de/), dl-de/by-2-0.
- [RGEAlti](https://geoservices.ign.fr/rgealti#telechargement5m), Institut National de l’information géographique et forestière, original data updated July 2023.

Australia: [DEM of Australia derived from LiDAR 5 Metre Grid](https://pid.geoscience.gov.au/dataset/ga/89644), © Commonwealth of Australia (Geoscience Australia) 2015, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Streamed by `geography/.../globe/GaLidarElevation` from https://services.ga.gov.au/gis/services/DEM_LiDAR_5m_2025/MapServer/WCSServer for visited places inside `ga-lidar5-v1.txt`, cached on disk; off with `-Dearthplatform.earth.ga=false`. Changes: resampled by Earth Platform to its own grid, narrow gaps filled, and eased into the surrounding terrain where a survey ends.

Iceland: ÍslandsDEM v1.0, Natural Science Institute of Iceland (Náttúrufræðistofnun), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), resampled by Earth Platform. Streamed by `geography/.../globe/IslandsDemElevation` from https://gis.lmi.is/gisdata/public/IslandsDEM/v1.0/ and https://ftp.lmi.is/gisdata/raster/ for visited places, cached on disk; off with `-Dearthplatform.earth.islands=false`. Changes: resampled to Earth Platform's own grid, and eased into the surrounding terrain where the model ends on land. Its Zstandard blocks are read by `geography/.../globe/Zstd`, written for Earth Platform from RFC 8878; no library is shipped for it.

Helgoland: ATKIS DGM5, ©GeoBasis-DE/LVermGeo SH/[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) (Quelle verändert). Resampled by Earth Platform from the [Schleswig-Holstein OpenGBD portal](https://geodaten.schleswig-holstein.de/gaialight-sh/_apps/dladownload/dl-dgm5.html).

Mapterhorn (not read by any world yet): the list of areas in `geography/src/main/resources/io/earthplatform/geography/globe/mapterhorn-v1.txt` was worked out by `geography/tools/mapterhorn-areas.py` from the coverage [Mapterhorn](https://mapterhorn.com/attribution) publishes; it holds no heights. The height layer's credits, one for each survey, are in `MapterhornElevation.ATTRIBUTION`. Two of Mapterhorn's tiles serve as test files under `minecraft/src/test/resources` and are not in the mod: `14-8837-5486.webp`, GeoSN, [Digitales Geländemodell DGM1](https://www.geodaten.sachsen.de/downloadbereich-digitale-hoehenmodelle-4851.html), [dl-de/by-2-0](https://www.govdata.de/dl-de/by-2-0), and `14-9549-4461.webp`, National Land Survey of Finland, [Elevation model 2 m](https://www.maanmittauslaitos.fi/en/maps-and-spatial-data/datasets-and-interfaces/product-descriptions/elevation-model-2-m), 2025, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); both resampled and encoded by Mapterhorn, with Copernicus DEM GLO-30 where a survey has no data. The other `.webp` files beside them are made up.

## Separately installed shader inputs

Shaders are optional. Players install Iris (1.8.14 or a later 1.8 release, LGPL-3.0), Sodium (0.8.12 or a later 0.8 release, PolyForm Shield 1.0.0) and a shader pack such as Photon (Photon Shaders License Agreement) themselves. None of their files, shaders or licenses ship in Earth Platform; the mod only compiles against Iris and Sodium and mixes into them at runtime. When the player's driver needs it, the mod adapts the player's own Photon copy on their machine (see the licensing audit); the jar contains no Photon text.

## License documents

`docs/licenses/License-COPDEM-30.pdf`: the Copernicus WorldDEM-30 license, from the European Space Agency and the Copernicus programme, kept as the record of the terms the streamed Copernicus DEM is used under. Copyright stays with its owner.

## EGM96 geoid grid (bundled)

`geography/src/main/resources/io/earthplatform/geography/globe/egm96-south.bin`: EGM96 geoid heights every half degree south of 50° S, sampled from the U.S. National Geospatial-Intelligence Agency's EGM96 15' grid (public domain) as PROJ distributes it (`us_nga_egm96_15.tif`).

## Earth data streamed at runtime (never bundled)

CHELSA V2.1 climatologies 1981-2010 (streamed by `geography/.../globe/ClimateSource` from https://os.zhdk.cloud.switch.ch/chelsav2/GLOBAL/): Karger, D.N. et al. (2017) Climatologies at high resolution for the earth's land surface areas. Scientific Data 4:170122; Karger, D.N. et al. (2021) EnviDat, https://doi.org/10.16904/envidat.228. CC0 1.0.

ESA WorldCover 10 m 2021 v200 (streamed by `WorldCoverSource` from its public cloud-optimized GeoTIFFs): attribution as above, CC BY 4.0; classes are mapped to Minecraft biomes and blocks; built-up classes are replaced by surrounding land cover for terrain and used to infer distant city district silhouettes in horizon-v3.

High Resolution Canopy Height Maps v2 (streamed by `geography/.../globe/CanopySource` from https://dataforgood-fb-data.s3.amazonaws.com/forests/v2/global/ by range reads, cached on disk, for tree heights and giant groves in new worlds; off with `-Dearthplatform.earth.canopy=false`): Meta and World Resources Institute (WRI), High Resolution Canopy Height Maps v2, on the Registry of Open Data on AWS; method: Tolan, J. et al. (2024), Very high resolution canopy height maps from RGB imagery using self-supervised vision transformer and convolutional decoder trained on aerial lidar, Remote Sensing of Environment 300, 113888. CC BY 4.0: https://creativecommons.org/licenses/by/4.0/.

Rock map (bundled as `minecraft/src/main/resources/earthplatform/rock.png`, made by `minecraft/scripts/earthmaps.py`: the majority rock class of each HydroATLAS level 12 sub-basin on a 0.05 degree grid, gaps filled from GLiM's half-degree grid): Global Lithological Map (GLiM), Hartmann, J. and Moosdorf, N. (2012), The new global lithological map database GLiM, Geochemistry, Geophysics, Geosystems 13, Q12004, doi:10.1029/2012GC004370 (gridded version doi:10.1594/PANGAEA.788537, CC BY 3.0), as carried per sub-basin by HydroATLAS v1.0, Linke, S. et al. (2019), Scientific Data 6:283, doi:10.1038/s41597-019-0300-6 (CC BY 4.0).

Red ground map (bundled as `minecraft/src/main/resources/earthplatform/redground.png`, the land's red-to-green ratio on a 0.1 degree grid): NASA Earth Observatory, Blue Marble: Next Generation, served by NASA GIBS (public domain). NASA imagery is not subject to copyright in the United States; NASA does not endorse Earth Platform.

Soil carbon map (bundled as `minecraft/src/main/resources/earthplatform/soilcarbon.png`, organic carbon in the top 5 cm on a 0.2 degree grid): ISRIC SoilGrids 2.0, Poggio, L. et al. (2021), SoilGrids 2.0: producing soil information for the globe with quantified spatial uncertainty, SOIL 7, 217-240, doi:10.5194/soil-7-217-2021 (CC BY 4.0).

Copernicus DEM GLO-30 (streamed by `geography/.../globe/CopernicusSource` from https://copernicus-dem-30m.s3.amazonaws.com/ by range reads, cached on disk, to fill fjords and datum-offset ground; off with `-Dearthplatform.earth.copernicus=false`): Elevation fill: produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30. Not endorsed by the European Union, ESA or the Copernicus programme.

USGS 3DEP 1/3 arc-second DEM (streamed by `geography/.../globe/UsgsElevation` from https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/13/TIFF/ for visited places in the 1,450 cells listed in `3dep-13-v1.txt`, cached on disk; off with `-Dearthplatform.earth.3dep=false`): United States: USGS 3D Elevation Program 1/3 arc-second DEM (public domain), courtesy of the U.S. Geological Survey.

HRDEM 2 m mosaic, digital terrain model (streamed by `geography/.../globe/HrdemElevation` from https://canelevation-dem.s3.ca-central-1.amazonaws.com/hrdem-mosaic-2m/ for visited places in the 56 squares listed in `hrdem-2m-v1.txt`, cached on disk; off with `-Dearthplatform.earth.hrdem=false`): Canada: High Resolution Digital Elevation Model (HRDEM), Natural Resources Canada; contains information licensed under the Open Government Licence - Canada.

IGN RGE ALTI (streamed by `geography/.../globe/IgnElevation` from IGN's Geoplateforme map service, https://data.geopf.fr/wms-r/wms, layer ELEVATION.ELEVATIONGRIDCOVERAGE.HIGHRES, for visited places inside `ign-rgealti-v1.txt`, cached on disk; off with `-Dearthplatform.earth.ign=false`): France: IGN, RGE ALTI, Licence Ouverte / Open Licence 2.0 (Etalab).

GSI elevation tiles (streamed by `geography/.../globe/GsiElevation` from https://cyberjapandata.gsi.go.jp/xyz/ (dem_png, dem5a_png) for visited places inside `gsi-dem-v1.txt`, cached on disk; off with `-Dearthplatform.earth.gsi=false`): Source: Geospatial Information Authority of Japan website, elevation tiles, processed by Earth Platform (出典：国土地理院ウェブサイト、地理院タイルを加工して作成); Public Data License 1.0.

REMA v2.0 mosaics (streamed by `geography/.../globe/RemaSource` from https://pgc-opendata-dems.s3.us-west-2.amazonaws.com/rema/mosaics/v2.0/ only for Antarctic tiles a player visits, cached on disk; off with `-Dearthplatform.earth.rema=false`): Antarctica: Reference Elevation Model of Antarctica (REMA) v2.0, Polar Geospatial Center, University of Minnesota (CC BY 4.0); Howat, I., et al. (2022), The Reference Elevation Model of Antarctica - Mosaics, Version 2, Harvard Dataverse, https://doi.org/10.7910/DVN/EBW8UC. DEMs provided by the Byrd Polar and Climate Research Center and the Polar Geospatial Center under NSF-OPP awards 1043681, 1542736, 1543501, 1559691, 1810976, and 2129685.

JRC Global Surface Water v1.4 occurrence (streamed by `geography/.../globe/SurfaceWaterSource` from https://storage.googleapis.com/global-surface-water/; used to carve river channels): JRC Global Surface Water v1.4 (Source: EC JRC/Google; Pekel et al. 2016, Nature 540, 418-422), Copernicus Programme; Pekel, J.-F. et al. (2016), doi:10.1038/nature20584. Free of charge, without restriction of use. The European Union and the organisations in charge of the Copernicus programme do not incur any liability for any use of these data.

Sentinel-2 cloudless 2016 (streamed by `ImagerySource` from https://tiles.maps.eox.at only when a player turns imagery on; off by default; used only to choose ground blocks): EOxCloudless - https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016). See the licensing audit.

## Photon adjusted for macOS

A Photon v1.3b copy adjusted for Apple OpenGL was made for testing. It was used for testing only and will not be distributed: the mod is required to work with stock Photon. It is a derivative of Photon (© 2021-2025 Benjamin Stott "SixthSurge", Photon Shaders License Agreement), keeps that license file, and is not part of any Earth Platform distribution. Its license forbids redistribution on platforms that pay creators (such as Modrinth and CurseForge) without the author's written permission.

## BuildTheEarth Modified Airocean specification (compatibility)

`geography/src/main/java/io/earthplatform/geography/globe/BteDymaxionProjection.java` is an original LGPL-3.0-only implementation compatible with the BuildTheEarth upright conformal Modified Airocean coordinate system (`bte-dymaxion-v1`). It follows L. P. Lee's 1976 conformal icosahedral mathematics (computing its conformal interpolation table analytically at runtime) and the public BuildTheEarth / Terra++ / `terraminusminus` (MIT) Modified Airocean vertex, cut, and scale specification (`7318261.522857145`). No third-party source code, jars, or binary lookup tables are bundled.

USGS 3DEP 1 m bare-earth DEM, WA_PierceCounty_2020_A20 (public domain), courtesy of the U.S. Geological Survey. Experimental offline pilot only; no runtime use. Changes: native UTM crop and computed comparison hillshade. The USGS does not endorse Earth Platform.
Source metadata and processing notes: `docs/research/USGS-1M-PILOT.md`. No 1 m data is bundled in the mod.
