# Earth Platform build 98 issue plan

This covers the 30 open reports and one open pull request reviewed on December 14, 2026. The build targets Minecraft 1.21.1 on NeoForge and Fabric. An item marked **partial** still has an open acceptance test. Keep those reports open for the remaining work. The release notes list only what the candidate implements.

## Release order

1. Include [#406](https://github.com/pirut/earth-platform/pull/406) by pirut, through `60c799d3`. The integration branch contains those commits, including the port from [Chunks3 #208](https://github.com/pirut/mc-mods/pull/208). There were no contributor PRs to evaluate. The subsequent Chunks3 commit `02cbc8c8` only adds a cloud-free control to its playtest and documentation. Refresh the list before merging the build.
2. Validate fresh-world terrain and saved-world compatibility. Fly the same route on both loaders, with shaders off and stock Photon on. Compare the globe, zoom, transitions from distant terrain to cubes, slopes and lake surfaces. Check snow edges at 4 and 8 blocks, when the fine drift pattern fades out, and compare low icefalls with high glacier tongues. Recheck the cloud-obscured optional patch from the shared engine run. Record GPU, versions and camera positions with the images.
3. Triage launch and rendering failures before publication. Keep mod-specific or hardware-only reports open where the original combination is unavailable. Fix shared renderer and storage issues in Chunks3 first. Keep 1.20.1 fixes on their own release line.

## Generator comparisons

[Flight mesh diagram](images/98/flight.png) · [Lake profile and samples](images/98/lakes.png) · [Matterhorn](images/98/matterhorn.png) · [Aoraki / Mount Cook](images/98/aoraki.png) · [Mount Rainier](images/98/rainier.png)

The mountain images are offline projections of generated height and top-block samples with simplified material colours. The comparisons use seed 1234, level 3, a grid from −1,600 through +1,600 blocks at 8-block intervals, and the same camera and lighting in each pair. The earlier view uses the build 97 pins with the flight changes present. The new view uses build 98 pins. At Aoraki (−43.595, 170.1418), all 160,801 heights were identical. At the Matterhorn the highest grid point rose from 4,349 m to 4,476 m. Sources include [swissALTI3D and swissALTIRegio](../../CREDITS.md#switzerland-and-liechtenstein-elevation) © swisstopo.

At Mount Rainier (46.8523, −121.7603), 94,299 of 160,801 ground samples changed at 8-block spacing. The largest difference was 33 m. The highest point in the grid rose from 4,390 m to 4,392 m. These differences measure a change in the generated landscape. An independent survey is needed to measure accuracy. The Washington foothills report remains open.

In a separate 512-block square summit scan, moving from level 3 to 4 shifted the maximum 112 blocks west and down 128 m when the fine survey gave way to the global composite. Reading the regional model at distance kept the sampled maximum at the same position and reduced the drop to 5 m. At levels 5 and 6 the sampled peaks were 4,465 m and 4,442 m. Coarser samples can still choose a different point on the ridge.

The national index covers 43,650 one-kilometre squares. New worlds fetch only the visited tiles. The regional mosaic uses the June 2026 edition. If the provider replaces it at the same URL, retain cached data and use the composite for new ranges without saving that fallback as a survey tile. Check the published edition before pinning its replacement. Preserve the prior edition on a range-capable mirror if available. Recheck the ETag, release credits, overview spacings and cross-level scan when updating the source.

The regional mosaic has no 20 m overview. One cold Matterhorn tile at zoom 12 cached 3.41 MB at the selected 10 m spacing and 1.11 MB in a 40 m trial. Zoom 13 cached 1.86 MB at 10 m. These are single-tile cache sizes. The 10 m reading preserves detail for the roughly 26 m zoom-12 grid used to judge slopes and water. Track transfer cost during the flight test.

## Mountain detail and water

| Report | Candidate status and next acceptance test |
| --- | --- |
| #377 · Matterhorn and Washington hills | **Partial.** New worlds use swissALTI3D, finer 3DEP and HRDEM readings, and slope-aware rock, snow and ice. The US change improves zooms 14 and 13 (20 to 10 m and 40 to 20 m). At 1 m per block, levels 0–2 already read 10 m data. Test [1 m USGS lidar](https://data.usgs.gov/datacatalog/data/USGS%3A77ae0551-c61e-4979-aedd-d797abdcde0e) for those nearby hills. Check seams between projects, convert from the project UTM zone and account for NAVD88 heights before blending. Compare fresh and existing worlds at 45.9763, 7.6586, Mount Rainier and a low Cascade foothill. Check the crest from both sides across the detail transition. Request the exact Washington hillside if the difference persists. |
| #382 · Canadian Rockies | **Partial.** The new lake rule removes interior depressions when independent water samples agree. In matching 129 × 129 grids at Moraine (51.32241, −116.18658) and Bow (51.67848, −116.46307), adjacent water steps over four blocks fell from 609 to 586 and 91 to 89. The 200-block-wide canyon regression retains its low banks. A 16-block step remains at the deliberately abrupt 20 m drop in the synthetic shoreline. Inspect the remaining jumps and 141 mapped-water samples that generated dry at Moraine. Distinguish steep shadows and genuine shore from holes before extending the rule. Retest wings of the lake at near and distant levels on Fabric. |
| #329 · Stepped water | **Partial.** Retain the earlier pit correction in #353 and the new lake regression. Obtain a location for the remaining terraces and trace shore heights through water cells. A still basin should share one level while real drops survive. |
| #400 · Rivers, coasts, trees and volcanoes | **Partial.** See the work packages below. The isolated-lake rule does not join river reaches or change sea level. |
| #396 · Southern Finland | Get a Helsinki-area river bend and lake pin. Compare water masks, canopy and ground with Finland’s terrain model. A connected reach should descend smoothly, with trees confined to dry banks. |
| #395 · Reykjavík | At 64.14586, −21.91750 a sampled grid had 6,428 sea-level water points and one at Y 53. Trace that outlier, then compare the downtown land mask, roofs and cliff correction against a bare-earth reference. Keep the harbour open without inland pits. |
| #373 · Sydney CBD | Extend TownWaterClimbTest and the earlier #368 and #376 corrections at −33.86253, 151.20756. Separate radar rooftop peaks from genuinely elevated ground. Check tower shadows, quay height and the connected harbour across cube boundaries. |
| #285 · Reported wall | Rebuild the flight path around 40.43006, −110.49298 using the coordinates in the report. Scan across survey and tile boundaries in both directions. Compare with the older build and capture heading, seed and distance if the wall returns. A coarse height scan cannot rule out a mesh defect. |
| #286 · Narrow spires | Evaluate permitted ground models for Saxon Switzerland and the Czech border, then measure crest spacing against the source. For Zhangjiajie, compare tower widths and valleys against an independent survey before changing Towers. Keep the two landscapes as separate regressions. |
| #281 · Fjaðrárgljúfur | At 63.7761, −18.1753 the grid found water but cannot establish canyon width. Compare cross-sections against an Icelandic terrain model. Require separated rims, a recessed floor and a continuous river. |
| #280 · Skógafoss | Trace the stream above the lip through Drainage and RiverMap. Test that the upstream channel meets the drop and downstream pool, with no trees on the wet bed. |
| #284 · Seljalandsfoss | Sample 63.6156, −19.9889 at block scale from source to pool. Restore a missing feeder before attempting an undercut. The single-height surface cannot describe the recess behind the waterfall. Test a separate volumetric pass for that feature. |
| #338 · Natural features | Retest Lake Natron coverage and colour, Uyuni salt and the existing find command. Check bathymetric resolution before adding Blue Hole depth or reef islands. Verify Fly Ranch near block −13259628, 1295, −4982729 against geothermal data. Compare mineshaft grades with vanilla. Keep sculpted monuments such as Mount Rushmore out of automatic topography. |

### #400 work packages

- Compare near and distant water at Merimbula Lake. Trace both banks at Ellenborough Falls, the Wairau River near Blenheim and 24.39465, 121.56806 in Taiwan. The Taiwan scan found five mapped-water samples generated dry. Test connected reaches, genuine falls and cuts across tile boundaries independently. On plains, fill isolated one-block pits only where the surrounding grade agrees.
- Derive beach material and width from tidal exposure, slope and cover. Compare Marakei atoll and Miramar Beach in Goa. Preserve emergent reef crests. Trace square transitions on the Netherlands coast to the contributing tile or mask.
- Retest the earlier Kīlauea fix, then isolate the Shōwa crater spike in the Japanese GSI source and compare with neighbours before rejecting isolated outliers.
- Use ecoregion and canopy data to distinguish eucalyptus and Gondwana rainforest from other Australian and New Zealand forests. Prototype an opt-in natural-cover setting for Tokyo and New York, pin it per world, and confirm the default city and water masks remain stable.

## Compatibility and rendering

| Report | Investigation and acceptance test |
| --- | --- |
| #405 · Invisible Physics Mod snow | On Windows Fabric 1.21.1 at 35.8825, 76.5133 test Physics Mod off/on with Iris 1.8.14 beta, Sodium 0.8.15 and Photon 1.4 off/on. Compare snow layers, full blocks and the physics mesh in an ordinary and an Earth world. Isolate the missing draw pass before enabling any compatibility hook. |
| #397 · Deep Seas | At −0.55609, 166.92747, hold a dry sealed hull stationary, then rotate it through the waterline. Compare SableWaterOcclusion with the far-water pass. Water should stay outside the hull without changing the existing buoyancy fix. |
| #370 · Physics Mod oceans | Test above and below the waterline with Physics Mod Pro alone. Add Create, High Seas and Atmospherics one at a time. Check near and distant water joins and submerged fog. Keep this distinct from hull masking. |
| #390 · Photon white panels | On Apple hardware compare shaders off and stock Photon v1.3b at the Matterhorn (Y 4390, yaw 0° and 270°) and Half Dome (Y 2700, yaw 180°). Capture cloud depth and sky passes. Verify a full turn without a white wall, with no pack edits. |
| #374 · Bliss | Separate the contraption flicker that also occurs outside Earth from the newer shader compilation report. Save the failing shader and driver log, check FarGpu’s GLSL choice and FarShaders pack integration with and without Distant Horizons. Require a clean compile and stable shadows while moving. |
| #290 · AMD native crash | Retest Portland (45.4497, −122.8057) with satellite imagery off and on, preserving the prepass change from #294. Collect driver version and the JVM crash log if it recurs. Repeat travel and restart on the affected AMD driver. |
| #271 · Norway generation | The base generator completed a terrain scan at 64.3168, 10.8576. Repeat with the reported Biomes O’ Plenty version and tree features active. Require complete cube generation with no tree-placement exceptions. |
| #341 · Embeddium | The optional-hook fix is on the 1.20.1 branch in #362. Build and launch Forge 47.4.29 with Embeddium present and absent, then release that branch separately from 1.21.1. |
| #311 · Grassier Grass | Test a Fabric adapter that reads loaded cubic sections for blade placement and invalidates on edits. Require blades and particles with Iris disabled and enabled. Avoid forcing extra chunk loads. |
| #264 · Downhill gap | Replay −53.09535, 73.62567 during arrival and after loading, varying pitch and render distance. Capture the near/far handoff with #406 and check each edge for uncovered pixels. Earlier testing did not reproduce the gap. |
| #235 · Moving textures | At 36.09763, −112.09669 compare stationary surface marks with vanilla block cracks as the camera moves. Separate each third-party effect, then isolate world-coordinate rounding in the responsible renderer. Verify camera-relative rendering at both the origin and large coordinates. |

## Enhancements and dependencies

| Report | Implementation and acceptance test |
| --- | --- |
| #391 · Distant detail | **Partial in #406.** Zoom, smooth faces and scheduling improve. In Chunks3, persist visited column meshes with edit invalidation, then add textured and non-cube model fallbacks. Revisit a village after restart and verify edited structures survive every transition. |
| #380 · Dynamic Trees | Prototype optional species lookup and growth for one temperate tree. Test sapling growth, harvesting, unloaded neighbours, saved worlds and the same seed with the dependency absent. Expand to modded species after that passes. |
| #357 · Wood and foliage | Extend ModdedBiomes mappings for Biomes O’ Plenty, Regions Unexplored and Oh The Biomes We’ve Gone. Resolve log, leaves and sapling together. Test individual mods, combinations and vanilla fallback. |
| #350 · Treeline | Combine existing canopy height and land cover at forest edges. Compare a transect across a treeline, open meadow and permanent snow. Keep isolated real stands and exclude tree spill onto ice. |
| #343 · Meadows and farms | Compare clearings narrower than 50 m with the canopy filter disabled and enabled. Improve cropland colour and soil without generating cultivated fields by default. Test adjacent natural rocky plains. |
| #358 · Minecraft 26.3 | Deferred under the project’s current compatibility decision. Before a port, prototype the Vulkan renderer in Chunks3, check Mac, Iris and Sodium support, and compare a fixed flight with stock shaders. Preserve the supported release lines. |

## Survey selection for future regions

Prefer a dated bare-earth model with verifiable coverage, vertical reference, permission to redistribute, and range reads. Check source age and artefacts alongside grid spacing. Where it is absent, keep the existing composite and apply surface detail without changing measured heights. Compare one mountain, one flat area and a survey boundary. Record bytes fetched, first arrival, offline replay and visible differences across terrain levels before enabling a new source.

Next candidates include [LINZ 1 m lidar](https://www.linz.govt.nz/products-services/data/types-linz-data/elevation-data/access-elevation-data) for #400 and [Finland’s 2 m elevation model](https://www.maanmittauslaitos.fi/en/maps-and-spatial-data/datasets-and-interfaces/product-descriptions/elevation-model-2-m) for #396. Check coverage, redistribution and unauthenticated access before adopting either. Compare [USGS 3DEP products](https://www.usgs.gov/3d-elevation-program/about-3dep-products-services) against the current pinned 1/3 arc-second source where finer US coverage exists. Retain [Copernicus GLO-30](https://dataspace.copernicus.eu/explore-data/data-collections/copernicus-contributing-missions/collections-description/COP-DEM) as a fill source. It under-resolved the Matterhorn in direct tests.

### Washington source test

[Compare the original survey with simulated 10 m and 30 m readings](images/98/pierce.png). A range read of [USGS Pierce County tile x56y522](https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1m/Projects/WA_PierceCounty_2020_A20/TIFF/USGS_1M_10_x56y522_WA_PierceCounty_2020_A20.tif) confirmed 1 m Float32 terrain in NAD83 / UTM 10N. The file uses LZW with predictor 3, 256-pixel blocks, a −999999 missing value and overviews to 32 m. This is a test location (47.08536, −122.14373), separate from the reported hillside.

For a repeatable trial, read 990 × 990 pixels from column and row 4505, average into 10 or 30 m cells and reconstruct at pixel centres with cubic B-splines using nearest edge extension. Compare the central 900 × 900 pixels against the withheld original. A second pass adds 35% of the difference from a Gaussian blur (sigma half a source cell) and clamps the result to the surrounding 3 × 3 coarse cells. Mean absolute error fell from 0.191 to 0.169 m for 10 m cells and from 0.757 to 0.688 m for 30 m cells. This single source experiment does not measure error in the current generator. Keep inferred heights out of the build until drainage, shorelines, boundary continuity and independent landscapes pass.

### Scaling the mountain work to all terrain

1. **Map the gaps.** For each source, record the survey date, actual measured spacing, surface type, vertical datum, coverage mask, license and supported overview levels. Expose the active source and overview in terrain diagnostics. Distinguish a missing survey from a sparse or blurry source. Reproduce Washington foothills, a glacier, a forested valley, a flat floodplain, a desert and an atoll before selecting the next data layer.
2. **Choose detail by ground footprint.** Prefer the newest reliable bare-earth survey that fits a voxel and verify it against ground controls. Blend across coverage edges, including diagonal neighbours. Align vertical datums and compare both sides of every source boundary. For distance, build or select overviews from the same survey. Track crest position and height at levels 0–6, not just the summit at ground level.
3. **Give each landscape its own visual cues.** Keep the source heights in a reference pass. At low resolution, use slope, aspect, drainage and local relief to draw broad exposed ribs and talus, weathered valley floors, and finer material variation near the player. Use canopy density and moisture to separate meadows and wooded hills. At the shore use exposure and substrate to vary beach material. Fade details smaller than the visible voxel. Compare matched cameras at three distances.
4. **Test any inferred relief separately.** Downsample high-quality survey areas to 30 m, apply a proposed refinement, then compare the result to the withheld original. Measure height error, ridge displacement and stream continuity. Keep refinements deterministic, bounded by the local height range and disabled on mapped water, shorelines, flat land and surveyed ground. Reject a rule if it moves drainage, adds a false summit or makes profile errors worse. Version the setting before enabling it in a world.
5. **Check the cost.** Test cold arrival and a cached return, then fly the same route at normal and high speed. Record bytes, peak memory, missing tiles and frame stalls. Check offline replay and saved-world fingerprints. Publish matched views, including a failure case, with the proposed source change.
