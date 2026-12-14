# Survey qualification: New Zealand, Finland, Iceland, France, Austria

Measured 14 December 2026 (`scripts/surveys/catalog.json`). Nothing here is enabled at runtime, and qualification never enables it.

```
python3 scripts/surveys/qualify_surveys.py --out scripts/surveys/catalog.json --samples /tmp/blocks
python3 -m unittest discover -s scripts/surveys          # offline
cd scripts/surveys && uv run --with numpy,pillow,imagecodecs,pyproj compare_surveys.py catalog.json /tmp/blocks ../../docs/surveys/comparison.png
```

## Result

| Country | Source | Grid | Range reads | Edition | Encoding | Verdict |
| --- | --- | --- | --- | --- | --- | --- |
| Austria | BEV ALS DTM, Stichtag 15.09.2025 | 1 m, overviews to 256 m | 206 | dated path | BigTIFF, LZW, float predictor, 512 tiles | **Passes every gate** |
| New Zealand | LINZ `dem_1m` (S3) | 1 m, overviews to 128 m | 206 | overwritten in place | LERC | Needs a LERC decoder and per-file pinning |
| Finland | NLS 2 m, Funet mirror | 2 m, **no overviews** | 206 | updated in place | LZW, 256 tiles | Needs a pinned mirror and a distance source |
| Iceland | ÍslandsDEM v1.0 | 10 m, **no overviews** | 206 | versioned name | ZSTD, predictor 2 | Fails bare earth |
| France | IGN LiDAR HD MNT (WMS) | 0.5 m | **no (200)** | none | uncompressed, rendered per request | Fails range and edition |

## Priority

1. **Austria.** The only source that passes. By reading the mod's `CogHeader`, its encoding, BigTIFF layout and non-exact overviews are already handled; this has not been run in Java. Still needed before any activation: the list of 50 km tiles as coverage, SHA-256 or Last-Modified/length pins (`FloatCogs` already takes an expected ETag), EVRF2000 to EGM96 offset checked at control points, seams at the Swiss, Italian, German and Slovenian borders, a glacier and a flat site, cold-tile bytes, and a saved-world comparison. A newer Stichtag is a new dataset ID.
2. **New Zealand.** Best detail gain in the sample. Each STAC item carries a `file:checksum`, and LINZ's collection lists licensors per survey. Needs LERC in Java (Esri's decoder is Apache-2.0; check it against LGPL-3.0-only distribution) and a mirror, since the file changes in place.
3. **Finland.** Readable today, but without overviews every distant view would pull full-resolution tiles. Restrict to near zooms if adopted. The publisher's own download service was not tested; the mirror is third-party.
4. **France.** The game already reads IGN's WMS for RGE ALTI, so LiDAR HD could follow the same pattern, but it cannot meet the pinned-edition gate. A cached or self-hosted copy would be needed. IGN advertises 1 request per second.
5. **Iceland.** ArcticDEM-based surface model with lidar in places. Do not add as a bare-earth survey.

## Measured comparison

![Terrarium composite and survey hillshades](comparison.png)

One 512 m square per source, on the survey's own grid. Figures are **differences** from the Terrarium composite at zoom 15, not errors against ground truth.

| Square | Mean absolute | 95th percentile | Mean (survey − composite) |
| --- | --- | --- | --- |
| Aoraki | 19.33 m | 56.59 m | −16.82 m |
| Koli | 10.12 m | 27.83 m | +9.44 m |
| Grossglockner | 3.76 m | 11.14 m | −2.79 m |

No datum shift was applied. Survey dates, glacier change and composite alignment can all contribute.

## Limits

- One file and one tile per source. National coverage is not verified.
- Stability means two reads minutes apart gave the same bytes. It does not prove the edition is immutable; that gate rests on the publisher's path or version.
- Bare-earth status comes from the publisher's product description.
- ETag and Last-Modified are recorded in the catalog but are not accepted as content pins.

## Sources and credits

| Country | Licence | Credit | Authority |
| --- | --- | --- | --- |
| Austria | CC BY 4.0 | © BEV, ALS DTM, Stichtag 15.09.2025 | [BEV metadata](https://data.bev.gv.at/geonetwork/srv/api/records/5f1a1cd9-1690-4b48-87ba-81016ce006fd/formatters/xml) (a 2024 tile record), [BEV product](https://www.bev.gv.at/Services/Produkte/Digitales-Gelaendehoehenmodell.html) |
| New Zealand | CC BY 4.0, licensors per survey | Toitū Te Whenua Land Information New Zealand and survey licensors | [AWS registry](https://registry.opendata.aws/nz-elevation/), [linz/elevation](https://github.com/linz/elevation), [LINZ attribution](https://www.linz.govt.nz/products-services/data/licensing-and-using-data/attributing-linz-data) |
| Finland | CC BY 4.0 | National Land Survey of Finland, Elevation model 2 m, with retrieval month | [NLS product](https://www.maanmittauslaitos.fi/en/maps-and-spatial-data/datasets-and-interfaces/product-descriptions/elevation-model-2-m), [NLS licence](https://www.maanmittauslaitos.fi/en/opendata-licence-cc40), [mirror](https://www.nic.funet.fi/index/geodata/mml/dem2m/) |
| Iceland | CC BY 4.0 | Náttúrufræðistofnun, ÍslandsDEM v1.0 | [metadata](https://gatt.natt.is/geonetwork/srv/api/records/e6712430-a63c-4ae5-9158-c89d16da6361) |
| France | Licence Ouverte 2.0 | IGN, LiDAR HD MNT, with edition date | [data.gouv.fr](https://www.data.gouv.fr/datasets/mnt-lidar-hd), [licence](https://www.etalab.gouv.fr/licence-ouverte-open-licence/), [service terms](https://cartes.gouv.fr/cgu) |

Activation needs all three credits for the chosen source: `CREDITS.md`, `THIRD_PARTY_NOTICES.md` and the mods list.
