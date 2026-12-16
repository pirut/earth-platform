# Licensing and attribution audit

First checked on 2026-10-13 against the cubic engine branch (PR #2) and the feature branches of the time. Re-checked in full before the build 33 playtest (PR #2 at 33470c6, jar `earthplatform-combined-31.jar`): every runtime dataset, every file in the jar, the build's libraries and the code's originality. This is a practical checklist, not legal advice.

## Summary

| Item | Status | What's needed before a public release |
| --- | --- | --- |
| Cities & Roads | Optional runtime source | OpenFreeMap, © OpenMapTiles and © OpenStreetMap contributors. The world keeps local tiles under the ODbL. No tile ships in the jar. See [credits and filming guidance](../CITIES.md). |
| Overture Maps Buildings | Automatic with new Cities & Roads worlds (urban-v5) | [© Overture Maps Foundation and contributors](https://docs.overturemaps.org/attribution/#buildings), ODbL. Catalog and archive ranges from `stac.overturemaps.org` and `overturemaps-extras-us-west-2.s3.us-west-2.amazonaws.com`. Only selected details and tile decisions stay in the save. No bundled data. Preserve [source notices](../../THIRD_PARTY_NOTICES.md) and review ODbL obligations before sharing databases. |
| West Palm Beach building heights | Bundled | Edition 1 is derived only from [USGS 3DEP lidar](https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/ept.json), which is public domain. Courtesy of the U.S. Geological Survey. Roof and local ground elevation differences fill missing building heights and help distinguish towers from shared podiums. No runtime lidar downloads or bundled OpenStreetMap data. |
| EOX Sentinel-2 cloudless (ground colors, PR #4) | Mitigated | Imagery is off by default (JR, 2026-10-13); players opt in. Emailing EOX is an optional follow-up |
| Photon on Macs | Resolved | No modified pack is distributed (JR: stock Photon only). The mod adapts Photon on the player's machine, which the license allows; since PR #3 5d8f139 the jar carries no Photon text |
| Public name ("Minecraft Earth") | Resolved | JR chose Earth Platform (2026-10-13); PR #8's offline hint now says Earth Platform (179686a) |
| Mod license | Decided | JR chose LGPL-3.0-only (2026-10-13); LICENSE, COPYING and the jar notice are in place |
| AWS Terrain Tiles | OK | Credited in game and in CREDITS.md |
| USGS 3DEP for the United States (PR #24) | OK | Public domain (U.S. government work); credited "courtesy of the U.S. Geological Survey" as USGS asks. Canada's HRDEM not used |
| REMA for Antarctica (PR #24) | OK | CC BY 4.0 (AWS Open Data registry); credited with PGC's required NSF acknowledgement and the dataset citation. EGM96 geoid grid bundled, public domain |
| ESA WorldCover | OK | Credited, changes noted (CC BY 4.0) |
| CHELSA climate | OK (license) / courtesy | CC0; ask CHELSA about public traffic or mirror the four bands |
| RESOLVE Ecoregions 2017 (PR #14) | OK | CC BY 4.0; credited with the citation, and the derived raster noted |
| Meta/WRI canopy height maps v2 (build 70) | OK | CC BY 4.0, on the Registry of Open Data on AWS; credited, changes noted. New runtime host `dataforgood-fb-data.s3.amazonaws.com` |
| Rock map from GLiM via HydroATLAS (build 70) | OK | HydroATLAS CC BY 4.0, gridded GLiM CC BY 3.0; both credited, derived raster noted. The full-detail GLiM polygons state no license and are not used |
| Red ground map from NASA Blue Marble (build 70) | OK | Public domain; credited, no-endorsement line |
| Soil carbon map from ISRIC SoilGrids 2.0 (build 70) | OK | CC BY 4.0; credited, derived raster noted |
| Copernicus GLO-30 elevation fill (PR #22) | OK | Same license as the bundled crop; credited with the liability and no-endorsement lines |
| River channels (PR #19) | **OK: JRC Global Surface Water v1.4** | JRC GSW is free without restriction of use, with a citation. HydroRIVERS' license forbids open redistribution of its data, so it can't ship in an LGPL mod (details below) |
| Hand-traced falls water (PR #16 `KnownWater`) | **Resolved: removed** | Deleted in 3e297c3; falls now come from general rules on Terrarium elevation and WorldCover, so no traced or OSM data ships |
| Bundled test data (Copernicus GLO-30, NOAA ETOPO, WorldCover) | **Resolved (round 34)** | Left out of the release jar; kept in the repository for tests, credited |
| Iris, Sodium, Photon | OK | Not bundled; compile-only. Iris and Sodium now accept any later 1.8 and 0.8 release |
| Distant Horizons | OK | Not bundled and not used at build time; the older engine's backend is removed (round 34) and `neoforge.mods.toml` no longer names it |
| Provenance documents in the jar | **Resolved (round 34)** | Left out of the release jar with the test data (below) |
| NeoForged MDK template, Gradle wrapper | OK | MIT and Apache-2.0 build files in the repository only; noticed in THIRD_PARTY_NOTICES.md |
| Older-engine archive (`recovery/`) | Removed | Taken out of the repository tree in the README refresh (2026-10-14); it remains only in git history, with its DH LGPL notice |
| Third-party code in the jar | OK | None. Only `io/earthplatform` classes and our own data |

## Client Satellite map: sources and host exceptions (2026-12-15)

The setup globe and N map use the same client-only control, **Satellite**, off when each map opens. The bundled NASA Blue Marble remains the overview; land-cover detail now uses a muted urban color for built-up land. Neither change enables imagery downloads. World Cities & Roads and satellite ground colors remain separate opt-ins. No world settings, city generation, saved source snapshots or bundled datasets change.

| Runtime host | Map request condition | Data/cache and terms |
| --- | --- | --- |
| `tiles.maps.eox.at` | Only with the client Satellite layer on | Existing `ImagerySource`, only `/wmts/1.0.0/s2cloudless_3857/default/g/`, 2016 mosaic, CC BY 4.0 release; about 10 m at z14. Later non-commercial mosaics remain excluded. Higher zooms enlarge these pixels; no new source is substituted. Existing service-terms caveat below still applies. |
| `tiles.openfreemap.org` | Only with Satellite on and fine map zoom (z15+) | `planet/latest` and edition-specific z14 vector tiles; © OpenMapTiles, © OpenStreetMap contributors, ODbL. Real streets and footprints rasterized subtly, without labels. No region prefetch; at most four client map workers and one street transfer; raw street cache capped at 48 MiB. |
| Existing elevation/land-cover hosts | Terrain fallback/detail and profile, as before | `s3.amazonaws.com`, `esa-worldcover.s3.eu-central-1.amazonaws.com`, `copernicus-dem-30m.s3.amazonaws.com`, `prd-tnm.s3.amazonaws.com`, `pgc-opendata-dems.s3.us-west-2.amazonaws.com`, `canelevation-dem.s3.ca-central-1.amazonaws.com`, `data.geo.admin.ch`, `data.geopf.fr`, `cyberjapandata.gsi.go.jp`; existing layer rules and licenses apply. |

Host-list exceptions: a client may contact EOX/OpenFreeMap for the map even when the world has neither optional generation layer. Conversely, those world layers may contact the same hosts independently while the map layer is off. Offline mode suppresses all map network access, including edition lookup. Bundled NASA overview pixels require no request. The historical eight-host count below describes the 2026-10-13 audit, not the current source inventory; CHELSA, canopy and river hosts remain documented in their own sections.

The map's cache is `earthplatform/cache/map-satellite-v1`, outside saves and under the normal cache budget. Source tiles and an ODbL notice stay together; no imagery or map tiles ship in the jar. Display changes are resampling and street/footprint rasterization. On-screen credits name NASA, EOX/2016 Copernicus, OpenFreeMap, OpenMapTiles and OpenStreetMap/ODbL. Full EOX wording, data licenses and changes are in CREDITS, THIRD_PARTY_NOTICES and both loaders' credits. Map privacy is documented in [PRIVACY](../PRIVACY.md).

## Release check before the build 33 playtest (2026-10-13)

What was checked, on PR #2 at 33470c6 and the combined-31 jar:

- **Runtime data.** Every network address in the shipped code (`geography`, `core`, `minecraft` main sources) was listed. There are eight data hosts, all already covered below: AWS Terrain Tiles, Copernicus GLO-30, USGS 3DEP, REMA, ESA WorldCover, CHELSA, JRC GSW, and EOX (opt-in only). Each has its license, required wording, change note and no-endorsement line in the mods list, CREDITS.md and THIRD_PARTY_NOTICES.md.
- **Jar contents.** All 2,150 classes are under `io/earthplatform`; nothing is shaded or jar-in-jar. Every other file was listed and traced: the logo and `far_white.png` are our own; the Blue Marble globe, ecoregion raster, EGM96 grid, 3DEP cell list and test-area data are credited; the language file, data packs, biome and advancement JSON are ours. No sounds, no Minecraft textures and no shader files are bundled.
- **Libraries.** None bundled. Iris, Sodium and Distant Horizons are `compileOnly` from player-supplied files; Photon is only a checked test input. Minecraft, NeoForge, Mixin, Gson and Guava come from the game itself.
- **Code originality, re-scanned.** All 933 shipped source files (901 Java, 32 JSON, plus the GLSL held in Java text blocks) were compared with Voxy (534d58e), Distant Horizons core (534e3f2) and mod (4e373c1), Iris 1.21.1 (eb7afb9), Sodium (07b349c), Photon (15458c0), CubicChunks2 (d5b6f90) and Terra++ (b6b49d2), at 30 identical tokens and at 60 tokens with names and numbers replaced. The result is no copied code. The only hits are mixin-plugin method stubs, an NBT `putInt` pair, a direction enum shaped like vanilla's, getters and JSON property chains, and the 29-token `VoxyFragmentParameters` struct, which is Voxy's shader-pack interface and is credited as such. The code never names Voxy's packages. It uses Distant Horizons' (22 files) only for API calls and mixins into an optional, separately installed DH, and the jar task filters `com/seibel` classes out.
- **In-game attribution.** The Mods screen credits cover every dataset; the arrival message's credit line adds each layer only when it is in use.

Fixed in the docs in this pass:

- THIRD_PARTY_NOTICES.md: replaced the older engine's heading and pinned-shader text with the current state; added the NeoForged MDK (MIT) and Gradle wrapper (Apache-2.0) build files; listed the provenance documents bundled with the test data.
- This audit: Iris and Sodium ranges, the `FarIrisUniforms` rewrite, and the rows below.

Needs a decision or a code change (handed to the engine work, not changed here):

1. **Distant Horizons version pin.** `neoforge.mods.toml` declares DH as optional with exactly `[3.3.3]`. NeoForge refuses to start the game when any other DH version is installed, but the install guide and FAQ tell players DH simply pauses in Earth worlds. Fix: change the range to accept any version, or mark DH `discouraged`, and update the test that pins the block. A related cleanup is retiring the older engine's DH backend (about 117 classes in the jar).
2. **Test data in the release jar.** The Everest, Marin and Challenger Deep test areas (about 9 MB) are not read by Earth worlds but ship in the jar, together with third-party documents: ESA's WorldCover user manual and copies of AWS and ESA web pages. These carry no restrictive terms and are noted, but leaving them out of the release jar removes the question.
3. **Duplicate climate credit.** `EarthGenerator.credits()` appends `Climate: CHELSA ...` twice (lines 241 and 245, from the river merge). It is cosmetic and over-credits, but it reads like a mistake on the arrival screen. Engine-owned one-line fix.
4. **`recovery/` archive.** Removed from the repository tree on 2026-10-14, together with `unfinished/`, `historical/` and `review-evidence/`. It held 62 `javap` listings of Distant Horizons classes (LGPL-3.0) and its DH LGPL notice; both remain only in git history. Purging history too would need a history rewrite, which is JR's call.
5. **CHELSA courtesy (unchanged).** Not a license issue: tell the CHELSA team before a big launch, or mirror the five files we read.

## Data downloaded at runtime

### AWS Terrain Tiles (elevation)
- Code: `geography/.../globe/TerrariumTileSource`, `https://s3.amazonaws.com/elevation-tiles-prod/terrarium/`.
- Terms: free public dataset on the Registry of Open Data on AWS. Mixed sources, each with an attribution requirement listed in Tilezen's [attribution.md](https://github.com/tilezen/joerd/blob/master/docs/attribution.md). No restriction on commercial use or on games.
- Done: full attribution in the mods list (`credits` in `neoforge.mods.toml`), CREDITS.md, THIRD_PARTY_NOTICES.md and `TerrariumTileSource.ATTRIBUTION`. The arrival message carries the short form.

### ESA WorldCover 2021 v200 (land cover)
- Code: `WorldCoverSource`, `https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/`.
- Terms: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Commercial use allowed. Requires the attribution string and a note that the data were changed.
- Done: attribution in game, CREDITS.md and notices, with the changes described (classes mapped to biomes and blocks, built-up land replaced).

### Meta and WRI High Resolution Canopy Height Maps v2 (tree heights, build 70)
- Code: `CanopySource`, HTTP range reads from `https://dataforgood-fb-data.s3.amazonaws.com/forests/v2/global/dinov3_global_chm_v2_ml3_10m_p95/chm/`.
- Terms: [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), listed on the [Registry of Open Data on AWS](https://registry.opendata.aws/dataforgood-fb-forests/). Commercial use allowed. A large public bucket, not a volunteer host.
- Done: attribution in game, CREDITS.md and notices, with the changes described. New worlds only, pinned as `earth.canopy`.

### Rock, red ground and soil maps (bundled, build 70)
- Code: `EarthMaps`, three small PNGs in the jar (about 0.9 MB), baked by `minecraft/scripts/earthmaps.py`. Nothing is downloaded while the game runs.
- Rock: HydroATLAS v1.0 BasinATLAS level 12 `lit_cl_smj` ([CC BY 4.0](https://www.hydrosheds.org/hydroatlas)), which carries the Global Lithological Map class covering most of each sub-basin; gaps from GLiM's half-degree grid on PANGAEA ([CC BY 3.0](https://doi.org/10.1594/PANGAEA.788537)). The full-detail GLiM geodatabase states no license, so it is not used; using it would need the authors' permission.
- Red ground: NASA Blue Marble: Next Generation from NASA GIBS, public domain.
- Soil: ISRIC SoilGrids 2.0, 5 km aggregated organic carbon 0-5 cm ([CC BY 4.0](https://www.isric.org/explore/soilgrids/faq-soilgrids)).
- Done: all four credited in game, CREDITS.md and notices with the derived rasters noted. New worlds only, pinned as `earth.maps`.

### CHELSA V2.1 climatologies 1981-2010 (climate)
- Code: `ClimateSource`, HTTP range reads from `https://os.zhdk.cloud.switch.ch/chelsav2/GLOBAL/...`.
- Terms: [CC0 1.0](https://www.chelsa-climate.org/datasets/chelsa_climatologies) per the CHELSA site and EnviDat. No attribution required; citation requested, and we give it.
- Courtesy, not license: every player reads ranges from an academic object store. Before a big launch, either tell the CHELSA team (chelsa-climate.org) or mirror the five files we read (kg2, bio1, bio10, bio12 and the DEM) to our own storage, which CC0 allows.

### USGS 3DEP 1/3 arc-second (United States, PR #24 c1cbf0e)
- What: `UsgsElevation` fetches 3DEP 1/3 arc-second (about 10 m) GeoTIFF tiles from the USGS National Map staged products (`prd-tnm.s3.amazonaws.com`). It does this only for visited places inside the 1,450 1° cells pinned in `3dep-13-v1.txt`, caches them on disk, and blends them over the composite. Off with `-Dearthplatform.earth.3dep=false`. Canada's HRDEM is not used.
- Terms: USGS-authored data is a U.S. government work in the public domain, with no restriction on use or redistribution. USGS asks for credit ("courtesy of the U.S. Geological Survey") and that its name not imply endorsement. OK.
- The bundled cell list is our own index of which tiles exist, so it needs no credit beyond the above.
- Service: a public USGS/AWS host built for bulk download. No courtesy email needed.

### REMA v2.0 (Antarctica, PR #24)
- What: `RemaSource` reads REMA v2.0 mosaic tiles from the Polar Geospatial Center's `pgc-opendata-dems` bucket on the Registry of Open Data on AWS, only for Antarctic tiles a player visits, and caches them on disk. `RemaElevation` moves the heights from the WGS 84 ellipsoid to EGM96 and lays them over the composite. Off with `-Dearthplatform.earth.rema=false`. ArcticDEM is not used.
- Terms: the registry entry gives the license as CC BY 4.0 and points to [PGC's acknowledgement policy](https://www.pgc.umn.edu/guides/user-services/acknowledgement-policy/), checked 2026-10-13. That policy asks users to cite PGC and the dataset and to acknowledge NSF: "DEMs provided by the Byrd Polar and Climate Research Center and the Polar Geospatial Center under NSF-OPP awards 1043681, 1542736, 1543501, 1559691, 1810976, and 2129685." REMA is made from Maxar imagery, but PGC states an exception to the EOCL contract keeps REMA data publicly available, and the open-data release is what we use. OK.
- Credit: the elevation work's line plus the NSF acknowledgement, in the mods list, CREDITS.md and THIRD_PARTY_NOTICES.md. The Cryosphere 2019 paper is cited in CREDITS.md too.
- Bundled: `egm96-south.bin` (116,640 bytes), EGM96 geoid heights every half degree south of 50° S, sampled from NGA's EGM96 15' grid as PROJ distributes it. EGM96 is a U.S. government work in the public domain. Credited anyway.
- Service: an AWS-sponsored open-data bucket meant for public access. No courtesy email needed.

### EOX Sentinel-2 cloudless 2016 (ground colors) — mitigated
- Code (PR #4): `ImagerySource`, tiles from `https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/`, cached under `earthplatform/cache/s2cloudless-2016-v1`.
- What we know: EOX released the 2016 mosaic under CC BY 4.0 ("free to use for commercial and non-commercial purposes, as long as you provide proper attribution"); later years are CC BY-NC-SA 4.0. EOX's current license pages describe one EOxCloudless license for all years: non-commercial use unrestricted with attribution, commercial use only with a paid "EOX Commercial Attribution-RestrictedUse 1.2" license, and no sub-licensing or redistribution. They no longer state the 2016 terms separately, and they publish no usage terms for the hosted tile service.
- Decision (JR, 2026-10-13): imagery ships **off by default**. New worlds are made without it, so a normal install never contacts EOX unless the client map is separately opted in. Players opt in with the **Satellite imagery** toggle on the Customize screen or `satelliteImagery = true` in `earthplatform-common.toml` (PR #8); `-Dearthplatform.earth.imagery` still overrides both; worlds made that way pin `earth.imagery` and keep it. The install guide and FAQ describe the generation opt-in. The setup/travel globe also has an independent **Satellite** button, off on each map, which displays the same 2016 source and does not alter world settings.
- Attribution: PR #4 now uses EOX's current form, "EOxCloudless - https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016)", and so do the mods-list credits, CREDITS.md and the store draft.
- Optional follow-ups:
  1. Email EOX (cloudless.eox.at, contact or sales) describing the mod, the 2016 layer, the request volume and the caching, and ask for written OK. With it, imagery could be on by default.
  2. Make our own ground-color layer from Copernicus Sentinel-2 data (free and open) instead of EOX's mosaic. Larger job.
- If Modrinth or CurseForge creator rewards are switched on, opted-in players use EOX data in a mod that earns money; get EOX's OK before that.

## Bundled in the jar

- `assets/earthplatform/textures/globe/blue_marble.jpg` (PR #8): NASA Blue Marble Next Generation, downscaled. US government work, public domain; NASA asks for credit, which CREDITS.md, the notices and the mods list give. OK.
- `earthplatform/ecoregions.png` (660 KB) and `ecoregions.tsv` (PR #14): a 0.05 degree raster derived from RESOLVE Ecoregions 2017 (Dinerstein et al. 2017, *BioScience* 67(6):534-545), with the ecoregion names. CC BY 4.0 allows redistribution and changes with attribution and a note of changes; CREDITS.md, the notices and the mods list give both. OK.
- The older engine's test areas (Copernicus WorldDEM-30 crops of Everest, NOAA ETOPO 2022 and ESA WorldCover extracts, with their copied provenance documents) were left out of the jar in round 34 and removed from the repository with the rest of the older engine. The [GLO-30 license](../licenses/License-COPDEM-30.pdf) is kept for the streamed Copernicus DEM.
- No third-party libraries: Iris and Sodium are `compileOnly`, and nothing is shaded or jar-in-jar. The build no longer uses Distant Horizons at all.
- The logo (`earthplatform_logo.png`) is original pixel art.

## Coming data sources (checked 2026-10-13, credits drafted)

Paste each credit into CREDITS.md, THIRD_PARTY_NOTICES.md and the `credits` in `neoforge.mods.toml` when its PR lands. All three are data, separate from the LGPL-3.0 code license: the code license doesn't change their terms, and their terms don't restrict the code.

### Copernicus DEM GLO-30 ("Filling elevation holes", PR #22), credited
- Landed in PR #22. `CopernicusSource` range-reads GLO-30 from the AWS Open Data bucket, caches it on disk, and fills fjords and datum-offset ground. Off with `-Dearthplatform.earth.copernicus=false`. The credit below is now in CREDITS.md, THIRD_PARTY_NOTICES.md and the mods list.
- Terms: the [Copernicus WorldDEM-30 license](../licenses/License-COPDEM-30.pdf) (Art. 4) allows reproduction, distribution, communication to the public, and adaptation and combination with other data, free of charge and for any purpose. OK, whether tiles are streamed at runtime or a derived fill is bundled.
- Obligations (Art. 6): give the "produced using" notice for adapted data; add the liability sentence in a notice covering the distribution; don't suggest Copernicus endorses the mod; and bind anyone we let redistribute to the same duties, which the notice in the jar and CREDITS.md does. The bundled crop's credit now carries the liability sentence too (it was missing).
- GLO-30 Public leaves out a few tiles (Armenia and Azerbaijan); those areas keep the other elevation sources.
- Credit line:
  > Elevation fill: produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30.

### JRC Global Surface Water ("Real river channels", PR #19), credited
- Terms ([data access page](https://global-surface-water.appspot.com/download)): produced under the Copernicus Programme and "provided free of charge, without restriction of use". Products that use it must acknowledge it and cite the dataset and the Nature paper; maps showing it should say "Source: EC JRC/Google". Redistributing a derived river mask inside the jar and under an open license is fine. OK.
- Credit line:
  > Surface water: JRC Global Surface Water, Source: EC JRC/Google. Pekel, J.-F., Cottam, A., Gorelick, N., Belward, A.S. (2016). High-resolution mapping of global surface water and its long-term changes. Nature 540, 418-422, doi:10.1038/nature20584. Produced under the Copernicus Programme.
- PR #19 streams the v1.4 occurrence layer at runtime (`SurfaceWaterSource`, Google Cloud Storage); nothing is bundled. Credit added to CREDITS.md, THIRD_PARTY_NOTICES.md and the mods list with the Copernicus no-liability sentence, which the Copernicus data policy asks for on any Copernicus product.

### Hand-traced water at famous falls (PR #16, `KnownWater`)
- **Resolved 2026-10-13: removed.** PR #16 first re-derived the points from OpenStreetMap (e95ba96), then deleted `KnownWater` entirely (3e297c3): the falls now come from general rules over Terrarium elevation and ESA WorldCover. The falls use no OSM data. The separate Cities & Roads option has its own attribution. History below.
- What: about 70 latitude/longitude points with widths, for Victoria Falls' gorges, the Niagara gorge and the river above the Horseshoe Falls, the Welland River and Skógafoss, "traced from satellite imagery". Water levels come from our elevation tiles.
- Risk depends on the imagery:
  - EOX `s2cloudless_3857` (the 2016 mosaic, what our imagery client uses): released CC BY 4.0. OK with an EOX credit that is not marked optional.
  - EOX s2cloudless 2018 and later: CC BY-NC-SA 4.0. Not OK: the non-commercial clause conflicts with Modrinth and CurseForge rewards and with letting anyone reuse the mod.
  - Google, Bing, Esri, Mapbox and similar basemaps: their terms forbid tracing features. Not OK; re-trace.
- A few dozen points describing where a river runs are close to bare facts, so the legal risk is small, but a clean, credited source removes it. Clean sources, in order:
  1. OpenStreetMap waterway lines and water outlines: ODbL. A few dozen points is an insubstantial extract; credit "© OpenStreetMap contributors, ODbL" in CREDITS.md and the mods list. A large extract would make the derived data ODbL too, which is fine for data but must be stated.
  2. JRC Global Surface Water: free without restriction, but 30 m pixels may not show 60 m gorges.
- Ask: each Course and Pool carries a one-line source comment (an OSM way id or "EOX s2cloudless 2016"). Asked the Grand Canyon work 2026-10-13.

### HydroRIVERS (HydroSHEDS), not recommended
- Terms: "freely available for scientific, educational and commercial use", but under the HydroSHEDS v1 License Agreement ([technical documentation, Appendix A](https://data.hydrosheds.org/file/technical-documentation/HydroSHEDS_TechDoc_v1_4.pdf)). That agreement lets us distribute the data only built into a derivative product, to end users bound by a written end-user license "at least as protective" as WWF's, never as a stand-alone dataset. It also forbids reverse engineering, obliges us to protect the data against unauthorised copying, and asks us to indemnify WWF.
- That doesn't fit Earth Platform: the mod and its source are open under the LGPL, anyone may copy and redistribute the jar, and Modrinth and CurseForge offer no end-user license step. A river mask derived from HydroRIVERS would still contain the licensed data. Downloading it at runtime doesn't help either: the global file is 618 MB and each player would have to accept WWF's license.
- Recommendation: build river channels from JRC Global Surface Water. If HydroRIVERS is ever needed, use it only offline as a check during development, with nothing derived from it shipped, or ask WWF (hydrosheds.org) for written permission first.
- Required wording if it were used (Exhibit B): "This product Earth Platform incorporates data from the HydroSHEDS version 1 database which is © World Wildlife Fund, Inc. (2006-2022) and has been used herein under license. WWF has not evaluated the data as altered and incorporated within Earth Platform, and therefore gives no warranty regarding its accuracy, completeness, currency or suitability for any particular purpose. Portions of the HydroSHEDS v1 database incorporate data which are the intellectual property rights of © USGS (2006-2008), NASA (2000-2005), ESRI (1992-1998), CIAT (2004-2006), UNEP-WCMC (1993), WWF (2004), Commonwealth of Australia (2007), and Her Royal Majesty and the British Crown and are used under license. The HydroSHEDS v1 database and more information are available at https://www.hydrosheds.org." Citation: Lehner, B., Grill, G. (2013), Hydrological Processes 27(15): 2171-2186.

## Shader pack

- Photon v1.3b, © 2021-2025 Benjamin Stott (SixthSurge), [Photon Shaders License Agreement](https://github.com/sixthsurge/photon/blob/main/LICENSE). The mod reads the player's own copy at runtime (its Voxy code) and ships none of it. OK.
- Decision (JR, 2026-10-13): Earth Platform must work with stock, unmodified Photon, and no modified pack is distributed. The Mac test copy (`photon_v1.3b_mac.zip`) was a derivative made for testing only; it stays out of every release, store page and download. The shader work made the mod itself handle the Mac's limits.
- How Macs run stock Photon (PR #3, `PhotonCompat`): on a driver without compute shaders or with 16 texture units, the mod copies the player's own Photon into `<game dir>/earthplatform/photon-compat/`, applies a few edits (regex replacements, one pass moved, one new fragment pass), and Iris loads the copy. The installed zip is untouched and nothing is uploaded or shared.
- License check (Photon Shaders License Agreement):
  - "Modify Photon Shaders for personal use": the adapted copy is made on the player's machine from their own download, for their own play, and never redistributed. OK.
  - "You may not redistribute Photon Shaders or derivative works on platforms that provide direct or indirect monetary compensation to creators (e.g. Modrinth, CurseForge) without my explicit written permission": the mod jar must therefore contain no Photon text. The regex edits quote only single lines to find them, which is fine. **Resolved at PR #3 5d8f139:** at 183fe4b, `PhotonCompat.SKY_SH_FRAGMENT` embedded Photon's uniform declarations and include list from `program/d4a_generate_sky_sh.csh` and ported its algorithm. Now the pass's uniform and `#include` lines are read from the player's own `d4a_generate_sky_sh.csh` at adapt time, and `main()` is new code (a 16x16 equal-solid-angle grid). A token-run comparison against Photon's file finds only trivial shared runs (`#include "/include/global.glsl"`, `vec3(0.0, 1.0, 0.0)`). Re-check this if `PhotonCompat` gains any new embedded shader text.
  - Courtesy: tell SixthSurge before release, and offer the Mac support upstream.
- The old Mac test copy (`photon_v1.3b_mac.zip`) stays out of every release.

## Companion mods

- Sodium 0.8.12-beta.1 (PolyForm Shield 1.0.0) and Iris 1.8.14-beta.1 (LGPL-3.0): players install them; we only compile against them and mix into Iris at runtime. OK.
- Iris and Sodium ranges were widened to `[1.8.14-beta.1+mc1.21.1,1.9)` and `[0.8.12-beta.1+mc1.21.1,0.9)`, so players can keep newer 1.8 and 0.8 builds.
- Distant Horizons (LGPL-3.0): the old engine's backend for it is removed (round 34), and `neoforge.mods.toml` no longer names it, so any version can be installed alongside. In Earth worlds a small client hook pauses it through its public API, reached by reflection; nothing of DH is compiled against or bundled.

## Name and trademarks

- "Minecraft Earth" was Mojang's own augmented-reality game (2019-2021), and Mojang's usage guidelines don't allow "Minecraft" in a mod's name. The public name is **Earth Platform** (JR, 2026-10-13), used on Modrinth, CurseForge and GitHub.
- PR #8's offline hint (`earthplatform.arrival.unreachable.hint`) said "Minecraft Earth"; fixed in 179686a.
- Check the chosen name against existing mods: Terra (PolyhedralDev) and Terra++ (Build the Earth) already exist.
- Every page carries "Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft."
- Screenshots of the game are fine to publish. Don't use the Minecraft logo or the end-poem screenshot on store pages.

## Mod license

JR chose **LGPL-3.0-only** (2026-10-13). `mod_license=LGPL-3.0-only`; `LICENSE` is the LGPL-3.0 text and `COPYING` the GPL-3.0 text, and the jar carries both in `META-INF/earthplatform-LICENSE.txt` (LGPL section 4). It is compatible with everything the mod uses: no third-party code is bundled, Iris is LGPL-3.0 itself, and the data licenses (CC BY 4.0, CC0, the Copernicus license) are separate from the code license and keep their own credits. Earlier engine notices that said All Rights Reserved (PLAYER-NOTICES.md) were updated.

## Originality check

JR asked (2026-10-13) that no code be taken from other projects, and that Voxy and Distant Horizons get full credit for what they inspired.

**Method.** Every Java and GLSL file on the cubic engine branch and on every feature branch (PRs #3 to #8, the caves branch and the integration branch) was compared, after stripping comments, imports and whitespace, against the source of:
Voxy, Distant Horizons (core and mod), Iris, Sodium, Photon's shaders, Cubic Chunks 1 and 2, Terrarium, Terra++, Terra 1:1, and Minecraft 1.21.1 itself (NeoForge sources).
Two passes looked for shared runs: 30 identical tokens in a row (copied code), and 60 tokens with every name and number replaced (copied code with renamed variables). A narrower pass at 14 tokens covered the cubic engine, far terrain and Earth packages.

**Findings.**
- No copied implementation from any of these projects.
- Matches that are not copying: Java and mixin-plugin boilerplate that every NeoForge mod has; Minecraft API calls and lists of vanilla block names; enum and switch layouts forced by Iris's own types.
- Voxy's shader-pack interface (the `VoxyFragmentParameters` struct and the `voxy_emitFragment` call in `FarShaders`) is declared the way Voxy declares it, because shader packs are written against those exact names. This is an interface for compatibility, like a header file, and Voxy is credited for it.
- PR #3 at 07da7f0 also hands far depth to packs through Voxy's hook (the `VOXY` define, samplers `vxDepthTexOpaque`/`vxDepthTexTrans`, uniforms `vxProj`, `vxProjInv`, `vxProjPrev`, `vxRenderDistance`). The names come from what Photon's shaders read. Re-scanned `FarLod`, `FarLodIris`, `FarShaders` and the three Iris mixins against Voxy, Iris and Sodium: the only shared runs are imports and the Iris method signature that any mixin into `IrisSamplers.addRenderTargetSamplers` must repeat. No copied code.
- One small helper was changed for peace of mind: in `FarIrisUniforms` (PR #3), the switch that turned Iris uniform types into GLSL type names read the same as the matching Voxy helper. It is now a one-line string rule of our own (`FarIrisUniforms.java:76-78`), so no Voxy text remains.
- The older 039 engine's archives (`recovery/`, `unfinished/`, `historical/`) were not scanned and are no longer in the repository tree. Its Distant Horizons backend was removed in round 34.
- Comments in the far terrain code already say where each idea came from ("the way Voxy keeps it", "as Distant Horizons keeps exact heights").

**Credits.** The full thanks to Voxy and Distant Horizons is in [CREDITS.md](../../CREDITS.md#distant-terrain-thank-you-voxy-and-distant-horizons), the in-game Mods screen, the README and the store page draft. All of them say we would have used Voxy and Distant Horizons directly, but neither works with a cubic-chunks world.
