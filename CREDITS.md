# Credits

**Earth Platform would not be possible without the people and organizations below.** Every mountain, coastline, forest and river in the game comes from data that scientists, space agencies and mapping agencies spent years collecting and then chose to share openly. We are deeply grateful to each of them. If you enjoy exploring the Earth in Minecraft, they deserve the thanks.

Earth Platform builds its world from this open data. Apart from the few small files marked bundled below, none of it ships in the mod: the mod downloads each area while you play and keeps it in `earthplatform/cache` in your game folder. Cities & Roads keeps its tiles with the save so rebuilding an untouched block uses the same source data. Earth Platform changes these data to make a Minecraft world (resampling, block and biome choices, procedural detail), so the result is not the original data, not a survey, and not for navigation.

The same credits appear in game under Mods → Earth Platform, on the Credits page of Earth Platform's settings (Mods → Earth Platform → Config → Credits, which also thanks everyone who reported an issue or had a pull request merged), and as a short line when you arrive on the Earth. The Credits page is made from this file and the GitHub issue tracker by `scripts/update_credits.py`, which every release runs before it builds.

## Cities & Roads • OpenStreetMap

**Thank you** to © OpenStreetMap contributors for mapping streets and buildings, to © OpenMapTiles for the vector tiles and to OpenFreeMap for hosting them.

[OpenFreeMap](https://openfreemap.org/) · [© OpenMapTiles](https://openmaptiles.org/) · [© OpenStreetMap contributors](https://www.openstreetmap.org/copyright). OpenStreetMap data is available under the [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). New worlds with Cities & Roads off use the lines of roads, railways and bridges to take them out of the ground, and the waters, land use and buildings to tell a causeway of fill from natural land. With it on, Earth Platform projects footprints and street centrelines onto the terrain, estimates missing dimensions and supplies Minecraft materials and details.

## West Palm Beach building heights (bundled)

**Thank you** to the U.S. Geological Survey for the public-domain 2019 USGS 3DEP lidar used to estimate building heights and distinguish towers from their podiums.

A compact edition 1 height raster is bundled for downtown West Palm Beach, Florida. It uses only USGS 3DEP lidar from FL_Peninsular_FDEM_PalmBeach_2019 and represents processed elevation differences between roof and local ground returns. The survey fills gaps in building heights and helps distinguish towers from their shared podium. The lidar is public domain, courtesy of the U.S. Geological Survey. No USGS lidar is downloaded while playing.

[Source lidar](https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/ept.json). No OpenStreetMap data is bundled.

## Elevation: AWS Terrain Tiles

**What it gives Earth Platform:** The shape of the whole planet: every mountain, valley and sea floor starts here.

**Thank you** to Mapzen and the Tilezen community for assembling these tiles from dozens of national surveys, to Amazon Web Services for hosting them openly, and to every agency listed below.

**Attribution and license:**

Mapzen/Tilezen terrain tiles on the [Registry of Open Data on AWS](https://registry.opendata.aws/terrain-tiles/). Attribution as required by [Tilezen](https://github.com/tilezen/joerd/blob/master/docs/attribution.md):

- ArcticDEM terrain data DEM(s) were created from DigitalGlobe, Inc., imagery and funded under National Science Foundation awards 1043681, 1559691, and 1542736.
- Australia terrain data © Commonwealth of Australia (Geoscience Australia) 2017.
- Austria terrain data © offene Daten Österreichs – Digitales Geländemodell (DGM) Österreich.
- Canada terrain data contains information licensed under the Open Government Licence – Canada.
- Europe terrain data produced using Copernicus data and information funded by the European Union - EU-DEM layers.
- Global ETOPO1 terrain data U.S. National Oceanic and Atmospheric Administration.
- Mexico terrain data source: INEGI, Continental relief, 2016.
- New Zealand terrain data Copyright 2011 Crown copyright (c) Land Information New Zealand and the New Zealand Government (All rights reserved).
- Norway terrain data © Kartverket.
- United Kingdom terrain data © Environment Agency copyright and/or database right 2015. All rights reserved.
- United States 3DEP (formerly NED) and global GMTED2010 and SRTM terrain data courtesy of the U.S. Geological Survey.

## Fjords and the far north: Copernicus DEM GLO-30 (downloaded while you play)

**What it gives Earth Platform:** Steep fjords such as Milford Sound, and the ground in the far north that other surveys don't reach.

**Thank you** to the European Union, ESA, DLR and Airbus for the Copernicus programme and for making this global model free to use.

**Attribution and license:**

Elevation fill: produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.
License: the [Copernicus WorldDEM-30 license](docs/licenses/License-COPDEM-30.pdf), free of charge for any purpose. Changes: each 1° square is compared once with the elevation tiles, and where those stand well above GLO-30 over an area (fjords such as Milford Sound and Ísafjörður, and ground north of SRTM's reach), the tiles are moved toward GLO-30. Tiles come from the Copernicus DEM bucket on the Registry of Open Data on AWS and are cached on disk. Turn it off with `-Dearthplatform.earth.copernicus=false`. This project is not endorsed by the European Union, ESA or the Copernicus programme.

## United States: USGS 3DEP (downloaded while you play)

**What it gives Earth Platform:** Detailed heights, about 10 m apart, across the United States: Yosemite's walls and the Grand Canyon's cliffs.

**Thank you** to the U.S. Geological Survey and its partners for surveying the country in such detail and putting it in the public domain.

**Attribution and license:**

United States: USGS 3D Elevation Program 1/3 arc-second DEM (public domain), courtesy of the U.S. Geological Survey. U.S. Geological Survey, 3D Elevation Program 1/3 arc-second Digital Elevation Model, https://www.usgs.gov/3d-elevation-program.
Changes: tiles are fetched from the USGS National Map staged products (prd-tnm on AWS) only for visited places inside 1,450 pinned 1° cells, cached on disk and blended into the elevation above. Turn it off with `-Dearthplatform.earth.3dep=false`. The USGS does not endorse Earth Platform.

## United States: USGS 3DEP 1 m (experimental offline pilot)

**Thank you** to the U.S. Geological Survey and its partners for the public-domain 1 m bare-earth DEM used in this experimental offline pilot.

USGS 3DEP 1 m bare-earth DEM, WA_PierceCounty_2020_A20 (public domain), courtesy of the U.S. Geological Survey. Experimental offline pilot only; no runtime use. Changes: native UTM crop and computed comparison hillshade. The USGS does not endorse Earth Platform.

Project: [USGS 1 Meter 10 x56y522 WA_PierceCounty_2020_A20](https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1m/Projects/WA_PierceCounty_2020_A20/metadata/USGS_1M_10_x56y522_WA_PierceCounty_2020_A20.xml). Source metadata identifies bare ground, NAD83 UTM zone 10N, NAVD88 metres and public-domain status. This pilot preserves a 1 m grid; it has no game-data binding.

## Antarctica: REMA (downloaded while you play)

**What it gives Earth Platform:** Antarctica's ice sheet and mountains, at real height.

**Thank you** to the Polar Geospatial Center, the Byrd Polar and Climate Research Center and the U.S. National Science Foundation for mapping a whole continent and sharing it.

**Attribution and license:**

Antarctica: Reference Elevation Model of Antarctica (REMA) v2.0, Polar Geospatial Center, University of Minnesota (CC BY 4.0); Howat, I., et al. (2022), The Reference Elevation Model of Antarctica - Mosaics, Version 2, Harvard Dataverse, https://doi.org/10.7910/DVN/EBW8UC. DEMs provided by the Byrd Polar and Climate Research Center and the Polar Geospatial Center under NSF-OPP awards 1043681, 1542736, 1543501, 1559691, 1810976, and 2129685.
Howat, I. M., Porter, C., Smith, B. E., Noh, M.-J. & Morin, P. (2019). The Reference Elevation Model of Antarctica. *The Cryosphere* 13, 665-674. https://doi.org/10.5194/tc-13-665-2019
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: REMA mosaic tiles are fetched from the Polar Geospatial Center's bucket on the Registry of Open Data on AWS only where you play, moved from the WGS 84 ellipsoid to the EGM96 geoid, and blended into the elevation above. Turn it off with `-Dearthplatform.earth.rema=false`.
Geoid: EGM96 (NGA, public domain), shipped as a half-degree grid south of 50 S in geography/src/main/resources (`egm96-south.bin`, sampled from NGA's EGM96 15' grid as PROJ distributes it).

## Canada: HRDEM (downloaded while you play)

**What it gives Earth Platform:** Bare ground from airborne lidar wherever Canada has flown it: most of the populated south, much of British Columbia, Quebec and the Maritimes.

**Thank you** to Natural Resources Canada and the provinces and territories whose lidar surveys it gathers.

**Attribution and license:**

Canada: High Resolution Digital Elevation Model (HRDEM), Natural Resources Canada. Contains information licensed under the Open Government Licence - Canada.
License: [Open Government Licence - Canada 2.0](https://open.canada.ca/en/open-government-licence-canada). Changes: blocks of the 2 m mosaic's digital terrain model are read from NRCan's bucket on AWS (canelevation-dem) only where you play, at 4 m and coarser for new worlds, cached on disk and blended into the elevation above. Turn it off with `-Dearthplatform.earth.hrdem=false`. Natural Resources Canada does not endorse Earth Platform.

## France: RGE ALTI (downloaded while you play)

**What it gives Earth Platform:** France's 1 to 5 m national ground model, from lidar in the mountains, forests and along the coasts and rivers: the Alps, the Pyrenees, the Verdon Gorge and the overseas departments.

**Thank you** to IGN, the French national mapping agency, for opening its data to everyone.

**Attribution and license:**

France: IGN, RGE ALTI.
License: [Licence Ouverte / Open Licence 2.0 (Etalab)](https://www.etalab.gouv.fr/licence-ouverte-open-licence/). Changes: tiles are requested from IGN's Geoplateforme map service (data.geopf.fr) on the game's own map grid only where you play, cached on disk and blended into the elevation above. Turn it off with `-Dearthplatform.earth.ign=false`. IGN does not endorse Earth Platform.

## Japan: GSI elevation tiles (downloaded while you play)

**What it gives Earth Platform:** Japan's national ground model, 10 m everywhere and 5 m from lidar over most lowlands and many mountains: Mount Fuji and the Japanese Alps at their real height.

**Thank you** to the Geospatial Information Authority of Japan for publishing its maps as open tiles.

**Attribution and license:**

Source: Geospatial Information Authority of Japan website (https://maps.gsi.go.jp/development/ichiran.html), elevation tiles (dem_png, dem5a_png), processed by Earth Platform. 出典：国土地理院ウェブサイト（地理院タイル 標高タイルを加工して作成）.
License: [Public Data License 1.0](https://www.digital.go.jp/resources/open_data/public_data_license_v1.0) under GSI's content terms. Changes: tiles are fetched from cyberjapandata.gsi.go.jp only where you play, cached on disk and blended into the elevation above. Turn it off with `-Dearthplatform.earth.gsi=false`.

## Land cover: ESA WorldCover

**What it gives Earth Platform:** Where forests, grassland, deserts, snow, wetlands, mangroves and water lie, at 10 m detail around the world.

**Thank you** to the European Space Agency and the WorldCover consortium for this open map of the whole planet.

**Attribution and license:**

© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium.
Zanaga, D., Van De Kerchove, R., Daems, D., et al. (2022). ESA WorldCover 10 m 2021 v200. https://doi.org/10.5281/zenodo.7254221
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: land cover classes are mapped to Minecraft biomes and blocks; built-up classes are replaced by the surrounding wild land for terrain and used to infer distant city district silhouettes in horizon-v3.

## Field boundaries: Fields of The World

**What it gives Earth Platform:** The real outlines of farm fields, so that farm country is a patchwork of fields. Only in new worlds made with Cities & Roads on (`earth.farmland=fields-ftw2e-2024` with `earth.cities`). These are a model's fields seen from space, not surveyed or legal parcels.

**Thank you** to Taylor Geospatial and the Fields of The World contributors for mapping the world's fields and sharing them openly.

**Attribution and license:**

Fields of The World, Global Data 2nd Edition (2024 predictions), Taylor Geospatial and contributors. https://source.coop/ftw/global-data-2e
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/); derived from modified Copernicus Sentinel data. Changes: field outlines are cut into one-block squares and each field is given a crop, a grass edge and in some countries a hedge or trees. The crops are chosen by the game, not read from the data.

## Crop shares: Eurostat

**What it gives Earth Platform:** How much of each region's farmland grows each crop, in worlds with real fields.

**Thank you** to Eurostat for publishing Europe's crop areas for anyone to reuse.

**Attribution and license:**

Source: Eurostat, [apro_cpshr](https://ec.europa.eu/eurostat/databrowser/view/apro_cpshr) (2023), reused under [Eurostat's copyright notice](https://ec.europa.eu/eurostat/help/copyright-notice). Changes: the shares are Earth Platform's own adaptation of Eurostat data (regions added together, crops grouped and rounded). Eurostat is not responsible for this adaptation.

## Building heights far away: WSF 3D (downloaded while you play)

**What it gives Earth Platform:** How tall the buildings are in every city on Earth, on a grid of about 90 m, for the distant skyline of worlds with the `streets-v4` city style.

**Thank you** to the German Aerospace Center (DLR) and the World Settlement Footprint team for measuring the height of the world's cities and sharing the map openly.

**Attribution and license:**

World Settlement Footprint (WSF) 3D Building Height © DLR, version V02.
Esch, T., Brzoska, E., Dech, S., et al. (2022). World Settlement Footprint 3D - A first three-dimensional survey of the global building stock. *Remote Sensing of Environment* 270, 112877. https://doi.org/10.1016/j.rse.2021.112877
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: heights modified. Each cell's height is split into uneven lots with one taller building, leans on the cells around it and is merged for coarse distant terrain, so no roof is a measured one.

## Climate: CHELSA

**What it gives Earth Platform:** The real climate of every place, which picks its biomes: jungle, savanna, taiga, tundra and everything between.

**Thank you** to Dirk Karger and the CHELSA team at WSL for these climatologies, released free for anyone to use.

**Attribution and license:**

CHELSA V2.1 climatologies, 1981-2010 (Köppen-Geiger zones, mean and warmest-quarter temperature, precipitation, and the CHELSA elevation model).
Karger, D.N., Conrad, O., Böhner, J., Kawohl, T., Kreft, H., Soria-Auza, R.W., Zimmermann, N.E., Linder, H.P. & Kessler, M. (2017). Climatologies at high resolution for the earth's land surface areas. *Scientific Data* 4, 170122. https://doi.org/10.1038/sdata.2017.122
Karger, D.N. et al. (2021). Climatologies at high resolution for the earth's land surface areas. EnviDat. https://doi.org/10.16904/envidat.228
License: [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).

## Rivers: JRC Global Surface Water

**What it gives Earth Platform:** Rivers, streams and lakes carved into the land where water really flows.

**Thank you** to the European Commission's Joint Research Centre, Google and the Copernicus programme for mapping decades of the world's surface water and sharing it without restriction.

**Attribution and license:**

JRC Global Surface Water v1.4 (Source: EC JRC/Google; Pekel et al. 2016, Nature 540, 418-422), Copernicus Programme.
Pekel, J.-F., Cottam, A., Gorelick, N. & Belward, A.S. (2016). High-resolution mapping of global surface water and its long-term changes. *Nature* 540, 418-422. https://doi.org/10.1038/nature20584
Terms: produced under the Copernicus Programme and provided free of charge, without restriction of use ([data access page](https://global-surface-water.appspot.com/download)). The European Union and the organisations in charge of the Copernicus programme do not incur any liability for any use of these data. Changes: the water occurrence layer is read where you play and turned into river channels in the terrain.

## Switzerland and Liechtenstein elevation

[swissALTI3D](https://www.swisstopo.admin.ch/en/height-model-swissalti3d) and swissALTIRegio © swisstopo. Earth Platform reads the production 2 m LV95/LN02 terrain model, resamples it to Web Mercator and blends the survey edges into global terrain. The [index generator](geography/tools/swiss-tiles.py) records a published edition for each square so worlds retain their data choices. See [swisstopo’s open geodata terms](https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices).

[swissALTIRegio](https://www.swisstopo.admin.ch/en/height-model-swissaltiregio), 2026 edition, supplies the wider views inside the same mask. Earth Platform resamples and blends these data. Source references for the regional product follow.

- Bundesamt für Landestopografie swisstopo.
- Tarquini S., I. Isola, M. Favalli, A. Battistini and G. Dotta (2023). [TINITALY, a digital elevation model of Italy with a 10 meters cell size, version 1.1](https://doi.org/10.13127/tinitaly/1.1). Istituto Nazionale di Geofisica e Vulcanologia (INGV).
- Austria, DGM Österreich from [geoland.at](https://www.geoland.at/).
- DGM1 for Bavaria from [Bayerische Vermessungsverwaltung](https://www.geodaten.bayern.de/).
- DGM1 for Baden-Württemberg from [LGL](https://www.lgl-bw.de/), dl-de/by-2-0.
- [RGEAlti](https://geoservices.ign.fr/rgealti#telechargement5m), Institut National de l’information géographique et forestière, original data updated July 2023.

## Australia: Geoscience Australia 5 m lidar (downloaded while you play)

**What it gives Earth Platform:** The bare ground of Australia's populated coast, floodplains and towns, without the rooftops that space radar saw as hills.

**Thank you** to Geoscience Australia and the state and local agencies behind its 236 lidar surveys for opening them to everyone.

**Attribution and license:**

[Digital Elevation Model (DEM) of Australia derived from LiDAR 5 Metre Grid](https://pid.geoscience.gov.au/dataset/ga/89644). © Commonwealth of Australia (Geoscience Australia) 2015.
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: blocks of the model are requested from Geoscience Australia's web coverage service (services.ga.gov.au) only where you play, cached on disk, resampled by Earth Platform to the game's own map grid and blended into the elevation above. The [index generator](geography/tools/ga-lidar.py) lists where the model has data. Turn it off with `-Dearthplatform.earth.ga=false`.

## Iceland: ÍslandsDEM (downloaded while you play)

**What it gives Earth Platform:** Iceland's shores, towns and cliffs at 2 m, in heights above the sea.

**Thank you** to the Natural Science Institute of Iceland (Náttúrufræðistofnun) for one seamless model of the whole country, open to everyone.

**Attribution and license:**

Iceland: ÍslandsDEM v1.0, Natural Science Institute of Iceland (Náttúrufræðistofnun), CC BY 4.0, resampled by Earth Platform.
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: blocks of the [published files](https://gis.lmi.is/gisdata/public/IslandsDEM/v1.0/) are read only where you play, cached on disk, resampled by Earth Platform to the game's own map grid and blended into the elevation above. The [index generator](geography/tools/islands-sheets.py) lists the files and their versions. Turn it off with `-Dearthplatform.earth.islands=false`.

## Europe and New Zealand: national lidar surveys, merged by Mapterhorn (downloaded while you play)

**What it gives Earth Platform:** The bare ground of Austria, Czechia, Denmark, Finland, Germany, Luxembourg, New Zealand, Norway and Spain as measured from the air, wherever every survey in an area is one we may use.

**Thank you** to the survey offices below for opening their ground models to everyone, and to [Mapterhorn](https://mapterhorn.com/attribution) for merging them into one set of tiles.

**Attribution and license:**

- Austria: BEV - Bundesamt für Eich- und Vermessungswesen; geoland.at, Land Kärnten - data.gv.at; Land Burgenland; Land Oberösterreich; Land Salzburg (CC BY 4.0)
- Czechia: ČÚZK - Land Survey Office (CC BY 4.0)
- Denmark: Klimadatastyrelsen, Danmarks Højdemodel (CC BY 4.0)
- Finland: National Land Survey of Finland, Elevation model 2 m, 2025 (CC BY 4.0)
- Germany:
  - Baden-Württemberg: Datenquelle: LGL, www.lgl-bw.de, dl-de/by-2-0, https://www.lgl-bw.de/Produkte/3D-Produkte/Digitale-Gelaendemodelle/
  - Bavaria: Bayerische Vermessungsverwaltung - www.geodaten.bayern.de (CC BY 4.0)
  - Berlin: Geoportal Berlin, ATKIS DGM (dl-de/zero-2-0)
  - Brandenburg: © GeoBasis-DE/LGB, dl-de/by-2-0, https://data.geobasis-bb.de/geobasis/daten/dgm/tif/
  - Bremen: Landesamt GeoInformation Bremen (CC BY 4.0)
  - Hamburg: Freie und Hansestadt Hamburg, Landesbetrieb Geoinformation und Vermessung (LGV), dl-de/by-2-0, https://metaver.de/trefferanzeige?docuuid=A39B4E86-15E2-4BF7-BA82-66F9913D5640
  - Hesse: Hessische Verwaltung für Bodenmanagement und Geoinformation (dl-de/zero-2-0)
  - Mecklenburg-Vorpommern: © GeoBasis-DE/M-V 2025 (CC BY 4.0)
  - Lower Saxony: LGLN 2025 (CC BY 4.0)
  - North Rhine-Westphalia: Geobasis NRW (dl-de/zero-2-0)
  - Rhineland-Palatinate: © GeoBasis-DE / LVermGeoRP 2025, dl-de/by-2-0, https://lvermgeo.rlp.de/geodaten-geoshop/open-data
  - Saarland: © GeoBasis DE/LVGL-SL 2025, dl-de/by-2-0, https://www.shop.lvgl.saarland.de/cloud/index.php/s/wWELJP3D5aRsrqi?path=%2FOD_DGM1_tiff_LK
  - Saxony: GeoSN, dl-de/by-2-0, https://www.geodaten.sachsen.de/downloadbereich-digitale-hoehenmodelle-4851.html
  - Saxony-Anhalt: © GeoBasis-DE / LVermGeo ST, dl-de/by-2-0, https://www.lvermgeo.sachsen-anhalt.de/de/gdp-dgm-dom-lsa.html
  - Schleswig-Holstein: © GeoBasis-DE/LVermGeo SH/CC BY 4.0
  - Thuringia: © GDI-Th, dl-de/by-2-0, https://tlbg.thueringen.de/geobasisdaten/3d-informationen/digitale-gelaendemodelle
- Luxembourg: Administration du cadastre et de la topographie (CC0)
- New Zealand: sourced from the LINZ Data Service and licensed for reuse under CC BY 4.0
- Norway: © Kartverket (CC BY 4.0)
- Spain: MDT02, MDT05, MDT50 and LiDAR 3rd coverage, CC BY 4.0 scne.es
- sea and lakes: Copernicus DEM GLO-30.

Licenses: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), [dl-de/by-2-0](https://www.govdata.de/dl-de/by-2-0), [dl-de/zero-2-0](https://www.govdata.de/dl-de/zero-2-0). Changes: Mapterhorn resampled and merged the surveys; its tiles (tiles.mapterhorn.com) are read only where you play, cached on disk, resampled by Earth Platform to the game's own map grid and blended into the elevation above, which keeps the sea and the water of harbours. The [area generator](geography/tools/mapterhorn-areas.py) lists where every survey may be used; nothing else is asked for. Turn it off with `-Dearthplatform.earth.mapterhorn=false`.

## Helgoland elevation: Schleswig-Holstein DGM5 (bundled)

ATKIS Digitales Geländemodell 5, ©GeoBasis-DE/LVermGeo SH/[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) (Quelle verändert). Earth Platform resamples the Helgoland delivery from the [Schleswig-Holstein OpenGBD portal](https://geodaten.schleswig-holstein.de/gaialight-sh/_apps/dladownload/dl-dgm5.html) into its own elevation grid.

## Estonia's surveyed rivers (bundled)

Estonian Topographic Database (ETAK) watercourses, 2026-11-14, Republic of Estonia Land and Spatial Development Board. The [watercourse data](https://geoportaal.maaruum.ee/eng/Spatial-Data/Estonian-Topographic-Database/Download-Topographic-Data-p618.html) is distributed under the [Board's open data licence](https://geoportaal.maaruum.ee/opendata-licence). Earth Platform extracts the features surveyed as rivers, reprojects and simplifies their centre lines, and uses them to fill gaps in the satellite water map.

## Iceland's rivers and waterfalls (bundled)

"IS 50V Vatnafar" by Náttúrufræðistofnun (Natural Science Institute of Iceland), release 29 January 2025, changed by Earth Platform, is licensed under CC BY 4.0, https://creativecommons.org/licenses/by/4.0/, dataset record https://gatt.natt.is/geonetwork/srv/api/records/83E61CBF-8498-4259-A40C-3B628EA34FB7.

Earth Platform changes the data: it keeps rivers, streams, waterfalls and rapids, turns river areas into centre lines with a width, reprojects, rounds, simplifies and joins the lines. The file has no flow direction. The build also uses "IS 50V Strandlína" (coastline, release 23 November 2026, same institute, [CC BY 4.0](https://gatt.natt.is/geonetwork/srv/api/records/FE3E66F8-7749-409A-8795-02207CE27613)) to find where river areas open onto the sea; the coastline is not stored in the file. The bundled data file stays under CC BY 4.0, not under the mod's LGPL-3.0 licence. Nothing in the game uses it yet.

## Ecoregions: RESOLVE Ecoregions 2017 (bundled)

**What it gives Earth Platform:** The finer character of each region, like Florida's swamps and the Everglades' mangroves.

**Thank you** to RESOLVE, Eric Dinerstein and the many co-authors for this map of the world's 846 ecoregions.

**Attribution and license:**

Ecoregions: RESOLVE Ecoregions 2017, Dinerstein et al. 2017, An Ecoregion-Based Approach to Protecting Half the Terrestrial Realm, BioScience 67(6):534-545, CC BY 4.0; derived 0.05 degree raster.
Dinerstein, E., Olson, D., Joshi, A., et al. (2017). An Ecoregion-Based Approach to Protecting Half the Terrestrial Realm. *BioScience* 67(6), 534-545. https://doi.org/10.1093/biosci/bix014
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: the ecoregion polygons are rasterized to a 0.05 degree grid (`earthplatform/ecoregions.png`, with ecoregion names in `ecoregions.tsv`) and used to tune biomes and ground cover.

## Forest types: Copernicus Global Land Service (bundled)

**What it gives Earth Platform:** What kind of trees each forest is made of, so the Black Forest's spruce stands among its beech woods, the American South's pinewoods among its oaks, and birch and aspen fill the edge of the taiga.

**Thank you** to the Copernicus Global Land Service, VITO and the team behind the 100 m global land cover for mapping the world's forest types and sharing them openly.

**Attribution and license:**

Forest types: Copernicus Global Land Service, Land Cover 100 m: collection 3, epoch 2019, Globe, forest type layer. Buchhorn, M., Smets, B., Bertels, L., De Roo, B., Lesiv, M., Tsendbazar, N.-E., Herold, M., Fritz, S. (2020). https://doi.org/10.5281/zenodo.3939050
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: the 100 m forest types are counted into a 1/24 degree grid of each cell's needleleaf share and its broadleaf's evergreen share (`earthplatform/forests.png`, baked by `minecraft/scripts/forests.py`), and cells with little forest borrow a forested neighbor's. New worlds only. Turn it off for new worlds with `-Dearthplatform.earth.forests=false`.

## Tree heights: Meta and WRI canopy height maps (downloaded while you play)

**What it gives Earth Platform:** How tall the forest stands at each place, so taiga stays low, rainforest stands tall, and giant trees grow where the world's tallest conifers really are.

**Thank you** to Meta and the World Resources Institute for mapping the height of the world's trees and sharing the map openly.

**Attribution and license:**

Canopy height: Meta and World Resources Institute (WRI), High Resolution Canopy Height Maps v2, on the Registry of Open Data on AWS; method: Tolan, J. et al. (2024), Very high resolution canopy height maps from RGB imagery using self-supervised vision transformer and convolutional decoder trained on aerial lidar, Remote Sensing of Environment 300, 113888.
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: heights are read at about 20 m detail from dataforgood-fb-data.s3.amazonaws.com only where you play, cached on disk, and used to choose how tall each tree grows and where groves of giant trees stand. New worlds only. Turn it off for new worlds with `-Dearthplatform.earth.canopy=false`.

## Rock: Global Lithological Map and HydroATLAS (bundled)

**What it gives Earth Platform:** The kind of rock under each place, so lava country is dark basalt and granite country is pale.

**Thank you** to Jens Hartmann and Nils Moosdorf for the Global Lithological Map, and to the HydroATLAS team for carrying it basin by basin.

**Attribution and license:**

Rock: Global Lithological Map (GLiM), Hartmann, J. and Moosdorf, N. (2012), The new global lithological map database GLiM, Geochemistry, Geophysics, Geosystems 13, Q12004, doi:10.1029/2012GC004370 (gridded version doi:10.1594/PANGAEA.788537, CC BY 3.0), as carried per sub-basin by HydroATLAS v1.0, Linke, S. et al. (2019), Scientific Data 6:283, doi:10.1038/s41597-019-0300-6 (CC BY 4.0).
Licenses: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) (HydroATLAS) and [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) (gridded GLiM). Changes: the rock class that covers most of each HydroATLAS level 12 sub-basin is drawn to a 0.05 degree grid (`earthplatform/rock.png`); islands HydroATLAS leaves out take the class of GLiM's half-degree grid. Made by `minecraft/scripts/earthmaps.py`.

## Volcanoes: Wikidata (bundled)

**What it gives Earth Platform:** where the world's volcanoes stand, so that a volcano such as Etna, Elbrus or Orizaba is dark lava whatever the rock map calls its ground, and a lone limestone or granite peak is not.

**Thank you** to everyone who adds to Wikidata.

**Attribution and license:** Volcanoes: [Wikidata](https://www.wikidata.org/), read on 2026-12-30. License: [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). Changes: only the coordinates of some 3,800 volcanoes are kept, to three decimals of a degree; mud volcanoes, submarine ones, small vents and volcanoes dated only to before the Pliocene are left out, as is one hill that is no volcano, and one volcano is moved to its summit. `minecraft/scripts/Volcanoes.java` makes the list.

## Dry country's rock: Geological Survey of Canada, USGS and Macrostrat (bundled)

**What it gives Earth Platform:** What the hills of every desert are made of in new worlds: pale limestone on Socotra, dark volcanic rock at Hoover Dam, granite in Sinai, and red beds only where the rock is red.

**Thank you** to the Geological Survey of Canada, the U.S. Geological Survey and its partners in the states, and the Macrostrat team.

**Attribution and license:**

World: Chorlton, L. B. (2007), Generalized geology of the world: bedrock domains and major faults in GIS format, Geological Survey of Canada, Open File 5529, doi:10.4095/223767. Contains information licensed under the Open Government Licence - Canada (https://open.canada.ca/en/open-government-licence-canada).
North America: Garrity, C. P. and Soller, D. R. (2009), Database of the Geologic Map of North America, USGS Data Series 424 (public domain). United States: Horton, J. D., San Juan, C. A. and Stoeser, D. B. (2017), The State Geologic Map Compilation (SGMC) geodatabase of the conterminous United States, USGS Data Series 1052, doi:10.3133/ds1052 (public domain).
The first two are read from [Macrostrat](https://macrostrat.org/)'s map tiles: Peters, S. E., Husson, J. M. and Czaplewski, J. (2018), Macrostrat: A Platform for Geological Data Integration and Deep-Time Earth Crust Research, Geochemistry, Geophysics, Geosystems 19, 1393-1409, doi:10.1029/2018GC007467 ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)).
Changes: the map units are sorted into seven kinds of rock on a 0.05 degree grid (`earthplatform/bedrock.png`), with the colour of sediments from NASA's Blue Marble and gaps from the rock map above. `minecraft/scripts/DryGroundMaps.java` makes it. No survey named here endorses Earth Platform.

## Red ground: NASA Blue Marble (bundled)

**What it gives Earth Platform:** Where the bare ground is red, as in Australia's center, the Namib and Monument Valley.

**Thank you** to NASA's Earth Observatory and the GIBS team.

**Attribution and license:**

Ground color: NASA Earth Observatory, Blue Marble: Next Generation, served by NASA GIBS (public domain).
NASA imagery is not subject to copyright in the United States. Changes: the land's red-to-green ratio is averaged to a 0.1 degree grid in sixteen steps (`earthplatform/redground.png`); for new worlds it is made again with water and its shores left out (`earthplatform/drytint.png`), beside how bright the land is (`earthplatform/drylight.png`). Water: MODIS Water Mask, served by NASA GIBS (public domain). NASA does not endorse Earth Platform.

## Soil: ISRIC SoilGrids (bundled)

**What it gives Earth Platform:** How much peat and humus lies in the topsoil, which decides how much of a northern forest's floor is podzol.

**Thank you** to ISRIC - World Soil Information and the SoilGrids team.

**Attribution and license:**

Soil: ISRIC SoilGrids 2.0, Poggio, L. et al. (2021), SoilGrids 2.0: producing soil information for the globe with quantified spatial uncertainty, SOIL 7, 217-240, doi:10.5194/soil-7-217-2021 (CC BY 4.0).
License: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changes: organic carbon in the top 5 cm of the 5 km aggregated product is averaged to a 0.2 degree grid in sixteen steps (`earthplatform/soilcarbon.png`).

## Ground colors (optional): Sentinel-2 cloudless

**What it gives Earth Platform:** When you turn it on, ground blocks that match what each place looks like from space.

**Thank you** to EOX IT Services for their cloudless view of the Earth.

**Attribution and license:**

EOxCloudless - https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016). Off by default; used only when a player turns satellite imagery on, and then only to choose between ground blocks. No imagery is shown in game.

## Spawn picker globe (bundled)

**What it gives Earth Platform:** The globe you spin to choose where you start, the travel map, and the server's web map.

**Thank you** to NASA Earth Observatory and Reto Stöckli for the Blue Marble.

**Attribution and license:**

The globe on the Customize screen shows NASA's Blue Marble: NASA Earth Observatory, Reto Stöckli, *Blue Marble Next Generation* (July 2004, topography and bathymetry), https://visibleearth.nasa.gov/collection/1484/blue-marble. Public domain in the United States; credited as NASA asks. Close up, the globe also shows the elevation and land cover data credited above.

## Country borders (bundled)

**What it gives Earth Platform:** The country names shown as you cross a border, `/earth border country`, the country in `/earth where`, Where on Earth reveals and the web map, and regional traffic rules for mapped roads. Coasts and borders are approximate.

**Thank you** to Natural Earth and its volunteers for free, public domain map data.

**Attribution and license:**

Made with Natural Earth. Free vector and raster map data @ naturalearthdata.com. Admin 0 countries at 1:10m, packed into `minecraft/src/main/resources/earthplatform/countries.bin` by `minecraft/scripts/countries.py` (with each country's GeoNames name from `countryInfo`, credited under Town names, so a town's country can be matched to its borders). Public domain.

## Town names (bundled)

**What it gives Earth Platform:** The search box on the globe, `/earth visit <town>`, `/earth find`, and the town named on a postcard: every town of 1,000 people or more, with its state or province, country and position.

**Thank you** to GeoNames and its contributors for a free gazetteer of the whole world.

**Attribution and license:**

Town names and positions from [GeoNames](https://www.geonames.org/) (`cities1000`, `admin1CodesASCII` and `countryInfo` from https://download.geonames.org/export/dump/), packed into `minecraft/src/main/resources/earthplatform/towns.bin` by `minecraft/scripts/towns.py` (names, regions and positions rounded to 1/1000 degree; nothing else kept). Natural feature names and positions from the same gazetteer (`allCountries`, with `alternateNamesV2` for which have an English Wikipedia page), packed into `minecraft/src/main/resources/earthplatform/features.bin` by `minecraft/scripts/features.py` in the same way. Licensed under [Creative Commons Attribution 4.0](https://creativecommons.org/licenses/by/4.0/).

## Landmarks

The [landmarks](docs/CITIES.md#landmarks) are original models made for Earth Platform from published measures. No 3D model, scan or build by anyone else was copied or turned into blocks.

- Outlines of Stonehenge's stones, the moai's platform, Tokyo Tower, the pyramids, the Great Sphinx with its hollow, the Sphinx and valley temples and the temple of Amenhotep II: © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), ODbL.
- Heights and lengths: [English Heritage](https://www.english-heritage.org.uk/visit/places/stonehenge/) for Stonehenge, the [U.S. National Park Service](https://www.nps.gov/moru/learn/kidsyouth/how-big-are-the-heads.htm) for Mount Rushmore, [cromwell-intl.com](https://cromwell-intl.com/) for the moai, and Wikipedia for the [Great Sphinx](https://en.wikipedia.org/wiki/Great_Sphinx_of_Giza), the [ways into Khufu's pyramid](https://en.wikipedia.org/wiki/Great_Pyramid_of_Giza), the other pyramids, Ahu Tongariki, Tokyo Tower and the Hollywood Sign.

## Software

Earth Platform runs on [NeoForge](https://neoforged.net/) and on [Fabric](https://fabricmc.net/) with [Fabric API](https://modrinth.com/mod/fabric-api). The NeoForge jar contains no third-party code; the Fabric jar contains none either, and needs [Forge Config API Port](https://github.com/Fuzss/forgeconfigapiport) by Fuzs (MPL-2.0) installed next to it, so settings files work the same on both. Optional companions are installed separately and keep their own licenses: [Sodium](https://modrinth.com/mod/sodium) (PolyForm Shield 1.0.0), [Iris](https://modrinth.com/mod/iris) (LGPL-3.0) and [Photon](https://github.com/sixthsurge/photon) by Benjamin Stott (SixthSurge), under the Photon Shaders License Agreement. Earth Platform's own code was written for this project; see [Originality](docs/release/LICENSING-AUDIT.md#originality-check) for how that was checked.

## Distant terrain: thank you, Voxy and Distant Horizons

Earth Platform's far terrain would not exist without [Voxy](https://modrinth.com/mod/voxy) by Cortex (MCRcortex) and [Distant Horizons](https://modrinth.com/mod/distanthorizons) by James Seibel and contributors. They showed how to draw Minecraft terrain to the horizon, and our renderer is built on their ideas. We'd have recommended using them directly, but neither works with a cubic-chunks world: Distant Horizons stores heights in a 4,096-block band, too short for a world where Everest stands at Y 8,900, and Voxy builds its terrain from ordinary Minecraft chunks, which a cubic world doesn't have. So we wrote our own renderer for cubes, following their lead. It contains no code from either project.

From **Voxy** we took the shape of the whole thing:
- far terrain as a pyramid of 3D voxel sections, each level twice as coarse as the one inside it, so trees, cliffs, overhangs and player builds keep their shape in the distance;
- choosing detail by how big a voxel looks on screen, so distant terrain stays sharp without wasting memory;
- packing faces into a few bytes each in large GPU buffers, drawn by the renderer's own shader with one multi-draw per buffer, and one shared table of block looks;
- the shader-pack interface Voxy created (`voxy.json`, `voxy_opaque.glsl`, `VoxyFragmentParameters` and `voxy_emitFragment`, plus the far depth and projection names packs read, `vxDepthTexOpaque`, `vxDepthTexTrans`, `vxProj`, `vxProjInv`, `vxProjPrev` and `vxRenderDistance`). Earth Platform speaks this interface so packs that support Voxy, such as Photon, light our far terrain the way they light Voxy's. Thanks to Voxy and to the shader authors who adopted it.

From **Distant Horizons** we took:
- exact heights in the distance: each far column is lowered so its ground or water sits at the real height instead of snapping to a voxel boundary;
- building distant terrain on the server from the world generator, so far land is there before anyone has visited it;
- how Iris hands a shader pack's uniforms to Distant Horizons' programs, which we follow for our own far programs;
- years of showing players what "render distance" can mean.

## Culling ideas: thank you, Horizon

[Horizon](https://github.com/horizon-rust/horizon), an open-source (MIT) rewrite of Minecraft: Java Edition in Rust, showed how to leave out terrain the camera can't see: culling near terrain by which faces of each section its open space joins, as Minecraft does, and occlusion culling in two phases, drawing what was seen last frame first and then testing everything else against the depth it left, in the same frame. Earth Platform's near cubes and far terrain's depth pre-pass now cull this way. It contains no code from Horizon.

## Filling every level first: thank you, SeedGen

[Voxy SeedGen](https://modrinth.com/mod/voxy-seedgen) and Distant Horizons SeedGen by MobiusMeansBusiness showed how fast a far view can stand when every ring is written straight at the detail it is drawn at and made finer as the player comes nearer. Our quick stand-ins for every far level follow that idea with Earth's map data in place of seed math. They contain no code from SeedGen, which is closed source.

## Earlier Earth and cubic-chunks projects

The [Cubic Chunks](https://github.com/OpenCubicChunks) mods, [Terrarium](https://github.com/gegy/terrarium) and [Terra++](https://github.com/BuildTheEarth/terraplusplus) (Build The Earth) proved that tall worlds and a real-scale Earth in Minecraft are possible. Earth Platform's optional `bte-dymaxion-v1` world projection (`geography/.../globe/BteDymaxionProjection`) is an original implementation of the BuildTheEarth upright conformal Modified Airocean coordinate specification (based on R. Buckminster Fuller's Dymaxion icosahedral orientation, L. P. Lee's 1976 conformal icosahedral projection, and the BuildTheEarth / Terra++ / `terraminusminus` MIT-licensed Modified Airocean vertex/cut/scale layout) so worlds created with it match BuildTheEarth X/Z coordinates. Earth Platform contains no code or bundled data files from Terra++ or `terraminusminus`.

## Contributors

**VanceCStone** wrote the flight and distant rendering work in [pull request #161](https://github.com/pirut/earth-platform/pull/161): surface cubes for low flight, the near cube frame budgets, spyglass and far terrain detail, the layered clouds with regional weather, and the curved horizon with its high-altitude haze. It was split into smaller parts and fitted onto the current build. Thank you.

**Cheesidibb1** kept Sable's ship physics steady far from the map origin in [pull request #197](https://github.com/pirut/earth-platform/pull/197). Sable's physics runs in 32-bit floats, so a ship tens of millions of blocks out used to shake; each physics scene now stays near zero. Thank you.

## Trademarks

Minecraft is a trademark of Mojang Synergies AB. Earth Platform is not an official Minecraft product and is not approved by or associated with Mojang or Microsoft.
