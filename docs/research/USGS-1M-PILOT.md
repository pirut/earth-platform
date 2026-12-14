# USGS 1 m Earth data pilot

Status: **experimental offline only**, December 14, 2026. There is no Java layer,
world pin, default flag or game binding. This change does not alter generation.
Code is original and LGPL-3.0-only. Chunks3: n/a; Earth data research only.

The pilot preserves 1,000 × 1,000 native one-metre cells from the real USGS
`WA_PierceCounty_2020_A20` project. It does not resample them into a 256 px z15
tile. At the site's latitude a z15 Mercator pixel spans about 3.25 metres; simply
inserting this source into the current elevation tile path would lose detail.

## Source and coordinate contract

- Source tile: `USGS_1M_10_x56y522_WA_PierceCounty_2020_A20.tif`.
- [Project metadata](https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1m/Projects/WA_PierceCounty_2020_A20/metadata/USGS_1M_10_x56y522_WA_PierceCounty_2020_A20.xml): published June 13, 2021; collection April 10–June 4, 2020. The object was republished February 14, 2026. Project names and ETags alone are not immutable editions.
- Metadata explicitly identifies bare-ground lidar, public-domain status,
  NAD83 UTM zone 10N and NAVD88 elevations in metres. The TIFF agrees with
  `EPSG:26910`, one-metre cells, 10,012 × 10,012 dimensions and nodata -999999.
- Snapshot window: source row 4500, column 4500, width and height 1000. No
  overview, scaling, elevation offset, geoid correction or synthetic detail.
- Authoritative coverage: west `564493.9999883187`, south `5214506.000049265`,
  east `565493.9999883187`, north `5215506.000049265` in EPSG:26910 metres.
  Centre: latitude `47.08536342053369`, longitude `-122.14373648604386`.
- The acquired rectangle is the **only** coverage offered by the sampler. The
  source's larger footprint and the project's name do not imply cached coverage.
  Cell membership is west inclusive/east exclusive, south exclusive/north
  inclusive, following the TIFF's north-origin row convention.
- NAVD88 is retained. It is not relabelled EGM96, WGS84 ellipsoidal height or
  sea zero. No coast, ocean or cross-datum compositing is implemented here.

The USGS metadata says adjacent collection projects need not be seamless.
The snapshot has no boundary blend: outside coverage it returns `None`, and
inside coverage missing or corrupt data raises `MissingTerrainError`. A future
Earth adapter must distinguish those outcomes, defer generation on an interior
failure and never save a fallback cube for covered missing terrain.

## Data identity and bounded reads

`tools/lidar/piercecounty-range-pins.json` freezes the exact byte ranges and
SHA-256 hashes observed during qualification, plus the metadata SHA-256. The
acquirer checks the shipped pins by default; the comparator also enforces
`baseline-range-pins.json` for the consumed 10 m source bytes. An unknown requested range fails
before transfer; changed bytes, changed metadata, wrong Content-Range, whole-file
HTTP 200, truncated responses and an exhausted budget fail the acquisition.
The decoded native array and canonical snapshot manifest each have a SHA-256.
These are content pins for this window, **not** a hash of the whole 340 MiB TIFF.
An altered source outside the consumed ranges does not affect this window.

Each DEM reader has a cumulative 8 MiB response-body budget, a 20-second source
socket timeout and no retries. Metadata has a separate 128 KiB cap. Raster
windows are limited to 2048 × 2048 cells before decoding. A spawned loopback
bridge keeps GDAL's TIFF decoder behind the bounded range reader. Using a thread
in the same interpreter deadlocked when GDAL held Python's interpreter lock
while scanning mask directories; the separate process is intentional.

The cache directory includes the schema/data ID and native-array SHA-256 prefix.
`Snapshot` requires the full manifest SHA-256 supplied by its caller and verifies
the full array SHA-256 before use. It rejects unsupported IDs, CRS, units,
vertical datum, resolution, missing credits declarations, invalid dimensions,
nodata, non-finite values and implausible heights. There is no network fallback.
The native UTM window reader and coverage-aware snapshot format can be reused
for other reviewed NAD83 / UTM zone 10N windows. Other zones and datums are
intentionally unsupported until their coordinate contracts are added and tested.

## Measured comparison

This is a comparison of source inputs, **not the complete build 98 terrain
pipeline**, a game screenshot or an independent survey accuracy check.

The baseline is the actual pinned 1/3 arc-second DEM Earth lists for `n48w123`:
`USGS_13_n48w123_20240327.tif`, from the historical USGS path. Its native 104 × 149
window is sampled bilinearly at the 1 m UTM cell centres using a NAD83 transform,
matching the source interpolation used by `FloatCogs`. Both inputs are NAVD88
metres. The complete game's Mercator resampling, bare-earth processing,
hydrology and block rounding are not reproduced. Source editions may differ.

| Measurement, same 1 km square | Result |
| --- | ---: |
| 1 m cold DEM response bytes | 4,847,746 (4.623 MiB) |
| 1 m metadata bytes, additional | 12,113 |
| Whole 1 m source TIFF size | 356,333,698 bytes (339.826 MiB) |
| First cold 1 m read | 6.670 s |
| Second cold read, range pins enforced | 7.324 s, identical array and manifest |
| Baseline 10 m cold response bytes | 1,687,552 (1.609 MiB) |
| Baseline 10 m cold read | 2.778 s |
| Offline cache reopen, hash, validate, first sample | 2.358 ms |
| Warm sample median batch mean | 0.285 microseconds |
| Warm sample p95 batch mean | 1.679 microseconds |
| Offline sampling network response bytes | 0; network API blocked during check |
| Whole comparison process peak RSS, macOS | 214,761,472 bytes (204.812 MiB) |
| Absolute height difference, mean / p95 | 0.521 m / 1.603 m |
| Difference RMSE / max | 0.739 m / 4.616 m |
| Mean signed baseline minus 1 m | +0.091 m |
| Native 1 m height range | 106.170–236.665 m NAVD88 |
| RMS local slope, baseline / 1 m | 0.299 / 0.346 m per m |

The native data retains small gullies, banks and slope breaks visible in matched
hillshades; its RMS local slope is about 16% higher over this window. Extra local
variation alone does not establish accuracy. Warm timings use 20 batches of
10,000 native cell lookups; the p95 is across batch averages, not individual
lookup latency. Memory covers the Python comparison process, including source
arrays and image generation, rather than incremental game memory.

Native height SHA-256:
`2b5e09aca421e3d5475e88af23a3ca10839c9df58e4c423af9216ca4546eee74`.

Snapshot manifest SHA-256:
`3ee04dbae9ca6e65e2059e8fa33260311e890d8b699a99389ec9547e25d77dcb`.

## Reproduce without Gradle or the game

Tested with Python 3.12, NumPy 2.5.5, rasterio 1.5.2 / GDAL 3.12.2, pyproj 3.8.0
and Pillow 13.0.0. No Vercel environment or authenticated service is involved.
Different GDAL versions can request different ranges; an unpinned request must
fail and requires a separately reviewed pin edition, not silently broaden access.

```sh
python tools/lidar/test_pilot.py
python tools/lidar/acquire.py --enroll-offline-earth-pilot --output /tmp/earth-1m-pilot
python tools/lidar/compare.py --acquisition /tmp/earth-1m-pilot/acquire.json --output /tmp/earth-1m-comparison --fetch-pinned-baseline
```

Only acquisition and baseline comparison use the network, and their flags are
explicit. `Snapshot` also requires `enabled=True`, `world='earth'` and the caller's
manifest SHA-256. A disabled or non-Earth caller is rejected. The test suite
covers fault handling, cache recovery, SHA pins, half-open boundaries, bilinear
sampling and offline reads. It does not run Gradle or a loader.

## Runtime promotion remains blocked

The source fits the offline 8 MiB budget, but costs 2.87 times the baseline's
cold bytes in this probe. The cold acquisition is seconds, not an acceptable
synchronous render-thread wait. No frame pacing, generation p95, incremental
memory, paired-loader screenshots, edge seams or full-route cumulative budget
has been measured. Do not promote this pilot into world generation based on
these results.

The hillshade also exposes roadbeds and other modified ground left in a
bare-earth DEM. That needs treatment under Earth's no-roads terrain policy.
Runtime promotion also needs a separately versioned world pin and native-grid
sampler, bounded async IO, coverage stitching, vertical datum and sea handling,
recovery integration, all three installed credits, and the project's full paired
loader validation. Keep it offline until those gates pass.

Source attribution: U.S. Geological Survey, 3D Elevation Program 1 m bare-earth
DEM, WA_PierceCounty_2020_A20 (public domain). Changes: native UTM crop, baseline
bilinear sampling and computed hillshade. The USGS does not endorse Earth
Platform. The accompanying patch adds this credit to `CREDITS.md`,
`THIRD_PARTY_NOTICES.md` and `neoforge.mods.toml` before any possible runtime use.
